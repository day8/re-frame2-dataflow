(ns playground.columns
  "A live inspection of the same six people as the salary demonstration."
  (:require [clojure.string :as str]
            [re-frame2.dataflow :as d]))

(def offices ["Sydney" "Sydney" "Perth" "Singapore" "Sydney" "Perth"])
(def by-office '[:find ?city (count ?e) :where [?e :office ?city]])

(def searches
  {:office '[:find ?e :in $ ?prefix :where [?e :office ?s] [(starts-with? ?s ?prefix)]]
   :name '[:find ?e :in $ ?prefix :where [?e :name ?s] [(starts-with? ?s ?prefix)]]})

(defn- el [id] (.getElementById js/document id))
(defn- text! [id value] (set! (.-textContent (el id)) (str value)))
(defn- on! [id f] (set! (.-onclick (el id)) (fn [_] (f))))
(defn- select! [attr]
  (let [names? (= attr :name)]
    (.setAttribute (el "names-tab") "aria-pressed" (str names?))
    (.setAttribute (el "offices-tab") "aria-pressed" (str (not names?)))
    (set! (.-value (el "starts")) (if names? "B" "S"))))

(defn reset-search! [] (select! :office))

(defn- card! [parent class-name match? title subtitle]
  (let [card (.createElement js/document "div")
        label (.createElement js/document "strong")
        detail (.createElement js/document "span")]
    (set! (.-className card) (str class-name (when match? " matched")))
    (set! (.-textContent label) title)
    (set! (.-textContent detail) subtitle)
    (.append card label detail)
    (.appendChild parent card)))

(defn render! [db current]
  (let [names? (= "true" (.getAttribute (el "names-tab") "aria-pressed"))
        attr (if names? :name :office)
        term (.-value (el "starts"))
        {:keys [entities strings codes]} (d/string-block db attr 101)
        matches (d/q (searches attr) db term)
        totals (into {} (d/view db :office-counts))
        bob (:office (d/pull db [:office] 102))
        labels (el "spellings")
        rows (el "column-rows")]
    (text! "column-version" (str "DB " current))
    (text! "layout" (if codes "Dictionary" "Direct strings"))
    (text! "column-title" (if codes "Three cities, six people." "Six names, six people."))
    (text! "column-hint" (if codes
                           "Try S, then Sy. Clear the prefix to see everyone. Search is case-sensitive."
                           "Try B, then M. Each person has a different name. Search is case-sensitive."))
    (text! "lookup-title" (if codes "1 · Test each office once" "1 · Test each name once"))
    (text! "row-title" (if codes "2 · Follow the matching codes" "2 · Use matching positions"))
    (.replaceChildren labels)
    (.replaceChildren rows)
    (doseq [[i s] (map-indexed vector strings)]
      (let [n (get totals s)]
        (card! labels "spelling" (str/starts-with? s term) s
               (if codes (str "Code " i " · " n (if (= n 1) " person" " people"))
                   (str "Position " i)))))
    (doseq [[i e] (map-indexed vector entities)]
      (card! rows "cell" (contains? matches [e]) (str e " · " (:name (d/pull db [:name] e)))
             (if codes (str "Code " (codes i)) (str "Position " i))))
    (text! "column-result" (str (count matches) (if (= 1 (count matches)) " match" " matches")
                                " among " (count entities) " people"))
    (text! "column-detail"
           (if codes
             "The view counts people by city. Each person has a one-byte office code. If no city matches, the scan can skip all six codes."
             "Each name occurs once. Consecutive IDs come from position, so the six names need no typed ID or code array. The strings still use memory."))
    (text! "column-size" (str (:bytes (d/table-info db attr)) " typed bytes · "
                              (count strings) " string slots"))
    (text! "relocate" (if (= bob "Sydney") "Move Bob to Perth" "Move Bob to Sydney"))
    (text! "column-query" (pr-str (searches attr)))
    (set! (.-hidden (el "office-actions")) names?)))

(defn init! [redraw! move! undo!]
  (reset-search!)
  (on! "offices-tab" #(do (select! :office) (redraw!)))
  (on! "names-tab" #(do (select! :name) (redraw!)))
  (on! "relocate" move!)
  (on! "column-undo" undo!)
  (set! (.-oninput (el "starts")) (fn [_] (redraw!))))
