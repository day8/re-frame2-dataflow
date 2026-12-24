(ns re-frame2.dataflow.transition
  "Short-lived handoff from committed snapshots to external query plans.
   No state here participates in snapshot equality or serialisation.")

;; Only active readers retain deltas. A mailbox holds no snapshots or plans.
;; Parent and child identities are weak keys. Descendants can forward a
;; mailbox handle, which is emptied synchronously on the final release.
(defonce ^:private observed (js/WeakMap.))
(defonce ^:private pending (js/WeakMap.))
(def ^:private max-batches 8)
(def ^:private max-edits 256)

(defn observed? [db]
  (or (.has observed db) (boolean (some deref (.get pending db)))))

(defn observe! [db]
  (if-let [entry (.get observed db)]
    (vswap! (:readers entry) inc)
    (.set observed db {:readers (volatile! 1) :mailbox (volatile! (js/WeakMap.))}))
  nil)

(defn release! [db]
  (when-let [{:keys [readers mailbox]} (.get observed db)]
    (when (zero? (vswap! readers dec))
      (vreset! mailbox nil)
      (.delete observed db)))
  nil)

(defn- net-change [prior changes]
  (reduce-kv
   (fn [out source edits]
     (if-let [rows (get out source)]
       (let [net (reduce-kv (fn [m row w]
                              (let [n (+ w (get m row 0))]
                                (if (zero? n) (dissoc m row) (assoc m row n))))
                            rows edits)]
         (if (seq net) (assoc out source net) (dissoc out source)))
       (assoc out source edits)))
   prior changes))

(defn- forward [handles mailbox parent child changes size]
  (if-let [targets @mailbox]
    (let [prior (.get targets parent)
          total (+ size (get prior :size 0))]
      ;; A direct child always gets its complete delta. A longer handoff is
      ;; optional and bounded. Consolidate only if a reader actually uses it.
      (if (and prior (> total max-edits))
        handles
        (let [batches (conj (get prior :batches []) changes)]
          (.set targets child {:batches batches :size total
                               :net (when prior (delay (reduce net-change batches)))})
          (if (and (< (count batches) max-batches) (< total max-edits))
            (conj handles mailbox)
            handles))))
    handles))

(defn record! [parent child changes]
  ;; No user callbacks or plan maintenance on speculative branches.
  (let [direct (:mailbox (.get observed parent))
        routes (.get pending parent)]
    (when (or direct routes)
      (let [size (reduce-kv (fn [n _ rows] (+ n (count rows))) 0 changes)
            handles (reduce #(forward %1 %2 parent child changes size)
                            (if direct (forward [] direct parent child changes size) []) routes)]
        (when (seq handles) (.set pending child handles)))))
  nil)

(defn handoff [parent child]
  (when-let [mailbox (:mailbox (.get observed parent))]
    (when-let [{:keys [batches net]} (.get @mailbox child)]
      {:changes (if net @net (first batches)) :span (count batches)})))

(defn between [parent child] (:changes (handoff parent child)))
