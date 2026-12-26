# When does a materialised view pay off?

Suppose you want the IDs of engineers earning at least $100,000.
Do you need the answer once, or will the directory stay open as salaries
change? That distinction can matter more than the number of employees.

## One query or a running result?

In one [Chromium run](datascript-benchmarks.md#fresh-queries-and-transactions),
[Dataflow 76173dd](https://github.com/day8/re-frame2-dataflow/tree/76173dd2d70601ac9172b94ae934329b7df27eae)
and DataScript 1.8.1 queried 16,384 employees. Both indexed department
and left salary unindexed. The query returned just the qualifying IDs.
The timings exclude screen rendering.

| Work on that directory | Median time |
| --- | ---: |
| Find eligible IDs once with DataScript | 9.4 ms |
| Find eligible IDs once with Dataflow | 1.9 ms |
| Build a Dataflow view once | 33.9 ms |
| Give one raise and run the Dataflow query again | 2.25 ms |
| Give one raise and read the updated Dataflow view | 0.033 ms |

For one answer, use `d/q`. For a screen that stays open, the saving on
each edit can repay the initial work. In this run that took an estimated
[16 edits and reads](datascript-benchmarks.md#when-a-maintained-view-pays-off).
Each sample changed one salary from the same starting snapshot.

DataScript was faster at [individual inserts and removals](datascript-benchmarks.md#how-much-does-each-transaction-cost).
More complex [joins](datascript-benchmarks.md#what-about-joins) can also do
much more work than a column scan. Try your own data and edits, especially
if they affect many rows. Queries run synchronously in the browser.

## Measure what your screen needs

* **A total or a full list?** [Compare three answers to the same salary
  filter](datascript-benchmarks.md#what-does-a-wider-answer-cost). Building
  thousands of result rows can dominate the scan.
* **A lookup or a scan?** [Check when a reverse index helps](reverse-indexes.md)
  and what it costs to keep it up to date.
* **A browser app with several readers?** [See how subscriptions share
  work](measurements.md#sharing-live-indexes) and [what each feature adds
  to the bundle](measurements.md#browser-bundle-size).

[Explore the recorded results](https://day8.github.io/re-frame2-dataflow/compare/)
or [run the comparison](datascript-benchmarks.md#run-the-comparison).
