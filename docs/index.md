---
title: Datalog in the browser
hide:
  - navigation
  - toc
  - path
---

<div class="df-home" markdown="1">

<div class="df-hero" markdown="1">
<div class="df-intro" markdown="1">

<span class="df-label">ClojureScript · Prototype</span>

# Datalog in the browser

Store facts in compact columns. Query an immutable snapshot or keep a result current as the data changes. Use Dataflow on its own or share live queries in re-frame2.

[Take the tour](tour.md){ .md-button .md-button--primary }
[Try the playground ↗](try/){ .md-button }

</div>
<div class="df-example" markdown="1">

<span class="df-label">Inside a live query</span>

## Which engineers earn $100,000 or more?

| Bob’s pay | People on the list |
| --- | --- |
| $95,000 | Maya |
| $105,000 | Maya + Bob |
| $115,000 | Maya + Bob |

[Why two raises change the list only once →](views.md#how-differential-dataflow-works)

</div>
</div>

## Find your starting point

<div class="df-links" markdown="1">

- [**Run the examples**](start.md) Set up a REPL and try the checked examples in the guides.
- [**Write a query**](queries.md) Match facts, join attributes and maintain a result through edits.
- [**Build with re-frame2**](re-frame2.md) Let two components share a query until the last reader leaves.
- [**Explore columnar storage**](storage.md) Follow one salary from an EAV fact to a pair of vectors.
- [**Move from DataScript**](datascript.md) Check supported query forms, API differences and limitations.
- [**Compare performance**](datascript-benchmarks.md) Compare browser timings and inspect the benchmark code.

</div>

</div>
