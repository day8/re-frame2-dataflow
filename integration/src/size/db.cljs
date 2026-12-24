(ns size.db
  (:require [re-frame2.dataflow :as d]))

(def query
  '[:find ?e ?name
    :where [?e :dept :engineering]
           [?e :salary ?s]
           [(>= ?s 100000)]
           [?e :name ?name]])

(defn initial [rows]
  (d/db-with (d/empty-db {:name {:type :string}
                          :salary {:type :int}
                          :dept {:type :keyword}})
             rows))

(defn change-pay [team id salary]
  (d/db-with team [{:db/id id :salary salary}]))
