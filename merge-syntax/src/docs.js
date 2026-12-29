/**
 * Static, self-contained rendering for the generated example gallery.
 *
 * This module is pure: scripts/build-docs.js runs the resolver and passes the real
 * result objects in. No snippet of result text, explanation, or evidence is authored
 * in the HTML template.
 */

import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { LANGUAGE_NAMES, liveFilePathFor, mergeScenarioKey, mergeTag, STRATEGY_PURPOSE } from '../examples/cases.js'

/**
 * The workspace's one highlighter, vendored verbatim (DEC-043): microlighter 2.2.0, MIT, asset
 * form — a plain IIFE on `window.microlighter`. The gallery inlines it at build time so the page
 * stays self-contained: no request at view time, the colour rides the bytes. The grammars it
 * carries are json, yaml, css, javascript, java, html and markdown, so Java and JavaScript/
 * TypeScript cards are coloured and the rest stay escaped plaintext — a stated gap, not an
 * approximation (DEC-043 clause 5's rule, applied here).
 */
const MICROLIGHTER_ASSET = join(
  dirname(fileURLToPath(import.meta.url)), '..', '..', 'markdown-view', 'assets', 'microlighter.js')

function microlighterSource() {
  return readFileSync(MICROLIGHTER_ASSET, 'utf8')
}

/** The demo's own grammars (python, csharp, c3, zig), registered onto the public object. */
const MICROLIGHTER_GRAMMARS = join(dirname(fileURLToPath(import.meta.url)), 'microlighter-grammars.js')

function microlighterGrammarSource() {
  return readFileSync(MICROLIGHTER_GRAMMARS, 'utf8')
}

/**
 * The runner: colour every code panel the highlighter can, and nothing else. It guards the
 * CSS.highlights support microlighter renders through and swallows its own failures — the code
 * stays escaped plaintext either way, so a highlighter can never take the page down. The
 * aliases are the DEC-043 same-family rule (TypeScript is JavaScript, J# is Java); the four
 * grammars the vendored asset lacks ride microlighter-grammars.js's registrations.
 */
const HIGHLIGHT = `
;(function () {
  var microlighter = window.microlighter
  if (!microlighter || typeof microlighter.highlightAll !== 'function') return
  if (typeof CSS === 'undefined' || !CSS.highlights || typeof Highlight !== 'function') return
  microlighter.highlightAll({
    root: document,
    selector: 'pre > code[data-language]',
    languageAliases: { typescript: 'javascript', jsharp: 'java' },
  }).catch(function () {})
})()
`

export function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (character) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  })[character])
}

function codePanel(label, text, className = '', language = '') {
  // The language rides the code element the way microlighter reads it (data-language), so the
  // inlined highlighter colours the panel without the page knowing anything about grammars.
  const languageAttribute = language ? ` data-language="${escapeHtml(language)}"` : ''
  return `<section class="code-panel ${className}">
  <h4>${escapeHtml(label)}</h4>
  <pre><code${languageAttribute}>${escapeHtml(text)}</code></pre>
</section>`
}

function renderEvidence(result) {
  const evidence = result.evidence?.length
    ? `<details class="evidence"><summary>Evidence (${result.evidence.length})</summary><ul>${
      result.evidence.map((item) => `<li>${escapeHtml(item)}</li>`).join('')
    }</ul></details>`
    : ''
  const diagnostics = result.diagnostics?.length
    ? `<div class="diagnostics"><strong>Diagnostics</strong><ul>${
      result.diagnostics.map((item) => `<li>${escapeHtml(item)}</li>`).join('')
    }</ul></div>`
    : ''
  return evidence + diagnostics
}

/**
 * Render one line of a captured `git merge-file` output, tinting the conflict markers so the
 * reader sees at a glance where classic git gave up. The markers are matched on the RAW line
 * (before escaping) and the line is then escaped and wrapped; the spans stay inline inside the
 * <pre> so the line breaks the newlines already provide.
 */
function renderGitLines(text) {
  return String(text ?? '').split('\n').map((line) => {
    const escaped = escapeHtml(line)
    if (line.startsWith('<<<<<<<')) return `<span class="git-marker git-ours">${escaped}</span>`
    if (line.startsWith('=======')) return `<span class="git-marker git-sep">${escaped}</span>`
    if (line.startsWith('>>>>>>>')) return `<span class="git-marker git-theirs">${escaped}</span>`
    return escaped
  }).join('\n')
}

// The git merge view's diff modes, computed at render time from the example's own three inputs —
// never hand-written. The line LCS keeps the fixtures (a handful of lines) trivially fast, and
// every rendered line is escaped like the rest of the page.
function textLines(text) {
  const lines = String(text ?? '').split('\n')
  return lines[lines.length - 1] === '' ? lines.slice(0, -1) : lines
}

/** The longest-common-subsequence line diff: common/del/add steps from `from` to `to`. */
function diffOps(from, to) {
  const a = textLines(from)
  const b = textLines(to)
  const dp = Array.from({ length: a.length + 1 }, () => new Array(b.length + 1).fill(0))
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
    }
  }
  const ops = []
  let i = 0
  let j = 0
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) { ops.push({ type: 'common', line: a[i] }); i++; j++ }
    else if (dp[i + 1][j] >= dp[i][j + 1]) { ops.push({ type: 'del', line: a[i] }); i++ }
    else { ops.push({ type: 'add', line: b[j] }); j++ }
  }
  while (i < a.length) ops.push({ type: 'del', line: a[i++] })
  while (j < b.length) ops.push({ type: 'add', line: b[j++] })
  return ops
}

/**
 * The unified mode: base→ours and base→theirs stacked, two context lines around every change,
 * `+`/`-` tinted. This is the reading a reviewer knows from `git diff` — applied to each branch
 * against the common base, so both sides' intent is visible at once.
 */
function renderUnifiedDiff(base, ours, theirs) {
  const section = (label, from) => {
    const ops = diffOps(base, from)
    // Keep ops within two lines of a change; merge overlapping windows into hunks.
    const changed = ops.map((op, index) => (op.type === 'common' ? -1 : index)).filter((index) => index >= 0)
    if (changed.length === 0) {
      return `<div class="diff-label">${escapeHtml(label)} — no change against base</div>`
    }
    const ranges = []
    for (const index of changed) {
      const start = Math.max(0, index - 2)
      const end = Math.min(ops.length - 1, index + 2)
      const last = ranges[ranges.length - 1]
      if (last && start <= last.end + 1) last.end = Math.max(last.end, end)
      else ranges.push({ start, end })
    }
    const lines = []
    for (const range of ranges) {
      lines.push(`<div class="diff-hunk">@@ from line ${range.start + 1} @@</div>`)
      for (let index = range.start; index <= range.end; index++) {
        const op = ops[index]
        const cls = op.type === 'add' ? 'diff-add' : op.type === 'del' ? 'diff-del' : 'diff-ctx'
        const sign = op.type === 'add' ? '+' : op.type === 'del' ? '-' : ' '
        lines.push(`<div class="diff-line ${cls}">${sign} ${escapeHtml(op.line)}</div>`)
      }
    }
    return `<div class="diff-label">${escapeHtml(label)}</div>\n${lines.join('\n')}`
  }
  return `${section('base → ours (branch 1)', ours)}\n${section('base → theirs (branch 2)', theirs)}`
}

/**
 * The side-by-side mode: branch 1 and branch 2 aligned line by line through an LCS of the two
 * branches, changed lines tinted on the side that carries them. Where the branches disagree, the
 * disagreement is the row — this is the view that shows a conflict as two columns instead of
 * markers in one.
 */
function renderSideBySide(ours, theirs) {
  const ops = diffOps(ours, theirs)
  const rows = []
  let index = 0
  while (index < ops.length) {
    const op = ops[index]
    if (op.type === 'common') {
      rows.push(`<div class="sbs-cell">${escapeHtml(op.line)}</div><div class="sbs-cell">${escapeHtml(op.line)}</div>`)
      index++
      continue
    }
    const dels = []
    const adds = []
    while (index < ops.length && ops[index].type !== 'common') {
      ;(ops[index].type === 'del' ? dels : adds).push(ops[index].line)
      index++
    }
    const pairs = Math.min(dels.length, adds.length)
    for (let pair = 0; pair < pairs; pair++) {
      rows.push(`<div class="sbs-cell diff-del">- ${escapeHtml(dels[pair])}</div>` +
        `<div class="sbs-cell diff-add">+ ${escapeHtml(adds[pair])}</div>`)
    }
    for (let extra = pairs; extra < dels.length; extra++) {
      rows.push(`<div class="sbs-cell diff-del">- ${escapeHtml(dels[extra])}</div><div class="sbs-cell sbs-empty"></div>`)
    }
    for (let extra = pairs; extra < adds.length; extra++) {
      rows.push(`<div class="sbs-cell sbs-empty"></div><div class="sbs-cell diff-add">+ ${escapeHtml(adds[extra])}</div>`)
    }
  }
  return `<div class="sbs-head"><span>ours (branch 1)</span><span>theirs (branch 2)</span></div>\n` +
    `<div class="sbs">${rows.join('\n')}</div>`
}

