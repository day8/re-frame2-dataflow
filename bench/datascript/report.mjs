import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { readFile, writeFile } from 'node:fs/promises'
import { cpus, type } from 'node:os'
import { pathToFileURL } from 'node:url'

const here = file => new URL(file, import.meta.url)
const read = file => readFile(here(file), 'utf8')
const csvFile = 'results.csv', infoFile = 'results.json'
const markdown = '../../docs/datascript-benchmarks.md', interactive = 'comparison.html'
const suites = { employees: [4096, 16384], people: [2000, 20000], writes: [128, 1024], graphs: [null] }
const fmt = n => n.toLocaleString('en-US')
const labels = {
  'employees': {
    'edit+query': 'Give one raise, then find eligible engineers',
    'eligible': 'Find engineers earning at least $100,000',
    'pay>=140000': 'Find employees earning at least $140,000',
    'indexed-dept': 'Find all engineers by indexed department',
    'count-by-dept': 'Count employees in two indexed departments',
    'pull': 'Fetch one complete employee by ID',
    'edit': 'Change one value',
    'build-view': 'Create the eligible engineers view',
    'edit+view': 'Give one raise and read the maintained result',
    'load': 'Load employees in a single transaction',
    'count-unindexed-16': 'Count employees in 16 teams without an index',
    'count-unindexed-1024': 'Count employees in 1,024 teams without an index',
    'count-by-dept-filtered': 'Count people earning at least $100,000 by department'
  },
  'people': {
    'q1': 'Find IDs for people named Ivan',
    'q2': 'Return IDs and ages for people named Ivan',
    'q3': 'Return IDs and ages for men named Ivan',
    'q4': 'Return IDs, surnames and ages for men named Ivan',
    'q4-early': 'Return the same answer with both filters first',
    'q5-miss': 'Find aliases by name and age, no hits',
    'q5-hit': 'Find aliases by name and age, with hits',
    'qpred1': 'Return IDs and salaries above $50,000',
    'qpred2': 'Return IDs and salaries using a supplied threshold',
    'salary-count': 'Count salaries above $50,000',
    'salary-ids': 'Return IDs with salaries above $50,000',
    'q4-build': 'Build the three-field result as a view',
    'edit': 'Change one value',
    'q4-edit+fresh': 'Edit and run the three-field query again',
    'q4-edit+maintain': 'Apply one edit with that view active',
    'q4-read': 'Read the existing view and its result count',
    'q4-edit+view': 'Edit and read the maintained three-field result',
    'pull-40-ordered': 'Fetch 40 consecutive IDs',
    'pull-40-scattered': 'Fetch 40 scattered IDs',
    'pull-1024-ordered': 'Fetch 1,024 consecutive IDs',
    'pull-1024-scattered': 'Fetch 1,024 scattered IDs'
  },
  'writes': {
    'add-fact': 'Add people, one transaction per fact',
    'add-person': 'Add people, one transaction per person',
    'add-64-people': 'Add people, 64 per transaction',
    'add-all': 'Add people in one transaction',
    'retract-ordered': 'Remove odd IDs individually in order',
    'retract-scattered': 'Remove odd IDs individually in scattered order',
    'retract-batch': 'Remove odd IDs in one transaction',
    'add-person-block64': 'One transaction per person, 64-row blocks',
    'retract-scattered-block64': 'Scattered removals, 64-row blocks'
  },
  'graphs': {}
}
const shapes = ['wide-3x3', 'wide-5x3', 'wide-7x3', 'wide-4x6', 'long-10x3', 'long-30x3', 'long-30x5']
function shapeName(shape) {
  const [kind, depth, width] = shape.split(/[-x]/)
  return kind === 'wide' ? `Tree of depth ${depth}, ${width} children` : `${width} chains of ${depth} edges`
}
for (const shape of shapes) {
  labels.graphs[`${shape}-build`] = `${shapeName(shape)} • build`
  labels.graphs[`${shape}-cut+view`] = `${shapeName(shape)} • cut a root edge`
}
const solo = new Set(['build-view', 'edit+view', 'q4-build', 'q4-edit+maintain', 'q4-read',
  'q4-edit+view', 'add-person-block64', 'retract-scattered-block64'])

