# Dataflow engineering guide

The [public API](src/re_frame2/dataflow.cljs) has two Datalog query paths.
Both use [`query/compile-query`](src/re_frame2/dataflow/query.cljs).
A fresh `d/q` runs `query/batch`. Named views and managed subscriptions
build a plan with [`flow/prepare`](src/re_frame2/dataflow/flow.cljs)
and update it with `flow/advance`.

## Invariants

1. **Snapshots.** Never mutate published buffers or indexes. An edit,
   successful or otherwise, leaves the parent and sibling branches intact.
2. **Storage.** Each attribute has one table of unique entity–value pairs
   ordered by entity ID. E and V align within a block. Missing facts occupy
   no rows.
3. **Changes.** Sum signed weights for equal rows. Drop zeros. The resulting
   support count must be a nonnegative safe integer.
4. **Multiplicity.** Add a distinct row on its first match and remove it
   when its last match disappears. Include `:with` variables when
   deduplicating aggregate inputs.
5. **Publication.** Apply base edits together, then update views and
   read-only derived attributes in dependency order. Publish atomically.
6. **Results.** A maintained answer must equal a fresh query on the same
   snapshot. Preserve its object identity when only internal state changes.

## Follow one edit

The [pipeline test](test/re_frame2/dataflow/flow_perf_test.cljs) lists IDs
and names of engineers with pay ≥ 100. Ada (ID 1) gets a raise from 120 to 121.

1. `d/with` calls [`facts/transaction`](src/re_frame2/dataflow/facts.cljs).
   The change to `:pay` is `{[1 120] -1, [1 121] 1}`.
2. `facts/publish` calls [`storage/apply-delta`](src/re_frame2/dataflow/storage.cljs).
   Copy the pay block's V buffer. Ada still has the same set of attributes,
   so the [directory](src/re_frame2/dataflow/directory.cljs) stays shared.
3. `finish` updates join indexes and calls `step-plan` for each view.
   In `flow/advance`, both pay values pass. Once `prune` drops pay, the
   two changes cancel. The name lookup has no work.

The report's `[:work :staff :stage-deltas]` counts changed bindings per stage.

| Edit | Department | Pay | Predicate | Name |
| --- | ---: | ---: | ---: | ---: |
| Raise only | 0 | 2 | 0 | 0 |
| Same raise and rename Ada to Amy | 0 | 2 | 0 | 2 |

**Skip idle stages individually.** A later input can change independently.
Keep new left bindings even when the join has no matches yet.

For positive joins, `advance-step` computes `(ΔL ⋈ R_new) + (L_old ⋈ ΔR)`
to count simultaneous changes once. For negation, compare match existence
before and after the whole edit. [`project/advance`](src/re_frame2/dataflow/project.cljs)
consolidates support changes before updating aggregates.

## Which work can disappear?

| Known condition | Safe shortcut | Limit |
| --- | --- | --- |
| All strings in a block are distinct | Use positions as codes | Repeats need explicit codes |
| A text predicate compares against a constant | Test dictionary entries once | A comparison between columns needs both values |
| Filters need only entity membership | Intersect sorted, distinct IDs | Keep values used by later clauses, output or `:with` |
| A single indexed equality supplies the answer | Count or enumerate the ID set directly | Ordered intersections need sorted IDs |
| A count tests only field presence | Use a single-valued column's row count or sum field-set populations | Scan when field sets are too numerous |
| Only children of selected parents are counted | Sum reverse bucket sizes for a single-valued reference | Multiple parents can count a child twice |
| Blocks cover the same consecutive IDs | Combine an integer scan with a code test or grouping | On any mismatch, discard partial counts and match by ID |
| A replacement preserves entity positions | Share the E buffer | Equal row counts alone do not guarantee alignment |

### Returning several fields

For a fresh query on one unbound entity, `projection-columns` moves
independent filters ahead of output fields. `project-columns` reads
by ID. A missing field rejects the row. A stored `false` survives.
Shared value variables, multi-valued fields and expressions that can
throw rule out this shortcut.

### An example with two different counts

Ada has tags `blue` and `black`. Bob has `blue`. Counting by tag gives
`blue → 2` and `black → 1`. Counting people with a tag starting with
`bl` gives **2**. Each EV pair is unique, but Ada matches twice.

For per-value counts, `storage/value-counts` reads reverse-index sizes
or scans V. For encoded columns it counts codes within each block and
merges by value. For a headcount, deduplicate IDs first.

### Counting a selection by department

For an integer salary threshold, `grouped-matches` can feed matching
positions into department counters when blocks align. Otherwise,
`selected-counts` matches distinct qualifying IDs to department rows.
Keep each ID until all its departments have contributed. Merge counters
by department name because codes are local to each block.

## Ownership of live work

* [`live.cljs`](src/re_frame2/dataflow/live.cljs) gives each managed reaction
  its own plan, bindings, support counts and result. Outside a managed
  reaction, `live/query` runs a fresh `d/q`.
* [`shared.cljs`](src/re_frame2/dataflow/shared.cljs) reuses database indexes
  first. Share temporary right-side indexes only for the same immutable
  source object, source name and ordered key positions. After successful
  evaluation, retain new references before releasing old ones. The last
  release removes the temporary index.
* [`transition.cljs`](src/re_frame2/dataflow/transition.cljs) tracks changes
  by snapshot identity. An active reader gets the full direct edit.
  Longer paths have a budget of eight batches and 256 signed row changes.
  If no handoff exists, rebuild from the requested snapshot.

Check [branching histories](test/re_frame2/dataflow/properties_test.cljs)
for snapshot correctness and [live readers](test/re_frame2/dataflow/live_test.cljs)
for skipped edits, failed updates and disposal.
