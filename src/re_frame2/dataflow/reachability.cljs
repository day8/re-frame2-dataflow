(ns re-frame2.dataflow.reachability
  "Incremental positive-length transitive closure over a set of reference pairs."
  (:require [clojure.set :as set]))

(defn- store [index source targets]
  (if (empty? targets)
    (dissoc index source)
    (assoc index source targets)))

(defn- link [index source target]
  (assoc index source (conj (get index source #{}) target)))

(defn- unlink [index source target]
  (store index source (disj (get index source) target)))

(defn- walk
  "Expand only the latest frontier. Known vertices already have all their
  changed outgoing edges in seeds, so traversing them again is unnecessary."
  [edges seeds known]
  (let [fresh (set/difference seeds known)]
    (loop [frontier fresh, seen fresh]
      (if (empty? frontier)
        seen
        (let [add (fn [acc v]
                    (if (or (contains? known v) (contains? seen v))
                      acc
                      (conj acc v)))
              more (reduce (fn [acc u] (reduce add acc (get edges u)))
                           #{} frontier)]
          (recur more (into seen more)))))))

(defn build
  "Index direct edges and both directions of the reachable relation."
  [edges]
  (let [out (reduce (fn [m [a b]] (link m a b)) {} edges)
        down (reduce-kv (fn [m a bs] (assoc m a (walk out bs #{}))) {} out)
        up (reduce-kv (fn [m a bs] (reduce #(link %1 %2 a) m bs)) {} down)]
    {:edges out :down down :up up}))

(defn pairs
  "Enumerate each reachable ordered pair once. Cycles include self-pairs."
  [{:keys [down]}]
  (mapcat (fn [[a bs]] (map #(vector a %) bs)) down))

(defn- schedule
  "The first changed edge in a path must start at the root or a vertex
  previously reachable from it. Any deletion there requires a fresh walk."
  [up [edges work :as acc] [a b] weight]
  (let [add? (case weight
               1 true
               -1 false
               (throw (ex-info "Expected a unit change to a reference pair"
                               {:edge [a b] :weight weight})))]
    (if (= add? (contains? (get edges a) b))
      acc
      [((if add? link unlink) edges a b)
       (reduce (fn [plan root]
                 (let [seeds (get plan root #{})]
                   (cond
                     (= seeds :recompute) plan
                     add? (assoc plan root (conj seeds b))
                     :else (assoc plan root :recompute))))
               work (conj (get up a #{}) a))])))

(defn- refresh
  "Apply a root's exact set difference to the reverse index and the output."
  [edges [down up delta :as acc] root plan]
  (let [before (get down root #{})
        rebuild? (= plan :recompute)
        found (if rebuild?
                (walk edges (get edges root #{}) #{})
                (walk edges plan before))
        added (if rebuild? (set/difference found before) found)
        removed (when rebuild? (set/difference before found))]
    (if (and (empty? added) (empty? removed))
      acc
      [(store down root (if rebuild? found (into before added)))
       (reduce #(link %1 %2 root) (reduce #(unlink %1 %2 root) up removed) added)
       (reduce #(assoc! %1 [root %2] 1)
               (reduce #(assoc! %1 [root %2] -1) delta removed)
               added)])))

(defn advance
  "Apply {[source target] +/-1} and return [new-state reachability-delta stats].
  All paths are evaluated against the final graph for this transaction."
  [{:keys [edges up down] :as state} delta]
  (let [[out work] (reduce-kv (partial schedule up) [edges {}] delta)
        [targets origins changes] (reduce-kv (partial refresh out)
                                            [down up (transient {})] work)]
    [(if (empty? work) state {:edges out :down targets :up origins})
     (persistent! changes)
     {:roots-visited (count work)
      :roots-recomputed (count (filter #{:recompute} (vals work)))}]))
