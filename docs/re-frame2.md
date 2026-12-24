# A live query for the lifetime of a subscription

Keep an immutable database in app-db. A component can subscribe to a query
without writing a view into that database. The first evaluation builds the
answer. Other subscribers in the same frame share it. When the last subscriber
leaves, re-frame2 disposes the reaction and its query plan.

| Need | Use | Lifetime |
| --- | --- | --- |
| One answer | `(d/q query db)` | This call |
| A query for an open screen | `live/query` in `rf/reg-sub` | The shared reaction |
| A result that belongs in every snapshot, possibly feeding other queries | `d/materialise` and `d/view` | Until `d/drop-view` in that branch |

## Register once

The [example](../integration/src/example/team.cljs) stores the current
database at `[::team :current]` and one previous database for undo. Run
the following in an app that has already required that namespace. Install
the adapter when the app first initialises re-frame2.

```clojure
(require '[example.team :as team]
         '[re-frame.core :as rf]
         '[re-frame.substrate.plain-atom :as plain]
         '[re-frame2.dataflow.live :as live])

(rf/init! (live/adapter plain/adapter))

(rf/reg-sub ::above
  {:sensitive [[]]}
  (live/query [::team/team :current]
              '[:find ?e :in $ ?minimum
                :where [?e :salary ?pay] [(>= ?pay ?minimum)]]))
```

The first argument to `live/query` is a vector path into app-db. The
remaining elements of a subscription vector after its ID supply the scalar
`:in` arguments in order. A missing database gives an empty set and releases
any existing plan. Use `[]` if app-db itself is the database.

## Acquire and release

```clojure
(let [frame (rf/make-frame {:initial-events [[::team/start]]})
      opts  {:frame frame}
      a     (rf/subscribe [::above 100000] opts)
      b     (rf/subscribe [::above 100000] opts)]
  (try
    (assert (identical? a b))
    (assert (= #{[102]} @a))
    (rf/dispatch-sync [::team/pay {:edits [[101 105000]]}] opts)
    (assert (= #{[101] [102]} @b))
    (assert (= 1 (:advances (live/status b))))
    (finally
      (rf/unsubscribe a)
      (rf/unsubscribe b)
      (rf/destroy-frame! frame))))
```

Pair each programmatic `rf/subscribe` with one `rf/unsubscribe`. A dependent
subscription such as `::team/headcount` also holds its input until the
dependent is disposed. Two thresholds or two frames have independent
reactions. A subsequent subscription after disposal starts from the then
current data. Neither subscribing nor unsubscribing dispatches an event,
changes a snapshot or consumes an undo slot.

With the plain-atom adapter, an unread subscription is lazy. Dereference
it or attach a watch to activate it. A watch computes on edits and notifies
only when the answer changes. Without a watch, the next read catches up.
Removing a watch leaves the subscription itself owned until unsubscribe.
Use `rf/subscribe-once` for a one-shot subscription or `rf/compute-sub`
for a direct read against a supplied app-db value.

## What gets maintained?

A transaction records its consolidated differences for an observed parent
and its exact child. A live reader seeing that child advances its private
plan and indexes. Unrelated attributes skip the plan. No subscriber runs
inside `d/with`. A failed transaction cannot publish partial changes.

Undo, restore or skipping over several transactions may leave no direct
difference to apply. In that case the next evaluation rebuilds from the
selected snapshot. An equal answer keeps the existing result object. Undo
never brings back a discarded subscription. Each new plan pays the cost of
its first evaluation and its own private indexes, even if a different query
uses the same join key.

`(live/status reaction)` exposes `:builds`, `:advances`, `:skips` and, after
an incremental update, `:last-work`. It returns `nil` before activation or
after disposal. These are work counters, not timings. Weak keys avoid
retaining other snapshots or speculative branches. Disposal removes the
plan's reference to the last database and its private indexes. An application
that retains returned tuples or old app-db values still owns that memory.

The dataflow library has no re-frame runtime dependency. `live/adapter`
wraps the adapter's public derived-value and disposal hooks. Install it once
before creating frames. Without it, the query handler still answers using
`d/q` but cannot retain a plan. The integration tests cover re-frame2's
plain-atom adapter in ClojureScript. Verify the disposal behaviour of your
UI adapter separately.

## Try it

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
REFRAME2_SRC=upstream/implementation/core/src npm run test:integration
```

`REFRAME2_SRC` resolves relative to `integration/`. It can also be an absolute
path to the directory containing `re_frame/core.cljc`.

## What the checks cover

The [pay example](../integration/src/example/smoke.cljs) moves Maya over
the threshold, raises her salary again without changing membership, repeats
a no-op, undoes an edit and branches. Invalid pay in the second row of a
batch leaves both snapshots intact. A further 24 edits check the count and
membership together.

The [lifecycle checks](../integration/src/example/lifecycle.cljs) verify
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
output. These declarations affect trace projection. Live handlers still see
the data. Review [re-frame2's guidance on trace classification](https://github.com/day8/re-frame2/blob/a76a8945390131f82093c926c37f70f356d59feb/docs/core/how-to/keep-secrets-out-of-traces.md)
before connecting a sink or exporting a trace.
