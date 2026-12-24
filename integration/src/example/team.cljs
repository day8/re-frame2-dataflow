(ns example.team
  "These registrations work with a UI adapter or the headless smoke test."
  (:require [re-frame.core :as rf]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.live :as live]))

(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(defn initial-snapshot []
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :salary 99000 :dept :engineering}
                  {:db/id 102 :name "Eli" :salary 120000 :dept :engineering}])))

;; Keep the live snapshot and the undo slot together behind one classified path.
(rf/reg-classification ::snapshots {:sensitive [[::team]]})

(rf/reg-event ::start
  (fn [{:keys [db]} _]
    {:db (assoc (dissoc db ::error) ::team {:current (initial-snapshot)})}))

(defn- apply-pay [db edits]
  (let [current (get-in db [::team :current])
        tx (mapv (fn [[id salary]] {:db/id id :salary salary}) edits)
        updated (d/db-with current tx)]
    (if (identical? updated current)
      db
      (assoc db ::team {:current updated :previous current}))))

(rf/reg-event ::pay
  {:sensitive [[:edits]]}
  (fn [{:keys [db]} [_ {:keys [edits]}]]
    (try
      {:db (apply-pay (dissoc db ::error) edits)}
      (catch :default cause
        ;; A rejected salary leaves both the active database and undo slot intact.
        (if (= :salary (:attribute (ex-data cause)))
          {:db (assoc db ::error :invalid-salary)}
          (throw cause))))))

(rf/reg-event ::undo
  (fn [{:keys [db]} _]
    (let [db (dissoc db ::error)]
      {:db (if-let [previous (get-in db [::team :previous])]
             (assoc db ::team {:current previous})
             db)})))

(rf/reg-sub ::members
  {:sensitive [[]]}
  (live/query [::team :current] seniors))

(rf/reg-sub ::earners
  {:sensitive [[]]}
  (live/query [::team :current]
              '[:find ?e :in $ ?minimum
                :where [?e :salary ?pay] [(>= ?pay ?minimum)]]))

(rf/reg-sub ::headcount
  {:inputs [[::members]]}
  (fn [[members] _] (count members)))
