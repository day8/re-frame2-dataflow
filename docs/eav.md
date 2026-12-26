---
hide:
  - toc
  - path
---

# EAV and Datalog

*Already comfortable with EAV and Datalog? Feel free to skip this page.*

Imagine you're building an employee directory. You have a table of
employees and a question. **Which engineers earn at least $100,000?**

EAV describes the information in the table as individual **facts**.
Datalog lets you ask questions by matching those facts. You can try
the examples here in your browser, even if you've never written
ClojureScript.

Pick any name, department or salary to see the fact behind that cell.

<div id="staff" markdown="1">

| ID | Name | Department | Salary |
| ---: | --- | --- | ---: |
| 101 | Maya | Engineering | $120,000 |
| 102 | Bob | Engineering | $95,000 |
| 103 | Nora | Sales | $105,000 |

</div>

You can answer the question by eye. Maya qualifies. Bob works in
Engineering but earns too little. Nora earns enough but works in Sales.
A correct query should return just Maya's ID and name.

## One cell, one fact { #eav }

Select Bob's salary. Read the three parts of `[102 :salary 95000]` as
“employee 102 earns $95,000”. Each fact is a **triple**.

* **Entity** — which thing? `102` identifies Bob, even if someone else
  has the same name.
* **Attribute** — which property? `:salary` is the column heading,
  written as a *keyword*. The colon is part of the keyword.
* **Value** — what's in the cell? `95000` is a number. The dollar sign
  and comma are just for display.

That's **entity–attribute–value**, or **EAV**. Each pair of square brackets
groups the three parts of a fact. Bob's row gives us three facts, all
with the same ID.

```edn
[102 :name   "Bob"]
[102 :dept   :engineering]
[102 :salary 95000]
```

`"Bob"` is a string. `:engineering` is a keyword, a convenient label for a
department. Try writing Nora's department as a fact before selecting it
in the table. You should get `[103 :dept :sales]`.

## Ask for the part you don't know

Suppose you know Bob's ID and want his salary. Take the fact you just
read and put a variable where the answer belongs. Text after `;` is a comment.

```edn
[102 :salary 95000]    ; a fact
[102 :salary ?pay]     ; a pattern
```

**Datalog** is a query language. You describe the patterns that must
match together. A name beginning with `?` stands for a value to be found.
Read `:where` first. It gives the pattern to match against the facts.
Then read `:find` to see which values come back.

<div class="df-lab" id="pay" data-label="Find a salary" data-try="Try 103" data-from="102" data-to="103" markdown="1">

```edn
[:find ?pay
 :where [102 :salary ?pay]]
```

</div>

The answer is `#{[95000]}`. The outer `#{…}` means a **set** of distinct
rows, in no particular order. The inner `[95000]` is one row with one
column. Each editor runs independently in your browser with the facts introduced
so far. Edit the query directly or try the suggested change. **Reset**
restores that editor's starting query.

**Change `102` to `103`.** Which fact supplied the new answer?
Matching `[103 :salary 105000]` gives `?pay` the value `105000`.
Giving a variable a value is called **binding** it. Open **See the matches**
to inspect the bindings after each pattern or test in `:where`.

## Find the engineers

Now we know the value, `:engineering`, and want the employee IDs.
Move the variable to the first position. We'll call it `?e` for
“employee”. You could use `?employee` instead, as long as you change
both occurrences.

<div class="df-lab" id="engineers" data-label="Find employee IDs" data-try="Try :sales" data-from=":engineering" data-to=":sales" markdown="1">

```edn
[:find ?e
 :where [?e :dept :engineering]]
```

</div>

For Engineering, two facts match. Each gives us a different binding for `?e`.

| Matching fact | Binding |
| --- | --- |
| `[101 :dept :engineering]` | `?e = 101` |
| `[102 :dept :engineering]` | `?e = 102` |

The answer is `#{[101] [102]}`. Try `:sales` instead. Only Nora's ID,
`103`, should come back. How do we put the right name beside each ID?

