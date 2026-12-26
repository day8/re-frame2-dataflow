# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with
incrementally maintained Datalog views.

> [!WARNING]
> This is just a prototype.

## What's interesting?

* **A different approach to EAV.** The database stores [one EV table per
  attribute](#how-it-works). This columnar layout enables vectorised
  scans, with optional [WebAssembly SIMD](docs/simd.md) for integer filters.
* **Fast queries.** How many employees are on each team? With 16,384
  employees across 16 teams, our [Chromium benchmark](docs/measurements.md#counting-by-value)
  returns all 16 headcounts in a median of **0.4 ms**.
* **Small codebase and bundle.** The [implementation](docs/design.md#follow-one-edit)
  is about 3,000 lines. In our [sample app](docs/measurements.md#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.
* **Incremental updates.** The library uses ideas from [differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
  to keep materialised views up to date as facts are added or retracted.
* **Standalone or with re-frame2.** [Query a snapshot directly](#2-ask-once)
  or [keep a query active while a screen is open](docs/re-frame2.md).

**[Documentation and tutorials](docs/README.md)**

## How it works

Imagine a directory that lists **engineers earning at least $100,000**.
Bob is an engineer earning $95,000. What does the database need to read
to decide whether to show his name?

### One EV table per attribute

Follow Bob's row in green. His name, department and salary give us
three facts. Read `[102 :salary 95000]` as “employee **102** has a
**salary** of **$95,000**”. That's entity, attribute and value, or **EAV**.

![Three employees have nine facts. Bob's three facts share ID 102. Grouping by attribute puts his name, department and salary in separate tables, each paired with 102.](docs/row-to-columns.svg)

**The attribute is the key to a two-column table.** In the `:salary`
table, every fact has the same attribute. We only need two parallel
vectors, one for entity IDs (**E**) and one for values (**V**).
Our schema declares salaries as integers, so the database can pack
them into a JavaScript `Int32Array`.

### What actually takes up space?

Each table is split into blocks ordered by entity ID. Within a block,
the same position in E and V gives us the two halves of a fact.
Let's look inside the salary block and add an office for each employee
to see what happens when a string repeats.

![Consecutive IDs start at 101, so Bob's ID 102 places his salary 95000 in slot 1. The office block stores Sydney and Perth once and uses the codes 0, 0, 1.](docs/inside-a-block.svg)

* **IDs.** The dashed outlines mark IDs we can calculate. With consecutive
  IDs we store only the first one. Bob's salary is at position `102 − 101 = 1`,
  the second slot. Blocks with gaps store [offsets](docs/storage.md#how-the-block-stores-e).
* **Strings.** The office block stores `"Sydney"` once in a dictionary.
  Its code, `0`, appears twice in the value vector. Scanning three bytes
  finds both Sydney employees. With three different names, the name block
  [needs no code array](docs/storage.md#two-kinds-of-string-column).

### Which names reach the screen?

A **vectorised scan** applies the salary test to a block without building
employee records. JavaScript handles these three salaries. On longer
vectors, [optional WebAssembly SIMD](docs/simd.md) can compare four
32-bit integers at once.

| Test | Matching employee IDs |
| --- | --- |
| Earns at least $100,000 | `101`, `103` |
| Works in Engineering | `101`, `102` |
| Meets both conditions | **`101`** |

Across tables we match **IDs**, since an employee can have a different
position in each table. Only `101` passes both tests, so we look up
just one name, **Maya**. [Trace this query through the columns](docs/storage.md#how-the-query-reads-the-columns).

### What this makes possible

* **Shared field sets.** All three employees have the same attributes.
  Their entries in the entity directory share one immutable set of field
  names. A pull uses it to find the relevant tables. For larger datasets
  the [directory can encode those sets](docs/storage.md#how-the-directory-stores-fields)
  in a byte per ID or omit the codes on a full, uniform page.
* **Selective indexing.** The same EV table supports lookups by ID and
  scans by value. This avoids maintaining [multiple covering indexes](docs/storage.md#reading)
  over the same facts in different orders (EAV, AEV, AVE, VAE).
  You can add a reverse index to an individual attribute for frequent
  exact lookups.
* **Structural sharing.** An edit replaces affected blocks. Snapshots
  [share unchanged data](docs/values.md), so keeping an undo history
  doesn't require copying the whole database on each edit.
* **Incremental queries.** Joins and aggregates can [maintain their
  answers](docs/queries.md#compose-views) from additions and retractions.
  Opposing changes can cancel before reaching later stages. An unchanged
  maintained result keeps its object identity.
* **Shared work.** In [re-frame2](docs/re-frame2.md), readers of the same
  query share a plan. Different queries can share a lookup index.

## Give Bob two raises

Let's build the directory panel that lists engineers earning at least
$100,000. Bob is an engineer earning $95,000. He gets two $10,000 raises.
The panel shows only IDs and names. Which raise changes the list?
[Run the example](docs/README.md#run-the-examples) to check your prediction.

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
qualify at the start. After [setup](docs/README.md#run-the-examples),
run `npm run demo` and open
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
