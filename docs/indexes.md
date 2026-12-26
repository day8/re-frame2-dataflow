# Reverse indexes

The department table can tell us where Bob works. What if we know
the department and want to find everyone who works there?

A **reverse index** maps each distinct value of one attribute to the
set of entity IDs that have that value. The query stays the same
whether you add the index or leave Dataflow to scan the column.

| Starting point | Question in Datalog | Answer |
| --- | --- | --- |
| Employee `102` | `[102 :dept ?team]` | `:engineering` |
| Department `:engineering` | `[?e :dept :engineering]` | `101` and `102` |

## Look in the other direction

The EV table for `:dept` keeps
employee IDs in order. Dataflow can locate `102` and read the department
beside it. To find everyone in Engineering, it can scan the department
values and collect the corresponding IDs.

Read each column below from top to bottom. The reverse index groups
the same three facts by department.

| EV table for `:dept` | Additional reverse index for `:dept` |
| --- | --- |
| `101 → :engineering` | `:engineering → #{101 102}` |
| `102 → :engineering` | `:sales → #{103}` |
| `103 → :sales` | |

One lookup now gives us the set of engineers. Counting them can be as
simple as reading the size of that set. In return we spend memory on the
index and keep it current when employees change departments.

## Try it with and without the index

Run these blocks in a [fresh REPL](start.md#start-a-clojurescript-repl).
Choose `:index? true` in the schema for the attribute you want to index.

```clojure
(require '[re-frame2.dataflow :as d])

(def employees [{:db/id 101 :dept :engineering}
                {:db/id 102 :dept :engineering}
                {:db/id 103 :dept :sales}])

(defn directory [indexed?]
  (d/db-with (d/empty-db {:dept {:type :keyword :index? indexed?}})
             employees))

(def plain (directory false))
(def indexed (directory true))
(def engineers '[:find ?e :where [?e :dept :engineering]])

(d/q engineers plain)   ;; => #{[101] [102]}
(d/q engineers indexed) ;; => #{[101] [102]}
```

Now move Bob to Sales. Which sets need updating? Both the old and new
departments change. Dataflow handles that as part of the transaction.

```clojure
(def moved (d/db-with indexed [{:db/id 102 :dept :sales}]))
(d/q engineers moved) ;; => #{[101]}
(d/q '[:find ?e :where [?e :dept :sales]] moved) ;; => #{[102] [103]}
(d/q engineers indexed) ;; => #{[101] [102]}
```

Only the two department sets touched by Bob's move need updating.
The previous snapshot still answers the query using its earlier index.

## What does the index cover?

If you only need a headcount, the set already knows its size. If you
want names, the index gives you IDs and Dataflow still has to read
the name table.

```clojure
(def headcount '[:find (count ?e) :where [?e :dept :engineering]])
(d/q headcount indexed) ;; => #{[2]}
(d/q headcount moved)   ;; => #{[1]}
```

As in an AVE lookup, you start with an attribute and an exact value.
A reverse index is a map, so it has no value order to exploit for
a range query.

## When should you add one?

* **Start with the scan** for occasional searches. Compact columns can
  be quick to scan. A reverse index on salary won't help a range test
  such as `>= 100000`.
* **Consider an index** for repeated exact matches, especially when you
  want a count or just a few IDs. References and unique attributes
  already have reverse indexes.
* **Measure the result you actually return.** In the [million-employee
  benchmark](reverse-indexes.md#counting-a-team-or-listing-its-members),
  an index made the team count much faster, but returning all 62,500 IDs
  took longer. Building the result still costs time.

The index benchmarks include load time, writes,
memory and a way to estimate how many lookups repay the extra work.
