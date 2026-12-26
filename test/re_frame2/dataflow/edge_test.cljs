(ns re-frame2.dataflow.edge-test
  "Cross the boundary between membership scans and ordinary bindings.
  Independent answers use sets of facts rather than an execution plan."
  (:require [cljs.test :refer-macros [deftest is testing]]
            [clojure.set :as set]
            [re-frame2.dataflow :as d]))

(deftest computed-query-forms-are-frozen
  (let [q (conj '[:find ?e :where [?e :name _]] (map identity '(not [?e :skip true])))
        db (-> (d/empty-db {:name {:type :string} :skip {:type :boolean} :extra {:type :any}})
               (d/db-with [{:db/id 1 :name "Bob"}])
               (d/materialise :shown q))
        copy (d/restore (d/snapshot db))]
    (is (list? (peek (get-in (d/snapshot db) [:definitions 0 2]))))
    (is (= #{[1]} (d/q q db) (d/view copy :shown)))
    (is (= #{} (d/view (d/db-with copy [{:db/id 1 :skip true}]) :shown)))
    (is (thrown? js/Error (d/q (conj q (repeat 'not)) db)))
    (is (thrown? js/Error (d/q (conj q (map identity ['not #js {}])) db)))
    (is (thrown? js/Error (d/db-with db [[:db/add 1 :extra (map identity [42])]])))))

(deftest fresh-joins-handle-single-keys-false-missing-and-many
  (let [db (-> (d/empty-db {:flag {:type :boolean} :tag {:type :keyword :many? true}
                            :link {:type :ref}})
               (d/db-with [{:db/id 1 :flag false :link 2 :tag [:a :b]}
                           {:db/id 2 :flag true :link 3 :tag [:b]}
                           {:db/id 3 :link 1 :tag [:a]}]))]
    (doseq [[q answer]
            [['[:find ?e :where [1 :flag ?f] [?e :flag ?f]] #{[1]}]
             ['[:find ?e :where [2 :tag ?t] [?e :tag ?t]] #{[1] [2]}]
             ['[:find ?e :where [1 :tag ?t] [?e :tag ?t]] #{[1] [2] [3]}]
             ['[:find ?e ?f :where [?e :link ?l] [?l :flag ?f]] #{[1 true] [3 false]}]
             ['[:find ?e :where [?e :link ?l] (not [?l :flag _])] #{[2]}]
             ['[:find ?e :where [?e :link ?l] [?l :flag _]] #{[1] [3]}]]]
      (is (= answer (d/q q db) (d/view (d/materialise db :check q) :check))))))

(deftest keywords-used-by-the-runtime-are-still-data
  ;; cljs.core/select-keys uses this particular keyword as an absence marker.
  (let [k :cljs.core/not-found
        q '[:find ?t :where [?e :tag ?t]]
        g '[:find ?t (count ?e) :where [?e :tag ?t]]
        db (-> (d/empty-db {:tag {:type :keyword}})
               (d/db-with [{:db/id 1 :tag k} {:db/id 2 :tag k}])
               (d/materialise :labels q)
               (d/materialise :counts g))
        next-db (d/db-with db [[:db/add 1 :tag :ok]])]
    (is (= #{[k]} (d/q q db) (d/view db :labels)))
    (is (= #{[k 2]} (d/q g db) (d/view db :counts)))
    (is (= #{[k 1] [:ok 1]} (d/q g next-db) (d/view next-db :counts)))
    (is (= #{[:ok]} (d/view (d/db-with next-db [[:db/retract 2 :tag]]) :labels)))
    (doseq [option [:index? :unique? :many?]]
      (is (thrown? js/Error (d/empty-db {:tag {:type :keyword option k}}))))))

(def ^:private schema
  {:flag {:type :boolean :many? true :block-size 2}
   :n    {:type :int :many? true :block-size 3}
   :tag  {:type :keyword :many? true :block-size 2}
   :link {:type :ref :many? true :block-size 2}
   :ban  {:type :keyword :many? true}})

(def ^:private initial
  {1 {:flag #{true false} :n #{1 2 3} :tag #{:a :b} :link #{1 2 3}}
   2 {:flag #{false} :n #{1 3} :tag #{:a :b} :link #{1 3}}
   3 {:flag #{true} :n #{2} :tag #{:b} :link #{3} :ban #{:a}}
   4294967295 {:flag #{false} :n #{-1 4} :tag #{:a} :link #{1 4294967295}}})

(def ^:private edited
  (-> initial
      (assoc 1 {:flag #{true} :n #{2} :tag #{:a} :link #{2} :ban #{:b}})
      (assoc 2 {:flag #{false true} :n #{2 3} :tag #{:a} :link #{2 3}})
      (assoc 3 {:flag #{false} :n #{0 3} :tag #{:a :b} :link #{2 4294967295}})
      (dissoc 4294967295)))

(defn- edges [rows]
  (set (for [[e row] rows, f (:link row), t (:tag row)
             :when (contains? (get-in rows [f :tag]) t)]
         [e f t])))

(defn- tagged-counts [rows]
  ;; Keep every distinct score via :with. Flags are existential witnesses.
  (let [pairs (for [[e {:keys [flag n tag]}] rows
                    :when (seq flag), v n, :when (>= v 1), t tag]
                [t e v])]
    (set (for [[t group] (group-by first pairs)]
           [t (count group) (count (set (map second group)))]))))

(def ^:private cases
  [[:edges
    '[:find ?e ?f ?t :where [?e :link ?f] [?e :tag ?t] [?f :tag ?t]]
    [] edges]
   [:one-way
    '[:find ?e ?f :where [(:view :edges) ?e ?f ?t]
      (not [(:view :edges) ?f ?e ?t])]
    [] (fn [rows]
         (let [pairs (edges rows)]
           (set (for [[e f t] pairs :when (not (contains? pairs [f e t]))] [e f]))))]
   [:no-loop
    '[:find ?e :where [?e :flag _] (not [(:view :edges) ?e ?e _])]
    [] (fn [rows]
         (let [loops (set (for [[e f _] (edges rows) :when (= e f)] e))]
           (set (for [[e row] rows :when (and (seq (:flag row)) (not (loops e)))] [e]))))]
   [:loops
    '[:find ?e ?e :where [?e :flag false] [?e :link ?e]]
    [] (fn [rows]
         (set (for [[e {:keys [flag link]}] rows
                    :when (and (contains? flag false) (contains? link e))]
                [e e])))]
   [:tagged-counts
    '[:find ?t (count ?e) (count-distinct ?e) :with ?v :in $ ?low
      :where [?e :flag _] [?e :n ?v] [(>= ?v ?low)] [?e :tag ?t]]
    [1] tagged-counts]
   [:different-witnesses
    '[:find ?e :where [?e :n ?x] [(< ?x 2)] [?e :n ?y] [(> ?y 2)]]
    [] (fn [rows]
         (set (for [[e {:keys [n]}] rows :when (and (some #(< % 2) n) (some #(> % 2) n))]
                [e])))]
   [:same-witness
    '[:find ?e :where [?e :n ?x] [(< ?x 2)] [?e :n ?x] [(> ?x 2)]]
    [] (constantly #{})]
   [:any-other-value
    '[:find ?e :where [?e :n ?v] [(not= ?v 2)]]
    [] (fn [rows] (set (for [[e row] rows :when (seq (disj (:n row) 2))] [e])))]
   [:excluding-two
    '[:find ?e :where [?e :n _] (not [?e :n 2])]
    [] (fn [rows]
         (set (for [[e {:keys [n]}] rows :when (and (seq n) (not (contains? n 2)))]
                [e])))]
   [:global-absence
    '[:find ?e :in $ ?flag ?t :where [?e :flag ?flag] (not [_ :ban ?t])]
    [false :b] (fn [rows]
                 (if (some #(contains? (:ban %) :b) (vals rows))
                   #{}
                   (set (for [[e row] rows :when (contains? (:flag row) false)] [e]))))]
   [:bound-id
    '[:find ?tag :in $ ?e ?cutoff :where [?e :n ?n] [(> ?n ?cutoff)] [?e :tag ?tag]]
    [2 2] (fn [rows]
            (if (some #(> % 2) (get-in rows [2 :n]))
              (set (map vector (get-in rows [2 :tag])))
              #{}))]])

(defn- comparisons []
  ;; Every primitive is tested with both integral and fractional bounds.
  (map-indexed
   (fn [i [op f k]]
     [(keyword (str "cmp-" i))
      (into '[:find ?e :in $ ?flag ?k ?t :where [?e :flag ?flag] [?e :n ?n]]
            [[(list op '?n '?k)] '[?e :tag ?t] '(not [?e :ban ?t])])
      [false k :a]
      (fn [rows]
        (set (for [[e {:keys [flag n tag ban]}] rows
                   :when (and (contains? flag false) (some #(f % k) n)
                              (contains? tag :a) (not (contains? ban :a)))]
               [e])))])
   (for [[op f] [['= =] ['not= not=] ['< <] ['<= <=] ['> >] ['>= >=]]
         k [2 2.5]]
     [op f k])))

(defn- triples [rows]
  (set (for [[e attrs] rows, [a vs] attrs, v vs] [e a v])))

(defn- edits [before after]
  (let [a (triples before)
        b (triples after)]
    (vec (concat (for [triple (set/difference a b)] (into [:db/retract] triple))
                 (for [triple (set/difference b a)] (into [:db/add] triple))))))

(deftest membership-and-join-transitions
  (let [checks (into cases (comparisons))
        start (reduce (fn [db [k q inputs]] (apply d/materialise db k q inputs))
                      (d/empty-db schema) checks)]
    (reduce
     (fn [[old before] after]
       (let [report (d/with old (edits before after))
             db (:db-after report)]
         (doseq [[k query inputs answer] checks]
           (testing (str k " " query " inputs " inputs)
             (let [xs (answer before) ys (answer after)
                   removed (set/difference xs ys)
                   added (set/difference ys xs)]
               (is (= ys (apply d/q query db inputs) (d/view db k)))
               (is (= (merge (zipmap removed (repeat -1)) (zipmap added (repeat 1)))
                      (get-in report [:view-changes k] {})))
               (when (= xs ys) (is (identical? (d/view old k) (d/view db k)))))))
         [db after]))
     [start {}]
     [initial edited (assoc-in edited [2 :ban] #{:b})
      (update edited 1 dissoc :ban) (dissoc initial 1 2) initial {} edited])))
