# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with
incrementally maintained Datalog views.

> [!WARNING]
> This is just a prototype.

## What's interesting?

* **A different approach to EAV.** The database stores [one EV table per
  attribute](#how-it-works). This columnar layout enables vectorised
  scans, with optional [WebAssembly SIMD](docs/simd.md) for integer filters.
* **Fast queries.** How many employees are on each team? With 16,384
  employees across 16 teams, our [Chromium benchmark](docs/measurements.md#counting-by-value)
  returns all 16 headcounts in a median of **0.4 ms**.
* **Small codebase and bundle.** The [implementation](docs/design.md#follow-one-edit)
  is about 3,000 lines. In our [sample app](docs/measurements.md#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.
* **Incremental updates.** The library uses ideas from [differential dataflow](#how-differential-dataflow-works)
  to keep [materialised views](#datalog-and-materialised-views) up to date as facts change.
* **Standalone or with re-frame2.** [Query a snapshot directly](#2-ask-once-with-datalog)
  or [share a live query between components](#one-list-two-readers-in-re-frame2).

**[Documentation and tutorials](docs/README.md)**

## How it works

Imagine a directory that lists **engineers earning at least $100,000**.
Bob is an engineer earning $95,000. What does the database need to read
to decide whether to show his name?

### One EV table per attribute

Follow Bob's row in green. His name, department and salary give us
three facts. Read `[102 :salary 95000]` as “employee **102** has a
**salary** of **$95,000**”. That's entity, attribute and value, or **EAV**.

![Three employees have nine facts. Bob's three facts share ID 102. Grouping by attribute puts his name, department and salary in separate tables, each paired with 102.](docs/row-to-columns.svg)

**The attribute is the key to a two-column table.** In the `:salary`
table, every fact has the same attribute. We only need two parallel
vectors, one for entity IDs (**E**) and one for values (**V**).
Our schema declares salaries as integers, so the database can pack
them into a JavaScript `Int32Array`.

### What actually takes up space?

Each table is split into blocks ordered by entity ID. Within a block,
the same position in E and V gives us the two halves of a fact.
Let's look inside the salary block and add an office for each employee
to see what happens when a string repeats.

![Consecutive IDs start at 101, so Bob's ID 102 places his salary 95000 in slot 1. The office block stores Sydney and Perth once and uses the codes 0, 0, 1.](docs/inside-a-block.svg)

* **IDs.** The dashed outlines mark IDs we can calculate. With consecutive
  IDs we store only the first one. Bob's salary is at position `102 − 101 = 1`,
  the second slot. Blocks with gaps store [offsets](docs/storage.md#how-the-block-stores-e).
* **Strings.** The office block stores `"Sydney"` once in a dictionary.
  Its code, `0`, appears twice in the value vector. Scanning three bytes
  finds both Sydney employees. With three different names, the name block
  [needs no code array](docs/storage.md#two-kinds-of-string-column).

### Which names reach the screen?

A **vectorised scan** applies the salary test to a block without building
employee records. JavaScript handles these three salaries. On longer
vectors, [optional WebAssembly SIMD](docs/simd.md) can compare four
32-bit integers at once.

| Test | Matching employee IDs |
| --- | --- |
| Earns at least $100,000 | `101`, `103` |
| Works in Engineering | `101`, `102` |
| Meets both conditions | **`101`** |

Across tables we match **IDs**, since an employee can have a different
position in each table. Only `101` passes both tests, so we look up
just one name, **Maya**. [Trace this query through the columns](docs/storage.md#how-the-query-reads-the-columns).

<details>
<summary>How this layout helps with lookups and edits</summary>

* **Shared field sets.** All three employees have the same attributes.
  Their entries in the entity directory share one immutable set of field
  names. A pull uses it to find the relevant tables. For larger datasets
  the [directory can encode those sets](docs/storage.md#how-the-directory-stores-fields)
  in a byte per ID or omit the codes on a full, uniform page.
* **Selective indexing.** The same EV table supports lookups by ID and
  scans by value. This avoids maintaining [multiple covering indexes](docs/storage.md#reading)
  over the same facts in different orders (EAV, AEV, AVE, VAE).
  You can add a reverse index to an individual attribute for frequent
  exact lookups.
* **Structural sharing.** An edit replaces affected blocks. Snapshots
  [share unchanged data](docs/values.md), so keeping an undo history
  doesn't require copying the whole database on each edit.

</details>

## Datalog and materialised views

So far we've worked out who qualifies by hand. A **Datalog query** describes
which facts must match and what to return. You can ask it once, or keep
the answer as a **materialised view**. Dataflow updates that view as
facts change, so you can read it without running the whole query again.

### Give Bob two raises

Bob earns $95,000. He gets two $10,000 raises. Our directory lists the
IDs and names of engineers earning at least $100,000. Which raise changes
the list?
[Run the example](docs/README.md#run-the-examples) to check your prediction.

#### 1. Store the three employees

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name   {:type :string}
                   :dept   {:type :keyword}
                   :salary {:type :int}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(vec (d/datoms db :salary)) ;; => [[101 120000] [102 95000] [103 105000]]
```

Selecting `:salary` returns the three ID and salary pairs from the diagram.
Try `:name` to see how the same IDs connect the two tables.

#### 2. Ask once with Datalog

Start with a fact we know, `[102 :salary 95000]`. Replace the ID and
salary with variables and we get `[?e :salary ?s]`, a pattern that
matches any employee's salary.

```clojure
(def seniors
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?s]
    [(>= ?s 100000)]
    [?e :name ?name]])

(d/q seniors db) ;; => #{[101 "Maya"]}
```

The quote keeps the query as data. Read `:where` first. Repeating `?e`
means the department, salary and name must belong to the **same employee**.
The comparison tests `?s`. Then `:find` tells us what to keep for each
match. The result is a set of ID and name pairs. Maya is the only match.

#### 3. Keep the answer in a materialised view

`d/q` gives us one answer. `d/materialise` returns a database with the query
and its initial result stored under `:seniors`. Each raise creates a new
snapshot with `d/db-with`. Dataflow uses the changed facts to update the
result, which `d/view` reads directly.

```clojure
(def db0 (d/materialise db :seniors seniors))
(def db1 (d/db-with db0 [{:db/id 102 :salary 105000}]))
(def db2 (d/db-with db1 [{:db/id 102 :salary 115000}]))

(d/view db0 :seniors) ;; => #{[101 "Maya"]}
(d/view db1 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(d/view db2 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(identical? (d/view db1 :seniors) (d/view db2 :seniors)) ;; => true
(= (d/q seniors db2) (d/view db2 :seniors)) ;; => true
```

**The database changed twice. The list changed once.** After the second
raise, `identical?` tells us we still have the very same result object.
How did the database know it could stop early?

## How differential dataflow works

Our query connects a series of steps. Match engineers to salaries,
test the amount, then look up names. That's the **dataflow**. The join
keeps an index of engineers. When Bob gets a raise, it can look up
employee `102` in that index without finding all the engineers again.

The **differential** part is what travels between steps. Each step asks
“How did my output change?” and passes just those changes along. A row
travels with a signed count. `−1` removes one copy and `+1` adds one.
We add the counts for identical rows in the same update. If they add
up to zero, there's nothing to pass on.

![On the first raise, only Bob's new salary qualifies, so the name lookup receives +1 for ID 102. On the second, both salaries qualify. After dropping the amounts, −1 and +1 for 102 cancel before the lookup.](docs/differential-dataflow.svg)

* **First raise.** We retract Bob's $95,000 salary and add $105,000.
  Only the addition passes the filter. The next step looks up ID `102`
  and adds `[102 "Bob"]` to the list. Maya's row never enters this update.
* **Second raise.** Both $105,000 and $115,000 pass. The query needs
  the amount only for the comparison, so it can now drop it. That leaves
  `−1` and `+1` for the **same ID**. They cancel before the name lookup.
  Even a [second view that counts the list](docs/queries.md#keep-the-same-members)
  has no change to process.

**What if we showed salaries too?** Add `?s` to `:find` and the two
rows have different amounts. They can no longer cancel. Both raises
now change what the reader sees. [Try both raises in the browser](docs/playground.md#predict-which-raise-changes-the-list).

<details>
<summary>Trace the signed changes in a transaction report</summary>

Replay each raise with `d/with` to inspect the changes. The four numbers
count the rows each step passes on after combining matching changes.
They follow the four clauses in `:where`, from department to name.

```clojure
(def first-raise (d/with db0 [{:db/id 102 :salary 105000}]))
(def second-raise (d/with db1 [{:db/id 102 :salary 115000}]))

(get-in first-raise [:changes :salary])            ;; => {[102 95000] -1, [102 105000] 1}
(get-in first-raise [:work :seniors :stage-deltas]) ;; => [0 2 1 1]
(:view-changes first-raise)                        ;; => {:seniors {[102 "Bob"] 1}}

(get-in second-raise [:changes :salary])            ;; => {[102 105000] -1, [102 115000] 1}
(get-in second-raise [:work :seniors :stage-deltas]) ;; => [0 2 0 0]
(:view-changes second-raise)                        ;; => {}
```

The first zero means Bob's department didn't change. The salary step
can still match both salary changes against the existing engineers.
[Try changing his name in the same transaction](docs/queries.md#keep-the-same-members)
to see when the last step has work of its own.

</details>

<details>
<summary>What if Bob changed departments instead of getting the second raise?</summary>

Start again at `db1`. Move Bob to Sales and compare the two lists.

```clojure
(def moved (d/db-with db1 [{:db/id 102 :dept :sales}]))
(d/view moved :seniors) ;; => #{[101 "Maya"]}
(d/view db1 :seniors) ;; => #{[101 "Maya"] [102 "Bob"]}
(:salary (d/pull db2 [:salary] 102)) ;; => 115000
```

Holding on to `db1` is enough to undo the transfer. A long history retains
the changed blocks, indexes and results of each version.

</details>

The [original differential dataflow model](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
also tracks *when* each change applies. That lets a computation distinguish
an input update from a new iteration of a loop. This library uses
[signed changes and reusable indexes](docs/queries.md#how-the-maintainer-works)
within one synchronous transaction at a time.

## One list, two readers in re-frame2

A named view is useful when [other queries depend on it](docs/queries.md#compose-views).
It stays in subsequent snapshots until you [drop it](docs/queries.md#remove-a-view).
What if only the directory screen needs it?

Imagine a list of names and a badge showing how many people are on that
list. In re-frame2, **the subscription can own the view**. Both components
share the work and the last reader to leave releases it. You can use the
same Datalog query without calling `d/materialise`.

Store `db` from step 1 at `:directory` in re-frame2's application state,
`app-db`. A pay event replaces the snapshot there with the result of
`d/db-with`. The event handler needs to know only about salaries.

In your re-frame2 app, use `re-frame.core` as `rf` and
`re-frame2.dataflow.live` as `live`. At startup, wrap your usual
adapter with `live/adapter`. Register the query from step 2 as a subscription.

```cljs
(rf/init! (live/adapter adapter))

(rf/reg-sub ::seniors
  (live/query [:directory] seniors))
```

`[:directory]` locates the database in `app-db`. The list displays the
result of `[::seniors]` and the badge counts its rows.

| What happens on screen | What the readers share |
| --- | --- |
| Both subscribe in the same frame. | The first read builds one shared result. The list shows Maya and the badge reads 1. |
| Bob gets his first raise. | The list gains Bob. The badge counts two rows. |
| Bob gets his second raise. | The readers get the same result object. The list and count stay the same. |
| The list unsubscribes. | The badge still uses the query. |
| The badge unsubscribes too. | re-frame2 releases the plan. A later subscriber starts from the current facts. |

With the plain-atom adapter, a watch on the subscription receives **one
notification for two raises**. Subscribing and unsubscribing leave the
database and undo history untouched. [Follow two readers in a running
re-frame2 example](docs/re-frame2.md) or see how [different queries can
share an index](docs/re-frame2.md#different-parameters-can-still-share-an-index).

## Run the playground

The playground adds three employees to the directory. Maya and Zoe
qualify at the start. After [setup](docs/README.md#run-the-examples),
run `npm run demo` and open
[localhost:8097](http://localhost:8097). Select **Reset**, give Bob two
raises and choose **Verify result**. Compare the changes to his salary and
to the list. [Continue the walkthrough](docs/playground.md) to explore
branches and string columns.

For a single offline file, run `npm run build` and open
`out/re-frame2-dataflow.html`. The whole example runs in your browser.

## Use it in a project

With a sibling checkout, add the following entry to a tools.deps project.
For a standalone shadow-cljs project, include `"../re-frame2-dataflow/src"`
in `:source-paths`. The library needs only ClojureScript at runtime.

```edn
{:deps {day8/re-frame2-dataflow {:local/root "../re-frame2-dataflow"}}}
```

## Scope

The current API is experimental. It implements a Datalog subset with explicit
IDs and attribute types. Queries return sets of tuples. Recursion is limited
to transitive closure. Execution is synchronous in one JavaScript realm.
The database has no server, background thread, persistent log or automatic
history retention. Large updates and joins can block a browser's main thread.

Like [DataScript](https://github.com/tonsky/datascript), this library treats
the database as an immutable value. The test suite uses DataScript to
cross-check queries that both libraries support.
See [Coming from DataScript](docs/datascript.md) before porting an application.

## Checks

```sh
npm test
npm run test:release
npm run build
npx playwright install chromium
npm run test:browser
npm run bench
npm run bench:browser
```

The [re-frame2 integration check](docs/re-frame2.md) and `npm run size`
additionally require the re-frame2 core sources. [MIT licence](LICENSE).
