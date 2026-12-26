(ns re-frame2.dataflow.snapshot-test
  (:require [cljs.reader :as reader]
            [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]))

(defn- origin []
  (-> (d/empty-db {:pay {:type :int} :reports-to {:type :ref}
                   :extra {:type :any} :label {:type :string :many? true}})
      (d/db-with [{:db/id 1 :pay 85 :label ["a" "b"] :extra {:old [1 false "ok"]}}
                  {:db/id 2 :pay 125 :reports-to 1 :label ["b" "c"]}])
      (d/derive :double {:type :int} '[:find ?e ?v :where [?e :pay ?p] [(* ?p 2) ?v]])
      (d/closure :above :reports-to)
      (d/materialise :earners '[:find ?e :in $ ?floor :where
                                [?e :double ?v] [(>= ?v ?floor)]] 200)
      (d/materialise :bosses '[:find ?b :where [(:view :earners) ?e] [?e :above ?b]])))

(deftest portable-values
  (let [a (origin)
        checkpoint (d/snapshot a)
        b (d/restore (reader/read-string (pr-str checkpoint)))
        edit [[:db/add 2 :pay 95]]]
    (is (= #{:pay :extra :label :reports-to} (set (keys (:facts checkpoint)))))
    (is (= checkpoint (d/snapshot b)))
    (is (= (d/pull a '[*] 1) (d/pull b '[*] 1)))
    (doseq [k [:double :above :earners :bosses]]
      (is (= (d/view a k) (d/view b k))))
    (is (= (:view-changes (d/with a edit)) (:view-changes (d/with b edit))))
    (is (= #{[1]} (d/view a :bosses)))
    (is (= #{} (d/view (d/db-with b edit) :bosses)))
    (doseq [bad [(assoc checkpoint :format 42) (assoc checkpoint :facts {})
                 (assoc-in checkpoint [:facts :pay] [[1 10]])
                 (assoc-in checkpoint [:facts :pay] #{[1 10 42]})
                 (assoc-in checkpoint [:facts :pay] #{[0 10]})
                 (assoc-in checkpoint [:facts :pay] #{[1 10] [1 11]})
                 (assoc-in checkpoint [:facts :pay] #{[1 "10"]})
                 (assoc checkpoint :definitions [[:closure :test :test]])]]
      (is (thrown? cljs.core/ExceptionInfo (d/restore bad))))))

(deftest comparing-an-edit-stops-before-maintained-indexes
  (let [db (origin)
        child (d/db-with db [{:db/id 2 :pay 95 :extra :changed}])
        trap (reify IEquiv (-equiv [_ _] (throw (js/Error. "walked a secondary index"))))
        probe (assoc db :directory trap :plans trap :arrangements trap)]
    (is (map? child))
    (is (not= child probe))
    (is (= db (d/db-with db [{:db/id 2 :pay 125}])))))

(deftest dropping-a-view-is-local
  (let [a (origin)
        b (-> a (d/drop-view :bosses) (d/drop-view :earners)
              (d/drop-view :double) (d/drop-view :above))]
    (is (thrown? cljs.core/ExceptionInfo (d/drop-view a :above)))
    (is (thrown? cljs.core/ExceptionInfo (d/drop-view a :double)))
    (is (thrown? cljs.core/ExceptionInfo (d/view b :bosses)))
    (is (= #{[1]} (d/view a :bosses)))
    (is (not (contains? (d/pull b '[*] 2) :double)))
    (is (empty? (:definitions (d/snapshot b))))
    (is (= (:facts (d/snapshot a)) (:facts (d/snapshot b))))))

(deftest arrangements-live-as-long-as-consumers
  (let [q '[:find ?e ?f :where [?e :label ?t] [?f :label ?t]]
        a (-> (origin) (d/materialise :one q) (d/materialise :two q))
        b (d/drop-view a :one)
        c (d/drop-view b :two)]
    (is (some? (get-in a [:arrangements :label [1]])))
    (is (identical? (get-in a [:arrangements :label [1]])
                    (get-in b [:arrangements :label [1]])))
    (is (not (contains? (:arrangements c) :label)))
    (is (= #{[1 1] [2 2]} (d/view (d/db-with b [[:db/retract 2 :label "b"]]) :two)))))
