---
title: Columnar EAV and materialised views
hide:
  - toc
  - path
---

<div class="df-home" markdown="1">

# re-frame2-dataflow

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

**This is just a prototype.**

## What's interesting?

* **A very fast, columnar EAV and Datalog implementation.** A [<s>novel</s>](novel.md) representation of EAV using
  paired vectors enables efficient, vectorised queries without maintaining
  multiple covering indexes. It exploits JavaScript typed arrays,
  compact encodings and optional WebAssembly SIMD.
* **Incrementally maintained Datalog queries.** Drawing on ideas from
  differential dataflow, materialised views update as the underlying
  facts change. Multiple re-frame2 subscriptions can share a view until
  the last subscriber disappears.
* **Small implementation and bundle.** Approximately 3,000 lines of
  ClojureScript. Adding Dataflow to our sample application costs just
  22.5 KiB of gzipped JavaScript, or 24.4 KiB with live queries.

## How does Dataflow relate to re-frame2?

Don't let the name fool you. Like [DataScript](https://github.com/tonsky/datascript),
Dataflow is a standalone ClojureScript database. **It doesn't depend on
re-frame2.**

With the optional adapter, a Datalog query can serve as a re-frame2
subscription. Dataflow keeps the result up to date as the facts change.

One day, re-frame2 might offer that capability directly. I'll probably
rename Dataflow first.

## Acknowledgments

I'd like to thank [Nikita Prokopov](https://github.com/tonsky) for his
inspiring work on [DataScript](https://github.com/tonsky/datascript).
Without it, Dataflow wouldn't exist.

I hope he can one day use some of the techniques developed here to make
DataScript even faster.

</div>
