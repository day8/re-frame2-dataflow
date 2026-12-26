# Dataflow vs DataScript

<!-- results:run -->

2026-12-26 · [Dataflow 76173dd](https://github.com/day8/re-frame2-dataflow/tree/76173dd2d70601ac9172b94ae934329b7df27eae) · DataScript 1.8.1 · Chromium 147.0.7727.15

<!-- /results:run -->

**Dataflow was faster on the fresh directory queries, grouped counts and
bulk loads in this run. DataScript handled individual inserts and removals
faster.** The biggest differences came from how much of the answer the
caller needed and whether it could reuse work from a previous query.

[Explore all results](https://day8.github.io/re-frame2-dataflow/compare/) ·
[Download the interactive comparison](https://github.com/day8/re-frame2-dataflow/raw/refs/heads/main/bench/datascript/comparison.html) ·
[Download the page medians (CSV)](https://github.com/day8/re-frame2-dataflow/raw/refs/heads/main/bench/datascript/results.csv) ·
[Compatibility and migration](datascript.md)

Use the explorer online or download the HTML to open offline. Choose a workload and
size, search by operation or show just the cases where DataScript was
quicker. The [HTML file](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/comparison.html) includes all
sizes, block-size controls and measurements unique to Dataflow.

<!-- results:overview -->

Of 84 paired cases, Dataflow had the lower median in **71**, DataScript in **12**, and 1 tied. Another 16 measured Dataflow alone.

<!-- /results:overview -->

These are local measurements of a prototype. The tally gives every case
equal weight, including related queries at different sizes. A small timing
difference can reflect noise. Use the rows that match your application.

**Reading the tables.** Lower time wins. A 2× ratio means the quicker
operation took half as long. A dash means only Dataflow was measured.
One millisecond (ms) is 1,000 microseconds (µs).

[Queries](#what-does-a-wider-answer-cost) ·
[Aggregates](#why-a-filter-changes-the-result) ·
[Writes](#how-much-does-each-transaction-cost) ·
[Live views](#when-a-maintained-view-pays-off) ·
[Graphs](#graph-reachability) ·
[Reproduce](#run-the-comparison)

## What does a wider answer cost?

Suppose a screen shows how many people earn over $50,000. The user
expands the number to see the people, then asks to see each salary.
These queries select the same 9,994 people out of 20,000. Neither library
has a reverse index on these fields.

<!-- results:salary -->

| Operation | Results | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: | ---: |
| Count salaries above $50,000 | 1 | 0.225 ms | 25.5 ms | Dataflow 113× |
| Return IDs with salaries above $50,000 | 9,994 | 4.7 ms | 19.9 ms | Dataflow 4.23× |
| Return IDs and salaries above $50,000 | 9,994 | 9.3 ms | 21.3 ms | Dataflow 2.29× |
| Return IDs and salaries using a supplied threshold | 9,994 | 8.8 ms | 18.7 ms | Dataflow 2.12× |

<!-- /results:salary -->

Counting can finish in the salary column. Returning IDs requires building
9,994 result tuples. Including salaries gives each tuple another field.
The last row supplies the same threshold through `:in`.

### Filtering and projecting several fields

The [people fixture](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/fixtures.cljs)
gives each person a name, surname, age, sex, salary and zero or more aliases.
Every row below runs a fresh query on that 20,000-person database.

<!-- results:people -->

| Operation | Results | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: | ---: |
| Find IDs for people named Ivan | 2,500 | 1.7 ms | 5.8 ms | Dataflow 3.41× |
| Return IDs and ages for people named Ivan | 2,500 | 3.2 ms | 13.9 ms | Dataflow 4.34× |
| Return IDs and ages for men named Ivan | 1,249 | 2.3 ms | 20 ms | Dataflow 8.7× |
| Return IDs, surnames and ages for men named Ivan | 1,249 | 2.8 ms | 27.3 ms | Dataflow 9.75× |
| Return the same answer with both filters first | 1,249 | 2.8 ms | 24.6 ms | Dataflow 8.79× |
| Find aliases by name and age, no hits | 0 | 0.25 ms | 3.525 ms | Dataflow 14.1× |
| Find aliases by name and age, with hits | 102 | 1.9 ms | 35.2 ms | Dataflow 18.5× |

<!-- /results:people -->

Here is the three-field query with both filters first. The benchmark
also tries reading surname and age before filtering by sex. Both orders
must produce exactly the same set of tuples.

```clojure
[:find ?e ?last ?age
 :where [?e :name "Ivan"] [?e :sex :male]
        [?e :last-name ?last] [?e :age ?age]]
```

Dataflow can check the two independent filters before reading surnames
and ages because each person has at most one of each. A person may have
multiple aliases, so that query takes a [different path](https://github.com/day8/re-frame2-dataflow/blob/main/DESIGN.md#returning-several-fields).
The two alias cases differ only in the name supplied. Testing a name that
exists matters because a miss can avoid constructing the result entirely.

### What about joins?

The timings above tell you about filtering people and returning fields from
the same person. They don't predict how long a general join will take.
Consider two questions about a staff directory.

* **Who manages this employee?** Once you have the manager's entity ID,
  you can look up that person's name by ID.
* **Who reports to these managers?** Suppose each employee has an
  unindexed integer `:manager-code`. If one manager reaches this join,
  Dataflow can scan the column for that code. With several managers it
  can build a temporary lookup for the entire column, even when few
  people match. A `:ref` attribute already has a reverse index.

The [general evaluator](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/query.cljs)
can also produce many intermediate matches before returning a small result.
Measure the full query. Put selective clauses early and compare a
[reverse index on the relevant attribute](reverse-indexes.md) if the
same value lookup recurs. For a fixed query that stays on screen,
include the [cost of building and updating a view](#when-a-maintained-view-pays-off).
The tables here do not time the manager example.

### Fetching a page of records

When the application already has the IDs, `pull-many` fetches names, ages
and salaries in caller order. Compare a 40-row viewport with a larger export
from the same 20,000 people.

<!-- results:pulls -->

| Operation | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: |
| Fetch 40 consecutive IDs | 0.03125 ms | 0.1125 ms | Dataflow 3.6× |
| Fetch 40 scattered IDs | 0.06875 ms | 0.1125 ms | Dataflow 1.64× |
| Fetch 1,024 consecutive IDs | 0.4 ms | 2.6 ms | Dataflow 6.5× |
| Fetch 1,024 scattered IDs | 0.6 ms | 4.1 ms | Dataflow 6.83× |

<!-- /results:pulls -->

## Fresh queries and transactions

A second fixture has 16,384 employees and two facts per employee. One in
four works in Engineering. Both databases index department and leave salary
unindexed. The screen lists engineers earning at least $100,000. Employee 1
gets a raise from $67,919 to $110,000, so the list grows by one.

<!-- results:employees -->

| Operation | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: |
| Load employees in a single transaction | 64.7 ms | 414.4 ms | Dataflow 6.4× |
| Fetch one complete employee by ID | 2.051 µs | 3.906 µs | Dataflow 1.9× |
| Change one value | 14.06 µs | 14.84 µs | Dataflow 1.06× |
| Find all engineers by indexed department | 1.45 ms | 2.25 ms | Dataflow 1.55× |
| Find employees earning at least $140,000 | 1.55 ms | 10.55 ms | Dataflow 6.81× |
| Find engineers earning at least $100,000 | 1.9 ms | 9.4 ms | Dataflow 4.95× |
| Give one raise, then find eligible engineers | 2.25 ms | 10.1 ms | Dataflow 4.49× |

<!-- /results:employees -->

### The code behind the raise

Run these blocks in order with both libraries available. The
[benchmark build](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/shadow-cljs.edn) supplies the two
ClojureScript namespaces. The [runnable fixture](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/browser.cljs)
uses the same inputs.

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

The query returns actual IDs. Calling `count` consumes the result in the
timer. The harness compares the complete answers separately.

## Why a filter changes the result

How many employees work in each department? How many of them earn at
least $100,000? Both queries return two numbers.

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

<!-- results:groups -->

| Operation | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: |
| Count employees in two indexed departments | 0.04375 ms | 34.8 ms | Dataflow 795× |
| Count people earning at least $100,000 by department | 0.35 ms | 47.9 ms | Dataflow 137× |
| Count employees in 16 teams without an index | 0.2375 ms | 48.3 ms | Dataflow 203× |
| Count employees in 1,024 teams without an index | 6.033 ms | 58.4 ms | Dataflow 9.68× |

<!-- /results:groups -->

Dataflow can read the first answer from the sizes of two sets in the
department index. That index says nothing about salary. The filtered query
has to test salaries and [count the matching department codes](https://github.com/day8/re-frame2-dataflow/blob/main/DESIGN.md#counting-a-selection-by-department).
The last two rows use separate databases of the same size with one team
attribute per employee. Every team has the same number of members.
They show how the number of groups affects the work of building a result.

## How much does each transaction cost?

The [write fixture](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/workloads.cljs)
adds five facts per person, in a fixed order. Each of the first four rows
builds the same database of 1,024 people. Each of the last three starts
with that database and removes every odd ID. Times cover **all transactions
in the row**. The interactive comparison also has the 128-person run.

<!-- results:writes -->

| Operation | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: |
| Add people, one transaction per fact | 88.1 ms | 51.9 ms | DataScript 1.7× |
| Add people, one transaction per person | 71.4 ms | 43.4 ms | DataScript 1.65× |
| Add people, 64 per transaction | 52.9 ms | 37.3 ms | DataScript 1.42× |
| Add people in one transaction | 6.9 ms | 38.6 ms | Dataflow 5.59× |
| Remove odd IDs individually in order | 76.6 ms | 24.4 ms | DataScript 3.14× |
| Remove odd IDs individually in scattered order | 58.3 ms | 18.7 ms | DataScript 3.12× |
| Remove odd IDs in one transaction | 15.3 ms | 15.7 ms | Dataflow 1.03× |

<!-- /results:writes -->

DataScript was faster at individual inserts and removals. Dataflow had
the shortest bulk load. Its [initial loader](values.md#load-an-initial-batch)
can pack the columns directly from staged additions. These timings cover
a vector loaded before any queries are active. With separate
commits, each child snapshot must preserve its parent. Changing several
fields together also lets the [entity directory](storage.md#how-the-directory-stores-fields)
publish a single final set of fields per person. Batch only when readers
can wait for the whole transaction.

### Does a smaller block help?

These Dataflow controls change only the target block size. The same
1,024 people are added, or half of them removed.

<!-- results:blocks -->

| One transaction per person | 512 rows per block | 64 rows per block |
| --- | ---: | ---: |
| Add people, one transaction per person | 71.4 ms | 47.2 ms |
| Remove odd IDs individually in scattered order | 58.3 ms | 33.5 ms |

<!-- /results:blocks -->

A smaller block can reduce copying during an edit. It can also mean
visiting more blocks during a scan. Measure both workloads before choosing
a block size.

## When a maintained view pays off

Return to the engineers' salary example. If the screen stays open,
`d/materialise` computes the initial answer and retains enough information
to update it when facts change.

```clojure
(def live (d/materialise db :eligible eligible))
(def updated (d/db-with live edit))

(count (d/view updated :eligible))                  ;; => 2458
(= (d/view updated :eligible)
   (ds/q eligible (ds/db-with ref-db edit)))       ;; => true
```

The following table compares two **Dataflow** strategies. The first
row is a one-time setup cost. Each of the other rows includes the edit.

<!-- results:views -->

| Operation | 4,096 employees | 16,384 employees |
| --- | ---: | ---: |
| Create the eligible engineers view | 13.1 ms | 33.9 ms |
| Give one raise and read the maintained result | 0.04219 ms | 0.03281 ms |
| Give one raise, then find eligible engineers | 0.85 ms | 2.25 ms |

<!-- /results:views -->

<!-- results:payoff -->

At 16,384 employees, the view costs 33.9 ms to build. Each edit and read costs 0.03281 ms versus 2.25 ms for a fresh Dataflow query. At that rate, **16 edits and reads** would recover the build cost.

<!-- /results:payoff -->

This estimate divides setup time by the saving on each edit. Each sample
starts at the same parent snapshot. Moving an entire department could
change many more rows. Rendering and subscription setup are outside the
timer. See [how re-frame2 releases a view](re-frame2.md).

### Editing a wider result

In the 20,000-person fixture one edit removes a person from the three-field
answer. Each row is a separate measurement. The last row times the entire
edit and read together.

<!-- results:peopleViews -->

| Operation | Dataflow | DataScript | Lower time |
| --- | ---: | ---: | ---: |
| Change one value | 17.97 µs | 23.44 µs | Dataflow 1.3× |
| Edit and run the three-field query again | 2.3 ms | 23.3 ms | Dataflow 10.1× |
| Build the three-field result as a view | 52 ms | — | — |
| Apply one edit with that view active | 32.81 µs | — | — |
| Read the existing view and its result count | 0.2502 µs | — | — |
| Edit and read the maintained three-field result | 23.44 µs | — | — |

<!-- /results:peopleViews -->

The read accesses a persistent set and counts its tuples. Rendering all
1,248 remaining rows would add work. Compare the fresh-query row across
libraries to isolate fresh execution. Compare the final row with the
fresh-query row to assess the benefit of paying for a view up front.

## Graph reachability

Which pairs of vertices are connected by one or more edges? Dataflow
builds a [maintained closure](recursion.md) and DataScript evaluates a
recursive rule. In the last column Dataflow updates its existing closure
after cutting an edge, while DataScript applies the same edit and reruns
the rule. **Each time pair lists Dataflow / DataScript.**

<!-- results:graphs -->

| Shape | Pairs | Build | Pairs after cut | Cut and answer |
| --- | ---: | ---: | ---: | ---: |
| Tree of depth 3, 3 children | 102 | 0.9 ms / 2.4 ms | 89 | 0.25 ms / 2 ms |
| Tree of depth 5, 3 children | 1,641 | 9 ms / 9.6 ms | 1,520 | 1.287 ms / 8.9 ms |
| Tree of depth 7, 3 children | 21,324 | 174.1 ms / 141.6 ms | 20,231 | 14.75 ms / 130.5 ms |
| Tree of depth 4, 6 children | 5,910 | 50.7 ms / 37.4 ms | 5,651 | 6.513 ms / 35.4 ms |
| 3 chains of 10 edges | 165 | 1.3 ms / 7.4 ms | 155 | 0.275 ms / 7.8 ms |
| 3 chains of 30 edges | 1,395 | 11.1 ms / 53.3 ms | 1,365 | 0.625 ms / 48.9 ms |
| 5 chains of 30 edges | 2,325 | 16.8 ms / 56.8 ms | 2,295 | 0.5625 ms / 51.9 ms |

<!-- /results:graphs -->

DataScript built some wide trees faster. The cut always starts at a root,
so only one starting vertex needs its reachable set recomputed. Removing
an edge with many ancestors could change the balance substantially.

## Run the comparison

Install [Node and a JDK](start.md#run-the-examples). From the repository
root, run the following commands. The first compilation fetches DataScript.

```sh
npm ci
npx playwright install chromium
npm run test:datascript
npm run bench:datascript
```

The test command checks answers without timing them. The benchmark command
runs all four suites in one optimised browser build. For a shorter run,
use `npm run bench:datascript -- --suite people`. The other choices are
`employees`, `writes` and `graphs`. If the compiler says that
`shadow-cljs` is missing in the benchmark subdirectory, the command uses
the installation in the repository root.

The [runner](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/run.mjs) saves samples and work counters
as JSON under `out/datascript/`. It writes page medians to `all.csv` or
the selected suite's CSV. Repeat runs replace those local outputs.

### Compare two builds

Save the first compiled script. In PowerShell use
`Copy-Item out/datascript/main.js out/before.js`. In a POSIX shell use
`cp out/datascript/main.js out/before.js`. Keep the harness, fixtures
and dependencies identical. Change the implementation and run

```sh
npm run bench:datascript -- --suite people --baseline out/before.js
```

The runner alternates builds on fresh pages. A positive Dataflow change
in milliseconds means the new build took longer. Compare the difference
with the spread of page medians and repeat close results.

### Refresh the published numbers

To record a new comparison, start with committed library and benchmark
sources and run `npm run bench:datascript -- --record`. This runs every
suite and updates the [CSV](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/results.csv),
[run details](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/results.json), tables and interactive
file together. Review the interpretation of the results before committing.
The command makes local edits and leaves publication to the maintainer.

To regenerate from the recorded CSV without timing anything, run
`npm run docs:datascript`. Edit the prose outside the marked results
sections. CI runs `npm run docs:datascript -- --check` to catch drift.
It also checks [answer compatibility](datascript.md#what-we-actually-check).
Elapsed time never gates a merge.

## How the timings were collected

<!-- results:machine -->

Windows · Intel Core Ultra 9 275HX · Node v26.13.0 · headless Chromium 147.0.7727.15

<!-- /results:machine -->

* Both libraries run in the same optimised ClojureScript build. Optional
  WebAssembly SIMD was off. The [Node benchmark](measurements.md#when-to-materialise)
  uses DataScript's JavaScript API separately.
* The [timing loop](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/timing.cljs)
  alternates which library runs first. Short calls run in batches. Each
  size uses three fresh pages. Each page uses five warmups and 21 samples,
  or two warmups and seven samples for employee loads, writes, three-field
  view builds and graphs. The tables use the median of the three page
  medians. Ratios use those times before display rounding.
* The [workloads](https://github.com/day8/re-frame2-dataflow/blob/main/bench/datascript/src/comparison/workloads.cljs)
  adapt [DataScript's own benchmarks](https://github.com/tonsky/datascript/blob/1.8.1/bench/datascript/bench/datascript.cljc).
  Explicit positive IDs identify the same people across transactions.
  The page pulls and block-size controls are specific to this comparison.
* The harness checks full results outside the timers. The write cases
  compare all final facts against the expected set. The [branching history](datascript.md#what-we-actually-check)
  checks intermediate states. The measurements exclude input construction,
  network traffic, serialisation and UI work.
