# Database values

Liv is moving from Design to Research and staying on Platform. Can you
show both versions of her team membership? Each transaction returns a
database value. Give each version a name and you can read either one.

[Start a ClojureScript REPL](start.md#start-a-clojurescript-repl) and run the blocks in order.

## Declare the types

The schema says which facts you can record about a person. Each person has
one ID. A name is a string, a manager is another person's ID, and a person
can belong to several teams.

```clojure
(require '[re-frame2.dataflow :as d])
(require '[cljs.reader :as reader])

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

(d/pull team [:name :teams] 2) ;; => {:db/id 2 :name "Liv" :teams #{:design :platform}}
(vec (d/datoms team :reports-to)) ;; => [[2 1]]
```

`d/pull` gathers the requested facts about one person. `d/datoms` goes
the other way and lists every pair for one attribute. Read `[2 1]` in the
`:reports-to` table as “Liv reports to Kai”. The complete fact is
`[2 :reports-to 1]` — entity, attribute, value (EAV).

## Pull a page of results

Use `d/pull-many` when you already have the IDs to display. Choose just the
columns the screen needs. A list with a missing person and a repeated ID
shows how the result lines up with the request.

```clojure
(d/pull-many team [:name] [2 7 1 2]) ;; => [{:db/id 2 :name "Liv"} nil {:db/id 1 :name "Kai"} {:db/id 2 :name "Liv"}]
```

The result is a vector in the order you supplied. Each entry follows
`d/pull` rules, including sets for many-valued attributes. An unknown
attribute raises an error even if the ID collection is empty. Use `'[*]`
for every attribute. An empty field vector requests just `:db/id`.

For a large result, establish the display order and take the visible
window before pulling it. A query returns a set with no display order.
Ascending IDs let the library walk each requested column in order.

## Change the facts

Put all three edits in one transaction. Predict which teams Liv will have
in `after`, then read her record in both versions. The quoted `'[*]` asks
for every attribute.

```clojure
(def move
  [[:db/retract 2 :teams :design]
   [:db/add 2 :teams :research]
   {:db/id 2 :active false}])

(def after (d/db-with team move))
(d/pull after '[*] 2) ;; => {:db/id 2 :name "Liv" :reports-to 1 :active false :teams #{:platform :research}}
(d/pull team [:teams :active] 2) ;; => {:db/id 2 :teams #{:platform :design}}
```

Liv's original record has no `:active` fact. The new one explicitly says
`false`. A missing fact has no row. Zero and false are values. Supplying
`nil` raises an error.

Map transactions merge fields. A many-valued field accepts a vector, set
or list and adds each element. What happens if you give Liv only Research
in a map? Try it on the original database, then clear the field first.

```clojure
(def added (d/db-with team [{:db/id 2 :teams [:research]}]))
(:teams (d/pull added [:teams] 2)) ;; => #{:design :platform :research}

(def replaced
  (d/db-with team [[:db/retract 2 :teams]
                   {:db/id 2 :teams [:research]}]))
(:teams (d/pull replaced [:teams] 2)) ;; => #{:research}
```

`[:db/retract e a v]` removes one matching fact. Leaving off `v` clears
the whole attribute. All three versions start from `team`. To continue
editing an existing branch, pass its latest database to `d/db-with`.

## Inspect a transaction

Run the same move from the same starting point with `d/with` to get a
report. In the teams table, `-1` removes the Design pair and `1` adds
the Research pair. Platform stays put, so it has no entry.

```clojure
(def report (d/with team move))
(get-in report [:changes :teams]) ;; => {[2 :design] -1 [2 :research] 1}
(d/pull (:db-after report) [:teams] 2) ;; => {:db/id 2 :teams #{:platform :research}}
```

| Key | Content |
| --- | --- |
| `:db-before` and `:db-after` | Immutable values. A batch with no net fact changes returns the original object. |
| `:changes` | Attribute → {[entity value] signed-weight}. Includes derived attributes. |
| `:view-changes` | View name → {tuple signed-weight}. Includes derived attributes and closure. |
| `:work` | Per-view counts of changes at each stage or reachability statistics. For elapsed time, measure the transaction separately. |

A missing entry in either changes map means there was no observable change
to that relation. Keeping a report keeps both database versions alive.

## Try a conflicting edit

Kai already owns the unique account name `"kai"`. Try changing Liv's
name and assigning her that account in the same transaction. A conflict
rejects the entire batch. Check her original name and then retry with
an available account.

```clojure
(try
  (d/db-with team [{:db/id 2 :name "Olivia" :account "kai"}])
  (catch :default error (ex-message error))) ;; => "Unique value already in use"

(d/pull team [:name :account] 2) ;; => {:db/id 2 :name "Liv"}
(def fixed (d/db-with team [{:db/id 2 :name "Olivia" :account "liv"}]))
(d/pull fixed [:name :account] 2) ;; => {:db/id 2 :name "Olivia" :account "liv"}
```

Edits run in order. Uniqueness is checked on the final table, so two
people can swap account names in one transaction.

## Save and restore

Keep the database value itself for cheap in-memory undo. To save the
facts and view definitions as text, take a snapshot and print it as EDN.

```clojure
(def saved (pr-str (d/snapshot after)))
(def recovered (d/restore (reader/read-string saved)))
(= (d/snapshot after) (d/snapshot recovered)) ;; => true
```

The snapshot contains the base schema, sets of supplied pairs and the ordered
view definitions with their scalar arguments. Restore validates the data,
loads the supplied columns in one batch and replays the definitions in order.
No cache or generated code is read from the snapshot. Keep snapshot
inputs trusted and bounded. Large joins and
transitive closure can produce large results even from small definitions.

Compare the plain data returned by `d/snapshot` to check logical equality.
This traverses the data. The runtime database is still a map, and comparing
two versions can often stop at the first changed table. Independently built
maps contain different block identities and compiled functions. Use
`identical?` on a particular view result to check for reuse across an edit.

Each snapshot stores its current facts. Keep the versions you need for
history. There is no transaction-time column or built-in time travel log.

Next, [write a query](queries.md) to find people by their attributes.

## Schema and transaction reference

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

`d/datoms` returns pairs in ascending entity ID order. A many-valued
attribute has set semantics. The order of values within the same ID is
unspecified. Sort those values explicitly for display if order matters.

`[:db/retractEntity e]` removes the entity's supplied facts and incoming
reference facts. It sees edits earlier in the same transaction. Later
edits can recreate the entity. Removing the last fact makes `pull` return
`nil` unless some derived facts still describe the entity.

Derived attributes are read-only. Attempting to edit one raises an error.

An edit must also satisfy every active view. For example, comparing a
string in an `:any` field to a numeric threshold can fail even when the
field accepts the string. The transaction aborts. The exception names
the failing view in `:view` alongside the original error data.

### Load an initial batch

To load an empty database, pass `d/db-with` a finite sequence of entity
maps, `:db/add` operations or both. Vectors, lists and the results of
`map` and `for` all use the column loader, even if you have already
registered a view or opened a subscription.

```clojure
(def imported
  (d/db-with db [[:db/add 1 :name "Kai"]
                 [:db/add 1 :active true]
                 {:db/id 2 :name "Liv" :reports-to 1}]))
(d/pull imported [:name :reports-to] 2) ;; => {:db/id 2 :name "Liv" :reports-to 1}
```

The loader validates every supplied value. A later addition replaces an
earlier value on a single-valued attribute. Many-valued facts accumulate
with set semantics. The final column must satisfy its uniqueness constraint.
The caller's input order need not follow entity IDs.

Active readers still cost work. Named views receive changes for their
sources. A live subscription needs the complete set of changes for the
first transaction. When you control startup, loading the data before
registering queries avoids building those changes.

Nonempty databases and batches with retractions use the ordinary editor.
Use `d/with` whenever you need a transaction report. A lazy input can
still occupy memory alongside the staging maps. Smaller transactions
can limit peak memory at the cost of extra work and intermediate states.