/**
 * The git merge view panel: the captured `git merge-file` verdict plus the three diff viewing
 * modes — git's own markers, a unified base→each-branch diff, and a side-by-side of the two
 * branches — switched by buttons, pre-rendered so the first mode needs no script. Used for the
 * catalog fixture and, where that fixture merges cleanly and correctly, for the git-failure
 * companion fixture.
 */
function renderGitPanel({ verdict, git, inputs, note, clean }) {
  return `<section class="code-panel git-panel${clean ? ' git-clean' : ''}">
  <h4 class="git-head">
    <span class="git-title">Classic git merge (textual three-way) — ${escapeHtml(verdict)}</span>
    <span class="git-modes" role="group" aria-label="Diff viewing mode">
      <button type="button" class="git-mode" data-mode="markers" aria-pressed="false">markers</button>
      <button type="button" class="git-mode" data-mode="unified" aria-pressed="false">unified</button>
      <button type="button" class="git-mode" data-mode="side-by-side" aria-pressed="true">side-by-side</button>
    </span>
  </h4>
  <pre data-git-mode="markers" hidden><code>${renderGitLines(git.text)}</code></pre>
  <div class="git-view" data-git-mode="unified" hidden>${renderUnifiedDiff(inputs.base, inputs.ours, inputs.theirs)}</div>
  <div class="git-view" data-git-mode="side-by-side">${renderSideBySide(inputs.ours, inputs.theirs)}</div>
  ${note ? `<p class="git-note">${escapeHtml(note)}</p>` : ''}
</section>`
}

export function renderExample(example, result) {
  const languageName = LANGUAGE_NAMES[example.language] ?? example.language
  const liveHref = `live/index.html?file=${encodeURIComponent(liveFilePathFor(example))}`
  // EVERY scenario shows what `git merge-file` really does on its own inputs (captured at build
  // time): picking an mcc code in the menu reveals the textual merge's genuine verdict beside the
  // resolver's answer. The verdict is honest in all three shapes — markers where git gives up, a
  // clean merge that agrees with the resolver, and a clean merge that DOESN'T, which is the
  // semantic failure classic git cannot see.
  const gitMerge = example.gitMerge
  const gitVerdict = gitMerge
    ? gitMerge.conflicted
      ? `${gitMerge.conflicts} conflict${gitMerge.conflicts === 1 ? '' : 's'}, exit ${gitMerge.exitCode} — git stops with markers`
      : gitMerge.matchesExpected
        ? `clean merge, exit ${gitMerge.exitCode} — and the clean result is the resolver's answer`
        : example.expectedText === undefined
          ? `clean merge, exit ${gitMerge.exitCode} — git would take this silently; there is no candidate here to compare`
          : `clean merge, exit ${gitMerge.exitCode} — but the clean result differs from the resolver's answer`
    : ''
  // Where the catalog fixture merges cleanly AND correctly (a one-sided shape classic git
  // legitimately handles), the bottom panel shows the scenario's git-failure COMPANION instead:
  // the same shape with both branches on the same region, so the failure is measured on every mcc.
  const companion = example.companionGit && example.companionResult
    && gitMerge && !gitMerge.conflicted
    && (example.expectedText === undefined || gitMerge.matchesExpected)
    ? example : null
  const companionPurpose = companion
    ? STRATEGY_PURPOSE[example.companionResult.strategy] : null
  const gitPanel = gitMerge
    ? companion
      ? renderGitPanel({
        verdict: `${example.companionGit.conflicts} conflict${example.companionGit.conflicts === 1 ? '' : 's'}, `
          + `exit ${example.companionGit.exitCode} — git stops with markers on the companion (both branches on the same region)`,
        git: example.companionGit,
        inputs: example.gitCompanion,
        note: `The catalog fixture above merges cleanly under git (a one-sided shape it handles fine). `
          + `This companion puts both branches on the same region so the failure is measured. `
          + `${example.gitCompanion.note} Resolver on this companion: `
          + `${example.companionResult.kind} / ${example.companionResult.strategy}`
          + `${companionPurpose ? ` — ${companionPurpose.purpose}` : ''}.`,
        clean: false,
      })
      : renderGitPanel({
        verdict: gitVerdict,
        git: gitMerge,
        inputs: example,
        note: example.gitNote ?? '',
        clean: !gitMerge.conflicted,
      })
    : ''
  // The resolver's purpose: what the strategy rule reconciles and why a compiler-free rule can
  // claim this merge — stated beside every result, because a resolver without a purpose is just
  // a badge. Beside it, the git-failure column: how classic git fails on THIS shape, so the rule's
  // reason to exist is visible next to its answer — a one-sided change looks trivial until line
  // numbers collide the addition with a region the other branch touched.
  const purpose = STRATEGY_PURPOSE[result.strategy]
  const purposeLine = purpose
    ? `<p class="resolver-purpose"><strong>Resolver purpose — ${escapeHtml(result.strategy)}.</strong> ${escapeHtml(purpose.purpose)}</p>`
    : ''
  const gitFails = GIT_FAILS[result.strategy] ?? ''
  const explanationBlock = gitFails
    ? `<div class="explanation-grid">
  <div class="explanation-col">
    <p class="col-label">What the resolver proves</p>
    <p class="explanation">${escapeHtml(result.explanation)}</p>
    ${purposeLine}
  </div>
  <div class="explanation-col git-fails-col">
    <p class="col-label">How classic git fails here</p>
    <p class="git-fails">${escapeHtml(gitFails)}</p>
  </div>
</div>`
    : `<p class="explanation">${escapeHtml(result.explanation)}</p>
${purposeLine}`
  const resultPanel = result.text === null
    ? `<section class="code-panel result-panel no-candidate">
  <h4>Result — no candidate text</h4>
  <p>${escapeHtml(result.explanation)}</p>
</section>`
    : `<section class="code-panel result-panel">
  <h4>Result — ${escapeHtml(result.kind)} candidate</h4>
  <pre><code data-language="${escapeHtml(example.language)}">${escapeHtml(result.text)}</code></pre>
</section>`
  // The tags ride the card as a low-key footer line — code plus short name — and carry their
  // full descriptions on the hover: the codes are the stable identity (translation- and
  // rewording-proof), the descriptions are for the reader who needs the shape spelled out.
  const tags = example.tags ?? []
  const tagTitle = tags
    .map((code) => mergeTag(code))
    .filter(Boolean)
    .map((tag) => `${tag.code} ${tag.name}: ${tag.description}`)
    .join('\n')
  const tagText = tags
    .map((code) => {
      const tag = mergeTag(code)
      return tag ? `${tag.code} ${tag.name}` : code
    })
    .join(' · ')
  return `<article class="example" id="${escapeHtml(example.id)}"
  data-family="${escapeHtml(example.family)}" data-language="${escapeHtml(example.language)}"
  data-code="${escapeHtml(example.code ?? '')}" data-tags="${escapeHtml(tags.join(','))}">
  <header class="example-header">
    <div>
      <p class="eyebrow">${escapeHtml(example.code ?? '')} · ${escapeHtml(example.familyLabel)} · ${escapeHtml(languageName)}</p>
      <h2>${escapeHtml(example.title)}</h2>
    </div>
    <div class="result-badges">
      <span class="kind kind-${escapeHtml(result.kind.toLowerCase())}">${escapeHtml(result.kind)}</span>
      <code class="strategy">${escapeHtml(result.strategy)}</code>
      <a class="live-link" href="${escapeHtml(liveHref)}" target="_blank" rel="noopener"
        aria-label="Open ${escapeHtml(example.title)} in the live review UI">Open live UI ↗</a>
    </div>
  </header>
  ${explanationBlock}
  <div class="source-grid">
    ${codePanel('Base', example.base, '', example.language)}
    ${codePanel('Ours', example.ours, 'ours', example.language)}
    ${codePanel('Theirs', example.theirs, 'theirs', example.language)}
  </div>
  ${resultPanel}
  ${renderEvidence(result)}
  ${gitPanel}
  <footer class="example-meta">
    ${tagText ? `<span class="example-tags" title="${escapeHtml(tagTitle)}">tags: ${escapeHtml(tagText)}</span>` : ''}
    <span>Executed against the current resolver</span>
    <span>Contract test: <code>${escapeHtml(example.testFile)}</code> — <cite>${escapeHtml(example.testName)}</cite></span>
  </footer>
</article>`
}

