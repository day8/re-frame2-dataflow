(ns re-frame2.dataflow.histogram-test
  (:require [cljs.test :refer [deftest is]]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.project :as project]
            [re-frame2.dataflow.simd :as simd]))

(def counts '[:find ?v (count ?e) (count-distinct ?e) :where [?e :label ?v]])
(def values '[:find ?v :where [?e :label ?v]])
(def downstream '[:find ?v :where [(:view :counts) ?v ?n _] [(> ?n 1)]])

(defn- empty-source [kind indexed?]
  (-> (d/empty-db {:label {:type kind :index? indexed? :many? true :block-size 4}})
      (d/materialise :counts counts)
      (d/materialise :labels values)
      (d/materialise :shared downstream)))

(defn- check [db pairs]
  (let [freq (frequencies (map second pairs))
        expected (into #{} (map (fn [[v n]] [v n n])) freq)
        domain (set (map vector (keys freq)))]
    (is (= expected (d/q counts db) (d/view db :counts)))
    (is (= domain (d/q values db) (d/view db :labels)))
    (is (= (set (for [[v n] freq :when (> n 1)] [v])) (d/view db :shared)))
    (is (= {:attribute :label :groups (count freq)}
           (:value-counts (d/explain db :counts))))))

(deftest dictionaries-are-local-and-entities-can-belong-to-many-groups
  (doseq [indexed? [false true]
          [kind a b c] [[:string "a" "b" "c"]
                        [:int 0 5 -3] [:keyword :cljs.core/not-found :b :c]
                        [:any {:a 1} [:b] false]]]
    (let [pairs #{[1 a] [1 b] [2 b] [3 c] [4 b] [5 a] [6 c] [7 b] [8 c] [9 a]}
          parent (d/db-with (empty-source kind indexed?)
                            (mapv (fn [[e v]] [:db/add e :label v]) pairs))
          child (d/db-with parent [[:db/retract 1 :label b] [:db/retract 2 :label b]
                                   [:db/retract 4 :label b] [:db/retract 7 :label b]
                                   [:db/add 6 :label a]])
          branch (d/db-with parent [[:db/retract 1 :label a] [:db/add 2 :label a]])]
      (check parent pairs)
      (check (d/restore (d/snapshot parent)) pairs)
      (check child (conj (set (remove #(= b (second %)) pairs)) [6 a]))
      (check branch (conj (disj pairs [1 a]) [2 a]))
      (is (identical? (d/view parent :counts) (d/view branch :counts)))
      (is (identical? (d/view parent :labels) (d/view branch :labels)))
      (check parent pairs))))

(deftest only-publish-actual-transitions
  (let [a (d/db-with (empty-source :boolean false) [[:db/add 1 :label false]])
        added (d/with a [[:db/add 2 :label false]])
        b (:db-after added)
        removed (d/with b [[:db/retractEntity 1] [:db/retractEntity 2]])]
    (check a #{[1 false]})
    (check (d/restore (d/snapshot b)) #{[1 false] [2 false]})
    (check (:db-after removed) #{})
    (is (= {:counts {[false 1 1] -1 [false 2 2] 1} :shared {[false] 1}}
           (:view-changes added)))
    (is (identical? (d/view a :labels) (d/view b :labels)))
    (is (= {:counts {[false 2 2] -1} :shared {[false] -1} :labels {[false] -1}}
           (:view-changes removed)))))

(deftest membership-is-not-a-count-of-facts
  (let [db (d/db-with (empty-source :string false)
                      [[:db/add 1 :label "ab"] [:db/add 1 :label "aa"] [:db/add 2 :label "abc"]])]
    (doseq [[expected query]
            [[#{[2 2]} '[:find (count ?e) (count-distinct ?e)
                          :where [?e :label ?v] [(starts-with? ?v "a")]]]
             [#{} '[:find (count ?e) :where [?e :label "absent"]]]
             [#{[3 2]} '[:find (count ?e) (count-distinct ?e) :with ?v
                          :where [?e :label ?v]]]
             [#{["ab" 1] ["aa" 1]} '[:find ?v (count ?e)
                                      :where [?e :label ?v] [(= ?e 1)]]]
             [#{[1 2] [2 1]} '[:find ?e (count ?v) :where [?e :label ?v]]]]]
      (let [tracked (d/materialise db :test query)]
        (is (nil? (:value-counts (d/explain tracked :test))))
        (is (= expected (d/q query db) (d/view tracked :test)))))))

(defn- column-query [db query & inputs]
  ;; A binding per matching row would give the same answer but lose the
  ;; columnar path. The incremental view remains an independent evaluator.
  (with-redefs [project/batch (fn [& _] (throw (js/Error. "Built row bindings")))]
    (apply d/q query db inputs)))

(deftest count-selected-entities-in-each-group
  (try
    (doseq [backend [simd/disable! simd/enable!]
            indexed? [false true]
            [kind a b] [[:string "A" "B"] [:keyword :a :b] [:boolean false true]
                        [:any {:x 1} [:y]] [:int 0 -1] [:double 0.25 0.75]]]
      (backend)
      (let [db (d/db-with
                (d/empty-db {:label {:type kind :index? indexed? :many? true :block-size 3}
                             :score {:type :int :many? true :block-size 2}
                             :active {:type :boolean}})
                [{:db/id 1 :score [50 60] :active true}
                 {:db/id 2 :label [a b] :score [55 60] :active true}
                 {:db/id 3 :label [a] :score [0] :active true}
                 {:db/id 8 :label [a b] :active true}
                 {:db/id 9 :label [b] :score [50] :active true}
                 {:db/id 10 :label [b] :score [51] :active false}
                 {:db/id 4294967295 :label [a] :score [49 50] :active true}])
            group '[?e :label ?v]
            filter-steps '[[?e :score ?s] [(>= ?s ?min)]]
            active '[?e :active true]]
        (doseq [steps [(into [group active] filter-steps)
                       (into [active group] filter-steps)
                       (conj filter-steps active group)]]
          (let [q (into '[:find (count ?e) ?v (count-distinct ?e) :in $ ?min :where] steps)]
            (doseq [[k expected] [[50 #{[2 a 2] [2 b 2]}]
                                  [60 #{[1 a 1] [1 b 1]}]
                                  [61 #{}]]]
              (is (= expected (column-query db q k)
                     (d/view (d/materialise db :test q k) :test))))))))
    (finally (simd/disable!))))

(deftest filtered-counts-respect-shared-values-and-distinct-witnesses
  (let [db (d/db-with (d/empty-db {:team {:type :string :many? true :block-size 1}
                                   :tag {:type :string :many? true}})
                      [{:db/id 1 :team ["aa" "bb"] :tag ["aa" "ab"]}
                       {:db/id 2 :team ["bb"] :tag ["xy"]}])]
    (is (= #{["aa" 1] ["bb" 1]}
           (column-query db '[:find ?t (count ?e) :where [?e :team ?t]
                              [?e :tag ?s] [(starts-with? ?s "a")]])))
    (doseq [[expected q]
            [[#{["aa" 1]} '[:find ?t (count ?e) :where [?e :team ?t] [?e :tag ?t]]]
             [#{["aa" 2 1] ["bb" 2 1]}
              '[:find ?t (count ?e) (count-distinct ?e) :with ?s
                :where [?e :team ?t] [?e :tag ?s] [(starts-with? ?s "a")]]]
             [#{["aa" 2] ["bb" 2]}
              '[:find ?t (count ?other) :where [?e :team ?t] [?other :tag _]]]
             [#{["aa" 1] ["bb" 1]}
              '[:find ?t (count ?e) :where [?e :team ?t] (not [?e :tag "xy"])]]]]
      (is (= expected (d/q q db) (d/view (d/materialise db :test q) :test))))))
