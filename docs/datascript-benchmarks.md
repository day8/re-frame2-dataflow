# Dataflow and DataScript in Chromium

Imagine an employee directory that lists engineers earning at least
$100,000. One engineer gets a raise. How long does it take to update
the database and get the new list of IDs?

With 16,384 employees, applying the raise and running the query took
**1.90 ms in Dataflow and 8.25 ms in DataScript**. If Dataflow already
maintained the list, the edit and read took **0.040 ms**. Building that
view cost **40.7 ms** up front.

The advantage depends on the work. Fetching one employee saved about
two microseconds. [Counting high earners by department](#why-a-filter-changes-the-result)
took 0.24 ms in Dataflow and 32.7 ms in DataScript. These are local
measurements of a prototype. Use the [compatibility guide](datascript.md)
to check which parts of your application can run on both libraries.

For repeated inserts, multi-column queries, batch pulls and graph updates,
see [Finding performance bottlenecks](datascript-workloads.md). It includes
cases where DataScript is faster and shows how to compare builds.

## Run the comparison

From the repository root with [Node and a JDK](README.md#run-the-examples),
run the following commands. The first build downloads DataScript 1.8.1
for this benchmark.

```sh
npm ci
npx playwright install chromium
npm run bench:datascript -- --suite employees
```

The command compiles both ClojureScript APIs into one optimised build.
It checks the answers, prints a table for each size and saves all timed
samples in `out/datascript/browser-16384.json` and
`out/datascript/browser-4096.json`. A ratio above 1 means Dataflow took
less time. A dash means only Dataflow ran that operation.

Omit `-- --suite employees` to run all four suites. For the correctness
checks alone, use `npm run test:datascript`. CI checks answers and leaves
the timing comparisons to a local run.

The benchmark has its own build configuration. If the compiler prints
`shadow-cljs not installed in project` before compiling, it is looking in
the benchmark subdirectory. The command uses the installation at the
repository root.

[Queries and timing code](../bench/datascript/src/comparison/browser.cljs) ·
[Browser runner](../bench/datascript/run.mjs) ·
[Build configuration](../bench/datascript/shadow-cljs.edn) ·
[Recorded page medians](../bench/datascript/2026-12-26.csv)

## Fresh queries and transactions

The main dataset contains 16,384 employees and 32,768 facts. Each
employee has a department and an integer salary. One in four works in
Engineering. Both databases have a reverse index on department. Neither
has one on salary. Each row below starts without a materialised view.

| Operation | Dataflow | DataScript |
| --- | ---: | ---: |
| Load all employee maps into an empty database | 57.2 ms | 351.8 ms |
| Find the 3,275 people earning at least $140,000 | 1.55 ms | 10.4 ms |
| Find all 4,096 engineers | 1.70 ms | 2.45 ms |
| Find the 2,457 engineers earning at least $100,000 | 1.65 ms | 7.75 ms |
| Apply one raise and run that query again | 1.90 ms | 8.25 ms |
| Apply the raise alone | 14.84 µs | 17.19 µs |
| Fetch one employee by ID with `pull` | 2.44 µs | 4.88 µs |

The last two rows are in microseconds. An edit alone takes about 1% of
the time Dataflow spends on an edit and a fresh query. At 4,096 employees
the edit and fresh query took 0.70 ms in Dataflow and 2.50 ms in DataScript.

### The code behind the raise

The following excerpts use `d` for Dataflow and `ds` for DataScript.
Both start with the same vector of maps. Employee 1 earns $67,919.

```clojure
(require '[re-frame2.dataflow :as d])
(require '[datascript.core :as ds])

(defn person [id]
  {:db/id id
   :dept (if (= 1 (mod id 4)) "Eng" "Sales")
   :pay (+ 60000 (mod (* id 7919) 100000))})

(def rows (mapv person (range 1 16385)))
(def db (d/db-with (d/empty-db {:dept {:type :string :index? true}
                                :pay  {:type :int}}) rows))
(def ref-db (ds/db-with (ds/empty-db {:dept {:db/index true}}) rows))

(def eligible
  '[:find ?e
    :where [?e :dept "Eng"]
           [?e :pay ?p]
           [(>= ?p 100000)]])

(def edit [[:db/add 1 :pay 110000]])

(count (d/q eligible db))                          ;; => 2457
(count (d/q eligible (d/db-with db edit)))         ;; => 2458
(count (ds/q eligible (ds/db-with ref-db edit)))   ;; => 2458
```

The query returns IDs. Calling `count` consumes the answer in the timed
code. The harness compares the complete answers outside the timer.

## When a maintained view pays off

If the directory stays open, the application can keep the query active.
`d/materialise` computes the initial answer and records the state needed
to maintain it. The next `d/db-with` updates that state.

```clojure
(def live (d/materialise db :eligible eligible))
(def updated (d/db-with live edit))

(count (d/view updated :eligible))                  ;; => 2458
(= (d/view updated :eligible)
   (ds/q eligible (ds/db-with ref-db edit)))       ;; => true
```

| Work paid for by Dataflow | 4,096 employees | 16,384 employees |
| --- | ---: | ---: |
| Build the view once | 10.8 ms | 40.7 ms |
| Apply a raise and read the existing view | 0.031 ms | 0.040 ms |
| Apply a raise and run a fresh query | 0.70 ms | 1.90 ms |

At the larger size, each edit and read saves about 1.86 ms compared
with rerunning Dataflow's query. At that rate it would take **about 22
edits and reads** to recover the initial 40.7 ms. This is an estimate.
The benchmark repeats one edit from the same parent snapshot. A series
of edits that moves whole teams could cost much more.

The roughly 207× difference compares two strategies for handling one
raise. Dataflow updates a view that already exists. DataScript runs
the query again. Neither timing includes the initial view build,
rendering or subscription management.
See [how a re-frame2 subscription releases the view](re-frame2.md).

## Why a filter changes the result

Consider two questions. How many employees work in each department?
How many of them earn at least $100,000? Both return just two counts.

```clojure
(def grouped
  '[:find ?dept (count ?e)
    :where [?e :dept ?dept]])

(def filtered
  '[:find ?dept (count ?e)
    :where [?e :dept ?dept]
           [?e :pay ?p]
           [(>= ?p 100000)]])

(d/q grouped db)                    ;; => #{["Eng" 4096] ["Sales" 12288]}
(d/q filtered db)                   ;; => #{["Eng" 2457] ["Sales" 7372]}
(set (ds/q filtered ref-db))        ;; => #{["Eng" 2457] ["Sales" 7372]}
```

| Count over 16,384 employees | Dataflow | DataScript |
| --- | ---: | ---: |
| Everyone in each of two indexed departments | 0.041 ms | 37.5 ms |
| Earners of at least $100,000 in each department | 0.24 ms | 32.7 ms |
| Everyone in each of 16 unindexed teams | 0.225 ms | 40.9 ms |
| Everyone in each of 1,024 unindexed teams | 5.37 ms | 42.6 ms |

For the first query, Dataflow can read the size of each set of employee
IDs [directly from the department index](../src/re_frame2/dataflow/storage.cljs#L286-L293).
This is a particularly favourable case for Dataflow. The index cannot
tell us which employees earned enough.

For the second query, Dataflow scans salaries and keeps 9,829 qualifying
IDs in order. It walks those IDs alongside the department column and
[counts matching department codes](../src/re_frame2/dataflow/storage.cljs#L295-L323).
It only needs to look up a department name when combining block totals.
This works because each salary decides whether to include a person.
If a query needs the individual salaries for another join or a `:with`
clause, the [general evaluator](../src/re_frame2/dataflow/query.cljs#L270-L277)
keeps those values. See [counting a selection](design.md#counting-a-selection-by-department).

The last two rows use separate datasets with one team attribute per
person and equally sized teams. Without an index, Dataflow counts values
in the [column blocks](storage.md#two-kinds-of-string-column). The cost
of returning 1,024 separate counts is visible even at the same row count.

## How the timings were collected

* **Environment.** 26 December 2026, Windows, Intel Core Ultra 9 275HX,
  headless Chromium 147.0.7727.15, DataScript 1.8.1 and Dataflow
  [7f4bdbc](https://github.com/day8/re-frame2-dataflow/tree/7f4bdbc).
  Optional WebAssembly SIMD was off. The [Node benchmark](measurements.md#when-to-materialise)
  uses DataScript's JavaScript API and has separate timings.
* **Sampling.** Each size ran on three fresh pages. Each page used five
  warmups and 21 timed samples per operation, except for loads, which
  used two warmups and seven samples. The libraries took turns going
  first. Short operations ran in batches. Each sample is elapsed time
  divided by calls. The tables give the median of the three page medians.
  Ratios use the unrounded times.
* **Boundaries.** Loading includes one transaction from prebuilt maps
  into an empty database. Fresh query times include producing and counting
  the returned tuples. No input parsing, network, UI work or database
  serialisation is timed. The results cover these datasets and clause
  orders. Run your own queries before budgeting for a screen.
