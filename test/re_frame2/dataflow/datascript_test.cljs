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

(deftest migration-boundaries
  ;; Pin differences that can silently change the shape of a UI value.
  (let [tx [[:db/add 1 :team "Engineering"] [:db/add 1 :mentor 2]]
        db (d/db-with (d/empty-db schema) tx)
        other (ref/db_with (ref/empty_db #js {"mentor" #js {":db/valueType" ":db.type/ref"}})
                           (reference-tx tx))
        read-ref (fn [pattern id] (js->clj (ref/pull other pattern id)))]
    (is (= {"team" "Engineering"} (read-ref "[\"team\"]" 1)))
    (is (= {:db/id 1 :team "Engineering"} (d/pull db [:team] 1)))
    (is (= {"mentor" {":db/id" 2}} (read-ref "[\"mentor\"]" 1)))
    (is (= {:db/id 1 :mentor 2} (d/pull db [:mentor] 1)))
    (is (= {":db/id" 77} (read-ref "[*]" 77)))
    (is (nil? (d/pull db '[*] 77)))
    (is (empty? (ref-query '[:find ?e :where [?e "absent" _]] other)))
    (is (thrown? js/Error (d/q '[:find ?e :where [?e :absent _]] db)))))
