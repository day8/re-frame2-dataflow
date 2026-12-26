# re-frame2-dataflow

An immutable, in-memory EAV database for ClojureScript. Run Datalog queries
in the browser, on their own or through re-frame2 subscriptions.

> [!WARNING]
> This is a prototype. The API is experimental.

- **Columnar storage.** One pair of vectors per attribute enables fast scans with typed arrays and optional WebAssembly SIMD.
- **Incremental views.** Ideas from differential dataflow let subscribers share a query result and keep it current as facts change.
- **Small footprint.** About 3,000 lines of code. In the [sample app](https://day8.github.io/re-frame2-dataflow/measurements/#browser-bundle-size), the database and a one-off query add 22.5 KiB of gzipped JavaScript.

**[Documentation](https://day8.github.io/re-frame2-dataflow/)** · [Try the playground](https://day8.github.io/re-frame2-dataflow/try/) · [Get started](https://day8.github.io/re-frame2-dataflow/start/) · [MIT licence](LICENSE)
