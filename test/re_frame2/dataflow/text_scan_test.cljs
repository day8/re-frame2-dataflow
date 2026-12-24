(ns re-frame2.dataflow.text-scan-test
  (:require [cljs.test :refer-macros [deftest is testing]]
            [re-frame2.dataflow.storage :as storage]))

(defn- check-filter [table rows op pred k]
  (testing (str op " " (pr-str k))
    (let [matches (filterv #(pred (second %) k) rows)
          ids (vec (dedupe (map first matches)))
          observed (storage/select-ids table op k)]
      (is (= matches (vec (storage/scan table op k))))
      (is (= ids (vec (array-seq observed))))
      (is (instance? js/Uint32Array observed)))))

(deftest mixed-direct-and-coded-strings
  ;; In one scan, the number of matching dictionary entries can go from
  ;; several, to zero, to one. The code for a given string can also change.
  (let [rows [[1 "ab"] [1 "abc"] [2 "ab"] [3 "xyz"]
              [4 "x"] [5 "y"] [6 "x"] [7 "y"]
              [8 "xyz"] [9 "ab"] [10 "ab"] [11 "ab"]
              [12 "orange"] [13 "東京"] [14 "ab"] [15 ""]
              [16 "ab"] [17 "ab"] [18 "ab"] [19 "ab"]]
        deltas (zipmap rows (repeat 1))]
    (doseq [index? [false true]]
      (let [base (storage/empty-table {:type :string :many? true
                                       :index? index? :block-size 4})
            t (storage/apply-delta base deltas)
            changed (storage/apply-delta t {[13 "東京"] -1 [13 "ab"] 1
                                            [6 "x"] -1 [6 "abc"] 1})]
        (doseq [table [changed t]
                [op pred] {'= = 'not= not=
                           'starts-with? #(.startsWith %1 %2)
                           'includes? #(.includes %1 %2)
                           'ends-with? #(.endsWith %1 %2)}
                k ["" "ab" "b" "東京" "京" "missing" "x"]]
          (check-filter table (vec (storage/entries table)) op pred k))))))

(deftest same-entity-multiple-matches
  (let [pairs [[1 "aba"] [1 "ab"] [1 "abb"] [2 "abb"] [2 "aaa"]
               [3 "abc"] [4 "z"] [4 "zebra"]]
        table (storage/apply-delta
               (storage/empty-table {:type :string :many? true :block-size 2})
               (zipmap pairs (repeat 1)))]
    (is (= [1 2 3] (vec (array-seq (storage/select-ids table 'starts-with? "a")))))
    (is (= [1 2 3 4] (vec (array-seq (storage/select-ids table 'includes? "")))))
    (is (empty? (storage/scan table 'includes? "absent")))))
