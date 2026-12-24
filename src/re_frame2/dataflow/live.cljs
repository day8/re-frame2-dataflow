(ns re-frame2.dataflow.live
  "Subscription-owned queries. The adapter owns lifetimes, the database owns facts."
  (:require [re-frame2.dataflow :as d]
            [re-frame2.dataflow.flow :as flow]
            [re-frame2.dataflow.query :as q]
            [re-frame2.dataflow.transition :as transition]))

;; The binding lasts for a single synchronous computation, never for a frame.
;; The persistent owner is the concrete reaction supplied by the adapter.
(def ^:dynamic ^:private *owner* nil)
(defonce ^:private owners (js/WeakMap.))
(defonce ^:private adapters (js/WeakMap.))

(defn status
  "Diagnostic counters for a materialised reaction. Nil before first evaluation
   or after disposal. No facts, arguments or result tuples are returned."
  [reaction]
  (when-let [owner (.get owners reaction)]
    (:stats @owner)))

(defn- release! [owner replacement]
  (let [state @owner]
    (vreset! owner replacement)
    (when-let [db (:db state)] (transition/release! db))))

(defn- result [plan] (get-in plan [:projection :result]))

(defn- build [db query inputs old]
  ;; Keep only this plan's right-side indexes. The application may already
  ;; have its own durable views, which are advanced independently by d/with.
  (let [[prepared plan] (flow/prepare (assoc db :arrangements {}) query inputs)
        prior (result (:plan old))
        plan (if (and prior (= prior (result plan)))
               (assoc-in plan [:projection :result] prior)
               plan)]
    {:db db :plan plan :arrangements (:arrangements prepared)
     :stats (-> (or (:stats old) {:builds 0 :advances 0 :skips 0})
                (update :builds inc)
                (dissoc :last-work))}))

(defn- step [{:keys [db plan arrangements] :as old} next-db changes]
  (if (some #(contains? changes %) (:deps plan))
    (let [before (assoc db :arrangements arrangements)
          after (reduce-kv q/maintain (assoc next-db :arrangements arrangements) changes)
          [next-plan _ work] (flow/advance before after plan changes)]
      (-> old
          (assoc :db next-db :plan next-plan :arrangements (:arrangements after))
          (update-in [:stats :advances] inc)
          (assoc-in [:stats :last-work] work)))
    (-> old (assoc :db next-db)
        (update-in [:stats :skips] inc)
        (update :stats dissoc :last-work))))

(defn- evaluate! [owner db query inputs handler]
  (let [old @owner
        previous (:db old)]
    (if (identical? db previous)
      (result (:plan old))
      (let [next-state (if-let [changes (and previous (transition/between previous db))]
                         (step old db changes)
                         ;; First read, undo, a restored database, or a jump over
                         ;; multiple transactions. Never guess a delta from an ID.
                         (assoc (build db query inputs old) :handler handler :inputs inputs))]
        (transition/observe! db)
        (release! owner next-state)
        (result (:plan next-state))))))

(defn query
  "Layer-one handler for rf/reg-sub. Path selects a database in app-db.
   Arguments following the subscription ID supply the query's scalar inputs.
   Outside a managed reaction, use a fresh query."
  [path query-form]
  (when-not (and (vector? path) (vector? query-form))
    (throw (ex-info "Expected a database path and a query vector" {})))
  (let [handler (js-obj)]
    (fn [app-db query-v]
      (let [db (get-in app-db path)
            inputs (subvec query-v 1)
            owner *owner*
            old (when owner @owner)
            ;; A composite handler can call several queries synchronously.
            ;; Only the first may use this reaction's incremental state.
            own? (and owner (or (nil? old)
                                (and (identical? handler (:handler old))
                                     (= inputs (:inputs old)))))]
        (cond
          (nil? db) (do (when (and own? old) (release! owner nil)) #{})
          (not own?) (apply d/q query-form db inputs)
          :else (try
                  (evaluate! owner db query-form inputs handler)
                  (catch :default error
                    (release! owner nil)
                    (throw error))))))))

(defn- make-owned [make listen dispose sources f]
  (let [owner (volatile! nil)
        compute (fn [input] (binding [*owner* owner] (f input)))
        reaction (try (make sources compute)
                      (catch :default error
                        (release! owner ::closed)
                        (throw error)))
        close! (fn [& _]
                 (.delete owners reaction)
                 (release! owner ::closed))]
    (try
      (.set owners reaction owner)
      (listen reaction close!)
      reaction
      (catch :default error
        (close!)
        (dispose reaction)
        (throw error)))))

(defn adapter
  "Decorate the adapter once at rf/init!. Re-frame shares one reaction per
   frame and concrete query vector. Its disposal releases the incremental plan."
  [{make :make-derived-value listen :add-on-dispose! dispose :dispose! :as base}]
  (when-not (every? fn? [make listen dispose])
    (throw (ex-info "Live queries require disposable derived values" {})))
  (or (.get adapters base)
      (let [wrapped (assoc base :make-derived-value
                           (fn [sources f]
                             (if (= 1 (count sources))
                               (make-owned make listen dispose sources f)
                               (make sources f))))]
        (.set adapters base wrapped)
        (.set adapters wrapped wrapped)
        wrapped)))
