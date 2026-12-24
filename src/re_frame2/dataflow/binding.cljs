(ns re-frame2.dataflow.binding
  "Projection for bindings whose variables the query compiler has proven present.")

(defn retain [binding vars]
  ;; Every keyword is a legal payload, including :cljs.core/not-found.
  (reduce (fn [out v] (assoc out v (get binding v))) {} vars))
