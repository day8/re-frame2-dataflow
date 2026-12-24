(ns bench
  "Time opt-in local operations on identical inputs, with answer checks."
  (:require ["datascript" :as ref]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.simd :as simd]))

(def schema {:dept {:type :string :index? true} :pay {:type :int}})
(def query '[:find ?e :where [?e :dept "Eng"] [?e :pay ?p] [(>= ?p 100000)]])
(def reference-query "[:find ?e :where [?e \"dept\" \"Eng\"] [?e \"pay\" ?p] [(>= ?p 100000)]]")
(def numeric-query '[:find ?e :where [?e :pay ?p] [(>= ?p 140000)]])
(defn employee [i]
  {:db/id i :dept (if (= 1 (mod i 4)) "Eng" "Sales")
   :pay (+ 60000 (mod (* i 7919) 100000))})

(defn- timed [f]
  (let [start (js/performance.now) x (f)] [(- (js/performance.now) start) x]))

(defn- sample [label runs f expected]
  (dotimes [_ 4] (f))
  (let [ms (sort (repeatedly runs
                             #(let [[ms result] (timed f)]
                                (when-not (= result expected)
                                  (throw (ex-info "Answer mismatch" {:op label})))
                                ms)))]
    (println (str label " | " runs " | " (.toFixed (nth ms (quot runs 2)) 4)
                  " | " (.toFixed (nth ms (int (* runs 0.95))) 4)))))

(defn- ensure! [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "The engines did not agree" {}))))

(defn main [& args]
  (let [n (js/Number (or (first args) 4096))
        _ (when-not (and (js/Number.isSafeInteger n) (<= 8 n 250000))
            (throw (ex-info "Choose a size from 8 to 250000" {})))
        tx (mapv employee (range 1 (inc n)))
        initial (d/db-with (d/empty-db schema) tx)
        base (d/materialise initial :eligible query)
        reference (ref/db_with
                   (ref/empty_db #js {"dept" #js {":db/index" true}})
                   (into-array (map (fn [{:keys [db/id dept pay]}]
                                      #js {":db/id" id "dept" dept "pay" pay}) tx)))
        edit [[:db/add 1 :pay 110000]]
        ref-edit #js [#js [":db/add" 1 "pay" 110000]]
        edited (d/db-with base edit)
        expected (d/view edited :eligible)
        reference-after (ref/db_with reference ref-edit)
        reference-query! #(ref/q reference-query %)
        m (count expected)
        matches (d/q numeric-query initial)]
    (ensure! expected (d/q query edited))
    (ensure! expected (into #{} (map vec) (array-seq (reference-query! reference-after))))
    (ensure! (inc (count (d/view base :eligible))) m)
    (println "Node" (.-version js/process) "·" n "people ·" m "matches after edit")
    (println "Operation | samples | median ms | p95 ms")
    (println "---|---:|---:|---:")
    (sample "Dataflow · edit base only" 151
            #(get-in (d/with initial edit) [:changes :pay [1 110000]]) 1)
    (sample "Dataflow · edit + view read" 151
            #(count (d/view (d/db-with base edit) :eligible)) m)
    (sample "Dataflow · edit + fresh query" 31
            #(count (d/q query (d/db-with initial edit))) m)
    (sample "DataScript JS · edit + fresh query" 31
            #(alength (reference-query! (ref/db_with reference ref-edit))) m)
    (sample "Dataflow · integer filter, scalar" 31
            #(count (d/q numeric-query initial)) (count matches))
    (when (simd/enable!)
      (try
        (ensure! matches (d/q numeric-query initial))
        (sample "Dataflow · integer filter, SIMD" 31
                #(count (d/q numeric-query initial)) (count matches))
        (finally (simd/disable!))))))
