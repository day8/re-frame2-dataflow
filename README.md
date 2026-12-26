# re-frame2-dataflow

[![Tests](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml/badge.svg)](https://github.com/day8/re-frame2-dataflow/actions/workflows/test.yml)

**re-frame2-dataflow** is a ClojureScript library that provides an immutable,
in-memory entity–attribute–value (EAV) database with incrementally maintained
Datalog views. Use it on its own in the browser or with re-frame2.

> [!WARNING]
> This is just a prototype.

## What's interesting?

* **Columnar EAV for fast Datalog queries.** [One pair of vectors per
  attribute](https://day8.github.io/re-frame2-dataflow/tour/#one-ev-table-per-attribute) enables vectorised scans with
  JavaScript typed arrays and optional [WebAssembly SIMD](https://day8.github.io/re-frame2-dataflow/simd/).
* **Shared materialised views.** The library uses ideas from
  [differential dataflow](https://day8.github.io/re-frame2-dataflow/views/#how-differential-dataflow-works) to update query
  results incrementally. [re-frame2 subscriptions](https://day8.github.io/re-frame2-dataflow/re-frame2/#one-list-two-readers-in-re-frame2)
  can share a view until the last reader leaves.
* **Small codebase and bundle.** The [implementation](https://github.com/day8/re-frame2-dataflow/tree/main/src/re_frame2)
  is about **3,000 lines**. In our [sample app](https://day8.github.io/re-frame2-dataflow/measurements/#browser-bundle-size),
  the database and a one-off query add **22.5 KiB** of gzipped JavaScript.

**[Documentation and tutorials](https://day8.github.io/re-frame2-dataflow/)** · [Try the playground](https://day8.github.io/re-frame2-dataflow/try/) · [Get started](https://day8.github.io/re-frame2-dataflow/start/) · [MIT licence](LICENSE)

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
