# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

An experimental **immutable columnar database for ClojureScript**. Put a database
in your application state, define a query once, then read its maintained result
from any snapshot. When the answer stays the same, so does its object identity.

New to the layout? [Follow ten EAV facts into four typed EV tables](docs/storage.md).

Use `d/q` for a one-off read. In re-frame2, [register a live query](docs/re-frame2.md)
to share a result while a screen is open and release it on the last unsubscribe.
For a view that belongs to the database itself, use `d/materialise` as below.

## Give Bob two raises

Bob earns $95,000. We want the engineers earning at least $100,000. The first
raise changes the list. The second changes his salary again. This time the list
can stay exactly where it is.

```clojure
(require '[re-frame2.dataflow :as d])

(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(def db0
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 102 :name "Bob" :dept :engineering :salary 95000}])
      (d/materialise :seniors seniors)))

(def db1 (d/db-with db0 [{:db/id 102 :salary 105000}]))
(def db2 (d/db-with db1 [{:db/id 102 :salary 115000}]))

(d/view db0 :seniors)   ;; => #{}
(d/view db1 :seniors)   ;; => #{[102 "Bob"]}
(identical? (d/view db1 :seniors) (d/view db2 :seniors))  ;; => true
(= (d/q seniors db2) (d/view db2 :seniors))              ;; => true
```

Try another future by applying a transaction to `db0` again. All three earlier
databases remain usable. Undo is a choice of which value to render.

## Run the playground

Use Node 24 and JDK 21. The first build downloads compiler dependencies.

```sh
npm ci
npm run demo
```

Open [localhost:8097](http://localhost:8097). Click **+$10k** twice, choose
**DB 0**, then change Bob's team. Follow the signed changes and check the
answer against a fresh query. [Playground walkthrough](docs/playground.md)

For a single offline file, run `npm run build` and open
`out/re-frame2-dataflow.html`. The whole example runs in your browser.
Choose **Explore string columns** to see the codes behind a search, move
Bob between cities, and watch the grouped view change.

## Use it in a project

With a sibling checkout, add the following entry to a tools.deps project.
For a standalone shadow-cljs project, include `"../re-frame2-dataflow/src"`
in `:source-paths`. The library needs only ClojureScript at runtime.

```clojure
{:deps {day8/re-frame2-dataflow {:local/root "../re-frame2-dataflow"}}}
```

## What happens on an edit?

1. Each attribute owns a table of entity IDs and values. The salary values
   occupy contiguous signed 32-bit buffers. Only blocks touched by an edit
   need replacement.
2. Bob's first raise retracts `[102 95000]` and adds `[102 105000]`. A join
   probes the matching employee using an index.
3. His second raise passes the salary filter on both sides. Once the salary
   variable is discarded, the two weights cancel. Nothing reaches the name
   lookup or any downstream subscriber to this result.
4. The new snapshot shares unchanged blocks, indexes and result sets with
   its parent. Holding many snapshots retains their changed state.

The [worked example](docs/queries.md) follows these changes through the code.
The [measurement guide](docs/measurements.md) covers when maintenance pays off
and the work it adds to writes.

## Where to go next

| Goal | Guide |
| --- | --- |
| Define a schema, transact, pull or save a snapshot | [Database values](docs/values.md) |
| Write a query or compose materialised views | [Queries and dataflow](docs/queries.md) |
| Search names, tags and paths | [Text predicates](docs/queries.md#search-text) and [string storage](docs/storage.md#two-kinds-of-string-column) |
| Count people correctly or maintain payroll | [Aggregates](docs/aggregates.md) |
| Maintain a graph through insertions and deletions | [Reachability](docs/recursion.md) |
| Integrate with a real re-frame2 frame | [Events, subscriptions and undo](docs/re-frame2.md) |
| Port a DataScript application | [API overlap, differences and tests](docs/datascript.md) |
| Understand memory use and sharing | [Storage](docs/storage.md) and [optional SIMD](docs/simd.md) |
| Review correctness and performance | [Design contract](docs/design.md) and [measurements](docs/measurements.md) |
| Load a batch or assess browser cost | [Initial loads](docs/values.md#load-an-initial-batch) and [bundle sizes](docs/measurements.md#browser-bundle-size) |

## Scope

The current API is experimental. It implements a Datalog subset with explicit
IDs and attribute types. Queries return sets of tuples. Recursion is limited
to transitive closure. Execution is synchronous in one JavaScript realm.
The database has no server, background thread, persistent log or automatic
history retention. Large updates and joins can block a browser's main thread.

The project draws on [DataScript](https://github.com/tonsky/datascript) and
[differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/).
DataScript is a development dependency used to cross-check the overlapping
query semantics. See [Coming from DataScript](docs/datascript.md) before porting.

## Checks

```sh
npm test
npm run test:release
npm run build
npx playwright install chromium
npm run test:browser
npm run bench
npm run bench:browser
```

The [re-frame2 integration check](docs/re-frame2.md) and `npm run size`
additionally require the re-frame2 core sources. [MIT licence](LICENSE).
