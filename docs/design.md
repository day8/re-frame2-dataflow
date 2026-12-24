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

## Scope

The first target is a single JavaScript execution context. Persistent state
handles branching. Signed batches drive incremental work within a transaction.
A full distributed progress protocol and an ever-growing event log would solve
different problems.

The design draws on [DataScript](https://github.com/tonsky/datascript) for
database values and [differential dataflow](https://www.microsoft.com/en-us/research/publication/composable-incremental-and-iterative-data-parallel-computation-with-naiad/)
for signed changes. Compatibility with the entire DataScript API is outside
the initial scope.
