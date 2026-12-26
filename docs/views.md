# Datalog and materialised views

Who should appear in a directory of engineers earning at least $100,000?
A **Datalog query** describes which facts must match and what to return.
A **materialised view** keeps the answer ready to read as the facts change.

We'll use the same query both ways. Then we'll follow one edit through
the calculation to see how the database knows when it can stop. You can
[try the edits in your browser](playground.md) or run the code in a
[fresh ClojureScript REPL](start.md#start-a-clojurescript-repl).
You don't need re-frame2 for either exercise.

## Give Bob two raises

Bob earns $95,000. He gets two $10,000 raises. Our list displays only
employee IDs and names. Which raise changes what you see?
[Run the example](start.md#run-the-examples) to check your prediction.

### 1. Store the three employees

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
(d/pull db [:name] 102)     ;; => {:db/id 102 :name "Bob"}
```

Selecting `:salary` gives all three ID and salary pairs. The pull starts
with a single ID and returns the requested field. Try changing `[:name]`
to `'[*]` to reconstruct Bob's row.

### 2. Ask once with Datalog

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

### 3. Keep the answer in a materialised view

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

Imagine keeping just the first list, `#{[101 "Maya"]}`. A message arrives
saying that employee 102 now earns $105,000. Can you add a name to the list?
You still need to know whether 102 works in Engineering and what to call them.

The query connects a series of steps. Match engineers to salaries, test
the amount, then look up names. That's the **dataflow**. A maintained query
keeps useful information between edits. Here the join remembers the IDs
of engineers, including Bob, even when they earn too little to appear in
the final list. A change to salary can use that information immediately.

The **differential** part is what travels between steps. Each step asks
“How did my output change?” A salary change arrives as two instructions,
remove one copy of the old fact (`−1`) and add one copy of the new one
(`+1`). A step adds the counts for identical outgoing rows in the same
update. If they add up to zero, there's nothing to pass on.

![On the first raise, only Bob's new salary qualifies, so the name lookup receives +1 for ID 102. On the second, both salaries qualify. After dropping the amounts, −1 and +1 for 102 cancel before the lookup.](differential-dataflow.svg)

* **First raise.** We retract Bob's $95,000 salary and add $105,000.
  Only the addition passes the filter. The next step looks up ID `102`
  and adds `[102 "Bob"]` to the list. Maya's row never enters this update.
* **Second raise.** Both $105,000 and $115,000 pass. The query needs
  the amount only for the comparison, so it can now drop it. That leaves
  `−1` and `+1` for the **same ID**. They cancel before the name lookup.
  Even a [second view that counts the list](queries.md#keep-the-same-members)
  has no change to process.

**What if we showed salaries too?** Add `?s` to `:find` and the two
rows have different amounts. They can no longer cancel. Both raises
now change what the reader sees. [Try both raises in the browser](playground.md#predict-which-raise-changes-the-list).

**Is keeping the answer worth it?** A view takes time and memory to build.
For a one-off lookup, use `d/q`. For a screen with frequent edits, compare
the cost of [building and maintaining the view](datascript-benchmarks.md#when-a-maintained-view-pays-off)
with rerunning the same query after every edit.

<details markdown="1">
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
[Try changing his name in the same transaction](queries.md#keep-the-same-members)
to see when the last step has work of its own.

</details>

<details markdown="1">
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

### Which ideas does the library use?

The [original differential dataflow model](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
also tracks *when* each change applies. That lets a computation distinguish
an input update from a new iteration of a loop. This library uses
[signed changes and reusable indexes](queries.md#how-the-maintainer-works)
within one synchronous transaction at a time. It implements those ideas in
ClojureScript. It doesn't require a separate dataflow runtime.

## One list, two readers in re-frame2

A named view is useful when [other queries depend on it](queries.md#compose-views).
It stays in subsequent snapshots until you [drop it](queries.md#remove-a-view).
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
re-frame2 example](re-frame2.md) or see how [different queries can
share an index](re-frame2.md#different-parameters-can-still-share-an-index).

## Run the playground

[Open the playground](https://day8.github.io/re-frame2-dataflow/try/).
It adds three more employees to our directory. Maya and Zoe qualify at
the start. Select **Reset**, give Bob two raises and choose **Verify result**.
Compare the changes to his salary and to the list.

[Continue the walkthrough](playground.md) to explore branches and string
columns, or to run the same playground locally or offline.
