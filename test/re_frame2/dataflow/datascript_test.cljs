(ns re-frame2.dataflow.datascript-test
  "Use the published JavaScript build as a second engine for the common subset.
   Strings name attributes in its JS API. Keywords name them in our library."
  (:require ["datascript" :as ref]
            [cljs.test :refer-macros [deftest is]]
            [clojure.walk :as walk]
            [re-frame2.dataflow :as d]))

(def ^:private schema
  {:team {:type :string :index? true} :pay {:type :int}
   :mentor {:type :ref} :tag {:type :string :many? true}})

(def ^:private queries
  {:by-team '[:find ?team (sum ?pay) (count ?e)
              :where [?e :team ?team] [?e :pay ?pay]]
   :names '[:find ?e :where [?e :team "Engineering"] [?e :pay ?p] [(>= ?p 100)]]
   :edges '[:find ?e ?team :where [?e :mentor ?m] [?m :team ?team]]
   :pairs '[:find ?e ?f :where [?e :tag ?t] [?f :tag ?t] [(not= ?e ?f)]]
   :missing '[:find ?e :where [?e :team _] (not [?e :tag "oncall"])]
   :payroll '[:find (sum ?p) :with ?e :where [?e :pay ?p]]})

(defn- ref-query [query ref-db]
  (let [q (walk/postwalk (fn [x] (if (contains? schema x) (name x) x)) query)]
    (into #{} (map vec) (array-seq (ref/q (pr-str q) ref-db)))))

(defn- reference-tx [tx]
  (into-array (map (fn [[op e a v]] (array (str op) e (name a) v)) tx)))

(defn- check-step [[db ref-db] tx]
  (let [db (d/db-with db tx)
        ref-db (ref/db_with ref-db (reference-tx tx))]
    (doseq [[k q] queries]
      (is (= (ref-query q ref-db) (d/q q db) (d/view db k)) (name k)))
    [db ref-db]))

(deftest common-datalog-results
  (let [db (reduce-kv d/materialise (d/empty-db schema) queries)
        ref-db (ref/empty_db #js {"tag" #js {":db/cardinality" ":db.cardinality/many"}
                                  "mentor" #js {":db/valueType" ":db.type/ref"}})
        root (check-step [db ref-db]
                         (vec (mapcat (fn [e] [[:db/add e :team "Engineering"]
                                              [:db/add e :pay 100]
                                              [:db/add e :tag "oncall"]
                                              [:db/add e :mentor (inc (mod e 12))]])
                                      (range 1 13))))]
    (reduce (fn [parent i]
              (let [e (inc (mod (* i 7) 12))]
                (check-step (if (zero? (mod i 19)) root parent)
                            [[:db/add e :pay (+ 80 (mod (* 11 i) 40))]
                             [:db/add e :team (if (odd? i) "Sales" "Engineering")]
                             [:db/add e :mentor (inc (mod i 12))]
                             [(if (< (mod i 5) 3) :db/retract :db/add) e :tag "oncall"]
                             [:db/add e :tag (str "skill-" (mod i 7))]])))
            root (range 64))))
