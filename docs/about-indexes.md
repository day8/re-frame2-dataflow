---
hide:
  - toc
  - path
---

# About indexes

**What does Bob earn?** Turn the question around. **Who earns $95,000?**

Both questions lead to the same fact, `[102 :salary 95000]`. In the
first case we start with Bob's ID, `102`. In the second we start with
the amount, `95000`. How do we find the fact quickly from either end?

A common approach in EAV databases is to keep several **covering
indexes**, each ordering the facts differently. Dataflow relies mainly
on **one EV table per attribute**. It uses compact columns and vectorised
scans to answer many questions from that one layout.

## Covering indexes

An **index** helps you find data using something you already know.
Imagine a salary index that says “$95,000 → row 17”. You still have
to read row 17 to learn the employee's ID.

Now store “$95,000 → employee 102” instead. The entry gives you the
ID directly. This is a [covering index](https://www.sqlite.org/queryplanner.html#covering_indexes)
for that query because it contains both the search key and the answer.
Ask for the employee's name too and you need another fact.

### Why keep facts in several orders?

Take the names and salaries of three employees. An **EAV** index
sorts these six facts first by entity, then by attribute, then by
value. Change the order of the letters and you change which facts
sit together.

Choose a question. The table shows the same six facts in the order
that helps answer it. **Bold** marks the search key.

<div id="index-orders" markdown="1">

<fieldset>
  <legend>Which facts do you need?</legend>
  <label><input type="radio" name="order" value="eav" checked> Bob's record</label>
  <label><input type="radio" name="order" value="aev"> All salaries</label>
  <label><input type="radio" name="order" value="ave"> Who earns $95,000?</label>
</fieldset>

<div class="df-eav" markdown="1">

**EAV** groups facts by entity. Start at ID `102` and read until the ID changes.

| Entity | Attribute | Value |
| --- | --- | --- |
| 101 | :name | "Maya" |
| 101 | :salary | 120000 |
| **102** | :name | "Bob" |
| **102** | :salary | 95000 |
| 103 | :name | "Nora" |
| 103 | :salary | 105000 |

</div>

<div class="df-aev" markdown="1">

**AEV** groups facts by attribute. Read the `:salary` entries in employee ID order.

| Attribute | Entity | Value |
| --- | --- | --- |
| :name | 101 | "Maya" |
| :name | 102 | "Bob" |
| :name | 103 | "Nora" |
| **:salary** | 101 | 120000 |
| **:salary** | 102 | 95000 |
| **:salary** | 103 | 105000 |

</div>

<div class="df-ave" markdown="1">

**AVE** orders each attribute by value. Look up `:salary` and `95000` together to get ID `102`.

| Attribute | Value | Entity |
| --- | --- | --- |
| :name | "Bob" | 102 |
| :name | "Maya" | 101 |
| :name | "Nora" | 103 |
| **:salary** | **95000** | 102 |
| :salary | 105000 | 103 |
| :salary | 120000 | 101 |

</div>

</div>

The order matters even when two indexes contain exactly the same facts.
In AEV, finding `:salary` is easy, but `95000` could be anywhere among
the salaries. In AVE the salary amounts themselves are in order.

### How a Datalog query uses them

Suppose we want the **name** of everyone earning $95,000.

```edn
[:find ?name
 :where [?e :salary 95000]
        [?e :name ?name]]
```

1. The first pattern supplies an attribute and value. An AVE lookup
   returns `102`, binding `?e` to Bob's ID.
2. The second pattern is now `[102 :name ?name]`. An EAV lookup using
   `102` and `:name` returns `"Bob"`.

Each lookup supplies the missing part of its pattern. Passing the ID
from one to the other performs the join. The answer is `#{["Bob"]}`.

Each additional order takes space. When Bob gets a raise, every index
containing his salary has to reflect the new amount.

[DataScript](https://cljdoc.org/d/datascript/datascript/1.8.1/api/datascript.core#datoms)
keeps EAVT and AEVT for every fact. Its AVET covers references, unique
attributes and those explicitly indexed by value.
[Datomic](https://docs.datomic.com/indexes/index-model.html) also keeps
VAET for references. Datalog itself doesn't prescribe a set of indexes.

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

## Dataflow's indexes

Dataflow has three ways to look up stored facts. The EV tables hold
every fact, the EA directory records which fields exist, and reverse
indexes cover selected attributes. Queries can also build temporary
indexes for joins.

### EV per A

This is the workhorse. Each attribute (A) is a dictionary key. It
selects a table with two columns, entity IDs (E) and values (V),
ordered by ID. That gives us the access pattern of AEV. Here are
the two columns for `:salary`, turned sideways.

```text
Employee ID   101      102      103
Salary     120000    95000   105000
```

Read down the middle to find Bob's salary. To go the other way, scan
the salary vector for `95000` and read the ID at the matching position.
Then look up that ID in the `:name` table. The query still returns
`#{["Bob"]}`.

What makes the scan practical? The paired vectors let Dataflow use
techniques from modern analytical databases.

* **Read fewer bytes.** These three salaries occupy 12 bytes in a
  JavaScript `Int32Array`. Consecutive IDs need only a starting ID.
* **Compare codes.** When office names repeat, the database can look
  up a name once in a block's dictionary and scan its integer codes.
* **Process a block at a time.** A vectorised scan applies a test
  across a column without building employee records. On longer integer
  columns, optional WebAssembly SIMD can compare several values in one
  instruction.

### EA and pulls

To display Bob's whole record, the **entity directory** tells `d/pull`
which attributes belong to `102`. In our six-fact example it holds
`#{:name :salary}`. The values come from the two EV tables.

A pull is optional. The Datalog query above already returns the name.
Its patterns specify the attributes, so it skips the individual
directory entries. Some counts can use a summary of how many entities
have each combination of attributes.

### Reverse indexes

If we ask about exact salaries repeatedly, we can add a reverse index
on `:salary`. It maps `95000` to the set of IDs `#{102}`, saving the
scan. This gives us an AVE-style equality lookup. The map doesn't keep
salaries in order, so a range such as `>= 100000` still uses the column.

Start with the scan for ordinary attributes. Add `:index? true` where
repeated equality lookups justify the extra memory and work on edits.
References and unique attributes get a reverse index automatically.

## What changes when Bob gets a raise?

Suppose Bob now earns $105,000, the same as Nora.

| Structure | Work for this edit |
| --- | --- |
| EV per A | Replace the amount beside ID `102` in the salary block. The names stay untouched. |
| EA directory | None. Bob still has the same attributes. |
| Reverse index on salary, if enabled | Remove the entry for `95000` and add Bob to Nora's set, giving `105000 → #{102 103}`. |
