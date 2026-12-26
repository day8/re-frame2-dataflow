# Opt-in SIMD for integer scans

SIMD stands for **single instruction, multiple data**. When salaries
sit side by side in a typed array, a single WebAssembly instruction
can compare four 32-bit salaries against the same threshold. If a
query asks for IDs, the scan returns matching row offsets. If it asks
for a count, the scan can add up the matches as it goes.

## Check the answer with both settings

Start in a [fresh ClojureScript REPL](start.md#start-a-clojurescript-repl). Predict
which IDs survive an inclusive threshold of 100. The fifth value lets
you check the tail after a group of four.

```clojure
(require '[re-frame2.dataflow :as d])
(require '[re-frame2.dataflow.simd :as simd])

(def salaries
  (d/db-with (d/empty-db {:pay {:type :int}})
             (mapv (fn [id pay] {:db/id id :pay pay})
                   [1 2 3 4 5] [90 120 99 100 105])))
(def paid '[:find ?e :where [?e :pay ?p] [(>= ?p 100)]])
(simd/disable!)
(def scalar (d/q paid salaries))
scalar ;; => #{[2] [4] [5]}

(simd/enable!)
(= scalar (d/q paid salaries)) ;; => true
(d/q '[:find (count ?e) :where [?e :pay ?p] [(>= ?p 100)]] salaries) ;; => #{[3]}
(simd/disable!) ;; => false
```

Read the return value of `enable!` in the REPL. True means the module
loaded. False means the same query used the fallback. Matching results
check correctness. The [integer scan benchmark](measurements.md#integer-scans)
includes copying data into Wasm and constructing the result set.

The switch applies to the current JavaScript realm. Each worker can make
its own choice. The default is scalar. Changing the switch leaves existing
database values and query results intact.

## Which work runs in Wasm?

The `:int` scan supports `=`, `not=`, `<`, `<=`, `>` and `>=`. The selector
emits matching offsets in ascending order. The counter adds up the
matches across all four lanes and returns one number. Up to three
remaining rows use scalar comparisons.

An additional equality on a dictionary column can restrict that count.
Both blocks must cover exactly the same consecutive IDs. Each block looks
up the requested value in its own dictionary. The Wasm counter compares
one byte code per row and combines the two comparisons before counting.
Wider codes use JavaScript. Misaligned blocks use the ordinary ID
intersection.

Fractional thresholds and numbers outside the signed 32-bit range use
JavaScript comparisons to avoid coercion. The module also stays disabled
when WebAssembly SIMD is unavailable, the host byte order differs or the
page's content security policy blocks compilation. The module is embedded
and has no imports. Loading it needs no network request.

Only calls reaching the integer scan use this path. An indexed lookup or a
transaction propagating a handful of changed tuples can bypass the scan
entirely. The rest of the query runs in ClojureScript.

## What does vectorisation buy us?

For 65,536 salaries, the 32-bit value buffers occupy **256 KiB**.
A salary count can read those amounts and return one number, skipping
the ID vectors and every other attribute.

In a [Chromium measurement](measurements.md#counts-and-page-reads),
counting salaries of at least $110,000 took 0.55 ms in JavaScript
and 0.225 ms with SIMD enabled. The times include compiling the
query and building its result. Returning the matching employees
would also require collecting their IDs.

## Memory and cost

A module owns one fixed 64 KiB page. For each batch of up to 8,192 rows the
selector copies the input into a private area and returns matching offsets
in an independent typed array. The C loop overwrites input lanes only after
loading them. Each four-lane group yields at most four matches, so the write
cursor cannot overtake the read cursor. Calls run synchronously without
callbacks into the application.

The selector copies four bytes per input row and four per match. The
counter copies four bytes per input row, plus one for an optional code,
and returns a single number. Small
blocks and high match rates can favour scalar execution. Compare both
settings with representative queries and include the cost of gathering
the result rows.

## Rebuilding the embedded bytes

The committed module is generated from [select.c](https://github.com/day8/re-frame2-dataflow/blob/main/wasm/select.c).
CI runs `node wasm/build.mjs --check` with Clang and LLD 23 on Linux
to verify that the embedded bytes match the C source.
Normal development and tests only need the checked-in ClojureScript.
To regenerate, use Node 18 or newer and Clang with a matching WebAssembly
linker on PATH. The current bytes were generated with Clang and LLD
23.1.8 on Linux. From the repository root run

```sh
node wasm/build.mjs
node wasm/build.mjs --check
```

The script runs `clang-23` by default. Set `CLANG` to the compiler executable
to use another installation. The check compares the generated source to
the committed file. Different toolchains can emit different bytecode.

[The tests](https://github.com/day8/re-frame2-dataflow/blob/main/test/re_frame2/dataflow/simd_test.cljs) compare both paths
against elementwise predicates and cover subarrays, signed limits, tails,
chunk boundaries and retained results. The Node suite requires the Wasm
backend to load so a fallback cannot silently replace the SIMD checks.
