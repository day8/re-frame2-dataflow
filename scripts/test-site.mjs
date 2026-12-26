// Serve the build at its actual project prefix without relying on a live site.
import assert from 'node:assert/strict'
import {readdir} from 'node:fs/promises'
import {fileURLToPath} from 'node:url'
import {chromium} from 'playwright'

const root = new URL('../out/site/', import.meta.url)
const base = new URL('https://day8.github.io/re-frame2-dataflow/')
const docs = await readdir(new URL('../docs/', import.meta.url))
const browser = await chromium.launch()
try {
  const page = await browser.newPage()
  page.setDefaultTimeout(5000)
  const errors = []
  const ids = new Map()
  const links = []
  const checkIcon = () => page.evaluate(async () => {
    const image = new Image()
    image.src = document.querySelector('link[rel~="icon"]').href
    await image.decode()
  })
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/*', async route => {
    const url = new URL(route.request().url())
    if (!url.href.startsWith(base.href)) return route.abort()
    const path = url.pathname.slice(base.pathname.length)
    const file = new URL(url.pathname.endsWith('/') ? path + 'index.html' : path, root)
    if (!file.href.startsWith(root.href)) return route.abort()
    try {
      await route.fulfill({path: fileURLToPath(file)})
    } catch {
      errors.push('Missing file ' + path)
      await route.abort()
    }
  })

  const pages = docs.filter(name => name.endsWith('.md')).map(name => ({
    name, url: new URL(name === 'index.md' ? '' : name.slice(0, -3) + '/', base),
  }))
  for (const {name, url} of pages) {
    await page.goto(url.href)
    await checkIcon()
    await page.locator('article h1').first().waitFor()
    await page.locator('article img').evaluateAll(images => Promise.all(images.map(img => img.decode())))
    ids.set(url.pathname, new Set(await page.locator('[id]').evaluateAll(els => els.map(e => e.id))))
    const hrefs = await page.locator('a[href]').evaluateAll(els => els.map(e => e.href))
    for (const href of hrefs) if (href.startsWith(base.origin + '/')) links.push([name, new URL(href)])
    if (name === 'views.md') assert.ok(await page.locator('details pre').count())
  }
  for (const [path, selector] of [['try/', '#query-open'], ['compare/', 'tbody tr']]) {
    const url = new URL(path, base)
    await page.goto(url.href)
    await checkIcon()
    await page.locator(selector).first().waitFor()
    ids.set(url.pathname, new Set())
  }
  for (const [name, url] of links) {
    const target = ids.get(url.pathname)
    if (!target || (url.hash && !target.has(decodeURIComponent(url.hash.slice(1))))) {
      errors.push(name + ' links to ' + url.href)
    }
  }

  await page.goto(base.href)
  const sidebar = await page.locator('.md-nav--primary a[href]').evaluateAll(
    els => els.map(a => a.href))
  for (const {name, url} of pages) {
    assert.ok(sidebar.includes(url.href), name + ' is missing from the sidebar')
  }
  await page.locator('.md-search__button').click()
  await page.locator('input[name=search]').fill('SIMD')
  await page.getByRole('option').filter({hasText: /SIMD/i}).first().waitFor()
  assert.deepEqual([...new Set(errors)], [])
  console.log('Checked', ids.size, 'pages,', links.length, 'internal links and site search')
} finally {
  await browser.close()
}
