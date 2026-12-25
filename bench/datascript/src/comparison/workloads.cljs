(ns comparison.workloads
  "Optimised browser workloads. Each operation starts from a fixed snapshot.
   All checks and input construction stay outside the measured calls."
  (:require [comparison.fixtures :as f]
            [comparison.timing :refer [measure query-pair samples]]
            [comparison.verify :as verify :refer [check]]
            [datascript.core :as ds]
            [re-frame2.dataflow :as d]))

(defn- pulls [pass db ref label ids]
  (let [pattern [:db/id :name :age :salary]
        left #(d/pull-many db pattern ids)
        right #(ds/pull-many ref pattern ids)]
    (check label (right) (left))
    (assoc (measure pass label (if (= 40 (count ids)) 16 1)
                    (fn [_] (count (left))) (fn [_] (count (right))))
           :rows (count ids))))

(defn- maintained [pass db ref]
  (let [k :q4 q f/q4
        tx [[:db/add 1 :sex :female]]
        view (d/materialise db k q)
        report (d/with view tx)
        ref2 (ds/db-with ref tx)
        expected (ds/q q ref2)
        rows (count expected)]
    (verify/relation :q4-before (ds/q q ref) (d/view view k))
    (verify/relation :q4-after expected (d/q q (d/db-with db tx)))
    (verify/relation :q4-maintained expected (d/view (:db-after report) k))
    (check :q4-one-less (dec (count (d/view view k))) rows)
    [(samples pass "q4-build" 1 (fn [_] (d/materialise db k q)) nil 2 7)
     (measure pass "edit" 128 (fn [_] (d/db-with db tx)) (fn [_] (ds/db-with ref tx)))
     (assoc (measure pass "q4-edit+fresh" 1
                     (fn [_] (count (d/q q (d/db-with db tx))))
                     (fn [_] (count (ds/q q (ds/db-with ref tx)))))
            :rows rows)
     (measure pass "q4-edit+maintain" 64 (fn [_] (d/db-with view tx)) nil)
     (assoc (measure pass "q4-read" 32768 (fn [_] (count (d/view view k))) nil)
            :rows (inc rows))
     (assoc (measure pass "q4-edit+view" 64
                     (fn [_] (count (d/view (d/db-with view tx) k))) nil)
            :rows rows :work (get-in report [:work k]))]))

(defn people [n pass]
  (let [rows (mapv f/person (range 1 (inc n)))
        db (d/db-with (d/empty-db f/schema) rows)
        ref (ds/db-with (ds/empty-db f/reference) rows)
        queries (mapv (fn [[k q & args :as spec]]
                        (verify/relation [k :initial] (apply ds/q q ref args)
                                         (d/view (verify/attach db spec) k))
                        (apply query-pair pass (name k)
                               (case k :q5-miss 4 :salary-count [16 1] 1) q db ref args))
                      (into f/queries f/salary-controls))
        result (into {} (map (juxt :op :rows)) queries)]
    (check :miss 0 (result "q5-miss"))
    (check :positive true (pos? (result "q5-hit")))
    (check :predicate (result "qpred1") (result "qpred2"))
    (check :projection (result "qpred1") (result "salary-ids"))
    (check :count #{[(result "salary-ids")]} (d/q f/salary-count db))
    (check :clause-order (d/q f/q4 db) (d/q f/q4-early db))
    {:n n :pass pass
     :operations (into queries
                       (concat (maintained pass db ref)
                               (for [size [40 1024] stride [1 521]]
                                 (pulls pass db ref
                                        (str "pull-" size (if (= 1 stride) "-ordered" "-scattered"))
                                        (mapv #(inc (mod (* stride %) n)) (range size))))))}))

(defn- fact-check [label expected db ref]
  (let [ours (for [a (keys f/schema) [e v] (d/datoms db a)] [e a v])
        theirs (map (juxt :e :a :v) (ds/datoms ref :eavt))]
    (verify/relation [label :dataflow] ours expected)
    (verify/relation [label :datascript] theirs expected)))

(defn writes [n pass]
  ;; Identical datoms in the same order. Vary only the transaction boundaries.
  (let [attrs [:name :last-name :sex :age :salary]
        add (mapv (fn [i]
                    (let [row (f/person i)]
                      (mapv #(vector :db/add i % (row %)) attrs)))
                  (range 1 (inc n)))
        all (into [] cat add)
        facts (into #{} (map #(subvec % 1)) all)
        empty-d (d/empty-db f/schema)
        empty-s (ds/empty-db f/reference)
        compact (d/empty-db (update-vals f/schema #(assoc % :block-size 64)))
        db (d/db-with empty-d all)
        small-db (d/db-with compact all)
        ref (ds/db-with empty-s all)
        run (fn [label left right batches expected & [control?]]
              (let [a #(reduce d/db-with left batches)
                    b #(reduce ds/db-with right batches)]
                (fact-check label expected (a) (b))
                ;; The smaller-block controls change Dataflow alone. Verify
                ;; against the same reference but avoid retiming it.
                (assoc (samples pass label 1 (fn [_] (a))
                                (when-not control? (fn [_] (b))) 2 7)
                       :transactions (count batches) :facts (reduce + (map count batches)))))
        ;; All write sizes are powers of two. The odd stride visits every
        ;; deletion batch exactly once, in a different order.
        removals (mapv (fn [batch] (mapv #(assoc % 0 :db/retract) batch)) (take-nth 2 add))
        left (into #{} (filter #(even? (first %))) facts)
        scattered (mapv #(removals (mod (* 37 %) (count removals))) (range (count removals)))]
    {:n n :pass pass
     :operations [(run "add-fact" empty-d empty-s (mapv vector all) facts)
                  (run "add-person" empty-d empty-s add facts)
                  (run "add-64-people" empty-d empty-s
                       (mapv #(into [] cat %) (partition-all 64 add)) facts)
                  (run "add-all" empty-d empty-s [all] facts)
                  (run "retract-ordered" db ref removals left)
                  (run "retract-scattered" db ref scattered left)
                  (run "retract-batch" db ref [(into [] cat removals)] left)
                  (run "add-person-block64" compact empty-s add facts :control)
                  (run "retract-scattered-block64" small-db ref scattered left :control)]}))

(defn- shape [pass [kind depth width :as spec]]
  (let [key (str (name kind) "-" depth "x" width)
        tx (f/edges spec)
        [db ref] (f/graph tx)
        cut [(assoc (first tx) 0 :db/retract)]
        fresh #(d/closure % :paths :link)
        live (fresh db)
        report (d/with live cut)
        before (f/reachable ref)
        after (f/reachable (ds/db-with ref cut))]
    (verify/relation [key :initial] before (d/view live :paths))
    (verify/relation [key :cut] after (d/view (:db-after report) :paths))
    (verify/relation [key :rebuild] after (d/view (fresh (d/db-with db cut)) :paths))
    (check [key :disconnected] true (< (count after) (count before)))
    [(assoc (samples pass (str key "-build") 1
                     (fn [_] (count (d/view (fresh db) :paths)))
                     (fn [_] (count (f/reachable ref))) 2 7)
            :rows (count before) :edges (count tx))
     (assoc (samples pass (str key "-cut+view") [8 1]
                     (fn [_] (count (d/view (d/db-with live cut) :paths)))
                     (fn [_] (count (f/reachable (ds/db-with ref cut)))) 2 7)
            :rows (count after) :work (get-in report [:work :paths]))]))

(defn graphs [pass]
  {:pass pass :operations (into [] (mapcat #(shape pass %)) f/graph-shapes)})
