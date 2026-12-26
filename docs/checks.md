# Building and testing Dataflow

Follow the [local setup](start.md#run-the-examples) first. Run these commands from the repository root.

## Checks

Run `npm run tutorial` to verify the examples before working through the full test and browser builds.

```sh
npm test
npm run test:release
npm run build
npx playwright install chromium
npm run test:browser
npm run bench
npm run bench:browser
```

The [re-frame2 integration check](re-frame2.md) and `npm run size`
additionally require the re-frame2 core sources. [MIT licence](https://github.com/day8/re-frame2-dataflow/blob/main/LICENSE).

## Build the documentation

The site is built from `docs/` with [Zensical](https://zensical.org/docs/).
Install [uv](https://docs.astral.sh/uv/getting-started/installation/) for
the pinned generator. From the repository root, after `npm ci`, run

```sh
npm run site
npx playwright install chromium
npm run test:site
python -m http.server 8000 --bind 127.0.0.1 --directory out/site
```

Open [the local site](http://127.0.0.1:8000/). The build includes the
standalone playground and the interactive benchmark comparison. After
editing Markdown, run `npm run site:docs` to reuse the existing playground.
Add new pages to the navigation in [zensical.toml](https://github.com/day8/re-frame2-dataflow/blob/main/zensical.toml).

The [workflow](https://github.com/day8/re-frame2-dataflow/blob/main/.github/workflows/test.yml)
checks the site on pull requests. A successful build on `main` publishes
the tested files to GitHub Pages.
