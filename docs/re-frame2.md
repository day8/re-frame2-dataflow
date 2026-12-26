# Using Dataflow with re-frame2

**re-frame2 is optional.** You can [query a database and maintain views](views.md)
in plain ClojureScript. With re-frame2, you can give a view the same
lifetime as the components that need it.

In re-frame2, a **subscription** gives a component a value derived from
application state. A component can stop following it when it leaves the
screen. Here the derived value is the result of a Datalog query.

If you know `rf/reg-sub`, the change is in the handler. With
`live/adapter` installed, `live/query` can [update the previous answer](views.md#how-differential-dataflow-works)
when an employee's salary changes. Your event handler just stores the new
database value. The subscription owns the work needed to maintain the list.
Neither component needs to calculate which rows to add or remove.

| Need | Use | Lifetime |
| --- | --- | --- |
| One answer | `(d/q query db)` | This call |
| A query for an open screen | `live/query` in `rf/reg-sub` | The shared reaction |
| A result that belongs in snapshots or feeds another query | `d/materialise` and `d/view` | Until `d/drop-view` in that branch |

## One list, two readers in re-frame2

The [directory query](views.md#2-ask-once-with-datalog) lists engineers
earning at least $100,000. A badge beside the list counts the names.
Maya already qualifies. Bob earns $95,000 and gets two $10,000 raises.

Both components can share the query without calling `d/materialise`.
Store the [initial database](views.md#1-store-the-three-employees) at
`:directory` in re-frame2's application state, `app-db`. A pay event
replaces the snapshot there with the result of `d/db-with`.

In your re-frame2 app, use `re-frame.core` as `rf` and
`re-frame2.dataflow.live` as `live`. At startup, wrap your usual
adapter with `live/adapter`. Register the `seniors` query as a subscription.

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
re-frame2 example](#try-it) or see how [different queries can
share an index](#different-parameters-can-still-share-an-index).

## Try it

The integration example uses a separate two-person database. We'll
subscribe twice in the same frame, change a salary and release both
readers. The query should stay active until the last reader leaves.

Use Node 24 and JDK 21. If you already have a sibling `re-frame2` checkout,
run these commands from the dataflow repository root. The test reads
`../re-frame2/implementation/core/src`. The compiler and React come from
this repository's development dependencies.

```sh
npm ci
npm run test:integration
```

The test prints `PASS re-frame2 subscriptions` followed by the behaviours
it checked. Shadow may warn that the child project has no local compiler.
The command uses the root installation and writes to `integration/.shadow-cljs`.

### Reproduce the pinned CI build

CI checks out [the re-frame2 core source](https://github.com/day8/re-frame2/tree/a76a8945390131f82093c926c37f70f356d59feb/implementation/core/src)
at a fixed revision. A fresh checkout can reproduce this setup without the
rest of the re-frame2 implementation or its dependencies. In a POSIX shell,
start with an unused `integration/upstream` path.

```sh
npm ci
git init integration/upstream
git -C integration/upstream remote add origin https://github.com/day8/re-frame2.git
git -C integration/upstream sparse-checkout set --no-cone '/implementation/core/src/'
git -C integration/upstream fetch --depth=1 --filter=blob:none origin a76a8945390131f82093c926c37f70f356d59feb
git -C integration/upstream checkout --detach FETCH_HEAD
export REFRAME2_SRC=upstream/implementation/core/src
npm run test:integration
```

`REFRAME2_SRC` resolves relative to `integration/`. It can also be an absolute
path to the directory containing `re_frame/core.cljc`.

## Follow two readers

The [example namespace](https://github.com/day8/re-frame2-dataflow/blob/main/integration/src/example/team.cljs) belongs to
the integration project. The library's `src` directory does not contain
`example.team`. To step through this lesson interactively, run these commands
from the dataflow project root after the integration check. Keep the same
`REFRAME2_SRC` setting if you used the pinned checkout.

```sh
cd integration
node ../node_modules/shadow-cljs/cli/runner.js node-repl
```

Wait for `ready!`. In this fresh REPL, load the existing registrations and
install the decorated plain-atom adapter once.

```clojure
(require '[example.team :as team])
(require '[re-frame.core :as rf])
(require '[re-frame.substrate.plain-atom :as plain])
(require '[re-frame2.dataflow.live :as live])
(rf/init! (live/adapter plain/adapter))
```

The wrapper matters. Without it, the handler can still return correct
answers by running a fresh `d/q`. In a debug build, each `live/query`
handler warns once if it reads a database outside a managed reaction.
To check that the subscription is maintaining the result, look for one
build and an advance in
[`live/status`](#inspect-a-subscription) after the edit in step 2.

### 1. Locate the data and the query

The `::team/start` event creates a database with Maya (101) earning $99,000
and Eli (102) earning $120,000. The current snapshot lives at
`[::team/team :current]` in app-db. With the alias above, `::team/team`
expands to `:example.team/team`.

Here is the registration you loaded, shown in its original namespace.
**Read it only.** The unqualified `::team` here refers to the same key.

```clojure
(rf/reg-sub ::earners
  {:sensitive [[]]}
  (live/query [::team :current]
              '[:find ?e :in $ ?minimum
                :where [?e :salary ?pay] [(>= ?pay ?minimum)]]))
```

The vector path locates the database. Values after the subscription ID
supply the scalar `:in` arguments in order. `::team/earners` returns IDs
across all departments. A separate subscription, `::team/members`, returns
IDs and names of qualifying engineers. `::team/headcount` counts that list.

### 2. Subscribe twice and make one edit

Paste the whole block. Before running it, predict which IDs will appear in
the first and second sets. Do both subscribers need to build a plan?

```clojure
(let [frame (rf/make-frame {:initial-events [[::team/start]]})
      opts  {:frame frame}
      a     (rf/subscribe [::team/earners 100000] opts)
      b     (rf/subscribe [::team/earners 100000] opts)]
  (try
    (let [before @a]
      (rf/dispatch-sync [::team/pay {:edits [[101 105000]]}] opts)
      (let [after @b]
        [(identical? a b) before after
         (select-keys (live/status b) [:builds :advances])]))
    (finally
      (rf/unsubscribe a)
      (rf/unsubscribe b)
      (rf/destroy-frame! frame))))
;; => [true #{[102]} #{[101] [102]} {:builds 1 :advances 1}]
```

The same frame and concrete subscription vector give the two readers one
reaction. With the plain-atom adapter, the first dereference or watch builds
the result. The edit advances it once. The first unsubscribe leaves one
reader. The second disposes the reaction. A later subscription starts with
the then current facts. Enter `:repl/quit` to leave the REPL.

**Try a variation.** Change both thresholds to `110000`. Both reads now
return `#{[102]}`. The salary changed, so the plan still advanced. A watch
would receive no change to its answer. The
[lifecycle check](https://github.com/day8/re-frame2-dataflow/blob/main/integration/src/example/lifecycle.cljs) tests this
distinction, including subscriptions that share an input.

### 3. Transfer the pattern to an application

* At app startup wrap the adapter you install with `live/adapter`.
  The dataflow library has no re-frame runtime dependency.
* In an event handler update the database with `d/db-with`. A query handler
  should never write a view into app-db. Pass `[]` as the path if app-db is
  itself the database. A missing database releases the plan and yields `#{}`.
* In a component use your adapter's usual subscription lifecycle. This
  example uses `dispatch-sync` to make a test deterministic. Use normal
  dispatch for UI events. Verify unmount behaviour in your own UI adapter.
  These tests use plain-atom in ClojureScript.
* For each programmatic `rf/subscribe` call, call `rf/unsubscribe` once.
  Removing a watch leaves your subscription active. A dependent such as
  `::team/headcount` also owns its input until the dependent is disposed.
  For a single answer use `rf/subscribe-once` or supply an app-db value to
  `rf/compute-sub`.

## Different parameters can still share an index

Consider eight subscriptions for eight different teams. They need distinct
answers. Each looks up employees by the same column, so they can share one
index. A new application might register this handler for its own `:team`
attribute and `[:directory :current]` database path.

```clojure
(rf/reg-sub ::by-team
  {:sensitive [[]]}
  (live/query [:directory :current]
              '[:find ?e :in $ ?team :where [?e :team ?team]]))
```

The first active plan builds the missing lookup. Later plans reuse it while
the source column and key positions are identical. After an edit, the first
reader to see the changed column updates the index. Other readers on the
same version reuse that work. A reader still looking at an older version
has its own correct index. The last user of a temporary index releases it.

A declared reverse index (`:index? true`) stays in the database even with
no subscribers. This costs work at load and edit time but can make the
first lookup cheaper. See [the one- and eight-subscription benchmark](measurements.md#sharing-live-indexes).

## What happens if the screen misses edits?

With a watch, plain-atom evaluates on each change. Without a watch, a read
can skip several database versions. A direct child always carries the
transaction's complete difference for an active reader. For a short gap
the engine combines signed changes and advances once. A raise followed by
a reversal can cancel completely. No intermediate answer is delivered.

The current limit for a longer gap is eight transactions and 256 signed
row changes in total, counting derived and named outputs as well. A
replacement normally counts as two changes. These are limits on the
optimisation. If either limit is exceeded, or after undo, restore or an
unrelated branch switch, the next read rebuilds from the selected snapshot.
The database stays correct at any gap size.

## Inspect a subscription

`(live/status reaction)` returns `nil` before the first evaluation or after
disposal. It exposes work counts without returning facts or query arguments.

| Field | What to check |
| --- | --- |
| `:builds` | Initial evaluations and rebuilds from the facts |
| `:advances` and `:skips` | Incremental updates and changes with no relevant net input |
| `:last-batches` | How many transactions the last incremental handoff covered |
| `:last-work` | Work on the last advance, including stage counts for joins |
| `:indexes` | Extra lookups, their owner and distinct key counts. `:readers` counts plans sharing a live lookup. A built-in reverse index does not add an entry. |

Neither undo nor serialisation restores discarded subscriptions. Old
snapshots and returned tuples held by the application still consume memory.

## What the checks cover

The [pay example](https://github.com/day8/re-frame2-dataflow/blob/main/integration/src/example/smoke.cljs) moves Maya over
the threshold, raises her salary again without changing membership, repeats
a no-op, undoes an edit and branches. Invalid pay in the second row of a
batch leaves both snapshots intact. A further 24 edits check the count and
membership together.

The [lifecycle checks](https://github.com/day8/re-frame2-dataflow/blob/main/integration/src/example/lifecycle.cljs) verify
sharing, disposal, one-shot reads, watches, argument and frame isolation,
skipped edits, dependent subscriptions and frame destruction. They also
check that a subsequent transaction finds no live reader after release.
The [browser size check](measurements.md#browser-bundle-size) exercises
a small interactive app in Chromium.

## Keep snapshots in memory

Treat a database value as opaque. It contains references to private buffers.
A printed app-db or a JSON copy cannot restore those buffers. For persistence
or server rendering, use [snapshot and restore](values.md#save-and-restore)
to transfer the supplied facts and recreate the views.

The example classifies the app-db path holding both snapshots as sensitive
and also marks the edit batch on the event and the membership subscription's
output. These declarations affect trace projection. Subscription arguments
can still appear in traces. Live handlers still see the data.
Review [re-frame2's guidance on trace classification](https://github.com/day8/re-frame2/blob/a76a8945390131f82093c926c37f70f356d59feb/docs/core/how-to/keep-secrets-out-of-traces.md)
before connecting a sink or exporting a trace.
