(ns re-frame2.dataflow.storage
  "Immutable two-column tables. Only validated, effective deltas enter this layer."
  (:require [re-frame2.dataflow.comparison :as cmp]
            [re-frame2.dataflow.simd :as simd]))

;; A persistent tree maps each block's first E to an opaque identity. Keep the
;; writable buffers out of the returned values, even when inspecting a snapshot.
;; The last snapshot to drop a token also releases its payload for collection.
(defonce ^:private buffers (js/WeakMap.))

(deftype ^:private Block [base es vs dictionary])

(defn- block [token] (.get buffers token))
(defn- length [^Block b] (.-length (or (.-vs b) (.-dictionary b))))
(defn- entity-at [^Block b i]
  (+ (.-base b) (if-some [es (.-es b)] (aget es i) i)))
(defn- block-bytes [^Block b]
  (+ (if-some [es (.-es b)] (.-byteLength es) 0)
     (if-some [vs (.-vs b)] (.-byteLength vs) 0)))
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
                (if (== i n)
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

(defn- consecutive? [rows start n base]
  ;; Endpoint equality alone cannot rule out a duplicate ID and a gap.
  (loop [i 1]
    (or (== i n)
        (and (== (+ base i) (nth (aget rows (+ start i)) 0))
             (recur (inc i))))))

(defn- add-block [table rows start end]
  (let [n (- end start)
        base (nth (aget rows start) 0)
        span (- (nth (aget rows (dec end)) 0) base)
        es (when-not (and (== span (dec n)) (consecutive? rows start n base))
             (code-buffer (inc span) n))
        [vs dict] (value-column (:type table) rows start n)
        b (Block. base es vs dict)]
    (when es (dotimes [i n] (aset es i (- (nth (aget rows (+ start i)) 0) base))))
    (-> table
        (update :blocks assoc base (seal b))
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
                      (if (and (> i start) (== e (nth (aget rows (dec i)) 0)))
                        (recur (dec i))
                        i))]
        (if (> first-e start)
          first-e
          (loop [i (inc cut)]
            (if (and (< i n) (== e (nth (aget rows i) 0)))
              (recur (inc i))
              i)))))))

