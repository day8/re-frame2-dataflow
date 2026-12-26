# EA and pulls

A Datalog query gives you two employee IDs. You click one to open
Bob's profile. Given only his ID, how does Dataflow know which
attribute tables to read?

A **pull** assembles a record for a known ID. You can call it directly
or use it after a query. If the query already returns everything the
screen needs, you're done.

## What the directory knows

Dataflow keeps an entity directory.
Each entity ID (E) points to the set of attributes (A) present on that
entity. That's the **EA** in the title. For Bob, the entry is `102 → #{:name :dept :salary}`.

The directory contains no name, department or salary *values*. A pull uses
these keys to read the values from the EV tables and assemble a
ClojureScript map.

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

The pattern `[?e :dept :engineering]` already names the attribute.
The query goes straight to the department column or its reverse index.
No pull takes place.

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

<details id="how-the-directory-stores-fields" markdown="1">
<summary>How the directory stores fields</summary>

Entities with the same attributes share one immutable set of field names.
Suppose five employees have a name and a team. Two also have a badge.

```text
Entity ID      1   2   3   4   5   6   …
Field-set code 1   1   2   1   2   0   …

0  absent
1  #{:name :team}          3 employees
2  #{:name :team :badge}   2 employees
```

The codes illustrate a slice of a packed page. Each page spans 512 IDs,
regardless of where the EV columns split into blocks. Code numbers are
local to a page. Up to 255 combinations fit in a byte per ID. A full page
with a single field set omits the codes altogether. More diverse pages
can hold direct references, and pages with fewer than 32 entities use
small maps. The example above on its own would fit in a small map.

The [initial loader](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs) uses pages for
a bulk `db-with` into an empty database when the input is a
sequence of additions and at least half the occupied
pages have 32 or more entries. Sparse loads and databases started with
individual transactions can keep the ordinary persistent map. Both forms
provide the same lookups. The [memory measurements](measurements.md#directory-and-columns)
include sparse data and retaining old versions.

The database counts the entities using each set. Some existence queries
can add those counts directly. A change of fields copies only affected
pages, grouping edits across base attributes. Losing the last member
of a field set drops it from that snapshot. Older snapshots keep their
original entries. Changing a value without changing the fields leaves
the directory alone.

</details>
