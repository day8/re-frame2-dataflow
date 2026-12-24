# Dataflow and DataScript in Chromium

Imagine an employee directory that lists engineers earning at least
$100,000. One engineer gets a raise. How long does it take to update
the database and get the new list of IDs?

With 16,384 employees, applying the raise and running the query took
**2.15 ms in Dataflow and 4.70 ms in DataScript**. If Dataflow already
maintained the list, the edit and read took **0.020 ms**. Building that
view cost **26.1 ms** up front.

The query matters. DataScript was quicker at fetching one employee and
**2.7× faster** at [counting high earners by department](#why-a-filter-changes-the-result).
These are local measurements of a prototype. Use the [compatibility
guide](datascript.md) to check which parts of your application can run
on both libraries.

## Run the comparison

From the repository root with [Node and a JDK](README.md#run-the-examples),
run the following commands. The first build downloads DataScript 1.8.1
for this benchmark.

```sh
npm ci
npx playwright install chromium
npm run bench:datascript
```

The command compiles both ClojureScript APIs into one optimised build.
It checks the answers, prints a table for each size and saves all timed
samples in `out/datascript/browser-16384.json` and
`out/datascript/browser-4096.json`. A ratio above 1 means Dataflow took
less time. A dash means only Dataflow ran that operation.

The benchmark has its own build configuration. If the compiler prints
`shadow-cljs not installed in project` before compiling, it is looking in
the benchmark subdirectory. The command uses the installation at the
repository root.

[Queries and timing code](../bench/datascript/src/comparison/browser.cljs) ·
[Browser runner](../bench/datascript/run.mjs) ·
[Build configuration](../bench/datascript/shadow-cljs.edn) ·
[Recorded page medians](../bench/datascript/2026-12-25.csv)

## Fresh queries and transactions

The main dataset contains 16,384 employees and 32,768 facts. Each
employee has a department and an integer salary. One in four works in
Engineering. Both databases have a reverse index on department. Neither
has one on salary. Each row below starts without a materialised view.

| Operation | Dataflow | DataScript |
| --- | ---: | ---: |
| Load all employee maps into an empty database | 39.0 ms | 214.1 ms |
| Find the 3,275 people earning at least $140,000 | 1.25 ms | 5.85 ms |
| Find all 4,096 engineers | 1.10 ms | 1.40 ms |
| Find the 2,457 engineers earning at least $100,000 | 2.00 ms | 4.30 ms |
| Apply one raise and run that query again | 2.15 ms | 4.70 ms |
| Apply the raise alone | 10.9 µs | 10.2 µs |
| Fetch one employee by ID with `pull` | 3.22 µs | 2.64 µs |

The last two rows are in microseconds. At this scale, the absolute
difference is under a microsecond. At 4,096 employees the edit and
fresh query took 0.70 ms and 1.45 ms respectively.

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
| Build the view once | 6.80 ms | 26.1 ms |
| Apply a raise and read the existing view | 0.021 ms | 0.020 ms |
| Apply a raise and run a fresh query | 0.70 ms | 2.15 ms |

At the larger size, each edit and read saves about 2.13 ms compared
with rerunning Dataflow's query. At that rate it would take **about 13
edits and reads** to recover the initial 26.1 ms. This is an estimate.
The benchmark repeats one edit from the same parent snapshot. A series
of edits that moves whole teams could cost much more.

The roughly 240× difference compares two strategies for handling one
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
| Everyone in each of two indexed departments | 0.027 ms | 21.3 ms |
| Earners of at least $100,000 in each department | 65.6 ms | 24.3 ms |
| Everyone in each of 16 unindexed teams | 0.125 ms | 24.6 ms |
| Everyone in each of 1,024 unindexed teams | 3.50 ms | 26.2 ms |

For the first query, Dataflow can read the size of each set of employee
IDs [directly from the department index](../src/re_frame2/dataflow/storage.cljs#L257-L264).
This is a particularly favourable case for Dataflow, with a roughly 800×
difference in the measured times.
The index cannot tell us which employees earned enough. With a salary
condition, Dataflow uses its [general query path](../src/re_frame2/dataflow/query.cljs#L270-L303)
and [groups distinct bindings](../src/re_frame2/dataflow/project.cljs#L98-L107).
DataScript wins on that query.

The last two rows use separate datasets with one team attribute per
person and equally sized teams. Without an index, Dataflow counts values
in the [column blocks](storage.md#two-kinds-of-string-column). The cost
of returning 1,024 separate counts is visible even at the same row count.

## How the timings were collected

* **Environment.** 25 December 2026, Windows, Intel Core Ultra 9 275HX,
  headless Chromium 147.0.7727.15, DataScript 1.8.1 and Dataflow
  [0659ed3](https://github.com/day8/re-frame2-dataflow/tree/0659ed3).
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
