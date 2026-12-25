(ns comparison.fixtures
  "Shared by correctness checks and timings. Query and graph shapes follow
   DataScript 1.8.1 bench/datascript/bench/{datascript,bench}.cljc.
   The data is deterministic and all IDs survive transaction boundaries."
  (:require [datascript.core :as ds]
            [re-frame2.dataflow :as d]))

(def schema {:name {:type :string} :last-name {:type :string}
             :age {:type :int} :sex {:type :keyword} :salary {:type :int}
             :alias {:type :string :many? true}})
(def reference {:alias {:db/cardinality :db.cardinality/many}})

(defn person [i]
  ;; Every size has a match for the five-clause query as well as a miss.
  (let [r (take 6 (rest (iterate #(mod (* 16807 %) 2147483647) (+ i 703))))
        [a b c e f g] r]
    {:db/id i
     :name (if (or (= i 1) (zero? (mod a 8))) "Ivan" (str "N" (mod a 8)))
     :last-name (str "L" (mod b 31))
     :age (if (= i 1) 35 (mod c 100))
     :sex (if (or (= i 1) (odd? e)) :male :female)
     :salary (mod f 100000)
     :alias (mapv #(str "A" (mod (+ b %) 17)) (range (if (= i 1) 2 (mod g 10))))}))

(def q4 '[:find ?e ?l ?a :where [?e :name "Ivan"] [?e :last-name ?l]
          [?e :age ?a] [?e :sex :male]])
(def q4-early '[:find ?e ?l ?a :where [?e :name "Ivan"] [?e :sex :male]
                [?e :last-name ?l] [?e :age ?a]])
(def q5 '[:find ?e ?n ?l ?a ?s ?al :in $ ?n ?a
          :where [?e :name ?n] [?e :age ?a] [?e :last-name ?l] [?e :sex ?s] [?e :alias ?al]])

;; Each case is [key query & scalar inputs]. The positive control changes
;; only one input, leaving the age, clauses and projection identical.
(def queries
  [[:q1 '[:find ?e :where [?e :name "Ivan"]]]
   [:q2 '[:find ?e ?a :where [?e :name "Ivan"] [?e :age ?a]]]
   [:q3 '[:find ?e ?a :where [?e :name "Ivan"] [?e :age ?a] [?e :sex :male]]]
   [:q4 q4]
   [:q4-early q4-early]
   [:q5-miss q5 "Anastasia" 35]
   [:q5-hit q5 "Ivan" 35]
   [:qpred1 '[:find ?e ?s :where [?e :salary ?s] [(> ?s 50000)]]]
   [:qpred2 '[:find ?e ?s :in $ ?min :where [?e :salary ?s] [(> ?s ?min)]] 50000]])

(def salary-count '[:find (count ?e) :where [?e :salary ?s] [(> ?s 50000)]])
(def salary-controls
  [[:salary-count salary-count]
   [:salary-ids '[:find ?e :where [?e :salary ?s] [(> ?s 50000)]]]])

(def graph-shapes
  [[:wide 3 3] [:wide 5 3] [:wide 7 3] [:wide 4 6]
   [:long 10 3] [:long 30 3] [:long 30 5]])

(defn edges [[kind depth width]]
  (letfn [(tree [e remaining]
            (when (pos? remaining)
              (mapcat (fn [c] (cons [e c] (tree c (dec remaining))))
                      (range (* e width) (* (inc e) width)))))]
    (mapv (fn [[x y]] [:db/add x :link y])
          (if (= kind :wide)
            (tree 1 depth)
            (for [c (range width) t (range depth)
                  :let [x (+ 1 (* c (inc depth)) t)]]
              [x (inc x)])))))

(defn graph [tx]
  [(d/db-with (d/empty-db {:link {:type :ref :many? true}}) tx)
   (ds/db-with (ds/empty-db {:link {:db/valueType :db.type/ref
                                    :db/cardinality :db.cardinality/many}}) tx)])

(defn reachable [ref]
  (ds/q '[:find ?x ?y :in $ % :where (path ?x ?y)] ref
        '[[(path ?x ?y) [?x :link ?y]]
          [(path ?x ?y) [?x :link ?z] (path ?z ?y)]]))