/**
 * The intro page's hero: ONE genuine merge where classic git fails and the resolver fixes it,
 * side by side — the captured `git merge-file` output against the live resolver candidate.
 * Everything in it is catalog data (the example's fixtures, its measured git verdict, its result
 * field); only the framing sentence is prose. The hero deliberately carries none of the cards'
 * chrome — no diff-mode buttons, no language-tagged panels — so the page's pinned catalog counts
 * keep describing the catalog exactly.
 */
export function renderHero(example, result) {
  const gitMerge = example.gitMerge
  const languageName = LANGUAGE_NAMES[example.language] ?? example.language
  const verdict = gitMerge.conflicts === 1
    ? `1 conflict, exit ${gitMerge.exitCode}`
    : `${gitMerge.conflicts} conflicts, exit ${gitMerge.exitCode}`
  return `<section class="intro-demo" id="intro-demo">
  <p class="eyebrow">${escapeHtml(example.code)} · ${escapeHtml(example.familyLabel)} · ${escapeHtml(languageName)}</p>
  <h3>Git fails here. The resolver fixes it.</h3>
  <p class="intro-demo-lede">Both branches added imports, one of them the same import. Classic git
  stops with markers and makes you choose; the trivial Java answer, and what the resolver does,
  is to use both sides' imports and keep a shared import once. Below are this fixture's real
  inputs, the captured <code>git merge-file</code> output, and the live resolver's candidate,
  measured at build time, never hand-written.</p>
  <div class="intro-demo-inputs">
    ${codePanel('Base', example.base)}
    ${codePanel('Ours (branch 1)', example.ours, 'ours')}
    ${codePanel('Theirs (branch 2)', example.theirs, 'theirs')}
  </div>
  <div class="intro-demo-verdicts">
    <section class="code-panel hero-git">
      <h4>Classic git stops with markers: ${escapeHtml(verdict)}</h4>
      <pre><code>${renderGitLines(gitMerge.text)}</code></pre>
    </section>
    <section class="code-panel result-panel hero-fix">
      <h4>merge-syntax: ${escapeHtml(result.kind)} / ${escapeHtml(result.strategy)}</h4>
      <pre><code>${escapeHtml(result.text)}</code></pre>
    </section>
  </div>
  <p class="intro-demo-cta"><a href="#${escapeHtml(example.code)}">Open the full ${escapeHtml(example.code)} card →</a></p>
</section>`
}

