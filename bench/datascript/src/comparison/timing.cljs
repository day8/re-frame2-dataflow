(ns comparison.timing
  (:require [comparison.verify :as verify]
            [datascript.core :as ds]
            [re-frame2.dataflow :as d]))

(defn- trial [f batch]
  (let [start (js/performance.now)
        out (loop [i 0]
              (let [value (f i)]
                (if (< (inc i) batch) (recur (inc i)) value)))
        elapsed (- (js/performance.now) start)]
    (when (nil? out) (throw (js/Error. "Expected a result")))
    (/ elapsed batch)))

;; Batch short calls to reduce timer rounding. A pair gives the number of
;; calls for [Dataflow DataScript]. Each sample reports ms per call.
(defn samples [pass label batch f g warm samples]
  ;; A nil pass runs all the fixture checks without collecting timings.
  (let [[fb gb] (if (vector? batch) batch [batch batch])
        pairs (when (some? pass)
                (mapv (fn [i]
                        (if (or (nil? g) (even? (+ i pass)))
                          [(trial f fb) (when g (trial g gb))]
                          (let [s (trial g gb)] [(trial f fb) s])))
                      (range (+ samples warm))))]
    {:op label :batch batch :ms (when pairs (subvec pairs warm))}))

(defn measure [pass label batch f g]
  (if (= label "load")
    (samples pass label batch f g 2 7)
    (samples pass label batch f g 5 21)))

(defn query-pair [pass label batch query db ref & args]
  (let [s (apply ds/q query ref args)
        a (apply d/q query db args)]
    (verify/relation label s a)
    (assoc (measure pass label batch
                    (fn [_] (count (apply d/q query db args)))
                    (fn [_] (count (apply ds/q query ref args))))
           :rows (count a))))
