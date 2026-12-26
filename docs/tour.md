# EV per A

The [EAV and Datalog example](eav.md) describes a directory in terms of
facts. The query says which employees qualify. How can the browser find
them quickly without building an employee record for every person?

Dataflow groups facts by attribute. A dictionary maps each attribute
to a two-column table of entity IDs and values. **One EV table per A**
is a storage choice. You use exactly the same Datalog query either way.

<span id="eav"></span>

## Why keep facts in several orders?

EAV describes what a fact means. How do we find it quickly? One common
approach is to index the facts in several orders. Each order groups
different facts together. The fields in bold are the ones we know
when we start looking.

| Question | Order | Same fact, different keys |
| --- | --- | --- |
| What do we know about Bob? | EAV | **`102`** · `:salary` · `95000` |
| What are everyone's salaries? | AEV | **`:salary`** · `102` · `95000` |
| Which employee IDs match a salary of $95,000? | AVE | **`:salary` · `95000`** · `102` |

A **covering index** contains both the fields a query searches and the
fields it returns. In the last example, look up `:salary` and `95000`
together. The matching entry already contains `102`, so we can return
Bob's ID without a second lookup to fetch his record.

[DataScript](https://cljdoc.org/d/datascript/datascript/1.8.1/api/datascript.core#datoms)
maintains EAVT and AEVT for all facts and AVET for selected attributes.
The extra `T` identifies the [transaction that asserted the fact](storage.md#what-does-the-t-in-eavt-mean).
Each extra index takes space and adds work when a fact changes.

## One EV table per attribute

Look at the three salary facts. They all say `:salary`. Move that shared
attribute into a **dictionary key**. Its table needs just two columns,
the entity ID (E) and the value (V). That's **one EV per A**.

![The keys :name, :dept and :salary each point to a table with columns E and V. Reading down the salary table gives IDs 101, 102, 103 and salaries 120000, 95000, 105000. Bob's ID and salary are both second.](attribute-map.svg)

Follow the `:salary` arrow. Read across the second row and you get
`[102 95000]`. Now read **down each column** and turn it sideways.
The result is two parallel vectors. Bob's ID and salary still occupy
the same position, slot 1 counting from zero.

Choosing an attribute and then looking up an ID gives us the access
pattern of AEV. What's unusual is how we can read the values by
themselves. A salary filter can work on a packed column of numbers,
without reading a single employee name or visiting the department table.
The [initial loader](https://github.com/day8/re-frame2-dataflow/blob/main/src/re_frame2/dataflow/facts.cljs)
can build these vectors directly from employee records.

## Inside an EV table

The attribute dictionary does more than organise the facts. It turns
each attribute into a **pair of vectors** that the browser can process
using techniques from modern analytical databases.

Each table is split into blocks. Within a block we can choose a compact
representation for each vector independently. The diagram also shows a
separate office example to illustrate how repeated strings fit in.

![The first ID is 101. Position 1 gives Bob's ID 102 and salary 95000. The office block stores Sydney and Perth once and uses the codes 0, 0, 1.](inside-a-block.svg)

* **Calculate IDs from positions.** The dashed outlines mark computed IDs.
  Consecutive IDs need only a starting ID. Bob's salary is at position
  `102 − 101 = 1`, the second slot. Blocks with gaps store
  [offsets](storage.md#how-the-block-stores-e).
* **Pack integers together.** The schema declares salaries as integers.
  The three values sit side by side in a JavaScript `Int32Array`,
  four bytes each. A salary scan can read those 12 bytes without
  touching names or departments.
* **Share repeated strings.** The office block has its own
  dictionary mapping codes to strings. Look up `"Sydney"` once and
  scan `[0 0 1]` for code `0`. Three bytes of codes identify two
  employees. With three distinct names, the name block
  [needs no code array](storage.md#two-kinds-of-string-column).

## Which names reach the screen?

First, try the salary test on its own. A **vectorised scan** applies
`>= 100000` to the salary vector `[120000 95000 105000]`. Positions 0
and 2 pass. The matching positions in E give us IDs `101` and `103`.
No employee records need to be built.
JavaScript handles these three salaries. Now combine the two conditions.

| Test | Matching employee IDs |
| --- | --- |
| Earns at least $100,000 | `101`, `103` |
| Works in Engineering | `101`, `102` |
| Meets both conditions | **`101`** |

How much work does the query need to do? It depends on what we ask for.

* **IDs only.** Intersect the two lists of matching IDs. Only `101`
  appears in both. We match by ID because an employee can have a
  different position in each table.
* **IDs and names.** The [directory query](views.md#2-ask-once-with-datalog)
  starts with the two engineers. It tests their salaries and reads
  just one name, **Maya**. Waiting until a row qualifies to fetch its
  output fields is called [late materialisation](storage.md#how-the-query-reads-the-columns).
* **A headcount.** When both blocks cover the same consecutive IDs,
  Dataflow can [combine the two tests and count matches](storage.md#what-if-we-only-need-a-count)
  in one pass, without building an intermediate list of IDs.

## What does vectorisation buy us?

SIMD stands for **single instruction, multiple data**. Once salaries sit
side by side in a typed array, the same comparison can test several at
once. The optional WebAssembly implementation compares four 32-bit
integers per instruction. It still needs to get the numbers into
WebAssembly memory, so short scans can be quicker in JavaScript.
[Try both paths and check the answers](simd.md).

For a sense of scale, the 65,536 salaries in a 32-bit integer column
occupy **256 KiB** of value buffers. That figure covers just the amounts.
The ID vectors, block metadata and other attributes are separate. A
salary count can work on the amounts and return one number.

In a [Chromium measurement](measurements.md#counts-and-page-reads) on
65,536 employees, counting salaries of at least $110,000 took 0.55 ms
in JavaScript and 0.225 ms with SIMD enabled. Reading names, joining
other columns and constructing a result set involve different work.

## How does a pull put Bob's row back together?

So far we've started with an attribute and read its column. What if we
start with an entity ID? The [EA directory](ea.md) tells a pull which
attributes Bob has. A [reverse index](indexes.md) starts with a value
and finds the employees who share it.

Together these structures let us answer [all three index questions](#why-keep-facts-in-several-orders)
without maintaining a full copy of every fact in each order.