const STYLE = `
:root {
  /* Palette borrowed from the inject-examples / jsx6 marketing page: a light neutral ground,
     white cards lifted by a soft shadow, near-black headings, gray body copy, and a golden-amber
     accent standing in for the old blue. Semantic outcome colours stay distinct from the accent. */
  --bg: #f9fafb; --panel: #ffffff; --ink: #111827; --muted: #6b7280;
  --line: #e5e7eb; --auto: #15803d; --suggestion: #b45309;
  --review: #a16207; --manual: #b91c1c; --unsupported: #4b5563;
  --code-bg: #f3f4f6; --accent: #ca8a04; --accent-bright: #eab308;
  --accent-tint: #fdf6e0; --card-shadow: 0 1px 2px rgba(17, 24, 39, .05), 0 10px 30px rgba(17, 24, 39, .07);
}
* { box-sizing: border-box; }
html { color-scheme: light; }
body { margin: 0; background: var(--bg); color: var(--ink);
  font: 16px/1.5 ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif; }
a { color: var(--accent); }
.page { width: min(1180px, calc(100% - 36px)); margin: 0 auto; }
/* The intro page lives behind the top-level "intro" menu item — the headline keeps the
   reference's near-black with the emphatic words in golden amber. */
.intro-page h1 { margin: 0 0 8px; font-size: clamp(2rem, 4vw, 3.2rem); letter-spacing: -.04em; }
.intro-page h1 .accent { color: var(--accent-bright); }
.intro-page > p { max-width: 75ch; color: var(--muted); }
.byline { font: 13px/1.4 ui-monospace, monospace; color: var(--muted); }
button, select { font: inherit; color: inherit; background: var(--panel);
  border: 1px solid var(--line); border-radius: 7px; padding: 5px 10px; }
button { cursor: pointer; }
/* The default-language chooser: one card in one home — the floating icon's popover, on every
   page including the intro. */
.language-preference { border: 1px solid var(--line); border-radius: 14px; padding: 14px;
  background: var(--panel); margin-top: 4px; box-shadow: var(--card-shadow); }
.language-preference label { display: block; font-size: 13px; font-weight: 700; margin-bottom: 5px; }
.language-preference select { width: 100%; }
.language-preference p { margin: 7px 0 0; font-size: 12px; line-height: 1.4; }
.scenario-section { margin: 30px 0 42px; }
.family-header { border-top: 2px solid var(--ink); padding-top: 16px; }
.family-header h2 { margin: 0; font-size: clamp(1.5rem, 2.6vw, 2rem); letter-spacing: -.02em; }
/* The tab row and the content box are ONE folder, not two floating pieces: the row carries the
   shelf rule the tabs sit on, and the selected tab drops a white bottom edge 1px over that rule
   (margin-bottom: -1px, drawn above it) so its white runs straight into the card's white below.
   Unselected tabs keep the grey ground and the line on all four sides. */
.language-tabs { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 14px;
  border-bottom: 1px solid var(--line); position: relative; z-index: 1; }
.language-tab { border-radius: 8px 8px 0 0; border-color: var(--line); background: #f3f4f6;
  padding: 6px 12px; color: var(--muted); font-size: 14px; font-weight: 600; }
.language-tab[aria-selected="true"] { background: var(--panel); color: var(--accent);
  border-color: var(--line) var(--line) var(--panel); box-shadow: inset 0 2px 0 var(--accent);
  margin-bottom: -1px; }
.language-tab:focus-visible { outline: 2px solid #fde68a; outline-offset: 2px; }
.language-panel[hidden] { display: none; }
/* The reference's card language: white, lifted by a soft shadow rather than a hard outline. The
   top corners are square and the top margin zero so the box hangs from the tab row instead of
   floating under it — the tabs' shelf rule is the box's top edge, and the selected tab merges
   into it. */
.example { background: var(--panel); border: 1px solid rgba(17, 24, 39, .05); border-radius: 0 0 16px 16px;
  box-shadow: var(--card-shadow);
  margin: 0 0 16px; padding: clamp(16px, 3vw, 28px); scroll-margin-top: 24px; }
.example-header { display: flex; justify-content: space-between; gap: 18px; align-items: flex-start; }
/* The reference's uppercase eyebrows are the amber accent, not gray. */
.eyebrow { margin: 0 0 5px; color: var(--accent); text-transform: uppercase;
  letter-spacing: .09em; font-size: 12px; font-weight: 700; }
.example h2 { margin: 0; font-size: clamp(1.25rem, 2vw, 1.55rem); }
.result-badges { display: flex; flex-wrap: wrap; gap: 6px; justify-content: flex-end; }
.kind, .strategy { display: inline-block; border-radius: 999px; padding: 3px 9px;
  font: 700 12px/1.6 ui-monospace, monospace; white-space: nowrap; }
.kind { color: white; }
.kind-auto { background: var(--auto); }
.kind-suggestion { background: var(--suggestion); }
.kind-review { background: var(--review); }
.kind-manual { background: var(--manual); }
.kind-unsupported { background: var(--unsupported); }
.strategy { background: var(--code-bg); color: var(--muted); border: 1px solid var(--line); }
.live-link { display: inline-block; border: 1px solid var(--accent); border-radius: 7px;
  padding: 3px 9px; background: var(--panel); color: var(--accent); font: 600 12px/1.6 ui-sans-serif, sans-serif;
  text-decoration: none; white-space: nowrap; }
.live-link:hover, .live-link:focus-visible { background: var(--accent-tint); outline: 2px solid #fde68a; }
.explanation { max-width: 95ch; }
/* The card's two-column story: what the resolver proves, and beside it how classic git fails on
   this shape — without the second column the rule looks pointless, because a one-sided change
   reads as trivial until line numbers collide the addition with a region the other side touched. */
.explanation-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin: 10px 0 12px; }
.explanation-col { border: 1px solid var(--line); border-radius: 12px; background: var(--panel);
  padding: 10px 14px; }
.col-label { margin: 0 0 6px; font: 700 11px/1.4 ui-monospace, monospace; letter-spacing: .06em;
  text-transform: uppercase; color: var(--muted); }
.git-fails-col { border-color: #e4c9c9; background: #fdf7f7; }
.git-fails-col .col-label { color: #9a3838; }
.git-fails { margin: 0; font-size: 13.5px; }
.source-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; }
.code-panel { border: 1px solid var(--line); border-radius: 10px; overflow: hidden; min-width: 0; }
.code-panel h4 { margin: 0; padding: 6px 10px; background: #f9fafb; color: var(--muted);
  font-size: 12px; letter-spacing: .05em; text-transform: uppercase; }
.code-panel pre { margin: 0; padding: 11px 12px; overflow: auto; max-height: 320px;
  background: var(--code-bg); font: 12.5px/1.55 ui-monospace, SFMono-Regular, Consolas, monospace; tab-size: 2; }
.code-panel code { white-space: pre; }
.result-panel { margin-top: 10px; border-color: #a9bd9f; }
.result-panel h4 { background: #e4f0df; }
.no-candidate { border-color: #d8c6a8; }
.no-candidate h4 { background: #f9eedb; }
.no-candidate p { margin: 0; padding: 14px 16px; }
.evidence, .diagnostics { margin-top: 12px; font-size: 13px; }
.evidence summary { cursor: pointer; color: var(--muted); }
.evidence ul, .diagnostics ul { margin: 8px 0 0; padding-left: 24px; }
.diagnostics { border-left: 3px solid var(--unsupported); padding-left: 10px; }
.example-meta { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px 20px;
  margin-top: 14px; padding-top: 10px; border-top: 1px dashed var(--line);
  color: var(--muted); font-size: 12px; }
.example-meta cite { font-style: normal; }
/* microlighter's theme contract: a theme only sets these custom properties, and the
   ::highlight() rules below map the semantic categories microlighter derives from TextMate
   scopes onto them — it never wraps a token in a span, so without these rules the ranges
   exist and nothing shows. Retuned to this page's light palette. */
:root {
  --syntax-background: #f3f4f0; --syntax-foreground: #20211f;
  --syntax-comment: #6a737d; --syntax-keyword: #9a3e00; --syntax-operator: #57606a;
  --syntax-string: #1a7f37; --syntax-constant: #7a5c00; --syntax-function: #315c9b;
  --syntax-type: #0f6d62; --syntax-variable: #8a4b00; --syntax-property: #444a52;
  --syntax-tag: #1a7f37; --syntax-selector: #7c3aed; --syntax-inserted: #1a7f37;
  --syntax-deleted: #b42318;
}
::highlight(comment),
::highlight(quote) { color: var(--syntax-comment); }
::highlight(keyword),
::highlight(storage),
::highlight(at-rule),
::highlight(doctype),
::highlight(important),
::highlight(section) { color: var(--syntax-keyword); }
::highlight(operator),
::highlight(punctuation) { color: var(--syntax-operator); }
::highlight(string),
::highlight(regexp),
::highlight(attribute-value),
::highlight(link),
::highlight(raw) { color: var(--syntax-string); }
::highlight(numeric),
::highlight(boolean),
::highlight(constant),
::highlight(symbol),
::highlight(character-entity),
::highlight(anchor),
::highlight(entity) { color: var(--syntax-constant); }
::highlight(function),
::highlight(decorator),
::highlight(animation) { color: var(--syntax-function); }
::highlight(type),
::highlight(support) { color: var(--syntax-type); }
::highlight(variable),
::highlight(interpolation) { color: var(--syntax-variable); }
::highlight(property),
::highlight(key),
::highlight(attribute-name) { color: var(--syntax-property); }
::highlight(tag) { color: var(--syntax-tag); }
::highlight(selector) { color: var(--syntax-selector); }
::highlight(inserted) { color: var(--syntax-inserted); }
::highlight(deleted) { color: var(--syntax-deleted); }
/* Frameset-style shell, the way the old iframe doc sites were laid out: a full-height navigation
   column flush to the left edge (its own scroll, like a nav frame) and the content column to its
   right. The sidebar is a COLUMN, not a floating rounded card with an inset scrollbar. */
.shell { display: grid; grid-template-columns: 350px minmax(0, 1fr); min-height: 100vh; }
.sidebar { position: sticky; top: 0; height: 100vh; overflow-y: auto;
  border-right: 1px solid var(--line); background: var(--panel); padding: 18px 12px 40px; }
.sidebar-title { margin: 0 6px 12px; font: 700 12px/1.4 ui-sans-serif, sans-serif;
  letter-spacing: .08em; text-transform: uppercase; color: var(--muted); }
/* The top-level "intro" menu item: the page's introduction lives behind it and only there. */
.menu-top { display: block; width: 100%; text-align: left; font-weight: 700; font-size: 13px;
  border: none; background: none; padding: 7px 8px; border-radius: 8px; color: var(--ink);
  margin-bottom: 6px; border-bottom: 1px solid var(--line); border-radius: 0 0 8px 8px; }
.menu-top:hover { background: #f3f4f6; }
.menu-top.active { background: var(--accent-tint); color: var(--accent); }
/* The hamburger and its backdrop exist only on small screens: on desktop the rail is always
   in the grid, so both stay display:none there. */
.menu-burger { display: none; }
.menu-backdrop { display: none; }
.content { min-width: 0; padding: 0 clamp(20px, 4vw, 48px) 48px; }
.menu-group { margin-bottom: 4px; }
/* The outcome group head: a LABEL, not a button. The groups describe what the resolver decided
   about the merges below them; a scenario is reached through its row and nothing else. */
.menu-outcome { display: block; padding: 7px 8px; border-radius: 8px; font-weight: 700;
  font-size: 13px; color: var(--accent); }
.menu-group.active .menu-outcome { background: var(--accent-tint); }
.menu-examples { list-style: none; margin: 2px 0 8px; padding: 0 0 0 4px; }
/* One row per scenario: the case name wraps across the row, its mcc code floating in the
   row's bottom-right corner. The row of the scenario currently shown carries the active tint —
   clicking a menu row highlights the page it opens, not only the group. */
.menu-example { position: relative; display: block; width: 100%; text-align: left; border: none; background: none;
  padding: 5px 8px 19px; border-radius: 7px; font-size: 12.5px; color: var(--ink); }
.menu-example:hover { background: #f3f4f6; }
.menu-example.active { background: var(--accent-tint); }
.menu-example.active .menu-title { color: var(--accent); font-weight: 600; }
/* The title is the row's content: near-black and semi-bold when the row is NOT selected, so the
   eye lands on names first; the active row swaps it to the accent. It wraps across as many lines
   as the name needs — nothing truncates it. */
.menu-title { color: #030712; font-weight: 600; }
/* The mcc code is metadata and recedes further — a lighter grey than the page's muted text — so
   it never competes: it floats in the row's bottom-right corner, clear of the text by the row's
   deeper bottom padding. */
.menu-code { position: absolute; right: 8px; bottom: 3px; font: 500 10.5px/1.5 ui-monospace, monospace;
  color: #9ca3af; }
.detail { min-width: 0; }
.scenario-section[hidden], .intro-page[hidden] { display: none; }
.intro-page { background: var(--panel); border: 1px solid var(--line); border-radius: 16px;
  box-shadow: var(--card-shadow); padding: clamp(16px, 3vw, 28px); margin: 16px 0; }
/* The two columns under the intro title: the origin story beside the mission statement. They
   reuse the cards' two-column language (explanation-grid/col), so the pairing reads the same way
   and stacks on narrow viewports via the shared media rule. */
.intro-col-text { margin: 0; color: var(--muted); }
.intro-col-text + .intro-col-text { margin-top: 8px; }
/* The floating default-language icon and its popover, shown on every page but the intro. */
.float-menu { position: fixed; top: 14px; right: 18px; z-index: 40; width: 38px; height: 38px;
  border-radius: 999px; background: var(--panel); box-shadow: var(--card-shadow);
  font-size: 17px; line-height: 1; padding: 0; }
.float-menu:hover { background: var(--accent-tint); }
.float-popover { position: fixed; top: 60px; right: 18px; z-index: 40; width: 280px; }
.float-popover .language-preference { margin-top: 0; }
/* The measured git failure: the conflict markers tinted so the point of the family reads at a
   glance — blue where our side was dropped into the marker, amber at the separator, green where
   theirs was. */
.git-panel { margin-top: 10px; border-color: #d9a6a6; }
.git-panel h4 { background: #f6e4e4; color: #7a2e2e; }
/* A clean textual merge is not a failure: the neutral tint separates "git stopped here" from
   "git merged silently — check whether it was right". */
.git-panel.git-clean { border-color: var(--line); }
.git-panel.git-clean h4 { background: #f3f4f6; color: var(--muted); }
.git-panel pre { max-height: 260px; }
/* The mode buttons sit IN the verdict title bar — no dedicated row stealing space from the view. */
.git-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;
  gap: 6px 12px; }
.git-title { min-width: 0; }
.git-modes { display: flex; gap: 4px; }
.git-mode { font: 600 11px/1.6 ui-monospace, monospace; padding: 2px 9px; border-radius: 999px;
  color: var(--muted); }
.git-mode[aria-pressed="true"] { background: var(--accent-tint); color: var(--accent);
  border-color: var(--accent); }
.git-panel [data-git-mode][hidden] { display: none; }
.git-view { max-height: 300px; overflow: auto; padding: 6px 0; }
.diff-label { padding: 4px 10px 2px; font: 700 11px/1.6 ui-monospace, monospace; color: var(--ink); }
.diff-hunk { padding: 4px 10px 0; color: var(--muted); font: 11px/1.5 ui-monospace, monospace; }
.diff-line { padding: 0 10px; white-space: pre; font: 12px/1.55 ui-monospace, monospace; }
.diff-add { background: rgba(21, 128, 61, .12); }
.diff-del { background: rgba(185, 28, 28, .10); }
.diff-ctx { color: var(--muted); }
.sbs-head { display: grid; grid-template-columns: 1fr 1fr; gap: 0; padding: 4px 10px 2px;
  font: 700 11px/1.6 ui-monospace, monospace; }
.sbs { display: grid; grid-template-columns: 1fr 1fr; }
.sbs-cell { padding: 0 10px; white-space: pre-wrap; overflow-wrap: anywhere; min-height: 1.5em;
  font: 12px/1.55 ui-monospace, monospace; border-top: 1px solid rgba(17, 24, 39, .04); }
.sbs-empty { background: repeating-linear-gradient(45deg, transparent, transparent 6px,
  rgba(17, 24, 39, .03) 6px, rgba(17, 24, 39, .03) 7px); }
/* The resolver's purpose, stated beside every result. */
.resolver-purpose { margin: 8px 0 0; font-size: 13px; color: var(--muted); max-width: 95ch; }
.resolver-purpose strong { color: var(--ink); }
.git-ours { background: rgba(47, 111, 235, .14); }
.git-sep { background: rgba(154, 103, 0, .16); }
.git-theirs { background: rgba(26, 127, 55, .14); }
.git-note { margin: 8px 10px 0; font-size: 12px; color: var(--muted); }
/* The intro's hero: the project's whole point in one frame — git's genuine failure beside the
   resolver's genuine fix, bordered in the accent so the introduction leads with the proof. */
.intro-demo { margin: 22px 0 26px; border: 1px solid var(--accent); border-radius: 16px;
  background: var(--panel); box-shadow: var(--card-shadow); padding: clamp(14px, 2.5vw, 22px); }
.intro-demo h3 { margin: 2px 0 6px; font-size: clamp(1.3rem, 2.4vw, 1.7rem); letter-spacing: -.03em; }
.intro-demo-lede { max-width: 95ch; color: var(--muted); font-size: 14px; margin: 0 0 14px; }
.intro-demo-inputs { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; }
.intro-demo-verdicts { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 12px; }
.hero-git { border-color: #d9a6a6; }
.hero-git h4 { background: #f6e4e4; color: #7a2e2e; }
.intro-demo-cta { margin: 14px 0 0; font-size: 14px; }
.intro-demo-cta a { font-weight: 600; }
@media (max-width: 820px) {
  .source-grid { grid-template-columns: 1fr; }
  .explanation-grid { grid-template-columns: 1fr; }
  .intro-demo-inputs, .intro-demo-verdicts { grid-template-columns: 1fr; }
  .example-header { flex-direction: column; }
  .result-badges { justify-content: flex-start; }
  .shell { grid-template-columns: 1fr; }
  /* The rail leaves the grid and rides a hamburger: a left drawer over a dimmed backdrop, so
     the page starts at the content instead of a screen of menu. The burger keeps its own strip
     above the content; the drawer slides in and the backdrop closes it. */
  .content { padding-top: 52px; }
  .menu-burger { display: inline-flex; align-items: center; gap: 6px; position: fixed;
    top: 10px; left: 10px; z-index: 30; border: 1px solid var(--line); border-radius: 8px;
    background: var(--panel); color: var(--ink); font: 600 13px/1 ui-sans-serif, sans-serif;
    padding: 9px 12px; box-shadow: var(--card-shadow); cursor: pointer; }
  .sidebar { position: fixed; top: 0; left: 0; bottom: 0; height: auto; width: min(350px, 86vw);
    z-index: 25; border-right: 1px solid var(--line); border-bottom: none;
    transform: translateX(-105%); transition: transform .18s ease;
    box-shadow: 0 10px 30px rgba(17, 24, 39, .18); }
  .sidebar.open { transform: none; }
  .menu-backdrop.open { display: block; position: fixed; inset: 0; z-index: 20;
    background: rgba(17, 24, 39, .35); }
  /* The live review UI is a desktop affordance: its button leaves the card on small screens. */
  .live-link { display: none; }
  .float-popover { left: 18px; width: auto; }
}
`

