(ns perf
  "Small, repeatable Chromium workloads. Keep construction and checks out of timed regions."
  (:require [re-frame2.dataflow :as d]
            [re-frame2.dataflow.simd :as simd]))

(def n 16384)
(def edits 128)
(def schema {:team {:type :string} :path {:type :string} :pay {:type :int}})
(def eligible '[:find ?e :where [?e :team "team/0"] [?e :pay ?p] [(>= ?p 100000)]])

(defn- employee [e]
  {:db/id e :team (str "team/" (mod e 16)) :path (str "profile/" e)
   :pay (+ 60000 (mod (* e 7919) 100000))})

(defn- check [expected actual]
  (when-not (= expected actual)
    (throw (ex-info "Fixture mismatch" {:expected expected :actual actual}))))

(defn- measure [batch f verify!]
  (let [run (fn []
              (let [start (js/performance.now)
                    out (loop [j 1]
                          (let [v (f)]
                            (if (= j batch) v (recur (inc j)))))
                    ms (- (js/performance.now) start)]
                (verify! out)
                (/ ms batch)))]
    (dotimes [_ 4] (run))
    (let [samples (sort (repeatedly 15 run))]
      {:ms (nth samples 7) :batch batch})))

(defn- edit-case [base a replacement]
  (let [txs (mapv (fn [i]
                    (let [e (inc (mod (* i 521) n))]
                      [[:db/add e a (replacement e)]]))
                  (range edits))
        batch (mapv first txs)
        apply-all #(reduce d/db-with base txs)
        apply-batch #(d/db-with base batch)
        snapshots (vec (reductions d/db-with base txs))
        verify! (fn [db]
                  (check (d/q eligible db) (d/view db :eligible))
                  (doseq [[[_ e _ v]] txs]
                    (check v (get (d/pull db [a] e) a))
                    (check (get (employee e) a) (get (d/pull base [a] e) a))))]
    (verify! (peek snapshots))
    (check (d/snapshot (peek snapshots)) (d/snapshot (apply-batch)))
    {:initial (d/retained-info [base] a)
     :history (d/retained-info snapshots a)
     :two-versions (d/retained-info [base (apply-batch)] a)
     :one-transaction (measure 1 apply-batch verify!)
     :edit-batch (measure 1 apply-all verify!)}))

(defn- queries [base tx]
  (let [search (fn [query pred]
                 (let [expected (into #{} (keep #(when (pred %) [(:db/id %)])) tx)]
                   (measure 16 #(d/q query base) #(check expected %))))]
    {:label (search '[:find ?e :where [?e :team "team/0"]] #(= (:team %) "team/0"))
     :unique (search '[:find ?e :where [?e :path "profile/7000"]] #(= (:db/id %) 7000))
     :miss (search '[:find ?e :where [?e :path "absent"]] (constantly false))
     :prefix (search '[:find ?e :where [?e :team ?s] [(starts-with? ?s "team/0")]]
                     #(= (:team %) "team/0"))
     :substring-miss (search '[:find ?e :where [?e :team ?s] [(includes? ?s "absent")]]
                             (constantly false))
     :unique-prefix (search '[:find ?e :where [?e :path ?s] [(starts-with? ?s "profile/7000")]]
                            #(= (:db/id %) 7000))}))

(def grouped '[:find ?label (count ?e) :where [?e :team ?label]])
(def count-members '[:find (count ?e) :where [?e :team "team/0"]])

(defn- grouping [base]
  (let [expected (into #{} (map (fn [i] [(str "team/" i) (/ n 16)])) (range 16))]
    {:groups (measure 1 #(d/q grouped base) #(check expected %))
     :build-groups (measure 1 #(d/materialise base :groups grouped)
                            #(check expected (d/view % :groups)))
     :count-members (measure 4 #(d/q count-members base) #(check #{[(/ n 16)]} %))}))

(defn- loading [rows]
  ;; Reuse prebuilt transactions. The timer includes validation and publication.
  (let [blank (d/empty-db schema)
        adds (into [] (mapcat (fn [{:keys [db/id team path pay]}]
                                [[:db/add id :team team] [:db/add id :path path]
                                 [:db/add id :pay pay]])) rows)
        expected (into #{} (keep (fn [{:keys [db/id team pay]}]
                                   (when (and (= "team/0" team) (>= pay 100000)) [id]))) rows)
        verify! (fn [db]
                  (doseq [a (keys schema)]
                    (check (count rows) (:rows (d/table-info db a))))
                  (doseq [id [1 (quot (count rows) 2) (count rows)]]
                    (check (employee id) (d/pull db '[*] id)))
                  (check expected (d/q eligible db)))]
    {:load-maps (measure 1 #(d/db-with blank rows) verify!)
     :load-datoms (measure 1 #(d/db-with blank adds) verify!)}))

(defn- run []
  (let [tx (mapv employee (range 1 (inc n)))
        initial (d/db-with (d/empty-db schema) tx)
        base (d/materialise initial :eligible eligible)
        expected (d/q eligible initial)]
    (clj->js
     {:rows n :edits edits :load-rows 4096
      :queries (merge (queries base tx) (grouping base) (loading (subvec tx 0 4096))
                      {:build-eligible (measure 1 #(d/materialise initial :result eligible)
                                                #(check expected (d/view % :result)))})
      :team (edit-case base :team #(str "team/" (mod (inc %) 16)))
      :path (edit-case base :path #(str "renamed/" %))
      :pay (edit-case base :pay #(+ 170000 %))})))

(defn- consumers []
  (let [n 65536
        rows (mapv (fn [i] (assoc (employee i) :dept (+ 100001 (mod i 64)))) (range 1 (inc n)))
        db (d/db-with (d/empty-db (assoc schema :dept {:type :ref} :region {:type :int}))
                      (into rows (map (fn [i] {:db/id (+ 100001 i) :region (mod i 4)}) (range 64))))
        q '[:find (count ?e) :in $ ?k :where [?e :pay ?p] [(>= ?p ?k)]]
        pair '[:find (count ?e) :where [?e :team "team/0"] [?e :pay ?p] [(>= ?p 110000)]]
        groups '[:find ?t (count ?e) :where [?e :pay ?p] [(>= ?p 110000)] [?e :team ?t]]
        matched (filterv #(>= (:pay %) 110000) rows)
        counts (frequencies (map :team matched))
        trial (fn [query expected & args]
                (measure 8 #(apply d/q query db args) #(check expected %)))
        filtered (fn []
                   {:count (trial q #{[(count matched)]} 110000)
                    :miss (trial q #{} 160000)
                    :pair (trial pair #{[(counts "team/0")]})
                    :groups (trial groups (set (map vec counts)))})
        pull (fn [ids]
               (let [fields [:pay :team] expected (mapv #(d/pull db fields %) ids)]
                 (measure (if (< (count ids) 100) 64 1)
                          #(d/pull-many db fields ids)
                          #(check expected %))))]
    (try
      (simd/disable!)
      (let [js (filtered)
            wasm (when (simd/enable!) (filtered))]
        (clj->js
         {:scalar js :simd wasm
          :fields (trial '[:find (count ?e) :where [?e :pay _] [?e :team _]] #{[n]})
          :join (trial '[:find (count ?e) :where [?d :region 1] [?e :dept ?d]] #{[(/ n 4)]})
          :window (pull (vec (range 14111 14151)))
          :scatter (pull (mapv #(inc (mod (* % 7919) n)) (range 40)))
          :page (pull (vec (range 14111 18207)))
          :permutation (pull (mapv #(inc (mod (* % 7919) n)) (range 4096)))}))
      (finally (simd/disable!)))))

(defn init []
  (aset js/globalThis "measureConsumers" consumers)
  (aset js/globalThis "measureEV" run))
