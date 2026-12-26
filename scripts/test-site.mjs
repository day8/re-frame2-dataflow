// Serve the build at its actual project prefix without relying on a live site.
import assert from 'node:assert/strict'
import {readdir} from 'node:fs/promises'
import {fileURLToPath} from 'node:url'
import {chromium} from 'playwright'

const root = new URL('../out/site/', import.meta.url)
const base = new URL('https://day8.github.io/re-frame2-dataflow/')
const docs = await readdir(new URL('../docs/', import.meta.url))

async function checkQuery(page) {
  const editor = page.getByLabel('Live Datalog query')
  const result = page.locator('#query-controls samp')
  const initial = await editor.inputValue()
  assert.equal(await result.innerText(), '#{[101 "Maya"]}')
  const lower = initial.replace('100000', '90000')
  await editor.fill(lower)
  assert.match(await result.innerText(), /\[101 "Maya"\]/)
  assert.match(await result.innerText(), /\[102 "Bob"\]/)
  const salaries = lower.replace(':find ?e ?name', ':find ?e ?name ?s')
  await editor.fill(salaries)
  assert.match(await result.innerText(), /\[102 "Bob" 95000\]/)
  await editor.fill(salaries.replace(':engineering', ':sales'))
  assert.equal(await result.innerText(), '#{[103 "Nora" 105000]}')
  await editor.fill('[:find ?pay :where [102 :salary ?pay]]')
  assert.equal(await result.innerText(), '#{[95000]}')
  await editor.fill(initial.replace('100000', '125000'))
  assert.equal(await result.innerText(), '#{}')
  const tooMany = '[:find ?e :where ' + '[?e :name ?name] '.repeat(7) + ']'
  for (const bad of [initial.slice(0, -1), initial + ' []', initial.replace(':dept', ':unknown'), tooMany]) {
    await editor.fill(bad)
    assert.equal(await editor.getAttribute('aria-invalid'), 'true')
    assert.ok((await result.innerText()).length > 0)
    assert.doesNotMatch(await result.innerText(), /^#\{/)
  }
  await page.locator('#query-controls button').click()
  assert.equal(await editor.inputValue(), initial)
  assert.equal(await editor.getAttribute('aria-invalid'), null)
  assert.equal(await result.innerText(), '#{[101 "Maya"]}')
}

// Visit every step and option of an animated explainer. A script error in
// any of them is collected as a page error.
async function checkExplainer(page, expected) {
  const steps = await page.locator('#rail .dot').count()
  let seen = ''
  assert.ok(steps > 10)
  for (let step = 1; step <= steps; step++) {
    assert.equal(await page.locator('#count').innerText(), step + ' / ' + steps)
    for (const option of await page.locator('#ui .seg').all()) await option.click()
    assert.ok(await page.locator('#stage .n').count())
    seen += await page.locator('#stage').textContent()
    if (step < steps) await page.keyboard.press('ArrowRight')
  }
  assert.ok(seen.includes(expected), 'explainer never showed ' + expected)
}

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
    if (name === 'eav.md') await checkQuery(page)
    if (name === 'views.md') assert.ok(await page.locator('details pre').count())
  }
  for (const [path, selector, expected] of [
    ['try/', '#query-open'], ['compare/', 'tbody tr'],
    ['explainer/columnar-eav.html', '#stage .n', '#{[101 "Maya"]}'],
    ['explainer/differential-dataflow.html', '#stage .n', '[0 2 0 0]'],
  ]) {
    const url = new URL(path, base)
    await page.goto(url.href)
    await checkIcon()
    await page.locator(selector).first().waitFor()
    if (expected) await checkExplainer(page, expected)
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
