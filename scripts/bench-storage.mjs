import assert from 'node:assert/strict'
import { writeFile } from 'node:fs/promises'
import { chromium } from 'playwright'

async function memory(session) {
  await session.send('HeapProfiler.collectGarbage')
  const { usedSize, backingStorageSize } = await session.send('Runtime.getHeapUsage')
  return { heap: usedSize, backing: backingStorageSize }
}

const median = xs => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)]
const browser = await chromium.launch()
const runs = []
const shapes = {pair: 1, ten: 1, varied: 1023}
try {
  for (let pass = 1; pass <= 3; pass++) {
    for (const [shape, sets] of Object.entries(shapes)) {
      const page = await browser.newPage()
      const session = await page.context().newCDPSession(page)
      await page.addScriptTag({path: 'out/compact/main.js'})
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
      const edits = await page.evaluate(() => window.editData())
      assert.equal(edits.length, 9)
      runs.push({pass, shape, ...info, load, edits, heap: after.heap - before.heap,
        backing: after.backing - before.backing})
      await page.close()
    }
  }
  console.log('Chromium', browser.version())
  console.table(Object.keys(shapes).map(shape => {
    const pages = runs.filter(r => r.shape === shape)
    const typical = f => +median(pages.map(f)).toFixed(3)
    return {shape, sets: pages[0].sets, facts: pages[0].facts, typed: pages[0].typed,
      retainedMiB: typical(r => (r.heap + r.backing) / 1048576),
      loadMs: typical(r => r.load), edit128Ms: typical(r => median(r.edits))}
  }))
  await writeFile('out/compact/results.json', JSON.stringify({chromium: browser.version(), runs}))
} finally {
  await browser.close()
}
