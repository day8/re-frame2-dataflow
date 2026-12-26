# Get started

You can try Dataflow in a browser before installing anything. The core
library works in ClojureScript with or without re-frame2.

**This library is a prototype.** The API is experimental.

## Try one edit, then another

[Open the playground](https://day8.github.io/re-frame2-dataflow/try/) and
select **Reset**. The list shows engineers earning at least $100,000.
Bob earns $95,000. Predict what the next two raises will do to the list.

1. Select **+$10k**. Bob joins the list.
2. Select **+$10k** again. His salary changes. His name stays put.
3. Choose **Verify result**. A fresh query should agree with the list
   that Dataflow kept up to date. Select **DB 0** in the history to see
   the original list again.

The [playground walkthrough](playground.md) shows what happened at each
step.

## Run the examples

Use Node 24 and JDK 21. The first build downloads compiler dependencies.
From a terminal, clone the repository and install the development tools.

```sh
git clone https://github.com/day8/re-frame2-dataflow.git
cd re-frame2-dataflow
npm ci
```

From the repository root, run `npm run tutorial` to check the worked
examples, including [Bob's two raises](views.md#give-bob-two-raises).
It prints each result beside its source location and ends with a `PASS`
summary. You don't need a server, browser or separate re-frame2 checkout.

## Start a ClojureScript REPL

After [setup](#run-the-examples), run `npx shadow-cljs node-repl` from
the repository root. Wait for `ready!`, which can appear after the first
prompt. If you see `No available JS runtime`, wait for `ready!` and retry.

Paste the ClojureScript blocks from one lesson in order. Text after
`;; =>` shows the expected result. Entries in sets and maps can appear in
any order. Enter `:repl/quit` to exit and start a fresh REPL for each lesson.

## Add Dataflow to a project

With a sibling checkout, add the following entry to a tools.deps project.
For a standalone shadow-cljs project, include `"../re-frame2-dataflow/src"`
in `:source-paths`. The library needs only ClojureScript at runtime.

```edn
{:deps {day8/re-frame2-dataflow {:local/root "../re-frame2-dataflow"}}}
```

## Choose a query API

| What you need | What to use |
| --- | --- |
| An answer for one snapshot | Run [`d/q`](queries.md) directly. |
| A list that stays current while a panel is open | Register [`live/query`](re-frame2.md) as a subscription handler. |
| A calculation shared by other queries | Name it with [`d/materialise`](queries.md#compose-views) and read it with `d/view`. |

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
* [Differential dataflow](views.md#how-differential-dataflow-works) follows
  an edit through a query. [Subscription lifetimes](re-frame2.md) explain
  how components share a result.
* [Dataflow vs DataScript](datascript-benchmarks.md) compares queries, writes,
  pulls and graph updates in Chromium. Explore the results, run the examples
  or estimate when a maintained view pays off.
* [When to add a reverse index](reverse-indexes.md) compares reads, writes
  and memory with the index off and on, from 1,000 to one million entities.
* [Performance and verification](measurements.md) covers query costs,
  memory for undo, [browser bundle size](measurements.md#browser-bundle-size)
  and how to reproduce the measurements.


## Scope

The current API is experimental. It implements a Datalog subset with explicit
IDs and attribute types. Queries return sets of tuples. Recursion is limited
to transitive closure. Execution is synchronous in one JavaScript realm.
The database has no server, background thread, persistent log or automatic
history retention. Large updates and joins can block a browser's main thread.

Like [DataScript](https://github.com/tonsky/datascript), this library treats
the database as an immutable value. The test suite uses DataScript to
cross-check queries that both libraries support.
See [Coming from DataScript](datascript.md) before porting an application.
