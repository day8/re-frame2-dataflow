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
        state    #(rf/app-db-value frame)
        snapshot #(get-in (state) [::team/team :current])
        edit!    #(rf/dispatch-sync [::team/pay {:edits %}] opts)
        pay!     #(edit! [[101 %]])
        members  (rf/subscribe [::team/members] opts)
        total    (rf/subscribe [::team/headcount] opts)
        eli      #{[102 "Eli"]}]
    (try
      (let [initial (snapshot)]
        (check (and (= eli @members) (= 1 @total)) "Unexpected initial team")
        (pay! 100000)
        (let [qualified (snapshot)
              both @members]
          (check (= #{[101 "Maya"] [102 "Eli"]} both) "Employee should join")
          (check (= 2 @total) "Wrong count")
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
            (check (and (= eli @members) (= 1 @total)) "Employee should leave")
            (let [branch (::team/team (state))
                  visible @members]
              (edit! [[101 150000] [102 "invalid"]])
              (check (= :invalid-salary (::team/error (state))) "Expected rejected batch")
              (check (identical? branch (::team/team (state))) "Rejected batch consumed undo")
              (check (= 98000 (:salary (d/pull (snapshot) [:salary] 101))) "Partial write")
              (check (and (identical? visible @members) (= 1 @total)) "Rejected batch changed UI"))
            (rf/dispatch-sync [::team/undo] opts)
            (check (identical? qualified (snapshot)) "Undo lost after failed edit")
            (doseq [salary (take 24 (cycle [90000 95000 100000 120000]))]
              (let [previous @members
                    expected (if (< salary 100000) eli both)]
                (pay! salary)
                (check (nil? (::team/error (state))) "Stale validation error")
                (check (= expected @members) "Stale membership")
                (check (= (count expected) @total) "Stale downstream count")
                (when (= previous expected)
                  (check (identical? previous @members) "Result identity changed"))))
            (check (= 99000 (:salary (d/pull initial [:salary] 101))) "Parent snapshot changed")
            (check (= 110000 (:salary (d/pull raised [:salary] 101))) "Sibling salary changed")
            (check (identical? both (d/view raised :seniors)) "Sibling view changed"))))
      (finally
        (rf/unsubscribe total)
        (rf/unsubscribe members)))))

(defn main []
  (rf/init! plain/adapter)
  (let [frame (rf/make-frame {:initial-events [[::team/start]]})]
    (try
      (exercise! frame)
      (println "PASS re-frame2 subscriptions, snapshot identity, undo, branching and failed transactions")
      (finally
        (rf/destroy-frame! frame)))))
