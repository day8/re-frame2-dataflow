(ns re-frame2.dataflow.project-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [clojure.set :as set]
            [re-frame2.dataflow.project :as p]))

(defn- plan [terms extra]
  (p/compile-find terms extra '#{?e ?d ?x ?tag}))

(defn- row [e d x tag]
  {'?e e '?d d '?x x '?tag tag})

(def ^:private a (row 1 :east 10 :red))
(def ^:private b (row 2 :east 10 :blue))
(def ^:private c (row 3 :east 25 :blue))

(deftest support-is-distinct-from-membership
  (let [initial (plan '[?d ?x] [])
        [one plus] (p/advance initial {a 3 b 1})
        [two same] (p/advance one {a -3})
        [three minus] (p/advance two {b -1})]
    (is (= {[:east 10] 1} plus))
    (is (= {} same))
    (is (identical? (:result one) (:result two)))
    (is (= {[:east 10] -1} minus))
    (is (= initial three))
    (is (thrown? js/Error (p/advance two {b -2})))
    (is (= #{[:east 10]} (:result two)))))

(deftest basis-before-grouping
  (let [also-a (assoc a '?tag :blue)
        rows [a also-a b c]
        terms '[?d (count ?x) (count-distinct ?x) (sum ?x) (avg ?x) (min ?x) (max ?x)]]
    (doseq [[extra expected] [[[] [:east 2 2 35 17.5 10 25]]
                              ['[?e] [:east 3 2 45 15 10 25]]
                              ['[?e ?tag] [:east 4 2 55 13.75 10 25]]]]
      (let [initial (plan terms extra)
            [after delta] (p/advance initial (frequencies rows))]
        (is (= #{expected} (p/batch initial rows)))
        (is (= #{expected} (:result after)))
        (is (= {expected 1} delta))))))

(deftest grouping-and-branching
  (let [initial (plan '[(min ?x) ?d (max ?x) (count ?e) (sum ?x)] [])
        other (row 4 :west 4 :red)
        [before] (p/advance initial {a 1 b 1 c 2 other 1})
        [left delta] (p/advance before {a -1 b -1})
        [right] (p/advance before {c -2 other -1})
        [same changes] (p/advance before {a -1 (assoc a '?e 8) 1})]
    (is (= {[10 :east 25 3 45] -1 [25 :east 25 1 25] 1} delta))
    (is (= #{[25 :east 25 1 25] [4 :west 4 1 4]} (:result left)))
    (is (= #{[10 :east 10 2 20]} (:result right)))
    (is (= {} changes))
    (is (identical? (:result before) (:result same)))
    (is (= (p/batch initial [a b c other]) (:result before)))
    (is (= initial (first (p/advance same {(assoc a '?e 8) -1 b -1 c -2 other -1}))))))

(deftest global-aggregates
  (let [initial (plan '[(count ?e) (count-distinct ?tag)] [])
        [after] (p/advance initial {a 1 b 1 c 1})]
    (is (= #{} (p/batch initial [])))
    (is (= #{[3 2]} (:result after)))
    (is (= [initial {[3 2] -1}] (p/advance after {a -1 b -1 c -1}))))
  (testing "No ordering is required for arbitrary distinct values"
    (let [rows [(assoc a '?x false) (assoc b '?x :tea) (assoc c '?x [:tea])]
          initial (plan '[(count-distinct ?x)] [])]
      (is (= #{[3]} (:result (first (p/advance initial (frequencies rows)))))))))

(deftest stable-floating-reductions
  (let [initial (plan '[(sum ?x) (avg ?x)] '[?e])
        data (mapv #(row %1 :east %2 :red) (range 1 7) [1e16 1 -1e16 0.1 0.2 0.1])
        expected (p/batch initial data)
        built (reduce #(first (p/advance %1 {%2 1})) initial (reverse data))
        [kept] (p/advance built (zipmap (drop 3 data) (repeat -1)))]
    (is (= expected (:result built)))
    (is (= expected (:result (first (p/advance initial (frequencies data))))))
    (is (= #{[1 (/ 1 3)]} (:result kept)))
    (is (= #{[1 (/ 1 3)]} (p/batch initial (take 3 data))))))

(deftest invalid-projections
  (doseq [terms ['[] '[?missing] '[(median ?x)] '[(sum ?other)]
                 '[(count)] '[(sum ?x ?e)] '[:bad]]]
    (is (thrown? js/Error (plan terms []))))
  (is (thrown? js/Error (plan '[?x] '[?bad])))
  (doseq [x ["hello" js/Infinity js/NaN]]
    (let [initial (plan '[(sum ?x)] [])
          bad (assoc a '?x x)]
      (is (thrown? js/Error (p/batch initial [bad])))
      (is (thrown? js/Error (p/advance initial {bad 1}))))))

(defn- tuple-delta [before after]
  (merge (zipmap (set/difference before after) (repeat -1))
         (zipmap (set/difference after before) (repeat 1))))

(deftest replay-every-branch
  ;; Fact combinations include hidden duplicates and identical aggregate
  ;; values. Moving between all pairs of small snapshots exercises simultaneous
  ;; removal, insertion, regrouping and many different transaction orders.
  (let [initial (plan '[?d (sum ?x) (count ?e) (min ?x) (max ?x) (count-distinct ?x)] [])
        rows [a (assoc a '?tag :blue) b c (assoc a '?d :west '?x -5)]
        snapshots (for [mask (range 32)]
                    (let [inputs (into #{} (keep-indexed #(when (bit-test mask %1) %2)) rows)]
                      [inputs (p/batch initial inputs)]))]
    (doseq [[inputs before] snapshots
            :let [[base] (p/advance initial (frequencies inputs))]
            [new-inputs after] snapshots
            :let [[branch delta] (p/advance base (tuple-delta inputs new-inputs))]]
      (is (= (tuple-delta before after) delta))
      (is (= after (:result branch)))
      (when (= before after)
        (is (identical? (:result base) (:result branch)))))))
