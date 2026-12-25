# Finding performance bottlenecks

Which change would help a directory with 20,000 people? Two clause orders
returned the same 1,249 rows in **2.2 and 2.1 ms**. For a live directory,
one edit followed by a fresh query took 2.1 ms. Maintaining the answer
took **0.036 ms** per edit and read after a 44.8 ms setup. For an importer,
the biggest difference came from how many facts it sent in each transaction.

These are [local Chromium measurements](#measurement-details).
Use the controls below to decide what to measure in your application.

## How much does each transaction cost?

The `writes` fixture adds five facts per person in a fixed order. Every
row in the first four experiments creates exactly the same database.
The next three start with that full database and remove every odd ID.
Each cell is **milliseconds for the whole workload**.

| Operation | Dataflow, 128 people | DataScript, 128 | Dataflow, 1,024 people | DataScript, 1,024 |
| --- | ---: | ---: | ---: | ---: |
| One transaction per fact | 14.8 | 7.4 | 79.4 | 49.7 |
| One per person | 7.7 | 4.6 | 58.0 | 36.3 |
| One per 64 people | 3.0 | 4.1 | 40.7 | 31.4 |
| All additions together | 0.8 | 3.9 | 5.7 | 29.6 |
| Retract one person at a time in order | 7.0 | 3.3 | 76.4 | 23.2 |
| Retract the same people in scattered order | 5.6 | 3.0 | 81.3 | 27.1 |
| All retractions together | 2.7 | 2.7 | 17.4 | 20.8 |

**Batch when the application can publish a single snapshot.** At 1,024
people, Dataflow takes about 57 microseconds per person with separate
commits. DataScript leads on separate transactions. Dataflow's
[initial loader](../src/re_frame2/dataflow/facts.cljs) can build the whole
database in 5.7 ms if nobody needs to observe the intermediate states.
When several fields change together, the [entity directory](storage.md#how-the-directory-stores-fields)
needs only the final set of fields for each person.

**How much does block size matter?** A single addition or removal can
[copy the packed columns](storage.md) of one block. At 1,024 people,
changing the target from 512 rows to 64 raises the time for one commit
per person from 58.0 to 70.9 ms and lowers the time for scattered
retractions from 81.3 to 50.8 ms. Measure scans as well as edits before
choosing a size for a particular attribute.

## What does a wider answer cost?

The `people` fixture has names, ages, sex, salaries and zero or more
aliases. All reverse indexes are off. Timings are **milliseconds per
fresh query**. The last column is the number of tuples at 20,000 people.

| Query | Dataflow, 2,000 | DataScript, 2,000 | Dataflow, 20,000 | DataScript, 20,000 | Tuples |
| --- | ---: | ---: | ---: | ---: | ---: |
| q1, IDs named Ivan | 0.4 | 0.7 | 1.5 | 4.7 | 2,500 |
| q2, include age | 0.5 | 1.2 | 2.4 | 10.7 | 2,500 |
| q3, also require male | 0.5 | 1.7 | 1.7 | 14.5 | 1,249 |
| q4, include last name | 0.5 | 2.3 | 2.2 | 20.9 | 1,249 |
| q4-early, same answer with both filters first | 0.5 | 2.1 | 2.1 | 17.6 | 1,249 |
| q5-miss, name absent | 0.2 | 0.3 | 0.2 | 2.05 | 0 |
| q5-hit, matching name and age, include aliases | 0.4 | 1.1 | 1.4 | 24.2 | 102 |
| Count salaries above 50,000 | 0.11 | 3.3 | 0.23 | 23.8 | 1 |
| Return qualifying IDs | 0.7 | 2.2 | 4.0 | 16.3 | 9,994 |
| qpred1, return IDs and salaries | 1.1 | 2.6 | 7.6 | 16.9 | 9,994 |
| qpred2, supply the threshold via `:in` | 1.0 | 2.2 | 9.2 | 20.1 | 9,994 |

Here is the order with the filters first. The suite checks the full
answer against [the original order](../bench/datascript/src/comparison/fixtures.cljs).

```clojure
[:find ?e ?last ?age
 :where [?e :name "Ivan"] [?e :sex :male]
        [?e :last-name ?last] [?e :age ?age]]
```

For both orders the [query evaluator](../src/re_frame2/dataflow/query.cljs)
checks the name and sex before reading ages and surnames. It can do this
because the fields are independent and each person has at most one of
each. The [projection rules](design.md#returning-several-fields) explain
why a query returning multiple aliases takes a different path.

To see the separate cost of fetching records, `pull-many` returns IDs,
names, ages and salaries in caller order. With 20,000 people, reading
1,024 consecutive IDs took 0.6 ms in Dataflow and 2.8 ms in DataScript.
For 1,024 scattered IDs the times were 1.1 and 4.5 ms.

## When does maintaining the answer help?

One edit removes a person from q4. Each sample starts at the same
20,000-person snapshot. The first two rows have no active view.

| Work | Dataflow (ms) | DataScript (ms) |
| --- | ---: | ---: |
| Edit alone | 0.015 | 0.021 |
| Edit and run q4 | 2.1 | 19.8 |
| Build the Dataflow view once | 44.8 | — |
| Edit with the view active | 0.028 | — |
| Read the existing answer and count its tuples | 0.00025 | — |
| Edit and read the updated result | 0.036 | — |

The Dataflow report records stage changes of `[0 0 0 1]`. Only the last
clause changed and one tuple disappeared. A change to an earlier clause
can have a different cost. The read measures access to a persistent set
and its count. Rendering 1,248 rows would add work.

The `graphs` suite asks which pairs are connected by one or more edges.
Dataflow builds a [maintained closure](recursion.md) and DataScript runs
a recursive rule. For the second measurement, Dataflow updates the existing
closure after cutting the first edge. DataScript applies the same edit and
reruns the rule. These strategies pay different setup costs.

| Shape | Initial pairs | Build, Dataflow / DataScript (ms) | Pairs after cut | Edit and answer, Dataflow / DataScript (ms) |
| --- | ---: | ---: | ---: | ---: |
| Tree, 7 levels of edges, 3 children per parent | 21,324 | 120 / 98.8 | 20,231 | 11.2 / 98.5 |
| Tree, 4 levels of edges, 6 children per parent | 5,910 | 34.4 / 25.7 | 5,651 | 4.53 / 23.8 |
| Five chains of 30 edges | 2,325 | 12.6 / 39.8 | 2,295 | 0.36 / 40.1 |

In each example the removed edge starts at a root. Only one starting
vertex needs its reachable set recomputed. A cut deep inside a graph
with many ancestors could affect far more roots.

## Compare two builds

Install [Node and a JDK](README.md#run-the-examples) and run from the
repository root. Choose `employees`, `people`, `writes` or `graphs`.
Omit the suite argument for all four.

```sh
npm ci
npx playwright install chromium
npm run test:datascript
npm run bench:datascript -- --suite people
```

To isolate a change, save the compiled script from the first build.
Keep the harness, fixtures and dependencies identical. In PowerShell use
`Copy-Item out/datascript/main.js out/before.js`, or in a POSIX shell use
`cp out/datascript/main.js out/before.js`. Change the implementation,
then run

```sh
npm run bench:datascript -- --suite people --baseline out/before.js
```

The [runner](../bench/datascript/run.mjs) alternates the builds on fresh
pages. A positive Dataflow change in milliseconds means the new build
took longer. Compare the absolute change with the spread of page medians
and repeat close results. The DataScript ratio is a separate comparison.
CI gates correctness alone.

## Measurement details

* [The recorded page medians](../bench/datascript/2026-12-26.csv)
  cover 100 workload and size combinations across three pages each.
  The [employee example](datascript-benchmarks.md) uses the same run.
  Windows, Intel Core Ultra 9 275HX, headless Chromium 147.0.7727.15,
  DataScript 1.8.1, [Dataflow 7f4bdbc](https://github.com/day8/re-frame2-dataflow/tree/7f4bdbc),
  26 December 2026. Optional WebAssembly SIMD was off.
* The tables for `people`, including the q4 edit, use a separate
  [paired run](../bench/datascript/people-1f72a84.csv) on
  [1f72a84](https://github.com/day8/re-frame2-dataflow/tree/1f72a84)
  on the same machine and date. Use the CSV for that run when checking
  the numbers. Absolute timings vary with browser and machine load.
* The [write measurements](../bench/datascript/writes-d17a1c8.csv) use
  [d17a1c8](https://github.com/day8/re-frame2-dataflow/tree/d17a1c8) on
  that machine and date. The baseline bundle used adf50a8. Each build
  checked the complete database produced by each transaction pattern.
* [Timing code](../bench/datascript/src/comparison/timing.cljs) alternates
  which library runs first. Each page uses five warmups and 21 measured
  samples, or two warmups and seven samples for employee loads, writes,
  q4 builds and graphs. Short calls run in batches. The tables give the
  median of the three page medians. No comparison includes rendering.
* [Workloads](../bench/datascript/src/comparison/workloads.cljs) adapt
  [DataScript's benchmarks](https://github.com/tonsky/datascript/blob/1.8.1/bench/datascript/bench/datascript.cljc).
  The seven query shapes and seven graph shapes use our deterministic
  fixtures. Explicit positive IDs keep the same person across transactions.
  Temporary string IDs would be scoped to each transaction. The flat page
  pulls and block-size controls are specific to this comparison.
* Each run verifies complete answers outside the timers. The write checks
  compare every final fact with the input-derived expectation. The
  [branching history](datascript.md#what-we-actually-check) checks
  intermediate answers independently. The runner saves samples and work
  counters in JSON under `out/datascript/` and writes page medians to
  `all.csv` or the selected suite's CSV. Repeat runs overwrite those files.
