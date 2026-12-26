# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

> [!WARNING]
> This is still just a prototype.

## What's interesting?

* **A very fast, columnar EAV and Datalog implementation.** A [~~novel~~](https://day8.github.io/re-frame2-dataflow/novel/) representation of EAV using
  paired vectors enables efficient, vectorised queries without maintaining
  multiple covering indexes. It exploits JavaScript typed arrays,
  compact encodings and optional WebAssembly SIMD.
* **Incrementally maintained Datalog queries.** Drawing on ideas from
  differential dataflow, materialised views update as the underlying
  facts change. Multiple re-frame2 subscriptions can share a view until
  the last subscriber disappears.
* **Small implementation and bundle.** Approximately 3,000 lines of
  ClojureScript. Adding Dataflow to our sample application costs just
  22.5 KiB of gzipped JavaScript, or 24.4 KiB with live queries.

**[Documentation and tutorials](https://day8.github.io/re-frame2-dataflow/)**

## Checks

Use Node.js 24 and JDK 21. From the repository root, run `npm ci` once
to install the dependencies.
Start with `npm run tutorial` to check the examples.

```sh
npm run tutorial
npm test
npm run test:release
npm run build
npx playwright install chromium
npm run test:browser
npm run bench
npm run bench:browser
```

For `npm run test:integration` and `npm run size`, check out `re-frame2`
alongside this repository. Both commands read the core sources from
`../re-frame2/implementation/core/src`.

## Build Documentation

[Zensical](https://zensical.org/docs/) builds the site from `docs/`.
Install [uv](https://docs.astral.sh/uv/getting-started/installation/) to run
the pinned version of Zensical. After `npm ci`, run these commands from the
repository root.

```sh
npm run site
npx playwright install chromium
npm run test:site
python -m http.server 8000 --bind 127.0.0.1 --directory out/site
```

[Open the local site](http://127.0.0.1:8000/) to try the inline Datalog
query, the standalone playground and the interactive benchmark comparison.
After editing Markdown or the inline example, run `npm run site:docs`
to reuse the existing playground.
Add new pages to the navigation in `zensical.toml`.

The test workflow checks the site on pull
requests. A successful build on `main` publishes the tested files to GitHub Pages.
