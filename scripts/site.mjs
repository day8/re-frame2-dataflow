// Publish the same standalone files that the browser tests exercise.
import { copyFile, mkdir } from 'node:fs/promises'

for (const [path, source] of [
  ['try', 'out/re-frame2-dataflow.html'],
  ['compare', 'bench/datascript/comparison.html'],
]) {
  const dir = new URL('../out/site/' + path + '/', import.meta.url)
  await mkdir(dir, {recursive: true})
  await copyFile(new URL('../' + source, import.meta.url), new URL('index.html', dir))
}
