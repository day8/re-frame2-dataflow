# Columnar EAV · one EV table per attribute

This walkthrough uses a separate three-person database. In this example
ID 102 belongs to Maya. You can follow the diagrams without running code.

**E** names an entity, **A** names an attribute, and **V** is the value of that
attribute for that entity. The sentence “Maya earns $120,000” becomes the
fact `[102 :salary 120000]`, where 102 is Maya’s ID.

**Where does A go?** Use it as a key in a map. The key `:salary` selects a
table. Inside that table, every row is a salary fact, so all we need to
store in the row is the pair `[102 120000]`. That is the **EV** in the title.

## Follow ten facts into memory

Here are three employees. Maya mentors two colleagues. We have no salary
fact for Nora.

| E · employee | A · attribute | V · value |
| ---: | --- | --- |
| 102 | `:name` | "Maya" |
| 102 | `:team` | `:engineering` |
| 102 | `:salary` | 120000 |
| 102 | `:mentors` | 103 |
| 102 | `:mentors` | 104 |
| 103 | `:name` | "Nora" |
| 103 | `:team` | `:engineering` |
| 104 | `:name` | "Eli" |
| 104 | `:team` | `:design` |
| 104 | `:salary` | 140000 |

Reading down V gives us text, keywords, amounts and references. How could a
single column represent them efficiently? Group the facts by A, sort each
group by E and turn the pairs into two parallel arrays. Here is the same
database with the values shown decoded.

```text
                  E                            V
database
  ├─ :name       [102, 103, 104]             ["Maya", "Nora", "Eli"]
  ├─ :team       [102, 103, 104]             [:engineering, :engineering, :design]
  ├─ :salary     [102,      104]             [120000, 140000]
  └─ :mentors    [102, 102]                  [103, 104]
```

Read position zero of the salary vectors together to recover Maya’s salary.
Position one contains Eli’s salary. Position one of the **name** table is
Nora. **Positions line up within a table. Across tables, match IDs.**

Each attribute has one declared type and the same two-column layout.
Here the three names are distinct, so V holds them directly. The three team
values use codes `[0 0 1]` with dictionary `[:engineering :design]`.
Salary values are already numbers. Mentor values
are IDs that refer back to the same entity space.

* **Absent** means zero rows. Nora occupies no slot in the salary table.
  A known salary of zero would occupy one row. This database rejects `nil`.
* **One** means at most one current row per ID. An updated salary replaces
  the previous amount in the child database.
* **Many** means one row per distinct pair. Maya’s ID occurs twice in
  `:mentors`. Reasserting the same pair adds nothing. Order within a run of
  equal IDs has no significance.

## Try the layout in ClojureScript

```clojure
(require '[re-frame2.dataflow :as d])

(def staff
  (-> (d/empty-db {:name    {:type :string}
                   :team    {:type :keyword}
                   :salary  {:type :int}
                   :mentors {:type :ref :many? true}})
      (d/db-with [{:db/id 102 :name "Maya" :team :engineering
                   :salary 120000 :mentors [103 104]}
                  {:db/id 103 :name "Nora" :team :engineering}
                  {:db/id 104 :name "Eli" :team :design :salary 140000}])))

(vec (d/datoms staff :salary))
;; => [[102 120000] [104 140000]]

(d/pull staff [:name :mentors] 102)
;; => {:db/id 102 :name "Maya" :mentors #{103 104}}

(d/q '[:find ?name
       :where [?e :team :engineering]
              [?e :salary ?pay]
              [(>= ?pay 110000)]
              [?e :name ?name]]
     staff)
;; => #{["Maya"]}
```

The team test yields `[102 103]`. The salary test yields `[102 104]`.
Their sorted intersection is `[102]`. Only then do we need Maya’s name.
The batch engine can use this route because the query discards the amount
after testing it. To return the actual pay as well, it keeps the binding.
A [materialised view](queries.md) maintains changes to these matches across
edits.

## What does this choice cost?

A new attribute needs its own table. Other tables stay untouched.
A query about pay can scan a contiguous numeric column. The other side
of that trade is repeated IDs and a separate lookup for every requested
attribute when reconstructing an entity. For `pull`, a directory records
which attributes each entity has. It saves searching every table to learn
where that employee occurs.

For the ten facts above, E consumes 40 bytes. With one block per attribute,
V consumes 3 bytes for the team codes, 8 for the two salaries and 8 for the
two references. That is **59 bytes of typed buffers**.
The array of name strings, dictionaries, attribute map, directory, reverse index and object
overheads all occupy additional memory. For a dataset this small they can
easily dominate. The figure is an accounting example, not a heap estimate.

```clojure
(reduce + (map #(:bytes (d/table-info staff %))
               [:name :team :salary :mentors]))
;; => 59
```

