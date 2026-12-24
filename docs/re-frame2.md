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

Use Node 24 and JDK 21 with sibling checkouts named `re-frame2-dataflow`
and [`re-frame2`](https://github.com/day8/re-frame2/tree/a76a8945390131f82093c926c37f70f356d59feb).
The integration build reads `re-frame2/implementation/core/src` and the React
package from the sibling implementation. Run `npm ci` in that implementation
if you have not installed its dependencies. Run these commands starting at
the dataflow repository root.

```sh
npm ci
cd integration
node ../node_modules/shadow-cljs/cli/runner.js compile smoke
node .shadow-cljs/smoke.js
```

The child build uses the parent's installed compiler. Shadow may warn that
`shadow-cljs` is absent in `integration`. It writes its own output there.

## Follow the changes

The query selects engineers earning at least $100,000. The event handler
updates one employee's salary using `d/db-with`. It returns a single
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

The check uses `dispatch-sync` to examine each transition. It dereferences a
live subscription and releases it in `finally` before destroying the frame.
The identity check covers reuse of a result. It makes no claim about
component render counts or how often a particular UI adapter runs a selector.

## Use it in a view

In a UI project, require `[example.team :as team]`, register the handlers
before creating your frame, and put `[::team/start]` in the frame's
`:initial-events`. In a view that has captured the frame's `dispatch` and
`subscribe` functions, the read and the button action look like this.

```clojure
@(subscribe [::team/headcount])
(dispatch [::team/pay {:id 101 :salary 100000}])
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
and also marks the salary field on the event and the membership subscription's
output. These declarations affect trace projection. Live handlers still see
the data. Review [re-frame2's guidance on trace classification](https://github.com/day8/re-frame2/blob/a76a8945390131f82093c926c37f70f356d59feb/docs/core/how-to/keep-secrets-out-of-traces.md)
before connecting a sink or exporting a trace.
