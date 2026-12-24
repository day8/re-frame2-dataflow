# Reachability as a derived attribute

Suppose a user follows two people who both follow the same writer. Who can
the user reach by following one or more links? If they unfollow one person,
does the writer disappear?

`closure` answers this question for a directed graph. It takes a database,
a new attribute name and a source attribute of type `:ref`. The source may
have one or many values per entity. The derived attribute is read-only and
always has many values.

```clojure
(require '[re-frame2.dataflow :as d])

(def network
  (-> (d/empty-db {:follows {:type :ref :many? true}})
      (d/db-with [[:db/add 1 :follows 2]
                  [:db/add 1 :follows 3]
                  [:db/add 2 :follows 4]
                  [:db/add 3 :follows 4]])
      (d/closure :reachable :follows)))

(:reachable (d/pull network '[*] 1))
;; => #{2 3 4}

(def edited (d/db-with network [[:db/retract 1 :follows 2]]))
(:reachable (d/pull edited '[*] 1))
;; => #{3 4}
```

The second route through 3 keeps 4 in the result. Removing both direct links
would leave 1 without a `:reachable` entry. The earlier database still has
both links. You can use the derived attribute in a query like any other
reference.

## Cycles

Each pair appears once regardless of the number of routes between its
endpoints. A path must have at least one edge. Adding `[4 :follows 1]` to
the edited network closes a cycle through 1, 3 and 4. Each of these three
users can now reach themselves. To exclude the starting user from a query
result, add a `not=` predicate between the two IDs.

## How a transaction updates the result

The engine keeps direct neighbours, reachable destinations by source and
the reverse mapping from each destination to its possible starting points.
All three maps belong to a database snapshot.

1. **Find possible starting points.** For each edge change from A to B,
   schedule A and every source that could already reach A. The first changed
   edge on any newly available or lost path has an unchanged prefix. This
   makes the old reverse mapping sufficient even for simultaneous edits.
2. **Expand new paths.** For a source affected only by insertions, start
   with the destinations of the scheduled edges. Follow outgoing edges in
   the final graph from newly discovered vertices only. Edges added at
   previously reachable vertices have already supplied starting destinations.
3. **Check lost paths.** A source affected by a deletion gets a fresh walk
   through the final graph. This handles cycles and alternative routes
   without counting paths. Each affected source gets at most one such walk
   per transaction.
4. **Emit membership changes.** The set difference produces one positive
   change per newly reachable pair and one negative change per lost pair.
   A direct edge can change without changing the materialised answer.

## When to use it

Use this view when repeated queries need reachability across many starting
points. Budget for the number of **reachable pairs**, which can grow much
faster than the edge count. A ring of N vertices has only N edges and N²
reachable pairs. The result and both lookup directions grow with those
pairs. Removing a single edge from the ring can require a walk from every
vertex. For an occasional query from a single start, a direct graph walk may
be a better fit.

This operator handles transitive closure of a single relation. General
recursive rules, path enumeration and shortest paths are outside its scope.
