# EA and pulls

A Datalog query finds the IDs of employees in Engineering. Now you want
to open Bob's profile. His facts live in separate [EV tables](tour.md).
Given just his ID, how do you know which tables to read?

## What the directory knows

Dataflow keeps an **entity directory**. Each entity ID (E) points to the
set of attributes (A) present on that entity. That's the **EA** in the
title. For Bob, the entry is `102 → #{:name :dept :salary}`.

The directory contains no name, department or salary *values*. A **pull**
uses the directory to find the keys and reads the values from the EV
tables. It assembles a ClojureScript map for the caller.

![Bob's ID 102 leads to a set of three attribute names. The name, department and salary tables each supply a value for his profile.](entity-pull.svg)

A wildcard pull, `(d/pull db '[*] 102)`, visits those three tables.
Even if the database has hundreds of other attributes, the pull can skip
them. For a name tag, `(d/pull db [:name] 102)` checks that Bob has a
name and reads just that value.

## Find people, then pull their profiles

Try the two operations separately in a [fresh REPL](start.md#start-a-clojurescript-repl).
In this example Nora's salary hasn't been recorded.

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales}])))

(def engineers (d/q '[:find ?e :where [?e :dept :engineering]] db))
engineers ;; => #{[101] [102]}
```

The query knows which attribute it needs. It can go straight to
`:dept`, using the column or its [reverse index](indexes.md). It never
has to ask which attributes each person has.

Now pull one complete profile, then just the names of the engineers.
The query returns a set, so we sort the IDs to choose a display order.

```clojure
(d/pull db '[*] 102) ;; => {:db/id 102 :name "Bob" :dept :engineering :salary 95000}
(d/pull-many db [:name] (sort (map first engineers)))
;; => [{:db/id 101 :name "Maya"} {:db/id 102 :name "Bob"}]

(d/pull db [:name :salary] 103) ;; => {:db/id 103 :name "Nora"}
(d/pull db '[*] 999)           ;; => nil
```

A missing field is omitted. A missing entity returns `nil`. For a long
scrolling list, you can [pull just the visible page](values.md#pull-a-page-of-results).

## Does Datalog use EA?

`d/q` doesn't look up individual EA entries. It can use a related
summary for some counts. Entities with the same attributes share one
**field set**, and Dataflow keeps a count for each set.

| Field set | Employees | Count |
| --- | --- | ---: |
| `#{:name :dept :salary}` | Maya and Bob | 2 |
| `#{:name :dept}` | Nora | 1 |

How many people have both a department and a salary? The wildcard
`_` means we only care that a value exists.

```clojure
(def complete '[:find (count ?e)
                :where [?e :dept _] [?e :salary _]])
(d/q complete db) ;; => #{[2]}
```

Only the first field set contains both attributes. Its count gives the
answer without inspecting individual directory entries or reading any
salaries. Asking who earns **at least $100,000** would require values.
The field sets alone can't tell us that.

[See how the directory stores shared sets](storage.md#how-the-directory-stores-fields)
or [look up employees by value](indexes.md).
