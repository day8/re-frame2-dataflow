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

* **Columnar EAV for fast Datalog queries.** [One pair of vectors per
  attribute](tour.md) enables vectorised scans with
  JavaScript typed arrays and optional [WebAssembly SIMD](simd.md).
* **Shared materialised views.** The library uses ideas from
  [differential dataflow](views.md) to update query
  results incrementally. [re-frame2 subscriptions](re-frame2.md)
  can share a view until the last reader leaves.
* **Small codebase and bundle.** The [implementation](https://github.com/day8/re-frame2-dataflow/tree/main/src/re_frame2)
  is about **3,000 lines**. In our [sample app](measurements.md#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.

[Try the playground](try/) · [Get started](start.md) · [Compare performance](performance.md)

</div>
