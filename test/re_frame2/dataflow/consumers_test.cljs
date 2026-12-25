(ns re-frame2.dataflow.consumers-test
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.simd :as simd]
            [re-frame2.dataflow.storage :as s]))

(defn- forbidden [& _] (throw (js/Error. "Unexpected materialisation")))
(defn- reference [db query & inputs]
  ;; The differential pipeline has its own binding, join and projection logic.
  (d/view (apply d/materialise db :reference query inputs) :reference))

(deftest column-projections
  (let [rows [{:db/id 1 :a 20 :b "hi" :c true}
              {:db/id 3 :a 20 :b "x" :c false}
              {:db/id 4 :a 31 :c true}
              {:db/id 5 :b "hi" :c false}
              {:db/id 8 :a 20 :b "hi" :c true}
              {:db/id 4294967295 :a 41 :b "hi" :c false}]
        db (d/db-with (d/empty-db {:a {:type :int :block-size 2}
                                   :b {:type :string :block-size 3}
                                   :c {:type :boolean :block-size 1}}) rows)
        child (d/db-with db [[:db/add 4 :b "hi"] [:db/retract 8 :c true]])
        cases [['[:find ?e ?n :where [?e :b "hi"] [?e :a ?n] [?e :c true]]]
               ['[:find ?n ?f ?n :where [?e :a ?n] [?e :b "hi"] [?e :c ?f]]]
               ['[:find ?f ?s :where [?e :c ?f] [?e :b ?s]]]
               ['[:find ?e ?n :in $ ?min :where [?e :a ?n] [(> ?n ?min)]] 19.5]
               ['[:find ?e ?n :in $ ?min :where [?e :a ?n] [(> ?n ?min)]] 999]
               ['[:find ?s ?e :where [?e :b ?s] [(starts-with? ?s "h")] [?e :a _]]]
               ['[:find ?n ?k :in $ ?k :where [?e :c ?k] [?e :a ?n]] false]]]
    (doseq [version [child db] [q & args] cases]
      (let [expected (apply reference version q args)]
        (with-redefs [s/select-ids forbidden s/lookup forbidden s/entries forbidden]
          (is (= expected (apply d/q q version args)) (str q)))))
    (is (= #{[1 20] [8 20]} (d/q (ffirst cases) db)))
    (is (= #{[1 20] [4 31]} (d/q (ffirst cases) child)))))

(deftest projection-keeps-witnesses
  (let [db (d/db-with (d/empty-db {:a {:type :int} :b {:type :int}
                                   :m {:type :int :many? true}})
                      [{:db/id 1 :a 7 :b 9 :m [7 8]} {:db/id 2 :a 2 :b 2 :m [7 9]}])]
    (doseq [q ['[:find ?e ?a :where [?e :a ?a] [?e :b ?a]]
               '[:find ?e ?a :where [?e :a ?a] [?e :a ?e]]
               '[:find ?e ?a :where [?e :a ?a] [?e :b ?b] [(< ?a ?b)]]
               '[:find ?e ?a :where [?e :a ?a] (not [?e :b ?a])]
               '[:find ?a ?x :where [?e :a ?a] [?e :m ?x]]
               '[:find ?e ?a :where [?e :a ?a] [?a :b ?v]]
               '[:find ?e ?x :where [?e :a ?a] [(+ ?a 4) ?x]]]]
      (is (= (reference db q) (d/q q db)) (str q)))))

(deftest projected-index-hits
  (let [db (d/db-with
            (d/empty-db {:flag {:type :boolean :index? true} :v {:type :any :block-size 3}})
            (mapv (fn [i] (cond-> {:db/id i :flag (odd? i)}
                           (pos? (mod i 7)) (assoc :v [i (mod i 5)])))
                  (range 1 129)))]
    (doseq [q ['[:find ?e ?v :in $ ?flag :where [?e :flag ?flag] [?e :v ?v]]
               '[:find ?v ?f ?flag :in $ ?flag :where [?e :v ?v] [?e :flag ?f] [(= ?f ?flag)]]]
            flag [true false]]
      (is (= (reference db q flag) (d/q q db flag)) (str q)))))

(deftest exact-populations
  (let [db (d/db-with (d/empty-db {:x {:type :int} :y {:type :boolean :many? true}})
                      [{:db/id 1 :x 0 :y [true false]} {:db/id 9 :x 0} {:db/id 10 :y [false]}])
        single '[:find (count ?e) :where [?e :x _]]
        both '[:find (count ?e) (count-distinct ?e) :where [?e :x _] [?e :y _]]
        child (d/db-with db [[:db/retract 1 :y true]])
        gone (d/db-with child [[:db/retract 1 :y false]])
        derived (d/derive db :z {:type :int} '[:find ?e ?x :where [?e :x ?x]])
        restored (d/restore (d/snapshot derived))]
    (with-redefs [s/select-ids forbidden]
      (is (= #{[2]} (d/q single db) (d/q '[:find (count ?e) :where [?e :y _]] db)))
      (is (= #{[1 1]} (d/q both db) (d/q both child)))
      (is (= #{} (d/q both gone)))
      (doseq [x [derived restored]]
        (is (= #{[2]} (d/q '[:find (count ?e) :where [?e :z _] [?e :x _]] x)))))
    (is (= #{[3]} (d/q '[:find (count ?e) :with ?v :where [?e :y ?v]] db)))
    (is (= #{[1 1]} (d/q both (d/drop-view derived :z))))))

(deftest reverse-counts-require-disjoint-buckets
  (doseq [many? [true false]]
    (let [q '[:find (count ?e) (count-distinct ?e) :where [?p :active true] [?e :dept ?p]]
          db (d/db-with (d/empty-db {:dept {:type :ref :many? many?} :active {:type :boolean}})
                        [[:db/add 11 :active true] [:db/add 12 :active true] [:db/add 2 :dept 11]
                         [:db/add 1 :dept 11] [:db/add 1 :dept 12]])
          child (d/db-with db [[:db/add 12 :active false]])]
      (if many?
        (is (= #{[2 2]} (d/q q db)))
        (with-redefs [s/seek-value forbidden]
          (is (= #{[2 2]} (d/q q db)))
          (is (= #{[1 1]} (d/q q child)))))
      (doseq [snap [db child (d/db-with child [[:db/retract 11 :active]]) db]
              query [q '[:find (count ?e) :with ?p :where [?p :active true] [?e :dept ?p]]
                     '[:find (count ?e) :where [?p :active true] [?e :dept ?p] [?e :dept 11]]
                     '[:find (count ?p) :where [?p :active true] [?e :dept ?p]]]]
        (is (= (reference snap query) (d/q query snap)))))))

(defn- people [size]
  (d/db-with (d/empty-db {:n {:type :int :block-size size} :s {:type :string :block-size size}})
             (mapv (fn [i] {:db/id i :n (- i 15) :s (str (mod i 3))}) (range 1 57))))

(deftest local-matches
  (let [q '[:find (count ?e) :in $ ?k :where [?e :n ?n] [(>= ?n ?k)]]
        pairs '[:find (count ?e) :in $ ?k :where [?e :s "1"] [?e :n ?n] [(>= ?n ?k)]]
        counts '[:find ?s (count ?e) :in $ ?k :where [?e :n ?n] [(>= ?n ?k)] [?e :s ?s]]
        db (people 17)
        gap (d/db-with db [[:db/retract 55 :s]])
        many (d/db-with (d/empty-db {:n {:type :int :many? true}})
                        [{:db/id 1 :n [1 2 3]} {:db/id 3 :n [4]}])]
    (try
      (doseq [backend [simd/disable! simd/enable!]]
        (backend)
        (with-redefs [s/select-ids forbidden]
          (is (= #{[42]} (d/q q db 0)))
          (is (= #{[14]} (d/q pairs db 0)))
          (is (= #{["0" 14] ["1" 14] ["2" 14]} (d/q counts db 0))))
        (is (= #{[2]} (d/q q many 1)))
        (doseq [snap [db gap (people 2) (d/db-with db [[:db/retract 20 :n]])]
                query [q pairs counts]
                k [-2147483649 0 0.5 8 2147483648]]
          (is (= (reference snap query k) (d/q query snap k)))))
      (finally (simd/disable!)))))

(deftest alignment-and-codes
  (let [ids [2 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18]
        input (mapv (fn [i] {:db/id i :n i :group (mod i 3) :s (str i)}) ids)
        db (d/db-with (d/empty-db {:n {:type :int} :group {:type :any} :s {:type :string}}) input)]
    (doseq [x [db (d/db-with db [[:db/retract 16 :n] [:db/add 3 :n 3]])]
            q ['[:find (count ?e) :where [?e :n ?n] [(> ?n 8)] [?e :group 1]]
               '[:find (count ?e) :where [?e :n ?n] [(> ?n 8)] [?e :s "13"]]
               '[:find (count ?e) :where [?e :n 11] [?e :s "11"]]
               '[:find ?s (count ?e) :where [?e :s ?s] [?e :n ?n] [(> ?n 8)]]]]
      (is (= (reference x q) (d/q q x))))))

(deftest projecting-many
  (let [db (d/db-with (d/empty-db {:v {:type :int :block-size 2}
                                   :flag {:type :boolean} :s {:type :string :many? true}})
                      [{:db/id 1 :v 8 :flag false} {:db/id 2 :s ["a" "b"]}
                       {:db/id 5 :v 1 :s ["b"]} {:db/id 4294967295 :v -1}])
        child (d/db-with db [[:db/retract 1 :flag] [:db/add 2 :v 0]])]
    (doseq [snap [db child db]
            attrs [[:v :flag :s] [:db/id :v :v] [:flag] [] '[*]]
            ids [[] [1 1 2 3 4 5 4294967295] [4294967295 1 3 2 5 1] [1 1 2 3 4 5] [5 3 2 1]
                 (take 1024 (cycle [2 5 3 1 4294967295])) (range 1 42)]]
      (is (= (mapv #(d/pull snap attrs %) ids) (d/pull-many snap attrs ids))))
    (is (thrown? js/Error (d/pull-many db [:missing] [])))
    (is (thrown? js/Error (d/pull-many db :v [1])))
    (is (thrown? js/Error (d/pull-many db [:v] [1 0 2])))
    (is (thrown? js/Error (d/pull-many db [:v] [4294967296])))))
