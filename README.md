# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with
incrementally maintained Datalog views.

## What's interesting?

* **Novel columnar storage.** The database groups EAV facts by attribute
  and stores integer IDs and typed values in [parallel vectors](#how-it-works).
  This layout enables vectorised processing, with optional
  [WebAssembly SIMD](docs/simd.md) for integer scans.
* **Fast queries.** How many employees are on each team? With 16,384
  employees across 16 teams, our [Chromium benchmark](#performance)
  returns all 16 headcounts in a median of **0.5 ms**.
* **Small codebase and bundle.** The [implementation](docs/design.md#follow-one-edit)
  is about 2,200 lines. In our [sample app](docs/measurements.md#browser-bundle-size),
  the database and a one-off query add **17.5 KiB** of gzipped JavaScript.
* **Incremental updates.** The library uses ideas from [differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
  to keep materialised views up to date as facts are added or retracted.
* **Standalone or with re-frame2.** [Query a snapshot directly](#start-here)
  or [keep a query active while a screen is open](docs/re-frame2.md).

**[Documentation and tutorials](docs/README.md)**

## How it works

Imagine you're building an employee directory. One panel in your UI lists
the IDs and names of **engineers earning at least $100,000**. The list
needs to stay current when someone changes departments or gets a raise.

The diagram shows the **same nine facts in three ways**. Follow Bob,
employee 102, in green.

![One directory row per employee becomes three logical facts per employee. Each attribute selects a pair of arrays for IDs and values. Bob's ID 102 pairs with "Bob", department code 0 and salary 95000.](docs/columnar-eav.svg)

1. **Row layout.** A conventional employee table keeps Bob's name,
   department and salary together in one row, keyed by ID `102`.
2. **Logical view.** Each fact is an entity–attribute–value triple.
   Bob's row gives us `[102 :name "Bob"]`, `[102 :dept :engineering]`
   and `[102 :salary 95000]`. Look down the V column. It mixes strings,
   keywords and numbers. How can we scan salaries as packed integers?
3. **Physical storage.** Each attribute is the key to a two-column table.
   Within each block, two parallel vectors hold the entity IDs (E) and
   their corresponding values (V). We call this an **EV table** because
   the choice of table already tells us the attribute (A).

For example, `:salary` selects the salary table. Bob's ID, `102`, is second
in the ID vector, so his salary, `95000`, is second in the value vector.

Each attribute gets the representation that suits its values. The salary
column holds integers. The department column holds small codes, with `0`
standing for `:engineering` here. Names in this block are all distinct,
so the database stores them directly.

**This layout enables vectorised processing.** The query applies
the same test, `>= 100000`, across the salary vector
`[120000 95000 105000]`. The first and third values pass, so it takes the
first and third IDs, `101` and `103`, from the parallel ID vector.

The Engineering filter gives us IDs `101` and `102`. Only `101` appears
in both results, so we look up just one name, Maya.
[Follow the query through storage](docs/storage.md#how-the-query-reads-the-columns).

### What this makes possible

* **Selective indexing.** The same EV table supports lookups by ID and
  vectorised scans by value. This avoids the need to index every fact
  in [multiple orders such as EAV, AEV and VAE](docs/storage.md#reading).
* **SIMD.** The default scan uses JavaScript. On longer salary vectors,
  [optional WebAssembly SIMD](docs/simd.md) can compare four 32-bit
  integers in one instruction.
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
employee. `:where` sets the conditions and `:find` selects the output
columns. Maya is the only employee who meets both conditions.

### 3. Keep the answer up to date

`d/materialise` runs the query and gives the view a name, `:seniors`.
Each call to `d/db-with` returns a new snapshot with the view up to date.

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

What if Bob moved to Sales after his first raise? Start again at `db1`.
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
has a team name, a profile path and a salary. The load test uses 4,096
employees. The queries and edits use 16,384 employees across 16 teams.

| Operation | Workload | Median |
| --- | --- | ---: |
| [Load facts](docs/measurements.md#loading-facts) | 12,288 additions in one transaction | 11.7 ms |
| [Search team names by prefix](docs/measurements.md#string-searches) | Return 1,024 matching employee IDs | 0.56 ms |
| [Count employees by team](docs/measurements.md#counting-by-value) | Return 16 team headcounts for 16,384 employees | 0.5 ms |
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

## Scope

The current API is experimental. It implements a Datalog subset with explicit
IDs and attribute types. Queries return sets of tuples. Recursion is limited
to transitive closure. Execution is synchronous in one JavaScript realm.
The database has no server, background thread, persistent log or automatic
history retention. Large updates and joins can block a browser's main thread.

Like [DataScript](https://github.com/tonsky/datascript), this library treats
the database as an immutable value. The test suite uses DataScript to
cross-check queries that both libraries support.
See [Coming from DataScript](docs/datascript.md) before porting an application.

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