/** localStorage key for the header's preferred language. */
export const DEFAULT_LANGUAGE_STORAGE_KEY = 'merge-syntax.docs.defaultLanguage'

const SCRIPT = `
const STORAGE_KEY = ${JSON.stringify(DEFAULT_LANGUAGE_STORAGE_KEY)}
const defaultLanguage = document.getElementById('default-language')
const sections = [...document.querySelectorAll('.scenario-section')]
const menuGroups = [...document.querySelectorAll('.menu-group')]
const menuRows = [...document.querySelectorAll('.menu-example')]
const introPage = document.getElementById('intro-page-view')
const menuIntroPage = document.getElementById('menu-intro-page')
const floatMenu = document.getElementById('float-menu')
const floatPopover = document.getElementById('float-popover')

function activate(section, language) {
  const tabs = [...section.querySelectorAll('[data-language-tab]')]
  if (!tabs.length) return
  const wanted = tabs.some((tab) => tab.dataset.languageTab === language)
    ? language
    : tabs[0].dataset.languageTab
  for (const tab of tabs) {
    const selected = tab.dataset.languageTab === wanted
    tab.setAttribute('aria-selected', String(selected))
    tab.tabIndex = selected ? 0 : -1
  }
  for (const panel of section.querySelectorAll('[data-language-panel]')) {
    panel.hidden = panel.dataset.languagePanel !== wanted
  }
  section.dataset.activeLanguage = wanted
}

function applyDefault(language) {
  for (const section of sections) activate(section, language)
}

function markActiveGroup(outcome) {
  for (const group of menuGroups) group.classList.toggle('active', group.dataset.outcome === outcome)
}

// The row of the scenario currently shown carries the highlight too: clicking a menu row marks
// the page it opens, not only its group. Any view that is not a scenario clears the row mark.
function markActiveRow(code) {
  for (const row of menuRows) row.classList.toggle('active', row.dataset.code === code)
}

// One scenario — one mcc code — shows at a time, chosen from the left menu: exactly one scenario
// section is visible, so the right pane shows ONLY that merge, with a tab per language variant.
function selectScenario(code, options = {}) {
  for (const section of sections) section.hidden = section.dataset.code !== code
  introPage.hidden = true
  menuIntroPage.classList.remove('active')
  const section = sections.find((candidate) => candidate.dataset.code === code)
  if (!section) return
  markActiveGroup(section.dataset.outcome)
  markActiveRow(code)
  // The address bar carries the shown scenario: an explicit click writes #mccXXXX (the language
  // tab appends /<language>), so any row can be linked and a case being worked on opens straight
  // to it. Callers that were FOLLOWING a hash (initial load, an incoming link) pass hash: false
  // and never rewrite it.
  if (options.hash !== false) {
    var scenarioHash = '#' + code + (options.language ? '/' + options.language : '')
    try {
      history.pushState(null, '', scenarioHash)
    } catch {
      location.hash = scenarioHash.slice(1)
    }
  }
  if (options.language) activate(section, options.language)
  if (options.scrollTo) {
    const card = document.getElementById(options.scrollTo)
    if (card) card.scrollIntoView({ block: 'start' })
  }
}

// The top-level "intro" menu item: the page's own introduction — what the gallery is and how to
// read it — lives HERE and only here, never above the examples.
function showIntroPage(options = {}) {
  for (const section of sections) section.hidden = true
  introPage.hidden = false
  floatPopover.hidden = true
  floatMenu.setAttribute('aria-expanded', 'false')
  menuIntroPage.classList.add('active')
  markActiveGroup('')
  markActiveRow('')
  writeViewHash('#intro', options)
}

// Every view the menu opens carries a hash of its own, so any page on the gallery is a link:
// #mccXXXX[/lang] names a scenario, #intro the introduction. The writes go through here;
// callers that were FOLLOWING a hash pass hash: false and never rewrite it.
function writeViewHash(hash, options) {
  if (options.hash === false) return
  try {
    history.pushState(null, '', hash)
  } catch {
    location.hash = hash.slice(1)
  }
}

// Hash navigation home: the live review UI's "← docs" back link lands here at #<example-id>, so
// select that example's scenario, activate its language tab (its card may sit in a hidden panel)
// and scroll to the card. "Come back to the main page" then returns the reader to the exact
// example they were reviewing, not the gallery top. A hash that matches no card is ignored, and
// the function says so: it returns whether it revealed anything, so a load with no usable hash
// can fall through to the introduction instead.
function revealHash() {
  const id = decodeURIComponent(location.hash.slice(1))
  if (!id) return false
  const card = document.getElementById(id)
  if (!card || !card.classList.contains('example')) return false
  const section = card.closest('.scenario-section')
  if (!section) return false
  selectScenario(section.dataset.code, { language: card.dataset.language, scrollTo: id, hash: false })
  return true
}

// The hash readers: an edited address, a shared link, back and forward all land on the view the
// hash names — a scenario or the introduction — without rewriting it.
function scenarioFromHash() {
  const match = /^#(mcc\\d{4})(?:\\/([a-z]+))?$/.exec(location.hash)
  return match ? { code: match[1], language: match[2] ?? '' } : null
}
// The non-scenario view hash: the introduction. Anything else the address bar can name is a
// scenario (#mccXXXX) or an example id (the live UI's back link); an unrecognized hash is
// ignored rather than showing an empty page.
function viewFromHash() {
  return location.hash === '#intro' ? { kind: 'intro' } : null
}
function followHash() {
  setMenuOpen(false)
  const scenario = scenarioFromHash()
  if (scenario) return selectScenario(scenario.code, { language: scenario.language, hash: false })
  if (viewFromHash()) return showIntroPage({ hash: false })
  return revealHash()
}
window.addEventListener('hashchange', followHash)
window.addEventListener('popstate', followHash)

// The mobile menu: on small screens the rail rides a hamburger — a drawer over a dimmed
// backdrop — and closes itself once the reader has picked, so a phone lands on the card it
// chose. On desktop the same calls are no-ops: the drawer classes mean nothing there.
const burger = document.getElementById('menu-burger')
const menuBackdrop = document.getElementById('menu-backdrop')
const menuRail = document.getElementById('site-menu')
function setMenuOpen(open) {
  menuRail.classList.toggle('open', open)
  menuBackdrop.classList.toggle('open', open)
  burger.setAttribute('aria-expanded', String(open))
}
burger.addEventListener('click', () => setMenuOpen(!menuRail.classList.contains('open')))
menuBackdrop.addEventListener('click', () => setMenuOpen(false))
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') setMenuOpen(false)
})

// The left menu wires to the scenario selection: one row per mcc code picks its scenario and
// scrolls to its card, and closes the mobile drawer on the way. The outcome group heads are
// labels, not links — a scenario has exactly one menu link on the page, so no merge is
// reachable through two places.
for (const group of menuGroups) {
  for (const row of group.querySelectorAll('.menu-example')) {
    row.addEventListener('click', () => {
      selectScenario(row.dataset.code, { scrollTo: row.dataset.target })
      setMenuOpen(false)
    })
  }
}

// The top-level intro item and the floating default-language icon: the icon opens its popover
// with the chooser — the same home on every page, the intro included — and any selection
// closes it.
menuIntroPage.addEventListener('click', () => {
  showIntroPage()
  setMenuOpen(false)
})
floatMenu.addEventListener('click', () => {
  const open = floatPopover.hidden
  floatPopover.hidden = !open
  floatMenu.setAttribute('aria-expanded', String(open))
})
document.addEventListener('click', (event) => {
  if (floatPopover.hidden) return
  if (!floatPopover.contains(event.target) && !floatMenu.contains(event.target)) {
    floatPopover.hidden = true
    floatMenu.setAttribute('aria-expanded', 'false')
  }
})

// The git merge view's diff modes: the choice is remembered (saved like the language preference)
// and applied to EVERY panel the moment it changes — moving through examples keeps the view the
// reader picked, markers, unified or side-by-side.
const GIT_MODE_KEY = 'merge-syntax.docs.gitMode'
const gitPanels = [...document.querySelectorAll('.git-panel')]
function setGitMode(mode, persist) {
  for (const panel of gitPanels) {
    for (const button of panel.querySelectorAll('.git-mode')) {
      button.setAttribute('aria-pressed', String(button.dataset.mode === mode))
    }
    for (const view of panel.querySelectorAll('[data-git-mode]')) {
      view.hidden = view.dataset.gitMode !== mode
    }
  }
  if (persist) {
    try {
      localStorage.setItem(GIT_MODE_KEY, mode)
    } catch {
      // The choice still applies for this page even when storage is denied.
    }
  }
}
for (const panel of gitPanels) {
  for (const button of panel.querySelectorAll('.git-mode')) {
    button.addEventListener('click', () => setGitMode(button.dataset.mode, true))
  }
}
let savedGitMode = ''
try {
  savedGitMode = localStorage.getItem(GIT_MODE_KEY) || ''
} catch {
  // localStorage can be unavailable for a file:// document; the default still works.
}
setGitMode(gitPanels.some((panel) => [...panel.querySelectorAll('.git-mode')]
  .some((button) => button.dataset.mode === savedGitMode)) ? savedGitMode : 'side-by-side', false)

for (const section of sections) {
  const tabs = [...section.querySelectorAll('[data-language-tab]')]
  // A language tab also refines the hash (#mccXXXX/<language>), replaceState-style: switching
  // tabs must not pile history entries, but the address then names exactly the variant shown.
  const rememberTab = (language) => {
    var tabHash = '#' + section.dataset.code + '/' + language
    try {
      history.replaceState(null, '', tabHash)
    } catch {
      // file:// or a sandboxed document may refuse it; the tab still activates.
    }
  }
  tabs.forEach((tab, index) => {
    tab.addEventListener('click', () => {
      activate(section, tab.dataset.languageTab)
      rememberTab(tab.dataset.languageTab)
    })
    tab.addEventListener('keydown', (event) => {
      let next = -1
      if (event.key === 'ArrowRight') next = (index + 1) % tabs.length
      else if (event.key === 'ArrowLeft') next = (index - 1 + tabs.length) % tabs.length
      else if (event.key === 'Home') next = 0
      else if (event.key === 'End') next = tabs.length - 1
      if (next < 0) return
      event.preventDefault()
      tabs[next].focus()
      activate(section, tabs[next].dataset.languageTab)
      rememberTab(tabs[next].dataset.languageTab)
    })
  })
}

let saved = ''
try {
  saved = localStorage.getItem(STORAGE_KEY) || ''
} catch {
  // localStorage can be unavailable for a file:// document; the default still works.
}
if (saved && [...defaultLanguage.options].some((option) => option.value === saved)) {
  defaultLanguage.value = saved
}
applyDefault(defaultLanguage.value)
// Land on the introduction: nothing is remembered between loads, so a load without a hash the
// reader did not leave themselves shows the intro, every time. An incoming hash still wins: an
// mcc hash selects its scenario, #intro opens the introduction, an example-id hash (the live
// UI's back link) reveals its card. None of these rewrites the hash.
if (scenarioFromHash()) followHash()
else if (viewFromHash()) followHash()
else if (!revealHash()) showIntroPage({ hash: false })

defaultLanguage.addEventListener('change', () => {
  const language = defaultLanguage.value
  try {
    if (language) localStorage.setItem(STORAGE_KEY, language)
    else localStorage.removeItem(STORAGE_KEY)
  } catch {
    // Keep the selection usable for this page even when storage is denied.
  }
  applyDefault(language)
})
`

