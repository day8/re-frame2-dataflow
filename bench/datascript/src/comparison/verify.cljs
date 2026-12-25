(ns comparison.verify
  "Throw on disagreement in the advanced build too. The browser runner
   propagates these failures to the command line and CI."
  (:require [clojure.set :as set]
            [comparison.fixtures :as f]
            [datascript.core :as ds]
            [re-frame2.dataflow :as d]))

(defn check [label expected actual]
  (when-not (= expected actual)
    (throw (js/Error. (str "Mismatch at " label
                           (cond
                             (and (set? expected) (set? actual))
                             (str " (sample missing " (pr-str (first (remove actual expected)))
                                  ", extra " (pr-str (first (remove expected actual))) ")")
                             (and (coll? expected) (coll? actual))
                             (str " (expected " (count expected) ", got " (count actual) ")")
                             :else
                             (str " (expected " expected ", got " actual ")")))))))

(defn relation [label expected actual]
  ;; Some DataScript aggregates return sequences. Check multiplicity too.
  (check label (count expected) (count actual))
  (check label (set expected) actual))

(defn attach [db [k query & args]]
  (apply d/materialise db k query args))

(defn- delta [before after]
  (merge (zipmap (set/difference before after) (repeat -1))
         (zipmap (set/difference after before) (repeat 1))))