## Match each ID to the right name

Add a second pattern for the name. **Use the same variable `?e` in both
patterns.** Wherever that variable appears in one match, its value must
be the same.

<div class="df-lab" id="names" data-label="Join IDs to names" data-try="Try ?other" data-from="?e :name" data-to="?other :name" markdown="1">

```edn
[:find ?e ?name
 :where
 [?e :dept :engineering]
 [?e :name ?name]]
```

</div>

For Bob, the department fact fixes `?e` at `102`. The second pattern
effectively becomes `[102 :name ?name]`, so only `"Bob"` fits. This is
a **join**. The two rows are `[101 "Maya"]` and `[102 "Bob"]`.

**Break the join.** How many rows would you get if the last `?e` were
`?other` instead? Try it. Look for `[102 "Nora"]` in the result.

<details markdown="1">
<summary>How did Nora get Bob's ID?</summary>

The first pattern still finds two engineers. The second can now pick
any of the three names for **each** engineer. That makes six pairs.
`[102 "Nora"]` means 102 is an engineer and *someone* is named Nora.
Both statements are true. The error is in the pairing.

Open **See the matches** under the query. In that row you'll see
`?e = 102` and `?other = 103`. Restore `?e` in the name pattern to
require that the two facts describe the same person.

</details>

## Filter by salary

Match each engineer's salary with `[?e :salary ?pay]`. Then test it
with `[(>= ?pay 100000)]`. The operator goes first, so read this as
“is pay greater than or equal to 100,000?” A test that keeps or rejects
a match is called a **predicate**.

<div class="df-lab" id="live-query" data-label="Find qualifying engineers" data-try="Try 95000" data-from="100000" data-to="95000" markdown="1">

```edn
[:find ?e ?name
 :where
 [?e :dept :engineering]
 [?e :salary ?pay]
 [(>= ?pay 100000)]
 [?e :name ?name]]
```

</div>

The answer is `#{[101 "Maya"]}`. Open **See the matches** and find the
line where Bob drops out. Nora never got past the department pattern.
The test uses `?pay`, but the result contains only the two columns named
in `:find`.

**Does exactly $95,000 count?** Change the threshold to `95000`.
Bob joins Maya. Now change `>=` to `>`. Bob disappears again.
If you want to inspect their salaries, add `?pay` to the end of the
`:find` line.

## What if a cell needs two values?

Bob lists two skills. Maya lists one. Nora hasn't filled in her profile.
A single `Skill` column would need a list in Bob's cell and an empty
cell in Nora's. With EAV, we add one fact per skill.

```edn
[101 :skill :sql]
[102 :skill :sql]
[102 :skill :python]
```

Unlike `:salary`, which has one current value per employee, `:skill` is
declared to allow many. There's no `:skill` fact for Nora. We don't
know whether she knows SQL.

**Three facts, how many different skills?** Predict what happens when
you remove `?e` from the `:find` line only.

<div class="df-lab" id="skills" data-extra="skills" data-label="List skills" data-try="Skills only" data-from="?e ?skill" data-to="?skill" markdown="1">

```edn
[:find ?e ?skill
 :where [?e :skill ?skill]]
```

</div>

With both columns, `[101 :sql]` and `[102 :sql]` are different rows.
When you return just `?skill`, both give `[:sql]`. A set keeps that row
once. The result is `#{[:sql] [:python]}`.

## Who manages each employee?

A value can also be another entity's ID. The directory records two
more facts, this time using a **reference** called `:manager`.

```edn
[102 :manager 101]    ; Bob reports to Maya
[103 :manager 102]    ; Nora reports to Bob
```

Follow the ID from the value of one fact to the entity of the next.

```text
[102 :manager 101]
              └──→ [101 :name "Maya"]
```

The query below returns `["Bob" 101]` and `["Nora" 102]`.
**Replace the manager ID with the manager's name.** Add a pattern
for the manager's name and change the second column of `:find` to
return it. Keep the employee's name in the first column.