// run.mjs emits a fixed, unquoted schema. Reject a subset, duplicates or
// malformed numbers instead of silently comparing different sets of pages.
export function summarise(csv) {
  const [header, ...lines] = csv.trimEnd().split(/\r?\n/)
  assert.equal(header, 'suite,people,operation,tuples,facts,page,samples,dataflow_calls,datascript_calls,dataflow_ms,datascript_ms')
  const cases = new Map()
  for (const [suite, sizes] of Object.entries(suites)) {
    for (const n of sizes) for (const op of Object.keys(labels[suite])) {
      cases.set([suite, n, op].join('/'), {suite, n, op, label: labels[suite][op], pages: new Map()})
    }
  }
  for (const line of lines) {
    const parts = line.split(',')
    const [s, n, op, rows, facts, page, samples, ac, bc, a, b] = parts
    const item = cases.get([s, n, op].join('/'))
    const positive = x => Number.isFinite(+x) && +x > 0
    const calls = x => positive(x) && Number.isInteger(+x)
    assert(item && parts.length === 11 && /^[123]$/.test(page) && !item.pages.has(page), line)
    assert(calls(ac) && positive(a) && (solo.has(op) ? bc === '' && b === '' : calls(bc) && positive(b)), line)
    assert.equal(+samples, s === 'writes' || s === 'graphs' || op === 'load' || op === 'q4-build' ? 7 : 21)
    const signature = [rows, facts, ac, bc].join()
    if (item.pages.size) assert.equal(item.signature, signature, line)
    item.signature = signature
    if (rows || facts) assert(/^\d+$/.test(rows || facts), line)
    item.count = rows || facts ? +(rows || facts) : null
    item.pages.set(page, [+a, b ? +b : null])
  }
  return [...cases.values()].map(({suite, n, op, label, pages, count}) => {
    assert.equal(pages.size, 3, `Missing page for ${suite}/${n}/${op}`)
    const median = i => [...pages.values()].map(pair => pair[i]).sort((x, y) => x - y)[1]
    const a = median(0), b = median(1)
    const win = b === null ? 'single' : a === b ? 'tie' : a < b ? 'df' : 'ds'
    return {s: suite, n, op, label, a, b, count, win, ratio: b === null ? null : Math.max(a, b) / Math.min(a, b)}
  })
}

const ms = x => `${Number(x.toPrecision(4))} ms`
function times({a, b}) {
  const time = x => x === null ? '—' : Math.max(a, b) < 0.1 ? `${Number((1000*x).toPrecision(4))} µs` : ms(x)
  return [time(a), time(b)]
}
function faster({win, ratio}) {
  if (win === 'single') return '—'
  if (win === 'tie') return 'Equal'
  return `${win === 'df' ? 'Dataflow' : 'DataScript'} ${Number(ratio.toPrecision(3))}×`
}
function table(headers, rows) {
  const line = cells => `| ${cells.join(' | ')} |`
  return [line(headers), line(headers.map((_, i) => i ? '---:' : '---')), ...rows.map(line)].join('\n')
}
function sections(rows, info) {
  const get = (s, op, n = suites[s].at(-1)) => {
    const row = rows.find(r => r.s === s && r.n === n && r.op === op)
    assert(row, `Missing ${s}/${op}/${n}`)
    return row
  }
  const comparison = (s, ops, count = false) => table(
    ['Operation', ...(count ? ['Results'] : []), 'Dataflow', 'DataScript', 'Lower time'],
    ops.map(op => {
      const r = get(s, op)
      return [r.label, ...(count ? [fmt(r.count)] : []), ...times(r), faster(r)]
    }))
  const group = winner => rows.filter(r => r.win === winner).length
  const paired = rows.length - group('single')
  const build = get('employees', 'build-view').a
  const fresh = get('employees', 'edit+query').a
  const live = get('employees', 'edit+view').a
  const payoff = fresh > live
    ? `At that rate, **${Math.ceil(build / (fresh - live))} edits and reads** would recover the build cost.`
    : 'At these timings, repeated edits and reads would never recover the build cost.'
  return {
    run: `${info.date} · [Dataflow ${info.commit.slice(0,7)}](https://github.com/day8/re-frame2-dataflow/tree/${info.commit}) · DataScript ${info.datascript} · Chromium ${info.chromium}`,
    overview: `Of ${paired} paired cases, Dataflow had the lower median in **${group('df')}**, DataScript in **${group('ds')}**, and ${group('tie')} tied. Another ${group('single')} measured Dataflow alone.`,
    people: comparison('people', ['q1', 'q2', 'q3', 'q4', 'q4-early', 'q5-miss', 'q5-hit'], true),
    salary: comparison('people', ['salary-count', 'salary-ids', 'qpred1', 'qpred2'], true),
    pulls: comparison('people', ['pull-40-ordered', 'pull-40-scattered', 'pull-1024-ordered', 'pull-1024-scattered']),
    employees: comparison('employees', ['load', 'pull', 'edit', 'indexed-dept', 'pay>=140000', 'eligible', 'edit+query']),
    groups: comparison('employees', ['count-by-dept', 'count-by-dept-filtered', 'count-unindexed-16', 'count-unindexed-1024']),
    writes: comparison('writes', ['add-fact', 'add-person', 'add-64-people', 'add-all', 'retract-ordered', 'retract-scattered', 'retract-batch']),
    blocks: table(['One transaction per person', '512 rows per block', '64 rows per block'],
      ['add-person','retract-scattered'].map(op => [labels.writes[op], ms(get('writes', op).a), ms(get('writes', op+'-block64').a)])),
    views: table(['Operation', '4,096 employees', '16,384 employees'],
      ['build-view', 'edit+view', 'edit+query'].map(op => [labels.employees[op],
        ...suites.employees.map(n => ms(get('employees', op, n).a))])),
    payoff: `At 16,384 employees, the view costs ${ms(build)} to build. Each edit and read costs ${ms(live)} versus ${ms(fresh)} for a fresh Dataflow query. ${payoff}`,
    peopleViews: comparison('people', ['edit', 'q4-edit+fresh', 'q4-build', 'q4-edit+maintain', 'q4-read', 'q4-edit+view']),
    graphs: table(['Shape', 'Pairs', 'Build', 'Pairs after cut', 'Cut and answer'], shapes.map(shape => {
      const a = get('graphs', `${shape}-build`), b = get('graphs', `${shape}-cut+view`)
      return [shapeName(shape), fmt(a.count), times(a).join(' / '), fmt(b.count), times(b).join(' / ')]
    })),
    machine: `${info.platform} · ${info.cpu} · Node ${info.node} · headless Chromium ${info.chromium}`
  }
}

