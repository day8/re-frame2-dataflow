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

## When to materialise

Use a fresh query for occasional reads, especially when arguments vary.
A view pays for its indexes on creation, then pays maintenance on every
relevant edit. Compare the cost of building it and maintaining it across a
representative editing session with running fresh queries at the actual read
frequency. Include memory for live branches. A large fan-out join can change
many answers from one fact. A graph can have a quadratic number of reachable
pairs. Incrementality cannot eliminate those output costs.
