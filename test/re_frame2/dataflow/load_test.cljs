(ns re-frame2.dataflow.load-test
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.transition :as transition]))

(def ^:private schema
  {:code {:type :string :unique? true :block-size 5}
   :enabled {:type :boolean :index? true}
   :mentor {:type :ref}
   :tags {:type :any :many? true :block-size 4}
   :name {:type :string}})

(defn- check-load [tx]
  (let [blank (d/empty-db schema)
        loaded (d/db-with blank tx)
        reference (:db-after (d/with blank tx))
        retract [[:db/retractEntity 2]]]
    (is (= (d/snapshot reference) (d/snapshot loaded)))
    (is (= (d/snapshot (d/db-with reference retract))
           (d/snapshot (d/db-with loaded retract))))
    (doseq [id [1 2 3 4 5 7 19 32 100 4294967295]]
      (is (= (d/pull reference '[*] id) (d/pull loaded '[*] id))))
    (doseq [query ['[:find ?e :where [?e :enabled false]]
                   '[:find ?e :where [?e :mentor 2]]
                   '[:find ?e :where [?e :code "c/2"]]]]
      (is (= (d/q query reference) (d/q query loaded))))
    (is (empty? (:directory blank)))))

(deftest initial-load-and-ordered-editor-agree
  (let [rows (mapv (fn [e] {:db/id e :code (str "c/" e) :mentor (inc (mod e 5))
                            :enabled (odd? e) :tags [false e {:id e} {:id e}]})
                   (range 100 0 -1))
        additions (into [] (mapcat (fn [e] [[:db/add e :name (str "p" e)]
                                            [:db/add e :tags e]
                                            [:db/add e :tags {:id e}]])) (range 1 101))]
    (doseq [tx [rows additions
                (into rows additions)
                (into rows [[:db/add 1 :enabled false]
                            [:db/add 2 :code "c/1"] [:db/add 1 :code "c/2"]
                            {:db/id 4294967295 :name "last"}])
                (into rows [[:db/retractEntity 2] [:db/add 2 :name "again"]])
                (into rows [[:db/retract 3 :tags] [:db/retract 1 :mentor 2]])]]
      (check-load tx))))

(deftest failures-and-no-ops
  (let [blank (d/empty-db schema)]
    (doseq [invalid [[{:db/id 1 :name "ok"} [:db/add 2 :name 7]]
                     [{:db/id 0 :name "bad"}]
                     [{:db/id 1 :tags "bad"}]
                     [[:db/add 1 :code "x"] [:db/add 2 :code "x"]]
                     [[:db/add 1 :bad 1]]
                     [[:db/add 1 :enabled false] [:db/add 1 :enabled 0]]
                     [[:db/add 1 :tags nil]]]]
      (is (thrown? js/Error (d/db-with blank invalid))))
    (doseq [noop [[] [{:db/id 1}] [{:db/id 1 :tags []}]
                  [[:db/add 1 :name "temp"] [:db/retractEntity 1]]]]
      (is (identical? blank (d/db-with blank noop))))))

(deftest initial-load-serves-existing-readers
  (let [blank (d/empty-db schema)
        tx [{:db/id 1 :enabled false}]
        query '[:find ?e :where [?e :enabled false]]
        tracked (d/materialise blank :disabled query)]
    (is (= #{[1]} (d/view (d/db-with tracked tx) :disabled)))
    (transition/observe! blank)
    (try
      (is (= {:enabled {[1 false] 1}} (transition/between blank (d/db-with blank tx))))
      (finally (transition/release! blank)))))

(deftest sparse-load-retains-untouched-tables
  (let [fields (mapv #(keyword (str "field-" %)) (range 512))
        a (first fields)
        blank (d/empty-db (zipmap fields (repeat {:type :int})))
        loaded (d/db-with blank [[:db/add 9 a 1] [:db/add 9 a 2]])]
    (is (= {:db/id 9 a 2} (d/pull loaded '[*] 9)))
    (is (every? #(identical? (get-in blank [:tables %]) (get-in loaded [:tables %]))
                (rest fields)))))

(deftest indexed-singleton-and-multiple-values-share-one-block
  (let [start (d/db-with (d/empty-db {:tag {:type :string :many? true :index? true}})
                         [{:db/id 9 :tag ["c"]} {:db/id 1 :tag ["a" "b"]}])
        last-row (d/db-with start [[:db/retract 9 :tag "c"] [:db/add 9 :tag "d"]])
        multi (d/db-with last-row [[:db/add 1 :tag "d"] [:db/retract 1 :tag "a"]])
        matches (fn [db tag]
                  (d/q '[:find ?e :in $ ?tag :where [?e :tag ?tag]] db tag))]
    (is (= #{[9]} (matches start "c")))
    (is (empty? (matches last-row "c")))
    (is (= #{[9]} (matches last-row "d")))
    (is (= #{[1] [9]} (matches multi "d")))
    (is (= #{"b" "d"} (:tag (d/pull multi [:tag] 1))))
    (is (= #{"a" "b"} (:tag (d/pull start [:tag] 1))))))
