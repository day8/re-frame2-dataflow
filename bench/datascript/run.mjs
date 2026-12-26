import { writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs } from 'node:util'
import { chromium } from 'playwright'

const output = new URL('../../out/datascript/', import.meta.url)
const script = fileURLToPath(new URL('main.js', output))
const sizes = { employees: [4096, 16384], people: [2000, 20000], writes: [128, 1024], graphs: [null] }
const { values: { suite, check, baseline, record } } = parseArgs({ options: {
  record: { type: 'boolean' },
  suite: { type: 'string' }, check: { type: 'boolean' }, baseline: { type: 'string' }
} })
if (suite !== undefined && !Object.hasOwn(sizes, suite)) throw Error('Unknown suite ' + suite)
if (baseline && check) throw Error('Use --baseline with timings enabled')
if (record && (suite || check || baseline)) throw Error('--record needs a full run with no other options')
const oldScript = baseline && resolve(fileURLToPath(new URL('../../', import.meta.url)), baseline)
if (oldScript === script) throw Error('Save the baseline under a separate name')

async function runPage(browser, path, suite, n, pass) {
  const page = await browser.newPage()
  try {
    await page.addScriptTag({ path })
    return await page.evaluate(([suite, n, pass]) => {
      try {
        return suite ? window.compareNative(suite, n, pass) : window.verifyNative()
      } catch (e) {
        // Playwright can otherwise print just the minified ExceptionInfo class.
        throw new Error(String(e))
      }
    }, [suite, n, pass])
  } finally {
    await page.close()
  }
}

const median = xs => xs.sort((a, b) => a - b)[Math.floor(xs.length / 2)]
const show = ms => ms == null ? '—' : ms.toPrecision(4)

function summarise(runs) {
  return runs[0].operations.map(({ op, rows, facts }, i) => {
    const time = column => median(runs.map(run =>
      median(run.operations[i].ms.map(pair => pair[column]))))
    const dataflow = time(0)
    const datascript = time(1)
    if (!(dataflow > 0) || (datascript !== null && !(datascript > 0))) {
      throw Error('Timer resolution too low for ' + op + '. Increase the batch size.')
    }
    return { op, rows, facts, dataflow, datascript, ratio: datascript === null ? null : datascript / dataflow }
  })
}

const csv = ['suite,people,operation,tuples,facts,page,samples,dataflow_calls,datascript_calls,dataflow_ms,datascript_ms']
async function measure(browser, suite, n) {
  const runs = [], previous = []
  const label = n ? suite + '-' + n : suite
  console.log('Checking', label)
  if (check) {
    const result = await runPage(browser, script, suite, n, null)
    console.log(result.operations.length, 'operations checked')
    return
  }
  for (let pass = 0; pass < 3; pass++) {
    const pair = [[script, runs]]
    if (oldScript) pair.push([oldScript, previous])
    for (const [path, pages] of pass % 2 ? pair.reverse() : pair) {
      pages.push(await runPage(browser, path, suite, n, pass))
    }
  }
  // Allow the work counters to change between builds. The operations, input
  // sizes, output sizes and sampling schedule must agree.
  const signature = run => JSON.stringify(run.operations.map(
    ({ op, batch, ms, rows, facts, transactions, edges }) =>
      [op, batch, ms.length, rows, facts, transactions, edges]))
  for (const run of [...runs, ...previous]) {
    if (run.n !== runs[0].n || signature(run) !== signature(runs[0])) {
      throw Error('Incompatible benchmark results for ' + label)
    }
  }
  const summary = summarise(runs)
  const before = oldScript && summarise(previous)
  const result = { browser: browser.version(), suite, n, runs, summary,
    baseline: before && { runs: previous, summary: before } }
  const filename = suite === 'employees' ? 'browser-' + n : label
  await writeFile(new URL(filename + '.json', output), JSON.stringify(result, null, 2))
  for (const [page, run] of runs.entries()) {
    for (const { op, rows, facts, batch, ms } of run.operations) {
      const [a, b] = Array.isArray(batch) ? batch : [batch, batch]
      const left = median(ms.map(t => t[0])), right = median(ms.map(t => t[1]))
      csv.push([suite, n, op, rows, facts, page + 1, ms.length, a, right == null ? '' : b,
        left.toFixed(9), right?.toFixed(9)].join(','))
    }
  }
  console.log(label, 'median ms per operation')
  console.table(summary.map(({ op, rows, facts, dataflow, datascript, ratio }, i) => ({
    operation: op, 'tuples or facts': rows ?? facts ?? '—',
    Dataflow: show(dataflow), DataScript: show(datascript), 'DS / DF': show(ratio),
    ...(before && { 'prior DF': show(before[i].dataflow),
      'DF change (ms)': show(dataflow - before[i].dataflow),
      'DF change (%)': ((dataflow / before[i].dataflow - 1) * 100).toFixed(1) })
  })))
}

const browser = await chromium.launch()
try {
  console.log('Chromium', browser.version())
  const { versions, queries } = await runPage(browser, script)
  console.log('Compatibility and snapshot checks passed.', queries, 'queries across', versions, 'versions.')
  for (const key of suite ? [suite] : Object.keys(sizes)) {
    for (const n of sizes[key]) await measure(browser, key, n)
  }
  if (!check) {
    const results = csv.join('\n') + '\n'
    await writeFile(new URL((suite || 'all') + '.csv', output), results)
    if (record) {
      const { publish } = await import('./report.mjs')
      await publish(results, browser.version())
    }
  }
} finally {
  await browser.close()
}
