(ns playground.lesson
  "Interactive examples for the EAV lesson. The article supplies the starting queries."
  (:require [cljs.tools.reader.edn :as edn]
            [cljs.tools.reader.reader-types :as readers]
            [clojure.string :as str]
            [re-frame2.dataflow :as d]
            [re-frame2.dataflow.query :as query]))

(def employees
  [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
   {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
   {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])

(def db
  (d/db-with (d/empty-db {:name    {:type :string}
                          :dept    {:type :keyword}
                          :salary  {:type :int}
                          :skill   {:type :keyword :many? true}
                          :manager {:type :ref}})
             employees))

(def skills
  (d/db-with db [[:db/add 101 :skill :sql]
                 [:db/add 102 :skill :sql]
                 [:db/add 102 :skill :python]]))

(def directory (d/db-with skills [[:db/add 102 :manager 101]
                                  [:db/add 103 :manager 102]]))

(defn- element [tag & children]
  (let [el (.createElement js/document tag)]
    (doseq [child children] (.append el child))
    el))

(defn- button [label click]
  (let [b (element "button" label)]
    (set! (.-type b) "button")
    (.addEventListener b "click" click)
    b))

(defn- staff! [grid]
  (let [fact (element "div")
        table (.querySelector grid "table")
        selected (atom nil)
        select! (fn [b employee attr]
                  (when-let [previous @selected]
                    (.setAttribute previous "aria-pressed" "false"))
                  (reset! selected b)
                  (.setAttribute b "aria-pressed" "true")
                  (.replaceChildren fact)
                  (doseq [[label part] [["Entity" (:db/id employee)]
                                        ["Attribute" attr]
                                        ["Value" (attr employee)]]]
                    (.append fact (element "div" (element "span" label)
                                           (element "code" (pr-str part))))))]
    (set! (.-className fact) "df-fact")
    (.setAttribute fact "role" "status")
    (.append grid fact)
    (doseq [[i person] (map-indexed vector employees)
            [j attr] (map-indexed vector [:name :dept :salary])]
      (let [cell (aget (.-cells (aget (.-rows table) (inc i))) (inc j))
            value (.-textContent cell)
            field (.-textContent (aget (.-cells (aget (.-rows table) 0)) (inc j)))
            b (button value #(select! (.-currentTarget %) person attr))]
        (.setAttribute b "aria-label" (str field " for employee " (:db/id person) ", " value))
        (.setAttribute b "aria-pressed" "false")
        (.replaceChildren cell b)
        (when (and (= 102 (:db/id person)) (= attr :salary))
          (select! b person attr))))))

(defn- clauses [q]
  (vec (rest (drop-while #(not= :where %) q))))

(defn- read-query [text]
  (let [input (readers/string-push-back-reader text)
        q (edn/read {:eof nil} input)]
    (when-not (and (vector? q) (= ::end (edn/read {:eof ::end} input)))
      (throw (js/Error. "Enter one query vector, for example [:find ?n :where [102 :name ?n]].")))
    ;; Even if none of the patterns share a variable, limit the Cartesian product.
    (when (> (count (clauses q)) 6)
      (throw (js/Error. "Use at most six clauses after :where in this example.")))
    q))

(defn- binding-table [vars rows]
  (let [table (element "table")
        header (element "tr")
        body (element "tbody")]
    (doseq [v vars] (.append header (element "th" (str v))))
    (doseq [row (take 8 (sort-by pr-str rows))]
      (let [tr (element "tr")]
        (doseq [v row] (.append tr (element "td" (pr-str v))))
        (.append body tr)))
    (.append table (element "thead" header) body)
    (element "div" table)))

;; Show the meaning of each prefix by asking d/q for all its variables.
;; These are logical matches, independent of how the engine executes the query.
(defn- matches! [panel database clauses]
  (let [steps (element "ol")]
    (doseq [end (range 1 (inc (count clauses)))]
      (let [prefix (subvec clauses 0 end)
            vars (distinct (filter query/variable? (mapcat identity prefix)))
            rows (d/q (into (into [:find] vars) (cons :where prefix)) database)
            item (element "li" (element "code" (pr-str (peek prefix))))]
        (if (seq rows)
          (.append item (binding-table vars rows))
          (.append item (element "small" "No matches")))
        (when (> (count rows) 8)
          (.append item (element "small" (str "Showing 8 of " (count rows) " rows."))))
        (.append steps item)))
    (.replaceChildren panel steps)))

(defn- explain-error [error]
  (let [msg (ex-message error)]
    (cond
      (= msg "Expected [entity known-attribute value]")
      (str "Check " (pr-str (:form (ex-data error))) ". Use [ID :attribute value] and a field from the example.")

      (= msg "Invalid :find term or unbound variable")
      "Check the spelling of each variable in :find. It must get a value in :where."

      (= msg "Expected a binary predicate or an arithmetic expression with a fresh output")
      "Check the comparison, for example [(>= ?pay 100000)]. Bind ?pay in a pattern before testing it."

      (str/includes? (or msg "") "EOF")
      "The query ends too soon. Check the closing brackets of each pattern and of the whole query."

      :else (or msg "Check the brackets and variable names."))))

(defn- manager-feedback [rows]
  (cond
    (= rows #{["Bob" "Maya"] ["Nora" "Bob"]})
    "Both pairs match. Bob is an employee in one row and a manager in the other."

    (= rows #{["Bob" "Bob"] ["Nora" "Nora"]})
    "Each employee is paired with their own name. Which ID should the last name pattern use?"

    (= rows #{["Maya" "Bob"] ["Bob" "Nora"]})
    "The pairs are right. Swap the two names in :find to put the employee first."

    :else ""))

(defn- lab! [lab]
  (let [attr #(.getAttribute lab (str "data-" %))
        original (str/trim (.-textContent (.querySelector lab "pre code")))
        database (case (attr "extra") "skills" skills "managers" directory db)
        editor (element "textarea")
        title (element "label" (attr "label"))
        counts (element "strong")
        result (element "samp")
        hint (element "span")
        answer (element "div" counts result hint)
        panel (element "div")
        matches (element "details" (element "summary" "See the matches") panel)
        render (fn []
                 (set! (.-textContent hint) "")
                 (.replaceChildren panel)
                 (set! (.-hidden matches) true)
                 (try
                   (let [q (read-query (.-value editor))
                         rows (d/q q database)
                         patterns (clauses q)]
                     (.removeAttribute editor "aria-invalid")
                     (set! (.-textContent counts) (case (count rows)
                                                   0 "No matches" 1 "1 row" (str (count rows) " rows")))
                     (set! (.-textContent result) (if (> (count rows) 12)
                                                   (str "Showing 12 rows — " (pr-str (vec (take 12 rows))))
                                                   (pr-str rows)))
                     (when (= "managers" (.-id lab))
                       (set! (.-textContent hint) (manager-feedback rows)))
                     (when (and (every? vector? patterns)
                                (some query/variable? (first patterns)))
                       (set! (.-hidden matches) false)
                       (when (.-open matches) (matches! panel database patterns))))
                   (catch :default error
                     (.setAttribute editor "aria-invalid" "true")
                     (set! (.-textContent counts) "Check the query")
                     (set! (.-textContent result) (explain-error error)))))
        fill! (fn [text] (set! (.-value editor) text) (render))
        buttons (element "div")
        bar (element "div" title buttons)]
    (set! (.-className bar) "df-query-bar")
    (set! (.-className answer) "df-answer")
    (.setAttribute answer "role" "status")
    (.setAttribute answer "aria-atomic" "true")
    (set! (.-id editor) (str (.-id lab) "-text"))
    (.setAttribute title "for" (.-id editor))
    (set! (.-rows editor) (count (str/split-lines original)))
    (set! (.-maxLength editor) 1024)
    (set! (.-spellcheck editor) false)
    (.setAttribute editor "autocorrect" "off")
    (.setAttribute editor "autocapitalize" "off")
    (.addEventListener editor "input" render)
    (.addEventListener matches "toggle" #(when (.-open matches) (render)))
    (when-let [label (attr "try")]
      (.append buttons (button label #(fill! (str/replace-first original (attr "from") (attr "to"))))))
    (.append buttons (button "Reset" #(fill! original)))
    (fill! original)
    (.replaceChildren lab bar editor answer matches)))

(defn init []
  (staff! (.getElementById js/document "staff"))
  (doseq [lab (array-seq (.querySelectorAll js/document ".df-lab"))]
    (lab! lab)))
