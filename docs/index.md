---
title: Columnar EAV and materialised views
hide:
  - navigation
  - path
---

<div class="df-home" markdown="1">

# re-frame2-dataflow

**re-frame2-dataflow** is an immutable, in-memory database for ClojureScript.
Use it on its own in the browser or with re-frame2.

Imagine a staff directory. A list shows engineers earning at least $100,000.
A badge shows how many qualify. You want to describe that rule once, keep both
in sync when someone gets a raise, and allow undo.

Dataflow lets you write the rule as a **Datalog query**. You can ask it once
or keep the answer up to date as facts change. Each edit gives you a new
database value. Keep the old one and you can go back.

**This is just a prototype.**

## What's interesting?

* **Columnar EAV for fast Datalog queries.** [One pair of vectors per
  attribute](#one-ev-table-per-attribute) lets a salary filter scan just
  salaries. The browser can process them in batches using typed arrays and
  optional [WebAssembly SIMD](simd.md).
* **Shared materialised views.** A list and a badge can [share one answer](#sharing-a-view-in-re-frame2).
  Ideas from [differential dataflow](#two-raises-one-change) let the library
  update it by following just the facts that changed.
* **Small codebase and bundle.** The [implementation](design.md#follow-one-edit)
  is about **3,000 lines**. In our [sample app](measurements.md#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.

## One EV table per attribute

Bob is an engineer earning $95,000. Start with one row per employee and
read the highlighted cell as a sentence. “Employee 102 earns $95,000.”
We can write that fact as `[102 :salary 95000]`. The row ID identifies the
**entity**, the column heading names the **attribute**, and the cell
contains the **value**. That's EAV.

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

If you know EAV indexes, this gives you [attribute-first access like AEV](tour.md#why-keep-facts-in-several-orders).
For a value search, you can scan the column or [index that attribute](storage.md#lookup-by-value).
To [rebuild Bob's row](tour.md#how-does-a-pull-put-bobs-row-back-together),
a small directory tells you which attributes he has.

## Datalog and materialised views

Turn the fact `[102 :salary 95000]` into a question by leaving two blanks,
`[?e :salary ?s]`. Which employee and salary fit here? In Datalog a name
starting with `?` stands for a value to find.

Read `:where` first. Repeating `?e` means the department, salary and name
must belong to the same employee. The `:find` line asks for the ID and name.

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

Give Bob two $10,000 raises. Which one changes the list? You could run the
query again after each edit and compare the finished lists. A maintained
query can stop much earlier.

Think of the query as three steps. Find the engineers, check their salaries,
then look up their names. Each step remembers what it needs and tells the
next step only what changed. A raise removes the old salary (−1) and adds
the new one (+1).

![On the first raise only the new salary qualifies, adding Bob to the list. On the second, the two changes for ID 102 cancel before the name lookup.](differential-dataflow.svg)

* **$95,000 to $105,000.** Only the new salary qualifies. The view looks
  up Bob's name and adds `[102 "Bob"]` alongside Maya.
* **$105,000 to $115,000.** Both salaries qualify. Once the comparison
  is done, we can drop the amounts. The two changes for ID `102`
  cancel out before the name lookup. The view keeps the same
  result object.

That sequence of steps is the **dataflow**. Passing changes between them
and cancelling opposite changes is the [idea we borrow from differential
dataflow](views.md#how-differential-dataflow-works).

What if the list also displayed salaries? Adding `?s` to `:find` makes
the two amounts part of the result. Now **both** raises change the list.

### Sharing a view in re-frame2

In re-frame2, a **subscription** lets a component follow a value derived
from application state. The list and badge can subscribe to the same query.
The list displays the rows. The badge counts them. After Bob's first raise,
both update. After the second, both can keep their previous answer.

Register the query with [`live/query`](re-frame2.md). The first reader
creates the view and the second shares it. Close the list and the badge
keeps the view alive. When the last reader unsubscribes, re-frame2 releases
it. Only the database goes into application state, so undoing an edit
doesn't reopen a subscription.

## When does it pay off?

Consider a larger version of the directory. In one [Chromium run](datascript-benchmarks.md#fresh-queries-and-transactions),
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

[Try the two raises in the playground](try/), [run the example in a REPL](views.md)
or [connect a query to re-frame2](re-frame2.md).

</div>
