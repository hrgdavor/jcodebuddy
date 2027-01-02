#!/usr/bin/env bun
/**
 * Open the review page in jsxed — the live JSX6 editor — for editing the review UI.
 *
 *   bun run merge-syntax/java/scripts/merge-report/edit-review.js [--report <report.json>] [options]
 *
 * Two processes, one loop:
 *
 *   1. `merge-syntax/java/review/src_build/serve.js --watch` serves the review page (the page's own HTML and
 *      styles, one build shared with the standalone `file://` artifact) and rebuilds it whenever
 *      `src/` or `index.html` changes;
 *   2. jsxed's same-origin proxy (`<jsxed>/tools/jsxed-proxy.js`) serves that page at `/`, mounts the
 *      editor at `/__jsxed/`, and injects its app agent into the page's HTML.
 *
 * The editing loop is then: open the editor URL, change `merge-syntax/java/review/src/*` in jsxed, save —
 * the watcher rebuilds, and a browser refresh shows the change. The proxy is what lets jsxed treat
 * this package as its project (file tree, local editing backend) without the page losing its own
 * document: the app server's shell would replace the page's HTML, and the page's styles live in
 * `index.html`, so the proxy-in-front-of-serve shape is the one that keeps both documents true.
 *
 * The jsxed side of the loop is configured by `merge-syntax/java/review/editing-sets.js`: one editing
 * set per area of the review UI (Review parts, Summary view, Detail view), each scoping the file and
 * component trees and marked `live` so jsxed inherits this page's URL. The page is served as a **dev**
 * build (`serve.js --dev`) so every element carries its `_source` location; the agent the proxy injects
 * then reports an Alt+click on an element by that source ref, and jsxed opens the file. The standalone
 * `file://` artifact and a plain `serve.js` stay production builds.
 *
 * Options:
 *   --report <json>    the merge report to render (default: serve.js's own default)
 *   --repo <dir>       the repository the served endpoints resolve against (the merge-prep
 *                      button's preparation and the apply endpoint's fallback root); forwarded
 *                      to serve.js so the launcher names it once for the whole loop
 *   --scenario <mcc>   build a report from ONE catalog scenario (mccNNNN, every language variant)
 *                      and render that, so the UI under edit shows that scenario's data; the
 *                      deep links below let the preview open one variant directly. Mutually
 *                      exclusive with --report.
 *   --port <n>         the serve.js port (default 8791)
 *   --jsxed-port <n>   the proxy/editor port (default 5311)
 *   --jsxed-root <dir> the jsxed checkout (default $JSXED_ROOT, else D:\wrk\js\jsxed)
 *   --no-editor        serve the page only; do not start jsxed
 *   --help             this text
 *
 * Before starting, `merge-syntax/java/review/scripts/link-jsx6.js` is run when `node_modules/@jsx6` is
 * missing: jsxed's bundler resolves `@jsx6/*` from the project's own node_modules, and the review
 * page's production build reaches them through an esbuild alias instead, which that bundler does not
 * carry.
 *
 * Exit status: whatever the analysis half would report is not this script's business — it is a
 * dev-loop launcher, so it stays up until interrupted. 2 for its own misuse.
 */
import { spawn } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
// The catalog and the resolver behind --scenario: the same three modules the docs build uses to
// turn examples into the report model this page renders, so a scenario loaded here is resolved
// exactly as the gallery resolves it, never hand-copied.
import { EXAMPLES, liveFilePathFor } from '../../../examples/cases.js'
import { resolveMerge } from '../../../src/index.js'
import { buildLiveReport } from '../../../scripts/live-report.js'

const here = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(here, '../../../..')
const reviewRoot = join(repoRoot, 'merge-syntax', 'java', 'review')

