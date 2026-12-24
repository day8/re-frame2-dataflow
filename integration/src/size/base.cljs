(ns size.base
  (:require [re-frame.substrate.plain-atom :as plain]
            [size.app :as app]))

(defn init []
  (app/start!
   plain/adapter
   (fn [rows] (into {} (map (juxt :db/id identity) rows)))
   (fn [team id salary] (assoc-in team [id :salary] salary))
   (fn [{:keys [team]} _]
     (set (for [[id {:keys [name dept salary]}] team
                :when (and (= dept :engineering) (>= salary 100000))]
            [id name])))))
