import { mkdir, readFile, writeFile } from 'node:fs/promises'

const load = file => readFile(new URL('../demo/public/' + file, import.meta.url), 'utf8')
const [template, css, js] = await Promise.all(['index.html', 'style.css', 'js/main.js'].map(load))
const html = template
  .replace('<link rel="stylesheet" href="./style.css">', () => '<style>' + css + '</style>')
  .replace('<script src="./js/main.js"></script>', () =>
    '<script>' + js.replace(/<\/script/gi, '<\\/script') + '</script>')

if (!html.includes('<script>') || !html.includes('<style>')) {
  throw new Error('The demo template changed. Update the offline bundler.')
}
const dir = new URL('../out/', import.meta.url)
await mkdir(dir, { recursive: true })
await writeFile(new URL('re-frame2-dataflow.html', dir), html)
console.log('Offline playground written to out/re-frame2-dataflow.html')
