# Design contract

The library answers one question. Can a browser application retain its old
database values, keep its joins and aggregates up to date, and still scan a
numeric column with contiguous memory?

The [columnar EAV walkthrough](storage.md) shows how ten facts become
four typed tables and how a query joins them by entity ID.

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
selection of row offsets. A count of those IDs can stop at the length of
the selection. Each step should justify the work it adds.

| What is known | What the implementation can do | Where that stops |
| --- | --- | --- |
| Every spelling in a string block is different | Use the row position as the code | A duplicate needs an explicit code vector |
| A predicate depends only on a spelling and a constant | Test the block dictionary once and select by code | A comparison with another row value needs a binding |
| Several filters produce ordered IDs | Intersect the IDs before constructing tuples | A value still used for a join, output or `:with` must survive |
| An entity and a value form a unique pair | Count entries by value, using reverse-index sizes when available | A join can create several witnesses for one answer |
| Two changes project to the same binding | Add their weights and stop propagating a zero | A nonzero change must reach the next operator |
| A replacement preserves the positions of all entities | Share the ID buffer between the two snapshots | A split, insertion or deletion can change the positions |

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
IDs. The [counting tests](../test/re_frame2/dataflow/histogram_test.cljs)
also exercise reversals of this distinction through `:with`.

### Browser trade-offs

* **Layout.** Small blocks bound copying on an edit. Large blocks make a
  scan cross fewer boundaries. [Inspect the actual retained buffers](storage.md#layout)
  when deciding how much history to keep.
* **String representation.** JavaScript strings retain their UTF-16
  semantics. Native exact search and local integer codes avoid converting
  every label to a byte buffer. A prefix over unique paths still examines
  every path.
* **Vectorisation.** The optional [WebAssembly selector](simd.md) has a
  copy cost. Measure end-to-end query latency including result construction.
  It stays off until the application explicitly enables it.
* **Scheduling.** A snapshot belongs to a single JavaScript realm.
  Moving it to a worker requires [exporting and restoring](values.md#save-and-restore)
  its plain data. Serialising it on every keystroke loses the benefit of
  sharing. For an application with a dedicated worker, keep the database
  there and pass edits and small results across the boundary.

See the [paired Chromium measurements](measurements.md#string-columns-and-retained-versions-in-chromium)
for the quantities these choices affect.

## Scope

The first target is a single JavaScript execution context. Persistent state
handles branching. Signed batches drive incremental work within a transaction.
A full distributed progress protocol and an ever-growing event log would solve
different problems.

The design draws on [DataScript](https://github.com/tonsky/datascript) for
database values and [differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
for signed changes. Compatibility with the entire DataScript API is outside
the initial scope.
