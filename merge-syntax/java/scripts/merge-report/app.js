#!/usr/bin/env bun
/**
 * app.js — the served merge-review app: the whole tool as one localhost server.
 *
 *   bun run merge-syntax/java/scripts/merge-report/app.js [--port 8789] [--host 127.0.0.1]
 *
 * Open the printed URL and you can: pick a test sample, or point at a real conflicted file and
 * branch; review the conflicts in the page; decide what each block becomes; and **apply** — the
 * decision is recorded into the branch's history and written to the file, in one place, with no
 * download/upload dance. That is the served-path enhancement the review README names as the one
 * thing still missing, built on the contract that already exists (src/save.js POSTs the identical
 * payload src_build/serve.js accepts).
 *
 * It drives the existing, tested pieces rather than reimplementing them, so the served path and
 * the file path cannot diverge in what they do:
 *
 *   - a test sample  -> scripts/git-sample/sample-repo.js builds a throwaway mid-merge repo from
 *                      the committed fixture, then review-file.js analyses its conflicted file;
 *   - a real file    -> review-file.js analyses it (a DRY RUN: nothing is written) and builds the
 *                      page, exactly as the standalone flow does;
 *   - the review page is merge-syntax/java/review, built into review/build and served here;
 *   - decisions      -> the page POSTs them (src/save.js, the served transport) to
 *                      /api/decisions, which writes the export and runs review-file.js
 *                      --apply-decisions, so record + apply happen through the same CLI the
 *                      standalone flow prints.
 *
 * Loopback-only by default, like serve.js: this server takes write-intent payloads (it applies to
 * your files), so a review should not be reachable from the network by accident. --host 0.0.0.0 is
 * available for a deliberate remote review and the startup line says what was bound.
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { repoRoot, run } from '../../../../scripts/lib/toolchain.js'

const here = dirname(fileURLToPath(import.meta.url))
const mergeJavaRoot = resolve(here, '../..')
const root = repoRoot()
const fixturesDir = join(mergeJavaRoot, 'src', 'test', 'resources', 'fixtures')
const buildDir = join(mergeJavaRoot, 'review', 'build')
const scratch = join(root, '.tmp', 'merge-review')
const appScratch = join(scratch, 'app')

const args = process.argv.slice(2)
const valueOf = (flag, fallback) => {
  const index = args.indexOf(flag)
  return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback
}
const host = valueOf('--host', '127.0.0.1')
const port = Number(valueOf('--port', '8789'))

mkdirSync(appScratch, { recursive: true })

/** The one target the server is currently reviewing (a single-user local app). */
let current = null // { file, branch, kind, repoDir }

