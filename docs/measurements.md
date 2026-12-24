# Checks and measurements

## Check the answers first

Run `npm ci` and `npm test`. Use `npm run test:release` for the advanced
ClojureScript build. Both execute the same assertions. CI runs both plus the
Chromium interactions in [scripts/browser.mjs](../scripts/browser.mjs).

The checks use several different sources of evidence.

* [Generated histories](../test/re_frame2/dataflow/properties_test.cljs)
  maintain an independent model of ordinary entity maps. Each branch checks
  the facts, results, signed differences, retained parent and identity reuse.
* [DataScript comparisons](../test/re_frame2/dataflow/datascript_test.cljs)
  evaluate six queries against the published JavaScript package across 65
  snapshots. These check the common subset, including joins and aggregates.
* [Graph tests](../test/re_frame2/dataflow/closure_test.cljs) compare against
  fresh breadth-first searches. They include a cycle that loses its only
  incoming edge and paths with alternative witnesses.
* [Aggregation tests](../test/re_frame2/dataflow/project_test.cljs) compare
  incremental and full group results across every transition of a small set.
* [The browser check](../scripts/browser.mjs) exercises edits, cancellation,
  branches, undo and reset at two viewport widths using the actual release
  bundle.

## Repeat a longer branching history

After `npm run test:release`, run the same compiled checks with a longer
history. The default is 48 transactions per seed. The example below runs
1,024 per seed for three fixed seeds. In PowerShell, set the environment
variable in the current process before invoking Node.

```sh
DATAFLOW_HISTORY_STEPS=1024 node out/tests.js
```

Every fifth transaction branches from an older snapshot. The reference
model computes headcounts by name and tag, shared names,
prefix matches, payroll and joins from plain employee maps. The checks
compare each transaction's signed changes, view contents, fresh queries
and result identity, then read every earlier snapshot again. The history
deliberately keeps the old states live, so memory consumption grows with
the step count.

## Reproduce the benchmark

```sh
npm run bench
node out/bench.js 16384
```

Use the optimised build. The [fixture](../bench/bench.cljs) generates two
attributes for each person. One in four people works in Engineering.
A single salary edit makes employee 1 cross the threshold. Every sample
starts at the same parent snapshot. The maintainer already exists before
timing. Each query returns IDs, and the caller counts the result. Both
engines' complete answers are checked before timing. Each sample also
checks its returned count or edit weight.

The reference is DataScript's packaged JavaScript API with string attributes
and the equivalent query as a string. The ClojureScript library accepts
keyword attributes and query data. These are end-to-end API costs, including
any query preparation or result conversion. Neither test updates a UI.

## One local run

