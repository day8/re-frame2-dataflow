import { chromium } from 'playwright'

async function measure(browser, path) {
  const page = await browser.newPage()
  try {
    page.on('pageerror', err => console.error(err))
    await page.addScriptTag({ path })
    return await page.evaluate(consumers => consumers ? window.measureConsumers() : window.measureEV(),
      process.argv.includes('--consumers'))
  } finally {
    await page.close()
  }
}

function summarise(runs) {
  const median = f => runs.map(f).sort((a, b) => a - b)[2]
  const result = runs[0]
  if (process.argv.includes('--consumers')) {
    for (const key of Object.keys(result)) {
      if (!result[key]) continue
      if ('ms' in result[key]) result[key].ms = median(r => r[key].ms)
      else for (const op of Object.keys(result[key])) result[key][op].ms = median(r => r[key][op].ms)
    }
    return result
  }
  for (const key of Object.keys(result.queries)) {
    result.queries[key].ms = median(r => r.queries[key].ms)
  }
  for (const key of ['team', 'path', 'pay']) {
    for (const op of ['edit-batch', 'one-transaction']) {
      if (result[key][op]) result[key][op].ms = median(r => r[key][op].ms)
    }
  }
  return result
}

async function compare(browser, before, after) {
  const paths = { before, after }
  const runs = { before: [], after: [] }
  for (let i = 0; i < 5; ++i) {
    for (const build of (i % 2 ? ['after', 'before'] : ['before', 'after'])) {
      runs[build].push(await measure(browser, paths[build]))
    }
  }
  return { pairs: 5, before: summarise(runs.before), after: summarise(runs.after) }
}

const browser = await chromium.launch()
try {
  const current = 'out/perf/main.js'
  const baseline = process.argv.slice(2).find(arg => arg !== '--consumers')
  const result = baseline ? await compare(browser, baseline, current) : await measure(browser, current)
  console.log(JSON.stringify({ chromium: browser.version(), ...result }, null, 2))
} finally {
  await browser.close()
}
