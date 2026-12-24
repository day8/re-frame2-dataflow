# Opt-in SIMD for integer scans

The storage layer has one optional WebAssembly operation. Given a signed
32-bit column, a comparison and a numeric threshold, it finds the matching
row offsets. Storage reads those offsets to recover the corresponding
entities and values.

```clojure
(require '[re-frame2.dataflow.simd :as simd])

(simd/enable!)  ;; true when the Wasm module loaded
(simd/enabled?)
(simd/disable!) ;; returns false and releases the module reference
```

The switch applies to the current JavaScript realm. Each worker can make
its own choice. The default is scalar. Changing the switch leaves existing
database values and query results intact.

## Which work runs in Wasm?

The `:int` scan supports `=`, `not=`, `<`, `<=`, `>` and `>=`. Each SIMD
comparison tests four signed integers. The four result bits indicate which
offsets to emit in ascending order. Up to three remaining rows use scalar
comparisons in the same module.

Fractional thresholds and numbers outside the signed 32-bit range use
JavaScript comparisons to avoid coercion. The module also stays disabled
when WebAssembly SIMD is unavailable, the host byte order differs or the
page's content security policy blocks compilation. The module is embedded
and has no imports. Loading it needs no network request.

Only calls reaching the integer scan use this path. An indexed lookup or a
transaction propagating a handful of changed tuples can bypass the scan
entirely. The rest of the query runs in ClojureScript.

## Memory and cost

A module owns one fixed 64 KiB page. For each batch of up to 8,192 rows the
selector copies the input into a private area and returns matching offsets
in an independent typed array. The C loop overwrites input lanes only after
loading them. Each four-lane group yields at most four matches, so the write
cursor cannot overtake the read cursor. Calls run synchronously without
callbacks into the application.

The boundary copies four bytes per input row and four per match. Small
blocks and high match rates can favour scalar execution. Compare both
settings with representative queries and include the cost of gathering
the result rows.

## Rebuilding the embedded bytes

The committed module is generated from [select.c](../wasm/select.c).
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

[The tests](../test/re_frame2/dataflow/simd_test.cljs) compare both paths
against elementwise predicates and cover subarrays, signed limits, tails,
chunk boundaries and retained results. The Node suite requires the Wasm
backend to load so a fallback cannot silently replace the SIMD checks.
