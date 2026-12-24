(ns re-frame2.dataflow.transition
  "Short-lived handoff from committed snapshots to external query plans.
   No state here participates in snapshot equality or serialisation.")

;; One mailbox per *observed* snapshot, shared even if several frames read it.
;; Neither the parent nor its possible successors are held by these keys.
;; The values contain only net changes, never subscribers, plans or parents.
(defonce ^:private observed (js/WeakMap.))

(defn observed? [db] (.has observed db))

(defn observe! [db]
  (if-let [entry (.get observed db)]
    (vswap! (:readers entry) inc)
    (.set observed db {:readers (volatile! 1) :children (js/WeakMap.)}))
  nil)

(defn release! [db]
  (when-let [entry (.get observed db)]
    (when (zero? (vswap! (:readers entry) dec))
      (.delete observed db)))
  nil)

(defn record! [parent child changes]
  ;; No callbacks during a transaction. A speculative branch costs no query
  ;; work unless a live reader subsequently observes that exact child.
  (when-let [entry (.get observed parent)]
    (.set (:children entry) child changes))
  nil)

(defn between [parent child]
  (when-let [entry (.get observed parent)]
    (.get (:children entry) child)))
