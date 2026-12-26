# When to add a reverse index

Should you index a team name? It depends on what the screen displays.
With one million employees, **counting one team's members** took 5.3 ms
without an index and 0.069 ms with one. **Returning the same 62,500 IDs**
took 43.6 ms without the index and 56.2 ms with it.

A [reverse index](indexes.md) maps each value to a set
of entity IDs. Add `:index? true` to the attribute's schema to maintain it.
Every database still has an entity directory and stores the attribute's
values in entity order. References and unique attributes always get a
reverse index.

| What you need | Where to start |
| --- | --- |
| An occasional exact match | [Scan the column](#finding-one-profile). Measure how often you repeat the lookup. |
| Frequent equality lookups or counts | [Estimate the payback](#does-the-index-pay-for-itself) for that attribute. |
| Thousands of IDs for one value | [Time the full result](#counting-a-team-or-listing-its-members). Fetching IDs is only part of the job. |
| Values above a threshold | [Keep the scan](#exact-salaries-and-salary-ranges). This index supports equality. |

## Finding one profile

An employee has a string such as `"profile/7000"`. The strings happen
to be distinct. The schema doesn't declare a uniqueness constraint.
The unindexed query must look through the column even after finding one
match because another employee could have the same path.

Throughout this page, **off → on** gives the two measurements with
`:index? false` and `:index? true`. Read times are milliseconds per fresh
`d/q` call. The final column estimates the number of successful lookups
that would recover the extra load time, assuming no edits.

| Employees | Find one ID (ms) | Absent path (ms) | Approx. hits to break even |
| ---: | ---: | ---: | ---: |
| 1,000 | 0.131 → 0.078 | 0.084 → 0.042 | 40 |
| 10,000 | 0.206 → 0.094 | 0.106 → 0.05 | 130 |
| 100,000 | 0.45 → 0.056 | 0.363 → 0.042 | 600 |
| 1,000,000 | 3.9 → 0.091 | 3.8 → 0.055 | 730 |

A 3.9 ms scan may be fine for a screen that opens once. At one million
employees the index saves about 3.81 ms on each hit, but adds 2.77 seconds
to loading and retains about 161 MiB of extra JavaScript heap.

## Counting a team or listing its members

The first two queries select the same team. The third counts members
of each of the 16 teams.

```clojure
[:find (count ?e) :where [?e :team "team/0"]]
[:find ?e         :where [?e :team "team/0"]]
[:find ?t (count ?e) :where [?e :team ?t]]
```

| Employees | Return one team's IDs (ms) | Count one team (ms) | Count all 16 teams (ms) |
| ---: | ---: | ---: | ---: |
| 1,000 | 0.188 → 0.138 | 0.072 → 0.056 | 0.097 → 0.097 |
| 10,000 | 0.675 → 0.7 | 0.169 → 0.078 | 0.225 → 0.08 |
| 100,000 | 3.1 → 3 | 0.625 → 0.069 | 0.975 → 0.081 |
| 1,000,000 | 43.6 → 56.2 | 5.3 → 0.069 | 8.6 → 0.091 |

An indexed count can read the size of an existing set. Getting all
16 counts needs 16 sizes. Without the index the engine can [count codes
inside each block](https://github.com/day8/re-frame2-dataflow/blob/main/DESIGN.md#an-example-with-two-different-counts).

The ID query has to build a set of one-element tuples either way.
In each of the three runs at one million employees, returning IDs from
the indexed set took longer than scanning the compact column and
returning the matching IDs. Timings include constructing the result
and exclude rendering the list in the browser.

## Exact salaries and salary ranges

The integer salary repeats every 100,000 employees. The exact query
returns one ID at the first three sizes and ten at one million.
The range is `salary >= 140000`. At one million employees, 200,000
qualify.

| Employees | Exact salary, return IDs (ms) | Range, return IDs (ms) | Range, count only (ms) |
| ---: | ---: | ---: | ---: |
| 1,000 | 0.131 → 0.069 | 0.275 → 0.275 | 0.109 → 0.106 |
| 10,000 | 0.325 → 0.059 | 1.45 → 1.3 | 0.313 → 0.213 |
| 100,000 | 2 → 0.063 | 13.1 → 11.6 | 2.05 → 1.4 |
| 1,000,000 | 15.4 → 0.072 | 148.7 → 135.7 | 17.9 → 9.9 |

Only equality uses the [reverse lookup](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/storage.cljs#L447-L456).
The map has no ordering by salary. Both range queries scan the same
integer column with either setting. In a separate check at one million
employees, I reused one Chromium page for six loads (on, off, off, on,
on, off). The median range count took 14.5 ms off and 13.7 ms on.
The gap shrank from 8 ms to 0.8 ms. I wouldn't use the fresh-page
difference as a reason to index a range query.

## Load time, memory and writes

Each row measures a separate database with a single attribute per entity.
The heap column gives the extra memory retained with the index on.
An edit replaces one existing value in its own transaction. Edit times
are in **microseconds**.

| Attribute | Employees | Load (ms) | Extra heap (MiB) | Edit (µs) |
| --- | ---: | ---: | ---: | ---: |
| Profile | 1,000 | 4.7 → 6.8 | 0.16 | 19.5 → 20.3 |
| Profile | 10,000 | 28.4 → 42.8 | 1.22 | 24.2 → 28.9 |
| Profile | 100,000 | 241.2 → 477.6 | 13.21 | 36.7 → 44.5 |
| Profile | 1,000,000 | 2615.5 → 5387.8 | 160.53 | 42.2 → 46.9 |
| Team | 1,000 | 3.8 → 7.2 | 0.10 | 17.6 → 25.8 |
| Team | 10,000 | 25.9 → 39.5 | 0.16 | 16.8 → 23.8 |
| Team | 100,000 | 213 → 369.8 | 3.45 | 18 → 25.8 |
| Team | 1,000,000 | 3026.7 → 4593.1 | 89.86 | 21.1 → 57.8 |
| Salary | 1,000 | 4.1 → 6.4 | 0.20 | 16.4 → 21.1 |
| Salary | 10,000 | 22.3 → 39.1 | 1.37 | 20.3 → 28.1 |
| Salary | 100,000 | 210.4 → 354.8 | 12.99 | 23.4 → 30.5 |
| Salary | 1,000,000 | 2339.2 → 4091.5 | 45.44 | 22.7 → 28.1 |

The typed column buffers have identical sizes in each pair. The extra
heap is the difference between two estimates of retained JavaScript heap,
including the index's maps and sets. It excludes typed-array backing
storage, peak construction memory and browser process overhead.

## Does the index pay for itself?

For a fixed time between loads, compare the time saved on reads with
the extra time spent loading and writing. Use the same time unit for
every term.

```text
read saving per call = unindexed read time − indexed read time
extra work = extra load time + number of edits × extra time per edit
reads to break even = extra work / read saving per call
```

For one million employees, counting one team saves about 5.23 ms.
The extra load takes 1,566 ms, so it takes about **300 counts** to
recover that time. If 10,000 people change teams, the measured extra
36.7 µs per edit adds about 367 ms. The estimate rises to **370 counts**.
If your screen only lists the members, this run shows no read saving
to recover the cost.

These estimates assume the measured mix of values and a steady cost per
call. Treat them as rough guides. If a screen reads the same query on
every edit, also measure [maintaining its answer](measurements.md#when-to-materialise).
That changes how often a fresh query runs.

## Reproduce the measurements

Follow the [development setup](start.md#run-the-examples), then run
the commands below at the repository root.

```sh
npx playwright install chromium
npm run bench:indexes
```

For a smaller run, use `npm run bench:indexes -- 1000 10000`. Each run
writes individual samples to `out/indexes/samples.json` and page medians
to `out/indexes/pages.csv`.

[Workloads and answer checks](https://github.com/day8/re-frame2-dataflow/blob/main/bench/indexes.cljs) ·
[Chromium runner](https://github.com/day8/re-frame2-dataflow/blob/main/scripts/bench-indexes.mjs) ·
[Recorded page medians](https://github.com/day8/re-frame2-dataflow/blob/main/bench/indexes-2026-12-25.csv)

* **Environment.** 25 December 2026, Windows, Intel Core Ultra 9 275HX,
  headless Chromium 147.0.7727.15 and the [acdb429 engine](https://github.com/day8/re-frame2-dataflow/tree/acdb429)
  compiled with advanced optimisation. Optional WebAssembly SIMD was off.
* **Design.** Three pairs of fresh pages per attribute and size, 72 pages
  overall. The order was off/on, on/off, off/on. Each pair used identical
  synthetic values, no maintained views and no application rendering.
  The runner checks row counts, index settings, complete query answers,
  edited values, the original snapshot and a changed reverse lookup.
* **Sampling.** Each query and edit workload had five warmups, batch
  calibration and 15 timed samples per page. Each edit workload applies
  128 separate transactions to successive snapshots. An edit time is the
  elapsed time divided by the total number of transactions. Each table
  reports the median of three page medians.
* **Loading and memory.** Each page warms the loader on 1,000 rows.
  A timed load starts with prebuilt entity maps and an empty database.
  At the four sizes each page timed seven, three, one and one loads
  respectively. The runner requests garbage collection before and after
  loading and reads V8 heap usage with the input maps released. Browser
  scheduling, compilation and collection can move the timings. Inspect
  the page medians before relying on a small difference.
