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

* **Fast, columnar EAV and [Datalog](eav.md#filter-by-salary).** A novel representation of EAV using
  [paired vectors](tour.md#one-ev-table-per-attribute) enables efficient, vectorised queries without maintaining
  multiple covering indexes. It exploits JavaScript typed arrays,
  compact encodings and optional [WebAssembly SIMD](simd.md).
* **Incrementally maintained Datalog queries.** Drawing on ideas from
  [differential dataflow](views.md#how-differential-dataflow-works), materialised views update
  as the underlying facts change. Multiple
  [re-frame2 subscriptions](re-frame2.md#one-list-two-readers-in-re-frame2)
  can share a view until the last subscriber disappears.
* **Small implementation and bundle.** Approximately
  [3,000 lines](https://github.com/day8/re-frame2-dataflow/tree/main/src/re_frame2) of ClojureScript.
  Adding Dataflow to our [sample application](measurements.md#browser-bundle-size)
  costs just 22.5 KiB of gzipped JavaScript, or 24.4 KiB with live queries.

</div>
