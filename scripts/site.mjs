import { copyFile, mkdir, readFile, writeFile } from 'node:fs/promises'

await copyFile(new URL('../out/lesson/query.js', import.meta.url),
               new URL('../out/site/assets/lesson.js', import.meta.url))

// Embed the site's tab icon so each standalone page still works offline.
const svg = await readFile(new URL('../docs/assets/ev.svg', import.meta.url), 'base64')
const icon = `<link rel="icon" href="data:image/svg+xml;base64,${svg}">`

for (const [path, source] of [
  ['try', 'out/re-frame2-dataflow.html'],
  ['compare', 'bench/datascript/comparison.html'],
]) {
  const dir = new URL('../out/site/' + path + '/', import.meta.url)
  await mkdir(dir, {recursive: true})
  const html = await readFile(new URL('../' + source, import.meta.url), 'utf8')
  await writeFile(new URL('index.html', dir), html.replace('</head>', icon + '</head>'))
}
