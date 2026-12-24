# Aggregates and the unit of counting

Suppose two people earn 100 each on the same team. What should
`(sum ?pay)` return? To count each person once, keep the employee ID in
the set of variables used for distinctness.

```clojure
(require '[re-frame2.dataflow :as d])

(def staff
  (d/db-with
    (d/empty-db {:team {:type :keyword} :pay {:type :int}})
    [{:db/id 1 :team :blue :pay 100}
     {:db/id 2 :team :blue :pay 100}]))

(d/q '[:find ?team (sum ?pay)
       :where [?e :team ?team] [?e :pay ?pay]]
     staff)
;; => #{[:blue 100]}

(d/q '[:find ?team (sum ?pay)
       :with ?e
       :where [?e :team ?team] [?e :pay ?pay]]
     staff)
;; => #{[:blue 200]}
```

The first query has one distinct pair of team and pay. The second includes
`?e` when checking distinctness but leaves it out of the answer.
The variables used for distinctness are the **basis** of the aggregation.
The basis consists of every variable used by `:find`, including aggregate
arguments, plus any `:with` variables. The plain variables in `:find`
determine the groups.

## Maintaining payroll

```clojure
(def payroll
  '[:find ?team (count ?e) (sum ?pay) (avg ?pay)
    :where [?e :team ?team] [?e :pay ?pay]])

(def before (d/materialise staff :payroll payroll))
(def report (d/with before [{:db/id 2 :pay 120}]))

(d/view before :payroll)
;; => #{[:blue 2 200 100]}

(d/view (:db-after report) :payroll)
;; => #{[:blue 2 220 110]}

(get-in report [:view-changes :payroll])
;; => {[:blue 2 200 100] -1, [:blue 2 220 110] 1}
```

Here `(count ?e)` puts the employee ID in the basis for **all** aggregates.
If another clause also binds several tags per employee, those tags do not
multiply the payroll unless they enter the basis. Use `(count-distinct ?e)`
to count people even when the basis distinguishes multiple rows per person.

| Expression | Meaning inside a group |
| --- | --- |
| `(count ?x)` | Number of distinct basis rows |
| `(count-distinct ?x)` | Number of different values of `?x` |
| `(sum ?x)` | Sum of the numeric values |
| `(avg ?x)` | Sum divided by the number of basis rows |
| `(min ?x)`, `(max ?x)` | Least and greatest numeric values |

Without grouping variables one group covers the whole nonempty input.
With no matching rows every query returns the empty set, including a global count.

## What a materialised aggregate retains

A support count tracks how many bindings produce each basis row. A row
enters its group on the first supporting match and leaves on the last
retraction. Removing one of several supporting facts preserves membership.

Each group holds a row count and one frequency index per argument that
needs it. Min, max, sum and average on the same variable share an ordered
index. Count alone needs no value index. The engine updates only groups
touched by membership changes. It compares each group's final tuple with
its last published tuple and emits the net change. If the answer stays
equal, the old result set retains its identity.

## Numeric behaviour

Numbers must be finite. Integer sums update by addition and subtraction
while the sum of absolute values stays within JavaScript's safe integer
range. For a floating value or a larger magnitude, the group falls back to
a deterministic compensated sum in ascending value order. Each value
contributes its product with its frequency. The fallback visits every
distinct value in that measure of a changed group. It avoids drift from
repeatedly subtracting old floating values.

Ordinary binary64 rounding applies to products, sums beyond the exact
range and division. A non-finite aggregate sum raises an exception. For
monetary totals use integer units such as cents and keep absolute totals
inside the safe range.
