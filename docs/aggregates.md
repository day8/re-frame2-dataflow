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

Each group holds a count and one running total per variable used by sum
or average. Those operations need no additional copy of the values. Min,
max and count-distinct share a frequency index when they use the same
variable. The index is ordered only when min or max needs it. Keeping the
frequencies lets the engine remove one instance of a repeated minimum
without accidentally advancing to the next value.

The engine updates only groups touched by membership changes. It compares
each group's final tuple with its last published tuple and emits the net
change. If the answer stays equal, the old result set retains its identity.
Even then the new snapshot can retain a different underlying count or total.

## Numeric behaviour

Numbers must be finite. The engine uses ordinary addition and subtraction
when both inputs and the result are safe integers. Otherwise it keeps an
exact running total using JavaScript `BigInt`. Every finite binary64 number
is an integer multiple of 2⁻¹⁰⁷⁴. Keeping that integer lets a later removal
cancel the original addition exactly. This costs more arithmetic per update
than using small integers, but it requires no rescan of other group members.
When the total becomes a safe integer again the ordinary path resumes.

The returned values are JavaScript numbers. Sum and average each round once
to the nearest binary64 value, with halfway cases going to the even
significand. Average divides the exact total by the count before rounding.
This matters even for `[0.1 0.2 0.3]`. The sum rounds to `0.6` and the
average to `0.2`. Dividing the rounded sum by three gives
`0.19999999999999998`.

Only a requested result that rounds to infinity raises an overflow error.
An intermediate total can exceed that range if the final answer fits. The
input values already have binary64 precision. For decimal currency totals,
use integer units such as cents and keep the returned total within the
safe integer range.

## Count people by label

```clojure
(def db
  (d/db-with (d/empty-db {:office {:type :string :many? true}})
             [{:db/id 1 :office ["Perth" "Sydney"]}
              {:db/id 2 :office ["Perth"]}]))
(def by-city '[:find ?city (count ?e) :where [?e :office ?city]])
(def tracked (d/materialise db :offices by-city))
(d/view tracked :offices) ;; => #{["Perth" 2] ["Sydney" 1]}
(d/explain tracked :offices)
;; The :value-counts entry reports the source attribute and number of groups.
```

Each entity can carry a particular value only once. Someone with two offices
counts once in each city. That makes counting people within one city the
same as counting its stored rows. A plain projection of distinct cities
needs exactly the same information about which counts are above zero.

For a single complete attribute with separate entity and value variables,
the engine can read the size of each reverse-index entry. Without an index
it counts dictionary codes locally, then merges totals by actual value.
Code 0 might name Perth in one block and Sydney in another. Direct columns
contribute one count per row. A maintained view keeps one count per value.
Moving two people in opposite directions within a transaction leaves the
totals and the result object unchanged.

This shortcut covers the value alone or the value with `count` or
`count-distinct` of the entity. A join, another grouping key, a filter or a
sum can need individual bindings. In a fresh ID-only scan, the number of
distinct matching IDs is also already known after intersection. A
`:with` clause that keeps additional values prevents that shortcut.
See [measurements](measurements.md#counting-by-value).
