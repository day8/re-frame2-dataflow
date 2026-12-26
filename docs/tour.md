# From rows to vectors

Imagine a directory that lists **engineers earning at least $100,000**.
Bob is an engineer earning $95,000. How does the database decide
whether to show his name? We'll work it out on paper. You can skip
straight to [the physical layout](#one-ev-table-per-attribute) if you
already use EAV.

## EAV

Start with a familiar table, one row per employee. Follow Bob's salary
in green. The **row ID** tells us who (`102`), the **column heading**
tells us what (`:salary`), and the **cell** tells us how much (`95000`).
Together they make one entity–attribute–value fact, `[102 :salary 95000]`.

![Three employee rows become nine EAV facts. Bob's row becomes three facts with ID 102, one each for his name, department and salary.](row-to-eav.svg)

Each ID appears three times, once per attribute. Three employees
give us nine facts.
Try reading Nora's department the same way. You should get `[103 :dept :sales]`.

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
JavaScript handles these three salaries. On longer vectors,
[optional WebAssembly SIMD](simd.md) can compare four 32-bit
integers at once.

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

What about that earlier question, “Who earns exactly $95,000?” The same
salary vector can answer it with a scan. If you ask often, you can
[index just that attribute](storage.md#lookup-by-value) to go
directly from the amount to the matching IDs.

## How does a pull put Bob's row back together?

The attribute dictionary answers “Where are the salaries?” A **pull**
starts with an entity ID and assembles a record. Given just `102`,
which tables should we visit to fetch everything we know about Bob?

Dataflow keeps an **entity directory** for this. It maps each ID to
the set of attributes that entity has. The entry for `102` points to
`#{:name :dept :salary}`. The values stay in the EV tables.

![A wildcard pull follows ID 102 to Bob's field set, then looks up 102 in the name, department and salary tables to assemble one employee record.](entity-pull.svg)

`(d/pull db '[*] 102)` follows those three keys and looks up `102` in
each table. Even if the database has hundreds of other attributes, the
pull can skip them all. With `(d/pull db [:name] 102)`, the directory
confirms that Bob has a name and only the name table needs a value
lookup. [Try a pull with a missing field](storage.md#pulling-one-employee).

We can now answer [all three index questions](#why-keep-facts-in-several-orders)
with the same EV tables and a compact directory, without maintaining
a full index in each order.

<details markdown="1">
<summary>How much space does the directory take?</summary>

Maya, Bob and Nora share one immutable set of field names. On larger
datasets, the [directory can encode those sets](storage.md#how-the-directory-stores-fields)
in a byte per ID or omit the codes on a full, uniform page. Snapshots
also [share unchanged data](values.md), so keeping an undo history
doesn't require copying the whole database on each edit.

</details>

Next, [express the same question in Datalog](views.md) and keep the result current as salaries change.
