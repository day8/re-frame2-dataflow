import { chromium } from 'playwright'

const browser = await chromium.launch()
try {
  const page = await browser.newPage()
  page.on('pageerror', err => console.error(err))
  await page.addScriptTag({ path: 'out/perf/main.js' })
  const result = await page.evaluate(() => window.measureEV())
  console.log(JSON.stringify({ chromium: browser.version(), ...result }, null, 2))
} finally {
  await browser.close()
}
