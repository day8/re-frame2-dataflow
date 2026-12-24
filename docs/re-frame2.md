# A materialised subscription in re-frame2

A pay change can update an employee without changing the list on screen.
The [example registration namespace](../integration/src/example/team.cljs)
keeps the current database and a single undo slot in the frame's app-db.
It registers two subscriptions. One reads the current set of qualifying
employees. The other counts the members of that set.

The dataflow library itself has no re-frame dependency. The optional
[headless consumer](../integration/src/example/smoke.cljs) runs those
registrations against the real re-frame2 core with its plain-atom adapter.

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

## Follow the changes

The query selects engineers earning at least $100,000. The event handler
submits the batch of pay edits with one `d/db-with` call. It returns a single
`{:db ...}` effect with the new snapshot and its predecessor. Neither
subscription has to rerun the query.

| Event | Maya's salary | Members | What the check verifies |
|---|---:|---|---|
| Initialise | $99,000 | Eli | The query is materialised once |
| Raise to threshold | $100,000 | Maya, Eli | The membership changes and the count becomes two |
| Raise again | $110,000 | Maya, Eli | Both the database and the subscription return the same set object as before |
| Repeat the last edit | $110,000 | Maya, Eli | A no-op keeps the database identity and preserves the undo slot |
| Undo | $100,000 | Maya, Eli | The exact earlier database object is restored |
| Branch | $98,000 | Eli | Editing after undo leaves the retained snapshots intact |
| Raise Maya but send invalid pay for Eli | $98,000 | Eli | The entire transaction fails. Both the active snapshot and undo slot survive |
| Undo, then change pay 24 times | varies | varies | Both subscriptions stay live and agree on every edit |

The check uses `dispatch-sync` to examine each transition. It retains both
subscriptions and releases them in `finally` before destroying the frame.
The identity check covers reuse of a result. It makes no claim about
component render counts or how often a particular UI adapter runs a selector.

## Use it in a view

In a UI project, require `[example.team :as team]`, register the handlers
before creating your frame, and put `[::team/start]` in the frame's
`:initial-events`. In a view that has captured the frame's `dispatch` and
`subscribe` functions, the read and the button action look like this.

```clojure
@(subscribe [::team/headcount])
(dispatch [::team/pay {:edits [[101 100000]]}])
(dispatch [::team/undo])
```

In this sample, a salary change replaces the undo slot. Retaining a longer
history also retains old blocks and view state. Choose a history bound for
your application.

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