/**
 * The menu's groups: what the resolver DECIDED about the merge, in the order a reader cares.
 * Family names and merge-shape tags describe a merge; they are not menu groups (the ask of
 * 2026-12-29) — the tags ride the card footer, the menu groups by outcome. A scenario lands in
 * the group of its leading variant's kind (the language its tabs open on), so one merge never
 * appears under two outcomes and every mcc code has exactly one menu link.
 */
const OUTCOME_GROUPS = [
  {
    key: 'auto',
    label: 'Auto-merged',
    kinds: ['AUTO'],
    hint: 'The resolver proves the merge from the syntax tree and applies it.',
  },
  {
    key: 'suggestion',
    label: 'Suggested merge',
    kinds: ['SUGGESTION'],
    hint: 'The resolver proposes a candidate merge; a human accepts it.',
  },
  {
    key: 'human',
    label: 'Left to a human',
    kinds: ['REVIEW', 'MANUAL', 'UNSUPPORTED'],
    hint: 'No compiler-free rule claims these; the resolver reports and stops.',
  },
]
const OUTCOME_BY_KIND = new Map(
  OUTCOME_GROUPS.flatMap((group) => group.kinds.map((kind) => [kind, group.key])))

/**
 * How classic git fails on each strategy's shape — the second column of every card. Without it
 * the reader cannot see why the rule exists: a one-sided change looks trivial, yet in a real
 * merge the insertion's LINE POSITION collides with a region the other branch touched, and
 * git's line-based reader cannot express "one side simply added content next to code our side
 * left alone". Each narrative names the line-based failure and the structural answer to it.
 */
