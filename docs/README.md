# re-frame2-dataflow documentation

Start with the [employee directory](../README.md#how-it-works) to see how
the database stores facts in columns and keeps a query up to date.
You can [run the examples](#run-the-examples), [explore the browser
playground](playground.md) or [choose a query API](#use-it-in-an-application).

## Run the examples

Use Node 24 and JDK 21. The first build downloads compiler dependencies.
From a terminal, clone the repository and install the development tools.

```sh
git clone https://github.com/day8/re-frame2-dataflow.git
cd re-frame2-dataflow
npm ci
```

From the repository root, run `npm run tutorial`. It checks the
[two raises](../README.md#give-bob-two-raises) example and all six
[lessons](#learn-by-doing). It prints each result beside its source
location and ends with a `PASS` summary. You don't need a server,
browser or separate re-frame2 checkout.

## Start a ClojureScript REPL

After [setup](#run-the-examples), run `npx shadow-cljs node-repl` from
the repository root. Wait for `ready!`, which can appear after the first
prompt. If you see `No available JS runtime`, wait for `ready!` and retry.

Paste the ClojureScript blocks from one lesson in order. Text after
`;; =>` shows the expected result. Entries in sets and maps can appear in
any order. Enter `:repl/quit` to exit and start a fresh REPL for each lesson.

## Learn by doing

1. [Change and save facts](values.md). Move an employee between teams, handle
   a conflicting edit and restore a saved snapshot.
2. [Build a query](queries.md). Join attributes, supply a parameter and
   inspect which rows change in two linked views.
3. [Calculate payroll](aggregates.md). Count everyone on a team even when
   two employees earn the same salary.
4. [Follow a graph](recursion.md). Delete a link and see why a destination
   can still be reachable.
5. [Try an integer scan with SIMD](simd.md). Check that both settings
   return the same IDs.
6. [Look inside the columns](storage.md). Follow three employee rows
   through nine logical facts into typed arrays and check their sizes.

## Use it in an application

| What you need | What to use |
| --- | --- |
| An answer for one snapshot | Run [`d/q`](queries.md) directly. |
| A list that stays current while a panel is open | Register [`live/query`](re-frame2.md) as a subscription handler. |
| A calculation shared by other queries | Name it with [`d/materialise`](queries.md#compose-views) and read it with `d/view`. |

For a standalone application, [add the library to your project](../README.md#use-it-in-a-project).
For re-frame2, [follow two subscribers](re-frame2.md) as they open a shared
query, receive an update and release it. If you're porting an application,
start with [the DataScript compatibility guide](datascript.md).

## Look up an operation

| Task | Reference |
| --- | --- |
| Define attributes and load data | [Schema and transactions](values.md#schema-and-transaction-reference) · [Initial batch](values.md#load-an-initial-batch) |
| Inspect or save a snapshot | [Transaction report](values.md#inspect-a-transaction) · [Save and restore](values.md#save-and-restore) |
| Write a Datalog query | [Clauses](queries.md#clause-reference) · [Text searches](queries.md#search-text) · [Aggregates](aggregates.md#aggregate-reference) |
| Maintain a result | [Compose views](queries.md#compose-views) · [Derive an attribute](queries.md#make-the-answer-an-attribute) · [Remove a view](queries.md#remove-a-view) |
| Debug a live query | [Inspect a subscription](re-frame2.md#inspect-a-subscription) · [Catch up on missed edits](re-frame2.md#what-happens-if-the-screen-misses-edits) |

## Understand the implementation

* [Storage layout](storage.md#layout) explains compact strings, typed
  arrays and sharing between snapshots.
* [The design contract](design.md) traces an edit through the source and
  explains how views and subscriptions share work.
* [Dataflow and DataScript in Chromium](datascript-benchmarks.md) compares
  the same queries in both libraries and shows when a maintained view pays off.
* [Finding performance bottlenecks](datascript-workloads.md) compares writes,
  wider queries, ordered reads and graph updates across datasets and builds.
* [When to add a reverse index](reverse-indexes.md) compares reads, writes
  and memory with the index off and on, from 1,000 to one million entities.
* [Performance and verification](measurements.md) covers query costs,
  memory for undo, [browser bundle size](measurements.md#browser-bundle-size)
  and how to reproduce the measurements.
