(ns indexes
  "Measure one optional reverse index at a time on an immutable snapshot."
  (:require [re-frame2.dataflow :as d]))

(defn- check [label expected actual]
  (when-not (= expected actual)
    (throw (js/Error. (str "Index benchmark mismatch for " label)))))

(defn- team [e] (str "team/" (mod e 16)))
(defn- path [e] (str "profile/" e))
(defn- pay [e] (+ 60000 (mod (* e 7919) 100000)))

(def ^:private values {:path path :team team :pay pay})
(def ^:private snapshot (volatile! nil))

(defn- load-data [n attr indexed? repeats]
  (let [a (keyword attr)
        value (values a)
        db (d/empty-db {a {:type (if (= a :pay) :int :string) :index? indexed?}})
        rows (mapv (fn [e] {:db/id e a (value e)}) (range 1 (inc n)))]
    (vreset! snapshot nil)
    (clj->js
     (mapv (fn [i]
             (let [start (js/performance.now)
                   loaded (d/db-with db rows)
                   ms (- (js/performance.now) start)]
               (check :rows n (:rows (d/table-info loaded a)))
               (check :index indexed? (:indexed? (d/table-info loaded a)))
               (when (= i (dec repeats)) (vreset! snapshot loaded))
               ms))
           (range repeats)))))

(defn- trial [f batch]
  (let [start (js/performance.now)
        result (loop [i 1]
                 (let [x (f)]
                   (if (== i batch) x (recur (inc i)))))
        elapsed (- (js/performance.now) start)]
    (when (nil? result) (throw (js/Error. "Missing benchmark result")))
    (/ elapsed batch)))

(defn- measure [f]
  ;; Give even a fast index hit enough calls to span several timer ticks.
  (dotimes [_ 5] (trial f 1))
  (let [batch (loop [b 1]
                (if (or (>= b 512) (>= (* b (trial f b)) 3)) b
                    (recur (* 2 b))))]
    {:batch batch :ms (vec (repeatedly 15 #(trial f batch)))}))

(defn- queries [db n a]
  (let [target (min 7000 (quot n 2))
        search (fn [query expected]
                 (check query expected (d/q query db))
                 (assoc (measure #(count (d/q query db))) :matches (count expected)))]
    (case a
      :path {:hit (search [:find '?e :where ['?e :path (path target)]] #{[target]})
             :miss (search '[:find ?e :where [?e :path "absent"]] #{})}
      :team {:members (search '[:find ?e :where [?e :team "team/0"]]
                              (into #{} (map vector) (range 16 (inc n) 16)))
             :count (search '[:find (count ?e) :where [?e :team "team/0"]]
                            #{[(quot n 16)]})
             :groups (search '[:find ?team (count ?e) :where [?e :team ?team]]
                             (into #{} (map (fn [k] [(team k) (+ (quot n 16)
                                                                   (if (<= 1 k (mod n 16)) 1 0))]))
                                   (range 16)))}
      :pay (let [high (into #{} (keep #(when (>= (pay %) 140000) [%])) (range 1 (inc n)))]
             {:exact (search [:find '?e :where ['?e :pay (pay target)]]
                             (into #{} (map vector) (range target (inc n) 100000)))
              :range (search '[:find ?e :where [?e :pay ?v] [(>= ?v 140000)]] high)
              :range-count (search '[:find (count ?e) :where [?e :pay ?v] [(>= ?v 140000)]]
                                   #{[(count high)]})}))))

(defn- writes [db n a]
  (let [replacement (case a
                      :team #(team (inc %))
                      :pay #(+ 100000 (pay %))
                      :path #(str "renamed/" %))
        edits (mapv (fn [i]
                      (let [e (inc (mod (* 7919 i) n))]
                        [[:db/add e a (replacement e)]]))
                    (range 128))
        apply-edits #(reduce d/db-with db edits)
        child (apply-edits)]
    (doseq [[[_ e _ v]] edits]
      (check :parent ((values a) e) (get (d/pull db [a] e) a))
      (check :child v (get (d/pull child [a] e) a)))
    (let [ids (fn [v] (d/q [:find '?e :where ['?e a v]] child))]
      (check :removed false (contains? (ids ((values a) 1)) [1]))
      (check :added true (contains? (ids (replacement 1)) [1])))
    (measure apply-edits)))

(defn- run [n attr]
  (let [db @snapshot a (keyword attr)]
    (clj->js {:typedBytes (:bytes (d/table-info db a))
              :queries (queries db n a)
              :writes (writes db n a)})))

(defn init []
  (aset js/globalThis "loadIndexData" load-data)
  (aset js/globalThis "measureIndex" run)
  (aset js/globalThis "releaseIndexData" #(vreset! snapshot nil)))
