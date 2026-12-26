(ns playground.lesson
  "Progressive enhancement for the final query in the EAV lesson."
  (:require [cljs.tools.reader.edn :as edn]
            [cljs.tools.reader.reader-types :as readers]
            [clojure.string :as str]
            [re-frame2.dataflow :as d]))

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(defn- run [text]
  (let [input (readers/string-push-back-reader text)
        query (edn/read {:eof nil} input)]
    (when-not (and (vector? query)
                   (= ::end (edn/read {:eof ::end} input)))
      (throw (js/Error. "Enter one query vector beginning with [:find.")))
    ;; Limit the size of a Cartesian product even if every clause is independent.
    (when (> (count (rest (drop-while #(not= :where %) query))) 6)
      (throw (js/Error. "Use at most six clauses after :where in this example.")))
    (d/q query db)))

(defn- show! [editor label result]
  (try
    (let [rows (run (.-value editor))]
      (.removeAttribute editor "aria-invalid")
      (set! (.-textContent label) (if (seq rows) "Result" "No matches"))
      (set! (.-textContent result) (pr-str rows)))
    (catch :default error
      (.setAttribute editor "aria-invalid" "true")
      (set! (.-textContent label) "Check the query")
      (set! (.-textContent result) (ex-message error)))))

(defn init []
  (let [lesson (.getElementById js/document "live-query")
        original (str/trim (.-textContent (.querySelector lesson "pre code")))
        controls (.getElementById js/document "query-controls")
        editor (.querySelector controls "textarea")
        reset (.querySelector controls "button")
        render #(show! editor (.querySelector controls "strong") (.querySelector controls "samp"))]
    (set! (.-value editor) original)
    (render)
    (.addEventListener editor "input" render)
    (.addEventListener reset "click"
                       (fn []
                         (set! (.-value editor) original)
                         (render)
                         (.focus editor)))
    (.replaceChildren lesson controls)
    (set! (.-hidden controls) false)))