;; Small cases adapted from DataScript's query, query_not, query_aggregates
;; and transact tests. Explicit expected values catch a miswired fixture.
(defn- compatibility []
  (let [rows [{:db/id 1 :name "Ivan" :age 15 :alias ["one" "both"]}
              {:db/id 2 :name "Petr" :age 37 :alias ["two" "both"]}
              {:db/id 3 :name "Ivan" :age 37}
              {:db/id 4 :age 15}]
        changes [[:db/add 1 :name "Ada"] [:db/add 1 :alias "new"]]
        removals [[:db/retract 1 :name "Ada"] [:db/retract 1 :alias "one"]]
        run (fn [txs cases]
              (let [db (reduce d/db-with (d/empty-db f/schema) txs)
                    ref (reduce ds/db-with (ds/empty-db f/reference) txs)]
                (doseq [[k query expected] cases]
                  (relation [k :reference] (ds/q query ref) expected)
                  (check [k :fresh] expected (d/q query db))
                  (check [k :initial] expected (d/view (d/materialise db k query) k)))))
        name-q '[:find ?n :where [1 :name ?n]]
        alias-q '[:find ?v :where [1 :alias ?v]]]
    (run [rows]
         [[:presence '[:find ?e :where [?e :name _]] #{[1] [2] [3]}]
          [:join '[:find ?e ?a :where [?e :name "Ivan"] [?e :age ?a]] #{[1 15] [3 37]}]
          [:self '[:find ?x ?y :where [?x :name ?n] [?y :name ?n]]
           #{[1 1] [1 3] [3 1] [3 3] [2 2]}]
          [:four '[:find ?x ?y ?n :where [?x :name "Ivan"] [?x :age ?a]
                   [?y :age ?a] [?y :name ?n]]
           #{[1 1 "Ivan"] [3 2 "Petr"] [3 3 "Ivan"]}]
          [:shared '[:find ?x ?y :where [?x :alias ?a] [?y :alias ?a]]
           #{[1 1] [1 2] [2 1] [2 2]}]
          [:negative '[:find ?x :where [?x :name _] (not [?x :name "Ivan"])] #{[2]}]
          [:distinct-sum '[:find (sum ?a) :where [?e :age ?a]] #{[52]}]
          [:with-entity '[:find (sum ?a) (min ?a) (max ?a) (count ?a) (count-distinct ?a)
                          :with ?e :where [?e :age ?a]] #{[104 15 37 4 2]}]])
    (run [rows changes]
         [[:replace name-q #{["Ada"]}]
          [:add-many alias-q #{["one"] ["both"] ["new"]}]])
    (run [rows changes removals]
         [[:retract-one name-q #{}]
          [:retract-many alias-q #{["both"] ["new"]}]])))

;; DataScript issues.cljc, issue-373. Modify a dense indexed field through
;; one branch, fork from the original, then reread every old index entry.
(defn- snapshots []
  (let [ops (fn [op xs] (mapv #(vector op 1 :v %) xs))
        evens (set (range 0 8192 2))
        q '[:find ?e ?v :where [?e :v ?v]]
        root (-> (d/empty-db {:v {:type :int :many? true :index? true}})
                 (d/db-with (ops :db/add (range 0 8192 2)))
                 (d/materialise :all q))
        child (d/db-with root (concat (ops :db/add (range 1 2048 2))
                                      (ops :db/retract (range 0 2048 2))
                                      (ops :db/add (range 4096 6144))))
        sibling (d/db-with root [[:db/retract 1 :v 44]])
        want (into (set (range 1 2048 2)) (concat (range 2048 8192 2) (range 4096 6144)))]
    (doseq [[k db values] [[:child child want] [:sibling sibling (disj evens 44)] [:root root evens]]]
      (let [rows (into #{} (map #(vector 1 %)) values)]
        (check [k :pull] values (:v (d/pull db [:v] 1)))
        (check [k :datoms] rows (set (d/datoms db :v)))
        (check [k :query] rows (d/q q db))
        (check [k :view] rows (d/view db :all))))
    (doseq [v evens]
      (check [:root :lookup v] #{[1]} (d/q '[:find ?e :in $ ?v :where [?e :v ?v]] root v)))))

(def history-queries
  (into f/queries
        [[:pairs '[:find ?x ?y :where [?x :alias ?a] [?y :alias ?a]]]
         [:missing '[:find ?e :where [?e :name _] (not [?e :alias "A1"])]]
         [:totals '[:find ?n (sum ?s) (count ?s) :with ?e
                    :where [?e :name ?n] [?e :salary ?s] [?e :alias _]]]]))

(defn- answers [ref]
  (into {} (for [[k q & args] history-queries
                 :let [rows (apply ds/q q ref args)]]
             (do (check [k :unique] (count rows) (count (set rows)))
                 [k (set rows)]))))

(defn- verify-version [i {:keys [fresh live expected]}]
  (doseq [[k q & args] history-queries]
    (check [i k :fresh] (expected k) (apply d/q q fresh args))
    (check [i k :maintained] (expected k) (d/view live k))))

(defn- advance [i {:keys [fresh live ref expected] :as parent} tx]
  ;; Keep the fresh database free of plans and any indexes installed by a view.
  (let [report (d/with live tx)
        new-ref (ds/db-with ref tx)
        want (answers new-ref)
        child {:fresh (d/db-with fresh tx) :live (:db-after report)
               :ref new-ref :expected want}]
    (verify-version i child)
    (check [i :clause-order] (:q4 want) (:q4-early want))
    (doseq [[k rows] want]
      (check [i k :signed-change] (delta (expected k) rows)
             (get-in report [:view-changes k] {})))
    (verify-version [i :parent] parent)
    child))

(defn- history []
  (let [rows (mapv f/person (range 1 25))
        db (d/db-with (d/empty-db f/schema) rows)
        ref (ds/db-with (ds/empty-db f/reference) rows)
        root {:fresh db :live (reduce attach db history-queries)
              :ref ref :expected (answers ref)}
        versions
        (reduce
         (fn [states i]
           (let [e (inc (mod (* 7 i) 24))
                 parent (if (zero? (mod i 5)) (nth states (quot i 2)) (peek states))
                 ;; On the second visit, reverse the name and tag edits.
                 turn (+ i (quot i 24))
                 tx [[:db/add e :salary (nth [50000 50001 49999] (mod turn 3))]
                     [:db/add e :name (if (even? turn) "Anastasia" "Ivan")]
                     [:db/add e :age 35]
                     [:db/add e :alias "shared"]
                     [(if (odd? turn) :db/add :db/retract) e :alias "A1"]
                     [:db/add e :alias "temporary"] [:db/retract e :alias "temporary"]]]
             (conj states (advance (inc i) parent tx))))
         [root] (range 48))]
    (doseq [[i version] (map-indexed vector versions)] (verify-version i version))
    (count versions)))

(defn run []
  (compatibility)
  (snapshots)
  {:versions (history) :queries (count history-queries)})
