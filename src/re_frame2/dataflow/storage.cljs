(ns re-frame2.dataflow.storage
  "Immutable two-column tables. Only validated, effective deltas enter this layer."
  (:require [re-frame2.dataflow.simd :as simd]))

;; A persistent tree maps each block's first E to an opaque identity. Keep the
;; writable buffers out of the returned values, even when inspecting a snapshot.
;; The last snapshot to drop a token also releases its payload for collection.
(defonce ^:private buffers (js/WeakMap.))

(deftype ^:private Block [es vs dictionary])

(defn- block [token] (.get buffers token))
(defn- length [^Block b] (.-length (.-es b)))
(defn- block-bytes [^Block b] (+ (.-byteLength (.-es b)) (.-byteLength (.-vs b))))
(defn- value-at [^Block b i]
  (let [v (aget (.-vs b) i)]
    (if-some [dict (.-dictionary b)] (aget dict v) v)))

(defn- dictionary-column [rows start n]
  (let [dict (array)
        codes (loop [i 0 m (transient {})]
                (if (= i n)
                  (persistent! m)
                  (let [v (nth (aget rows (+ start i)) 1)]
                    (recur (inc i)
                           (if (contains? m v)
                             m
                             (assoc! m v (dec (.push dict v))))))))
        size (.-length dict)
        vs (cond
             (<= size 256) (js/Uint8Array. n)
             (<= size 65536) (js/Uint16Array. n)
             :else (js/Uint32Array. n))]
    (dotimes [i n]
      (aset vs i (get codes (nth (aget rows (+ start i)) 1))))
    [vs dict]))

