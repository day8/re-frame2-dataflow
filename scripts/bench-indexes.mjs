import { writeFile } from 'node:fs/promises'
import { chromium } from 'playwright'

const sizes = [1000, 10000, 100000, 1000000]
const requested = process.argv.slice(2).map(Number)
if (requested.some(n => !sizes.includes(n))) throw Error('Choose sizes from ' + sizes.join(', '))
const dir = 'out/indexes/'
const median = xs => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)]

async function memory(session) {
  await session.send('HeapProfiler.collectGarbage')
  const { usedSize, backingStorageSize } = await session.send('Runtime.getHeapUsage')
  return { usedSize, backingStorageSize }
}

async function measure(browser, n, attr, indexed, pass) {
  const page = await browser.newPage()
  try {
    const session = await page.context().newCDPSession(page)
    await page.addScriptTag({ path: dir + 'main.js' })
    // Clear the warmup snapshot. The only live input to the second heap
    // reading is the loaded database, including its entity directory.
    await page.evaluate(([a, on]) => {
      window.loadIndexData(1000, a, on, 3)
      window.releaseIndexData()
    }, [attr, indexed])
    const before = await memory(session)
    const repeats = n === 1000 ? 7 : n === 10000 ? 3 : 1
    const loads = await page.evaluate(args => window.loadIndexData(...args), [n, attr, indexed, repeats])
    const after = await memory(session)
    const result = await page.evaluate(args => window.measureIndex(...args), [n, attr])
    return { n, attr, indexed, pass, loads, before, after, ...result }
  } finally {
    await page.close()
  }
}

function summary(run) {
  const { n, attr, indexed, pass, loads, before, after, typedBytes, writes, queries } = run
  return {
    n, attr, indexed, pass,
    load_ms: median(loads),
    heap_bytes: after.usedSize - before.usedSize,
    backing_bytes: after.backingStorageSize - before.backingStorageSize,
    typed_bytes: typedBytes,
    edit_us: median(writes.ms) * 1000 / 128,
    ...Object.fromEntries(Object.entries(queries).map(([label, q]) => [label + '_ms', median(q.ms)]))
  }
}

function csv(rows) {
  const keys = [...new Set(rows.flatMap(Object.keys))]
  return [keys.join(','), ...rows.map(row => keys.map(k =>
    typeof row[k] === 'number' ? +row[k].toFixed(7) : row[k]).join(','))].join('\n') + '\n'
}

const browser = await chromium.launch()
try {
  console.log('Chromium', browser.version())
  const runs = []
  const rows = []
  for (const n of requested.length ? requested : sizes) {
    for (const attr of ['path', 'team', 'pay']) {
      for (let pass = 1; pass <= 3; pass++) {
        for (const indexed of pass % 2 ? [false, true] : [true, false]) {
          const run = await measure(browser, n, attr, indexed, pass)
          runs.push(run)
          const row = summary(run)
          rows.push(row)
          console.log(n, attr, indexed ? 'on ' : 'off', pass, Math.round(row.load_ms), 'ms load',
            (row.heap_bytes / 1048576).toFixed(2), 'MiB heap')
          await writeFile(dir + 'samples.json', JSON.stringify({ chromium: browser.version(), runs }))
          await writeFile(dir + 'pages.csv', csv(rows))
        }
      }
      const pair = [false, true].map(indexed => {
        const pages = rows.filter(r => r.n === n && r.attr === attr && r.indexed === indexed)
        return Object.fromEntries(Object.keys(pages[0]).filter(k => k !== 'pass').map(k =>
          [k, ['attr', 'indexed'].includes(k) ? pages[0][k] : +median(pages.map(r => r[k])).toFixed(6)]))
      })
      if (pair[0].typed_bytes !== pair[1].typed_bytes) throw Error('Different column payloads')
      console.table(pair)
    }
  }
} finally {
  await browser.close()
}
