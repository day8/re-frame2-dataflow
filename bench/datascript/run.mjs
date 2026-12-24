import { writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright'

const output = new URL('../../out/datascript/', import.meta.url)
const script = fileURLToPath(new URL('main.js', output))
const median = xs => xs.sort((a, b) => a - b)[Math.floor(xs.length / 2)]

function summarise(runs) {
  return runs[0].operations.map(({ op }, i) => {
    const time = column => median(runs.map(run =>
      median(run.operations[i].ms.map(pair => pair[column]))))
    const dataflow = time(0)
    const datascript = time(1)
    return { op, dataflow, datascript, ratio: datascript === null ? null : datascript / dataflow }
  })
}

async function measure(browser, n) {
  const runs = []
  for (let pass = 0; pass < 3; pass++) {
    const page = await browser.newPage()
    try {
      await page.addScriptTag({ path: script })
      runs.push(await page.evaluate(([n, pass]) => window.compareNative(n, pass), [n, pass]))
    } finally {
      await page.close()
    }
  }
  const summary = summarise(runs)
  const result = { browser: browser.version(), runs, summary }
  await writeFile(new URL('browser-' + n + '.json', output), JSON.stringify(result, null, 2))
  console.log(n, 'people,', runs[0].matches, 'matches after edit. Median ms per call.')
  const show = ms => ms === null ? '—' : ms.toPrecision(4)
  console.table(summary.map(({ op, dataflow, datascript, ratio }) => ({
    operation: op, Dataflow: show(dataflow), DataScript: show(datascript),
    'DataScript / Dataflow': show(ratio)
  })))
}

const browser = await chromium.launch()
try {
  console.log('Chromium', browser.version())
  for (const n of [16384, 4096]) await measure(browser, n)
} finally {
  await browser.close()
}
