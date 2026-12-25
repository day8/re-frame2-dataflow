import assert from 'node:assert/strict'
import { writeFile } from 'node:fs/promises'
import { parseArgs } from 'node:util'
import { chromium } from 'playwright'

async function memory(session) {
  await session.send('HeapProfiler.collectGarbage')
  const { usedSize, backingStorageSize } = await session.send('Runtime.getHeapUsage')
  return { heap: usedSize, backing: backingStorageSize }
}

const median = xs => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)]
const { values: { baseline } } = parseArgs({options: {baseline: {type: 'string'}}})
const browser = await chromium.launch()
const runs = []
const shapes = {pair: 1, four: 4, ten: 1, varied: 1023, sparse: 1}
const bundles = {current: 'out/compact/main.js'}
if (baseline) bundles.baseline = baseline
const retained = (a, b) => (b.heap - a.heap) + (b.backing - a.backing)
try {
  for (let pass = 1; pass <= 3; pass++) {
    const order = Object.keys(bundles)
    if (pass % 2 === 0) order.reverse()
    for (const [shape, sets] of Object.entries(shapes)) for (const build of order) {
      const page = await browser.newPage()
      const session = await page.context().newCDPSession(page)
      await page.addScriptTag({path: bundles[build]})
      await page.evaluate(s => {
        window.loadData(s, 2048)
        window.clearData()
      }, shape)
      const before = await memory(session)
      const load = await page.evaluate(s => window.loadData(s, 32768), shape)
      const after = await memory(session)
      const info = await page.evaluate(s => window.inspectData(s), shape)
      assert.equal(info.entities, 32768)
      assert.equal(info.sets, sets)
      const timings = await page.evaluate(s => window.historyBench(s, false), shape)
      const warm = await memory(session)
      await page.evaluate(s => window.historyBench(s, true), shape)
      const history = retained(warm, await memory(session))
      let scattered = null
      if (shape === 'pair') {
        await page.evaluate(() => window.loadData('pair', 32768))
        const start = await memory(session)
        assert.equal(await page.evaluate(() => window.extendSparse()), 32768 + 4096)
        scattered = retained(start, await memory(session))
      }
      runs.push({pass, shape, build, ...info, load, history, scattered, ...timings,
        heap: after.heap - before.heap, backing: after.backing - before.backing})
      await page.close()
    }
  }
  console.log('Chromium', browser.version())
  console.table(Object.keys(shapes).flatMap(shape => Object.keys(bundles).map(build => {
    const pages = runs.filter(r => r.shape === shape && r.build === build)
    const typical = f => +median(pages.map(f)).toFixed(3)
    return {shape, build, sets: pages[0].sets,
      retainedMiB: typical(r => (r.heap + r.backing) / 1048576),
      historyKiB: typical(r => r.history / 1024),
      sparseTailKiB: shape === 'pair' ? typical(r => r.scattered / 1024) : null,
      loadMs: typical(r => r.load), edit64Ms: typical(r => median(r.edits)),
      batchMs: typical(r => median(r.batch)), nearbyMs: typical(r => median(r.nearby)),
      mixedMs: typical(r => median(r.mixed))}
  })))
  await writeFile('out/compact/results.json', JSON.stringify({chromium: browser.version(), runs}))
} finally {
  await browser.close()
}
