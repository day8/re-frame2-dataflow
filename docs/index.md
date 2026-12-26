---
title: Columnar EAV and materialised views
hide:
  - toc
  - path
---

<div class="df-home" markdown="1">

# re-frame2-dataflow

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory [entity–attribute–value (EAV)](eav.md) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

**This is just a prototype.**

## What's interesting?

* **Fast, columnar EAV and [Datalog queries](eav.md#filter-by-salary).** Dataflow's
  novel approach to EAV gives each attribute [two parallel vectors](tour.md#one-ev-table-per-attribute),
  one for entity IDs and one for values. This layout enables vectorised queries
  without maintaining multiple covering indexes over all the facts. Dataflow uses
  JavaScript typed arrays, compact encodings and optional [WebAssembly SIMD](simd.md)
  for integer scans.
* **Incrementally maintained Datalog queries.** Dataflow draws on ideas from
  [differential dataflow](views.md#how-differential-dataflow-works) to update
  materialised views as the underlying facts change. Multiple
  [re-frame2 subscriptions](re-frame2.md#one-list-two-readers-in-re-frame2)
  can share a view until the last subscriber leaves.
* **Small implementation and bundle.** The [implementation](https://github.com/day8/re-frame2-dataflow/tree/main/src/re_frame2)
  is about **3,000 lines** of ClojureScript. In our [sample application](measurements.md#browser-bundle-size),
  Dataflow adds **22.5 KiB** of gzipped JavaScript with a one-off query or
  **24.4 KiB** with a live query.

</div>
