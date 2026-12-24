# Database values

Treat a database like any other immutable value in a ClojureScript program.
A transaction returns a new value. Keep a previous value to undo, branch or
compare. No connection object owns the current version.

## Declare the types

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (d/empty-db
    {:name       {:type :string}
     :account    {:type :string :unique? true}
     :teams      {:type :keyword :many? true :index? true}
     :reports-to {:type :ref}
     :active     {:type :boolean}}))

(def team
  (d/db-with db
    [{:db/id 1 :name "Kai" :account "kai" :active true}
     {:db/id 2 :name "Liv" :teams [:design :platform] :reports-to 1}]))
```

An ID is a positive integer up to 4,294,967,295. Supply IDs yourself.
A reference has the same representation. References may point to entities
that have no other facts yet.

| Schema field | Meaning |
| --- | --- |
| `:type` | Required. `:int`, `:long`, `:double`, `:boolean`, `:ref`, `:string`, `:keyword` or `:any` |
| `:many?` | Defaults to false. A single value is replaced on addition. A many-valued field accumulates distinct values. |
| `:index?` | Maintain a reverse lookup from value to entity IDs. References and unique attributes always have this lookup. |
| `:unique?` | Each value may belong to at most one entity. A conflict aborts the transaction. There is no implicit upsert. |
| `:block-size` | Positive target row count per immutable block. Defaults to 512. |

`:int` is signed 32-bit. `:long` means a JavaScript safe integer. `:double`
accepts finite numbers. `:any` accepts immutable values including strings,
keywords, symbols, booleans, finite numbers, UUIDs and nested ClojureScript
maps, sets, lists and vectors of such values. Keep mutable JavaScript objects
outside the database. Use ordinary EDN-readable identifiers and literals
if you intend to serialise them as EDN.

A missing fact has no row. `nil` is rejected. Zero and false are values.

## Change the facts

```clojure
(def after
  (d/db-with team
    [[:db/retract 2 :teams :design]
     [:db/add 2 :teams :research]
     {:db/id 2 :active false}]))

(d/pull after '[*] 2)
;; => {:db/id 2 :name "Liv" :reports-to 1 :active false
;;     :teams #{:platform :research}}

(d/pull team [:teams] 2)
;; => {:db/id 2 :teams #{:platform :design}}

(vec (d/datoms after :reports-to))
;; => [[2 1]]
```

Map transactions merge fields. Many-valued fields take a collection and
add each element. `[:db/retract e a v]` removes one matching fact and
`[:db/retract e a]` clears the attribute. To replace a collection, clear it
and add its new values in the same transaction.

`[:db/retractEntity e]` removes the entity's supplied facts and incoming
reference facts. It sees edits earlier in the same transaction. Later
edits can recreate the entity. Removing the last fact makes `pull` return
`nil` unless some derived facts still describe the entity.

Edits have an order. Uniqueness is checked on the final table, allowing two
entities to swap account names. Mutating a derived attribute raises an error.
Failed edits leave the original database usable.

## Inspect a transaction

`d/with` returns a report. `d/db-with` returns only its `:db-after` value.

| Key | Content |
| --- | --- |
| `:db-before` and `:db-after` | Immutable values. A batch with no net fact changes returns the original object. |
| `:changes` | Attribute → {[entity value] signed-weight}. Includes derived attributes. |
| `:view-changes` | View name → {tuple signed-weight}. Includes derived attributes and closure. |
| `:work` | Per-visited-view stage delta sizes or reachability statistics. These count changes, not elapsed time. |

A missing entry in either changes map means there was no observable change
to that relation. Keeping a report keeps both database versions alive.

## Save and restore

```clojure
(require '[cljs.reader :as reader])

(def saved (pr-str (d/snapshot after)))
(def recovered (d/restore (reader/read-string saved)))
(= (d/snapshot after) (d/snapshot recovered)) ;; => true
```

The snapshot contains the base schema, sets of supplied pairs and the ordered
view definitions with their scalar arguments. Restore validates the data and
replays the definitions in order. No cache or generated code is read from
the snapshot. Keep snapshot inputs trusted and bounded. Large joins and
transitive closure can produce large results even from small definitions.

Use the database value itself for cheap in-memory undo. Use `snapshot` for
portable data, testing and comparing the same declared database content.
This is a full traversal. Two independently constructed runtime maps contain
different opaque block identities and compiled functions, so direct `=` on
them is unsuitable for content comparison. `identical?` on a particular
view result is the cheap test for reuse across an edit.

The implementation stores the current facts for each snapshot. Retaining or
persisting history is up to the application. There is no transaction-time
column or built-in time travel log.
