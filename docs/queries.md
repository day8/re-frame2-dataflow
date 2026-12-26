# From a Datalog query to a maintained result

Build a list of engineers above a salary threshold. By the end you will
have two linked views and a way to tell which parts of a change reached
the screen. Start in a [fresh ClojureScript REPL](start.md#start-a-clojurescript-repl).
This lesson supplies its own data.

## Read the query from top to bottom

### 1. Ask for names

```clojure
(require '[re-frame2.dataflow :as d])

(def db1
  (d/db-with
    (d/empty-db {:dept {:type :keyword}
                 :name {:type :string}
                 :salary {:type :int}})
    [{:db/id 102 :name "Bob" :dept :engineering :salary 105000}
     {:db/id 103 :name "Zoe" :dept :sales :salary 125000}
     {:db/id 104 :name "Eli" :dept :engineering :salary 85000}]))

(d/q '[:find ?name :where [?e :name ?name]] db1)
;; => #{["Bob"] ["Zoe"] ["Eli"]}
```

The quote tells ClojureScript to treat the vector as data. Read `:where`
first. Match the `:name` table and bind each row's ID to `?e` and its
value to `?name`. Read `:find` second. We requested one output column,
so each row is a one-element vector. The outer set removes duplicate rows.

### 2. Join two attributes

Which row will disappear if both clauses must match the same employee?

```clojure
(d/q '[:find ?e ?name
       :where [?e :dept :engineering]
              [?e :name ?name]] db1)
;; => #{[102 "Bob"] [104 "Eli"]}
```

Zoe works in Sales. Repeating `?e` joins the two attributes on entity ID.
A literal such as `:engineering` restricts the match. The wildcard `_`
matches any value without binding it.

Here we're matching a department and a name on the same entity. A join
can also follow a relationship between two people. The direction matters
for speed. [Finding someone's manager and finding everyone that manager
supervises](datascript-benchmarks.md#what-about-joins) use different lookups.

### 3. Supply the threshold

```clojure
(def eligible
  '[:find ?e ?name
    :in $ ?minimum
    :where
    [?e :dept :engineering]
    [?e :salary ?amount]
    [(>= ?amount ?minimum)]
    [?e :name ?name]])

(d/q eligible db1 100000) ;; => #{[102 "Bob"]}
(d/q eligible db1 85000)  ;; => #{[102 "Bob"] [104 "Eli"]}
(def tracked (d/materialise db1 :eligible eligible 100000))
(d/view tracked :eligible) ;; => #{[102 "Bob"]}
```

`:in` names the database `$` followed by scalar inputs in argument order.
The salary clause binds `?amount` before the comparison uses it. Running a
fresh query with another threshold leaves the named view unchanged.

For a UI result that should disappear when its final subscriber leaves,
use [`live/query` in a re-frame2 subscription](re-frame2.md). That uses
the same query syntax. You can leave the database free of UI-specific views.

### Clause reference

| Clause | Meaning |
| --- | --- |
| `[?e :salary ?amount]` | Bind or match two columns in a known attribute |
| `[(:view :eligible) ?e ?name]` | Use rows of a named view after registering it |
| `[(>= ?amount 100000)]` | Test a bound amount |
| `[(/ ?amount 12) ?monthly]` | Calculate a fresh variable from a bound amount |
| `(not [?e :dept :sales])` | Keep an already bound employee if this fact is absent |

Comparisons are `=`, `not=`, `<`, `<=`, `>` and `>=`. Ordered comparisons
require numbers. Arithmetic supports `+`, `-`, `*` and `/` with two numeric
operands. Non-finite results fail. All variables in predicates and negative
patterns must already be bound. Negation handles one pattern at a time.
The interpreter never evaluates arbitrary functions supplied in data.

Queries return sets of vectors, one slot per `:find` term. For grouping,
`:with` and the supported aggregate functions see [Aggregates](aggregates.md).
The initial language has no disjunction, arbitrary recursive rules, dynamic
attribute names or result ordering.

## Search text

```clojure
(def by-name
  '[:find ?e ?name
    :in $ ?prefix
    :where [?e :name ?name]
           [(starts-with? ?name ?prefix)]])

(d/q by-name db1 "Bo") ;; => #{[102 "Bob"]}
(def names (d/materialise db1 :names by-name "Bo"))
```

`starts-with?`, `ends-with?` and `includes?` take two strings. Matching is
literal, case-sensitive and uses JavaScript UTF-16 code units. An empty
search string matches every string. There is no regular expression syntax,
locale conversion or Unicode normalisation. For exact equality, use a
literal pattern such as `[?e :name "Bob"]`.

Putting the text test immediately after the first unbound `:string` pattern
lets the scan test each distinct spelling once per block. The search term
can be a constant or a scalar input. A materialised view checks incoming
changes against its original term. See [string storage](storage.md#two-kinds-of-string-column).

## Compose views

If several dashboard panels start with the same expensive join, give
that shared population a name. Each panel can then read it through
`(:view :eligible)`. Include only the columns the panels need. An edit
that leaves those tuples unchanged then stops at the shared view.
For a single panel, start with one query. Building and maintaining a
separate parent also costs time and memory.

```clojure
(def dashboard
  (d/materialise tracked :headcount
    '[:find (count ?e) :where [(:view :eligible) ?e _]]))

(d/view dashboard :headcount) ;; => #{[1]}
```

### Remove the final member

Predict the count when Bob drops below the threshold. Does a row containing
zero survive?

```clojure
(def cut (d/with dashboard [{:db/id 102 :salary 95000}]))
(get-in cut [:view-changes :eligible]) ;; => {[102 "Bob"] -1}
(d/view (:db-after cut) :headcount) ;; => #{}
(d/view dashboard :headcount) ;; => #{[1]}
```

Bob's removal leaves no input group. In this engine a count over empty input
returns the empty set. The original dashboard remains available.

### Keep the same members

Start from `dashboard` again. This time both salaries are high enough.

```clojure
(def report (d/with dashboard [{:db/id 102 :salary 115000}]))
(get-in report [:work :eligible :stage-deltas]) ;; => [0 2 0 0]
(:view-changes report)                         ;; => {}
```

Bob was already over the threshold. The salary relation emits one retraction
and one addition. Both pass the comparison. The last use of `?amount` was in
the predicate. Removing it from each binding leaves two equal records with
opposite weights. The name lookup receives nothing. The dependent count
does no work. The view result retains its previous identity.

Now make a prediction. If the same transaction also corrects Bob's name,
does the name clause still need to run?

```clojure
(def renamed (d/with dashboard [{:db/id 102 :salary 115000 :name "Robert"}]))
(get-in renamed [:work :eligible :stage-deltas]) ;; => [0 2 0 2]
(get-in renamed [:view-changes :eligible]) ;; => {[102 "Bob"] -1 [102 "Robert"] 1}
(d/view (:db-after renamed) :headcount) ;; => #{[1]}
```

The filter still cancels the salary changes. The name clause has a separate
input, so it replaces one row. The count stays at one.

Each entry in `:stage-deltas` counts distinct bindings in the consolidated
output of one clause. For the [value counts](aggregates.md#count-people-by-label)
shortcut, the stage reports values with a net change in frequency. A zero
does not imply the clause did no work.
`(d/explain dashboard :eligible)` also shows each lookup strategy, the
variables kept after projection and the number of keys in the left index.
Put selective inputs early. Clause order is explicit.

## Make the answer an attribute

```clojure
(def with-band
  (d/derive db1 :monthly {:type :double}
    '[:find ?e ?m :where [?e :salary ?annual] [(/ ?annual 12) ?m]]))

(d/pull with-band [:monthly] 102) ;; => {:db/id 102 :monthly 8750}
```

The first result column must be a valid entity ID. The second must satisfy
the declared type and cardinality. A violation aborts the transaction.
A derived table can be read with `pull`, queried like any other attribute,
or accessed as a view. [Closure](recursion.md) supplies the specialised
recursive case for references.

### Remove a view

Remove dependents first. Keep the original snapshot for comparison.

```clojure
(def detached (-> dashboard (d/drop-view :headcount) (d/drop-view :eligible)))
(:definitions (d/snapshot detached)) ;; => []
(d/view dashboard :headcount) ;; => #{[1]}
```

Dropping a derived attribute also removes its column.
An arrangement still used by another view stays in place.

Next, [find out why two salaries of 100 can sum to 100](aggregates.md).
The rest of this page explains the implementation.

## How the maintainer works

A materialised plan has a fixed registration order. Each step keeps an index
of its left bindings keyed by the variables it shares with the right side.
The right input can be a base table, a derived table or an earlier view.
Lookups reuse entity order, a reverse index or an arrangement shared by
source and key positions. Each query owns its own left binding indexes.

For one transaction the join receives changes on both sides. It computes

```text
change in join = (change in left ⋈ new right)
               + (old left ⋈ change in right)
```

The first term already includes the case where both sides changed.
The second reads the old left index. Only after this step does the new
left index replace it. Multiplicities multiply across the join and add when
output bindings coincide. Distinct results are emitted on transitions
between zero and positive support. Negation tests absence before and after
the complete batch, preventing a replacement from exposing a temporary gap.

Every materialised view is checked for dependencies in registration order.
Only plans whose input relations changed are advanced. The public transaction
report exposes consolidated changes after all steps succeed. Branches have
their own immutable operator state.

A stage with no changes on either side keeps its indexes. A downstream
stage still checks its own input. If Bob's pay rise cancels at the salary
filter but his name also changes in that batch, the final name lookup must
still publish the new name. If the entire edit cancels without changing a
join index or the projection, the same plan object can be reused.

A fresh query uses a separate batch evaluator. An initial sequence of
independent tests on the same entity can become ordered ID scans when their
values no longer need to be bound. A count may be answered directly from
field-set populations, a single-valued column or an index. For a grouped
count, matching positions within one block can feed the corresponding
group counters. When subsequent clauses need the IDs, the evaluator
can intersect the ID vectors and pass surviving bindings onward. For
single-valued fields of one entity, a [query returning names](storage.md#how-the-query-reads-the-columns)
can instead read matching IDs from the first column, test remaining
conditions by ID and fetch output fields only for matches. Other patterns
use ordinary row matching. The differential path keeps support counts even for
values hidden by projection.

See [Differential Dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
and [joins in Materialize](https://materialize.com/blog/joins-in-materialize/)
for the underlying ideas. This implementation uses synchronous batches and
persistent indexes. It does not implement distributed progress tracking.