function listSamples() {
  if (!existsSync(fixturesDir)) return []
  return readdirSync(fixturesDir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort()
}

/** Every file under `dir` (skipping .git) that still carries a conflict marker. */
function markerFiles(dir) {
  const found = []
  const walk = (cur) => {
    for (const entry of readdirSync(cur, { withFileTypes: true })) {
      if (entry.name === '.git') continue
      const full = join(cur, entry.name)
      if (entry.isDirectory()) walk(full)
      else if (readFileSync(full, 'utf8').includes('<<<<<<<')) found.push(full)
    }
  }
  walk(dir)
  return found
}

/** review-file.js: analyse <file> (dry run) and build the page into buildDir. */
function reviewFile(file, branch) {
  const argv = ['run', join(mergeJavaRoot, 'scripts', 'merge-report', 'review-file.js'), file, '--out', buildDir]
  if (branch) argv.push('--branch', branch)
  return run('bun', argv, { cwd: root })
}

/** review-file.js --apply-decisions: record the decision into history AND write the file. */
function applyDecisions(file, branch, decisionsFile) {
  const argv = ['run', join(mergeJavaRoot, 'scripts', 'merge-report', 'review-file.js'), file, '--apply-decisions', decisionsFile]
  if (branch) argv.push('--branch', branch)
  return run('bun', argv, { cwd: root })
}

/** Build a throwaway mid-merge repo from a sample and return its conflicted file. */
function openSample(sample) {
  const outDir = join(appScratch, `test-env-${sample}`)
  const built = run('bun', ['run', join(mergeJavaRoot, 'scripts', 'git-sample', 'sample-repo.js'),
    sample, '--merge', '--force', '--out', outDir], { cwd: mergeJavaRoot })
  if ((built.status ?? 1) !== 0) {
    return { ok: false, detail: `could not build the sample repo (exit ${built.status})` }
  }
  const conflicted = markerFiles(outDir)
  if (conflicted.length === 0) {
    return { ok: false, detail: 'this sample merges cleanly — there is nothing to review' }
  }
  return { ok: true, file: conflicted[0], repoDir: outDir }
}

const landing = () => `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>merge-java review app</title>
<style>
  :root { color-scheme: light dark; }
  body { font: 15px/1.5 system-ui, sans-serif; margin: 0; background: #f6f7f9; color: #1c2024; }
  @media (prefers-color-scheme: dark) { body { background: #14171a; color: #e6e8ea; } .card { background: #1d2126 !important; border-color: #2c3238 !important; } input, select { background:#14171a; color:#e6e8ea; border-color:#2c3238 !important; } }
  .wrap { max-width: 760px; margin: 40px auto; padding: 0 20px; }
  h1 { font-size: 22px; margin: 0 0 4px; }
  .sub { color: #6a737d; margin: 0 0 24px; font-size: 13px; }
  .card { background: #fff; border: 1px solid #e3e6e9; border-radius: 10px; padding: 18px 20px; margin-bottom: 18px; }
  .card h2 { font-size: 15px; margin: 0 0 12px; }
  .samples { display: flex; flex-wrap: wrap; gap: 8px; }
  .sample { font: 13px ui-monospace, monospace; padding: 7px 12px; border: 1px solid #cdd3d9; border-radius: 7px; background: #fbfcfd; cursor: pointer; }
  .sample:hover { border-color: #4a90d9; }
  label { display: block; font-size: 12px; color: #6a737d; margin: 10px 0 3px; }
  input { width: 100%; box-sizing: border-box; padding: 8px 10px; border: 1px solid #cdd3d9; border-radius: 7px; font: 13px ui-monospace, monospace; }
  button.go { margin-top: 14px; padding: 9px 18px; border: 0; border-radius: 7px; background: #2f6feb; color: #fff; font-size: 14px; cursor: pointer; }
  button.go:disabled { opacity: .5; cursor: default; }
  .msg { margin-top: 12px; font-size: 13px; white-space: pre-wrap; font-family: ui-monospace, monospace; }
  .msg.err { color: #c0392b; }
</style>
</head>
<body>
<div class="wrap">
  <h1>merge-java review app</h1>
  <p class="sub">try a branch with merge conflicts: pick a sample or point at a real file, review, decide, apply.</p>

  <div class="card">
    <h2>Test samples</h2>
    <div class="samples" id="samples">loading…</div>
  </div>

  <div class="card">
    <h2>A real conflicted file</h2>
    <label for="file">file path (with conflict markers)</label>
    <input id="file" placeholder="src/main/java/com/example/OrderService.java">
    <label for="branch">branch (decision history)</label>
    <input id="branch" placeholder="feature-payments">
    <button class="go" id="goFile">Open for review</button>
  </div>

  <div class="msg" id="msg"></div>
</div>
<script>
  const msg = document.getElementById('msg');
  const setMsg = (t, err) => { msg.textContent = t; msg.className = 'msg' + (err ? ' err' : ''); };

  fetch('/api/samples').then(r => r.json()).then(({ samples }) => {
    const box = document.getElementById('samples');
    box.textContent = '';
    if (!samples.length) { box.textContent = 'no fixtures found'; return; }
    for (const name of samples) {
      const b = document.createElement('button');
      b.className = 'sample';
      b.textContent = name;
      b.onclick = () => open({ kind: 'sample', sample: name, branch: 'feature' });
      box.appendChild(b);
    }
  }).catch(e => setMsg('could not list samples: ' + e.message, true));

  document.getElementById('goFile').onclick = () => open({
    kind: 'file',
    file: document.getElementById('file').value.trim(),
    branch: document.getElementById('branch').value.trim(),
  });

  async function open(body) {
    setMsg('analysing…');
    try {
      const r = await fetch('/api/open', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
      const text = await r.text();
      if (!r.ok) { setMsg(text, true); return; }
      location = '/review';
    } catch (e) { setMsg('could not reach the server: ' + e.message, true); }
  }
</script>
</body>
</html>
`

const server = Bun.serve({
  hostname: host,
  port,
  async fetch(request) {
    const url = new URL(request.url)

    if (url.pathname === '/' || url.pathname === '/index.html') {
      return new Response(landing(), { headers: { 'content-type': 'text/html' } })
    }

    if (url.pathname === '/api/samples') {
      return Response.json({ samples: listSamples() })
    }

    if (url.pathname === '/api/open' && request.method === 'POST') {
      const body = await request.json().catch(() => null)
      if (!body) return new Response('the body is not JSON\n', { status: 400 })

      if (body.kind === 'sample') {
        const sample = String(body.sample ?? '')
        if (!listSamples().includes(sample)) {
          return new Response(`no such sample: ${sample} (try /api/samples)\n`, { status: 400 })
        }
        const opened = openSample(sample)
        if (!opened.ok) return new Response(opened.detail + '\n', { status: 400 })
        current = { file: opened.file, branch: body.branch || 'feature', kind: 'sample', repoDir: opened.repoDir }
      } else if (body.kind === 'file') {
        const file = resolve(String(body.file ?? ''))
        if (!body.file || !existsSync(file)) {
          return new Response(`no such file: ${body.file}\n`, { status: 400 })
        }
        current = { file, branch: body.branch || '', kind: 'file' }
      } else {
        return new Response('need {kind: "sample", sample} or {kind: "file", file, branch}\n', { status: 400 })
      }

      // Analyse (dry run) + build the page — the same review-file.js the standalone flow runs.
      const analysis = reviewFile(current.file, current.branch)
      // MergeFileTool exits 0 (nothing left for a human) or 1 (something is); both are a successful analysis.
      if ((analysis.status ?? 1) > 1) {
        return new Response(`the analysis failed (exit ${analysis.status}):\n${analysis.stderr ?? ''}\n`, { status: 500 })
      }
      return Response.json({
        ok: true,
        file: current.file,
        branch: current.branch,
        kind: current.kind,
        reviewUrl: '/review',
        analysis: `${analysis.stdout ?? ''}${analysis.stderr ?? ''}`.trim().split('\n').slice(-6).join('\n'),
      })
    }

    if (url.pathname === '/review') {
      if (!current) return new Response('no target is open yet — pick one on the landing page\n', { status: 404 })
      const page = join(buildDir, 'index.html')
      if (!existsSync(page)) return new Response('the page has not been built yet\n', { status: 500 })
      return new Response(readFileSync(page, 'utf8'), { headers: { 'content-type': 'text/html' } })
    }

    if (url.pathname === '/api/decisions' && request.method === 'POST') {
      if (!current) return new Response('no target is open yet\n', { status: 400 })
      const payload = await request.json().catch(() => null)
      if (!payload || payload.schemaVersion !== 1 || !Array.isArray(payload.decisions)) {
        return new Response('that is not a decisions document (schemaVersion 1 with a decisions list)\n', { status: 400 })
      }
      const decisionsFile = join(appScratch, `decisions-${(current.branch || 'branch').replace(/[^\w.-]+/g, '-')}.json`)
      writeFileSync(decisionsFile, JSON.stringify(payload, null, 2), 'utf8')
      const applied = applyDecisions(current.file, current.branch, decisionsFile)
      const detail = `${applied.stdout ?? ''}${applied.stderr ?? ''}`.trim()
      return new Response(`exit ${applied.status}\n${detail}\n`, { status: (applied.status ?? 1) === 0 ? 200 : 500 })
    }

    return new Response('not found\n', { status: 404 })
  },
})

console.log(`[app] page       http://${host}:${server.port}/`)
console.log(`[app] samples    http://${host}:${server.port}/api/samples`)
console.log(`[app] open       POST http://${host}:${server.port}/api/open`)
console.log(`[app] review     http://${host}:${server.port}/review`)
console.log(`[app] decisions  POST http://${host}:${server.port}/api/decisions`)
if (host !== '127.0.0.1' && host !== 'localhost') {
  console.log(`[app] NOTE: bound to ${host}, so the apply endpoint is reachable from the network`)
}
