import assert from 'node:assert/strict'
import { chromium } from 'playwright'
import { mkdir } from 'node:fs/promises'

const out = new URL('../out/', import.meta.url)
await mkdir(out, {recursive: true})
const browser = await chromium.launch()
try {
  for (const width of [1400, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 960 } })
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })
    page.setDefaultTimeout(5000)
    await page.goto(new URL('../demo/public/index.html', import.meta.url).href)
    const elt = id => page.locator('#' + id)
    const text = id => elt(id).textContent()
    const click = id => elt(id).click()
    async function check(id, members, identity) {
      assert.equal(await text('current'), 'DB ' + id)
      assert.equal(await text('view-count'), String(members))
      assert.equal(await text('identity'), identity)
      await click('verify')
      assert.equal(await text('verified'), 'DB ' + id + ' · Fresh query matches the view.')
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
      assert.deepEqual(errors, [])
    }
    await elt('playground').waitFor({state:'visible'})
    await check(0, 2, 'Initial result')
    await click('raise')
    await check(1, 3, 'New result object')
    assert.match(await text('members'), /Bob/)
    await click('raise')
    await check(2, 3, 'Same result object')
    assert.match(await text('change-set'), /No rows changed/)
    await page.screenshot({path:'out/demo-' + width + '.png', fullPage:true})
    await click('version-0')
    await click('transfer')
    await check(3, 2, 'Same result object')
    assert.equal(await text('transition'), 'DB 0 → 3')
    await click('undo')
    await check(0, 2, 'Initial result')
    await click('version-1')
    await click('lower')
    await check(4, 2, 'New result object')
    await click('person-103')
    await click('transfer')
    await check(5, 3, 'New result object')
    await click('query-open')
    assert.equal(await elt('query').isVisible(), true)
    await page.keyboard.press('Escape')
    await click('reset')
    await check(0, 2, 'Initial result')
    assert.equal(await elt('version-1').count(), 0)
    await page.close()
    console.log('Passed playground interactions at ' + width + 'px')
  }
} finally {
  await browser.close()
}
