# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is an immutable, in-memory database for ClojureScript.
Write a Datalog query once and keep the answer up to date as the data
changes. Every snapshot is a value you can keep, return to or branch from.

At its heart is a **novel columnar implementation of the entity–attribute–value
(EAV) model** built for modern browsers. Each attribute has its own
[pair of columns](#how-it-works). JavaScript typed arrays hold numeric
values directly and compact dictionary codes stand in for repeated
strings. Optional WebAssembly SIMD lets a numeric filter check four
integers at a time.

* **Small download.** In our [sample re-frame2 app](docs/measurements.md#browser-bundle-size),
  the database adds **17.5 KiB** gzipped with a one-off query or **19.4 KiB**
  with a live subscription.
* **Fast reads and edits.** In a [Chromium benchmark](#performance),
  grouping 16,384 rows and counting the rows in each group takes **0.5 ms**
  at the median. Updating 128 values in one transaction while maintaining
  a filtered view takes **1.2 ms**.
* **A codebase you can follow.** The core needs only ClojureScript. The
  implementation spans about 2,200 handwritten lines, including the SIMD
  kernel. [Trace one edit through the source](docs/design.md#follow-one-edit)
  to see where the database can stop work when the answer stays the same.

Use it [on its own](#start-here) to query a database value, or
[with re-frame2](docs/re-frame2.md) to keep a query active while a screen
is open. The last unsubscribe releases the query.

## How it works

Imagine you're building an employee directory. One panel lists the IDs
and names of **engineers earning at least $100,000**. It needs to stay
current when someone changes department or gets a raise.

**Follow Bob, employee 102, in green.** The top shows the directory as
you'd read it. Below, each attribute gets its own **EV table**. Each
horizontal strip is one column, stored as an array of entity IDs or
an array of values. The diagram shows department names decoded.

![Bob's row becomes three ID and value pairs. ID 102 lines up with Bob in the name table, Engineering in the department table and 95000 in the salary table.](docs/columnar-eav.svg)

Read the bottom pair of arrays together. In the fact `[102 :salary 95000]`,
`:salary` selects the table. The second ID is `102` and the second value
is `95000`. That's Bob's salary.

**Positions line up within a table. IDs connect tables.** If Bob's salary
were missing, the salary IDs would be `[101 103]`. Nora would be second
in the salary table and third in the name table. Her ID, `103`, still
connects the two.

With the data shown, only Maya qualifies. Bob is an engineer earning
$95,000. Nora earns $105,000 but works in Sales.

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

[Explore the storage layout](docs/storage.md) or build the directory below.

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
  to edit a six-person directory and watch the query update.
* **Prefer to type?** Run `npx shadow-cljs node-repl` in this directory.
  Wait for `ready!`, which can appear after the first prompt. Paste the
  ClojureScript blocks below in order. If you see `No available JS runtime`,
  wait for `ready!` and retry. Enter `:repl/quit` to exit.
  Text after `;; =>` is the expected result. In a set or map the order
  of entries can vary. Start a fresh session for each lesson.

## Give Bob two raises

Let's build the directory panel that lists engineers earning at least
$100,000. Bob is an engineer earning $95,000. He gets two $10,000 raises.
Which raise changes the list? Remember that the panel shows IDs and names
only.

### 1. Store the three employees

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(vec (d/datoms db :salary)) ;; => [[101 120000] [102 95000] [103 105000]]
```

Selecting `:salary` returns the three ID and salary pairs from the diagram.
Try `:name` to see how the same IDs connect the two tables.

### 2. Ask once

```clojure
(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(d/q seniors db) ;; => #{[101 "Maya"]}
```

The quote keeps the query as data. The repeated `?e` joins facts about one
employee. `:where` sets the conditions and `:find` chooses the output
columns. Maya is the only employee who meets both conditions.

### 3. Keep the answer up to date

```clojure
(def db0 (d/materialise db :seniors seniors))
(def db1 (d/db-with db0 [{:db/id 102 :salary 105000}]))
(def db2 (d/db-with db1 [{:db/id 102 :salary 115000}]))

(d/view db0 :seniors) ;; => #{[101 "Maya"]}
(d/view db1 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(d/view db2 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(identical? (d/view db1 :seniors) (d/view db2 :seniors)) ;; => true
(= (d/q seniors db2) (d/view db2 :seniors)) ;; => true
```

At $105,000, Bob joins Maya on the panel. At $115,000, he still qualifies.
The second edit removes one qualifying salary and adds another for the
same ID. Those changes cancel before the name lookup. The result is the
same object, as `identical?` confirms. The last check runs the query
from scratch to verify the answer.

### 4. Try another future

What if Bob changed department after his first raise? Start again at `db1`.
Check the new list and the one you left behind.

```clojure
(def moved (d/db-with db1 [{:db/id 102 :dept :sales}]))
(d/view moved :seniors) ;; => #{[101 "Maya"]}
(d/view db1 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(:salary (d/pull db2 [:salary] 102)) ;; => 115000
```

Holding on to `db1` is enough to undo the transfer. A long history retains
the changed blocks, indexes and results of each version.

If you need the list only while a screen is visible,
[subscribe to a salary query in re-frame2](docs/re-frame2.md). The
subscription owns the query and leaves your snapshots alone.

## Run the playground

The playground adds three employees to the directory. Maya and Zoe
qualify at the start. After [setup](#start-here), run `npm run demo` and open
[localhost:8097](http://localhost:8097). Select **Reset**, give Bob two
raises and choose **Verify result**. Compare the changes to his salary and
to the list. [Continue the walkthrough](docs/playground.md) to explore
branches and string columns.

For a single offline file, run `npm run build` and open
`out/re-frame2-dataflow.html`. The whole example runs in your browser.

## Performance

The browser benchmark uses a separate synthetic directory. Each employee
has three attributes, a team name, a profile path and a salary. The load
test uses 4,096 employees. The queries and edits use 16,384 employees
across 16 teams.

| Operation | Workload | Median |
| --- | --- | ---: |
| [Load facts](docs/measurements.md#loading-facts) | 12,288 additions in one transaction | 11.7 ms |
| [Search team names by prefix](docs/measurements.md#string-searches) | Return 1,024 matching employee IDs | 0.56 ms |
| [Count people by team](docs/measurements.md#counting-by-value) | Count the members of each of the 16 teams | 0.5 ms |
| [Maintain a query](docs/measurements.md#editing-a-batch) | Change 128 salaries in one transaction and update a list filtered by team and salary | 1.2 ms |

These medians cover database work in headless Chromium on an Intel Core
Ultra 9 275HX. Rendering and input parsing are outside the timer. The
[measurement guide](docs/measurements.md) covers live subscriptions,
SIMD, memory use and how to run the benchmarks.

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
