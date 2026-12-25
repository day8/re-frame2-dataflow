(ns compact
  "Measure a fully usable snapshot, with the directory and columns retained."
  (:require [re-frame2.dataflow :as d]))

(def fields (mapv #(keyword (str "field" %)) (range 10)))
(def schema (zipmap fields (repeat {:type :int})))
(def held (volatile! nil))

(defn- row [shape e]
  (let [mask (case shape
               "pair" 3
               "four" (nth [1 3 7 15] (mod e 4))
               "sparse" 3
               "ten" 1023
               "varied" (inc (mod (* e 7919) 1023)))]
    (reduce-kv (fn [r i a] (if (bit-test mask i) (assoc r a (+ e i)) r))
               {:db/id e} fields)))

(defn- load-data [shape n]
  (let [input (mapv #(row shape (if (= "sparse" shape) (inc (* 1024 %)) %)) (range 1 (inc n)))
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

(defn- history [shape keep]
  (let [base @held
        items (mapv (fn [i]
                      (let [e (inc (mod (* i 509) 32768))
                            e (if (= shape "sparse") (inc (* e 1024)) e)]
                        (if (:field0 (d/pull base [:field0] e))
                          [:db/retract e :field0]
                          [:db/add e :field0 e]))) (range 64))
        singles (mapv vector items)
        by-one (fn [] (vec (reductions d/db-with base singles)))
        all (fn [] (d/db-with base items))
        nearby (mapv (fn [e] [:db/add e :field9 -1]) (range 1 65))
        values (mapv (fn [[_ e]] [:db/add e :field1 -1]) items)
        time-ms (fn [f]
                  (let [run (fn [] (let [start (js/performance.now)] (f) (- (js/performance.now) start)))]
                    (dotimes [_ 3] (run))
                    (mapv (fn [_] (run)) (range 11))))]
    (if keep
      (let [snapshots (by-one) last-db (peek snapshots)]
        (when-not (= (d/snapshot last-db) (d/snapshot (all))) (throw (js/Error. "different batch")))
        (doseq [tx [nearby values]]
          (let [child (d/db-with base tx)]
            (when-not (every? (fn [[_ e a v]] (= v (get (d/pull child [a] e) a))) tx)
              (throw (js/Error. "batch readback failed")))))
        (doseq [i (range 64)]
          (let [[_ e] (nth items i)]
            (when-not (and (= (d/pull (nth snapshots i) '[*] e) (d/pull base '[*] e))
                           (= (d/pull (nth snapshots (inc i)) '[*] e) (d/pull last-db '[*] e)))
              (throw (js/Error. "history changed")))))
        (vreset! held snapshots)
        true)
      (clj->js {:edits (time-ms by-one) :batch (time-ms all)
                :nearby (time-ms #(d/db-with base nearby))
                :mixed (time-ms #(d/db-with base values))}))))

(defn- extend-sparse []
  (let [input (mapv #(row "sparse" (+ 65536 (* 1024 %))) (range 4096))
        db (d/db-with @held input)]
    (when-not (every? #(= % (d/pull db '[*] (:db/id %))) input)
      (throw (js/Error. "Scattered additions changed")))
    (vreset! held db)
    (count (:directory db))))

(defn init []
  (aset js/globalThis "extendSparse" extend-sparse)
  (aset js/globalThis "historyBench" history)
  (aset js/globalThis "loadData" load-data)
  (aset js/globalThis "clearData" #(vreset! held nil))
  (aset js/globalThis "inspectData" inspect))
