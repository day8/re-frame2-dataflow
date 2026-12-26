# EAV and Datalog

Imagine a staff directory. You want the names of all engineers earning
at least $100,000. You can read three rows by eye. How do you express the
same question as a query?

## EAV

Start with a familiar table, one row per employee. Follow Bob's salary
in green. The **row ID** tells us who (`102`), the **column heading**
tells us what (`:salary`), and the **cell** tells us how much (`95000`).
Together they make one entity–attribute–value fact, `[102 :salary 95000]`.

![Three employee rows become nine EAV facts. Bob's row becomes three facts with ID 102, one each for his name, department and salary.](row-to-eav.svg)

Each ID appears three times, once per attribute. Three employees
give us nine facts.
Try reading Nora's department the same way. You should get `[103 :dept :sales]`.

EAV stands for **entity, attribute, value**. A fact answers one question
about one entity. An employee can have a salary and no known manager,
or belong to several teams. Each fact you know gets its own triple.

## From a fact to a question

Take Bob's salary and replace the part you want to find with a variable.
A variable starts with `?`. Here's how to read three Datalog patterns.

| Pattern | Question | Answer |
| --- | --- | --- |
| `[102 :salary ?pay]` | What does Bob earn? | `95000` |
| `[?e :salary 95000]` | Who earns $95,000? | `102` |
| `[?e :salary ?pay]` | Who earns what? | One ID and amount for each employee |

**Datalog** lets you combine these patterns. The `:where` part describes
what must match. The `:find` part lists the values you want back.

```edn
[:find ?e
 :where [?e :dept :engineering]]
```

Maya and Bob are engineers, so the matching IDs are `101` and `102`.
Which of them earns enough to appear in our directory?

## Link facts by repeating a variable

```clojure
(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])
```

Read the four lines under `:where` in order.

1. Find the IDs of engineers. Maya and Bob qualify.
2. Find the salary for **that same employee**. Reusing `?e` connects two
   facts about the same person. This is a **join**.
3. Keep salaries of at least $100,000. Maya earns $120,000. Bob earns $95,000.
4. Look up the remaining employee's name.

Nora earns $105,000. Why didn't she appear? Her department is Sales. A
salary by itself is only half the rule.

## Run it in ClojureScript

In a [fresh REPL](start.md#start-a-clojurescript-repl), evaluate the
`def seniors` block above, then the following block. The quote before
the query vector keeps the comparison as data for Dataflow to evaluate.

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(d/q '[:find ?pay :where [102 :salary ?pay]] db) ;; => #{[95000]}
(d/q '[:find ?e :where [?e :salary 95000]] db) ;; => #{[102]}
(d/q '[:find ?e :where [?e :dept :engineering]] db) ;; => #{[101] [102]}
(d/q seniors db) ;; => #{[101 "Maya"]}
```

The result is a set of rows. The last query returns an ID and a name
because its `:find` line requests `?e` and `?name`.

**Try an edit.** Give Bob a $10,000 raise. Predict the answer on each
snapshot before you run these lines.

```clojure
(def raised (d/db-with db [{:db/id 102 :salary 105000}]))
(d/q seniors raised) ;; => #{[101 "Maya"] [102 "Bob"]}
(d/q seniors db)     ;; => #{[101 "Maya"]}
```

The first database still holds the original facts. You can keep it for
undo. The new database includes the raise.

**Where next?** [Keep the answer up to date](views.md) to see how the
same query can follow edits. If you're curious about the implementation,
[look inside an EV table](tour.md) to see how Dataflow stores the facts.
