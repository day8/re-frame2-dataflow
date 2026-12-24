(ns example.smoke
  (:require [example.team :as team]
            [re-frame.core :as rf]
            [re-frame.substrate.plain-atom :as plain]
            [re-frame2.dataflow :as d]))

(defn- check [ok message]
  (when-not ok
    (throw (ex-info message {}))))

(defn- exercise! [frame]
  (let [opts     {:frame frame}
        snapshot #(get-in (rf/app-db-value frame) [::team/team :current])
        pay!     #(rf/dispatch-sync [::team/pay {:id 101 :salary %}] opts)
        members  (rf/subscribe [::team/members] opts)]
    (try
      (let [initial (snapshot)]
        (check (= #{[102 "Eli"]} @members) "Unexpected initial team")
        (pay! 100000)
        (let [qualified (snapshot)
              both @members]
          (check (= #{[101 "Maya"] [102 "Eli"]} both) "Employee should join")
          (check (= 2 (rf/subscribe-once [::team/headcount] opts)) "Wrong count")
          (pay! 110000)
          (check (= 110000 (:salary (d/pull (snapshot) [:salary] 101))) "Pay did not change")
          (check (identical? both (d/view (snapshot) :seniors)) "Database should reuse the result")
          (check (identical? both @members) "Unchanged rows should keep identity")
          (let [raised (snapshot)]
            (pay! 110000)
            (check (identical? raised (snapshot)) "Duplicate edit should reuse the snapshot")
            (rf/dispatch-sync [::team/undo] opts)
            (check (identical? qualified (snapshot)) "Undo should restore the exact snapshot")
            (pay! 98000)
            (check (= #{[102 "Eli"]} @members) "Employee should leave")
            (check (= 99000 (:salary (d/pull initial [:salary] 101))) "Parent snapshot changed")
            (check (= 110000 (:salary (d/pull raised [:salary] 101))) "Sibling salary changed")
            (check (identical? both (d/view raised :seniors)) "Sibling view changed"))))
      (finally
        (rf/unsubscribe members)))))

(defn main []
  (rf/init! plain/adapter)
  (let [frame (rf/make-frame {:initial-events [[::team/start]]})]
    (try
      (exercise! frame)
      (println "PASS re-frame2 subscriptions, snapshot identity, undo and branching")
      (finally
        (rf/destroy-frame! frame)))))
