(ns re-frame2.dataflow.membership-test
  (:require [cljs.test :refer-macros [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.simd :as simd]
            [re-frame2.dataflow.storage :as storage]))

(def schema
  {:value {:type :int :many? true :block-size 7}
   :class {:type :keyword :many? true :block-size 3}
   :size {:type :int :block-size 5}
   :ok {:type :boolean}})

(defn fixture []
  (d/db-with (d/empty-db schema)
             (for [i (range 1 59)]
               (cond-> {:db/id i :value [(dec i) i (inc i)] :size i :ok (odd? i)}
                 (odd? i) (assoc :class (if (= 1 (mod i 4)) [:x :y] [:y]))))))

(deftest terminal-index-lookups-do-not-sort-ids
  (let [db (d/db-with (d/empty-db {:class {:type :keyword :many? true :index? true}})
                      [{:db/id 1 :class [:a :b]} {:db/id 4294967295 :class [:a]}])
        ids '[:find ?e :in $ ?k :where [?e :class ?k]]
        n '[:find (count ?e) (count-distinct ?e) :in $ ?k :where [?e :class ?k]]]
    (with-redefs [storage/select-ids (fn [& _] (throw (js/Error. "Sorted index IDs")))]
      (is (= #{[1] [4294967295]} (d/q ids db :a)))
      (is (= #{[2 2]} (d/q n db :a)))
      (is (= #{} (d/q ids db :absent) (d/q n db :absent)))
      (let [child (d/db-with db [[:db/retract 1 :class :a]])]
        (is (= #{[1 1]} (d/q n child :a)))
        (is (= #{[2 2]} (d/q n db :a)))))))

(deftest membership-and-residual-joins
  (let [a (fixture)
        cases [['[:find ?e :where [?e :class :x] [?e :value ?v] [(> ?v 44)]]
                #{[45] [49] [53] [57]}]
               ['[:find ?e :where [?e :class _] [?e :ok false]] #{}]
               ['[:find ?e ?v :where [?e :value ?v] [(>= ?v 58)]]
                #{[57 58] [58 58] [58 59]}]
               ['[:find ?e :where [?e :value ?v] [(> ?v 57)] [?e :size ?v]]
                #{[58]}]
               ['[:find ?e ?x :where [?e :class :x] [?e :size ?x] [(> ?x 50)]]
                #{[53 53] [57 57]}]
               ['[:find ?e :where [?e :class :missing] [?e :size _]] #{}]
               ['[:find (count ?e) :where [?e :class _] [?e :value _]] #{[29]}]
               ['[:find ?e :where [?e :class ?c] [(not= ?c :y)] [?e :value ?e]
                 [?e :size ?n] [(>= ?n 52)]] #{[53] [57]}]
               ['[:find ?n :where [?e :class :y] [?e :value ?v] [(>= ?v 56)]
                 [?e :size ?s] [(+ ?s 100) ?n]]
                #{[155] [157]}]]]
    (try
      (doseq [backend [simd/disable! simd/enable!]]
        (backend)
        (doseq [[q expected] cases]
          (is (= expected (d/q q a) (d/view (d/materialise a :test q) :test)) (str q)))
        (let [q '[:find ?e :in $ ?k ?min :where [?e :class ?k] [?e :value ?x] [(>= ?x ?min)]]]
          (is (= #{[53] [57]} (d/q q a :x 54)))
          (is (= #{[55] [57]} (d/q q a :y 55.5)))
          (is (= #{} (d/q q a :y 2147483648)))))
      (finally (simd/disable!)))))

(deftest ev-scans-with-unsigned-ids-and-false
  (let [a (d/db-with (d/empty-db schema)
                     [{:db/id 7 :ok false :class [:x]}
                      {:db/id 4294967295 :ok false :class [:x :y]}])]
    (is (= #{[7] [4294967295]}
           (d/q '[:find ?e :where [?e :ok false] [?e :class :x]] a)))
    (is (= #{[4294967295]}
           (d/q '[:find ?e :where [?e :ok ?f] [(= ?f false)] [?e :class :y]] a)))))
