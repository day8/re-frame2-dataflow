(ns example.fanout
  "Activation and update cost for independent subscriptions on the same column."
  (:require [re-frame.core :as rf]
            [re-frame.substrate.plain-atom :as plain]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.live :as live]))

(def teams (mapv #(str "team-" %) (range 8)))
(def people (mapv (fn [id] {:db/id id :team (teams (mod id 8))}) (range 1 4097)))
;; Stride 31 spreads the edits across the column and all eight teams.
(def moves (mapv (fn [id] {:db/id id :team (teams (mod (inc id) 8))})
                 (take 128 (range 1 4097 31))))

(rf/reg-event ::start (fn [{:keys [db]} [_ snapshot]] {:db (assoc db :team snapshot)}))
(rf/reg-event ::move (fn [{:keys [db]} [_ tx]] {:db (update db :team d/db-with tx)}))
(rf/reg-sub ::people (live/query [:team] '[:find ?e :in $ ?team :where [?e :team ?team]]))

(defn- expected [rows]
  ;; Replay assignments into an ordinary map. Every team keeps its headcount,
  ;; so checking counts alone would miss a stale subscription.
  (let [by-id (into {} (map (juxt :db/id :team)) rows)]
    (mapv (fn [team] (set (for [[id t] by-id :when (= t team)] [id]))) teams)))

(def before (expected people))
(def after (expected (concat people moves)))

(defn- sample [index? n]
  ;; A fresh snapshot and frame prevent subscribers or cached work carrying over.
  (let [db (d/db-with (d/empty-db {:team {:type :string :index? index?}}) people)
        frame (rf/make-frame {:initial-events [[::start db]]})
        opts {:frame frame}
        queries (mapv #(vector ::people %) (subvec teams 0 n))
        event [::move moves]]
    (try
      (let [t0 (js/performance.now)
            subs (mapv #(rf/subscribe % opts) queries)]
        (try
          (let [initial (mapv deref subs)
                t1 (js/performance.now)
                _ (rf/dispatch-sync event opts)
                updated (mapv deref subs)
                t2 (js/performance.now)]
            (when-not (and (= (subvec before 0 n) initial)
                           (= (subvec after 0 n) updated))
              (throw (ex-info "Wrong team membership" {:indexed index? :subscriptions n})))
            [(- t1 t0) (- t2 t1)])
          (finally (doseq [sub subs] (rf/unsubscribe sub)))))
      (finally (rf/destroy-frame! frame)))))

(defn- median [xs]
  (.toFixed (nth (sort xs) (quot (count xs) 2)) 4))

(defn main []
  (rf/init! (live/adapter plain/adapter))
  (let [cases [[false 1] [false 8] [true 1] [true 8]]
        round #(mapv (fn [[indexed? n]] (sample indexed? n)) cases)]
    (dotimes [_ 5] (round))
    (let [runs (vec (repeatedly 21 round))]
      (println "Node" (.-version js/process) "· 4096 people · 128 moves · 21 samples · medians")
      (println "Indexed | Subscriptions | Activate ms | Transfer and read ms")
      (println "---|---:|---:|---:")
      (doseq [[i [indexed? n]] (map-indexed vector cases)]
        (let [times (mapv #(nth % i) runs)]
          (println (str indexed? " | " n " | " (median (map first times))
                        " | " (median (map second times)))))))))
