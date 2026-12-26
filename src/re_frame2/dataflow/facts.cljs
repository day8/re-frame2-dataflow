(ns re-frame2.dataflow.facts
  "Resolve an ordered transaction against its parent, then publish net changes."
  (:require [clojure.set :as set]
            [re-frame2.dataflow.storage :as storage]
            [re-frame2.dataflow.directory :as directory]))

(defn- id? [x]
  (and (js/Number.isInteger x) (<= 1 x 4294967295)))

(defn immutable? [x]
  (cond
    (or (keyword? x) (string? x) (boolean? x) (symbol? x) (uuid? x)
        (js/Number.isFinite x)) true
    (map? x) (and (not (record? x)) (every? immutable? (keys x)) (every? immutable? (vals x)))
    (or (vector? x) (list? x) (set? x)) (every? immutable? x)
    :else false))

(def ^:private valid
  {:int #(and (js/Number.isInteger %) (<= -2147483648 % 2147483647))
   :long #(js/Number.isSafeInteger %)
   :double #(js/Number.isFinite %)
   :ref id? :keyword keyword? :string string? :boolean boolean? :any immutable?})

(defn- check-id [e]
  (when-not (id? e)
    (throw (ex-info "Entity IDs must be positive uint32 integers" {:id e}))))

(defn- check-value [spec a v]
  (when-not ((valid (:type spec)) v)
    (throw (ex-info "Value does not match the attribute type"
                    {:attribute a :type (:type spec) :value v}))))

