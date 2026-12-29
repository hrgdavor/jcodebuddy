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
 * Options:
 *   --report <json>    the merge report to render (default: serve.js's own default)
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
import { existsSync, readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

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

console.log(`[edit-review] serving ${reviewRoot} on ${port} (watch rebuilds)`)
const serveArgs = [join(reviewRoot, 'src_build', 'serve.js'), '--watch', '--port', String(port)]
if (report) serveArgs.push('--report', resolve(report))
const serve = spawn(process.execPath, serveArgs, { cwd: reviewRoot, stdio: 'inherit' })
children.push(serve)
if (!(await waitFor(`http://127.0.0.1:${port}/`, () => serve.exitCode === null))) {
  console.error(`[edit-review] the page server did not start on ${port}`)
  await stop(1)
}

if (noEditor) {
  console.log(`[edit-review] page: http://127.0.0.1:${port}/  (--no-editor: jsxed not started)`)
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
console.log('             and a browser refresh on the page URL shows the change.')
console.log('  Ctrl+C stops both.')
console.log('')

// Stay up until interrupted.
await new Promise(() => {})