const GIT_FAILS = {
  FORMATTING_EQUIVALENT: 'Git merges lines, not meaning. A reformat rewrites nearly every line of '
    + 'a region, so the other side\'s semantic edit lands inside a region git reads as changed on '
    + 'both sides — the whole region is flagged, and finding the real edit means re-reading the '
    + 'reformat. The rule recognises the formatting-only side (same tokens, different layout) and '
    + 'preserves the semantic change instead.',
  INCOMING_ON_FORMATTING_ONLY: 'One side reformatted, the other changed meaning: git sees both '
    + 'sides touching the same lines and flags the region — or, worse, takes the reformat silently '
    + 'and drops the semantic change, because a textual merge has no notion of meaning. The rule '
    + 'keeps the meaning and lets the reformat go.',
  FORMATTING_PRESERVING_ADDITION: 'The incoming addition sits at a line position inside a region '
    + 'the local side reformatted: the added member\'s context lines have moved, so the three-way '
    + 'diff aligns the addition into the reformat\'s hunk — flagged, or placed against stale '
    + 'context. The rule applies the addition on top of the reformat without losing either intent.',
  ADDITIVE_DECLARATIONS: 'Both branches append members near the same anchor — the end of the '
    + 'class, say — so git fuses two insertions into one region and flags it, even though the '
    + 'added declarations are disjoint and the union is unambiguous. A line-based reader cannot '
    + 'see disjointness; the structural one composes them.',
  ONE_SIDED_INSERTION: 'Git places an insertion by line number, not by member. A branch that '
    + 'inserts a new method positions it at a line number — and when that position falls inside a '
    + 'region the other branch also touched, or shifts an existing method\'s lines so both sides\' '
    + 'diffs overlap, the merge flags the region as if both branches changed it: the insertion '
    + 'fuses with the nearby touch, and diff3 can leave an empty side inside the block — part of '
    + 'the code our side never changed at all. Git has no notion of members, so "one side simply '
    + 'added a method next to code our side left alone" is unreadable to it, and the reader stops '
    + 'at "both sides differ here". The structural reader strips the lines the two sides share, '
    + 'proves the untouched side removed nothing and the remainder is exactly one complete '
    + 'declaration, and applies the union — no compiler.',
  STATEMENT_INSERTION: 'A statement inserted into a body the other side left alone still lands at '
    + 'a line position: if that position sits inside a region the other branch\'s diff touched, or '
    + 'between lines that moved, git flags the body as a both-sides change. One side contributed '
    + 'nothing semantically, and a line-based reader cannot say so.',
  NEW_CONTAINER_UNION: 'Both branches extend the same implements clause or container declaration, '
    + 'each adding a name: the clause differs on both sides, git flags the declaration, and '
    + 'picking one side silently drops the other\'s names. The union keeps branch 1\'s order and '
    + 'adds only what branch 2 contributes.',
  ENUM_CONSTANT_UNION: 'Both branches add constants to the same enum: the list\'s tail is one '
    + 'region on both sides, so git flags it, and keeping one side\'s list silently drops the '
    + 'other side\'s constants. The Java and J# shape sharpens it - the `;` terminator rides the '
    + 'last entry, so every addition rewrites the line carrying it, and a single-line definition '
    + 'puts every addition on that same line. The added names are disjoint, so the union is '
    + 'unambiguous; a line-based reader cannot see disjointness, and the structural one composes '
    + 'them - branch 1\'s order, then branch 2\'s additions, each name once.',
  KEYED_ENTRY_MERGE: 'Two entries added to the same map at the same position: git sees differing '
    + 'lines on both sides and flags the region — position, not key, is what it compares. The '
    + 'entries\' keys are disjoint, so they compose; the rule merges by key rather than by line '
    + 'position.',
  GRAMMAR_FIELD_MERGE: 'A field\'s return type edited on one side and its parameters on the other: '
    + 'line-wise, two conflicting edits to the same declaration. Read as one unit — type plus '
    + 'parameters — the field is simply evolving on two axes, not conflicting.',
  DOCUMENTATION_ATTACHMENT: 'A doc comment is a separate region from the code it documents: when '
    + 'the code moves or changes, git detaches the doc from its unit, flags doc and code as '
    + 'separate conflicts, or — clean textually — leaves a doc describing the old code. The rule '
    + 'attaches each doc edit to the unit it documents.',
  IMPORT_SET_RECONCILIATION: 'Both branches add imports at the top of the file: the same line '
    + 'region, flagged as a both-sides change — and keeping one side\'s list silently drops the '
    + 'other\'s imports, a compile error waiting downstream. The rule reconciles by unioning the '
    + 'sets.',
  NO_COMPILER_FREE_RULE: 'The boundary, not a win: git fails on this shape (the panel below '
    + 'measures it), and no structural rule can prove an answer without a compiler or a type '
    + 'model — so the resolver refuses rather than guesses. A plausible-looking automatic merge '
    + 'carrying a semantic error is worse than a marked conflict.',
  PARSE_ERROR: 'Git does not parse either — it merges lines blindly, so malformed input merges '
    + 'into more malformed text without a word. The resolver reports the parse failure as data '
    + 'instead: no rule runs on text it cannot read.',
}

/**
 * Render the complete self-contained gallery. `examples` and their matching `results`
 * must be supplied by the caller; this function never calls a resolver itself.
 */
