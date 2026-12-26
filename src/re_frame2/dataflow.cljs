(ns re-frame2.dataflow
  "Immutable columnar EAV databases and incrementally maintained views."
  (:refer-clojure :exclude [derive])
  (:require [re-frame2.dataflow.reachability :as reach]
            [re-frame2.dataflow.facts :as facts]
            [re-frame2.dataflow.flow :as flow]
            [re-frame2.dataflow.query :as query]
            [re-frame2.dataflow.storage :as storage]
            [re-frame2.dataflow.transition :as transition]))

(defn empty-db
  "Create a snapshot. Each keyword in schema declares one typed EV table."
  [schema]
  (when-not (map? schema)
    (throw (ex-info "Schema must be a map" {})))
  ;; Keep the fixed set of fields in comparison order. A changed column
  ;; usually differs at a block token, before a directory or join is walked.
  (reduce-kv facts/add-attribute
             (array-map :tables {} :schema {} :order [] :directory {} :field-sets {}
                        :plans {} :derived #{} :views {} :arrangements {})
             schema))

(defn pull
  "Return the requested attributes of an entity or nil for a missing entity.
   Use '[*] for every attribute. Many-valued fields are sets."
  [db attrs id]
  (facts/pull db attrs id))

(defn pull-many
  "Return one pull result per ID in caller order, including repeated IDs
   and nil for each missing entity. Explicit fields can be read in batches."
  [db attrs ids]
  (facts/pull-many db attrs ids))

(defn datoms
  "Sequence of [entity value] pairs for an attribute in entity order."
  [db attr]
  (storage/entries (facts/table db attr)))

(defn q
  "Run a fresh Datalog query. Returns a set of tuples."
  [query db & inputs]
  (query/batch db (query/compile-query db query inputs)))

(defn view
  "Read a materialised relation. Its identity survives net-zero result changes."
  [db k]
  (or (get-in db [:views k])
      (throw (ex-info "Unknown view" {:view k}))))

(defn- check-name [db k]
  (when (or (not (keyword? k)) (= k :db/id)
            (contains? (:schema db) k) (contains? (:plans db) k))
    (throw (ex-info "Invalid or duplicate view name" {:name k}))))

(defn- install [db k spec plan tuples]
  (let [db (if spec
             (do
               (when-not (= 2 (:width plan))
                 (throw (ex-info "Derived attributes require [entity value] results" {:view k})))
               (-> db (facts/add-attribute k spec)
                   (update :derived conj k)
                   (facts/publish k (zipmap tuples (repeat 1)))))
             db)]
    (-> db
        (assoc-in [:plans k] plan)
        (assoc-in [:views k] tuples)
        (update :order conj k))))

(defn- register [db k spec query inputs]
  (check-name db k)
  (let [[prepared loaded] (flow/prepare db query inputs)]
    (install prepared k spec (assoc loaded :inputs (vec inputs))
             (get-in loaded [:projection :result]))))

(defn materialise
  "Attach a named query. Previously registered views are available via
   [(:view :view-name) ?x ...]."
  [db k query & inputs]
  (register db k nil query inputs))

(defn derive
  "Maintain a two-column query as a read-only attribute and a named view."
  [db k spec query & inputs]
  (when-not (map? spec)
    (throw (ex-info "Derived attributes require a specification" {:attribute k})))
  (register db k spec query inputs))

(defn closure
  "Derive all pairs reachable through one or more edges of a reference attribute."
  [db k attr]
  (check-name db k)
  (when-not (= :ref (get-in db [:schema attr :type]))
    (throw (ex-info "Closure needs a reference attribute" {:attribute attr})))
  (let [state (reach/build (datoms db attr))]
    (install db k {:type :ref :many? true}
             {:source attr :deps #{attr} :width 2 :reach state}
             (set (reach/pairs state)))))

(defn- adjust [tuples delta]
  (reduce-kv (fn [s row w] (if (pos? w) (conj s row) (disj s row))) tuples delta))

(defn- advance-plan [before {:keys [db updates] :as acc} k]
  (let [{:keys [deps reach source] :as plan} (get-in db [:plans k])]
    (if-not (some #(contains? updates %) deps)
      acc
      (let [[next-plan delta stats]
            (if reach
              (let [[next-reach output info] (reach/advance reach (get updates source))]
                [(assoc plan :reach next-reach) output info])
              (flow/advance before db plan updates))
            acc (cond-> (assoc-in acc [:work k] stats)
                  (not (identical? plan next-plan)) (assoc-in [:db :plans k] next-plan))]
        (if (empty? delta)
          acc
          (let [derived? (contains? (:derived db) k)
                result (if reach (adjust (view db k) delta)
                           (get-in next-plan [:projection :result]))]
            (-> acc
                (assoc-in [:db :views k] result)
                (assoc-in [:updates k] delta)
                (assoc-in [:view-changes k] delta)
                (cond-> derived?
                  (assoc-in [:changes k] delta)
                  derived? (update :db facts/publish k delta))
                (update :db query/maintain k delta))))))))

(defn- step-plan [before acc k]
  (try
    (advance-plan before acc k)
    (catch :default error
      (throw (ex-info (str "Updating view " k " failed. " (ex-message error))
                      (assoc (ex-data error) :view k) error)))))

(defn- finish [db base delta]
  (let [next-db (if (seq (:arrangements base)) (reduce-kv query/maintain base delta) base)
        report (reduce (partial step-plan db)
                       {:db next-db :changes delta :view-changes {} :updates delta :work {}}
                       (when (seq delta) (:order db)))]
    (when (seq delta)
      (transition/record! db (:db report) (:updates report)))
    {:db-before db :db-after (:db report) :changes (:changes report)
     :view-changes (:view-changes report) :work (:work report)}))

(defn with
  "Apply one ordered transaction atomically. Return both snapshots, net
   attribute and view differences, and counts of changes at each active stage."
  [db tx]
  (let [delta (facts/transaction db tx)]
    (finish db (facts/publish db delta) delta)))

(defn db-with
  "Return a child database. The input remains a usable value."
  [db tx]
  (if-let [[base changes] (when (and (empty? (:directory db)) (sequential? tx))
                            (facts/load-initial db tx (transition/observed? db)))]
    (if (seq changes) (:db-after (finish db base changes)) base)
    (:db-after (with db tx))))

(defn table-info
  "Rows, blocks and typed payload bytes. Excludes dictionaries and indexes."
  [db attr]
  (storage/table-info (facts/table db attr)))

(defn retained-info
  "Unique typed buffers and dictionary slots retained by one attribute across snapshots."
  [dbs attr]
  (storage/retained-info (map #(facts/table % attr) dbs)))

(defn string-block
  "Diagnostic copy of the string block containing e, or nil if that fact is absent."
  [db attr e]
  (storage/string-block (facts/table db attr) e))

(defn explain
  "Inspect how a view gets its inputs and how many keys its joins retain."
  [db k]
  (let [{:keys [deps source reach steps histogram projection]} (get-in db [:plans k])]
    (cond-> {:dependencies deps :rows (count (view db k))}
      reach (assoc :closure source)
      histogram (assoc :value-counts {:attribute histogram :groups (count (:support projection))})
      steps (assoc :steps
                   (mapv (fn [step]
                           (assoc (into {} (filter (comp #{:source :access :kind :cols :expr
                                                           :negative? :scan-filter :retain} key)) step)
                                  :left-keys (count (:left step))))
                         steps)))))

(defn- trim-arrangements [db]
  (let [live (for [plan (vals (:plans db))
                   {:keys [access source cols]} (:steps plan)
                   :when (= :arranged access)]
               [source cols])]
    (assoc db :arrangements
           (reduce (fn [out path] (assoc-in out path (get-in (:arrangements db) path)))
                   {} live))))

(defn drop-view
  "Detach a leaf view from this branch. Remove its column if it is derived.
   Dependent views must be removed first."
  [db k]
  (let [tuples (view db k)
        deps (filterv #(contains? (get-in db [:plans % :deps]) k) (:order db))]
    (when (seq deps)
      (throw (ex-info "View still has dependents" {:view k :dependents deps})))
    (let [db (if (contains? (:derived db) k)
               (-> db
                   (update :schema dissoc k)
                   (update :tables dissoc k)
                   (update :derived disj k)
                   (facts/remove-field k (into #{} (map first) tuples)))
               db)]
      (-> db
          (update :order #(filterv (partial not= k) %))
          (update :plans dissoc k)
          (update :views dissoc k)
          (trim-arrangements)))))

(defn snapshot
  "Plain data for archiving and logical comparison. Rebuildable indexes,
   compiled functions and derived tuples are omitted."
  [db]
  (let [schema (apply dissoc (:schema db) (:derived db))]
    {:format :re-frame2.dataflow/v1
     :schema schema
     :facts (into {} (map (fn [a] [a (set (datoms db a))])) (keys schema))
     :definitions
     (mapv (fn [k]
             (let [{:keys [query inputs source reach]} (get-in db [:plans k])]
               (cond
                 reach [:closure k source]
                 (contains? (:derived db) k) [:derive k (get-in db [:schema k]) query inputs]
                 :else [:materialise k query inputs])))
           (:order db))}))

(defn- restore-table [db tx a pairs]
  (let [spec (get-in db [:schema a])
        invalid #(throw (ex-info "Invalid snapshot table" {:attribute a :type (:type spec)}))
        seen (when-not (:many? spec) (js/Set.))]
    (when-not (set? pairs) (invalid))
    (reduce (fn [out pair]
              (when-not (and (vector? pair) (= 2 (count pair))) (invalid))
              (let [[e v] pair]
                ;; The editor allows overwrites. A saved single-valued
                ;; column must already have just one pair per numeric ID.
                (when seen
                  (when (.has seen e) (invalid))
                  (.add seen e))
                (conj! out [:db/add e a v])))
            tx pairs)))

(defn- restore-definition [db form]
  (let [[kind k a b c] form]
    (cond
      (and (= kind :materialise) (= 4 (count form)) (vector? b))
      (apply materialise db k a b)
      (and (= kind :derive) (= 5 (count form)) (vector? c))
      (apply derive db k a b c)
      (and (= kind :closure) (= 3 (count form))) (closure db k a)
      :else (throw (ex-info "Invalid snapshot definition" {:definition form})))))

(defn restore
  "Rebuild a snapshot made by snapshot. Recheck the schema and recompute views."
  [{:keys [format schema facts definitions]}]
  (when-not (and (= format :re-frame2.dataflow/v1)
                 (map? schema) (map? facts) (= (set (keys facts)) (set (keys schema)))
                 (vector? definitions) (every? vector? definitions))
    (throw (ex-info "Invalid snapshot structure or format" {:format format})))
  (let [db (empty-db schema)
        tx (persistent! (reduce-kv (partial restore-table db) (transient []) facts))]
    (reduce restore-definition (db-with db tx) definitions)))
