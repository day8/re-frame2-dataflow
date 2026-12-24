# Reachability as a derived attribute

User 1 follows two people who both follow the same writer, user 4.
If user 1 unfollows one person, can they still reach the writer?

```text
1 → 2 → 4
1 → 3 → 4
```

[Start a ClojureScript REPL](README.md#start-a-clojurescript-repl) and run the blocks
in order. An arrow means “follows”. Each `:db/add` below records one arrow.

## Follow one or more links

The `:follows` attribute holds direct links. `d/closure` follows those links
as far as they go and maintains the destinations in a new, read-only
attribute called `:reachable`. Compare the two sets for user 1.

```clojure
(require '[re-frame2.dataflow :as d])

(def network
  (-> (d/empty-db {:follows {:type :ref :many? true}})
      (d/db-with [[:db/add 1 :follows 2]
                  [:db/add 1 :follows 3]
                  [:db/add 2 :follows 4]
                  [:db/add 3 :follows 4]])
      (d/closure :reachable :follows)))

(d/pull network '[*] 1) ;; => {:db/id 1 :follows #{2 3} :reachable #{2 3 4}}
```

The writer appears once even though there are two routes. The source
attribute must be a reference (`:ref`) and may have one or many values
per entity. The derived attribute always allows multiple destinations.

## Break one route, then the other

Predict which destinations disappear when user 1 unfollows user 2. Check
the transaction report for the pairs removed from `:reachable`.

```clojure
(def report (d/with network [[:db/retract 1 :follows 2]]))
(def edited (:db-after report))
(get-in report [:changes :reachable]) ;; => {[1 2] -1}
(:reachable (d/pull edited '[*] 1)) ;; => #{3 4}
```

The route through 3 still reaches 4. Now remove that last link from 1.
With no outgoing links and no other facts about user 1, `d/pull` returns
`nil`. The original database still has both links.

```clojure
(def isolated (d/db-with edited [[:db/retract 1 :follows 3]]))
(d/pull isolated '[*] 1) ;; => nil
(:follows (d/pull network '[*] 1)) ;; => #{2 3}
```

## Cycles

Start again from `edited`, where user 1 still follows 3. What changes if
the writer follows user 1 back?

```clojure
(def cycle-db (d/db-with edited [[:db/add 4 :follows 1]]))
(:reachable (d/pull cycle-db '[*] 1)) ;; => #{1 3 4}
```

A path must have at least one link. Now `1 → 3 → 4 → 1` brings user 1 back
to the start. If you only want other people, use a [query](queries.md)
that excludes the starting ID. Pass user 1 as the `?start` input.

```clojure
(def others
  '[:find ?end
    :in $ ?start
    :where [?start :reachable ?end]
           [(not= ?start ?end)]])

(d/q others cycle-db 1) ;; => #{[3] [4]}
(d/q others isolated 1) ;; => #{}
```

Each query returns a set of result rows. For the isolated user there
are no matches, so you get an empty set.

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
