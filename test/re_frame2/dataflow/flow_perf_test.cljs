(ns re-frame2.dataflow.flow-perf-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [re-frame2.dataflow :as d]))

(def ^:private staff
  '[:find ?e ?name
    :where [?e :dept :eng] [?e :pay ?p] [(>= ?p 100)] [?e :name ?name]])

(defn- sample []
  (-> (d/empty-db {:dept {:type :keyword} :pay {:type :int} :name {:type :string}})
      (d/db-with [{:db/id 1 :dept :eng :pay 120 :name "Ada"}
                  {:db/id 2 :dept :sales :pay 130 :name "Pat"}])
      (d/materialise :staff staff)))

(deftest idle-steps-keep-their-storage
  (let [before (sample)
        plan (get-in before [:plans :staff])
        edit (d/with before [{:db/id 1 :pay 121}])
        both (d/with before [{:db/id 1 :pay 121 :name "Amy"}])]
    (testing "An edit cancelled at the predicate leaves the whole plan unchanged"
      (is (= [0 2 0 0] (get-in edit [:work :staff :stage-deltas])))
      (is (identical? plan (get-in edit [:db-after :plans :staff]))))
    (testing "The independent final input still reaches the output"
      (is (= [0 2 0 2] (get-in both [:work :staff :stage-deltas])))
      (is (identical? (:steps plan) (get-in both [:db-after :plans :staff :steps])))
      (is (= {[1 "Ada"] -1 [1 "Amy"] 1} (get-in both [:view-changes :staff])))
      (is (= #{[1 "Amy"]} (d/q staff (:db-after both)) (d/view (:db-after both) :staff)))
      (is (= #{[1 "Ada"]} (d/view before :staff))))))

(deftest empty-output-still-retains-new-left-input
  (let [before (sample)
        waiting (d/db-with before [{:db/id 3 :dept :eng :pay 125}])
        ready (d/db-with waiting [{:db/id 3 :name "Sam"}])]
    (is (identical? (d/view before :staff) (d/view waiting :staff)))
    (is (= #{[1 "Ada"] [3 "Sam"]} (d/view ready :staff) (d/q staff ready)))
    (is (= #{[1 "Ada"]} (d/view (d/db-with before [{:db/id 3 :name "Sam"}]) :staff)))))
