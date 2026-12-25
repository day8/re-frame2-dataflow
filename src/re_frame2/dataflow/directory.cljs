(ns re-frame2.dataflow.directory
  "Persistent entity-to-field-set pages. One immutable token per page
   keeps the writable arrays private, including in old snapshots.")

;; One page spans 512 consecutive IDs, independently of EV block splits.
;; Below 32 occupied slots keep a map instead of allocating 512 codes.
(def ^:private sparse-cutoff 32)
(defn- page-id [e] (unsigned-bit-shift-right (dec e) 9))
(defn- slot [e] (bit-and (dec e) 511))
(defonce ^:private data (js/WeakMap.))

(defn- freeze [page]
  (let [token (js-obj)]
    (hash token)
    (.set data token page)
    (js/Object.freeze token)))

(defn- page [token]
  ;; Small pages are themselves immutable. Dense buffers need an opaque key.
  (if (map? token) token (.get data token)))

(defn- read-page [p i]
  (when p
    (if (array? p)
      (let [book (aget p 0) rows (aget p 1)]
        (if book (aget book (if rows (aget rows i) 1)) (aget rows i)))
      (get p i))))

(defn- sparse [s]
  (let [out (volatile! (transient {}))]
    (.forEach s (fn [v i] (vswap! out assoc! i v)))
    (persistent! @out)))

(defn- expand [s]
  (let [a (js/Array. 512)]
    (.forEach s (fn [v i] (aset a i v)))
    a))

;; Code zero means absent. Full uniform pages omit codes. Use direct
;; references if the local palette would need more than eight bits.
(defn- seal [rows]
  (let [seen (js/Map.) book (array nil) codes (js/Uint8Array. 512)]
    (loop [i 0 filled 0]
      (cond
        (> (.-size seen) 255) (freeze #js [nil rows])
        (== i 512)
        (cond
          (zero? filled) nil
          (< filled sparse-cutoff)
          (loop [j 0 out (transient {})]
            (if (== j 512) (persistent! out)
                (let [v (aget rows j)]
                  (recur (inc j) (if v (assoc! out j v) out)))))
          :else (freeze #js [book (when-not (and (== filled 512) (== 1 (.-size seen))) codes)
                             filled]))
        :else
        (if-let [fields (aget rows i)]
          (let [code (or (.get seen fields)
                         (let [k (dec (.push book fields))] (.set seen fields k) k))]
            (aset codes i code)
            (recur (inc i) (inc filled)))
          (recur (inc i) filled))))))

(defn- replace-at [p i v]
  ;; Keep a book only if all its entries are live. Returning nil asks the
  ;; caller to repack, including when a page becomes sparse.
  (let [book (aget p 0) rows (aget p 1)]
    (if book
      (let [code (.indexOf book v)
            old (if rows (aget rows i) 1)
            n (+ (aget p 2) (if (zero? old) 1 0) (if v 0 -1))]
        (when (and (>= n sparse-cutoff) (or (not (neg? code)) (< (alength book) 256)))
          (let [updated (if rows (.slice rows) (.fill (js/Uint8Array. 512) 1))]
            (aset updated i (if (neg? code) (alength book) code))
            (when (or (zero? old) (>= (.indexOf updated old) 0))
              (let [next-book (if (neg? code) (let [b (.slice book)] (.push b v) b) book)]
                (freeze #js [next-book (when-not (and (== n 512) (== 2 (alength next-book)))
                                         updated) n]))))))
      (when v
        (let [a (.slice rows)] (aset a i v) (freeze #js [nil a]))))))

(defn- patch-page [p edits]
  ;; Edits are grouped by page. A single sparse outlier never needs an
  ;; array spanning its distance from the last dense entity.
  (if (array? p)
    (or (when (== 1 (.-size edits))
          (let [i (.-value (.next (.keys edits)))] (replace-at p i (.get edits i))))
        (let [a (js/Array. 512)]
          (dotimes [i 512] (aset a i (read-page p i)))
          (.forEach edits (fn [v i] (aset a i v)))
          (seal a)))
    (let [s (volatile! (or p {}))]
      (.forEach edits (fn [v i] (if v (vswap! s assoc i v) (vswap! s dissoc i))))
      (cond (empty? @s) nil
            (< (count @s) sparse-cutoff) @s
            :else (seal (reduce-kv (fn [a i v] (aset a i v) a) (js/Array. 512) @s))))))

(defn- entries [pages]
  (mapcat (fn [[k token]]
            (let [p (page token)]
              (keep (fn [i] (when-let [v (read-page p i)]
                              (MapEntry. (+ (* k 512) i 1) v nil)))
                    (if (array? p) (range 512) (keys p))))) pages))

(deftype ^:private Directory [pages n]
  ICounted
  (-count [_] n)
  ILookup
  (-lookup [_ e]
    (when (and (js/Number.isInteger e) (<= 1 e 4294967295))
      (read-page (page (get pages (page-id e))) (slot e))))
  (-lookup [this e absent] (or (-lookup this e) absent))
  ;; General map edits can introduce arbitrary keys or values. Internal
  ;; updates always go through patch with validated IDs and canonical sets.
  IAssociative
  (-contains-key? [this k] (some? (-lookup this k)))
  (-assoc [this e v] (assoc (into {} this) e v))
  IMap
  (-dissoc [this e] (dissoc (into {} this) e))
  ICollection
  (-conj [this entry] (conj (into {} this) entry))
  IEmptyableCollection
  (-empty [_] {})
  ISeqable
  (-seq [_] (when (pos? n) (seq (entries pages))))
  IKVReduce
  (-kv-reduce [_ f init]
    (reduce-kv
     (fn [acc k token]
       (let [p (page token) base (inc (* k 512))]
         (if (array? p)
           (loop [i 0 acc acc]
             (if (or (== i 512) (reduced? acc)) acc
                 (let [v (read-page p i)]
                   (recur (inc i) (if v (f acc (+ base i) v) acc)))))
           (loop [xs (seq p) acc acc]
             (if (or (nil? xs) (reduced? acc)) acc
                 (let [[i v] (first xs)]
                   (recur (next xs) (f acc (+ base i) v))))))))
     init pages))
  IEquiv
  (-equiv [this other] (equiv-map this other))
  IHash
  (-hash [this] (hash-unordered-coll this)))

(defn- group! [pages k]
  (or (.get pages k) (let [p (js/Map.)] (.set pages k p) p)))

(defn patch
  "Publish at most one change per entity for an attribute. nil removes an ID."
  [directory changes]
  (cond
    (zero? (.-size changes)) directory
    (instance? Directory directory)
    (let [^Directory dir directory
          pages (volatile! (.-pages dir)) n (volatile! (.-n dir)) groups (js/Map.)]
      (.forEach changes
                (fn [fields e]
                  (when-not (contains? dir e) (vswap! n inc))
                  (when-not fields (vswap! n dec))
                  (.set (group! groups (page-id e)) (slot e) fields)))
      (.forEach groups
                (fn [edits k]
                  (let [t (patch-page (page (get @pages k)) edits)]
                    (if t (vswap! pages assoc k t) (vswap! pages dissoc k)))))
      (Directory. @pages @n))
    :else
    (let [out (volatile! directory)]
      (.forEach changes (fn [v e] (if v (vswap! out assoc e v) (vswap! out dissoc e))))
      @out)))

(defn extend-page! [pages e empty-fields extended a]
  (let [k (page-id e) i (slot e)
        p (group! pages k) dense? (array? p)
        old (or (if dense? (aget p i) (.get p i)) empty-fields)
        fields (or (.get extended old) (let [s (conj old a)] (.set extended old s) s))]
    (if dense? (aset p i fields)
        (do (.set p i fields)
            (when (== (.-size p) sparse-cutoff) (.set pages k (expand p)))))))

(defn finish [pages]
  (let [n (volatile! 0) packed (volatile! (transient {})) dense (volatile! 0)]
    (.forEach pages (fn [p] (when (array? p) (vswap! dense inc))))
    (if (< (* 2 @dense) (.-size pages))
      (do (.forEach pages (fn [p k]
                            (.forEach p (fn [fields i]
                                          (vswap! packed assoc! (+ (* k 512) i 1) fields)))))
          (persistent! @packed))
      (do
        (.forEach pages
                  (fn [p k]
                    (.forEach p (fn [_] (vswap! n inc)))
                    (vswap! packed assoc! k (if (array? p) (seal p) (sparse p)))))
        (Directory. (persistent! @packed) @n)))))
