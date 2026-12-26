# Measurements and bundle size

Use the measurements for the kind of work your application does. A search
box runs fresh queries with changing inputs. A dashboard often keeps one
query active across many edits. Those two workloads pay for different things.

| Question | Where to look |
| --- | --- |
| How does Dataflow compare with DataScript? | [Same queries in Chromium, with code and timings](datascript-benchmarks.md) |
| How quickly can I populate a database? | [Initial load](#loading-facts) |
| How much does it cost to count matches or display a page? | [Counts and page reads](#counts-and-page-reads) |
| How does the shape of my data affect a scan? | [String searches](#string-searches), [counts](#counting-by-value) and [integer scans](#integer-scans) |
| Should I maintain a query? | [One edit and a read](#when-to-materialise) and [bulk edits](#editing-a-batch) |
| Should I declare a reverse index? | [Index costs at four sizes](reverse-indexes.md) and [live subscriptions](#sharing-live-indexes) |
| What does the client retain or download? | [Directory and columns](#directory-and-columns), [undo history](#memory-for-undo) and [bundle size](#browser-bundle-size) |
| How can I check the answers? | [Automated checks](#check-the-answers) and [longer histories](#repeat-a-longer-branching-history) |

## Run the benchmarks

Start at the repository root with Node and a JDK as described in
[setup](start.md#run-the-examples).

```sh
npm ci
npx playwright install chromium
npm run bench:browser
node scripts/bench-browser.mjs --consumers
npm run bench:storage
npm run bench
node out/bench.js 16384
```

The browser command builds and runs the [Chromium benchmark](https://github.com/day8/re-frame2-dataflow/blob/main/bench/perf.cljs).
The next command checks fresh counts and page reads in that build.
`npm run bench` compiles the [Node benchmark](https://github.com/day8/re-frame2-dataflow/blob/main/bench/bench.cljs) and
runs it with 4,096 people. The last command runs it with 16,384.
For the [DataScript comparison](datascript-benchmarks.md), run
`npm run bench:datascript`. It checks the complete answers from both
ClojureScript libraries in Chromium and saves the individual samples.
Use [one workload or a saved build](datascript-benchmarks.md#compare-two-builds)
to investigate a specific change.
Run `npm run bench:indexes` to [compare the same queries with and without a
reverse index](reverse-indexes.md). This uses a separate page for each setting.
The [subscription](#sharing-live-indexes) and [size](#browser-bundle-size)
commands also need the re-frame2 sources.

**Measurement conditions.** Unless otherwise indicated, the Chromium
benchmarks use [3a47b4e](https://github.com/day8/re-frame2-dataflow/tree/3a47b4e).
The app and playground sizes use
[65e845b](https://github.com/day8/re-frame2-dataflow/tree/65e845b).
The Node and subscription timings use
[e40ae37](https://github.com/day8/re-frame2-dataflow/tree/e40ae37).
All runs used Windows on 25 December 2026, Intel Core Ultra 9 275HX, Chromium
147.0.7727.15 and Node 26.13.0. Timings are in milliseconds. Each
benchmark uses synthetic data and checks its answers outside the timer.
The timings exclude rendering. Run a representative workload on your
target devices to account for data distribution, browser scheduling,
compilation and garbage collection.

## Counts and page reads

The [consumer fixture](https://github.com/day8/re-frame2-dataflow/blob/main/bench/perf.cljs) creates 65,536 employees, 16 team
labels and 64 departments. Each employee has one department reference.
A fresh query includes compilation and result construction. The salary
test is at least 110,000. Every run checks the returned counts or records.

| Fresh count | JavaScript | SIMD enabled |
|---|---:|---:|
| Salary test | 0.55 ms | 0.225 ms |
| Salary test with no matches | 0.525 ms | 0.2 ms |
| Salary test and membership in one team | 0.512 ms | 0.275 ms |
| Matching employees in each team | 1.313 ms | 1 ms |

Counting employees with both a team and a salary took **0.0625 ms**.
The database already knows how many entities have that combination
of fields. Counting employees in one region took **0.0625 ms**.
The [department-first query](aggregates.md#count-through-a-reference)
can add the sizes of 16 disjoint reverse-index entries.

| Pull salary and team for supplied IDs | Adjacent IDs | Scattered IDs |
|---|---:|---:|
| 40 records | 0.025 ms | 0.0453 ms |
| 4,096 records | 2.1 ms | 4.1 ms |

[Batch pull](values.md#pull-a-page-of-results) includes creating the vector
of maps. The caller has already selected the IDs. A short scattered
request uses direct lookups. For the larger scattered request, the library
sorts a permutation and writes results in the caller's original order.

These are medians of five fresh page medians in Chromium, with four
warmups and 15 samples per page. The timings are for
[f58556d](https://github.com/day8/re-frame2-dataflow/tree/f58556d).
Run `node scripts/bench-browser.mjs --consumers` after
`npm run bench:browser` to check one page. Pass another compatible
compiled module path as an extra argument to run five alternating pairs.

## Loading facts

The Chromium benchmark loads 4,096 people with a team name, a unique
profile path and an integer salary. Each sample starts with an empty
database and one transaction containing the same 12,288 facts.

| Input to `d/db-with` | Median |
| --- | ---: |
| 12,288 `:db/add` operations | 13.6 ms |
| 4,096 entity maps | 16.5 ms |

This includes validation, staging, packing the columns and publishing the
snapshot. Input parsing, constructing the transaction and declaring the
schema happen outside the timer. No index, view or live reader needs
maintenance here. Appending to populated tables is a different workload.
See [how to load a batch](values.md#load-an-initial-batch).

**Chromium sampling.** The browser benchmark uses four warmups and 15 timed
samples per operation per page. The reported timings are medians of
five page medians from the current build in a paired run. For short
queries the benchmark divides the sample time by the number of calls,
16 for string searches and four for a single-team count. Treat small
differences near the timer resolution with caution.

## String searches

The read and edit benchmarks use 16,384 people, 16 equally frequent
team labels and 16,384 unique profile paths. Neither string attribute
has a declared reverse index.

| Fresh query | IDs returned | Chromium median |
| --- | ---: | ---: |
| Exact team label | 1,024 | 0.65 ms |
| Team prefix `"team/0"` | 1,024 | 0.64 ms |
| Absent substring in team labels | 0 | 0.09 ms |
| Exact profile path | 1 | 0.10 ms |
| Profile prefix `"profile/7000"` | 1 | 0.84 ms |
| Absent profile path | 0 | 0.08 ms |

A team prefix tests just 16 strings per block. If no spelling matches,
the scan can skip the codes. A profile prefix tests every path, even
when it returns only one ID. Use equality when you know the full path.
Read [how the two string layouts work](storage.md#two-kinds-of-string-column).

## Counting by value

| Operation on 16,384 people | Chromium median |
| --- | ---: |
| Count the members of one team | 0.2 ms |
| Count people in each of 16 teams | 0.4 ms |
| Build a materialised view of the 16 counts | 0.3 ms |

Each of 32 blocks contains all 16 labels. The grouped view counts 16,384
byte codes and combines 512 block totals by label. It keeps 16 counts of
1,024 each. This works because each entity and team pair is unique.
Joins can produce several matches per person. See [aggregate semantics](aggregates.md)
for when a query needs to track distinct contributions.

The [DataScript comparison](datascript-benchmarks.md#why-a-filter-changes-the-result)
shows what changes when you count only employees earning at least
$100,000 in each department. The two benchmarks use different datasets
and sampling methods.

## Editing a batch

A maintained query selects IDs from one team with salaries of at least
100,000. Building that view takes **10.6 ms** in Chromium. Each timing
below covers all 128 edits, including publishing snapshots and keeping
the view current. The edits touch all 32 blocks.

| Attribute changed | One transaction | 128 separate transactions |
| --- | ---: | ---: |
| Team | 2.4 ms | 2.9 ms |
| Salary | 1.3 ms | 2.8 ms |
| Profile path | 1.8 ms | 2.3 ms |

Team and salary edits can affect the answer. Profile paths are independent
of this view. The benchmark checks every edited value, the unchanged
parent snapshot and agreement with a fresh query. Both transaction
patterns produce the same final facts here. Choose a single batch when
the changes belong together. Use separate transactions when readers
need each intermediate state.

## Directory and columns

How much does it cost to remember which fields each person has? For
32,768 entities with four combinations of fields, Chromium retained
about **0.64 MiB for the database**, including the integer columns.
The [directory](storage.md#how-the-directory-stores-fields) uses one
byte per ID for the codes in a filled page with four field sets. Pages,
codebooks, the columns themselves and the rest of the database add to that.

| Fields per entity | Facts | Field sets | EV buffers | Retained | Load | 64 edits | Extra for history |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Same two | 65,536 | 1 | 256 KiB | 0.39 MiB | 104.3 ms | 4.6 ms | 490 KiB |
| Four combinations of one to four | 81,920 | 4 | 416 KiB | 0.64 MiB | 117.3 ms | 4.6 ms | 482 KiB |
| Same ten | 327,680 | 1 | 1,280 KiB | 1.50 MiB | 423.6 ms | 4.0 ms | 499 KiB |
| Varying subsets of ten | 164,006 | 1,023 | 961 KiB | 1.56 MiB | 241.0 ms | 9.0 ms | 570 KiB |
| Same two, IDs 1,024 apart | 65,536 | 1 | 512 KiB | 3.98 MiB | 158.0 ms | 4.8 ms | 558 KiB |

The first four cases use consecutive entity IDs. Some columns omit
entities and need explicit offsets. The last case uses a sparse directory.
Adding 4,096 widely spaced IDs to the first case retained about 440 KiB
more. The cost of sparse extensions differs from the cost of loading a
sparse database from scratch.

The [storage fixture](https://github.com/day8/re-frame2-dataflow/blob/main/bench/compact.cljs) changes one field on each of
64 entities in 64 separate transactions. It keeps the parent and all 64
children for the history measurement. Every initial pull is checked. The
fixture checks the edited entities in old and new versions and compares
the final snapshot with one batch. It also measures that batch, changes
to nearby IDs and a mix of additions and value replacements separately.

Run `npm run bench:storage`. The [runner](https://github.com/day8/re-frame2-dataflow/blob/main/scripts/bench-storage.mjs)
uses three fresh pages per case. The [recorded page results](https://github.com/day8/re-frame2-dataflow/blob/main/bench/directory-d17a1c8.csv)
use headless Chromium 147.0.7727.15 on Windows, 26 December 2026.
Each edit timing is the median of 11 samples after three warmups, then
the median across pages. Load time is the median of three loads. After
a 2,048-entity warmup the runner requests garbage collection and measures
the difference in V8 heap and backing storage after loading, releasing
the input and requesting collection again. These are estimates of retained
memory. Peak loading memory and browser process overhead are excluded.

For a paired comparison, compile the same benchmark fixture against both
versions of the library. Save the first `out/compact/main.js` under a
different name and pass it to the second run with
`npm run bench:storage -- --baseline out/before.js`. The recorded baseline
uses the library at `adf50a8` with the fixture at `d17a1c8`. Both builds
use the same input. Build order alternates across passes. The map baseline
retained 3.91 MiB for the four-combination case. It used less extra
space for the 64 versions (457 KiB) and took 4.4 ms for the edits.
Extending the two-field database with sparse IDs took 208 KiB in the map
baseline. The initial saving on dense data comes with a cost for outliers.
Measure the number of old snapshots your application actually keeps.

## Memory for undo

How much data stays reachable if you keep every edit? The browser
benchmark counts shared buffers once with `d/retained-info`. Each row
covers only the edited attribute. The three histories retain respectively
one snapshot, the parent and its batch result, or the parent and all 128
individual results.

| Attribute | One snapshot, typed bytes | Two snapshots, typed bytes | 129 snapshots, typed bytes | String slots in 129 snapshots |
| --- | ---: | ---: | ---: | ---: |
| Team | 16,384 | 32,768 | 81,920 | 512 |
| Profile path | 0 | 0 | 0 | 81,920 |
| Salary | 65,536 | 131,072 | 327,680 | 0 |

The profile column illustrates why typed bytes alone can mislead.
The consecutive IDs need no buffer, and distinct strings need no code
buffer. Each rename still copies a block of string references.
The full history retains 81,920 such slots across distinct arrays.
The team blocks share their dictionaries because these moves preserve
the set of team labels.

These counts exclude the memory occupied by the text, JavaScript objects,
indexes and maintained query state. Use a heap profiler to measure the
whole application. See [storage layout](storage.md#layout) for the
scope of each counter.

## When to materialise

Use `d/q` for occasional reads. When an application reads the same answer
on every edit, try [a maintained view](queries.md#compose-views). The
choice depends on how often you read, how much work a change triggers
and how long the result needs to live.

In the Node benchmark, one in four people works in Engineering. A salary
edit moves one engineer across a threshold of 100,000. Each sample
starts from the same snapshot with a reverse index on department. The
maintained view is already built when timing starts.

| Operation | Samples | 4,096 median | 16,384 median | 16,384 p95 |
| --- | ---: | ---: | ---: | ---: |
| Apply the edit alone | 151 | 0.019 ms | 0.021 ms | 0.045 ms |
| Apply the edit and read the maintained view | 151 | 0.038 ms | 0.038 ms | 0.076 ms |
| Apply the edit and run a fresh query | 31 | 0.578 ms | 1.386 ms | 2.339 ms |

Both ways of reading return 614 IDs for the smaller dataset and 2,458
for the larger one. The benchmark checks the complete answers against
each other and DataScript JS 1.8.1, then counts the results in each timed
sample. For this table and the integer scans below, each size ran in
three separate Node processes. Each process used four warmups per row
and the stated sample count. The tables show the median of the three
medians and the median of the three 95th percentiles for the larger dataset.

Budget separately for building and retaining the view. One edit can
change thousands of answers in a join. A graph can have quadratically
many reachable pairs. Try your own distribution of edits and reads,
including the cost of rebuilding a view when reopening a screen.

## Integer scans

The Node benchmark also asks for IDs with a salary of at least 140,000.
This independent query scans a signed 32-bit column. Each row has four
warmups and 31 samples. Time includes constructing the result set.

| Scan | 4,096 median | 16,384 median | 16,384 p95 |
| --- | ---: | ---: | ---: |
| Scalar JavaScript | 0.308 ms | 0.889 ms | 1.678 ms |
| WebAssembly SIMD | 0.286 ms | 0.801 ms | 1.133 ms |

[SIMD is opt-in](simd.md). The scan copies values into Wasm memory and
compares four lanes at a time. The benchmark checks that both scans
return the same IDs. The SIMD row appears only when the module loads.
All other timings here use the default scalar setting.

## Sharing live indexes

With the [re-frame2 integration setup](re-frame2.md#try-it), run
`npm run bench:subscriptions`. The [benchmark](https://github.com/day8/re-frame2-dataflow/blob/main/integration/src/example/fanout.cljs)
loads 4,096 people across eight teams. Each subscription asks for the
IDs of people on a different team. A transaction moves 128 people, then
the application reads every active subscription.

| Reverse index | Subscriptions | Open and read | Transfer and read |
| --- | ---: | ---: | ---: |
| On demand | 1 | 11.31 ms | 2.21 ms |
| On demand | 8 | 26.16 ms | 4.20 ms |
| Declared with `:index? true` | 1 | 2.19 ms | 1.75 ms |
| Declared with `:index? true` | 8 | 18.87 ms | 3.76 ms |

With an on-demand index the first reader builds a lookup containing 4,096
row memberships. Eight plans [share that lookup](re-frame2.md#different-parameters-can-still-share-an-index)
and keep eight separate answers. Closing the last subscription releases
the temporary index. Declare the index if opening latency matters and you
can afford its load, memory and write costs even with no readers.

These are Node medians over 21 samples following five warmups. Each sample
uses a fresh frame and a preloaded database. Opening includes the first
read. Updates include synchronous dispatch and the next read. The timers
exclude loading the database, checking the results and closing subscriptions.
All teams still have 512 people, so the check verifies the actual IDs.

## Browser bundle size

In this [small re-frame2 app](https://github.com/day8/re-frame2-dataflow/tree/main/integration/src/size), the database
and a fresh query add **22,989 bytes gzipped** to a plain app using maps.
The database with a live query adds **24,965 bytes gzipped**.

Each build creates a frame, takes input from the DOM, dispatches edits
and displays the same qualifying employees. The table gives the total
JavaScript bytes under advanced optimisation, excluding source maps
and HTML. The compiler removes unused code, so the cost in your app
depends on the features it already uses and the entry points you call.

| Application | Raw | gzip 9 | Brotli 11 |
| --- | ---: | ---: | ---: |
| Plain re-frame2 app with maps | 424,004 | 119,830 | 99,457 |
| App with database and fresh query | 496,442 | 142,819 | 118,373 |
| App with database and live query | 502,078 | 144,795 | 119,858 |

The standalone playground includes the runtime and demo UI.
It ships 250,821 bytes of JavaScript, 61,815 bytes
with gzip 9 and 51,999 bytes with Brotli 11. The offline HTML totals
271,558 bytes before compression. The measurements use Node 26.13.0,
Dataflow `d17a1c8` and the pinned re-frame2 revision in the integration setup.

Follow the [integration setup](re-frame2.md#try-it), then run
`npx playwright install chromium` and `npm run size`. The
[check](https://github.com/day8/re-frame2-dataflow/blob/main/scripts/size.mjs) verifies the initial render and four edits
in each build offline in Chromium before printing the sizes.

## Check the answers

Run `npm run tutorial` to check the [two raises example](views.md) and six
lessons. Run `npm test` for the library tests and `npm run test:release`
for the advanced ClojureScript build. Both test builds execute the same
assertions. CI runs all three commands and the
Chromium interactions in [scripts/browser.mjs](https://github.com/day8/re-frame2-dataflow/blob/main/scripts/browser.mjs).

The checks use several different sources of evidence.

* [Generated histories](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/properties_test.cljs)
  maintain an independent model of ordinary entity maps. Each branch checks
  the facts, results, signed differences, retained parent and identity reuse.
* [DataScript comparisons](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/datascript_test.cljs)
  evaluate six queries against the published JavaScript package across 65
  snapshots. These check the common subset, including joins and aggregates.
  CI also runs `npm run test:datascript` for the [native ClojureScript
  comparison](datascript.md#what-we-actually-check) in Chromium.
* [Graph tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/closure_test.cljs) compare against
  fresh breadth-first searches. They include a cycle that loses its only
  incoming edge and paths with alternative witnesses.
* [Aggregation tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/project_test.cljs) compare
  incremental and full group results across every transition of a small set.
* [The browser check](https://github.com/day8/re-frame2-dataflow/blob/main/scripts/browser.mjs) exercises edits, cancellation,
  branches, undo and reset at two viewport widths using the actual release
  bundle.

## Repeat a longer branching history

After `npm run test:release`, run the same compiled checks with a longer
history. The default is 48 transactions per seed. The example below runs
1,024 per seed for three fixed seeds. In a POSIX shell, run

```sh
DATAFLOW_HISTORY_STEPS=1024 node out/tests.js
```

In PowerShell, run

```powershell
$env:DATAFLOW_HISTORY_STEPS = '1024'
node out/tests.js
```

Every fifth transaction branches from an older snapshot. The reference
model computes headcounts by name and tag, shared names,
prefix matches, payroll and joins from plain employee maps. The checks
compare each transaction's signed changes, view contents, fresh queries
and result identity, then read every earlier snapshot again. The history
deliberately keeps the old states live, so memory consumption grows with
the step count.