An attribute table is a logical unit of storage. It can span many immutable
blocks in memory. Creating a table requires no separate file, database
connection or worker. A snapshot is a value holding the roots of these
structures. [Saving a snapshot](values.md#save-and-restore) serialises
supplied facts and view definitions.

For the low-level mechanics continue below. For the connection to DataScript,
think of selecting one attribute in an attribute-first index. This design gives
that selection its own typed columns and represents the version through the
database value. The rows have no transaction-time field.

## Layout

A persistent sorted map associates the first entity in each block with an
opaque token. A private weak map ties that token to the E and V columns.
No public read returns a mutable buffer.
Keeping an old snapshot alive retains its blocks. Once all snapshots and
pending reads drop a block, its buffers become eligible for garbage collection.

Every E takes four bytes in a `Uint32Array`. The schema determines V.

| Attribute type | V representation | Typed bytes per V |
| --- | --- | ---: |
| `:int` | Signed `Int32Array` | 4 |
| `:ref` | Positive ID in a `Uint32Array` | 4 |
| `:long` | Safe integer in a `Float64Array` | 8 |
| `:double` | Finite number in a `Float64Array` | 8 |
| `:boolean` | Zero or one in a `Uint8Array` | 1 |
| `:string`, all distinct in this block | One JavaScript string reference per row | 0 |
| `:keyword`, `:any`, `:string` with repeats | Unsigned index into a block-local dictionary | 1, 2 or 4 |

The safe integer range is −9,007,199,254,740,991 to 9,007,199,254,740,991.
A dictionary containing up to 256 distinct values uses one byte per code.
Up to 65,536 values fit in two bytes. A code only has meaning inside its
own block. Comparing values across blocks requires resolving the codes.

The `:bytes` statistic counts E and V typed buffers. It excludes dictionary
contents, object headers, indexes and the rest of the database. Two snapshots
can share most of these bytes, so adding their totals can overstate the space
their buffers occupy. Use `(d/retained-info [before after branch] :name)` to
count each shared buffer once. Its `:dictionary-entries` counts slots across
distinct arrays, including direct string arrays. The same string may occupy
several slots. The JavaScript engine controls how much memory the text uses.

## Two kinds of string column

Consider a search for names starting with `"Mc"`. A block of five labels
could have only three different spellings.

```text
E                   [ 13,  19,  21,  39,  40 ]
V codes             [  0,   1,   0,   2,   1 ]
dictionary          ["McKay", "Liu", "McNeil"]
starts-with? "Mc"   [  yes,    no,     yes  ]
matching E          [ 13,  21,  39 ]
```

The scan tests three strings. It then reads the five small codes to select
IDs. When no spelling matches, it can skip the codes completely. An exact
lookup searches for one spelling in the dictionary, then compares codes.
An ID-only query can leave the actual names there.

An ID-only text scan reuses a scratch mask across blocks. A block with no
matching labels can skip the codes entirely. For one matching label, the
scanner searches the typed array for that code. For several, it tests each
code against the mask. Matches go straight into the output ID buffer,
discarding consecutive duplicates when several tags match on one entity.
The [browser measurements](measurements.md#initial-loads-string-scans-and-maintained-edits)
separate repeated labels from distinct profile paths.

In a block of unique profile paths, the codes would always be
`[0 1 2 …]`. The engine omits that array. A successful exact lookup already
has the offset into E. A prefix search must still examine each path. The
choice is local to a block, so both layouts can coexist in one table.
If you often look up a single exact value, consider `:index? true`.

To inspect a small example, `(d/string-block staff :name 102)` returns
`{:entities [102 103 104] :strings ["Maya" "Nora" "Eli"] :codes nil}`.
When names repeat, `:codes` is a vector of offsets into `:strings`. This
diagnostic copies the whole block containing the requested entity into
persistent values. It returns `nil` for an absent fact. Use `d/pull` for
ordinary entity reads. Code numbers are private to a block and can change
when it is rewritten.

## Reading

A lookup finds the last block whose first ID is less than or equal to the
requested ID. A binary search locates the start of its run inside E. A read
for one entity visits at most one block. For `b` blocks, `n` rows in the
selected block and `r` results, the search and traversal cost is
`O(log b + log n + r)`, excluding the result set's hashing cost.

With `:index? true`, a persistent map holds each distinct value's set of
entity IDs. References and unique attributes enable this index automatically.
With the index off, value lookup scans the blocks. Dictionary equality scans
find the constant's code once per block and can skip blocks that lack it.
An integer scan can use the optional WebAssembly selector. Both execution
paths return rows in the same entity order.

## Updating

Transactions resolve edits into a map of effective differences before
storage sees them. For a change from 100 to 125 at entity 102, the map is
`{[102 100] -1, [102 125] 1}`. A change that leaves the same facts contributes
no differences.

A replacement of a single value can share the entire E column. Switching
one of several occurrences of a label to another existing label copies only
the code vector. Renaming the only occurrence to a new spelling copies only
the dictionary or direct string array. Numeric replacements copy only V.
The parent keeps every original buffer.

The same sharing applies to several replacements in one block when each
addition replaces a different single-row entity, all the old codes remain
in use and no new code is needed. Direct strings must remain distinct.
The engine copies the changed vector once for the whole batch. Equal
numbers of additions and retractions alone would be insufficient. Removing
one row each from two entities and adding two rows to the first changes E.

If the checks fail, the engine packs that block again.

1. Route all differences against the **parent's** block boundaries. A child
   can have different boundaries after removing the first entity of a block.
2. For each touched block, collect survivors and additions in transaction-local
   scratch space. Sort those rows by E and pack fresh typed arrays. The
   original arrays remain untouched.
3. Replace those paths in the sorted map. If the attribute is indexed, update
   just the affected reverse mappings.

A bulk load groups the incoming rows before packing, so the first block
is never copied once per insertion. For a small update, the largest source
of copying is the touched block. The default target is 512 rows. Set
`:block-size` on an attribute to tune this trade-off. Splits respect entity
boundaries. A single entity with more values than the target gets a larger
block of its own. Removing an entire block drops its token. Sparse neighbours
are left intact, which favours sharing over compaction.

## Testing the contract

[Storage tests](../test/re_frame2/dataflow/storage_test.cljs) check typed
round trips, dictionary widths, entity runs, numeric comparisons, block
sharing across branches and retained parents. A deterministic test compares
transactions against a plain set of pairs, both with and without a reverse
index.
