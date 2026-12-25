(ns re-frame2.dataflow.pages-test
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.directory :as directory]))

(deftest pages-and-promotion
  (let [fields (mapv #(keyword (str "k" %)) (range 8))
        schema (assoc (zipmap fields (repeat {:type :boolean})) :id {:type :int})
        input (mapv (fn [e]
                      (reduce-kv (fn [m i a] (if (bit-test (mod (dec e) 255) i) (assoc m a true) m))
                                 {:db/id e :id e} fields)) (range 1 1025))
        x (d/db-with (d/empty-db schema) input)
        y (d/db-with x (mapv (fn [a] [:db/add 1 a true]) fields))
        z (d/db-with y (mapv (fn [a] [:db/retract 1 a]) fields))
        high (d/db-with z [[:db/add 4294967295 :id 1]])
        dropped (d/db-with high (mapv (fn [e] [:db/retractEntity e]) (range 1 513)))
        derived (d/derive dropped :copy {:type :int} '[:find ?e ?i :where [?e :id ?i]])]
    (is (= [255 256 255] (mapv #(count (:field-sets %)) [x y z])))
    (is (= 9 (count (get-in y [:directory 1]))))
    (is (= 1 (count (get-in x [:directory 1]))))
    (is (= (d/snapshot z) (d/snapshot x)))
    (is (= (mapv #(d/pull z '[*] %) (range 1 1025)) input))
    (is (= 513 (count (:directory dropped))))
    (is (= nil (d/pull dropped '[*] 511)))
    (is (= {:db/id 4294967295 :id 1 :copy 1} (d/pull derived '[*] 4294967295)))
    (is (= (:directory dropped) (:directory (d/drop-view derived :copy))))
    (is (= (:directory derived) (:directory (d/restore (d/snapshot derived)))))
    (is (= (hash (into {} (:directory z))) (hash (:directory z))))))

(deftest sparse-to-dense-and-back
  (let [db (d/db-with (d/empty-db {:a {:type :int}})
                      (mapv (fn [i] {:db/id (inc i) :a i}) (range 512)))
        blank (d/db-with db (mapv (fn [i] [:db/retractEntity (inc i)]) (range 512)))
        x (d/db-with blank [[:db/add 4294967295 :a 2]])]
    (is (empty? (:directory blank)))
    (is (= {:db/id 4294967295 :a 2} (d/pull x '[*] 4294967295)))
    (is (= 512 (count (:directory db))))
    (is (= #{[512]} (d/q '[:find (count ?e) :where [?e :a _]] db)))))

(defn- verify-directory [db]
  ;; Reconstruct independently from the EV columns, including repeated
  ;; attributes. Check both directions of map equality and early reduction.
  (let [dir (:directory db)
        expected (reduce-kv
                  (fn [m a _]
                    (reduce (fn [m [e _]] (update m e (fnil conj #{}) a))
                            m (d/datoms db a))) {} (:schema db))]
    (is (= expected dir))
    (is (= dir expected))
    (is (= (hash expected) (hash dir)))
    (is (= expected (into {} dir)))
    (is (= (frequencies (vals expected))
           (into {} (map (fn [[k [_ n]]] [k n]) (:field-sets db)))))
    (is (every? (fn [[_ v]] (identical? v (first (get (:field-sets db) v)))) dir))
    (is (= 1 (reduce-kv (fn [n _ _] (reduced (inc n))) 0 dir)))
    (is (= {} (empty dir)))
    (is (= (dissoc expected 1) (dissoc dir 1)))
    (is (= (assoc expected "extra" false) (conj dir ["extra" false])))
    (doseq [invalid [nil 0 -1 1.1 "1" 4294967297]]
      (is (= :absent (get dir invalid :absent))))))

(deftest independent-snapshots-across-page-boundaries
  (let [schema {:v {:type :int} :a {:type :boolean} :tags {:type :string :many? true}}
        ids (concat (range 1 513) (range 1025 1056) [4294967295])
        input (mapv #(hash-map :db/id % :v 1) ids)
        root (d/db-with (d/empty-db schema) input)
        dense (d/db-with root [[:db/add 1056 :a false]])
        sparse (d/db-with dense [[:db/retractEntity 1025]])
        changed (d/db-with sparse
                           (mapv (fn [e] {:db/id e :a false :tags ["x" "y"]}) (range 1 513)))
        values (d/db-with changed [[:db/retract 1 :tags "x"] [:db/add 2 :v 3]])
        branch (d/db-with root (mapv (fn [e] [:db/retractEntity e]) (range 1 512)))
        scattered (d/db-with branch
                             (mapv (fn [i] [:db/add (* 8192 i) :v i]) (range 1 129)))
        restored (d/restore (d/snapshot scattered))]
    (is (identical? (:directory changed) (:directory values)))
    (is (identical? (:field-sets changed) (:field-sets values)))
    (is (= (set (keys (:directory scattered))) (set (keys (:directory restored)))))
    (is (= (d/pull root '[*] 1) {:db/id 1 :v 1}))
    (is (= false (:a (d/pull dense '[*] 1056))))
    (is (nil? (d/pull sparse '[*] 1025)))
    (is (= #{"y"} (:tags (d/pull values '[*] 1))))
    (doseq [db [root dense sparse changed values branch scattered restored]]
      (verify-directory db))))

(deftest publish-one-directory-change-per-base-entity
  (let [db (d/db-with (d/empty-db {:a {:type :boolean} :b {:type :int}
                                   :tags {:type :string :many? true} :new {:type :string}})
                      (mapv (fn [i] {:db/id i :a true :b i :tags ["one" "two"]})
                            (range 1 1025)))
        patch directory/patch
        seen (volatile! [])
        tx [[:db/retractEntity 1] [:db/retractEntity 2] [:db/add 2 :new "new"]
            [:db/retract 3 :tags "one"] [:db/retract 4 :b] [:db/add 4 :new "four"]
            [:db/add 513 :a false] [:db/retractEntity 1024]]
        report (with-redefs [directory/patch (fn [dir updates]
                                               (vswap! seen conj (set (js/Array.from (.keys updates))))
                                               (patch dir updates))]
                 (d/with db tx))
        child (:db-after report)]
    (is (= [#{1 2 4 1024}] @seen))
    (is (identical? db (:db-before report)))
    (is (nil? (d/pull child '[*] 1)))
    (is (= {:db/id 2 :new "new"} (d/pull child '[*] 2)))
    (is (= #{"two"} (:tags (d/pull child '[*] 3))))
    (is (false? (:a (d/pull child '[*] 513))))
    (is (= #{[1020]} (d/q '[:find (count ?e) :where [?e :a _] [?e :b _]] child)))
    (is (= #{[1024]} (d/q '[:find (count ?e) :where [?e :a _] [?e :b _]] db)))
    (verify-directory child)
    (verify-directory db)))
