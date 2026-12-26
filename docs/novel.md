---
hide:
  - toc
  - path
---

# How novel is “EV per A”?

When I invented the “EV per A” technique to facilitate vectorised scans
during queries, I thought I had created something novel. Sadly, a search
turned up three papers on the subject. All I'd done was independently
rediscover an idea that was already in print in 1985. There's not much
new in this world.

My reduced claim is that using “EV per A” as the primary storage layout
may be novel among Clojure and ClojureScript implementations of EAV and
Datalog. And maybe I'm the first to combine it in a browser with some of
the techniques used in modern analytical databases.

Dataflow scans small [morsels](https://db.in.tum.de/~leis/papers/morsels.pdf) of data (the default block size is 512 rows).
It can work directly on [compressed data](https://www.cs.umd.edu/~abadi/papers/abadisigmod06.pdf#page=5),
comparing dictionary codes without unpacking the strings. And, with WebAssembly
[SIMD](https://www.cs.columbia.edu/~kar/pubsk/simd.pdf#page=3) enabled, it can
compare four integer values at once.

## 1985 — One table per attribute

George P. Copeland and Setrag N. Khoshafian,
[A Decomposition Storage Model](https://cs-people.bu.edu/mathan/reading-groups/papers-classics/dsm.pdf),
ACM SIGMOD.

Take Bob's salary, `[102 :salary 95000]`. Give `:salary` its own table
and all you need to store in it is `[102 95000]`. They called the ID a
*surrogate*. I call it E.

They kept two copies of each attribute table, one ordered by ID and one
by value. In Dataflow I keep the pairs in ID order and make a reverse
index optional.

## 2007 — The same trick with triples

Daniel J. Abadi, Adam Marcus, Samuel R. Madden and Kate Hollenbach,
[Scalable Semantic Web Data Management Using Vertical Partitioning](https://www.vldb.org/conf/2007/papers/research/p411-abadi.pdf#page=4),
VLDB.

This is the closest match. In section 3.1 the authors take RDF triples
and make one table per property. Each table has two columns, *subject*
and *object*. Call the subject E, the property A and the object V.
There it is. EV per A.

If Bob lists two skills, his ID appears twice in the skills table. If
Nora lists none, she takes up no space in that table.

## 2008 — Even the paired vectors

Peter A. Boncz, Martin L. Kersten and Stefan Manegold,
[Breaking the Memory Wall in MonetDB](https://cse.buffalo.edu/~okennedy/courses/papers/monetdb.pdf#page=3),
*Communications of the ACM*.

Perhaps I could still claim the idea of turning each two-column table
into a pair of arrays? No luck. The authors describe how MonetDB stored
each *Binary Association Table* in two arrays. They called the two
columns the *head* and the *tail*. I called them E and V.

```text
:salary
    E     101      102      103
    V  120000    95000   105000
```

To count salaries above $100,000, I can scan the bottom row without
reading a single employee ID. That's what I wanted from the design
in the first place.
