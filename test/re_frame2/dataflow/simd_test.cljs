(ns re-frame2.dataflow.simd-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [re-frame2.dataflow.simd :as simd]
            [re-frame2.dataflow.simd-bytes :as bytes]))

(defn- exercise [f]
  (let [initial (simd/enabled?)]
    (try
      (simd/disable!)
      (testing "scalar" (f))
      (let [available (simd/enable!)]
        ;; The Node job must execute the actual module, including on CI.
        ;; Browsers can legitimately prohibit Wasm compilation through CSP.
        (when (and (exists? js/process) (some-> js/process .-versions .-node))
          (is available "Expected Node to load the SIMD module"))
        (when available
          (is (simd/enable!) "Re-enabling is idempotent")
          (testing "Wasm enabled" (f))))
      (finally
        (if initial (simd/enable!) (simd/disable!))))))

(def ^:private comparisons {'= = 'not= not= '< < '<= <= '> > '>= >=})

(defn- correct?
  "Check every offset in order without building a second array of matches."
  [vs op pred k]
  (let [offsets (simd/select-i32 vs op k)]
    (and (instance? js/Uint32Array offsets)
         (= (alength offsets) (simd/count-i32 vs op k))
         (loop [i 0 used 0]
           (cond
             (= i (alength vs)) (= used (alength offsets))
             (not (pred (aget vs i) k)) (recur (inc i) used)
             (not= i (aget offsets used)) false
             :else (recur (inc i) (inc used)))))))

(defn- sample [n]
  (let [backing (js/Int32Array. (+ n 9))
        pattern #js [-2147483648 -1 0 1 2147483647 0 -1000 1000]]
    (dotimes [i (alength backing)]
      (aset backing i (aget pattern (mod i 8))))
    (.subarray backing 3 (+ 3 n))))

(deftest dictionary-mask
  (exercise
   (fn []
     (doseq [n [0 1 3 4 17 512 8192 8193 16387]
             :let [vs (sample n)
                   codes (js/Uint8Array. n)
                   _ (dotimes [i n] (aset codes i (if (zero? (mod i 3)) 255 0)))]
             [op pred] comparisons k [-2147483648 -0.5 0 2147483647]]
       (is (= (count (filter #(pred (aget vs %) k) (range 0 n 3)))
              (simd/count-i32 vs op k codes 255)))))))

(deftest thresholds-and-tails
  (exercise
   (fn []
     (doseq [n [0 1 2 3 4 5 6 7 8 9 128]
             :let [vs (sample n)]
             [op pred] comparisons
             k [-2147483649 -2147483648 -1 -0.5 0 0.5 2147483647 2147483648
                js/Infinity js/NaN]]
       (is (correct? vs op pred k) (str n " lanes " op " " k))))))

(deftest chunk-boundaries
  (exercise
   (fn []
     (doseq [n [8191 8192 8193 16387]
             :let [vs (sample n)]
             [op pred] comparisons]
       (is (correct? vs op pred 0) (str "chunked " n " " op))))))

(deftest scratch-never-escapes
  (exercise
   (fn []
     (let [vs (js/Int32Array. #js [1 2 3 4 5 6 7])
           original (simd/select-i32 vs '> 3)]
       (is (= 0 (alength (simd/select-i32 vs '< -1))))
       (is (= 7 (alength (simd/select-i32 vs '>= 1))))
       (is (= [3 4 5 6] (vec (js/Array.from original))))
       (is (= [1 2 3 4 5 6 7] (vec (js/Array.from vs))))))))

(deftest unavailable-backend
  (let [initial (simd/enabled?)]
    (try
      (simd/disable!)
      (with-redefs [bytes/module-base64 "AA=="]
        (is (false? (simd/enable!))))
      (is (false? (simd/enabled?)))
      (is (correct? (sample 16) '> > 0))
      (finally (when initial (simd/enable!))))))

(deftest invalid-arguments
  (is (thrown? js/Error (simd/count-i32 (sample 4) '= 0 (js/Uint8Array. 3) 1)))
  (is (thrown? js/Error (simd/count-i32 (sample 4) '= 0 nil 1)))
  (is (thrown? js/Error (simd/select-i32 (sample 0) 'contains 1)))
  (is (thrown? js/Error (simd/select-i32 (sample 1) '= nil)))
  (is (thrown? js/Error (simd/select-i32 (js/Float64Array. 1) '> 0))))
