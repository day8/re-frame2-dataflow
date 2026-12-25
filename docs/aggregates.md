# Aggregates and the unit of counting

Two people earn 100 each on the same team. The payroll should be 200.
Why might a query return 100?

[Start a ClojureScript REPL](README.md#start-a-clojurescript-repl) and run the blocks in
order. If you're new to `:find` and `:where`, [read a query](queries.md) first.

## Look at the rows before adding

The same `?e` appears in both patterns, so each person's team and pay
stay together. Try asking for just the team and pay, then include the ID.

```clojure
(require '[re-frame2.dataflow :as d])

(def staff
  (d/db-with
    (d/empty-db {:team {:type :keyword} :pay {:type :int}})
    [{:db/id 1 :team :blue :pay 100}
     {:db/id 2 :team :blue :pay 100}]))

(d/q '[:find ?team ?pay
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 100]}

(d/q '[:find ?team ?pay ?e
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 100 1] [:blue 100 2]}
```

A query returns a set. The two employees produce the same team and pay,
so the first query returns one row. Adding the ID keeps both rows.
An aggregate such as `sum` works on distinct rows too. Use `:with ?e` to
keep the ID while distinguishing rows and leave it out of the final result.

```clojure
(d/q '[:find ?team (sum ?pay)
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 100]}

(d/q '[:find ?team (sum ?pay)
       :with ?e
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 200]}
```

The variables used for distinctness are the **basis** of the aggregation.
The basis consists of every variable used by `:find`, including aggregate
arguments, plus any `:with` variables. The plain variables in `:find`
determine the groups.

## Maintaining payroll

Now include a headcount and an average. Each team gets one result row
with its name, headcount, total pay and average pay. Give employee 2 a
raise and check how the saved query's answer changes.

```clojure
(def payroll
  '[:find ?team (count ?e) (sum ?pay) (avg ?pay)
    :where [?e :team ?team] [?e :pay ?pay]])

(def before (d/materialise staff :payroll payroll))
(def report (d/with before [{:db/id 2 :pay 120}]))

(d/view before :payroll) ;; => #{[:blue 2 200 100]}
(d/view (:db-after report) :payroll) ;; => #{[:blue 2 220 110]}
(get-in report [:view-changes :payroll]) ;; => {[:blue 2 200 100] -1 [:blue 2 220 110] 1}
```

The report removes the old row (`-1`) and adds the new one (`1`).
Here `(count ?e)` puts the employee ID in the basis for **all** aggregates.
Try removing that count. Predict what happens to the total on the original
`staff`, where both pay amounts are equal. Then restore the ID with `:with`.

```clojure
(d/q '[:find ?team (sum ?pay) (avg ?pay)
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 100 100]}

(d/q '[:find ?team (sum ?pay) (avg ?pay)
       :with ?e
       :where [?e :team ?team] [?e :pay ?pay]]
     staff) ;; => #{[:blue 200 100]}
```

The average stays at 100 in both queries. Checking the average alone
would miss the underpayment.

## Count people by label

An employee can work in two offices. Count the people in each city, then
predict how many people and how many office assignments there are overall.

```clojure
(def offices
  (d/db-with (d/empty-db {:office {:type :string :many? true}})
             [{:db/id 1 :office ["Perth" "Sydney"]}
              {:db/id 2 :office ["Perth"]}]))
(def by-city '[:find ?city (count ?e) :where [?e :office ?city]])
(def tracked (d/materialise offices :offices by-city))
(d/view tracked :offices) ;; => #{["Perth" 2] ["Sydney" 1]}

(d/q '[:find (count-distinct ?e) (count ?e)
       :with ?city
       :where [?e :office ?city]]
     offices) ;; => #{[2 3]}
```

`:with ?city` keeps each employee and city pair. There are three pairs
but only two different IDs. A person can carry a particular label only
once, so within each city the headcount equals its number of stored pairs.

## Aggregate reference

| Expression | Meaning inside a group |
| --- | --- |
| `(count ?x)` | Number of distinct basis rows |
| `(count-distinct ?x)` | Number of different values of `?x` |
| `(sum ?x)` | Sum of the numeric values |
| `(avg ?x)` | Sum divided by the number of basis rows |
| `(min ?x)`, `(max ?x)` | Least and greatest numeric values |

Without grouping variables one group covers the whole nonempty input.
When no rows match, even a global count returns the empty set.

```clojure
(d/q '[:find (count ?e) :where [?e :office "London"]]
     offices) ;; => #{}
```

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

### Counting a single attribute

The office view can keep just a count for each city. Ask the engine
which attribute it counts and how many groups it found.

```clojure
(:value-counts (d/explain tracked :offices)) ;; => {:attribute :office :groups 2}
```

For a single complete attribute with separate entity and value variables,
the engine can read the size of each reverse-index entry. Without an index
it counts dictionary codes locally, then merges totals by actual value.
Code 0 might name Perth in one block and Sydney in another. Direct columns
contribute one count per row. Moving two people in opposite directions
within a transaction can leave the totals and result object unchanged.

This shortcut covers the value alone or the value with `count` or
`count-distinct` of the entity. A join, another grouping key, a filter or a
sum can need individual bindings. A fresh count can also use a column's
row count, the number of entities with each combination of fields or the
size of an intersection. A `:with` clause that keeps additional values
can require the original bindings.

### Count through a reference

Suppose each employee belongs to one department. To count employees
in the West region, start with the departments.

```clojure
(def company
  (d/db-with (d/empty-db {:region {:type :string} :department {:type :ref}})
             [{:db/id 10 :region "West"} {:db/id 11 :region "West"}
              {:db/id 1 :department 10} {:db/id 2 :department 11}]))
(def in-west
  '[:find (count ?person)
    :where [?dept :region "West"] [?person :department ?dept]])
(d/q in-west company) ;; => #{[2]}
```

Each reference already has a reverse index. With one department per
person, the two lists of employees cannot overlap. A fresh query can
add the lengths of the lists. If people can belong to several departments,
the engine needs to check which employees appear more than once. An
additional filter on employees can also require reading the members.

See [how much work it takes to count 16,384 people by team](measurements.md#counting-by-value).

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
