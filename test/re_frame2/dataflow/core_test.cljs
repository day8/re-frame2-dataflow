(ns re-frame2.dataflow.core-test
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.simd :as simd]))

(defn fails? [f]
  (try (f) false (catch cljs.core/ExceptionInfo _ true)))

(def schema
  {:salary {:type :int :block-size 2}
   :name {:type :string :unique? true}
   :tags {:type :keyword :many? true}
   :boss {:type :ref}
   :active {:type :boolean}
   :follows {:type :ref :many? true}})

(def staff
  [{:db/id 1 :name "Ada" :salary 95 :active false :tags [:east :design]}
   {:db/id 2 :name "Grace" :salary 100 :boss 1 :tags [:east :engineering]}
   {:db/id 3 :name "Mary" :salary 120 :boss 2 :tags [:west :engineering]}])

(defn db [] (d/db-with (d/empty-db schema) staff))

(deftest pull-validates-explicit-attributes-even-for-missing-entities
  (let [a (db)]
    (is (= {:db/id 1 :active false :tags #{:east :design}}
           (d/pull a [:tags :boss :active :db/id] 1)))
    (is (= {:db/id 1} (d/pull a [] 1)))
    (is (nil? (d/pull a [:name :db/id] 99)))
    (doseq [id [1 99]]
      (is (fails? #(d/pull a [:name :unknown] id))))))

(deftest transaction-order-and-atomicity
  (let [a (db)
        b (d/db-with a [[:db/add 1 :name "Grace"] [:db/add 2 :name "Ada"]])
        c (d/db-with a [[:db/add 1 :boss 2] [:db/add 2 :follows 2]
                        [:db/retractEntity 2] [:db/add 2 :name "Bob"]])]
    (is (= {:db/id 1 :active false} (d/pull a [:active] 1)))
    (is (= "Grace" (:name (d/pull b '[*] 1))))
    (is (= "Ada" (:name (d/pull a '[*] 1))))
    (is (= {:db/id 2 :name "Bob"} (d/pull c '[*] 2)))
    (is (empty? (seq (d/datoms c :boss))))
    (is (= a (d/db-with a [[:db/add 1 :salary 999] [:db/add 1 :salary 95]])))
    (is (identical? a (d/db-with a [[:db/retract 1 :salary 0]])))
    (is (nil? (d/pull (d/db-with a [[:db/retractEntity 1]]) '[*] 1)))
    (doseq [tx [[{:db/id 2 :salary 5 :name "Ada"}]
                [[:db/add 1 :salary 2147483648]]
                [[:db/add 0 :salary 1]] [[:db/add 4294967296 :salary 1]]
                [[:db/add 1 :active nil]] [[:db/add 1 :follows -1]]
                [[:db/add 1 :unknown 42]] [[:db/put 1 :salary 0]]
                [{:db/id 1 :tags :single}]]]
      (is (fails? #(d/with a tx)))
      (is (= 100 (:salary (d/pull a '[*] 2)))))))

(deftest negative-clauses-follow-crossings
  (let [query '[:find ?e :where [?e :name _] (not [?e :tags _])]
        a (d/materialise (db) :none query)
        b (d/db-with a [[:db/retract 1 :tags :east]])
        c (d/db-with b [[:db/retract 1 :tags]])
        d (d/db-with c [{:db/id 1 :tags [:north]} {:db/id 4 :name "Bob"}])
        e (d/db-with d [[:db/retractEntity 4] [:db/retract 2 :tags]
                        [:db/add 2 :tags :south]])]
    (is (identical? (d/view a :none) (d/view b :none)))
    (is (= #{[1]} (d/view c :none)))
    (is (= #{[4]} (d/view d :none)))
    (is (empty? (d/view e :none)))
    (doseq [x [a b c d e]] (is (= (d/q query x) (d/view x :none))))))

(deftest query-safety
  (let [a (db)]
    (doseq [q ['[:find ?e :where [?e :missing ?v]]
               '[:find ?z :where [?e :name ?n]]
               '[:find ?e :where [?e :name ?name] (not [?e :tags ?free])]
               '[:find ?e :where [?e :name ?n] [(> ?n 4)]]
               '[:find ?e :where [?e :name ?n] [(js/eval ?n)]]
               '[:find ?e :where [?e :name ?n] [(/ 1 0) ?bad]]
               '[:find ?v :where [(:view :absent) ?v]]
               '[:find ?v :where [?e :salary ?v] :find ?e]]]
      (is (fails? #(d/q q a)) (str q)))
    (is (fails? #(d/materialise a :name '[:find ?e :where [?e :salary _]])))
    (is (fails? #(d/closure a :transitive :salary)))
    (doseq [value [js/NaN js/Infinity (array 1) {:a (array 2)}]]
      (is (fails? #(d/materialise a :leak '[:find ?x :in $ ?x :where [?e :name _]] value)))
      (is (fails? #(d/q [:find '?e :where ['?e :name value]] a))))
    (is (fails? #(d/derive a :bad {:type :keyword} '[:find ?e ?v :where [?e :tags ?v]])))))

(deftest scalar-inputs-and-dictionary-codes
  (let [query '[:find ?n :in $ ?floor :where
                [?e :salary ?v] [(>= ?v ?floor)] [?e :name ?n]]
        a (d/materialise (db) :qualified query 100)
        b (d/db-with a [{:db/id 1 :salary 101}])]
    (is (= #{["Grace"] ["Mary"]} (d/view a :qualified)))
    (is (= #{["Grace"] ["Mary"] ["Ada"]} (d/view b :qualified)))
    (is (= (d/q query a 100) (d/view a :qualified)))
    (is (= #{[1]} (d/q '[:find ?e :where [?e :active false]] a)))
    (is (fails? #(d/q query a)))
    (is (= #{[1]} (d/q '[:find ?e :where [?e :name "Ada"]] a)))
    (is (= #{[1]} (d/q '[:find ?e :where [?e :tags :design]] a)))))

(deftest derived-recursion-and-dependents
  (let [a (-> (db)
              (d/closure :above :boss)
              (d/materialise :names
                '[:find ?e ?name :where [?e :above ?a] [?a :name ?name]]))
        report (d/with a [[:db/retract 2 :boss] [:db/add 3 :boss 1]])
        b (:db-after report)]
    (is (= #{1 2} (:above (d/pull a '[*] 3))))
    (is (= #{[3 "Ada"]} (d/view b :names)))
    (is (= {[2 1] -1 [3 2] -1} (get-in report [:changes :above])))
    (is (= 2 (get-in report [:work :above :roots-recomputed])))
    (is (fails? #(d/db-with a [[:db/add 3 :above 2]])))
    (is (fails? #(d/db-with a [[:db/retract 3 :above]])))
    (is (= #{[1] [2] [3]}
           (d/q '[:find ?x :where [?x :above ?x]] (d/db-with a [[:db/add 1 :boss 3]]))))))

(deftest shared-arrangements-and-net-zero
  (let [a (-> (db)
              (d/materialise :neighbours
                '[:find ?e ?f :where [?e :tags ?tag] [?f :tags ?tag] [(not= ?e ?f)]])
              (d/materialise :edges
                '[:find ?e ?f :where [?e :tags ?tag] [?f :tags ?tag]])
              (d/materialise :followers
                '[:find ?e ?f :where [?e :boss ?f] [(:view :neighbours) ?f ?e]]))
        report (d/with a [[:db/retract 1 :tags :east] [:db/add 1 :tags :engineering]])
        b (:db-after report)]
    (is (= #{[2 1] [3 2]} (d/view a :followers)))
    (is (identical? (d/view a :followers) (d/view b :followers)))
    (is (= #{[1 3] [3 1]} (set (keys (get-in report [:view-changes :neighbours])))))
    (is (= :arranged (get-in (d/explain b :edges) [:steps 1 :access])))
    (is (= 1 (count (get-in b [:arrangements :tags]))))
    (is (= {} (:work (d/with a [[:db/add 1 :active true]]))))))

(deftest cancel-before-the-next-join
  (let [a (-> (db)
              (d/materialise :staff '[:find ?e ?n
                                      :where [?e :tags :engineering] [?e :salary ?v]
                                      [(>= ?v 100)] [?e :name ?n]])
              (d/materialise :total '[:find (count ?e) :where [(:view :staff) ?e _]]))
        report (d/with a [[:db/add 2 :salary 101]])]
    (is (= [0 2 0 0] (get-in report [:work :staff :stage-deltas])))
    (is (not (contains? (:work report) :total)))
    (is (identical? (d/view a :staff) (d/view (:db-after report) :staff)))
    (is (= #{[1]} (d/view (d/db-with (:db-after report) [[:db/add 2 :salary 99]]) :total)))))

(deftest opt-in-scan-is-equivalent
  (let [query '[:find ?e :where [?e :salary ?s] [(> ?s 99)]]
        a (db)]
    (try
      (doseq [backend [simd/disable! simd/enable!]]
        (backend)
        (let [b (d/materialise a :large query)]
          (is (= ['> 99] (get-in (d/explain b :large) [:steps 0 :scan-filter])))
          (is (= #{[2] [3]} (d/q query a) (d/view b :large)))
          (is (= #{[3]} (d/view (d/db-with b [{:db/id 2 :salary 0}]) :large)))))
      (finally (simd/disable!)))))
