# re-frame2-dataflow

An experimental columnar database for ClojureScript. A database is an immutable
value. Transactions produce new values, and a materialised query belongs to the
same snapshot as the facts it describes.

The first implementation is in progress. The [design contract](docs/design.md)
describes the behaviour the tests will check.
