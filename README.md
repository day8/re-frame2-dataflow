# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

> [!WARNING]
> This is still just a prototype.

## What's interesting?

* **Fast, columnar EAV and [Datalog queries](https://day8.github.io/re-frame2-dataflow/eav/#filter-by-salary).** Dataflow's
  novel approach to EAV gives each attribute [two parallel vectors](https://day8.github.io/re-frame2-dataflow/tour/#one-ev-table-per-attribute),
  one for entity IDs and one for values. This layout enables vectorised queries
  without maintaining multiple covering indexes over all the facts. Dataflow uses
  JavaScript typed arrays, compact encodings and optional [WebAssembly SIMD](https://day8.github.io/re-frame2-dataflow/simd/)
  for integer scans.
* **Incrementally maintained Datalog queries.** Dataflow draws on ideas from
  [differential dataflow](https://day8.github.io/re-frame2-dataflow/views/#how-differential-dataflow-works) to update
  materialised views as the underlying facts change. Multiple
  [re-frame2 subscriptions](https://day8.github.io/re-frame2-dataflow/re-frame2/#one-list-two-readers-in-re-frame2)
  can share a view until the last subscriber leaves.
* **Small implementation and bundle.** The [implementation](https://github.com/day8/re-frame2-dataflow/tree/main/src/re_frame2)
  is about **3,000 lines** of ClojureScript. In our [sample application](https://day8.github.io/re-frame2-dataflow/measurements/#browser-bundle-size),
  Dataflow adds **22.5 KiB** of gzipped JavaScript with a one-off query or
  **24.4 KiB** with a live query.

**[Documentation and tutorials](https://day8.github.io/re-frame2-dataflow/)** · [From rows to vectors](https://day8.github.io/re-frame2-dataflow/explainer/columnar-eav.html) · [How a view stays current](https://day8.github.io/re-frame2-dataflow/explainer/differential-dataflow.html)

## Checks

Use Node.js 24 and JDK 21. From the repository root, run `npm ci` once
to [install the dependencies](https://day8.github.io/re-frame2-dataflow/start/#run-the-examples).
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

To run `npm run test:integration` or `npm run size`, follow the
[re-frame2 setup instructions](https://day8.github.io/re-frame2-dataflow/re-frame2/#try-it)
to make the re-frame2 core sources available.

## Build Documentation

[Zensical](https://zensical.org/docs/) builds the site from [docs/](docs/).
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
Add new pages to the navigation in [zensical.toml](zensical.toml).

The [test workflow](.github/workflows/test.yml) checks the site on pull
requests. A successful build on `main` publishes the tested files to GitHub Pages.