Node 26.13.0 on Windows, 24 December 2026, release build
[070f7e9](https://github.com/day8/re-frame2-dataflow/tree/070f7e9c976e0c58b0d6961b16c50886a954ef81).
DataScript JS 1.8.1. Four warmups per row. Timings in milliseconds.
The smaller case returned 614 IDs and the larger case returned 2,458.

| Operation | Samples | 4,096 median | 16,384 median | 16,384 p95 |
| --- | ---: | ---: | ---: | ---: |
| Edit base only | 151 | 0.241 | 0.212 | 0.359 |
| Edit with maintained view and read result | 151 | 0.273 | 0.229 | 0.335 |
| Edit and run fresh query | 31 | 1.699 | 3.958 | 4.815 |
| DataScript JS edit and fresh query | 31 | 3.418 | 9.405 | 12.426 |
| Independent integer filter, scalar | 31 | 0.533 | 1.748 | 2.368 |
| Independent integer filter, optional SIMD | 31 | 0.422 | 1.208 | 1.581 |

The first two rows show the extra write work for one existing materialisation.
The third and fourth rows ask both engines for a fresh result. The last two
measure a separate single-column predicate with result construction. SIMD is
off for the other rows.

The figures exclude initial table load, view construction, retained memory,
rendering and startup. This is one synthetic distribution on a development
machine. The sequences were run in fixed order, and the samples are sensitive
to JIT, garbage collection and concurrent activity. The results do not establish
a general speed ranking or browser latency.

## String columns and retained versions in Chromium

`npm run bench:browser` builds the browser fixture and runs it in headless
Chromium. To compare two releases, save the older `out/perf/main.js` outside
the build directory and pass its path to the current script.

```sh
npm run bench:browser -- /path/to/older/main.js
```

This run compares [3ee6f8a](https://github.com/day8/re-frame2-dataflow/tree/3ee6f8a)
with [59bc2ff](https://github.com/day8/re-frame2-dataflow/tree/59bc2ff) on
Windows, Chromium 147.0.7727.15, 24 December 2026. Both release builds
use 16,384 people, 16 team labels, unique profile paths, integer salaries
and a maintained view filtered by team and salary. Neither string attribute
has a reverse index. The two builds took turns going first across five pairs
of fresh pages in the same browser. Each page discarded four warmups and
reported the median of 15 samples. The table gives the median of those five
page medians in milliseconds.

| Work | Earlier | With string and edit changes |
| --- | ---: | ---: |
| Find all 1,024 IDs in one team | 1.388 | 0.681 |
| Find one profile path | 0.869 | 0.075 |
| Look up an absent path | 0.944 | 0.075 |
| 128 team changes | 35.0 | 3.1 |
| 128 path renames | 61.2 | 2.5 |
| 128 pay changes | 22.5 | 2.5 |

Each query sample times 16 calls and divides by 16. Each edit sample
applies 128 separate transactions to different people. Team and pay edits
can affect the view. A path edit leaves it untouched. The fixture validates
the answer at the end of each sample, including the edited values, the
original parent and agreement with a fresh query. Initial loading, validation,
rendering and retained-history accounting are outside the timer.

The newer build also supports literal text tests. Matching the same 1,024
IDs by team prefix took 1.044 ms. A substring absent from every team took
0.075 ms. A profile prefix matching one path took 1.256 ms. Each block had
only 16 team labels to test, but every profile path needed a string test.
Use exact equality when you know the entire value.

### How much did undo keep alive?

The same edits were applied again, retaining all 129 versions and counting
unique typed buffers and dictionary slots for the changed attribute.

| Attribute | Typed bytes before → after | Dictionary slots before → after |
| --- | ---: | ---: |
| Team | 409,600 → 147,456 | 2,560 → 512 |
| Profile path | 491,520 → 65,536 | 81,920 → 81,920 |
| Pay | 655,360 → 393,216 | 0 → 0 |

Profile paths still occupy 81,920 reference slots across the history.
Each rename copies a block of references. Its ID array stays shared and
the direct layout has no code array. These figures exclude the text,
reference sizes, indexes, view state and JavaScript object overhead. They
cannot establish total heap consumption. See [storage](storage.md#two-kinds-of-string-column).

Timing varies with compilation, machine load and garbage collection.
These distributions describe one workload. A bulk rewrite, long shared
prefixes or a change in dictionary width can behave differently.

## Counting by value

The same Chromium fixture compares [fe31fdf](https://github.com/day8/re-frame2-dataflow/tree/fe31fdf)
with [2110761](https://github.com/day8/re-frame2-dataflow/tree/2110761). This was a separate five-pair
run with the same page protocol. Each group sample ran once. A membership
count sample averaged four calls. Timings are milliseconds.

| Operation | Earlier | Column counting |
| --- | ---: | ---: |
| Fresh count of people in each of 16 teams | 58.3 | 0.3 |
| Build that materialised view | 101.5 | 0.3 |
| Fresh count of members of one team | 1.8 | 0.325 |

The 32 blocks each contain all 16 teams. Building the grouped view reads
16,384 byte codes, merges 512 block totals by value and retains 16 team
counts. The earlier generic path built bindings and tracked distinct
entity and team pairs. Both versions check every team's total against
1,024. The membership query can now use the length of its ID vector.

This workload favours repeated labels. A unique group per row still needs
one output tuple per row. The sub-millisecond values are close to the
browser clock's resolution. Compare the amount of work as well as elapsed
time. These results say nothing about unrestricted joins or rendering.

## Replacing 128 values in one transaction

The browser fixture also submits the same 128 changes as a single
transaction. It compares the complete logical snapshot with the result of
the individual edits before timing. Both use exactly the same IDs and
values. This workload touches all 32 blocks without changing their entity
positions, the set of team labels or the uniqueness of profile paths.

Two independent runs of five alternating pairs compared
[93ae107](https://github.com/day8/re-frame2-dataflow/tree/93ae107) with
block-level replacement. Each cell gives the two medians in milliseconds.

| Changes in one transaction | Earlier | Block replacements | Typed bytes retained by parent and child, earlier → later |
| --- | ---: | ---: | ---: |
| Team labels | 8.6 / 7.3 | 2.2 / 2.1 | 163,840 → 98,304 |
| Profile paths | 11.3 / 10.4 | 1.8 / 1.6 | 131,072 → 65,536 |
| Salaries | 6.2 / 6.8 | 1.4 / 1.3 | 262,144 → 196,608 |

Each case saves 65,536 bytes of ID buffers. The team case also shares its
512 dictionary entries. Both versions retain 32,768 profile string slots.
The speedup applies to batched replacements. For 128 separate path edits
the first comparison went from 1.9 to 2.3 ms and the second from 1.9 to
1.9 ms. Separate team edits took 3.1 / 2.6 ms before and 3.0 / 2.9 ms
after. These results do not establish an improvement for individual writes.

Use a batch when its changes form one logical transaction. Separate
transactions publish intermediate states, which can be important to the
application. The end-state equality check applies to this particular
fixture. It cannot justify combining arbitrary transactions.

## Sharing live indexes

How much extra work does each panel add when a screen shows eight teams?
The [subscription benchmark](../integration/src/example/fanout.cljs) loads
4,096 employees across eight teams. Each subscription asks for the IDs
of employees on one team. Opening eight panels uses eight distinct arguments.
The benchmark transfers 128 people in one transaction, then reads every
active subscription. All teams still have 512 members. Checking the full
set of IDs catches stale results that a count would miss.

With the [integration setup](re-frame2.md#try-it) installed, run
`npm run bench:subscriptions` from the project root. The command prints
the medians of 21 samples after five warmups. Each sample has a fresh
frame and a preloaded database. Activation includes subscription and the
first read. The update includes synchronous dispatch and the next read.
Database construction, answer checks and teardown are outside the timers.

On 25 December 2026, Windows with Node 26.13.0, I ran four pairs of
advanced builds, alternating which ran first. Both used the same fixture.
The baseline used the library at [3fab7b2](https://github.com/day8/re-frame2-dataflow/tree/3fab7b2).
The table reports the median of each build's four run medians in milliseconds.

| Declared reverse index | Subscriptions | Open before | Open after | Update before | Update after |
| --- | ---: | ---: | ---: | ---: | ---: |
| No | 1 | 14.33 | 14.14 | 3.08 | 2.97 |
| No | 8 | 110.86 | 32.89 | 11.00 | 5.79 |
| Yes | 1 | 3.01 | 2.91 | 2.42 | 2.35 |
| Yes | 8 | 24.49 | 23.82 | 5.26 | 5.12 |

The largest gain was opening eight views of a column without a declared
index. A separate identity check on those eight plans found eight index
objects before and one after, reducing stored row memberships from 32,768
to 4,096. That counts index entries. It does not measure heap bytes. The
queries still maintain eight result sets. The
[integration check](../integration/src/example/lifecycle.cljs) also
verifies that readers moving to a new column version share the updated
index and release their references independently.

For a single subscription or a pre-indexed column the differences are
small relative to run variation. If first-open latency matters and the
lookup is frequent, try `:index? true`. Measure load time, write cost and
retained memory as well. A declared index must be kept current even when
the last panel closes.

## Browser bundle size

How much JavaScript would a re-frame2 application add for one query?
The [size fixture](../integration/src/size) builds the same small app three
times under advanced optimisation. Each version creates a frame, takes
input from the DOM, dispatches edits and displays the same qualifying
employees. Only storage and query evaluation differ. The reference version
uses ClojureScript maps. The second uses `d/db-with` and `d/q`. The third
uses `d/db-with` with `live/adapter` and `live/query`.

These are bytes of JavaScript in the release module, excluding source maps
and HTML. Measured on Windows with Node 26.13.0 on 25 December 2026.

| Build or difference | Raw | gzip 9 | Brotli 11 |
| --- | ---: | ---: | ---: |
| Plain re-frame2 app with maps | 424,004 | 119,830 | 99,457 |
| App with database and fresh query | 482,157 | 137,789 | 113,946 |
| App with database and live query | 487,799 | 139,718 | 115,598 |
| Fresh query less plain app | 58,153 | 17,959 | 14,489 |
| Live query less plain app | 63,795 | 19,888 | 16,141 |
| Live query less fresh query | 5,642 | 1,929 | 1,652 |

The differences include code removed by the compiler as well as code it
adds. They apply to this app and these entry points. An app that already
uses different parts of ClojureScript or adds other database features will
have a different result. For comparison, the standalone playground including
the runtime and demo UI ships 236,709 bytes of JavaScript, 57,086 bytes
with gzip 9 and 47,969 bytes with Brotli 11. The offline HTML totals
257,446 bytes before compression.

Follow the [integration setup](re-frame2.md#try-it), then run
`npx playwright install chromium` and `npm run size`. The
[check](../scripts/size.mjs) verifies the initial render and four edits
in each build offline in Chromium before printing the sizes.

## Initial loads, string scans and maintained edits

On 25 December 2026 I compared the [subscription build](https://github.com/day8/re-frame2-dataflow/tree/9da6a90)
with the [column loader and scan changes](https://github.com/day8/re-frame2-dataflow/tree/3fab7b2). Both used the
same [browser fixture](../bench/perf.cljs), compiled with advanced
optimisations. Chromium 147.0.7727.15 on Windows ran five pairs of fresh
pages, alternating which version ran first. Each number is the median of
five page medians in milliseconds. A page discards four warmups and takes
15 samples per operation. These are local synthetic measurements.

| Work | Before (ms) | After (ms) |
| --- | ---: | ---: |
| Load 12,288 `:db/add` operations | 79.6 | 13.2 |
| Load the same facts as 4,096 entity maps | 78.2 | 13.9 |
| Look up one of 16 team labels | 0.813 | 0.719 |
| Prefix on repeated team labels | 1.375 | 0.700 |
| Prefix on distinct profile paths | 1.506 | 1.181 |
| Exact path lookup | 0.112 | 0.094 |
| Missing path | 0.087 | 0.069 |
| Missing substring in team labels | 0.088 | 0.081 |
| Count members of one team | 0.325 | 0.225 |
| Group people by team | 0.3 | 0.4 |
| Build the grouped view | 0.3 | 0.3 |
| Build the team and salary view | 12.5 | 11.7 |
| 128 separate team edits with that view | 3.8 | 3.4 |
| 128 separate salary edits with that view | 3.6 | 3.2 |
| 128 separate path edits unrelated to the view | 3.1 | 2.6 |
| 128 team edits in one transaction | 2.8 | 3.0 |
| 128 salary edits in one transaction | 1.6 | 1.6 |
| 128 path edits in one transaction | 2.5 | 2.1 |

**Loading.** Each sample starts with an empty database and a prebuilt vector.
The time includes validation, staging and packing the columns. It excludes
parsing, creating the input and setting up the schema. There are no existing
readers, views or reverse indexes in the load fixture. These figures do not
predict the cost of an append to a populated table. The
[load tests](../test/re_frame2/dataflow/load_test.cljs) compare against the
ordinary transaction editor, including out-of-order IDs, repeated values,
multiple cardinalities, indexes, uniqueness and mixed edits.

**Reads and edits.** The other rows use 16,384 people. String queries time
16 calls per sample, the single-team count four and other rows one.
The table reports time per call.
The prefix on repeated labels matches a single dictionary code in each
block. The scan writes matching IDs directly. Exact lookups and missing
strings take only a small fraction of a millisecond here. The fresh grouped
query took one 0.1 ms timer step longer and building the grouped view was
unchanged. The single batch of 128 team edits was 0.2 ms slower in this
comparison. Small differences varied across runs. There is no evidence here
for a general improvement to grouping or batched edits.

Edits include publishing the database and maintaining the view. Correctness
checks and fresh queries run outside the timer. No screen renders during
these measurements. The timings include base write improvements, so they
cannot isolate savings from skipping idle join stages. The
[maintenance checks](../test/re_frame2/dataflow/flow_perf_test.cljs)
separately verify plan reuse and the propagation of a change to a later input.

To repeat the comparison, use the same `bench/perf.cljs` in both builds.
From a checkout of `3fab7b2`, use a POSIX shell to put the older source in
an unused directory under the ignored `out` directory.

```sh
npm ci
npx playwright install chromium
mkdir -p out/ref
git archive 9da6a90 src | tar -x -C out/ref
printf '%s\n' '{:source-paths ["src" "../../bench"] :builds {:perf {:target :browser :output-dir "../baseline" :asset-path "./" :modules {:main {:init-fn perf/init}}}}}' > out/ref/shadow-cljs.edn
(cd out/ref && node ../../node_modules/shadow-cljs/cli/runner.js release perf)
npm run bench:browser -- out/baseline/main.js
```

## When to materialise

Use a fresh query for occasional reads, especially when arguments vary.
A view pays for its indexes on creation, then pays maintenance on every
relevant edit. Compare the cost of building it and maintaining it across a
representative editing session with running fresh queries at the actual read
frequency. Include memory for live branches. A large fan-out join can change
many answers from one fact. A graph can have a quadratic number of reachable
pairs. Incrementality cannot eliminate those output costs.
