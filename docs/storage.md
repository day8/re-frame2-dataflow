# Immutable EV storage

An attribute names one table. A row inside that table is just an entity ID
and one value. Rows are in ascending entity order. Multiple values for the
same entity are contiguous and have set semantics. Their relative order has
no significance. If an entity lacks this attribute it occupies no space here.

For example, a table of people mentored by each employee might contain

```text
E      102   102   104
V      103   104   106
```

The two rows for 102 mean that employee 102 mentors both 103 and 104. A
reverse lookup for 104 returns 102.

## Layout

A persistent sorted map associates the first entity in each block with an
opaque token. A private weak map ties that token to a pair of typed arrays
and an optional value dictionary. No public read returns a mutable buffer.
Keeping an old snapshot alive retains its blocks. Once all snapshots and
pending reads drop a block, its buffers become eligible for garbage collection.

Every E takes four bytes in a `Uint32Array`. The schema determines V.

| Attribute type | V representation | Bytes per V |
| --- | --- | ---: |
| `:int` | Signed `Int32Array` | 4 |
| `:ref` | Positive ID in a `Uint32Array` | 4 |
| `:long` | Safe integer in a `Float64Array` | 8 |
| `:double` | Finite number in a `Float64Array` | 8 |
| `:boolean` | Zero or one in a `Uint8Array` | 1 |
| `:keyword`, `:string`, `:any` | Unsigned index into a block-local dictionary | 1, 2 or 4 |

The safe integer range is −9,007,199,254,740,991 to 9,007,199,254,740,991.
A dictionary containing up to 256 distinct values uses one byte per code.
Up to 65,536 values fit in two bytes. A code only has meaning inside its
own block. Comparing values across blocks requires resolving the codes.

The `:bytes` statistic counts E and V typed buffers. It excludes dictionary
contents, object headers, indexes and the rest of the database. Two snapshots
can share most of these bytes, so adding their totals can overstate the space
their buffers occupy.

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
