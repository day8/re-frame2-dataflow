---
title: Columnar EAV and materialised views
hide:
  - navigation
  - path
---

<div class="df-home" markdown="1">

# re-frame2-dataflow

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

**This is just a prototype.**

## What's interesting?

* **Columnar EAV for fast Datalog queries.** [One pair of vectors per
  attribute](#one-ev-table-per-attribute) enables vectorised scans with
  JavaScript typed arrays and optional [WebAssembly SIMD](simd.md).
* **Shared materialised views.** The library uses ideas from
  [differential dataflow](#two-raises-one-change) to update query results
  incrementally. [re-frame2 subscriptions](#sharing-a-view-in-re-frame2)
  can share a view until the last reader leaves.
* **Small codebase and bundle.** The [implementation](design.md#follow-one-edit)
  is about **3,000 lines**. In our [sample app](measurements.md#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.

## One EV table per attribute

Imagine a staff directory with a list of **engineers earning at least
$100,000**. Bob is an engineer earning $95,000. How does the database decide whose names
to show, and what happens when Bob gets a raise?

Start with one row per employee. Each cell gives us a fact. Bob's salary
is `[102 :salary 95000]`. The row ID identifies the **entity**, the column
heading names the **attribute**, and the cell contains the **value**.

![Three employee rows become nine EAV facts. Bob's three facts share entity ID 102. His salary is highlighted in green.](row-to-eav.svg)

Every salary fact repeats `:salary`. Make that attribute a key in a
dictionary and each entry in its table needs only an entity ID and a
value. That's **one EV per A**. Follow Bob's salary down the right side
of the diagram.

![The attribute dictionary points to one two-column table per attribute. Read down the salary table to get IDs 101, 102, 103 and values 120000, 95000, 105000.](attribute-map.svg)

Read down each column of the salary table. You now have **two parallel
vectors**. Bob's ID is second in one vector and his salary is second in
the other. To find salaries of $100,000 or more, scan the values and read
the IDs at the matching positions. We get `101` (Maya) and `103` (Nora).
Only Maya works in Engineering.

This layout lets us use techniques from analytical databases in the
browser. We can pack salaries into a typed array, infer consecutive IDs
from their positions and [encode repeated strings as small integers](tour.md#inside-an-ev-table).
On long integer vectors, WebAssembly SIMD can compare four salaries at once.

[Explore the storage design](tour.md#why-keep-facts-in-several-orders),
including how a [pull rebuilds Bob's row](tour.md#how-does-a-pull-put-bobs-row-back-together).

## Datalog and materialised views

Here's the directory's query. The three fact patterns share `?e`, tying the
department, salary and name to the same employee. The `:find` line asks
for just the ID and name.

```clojure
(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])
```

Ask once with `(d/q seniors db)` and you get `#{[101 "Maya"]}`.
If the list needs to stay up to date, `(d/materialise db :seniors seniors)`
returns a new database with the query and its result stored together.
That's a **materialised view**. As you edit the database, each new
snapshot carries the updated answer.

### Two raises, one change

Give Bob two $10,000 raises. Which one changes the list?

Dataflow removes the old salary (−1) and adds the new one (+1).
Each step of the query passes on only the changes to its own output.
That's the idea we borrow from **differential dataflow**.

![On the first raise only the new salary qualifies, adding Bob to the list. On the second, the two changes for ID 102 cancel before the name lookup.](differential-dataflow.svg)

* **$95,000 to $105,000.** Only the new salary qualifies. The view looks
  up Bob's name and adds `[102 "Bob"]` alongside Maya.
* **$105,000 to $115,000.** Both salaries qualify. Once the comparison
  is done, we can drop the amounts. The two changes for ID `102`
  cancel out before the name lookup. The view keeps the same
  result object.

What if the list also displayed salaries? Adding `?s` to `:find` makes
the two amounts part of the result. Now **both** raises change the list.

### Sharing a view in re-frame2

A list of names and a badge showing the count can subscribe to the same
query. The first reader creates the view. The second shares it. Close the
list and the badge keeps the view alive. When the last reader unsubscribes,
re-frame2 releases it. The application can use the query directly, without
calling `d/materialise`.

[Try the two raises in the playground](try/), [run the example in a REPL](views.md)
or [connect a query to re-frame2](re-frame2.md).

</div>
