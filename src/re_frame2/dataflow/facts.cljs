(ns re-frame2.dataflow.facts
  "Resolve an ordered transaction against its parent, then publish net changes."
  (:require [clojure.set :as set]
            [re-frame2.dataflow.storage :as storage]))

(defn- id? [x]
  (and (js/Number.isInteger x) (<= 1 x 4294967295)))

(defn- immutable? [x]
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
                 (every? boolean? (vals (select-keys spec [:many? :index? :unique?]))))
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
  (or (get pending [a e]) (storage/lookup (table db a) e)))

(defn- edit [db pending op e a v]
  (check-id e)
  (let [spec (check-base db a)]
    (check-value spec a v)
    (assoc pending [a e]
           (case op
             :db/add (if (:many? spec)
                       (conj (values-at db pending a e) v) #{v})
             :db/retract (disj (values-at db pending a e) v)))))

(defn- entity-map [db pending row]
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
           (reduce #(edit db %1 :db/add e a %2) acc value))
         :else (edit db acc :db/add e a value)))
     pending row)))

(defn- retract-entity [db pending e]
  (check-id e)
  ;; Include both incoming edges in the old indexes and changes earlier in this batch.
  (let [out (remove (:derived db) (get-in db [:directory e]))
        initial (reduce #(assoc %1 [%2 e] #{}) pending out)
        inbound (reduce-kv
                 (fn [p a spec]
                   (if (and (= :ref (:type spec)) (not (contains? (:derived db) a)))
                     (reduce #(edit db %1 :db/retract %2 a e)
                             p (storage/seek-value (table db a) e))
                     p)) initial (:schema db))]
    (reduce-kv
     (fn [p [a id :as k] vs]
       (cond (= id e) (assoc p k #{})
             (= :ref (get-in db [:schema a :type])) (assoc p k (disj vs e))
             :else p))
     inbound inbound)))

(defn- apply-op [db pending form]
  (cond
    (map? form) (entity-map db pending form)
    (vector? form)
    (let [[op e a v] form]
      (cond
        (and (= 4 (count form)) (#{:db/add :db/retract} op)) (edit db pending op e a v)
        (and (= 3 (count form)) (= :db/retract op))
        (do (check-id e) (check-base db a) (assoc pending [a e] #{}))
        (and (= 2 (count form)) (= :db/retractEntity op)) (retract-entity db pending e)
        :else (throw (ex-info "Invalid transaction operation" {:op form}))))
    :else (throw (ex-info "Expected a vector operation or entity map" {:op form}))))

(defn transaction [db tx]
  (when-not (sequential? tx)
    (throw (ex-info "Expected a sequence of operations" {})))
  (reduce-kv
   (fn [d [a e] after]
     (let [before (storage/lookup (table db a) e)]
       (if (= before after)
         d
         (let [changes (reduce #(assoc %1 [e %2] -1) (get d a {}) (set/difference before after))]
           (assoc d a (reduce #(assoc %1 [e %2] 1) changes (set/difference after before)))))))
   {} (reduce (partial apply-op db) {} tx)))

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
          many? (:many? spec)
          derived-one? (and (not many?) (contains? (:derived db) a))
          directory
          (reduce-kv
           (fn [m [e v] weight]
             (when (and (pos? weight) (:unique? spec) (> (count (storage/seek-value t v)) 1))
               (throw (ex-info "Unique value already in use" {:attribute a :value v})))
             (when (and derived-one? (pos? weight) (> (count (storage/lookup t e)) 1))
               (throw (ex-info "Derived attribute produced multiple values" {:attribute a :id e})))
             (cond
               (pos? weight) (update m e (fnil conj #{}) a)
               (seq (storage/lookup t e)) m
               :else (let [ks (disj (get m e) a)]
                       (if (seq ks) (assoc m e ks) (dissoc m e)))))
           (:directory db) changes)]
      (-> db (assoc-in [:tables a] t) (assoc :directory directory)))))

(defn pull [db attrs e]
  (check-id e)
  (when-not (vector? attrs)
    (throw (ex-info "Pull expects an attribute vector" {:attrs attrs})))
  (let [present (get-in db [:directory e])
        requested (if (= '[*] attrs) present attrs)]
    (doseq [a requested :when (not= :db/id a)] (table db a))
    (when present
      (reduce
       (fn [m a]
         (if (contains? present a)
           (let [vs (storage/lookup (table db a) e)]
             (assoc m a (if (get-in db [:schema a :many?]) vs (first vs))))
           m))
       {:db/id e} requested))))
