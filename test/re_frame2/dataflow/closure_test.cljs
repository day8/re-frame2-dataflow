(ns re-frame2.dataflow.closure-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [clojure.set :as set]
            [re-frame2.dataflow.reachability :as c]))

;; Independent oracle. Breadth-first walk by filtering the raw edge set,
;; without consulting either index or reusing any results across edits.
(defn- from [edges root]
  (loop [queue [root], i 0, reached #{}]
    (if (= i (count queue))
      (map #(vector root %) reached)
      (let [u (nth queue i)
            children (for [[x y] edges
                           :when (and (= u x) (not (contains? reached y)))]
                       y)]
        (recur (into queue children) (inc i) (into reached children))))))

(defn- oracle [edges]
  (into #{} (mapcat #(from edges %)) (set (map first edges))))

(defn- diff [before after]
  (merge (zipmap (set/difference after before) (repeat 1))
         (zipmap (set/difference before after) (repeat -1))))

(defn- verify-edit [state edges new-edges]
  (let [before (oracle edges)
        after (oracle new-edges)
        [next-state delta] (c/advance state (diff edges new-edges))]
    (is (= after (set (c/pairs next-state))))
    (is (= (diff before after) delta))
    (is (= before (set (c/pairs state))))
    (is (= (c/build new-edges) next-state))
    next-state))

(deftest positive-length-paths
  (is (empty? (c/pairs (c/build []))))
  (is (= #{[1 2] [2 3] [1 3]} (set (c/pairs (c/build [[1 2] [1 2] [2 3]])))))
  (is (= #{[1 1] [1 2] [2 2] [2 1] [3 3]}
         (set (c/pairs (c/build [[1 2] [2 1] [3 3]]))))))

(deftest alternative-paths
  (let [edges #{[1 2] [2 4] [1 3] [3 4] [4 5]}
        state (c/build edges)
        [via-one delta] (c/advance state {[2 4] -1})
        [_ last-delta] (c/advance via-one {[3 4] -1})]
    (is (= {[2 4] -1 [2 5] -1} delta))
    (is (= {[1 4] -1 [1 5] -1 [3 4] -1 [3 5] -1} last-delta))
    (testing "adding an already reachable direct edge preserves reachability"
      (let [[shortcut out] (c/advance state {[1 4] 1})]
        (is (empty? out))
        (is (identical? (:down state) (:down shortcut)))
        (is (identical? (:up state) (:up shortcut)))
        (verify-edit shortcut (conj edges [1 4]) #{[1 2] [1 3] [1 4] [4 5]})))))

(deftest changes-are-local
  (let [edges #{[1 2] [2 3] [4 5] [6 7]}
        state (c/build edges)
        [next-state delta stats] (c/advance state {[2 3] -1 [2 4] 1})]
    (is (= 2 (:roots-visited stats)))
    (is (= 2 (:roots-recomputed stats)))
    (is (= {[1 3] -1 [2 3] -1 [1 4] 1 [2 4] 1 [1 5] 1 [2 5] 1} delta))
    (is (identical? (get-in state [:down 6]) (get-in next-state [:down 6])))
    (is (identical? (get-in state [:up 7]) (get-in next-state [:up 7])))
    (is (identical? state (first (c/advance state {}))))
    (is (identical? state (first (c/advance state {[1 2] 1 [3 7] -1}))))))

(deftest simultaneous-edits
  (let [edges #{[1 2] [2 3] [4 5]}
        state (c/build edges)
        cycle (conj edges [3 4] [5 1])
        [cyclic _ stats] (c/advance state (diff edges cycle))]
    (is (zero? (:roots-recomputed stats)))
    (is (= 25 (count (c/pairs cyclic))))
    (verify-edit cyclic cycle #{[1 2] [2 4] [4 5] [5 3]})
    (verify-edit cyclic cycle #{})
    (verify-edit state edges #{[1 2] [2 1] [3 4] [5 6]})))

(deftest disconnecting-a-cycle
  ;; Losing the only entry to a cycle must remove the entire cycle from
  ;; the outside root, even though each vertex still has an incoming edge.
  (let [network (c/build [[1 2] [2 3] [3 2]])
        [detached delta stats] (c/advance network {[1 2] -1})]
    (is (= {[1 2] -1 [1 3] -1} delta))
    (is (= 1 (:roots-visited stats)))
    (is (= #{[2 2] [2 3] [3 2] [3 3]} (set (c/pairs detached))))))

(deftest exhaustive-two-node-edits
  (let [graphs (reduce (fn [gs edge] (into gs (map #(conj % edge) gs)))
                       [#{}] [[1 1] [1 2] [2 1] [2 2]])]
    (doseq [edges graphs, next-edges graphs]
      (verify-edit (c/build edges) edges next-edges))))

(defn- next-seed [s] (mod (* s 16807) 2147483647))

(deftest branching-history
  ;; Revisit a past version every fifth step and toggle up to four edges.
  (loop [versions [[#{} (c/build [])]], seed 1701]
    (when (< (count versions) 301)
      (let [n (count versions)
            [edges state] (if (zero? (mod n 5))
                            (nth versions (mod seed n))
                            (peek versions))
            rands (take 6 (next (iterate next-seed seed)))
            changes (map (fn [x] [(inc (mod x 9)) (inc (mod (quot x 9) 9))])
                         (take (inc (mod seed 4)) rands))
            edited (reduce (fn [graph edge]
                             (if (contains? graph edge)
                               (disj graph edge)
                               (conj graph edge)))
                           edges changes)]
        (recur (conj versions [edited (verify-edit state edges edited)])
               (last rands))))))
