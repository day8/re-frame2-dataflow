# Try the browser playground

With the dependencies installed, run `npm run demo` and open
[localhost:8097](http://localhost:8097/). Everything runs in this tab.
Refreshing the page starts over. For offline use, `npm run build` writes
`out/re-frame2-dataflow.html` with the release build and styles embedded.

## One person, two raises

Leave Bob selected. The list on the right is a materialised view of engineers
earning at least $100,000. Open **View query** to see which fields the query
returns.

1. Choose **+$10k** to take Bob from $95,000 to $105,000. The centre panel
   shows two salary changes and one new result. The view now has three people.
2. Choose **+$10k** again. Both the old and new salary meet the threshold.
   The query returns only Bob’s ID and name. Subtracting and adding that same
   pair leaves no change. The two databases share the same view result object.
3. Choose **To Sales**. Bob’s salary stays at $115,000. His name leaves the
   view because he no longer works in Engineering.

Open **View query** after each edit. The four counts come from the transaction
report. For the first raise they are 0, 2, 1 and 1. On the second raise they
are 0, 2, 0 and 0. Both salary facts qualify, so the opposite changes cancel
when the salary is projected away. The name lookup receives no changes.

The signed rows come from the transaction report. **Verify result** runs the
query again against the selected database and compares the answers. The
identity check compares the result object with the one held by the selected
version’s parent. Equal answers and identical objects are separate checks.

## Keep both outcomes

Select **DB 0**, then choose **To Sales**. A new branch appears beneath the
first one. In this version Bob’s salary is still $95,000. Switch between
the ends of the two branches to compare his pay. **Undo** follows the selected
version’s parent, even if a later version exists on a different branch.

The playground deliberately retains every version to make this possible.
**Reset** releases those references and starts a new history. See the
[playground source](../demo/src/playground/core.cljs) for the state and
transaction code.

## Follow a string search

Choose **Explore string columns**. The office and name columns belong to
the same six people in the same database history.

1. In **Office**, search for `S`. Sydney and Singapore match. Their codes
   identify four people. Type `Sy` and only Sydney's three people remain.
2. Select **Move Bob to Perth**. The Sydney count falls to two, the Perth
   count rises to three and the senior engineers view keeps its identity.
   **Undo** returns to the previous snapshot, including its old codes.
3. Select **Name**. All six names are distinct. Each matching string's
   position already selects the corresponding person, saving six code
   bytes. The names still occupy memory.

The search runs `d/q`. The city totals come from a materialised count by
value. The display copies the actual block with `d/string-block`. The
[column example](../demo/src/playground/columns.cljs) also highlights the
matching labels for teaching. See [string storage](storage.md#two-kinds-of-string-column)
for the difference between dictionary and direct layouts.
