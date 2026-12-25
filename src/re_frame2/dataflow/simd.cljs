(ns re-frame2.dataflow.simd
  "Opt-in signed 32-bit comparison kernels. Each JS realm owns its scratch space."
  (:require [re-frame2.dataflow.simd-bytes :as bytes]))

(def ^:private operators
  {'= ["eq" (fn [x y] (== x y))] 'not= ["ne" (fn [x y] (not (== x y)))]
   '< ["lt" <] '<= ["le" <=] '> ["gt" >] '>= ["ge" >=]})

(defonce ^:private backend (volatile! nil))

(defn enabled? []
  (some? @backend))

(defn disable!
  "Release the scratch memory and use the scalar path. Returns false."
  []
  (vreset! backend nil)
  false)

(defn- instantiate []
  ;; Wasm's byte order must agree with the host's typed arrays.
  (when (and (exists? js/WebAssembly)
             (= 1 (aget (js/Uint8Array. (.-buffer (js/Uint16Array. #js [1]))) 0)))
    (let [binary (js/Uint8Array.from (js/atob bytes/module-base64)
                                     (fn [^string c] (.charCodeAt c 0)))
          module (js/WebAssembly.Module. binary)
          exports (.-exports (js/WebAssembly.Instance. module))
          buffer (.-buffer ^js (aget exports "memory"))
          address ((aget exports "address"))
          capacity ((aget exports "capacity"))]
      {:exports exports
       :input (js/Int32Array. buffer address capacity)
       :output (js/Uint32Array. buffer address capacity)})))

(defn enable!
  "Try synchronous SIMD initialisation. A missing feature or a CSP restriction
   leaves the scalar selector in place. Returns the resulting enabled state."
  []
  (when-not (enabled?)
    (vreset! backend (try (instantiate) (catch :default _ nil))))
  (enabled?))

(defn- scalar [vs pred k]
  (let [n (.-length vs)
        offsets (js/Uint32Array. n)]
    (loop [i 0 used 0]
      (cond
        (== i n) (.subarray offsets 0 used)
        (pred (aget vs i) k) (do (aset offsets used i)
                                 (recur (inc i) (inc used)))
        :else (recur (inc i) used)))))

(defn- vectorized [{:keys [input output exports]} vs op k]
  (let [scan (aget exports op)
        n (.-length vs)
        cap (.-length input)]
    (if (<= n cap)
      (do
        (.set input vs)
        ;; Copy out before another scan can overwrite the scratch region.
        (.slice output 0 (scan n k 0)))
      (let [offsets (js/Uint32Array. n)]
        (loop [start 0 used 0]
          (if (< start n)
            (let [end (min n (+ start cap))]
              (.set input (.subarray vs start end))
              (let [matches (scan (- end start) k start)]
                (.set offsets (.subarray output 0 matches) used)
                (recur end (+ used matches))))
            (.subarray offsets 0 used)))))))

(defn- vector-bound? [k]
  (and (enabled?) (js/Number.isInteger k) (<= -2147483648 k 2147483647)))

(defn count-i32
  "Count matching rows without writing offsets. Use the same bounds as select-i32."
  [vs op k]
  (let [[export-name pred] (get operators op)
        n (alength vs)]
    (if (vector-bound? k)
      (let [{:keys [input exports]} @backend
            f (aget exports (str "count_" export-name))
            cap (alength input)]
        (if (<= n cap)
          (do (.set input vs) (f n k))
          (loop [i 0 total 0]
            (if (< i n)
              (let [end (min n (+ i cap))]
                (.set input (.subarray vs i end))
                (recur end (+ total (f (- end i) k))))
              total))))
      (loop [i 0 total 0]
        (if (== i n) total
            (recur (inc i) (if (pred (aget vs i) k) (inc total) total)))))))

(defn select-i32
  "Return a Uint32Array of ascending offsets in the supplied Int32Array.
   Compare against a number using one of = not= < <= > >=. Thresholds outside
   signed int32 or with a fractional component keep JS number semantics."
  [vs op k]
  (let [[export-name pred] (get operators op)]
    (when-not (and pred (number? k) (instance? js/Int32Array vs))
      (throw (ex-info "Expected an Int32Array, comparison symbol and number"
                      {:op op :constant k})))
    (if (vector-bound? k)
      (vectorized @backend vs export-name k)
      (scalar vs pred k))))