// Leave the prose and UI editable. Only named regions belong to the generator.
function fill(source, parts) {
  for (const [key, content] of Object.entries(parts)) {
    const open = `<!-- results:${key} -->`, close = `<!-- /results:${key} -->`
    const start = source.indexOf(open), end = source.indexOf(close)
    assert(start >= 0 && end > start && start === source.lastIndexOf(open) && end === source.lastIndexOf(close), key)
    source = source.slice(0, start + open.length) + '\n\n' + content + '\n\n' + source.slice(end)
  }
  return source
}

async function render(csv, info, check) {
  const rows = summarise(csv)
  assert(/^[0-9a-f]{40}$/.test(info.commit))
  const [md, html] = await Promise.all([read(markdown), read(interactive)])
  const data = JSON.stringify({info, rows}).replaceAll('<', '\\u003c')
  const outputs = [
    [markdown, md, fill(md, sections(rows, info))],
    [interactive, html, fill(html, {data: `<script id="dataset" type="application/json">${data}</script>`})]
  ]
  for (const [path, before, after] of outputs) {
    if (check) assert(before === after, `${path} is stale. Run npm run docs:datascript`)
    else if (before !== after) await writeFile(here(path), after)
  }
  console.log(`${rows.length} cases from ${info.commit.slice(0,7)}. ${check ? 'Report verified.' : 'Report generated.'}`)
}

export async function publish(csv, chromium) {
  const git = (...args) => execFileSync('git', args, {cwd: here('../../'), encoding: 'utf8'}).trim()
  assert(!git('status', '--porcelain', '--', 'src', 'bench/datascript/src', 'bench/datascript/run.mjs',
    'bench/datascript/shadow-cljs.edn', 'bench/datascript/report.mjs', 'package.json', 'package-lock.json'),
    'Commit changes to the benchmark or library before recording a run.')
  const info = {
    commit: git('rev-parse', 'HEAD'), date: new Date().toLocaleDateString('sv-SE'),
    datascript: (await read('shadow-cljs.edn')).match(/\[datascript "([^"]+)"\]/)[1],
    chromium, node: process.version, platform: type() === 'Windows_NT' ? 'Windows' : type(), cpu: cpus()[0].model
  }
  await render(csv, info, false)
  await writeFile(here(csvFile), csv)
  await writeFile(here(infoFile), JSON.stringify(info, null, 2) + '\n')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const args = process.argv.slice(2)
  assert(!args.length || (args.length === 1 && args[0] === '--check'), 'Expected only --check')
  await render(await read(csvFile), JSON.parse(await read(infoFile)), args.includes('--check'))
}