(defn add-attribute [db a spec]
  (when-not (and (keyword? a) (not= :db/id a) (not (contains? (:schema db) a))
                 (not (contains? (:plans db) a)))
    (throw (ex-info "Invalid or duplicate attribute" {:attribute a})))
  (when-not (and (map? spec) (contains? valid (:type spec))
                 (every? #{:type :many? :index? :unique? :block-size} (keys spec))
                 (every? #(boolean? (get spec % false)) [:many? :index? :unique?]))
    (throw (ex-info "Invalid attribute specification" {:attribute a :spec spec})))
  (let [spec (cond-> spec
               (or (:unique? spec) (= :ref (:type spec))) (assoc :index? true))]
    (-> db
        (assoc-in [:schema a] spec)
        (assoc-in [:tables a] (storage/empty-table spec)))))

(defn table [db a]
  (or (get-in db [:tables a])
      (throw (ex-info "Unknown attribute" {:attribute a}))))

(defn- check-base [db a]
  (when (contains? (:derived db) a)
    (throw (ex-info "Derived attributes are read-only" {:attribute a})))
  (or (get-in db [:schema a])
      (throw (ex-info "Unknown attribute" {:attribute a}))))

(defn- values-at [db pending a e]
  (or (get-in pending [:cells e a]) (storage/lookup (table db a) e)))

(defn- edit [db pending op e a v]
  (check-id e)
  (let [spec (check-base db a)]
    (check-value spec a v)
    (let [after (case op
                  :db/add (if (:many? spec) (conj (values-at db pending a e) v) #{v})
                  :db/retract (disj (values-at db pending a e) v))]
      (cond-> (assoc-in pending [:cells e a] after)
        (and (= op :db/add) (= :ref (:type spec)))
        (update-in [:inbound v] (fnil conj #{}) [e a])))))

(defn- entity-map [db pending row add]
  (let [e (:db/id row)]
    (check-id e)
    (reduce-kv
     (fn [acc a value]
       (cond
         (= :db/id a) acc
         (:many? (check-base db a))
         (do
           (when-not (or (vector? value) (set? value) (list? value))
             (throw (ex-info "Many-valued map entries require a collection" {:attribute a})))
           (reduce #(add %1 e a %2) acc value))
         :else (add acc e a value)))
     pending row)))

(defn- retract-entity [db pending e]
  (check-id e)
  ;; Include both incoming edges in the old indexes and changes earlier in this batch.
  (let [out (remove (:derived db) (get-in db [:directory e]))
        fields (concat out (keys (get-in pending [:cells e])))
        initial (assoc-in pending [:cells e] (zipmap fields (repeat #{})))
        with-incoming (reduce-kv
                       (fn [p a spec]
                         (if (and (= :ref (:type spec)) (not (contains? (:derived db) a)))
                           (reduce #(edit db %1 :db/retract %2 a e)
                                   p (storage/seek-value (table db a) e))
                           p)) initial (:schema db))]
    (reduce (fn [p [id a]] (edit db p :db/retract id a e))
            with-incoming (get-in pending [:inbound e]))))

(defn- apply-op [db pending form]
  (cond
    (map? form) (entity-map db pending form #(edit db %1 :db/add %2 %3 %4))
    (vector? form)
    (let [[op e a v] form]
      (cond
        (and (= 4 (count form)) (#{:db/add :db/retract} op)) (edit db pending op e a v)
        (and (= 3 (count form)) (= :db/retract op))
        (do (check-id e) (check-base db a) (assoc-in pending [:cells e a] #{}))
        (and (= 2 (count form)) (= :db/retractEntity op)) (retract-entity db pending e)
        :else (throw (ex-info "Invalid transaction operation" {:op form}))))
    :else (throw (ex-info "Expected a vector operation or entity map" {:op form}))))

(defn- check-unique [spec a t v]
  (when (and (:unique? spec) (> (count (storage/seek-value t v)) 1))
    (throw (ex-info "Unique value already in use" {:attribute a :value v}))))

(defn- addition? [form]
  (or (map? form)
      (and (vector? form) (= 4 (count form)) (= :db/add (nth form 0)))))

(defn- load-column [directory needed? [db changes] a cells]
  (let [spec (get-in db [:schema a])
        ;; All entities acquire attributes in the same order. Adding a to
        ;; a shared set therefore produces a single new set for the group.
        empty-fields #{}
        extended (js/Map.)
        rows (array)]
    (.forEach cells
              (fn [v e]
                (directory/extend-page! directory e empty-fields extended a)
                (if (:many? spec)
                  (doseq [x v] (.push rows [e x]))
                  (.push rows [e v]))))
    (let [t (storage/load-table (table db a) rows)]
      (when (:unique? spec)
        (dotimes [i (alength rows)] (check-unique spec a t (second (aget rows i)))))
      ;; Reuse the final pairs while they are still available. An observed
      ;; parent needs a full handoff. Named plans need only their sources.
      [(assoc-in db [:tables a] t)
       (if (and needed? (needed? a))
         (assoc changes a (persistent! (reduce #(assoc! %1 %2 1) (transient {}) rows)))
         changes)])))

(defn- field-sets [directory]
  ;; Keys are canonical by construction. Only live sets and their entity
  ;; counts survive the loader. The JS identity map is private scratch.
  (let [counts (js/Map.)]
    (reduce-kv (fn [_ _ fields] (.set counts fields (inc (or (.get counts fields) 0))))
               nil directory)
    (let [sets (volatile! {})]
      (.forEach counts (fn [n fields] (vswap! sets assoc fields [fields n])))
      @sets)))

(defn- stage-additions
  "Allocate only for attributes that occur in this batch. All scratch maps
   are private to this call."
  [db tx needed?]
  (let [add (fn [columns e a v]
              (let [spec (check-base db a)
                    existing (get columns a)
                    cells (or existing (js/Map.))]
                (check-value spec a v)
                ;; Numeric IDs have JS map equality. Values, including :any,
                ;; use ClojureScript equality for cardinality-many membership.
                (.set cells e (if (:many? spec) (conj (or (.get cells e) #{}) v) v))
                (if existing columns (assoc columns a cells))))
        staged (reduce (fn [cols form]
                         (if (map? form)
                           (entity-map db cols form add)
                           (let [[_ e a v] form] (check-id e) (add cols e a v))))
                       {} tx)]
    (if (empty? staged)
      [db {}]
      (let [directory (js/Map.)
            [loaded changes] (reduce-kv (partial load-column directory needed?) [db {}] staged)
            by-id (directory/finish directory)]
        [(assoc loaded :directory by-id :field-sets (field-sets by-id)) changes]))))

(defn load-initial
  "Pack additions into an empty database. Return the database and just the
   changes needed by readers, or nil to use the ordered editor."
  [db tx observed?]
  (when (every? addition? tx)
    (stage-additions db tx (cond observed? (constantly true)
                                 (seq (:plans db)) (into #{} (mapcat :deps) (vals (:plans db)))))))

(defn transaction [db tx]
  (when-not (sequential? tx)
    (throw (ex-info "Expected a sequence of operations" {})))
  (let [cells (:cells (reduce (partial apply-op db) {:cells {}} tx))]
    (reduce-kv
     (fn [d e fields]
       (reduce-kv
        (fn [d a after]
          (if (get-in db [:schema a :many?])
            (let [before (storage/lookup (table db a) e)]
              (if (= before after)
                d
                (let [changes (reduce #(assoc %1 [e %2] -1) (get d a {}) (set/difference before after))]
                  (assoc d a (reduce #(assoc %1 [e %2] 1) changes (set/difference after before))))))
            (let [before (storage/lookup-one (table db a) e)
                  v (first after)]
              (if (= before v)
                d
                (assoc d a (cond-> (get d a {})
                             (some? before) (assoc [e before] -1)
                             (some? v) (assoc [e v] 1)))))))
        d fields))
     {} cells)))

(defn- install-fields [db edits]
  ;; Only publish the final field set of each entity. Removing five fields
  ;; from one entity must not rewrite its directory page five times.
  (if (zero? (.-size edits))
    db
    (let [pool (volatile! (:field-sets db)) dir (:directory db)]
      (.forEach edits
                (fn [fields e]
                  (when-let [old (get dir e)]
                    (let [n (second (get @pool old))]
                      (if (== n 1) (vswap! pool dissoc old)
                          (vswap! pool assoc old [old (dec n)]))))
                  (if (empty? fields)
                    (.set edits e nil)
                    (let [[shared n] (or (get @pool fields) [fields 0])]
                      (.set edits e shared)
                      (vswap! pool assoc shared [shared (inc n)])))))
      (assoc db :directory (directory/patch dir edits) :field-sets @pool))))

(defn remove-field [db a ids]
  (let [edits (js/Map.)]
    (doseq [e ids] (.set edits e (disj (get (:directory db) e) a)))
    (install-fields db edits)))

(defn- stage-column [edits db a changes]
  (if (empty? changes)
    db
    (let [spec (get-in db [:schema a])
          derived? (contains? (:derived db) a)
          _ (when derived?
              (doseq [[[e v] w] changes :when (pos? w)]
                (check-id e)
                (check-value spec a v)))
          t (storage/apply-delta (table db a) changes)
          many? (:many? spec)
          dir (:directory db)
          touched (reduce-kv
                   (fn [m [e v] w]
                     (when (and (:unique? spec) (pos? w)) (check-unique spec a t v))
                     (assoc m e (or (pos? w) (get m e false))))
                   {} changes)]
      (reduce-kv
       (fn [_ e added?]
         (when (and derived? (not many?) added? (> (count (storage/lookup t e)) 1))
           (throw (ex-info "Derived attribute produced multiple values" {:attribute a :id e})))
         (let [fields (or (.get edits e) (get dir e) #{})]
           (if added?
             (when-not (contains? fields a) (.set edits e (conj fields a)))
             (when (or (not many?) (empty? (storage/lookup t e)))
               (.set edits e (disj fields a))))))
       nil touched)
      (assoc-in db [:tables a] t))))

(defn publish
  "Commit all base columns together. Publish derived columns individually
   in dependency order so downstream readers see a complete snapshot."
  ([db delta]
   (let [edits (js/Map.)]
     (install-fields (reduce-kv (partial stage-column edits) db delta) edits)))
  ([db a changes]
   (let [edits (js/Map.)]
     (install-fields (stage-column edits db a changes) edits))))

(defn pull [db attrs e]
  (check-id e)
  (when-not (vector? attrs)
    (throw (ex-info "Pull expects an attribute vector" {:attrs attrs})))
  (let [present (get (:directory db) e)
        all? (= '[*] attrs)
        schema (:schema db)]
    ;; The directory already names exactly the attributes of this entity.
    ;; Explicit requests must still check unknown names, even on a miss.
    (reduce
     (fn [m a]
       (if (= a :db/id)
         m
         (let [t (table db a)]
           (if (or all? (contains? present a))
             (assoc m a (if (:many? (get schema a))
                          (storage/lookup t e)
                          (storage/lookup-one t e)))
             m))))
     (when present {:db/id e}) (if all? present attrs))))

(defn pull-many [db attrs ids]
  (when-not (vector? attrs)
    (throw (ex-info "Pull expects an attribute vector" {:attrs attrs})))
  (let [all? (= attrs '[*])
        fields (when-not all? (disj (set attrs) :db/id))
        ids (to-array ids)
        n (alength ids)]
    (doseq [a fields] (table db a))
    (cond
      (zero? n) []
      all? (mapv #(pull db attrs %) ids)
      :else
      (let [rows (js/Array. n)
            dir (:directory db)
            ordered? (loop [i 0 prev 0 ordered? true]
                       (if (== i n) ordered?
                           (let [e (aget ids i)]
                             (check-id e)
                             (aset rows i (when (contains? dir e) {:db/id e}))
                             (recur (inc i) e (and ordered? (<= prev e))))))
            ;; Avoid sorting a small scattered request or walking thousands
            ;; of intervening blocks for distant, already ordered IDs.
            points? (and (< n 128)
                         (or (not ordered?) (> (- (aget ids (dec n)) (aget ids 0)) (* 512 n))))
            order (when-not (or ordered? points?)
                    (let [order (js/Uint32Array. n)]
                      (dotimes [i n] (aset order i i))
                      (.sort order (fn [i j] (- (aget ids i) (aget ids j))))))]
        (doseq [a fields]
          (let [t (get (:tables db) a) many? (get-in db [:schema a :many?])]
            (if points?
              (dotimes [i n]
                (when-let [row (aget rows i)]
                  (let [e (aget ids i)
                        v (if many? (storage/lookup t e) (storage/lookup-one t e))]
                    (when (if many? (seq v) (some? v))
                      (aset rows i (assoc row a v))))))
              (storage/gather! t a many? ids order rows))))
        (vec rows)))))
