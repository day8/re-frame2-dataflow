(ns comparison.browser
  "Compare the ClojureScript APIs in the same optimised browser build."
  (:require [datascript.core :as ds]
            [re-frame2.dataflow :as d]))

(defn person [id]
  {:db/id id :dept (if (= 1 (mod id 4)) "Eng" "Sales")
   :pay (+ 60000 (mod (* id 7919) 100000))})

(def eligible '[:find ?e :where [?e :dept "Eng"] [?e :pay ?p] [(>= ?p 100000)]])
(def numeric '[:find ?e :where [?e :pay ?p] [(>= ?p 140000)]])
(def eng '[:find ?e :where [?e :dept "Eng"]])
(def grouped '[:find ?dept (count ?e) :where [?e :dept ?dept]])
(def filtered '[:find ?dept (count ?e)
                :where [?e :dept ?dept] [?e :pay ?p] [(>= ?p 100000)]])
(def full '[:find ?e ?dept ?p :where [?e :dept ?dept] [?e :pay ?p]])
(def edit [[:db/add 1 :pay 110000]])

(defn- check [label x y]
  (when-not (= x y)
    (throw (js/Error. (str "Different results for " label)))))

(defn- trial [f batch]
  (let [start (js/performance.now)
        out (loop [i 0]
              (let [value (f i)]
                (if (< (inc i) batch) (recur (inc i)) value)))
        elapsed (- (js/performance.now) start)]
    (when (nil? out) (throw (js/Error. "Expected a result")))
    (/ elapsed batch)))

;; Batch short calls to reduce timer rounding. A pair gives the number of
;; calls for [Dataflow DataScript]. Each sample reports ms per call.
(defn- measure [pass label batch f g]
  (let [[fb gb] (if (vector? batch) batch [batch batch])
        [warm samples] (if (= label "load") [2 7] [5 21])
        pairs (mapv (fn [i]
                      (if (or (nil? g) (even? (+ i pass)))
                        [(trial f fb) (when g (trial g gb))]
                        (let [s (trial g gb)] [(trial f fb) s])))
                    (range (+ samples warm)))]
    {:op label :batch batch :ms (subvec pairs warm)}))

(defn- query-pair [pass label batch query db ref]
  ;; DataScript can return a sequence for grouped counts. Check cardinality
  ;; as well as the complete unordered answer before timing either library.
  (let [s (ds/q query ref) a (d/q query db)]
    (check label (count s) (count a))
    (check label (set s) (set a)))
  (measure pass label batch
           (fn [_] (count (d/q query db)))
           (fn [_] (count (ds/q query ref)))))

(defn- unindexed [pass n k batch]
  (let [rows (mapv (fn [id] {:db/id id :dept (str "Team " (mod id k))})
                   (range 1 (inc n)))]
    (query-pair pass (str "count-unindexed-" k) batch grouped
                (d/db-with (d/empty-db {:dept {:type :string}}) rows)
                (ds/db-with (ds/empty-db {}) rows))))

(defn- run [n pass]
  (let [rows (mapv person (range 1 (inc n)))
        empty-d (d/empty-db {:dept {:type :string :index? true} :pay {:type :int}})
        empty-s (ds/empty-db {:dept {:db/index true}})
        db (d/db-with empty-d rows)
        ref (ds/db-with empty-s rows)
        base-view (d/materialise db :eligible eligible)
        db2 (d/db-with db edit)
        ref2 (ds/db-with ref edit)
        expected (into #{} (map (juxt :db/id :dept :pay)) rows)
        after (ds/q eligible ref2)
        eid #(inc (mod (* % 521) n))]
    (check "load Dataflow" expected (d/q full db))
    (check "load DataScript" expected (ds/q full ref))
    (check "materialise" (ds/q eligible ref) (d/view base-view :eligible))
    (check "after" after (d/q eligible db2))
    (check "view" after (d/view (d/db-with base-view edit) :eligible))
    (check "changed" (count after) (inc (count (ds/q eligible ref))))
    (check "edit" (ds/pull ref2 '[*] 1) (d/pull db2 '[*] 1))
    (dotimes [i 1024]
      (check "pull" (ds/pull ref '[*] (eid i)) (d/pull db '[*] (eid i))))
    {:n n :pass pass :matches (count after)
     :operations
     [(measure pass "edit+query" 2
               (fn [_] (count (d/q eligible (d/db-with db edit))))
               (fn [_] (count (ds/q eligible (ds/db-with ref edit)))))
      (query-pair pass "eligible" 2 eligible db ref)
      (query-pair pass "pay>=140000" 2 numeric db ref)
      (query-pair pass "indexed-dept" 2 eng db ref)
      (query-pair pass "count-by-dept" [128 1] grouped db ref)
      (measure pass "pull" 1024
               (fn [i] (d/pull db '[*] (eid i)))
               (fn [i] (ds/pull ref '[*] (eid i))))
      (measure pass "edit" 128
               (fn [_] (d/db-with db edit))
               (fn [_] (ds/db-with ref edit)))
      (measure pass "build-view" 1
               (fn [_] (d/materialise db :eligible eligible)) nil)
      (measure pass "edit+view" 128
               (fn [_] (count (d/view (d/db-with base-view edit) :eligible))) nil)
      (measure pass "load" 1
               (fn [_] (d/db-with empty-d rows))
               (fn [_] (ds/db-with empty-s rows)))
      (unindexed pass n 16 [16 1])
      (unindexed pass n 1024 [3 1])
      (query-pair pass "count-by-dept-filtered" [16 1] filtered db ref)]}))

(defn init []
  (aset js/globalThis "compareNative" (fn [n pass] (clj->js (run n pass)))))
