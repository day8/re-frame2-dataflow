# re-frame2-dataflow documentation

Start with the [employee directory](../README.md#how-it-works). It shows how
a database stores facts in columns and how a query stays current as you edit
them. You can [run the example](../README.md#start-here) or
[explore it in the browser](playground.md).

## Learn by doing

Run `npm run tutorial` from the repository root to check the README example
and these lessons. To experiment, start a [fresh ClojureScript REPL](../README.md#start-here)
for each lesson and run its examples in order.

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
* [Performance and verification](measurements.md) covers query costs,
  memory for undo, [browser bundle size](measurements.md#browser-bundle-size)
  and how to reproduce the measurements.
