(ns re-frame2.dataflow.project
  "Projection and incremental grouped aggregates over weighted bindings.")

(def ^:private operations '#{sum avg min max count count-distinct})

(defn compile-find
  "Check result variables once. Each non-aggregate term is a grouping key."
  [terms with-vars bound]
  (let [known? #(and (symbol? %) (contains? bound %))
        aggregate? #(and (seq? %) (= 2 (count %))
                         (operations (first %)) (known? (second %)))]
    (when-not (seq terms)
      (throw (ex-info "Expected at least one :find term" {})))
    (doseq [t terms]
      (when-not (or (known? t) (aggregate? t))
        (throw (ex-info "Invalid :find term or unbound variable" {:term t}))))
    (doseq [v with-vars]
      (when-not (known? v)
        (throw (ex-info "Unbound variable in :with" {:variable v}))))
    (let [aggs (filter seq? terms)
          keys (filterv symbol? terms)
          ;; Each argument has at most one frequency index, even when several
          ;; aggregates use it. A simple count needs only the group size.
          measures (reduce (fn [m [op v]]
                             (case op
                               count m
                               count-distinct (update m v #(or % :distinct))
                               (min max) (update m v #(if (= :sum %) % :ordered))
                               (assoc m v :sum)))
                           {} aggs)]
      {:terms terms :keys keys :measures measures
       :basis (when (seq aggs) (into [] (distinct) (concat keys (map second aggs) with-vars)))
       :support {} :groups {} :result #{}})))

(defn- finite [x]
  (when-not (js/Number.isFinite x)
    (throw (ex-info "Expected a finite aggregate number" {:value x})))
  x)

(defn- ordered-sum
  "Neumaier summation in ascending value order makes rounding independent
   of the join order and of the transactions leading to this snapshot."
  [freq]
  (let [[total correction]
        (reduce (fn [[s c] [x n]]
                  (let [y (* x n)
                        t (+ s y)]
                    [t (+ c (if (>= (js/Math.abs s) (js/Math.abs y))
                              (+ (- s t) y)
                              (+ (- y t) s)))]))
                [0 0] freq)]
    (finite (+ total correction))))

(defn- batch-value [rows [op v]]
  (let [xs (map #(get % v) rows)
        numbers (map finite xs)]
    (case op
      count (count rows)
      count-distinct (count (set xs))
      min (reduce min numbers)
      max (reduce max numbers)
      (let [s (ordered-sum (into (sorted-map) (frequencies numbers)))]
        (if (= 'sum op) s (/ s (count rows)))))))

(defn batch
  "Evaluate from scratch. Operates directly on distinct bindings and groups
   without reading incremental state, indexes or weights."
  [{:keys [terms keys basis]} bindings]
  (if basis
    (let [rows (into #{} (map #(select-keys % basis)) bindings)]
      (into #{} (map (fn [[k group]]
                       (mapv #(if (symbol? %) (get k %) (batch-value group %)) terms)))
            (group-by #(select-keys % keys) rows)))
    (into #{} (map #(mapv % terms)) bindings)))

(defn- add-weight [counts row weight]
  (let [n (+ weight (get counts row 0))]
    (when-not (js/Number.isSafeInteger n)
      (throw (ex-info "Inexact support count" {:weight n})))
    (if (zero? n) (dissoc counts row) (assoc counts row n))))

(defn- memberships
  "Project before distinct. A row can lose one derivation and gain another
   in this batch without changing the projection's membership."
  [{:keys [terms basis support]} changes]
  (let [projected (reduce-kv
                   (fn [m b w]
                     (add-weight m (if basis (select-keys b basis) (mapv b terms)) w))
                   {} changes)]
    (reduce-kv
     (fn [[counts delta] row w]
       (let [updated (add-weight counts row w)]
         (when (neg? (get updated row 0))
           (throw (ex-info "Cannot retract an absent result" {:row row})))
         [updated (cond
                    (not (contains? counts row)) (assoc delta row 1)
                    (not (contains? updated row)) (assoc delta row -1)
                    :else delta)]))
     [support {}] projected)))

(defn- update-measure [old mode x w]
  (when-not (= :distinct mode) (finite x))
  (let [freq (or (:freq old) (if (= :distinct mode) {} (sorted-map)))
        next-freq (add-weight freq x w)]
    ;; Track the sum of absolute values. While it fits, integer addition and
    ;; removal are exact in any order. A floating group can always be replayed.
    (if (and (= mode :sum) (js/Number.isSafeInteger x)
             (or (nil? old) (:bound old)))
      (let [bound (+ (:bound old 0) (* w (js/Math.abs x)))]
        (if (js/Number.isSafeInteger bound)
          {:freq next-freq :bound bound :sum (+ (:sum old 0) (* w x))}
          {:freq next-freq}))
      {:freq next-freq})))

(defn- edit-group [measures group row w]
  (let [n (+ (:n group 0) w)]
    (when (pos? n)
      (reduce-kv (fn [g v mode]
                   (update g v update-measure mode (get row v) w))
                 (assoc group :n n) measures))))

(defn- finish-group [terms measures k group]
  ;; Resolve each floating sum just once, even if both sum and avg need it.
  ;; The old published tuple is also available for the next retraction.
  (when group
    (let [g (reduce-kv
             (fn [g v mode]
               (if (and (= :sum mode) (nil? (:sum (get g v))))
                 (assoc-in g [v :sum] (ordered-sum (:freq (get g v))))
                 g))
             group measures)
          value (fn [term]
                  (if (symbol? term)
                    (get k term)
                    (let [[op v] term
                          {:keys [freq sum]} (get g v)]
                      (case op
                        count (:n g)
                        count-distinct (count freq)
                        min (ffirst freq)
                        max (ffirst (rseq freq))
                        sum sum
                        avg (/ sum (:n g))))))]
      (assoc g :tuple (mapv value terms)))))

(defn- aggregate [{:keys [keys terms measures groups]} delta]
  ;; Visit a touched group once to publish its net replacement. No intermediate
  ;; aggregate value can leak into the output or a downstream join.
  (let [edits (reduce-kv
               (fn [m row w]
                 (let [k (select-keys row keys)]
                   (assoc m k (edit-group measures (get m k (get groups k)) row w))))
               {} delta)]
    (reduce-kv
     (fn [[next-groups result] k edit]
       (let [g (finish-group terms measures k edit)
             before (:tuple (get groups k))
             after (:tuple g)]
         [(if g (assoc next-groups k g) (dissoc next-groups k))
          (if (= before after)
            result
            (cond-> result
              before (assoc before -1)
              after (assoc after 1)))]))
     [groups {}] edits)))

(defn advance
  "Apply a signed binding batch and return [new-projection tuple-delta].
   Keep the previous result object whenever the visible answer is unchanged."
  [state changes]
  (if (empty? changes)
    [state {}]
    (let [[support delta] (memberships state changes)
          [groups output] (if (:basis state)
                            (aggregate state delta)
                            [(:groups state) delta])
          result (reduce-kv (fn [rows row w]
                              (if (pos? w) (conj rows row) (disj rows row)))
                            (:result state) output)]
      [(assoc state :support support :groups groups :result result) output])))
