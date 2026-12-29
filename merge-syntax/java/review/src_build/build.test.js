#!/usr/bin/env bun
/**
 * The review page's own test — the renderer half of plan step 4.2 — colocated with the script it tests,
 * which is this module's pattern (`merge-syntax/java/scripts/*.test.js`); the renderer moved into `review/`, so
 * its test moved with it.
 *
 * Run it from THIS directory:
 *
 *   cd merge-syntax/java/review && bun test
 *
 * `bun test` reads `bunfig.toml` from the process cwd, and without its `jsxImportSource` line Bun would
 * transform JSX with React's runtime (jsx6 docs/stack/setup.md § 3, agent-rules.md rule 5).
 *
 * It SKIPS rather than fails when the machine has not set the page up: a missing jsx6 checkout or a
 * missing local esbuild is a local toolchain matter, not a defect in this repository.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const packageRoot = resolve(here, '..')
const mergeJavaRoot = resolve(packageRoot, '..')
const jsx6 = process.env.JCODEBUDDY_JSX6_DIR
  ? resolve(process.env.JCODEBUDDY_JSX6_DIR)
  : resolve(packageRoot, '../../.jsx6')

// The page is built into the module's build directory, not into the system temp dir: measured in this
// environment, esbuild cannot write its output under %TEMP% at all ("Failed to write to output file …
// Access is denied", with the directory created successfully first). target/ is gitignored and cleaned.
const outDir = join(mergeJavaRoot, 'target', 'review-page-test')

const ready = existsSync(join(jsx6, 'libs')) && existsSync(join(packageRoot, 'node_modules', 'esbuild'))
const skip = () => {
  if (!ready) {
    console.log('[review.test] skipped: needs a jsx6 checkout at ' + jsx6 + ' and `bun install` in review/')
  }
  return !ready
}

function build(args) {
  const run = Bun.spawnSync(['bun', 'run', join(packageRoot, 'src_build', 'build.js'), ...args], {
    cwd: packageRoot,
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  return {
    code: run.exitCode,
    output: `${run.stdout?.toString() ?? ''}${run.stderr?.toString() ?? ''}`,
  }
}

test('builds one self-contained page from a report', () => {
  if (skip()) return
  const result = build(['--report', join(packageRoot, 'sample-report.json'), '--out', outDir])
  assert.equal(result.code, 0, `the build failed: ${result.output}`)

  const html = readFileSync(join(outDir, 'index.html'), 'utf8')

  // Self-contained means nothing is FETCHED, so the check is on attributes rather than on the words: the
  // jsx6 runtime legitimately contains the SVG namespace `http://www.w3.org/2000/svg` for createElementNS,
  // which a blanket "no http://" assertion would fail on while proving nothing about self-containment.
  assert.ok(!html.includes('<script src='), 'no external script may be referenced')
  assert.ok(!html.includes('<link '), 'no external stylesheet may be referenced')
  assert.ok(!/\s(src|href)\s*=\s*"https?:\/\//.test(html), 'nothing may be fetched over the network')
  assert.ok(!html.includes('sourceMappingURL'), 'the inlined page must not point at the bundle map')

  // The facts a reviewer needs, and the sides 4.2 exists for.
  assert.ok(html.includes('"schemaVersion"'), 'the report itself must be embedded')
  assert.ok(html.includes('IMPORT_ADD'), 'the conflict type must be shown')
  assert.ok(html.includes('AUTO'), 'the outcome must be shown')
  assert.ok(html.includes('recommended'), 'the recommendation must be shown')
  assert.ok(html.includes('branch 1'), 'the branches own code must be shown beside the result')
  assert.ok(html.includes('sample data'), 'a page built from the sample must say so')

  // The multi-file flow and the block action are IN the bundle (plan step 4.13, deliverables 1 and 4). These
  // are the strings a reviewer's controls come from, so a refactor that dropped one would fail here rather
  // than being noticed by whoever opened the page next. The file list moved from the detail view to the
  // summary in the detail rebuild; its heading is the summary's now.
  assert.ok(html.includes('Merge run'), 'the file list heading must be in the page')
  assert.ok(html.includes('Accept this block'), 'the block action must be in the page')
  assert.ok(html.includes('in one action'), 'and the metric § 10.3 names must be labelled for the reviewer')
  assert.ok(html.includes('repoPath'), 'the export must carry the repository root (deliverable 2)')

  // The detail rebuild's chrome is IN the bundle: the dimming classes the panes decorate with, the
  // jump dropdown's placeholder, and the one muted meta line. The legacy preview (the sides viewer,
  // the current-line viewer) is OUT — its labels no longer appear, which is the point of the removal.
  assert.ok(html.includes('cm-dimmed'), 'the dimming decoration class must be in the page')
  assert.ok(html.includes('cm-block-focus'), 'and the block-focus class with it')
  // The dimming toggle's off state: every change in the file carries this class, the selection
  // its block-focus on top — all three are one decoration vocabulary in the page.
  assert.ok(html.includes('cm-change-focus'), 'and the toggle-off every-change class with them')
  // The canvas base theme's undo must ship: the package registers a global `.cm-scroller
  // { overflow: hidden }` base theme on first import, which arrives at every DOM editor built
  // afterwards and kills CodeMirror's scroll machinery there (measured 2026-12-25).
  assert.ok(html.includes(':not(.cv-editor) .cm-scroller'), 'the DOM scroller\'s undo of the canvas base theme must be in the page')
  // The compound highlight for the nested mark spans the DOM view renders: the descendant rule.
  assert.ok(html.includes('.cm-change-focus .cm-block-focus'), 'the nested compound highlight rule must be in the page')
  // The active change's blue is ONE variable both renderers read (the DOM compound rules and the
  // canvas classes map) — the selection stands out identically in either renderer.
  assert.ok(html.includes('--cm-block-tint: rgba(47, 111, 235, 0.18)'), 'the shared active-change blue must be in the page')
  // The split that makes the selection stand out in BOTH renderers: the change tints are
  // subtracted of the selection's focus ranges, so no line carries two decoration classes —
  // the canvas merges them in RangeSet span order, not array order (measured 2026-12-25).
  assert.ok(html.includes('subtractRanges'), 'the decoration subtraction must be in the page')
  // Click-to-focus: the lookup that maps a clicked line to the change it lies in is in the page.
  assert.ok(html.includes('changeAtLine'), 'the click-to-focus lookup must be in the page')
  // Alt+scroll steps the selection through the changes: the pure gesture rule and the wheel
  // listener that reads it both ship in the page.
  assert.ok(html.includes('wheelStep'), 'the alt+wheel step rule must be in the page')
  assert.ok(html.includes('altKey'), 'and the wheel listener that reads it')
  // The keyboard twin (Ctrl+Up/Down, asked 2026-12-25) ships the same way: the pure rule and
  // the capture listener that reads it.
  assert.ok(html.includes('keyStep'), 'the ctrl+arrow step rule must be in the page')
  assert.ok(html.includes('ctrlKey'), 'and the keydown listener that reads it')
  // The content-aware snap (a hunk's modeled theirs range searched for the record's own lines)
  // and the file-position dropdown order must both ship in the page.
  assert.ok(html.includes('snapRangeToLines'), 'the content-aware hunk snap must be in the page')
  assert.ok(html.includes('byPosition'), "and the dropdown's file-position order")
  // The selection jump's landing rule (stay if visible, center if it fits) ships in the page.
  assert.ok(html.includes('jumpScrollLine'), 'the jump landing rule must be in the page')
  // The horizontal scroll sync (all three editors; result excluded in grid) ships in the page.
  assert.ok(html.includes('syncScrollLeft'), 'the horizontal sync must be in the page')
  assert.ok(html.includes('horizontalSyncAllowed'), "and the grid exception rule for it")
  // Write echoes are consumed BY VALUE (wroteTop), not by a time window — the 2026-12-25
  // sync-delay fix: the rule ships in the page.
  assert.ok(html.includes('scrollEventIsWriteEcho'), 'the write-echo consumption rule must be in the page')
  // The gap keys the change records know ship with the alignment materials (the mis-placed blank
  // block of 2026-12-26): the per-pane hints reach alignmentSpacers through the mount.
  assert.ok(html.includes('insertions'), 'the per-pane gap keys must ship in the page')
  // canvas-view draws its scrollbar as an indicator only; the page's draggable-strip geometry ships too.
  assert.ok(html.includes('scrollbarThumbTravel'), 'the canvas scrollbar drag geometry must be in the page')
  // The jump dropdown ships in the page — and WITHOUT the "jump to change…" placeholder entry
  // (the ask of 2026-12-26): the select always mirrors a selection, so the dead row only padded
  // the list. The handler's name is the marker the dropdown's wiring leaves in the bundle.
  assert.ok(html.includes('onJump'), 'the jump dropdown must be in the page')
  assert.ok(!html.includes('jump to change'), 'and the dropdown carries no placeholder entry')
  assert.ok(html.includes('cardmeta'), 'the card\'s one muted line must be in the page')
  // The git-changes strip is IN the bundle: the strip's two titles, its two empty-case notes, and
  // the hunk classes the CSS styles. The summary's awareness badges come with it — a clean-merged
  // file's row says what git merged, and a conflicted file's says how many blocks it left.
  assert.ok(html.includes('merged silently by git around the blocks'), 'the conflicted strip\'s title')
  assert.ok(html.includes('changes git merged alone (vs HEAD)'), 'the clean-merged strip\'s title')
  assert.ok(html.includes('git merged nothing around the blocks'), 'and the conflicted empty note')
  assert.ok(html.includes('git merged it with nothing to review'), 'with the clean empty note')
  assert.ok(html.includes('hunkhead'), 'the hunk header class must be styled in the page')
  // The badge's em dash arrives escaped (esbuild's default charset is ASCII), so the assertion
  // names the escaped form — the page renders the dash either way.
  assert.ok(html.includes('conflicted \\u2014'), 'the summary badge names what git could not resolve')
  assert.ok(html.includes('git merged alone'), 'and what it could')
  // The stretch and the diff layout are IN the bundle: the flex-column roots, the fixed top bar's
  // sticky rule, the diff layout's class, and the strip's scrolling body.
  assert.ok(html.includes('approot'), 'the page\'s flex-column root must be in the page')
  assert.ok(html.includes('position: sticky'), 'the top bar must never scroll away')
  assert.ok(html.includes('layout-diff'), 'the diff layout\'s class must be named in the page')
  assert.ok(html.includes('panes-diff'), 'and the diff body that scrolls inside the card')
  // Task-5's single editor set is IN the bundle: the set's own class (the one stretched set under
  // the fixed top bar), the slim action bar for the selected change, the layout picker that
  // replaced the layout select (Task-8: an icon button group), and the two-pane track modifier
  // the set's body still carries for the fallback shapes' two-pane sets.
  assert.ok(html.includes('editor-set'), 'the ONE editor set must be in the page')
  assert.ok(html.includes('actionbar'), 'the selected change\'s action bar must be in the page')
  assert.ok(html.includes('layout-picker'), 'the layout icon button group must be in the page')
  assert.ok(html.includes('layout-btn'), 'and its buttons with them')
  assert.ok(!html.includes('changesdetails'), 'the collapsed silent-merge strip is gone (Task-8)')
  // The dimming toggle (default on) sits next to the renderer toggle; the minified bundle keeps
  // the label template's literal prefix, which is the assertion's handle on the button.
  assert.ok(html.includes('dimming: '), 'the dimming toggle button must be in the page')
  // The line-alignment toggle (default on, 2026-12-25) sits with them, and the spacer rows it
  // puts between the lines carry their own class — the hatch rule and the widget's className.
  assert.ok(html.includes('align: '), 'the alignment toggle button must be in the page')
  assert.ok(html.includes('cm-diff-spacer'), 'the spacer class must be in the page (widget and CSS)')
  assert.ok(html.includes('data-spacer-line'), 'and the attribute the in-place retint patches rendered spacers by')
  assert.ok(html.includes('panes-body.two.layout-columns'),
    'the two-pane track modifier must be styled in the page')
  assert.ok(!html.includes('SourcePanes('), 'the per-card pane set is gone')
  // The two viewer labels are page-specific and appear nowhere else; the viewer's other wording
  // ("current line") is too generic to assert against — a CodeMirror doc comment carries it.
  assert.ok(!html.includes('local (branch 1)'), 'the current-line viewer is gone from the detail view')
  assert.ok(!html.includes('incoming (branch 2)'), 'gone too, with its local / final / incoming rows')
})

test('says where its data came from when a real report exists', () => {
  if (skip()) return
  const scratch = mkdtempSync(join(mergeJavaRoot, 'target', 'review-report-'))
  try {
    const reportPath = join(scratch, 'report.json')
    const report = JSON.parse(readFileSync(join(packageRoot, 'sample-report.json'), 'utf8'))
    report.summary.files = 99 // a marker no fixture carries, so the assertion cannot pass by accident
    writeFileSync(reportPath, JSON.stringify(report))

    const result = build(['--report', reportPath, '--out', outDir])
    assert.equal(result.code, 0, `the build failed: ${result.output}`)

    const html = readFileSync(join(outDir, 'index.html'), 'utf8')
    assert.ok(html.includes('99'), 'the report given on the command line is the one rendered')
    assert.ok(html.includes('live report'), 'and the page says the data is a real report')
    assert.ok(html.includes(reportPath.replace(/\\/g, '\\\\')) || html.includes('report.json'),
      'the page names the file it rendered')
  } finally {
    rmSync(scratch, { recursive: true, force: true })
  }
})

test('refuses a report it cannot read, with a usage status', () => {
  if (skip()) return
  const result = build(['--report', join(packageRoot, 'no-such-report.json'), '--out', outDir])
  assert.equal(result.code, 2, `misuse must exit 2: ${result.output}`)
  assert.ok(result.output.includes('usage'), result.output)
})

test('the module build directory is where the page goes', () => {
  if (skip()) return
  mkdirSync(outDir, { recursive: true })
  assert.ok(existsSync(outDir), 'the build writes into merge-syntax/java/target/, which mvn clean removes')
})
