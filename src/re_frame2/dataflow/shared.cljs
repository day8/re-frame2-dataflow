(ns re-frame2.dataflow.shared
  "Share immutable right-side indexes for as long as live plans need them.")

;; A table or named relation is the unit of identity. Editing another column
;; can leave this value identical across frames, snapshots and branches.
;; Entries hold no reference to readers, parent snapshots or results.
(defonce ^:private indexes (js/WeakMap.))

(defn- relation [db source]
  (or (get-in db [:tables source]) (get-in db [:views source])))

(defn- entry [db source cols]
  (get (.get indexes (relation db source)) [source cols]))

(defn lookup [db]
  (fn [source cols]
    (or (get-in db [:arrangements source cols])
        (:index (entry db source cols)))))

(defn retain! [db arrangements]
  ;; A slow reader can skip a change and its reversal. Its old index is
  ;; then logically correct but a faster reader may already own a copy
  ;; for this version. Keep just one object after the readers converge.
  (reduce-kv
   (fn [result source by-key]
     (let [value (relation db source)]
       (reduce-kv
        (fn [m cols index]
          (let [path [source cols]
                bucket (.get indexes value)
                canonical
                (or (get-in (:arrangements db) path)
                    (if-let [item (get bucket path)]
                      (do (vswap! (:readers item) inc) (:index item))
                      (do (.set indexes value (assoc bucket path {:index index :readers (volatile! 1)}))
                          index)))]
            (if (identical? canonical index) m (assoc-in m path canonical))))
        result by-key)))
   arrangements arrangements))

(defn release! [db arrangements]
  (doseq [[source by-key] arrangements
          [cols _] by-key
          :when (nil? (get-in db [:arrangements source cols]))]
    (let [value (relation db source)
          bucket (.get indexes value)
          path [source cols]]
      (when (zero? (vswap! (:readers (get bucket path)) dec))
        (if (= 1 (count bucket))
          (.delete indexes value)
          (.set indexes value (dissoc bucket path)))))))

(defn describe [db arrangements]
  (vec (for [[source by-key] arrangements
             [cols index] by-key]
         (if (get-in db [:arrangements source cols])
           {:owner :database :keys (count index)}
           {:owner :live :keys (count index) :readers @(:readers (entry db source cols))}))))