const args = process.argv.slice(2)
if (args.includes('--help') || args.includes('-h')) {
  // The doc block above is the usage text; print it without its decoration.
  console.log(
    readFileSync(fileURLToPath(import.meta.url), 'utf8')
      .split('*/')[0]
      .replace(/^#![^\n]*\n/, '')
      .split('\n')
      .map((line) => line.replace(/^\s*\/?\*+\/?\s?/, ''))
      .join('\n')
      .trim(),
  )
  process.exit(0)
}

const valueOf = (flag, fallback = null) => {
  const index = args.indexOf(flag)
  return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback
}
const report = valueOf('--report')
const port = Number(valueOf('--port', '8791')) || 8791
const jsxedPort = Number(valueOf('--jsxed-port', '5311')) || 5311
const jsxedRoot = resolve(
  valueOf('--jsxed-root') ?? process.env.JSXED_ROOT ?? 'D:\\wrk\\js\\jsxed',
)
const noEditor = args.includes('--no-editor')

/**
 * --scenario: one catalog scenario, resolved now and handed to serve.js as its report. The report
 * is the docs build's live-report shape (exampleMode: true), so the page renders the scenario
 * read-only exactly as the gallery's live page does; every language variant of the scenario is one
 * file, and the deep links printed at the end open a single variant by its stable path.
 */
const scenario = valueOf('--scenario')
if (scenario && report) {
  console.error('[edit-review] --scenario and --report name two different reports; pick one')
  process.exit(2)
}
let scenarioReportFile = null
const scenarioLinks = []
if (scenario) {
  const wanted = scenario.trim().toLowerCase().replace(/^mcc/, '')
  const matched = EXAMPLES.filter(
    (example) => String(example.code ?? '').toLowerCase().replace(/^mcc/, '') === wanted,
  )
  if (matched.length === 0) {
    const available = [...new Set(EXAMPLES.map((example) => example.code).filter(Boolean))].sort()
    console.error(`[edit-review] no scenario named ${scenario}; the catalog carries: ${available.join(', ')}`)
    process.exit(2)
  }
  const results = []
  for (const example of matched) {
    results.push(
      await resolveMerge({
        language: example.language,
        base: example.base,
        ours: example.ours,
        theirs: example.theirs,
      }),
    )
  }
  const liveReport = buildLiveReport(matched, results)
  liveReport.generatedBy = 'scripts/merge-report/edit-review.js --scenario'
  const scratchDir = join(repoRoot, '.tmp', 'edit-review')
  mkdirSync(scratchDir, { recursive: true })
  scenarioReportFile = join(scratchDir, `scenario-${wanted}.json`)
  writeFileSync(scenarioReportFile, `${JSON.stringify(liveReport, null, 2)}\n`, 'utf8')
  matched.forEach((example, index) => scenarioLinks.push({ example, result: results[index] }))
  console.log(
    `[edit-review] scenario ${matched[0].code}: ${matched.length} example(s) resolved live `
      + `(${matched.map((example) => example.language).join(', ')})`,
  )
}

if (!existsSync(join(reviewRoot, 'src_build', 'serve.js'))) {
  console.error(`[edit-review] the review package is not where this script expects: ${reviewRoot}`)
  process.exit(2)
}
if (!noEditor && !existsSync(join(jsxedRoot, 'tools', 'jsxed-proxy.js'))) {
  console.error(`[edit-review] no jsxed checkout at ${jsxedRoot} (set --jsxed-root or JSXED_ROOT)`)
  process.exit(2)
}
if (!noEditor && !existsSync(join(jsxedRoot, 'build'))) {
  console.error(`[edit-review] jsxed has no build/ at ${jsxedRoot}; run \`bun run build\` there first`)
  process.exit(2)
}

// The link, when missing: idempotent, and the bundler jsxed attaches with needs it.
if (!existsSync(join(reviewRoot, 'node_modules', '@jsx6'))) {
  const link = spawn(process.execPath, [join(reviewRoot, 'scripts', 'link-jsx6.js')], {
    cwd: reviewRoot,
    stdio: 'inherit',
  })
  const code = await new Promise((done) => link.on('exit', done))
  if (code !== 0) process.exit(code ?? 1)
}

// jsxed's per-file transform (/transform) bundles the edited document with plain node resolution
// and carries no alias, so the bare `review-report-data` import needs a node_modules stub too: a
// stub package re-exporting the generated report the page's own build aliases to. serve.js writes
// that report before jsxed ever attaches, so the stub's relative re-export always has a target.
const reportDataStub = join(reviewRoot, 'node_modules', 'review-report-data')
if (!existsSync(reportDataStub)) {
  mkdirSync(reportDataStub, { recursive: true })
  writeFileSync(
    join(reportDataStub, 'package.json'),
    `${JSON.stringify({ name: 'review-report-data', private: true, type: 'module', main: 'index.js' }, null, 2)}\n`,
    'utf8',
  )
  writeFileSync(
    join(reportDataStub, 'index.js'),
    '/**\n'
      + " * Materialized by scripts/merge-report/edit-review.js: jsxed's per-file transform resolves\n"
      + ' * bare specifiers through node resolution and carries no alias, so this stub re-exports the\n'
      + " * generated report that the page's own build aliases to. One file, both resolvers.\n"
      + ' * Regenerate by deleting this directory and re-running the launcher.\n'
      + ' */\n'
      + "export * from '../../.generated/report.js'\n",
    'utf8',
  )
  console.log('[edit-review] materialized node_modules/review-report-data for jsxed\'s transform')
}

const children = []
let stopping = false
async function stop(code = 0) {
  if (stopping) return
  stopping = true
  for (const child of children) {
    try {
      child.kill()
    } catch {
      /* already gone */
    }
  }
  process.exit(code)
}
process.on('SIGINT', () => void stop(130))
process.on('SIGTERM', () => void stop(143))

const sleep = (ms) => new Promise((done) => setTimeout(done, ms))
async function waitFor(url, alive) {
  for (let attempt = 0; attempt < 150; attempt += 1) {
    if (!alive()) return false
    try {
      if ((await fetch(url)).ok) return true
    } catch {
      // starting
    }
    await sleep(100)
  }
  return false
}

/** The scenario's deep links, so the preview can open one variant without hunting for it. */
const printScenarioLinks = (origin) => {
  if (scenarioLinks.length === 0) return
  console.log('')
  console.log('  scenario deep links (open one in the preview or a browser tab):')
  for (const { example, result } of scenarioLinks) {
    console.log(
      `    ${example.code}/${example.language} (${result.kind}): `
        + `${origin}/?view=detail&file=${encodeURIComponent(liveFilePathFor(example))}`,
    )
  }
}

console.log(`[edit-review] serving ${reviewRoot} on ${port} (dev build, watch rebuilds)`)
const serveArgs = [join(reviewRoot, 'src_build', 'serve.js'), '--watch', '--dev', '--port', String(port)]
if (report) serveArgs.push('--report', resolve(report))
else if (scenarioReportFile) serveArgs.push('--report', scenarioReportFile)
// The repository the served endpoints resolve against, forwarded so the merge-prep button and the
// apply fallback have a root without the page having to know one (the report's paths are
// repository-relative and the page's own build root is not the repository under review).
const repo = valueOf('--repo')
if (repo) serveArgs.push('--repo', resolve(repo))
const serve = spawn(process.execPath, serveArgs, { cwd: reviewRoot, stdio: 'inherit' })
children.push(serve)
if (!(await waitFor(`http://127.0.0.1:${port}/`, () => serve.exitCode === null))) {
  console.error(`[edit-review] the page server did not start on ${port}`)
  await stop(1)
}

if (noEditor) {
  console.log(`[edit-review] page: http://127.0.0.1:${port}/  (--no-editor: jsxed not started)`)
  printScenarioLinks(`http://127.0.0.1:${port}`)
  // Stay up: this is a dev loop, not a one-shot command.
  await new Promise(() => {})
}

console.log(`[edit-review] attaching jsxed from ${jsxedRoot} on ${jsxedPort}`)
const proxy = spawn(
  process.execPath,
  [
    join(jsxedRoot, 'tools', 'jsxed-proxy.js'),
    `--project=${reviewRoot}`,
    '--entry=src/index.jsx',
    `--app-url=http://127.0.0.1:${port}/`,
    `--port=${jsxedPort}`,
    '--editor-path=/__jsxed',
  ],
  { cwd: jsxedRoot, stdio: 'inherit' },
)
children.push(proxy)
if (!(await waitFor(`http://127.0.0.1:${jsxedPort}/__jsxed/`, () => proxy.exitCode === null))) {
  console.error(`[edit-review] the jsxed proxy did not start on ${jsxedPort}`)
  await stop(1)
}

console.log('')
console.log(`  page    http://127.0.0.1:${jsxedPort}/`)
console.log(`  editor  http://127.0.0.1:${jsxedPort}/__jsxed/`)
console.log('')
console.log('  edit loop: change merge-syntax/java/review/src in jsxed, save; the watcher rebuilds,')
console.log('             and the page refreshes itself when served through the proxy (5311).')
console.log('             A page that has taken input gets a banner instead of a silent reload.')
printScenarioLinks(`http://127.0.0.1:${jsxedPort}`)
console.log('  Ctrl+C stops both.')
console.log('')

// Stay up until interrupted.
await new Promise(() => {})
