(ns re-frame2.dataflow.histogram
  "Projection of one complete EV relation onto V and its multiplicity.
   Each [E V] pair is unique, even for a many-valued attribute."
  (:require [re-frame2.dataflow.storage :as storage]))

(defn- counts? [term e]
  (and (seq? term) (#{'count 'count-distinct} (first term)) (= e (second term))))

(defn fits? [terms e v]
  ;; At least one group key must survive, so different groups cannot emit
  ;; the same tuple. Count and distinct count of E coincide within V.
  (and (some #{v} terms)
       (every? #(or (= % v) (counts? % e)) terms)))

(defn counts-only? [terms e]
  (every? #(counts? % e) terms))

(defn- tuple [terms v n]
  (when (pos? n)
    (mapv #(if (symbol? %) v n) terms)))

(defn batch [table terms]
  (reduce-kv (fn [out v n] (conj out (tuple terms v n)))
             #{} (storage/value-counts table)))

(defn- add [m v w]
  (let [n (+ (get m v 0) w)]
    (if (zero? n) (dissoc m v) (assoc m v n))))

(defn- changes [delta]
  (reduce-kv (fn [m [_ v] w] (add m v w)) {} delta))

(defn advance [before db {:keys [histogram projection] :as plan} updates]
  (let [{:keys [terms support result]} projection
        delta (if before
                (changes (get updates histogram))
                (storage/value-counts (get-in db [:tables histogram])))
        [counts rows out]
        (reduce-kv
         (fn [[counts rows out] v w]
           (let [after (add counts v w)
                 old (tuple terms v (get counts v 0))
                 new (tuple terms v (get after v 0))]
             (if (= old new)
               [after rows out]
               [after (cond-> rows old (disj old) new (conj new))
                (cond-> out old (assoc old -1) new (assoc new 1))])))
         [support result {}] delta)]
    [(assoc plan :projection (assoc projection :support counts :result rows))
     out {:stage-deltas [(count delta)] :output-count (count out)}]))
