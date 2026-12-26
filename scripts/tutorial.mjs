import { mkdir, readFile, writeFile } from 'node:fs/promises'

const root = new URL('../', import.meta.url)
const dir = new URL('out/tutorial-src/lesson/', root)
const pages = ['docs/eav.md', 'docs/ea.md', 'docs/indexes.md',
  'docs/views.md', 'docs/values.md', 'docs/queries.md', 'docs/aggregates.md',
  'docs/recursion.md', 'docs/simd.md', 'docs/storage.md']
const emit = (name, source) => writeFile(new URL(name + '.cljs', dir), source)

// Each page is one REPL session. Let the ClojureScript reader handle whole
// groups of forms. The last form before a result marker supplies its value.
function lesson(file, name, markdown) {
  const imports = new Set(['[lesson.check :as check]'])
  const body = []
  let fence = null, forms = [], checks = 0
  for (const [index, line] of markdown.split(/\r?\n/).entries()) {
    const at = `${file}:${index + 1}`
    if (line.startsWith('```')) {
      if (fence === null) fence = line.slice(3).trim()
      else if (line.trim() === '```') {
        body.push(...forms)
        forms = []
        fence = null
      }
      continue
    }
    if (fence !== 'clojure') continue
    const dep = line.match(/^\(require\s+'(\[[^\[\]]+\])\)\s*$/)
    if (dep) {
      imports.add(dep[1])
      continue
    }
    const result = line.match(/^(.*?)\s*;;\s*=>\s*(.*)$/)
    forms.push(result ? result[1] : line)
    if (!result) continue
    const expected = result[2].trim()
    if (!expected || !forms.some(s => s.trim() && !s.trim().startsWith(';'))) {
      throw new Error(`${at} needs an expression and a one-line expected value`)
    }
    body.push(`(check/expect! "${at}" '${expected}`, '  (fn []', ...forms, '  ))')
    forms = []
    checks++
  }
  if (fence !== null) throw new Error(`${file} has an unclosed fence`)
  if (!checks) throw new Error(`${file} has no ;; => examples`)
  return {
    checks,
    source: `(ns lesson.${name}\n  (:require ${[...imports].join('\n            ')}))\n\n${body.join('\n')}\n`
  }
}

await mkdir(dir, { recursive: true })
await emit('check', `(ns lesson.check)

(defn expect! [at expected evaluate]
  (let [actual (try (evaluate)
                    (catch :default error
                      (throw (ex-info (str at " threw " error) {} error))))]
    (when-not (= expected actual)
      (throw (js/Error. (str at " expected " (pr-str expected)
                             " but got " (pr-str actual)))))
    (println at "=>" (pr-str actual))))
`)

const lessons = []
let total = 0
for (const file of pages) {
  const name = file.split('/').pop().slice(0, -3).toLowerCase()
  const { source, checks } = lesson(file, name, await readFile(new URL(file, root), 'utf8'))
  await emit(name, source)
  lessons.push(`[lesson.${name}]`)
  total += checks
}

await emit('runner', `(ns lesson.runner
  (:require ${lessons.join('\n            ')}))

(defn main []
  (println "PASS ${total} tutorial examples across ${pages.length} pages"))
`)
