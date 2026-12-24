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

## When to materialise

Use a fresh query for occasional reads, especially when arguments vary.
A view pays for its indexes on creation, then pays maintenance on every
relevant edit. Compare the cost of building it and maintaining it across a
representative editing session with running fresh queries at the actual read
frequency. Include memory for live branches. A large fan-out join can change
many answers from one fact. A graph can have a quadratic number of reachable
pairs. Incrementality cannot eliminate those output costs.
