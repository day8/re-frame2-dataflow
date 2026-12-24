(ns re-frame2.dataflow.live-test
  "Exercise the adapter contract. The integration suite uses real frames."
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.live :as live]
            [re-frame2.dataflow.transition :as transition]))

(defn- reaction [compute]
  (let [close (volatile! nil)
        base {:make-derived-value (fn [_ f] (fn [x] (f x)))
              :add-on-dispose! (fn [_ f] (vreset! close f))
              :dispose! (fn [_] (@close))}
        adapter (live/adapter base)]
    (is (identical? adapter (live/adapter base)))
    (is (identical? adapter (live/adapter adapter)))
    [((:make-derived-value adapter) [:state] compute) #(@close)]))

(defn- example []
  (-> (d/empty-db {:team {:type :string} :salary {:type :int} :other {:type :boolean}})
      (d/db-with [{:db/id 1 :team "A" :salary 20}
                  {:db/id 2 :team "A" :salary 40}
                  {:db/id 3 :team "B" :salary 50}])
      (d/derive :bonus {:type :double}
                '[:find ?e ?b :where [?e :salary ?s] [(/ ?s 10) ?b]])
      (d/materialise :eligible
                     '[:find ?e ?t :where [?e :bonus ?b] [(>= ?b 4)] [?e :team ?t]])))

(deftest live-private-indexes-and-durable-sources
  (let [db (example)]
    (doseq [query ['[:find ?e ?peer :where [?e :team ?t] [?peer :team ?t] [(not= ?e ?peer)]]
                   '[:find ?e ?peer :where [?e :team ?t] [(:view :eligible) ?peer ?t]]
                   '[:find ?t (sum ?b) :with ?e :where [?e :team ?t] [?e :bonus ?b]]
                   '[:find ?t (count ?e) :where [?e :team ?t]]]]
      (let [handler (live/query [] query)
            [read! close!] (reaction #(handler % [:lookup]))
            initial (read! db)
            skipped (d/db-with db [{:db/id 1 :other true}])]
        (is (= initial (d/q query db)))
        (is (identical? initial (read! skipped)))
        (is (= 1 (:skips (live/status read!))))
        (let [last-db (reduce (fn [before tx]
                                (let [child (d/db-with before tx)]
                                  (is (= (d/q query child) (read! child)))
                                  child))
                              skipped
                              [[{:db/id 1 :team "B" :salary 45} {:db/id 2 :team "C"}]
                               [[:db/retractEntity 3] [:db/add 2 :team "B"]]
                               [{:db/id 1 :salary 25 :team "A"}]])]
          (is (= 3 (:advances (live/status read!))))
          (let [answer (read! last-db)]
            (is (identical? answer (read! (d/restore (d/snapshot last-db)))))
            (is (= 2 (:builds (live/status read!)))))
          (is (= #{} (read! nil)))
          (is (nil? (live/status read!)))
          (is (= initial (read! db)))
          (close!)
          (is (nil? (live/status read!)))
          (is (= initial (read! db)))
          (is (nil? (transition/between db (d/db-with db [{:db/id 1 :other true}])))))))))

(deftest nested-computations-never-borrow-another-answer
  (let [names (live/query [] '[:find ?t :where [?e :team ?t]])
        above (live/query [] '[:find ?e :in $ ?n :where [?e :salary ?s] [(> ?s ?n)]])
        [read! close!] (reaction (fn [db] [(above db [:above 30]) (above db [:above 45])
                                           (names db [:names])]))
        db (example)]
    (is (= [#{[2] [3]} #{[3]} #{["A"] ["B"]}] (read! db)))
    (is (= [#{[1] [2] [3]} #{[1] [3]} #{["A"] ["B"]}]
           (read! (d/db-with db [{:db/id 1 :salary 60}]))))
    (close!)))

(deftest failed-update-releases-the-previous-snapshot
  (let [handler (live/query [] '[:find ?ratio :where [?e :salary ?s] [(/ 1 ?s) ?ratio]])
        [read! close!] (reaction #(handler % [:ratio]))
        db (example)
        answer (read! db)
        broken (d/db-with db [{:db/id 1 :salary 0}])]
    (is (thrown? js/Error (read! broken)))
    (is (nil? (live/status read!)))
    (is (nil? (transition/between db broken)))
    (is (= answer (read! db)))
    (close!)))
