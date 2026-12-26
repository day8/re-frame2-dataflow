# EAV and Datalog

Already familiar with EAV and Datalog? [Skip to EV per A](tour.md)
to see how Dataflow stores the facts.

**Which engineers earn at least $100,000?** With three employees you can
answer by eye. Let's turn that question into a Datalog query, one step at
a time.

## EAV

Start with a staff directory, one row per employee. Follow Bob's salary
in green. Each cell gives us a fact made of three parts.

| Entity (E) | Attribute (A) | Value (V) |
| --- | --- | --- |
| Who is it about? | What do we know about them? | What's the answer? |
| `102` | `:salary` | `95000` |

![Three employee rows become nine EAV facts. Bob's row becomes three facts with ID 102, one each for his name, department and salary.](row-to-eav.svg)

Read `[102 :salary 95000]` as “employee 102 earns $95,000”.
The colon marks a **keyword**, a name like `:salary` or `:dept`.
The same entity ID ties Bob's name, department and salary together.

Our three employees give us nine facts. If we don't know someone's
salary, we can leave that fact out. If a person belongs to several
teams, we can record a separate fact for each team.

## From a fact to a question

Datalog lets us ask questions by matching patterns. Start with a fact
and replace the part you want to find with a **variable**. Its name
starts with `?`.

| Pattern | Question | Answer |
| --- | --- | --- |
| `[102 :salary ?pay]` | What does Bob earn? | `95000` |
| `[?e :salary 95000]` | Who earns $95,000? | `102` |
| `[?e :salary ?pay]` | Who earns what? | One ID and amount for each employee |

Let's find the engineers. Read **`:where`** first. It gives the pattern
to match. Then read **`:find`** to see which values to return.

```edn
[:find ?e
 :where [?e :dept :engineering]]
```

The answer is `#{[101] [102]}`. The `#{…}` means a set of distinct rows,
in no particular order. Each row has just one value because we asked
only for `?e`, the employee ID.

## Link facts by repeating a variable

How do we get the names of those engineers? Add a pattern for the name
and put `?name` in the result.

```edn
[:find ?e ?name
 :where
 [?e :dept :engineering]
 [?e :name ?name]]
```

This gives us `#{[101 "Maya"] [102 "Bob"]}`. Repeating `?e` means it
must have the **same value** in both patterns. For example, once
`?e` is `102`, the second pattern becomes `[102 :name ?name]`.
Only Bob's name matches. This is a **join**.

## Filter by salary

Add a third pattern to bind each engineer's salary to `?s`.
The expression `[(>= ?s 100000)]` is a **predicate**. It keeps a match
only when the comparison is true. We can test `?s` without
including it in `:find`.

<div id="live-query" markdown="1">

```edn
[:find ?e ?name
 :where
 [?e :dept :engineering]
 [?e :salary ?s]
 [(>= ?s 100000)]
 [?e :name ?name]]
```

</div>

<div id="query-controls" hidden>
  <div class="df-query-bar">
    <label for="query-text">Live Datalog query</label>
    <button type="button">Reset</button>
  </div>
  <textarea id="query-text" rows="6" maxlength="1024" spellcheck="false" autocorrect="off" autocapitalize="off" aria-describedby="query-help"></textarea>
  <div class="df-answer" role="status" aria-atomic="true"><strong>Result</strong><samp></samp></div>
  <small id="query-help">Edit to see the result change. The query runs in your browser on these three employees.</small>
</div>

<script defer src="assets/lesson.js"></script>

The original answer is `#{[101 "Maya"]}`. Bob earns $95,000.
Nora earns $105,000, but she works in Sales.

**Try it.** Predict each answer before you edit the query.

1. Lower `100000` to `90000`. Who joins Maya?
2. Add `?s` after `?name` on the `:find` line. Can you see why both qualify?
3. Change `:engineering` to `:sales`. Which ID, name and salary do you get?

## Run it in ClojureScript

In a [fresh REPL](start.md#start-a-clojurescript-repl), create the same
three employees. The quote before the query vector tells ClojureScript
to pass it to Dataflow as data.

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(d/q '[:find ?pay :where [102 :salary ?pay]] db) ;; => #{[95000]}
(d/q '[:find ?e :where [?e :salary 95000]] db) ;; => #{[102]}
(d/q '[:find ?e :where [?e :dept :engineering]] db) ;; => #{[101] [102]}
(d/q '[:find ?e ?name :where [?e :dept :engineering] [?e :name ?name]] db)
;; => #{[101 "Maya"] [102 "Bob"]}
(d/q seniors db) ;; => #{[101 "Maya"]}
```

Now keep the query fixed and give Bob a $10,000 raise.

```clojure
(def raised (d/db-with db [{:db/id 102 :salary 105000}]))
(d/q seniors raised) ;; => #{[101 "Maya"] [102 "Bob"]}
(d/q seniors db)     ;; => #{[101 "Maya"]}
```

The new snapshot includes the raise. You can still query the original
snapshot to see who qualified before the change.
