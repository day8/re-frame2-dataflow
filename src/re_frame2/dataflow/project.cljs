(ns re-frame2.dataflow.project
  "Projection and incremental grouped aggregates over weighted bindings."
  (:require [re-frame2.dataflow.binding :as binding]))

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
          keys (into [] (comp (filter symbol?) (distinct)) terms)
          sums (into #{} (keep (fn [[op v]] (when (#{'sum 'avg} op) v))) aggs)
          ;; Only distinct counts and extrema need frequencies for retractions.
          indexes (reduce (fn [m [op v]]
                            (case op
                              count-distinct (update m v #(or % :distinct))
                              (min max) (assoc m v :ordered)
                              m))
                          {} aggs)]
      {:terms terms :keys keys :sums sums :indexes indexes
       :basis (when (seq aggs) (into [] (distinct) (concat keys (map second aggs) with-vars)))
       :support {} :groups {} :result #{}})))

(defn- finite [x]
  (when-not (js/Number.isFinite x)
    (throw (ex-info "Expected a finite aggregate number" {:value x})))
  x)

;; Every finite binary64 number is an integer times 2^-1074. Only sums
;; outside safe-integer arithmetic need a BigInt in those units. Box it
;; in a hashable value because CLJS does not hash raw BigInts by value.
(deftype ^:private Exact [units]
  IEquiv
  (-equiv [_ other] (and (instance? Exact other) (identical? units (.-units other))))
  IHash
  (-hash [_] (hash (.toString units 16))))

(def ^:private bits (js/DataView. (js/ArrayBuffer. 8)))

(defn- units [x]
  (.setFloat64 bits 0 x)
  (let [hi (.getUint32 bits 0)
        exponent (bit-and 2047 (unsigned-bit-shift-right hi 20))
        fraction (+ (* (bit-and hi 1048575) 4294967296) (.getUint32 bits 4))
        significand (if (zero? exponent) fraction (+ 4503599627370496 fraction))
        signed (js/BigInt (if (neg? x) (- significand) significand))]
    (bit-shift-left signed (js/BigInt (max 0 (dec exponent))))))

(defn- add-number [total x]
  (if (and (number? total) (js/Number.isSafeInteger x)
           (js/Number.isSafeInteger (+ total x)))
    (+ total x)
    (let [n (+ (if (number? total) (units total) (.-units total)) (units x))
          i (js/Number (bit-shift-right n (js/BigInt 1074)))]
      ;; Restore the cheap representation after cancellation.
      (if (and (js/Number.isSafeInteger i) (identical? n (units i)))
        i
        (Exact. n)))))

(defn- rounded [total divisor]
  (if (number? total)
    (/ total divisor)
    ;; Divide the exact total before rounding. Choose a spacing that keeps
    ;; 53 significant bits, or one unit in the subnormal range.
    (let [n (.-units total)
          mag (if (< n 0) (- n) n)
          d (js/BigInt divisor)
          shift (max 0 (- (.-length (.toString (/ mag d) 2)) 53))
          step (bit-shift-left d (js/BigInt shift))
          q (js/Number (/ mag step))
          r (- mag (* (js/BigInt q) step))
          twice (+ r r)
          up? (or (> twice step) (and (identical? twice step) (odd? q)))
          result (* (if up? (inc q) q) (js/Math.pow 2 (- shift 1074)))]
      (finite (if (< n 0) (- result) result)))))

(defn- batch-value [rows [op v]]
  (let [xs (map #(get % v) rows)
        numbers (map finite xs)]
    (case op
      count (count rows)
      count-distinct (count (set xs))
      min (reduce min numbers)
      max (reduce max numbers)
      (rounded (reduce add-number 0 numbers) (if (= 'sum op) 1 (count rows))))))

(defn batch
  "Evaluate from scratch. Operates directly on distinct bindings and groups
   without reading incremental state, indexes or weights."
  [{:keys [terms keys basis]} bindings]
  (if basis
    (let [rows (into #{} (map #(binding/retain % basis)) bindings)]
      (into #{} (map (fn [[k group]]
                       (mapv #(if (symbol? %) (get k %) (batch-value group %)) terms)))
            (group-by #(binding/retain % keys) rows)))
    (into #{} (map #(mapv % terms)) bindings)))

(defn- checked-add [previous weight]
  (let [n (+ previous weight)]
    (when-not (js/Number.isSafeInteger n)
      (throw (ex-info "Inexact support count" {:weight n})))
    n))

(defn- add-weight [counts row weight]
  (let [n (checked-add (get counts row 0) weight)]
    (if (zero? n) (dissoc counts row) (assoc counts row n))))

(defn- memberships
  "Project before distinct. A row can lose one derivation and gain another
   in this batch without changing the projection's membership."
  [{:keys [terms basis support]} changes]
  (let [projected (reduce-kv
                   (fn [m b w]
                     (add-weight m (if basis (binding/retain b basis) (mapv b terms)) w))
                   {} changes)]
    (reduce-kv
     (fn [[counts delta] row w]
       (let [before (get counts row 0)
             after (checked-add before w)]
         (cond
           (neg? after) (throw (ex-info "Cannot retract an absent result" {:row row}))
           (zero? after) [(dissoc counts row) (assoc delta row -1)]
           :else [(assoc counts row after) (if (zero? before) (assoc delta row 1) delta)])))
     [support {}] projected)))

(defn- edit-group [sums indexes group row w]
  (let [n (+ (:n group 0) w)]
    (when (pos? n)
      (let [g (reduce (fn [g v]
                        (assoc g v (add-number (get g v 0) (* w (finite (get row v))))))
                      (assoc group :n n) sums)]
        (reduce-kv
         (fn [g v mode]
           (let [x (get row v)
                 freq (or (get-in g [:freq v]) (if (= mode :ordered) (sorted-map) {}))]
             (when (= mode :ordered) (finite x))
             (assoc-in g [:freq v] (add-weight freq x w))))
         g indexes)))))

(defn- finish-group [terms k group]
  (when group
    (let [value (fn [term]
                  (if (symbol? term)
                    (get k term)
                    (let [[op v] term]
                      (case op
                        count (:n group)
                        count-distinct (count (get-in group [:freq v]))
                        min (ffirst (get-in group [:freq v]))
                        max (ffirst (rseq (get-in group [:freq v])))
                        sum (rounded (get group v) 1)
                        avg (rounded (get group v) (:n group))))))]
      (assoc group :tuple (mapv value terms)))))

(defn- aggregate [{:keys [keys terms sums indexes groups]} delta]
  ;; Publish each touched group once, after cancellations. A temporary
  ;; intermediate sum may exceed binary64 even when the final sum fits.
  (let [edits (reduce-kv
               (fn [m row w]
                 (let [k (binding/retain row keys)
                       group (get m k (get groups k))]
                   (assoc m k (edit-group sums indexes group row w))))
               {} delta)]
    (reduce-kv
     (fn [[next-groups result] k edit]
       (let [g (finish-group terms k edit)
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
  (if (zero? (count changes))
    [state {}]
    (let [[support delta] (memberships state changes)
          state (if (identical? support (:support state)) state (assoc state :support support))]
      (if (zero? (count delta))
        [state {}]
        (let [[state output] (if (:basis state)
                               (let [[groups out] (aggregate state delta)]
                                 [(assoc state :groups groups) out])
                               [state delta])
              result (reduce-kv (fn [rows row w]
                                  (if (pos? w) (conj rows row) (disj rows row)))
                                (:result state) output)]
          [(assoc state :result result) output])))))
