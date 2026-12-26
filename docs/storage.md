# EV per A

<span id="columnar-eav-one-ev-table-per-attribute"></span>

How can one database hold text, keywords and numbers and still scan
salaries as a contiguous array of integers? Follow Bob's salary through
three representations of an employee directory. The application supplies
the data once. The way we store it determines how much work a query does.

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

<span id="eav"></span>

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

### Why keep facts in several orders?

Suppose we want to find Bob's salary fact. Which part of the triple
do we already know? Choose an index that puts those fields first
and the matching facts sit together. Read the **bold** fields as lookup keys.

| Question | Order | Same fact, different keys |
| --- | --- | --- |
| What do we know about Bob? | EAV | **`102`** · `:salary` · `95000` |
| What are everyone's salaries? | AEV | **`:salary`** · `102` · `95000` |
| Which employee IDs match a salary of $95,000? | AVE | **`:salary` · `95000`** · `102` |

A [covering index](https://www.sqlite.org/queryplanner.html#covering_indexes)
contains everything a particular query needs. In the last row we can
look up `:salary` and `95000` together and read Bob's ID straight from
the entry. Asking for his name as well requires another fact.

[DataScript](https://cljdoc.org/d/datascript/datascript/1.8.1/api/datascript.core#datoms)
maintains EAVT and AEVT for all facts and AVET for selected attributes.
Each extra index takes space and adds work when a fact changes.

<details id="what-does-the-t-in-eavt-mean" markdown="1">
<summary>What does the T in EAVT mean?</summary>

`T` identifies the transaction that asserted a fact. If Bob's name and
salary arrived together, they share a transaction ID. A later raise
gives his new salary a new transaction ID. His name keeps its original
one. That lets you ask which current facts came from the same update.
DataScript [doesn't retain a full history by default](https://github.com/tonsky/datascript#history).

Dataflow stores the current facts in each database value. The EV tables
carry no transaction IDs. To see what changed in an edit, inspect
`d/with`. For undo, keep the earlier database value.

</details>

Look at the V column in the triples above. It mixes strings, keywords
and integers. A salary filter needs only the integers. How could we read
them in sequence without keeping the facts in several orders?

<span id="one-ev-table-per-attribute"></span>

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

Choosing the table by attribute and reading it in entity order gives
us the access pattern of AEV. We can also read **just the V vector**.
A salary scan can leave every name and department untouched.

This layout is a form of **vertical partitioning**. Abadi and colleagues
describe the same idea for RDF triples in [section 3.1 of their 2007 paper](https://www.cs.umd.edu/~abadi/abadirdf.pdf#page=4).
The [initial loader](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs)
can build the tables directly from the input maps, skipping the
intermediate table of nine triples.

## Inside an EV table

Once we have a pair of vectors, we can use techniques from analytical
databases to store and scan each one efficiently. Dataflow splits the
table into blocks ordered by entity ID. Within each block it can choose
a compact representation for E and V independently. E and V stay paired
by position.

Here, each populated table fits in one block. The IDs `[101 102 103]`
are consecutive, so the block records the first ID, `101`, and omits the
ID array. Bob's ID is `101 + 1`. His value is at position 1, counting
from zero. The representation of V depends on the attribute.

| Table key | What the value column holds | How to read Bob's entry |
| --- | --- | --- |
| `:name` | Distinct strings `["Maya" "Bob" "Nora"]` | Read `"Bob"` directly. |
| `:dept` | One-byte codes `[0 0 1]` in a `Uint8Array` | Code `0` selects `:engineering` from `[:engineering :sales]`. |
| `:salary` | Integers `[120000 95000 105000]` in an `Int32Array` | Read `95000` directly. |

The salary values occupy just 12 bytes. Try reading the pairs back
with `d/datoms`. It returns them in entity order and resolves the
department codes for you. Use `d/string-block` to inspect the names.

```clojure
(vec (d/datoms staff :salary))
;; => [[101 120000] [102 95000] [103 105000]]

(vec (d/datoms staff :dept))
;; => [[101 :engineering] [102 :engineering] [103 :sales]]

(d/string-block staff :name 102)
;; => {:entities [101 102 103] :strings ["Maya" "Bob" "Nora"] :codes nil}
```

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

Look at the two dictionaries in this example. The **attribute dictionary**
uses `:office` to find a table. The **string dictionary** inside that
table's block lets the scan look up `"Sydney"` once and search three
one-byte codes for `0`. The two matching positions give IDs 101 and 102.

`d/string-block` returns a diagnostic copy with the IDs reconstructed,
or `nil` for a missing fact. Compare `:codes [0 0 1]` for offices with
`:codes nil` for names. When every string is distinct, the codes would
just repeat the positions, so Dataflow omits them. Both layouts can
occur in the same table. A code belongs to one block and can change
when that block is rewritten.

<details id="searching-by-prefix" markdown="1">
<summary>How does a prefix search use the dictionary?</summary>

Consider a search for names starting with `"Mc"`. A block of five labels
could have only three different spellings.

```text
E                   [ 13,  19,  21,  39,  40 ]
V codes             [  0,   1,   0,   2,   1 ]
dictionary          ["McKay", "Liu", "McNeil"]
starts-with? "Mc"   [  yes,    no,     yes  ]
matching E          [ 13,  21,  39 ]
```

The scan tests three spellings for the prefix. If none match, it
skips the codes. For one matching spelling, it searches for that code.
Here two spellings match, so the scan tests the five codes against a
mask that marks the matching dictionary entries.

An ID-only scan reuses that mask across blocks and writes matching IDs
directly to the result buffer. It drops consecutive duplicates when
several values match on one entity. With distinct strings, an exact
match gives the position in E directly, but a prefix search still has
to test each string. The [browser measurements](measurements.md#string-searches)
compare repeated labels with distinct profile paths.

</details>

<span id="which-names-reach-the-screen"></span>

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
That decision concerns one query. A materialised view keeps a query
result up to date across edits.

### Vectorised processing

Now ask for IDs alone. Look at the salary filter in isolation.
Follow the matching positions from V to E, counting from zero.

```text
Position                0       1       2
Salary vector V    120000   95000  105000
E = 101 + position    101     102     103

Positions where V >= 100000    [0 2]
IDs at those positions         [101 103]
```

This is a **vectorised scan**. The engine applies one test to a block
of values without reconstructing employee records. Its JavaScript loop
checks one salary at a time. On longer vectors, optional WebAssembly
SIMD can compare several salaries in one instruction.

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
in the other. In that case the query matches by ID.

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

Count the typed buffers in both snapshots separately. In `revised`,
the salary IDs `[101 103]` need offsets `[0 2]`, and the mentor IDs
`[101 101]` need offsets `[0 0]`. Each of these offsets fits in one byte.

| Buffer | `staff` | `revised` |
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

## Reading

Start with Bob's salary fact again. The part we know determines which
structure the database reads.

### Lookup by entity ID

For Bob's salary, choose `:salary` and find the block containing ID
`102`. In our example the position is `102 − 101 = 1`. Reading position
1 in V gives `95000`.

<details markdown="1">
<summary>How does lookup work across blocks and gaps?</summary>

A lookup finds the last block whose first ID is less than or equal to the
requested ID. Subtract the first ID to get the requested offset.
In a consecutive block that offset is the position, provided it falls
within the block. Otherwise a binary search finds the start of the
matching run in the offset array. For `b` blocks, `n` rows in the selected
block and `r` results, the cost is `O(log b + 1)` for consecutive IDs and
`O(log b + log n + r)` for stored offsets, excluding result hashing.

</details>

### Lookup by value

Who earns exactly $95,000? Without a reverse index, Dataflow scans
the salary blocks for `95000`. With `:index? true`, a map takes the
amount straight to the set of IDs `#{102}`. References and unique
attributes get this index automatically. A range test such as
`>= 100000` still scans the column because the map has no salary order.

<span id="how-does-a-pull-put-bobs-row-back-together"></span>

### Pulling one employee

Given just Bob's ID, a wildcard pull needs to find his attributes.
The **entity directory** maps each ID to a set of field names. Values
stay in the EV tables. A pull looks up each requested attribute Bob
has and skips the other tables.

All three employees in `staff` share one immutable set,
`#{:name :dept :salary}`. Bob loses `:salary` and Maya gains `:mentors`
in `revised`. Nora keeps the original set.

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

<details id="how-the-directory-stores-fields" markdown="1">
<summary>How the directory stores fields</summary>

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
sequence of additions and at least half the occupied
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

</details>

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

## Updating

Give Bob a raise, keeping the original `staff` value. Which vectors
have to change?

```clojure
(def raised (d/db-with staff [{:db/id 102 :salary 105000}]))
(:salary (d/pull raised [:salary] 102)) ;; => 105000
(:salary (d/pull staff [:salary] 102))  ;; => 95000
```

The IDs are unchanged. Of the EV buffers, Dataflow copies only the
salary block's V vector, 12 bytes in this example. The name and
department blocks stay shared. The salary table receives one removal
and one addition, `{[102 95000] -1, [102 105000] 1}`. An edit that
leaves the same facts contributes no changes.

A bulk load groups the incoming rows before packing, so the first block
is never copied once per insertion. For a small update, the largest source
of copying is the touched block. The default target is 512 rows. Set
`:block-size` on an attribute to tune this trade-off. Splits respect entity
boundaries. A single entity with more values than the target gets a larger
block of its own. Removing an entire block drops its token. Sparse neighbours
are left intact, which favours sharing over compaction.

<details markdown="1">
<summary>When can a transaction reuse a vector?</summary>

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

</details>

## Testing the contract

[Storage tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/storage_test.cljs) check typed
round trips, dictionary widths, entity runs, numeric comparisons, block
sharing across branches and retained parents. A deterministic test compares
transactions against a plain set of pairs, both with and without a reverse
index.
