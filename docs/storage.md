# Columnar EAV · one EV table per attribute

How can one database hold text, keywords and numbers and still scan
salaries as a contiguous array of integers? Follow employee 102 through
three views of the [directory](tour.md). They describe
the same data. An application supplies the facts once.

## 1. A row for each employee

In a conventional row-oriented table, one record holds an employee's
ID, name, department and salary. Read across Bob's row to see that he
works in Engineering and earns $95,000. The ID tells us which employee
the other three fields describe.

You can submit these rows as maps. To follow along, open a
[fresh ClojureScript REPL](start.md#start-a-clojurescript-repl) and run the examples
in order. The schema also declares `:mentors` and `:office` for later
examples. Neither has any facts yet.

```clojure
(require '[re-frame2.dataflow :as d])

(def staff
  (-> (d/empty-db {:name    {:type :string}
                   :dept    {:type :keyword}
                   :salary  {:type :int}
                   :office  {:type :string}
                   :mentors {:type :ref :many? true}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(d/pull staff '[*] 102)
;; => {:db/id 102 :name "Bob" :dept :engineering :salary 95000}
```

## 2. A triple for each fact

![Each employee's row becomes three facts. In Bob's salary fact, 102 comes from his row ID, :salary from the column heading and 95000 from the cell.](row-to-eav.svg)

Look at the triples in the diagram. Each triple answers three
questions. **E** identifies the entity. **A** names the attribute.
**V** gives its value. Here are all three facts about Bob.

```edn
[102 :name   "Bob"]
[102 :dept   :engineering]
[102 :salary 95000]
```

The ID appears as E in every triple. It identifies the employee, so
three rows with three attributes each give us nine facts. A query can
use the same variable in the E position of several clauses to ask about
the same employee.

Notice the challenge for storage. The logical V column mixes strings,
keywords and integers. A salary filter needs only the integers. What
would let it read them in sequence?

## 3. A pair of columns for each attribute

**An EV per A.** Each attribute is the key to a two-column table. For example,
`:salary` selects the table containing all salary facts. The attribute
(A) is implicit in the choice of table, so each entry needs only an
entity ID (E) and a value (V). That's why we call it an **EV table**.

![Three dictionary keys select three two-column tables. In the salary table, reading down E gives 101, 102, 103 and reading down V gives 120000, 95000, 105000.](attribute-map.svg)

Read across Bob's row in the salary table. The ID and value form
the pair `[102 95000]`. Now read down each column. The ID column
becomes one vector and the salaries become another. Pick position 1
in both vectors to recover Bob's pair. The dictionary key supplies
the attribute, giving us `[102 :salary 95000]`.

This layout is a form of **vertical partitioning**. Abadi and colleagues
describe the same idea for RDF triples in [section 3.1 of their 2007 paper](https://www.cs.umd.edu/~abadi/abadirdf.pdf#page=4).

The database orders each table by entity ID and divides it into blocks.
Each block can encode E and V independently as long as the positions
still line up.

Here, each populated table fits in one block. The IDs `[101 102 103]`
are consecutive, so the block records the first ID, `101`, and omits the
ID array. Bob's ID is `101 + 1`. His value is at position 1, counting
from zero. The representation of V depends on the attribute.

| Table key | What the value column holds | How to read Bob's entry |
| --- | --- | --- |
| `:name` | Distinct strings `["Maya" "Bob" "Nora"]` | Read `"Bob"` directly. |
| `:dept` | One-byte codes `[0 0 1]` in a `Uint8Array` | Code `0` selects `:engineering` from `[:engineering :sales]`. |
| `:salary` | Integers `[120000 95000 105000]` in an `Int32Array` | Read `95000` directly. |

In `[102 :salary 95000]`, the attribute selects the table. Finding `102`
in the second position of E gives us the position to read in V.
`d/datoms` returns the corresponding pairs in entity order, resolving
any dictionary codes for the caller.

```clojure
(vec (d/datoms staff :salary))
;; => [[101 120000] [102 95000] [103 105000]]

(vec (d/datoms staff :dept))
;; => [[101 :engineering] [102 :engineering] [103 :sales]]

(d/string-block staff :name 102)
;; => {:entities [101 102 103] :strings ["Maya" "Bob" "Nora"] :codes nil}
```

The three views explain the representation. The [initial loader](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs)
can group values directly from the input maps. It doesn't need to build
a separate nine-row table of triples.

## How the query reads the columns

Which engineers earn at least $100,000? Predict which IDs pass each
condition, then run the query.

```clojure
(d/q '[:find ?e ?name
       :where [?e :dept :engineering]
              [?e :salary ?pay]
              [(>= ?pay 100000)]
              [?e :name ?name]]
     staff)
;; => #{[101 "Maya"]}
```

Follow this query one employee at a time. The first clause finds
the engineers. For each matching ID, the next two clauses read and
test the salary. Only employees who pass need a name lookup.

| ID | Department | Salary read | Name read |
| --- | --- | --- | --- |
| 101 | Engineering | 120000 passes | Maya |
| 102 | Engineering | 95000 fails | Skipped |
| 103 | Sales | Skipped | Skipped |

Nora earns enough, but the query can rule out Sales before it reads
her salary. Bob's salary rules him out before it reads his name.
Delaying the remaining reads until a row qualifies is called
[late materialisation](https://www.cs.umd.edu/~abadi/papers/abadiicde2007.pdf#page=3).
That's a decision about when to fetch fields within one query.
A [materialised view](queries.md) answers a different question, how
to keep a result up to date across edits.

### Vectorised processing

Now ask for IDs alone. First consider the salary filter in isolation.
Because the salaries form a vector, the database can apply one comparison
across a whole block without reconstructing individual employee records.
Follow the matching positions from V to E, counting from zero.

```text
Position                0       1       2
Salary vector V    120000   95000  105000
E = 101 + position    101     102     103

Positions where V >= 100000    [0 2]
IDs at those positions         [101 103]
```

The default JavaScript scan tests one value at a time. With
[WebAssembly SIMD enabled](simd.md), the same operation can compare four
32-bit integers at once. Any remaining values use scalar comparisons.
With just three salaries, all three comparisons are scalar. Try the
[five-salary example](simd.md#check-the-answer-with-both-settings) to
see a full group of four and one remaining value.

Ask for just the IDs to check the salary filter. The query returns the
matches as a set of one-element tuples.

```clojure
(d/q '[:find ?e :where [?e :salary ?pay] [(>= ?pay 100000)]] staff)
;; => #{[101] [103]}
```

Put the department filter back. Keep only `?e` in the output and leave
out the name clause.

```clojure
(d/q '[:find ?e
       :where [?e :dept :engineering]
              [?e :salary ?pay]
              [(>= ?pay 100000)]]
     staff)
;; => #{[101]}
```

The department filter produces IDs `[101 102]`. The salary filter
produces `[101 103]`. Both vectors are in ID order, so the engine can
walk them together and keep only IDs present in both. That leaves
`[101]`. This works even if the blocks cover different ranges of IDs.

### What if we only need a count?

Change just the `:find` expression to count qualifying engineers.

```clojure
(d/q '[:find (count ?e)
       :where [?e :dept :engineering]
              [?e :salary ?pay]
              [(>= ?pay 100000)]]
     staff)
;; => #{[1]}
```

Here the department and salary blocks both cover consecutive IDs
`101` through `103`. At each position we can test the department code
and salary together. In this block, code `0` means Engineering.

| Position | Department code | Salary | Add to count? |
| ---: | ---: | ---: | --- |
| 0 | 0 | 120000 | Yes |
| 1 | 0 | 95000 | No, below the threshold |
| 2 | 1 | 105000 | No, different department |

The [paired count](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/storage.cljs) checks both
conditions in one pass and increments a counter. It skips the name
column and avoids writing two lists of matching IDs and reading them
back to find their intersection. This is **operator fusion**.

The shortcut depends on the alignment of the two blocks. If an employee
has no salary, a position in one block may refer to a different employee
in the other. In that case the query matches by ID. See [which comparisons
can use SIMD](simd.md#which-work-runs-in-wasm).

## What if a value is missing or repeated?

**Positions line up within one EV table. Across tables, match IDs.**
To see why, remove Bob's salary and record that Maya mentors both Bob
and Nora. Keep `staff` so you can inspect either snapshot.

```clojure
(def revised
  (d/db-with staff [[:db/retract 102 :salary]
                    {:db/id 101 :mentors [102 103]}]))

(vec (d/datoms revised :salary))
;; => [[101 120000] [103 105000]]

(set (d/datoms revised :mentors))
;; => #{[101 102] [101 103]}

(d/pull revised [:name :mentors] 101)
;; => {:db/id 101 :name "Maya" :mentors #{102 103}}

(:salary (d/pull staff [:salary] 102)) ;; => 95000
```

* **Absent.** Bob has no slot in the revised salary table. Nora is now
  second in `:salary` and third in `:name`. Her ID is still `103` in both.
  A known salary of zero occupies a slot. The database rejects `nil`.
* **Single value.** Each employee has at most one salary. Replacing it
  changes the amount in the child snapshot.
* **Multiple values.** Maya's ID appears twice in `:mentors`, once for
  each distinct reference. Reasserting the same pair adds nothing.
  The order of values for the same ID has no significance.

## What does this choice cost?

A salary scan reads one contiguous numeric column per block. Reconstructing
an entity needs one lookup per requested attribute. The directory maps
each ID to the set of attributes it has, so `pull` can skip other tables.
All three employees initially share one immutable set,
`#{:name :dept :salary}`. Bob loses `:salary` and Maya gains `:mentors`
in `revised`. Nora keeps the original set.

Count the typed buffers in both snapshots separately. In `revised`,
the salary IDs `[101 103]` need offsets `[0 2]`, and the mentor IDs
`[101 101]` need offsets `[0 0]`. Each of these offsets fits in one byte.

| Buffer | Original directory | Revised directory |
| --- | ---: | ---: |
| Entity offsets, one byte each where needed | 0 bytes | 4 bytes |
| Department codes, one byte each | 3 bytes | 3 bytes |
| Salaries, four bytes each | 12 bytes | 8 bytes |
| Mentor references, four bytes each | 0 bytes | 8 bytes |
| **Total typed buffers** | **15 bytes** | **23 bytes** |

```clojure
(defn typed-bytes [db]
  (reduce + (map #(:bytes (d/table-info db %))
                 [:name :dept :salary :mentors])))

(typed-bytes staff)   ;; => 15
(typed-bytes revised) ;; => 23
```

There are nine facts in `staff` and ten in `revised`. The three distinct
names need no typed code buffer. The array of string references, text,
dictionaries, attribute map, directory, indexes and object overhead all
use additional memory. They can dominate a database this small. Shared
buffers also mean that adding the two totals would count some bytes twice.

An attribute table can span many immutable blocks. Each table lives
within the database value and needs no separate file, connection or
worker. [Saving a snapshot](values.md#save-and-restore) serialises the
supplied facts and view definitions.

### What does the T in EAVT mean?

In [DataScript](https://cljdoc.org/d/datascript/datascript/1.8.1/api/datascript.core#datoms),
`T` identifies the transaction that asserted a fact. If Bob's name and
salary arrived together, they share a transaction ID. A later raise
gives his new salary a new transaction ID. His name keeps its original
one. That lets you ask which current facts came from the same update.
DataScript [doesn't retain a full history by default](https://github.com/tonsky/datascript#history).

Dataflow stores the current facts in each database value. The EV tables
carry no transaction IDs. To see what changed in an edit, inspect
[`d/with`](values.md). For undo, keep the earlier database value.

## Layout

A persistent sorted map associates the first entity in each block with an
opaque token. A private weak map ties that token to the E and V columns.
No public read returns a mutable buffer.
Keeping an old snapshot alive retains its blocks. Once all snapshots and
pending reads drop a block, its buffers become eligible for garbage collection.

### How the block stores E

Each block has its own first ID. To recover an ID, add its offset to
that first ID. The largest offset is the last ID minus the first.

| IDs in this block | Storage per E | How to read the offset |
| --- | ---: | --- |
| Consecutive, no repeats | 0 bytes | Use the position within the block. |
| Otherwise, largest offset up to 255 | 1 byte | Read a `Uint8Array`. |
| Largest offset from 256 to 65,535 | 2 bytes | Read a `Uint16Array`. |
| Larger offset | 4 bytes | Read a `Uint32Array`. |

IDs can be large and still be close together. A block starting at
3,000,000,000 with its last ID 900 places away needs only two bytes per
offset. A repeated ID or a missing attribute can break a consecutive run.
The block writer checks the entire sequence before omitting an array.

Removing a fact repacks the affected block. The new snapshot leaves
no empty slot, but it can take **more** space if a gap introduces an
offset array. Restoring the run lets the block omit the array again.
Other blocks stay shared. Entity IDs never change to close a gap.

### How the block stores V

The schema determines V.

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

The names in `staff` are all different. What changes when two employees
share a string? Give Maya and Bob the same office and inspect the
block containing Bob's ID.

![A consecutive block starts at ID 101. The office dictionary maps code 0 to Sydney and 1 to Perth. The vector of codes is 0, 0, 1, so employees 101 and 102 share Sydney.](inside-a-block.svg)

```clojure
(def with-offices
  (d/db-with staff [{:db/id 101 :office "Sydney"}
                    {:db/id 102 :office "Sydney"}
                    {:db/id 103 :office "Perth"}]))

(d/string-block with-offices :office 102)
;; => {:entities [101 102 103] :strings ["Sydney" "Perth"] :codes [0 0 1]}

(d/q '[:find ?e :where [?e :office "Sydney"]] with-offices)
;; => #{[101] [102]}
```

`d/string-block` returns a diagnostic copy. It reconstructs the IDs so
you can read them alongside the codes. The stored block needs only the
first ID here. Code `0` means Sydney within this block. A different block
can assign that code to a different string.

### Searching by prefix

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
The [browser measurements](measurements.md#string-searches)
separate repeated labels from distinct profile paths.

In a block of unique profile paths, the codes would always be
`[0 1 2 …]`. The engine omits that array. A successful exact lookup already
has the offset into E. A prefix search must still examine each path. The
choice is local to a block, so both layouts can coexist in one table.
If you often look up a single exact value, consider `:index? true`.

In the [directory example](#3-a-pair-of-columns-for-each-attribute),
`d/string-block` returns `:codes nil` for three different names. When
names repeat, `:codes` is a vector of offsets into `:strings`. This
diagnostic copies the block containing the requested entity into
persistent values. It returns `nil` for an absent fact. Use `d/pull` for
ordinary entity reads. Code numbers are private to a block and can
change when the block is rewritten.

## Reading

A [covering index](https://www.sqlite.org/queryplanner.html#covering_indexes)
contains both the fields a query searches and the fields it returns.
For example, an AVE entry for `:salary`, `95000` and `102` can answer
the salary lookup with ID `102` directly. Asking for Bob's name too
requires reading a separate fact.

In an index name, the letters describe the sort order. EAV starts
with the entity. AEV and AVE start with the attribute, then sort by
entity or value respectively.
[Bob's salary in three index orders](tour.md#why-keep-facts-in-several-orders)
illustrates which questions each order helps answer.

Choosing a table by attribute and reading pairs in entity order gives
the access pattern of AEV. Within a multivalued attribute, values for
the same ID have no guaranteed order. The attribute dictionary maps
each key to a table. A string dictionary inside a block maps small
integer codes to strings.

The directory queries can use the same EV tables without keeping a
complete copy of the facts in each order.

* **What does Bob earn?** The attribute `:salary` selects the EV table.
  Subtract the starting ID from `102` and read `95000` at position 1.
* **Who earns at least $100,000?** Scan the same value vector and collect
  the IDs at matching positions. The salaries can stay in entity order.
* **Which facts describe Bob?** The [entity directory](#pulling-one-employee)
  lists his attributes. `d/pull` uses those keys to visit the relevant EV tables.

The trade-off is that finding an exact value can require scanning an
entire column. For frequent equality lookups, you can index just that
attribute. A query can also [build and share a lookup for a join](re-frame2.md#different-parameters-can-still-share-an-index).

### Lookup by entity ID

A lookup finds the last block whose first ID is less than or equal to the
requested ID. Subtract the first ID to get the requested offset.
In a consecutive block that offset is the position, provided it falls
within the block. Otherwise a binary search finds the start of the
matching run in the offset array. For `b` blocks, `n` rows in the selected
block and `r` results, the cost is `O(log b + 1)` for consecutive IDs and
`O(log b + log n + r)` for stored offsets, excluding result hashing.

### Pulling one employee

The attribute dictionary can find the salary table, but how do we know
which attributes Bob has? The **entity directory** maps his ID to a set
of field names. The values, such as `"Bob"` and `95000`, stay in the EV tables.

![Employee 102 has three attributes. The directory supplies the keys and each EV table supplies one value for Bob's result map.](entity-pull.svg)

Return to the original `staff` snapshot. Its schema allows five
attributes. Bob has only three. Predict which fields each pull will
return, including what happens when the ID is absent.

```clojure
(d/pull staff '[*] 102)
;; => {:db/id 102 :name "Bob" :dept :engineering :salary 95000}

(d/pull staff [:name :office] 102)
;; => {:db/id 102 :name "Bob"}

(d/pull staff [:name] 999)
;; => nil
```

The wildcard asks the directory for all of Bob's keys. The second pull
checks the requested keys against that same set. It reads Bob's name
and skips the value lookup for `:office`, which he lacks in this snapshot.
The third pull finds no entry for `999`.

### How the directory stores fields

Entities with the same attributes share one immutable set of field names.
Suppose five employees have a name and a team. Two of them also have a badge.

```text
Entity ID      1   2   3   4   5   6   …
Field-set code 1   1   2   1   2   0   …

0  absent
1  #{:name :team}          3 employees
2  #{:name :team :badge}   2 employees
```

The codes illustrate a slice of a packed page. Each page spans 512 IDs,
regardless of where the EV columns split into blocks. Code numbers are
local to a page. Up to 255 combinations fit in a byte per ID. A full page
with a single field set omits the codes altogether. More diverse pages
can hold direct references, and pages with fewer than 32 entities use
small maps. The example above on its own would fit in a small map.

The [initial loader](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs) uses pages for
a bulk `db-with` into an empty database when the input is a
[sequence of additions](values.md#load-an-initial-batch) and at least half the occupied
pages have 32 or more entries. Sparse loads and databases started with
individual transactions can keep the ordinary persistent map. Both forms
provide the same lookups. The [memory measurements](measurements.md#directory-and-columns)
include sparse data and retaining old versions.

The database counts the entities using each set. Some existence queries
can add those counts directly. A change of fields copies only affected
pages, grouping edits across base attributes. Losing the last member
of a field set drops it from that snapshot. Older snapshots keep their
original entries. Changing a value without changing the fields leaves
the directory alone.

### Lookup by value

With `:index? true`, a persistent map holds each distinct value's set of
entity IDs. References and unique attributes enable this index automatically.
With the index off, value lookup scans the blocks. Dictionary equality scans
find the constant's code once per block and can skip blocks that lack it.
An integer scan can use the optional WebAssembly selector. A fresh `d/q`
returns a set of tuples with no guaranteed iteration order.

An equality index can supply a team count from the size of one ID set.
Returning every member still requires constructing the result tuples.
A salary range still scans the column because the reverse map has no
salary ordering. See [when to add a reverse index](reverse-indexes.md)
for the read times, memory and write costs.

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

An append beyond a full block shares that block and starts a new one.
For a single append to a shorter block or removal of a single-row entity,
the engine can copy packed values into a new array and adjust the ID
offsets directly. A consecutive run needs only its first ID. A dictionary
can be shared while every entry is still used and no new entry is needed.
Distinct strings can stay in a direct array while they remain distinct.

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

[Storage tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/storage_test.cljs) check typed
round trips, dictionary widths, entity runs, numeric comparisons, block
sharing across branches and retained parents. A deterministic test compares
transactions against a plain set of pairs, both with and without a reverse
index.