<div class="df-lab" id="managers" data-extra="managers" data-label="Look up a manager" markdown="1">

```edn
[:find ?employee ?boss
 :where
 [?e :name ?employee]
 [?e :manager ?boss]]
```

</div>

<details markdown="1">
<summary>A hint about the two IDs</summary>

`?e` is the employee's ID. `?boss` is the manager's ID. Which one
belongs in the first slot of `[___ :name ?manager]`? Keep both closing
brackets at the end of the query.

</details>

<details markdown="1">
<summary>Check your query and answer</summary>

```edn
[:find ?employee ?manager
 :where
 [?e :name ?employee]
 [?e :manager ?boss]
 [?boss :name ?manager]]
```

You should get `#{["Bob" "Maya"] ["Nora" "Bob"]}`. Using `?e` in the last
pattern would give everyone their own name as manager. Maya has no
recorded manager, so she doesn't appear in the first column.

Now add `[?e :skill :sql]` to `:where`. Only `["Bob" "Maya"]` remains.
Maya has a recorded SQL skill but no manager. Nora has a manager but no
recorded SQL skill.

</details>

<details markdown="1">
<summary>Run these examples in a ClojureScript REPL</summary>

The browser editors accept a query vector. In ClojureScript, put a quote
before the vector to pass the query as data to `d/q`. Run the blocks in
order in a fresh REPL.

```clojure
(require '[re-frame2.dataflow :as d])

(def db
  (-> (d/empty-db {:name    {:type :string}
                   :dept    {:type :keyword}
                   :salary  {:type :int}
                   :skill   {:type :keyword :many? true}
                   :manager {:type :ref}})
      (d/db-with [{:db/id 101 :name "Maya" :dept :engineering :salary 120000}
                  {:db/id 102 :name "Bob"  :dept :engineering :salary 95000}
                  {:db/id 103 :name "Nora" :dept :sales       :salary 105000}])))

(d/q '[:find ?pay :where [102 :salary ?pay]] db) ;; => #{[95000]}
(d/q '[:find ?pay :where [103 :salary ?pay]] db) ;; => #{[105000]}
(d/q '[:find ?e :where [?e :dept :engineering]] db) ;; => #{[101] [102]}
(d/q '[:find ?e ?name :where [?e :dept :engineering] [?e :name ?name]] db)
;; => #{[101 "Maya"] [102 "Bob"]}
```

```clojure
(def engineers
  '[:find ?e ?name
    :where
    [?e :dept :engineering]
    [?e :salary ?pay]
    [(>= ?pay 100000)]
    [?e :name ?name]])

(d/q engineers db) ;; => #{[101 "Maya"]}
(def raised (d/db-with db [{:db/id 102 :salary 105000}]))
(d/q engineers raised) ;; => #{[101 "Maya"] [102 "Bob"]}
(d/q engineers db)     ;; => #{[101 "Maya"]}
```

Giving Bob a raise creates a new snapshot. The original snapshot
still answers the query using Bob's old salary.

```clojure
(def directory
  (d/db-with db [[:db/add 101 :skill :sql]
                 [:db/add 102 :skill :sql]
                 [:db/add 102 :skill :python]
                 [:db/add 102 :manager 101]
                 [:db/add 103 :manager 102]]))

(d/q '[:find ?e ?skill :where [?e :skill ?skill]] directory)
;; => #{[101 :sql] [102 :sql] [102 :python]}
(d/q '[:find ?skill :where [?e :skill ?skill]] directory)
;; => #{[:sql] [:python]}

(d/q '[:find ?employee ?manager
       :where
       [?e :name ?employee]
       [?e :manager ?boss]
       [?boss :name ?manager]]
     directory)
;; => #{["Bob" "Maya"] ["Nora" "Bob"]}
```

</details>

<script defer src="assets/lesson.js"></script>
