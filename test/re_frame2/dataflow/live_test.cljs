(ns re-frame2.dataflow.live-test
  "Exercise the adapter contract. The integration suite uses real frames."
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.live :as live]
            [re-frame2.dataflow.shared :as shared]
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

(deftest live-indexes-and-durable-sources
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

(deftest warn-once-for-unmanaged-queries-in-debug-builds
  (let [handler (live/query [] '[:find ?e :where [?e :team "B"]])
        [read! close!] (reaction #(handler % [:team]))
        db (example)
        calls (volatile! [])
        prior (.-warn js/console)]
    (try
      (set! (.-warn js/console) (fn [msg] (vswap! calls conj msg)))
      (is (= #{} (handler nil [:team])))
      (is (= #{[3]} (read! db)))
      (is (empty? @calls))
      (dotimes [_ 2] (is (= #{[3]} (handler db [:team]))))
      (if ^boolean goog.DEBUG
        (do (is (= 1 (count @calls))) (is (re-find #"live/adapter" (first @calls))))
        (is (empty? @calls)))
      (finally (set! (.-warn js/console) prior) (close!)))))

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

(def ^:private by-team '[:find ?e :in $ ?t :where [?e :team ?t]])

(defn- on-team [t]
  (let [handler (live/query [] by-team)]
    (reaction #(handler % [:team t]))))

(defn- readers [r] (get-in (live/status r) [:indexes 0 :readers]))
(defn- team-index [db] ((shared/lookup db) :team [1]))

(deftest shared-by-relation-and-key-until-final-release
  (let [db (example)
        [a close-a!] (on-team "A")
        [b close-b!] (on-team "B")]
    (is (= #{[1] [2]} (a db)))
    (let [first-index (team-index db)
          sibling (d/db-with db [{:db/id 2 :other true}])]
      (is (= #{[3]} (b sibling)))
      (is (identical? first-index (team-index sibling)))
      (is (= 2 (readers a) (readers b)))
      (let [left (d/db-with db [{:db/id 1 :team "B"}])
            right (d/db-with sibling [{:db/id 3 :team "A"}])]
        (is (= #{[2]} (a left)))
        (is (= 1 (readers a) (readers b)))
        (is (= #{} (b right)))
        (is (nil? (team-index db)))
        (is (not (identical? (team-index right) (team-index left))))
        (is (= #{[1] [3]} (b left)))
        (is (nil? (team-index right)))
        (is (= 2 (readers a)))
        (close-b!)
        (is (= 1 (readers a)))
        (close-a!)
        (is (nil? (team-index left)))))))

(deftest durable-and-explicit-indexes-do-not-need-a-private-copy
  (let [db (d/materialise (example) :a by-team "A")
        [read! close!] (on-team "B")
        child (do (is (= #{[3]} (read! db)))
                  (d/db-with db [{:db/id 2 :team "B"}]))]
    (is (= #{[2] [3]} (read! child)))
    (is (= [{:owner :database :keys 2}] (:indexes (live/status read!))))
    (is (= #{[1]} (d/view child :a)))
    (let [detached (d/drop-view child :a)]
      (is (= #{[2] [3]} (read! detached)))
      (is (= 1 (readers read!)))
      (close!)
      (is (nil? (team-index detached)))
      (is (some? (team-index child)))))
  (let [db (d/empty-db {:team {:type :string :index? true}})
        [read! close!] (on-team "A")]
    (is (= #{} (read! db)))
    (is (= [] (:indexes (live/status read!))))
    (close!)))

(deftest different-keys-on-one-named-relation
  (let [db (example)
        team (live/query [] '[:find ?e :in $ ?t :where [(:view :eligible) ?e ?t]])
        person (live/query [] '[:find ?t :in $ ?e :where [(:view :eligible) ?e ?t]])
        [a close-a!] (reaction #(team % [:q "A"]))
        [b close-b!] (reaction #(person % [:p 3]))]
    (is (= #{[2]} (a db)))
    (is (= #{["B"]} (b db)))
    (is (= 1 (readers a) (readers b)))
    (close-a!)
    (is (nil? ((shared/lookup db) :eligible [1])))
    (is (some? ((shared/lookup db) :eligible [0])))
    (close-b!)
    (is (nil? ((shared/lookup db) :eligible [0])))))

(deftest failed-activation-does-not-acquire-an-index
  (let [db (example)
        handler (live/query [] '[:find ?x :in $ ?t :where [?e :team ?t] [(/ ?e 0) ?x]])
        [read! close!] (reaction #(handler % [:fail "A"]))]
    (is (thrown? js/Error (read! db)))
    (is (nil? (team-index db)))
    (is (nil? (live/status read!)))
    (close!)))

(deftest catch-up-is-bounded-and-branch-local
  (let [db (example)
        [a close-a!] (on-team "A")
        [b close-b!] (on-team "B")
        initial (a db)]
    (is (= #{[3]} (b db)))
    (let [child (d/db-with db [{:db/id 1 :team "B"}])
          _ (is (= #{[1] [3]} (b child)))
          reverted (d/db-with child [{:db/id 1 :team "A"}])
          fork (d/db-with child [{:db/id 2 :team "B"}])]
      (is (= {} (transition/between db reverted)))
      (is (identical? initial (a reverted)))
      (is (= 2 (:last-batches (live/status a))))
      (is (= 1 (:skips (live/status a))))
      (is (= #{[1] [2] [3]} (b fork)))
      (is (= 1 (:last-batches (live/status b))))
      (is (= #{} (a fork)))
      (is (= 2 (:builds (live/status a))))
      (is (= 2 (readers b)))
      (let [versions (vec (reductions (fn [d i] (d/db-with d [{:db/id 1 :team (str i)}]))
                                      fork (range 9)))]
        (is (= #{} (a (versions 8))))
        (is (= 8 (:last-batches (live/status a))))
        (is (= #{[2] [3]} (b (versions 9))))
        (is (= 2 (:builds (live/status b))))
        (is (nil? (transition/between fork (versions 8))))))
    (close-a!)
    (close-b!)))

(deftest skipped-updates-cross-empty-state-and-honour-the-edit-budget
  (let [db (d/db-with (d/empty-db {:team {:type :string}}) [{:db/id 1 :team "A"}])
        [a close!] (on-team "A")]
    (is (= #{[1]} (a db)))
    (let [cleared (d/db-with db [[:db/retractEntity 1]])
          added (d/db-with cleared [{:db/id 2 :team "A"}])]
      (is (= #{[2]} (a added)))
      (is (= 2 (:last-batches (live/status a))))
      (let [large (d/db-with added (mapv #(hash-map :db/id % :team "A") (range 3 260)))
            last-db (d/db-with large [[:db/retractEntity 3]])]
        (is (some? (transition/between added large)))
        (is (nil? (transition/between added last-db)))
        (is (= (d/q by-team last-db "A") (a last-db)))
        (is (= 2 (:builds (live/status a))))
        (close!)
        (is (not (transition/observed? last-db)))))))

(deftest staggered-readers-of-a-changing-named-view
  ;; A shared right-side lookup has different left bindings in each plan.
  ;; Compare skipped batches and branched history against fresh evaluations.
  (let [q '[:find ?e ?peer :in $ ?minimum
            :where [?e :salary ?s] [(>= ?s ?minimum)] [?e :team ?t]
                   [(:view :eligible) ?peer ?t] [(not= ?e ?peer)]]
        handler (live/query [] q)
        [fast release-fast!] (reaction #(handler % [:eligible 20]))
        [slow release-slow!] (reaction #(handler % [:eligible 40]))
        start (example)]
    (is (= (d/q q start 20) (fast start)))
    (is (= (d/q q start 40) (slow start)))
    (let [end (reduce
               (fn [parent i]
                 (let [db (if (zero? (mod i 23)) start parent)
                       child (d/db-with db [{:db/id (inc (mod i 7))
                                             :team (if (odd? i) "A" "B")
                                             :salary (+ 10 (mod (* i 13) 47))}])]
                   (is (= (d/q q child 20) (fast child)))
                   (when (zero? (mod i 5))
                     (is (= (d/q q child 40) (slow child)))
                     (is (= 2 (readers slow) (readers fast))))
                   child))
               start (range 101))]
      (is (= 5 (:last-batches (live/status slow))))
      (release-fast!)
      (is (= 1 (readers slow)))
      (release-slow!)
      (is (nil? ((shared/lookup end) :eligible [1]))))))
