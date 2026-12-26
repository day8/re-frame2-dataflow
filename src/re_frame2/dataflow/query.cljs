(ns re-frame2.dataflow.query
  "Compile a finite, data-only Datalog subset. Both evaluators share the
   language and row matcher. Batch evaluation never uses incremental state."
  (:require [clojure.string :as str]
            [re-frame2.dataflow.comparison :as cmp]
            [re-frame2.dataflow.facts :as facts]
            [re-frame2.dataflow.histogram :as histogram]
            [re-frame2.dataflow.project :as project]
            [re-frame2.dataflow.storage :as storage]))

(defn- fail [reason form]
  (throw (ex-info reason {:form form})))

(defn variable? [term]
  (and (symbol? term) (str/starts-with? (name term) "?")))

(defn- resolve-term [row t]
  (if (variable? t) (get row t) t))

(defn- sections [query]
  (when-not (vector? query) (fail "Queries must be vectors" query))
  (second
   (reduce
    (fn [[part parts] x]
      (if (keyword? x)
        (do
          (when (or (not (#{:find :with :in :where} x)) (contains? parts x))
            (fail "Unexpected or duplicate query section" x))
          [x (assoc parts x [])])
        (if part [part (update parts part conj x)] (fail "Missing query section" x))))
    [nil {}] query)))

(def ^:private arithmetic {'+ + '- - '* * '/ /})

(defn- expression [bound [expr output :as clause]]
  (let [[op x y] expr
        pred (cmp/predicates op)
        f (or pred (arithmetic op))]
    (when-not (and f (= 3 (count expr)) (= (if pred 1 2) (count clause))
                   (or pred (and (variable? output) (not (contains? bound output))))
                   (every? #(and (some? %) (not= '_ %)
                                 (or (not (variable? %)) (contains? bound %))) [x y]))
      (fail "Expected a binary predicate or an arithmetic expression with a fresh output" clause))
    (let [text? (cmp/text op)
          numeric? (not (or text? (#{'= 'not=} op)))]
      {:kind :expression
       :next-bound (if pred bound (conj bound output))
       :expr expr
       :run (fn [binding]
              (let [a (resolve-term binding x)
                    b (resolve-term binding y)]
                (when (and text? (not (and (string? a) (string? b))))
                  (fail "Expected two strings" expr))
                (when (and numeric? (not (and (number? a) (number? b))))
                  (fail "Expected numeric operands" expr))
                (if pred
                  (when (f a b) binding)
                  (let [value (f a b)]
                    (when-not (js/Number.isFinite value)
                      (fail "Non-finite arithmetic result" expr))
                    (assoc binding output value)))))})))

(defn- pattern [db bound clause negative?]
  (when-not (vector? clause) (fail "Expected a fact pattern" clause))
  (let [[e a v] clause
        from-view? (seq? e)
        [source terms]
        (if from-view?
          (let [[marker name] e]
            (when-not (and (= :view marker) (= 2 (count e)) (get-in db [:plans name])
                           (= (dec (count clause)) (get-in db [:plans name :width])))
              (fail "Unknown view or invalid tuple width" clause))
            [name (subvec clause 1)])
          (do
            (when-not (and (= 3 (count clause)) (contains? (:schema db) a))
              (fail "Expected [entity known-attribute value]" clause))
            [a [e v]]))
        vars (set (filter variable? terms))
        known? (fn [t] (and (not= '_ t) (or (not (variable? t)) (contains? bound t))))
        cols (vec (keep-indexed #(when (known? %2) %1) terms))
        key-terms (mapv terms cols)
        access (cond
                 (empty? cols) :scan
                 (= (count cols) (count terms)) :exact
                 (not (contains? (:tables db) source)) :arranged
                 (= cols [0]) :entity
                 (get-in db [:schema source :index?]) :reverse
                 (and (empty? bound) (not (variable? (second terms)))) :literal
                 :else :arranged)]
    (when (or (some nil? terms) (and negative? (not (every? bound vars))))
      (fail "Negation requires bound variables or wildcards. Nil is not a fact." clause))
    {:kind :pattern :source source :terms terms :cols cols
     :negative? negative? :access access :next-bound (into bound vars)
     :left-key (fn [binding] (mapv #(resolve-term binding %) key-terms))
     :right-key (fn [row] (mapv row cols))}))

(defn- compile-clause [db bound clause]
  (cond
    (and (seq? clause) (= 'not (first clause)) (= 2 (count clause)))
    (pattern db bound (second clause) true)
    (and (vector? clause) (seq? (first clause)) (not= :view (ffirst clause)))
    (expression bound clause)
    :else (pattern db bound clause false)))

(defn- select-scan [db seed [p guard :as steps]]
  ;; Scan an initial comparison directly on typed buffers or dictionary entries.
  ;; Keep the ordinary expression in the differential program for later edits.
  (let [[op t y] (:expr guard)
        c (resolve-term seed y)
        [e v] (:terms p)]
    (if (and (= :scan (:access p)) (not (:negative? p))
             (contains? (:tables db) (:source p))
             (variable? v) (= t v) (not= e v)
             (or (not (variable? y)) (contains? seed y))
             (cmp/scannable? (get-in db [:schema (:source p) :type]) op c))
      (assoc-in steps [0 :scan-filter] [op c])
      steps)))

(defn- live-variables [terms]
  (into #{} (filter variable?) (tree-seq sequential? seq terms)))

(defn- prune-bindings [steps clauses find with]
  ;; A discarded variable may have several witnesses. The edge still carries
  ;; their weight, so a later retraction cannot erase a surviving answer.
  (loop [i (dec (count steps)) live (live-variables [find with]) out steps]
    (if (neg? i)
      out
      (let [bound (:next-bound (steps i))
            keep-vars (filterv live bound)]
        (recur (dec i) (into live (live-variables (clauses i)))
               (if (= (count bound) (count keep-vars)) out
                   (assoc-in out [i :retain] keep-vars)))))))

(defn- realise-form [form]
  ;; Query operators are lists of at most three items. Copy computed forms
  ;; before retaining them and bound the read even for a lazy infinite seq.
  (cond
    (vector? form) (mapv realise-form form)
    (seq? form) (do
                  (when (and (not (list? form)) (> (bounded-count 4 form) 3))
                    (fail "Invalid computed query form" :query))
                  (apply list (map realise-form form)))
    :else form))

(defn- data-query [query]
  (if (facts/immutable? query)
    query
    (let [copy (realise-form query)]
      (when-not (facts/immutable? copy)
        (fail "Queries and inputs must use immutable finite values" :query))
      copy)))

(defn compile-query [db query inputs]
  (when-not (every? facts/immutable? inputs)
    (fail "Queries and inputs must use immutable finite values" :query))
  (let [query (data-query query)
        {:keys [find where in with]} (sections query)
        params (vec (rest in))]
    (when-not (and (seq where) (seq find) (or (nil? in) (= '$ (first in)))
                   (every? variable? params) (= (count inputs) (count params) (count (set params)))
                   (not-any? nil? inputs))
      (fail "Expected :find, :where and matching scalar :in arguments" query))
    (let [steps (reduce (fn [steps clause]
                          (let [bound (or (:next-bound (peek steps)) (set params))]
                            (conj steps (compile-clause db bound clause))))
                        [] where)
          seed (zipmap params inputs)
          {:keys [source access terms negative?]} (first steps)
          [e v] terms
          plan {:query query :seed seed :width (count find)
                :steps (prune-bindings (select-scan db seed steps) where find with)
                :deps (into #{} (keep :source) steps)
                :projection (project/compile-find find (or with []) (:next-bound (peek steps)))}]
      (if (and (= 1 (count steps)) (= access :scan) (not negative?)
               (contains? (:tables db) source) (variable? e) (variable? v) (not= e v)
               (histogram/fits? find e v))
        (assoc plan :histogram source)
        plan))))

(defn unify [terms binding row]
  (loop [b binding i 0]
    (if (= i (count terms))
      b
      (let [term (nth terms i)
            x (nth row i)]
        (cond
          (= term '_) (recur b (inc i))
          (and (variable? term) (not (contains? b term))) (recur (assoc b term x) (inc i))
          (= x (resolve-term b term)) (recur b (inc i))
          :else nil)))))

(defn- rows [db source]
  (if-let [t (get-in db [:tables source])]
    (storage/entries t)
    (get-in db [:views source])))

(defn- alter-index [index k row w]
  (if (pos? w)
    (update index k (fnil conj #{}) row)
    (let [remaining (disj (get index k) row)]
      (if (seq remaining) (assoc index k remaining) (dissoc index k)))))

(defn arrange
  "Build each required lookup once. Attributes already sorted by E or
   indexed by V use their native access path."
  ([db steps] (arrange db steps nil))
  ([db steps reuse]
   (reduce (fn [d {:keys [access source cols right-key]}]
             (if (and (= access :arranged) (not (get-in d [:arrangements source cols])))
               (let [index (or (when reuse (reuse source cols))
                               (reduce #(alter-index %1 (right-key %2) %2 1)
                                       {} (rows d source)))]
                 (assoc-in d [:arrangements source cols] index))
               d))
           db steps)))

(defn maintain
  ([db source delta] (maintain db source delta nil))
  ([db source delta reuse]
   (if-let [indexes (get-in db [:arrangements source])]
     (assoc-in db [:arrangements source]
               (reduce-kv
                (fn [m cols index]
                  (assoc m cols
                         (or (when reuse (reuse source cols))
                             (reduce-kv #(alter-index %1 (mapv %2 cols) %2 %3) index delta))))
                {} indexes))
     db)))

(defn candidates [db {:keys [source access cols scan-filter]} key]
  (let [t (get-in db [:tables source])
        x (first key)]
    (case access
      :scan (if scan-filter
              (storage/scan t (first scan-filter) (second scan-filter))
              (rows db source))
      :entity (when (number? x) (map #(vector x %) (storage/lookup t x)))
      :reverse (map #(vector % x) (storage/seek-value t x))
      :literal (storage/scan t '= x)
      :arranged (get-in db [:arrangements source cols key])
      :exact (when (if t
                     (and (number? x) (contains? (storage/lookup t x) (second key)))
                     (contains? (get-in db [:views source]) key))
               [key]))))

(defn- extend-row [db {:keys [left-key terms negative?] :as step} binding]
  (let [matches (keep #(unify terms binding %) (candidates db step (left-key binding)))]
    (if negative? (when (empty? matches) [binding]) matches)))

(defn- membership-prefix
  "Compile independent constraints on a common entity into ordered ID scans.
   Stop as soon as any other variable has to survive a scan."
  [db steps seed]
  (let [entity (first (:terms (first steps)))]
    (when (and (variable? entity) (not (contains? seed entity)))
      (loop [i 0 scans []]
        (let [{:keys [source negative? terms retain]} (get steps i)
              [e v] terms
              guard (get steps (inc i))
              [op x y] (:expr guard)
              k (resolve-term seed y)
              kind (get-in db [:schema source :type])
              scan (when (and (= e entity) (not negative?) (not= e v)
                              (contains? (:tables db) source))
                     (cond
                       (= v '_) [source nil nil]
                       (or (not (variable? v)) (contains? seed v))
                       [source '= (resolve-term seed v)]
                       (and retain (not (some #{v} retain))) [source nil nil]
                       (and (= x v) (:retain guard)
                            (not (some #{v} (:retain guard)))
                            (or (not (variable? y)) (contains? seed y))
                            (cmp/scannable? kind op k))
                       [source op k]))]
          (if scan
            (recur (+ i (if (and (variable? v) (not (contains? seed v)) (second scan)) 2 1))
                   (conj scans scan))
            (when (seq scans)
              {:entity entity :scans scans :tail (subvec steps i)})))))))

(defn- matching-ids [db scans]
  (reduce
   (fn [acc [a op k]]
     (if (and acc (zero? (alength acc)))
       (reduced acc)
       (let [ids (storage/select-ids (get-in db [:tables a]) op k)]
         (if acc (storage/intersect-ids! acc ids) ids))))
   nil scans))

(defn- entity-join [table [entity value] negative? bindings]
  ;; :entity fixes the ID and leaves only a fresh variable or wildcard.
  ;; A scalar read avoids allocating a key, a singleton set and a row.
  (let [read (storage/column-reader table)]
    (keep (fn [b]
            (let [e (resolve-term b entity)
                  v (when (number? e) (read e))]
              (if negative?
                (when (nil? v) b)
                (when (some? v) (if (= '_ value) b (assoc b value v))))))
          bindings)))

(defn- run-tail [db seed-rows steps projection]
  (let [prepared (volatile! (assoc db :arrangements {}))
        results (reduce (fn [bs {:keys [kind run access source terms negative?] :as step}]
                          (cond
                            (= kind :expression) (keep run bs)
                            (and (= access :entity) (not (get-in db [:schema source :many?])))
                            (entity-join (get-in db [:tables source]) terms negative? bs)
                            (= access :arranged)
                            (when-let [rows (seq bs)]
                              ;; One incoming key needs just a single scan.
                              (if (and (get-in db [:tables source]) (nil? (next rows)))
                                (extend-row db (assoc step :access :literal) (first rows))
                                (let [indexed (vswap! prepared arrange [step])]
                                  (mapcat #(extend-row indexed step %) rows))))
                            :else (mapcat #(extend-row db step %) bs)))
                        seed-rows steps)]
    (project/batch projection results)))

(defn- grouped-scan [db seed entity tail terms]
  ;; Permit one EV pair to supply the group key anywhere among independent
  ;; membership scans. A shared variable or :with witness survives pruning,
  ;; so membership-prefix will leave a tail and we keep the ordinary join.
  (let [{:keys [source negative?] [e v] :terms} (first tail)]
    (when (and (not negative?) (contains? (:tables db) source)
               (variable? e) (or (nil? entity) (= e entity)) (not (contains? seed e))
               (variable? v) (not= e v) (not (contains? seed v))
               (histogram/fits? terms e v))
      (let [rest-steps (subvec tail 1)
            more (when (seq rest-steps) (membership-prefix db rest-steps seed))]
        (when (or (empty? rest-steps) (and (= e (:entity more)) (empty? (:tail more))))
          {:source source :scans (:scans more)})))))

(defn- presence-count [db scans]
  ;; Each entity belongs to exactly one live field set. Avoid enumerating
  ;; sets if combinations themselves are numerous relative to the inputs.
  ;; The cap limits work on diverse schemas. It never determines an answer.
  (let [pool (:field-sets db) n (count pool)]
    (when (and (<= n 32)
               (every? (fn [[a op]] (and (nil? op)
                                         (or (<= n 4) (<= n (get-in db [:tables a :rows]))))) scans))
      (let [attrs (mapv first scans)]
        (reduce-kv (fn [total fields [_ size]]
                     (if (every? #(contains? fields %) attrs) (+ total size) total))
                   0 pool)))))

(defn- count-members [db scans]
  (let [[[a op k] [b op2 v]] scans
        tables (:tables db)]
    (cond
      (and (= 1 (count scans)) (not (get-in db [:schema a :many?])))
      (storage/count-matches (get tables a) op k)
      (nil? op) (presence-count db scans)
      (= 2 (count scans))
      (cond
        (and (= op '=) (not= :int (:type (get tables a))))
        (storage/paired-count (get tables b) op2 v (get tables a) k)
        (= op2 '=) (storage/paired-count (get tables a) op k (get tables b) v)))))

(defn- count-result [terms n]
  (if (pos? n) #{(mapv (constantly n) terms)} #{}))

(defn- disjoint-count [db entity scans tail {:keys [terms basis]}]
  ;; A single-valued reference puts each child in at most one reverse
  ;; bucket. Counting a child plus any other witness is a different query.
  (let [{:keys [source access negative?] [child parent] :terms} (first tail)]
    (when (and (= access :reverse) (not negative?) (= parent entity)
               (variable? child) (not= child parent)
               (= [child] basis) (histogram/counts-only? terms child)
               (= :ref (get-in db [:schema source :type]))
               (not (get-in db [:schema source :many?])))
      (let [index (get-in db [:tables source :index])
            ids (matching-ids db scans)]
        (count-result terms
                      (loop [i 0 n 0]
                        (if (== i (alength ids)) n
                            (recur (inc i) (+ n (count (get index (aget ids i))))))))))))

(defn- project-members [db scans terms count?]
  ;; A single reverse lookup already has unique IDs and their cardinality.
  ;; Only an intersection or an ordered consumer needs a sorted vector.
  (let [[a op k] (first scans)
        index (when (and (= 1 (count scans)) (= '= op)) (get-in db [:tables a :index]))
        hits (when index (get index k #{}))
        total (when count? (if index (count hits) (count-members db scans)))
        ids (when (nil? total) (or hits (matching-ids db scans)))]
    (cond
      count? (count-result terms (or total (alength ids)))
      index (persistent! (reduce (fn [out e] (conj! out [e])) (transient #{}) ids))
      :else (loop [i 0 out (transient #{})]
              (if (== i (alength ids))
                (persistent! out)
                (recur (inc i) (conj! out [(aget ids i)])))))))

(defn- projection-columns
  "Each free value comes from exactly one single-valued column of the
   same entity. Only total comparisons against constants may move earlier."
  [db steps seed]
  (let [entity (first (:terms (first steps)))]
    (when (and (variable? entity) (not (contains? seed entity)))
      (loop [i 0 bound #{entity} filters [] fields []]
        (if (= i (count steps))
          (into filters fields)
          (let [{:keys [source terms negative?]} (steps i)
                [e v] terms
                table (get-in db [:tables source])
                free? (and (variable? v) (not (contains? seed v)))
                [op x y] (:expr (get steps (inc i)))
                k (resolve-term seed y)
                guarded? (and free? (= x v)
                              (or (not (variable? y)) (contains? seed y))
                              (cmp/scannable? (:type table) op k))]
            (when (and table (= entity e) (not negative?)
                       (not (get-in db [:schema source :many?]))
                       (not (contains? bound v)))
              (let [column (cond
                             guarded? [table op k v]
                             free? [table nil nil v]
                             (= '_ v) [table nil nil nil]
                             :else [table '= (resolve-term seed v) nil])
                    filter? (or guarded? (not free?))]
                (recur (+ i (if guarded? 2 1)) (if free? (conj bound v) bound)
                       (if filter? (conj filters column) filters)
                       (if filter? fields (conj fields column)))))))))))

(defn- project-columns [columns entity seed terms]
  ;; Slots are private scratch for one result. Missing values eliminate a
  ;; row, including when the output omits that column. False is a value.
  (let [[[table op k] & more] columns
        values (js/Array. (inc (count columns)))
        readers (into-array (map (fn [[t op k]]
                                   (let [read (storage/column-reader t)]
                                     (if-let [pred (cmp/predicates op)]
                                       (fn [e] (let [x (read e)] (when (and (some? x) (pred x k)) x)))
                                       read))) more))
        slots (into {entity 0} (map-indexed (fn [i [_ _ _ v]] [v (inc i)]) columns))
        positions (mapv #(or (get slots %) (dec (.push values (seed %)))) terms)
        emit (fn [out e v]
               (aset values 0 e)
               (aset values 1 v)
               (loop [i 0]
                 (if (== i (alength readers))
                   (conj! out (mapv #(aget values %) positions))
                   (if-some [x ((aget readers i) e)]
                     (do (aset values (+ 2 i) x) (recur (inc i)))
                     out))))]
    (persistent! (storage/reduce-matches table op k emit (transient #{})))))

(defn- scan-batch [db {:keys [seed steps projection]}]
  (let [{:keys [entity scans tail] :or {tail steps}} (membership-prefix db steps seed)
        terms (:terms projection)
        group (when (and (:basis projection) (seq tail)) (grouped-scan db seed entity tail terms))
        columns (when (and (nil? (:basis projection)) (seq tail))
                  (projection-columns db steps seed))
        buckets (when (and scans (= 1 (count tail)) (:basis projection))
                  (disjoint-count db entity scans tail projection))]
    (cond
      buckets buckets
      group
      (let [all (into (or scans []) (:scans group))
            table (get-in db [:tables (:source group)])
            counts (when (= 1 (count all))
                     (let [[a op k] (first all)]
                       (storage/grouped-matches (get-in db [:tables a]) op k table)))]
        (histogram/batch (or counts (storage/selected-counts table (matching-ids db all))) terms))

      (and scans (empty? tail)
           (or (= [entity] terms) (histogram/counts-only? terms entity)))
      (project-members db scans terms (some? (:basis projection)))

      columns
      (project-columns columns (first (:terms (first steps))) seed terms)

      scans
      (let [ids (matching-ids db scans)]
        (run-tail db (map #(assoc seed entity (aget ids %)) (range (alength ids)))
                  tail projection))

      ;; A filter attached to the first scan has already checked its guard.
      :else
      (run-tail db [seed] (if (:scan-filter (first steps))
                            (cons (first steps) (subvec steps 2))
                            steps)
                projection))))

(defn batch [db {:keys [histogram projection] :as plan}]
  (if histogram
    (histogram/batch (storage/value-counts (get-in db [:tables histogram])) (:terms projection))
    (scan-batch db plan)))
