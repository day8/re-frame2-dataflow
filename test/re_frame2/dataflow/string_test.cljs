(ns re-frame2.dataflow.string-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.comparison :as cmp]))

(defn- load-labels [size strings]
  (d/db-with (d/empty-db {:label {:type :string :block-size size}})
             (mapv (fn [e s] [:db/add e :label s]) (iterate inc 1) strings)))

(deftest inspect-one-block
  (let [db (load-labels 3 ["a" "b" "a" "z" "y" "x"])
        copy (d/string-block db :label 2)]
    (is (= {:entities [1 2 3] :strings ["a" "b"] :codes [0 1 0]} copy))
    (is (every? vector? (vals copy)))
    (is (= {:entities [4 5 6] :strings ["z" "y" "x"] :codes nil}
           (d/string-block db :label 6)))
    (is (nil? (d/string-block db :label 7)))
    (is (nil? (d/string-block (d/db-with db [[:db/retract 2 :label]]) :label 2)))
    (is (thrown? js/Error (d/string-block db :label 0)))
    (is (thrown? js/Error (d/string-block (d/empty-db {:n {:type :int}}) :n 2)))))

(deftest identity-codes-and-changes-in-cardinality
  (let [parent (load-labels 4 ["a" "b" "c" "d"])
        rename (d/db-with parent [[:db/add 1 :label "e"]])
        repeat-b (d/db-with rename [[:db/add 1 :label "b"]])
        repeat-c (d/db-with repeat-b [[:db/add 1 :label "c"]])
        distinct (d/db-with repeat-c [[:db/add 1 :label "f"]])
        stats #(d/retained-info % :label)]
    (is (= {:blocks 1 :buffers 1 :bytes 16 :dictionary-entries 4} (stats [parent parent])))
    (is (= {:blocks 2 :buffers 1 :bytes 16 :dictionary-entries 8} (stats [parent rename])))
    (is (= {:blocks 2 :buffers 3 :bytes 24 :dictionary-entries 3} (stats [repeat-b repeat-c])))
    (is (= 16 (:bytes (d/table-info distinct :label))))
    (is (= ["a" "e" "b" "c" "f"]
           (mapv #(:label (d/pull % [:label] 1)) [parent rename repeat-b repeat-c distinct])))
    (is (= #{[1] [2]} (d/q '[:find ?e :where [?e :label "b"]] repeat-b)))
    (is (= #{[2]} (d/q '[:find ?e :where [?e :label "b"]] repeat-c)))
    (is (= #{[2] [3] [4]}
           (d/q '[:find ?e :where [?e :label ?v] [(not= ?v "e")]] rename)))))

(def starts '[:find ?e :in $ ?piece :where [?e :label ?s] [(starts-with? ?s ?piece)]])
(def projects '[:find ?e ?s :in $ ?piece :where [?e :label ?s] [(includes? ?s ?piece)]])
(def ends '[:find ?e :in $ ?piece :where [?e :label ?s] [(ends-with? ?s ?piece)]])

(deftest replace-in-batches-without-copying-unchanged-columns
  (let [initial (load-labels 4 ["a" "b" "a" "b" "e" "f" "g" "h"])
        edits [[:db/add 1 :label "b"] [:db/add 2 :label "a"]
               [:db/add 6 :label "h"] [:db/add 8 :label "f"]]
        child (d/db-with initial edits)
        merged (d/db-with initial [[:db/add 1 :label "b"] [:db/add 3 :label "b"]
                                   [:db/add 5 :label "f"] [:db/add 6 :label "g"]])
        split (d/db-with initial [[:db/add 1 :label "u"] [:db/add 3 :label "v"]])]
    (is (= {:blocks 4 :buffers 4 :bytes 40 :dictionary-entries 10}
           (d/retained-info [initial child] :label)))
    (is (= ["b" "a" "a" "b" "e" "h" "g" "f"] (mapv second (d/datoms child :label))))
    (is (= ["b" "b" "b" "b" "f" "g" "g" "h"] (mapv second (d/datoms merged :label))))
    (is (= ["u" "b" "v" "b" "e" "f" "g" "h"] (mapv second (d/datoms split :label))))
    (is (= ["a" "b" "a" "b" "e" "f" "g" "h"] (mapv second (d/datoms initial :label))))))

(deftest equal-delta-sizes-need-not-be-replacements
  (let [start (-> (d/empty-db {:label {:type :string :many? true}})
                  (d/db-with [[:db/add 1 :label "a"] [:db/add 2 :label "b"]]))
        child (d/db-with start [[:db/retract 1 :label "a"] [:db/retract 2 :label "b"]
                                [:db/add 1 :label "c"] [:db/add 1 :label "d"]])]
    (is (= #{[1 "c"] [1 "d"]} (set (d/datoms child :label))))
    (is (nil? (d/pull child [:label] 2)))))

(deftest widen-and-narrow-on-a-branch
  (let [labels (mapv #(str "id/" (mod % 256)) (range 258))
        before (d/materialise (load-labels 512 labels) :ids starts "new")
        wide (d/db-with before [[:db/add 1 :label "new/1"]])
        direct (d/db-with wide [[:db/add 2 :label "new/2"]])
        branch (d/db-with wide [[:db/add 1 :label "id/0"]])
        typed-bytes #(:bytes (d/table-info % :label))]
    (is (= (mapv #(* 258 %) [5 6 4 5]) (mapv typed-bytes [before wide direct branch])))
    (is (= [#{} #{[1]} #{[1] [2]} #{}] (mapv #(d/view % :ids) [before wide direct branch])))
    (is (= (vec (d/datoms before :label)) (vec (d/datoms branch :label))))
    (doseq [db [before wide direct branch]]
      (is (= (d/q starts db "new") (d/view db :ids))))))

(deftest indexed-equality-intersects-in-unsigned-id-order
  (let [ids [9 4294967295 11 1 21 101 2147483648 22]
        db (d/db-with (d/empty-db {:name {:type :string :index? true}
                                   :ok {:type :boolean}})
                      (mapv #(hash-map :db/id % :name "same" :ok (odd? %)) ids))
        query '[:find ?e :in $ ?s :where [?e :name ?s] [?e :ok true]]]
    (is (= (set (for [e ids :when (odd? e)] [e])) (d/q query db "same")))
    (is (= #{} (d/q query db "missing")))
    (is (= #{[1]} (d/q query (d/db-with db [[:db/add 1 :name "other"]]) "other")))))

(deftest literal-utf16-matching-across-layouts
  (let [lone (js/String.fromCharCode 55296)
        strings ["a" "a" "b" "😀" "b" "a" "" "Aa" "é" "é" "A.a" "a\u0000b" lone "東京" "😀a" "a*"]]
    (doseq [size [1 4 32]
            :let [db (load-labels size strings)]
            [query match?] [[starts str/starts-with?] [projects str/includes?] [ends str/ends-with?]]
            term ["" "a" "A" "a*" "." "é" "\u0000" "😀" "京" lone "absent"]]
      (testing (str size " " query " " (pr-str term))
        (let [expected (into #{} (keep-indexed (fn [i s]
                                                 (when (match? s term)
                                                   (if (= query projects) [(inc i) s] [(inc i)]))))
                             strings)
              db (d/materialise db :v query term)]
          (is (= expected (d/q query db term)))
          (is (= expected (d/view db :v)))
          (is (= term (get-in (d/explain db :v) [:steps 0 :scan-filter 1]))))))))

(deftest dictionary-predicate-evaluations
  (let [db (load-labels 8 (take 32 (cycle ["x" "x" "y" "z"])))
        visits (atom 0)
        pred (fn [s part] (swap! visits inc) (str/includes? s part))]
    (with-redefs [cmp/predicates (assoc cmp/predicates 'includes? pred)]
      (let [db (d/materialise db :v projects "x")]
        (is (= 12 @visits))
        (is (= 16 (count (d/view db :v))))
        (reset! visits 0)
        (is (= (d/view db :v) (d/q projects db "x")))
        (is (= 12 @visits))
        (reset! visits 0)
        (let [after (d/db-with db [[:db/add 1 :label "z"]])]
          (is (= 2 @visits))
          (is (= 15 (count (d/view after :v))))
          (is (= (d/q projects after "x") (d/view after :v))))))))

(deftest many-valued-support-and-reverse-index
  (let [base (-> (d/empty-db {:label {:type :string :many? true :index? true}
                              :other {:type :string}})
                 (d/db-with [[:db/add 1 :label "red"] [:db/add 1 :label "rose"]
                             [:db/add 2 :label "blue"] [:db/add 1 :other "ro"]])
                 (d/materialise :r starts "r"))
        one (d/db-with base [[:db/retract 1 :label "red"] [:db/add 1 :label "blue"]])
        none (d/db-with one [[:db/retract 1 :label "rose"]])]
    (is (= #{[1]} (d/view base :r) (d/view one :r)))
    (is (identical? (d/view base :r) (d/view one :r)))
    (is (= #{} (d/view none :r) (d/q starts none "r")))
    (is (= #{[1 "rose"]}
           (d/q '[:find ?e ?s :where [?e :label ?s] [?e :other ?prefix]
                  [(starts-with? ?s ?prefix)]] one)))
    (is (= #{[1] [2]} (d/q '[:find ?e :where [?e :label "blue"]] none)))
    (is (= (d/view one :r) (d/view (d/restore (d/snapshot one)) :r)))))

(deftest wrong-types-rejected-without-coercion
  (let [db (load-labels 4 ["one" "one"])]
    (is (thrown? js/Error (d/q starts db 3)))
    (is (thrown? js/Error (d/materialise db :bad projects :one)))
    (is (thrown? js/Error (d/q '[:find ?e :where [?e :label _] [(ends-with? ?e "1")]] db)))))
