(ns example.lifecycle
  "Verify live query ownership against the real re-frame2 cache and plain-atom adapter."
  (:require [example.team :as team]
            [re-frame.core :as rf]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.live :as live]
            [re-frame2.dataflow.transition :as transition]))

(defn check [ok message]
  (when-not ok
    (throw (ex-info message {}))))

(defn with-team! [run!]
  (let [frame (rf/make-frame {:initial-events [[::team/start]]})]
    (try (run! frame)
         (finally (rf/destroy-frame! frame)))))

(defn- current [frame]
  (get-in (rf/app-db-value frame) [::team/team :current]))

(defn- pay! [frame salary]
  (rf/dispatch-sync [::team/pay {:edits [[101 salary]]}] {:frame frame}))

;; This internal diagnostic probes a fresh child. A stale reader would cause
;; even a transaction *after* disposal to leave a handoff for that child.
(defn- observed? [db]
  (let [child (d/db-with db [[:db/add 777 :salary 1]])]
    (some? (transition/between db child))))

(def ^:private eli #{[102 "Eli"]})
(def ^:private both (conj eli [101 "Maya"]))

(defn- watch! [frame members]
  (let [events (atom [])]
    (add-watch members ::changes (fn [_ _ old new] (swap! events conj [old new])))
    (try
      (pay! frame 100000)
      (pay! frame 110000)
      ;; No dereference between dispatch and these checks.
      (check (= 2 (:advances (live/status members))) "Watch did not advance the plan")
      (check (= [[eli both]] @events) "Watch should report only the membership change")
      (finally (remove-watch members ::changes)))
    (pay! frame 95000)
    (pay! frame 96000)
    (check (= [[eli both]] @events) "Removed watch fired")
    (check (= eli @members) "Stale result after skipping an intermediate snapshot")
    (check (= 1 (:builds (live/status members))) "Small gap should reuse the old plan")
    (check (= 2 (:last-batches (live/status members))) "Expected one consolidated update")
    (doseq [salary (range 100000 100009)] (pay! frame salary))
    (check (= both @members) "Wrong answer after falling behind")
    (check (= 2 (:builds (live/status members))) "An expired handoff needs a fresh build")))

(defn- ownership! [frame]
  (let [opts {:frame frame}
        initial (rf/app-db-value frame)
        db (current frame)
        members [::team/members]]
    (check (= eli (rf/compute-sub members initial)) "Incorrect pure read")
    (check (= 1 (rf/subscribe-once [::team/headcount] opts)) "Incorrect one-shot read")
    (check (not (observed? db)) "A one-shot read retained a reader")
    (let [a (rf/subscribe members opts)
          b (rf/subscribe members opts)]
      (check (identical? a b) "Same frame and query should share a reaction")
      (check (= eli @a) "Unexpected initial result")
      (check (identical? initial (rf/app-db-value frame)) "Subscription wrote to app-db")
      (check (empty? (:definitions (d/snapshot db))) "Subscription installed a durable view")
      (rf/unsubscribe a)
      (check (and (live/status b) (observed? db)) "First unsubscribe disposed the shared plan")
      (watch! frame b)
      (check (not (observed? db)) "Plan retained its old snapshot")
      (rf/unsubscribe b)
      (check (nil? (live/status b)) "Last unsubscribe left the plan alive")
      (check (not (observed? (current frame))) "Last unsubscribe retained a reader")
      ;; Move Maya back below the threshold while there are no subscribers.
      ;; A new plan must reflect the edit even though nobody observed it.
      (pay! frame 96000)
      (let [fresh (rf/subscribe members opts)
            total (rf/subscribe [::team/headcount] opts)]
        (check (and (not (identical? fresh b)) (= 1 @total)
                    (= 1 (:builds (live/status fresh)))) "Reacquisition needs a fresh plan")
        (rf/unsubscribe fresh)
        (check (some? (live/status fresh)) "Dependent subscription lost its input")
        (pay! frame 105000)
        (check (= 2 @total) "Dependent subscription stopped advancing")
        (rf/unsubscribe total)
        (check (nil? (live/status fresh)) "Dependent release retained its input")
        (check (not (observed? (current frame))) "Dependent release retained a reader")))))

(defn- isolation! [frame]
  (let [subscribe #(rf/subscribe [::team/earners %2] {:frame %1})
        low (subscribe frame 100000)
        high (subscribe frame 110000)]
    (try
      (check (and (not (identical? low high)) (= #{[102]} @low @high))
             "Different arguments shared a plan")
      (let [[stale db]
            (with-team!
              (fn [other]
                (let [peer (subscribe other 100000)]
                  (check (not (identical? low peer)) "Frames shared a reaction")
                  (pay! frame 105000)
                  (check (= #{[101] [102]} @low) "Lower threshold missed a match")
                  (check (= #{[102]} @high @peer) "One edit leaked into another query or frame")
                  [peer (current other)])))]
        (check (nil? (live/status stale)) "Destroying a frame retained its plan")
        (check (not (observed? db)) "Destroying a frame retained a reader")
        (pay! frame 115000)
        (check (= #{[101] [102]} @high) "Destroying another frame affected this one"))
      (finally
        (rf/unsubscribe low)
        (rf/unsubscribe high)))))

(rf/reg-sub ::at-salary
  {:sensitive [[]]}
  (live/query [::team/team :current]
              '[:find ?e :in $ ?amount :where [?e :salary ?amount]]))

(defn- shared-index! [frame]
  (let [opts {:frame frame}
        a (rf/subscribe [::at-salary 99000] opts)
        b (rf/subscribe [::at-salary 120000] opts)
        users #(get-in (live/status %) [:indexes 0 :readers])]
    (check (= #{[101]} @a) "Wrong starting salary")
    (check (= #{[102]} @b) "Second query borrowed the first answer")
    (check (= 2 (users a) (users b)) "Queries built duplicate indexes")
    (pay! frame 120000)
    (check (= #{} @a) "Old salary still present")
    (check (= 1 (users a) (users b)) "Different snapshots shared a changed index")
    (check (= #{[101] [102]} @b) "New salary missing")
    (check (= 2 (users a) (users b)) "Updated indexes should be shared")
    (rf/unsubscribe b)
    (check (= 1 (users a)) "Index was not released by the second query")
    (rf/unsubscribe a)
    (check (nil? (live/status a)) "Final reaction survived unsubscribe")))

(defn run-checks! []
  (with-team! ownership!)
  (with-team! shared-index!)
  (with-team! isolation!))
