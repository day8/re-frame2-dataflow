(ns re-frame2.dataflow.storage
  "Immutable two-column tables. Only validated, effective deltas enter this layer."
  (:require [re-frame2.dataflow.comparison :as cmp]
            [re-frame2.dataflow.simd :as simd]))

;; A persistent tree maps each block's first E to an opaque identity. Keep the
;; writable buffers out of the returned values, even when inspecting a snapshot.
;; The last snapshot to drop a token also releases its payload for collection.
(defonce ^:private buffers (js/WeakMap.))

(deftype ^:private Block [es vs dictionary])

(defn- block [token] (.get buffers token))
(defn- length [^Block b] (.-length (.-es b)))
(defn- block-bytes [^Block b]
  (+ (.-byteLength (.-es b)) (if-some [vs (.-vs b)] (.-byteLength vs) 0)))
(defn- value-at [^Block b i]
  (let [v (if-some [vs (.-vs b)] (aget vs i) i)]
    (if-some [dict (.-dictionary b)] (aget dict v) v)))

(defn- code-buffer [size n]
  (cond
    (<= size 256) (js/Uint8Array. n)
    (<= size 65536) (js/Uint16Array. n)
    :else (js/Uint32Array. n)))

(defn- string-column [rows start n]
  ;; Native maps have the required equality for strings. Codes follow first
  ;; appearance. With all distinct strings the row offset IS the code.
  (let [dict (array)
        codes (js/Map.)]
    (dotimes [i n]
      (let [s (nth (aget rows (+ start i)) 1)]
        (when-not (.has codes s)
          (.set codes s (dec (.push dict s))))))
    (if (= n (.-length dict))
      [nil dict]
      (let [vs (code-buffer (.-length dict) n)]
        (dotimes [i n]
          (aset vs i (.get codes (nth (aget rows (+ start i)) 1))))
        [vs dict]))))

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
        vs (code-buffer (.-length dict) n)]
    (dotimes [i n]
      (aset vs i (get codes (nth (aget rows (+ start i)) 1))))
    [vs dict]))

