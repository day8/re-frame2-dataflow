(ns size.query
  (:require [re-frame.substrate.plain-atom :as plain]
            [re-frame2.dataflow :as d]
            [size.app :as app]
            [size.db :as db]))

(defn init []
  (app/start! plain/adapter db/initial db/change-pay
              (fn [{:keys [team]} _] (d/q db/query team))))