(defn- value-column [kind rows start n]
  (if (#{:keyword :string :any} kind)
    (dictionary-column rows start n)
    (let [vs (case kind
               :int (js/Int32Array. n)
               :ref (js/Uint32Array. n)
               :boolean (js/Uint8Array. n)
               (:long :double) (js/Float64Array. n))]
      (dotimes [i n]
        (aset vs i (nth (aget rows (+ start i)) 1)))
      [vs (when (= kind :boolean) #js [false true])])))

(defn- add-block [table rows start end]
  (let [n (- end start)
        es (js/Uint32Array. n)
        [vs dict] (value-column (:type table) rows start n)
        b (Block. es vs dict)
        token (js-obj)
        ;; Initialise the identity hash before freezing the token.
        _ (hash token)]
    (js/Object.freeze token)
    (dotimes [i n] (aset es i (nth (aget rows (+ start i)) 0)))
    (.set buffers token b)
    (-> table
        (update :blocks assoc (aget es 0) token)
        (update :rows + n)
        (update :bytes + (block-bytes b)))))

(defn- end-of-block
  "Split overflow roughly in half. Keep all values for an E together, even
   if a single high-fanout entity needs a block larger than the target."
  [rows start capacity]
  (let [n (alength rows)
        remaining (- n start)]
    (if (<= remaining capacity)
      n
      (let [cut (+ start (min capacity (js/Math.ceil (/ remaining 2))))
            e (nth (aget rows cut) 0)
            first-e (loop [i cut]
                      (if (and (> i start) (= e (nth (aget rows (dec i)) 0)))
                        (recur (dec i))
                        i))]
        (if (> first-e start)
          first-e
          (loop [i (inc cut)]
            (if (and (< i n) (= e (nth (aget rows i) 0)))
              (recur (inc i))
              i)))))))

(defn- pack [table rows]
  (.sort rows (fn [x y] (- (nth x 0) (nth y 0))))
  (loop [t table i 0]
    (if (= i (alength rows))
      t
      (let [end (end-of-block rows i (:block-size t))]
        (recur (add-block t rows i end) end)))))

(defn empty-table
  "A persistent table for one attribute. The storage type is fixed for its lifetime."
  [{:keys [type index? block-size] :or {block-size 512}}]
  (when-not (and (js/Number.isSafeInteger block-size) (pos? block-size))
    (throw (ex-info "Expected a positive block size" {:block-size block-size})))
  {:type type :block-size block-size :blocks (sorted-map)
   :rows 0 :bytes 0 :index (when index? {})})

(defn table-info
  "Typed bytes exclude dictionaries, index entries and tree overhead."
  [{:keys [type rows blocks block-size bytes index]}]
  {:type type :rows rows :blocks (count blocks) :block-size block-size
   :bytes bytes :indexed? (some? index)})

(defn retained-info
  "Count each live typed buffer and dictionary once across these tables.
   Dictionary entries count slots, not the storage of the strings themselves."
  [tables]
  (let [seen (js/WeakSet.)
        fresh? (fn [x]
                 (when (and x (not (.has seen x)))
                   (.add seen x)
                   true))
        add-buffer (fn [m a]
                     (let [buf (.-buffer a)]
                       (if (fresh? buf)
                         (-> m (update :bytes + (.-byteLength buf)) (update :buffers inc))
                         m)))
        add-block (fn [m _ token]
                    (if (fresh? token)
                      (let [^Block b (block token)
                            dict (.-dictionary b)]
                        (cond-> (-> m (update :blocks inc)
                                    (add-buffer (.-es b)) (add-buffer (.-vs b)))
                          (fresh? dict) (update :dictionary-entries + (alength dict))))
                      m))]
    (reduce #(reduce-kv add-block %1 (:blocks %2))
            {:bytes 0 :buffers 0 :blocks 0 :dictionary-entries 0} tables)))

(defn shared-blocks
  "Count unchanged blocks for diagnostics, without returning mutable buffers."
  [before after]
  (reduce-kv (fn [n k token]
               (if (identical? token (get (:blocks after) k)) (inc n) n))
             0 (:blocks before)))

(defn- floor-entry [blocks e]
  (first (rsubseq blocks <= e)))

(defn- lower-bound [es e]
  (loop [lo 0 hi (alength es)]
    (if (< lo hi)
      (let [mid (+ lo (unsigned-bit-shift-right (- hi lo) 1))]
        (if (< (aget es mid) e)
          (recur (inc mid) hi)
          (recur lo mid)))
      lo)))

(defn lookup
  "All values for e. One tree search and one binary search locate the run."
  [{:keys [blocks]} e]
  (if-let [[_ token] (floor-entry blocks e)]
    (let [^Block b (block token)
          es (.-es b)]
      (loop [i (lower-bound es e) result #{}]
        (if (and (< i (alength es)) (= (aget es i) e))
          (recur (inc i) (conj result (value-at b i)))
          result)))
    #{}))

(defn- row-at [^Block b i]
  [(aget (.-es b) i) (value-at b i)])

(defn- block-seq [table rows]
  (eduction (mapcat (fn [[_ token]] (rows (block token)))) (:blocks table)))

(defn entries
  "Reducible and seqable [e v] rows in ascending entity order."
  [table]
  (block-seq table
             (fn [b] (eduction (map #(row-at b %)) (range (length b))))))

(defn ids
  "Entity IDs in ascending order, one per entity regardless of cardinality."
  [table]
  (eduction (dedupe)
            (block-seq table
                       (fn [^Block b]
                         (eduction (map #(aget (.-es b) %)) (range (length b)))))))

(def ^:private predicates
  {'= = 'not= not= '< < '> > '<= <= '>= >=})

(defn- matching-offsets [^Block b op k pred typed-int?]
  (if typed-int?
    (simd/select-i32 (.-vs b) op k)
    (let [dict (.-dictionary b)
          coded? (and dict (#{'= 'not=} op))
          k (if coded?
              (loop [i 0]
                (cond
                  (= i (alength dict)) -1
                  (= (aget dict i) k) i
                  :else (recur (inc i))))
              k)
          vs (.-vs b)
          n (length b)]
      (if (and coded? (= op '=) (= k -1))
        (js/Uint32Array. 0)
        (let [out (js/Uint32Array. n)]
          (loop [i 0 j 0]
            (if (= i n)
              (.subarray out 0 j)
              (if (pred (if coded? (aget vs i) (value-at b i)) k)
                (do (aset out j i) (recur (inc i) (inc j)))
                (recur (inc i) j)))))))))

(defn- select-block [b op k pred typed-int?]
  (let [offsets (matching-offsets b op k pred typed-int?)]
    (eduction (map #(row-at b (aget offsets %))) (range (alength offsets)))))

(defn select-ids
  "Return a fresh ascending vector of matching IDs. No pair or binding objects
   are needed when a filter's only output is entity membership."
  [table op k]
  (let [out (js/Uint32Array. (:rows table))
        pred (get predicates op)
        int? (and (= :int (:type table)) (number? k))
        append
        (fn [used [_ token]]
          (let [^Block b (block token)
                es (.-es b)
                offsets (when op (matching-offsets b op k pred int?))
                n (if op (alength offsets) (length b))]
            (loop [i 0 j used last-id 0]
              (if (= i n)
                j
                (let [id (aget es (if op (aget offsets i) i))]
                  (if (= id last-id)
                    (recur (inc i) j last-id)
                    (do (aset out j id) (recur (inc i) (inc j) id))))))))]
    (.subarray out 0 (reduce append 0 (:blocks table)))))

(defn intersect-ids!
  "Intersect two ordered unique scratch vectors, reusing the left buffer."
  [left right]
  (loop [i 0 j 0 n 0]
    (if (or (= i (alength left)) (= j (alength right)))
      (.subarray left 0 n)
      (let [a (aget left i) b (aget right j)]
        (cond
          (< a b) (recur (inc i) j n)
          (< b a) (recur i (inc j) n)
          :else (do (aset left n a) (recur (inc i) (inc j) (inc n))))))))

(defn scan
  "Ordered matching rows. Ordering predicates require a numeric column and bound."
  [table op k]
  (let [pred (get predicates op)
        typed-int? (and (= :int (:type table)) (number? k))]
    (when-not pred
      (throw (ex-info "Unknown comparison" {:op op})))
    (block-seq table #(select-block % op k pred typed-int?))))

(defn seek-value
  "IDs carrying v, via the optional persistent reverse index or a scan."
  [{:keys [index] :as table} v]
  (if index (get index v #{}) (into #{} (map first) (scan table '= v))))

(defn- amend-index [index [e v] w]
  (if (pos? w)
    (update index v (fnil conj #{}) e)
    (let [left (disj (get index v) e)]
      (if (empty? left) (dissoc index v) (assoc index v left)))))

(defn- changes-by-block
  "Route against the original boundaries. A deletion may change a block's
   first ID, so routing against a partially updated tree would be ambiguous."
  [blocks delta]
  (let [first-key (ffirst blocks)]
    (persistent!
     (reduce-kv
      (fn [m [e :as pair] w]
        (let [k (or (when first-key (first (floor-entry blocks e))) first-key)
              group (get m k)
              bucket (or group (array))]
          (when (pos? w) (.push bucket pair))
          (if group m (assoc! m k bucket))))
      (transient {}) delta))))

(defn- rewrite [t k additions delta]
  (if-let [token (get (:blocks t) k)]
    (let [^Block b (block token)
          n (length b)]
      ;; Only the new rows are mutable. Reuse this transaction-local array to
      ;; gather survivors, sort by E, then seal new buffers for the snapshot.
      (dotimes [i n]
        (let [pair (row-at b i)]
          (when-not (contains? delta pair)
            (.push additions pair))))
      (pack (-> t
                (update :blocks dissoc k)
                (update :rows - n)
                (update :bytes - (block-bytes b)))
            additions))
    (pack t additions)))

(defn apply-delta
  "Apply a map from [e v] to +1 or -1. The transaction layer guarantees
   effective changes. Retractions refer to present facts and additions to
   absent ones. Only touched blocks and index paths are replaced."
  [table delta]
  (if (empty? delta)
    table
    (let [changes (changes-by-block (:blocks table) delta)
          next-table (reduce-kv (fn [t k adds] (rewrite t k adds delta))
                                table changes)]
      (if-some [index (:index table)]
        (assoc next-table :index (reduce-kv amend-index index delta))
        next-table))))
