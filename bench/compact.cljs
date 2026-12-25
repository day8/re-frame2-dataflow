(ns compact
  "Measure a fully usable snapshot, with the directory and columns retained."
  (:require [re-frame2.dataflow :as d]))

(def fields (mapv #(keyword (str "field" %)) (range 10)))
(def schema (zipmap fields (repeat {:type :int})))
(def held (volatile! nil))

(defn- row [shape e]
  (let [mask (case shape
               "pair" 3
               "ten" 1023
               "varied" (inc (mod (* e 7919) 1023)))]
    (reduce-kv (fn [r i a] (if (bit-test mask i) (assoc r a (+ e i)) r))
               {:db/id e} fields)))

(defn- load-data [shape n]
  (let [input (mapv #(row shape %) (range 1 (inc n)))
        db (d/empty-db schema)
        start (js/performance.now)
        loaded (d/db-with db input)
        elapsed (- (js/performance.now) start)]
    (vreset! held loaded)
    elapsed))

(defn- inspect [shape]
  (let [db @held
        info (mapv #(d/table-info db %) fields)
        representatives (js/Set.)
        directory (:directory db)]
    (reduce-kv (fn [_ e attrs]
                 (when-not (= (row shape e) (d/pull db '[*] e))
                   (throw (js/Error. "Incorrect pull")))
                 (.add representatives attrs))
               nil directory)
    (clj->js {:entities (count directory)
              :facts (reduce + (map :rows info))
              :typed (reduce + (map :bytes info))
              :sets (.-size representatives)})))

(defn- edits []
  ;; Paired edits change the set of fields and then restore it. Time
  ;; transaction work separately from validation of the final snapshot.
  (let [db @held
        txs (into [] (mapcat (fn [e]
                               (let [v (:field0 (d/pull db [:field0] e))]
                                 (if v
                                   [[[:db/retract e :field0]] [[:db/add e :field0 v]]]
                                   [[[:db/add e :field0 e]] [[:db/retract e :field0]]]))))
                  (take 64 (range 1 32769 509)))
        time-run (fn []
                   (let [start (js/performance.now)
                         child (reduce d/db-with db txs)
                         ms (- (js/performance.now) start)]
                     (when-not (and (= (:directory db) (:directory child))
                                    (= (:field-sets db) (:field-sets child))
                                    (= (vec (d/datoms db :field0)) (vec (d/datoms child :field0))))
                       (throw (js/Error. "Round-trip failed")))
                     ms))]
    (dotimes [_ 3] (time-run))
    (clj->js (repeatedly 9 time-run))))

(defn init []
  (aset js/globalThis "loadData" load-data)
  (aset js/globalThis "clearData" #(vreset! held nil))
  (aset js/globalThis "inspectData" inspect)
  (aset js/globalThis "editData" edits))
