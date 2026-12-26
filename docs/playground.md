# Try the browser playground

The playground shows a directory of six employees. The **Senior engineers**
panel lists engineers earning at least $100,000. Change one salary and
watch how the database decides whether the list needs to change.

[Open the live playground](https://day8.github.io/re-frame2-dataflow/try/) to follow this lesson without installing anything.

The database lives in the tab. Refreshing the page starts over.
You can also [run the playground offline](#run-the-playground-offline).

## Predict which raise changes the list

Start with **Reset**. The playground adds Eli, Zoe and Owen to the
[example directory](views.md#give-bob-two-raises). Maya and Zoe
already qualify. Bob, employee 102, works in Engineering and earns $95,000.

Open **View query**. The first two lines under `:where` connect a team and
salary by the same employee ID, `?e`. The third tests the amount. The last
looks up the name. The answer contains just the ID and name. Close the
dialog. Which of Bob’s next two raises will change that answer?

1. Choose **+$10k**. In **Changes**, −1 removes the old $95,000 fact
   and +1 adds the new $105,000 fact. Bob joins Maya and Zoe in
   **Senior engineers**. Choose **Verify result** to compare this maintained
   list with a fresh query on the selected database.
2. Choose **+$10k** again. Bob now earns $115,000. His old and new salary
   both pass. Once the query discards the amount, it has −1 and +1 for
   ID 102. Those changes cancel before the name lookup.
3. Choose **To Sales**. Bob keeps his $115,000 salary but leaves the list.

Select each version in **Database history** and open **View query**.
Read the four numbers as distinct changes *leaving* each clause after
cancellation. A zero means no output. The clause may still have done work.

| Version | Team | Salary | Threshold | Name | What happened |
| --- | ---: | ---: | ---: | ---: | --- |
| DB 1 | 0 | 2 | 1 | 1 | Only the new salary passed |
| DB 2 | 0 | 2 | 0 | 0 | Both passed and their effects cancelled |
| DB 3 | 1 | 1 | 1 | 1 | Bob left Engineering |

**Same result object** compares the selected version’s list with its
parent’s using `identical?`. **Verify result** checks equality of the
contents. The second raise passes both checks. The first changes the
result object and still agrees with a fresh query.

## Keep both outcomes

Choose **DB 0**, then **To Sales**. This creates DB 4 directly from DB 0.
Compare it with DB 3. Bob works in Sales in both versions. In DB 3 he
earns $115,000. In DB 4 he earns $95,000. Only one transfer changed who
qualified. Which one?

In **DB 4**, give Bob a **+$10k** raise. His salary crosses the threshold
but his ID no longer joins with any Engineering fact. **View query** shows
four zeros. Choose **Undo** twice to follow the parents back through DB 4
to DB 0. The playground retains the other branch too. **Reset** releases
its references to the old history.

Now choose **−$10k** at DB 0. Compare its trace with DB 2. Both show
`[0 2 0 0]`. This time neither salary passed. You need the signed salary
facts as well as the counts to tell rejection from cancellation.

## Trace the same edit in code

With `db0` and `seniors` from [the two raises example](views.md#give-bob-two-raises), replay the first raise. Use
`d/with` to get the transaction report that drives the panels.

```clojure
(def raise (d/with db0 [{:db/id 102 :salary 105000}]))
(get-in raise [:changes :salary])              ;; => {[102 95000] -1, [102 105000] 1}
(get-in raise [:work :seniors :stage-deltas])  ;; => [0 2 1 1]
(get-in raise [:view-changes :seniors])        ;; => {[102 "Bob"] 1}
(= (d/q seniors (:db-after raise))
   (d/view (:db-after raise) :seniors))        ;; => true
```

To repeat the second raise, pass `(:db-after raise)` as the parent and
change the salary to `115000`. Check that `:view-changes` is empty. See
[`edit` in the playground](https://github.com/day8/re-frame2-dataflow/blob/main/demo/src/playground/core.cljs) for how
the UI retains each report’s changes and [the query guide](queries.md#compose-views)
for what happens to a dependent count.

## Follow a string search

Choose **Reset**, then **Explore string columns**. These are the same six
people. A fresh query finds IDs for the current prefix. A separate
materialised query keeps the counts by office.

1. In **Office**, search for `S`. Sydney and Singapore match. Their codes
   identify four people. Type `Sy` and only Sydney’s three people remain.
2. Select **Move Bob to Perth**. The Sydney count falls to two and the
   Perth count rises to three. Scroll to **View query**. The engineers
   query skipped this edit because it has no office clause. There are
   no stage counts. Compare that with the four zeros for a raise in Sales.
3. Close the dialog and scroll back to the string columns. **Undo**
   restores the original office codes. Select **Name**.
   Every name is distinct. Each string’s position already identifies the
   corresponding row. Why did the typed size fall from 6 to 0 bytes?
   Both blocks infer consecutive IDs from position. Only the office block
   needs six one-byte codes. Both still store strings and references
   outside those typed buffers.

The [column display](https://github.com/day8/re-frame2-dataflow/blob/main/demo/src/playground/columns.cljs) uses
`d/string-block` to inspect a copy of the actual block. It highlights
matching labels for teaching. The highlighted people come from `d/q`.
Follow [the storage walkthrough](storage.md#two-kinds-of-string-column)
to see how the same search works across blocks.

## Run the playground offline

After [local setup](start.md#run-the-examples), run `npm run build` and open
`out/re-frame2-dataflow.html`. This single file contains the demo and
the database engine. If you're editing the demo, run `npm run demo` and
open [localhost:8097](http://localhost:8097/) instead.