(defn- value-column [kind rows start n]
  (case kind
    :string (string-column rows start n)
    (:keyword :any) (dictionary-column rows start n)
    (let [vs (case kind
               :int (js/Int32Array. n)
               :ref (js/Uint32Array. n)
               :boolean (js/Uint8Array. n)
               (:long :double) (js/Float64Array. n))]
      (dotimes [i n]
        (aset vs i (nth (aget rows (+ start i)) 1)))
      [vs (when (= kind :boolean) #js [false true])])))

(defn- seal [b]
  (let [token (js-obj)
        ;; Initialise the identity hash before freezing the token.
        _ (hash token)]
    (js/Object.freeze token)
    (.set buffers token b)
    token))

(defn- add-block [table rows start end]
  (let [n (- end start)
        es (js/Uint32Array. n)
        [vs dict] (value-column (:type table) rows start n)
        b (Block. es vs dict)]
    (dotimes [i n] (aset es i (nth (aget rows (+ start i)) 0)))
    (-> table
        (update :blocks assoc (aget es 0) (seal b))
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
                        (cond-> (-> m (update :blocks inc) (add-buffer (.-es b)))
                          (.-vs b) (add-buffer (.-vs b))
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

(defn string-block
  "Inspect the block containing this entity. Copy into persistent values so
   code and dictionary arrays cannot escape. Direct strings have no codes."
  [{:keys [type blocks]} e]
  (when-not (and (= type :string) (js/Number.isInteger e) (<= 1 e 4294967295))
    (throw (ex-info "Expected a string attribute and a positive uint32 ID" {})))
  (when-let [[_ token] (floor-entry blocks e)]
    (let [^Block b (block token)
          es (.-es b)]
      (when (= e (aget es (lower-bound es e)))
        {:entities (vec (array-seq es))
         :strings (vec (array-seq (.-dictionary b)))
         :codes (when-some [vs (.-vs b)] (vec (array-seq vs)))}))))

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

(defn- add-count! [counts v n]
  (assoc! counts v (+ n (get counts v 0))))

(defn- count-block! [m ^Block b]
  (let [dict (.-dictionary b)
        vs (.-vs b)
        n (length b)]
    (if (and dict vs)
      ;; Each block numbers its own values. Count at those local numbers,
      ;; then merge by the actual values once per occupied slot.
      (let [bins (js/Uint32Array. (alength dict))]
        (dotimes [i n]
          (let [code (aget vs i)]
            (aset bins code (inc (aget bins code)))))
        (loop [i 0 m m]
          (if (= i (alength bins))
            m
            (let [frequency (aget bins i)]
              (recur (inc i) (if (zero? frequency) m
                                 (add-count! m (aget dict i) frequency)))))))
      (let [values (or vs dict)]
        (loop [i 0 m m]
          (if (= i n) m
              (recur (inc i) (add-count! m (aget values i) 1))))))))

(defn value-counts
  "How many distinct entities have each value? A reverse index already
   holds those cardinalities. Without one the E column need never be read."
  [{:keys [index blocks]}]
  (persistent!
   (if index
     (reduce-kv (fn [m v ids] (assoc! m v (count ids))) (transient {}) index)
     (reduce-kv (fn [m _ token] (count-block! m (block token))) (transient {}) blocks))))

(defn- offsets-where [n hit?]
  (let [out (js/Uint32Array. n)]
    (loop [i 0 j 0]
      (if (= i n)
        (.subarray out 0 j)
        (if (hit? i)
          (do (aset out j i) (recur (inc i) (inc j)))
          (recur (inc i) j))))))

(defn- code-for [dict x]
  ;; JS identity agrees with value equality for strings. Structured values
  ;; (including keywords) still need ClojureScript equality.
  (if (string? x)
    (.indexOf dict x)
    (loop [i 0]
      (cond
        (= i (alength dict)) -1
        (= (aget dict i) x) i
        :else (recur (inc i))))))

(defn- equal-offsets [vs code]
  ;; Native typed-array search skips an entire run of nonmatches in one call.
  (let [out (js/Uint32Array. (alength vs))]
    (loop [i (.indexOf vs code) j 0]
      (if (= -1 i)
        (.subarray out 0 j)
        (do (aset out j i) (recur (.indexOf vs code (inc i)) (inc j)))))))

(defn- matching-offsets [^Block b op k pred typed-int?]
  (let [dict (.-dictionary b)
        vs (.-vs b)
        n (length b)]
    (cond
      typed-int? (simd/select-i32 vs op k)

      (and dict (#{'= 'not=} op))
      (let [code (code-for dict k)]
        (cond
          (and (= op '=) (= code -1)) (js/Uint32Array. 0)
          (and (= op '=) (nil? vs)) (js/Uint32Array. #js [code])
          (= op '=) (equal-offsets vs code)
          vs (offsets-where n #(not= (aget vs %) code))
          :else (offsets-where n #(not= % code))))

      ;; Direct strings already use each code exactly once.
      (nil? vs) (offsets-where n #(pred (aget dict %) k))

      (and dict (cmp/text op))
      (let [mask (js/Uint8Array. (alength dict))]
        (dotimes [i (alength dict)]
          (when (pred (aget dict i) k) (aset mask i 1)))
        (if (= -1 (.indexOf mask 1))
          (js/Uint32Array. 0)
          (offsets-where n #(== 1 (aget mask (aget vs %))))))

      :else (offsets-where n #(pred (aget vs %) k)))))

(defn- select-block [b op k pred typed-int?]
  (let [offsets (matching-offsets b op k pred typed-int?)]
    (eduction (map #(row-at b (aget offsets %))) (range (alength offsets)))))

(defn- scan-ids [table op k]
  (let [out (js/Uint32Array. (:rows table))
        pred (get cmp/predicates op)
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

(defn select-ids
  "Return a fresh ascending vector of matching IDs. No pair or binding objects
   are needed when a filter's only output is entity membership."
  [table op k]
  (if (and (= '= op) (:index table))
    (let [ids (get (:index table) k)
          out (js/Uint32Array. (count ids))]
      (reduce (fn [i e] (aset out i e) (inc i)) 0 ids)
      (.sort out))
    (scan-ids table op k)))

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
  "Ordered matching rows. Callers validate column and bound types."
  [table op k]
  (let [pred (get cmp/predicates op)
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

(defn- changed-copy [xs i v]
  (let [out (.slice xs)]
    (aset out i v)
    out))

(defn- replace-value [^Block b i v]
  ;; Stay in this layout only if the dictionary remains exact. Growing or
  ;; shrinking it goes through the normal packer, which chooses a code width.
  (let [es (.-es b)
        vs (.-vs b)
        dict (.-dictionary b)]
    (if-not dict
      (Block. es (changed-copy vs i v) nil)
      (let [code (code-for dict v)
            old (if vs (aget vs i) i)
            sole? (or (nil? vs) (and (= i (.indexOf vs old)) (= -1 (.indexOf vs old (inc i)))))]
        (cond
          (and sole? (= code -1)) (Block. es vs (changed-copy dict old v))
          (and (not sole?) (>= code 0)) (Block. es (changed-copy vs i code) dict))))))

(defn- replacement-site [^Block b delta e]
  ;; An existing entity with a single row, effectively retracted here.
  (let [es (.-es b)
        i (lower-bound es e)]
    (when (and (= e (aget es i)) (not= e (aget es (inc i)))
               (= -1 (get delta [e (value-at b i)])))
      i)))

(defn- replace-batch [^Block b additions delta]
  ;; All additions must replace different retracted rows. Any ambiguity or
  ;; change in dictionary size sends the original batch to the packer.
  (let [es (.-es b)
        vs (.-vs b)
        dict (.-dictionary b)
        codes (when (and dict vs) (zipmap (array-seq dict) (range)))
        seen (js/Set.)
        out (.slice (or vs dict))]
    (loop [j 0]
      (if (< j (alength additions))
        (let [[e v] (aget additions j)
              i (replacement-site b delta e)
              x (if codes (get codes v) v)]
          (when (and (some? i) (some? x) (not (.has seen i)))
            (.add seen i)
            (aset out i x)
            (recur (inc j))))
        ;; Every old code must remain in use. Direct strings must stay
        ;; distinct. These are the same check on the number of values.
        (when (or (nil? dict) (= (alength dict) (.-size (js/Set. out))))
          (if vs (Block. es out dict) (Block. es nil out)))))))

(defn- replacement [b additions removed delta]
  (when (= removed (alength additions))
    (if (= removed 1)
      (let [[e v] (aget additions 0)]
        (when-some [i (replacement-site b delta e)]
          (replace-value b i v)))
      (replace-batch b additions delta))))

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
              bucket (or group #js [(array) 0])]
          (if (pos? w)
            (.push (aget bucket 0) pair)
            (aset bucket 1 (inc (aget bucket 1))))
          (if group m (assoc! m k bucket))))
      (transient {}) delta))))

(defn- rewrite [t k bucket delta]
  (let [additions (aget bucket 0)]
    (if-let [token (get (:blocks t) k)]
      (let [^Block b (block token)]
        (if-let [patched (replacement b additions (aget bucket 1) delta)]
          (assoc-in t [:blocks k] (seal patched))
          (do
            ;; Only the transaction-local additions array is mutable.
            (dotimes [i (length b)]
              (let [pair (row-at b i)]
                (when-not (contains? delta pair) (.push additions pair))))
            (pack (-> t
                      (update :blocks dissoc k)
                      (update :rows - (length b))
                      (update :bytes - (block-bytes b)))
                  additions))))
      (pack t additions))))

(defn apply-delta
  "Apply a map from [e v] to +1 or -1. The transaction layer guarantees
   effective changes. Retractions refer to present facts and additions to
   absent ones. Only touched blocks and index paths are replaced."
  [table delta]
  (if (empty? delta)
    table
    (let [next-table (reduce-kv (fn [t k bucket] (rewrite t k bucket delta))
                                table (changes-by-block (:blocks table) delta))]
      (if-some [index (:index table)]
        (assoc next-table :index (reduce-kv amend-index index delta))
        next-table))))
