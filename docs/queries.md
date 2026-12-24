# From a Datalog query to a maintained result

The [first example](../README.md#give-bob-two-raises) uses one query in two
ways. `(d/q seniors db)` answers it now. `(d/materialise db :seniors seniors)`
returns a database that keeps the answer current as you edit it.

For a UI result that should disappear when its final subscriber leaves,
use [`live/query` in a re-frame2 subscription](re-frame2.md). The query
syntax is the same. You can leave the database free of UI-specific views.

## Read the query from top to bottom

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
(def tracked (d/materialise db1 :eligible eligible 100000))
```

`?e` is a variable. Repeating it requires the same ID in all three tables.
An underscore matches any value without binding a variable. A literal
restricts the match. `:in` declares the database placeholder `$` and positional
scalar parameters. A materialised query keeps the arguments it was given.

| Clause | Meaning |
| --- | --- |
| `[?e :salary ?amount]` | Bind or match two columns in a known attribute |
| `[(:view :eligible) ?e ?name]` | Use the rows of an earlier named view |
| `[(>= ?amount 100000)]` | Apply a binary predicate to bound values |
| `[(+ ?salary ?bonus) ?pay]` | Calculate a fresh variable |
| `(not [?e :suspended true])` | Keep a binding only if the pattern has no match |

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

```clojure
(def dashboard
  (d/materialise tracked :headcount
    '[:find (count ?e) :where [(:view :eligible) ?e _]]))

(d/view dashboard :headcount) ;; => #{[1]}

(def report (d/with dashboard [{:db/id 102 :salary 115000}]))
(get-in report [:work :eligible :stage-deltas]) ;; => [0 2 0 0]
(:view-changes report)                         ;; => {}
```

Bob was already over the threshold. The salary relation emits one retraction
and one addition. Both pass the comparison. The last use of `?amount` was in
the predicate. Removing it from each binding leaves two equal records with
opposite weights. The name lookup receives nothing. The dependent count
does no work. The view result retains its previous identity.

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

Use `(d/drop-view dashboard :headcount)` to detach one view in a new snapshot.
Remove dependents first. Dropping a derived attribute also removes its column.
An arrangement still used by another view stays in place.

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
values no longer need to be bound. The evaluator intersects the ID vectors
and passes surviving bindings to any remaining clauses. Other patterns use
ordinary row matching. The differential path keeps support counts even for
values hidden by projection.

See [Differential Dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
and [joins in Materialize](https://materialize.com/blog/joins-in-materialize/)
for the underlying ideas. This implementation uses synchronous batches and
persistent indexes. It does not implement distributed progress tracking.
