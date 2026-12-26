# Design contract

Each database value is an immutable snapshot. A transaction shares
unchanged column blocks with its parent and updates the joins and
aggregates that depend on the edited facts. A numeric scan reads a
contiguous typed array in each block.

The [columnar EAV walkthrough](docs/storage.md) follows three employee rows
through nine logical triples to three EV tables linked by entity ID.

## Follow one edit

An employee directory lists engineers earning at least $100,000. Bob,
an engineer with ID 102, already qualifies at $105,000. Follow
[his next raise](docs/views.md#give-bob-two-raises) to $115,000. Where
does the work stop when the list stays the same?

1. In [`dataflow.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow.cljs), `db-with`
   calls `with` to edit the snapshot. The transaction report contains
   both the changed facts and the changes to each view.
2. In [`facts.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs), `transaction`
   resolves the edit to two signed pairs for `:salary`,
   `{[102 105000] -1 [102 115000] 1}`.
3. `publish` calls `apply-delta` in [`storage.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/storage.cljs).
   The salary block gets a new value buffer. The entity IDs and the
   name and department columns stay shared with the parent snapshot.
4. Back in `dataflow.cljs`, `step-plan` calls `advance` in
   [`flow.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/flow.cljs). Both salaries pass
   the filter. Once `prune` drops the salary, Bob's two changes cancel.
   The name lookup has no work and the answer keeps its identity.

To trace a fresh `d/q` instead, start at `compile-query` and `batch` in
[`query.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/query.cljs). Live subscriptions
use the same query compiler. [`live.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/live.cljs)
ties their plans to re-frame2 reactions.

The library has 15 handwritten ClojureScript files (2,982 lines) and a
70-line [C kernel](https://github.com/day8/re-frame2-dataflow/blob/main/wasm/select.c) for optional SIMD. This count includes
comments and blank lines. It excludes the generated Wasm byte array,
tests, tools and sample apps. The core requires only ClojureScript.

### From attribute edits to one directory update

On a first load, `db-with` can [pack a whole batch of additions](docs/values.md#load-an-initial-batch)
by column. Each pair can also supply a change of +1 for active readers.
The same view maintenance and subscription handoff run after the columns
are ready. `restore` loads the base tables before registering any views.

[`facts.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs) checks the net changes
against each new table. It collects the final field set of each affected
entity across the base attributes. A five-field deletion can then remove
one directory entry. A change of value in an existing field can reuse the
directory unchanged. Derived attributes publish in dependency order.

[`directory.cljs`](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/directory.cljs) groups those
edits by ID range. A [packed page](docs/storage.md#how-the-directory-stores-fields)
can share its field-set dictionary when every code remains in use. Page
boundaries depend on entity IDs. EV block boundaries depend on row counts,
so matching two attributes by position requires an independent alignment check.

## Invariants

1. A transaction is a pure function of a database and a sequence of edits.
   Two children of a snapshot may advance independently. An exception leaves
   the parent and every other snapshot unchanged.
2. An attribute names one table. Each table contains parallel entity and value
   columns ordered by entity. Missing facts take no rows. A reference is an
   entity ID. A many-valued attribute is a set of pairs.
3. An edit batch yields the net weight of each changed pair. Retracting and
   restoring a fact in one transaction cancels. The sum of a record's old
   weight and its difference must be nonnegative.
4. A materialised query equals a fresh evaluation against the same snapshot.
   Intermediate joins preserve multiplicity. Only crossings between zero and
   positive support add or remove a distinct answer. An unchanged answer
   keeps its object identity.
5. A derived attribute is read-only. Its changes enter the next dependent
   computation just like changes to a supplied attribute. Dependent views see
   the completed transaction. No observer sees partial results.
6. Every index and intermediate result used by an old database stays valid
   while that database is reachable. Private mutable scratch space may be used
   to construct an answer. Published storage must never be mutated.

## Which work can disappear?

Start with the answer the caller needs. A query that returns names has to
resolve its matches to text. A query that returns IDs can often stop at a
selection of row offsets. A count can often skip producing those offsets
altogether. Each step should justify the work it adds.

| What is known | What the implementation can do | Where that stops |
| --- | --- | --- |
| Every spelling in a string block is different | Use the row position as the code | A duplicate needs an explicit code vector |
| A predicate depends only on a spelling and a constant | Test the block dictionary once and select by code | A comparison with another row value needs a binding |
| Several filters produce ordered IDs | Intersect the IDs before constructing tuples | A value still used for a join, output or `:with` must survive |
| A query projects independent fields of one entity | Test filters first, then read values directly into the result | A shared value variable, multiple values per field or a calculation can require the full join |
| A count asks only which fields exist | Use a single-valued table's row count or sum the populations of qualifying field sets | Numerous distinct field sets favour ordinary scans |
| The last join counts children of selected parents | Sum reverse bucket sizes for a single-valued reference | A child with multiple parents may be counted twice |
| Two blocks cover identical consecutive IDs | Apply an integer filter directly to dictionary codes or group bins in matching positions | A gap, repeated ID or different block boundary needs the ordinary intersection |
| One indexed equality supplies the entire set of matching IDs | Read its size or return the IDs without sorting | Intersecting with another selection needs ordered IDs |
| An entity and a value form a unique pair | Count entries by value, using reverse-index sizes when available | A join can create several witnesses for one answer |
| Two changes project to the same binding | Add their weights and stop propagating a zero | A nonzero change must reach the next operator |
| A replacement preserves the positions of all entities | Share the ID buffer between the two snapshots | A split, insertion or deletion can change the positions |

### Returning several fields

For a fresh query asking for each qualifying employee's age and surname,
the first filter supplies matching entities one block at a time. A reverse
index can supply those candidates directly. Each other column keeps the
block it last read. It checks the actual entity ID, so a gap in one column
or a change of block size cannot shift a value onto the wrong person.

The query evaluates independent filters before fetching output fields.
Only a complete match becomes a result tuple. An absent field eliminates
the match, while a stored `false` is a value. The set of tuples still
removes duplicates when several people have the same projected values.

This applies to single-valued facts about one unbound entity and comparisons
with constants or inputs that are safe for the column type. Computations
that could raise an error, negation, joins through a second entity and
multi-valued fields keep the ordinary evaluator. Maintained views retain
their incremental plans.

### An example with two different counts

Suppose Maya has the tags `"blue"` and `"black"` and Bob has `"blue"`.

```clojure
[:find ?tag (count ?e) :where [?e :tag ?tag]]
;; => #{["blue" 2] ["black" 1]}

[:find (count ?e) :where [?e :tag ?tag] [(starts-with? ?tag "bl")]]
;; => #{[2]}
```

The first query has three contributions. The second counts two people.
Adding the counts of matching labels would count Maya twice. In that case
the engine has to preserve membership until it has accounted for repeated
IDs. The [counting tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/histogram_test.cljs)
also exercise reversals of this distinction through `:with`.

### Counting a selection by department

To [count high earners in each department](docs/datascript-benchmarks.md#why-a-filter-changes-the-result),
a fresh query needs each qualifying employee's ID and department code.
It can discard the salary as soon as the comparison succeeds.

1. Scan the salary column and keep qualifying IDs in ascending order.
   When several independent conditions apply, intersect their ID lists.
2. Walk those IDs alongside the department column's IDs. A person
   with no department contributes nothing. A person in two departments
   contributes once to each, even if two salaries passed the filter.
3. Count dictionary codes within each block, then combine the occupied
   counters by department name. Code 0 can mean different things in
   different blocks.

This works when the other conditions only decide membership. If a query
keeps individual salaries with `:with` or joins on their values, the
general evaluator preserves those bindings. A materialised query uses
the incremental evaluator for its initial build and subsequent edits.

### Browser trade-offs

* **Layout.** Small blocks bound copying on an edit. Large blocks make a
  scan cross fewer boundaries. [Inspect the actual retained buffers](docs/storage.md#layout)
  when deciding how much history to keep.
* **String representation.** JavaScript strings retain their UTF-16
  semantics. Native exact search and local integer codes avoid converting
  every label to a byte buffer. A prefix over unique paths still examines
  every path.
* **Vectorisation.** The optional [WebAssembly selector](docs/simd.md) has a
  copy cost. Measure end-to-end query latency including result construction.
  It stays off until the application explicitly enables it.
* **Scheduling.** A snapshot belongs to a single JavaScript realm.
  Moving it to a worker requires [exporting and restoring](docs/values.md#save-and-restore)
  its plain data. Serialising it on every keystroke loses the benefit of
  sharing. For an application with a dedicated worker, keep the database
  there and pass edits and small results across the boundary.

The [Chromium measurements](docs/measurements.md#memory-for-undo) show how
many buffers and dictionary entries a history of 128 edits retains.

## Ownership of live work

Take two live queries looking up different teams by the same attribute.
The argument, left-side bindings, support counts and result belong to
each query. A right-side lookup from team to employees depends only on
the source relation and the key positions. [That lookup can be shared](docs/re-frame2.md#different-parameters-can-still-share-an-index).

1. Prefer the database's existing access path. A declared reverse index
   or an arrangement maintained by a named view needs no extra live copy.
2. Look up any remaining index by the identity of the immutable source
   table or named result, the source name and the ordered key positions.
   A change to an unrelated column can preserve that identity. Two
   branches that changed this column cannot accidentally exchange indexes.
3. When advancing, the first reader builds the new version from the
   previous index and the signed changes. Subsequent readers reuse it.
   Publish a reader's references only after its complete query succeeds.
   Release its previous references after acquiring the new ones.
4. Disposal drops the plan and releases the indexes it used. The registry
   holds weak keys. An explicit final release removes the entry even if
   an undo history still contains the source.

### Catching up without keeping snapshots

The database records a direct transition only when a reader needs it.
If a live query reads A and then C after edits A → B → C, the handoff
can carry both signed batches. Consolidation happens on demand. Readers
at A that request C can reuse that consolidated difference. A reader at B
gets just the last batch. A branch from A can never use B's changes.

Handoffs are keyed by exact snapshot identity. They hold the changed rows,
with no chain of parent snapshots. A direct transition can be large. The
extra history for skipped reads is bounded per path, and speculative
branches have weak keys. The [limits and fallback](docs/re-frame2.md#what-happens-if-the-screen-misses-edits)
make the trade-off explicit. A query answers for the snapshot it reads.
Applications needing every intermediate event must consume transaction
reports at write time.

## Scope

Transactions run synchronously in one JavaScript realm. Applications own
the snapshots they keep for branching and undo. The database keeps no
event log and has no protocol for coordinating distributed updates.

The design draws on [DataScript](https://github.com/tonsky/datascript) for
database values and [differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
for signed changes. The [DataScript guide](docs/datascript.md) describes the
query subset and the differences in transaction and pull semantics.
