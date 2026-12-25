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
        (is (= (* (count rows) width) (:bytes info)))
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
      (is (= (* (inc n) width) (:bytes (s/table-info t)))))))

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
    (is (= 48 (:bytes (s/table-info removed))))
    (is (= [1 2 3 4 9 10 11 12 13 14 15 16] (vec (s/ids removed))))))

(deftest block-offset-boundaries
  (doseq [[a b width] [[1 256 1] [1 257 2] [1 65536 2] [1 65537 4] [4294901760 4294967295 2]
                       [4294901759 4294967295 4] [1 4294967295 4]]]
    (let [rows [[a 1] [b 2]]
          t (add-all {:type :int} rows)]
      (is (= (* 2 (+ width 4)) (:bytes (s/table-info t))))
      (is (= rows (vec (s/entries t))))
      (is (= [a b] (vec (s/ids t)) (vec (s/select-ids t '> 0))))
      (is (= 2 (s/lookup-one t b)))
      (is (nil? (s/lookup-one t (dec b))))
      (is (= {2 1} (s/selected-counts t (js/Uint32Array. #js [b]))))))
  (let [initial (add-all {:type :int} [[500 1] [66035 2]])
        wide (s/apply-delta initial {[499 3] 1})
        child (s/apply-delta wide {[499 3] -1})
        moved (s/apply-delta child {[500 1] -1 [63000 7] 1})]
    (is (= [12 24 12 12] (mapv :bytes [initial wide child moved])))
    (is (= [[63000 7] [66035 2]] (vec (s/entries moved))))
    (is (= [[499 3] [500 1] [66035 2]] (vec (s/entries wide))))
    (is (= [[500 1] [66035 2]] (vec (s/entries child)) (vec (s/entries initial)))))
  ;; A duplicate and a gap cancel out when comparing the endpoints.
  (let [t (add-all {:type :int :many? true} [[100 1] [100 2] [102 3]])
        next (s/apply-delta t {[100 2] -1 [100 4] 1})]
    (is (= #{1 4} (s/lookup next 100)))
    (is (= #{} (s/lookup next 101)))
    (is (= [100 102] (vec (s/select-ids next '> 0))))))

(deftest deletion-and-repacking
  (let [base (add-all {:type :int} (mapv #(vector % %) (range 1 1025)))
        gap (s/apply-delta base {[19 19] -1})
        back (s/apply-delta gap {[19 19] 1})
        tail (s/apply-delta base {[512 512] -1})]
    (is (= [4096 5114 4096 4092] (mapv :bytes [base gap back tail])))
    (is (= 1 (s/shared-blocks base gap) (s/shared-blocks gap back)))
    (is (= 19 (s/lookup-one base 19) (s/lookup-one back 19)))
    (is (nil? (s/lookup-one gap 19)))
    (is (nil? (s/lookup-one base 100.5)))
    (is (nil? (s/lookup-one tail 512)))
    (is (= 513 (s/lookup-one tail 513))))
  (let [t (add-all {:type :int} [[4294967294 2] [4294967295 3]])]
    (is (= 8 (:bytes t)))
    (is (= [4294967294 4294967295] (vec (s/select-ids t '> 0))))))

(deftest small-edits-match-fresh-packing
  (doseq [[kind values] [[:int [0 -1 7 7 9 0]]
                         [:long [0 1 -9007199254740991 3 4 5]]
                         [:double [0 1.5 -9.25 3 4 5]]
                         [:boolean [true false false true true true]]
                         [:keyword [:a :b :a :b :c :b]]
                         [:string ["Aa" "BB" "Aa" "BB" "hi" "new"]]
                         [:string ["A" "B" "C" "D" "E" "F"]]
                         [:any [[:a] false [:a] {:b 2} "hi" false]]
                         [:ref [1 4294967295 1 4 5 6]]]
          ids [[1 2 3 4 5 6] [1 256 257 65536 65537 4294967295]]]
    (let [spec {:type kind :index? true :block-size 6}
          rows (mapv vector ids values)
          versions (vec (reductions #(s/apply-delta %1 {%2 1}) (s/empty-table spec) rows))
          full (peek versions)
          check (fn [t want]
                  (let [rebuilt (add-all spec want)]
                    (is (= (vec want) (vec (s/entries t))) (name kind))
                    (is (= (s/table-info rebuilt) (s/table-info t)))
                    (is (= (:index rebuilt) (:index t)))))]
      (doseq [[e v :as pair] rows]
        (let [child (s/apply-delta full {pair -1})]
          (check child (remove #{pair} rows))
          (is (= #{} (s/lookup child e)))
          (is (= #{v} (s/lookup full e)))
          (check (s/apply-delta child {pair 1}) rows)))
      (doseq [i (range 7)] (check (versions i) (take i rows))))))

(deftest an-append-can-share-the-full-block
  (let [rows (mapv #(vector % (str %)) (range 1 513))
        full (add-all {:type :string} rows)
        child (s/apply-delta full {[513 "x"] 1})]
    (is (= 1 (s/shared-blocks full child)))
    (is (= (conj rows [513 "x"]) (vec (s/entries child))))
    (is (= rows (vec (s/entries full)))))
  (let [t (add-all {:type :int :many? true} [[1 1] [1 2] [3 1] [4 1]])
        gap (s/apply-delta t {[4 1] -1})]
    (is (= #{1 2} (s/lookup gap 1)))
    (is (empty? (s/lookup gap 2)))
    (is (= [1 3] (vec (s/ids gap))))))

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
