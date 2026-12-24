# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is an immutable, in-memory database for ClojureScript.
Write a Datalog query once and keep the answer up to date as people edit
the data. Every snapshot is a value you can keep, return to or branch from.

At its heart is a **novel columnar implementation of the entity–attribute–value
(EAV) model** built for modern browsers. Each attribute has its own
[pair of columns](#how-it-works). JavaScript typed arrays hold numeric
values directly and compact dictionary codes stand in for repeated
strings. Optional WebAssembly SIMD lets a salary filter check four
integers at a time.

* **Small download.** In our [sample re-frame2 app](docs/measurements.md#browser-bundle-size),
  the database adds **17.5 KiB** gzipped with a one-off query or **19.4 KiB**
  with a live subscription.
* **Fast reads and edits.** In a [Chromium benchmark](#performance) with
  16,384 people, the median time to count people by team is **0.5 ms**.
  Changing 128 salaries and keeping a query up to date takes **1.2 ms**.
* **A codebase you can follow.** The core needs only ClojureScript. The
  implementation spans about 2,200 handwritten lines, including the SIMD
  kernel. [Trace one edit through the source](docs/design.md#follow-one-edit)
  to see why a pay rise can leave a query result untouched.

Use it [on its own](#give-bob-two-raises) to query a database value, or
[with re-frame2](docs/re-frame2.md) to keep a query active while a screen
is open. The last unsubscribe releases the query.

## How it works

Each attribute gets its own pair of aligned columns, one for entity IDs
and one for typed values. We call this an **EV table**.

Take the fact `[102 :salary 95000]`. The attribute `:salary` selects the
table. The entity and value occupy the same position in its two columns.

```text
:salary       ┌───────┬───────┬────────┐
Entity ID     │   101 │   102 │    103 │
Salary        │ 85000 │ 95000 │ 120000 │
              └───────┴───────┴────────┘
```

* **Column scans and SIMD.** In this block, a `Uint32Array` holds the IDs
  and an `Int32Array` holds the salaries. A salary filter can skip every
  name and department. [Enable SIMD](docs/simd.md) for integer comparisons
  or use the default JavaScript scan.
* **Compact strings.** Each block stores repeated spellings once and uses
  1-, 2- or 4-byte codes. A prefix filter can test each distinct label
  once per block. When all strings differ, their positions supply the
  codes and the [code buffer disappears](docs/storage.md#two-kinds-of-string-column).
* **Structural sharing.** An edit replaces affected blocks. Snapshots
  [share unchanged data](docs/values.md), so keeping an undo history
  doesn't require copying the whole database on each edit.
* **Incremental queries.** Joins and aggregates can [maintain their
  answers](docs/queries.md#compose-views) from additions and retractions.
  Opposing changes can cancel before reaching later stages. An unchanged
  maintained result keeps its object identity.
* **Shared work.** In [re-frame2](docs/re-frame2.md), readers of the same
  query share a plan. Different queries can share a lookup index.

[Follow ten facts into memory](docs/storage.md) or try the example below.

## Performance

How much work fits into a browser interaction? Here are median times for
four operations in headless Chromium on an Intel Core Ultra 9 275HX.

| Operation | Workload | Median |
| --- | --- | ---: |
| [Load facts](docs/measurements.md#loading-facts) | 12,288 additions in one transaction | 11.7 ms |
| [Search team names by prefix](docs/measurements.md#string-searches) | Return 1,024 matching IDs among 16,384 people | 0.56 ms |
| [Count people by team](docs/measurements.md#counting-by-value) | Group 16,384 people into 16 teams | 0.5 ms |
| [Maintain a query](docs/measurements.md#editing-a-batch) | Change 128 salaries in one transaction and update a team and salary view | 1.2 ms |

These synthetic workloads measure database work only. Rendering and input
parsing are outside the timer. The [measurement guide](docs/measurements.md)
covers live subscriptions, SIMD, memory use and how to run the benchmarks.

## Start here

| What you need | What to use |
| --- | --- |
| An answer for one snapshot | Run [`d/q`](docs/queries.md) directly. |
| A list that stays current while a panel is open | Register [`live/query`](docs/re-frame2.md) as a subscription handler. |
| A calculation shared by other queries | Name it with [`d/materialise`](docs/queries.md#compose-views) and read it with `d/view`. |

Use Node 24 and JDK 21. The first build downloads compiler dependencies.
From a terminal, clone the project and run the worked examples.

```sh
git clone https://github.com/day8/re-frame2-dataflow.git
cd re-frame2-dataflow
npm ci
npm run tutorial
```

The command prints each example's result beside its source location, then
a `PASS` summary. It runs the ClojureScript examples from this page and the
linked lessons. It needs no server, browser or re-frame2 checkout.

* **Prefer to experiment visually?** [Open the playground](#run-the-playground)
  and follow the same two raises on a six-person team.
* **Prefer to type?** Run `npx shadow-cljs node-repl` in this directory.
  Wait for `ready!`, which can appear after the first prompt. Paste the
  ClojureScript blocks below in order. If you see `No available JS runtime`,
  wait for `ready!` and retry. Enter `:repl/quit` to exit.
  Text after `;; =>` is the expected result. In a set or map the order
  of entries can vary. Start a fresh session for each lesson.

## Give Bob two raises

Which engineers earn at least $100,000? Predict what will happen to the list
when Bob goes from $95,000 to $105,000, then to $115,000.

### 1. Store one employee

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 102 :name "Bob" :dept :engineering :salary 95000}])))

(vec (d/datoms db :salary)) ;; => [[102 95000]]
```

This database contains just Bob. Selecting `:salary` returns his ID and
amount as one pair. His name and department live in separate tables.

### 2. Ask once

```clojure
(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(d/q seniors db) ;; => #{}
```

The quote keeps the query as data. The repeated `?e` joins facts about one
employee. `:where` sets the conditions and `:find` chooses the output
columns. Bob fails the salary test. The empty set is the correct answer.

### 3. Keep the answer up to date

```clojure
(def db0 (d/materialise db :seniors seniors))
(def db1 (d/db-with db0 [{:db/id 102 :salary 105000}]))
(def db2 (d/db-with db1 [{:db/id 102 :salary 115000}]))

(d/view db0 :seniors) ;; => #{}
(d/view db1 :seniors) ;; => #{[102 "Bob"]}
(identical? (d/view db1 :seniors) (d/view db2 :seniors)) ;; => true
(= (d/q seniors db2) (d/view db2 :seniors)) ;; => true
```

The first raise adds a result row. On the second raise both amounts qualify.
Once the filter discards the salary, removing Bob and adding him back cancel.
The name lookup receives no change. The **maintained** result keeps the same
object. The last check independently computes the answer from the facts.

### 4. Try another future

What if Bob changed department after his first raise? Start again at `db1`.
Check the new list and the one you left behind.

```clojure
(def moved (d/db-with db1 [{:db/id 102 :dept :sales}]))
(d/view moved :seniors) ;; => #{}
(d/view db1 :seniors) ;; => #{[102 "Bob"]}
(:salary (d/pull db2 [:salary] 102)) ;; => 115000
```

Holding on to `db1` is enough to undo the transfer. A long history retains
the changed blocks, indexes and results of each version.

If you need the list only while a screen is visible,
[subscribe to a salary query in re-frame2](docs/re-frame2.md). The
subscription owns the query and leaves your snapshots alone.

## Run the playground

After [setup](#start-here), run `npm run demo` and open
[localhost:8097](http://localhost:8097). Select **Reset**, give Bob two
raises and choose **Verify result**. Compare the changes to his salary and
to the list. [Continue the walkthrough](docs/playground.md) to explore
branches and string columns.

For a single offline file, run `npm run build` and open
`out/re-frame2-dataflow.html`. The whole example runs in your browser.

## Use it in a project

With a sibling checkout, add the following entry to a tools.deps project.
For a standalone shadow-cljs project, include `"../re-frame2-dataflow/src"`
in `:source-paths`. The library needs only ClojureScript at runtime.

```edn
{:deps {day8/re-frame2-dataflow {:local/root "../re-frame2-dataflow"}}}
```

## Continue the lessons

1. [Change and save facts](docs/values.md), including a failed transaction.
2. [Build a query in stages](docs/queries.md) and inspect exactly which rows changed.
3. [Count people and sum payroll](docs/aggregates.md) without losing equal salaries.
4. [Follow a graph](docs/recursion.md) and see why deleting a link can leave a path intact.
5. [Try a vectorised integer scan](docs/simd.md) and check the answer with both settings.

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
