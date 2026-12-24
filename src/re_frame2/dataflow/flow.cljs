(ns re-frame2.dataflow.flow
  "A signed, left-deep join pipeline with persistent arrangements."
  (:require [re-frame2.dataflow.binding :as binding]
            [re-frame2.dataflow.histogram :as histogram]
            [re-frame2.dataflow.query :as q]
            [re-frame2.dataflow.project :as project]))

(defn- emit [weights tuple change]
  (if (nil? tuple)
    weights
    (let [n (+ (get weights tuple 0) change)]
      (when-not (js/Number.isSafeInteger n)
        (throw (ex-info "Weight overflow" {:tuple tuple})))
      (if (zero? n) (dissoc weights tuple) (assoc weights tuple n)))))

(defn- left-index [index key-fn changes]
  (reduce-kv (fn [m binding w]
               (let [k (key-fn binding)
                     bucket (emit (get m k {}) binding w)]
                 (if (seq bucket) (assoc m k bucket) (dissoc m k))))
             index changes))

(defn- from-left [db {:keys [terms negative? left-key] :as step} delta]
  (reduce-kv
   (fn [out binding w]
     (let [rows (q/candidates db step (left-key binding))]
       (if negative?
         (if (seq rows) out (emit out binding w))
         (reduce (fn [m row] (emit m (q/unify terms binding row) w)) out rows))))
   {} delta))

(defn- from-right [{:keys [terms left right-key]} out delta]
  (reduce-kv
   (fn [m row w]
     (reduce-kv
      (fn [acc binding support]
        (emit acc (q/unify terms binding row) (* w support)))
      m (get left (right-key row) {})))
   out delta))

(defn- anti-right [before after {:keys [left right-key] :as step} out delta]
  ;; Only transitions through zero affect the answer. Count against the
  ;; complete snapshots so a replacement cannot briefly expose an absence.
  (reduce (fn [m k]
            (if-let [bindings (get left k)]
              (let [had (boolean (seq (q/candidates before step k)))
                    has (boolean (seq (q/candidates after step k)))]
                (if (= had has) m
                    (reduce-kv (fn [acc row w] (emit acc row (if has (- w) w))) m bindings)))
              m))
          out (into #{} (map right-key) (keys delta))))

(defn- prune [step delta]
  (if-let [vars (:retain step)]
    (reduce-kv (fn [m b w] (emit m (binding/retain b vars) w)) {} delta)
    delta))

(defn- advance-step [before after {:keys [kind run left left-key negative?] :as step} dl dr]
  (cond
    (and (empty? dl) (empty? dr)) [step {}]
    (= kind :expression)
    [step (reduce-kv (fn [m b w] (emit m (run b) w)) {} dl)]
    :else
    ;; dL join R_new + L_old join dR includes the cross term exactly once.
    (let [base (from-left after step dl)
          out (cond
                (or (empty? dr) (empty? left)) base
                negative? (anti-right before after step base dr)
                :else (from-right step base dr))]
      [(if (empty? dl) step
           (assoc step :left (left-index (or left {}) left-key dl)))
       out])))

(defn- join-pipeline
  "Seed a new plan with one empty (or parameter) binding. On every subsequent
   call only the input changes and each stage's previous left index are needed."
  [before after {:keys [steps projection seed] :as plan} changes]
  (loop [i 0 active steps delta (if before {} {seed 1}) work []]
    (if (= i (count steps))
      (let [[projection output] (if (seq delta)
                                  (project/advance projection delta)
                                  [projection {}])]
        [(assoc plan :steps active :projection projection)
         output {:stage-deltas work :output-count (count output)}])
      (let [step (nth steps i)
            dr (get changes (:source step))
            ;; Initial loading read the filtered column. Later changes arrive
            ;; as ordinary facts, so their guard still runs on every edit.
            [next-step raw] (if (and (nil? before) (= i 1) (:scan-filter (first steps)))
                              [step delta]
                              (advance-step before after step delta dr))
            next-delta (prune step raw)]
        (recur (inc i) (assoc active i next-step) next-delta
               (conj work (count next-delta)))))))

(defn advance [before after plan changes]
  (if (:histogram plan)
    (histogram/advance before after plan changes)
    (join-pipeline before after plan changes)))

(defn prepare
  "Compile and seed one query against this snapshot, with its right-side indexes."
  [db query inputs]
  (let [plan (q/compile-query db query inputs)
        prepared (q/arrange db (:steps plan))
        [loaded] (advance nil prepared plan {})]
    [prepared loaded]))