(defn- pack [table rows]
  (.sort rows (fn [x y] (- (nth x 0) (nth y 0))))
  (loop [t table i 0]
    (if (== i (alength rows))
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
                        (cond-> (update m :blocks inc)
                          (.-es b) (add-buffer (.-es b))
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
  ;; ISorted's descending cursor starts at e or its immediate predecessor.
  (first (-sorted-seq-from blocks e false)))

(defn- lower-bound [es e]
  (loop [lo 0 hi (alength es)]
    (if (< lo hi)
      (let [mid (+ lo (unsigned-bit-shift-right (- hi lo) 1))]
        (if (< (aget es mid) e)
          (recur (inc mid) hi)
          (recur lo mid)))
      lo)))

(defn- first-row [^Block b e]
  (let [offset (- e (.-base b))
        es (.-es b)]
    (if es
      (let [i (lower-bound es offset)]
        (when (and (< i (alength es)) (== offset (aget es i))) i))
      (when (and (js/Number.isInteger offset) (<= 0 offset) (< offset (length b)))
        offset))))

(defn- single-row [b e]
  (when-some [i (first-row b e)]
    (when (or (= (inc i) (length b)) (not= e (entity-at b (inc i)))) i)))

(defn- run-values [b start e]
  (loop [i start result #{}]
    (let [out (conj result (value-at b i))
          j (inc i)]
      (if (and (< j (length b)) (== (entity-at b j) e))
        (recur j out)
        out))))

(defn lookup
  "Find the block, then use arithmetic or binary search to locate e's run."
  [{:keys [blocks]} e]
  (if-let [[_ token] (floor-entry blocks e)]
    (let [b (block token)]
      (if-some [start (first-row b e)]
        (run-values b start e)
        #{}))
    #{}))

(defn lookup-one
  "On a single-valued attribute absence is nil. False is a stored value."
  [{:keys [blocks]} e]
  (when-let [[_ token] (floor-entry blocks e)]
    (let [b (block token)]
      (when-some [i (first-row b e)] (value-at b i)))))

(defn column-reader
  "Private to one projection. Keep the current immutable block across IDs.
   Sparse columns and out-of-order index hits can jump to a different block."
  [{:keys [blocks]}]
  (let [current (volatile! nil)]
    (fn [e]
      (let [^Block b @current
            b (if (and b (<= (.-base b) e (entity-at b (dec (length b)))))
                b
                (vreset! current (some-> (floor-entry blocks e) val block)))]
        (when b
          (when-some [i (first-row b e)] (value-at b i)))))))

(defn gather!
  "Walk one attribute in entity order. Write to the caller's private
   row array at the original request positions, including duplicates."
  [{:keys [blocks]} a many? ids order rows]
  (let [first-id (aget ids (if order (aget order 0) 0))
        start (or (first (floor-entry blocks first-id)) first-id)
        n (alength ids)]
    (loop [i 0 bs (-sorted-seq-from blocks start true)]
      (when (and bs (< i n))
        (let [b (block (val (first bs)))
              more (next bs)
              end (if more (key (first more)) 4294967296)
              j (loop [j i]
                  (if (== j n) j
                      (let [ix (if order (aget order j) j)
                            e (aget ids ix)]
                        (if (>= e end) j
                            (do
                              (when-some [r (first-row b e)]
                                (aset rows ix (assoc (aget rows ix) a
                                                     (if many? (run-values b r e) (value-at b r)))))
                              (recur (inc j)))))))]
          (recur j more))))))

(defn string-block
  "Inspect the block containing this entity. Copy into persistent values so
   code and dictionary arrays cannot escape. Direct strings have no codes."
  [{:keys [type blocks]} e]
  (when-not (and (= type :string) (js/Number.isInteger e) (<= 1 e 4294967295))
    (throw (ex-info "Expected a string attribute and a positive uint32 ID" {})))
  (when-let [[_ token] (floor-entry blocks e)]
    (let [^Block b (block token)]
      (when (some? (first-row b e))
        {:entities (mapv #(entity-at b %) (range (length b)))
         :strings (vec (array-seq (.-dictionary b)))
         :codes (when-some [vs (.-vs b)] (vec (array-seq vs)))}))))

(defn- row-at [^Block b i]
  [(entity-at b i) (value-at b i)])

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
                         (eduction (map #(entity-at b %)) (range (length b)))))))

(defn- add-count! [counts v n]
  (assoc! counts v (+ n (get counts v 0))))

(defn- merge-bins! [m dict bins]
  ;; Codes are local to a block. Decode only occupied bins, once per value.
  (loop [i 0 m m]
    (if (== i (alength bins))
      m
      (let [n (aget bins i)]
        (recur (inc i) (if (zero? n) m (add-count! m (aget dict i) n)))))))

(defn- count-block! [m ^Block b]
  (let [dict (.-dictionary b)
        vs (.-vs b)
        n (length b)]
    (if (and dict vs)
      (let [bins (js/Uint32Array. (alength dict))]
        (dotimes [i n]
          (let [code (aget vs i)]
            (aset bins code (inc (aget bins code)))))
        (merge-bins! m dict bins))
      (let [values (or vs dict)]
        (loop [i 0 m m]
          (if (== i n) m
              (recur (inc i) (add-count! m (aget values i) 1))))))))

(defn value-counts
  "How many distinct entities have each value? A reverse index already
   holds those cardinalities. Without one the E column need never be read."
  [{:keys [index blocks]}]
  (persistent!
   (if index
     (reduce-kv (fn [m v ids] (assoc! m v (count ids))) (transient {}) index)
     (reduce-kv (fn [m _ token] (count-block! m (block token))) (transient {}) blocks))))

(defn- count-selected-block! [m ^Block b ids start]
  ;; Hold a matching ID until every value for that entity has contributed.
  (let [vs (.-vs b) dict (.-dictionary b)
        values (or vs dict)
        bins (when (and dict vs) (js/Uint32Array. (alength dict)))
        n (length b) end (alength ids)]
    (loop [i 0 j start m m]
      (if (or (== i n) (== j end))
        [(if bins (merge-bins! m dict bins) m) j]
        (let [e (entity-at b i) id (aget ids j)]
          (cond
            (< e id) (recur (inc i) j m)
            (> e id) (recur i (inc j) m)
            :else
            (let [v (aget values i)]
              (if bins
                (do (aset bins v (inc (aget bins v))) (recur (inc i) j m))
                (recur (inc i) j (add-count! m v 1))))))))))

(defn selected-counts
  "Count values for ascending, distinct IDs. Skip blocks outside the selection."
  [{:keys [blocks]} ids]
  (let [step (fn [[m j :as state] _ token]
               (let [^Block b (block token)]
                 (cond
                   (== j (alength ids)) (reduced state)
                   (< (entity-at b (dec (length b))) (aget ids j)) state
                   :else (count-selected-block! m b ids j))))]
    (persistent! (first (reduce-kv step [(transient {}) 0] blocks)))))

(defn- offsets-where [n hit?]
  (let [out (js/Uint32Array. n)]
    (loop [i 0 j 0]
      (if (== i n)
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
        (== i (alength dict)) -1
        (= (aget dict i) x) i
        :else (recur (inc i))))))

(defn- emit! [out j source i]
  ;; No source block means the caller needs row offsets. For membership, emit a
  ;; run's E only once, even when several values satisfy the predicate.
  (let [x (if source (entity-at source i) i)]
    (if (and source (pos? j) (== x (aget out (dec j))))
      j
      (do (aset out j x) (inc j)))))

(defn- emit-code! [out j source vs code]
  (cond
    (neg? code) j
    (nil? vs) (emit! out j source code)
    :else (loop [i (.indexOf vs code) j j]
            (if (== -1 i) j
                (recur (.indexOf vs code (inc i)) (emit! out j source i))))))

(defn- text-codes! [mask dict pred k]
  ;; -1 = no matches, -2 = several, nonnegative = the sole matching code.
  ;; Every used slot is overwritten, even when the last block was larger.
  (loop [i 0 match -1]
    (if (== i (alength dict))
      match
      (let [hit? (pred (aget dict i) k)]
        (aset mask i (if hit? 1 0))
        (recur (inc i) (if hit? (if (== -1 match) i -2) match))))))

(defn- emit-dict! [out used ids? ^Block b op pred k scratch]
  (let [source (when ids? b)
        dict (.-dictionary b)
        vs (.-vs b)
        n (length b)]
    (cond
      (= op '=) (emit-code! out used source vs (code-for dict k))

      (= op 'not=)
      (let [code (code-for dict k)]
        (loop [i 0 j used]
          (if (== i n) j
              (recur (inc i) (if (== code (if vs (aget vs i) i))
                               j (emit! out j source i))))))

      ;; In a distinct string block each code is already a row offset.
      (nil? vs)
      (loop [i 0 j used]
        (if (== i n) j
            (recur (inc i) (if (pred (aget dict i) k)
                             (emit! out j source i) j))))

      :else
      (let [mask (if (and scratch (<= (alength dict) (alength scratch)))
                   scratch (js/Uint8Array. (alength dict)))
            code (text-codes! mask dict pred k)]
        (if (== -2 code)
          (loop [i 0 j used]
            (if (== i n) j
                (recur (inc i) (if (== 1 (aget mask (aget vs i)))
                                 (emit! out j source i) j))))
          (emit-code! out used source vs code))))))

(defn- matching-offsets [^Block b op k pred typed-int?]
  (let [vs (.-vs b)]
    (cond
      typed-int? (simd/select-i32 vs op k)
      (.-dictionary b)
      (let [out (array)]
        (emit-dict! out 0 false b op pred k nil)
        out)
      :else (offsets-where (length b) #(pred (aget vs %) k)))))

(defn reduce-matches
  "Pass one [E V] at a time as separate arguments. Only the current
   block's offsets are live. An indexed equality already supplies E and V."
  [{:keys [blocks index type]} op k f init]
  (if (and index (= op '=))
    (reduce (fn [acc e] (f acc e k)) init (get index k))
    (let [pred (cmp/predicates op)
          int? (and (= :int type) (number? k))]
      (reduce-kv
       (fn [acc _ token]
         (let [b (block token)
               offsets (when op (matching-offsets b op k pred int?))
               n (if offsets (alength offsets) (length b))]
           (loop [i 0 out acc]
             (if (== i n) out
                 (let [r (if offsets (aget offsets i) i)]
                   (recur (inc i) (f out (entity-at b r) (value-at b r))))))))
       init blocks))))

(defn count-matches
  "Count rows in one single-valued column. Nil asks for the ordinary ID scan."
  [table op k]
  (cond
    (nil? op) (:rows table)
    (and (= :int (:type table)) (number? k))
    (reduce-kv (fn [n _ token]
                 (let [^Block b (block token)]
                   (+ n (simd/count-i32 (.-vs b) op k))))
               0 (:blocks table))))

(defn- aligned-fold
  "Use positions only if both sides prove the same consecutive IDs. Discard
   the partial result on any mismatch, including one in the last block."
  [left right init f]
  (let [blocks (:blocks right)]
    (when (= (count (:blocks left)) (count blocks))
      (reduce-kv
       (fn [acc base token]
         (let [^Block a (block token) ^Block b (some-> (get blocks base) block)]
           (if (and b (nil? (.-es a)) (nil? (.-es b)) (== (length a) (length b)))
             (f acc a b)
             (reduced nil))))
       init (:blocks left)))))

(defn paired-count
  "Apply a block-local dictionary code as an additional integer scan mask."
  [numbers op k labels v]
  (when (and op (= :int (:type numbers)) (number? k)
             (not (and (= op '=) (:index numbers)))
             (#{:string :keyword :any :boolean} (:type labels)) (nil? (:index labels)))
    (let [pred (get cmp/predicates op)]
      (aligned-fold
       numbers labels 0
       (fn [n ^Block a ^Block b]
         (let [code (code-for (.-dictionary b) v)
               vs (.-vs a) codes (.-vs b)]
           (cond
             (neg? code) n
             codes (+ n (simd/count-i32 vs op k codes code))
             ;; A distinct string block uses the row number as its code.
             (pred (aget vs code) k) (inc n)
             :else n)))))))

(defn grouped-matches
  "Feed one integer predicate into local histogram bins. Codes are block-local."
  [filter-table op k groups]
  (when (and (= :int (:type filter-table)) op (number? k)
             (not (and (= op '=) (:index filter-table))))
    (some->
     (aligned-fold
      filter-table groups (transient {})
      (fn [out ^Block a ^Block b]
        (let [positions (simd/select-i32 (.-vs a) op k)
              n (alength positions) dict (.-dictionary b) vs (.-vs b)]
          (cond
            (zero? n) out
            (and dict vs)
            (let [bins (js/Uint32Array. (alength dict))]
              (dotimes [i n]
                (let [code (aget vs (aget positions i))]
                  (aset bins code (inc (aget bins code)))))
              (merge-bins! out dict bins))
            :else
            (loop [i 0 m out]
              (if (== i n) m
                  (recur (inc i) (add-count! m (value-at b (aget positions i)) 1))))))))
     persistent!)))

(defn- select-block [b op k pred typed-int?]
  (let [offsets (matching-offsets b op k pred typed-int?)]
    (when (pos? (alength offsets))
      (eduction (map #(row-at b (aget offsets %))) (range (alength offsets))))))

(defn- emit-positions! [out used ^Block b offsets]
  (let [n (if offsets (alength offsets) (length b))]
    (if (.-es b)
      (loop [i 0 j used]
        (if (== i n) j
            (recur (inc i) (emit! out j b (if offsets (aget offsets i) i)))))
      ;; Consecutive IDs cannot repeat. Translate a whole run without
      ;; consulting the previous result or looking up an ID for each row.
      (let [base (.-base b)]
        (if offsets
          (dotimes [i n] (aset out (+ used i) (+ base (aget offsets i))))
          (dotimes [i n] (aset out (+ used i) (+ base i))))
        (+ used n)))))

(defn- scan-ids [table op k]
  (let [out (js/Uint32Array. (:rows table))
        pred (get cmp/predicates op)
        int? (and (= :int (:type table)) (number? k))
        scratch (when (cmp/text op)
                  (js/Uint8Array. (min (:rows table) (:block-size table))))
        append
        (fn [used _ token]
          (let [^Block b (block token)]
            (if (and op (.-dictionary b))
              (emit-dict! out used true b op pred k scratch)
              (emit-positions! out used b (when op (matching-offsets b op k pred int?))))))]
    (.subarray out 0 (reduce-kv append 0 (:blocks table)))))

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
    (if (or (== i (alength left)) (== j (alength right)))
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

(defn load-table
  "Pack distinct additions to an empty table from a private array of pairs."
  [table rows]
  (let [t (pack table rows)]
    (if-some [index (:index t)]
      (assoc t :index (reduce #(amend-index %1 %2 1) index rows))
      t)))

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
      (Block. (.-base b) es (changed-copy vs i v) nil)
      (let [code (code-for dict v)
            old (if vs (aget vs i) i)
            sole? (or (nil? vs) (and (= i (.indexOf vs old)) (= -1 (.indexOf vs old (inc i)))))]
        (cond
          (and sole? (= code -1)) (Block. (.-base b) es vs (changed-copy dict old v))
          (and (not sole?) (>= code 0)) (Block. (.-base b) es (changed-copy vs i code) dict))))))

(defn- replacement-site [^Block b delta e]
  ;; An existing entity with a single row, effectively retracted here.
  (when-some [i (single-row b e)]
    (when (= -1 (get delta [e (value-at b i)])) i)))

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
          (if vs (Block. (.-base b) es out dict) (Block. (.-base b) es nil out)))))))

(defn- replacement [b additions removed delta]
  (when (= removed (alength additions))
    (if (= removed 1)
      (let [[e v] (aget additions 0)]
        (when-some [i (replacement-site b delta e)]
          (replace-value b i v)))
      (replace-batch b additions delta))))

(defn- replace-pair [t delta]
  ;; A replacement has two effective weights at the same E. Locate the
  ;; block only once. A multi-valued run still needs the general rewrite.
  (let [[[p w] [q x]] (seq delta)
        e (nth p 0)]
    (when (and (= e (nth q 0)) (= w (- x)))
      (let [[k token] (floor-entry (:blocks t) e)
            b (block token)]
        (when-some [i (single-row b e)]
          (when-let [patched (replace-value b i (nth (if (pos? w) p q) 1))]
            (assoc-in t [:blocks k] (seal patched))))))))

(defn- resize-values
  "Append at the end or remove row i. Keep codes only while their dictionary
   stays exact. A change of representation goes through the ordinary packer."
  [kind ^Block b i add? v]
  (let [vs (.-vs b) dict (.-dictionary b)
        n (+ (length b) (if add? 1 -1))]
    (cond
      ;; Distinct strings are already the value array.
      (nil? vs)
      (when (or (not add?) (neg? (code-for dict v)))
        (let [out (.slice dict)]
          (if add? (.push out v) (.splice out i 1))
          [nil out]))

      :else
      (let [x (if add? (if dict (code-for dict v) v) (aget vs i))]
        (when (or (nil? dict) (= kind :boolean)
                  (if add?
                    (not (neg? x))
                    (and (or (not= kind :string) (> n (alength dict)))
                         (or (< (.indexOf vs x) i) (>= (.indexOf vs x (inc i)) 0)))))
          (let [out (new (.-constructor vs) n)]
            (if add?
              (do (.set out vs) (aset out i x))
              (do (.set out (.subarray vs 0 i))
                  (.set out (.subarray vs (inc i)) i)))
            [out dict]))))))

(defn- resized-block [kind ^Block b i add? e v]
  (when-let [[vs dict] (resize-values kind b i add? v)]
    (let [n (+ (length b) (if add? 1 -1))
          base (if (zero? i) (entity-at b 1) (.-base b))
          last-id (if add? e (entity-at b (if (= i n) (dec n) n)))
          span (- last-id base)
          es (when (or (.-es b) (not= span (dec n)))
               (let [ids (code-buffer (inc span) n)]
                 (loop [j 0 dense? true]
                   (if (= j n)
                     (when-not dense? ids)
                     (let [id (cond (< j i) (entity-at b j)
                                    add? e
                                    :else (entity-at b (inc j)))
                           offset (- id base)]
                       (aset ids j offset)
                       (recur (inc j) (and dense? (== j offset))))))))]
      (Block. base es vs dict))))

(defn- resize-one [t delta]
  ;; A net change to one fact cannot move another entity between blocks.
  ;; Keep runs intact. A new ID past a full block starts its own block.
  (let [[pair w] (first delta)
        [e v] pair
        add? (pos? w)]
    (when-let [[k token] (floor-entry (:blocks t) e)]
      (let [b (block token) n (length b)
            i (if add?
                (when (> e (entity-at b (dec n))) n)
                (when (> n 1) (single-row b e)))]
        (when (some? i)
          (if (and add? (>= n (:block-size t)))
            (add-block t (array pair) 0 1)
            (when-let [^Block next-block (resized-block (:type t) b i add? e v)]
              (let [base (.-base next-block)]
                (-> t
                    (update :blocks #(assoc (if (== k base) % (dissoc % k)) base (seal next-block)))
                    (update :rows + w)
                    (update :bytes + (- (block-bytes next-block) (block-bytes b))))))))))))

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
    (let [next-table (or (case (count delta)
                           1 (resize-one table delta)
                           2 (replace-pair table delta)
                           nil)
                         (reduce-kv (fn [t k bucket] (rewrite t k bucket delta))
                                    table (changes-by-block (:blocks table) delta)))]
      (if-some [index (:index table)]
        (assoc next-table :index (reduce-kv amend-index index delta))
        next-table))))