export function renderDocsPage(examples, results) {
  const languages = [...new Set(examples.map((example) => example.language))]
  const languageOptions = languages.map((language) =>
    `<option value="${escapeHtml(language)}">${escapeHtml(LANGUAGE_NAMES[language] ?? language)}</option>`).join('')
  // One entry per merge scenario: the language variants of one merge are tabs of that one
  // entry, not rows of their own.
  const scenarios = new Map()
  for (const example of examples) {
    const scenario = mergeScenarioKey(example)
    if (!scenarios.has(scenario)) {
      scenarios.set(scenario, { code: example.code, variants: [] })
    }
    scenarios.get(scenario).variants.push(example)
  }
  const indexById = new Map(examples.map((example, index) => [example.id, index]))
  // The menu groups by OUTCOME (OUTCOME_GROUPS): what the resolver decided, in the order a
  // reader cares. Catalog order holds within each group.
  const scenariosByOutcome = new Map(OUTCOME_GROUPS.map((group) => [group.key, []]))
  for (const [scenario, entry] of scenarios) {
    const outcome = OUTCOME_BY_KIND.get(entry.variants[0].expectedKind) ?? 'human'
    scenariosByOutcome.get(outcome).push([scenario, entry])
  }
  // The menu row's label: the full title for a single-language merge; for a multi-language one the
  // title with its trailing language name stripped, because the right pane's tabs name the language
  // per variant and the row must read as the merge, not one spelling of it.
  const rowLabel = (entry) => {
    const example = entry.variants[0]
    if (entry.variants.length === 1) return example.title
    const name = LANGUAGE_NAMES[example.language] ?? example.language
    const suffix = ` ${name}`
    return example.title.endsWith(suffix) && example.title.length > suffix.length
      ? example.title.slice(0, -suffix.length)
      : example.title
  }
  // The intro's hero demo: the import merge that started the tool — both branches add imports,
  // one of them the same; classic git stops with markers, the resolver keeps both sides and the
  // shared import once. The lede below tells that story, so the hero is exactly mcc0017 or
  // nothing. Still pure catalog data: the fixtures, the captured git output and the candidate
  // are all measured at build time.
  const heroResultFor = (example) => results[indexById.get(example.id)] ?? null
  const heroExample = examples.find(
    (example) => example.code === 'mcc0017'
      && example.gitMerge?.conflicted && heroResultFor(example)?.text)
  const hero = heroExample ? renderHero(heroExample, heroResultFor(heroExample)) : ''
  // The left menu rail: one group per outcome — a label head and ONE row per mcc code: the case
  // name wraps across the row, its code floating in the bottom-right corner. No family heads, no
  // why links, no language badges: every scenario has exactly one menu link on the page.
  const menu = OUTCOME_GROUPS.map((group) => {
    const rows = (scenariosByOutcome.get(group.key) ?? []).map(([scenario, entry]) => {
      return `<li><button type="button" class="menu-example" data-code="${escapeHtml(entry.code)}"
            data-outcome="${escapeHtml(group.key)}" data-target="${escapeHtml(entry.variants[0].id)}">
            <span class="menu-title">${escapeHtml(rowLabel(entry))}</span>
            <span class="menu-code">${escapeHtml(entry.code)}</span></button></li>`
    })
    return `<div class="menu-group" data-outcome="${escapeHtml(group.key)}">
      <span class="menu-outcome" title="${escapeHtml(group.hint)}">${escapeHtml(group.label)}</span>
      <ul class="menu-examples">${rows.join('')}</ul>
    </div>`
  }).join('\n')
  // The right pane: ONE section per mcc code, in menu order (outcome groups, catalog order
  // within), showing only that merge — its language tabs and one card per variant. Hidden until
  // its menu row picks it.
  let firstScenario = true
  const sections = OUTCOME_GROUPS.flatMap((group) =>
    (scenariosByOutcome.get(group.key) ?? []).map(([scenario, entry]) => {
      const code = entry.code
      const tabs = entry.variants.map((example, index) => {
        const key = `${code}-${example.language}`
        return `<button type="button" class="language-tab" role="tab" id="tab-${escapeHtml(key)}"
          aria-controls="panel-${escapeHtml(key)}" aria-selected="${index === 0}"
          tabindex="${index === 0 ? 0 : -1}" data-language-tab="${escapeHtml(example.language)}">${
          escapeHtml(LANGUAGE_NAMES[example.language] ?? example.language)}</button>`
      }).join('\n        ')
      const panels = entry.variants.map((example, index) => {
        const key = `${code}-${example.language}`
        const card = renderExample(example, results[indexById.get(example.id)])
        return `<div class="language-panel" role="tabpanel" id="panel-${escapeHtml(key)}"
          aria-labelledby="tab-${escapeHtml(key)}" data-language-panel="${escapeHtml(example.language)}"${
          index === 0 ? '' : ' hidden'}>
${card}
</div>`
      }).join('\n')
      const hidden = firstScenario ? '' : ' hidden'
      firstScenario = false
      return `<section class="scenario-section"${hidden} id="scenario-${escapeHtml(code)}" data-code="${escapeHtml(code)}" data-outcome="${escapeHtml(group.key)}"
  aria-labelledby="scenario-${escapeHtml(code)}-title">
  <header class="family-header">
    <p class="eyebrow">${escapeHtml(code)} · ${escapeHtml(entry.variants[0].familyLabel)}</p>
    <h2 id="scenario-${escapeHtml(code)}-title">${escapeHtml(entry.variants[0].title)}</h2>
  </header>
  <div class="language-tabs" role="tablist" aria-label="${escapeHtml(code)} examples by language">
        ${tabs}
  </div>
  ${panels}
</section>`
    })).join('\n')
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>merge-syntax — generated resolver examples</title>
  <style>${STYLE}</style>
</head>
<body>
<button type="button" class="menu-burger" id="menu-burger" aria-controls="site-menu" aria-expanded="false">☰ menu</button>
<div class="menu-backdrop" id="menu-backdrop"></div>
<div class="shell">
  <nav class="sidebar" id="site-menu" aria-label="Merge outcomes and examples">
    <p class="sidebar-title">merge-syntax examples</p>
    <button type="button" class="menu-top" id="menu-intro-page">intro</button>
${menu}
  </nav>
  <div class="content">
    <main class="detail">
${sections}
<section class="intro-page" hidden id="intro-page-view">
  <p class="eyebrow">merge-syntax / generated documentation</p>
  <h1>Going beyond git merge and simple text: <span class="accent">structure</span> resolves more.</h1>
  <div class="explanation-grid intro-cols">
    <div class="explanation-col">
      <p class="col-label">Why this exists</p>
      <p class="intro-col-text">This tool started out of frustration. Adding imports on both sides of a merge made git
      conflict, even though the Java answer is trivial: just use both imports, and when both sides
      added the same import, keep it once. Classic git merges simple text, line by line, and stops
      at the first disagreement; going beyond git merge and simple text, this resolver reads the
      syntax tree, so changes that do not actually touch each other compose instead of colliding.</p>
    </div>
    <div class="explanation-col">
      <p class="col-label">Where the effort goes</p>
      <p class="intro-col-text">The main effort pushes structural resolution to its limit, using only the syntax
      parser: no compiler and no type model, just the tree of the code. Only after that limit is
      reached does the work step further and consult a compiler too, and that step exists today
      for Java alone, in the compiler-backed add-on module.</p>
      <p class="intro-col-text">AI assistance for the resolution is only last resort, as goal is to expand number
      of cases where git merge fails, but this tool resolves or helps resolve. AI can be used to produce synthetic 
      script-resolvable conflicts based on real code from this tool itself if example is seen as solvable but not 
      handled yet, so such shared example can serve testing and discussion without giving out private code.</p>
    </div>
  </div>
  ${hero}
  <p>Each card is generated by running the current compiler-free resolver against the
  same input fixture used by its contract test. The outcome badge, strategy, explanation,
  evidence, and candidate text below are actual result fields, not hand-written claims.</p>
  <p>The left menu lists one entry per merge scenario, its mcc code floating in the row's
  bottom-right corner, grouped by what the resolver decided: Auto-merged where the merge is
  proven, Suggested merge where a
  candidate awaits a human, and Left to a human where no rule claims it. Picking an entry shows
  only that merge on the right, with a tab per language it exists in. The default-language
  setting lives behind the floating ⚙ icon on every page, saved in this browser with
  <code>localStorage</code>.</p>
  <p>Every card also has an <strong>Open live UI</strong> button. It opens that exact example in
  the real review app's jsx6 three-pane interface, in an explicitly read-only example mode so
  nothing can be accepted or exported as a Java add-on decision.</p>
  <p class="byline">${examples.length} executed examples · ${scenarios.size} merge scenarios · ${OUTCOME_GROUPS.length} outcome groups · ${languages.length} languages · regenerated by <code>bun run docs:build</code></p>
</section>
    </main>
  </div>
</div>
<button type="button" class="float-menu" id="float-menu" aria-label="Default language"
  aria-expanded="false" title="Default language">⚙</button>
<div class="float-popover" id="float-popover" hidden>
  <div class="float-slot" id="float-slot">
    <div class="language-preference" id="language-preference">
      <label for="default-language">Default language</label>
      <select id="default-language">
        <option value="">First available</option>${languageOptions}
      </select>
      <p>Applied to every scenario when this page opens. Saved in this browser with
      <code>localStorage</code>.</p>
    </div>
  </div>
</div>
<script>${SCRIPT}</script>
<script>${microlighterSource()}</script>
<script>${microlighterGrammarSource()}</script>
<script>${HIGHLIGHT}</script>
</body>
</html>
`
}
