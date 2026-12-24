(ns re-frame2.dataflow.properties-test
  "Check each branch against ordinary entity maps and set comprehensions.
  The reference implementation has no indexes, query interpreter or deltas."
  (:require [cljs.test :refer-macros [deftest is testing]]
            [clojure.set :as set]
            [clojure.string :as str]
            [re-frame2.dataflow :as d]))

(def ^:private schema
  {:name   {:type :string :block-size 3}
   :salary {:type :int}
   :dept   {:type :keyword :index? true}
   :tags   {:type :keyword :many? true :index? true}})

(def ^:private doubled
  '[:find ?e ?v :where [?e :salary ?s] [(* ?s 2) ?v]])

(def ^:private queries
  [[:seniors
    '[:find ?e ?name :where [?e :dept :engineering] [?e :salary ?s]
      [(>= ?s 100000)] [?e :name ?name]]]
   [:names '[:find ?name (count ?e) :where [?e :name ?name]]]
   [:shared-names '[:find ?n :where [(:view :names) ?n ?k] [(> ?k 1)]]]
   [:name-starts-a '[:find ?e :where [?e :name ?n] [(starts-with? ?n "A")]]]
   [:tag-counts '[:find ?t (count-distinct ?e) :where [?e :tags ?t]]]
   [:senior-tags
    '[:find ?name ?t :where [(:view :seniors) ?e ?name] [?e :tags ?t]]]
   [:high
    '[:find ?name :where [?e :doubled ?v] [(> ?v 200000)] [?e :name ?name]]]
   [:tag-pairs
    '[:find ?x ?y :where [?e :tags ?x] [?e :tags ?y]]]
   [:colleagues
    '[:find ?a ?b :where [?a :tags ?t] [?a :dept ?d] [?b :dept ?d] [?b :tags ?t]]]
   [:payroll
    '[:find ?d (sum ?pay) (count ?e)
      :where [?e :dept ?d] [?e :salary ?pay] [?e :tags ?t]]]])

(defn- attach [db]
  (reduce (fn [db [k q]] (d/materialise db k q))
          (d/derive db :doubled {:type :int} doubled)
          queries))

;; Single-valued fields get replacements via maps or :db/add. The generator
;; only retracts tags. Every employee always has a name, salary and department.
(defn- edit [rows op]
  (if (map? op)
    (update rows (:db/id op) merge op)
    (let [[kind e a v] op]
      (if (= a :tags)
        (let [tags (get-in rows [e :tags] #{})
              next-tags ((if (= kind :db/add) conj disj) tags v)]
          (if (seq next-tags)
            (assoc-in rows [e :tags] next-tags)
            (update rows e dissoc :tags)))
        (assoc-in rows [e a] v)))))

(defn- model [rows]
  (let [people (vals rows)
        facts (into {} (for [a (keys schema)]
                         [a (set (for [[e row] rows
                                       v (if (= a :tags) (:tags row) [(a row)])]
                                   [e v]))]))
        twice (set (for [[e row] rows] [e (* (:salary row) 2)]))
        by-name (frequencies (map :name people))
        seniors (filter #(and (= :engineering (:dept %))
                              (>= (:salary %) 100000)) people)]
    {:rows rows
     :facts (assoc facts :doubled twice)
     :views
     {:doubled twice
      :seniors (set (for [p seniors] [(:db/id p) (:name p)]))
      :names (set (map vec by-name))
      :shared-names (set (for [[n k] by-name :when (> k 1)] [n]))
      :name-starts-a (set (for [[e p] rows :when (str/starts-with? (:name p) "A")] [e]))
      :tag-counts (set (map vec (frequencies (mapcat :tags people))))
      :senior-tags (set (for [p seniors t (:tags p)] [(:name p) t]))
      :high (set (for [p people :when (> (:salary p) 100000)] [(:name p)]))
      :tag-pairs (set (for [p people x (:tags p) y (:tags p)] [x y]))
      :colleagues
      (set (for [[a x] rows [b y] rows
                 :when (and (= (:dept x) (:dept y))
                            (some (get x :tags #{}) (:tags y)))]
             [a b]))
      ;; Each tagged employee contributes once, even with many tags or a
      ;; salary shared by other employees in the same department.
      :payroll (set (for [[dept ps] (group-by :dept (filter :tags people))]
                      [dept (reduce + (map :salary ps)) (count ps)]))}}))

(defn- difference [old new]
  (into {}
        (for [[k ys] new :let [xs (get old k)] :when (not= xs ys)]
          [k (merge (zipmap (set/difference xs ys) (repeat -1))
                    (zipmap (set/difference ys xs) (repeat 1)))])))

(defn- check-snapshot [{:keys [db rows views]}]
  (doseq [[e row] rows]
    (is (= (assoc row :doubled (* 2 (:salary row))) (d/pull db '[*] e))))
  (doseq [[k tuples] views]
    (is (= tuples (d/view db k)) (name k))))

(defn- step [{:keys [rows db facts views]} tx]
  (let [{:keys [db-before db-after changes view-changes]} (d/with db tx)
        child (assoc (model (reduce edit rows tx)) :db db-after)]
    (is (identical? db db-before))
    (is (= (difference facts (:facts child)) changes))
    (is (= (difference views (:views child)) view-changes))
    (check-snapshot child)
    (doseq [[k q] (conj queries [:doubled doubled])]
      (is (= (get-in child [:views k]) (d/q q db-after)) (name k))
      (when (= (views k) (get-in child [:views k]))
        (is (identical? (d/view db k) (d/view db-after k)) (name k))))
    child))

(defn- world [tx]
  (let [db (attach (d/db-with (d/empty-db schema) tx))
        parent (assoc (model (reduce edit {} tx)) :db db)]
    (check-snapshot parent)
    parent))

(deftest simultaneous-edits-and-hidden-witnesses
  (let [base (world [{:db/id 1 :dept :engineering :salary 100000 :name "Sam"}
                     {:db/id 2 :dept :engineering :salary 100000 :name "Sam"}
                     [:db/add 1 :tags :a] [:db/add 1 :tags :b]
                     [:db/add 2 :tags :a] [:db/add 2 :tags :b]])
        left (step base [[:db/retract 1 :tags :a] [:db/retract 2 :tags :a]])
        right (step base [[:db/retract 1 :tags :b] [:db/retract 2 :tags :b]])]
    (testing "Each sibling still has one witness for the same colleague pairs"
      (step left [[:db/retract 1 :tags :b]])
      (step right [[:db/retract 1 :tags :a]]))
    (testing "No intermediate result escapes a cancelling transaction"
      (step base [[:db/add 1 :salary 0] [:db/add 1 :salary 100000]
                  [:db/retract 2 :tags :b] [:db/add 2 :tags :b]]))
    (testing "Both inputs of a join can change for the same entity"
      (step base [{:db/id 1 :dept :sales :salary 85000 :name "Pat"}
                  [:db/retract 2 :tags :a] [:db/add 1 :tags :c]]))
    (run! check-snapshot [base left right])))

(defn- sampler [seed]
  ;; Products stay below 2^53. A seed and a step number reproduce each case.
  (let [state (volatile! seed)]
    (fn [xs]
      (nth xs (mod (vswap! state #(mod (* 48271 %) 2147483647)) (count xs))))))

(def ^:private staff [1 2 3 4 5 6 7 8])
(def ^:private salaries [0 80000 99999 100000 100001 150000])
(def ^:private departments [:engineering :design :sales])
(def ^:private names ["Alex" "Kim" "Mo"])

(defn- random-op [pick]
  (let [e (pick staff)]
    (case (pick [:move :pay :name :tag :tag])
      :move {:db/id e :salary (pick salaries) :dept (pick departments)}
      :pay [:db/add e :salary (pick salaries)]
      :name {:db/id e :name (pick names)}
      :tag [(pick [:db/add :db/retract]) e :tags (pick [:a :b :c])])))

(defn- history-steps []
  (let [n (js/Number (or (aget (.-env js/process) "DATAFLOW_HISTORY_STEPS") 48))]
    (when-not (and (js/Number.isSafeInteger n) (<= 48 n))
      (throw (ex-info "Expected a positive history length of at least 48" {})))
    n))

(deftest replay-branching-history
  (doseq [seed [73 517 1639]]
    (let [steps (history-steps)
          pick (sampler seed)
          initial (mapv (fn [e] {:db/id e :name (pick names)
                                 :dept (pick departments) :salary (pick salaries)})
                        staff)]
      (loop [history [(world initial)] i 1]
        (if (> i steps)
          (testing (str "Re-read all snapshots after later edits, seed " seed)
            (run! check-snapshot history))
          (let [parent (if (zero? (mod i 5)) (pick (range (dec i))) (dec i))
                tx (vec (repeatedly (pick [1 2 3 5 8]) #(random-op pick)))
                child (testing (str "seed " seed " step " i " parent " parent " tx " tx)
                        (step (nth history parent) tx))]
            (recur (conj history child) (inc i))))))))
