(ns re-frame2.dataflow.facts
  "Resolve an ordered transaction against its parent, then publish net changes."
  (:require [clojure.set :as set]
            [re-frame2.dataflow.storage :as storage]))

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

(defn- load-column [db a cells]
  (let [spec (get-in db [:schema a])
        rows (array)]
    (.forEach cells (if (:many? spec)
                      (fn [vs e] (doseq [v vs] (.push rows [e v])))
                      (fn [v e] (.push rows [e v]))))
    (let [t (storage/load-table (table db a) rows)]
      (when (:unique? spec)
        (dotimes [i (alength rows)] (check-unique spec a t (second (aget rows i)))))
      (assoc-in db [:tables a] t))))

(defn- stage-additions
  "Allocate only for attributes that occur in this batch. All scratch maps
   are private to this call."
  [db tx]
  (let [columns (volatile! {})
        add (fn [directory e a v]
              (let [spec (check-base db a)
                    cells (or (get @columns a)
                              (get (vswap! columns assoc a (js/Map.)) a))]
                (check-value spec a v)
                ;; Numeric IDs have JS map equality. Values, including :any,
                ;; use ClojureScript equality for cardinality-many membership.
                (.set cells e (if (:many? spec) (conj (or (.get cells e) #{}) v) v))
                (assoc! directory e (conj (get directory e #{}) a))))
        directory (reduce (fn [dir form]
                            (if (map? form)
                              (entity-map db dir form add)
                              (let [[_ e a v] form] (check-id e) (add dir e a v))))
                          (transient {}) tx)]
    (if (zero? (count directory))
      db
      (reduce-kv load-column (assoc db :directory (persistent! directory)) @columns))))

(defn load-initial
  "An empty database without readers needs neither a change report nor old
   facts. Check for retractions before staging any columns. Return nil for a
   mixed transaction so the ordered editor handles it once."
  [db tx]
  (when (every? addition? tx) (stage-additions db tx)))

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

(defn publish
  "Install one net attribute change. Check constraints against the complete new table."
  [db a changes]
  (if (empty? changes)
    db
    (let [spec (get-in db [:schema a])
          _ (when (contains? (:derived db) a)
              (doseq [[[e v] w] changes :when (pos? w)]
                (check-id e)
                (check-value spec a v)))
          t (storage/apply-delta (table db a) changes)
          derived-one? (and (not (:many? spec)) (contains? (:derived db) a))
          touched (reduce-kv
                   (fn [m [e v] w]
                     (when (and (:unique? spec) (pos? w)) (check-unique spec a t v))
                     (assoc m e (or (pos? w) (get m e false))))
                   {} changes)
          directory
          (reduce-kv
           (fn [m e added?]
             (when (and derived-one? added? (> (count (storage/lookup t e)) 1))
               (throw (ex-info "Derived attribute produced multiple values" {:attribute a :id e})))
             (cond
               (and added? (contains? (get m e) a)) m
               added? (update m e (fnil conj #{}) a)
               (seq (storage/lookup t e)) m
               :else (let [ks (disj (get m e) a)]
                       (if (seq ks) (assoc m e ks) (dissoc m e)))))
           (:directory db) touched)]
      (-> db (assoc-in [:tables a] t) (assoc :directory directory)))))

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
