(ns size.app
  "The same frame, input events, subscription and DOM for every size build."
  (:require [clojure.string :as str]
            [re-frame.core :as rf]))

(defn- el [id] (.getElementById js/document id))

(defn start! [adapter initial change-pay members]
  (rf/init! adapter)
  (rf/reg-event ::start
    (fn [{:keys [db]} [_ rows]]
      {:db (assoc db :team (initial rows))}))
  (rf/reg-event ::pay
    (fn [{:keys [db]} [_ id salary]]
      {:db (update db :team change-pay id salary)}))
  (rf/reg-sub ::members members)
  (let [rows [{:db/id 101 :name (.-value (el "name")) :salary 99000 :dept :engineering}
              {:db/id 102 :name "Eli" :salary 120000 :dept :engineering}
              {:db/id 103 :name "Sam" :salary 150000 :dept :sales}]
        frame (rf/make-frame {:initial-events [[::start rows]]})
        opts {:frame frame}
        result (rf/subscribe [::members] opts)
        render! #(set! (.-textContent (el "result"))
                       (str/join "," (map second (sort-by first @result))))]
    (set! (.-onclick (el "apply"))
          (fn [_]
            (rf/dispatch-sync [::pay 101 (.-valueAsNumber (el "salary"))] opts)
            (render!)))
    (.addEventListener js/window "pagehide"
                       (fn [_]
                         (rf/unsubscribe result)
                         (rf/destroy-frame! frame)))
    (render!)))
