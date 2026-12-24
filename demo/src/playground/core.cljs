(ns playground.core
  (:require [clojure.string :as str]
            [playground.columns :as columns]
            [re-frame2.dataflow :as d]))

(def query
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(def employees
  [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
   {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
   {:db/id 103 :name "Nora" :dept :sales       :salary 105000}
   {:db/id 104 :name "Eli"  :dept :engineering :salary 85000}
   {:db/id 105 :name "Zoe"  :dept :engineering :salary 115000}
   {:db/id 106 :name "Owen" :dept :sales       :salary 90000}])

(defn initial-state []
  (let [db (-> (d/empty-db {:name {:type :string}
                            :office {:type :string}
                            :dept {:type :keyword}
                            :salary {:type :int}})
               (d/db-with (mapv #(assoc %1 :office %2) employees columns/offices))
               (d/materialise :office-counts columns/by-office)
               (d/materialise :seniors query))]
    {:versions [{:db db :label "Starting point" :person 102}]
     :current 0 :selected 102}))

(defonce state (atom nil))

(defn current-db [{:keys [versions current]}]
  (:db (versions current)))

(defn edit [{:keys [versions current selected] :as s} patch label]
  (let [old (current-db s)
        {:keys [db-after changes view-changes work]}
        (d/with old [(assoc patch :db/id selected)])
        node {:db db-after :changes changes :delta (:seniors view-changes)
              :counts (get-in work [:seniors :stage-deltas])
              :person selected :label label :parent current}]
    (assoc s :current (count versions) :versions (conj versions node))))

(defn visit [s n]
  (assoc s :current n :selected (:person (get (:versions s) n))))

(defn el [id] (.getElementById js/document id))
(defn text! [id x] (set! (.-textContent (el id)) (str x)))
(defn click! [id f] (set! (.-onclick (el id)) (fn [_] (f))))
(defn cash [n] (str "$" (.toLocaleString n "en-US")))
(defn team [dept] (str/capitalize (name dept)))
(defn person [db id] (d/pull db '[*] id))

;; Markup interpolates only local fixture data and values from the fixed edits below.
(defn markup! [id html] (set! (.-innerHTML (el id)) html))

(defn highlight! [selected]
  (doseq [{id :db/id} employees]
    (let [active? (= id selected)]
      (.setAttribute (el (str "person-" id)) "aria-pressed" (str active?))
      (.toggle (.-classList (el (str "row-" id))) "selected" active?))))

(defn render-people! [db selected]
  (doseq [{id :db/id} employees]
    (let [{:keys [dept salary]} (person db id)]
      (text! (str "dept-" id) (team dept))
      (text! (str "pay-" id) (cash salary))))
  (highlight! selected)
  (let [{:keys [name dept salary]} (person db selected)]
    (text! "selected-name" name)
    (set! (.-disabled (el "lower")) (< salary 10000))
    (set! (.-disabled (el "raise")) (> salary (- 2147483647 10000)))
    (text! "transfer" (if (= dept :sales) "To Engineering" "To Sales"))))

(defn signed-row [attr [[id v] w]]
  (str "<div class='difference " (if (pos? w) "add" "remove") "'>"
       "<b>" (if (pos? w) "+1" "−1") "</b>"
       "<span>[" id " " (if (= attr :salary) (cash v) (pr-str v)) "]</span></div>"))

(defn- explanation [{:keys [db person changes delta]}]
  (let [{:keys [name dept salary]} (d/pull db [:name :dept :salary] person)]
    (cond
      (:office changes)
      "The city totals changed. The senior engineers query skipped this edit because it never reads office."

      (seq delta)
      (if (pos? (get delta [person name] 0))
        (str name " now meets both conditions. The name lookup adds one result.")
        (str name " no longer meets both conditions. One result leaves the view."))

      (:dept changes)
      (str name " earns less than $100,000 in either team. The threshold blocks the change.")

      (= :sales dept)
      (str name " works in Sales. Neither salary change joins with an Engineering ID.")

      ;; This edit changed one engineer's salary without changing membership.
      ;; The two zero-output cases have identical counts, but different causes.
      (< salary 100000)
      "Neither salary passes. The threshold rejects both changes before the name lookup."

      :else
      (str "Both salaries pass. After dropping the amount, −1 and +1 for ID "
           person " cancel before the name lookup."))))

(defn render-edit! [{:keys [parent changes delta counts] :as node} current]
  (let [why (explanation node)]
    (markup! "trace"
             (str "<b>DB " parent " → " current "</b>"
                  (when counts
                    (str " · Changes leaving each clause<div id='counts'>"
                         (apply str (map (fn [label n]
                                           (str "<span class='" (when (pos? n) "hit")
                                                "'><strong>" n "</strong>" label "</span>"))
                                         ["Team" "Salary" "Threshold" "Name"] counts))
                         "</div><p>Each number counts distinct changes after cancellation.</p>"))
                  "<p id='trace-why'></p>"))
    (text! "trace-why" why)
    (text! "why" why))
  (text! "transition" (str "DB " parent " → " current))
  (text! "changes-caption" "−1 removes a fact. +1 adds one.")
  (markup! "change-set"
           (str (apply str
                       (for [[attr diffs] changes]
                         (str "<p class='tag'>" attr "</p>"
                              (apply str (map (partial signed-row attr) (sort-by val diffs))))))
                "<div class='arrow' aria-hidden='true'>↓</div><p class='tag'>:seniors</p>"
                (if (seq delta)
                  (apply str (map (partial signed-row :seniors) (sort-by val delta)))
                  "<div class='difference zero'><b>0</b>No rows changed</div>"))))

(defn condition-row [label pass?]
  (str "<div class='condition'><span>" label "</span><b class='"
       (if pass? "yes'>Yes" "no'>No") "</b></div>"))

(defn render-start! [db selected]
  (text! "trace" "Make an edit, then reopen this panel to see which clauses passed changes along.")
  (let [{:keys [name dept salary]} (person db selected)]
    (text! "transition" "DB 0")
    (text! "changes-caption" "No edits yet. Here’s the starting point.")
    (markup! "change-set"
             (str "<p class='tag'>" name " · ID " selected "</p>"
                  (condition-row "In Engineering?" (= dept :engineering))
                  (condition-row "Paid $100,000 or more?" (>= salary 100000))
                  "<div class='arrow' aria-hidden='true'>↓</div><p class='tag'>:seniors</p>"
                  "<p class='status'>"
                  (if (contains? (d/view db :seniors) [selected name])
                    "Included in the view" "Outside the view") "</p>"))
    (text! "why" "Edit a salary or change teams to see the exact facts added and removed.")))

(defn render-view! [{:keys [versions current]}]
  (let [{:keys [db parent delta]} (versions current)
        rows (d/view db :seniors)
        shared? (and parent (identical? rows (d/view (:db (versions parent)) :seniors)))]
    (text! "view-count" (count rows))
    (markup! "members"
             (if (seq rows)
               (apply str
                      (for [[id name :as row] (sort-by first rows)]
                        (str "<li><span class='mono'>" id "</span><b>" name "</b>"
                             (when (pos? (get delta row 0)) "<small>Added</small>") "</li>")))
               "<li>No qualifying engineers</li>"))
    (text! "identity" (cond (nil? parent) "Initial result"
                            shared? "Same result object"
                            :else "New result object"))
    (text! "identity-caption"
           (if parent
             (str "(identical? view-" parent " view-" current ") → " (boolean shared?))
             "After an edit, we check whether the view reused the previous result."))))

;; Place the first child beside its parent. Each additional branch gets a new lane.
(defn layout [versions]
  (let [children (reduce-kv (fn [acc i {:keys [parent]}]
                              (update acc parent (fnil conj []) i)) {} versions)]
    (loop [stack [[0 0 false]] lane 0 positions {}]
      (if-let [[i depth branch?] (peek stack)]
        (let [lane (if branch? (inc lane) lane)
              nexts (map-indexed (fn [k child] [child (inc depth) (pos? k)]) (children i))]
          (recur (into (pop stack) (reverse nexts)) lane
                 (assoc positions i [(* depth 184) (* lane 76)])))
        positions))))

(defn link [[x y] [nx ny]]
  (let [start (+ x 144) mid (+ start 20) from (+ y 29) to (+ ny 29)]
    (str "<path d='M" start " " from " H" mid " V" to " H" nx "'/>")))

(declare show!)

(defn render-history! [{:keys [versions current] :as s}]
  (let [positions (layout versions)
        timeline (el "versions")
        w (+ 144 (reduce max 0 (map first (vals positions))))
        h (+ 58 (reduce max 0 (map second (vals positions))))
        focused (.-id (.-activeElement js/document))]
    (set! (.-disabled (el "undo")) (zero? current))
    (set! (.. timeline -style -width) (str w "px"))
    (set! (.. timeline -style -height) (str h "px"))
    (markup! "versions"
             (str "<svg aria-hidden='true' width='" w "' height='" h "'>"
                  (apply str (for [[i {:keys [parent]}] (map-indexed vector versions) :when parent]
                               (link (positions parent) (positions i))))
                  "</svg>"
                  (apply str
                         (for [[i {:keys [label parent]}] (map-indexed vector versions)
                               :let [[x y] (positions i)]]
                           (str "<button id='version-" i "' style='left:" x "px;top:" y
                                "px' aria-pressed='" (= i current) "'>"
                                "<strong>DB " i "</strong><span>" label "</span>"
                                (when parent (str "<span class='sr'> from DB " parent "</span>"))
                                "</button>")))))
    (doseq [n (range (count versions))]
      (click! (str "version-" n) #(show! (visit s n))))
    (let [target (el (str "version-" current))
          scroller (el "timeline")]
      (when (str/starts-with? focused "version-")
        (.focus target #js {:preventScroll true}))
      ;; Keep the active node visible without moving the whole page on mobile.
      (set! (.-scrollLeft scroller) (- (.-offsetLeft target) (/ (- (.-clientWidth scroller) 144) 2)))
      (set! (.-scrollTop scroller) (- (.-offsetTop target) (/ (- (.-clientHeight scroller) 58) 2))))))

(defn show! [{:keys [current selected versions] :as s}]
  (let [db (current-db s)
        previous @state]
    (reset! state s)
    (text! "current" (str "DB " current))
    (render-people! db selected)
    (when (zero? current) (render-start! db selected))
    (when-not (identical? db (some-> previous current-db))
      (when (pos? current) (render-edit! (versions current) current))
      (render-view! s)
      (render-history! s)
      (columns/render! db current)
      (set! (.-disabled (el "column-undo")) (zero? current))
      (text! "verified" "Compare this view with a fresh query on the selected database."))
    (text! "announce" (str "DB " current ". Editing " (:name (person db selected)) ". "
                           (.-textContent (el "why")) " "
                           (count (d/view db :seniors)) " people in view."))))

(defn transact! [action]
  (let [{:keys [selected] :as s} @state
        {:keys [name dept salary]} (person (current-db s) selected)
        to (if (= :sales dept) :engineering :sales)
        [patch label] (case action
                        :raise [{:salary (+ salary 10000)} "+$10k"]
                        :lower [{:salary (- salary 10000)} "−$10k"]
                        :transfer [{:dept to} (str "→ " (team to))])]
    (show! (edit s patch (str name " " label)))))

(defn verify! []
  (let [db (current-db @state)
        ok? (= (d/view db :seniors) (d/q query db))]
    (text! "verified"
           (str "DB " (:current @state) (if ok? " · Fresh query matches the view."
                                            " · Mismatch between the fresh query and the view.")))))

(defn undo! []
  (let [{:keys [versions current] :as s} @state]
    (when-let [parent (:parent (versions current))]
      (show! (visit s parent)))))

(defn move-bob! []
  (let [s (assoc @state :selected 102)
        to (if (= "Sydney" (:office (person (current-db s) 102))) "Perth" "Sydney")]
    (show! (edit s {:office to} (str "Bob → " to)))))

(defn ^:export init []
  (markup! "employees"
           (apply str (for [{id :db/id :keys [name]} employees]
                        (str "<tr id='row-" id "'><th scope='row'><button id='person-" id "'>"
                             name "</button></th><td id='dept-" id "'></td>"
                             "<td id='pay-" id "'></td></tr>"))))
  (doseq [{id :db/id} employees]
    (click! (str "person-" id) #(show! (assoc @state :selected id))))
  (doseq [action [:raise :lower :transfer]]
    (click! (name action) #(transact! action)))
  (columns/init! #(columns/render! (current-db @state) (:current @state)) move-bob! undo!)
  (click! "reset" #(do (columns/reset-search!) (show! (initial-state))))
  (click! "undo" undo!)
  (click! "verify" verify!)
  (text! "datalog" (str "[:find ?e ?name\n :where\n "
                        (str/join "\n " (map pr-str (drop 4 query))) "]"))
  (click! "query-open" #(.showModal (el "query")))
  (set! (.-hidden (el "playground")) false)
  (show! (initial-state))
  (set! (.-hidden (el "loading")) true))
