# Coming from DataScript

If your program builds immutable database values and runs relation queries,
start by trying one of those queries below. If it passes a connection around,
uses lookup refs in transactions or uses nested pull to render a component,
plan to change the application code as well.

For timings, runnable code and the interactive comparison, see
[Dataflow vs DataScript](datascript-benchmarks.md).

The [DataScript 1.8.1 API](https://cljdoc.org/d/datascript/datascript/1.8.1/api/datascript.core)
lists 50 public entries. Excluding seven JVM-only entries and the
`data-readers` map leaves 42 documented ClojureScript functions. Seven have
names in common with `re-frame2.dataflow`. All seven have differences. The
count measures names alone. One name, `q`, covers a query language.

## A query that carries over

```clojure
(require '[re-frame2.dataflow :as d])

(def paid
  '[:find ?e ?name :in $ ?minimum
    :where [?e :salary ?s] [(>= ?s ?minimum)] [?e :name ?name]])

(def team
  (-> (d/empty-db {:name {:type :string} :salary {:type :int}})
      (d/db-with [{:db/id 1 :name "Maya" :salary 99000}
                  {:db/id 2 :name "Eli" :salary 120000}])))

(d/q paid team 100000) ;; => #{[2 "Eli"]}
```

The query uses two known attributes, one database, a scalar parameter and
a numeric comparison. The schema and the database value are specific to
this library. Create a new database from your facts before running the query.

## Seven familiar names

| Call here | What to watch when porting |
| --- | --- |
| `(d/empty-db schema)` | Declare each attribute and its storage type up front. Use `:many?` for multiple values, `:index?` for reverse lookup and `:unique?` to reject conflicts. An undeclared attribute in a query raises an error. |
| `(d/db-with db tx)` | Maps, adds and retractions with explicit positive integer IDs work. Allocate IDs yourself. There are no tempids, lookup refs, nested entity creation or identity upserts. |
| `(d/with db tx)` | Both snapshots are available. Consumers of `:tx-data`, `:tempids` or `:tx-meta` must change. The [report](values.md#inspect-a-transaction) exposes net signed changes, view changes and work. |
| `(d/q query db & inputs)` | The result is a set of vectors. Only the [documented subset](queries.md#read-the-query-from-top-to-bottom) works. |
| `(d/pull db attrs id)` | Flat attribute vectors and `'[*]` work. Existing entities include `:db/id`. References return IDs, many-valued fields are sets and a missing entity returns `nil`. |
| `(d/pull-many db attrs ids)` | The same flat projection applies to every ID. The result preserves order, duplicates and missing positions. [Try a page of results](values.md#pull-a-page-of-results). |
| `(d/datoms db attr)` | A different operation. It returns `[entity value]` pairs for one attribute in entity order. There is no transaction coordinate or selectable EAVT, AEVT or AVET index. |

Even if a call succeeds, check the returned map before using it in a view.
For the example above, `(d/pull team [:name] 1)` here yields
`{:db/id 1 :name "Maya"}`. DataScript's selected pull yields `{:name "Maya"}`.
Asking for a simple reference like `:mentor` returns a number here where
DataScript can return a map containing an ID.

## Which queries can move?

* **Start with** fixed-attribute joins, repeated variables, literals,
  wildcards, scalar `:in` parameters, arithmetic, comparisons, single-pattern
  `not`, `:with` and [the six aggregates](aggregates.md). Preserve clause
  order so a variable is bound before a predicate or negation uses it.
* **Expect to rewrite** scalar, collection, tuple and map return forms,
  pull expressions inside `:find`, attribute variables, multiple databases,
  relation or collection inputs, arbitrary functions, disjunctions,
  `not-join` and rules. [Reachability](recursion.md) covers transitive
  closure over a reference attribute. It cannot evaluate arbitrary recursion.
* **Check numeric answers** when changing implementations. This engine uses
  exact accumulation for finite floating-point sums and averages and rounds
  the result once. Ordered comparisons require numbers.

See DataScript's [query parser](https://github.com/tonsky/datascript/blob/1.8.1/src/datascript/parser.cljc)
and [core API](https://github.com/tonsky/datascript/blob/1.8.1/src/datascript/core.cljc)
for the source-side contracts.

## Who owns the current database?

There is no `create-conn`, `transact!` or `listen!` here. In a re-frame2
application, keep the database in app-db. An event returns a new value via
`d/db-with`. Use [a live subscription](re-frame2.md) for a query whose lifetime
follows its users. A subscription reports changes to a query answer. It cannot
replace a listener that needs every transaction. Process `d/with` reports in
the event path if you need the net facts for each batch.

Applications relying on lazy `entity` navigation, nested pull patterns, filtered
databases, index ranges, schema replacement or DataScript serialisation
will need separate code. Use [snapshot and restore](values.md#save-and-restore)
for this library's own format. A saved DataScript database is a different format.

## What we actually check

The [reference test](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/datascript_test.cljs) uses
DataScript 1.8.1 from npm, translating keyword attributes to the JavaScript
API's strings. For each of 65 database states it compares six results from
DataScript with both a fresh query and a maintained view. The cases cover
grouping, filtering, reference traversal, a self-join, negation and `:with`.
That is 390 comparisons across six query shapes. Separate checks record the
differences for selected pulls, references, missing IDs and undeclared
attributes. Run `npm test` to repeat them.

Run `npm run test:datascript` to check the native ClojureScript APIs
in Chromium. The [browser suite](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/verify.cljs)
compares both libraries with explicit answers for 12 small cases and
exercises a snapshot regression adapted from DataScript issue 373.
The latter checks Dataflow's original 4,096 indexed values after changes
on two independent branches.

A separate history runs 12 queries on an initial snapshot and 48 edits,
branching from an earlier version every fifth step. Each edit gets three
answers. DataScript runs the query, Dataflow runs it on a database with
no views, and Dataflow reads it from a maintained view. The suite checks
the exact added and removed tuples against the difference between the two
DataScript answers, then rereads the parent and ultimately every saved
version. The same command checks the [benchmark workloads](datascript-benchmarks.md#run-the-comparison)
without collecting timings.

For a migration, start with your actual queries and transactions. Compare
result shapes as well as values, including missing facts, duplicate witnesses,
replacements and retractions. The existing checks cannot establish general
DataScript compatibility.
