(ns re-frame2.dataflow.storage-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [re-frame2.dataflow.storage :as s]))

(defn- add-all [spec rows]
  (s/apply-delta (s/empty-table spec) (into {} (map #(vector % 1)) rows)))

(deftest round-trip-columns
  (doseq [[kind width values]
          [[:boolean 1 [false true]]
           [:ref 4 [4294967295 1]]
           [:int 4 [-2147483648 0 2147483647]]
           [:long 8 [-9007199254740991 0 9007199254740991]]
           [:double 8 [-0.25 1.25 8.5]]
           [:string 1 ["" "東京" "字" "東京"]]
           [:keyword 1 [:credit :order/id :credit]]
           [:any 1 [false 0 :yes [:ok 2] {:n 1} #{:ok} {:n 1}]]]
          index? [true false]]
    (testing (str kind ", indexed " index?)
      (let [rows (mapv vector (range 1 (inc (count values))) values)
            table (add-all {:type kind :index? index?} (reverse rows))
            info (s/table-info table)]
        (is (= rows (vec (s/entries table))))
        (is (= rows (seq (s/entries table))))
        (is (= index? (:indexed? info)))
        (is (= (* (count rows) (+ 4 width)) (:bytes info)))
        (is (empty? (s/lookup table 4294967295)))
        (is (empty? (s/seek-value table ::absent)))
        (doseq [[e v] rows]
          (is (= #{v} (s/lookup table e)))
          (is (= (into #{} (comp (filter #(= v (second %))) (map first)) rows)
                 (s/seek-value table v)))
          (is (= (filter #(not= v (second %)) rows)
                 (seq (s/scan table 'not= v)))))))))

(deftest dictionary-code-width
  (doseq [[n width] [[256 1] [257 2]]]
    (let [rows (mapv #(vector % (str "name-" (mod % n))) (range 1 (+ 2 n)))
          t (add-all {:type :string} rows)]
      (is (= rows (vec (s/entries t))))
      (is (= (* (inc n) (+ width 4)) (:bytes (s/table-info t)))))))

(deftest snapshot-sharing
  (let [base (add-all {:type :int :block-size 4 :index? true}
                      (map #(vector % %) (range 1 17)))
        left (s/apply-delta base {[7 7] -1 [7 700] 1})
        right (s/apply-delta base {[7 7] -1 [7 701] 1})
        removed (s/apply-delta left {[5 5] -1 [6 6] -1 [7 700] -1 [8 8] -1})]
    (is (identical? base (s/apply-delta base {})))
    (is (= 4 (:blocks (s/table-info base))))
    (is (= (hash (into {} (:blocks base))) (hash (into {} (:blocks base)))))
    (is (= 3 (s/shared-blocks base left) (s/shared-blocks left right)
           (s/shared-blocks base removed)))
    (is (= [#{7} #{700} #{701} #{}] (mapv #(s/lookup % 7) [base left right removed])))
    (is (= #{7} (s/seek-value base 7)))
    (is (empty? (s/seek-value left 7)))
    (is (= #{7} (s/seek-value left 700)))
    (is (empty? (s/seek-value removed 700)))
    (is (= 12 (:rows (s/table-info removed))))
    (is (= 96 (:bytes (s/table-info removed))))
    (is (= [1 2 3 4 9 10 11 12 13 14 15 16] (vec (s/ids removed))))))

(deftest many-valued-boundaries
  (let [targets (range 10 50)
        rows (concat [[7 1]] (map #(vector 9 %) targets) [[4294967295 50]])
        t (add-all {:type :ref :many? true :block-size 3} rows)
        changed (s/apply-delta t {[1 7] 1 [7 1] -1 [8 2] 1 [9 11] -1 [9 99] 1})
        empty-t (s/apply-delta t (zipmap rows (repeat -1)))]
    (is (= (set targets) (s/lookup t 9)))
    (is (= (conj (disj (set targets) 11) 99) (s/lookup changed 9)))
    (is (= [1 8 9 4294967295] (vec (s/ids changed))))
    (is (= [1 7] (reduce (fn [_ row] (reduced row)) nil (s/entries changed))))
    (is (= #{50} (s/lookup t 4294967295)))
    (is (empty? (s/entries empty-t)))
    (is (= [0 0 0] ((juxt :rows :bytes :blocks) (s/table-info empty-t))))
    (is (= #{99} (s/lookup (s/apply-delta empty-t {[2 99] 1}) 2)))))

(deftest numeric-scans
  (doseq [kind [:int :long :double]]
    (let [rows [[1 -2147483648] [2 -1] [3 0] [4 4] [5 9] [6 2147483647]]
          t (add-all {:type kind :block-size 2} rows)]
      (doseq [[op f] {'= = 'not= not= '< < '> > '<= <= '>= >=}
              k [-2147483649 -1 -0.5 0 9 2147483648]]
        (is (= (filterv #(f (second %) k) rows)
               (vec (s/scan t op k))))))))

(defn- random-generator [seed]
  (let [state (volatile! seed)]
    (fn [bound]
      (mod (vswap! state #(mod (* 48271 %) 2147483647)) bound))))

(deftest deterministic-differential-check
  ;; A plain set is the oracle. Pick an arbitrary old snapshot at intervals to
  ;; exercise branching, including after removing or splitting blocks.
  (doseq [index? [true false]]
    (let [pick (random-generator 27418)
          initial (s/empty-table {:type :int :block-size 7 :index? index? :many? true})]
      (loop [n 0 history [[initial #{}]]]
        (when (< n 180)
          (let [[base facts] (if (zero? (mod n 17)) (nth history (pick (count history)))
                                 (peek history))
                flips (set (repeatedly (inc (pick 17)) #(vector (inc (pick 40)) (pick 9))))
                delta (into {} (map (fn [p] [p (if (contains? facts p) -1 1)])) flips)
                expected (reduce (fn [s p] ((if (contains? s p) disj conj) s p)) facts flips)
                t (s/apply-delta base delta)
                rows (vec (s/entries t))
                v (pick 10)
                e (inc (pick 41))]
            (is (= (count expected) (count rows) (:rows (s/table-info t))))
            (is (= expected (set rows)))
            (is (= (sort (map first expected)) (map first rows)))
            (is (= (set (for [[id x] expected :when (= id e)] x)) (s/lookup t e)))
            (is (= (set (for [[id x] expected :when (= v x)] id)) (s/seek-value t v)))
            (is (= (set (filter #(> (second %) v) expected)) (set (s/scan t '> v))))
            (is (= facts (set (s/entries base))))
            (recur (inc n) (conj history [t expected]))))))))
