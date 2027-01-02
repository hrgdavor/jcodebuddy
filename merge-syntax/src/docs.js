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

/**
 * The resolution levels: what the resolver DECIDED about a merge, each level standing for by a
 * coloured dot icon. A case reaches several levels - its variants and language variants decide
 * differently (the same import merge automerges in Java and stays manual in Python, where
 * ordering is part of the meaning) - so the gallery shows every icon a case allows, on its menu
 * row and its section header, while each card shows its own. Exported so the review GUI speaks
 * the same vocabulary instead of inventing a second one.
 */
export const RESOLUTION_LEVELS = [
  { kind: 'AUTO', label: 'Auto-merged', color: 'var(--auto)', hint: 'The resolver proves the merge from the syntax tree.' },
  { kind: 'SUGGESTION', label: 'Suggested', color: 'var(--suggestion)', hint: 'A candidate merge is proposed; a human accepts it.' },
  { kind: 'REVIEW', label: 'Review', color: 'var(--review)', hint: 'The resolver asks for a reviewer\'s eyes on it.' },
  { kind: 'MANUAL', label: 'Left to a human', color: 'var(--manual)', hint: 'No compiler-free rule claims it; a human resolves it.' },
  { kind: 'UNSUPPORTED', label: 'Unsupported', color: 'var(--unsupported)', hint: 'The engine does not support this shape.' },
]

/**
 * The language logos' glyph fallback: one glyph per language, used when the icon tree
 * (src/icons/language-icons, inlined below) carries no svg for a language. The primary mark is
 * the inlined svg - the collapsed selector, the list and the ask dialog all carry it - and the
 * glyph is the stated fallback, not the design: build-docs.js reports a missing mark rather
 * than letting one pass in silence.
 */
export const LANGUAGE_LOGOS = {
  java: '☕',
  javascript: '🟨',
  typescript: '🟦',
  python: '🐍',
  csharp: '🟣',
  c3: '🅲',
  zig: '⚡',
  jsharp: '🟧',
}

/**
 * The language marks the icon tree carries: src/icons/language-icons/<language>.svg, inlined at
 * build time so the page stays self-contained. The glyphs above are the fallback for a language
 * the tree carries no mark for - which build-docs.js reports rather than hides.
 */
const LANGUAGE_ICON_DIR = join(dirname(fileURLToPath(import.meta.url)), 'icons', 'language-icons')

/** The inlined SVG mark for one language, or '' when the tree carries none for it. */
export function languageIconSvg(language) {
  try {
    const svg = readFileSync(join(LANGUAGE_ICON_DIR, `${language}.svg`), 'utf8').trim()
    return svg.length > 0 ? svg : ''
  } catch {
    return ''
  }
}

/** Languages the icon tree carries no mark for: the gallery falls back to a glyph for them. */
export function missingLanguageIcons(languages) {
  return languages.filter((language) => !languageIconSvg(language))
}

/** The logo markup for one language: its inlined mark, or the glyph fallback. */
function languageLogoMarkup(language) {
  const svg = languageIconSvg(language)
  return svg
    ? `<span class="language-logo">${svg}</span>`
    : `<span class="language-logo language-glyph">${LANGUAGE_LOGOS[language] ?? ''}</span>`
}

const LEVEL_BY_KIND = new Map(RESOLUTION_LEVELS.map((level) => [level.kind, level]))

/** The home item's icon: a house silhouette, inlined like the language marks. */
const HOME_ICON_SVG = '<svg viewBox="0 0 24 24"><path d="M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z"/></svg>'

/** One resolution level's coloured dot: the hover title states what the level means. The menu
 *  rows pass the languages that reach it, so the scope can narrow a row's dots to its language. */
function levelIcon(kind, langs) {
  const level = LEVEL_BY_KIND.get(kind)
  if (!level) return ''
  return `<span class="level-icon"`
    + `${langs && langs.length ? ` data-langs="${escapeHtml(langs.join(','))}"` : ''}`
    + ` style="background: ${level.color}"`
    + ` title="${escapeHtml(`${level.label}: ${level.hint}`)}"`
    + ` aria-label="${escapeHtml(level.label)}" role="img"></span>`
}

/** Every icon a set of kinds allows, in level order, each shown once. */
function levelRow(kinds) {
  const present = RESOLUTION_LEVELS.filter((level) => kinds.includes(level.kind))
  return `<span class="level-row">${present.map((level) => levelIcon(level.kind)).join('')}</span>`
}

/** The menu row's dots: every level the case reaches in ANY language, each dot carrying the
 *  languages that reach it, so the chosen language narrows the row to the levels its own
 *  variants decide - a single-language test shows a single dot, not the whole scenario's union. */
function menuLevelRow(variants) {
  const kindsByLang = new Map()
  for (const example of variants) {
    const kinds = kindsByLang.get(example.language) ?? new Set()
    kinds.add(example.expectedKind)
    kindsByLang.set(example.language, kinds)
  }
  const present = RESOLUTION_LEVELS
    .filter((level) => variants.some((example) => example.expectedKind === level.kind))
  return `<span class="menu-levels">${present.map((level) => {
    const langs = [...kindsByLang.entries()]
      .filter(([, kinds]) => kinds.has(level.kind))
      .map(([language]) => language)
    return levelIcon(level.kind, langs)
  }).join('')}</span>`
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
  // A variant card names itself: the case carries several merge shapes under one scenario code,
  // and the badge is what tells the reader which shape this card is.
  const variantBadge = example.variant
    ? `<p class="variant-line"><span class="variant-badge" title="A variant of this case: the same scenario code, a different merge shape">variant · ${escapeHtml(example.variantLabel ?? example.variant)}</span></p>`
    : ''
  return `<article class="example" id="${escapeHtml(example.id)}"
  data-family="${escapeHtml(example.family)}" data-language="${escapeHtml(example.language)}"
  data-code="${escapeHtml(example.code ?? '')}" data-variant="${escapeHtml(example.variant ?? '')}" data-tags="${escapeHtml(tags.join(','))}">
  <header class="example-header">
    <div>
      <p class="eyebrow">${escapeHtml(example.code ?? '')} · ${escapeHtml(example.familyLabel)} · ${escapeHtml(languageName)}</p>
      <h2>${escapeHtml(example.title)}</h2>
      ${variantBadge}
    </div>
    <div class="result-badges">
      ${levelRow([result.kind])}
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
     accent standing in for the old blue. The outcome hues are separated by hue AND by lightness,
     not by hue alone: at dot size two warm hues at equal lightness read as one mark (the old
     orange suggestion sat beside the red manual at the same lightness, 26 degrees of hue apart),
     so the warm band holds a single bright yellow and suggestion takes blue - green, blue,
     yellow, red, grey, every neighbouring pair apart on both axes. */
  --bg: #f9fafb; --panel: #ffffff; --ink: #111827; --muted: #6b7280;
  --line: #e5e7eb; --auto: #15803d; --suggestion: #2563eb;
  --review: #eab308; --manual: #b91c1c; --unsupported: #4b5563;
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
/* The language selector at the menu top: it narrows the WHOLE gallery to one language - rows,
   the icons they carry, and the tabs inside every case. There is no label above it: the
   selection and its name ARE the label now, larger to take the space the label had. */
.menu-language { position: relative; margin: 0 6px 12px; }
/* The language control is a custom dropdown, not a native select element: it cannot render
   an image inside its options or in its collapsed face. The button shows the chosen language's
   mark and name; the list below carries the mark beside every name. */
.language-select { display: flex; align-items: center; gap: 10px; width: 100%; text-align: left;
  border: 1px solid var(--line); border-radius: 10px; background: var(--panel); color: var(--ink);
  padding: 11px 12px; font-weight: 700; font-size: 15px; }
.language-select .language-logo svg { width: 18px; height: 18px; }
.language-select:hover { background: #f3f4f6; }
.language-current { flex: 1; }
.language-caret { color: var(--muted); font-size: 11px; }
/* The list carries every language at full height: no scrollbar, ever - eight rows fit the
   selector's face stack without one. */
.language-list { position: absolute; left: 0; right: 0; top: calc(100% + 4px); z-index: 30;
  background: var(--panel); border: 1px solid var(--line); border-radius: 10px;
  box-shadow: var(--card-shadow); padding: 4px; }
.language-list[hidden] { display: none; }
/* The popover rows carry the button face's style and size - same mark size, same weight, same
   padding - so the list reads as a stack of the selector's own face. */
.language-list button, .row-languages button { display: flex; align-items: center; gap: 10px; width: 100%; text-align: left;
  border: none; background: none; border-radius: 7px; padding: 11px 12px; font-weight: 700;
  font-size: 15px; color: var(--ink); }
.language-list .language-logo svg, .row-languages .language-logo svg { width: 18px; height: 18px; }
.language-list button:hover, .language-list button[aria-selected="true"],
.row-languages button:hover { background: var(--accent-tint); }
/* The shown scenario narrows the list too: a language with no case for it recedes to gray, its
   mark desaturated. Clicking one still works - it says so and redirects to the introduction. */
.language-list button.language-option-receded, .row-languages button.language-option-receded { color: var(--muted); }
.language-list button.language-option-receded .language-logo,
.row-languages button.language-option-receded .language-logo { filter: grayscale(1); opacity: .55; }
/* The row-anchored popover: a gray menu row opens it beside its row - above or below, whichever
   the viewport has room for - carrying the selector's face, gray for the languages that hold no
   case for the row and navigable for the ones that do. */
.row-languages { position: fixed; z-index: 61; background: var(--panel); border: 1px solid var(--line);
  border-radius: 10px; box-shadow: var(--card-shadow); padding: 4px; }
.row-languages[hidden] { display: none; }
/* The notice a receded pick writes: a toast at the TOP OF THE SCREEN - no test for the shown
   scenario in the chosen language, and the redirect to the introduction in it - gone after a few
   seconds, never a sticky panel under the selector. */
.language-notice { position: fixed; top: 14px; left: 50%; transform: translateX(-50%); z-index: 60;
  margin: 0; max-width: min(560px, calc(100vw - 36px)); font-size: 13px; line-height: 1.45;
  color: var(--muted); background: var(--accent-tint); border: 1px solid var(--line);
  border-radius: 9px; padding: 9px 14px; box-shadow: var(--card-shadow); }
.language-logo { display: inline-flex; align-items: center; line-height: 1; }
.language-logo svg { width: 16px; height: 16px; }
.language-glyph { font-size: 15px; }
/* Language-scope hiding: a row, group, tab or panel the chosen language excludes. */
.scope-hidden { display: none !important; }
.scenario-section { margin: 30px 0 42px; }
/* The section header carries no rule above it and no eyebrow above the title any more: the h2
   opens with the mcc code itself, in gray, and the family label rides the cards' eyebrows and
   the byline count instead. */
.family-header h2 { margin: 0; font-size: clamp(1.5rem, 2.6vw, 2rem); letter-spacing: -.02em; }
/* The code inside the title: the muted gray, at the title's own size and weight. */
.family-header h2 .section-code { color: var(--muted); }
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
/* A variant card names the shape it studies: the case's variants stack inside one language
   panel, so a card below the first keeps its own rounded frame instead of hanging from the tab
   row like the panel's first card does. */
.variant-line { margin: 7px 0 0; }
.variant-badge { display: inline-block; border: 1px solid var(--accent); color: var(--accent);
  border-radius: 999px; padding: 1px 9px; font-size: 12px; font-weight: 600; }
.language-panel > .example + .example { border-radius: 16px; margin-top: 16px; }
.result-badges { display: flex; flex-wrap: wrap; gap: 6px; justify-content: flex-end; }
.kind, .strategy { display: inline-block; border-radius: 999px; padding: 3px 9px;
  font: 700 12px/1.6 ui-monospace, monospace; white-space: nowrap; }
.kind { color: white; }
.kind-auto { background: var(--auto); }
.kind-suggestion { background: var(--suggestion); }
/* The yellow pill carries dark ink: white on #eab308 fails contrast, the other pills keep white. */
.kind-review { background: var(--review); color: #422006; }
.kind-manual { background: var(--manual); }
.kind-unsupported { background: var(--unsupported); }
/* The resolution-level icons: one coloured dot per level, the shared vocabulary of what the
   resolver decided. The menu rows carry every level a case reaches (the union), each variant tab
   carries the single level its own variant decides, and each card one beside its kind pill. */
.level-icon { display: inline-block; width: 10px; height: 10px; border-radius: 999px;
  vertical-align: middle; }
/* A narrowed-out dot takes no space: the author display above would otherwise beat the UA
   hidden rule, so the hidden state is restated here. */
.level-icon[hidden] { display: none; }
.level-row { display: inline-flex; gap: 4px; align-items: center; }
.result-badges .level-icon { width: 12px; height: 12px; }
/* The tab's own dot leads its label; there is no combined dot row anywhere. */
.language-tab .level-icon { margin-right: 6px; }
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
/* The top-level "home" menu item: the page's introduction lives behind it and only there, and
   its house icon rides the name. */
.menu-top { display: inline-flex; align-items: center; gap: 7px; width: 100%; text-align: left;
  font-weight: 700; font-size: 13px;
  border: none; background: none; padding: 7px 8px; border-radius: 8px; color: var(--ink);
  margin-bottom: 6px; border-bottom: 1px solid var(--line); border-radius: 0 0 8px 8px; }
.menu-home-icon { display: inline-flex; }
.menu-home-icon svg { width: 15px; height: 15px; fill: currentColor; }
.menu-top:hover { background: #f3f4f6; }
.menu-top.active { background: var(--accent-tint); color: var(--accent); }
/* The hamburger and its backdrop exist only on small screens: on desktop the rail is always
   in the grid, so both stay display:none there. */
.menu-burger { display: none; }
.menu-backdrop { display: none; }
.content { min-width: 0; padding: 0 clamp(20px, 4vw, 48px) 48px; }
/* The search box above the flat case list: it filters the rows by title, code or language name. */
.menu-search { margin: 0 6px 10px; }
.menu-search input { width: 100%; border: 1px solid var(--line); border-radius: 8px;
  background: var(--panel); color: var(--ink); padding: 7px 9px; font-size: 13px; }
.menu-empty { margin: 4px 8px; font-size: 12.5px; color: var(--muted); }
.menu-examples { list-style: none; margin: 2px 0 8px; padding: 0 0 0 4px; }
/* One row per scenario, in case-number order: the case name wraps across the row, and its corner -
   the mcc code with the resolution-level dots LEFT of it - floats in the row's bottom-right
   corner. The row of the scenario currently shown carries the active tint — clicking a menu row
   highlights the page it opens. */
.menu-example { position: relative; display: block; width: 100%;
  text-align: left; border: none; background: none;
  padding: 5px 8px 19px; border-radius: 7px; font-size: 12.5px; color: var(--ink); }
.menu-example:hover { background: #f3f4f6; }
.menu-example.active { background: var(--accent-tint); }
.menu-example.active .menu-title { color: var(--accent); font-weight: 600; }
/* The title is the row's content: near-black and semi-bold when the row is NOT selected, so the
   eye lands on names first; the active row swaps it to the accent. It wraps across as many lines
   as the name needs — nothing truncates it. */
.menu-title { color: #030712; font-weight: 600; }
/* The row's corner: ONE space at the row's bottom-right holding the resolution-level icons and
   the mcc code, the dots left of the code. The icons are every level the case reaches across its
   variants; the set shrinks to the chosen language's variants when one is picked at the menu top. */
.menu-meta { position: absolute; right: 8px; bottom: 4px; display: inline-flex;
  align-items: center; gap: 6px; }
/* The row's resolution-level icons: every level the case reaches across its variants. A case the
   scoped language does not carry hides them - the disabled row shows no dots at all. */
.menu-levels { display: inline-flex; gap: 3px; flex: none; }
.menu-levels[hidden] { display: none; }
/* The mcc code is metadata and recedes further — a lighter grey than the page's muted text — so
   it never competes: it shares the corner with the dots, clear of the text by the row's deeper
   bottom padding. */
.menu-code { font: 500 10.5px/1.5 ui-monospace, monospace; color: #9ca3af; }
/* Disabled cases - no language chosen yet, or the scoped language does not carry the case:
   their names recede to the muted grey. A click with no language chosen opens the language
   selection; a click on a case the scoped language does not carry does nothing. */
.menu-example[aria-disabled="true"] .menu-title { color: var(--muted); }
.menu-example[aria-disabled="true"] .menu-code { color: #d1d5db; }
.detail { min-width: 0; }
.scenario-section[hidden], .intro-page[hidden] { display: none; }
.intro-page { background: var(--panel); border: 1px solid var(--line); border-radius: 16px;
  box-shadow: var(--card-shadow); padding: clamp(16px, 3vw, 28px); margin: 16px 0; }
/* The two columns under the intro title: the origin story beside the mission statement. They
   reuse the cards' two-column language (explanation-grid/col), so the pairing reads the same way
   and stacks on narrow viewports via the shared media rule. */
.intro-col-text { margin: 0; color: var(--muted); }
.intro-col-text + .intro-col-text { margin-top: 8px; }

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
}
`

const SCRIPT = `
const languageButton = document.getElementById('menu-language')
const languageList = document.getElementById('language-list')
const languageLogo = document.getElementById('menu-language-logo')
const languageCurrent = document.getElementById('menu-language-current')
const languageNotice = document.getElementById('language-notice')
let languageNoticeTimer = 0
const languageLogos = document.getElementById('language-logos')
const rowLanguages = document.getElementById('row-languages')
let rowLanguagesCode = ''
const LANGUAGES = ${JSON.stringify(Object.keys(LANGUAGE_NAMES))}
const LANGUAGE_LABELS = ${JSON.stringify(LANGUAGE_NAMES)}
let selectedLanguage = ''
const sections = [...document.querySelectorAll('.scenario-section')]
const menuRows = [...document.querySelectorAll('.menu-example')]
const menuSearch = document.getElementById('menu-search')
const menuEmpty = document.getElementById('menu-empty')
const introPage = document.getElementById('intro-page-view')
const menuIntroPage = document.getElementById('menu-intro-page')

// Activate a section's tab by its key, falling back to the first tab the language scope leaves
// visible. The tabs are the case's variants; the scope hiding (a language picked at the menu
// top) decides which of them count.
function activate(section, wantedTab) {
  const panels = [...section.querySelectorAll('[data-tabpanel]')]
  if (section.dataset.hasVariants !== 'true') {
    // A case without variants carries no tab row: the panel is the one the language scope
    // leaves standing, and the card sits directly under the section header.
    const visible = panels.filter((panel) => !panel.classList.contains('scope-hidden'))
    const wanted = visible[0]
    for (const panel of panels) panel.hidden = panel !== wanted
    section.dataset.activeTab = wanted ? wanted.dataset.tabpanel : ''
    return
  }
  const visible = [...section.querySelectorAll('[data-tab]')]
    .filter((tab) => !tab.classList.contains('scope-hidden'))
  if (!visible.length) return
  const wanted = visible.some((tab) => tab.dataset.tab === wantedTab)
    ? wantedTab
    : visible[0].dataset.tab
  for (const tab of section.querySelectorAll('[data-tab]')) {
    const selected = tab.dataset.tab === wanted
    tab.setAttribute('aria-selected', String(selected))
    tab.tabIndex = selected ? 0 : -1
  }
  for (const panel of panels) panel.hidden = panel.dataset.tabpanel !== wanted
  section.dataset.activeTab = wanted
}

// The language scope at the menu top: the chosen language narrows the WHOLE gallery - the rows
// and the icons they carry, and the tabs inside every case. The empty value is the not-chosen
// state: the cases stay disabled and a click on one opens the selection. The search box filters
// the same flat list by title, code or language name; both filters ride one pass.
function applyMenuFilter() {
  const query = menuSearch.value.trim().toLowerCase()
  let visible = 0
  for (const row of menuRows) {
    // Search hides the rows it does not match; the language scope hides NOTHING - a case the
    // scoped language does not carry stays on the rail, disabled and WITHOUT its level dots, so
    // the rail always shows the whole catalog's shape and the scope only disables.
    const searchOk = query === '' || row.dataset.search.includes(query)
    row.classList.toggle('scope-hidden', !searchOk)
    if (searchOk) visible += 1
    const available = selectedLanguage !== '' && row.dataset.languages.split(',').includes(selectedLanguage)
    row.setAttribute('aria-disabled', String(!available))
    // The row's dots narrow to the chosen language: only the levels its own variants reach stay
    // visible, so a single-language test shows a single dot instead of the scenario's union.
    const levels = row.querySelector('.menu-levels')
    if (levels) {
      levels.hidden = !available
      for (const icon of levels.querySelectorAll('.level-icon')) {
        icon.hidden = !icon.dataset.langs.split(',').includes(selectedLanguage)
      }
    }
  }
  menuEmpty.hidden = visible > 0
}

function applyLanguageScope(language) {
  applyMenuFilter()
  for (const section of sections) {
    const inScope = language === '' || section.dataset.languages.split(',').includes(language)
    section.classList.toggle('scope-hidden', !inScope)
    for (const tab of section.querySelectorAll('[data-tab]')) {
      tab.classList.toggle('scope-hidden', language !== '' && tab.dataset.languageTab !== language)
    }
    for (const panel of section.querySelectorAll('[data-tabpanel]')) {
      panel.classList.toggle('scope-hidden', language !== '' && panel.dataset.languagePanel !== language)
    }
    if (inScope) activate(section)
  }
}

// The language control is a custom dropdown: a native select element cannot render an image
// inside its options or in its collapsed face, so the button face is rendered here - the chosen
// language's inlined mark (cloned from the hidden logos div) and name - and the list carries
// the mark beside every name.
function renderLanguageButton() {
  const source = selectedLanguage
    ? document.querySelector('#language-logos [data-language="' + selectedLanguage + '"]')
    : null
  languageLogo.innerHTML = source ? source.innerHTML : ''
  languageCurrent.textContent = selectedLanguage
    ? (LANGUAGE_LABELS[selectedLanguage] ?? selectedLanguage)
    : 'Choose a language'
  for (const option of languageList.querySelectorAll('[data-language]')) {
    option.setAttribute('aria-selected', String(option.dataset.language === selectedLanguage))
  }
}

// The scope without the address write: the button face, the gallery narrowing. The choice that
// also carries the address goes through chooseLanguage.
function setLanguageScope(language) {
  selectedLanguage = language
  renderLanguageButton()
  applyLanguageScope(language)
}

// The choice: scope, and the address that carries it. Nothing is saved in the browser - a load
// without a language in the address forces the selection again.
function chooseLanguage(language) {
  setLanguageScope(language)
  // The choice rides the address: the shown scenario's hash carries it as its segment - plus the
  // variant tab that is selected inside it - and the bare language names the introduction view.
  const visible = sections.find((section) => !section.hidden)
  var langHash = '#' + language
  if (visible) {
    var activeKey = visible.dataset.activeTab || ''
    var variant = activeKey.includes('|') ? activeKey.slice(activeKey.indexOf('|') + 1) : ''
    langHash = '#' + visible.dataset.code + '/' + language + (variant ? '/' + variant : '')
  }
  writeViewHash(langHash)
}

// The shown scenario narrows the list too: the languages with no case for it recede to gray.
// With the introduction showing, every language is offered at full strength.
function refreshLanguageOptions() {
  const visible = sections.find((section) => !section.hidden)
  const languages = visible ? visible.dataset.languages.split(',') : null
  for (const option of languageList.querySelectorAll('[data-language]')) {
    option.classList.toggle('language-option-receded',
      Boolean(languages) && !languages.includes(option.dataset.language))
  }
}

function markActiveRow(code) {
  for (const row of menuRows) row.classList.toggle('active', row.dataset.code === code)
}

// One scenario — one mcc code — shows at a time, chosen from the left menu: exactly one scenario
// section is visible, so the right pane shows ONLY that merge, with a tab per variant.
function selectScenario(code, options = {}) {
  for (const section of sections) section.hidden = section.dataset.code !== code
  introPage.hidden = true
  menuIntroPage.classList.remove('active')
  const section = sections.find((candidate) => candidate.dataset.code === code)
  if (!section) return
  markActiveRow(code)
  refreshLanguageOptions()
  if (options.language && LANGUAGES.includes(options.language) && selectedLanguage !== options.language) {
    setLanguageScope(options.language)
  }
  activate(section, options.tab)
  // The address bar carries the shown scenario, its language scope AND the variant tab that is
  // selected: an explicit click writes #mccXXXX/<language>[/<variant>], so any row can be linked
  // and a case being worked on opens straight to the variant it was left on. Callers that were
  // FOLLOWING a hash (initial load, an incoming link) pass hash: false and never rewrite it.
  if (options.hash !== false) {
    var scenarioLanguage = options.language || selectedLanguage
    var scenarioHash = '#' + code + (scenarioLanguage ? '/' + scenarioLanguage : '')
    var activeKey = section.dataset.activeTab || ''
    var variant = activeKey.includes('|') ? activeKey.slice(activeKey.indexOf('|') + 1) : ''
    if (variant) scenarioHash += '/' + variant
    try {
      history.pushState(null, '', scenarioHash)
    } catch {
      location.hash = scenarioHash.slice(1)
    }
  }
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
  menuIntroPage.classList.add('active')
  markActiveRow('')
  refreshLanguageOptions()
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
// select that example's scenario, widen the language scope if the card sits outside it, activate
// the card's variant tab (its card may sit in a hidden panel) and scroll to the card. "Come back
// to the main page" then returns the reader to the exact example they were reviewing, not the
// gallery top. A hash that matches no card is ignored, and the function says so: it returns
// whether it revealed anything, so a load with no usable hash can fall through to the
// introduction instead.
function revealHash() {
  const id = decodeURIComponent(location.hash.slice(1))
  if (!id) return false
  const card = document.getElementById(id)
  if (!card || !card.classList.contains('example')) return false
  const section = card.closest('.scenario-section')
  if (!section) return false
  const language = card.dataset.language
  if (selectedLanguage !== '' && selectedLanguage !== language) {
    setLanguageScope(language)
  }
  const wanted = [...section.querySelectorAll('[data-tab]')].find((tab) =>
    tab.dataset.languageTab === language && (tab.dataset.variant || '') === (card.dataset.variant || ''))
  selectScenario(section.dataset.code, {
    tab: wanted ? wanted.dataset.tab : undefined,
    scrollTo: id,
    hash: false,
  })
  return true
}

// The hash readers: an edited address, a shared link, back and forward all land on the view the
// hash names — a scenario or the introduction — without rewriting it.
function scenarioFromHash() {
  const match = /^#(mcc\\d{4})(?:\\/([a-z]+))?(?:\\/([a-z-]+))?$/.exec(location.hash)
  return match ? { code: match[1], language: match[2] ?? '', variant: match[3] ?? '' } : null
}
// The bare-language hash: the address naming only the language scope (#java), landing on the
// introduction in that language. An example-id hash never matches it: ids carry hyphens or
// digits, and "intro" is not a language.
function languageFromHash() {
  const match = /^#([a-z]+)$/.exec(location.hash)
  return match && LANGUAGES.includes(match[1]) ? match[1] : ''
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
  if (scenario) {
    // The hash's language segment is the scope the reader shared: the selector moves with it,
    // and its variant segment picks the variant tab inside the scenario.
    if (scenario.language && LANGUAGES.includes(scenario.language)) {
      setLanguageScope(scenario.language)
    }
    const section = sections.find((candidate) => candidate.dataset.code === scenario.code)
    let tab
    if (section && scenario.variant) {
      const match = [...section.querySelectorAll('[data-tab]')].find((candidate) =>
        candidate.dataset.variant === scenario.variant
        && (!scenario.language || candidate.dataset.languageTab === scenario.language))
      tab = match ? match.dataset.tab : undefined
    }
    return selectScenario(scenario.code, { tab, hash: false })
  }
  const language = languageFromHash()
  if (language) {
    setLanguageScope(language)
    return showIntroPage({ hash: false })
  }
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
// scrolls to the first card the language scope leaves visible, and closes the mobile drawer on
// the way. A row clicked with no language chosen opens the selection instead. The search box
// filters the same flat list; a scenario has exactly one menu link on the page.
for (const row of menuRows) {
  row.addEventListener('click', (event) => {
    // No language chosen yet: the case is disabled and the click opens the language
    // selection instead of the case. A case the scoped language does not carry is disabled
    // too, and its click opens the row-anchored language popover instead.
    if (!selectedLanguage) {
      // Stop the click on the row: the document's click-outside handler would otherwise
      // close the selection again on the very click that opened it.
      event.stopPropagation()
      setListOpen(true)
      return
    }
    if (!row.dataset.languages.split(',').includes(selectedLanguage)) {
      // A case the scoped language does not carry: the click opens the language popover
      // anchored to this row - gray for the languages without the case, navigable for the ones
      // that carry it - so it serves viewing and navigation at once.
      event.stopPropagation()
      setListOpen(false)
      openRowLanguages(row)
      return
    }
    const section = sections.find((candidate) => candidate.dataset.code === row.dataset.code)
    const cards = section ? [...section.querySelectorAll('.example')] : []
    const visible = cards.find((card) => !card.closest('[hidden]') && !card.closest('.scope-hidden'))
    selectScenario(row.dataset.code, { scrollTo: visible ? visible.id : row.dataset.target })
    setMenuOpen(false)
  })
}
menuSearch.addEventListener('input', applyMenuFilter)

// The top-level intro item: the page's own introduction lives behind it and only there.
menuIntroPage.addEventListener('click', () => {
  showIntroPage()
  setMenuOpen(false)
})

// The git merge view's diff modes: the choice is remembered in this browser and applied to
// EVERY panel the moment it changes — moving through examples keeps the view the reader picked,
// markers, unified or side-by-side.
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
  const tabs = [...section.querySelectorAll('[data-tab]')]
  // A variant tab refines the hash to its language scope AND its own slug
  // (#mccXXXX/<language>[/<variant>]), replaceState-style: switching tabs must not pile history
  // entries, and the address then names exactly the variant shown.
  const rememberTab = (tab) => {
    var variant = tab.dataset.variant || ''
    var tabHash = '#' + section.dataset.code + '/' + tab.dataset.languageTab
      + (variant ? '/' + variant : '')
    try {
      history.replaceState(null, '', tabHash)
    } catch {
      // file:// or a sandboxed document may refuse it; the tab still activates.
    }
  }
  tabs.forEach((tab, index) => {
    tab.addEventListener('click', () => {
      activate(section, tab.dataset.tab)
      rememberTab(tab)
    })
    tab.addEventListener('keydown', (event) => {
      const visible = tabs.filter((candidate) => !candidate.classList.contains('scope-hidden'))
      const position = visible.findIndex((candidate) => candidate === tab)
      let next = -1
      if (event.key === 'ArrowRight') next = (position + 1) % visible.length
      else if (event.key === 'ArrowLeft') next = (position - 1 + visible.length) % visible.length
      else if (event.key === 'Home') next = 0
      else if (event.key === 'End') next = visible.length - 1
      if (next < 0 || position < 0) return
      event.preventDefault()
      visible[next].focus()
      activate(section, visible[next].dataset.tab)
      rememberTab(visible[next])
    })
  })
}

// The language comes from the address or nowhere: a load without a language in the hash forces
// the selection - the cases stay disabled and a click on one opens the selection - so no saved
// browser value ever skips it. The choice rides the address from then on.
const incomingScenario = scenarioFromHash()
const incomingLanguage = (incomingScenario && incomingScenario.language) || languageFromHash()
if (incomingLanguage && LANGUAGES.includes(incomingLanguage)) {
  selectedLanguage = incomingLanguage
}
renderLanguageButton()
applyLanguageScope(selectedLanguage)
// Land on the introduction: nothing is remembered between loads, so a load without a hash the
// reader did not leave themselves shows the intro, every time. An incoming hash still wins: an
// mcc hash selects its scenario, #<language> opens the introduction in that language, an
// example-id hash (the live UI's back link) reveals its card. None of these rewrites the hash.
if (scenarioFromHash()) followHash()
else if (viewFromHash()) followHash()
else if (!revealHash()) showIntroPage({ hash: false })

// The dropdown: the button toggles the list, an option dismisses it and then picks through
// chooseLanguage (scope and the address carrying it), and Escape, a click on the list's own
// padding, or a click outside the dropdown closes it.
function setListOpen(open) {
  if (open) {
    refreshLanguageOptions()
    closeRowLanguages()
  }
  languageList.hidden = !open
  languageButton.setAttribute('aria-expanded', String(open))
}

// The gray-row popover: the languages for one case, gray for the ones that hold no test for it
// and navigable for the ones that do, so the popover serves viewing and navigation at once. It
// anchors to the clicked row - below it when the viewport has room, above when it does not.
function openRowLanguages(row) {
  rowLanguagesCode = row.dataset.code
  const langs = row.dataset.languages.split(',')
  rowLanguages.innerHTML = LANGUAGES.map((language) => {
    const has = langs.includes(language)
    return '<button type="button" role="option" data-language="' + language + '"'
      + (has ? '' : ' class="language-option-receded"') + ' aria-selected="false">'
      + (LANGUAGE_LABELS[language] ?? language) + '</button>'
  }).join('')
  // The marks come from the hidden logos div the collapsed button clones from.
  for (const option of rowLanguages.querySelectorAll('[data-language]')) {
    const source = languageLogos.querySelector('span[data-language="' + option.dataset.language + '"]')
    if (source && source.firstElementChild) option.prepend(source.firstElementChild.cloneNode(true))
  }
  for (const option of rowLanguages.querySelectorAll('[data-language]')) {
    option.addEventListener('click', () => {
      const has = langs.includes(option.dataset.language)
      // The code is captured BEFORE the close: closing clears it, and navigating with the
      // cleared value would hide every section and write no hash.
      const code = rowLanguagesCode
      clearTimeout(languageNoticeTimer)
      languageNotice.hidden = true
      closeRowLanguages()
      if (!has) {
        // Viewing: the case carries no test in that language. Say so - no redirect, the reader
        // is browsing which languages support the case, not switching scenarios.
        const label = LANGUAGE_LABELS[option.dataset.language] ?? option.dataset.language
        languageNotice.textContent = 'No test for ' + code + ' in ' + label + '.'
        languageNotice.hidden = false
        languageNoticeTimer = setTimeout(() => { languageNotice.hidden = true }, 4000)
        return
      }
      // Navigation: switch the scope and select the case in that language, scrolling to the
      // card the scope leaves standing.
      selectScenario(code, { language: option.dataset.language })
      const section = sections.find((candidate) => candidate.dataset.code === code)
      const cards = section ? [...section.querySelectorAll('.example')] : []
      const visible = cards.find((card) => !card.closest('[hidden]') && !card.closest('.scope-hidden'))
      if (visible) visible.scrollIntoView({ block: 'start' })
    })
  }
  rowLanguages.hidden = false
  const rect = row.getBoundingClientRect()
  const height = rowLanguages.offsetHeight
  const below = rect.bottom + 4
  rowLanguages.style.top = (below + height <= window.innerHeight ? below : Math.max(8, rect.top - 4 - height)) + 'px'
  rowLanguages.style.left = rect.left + 'px'
  rowLanguages.style.width = rect.width + 'px'
}
function closeRowLanguages() {
  rowLanguages.hidden = true
  rowLanguages.innerHTML = ''
  rowLanguagesCode = ''
}
languageButton.addEventListener('click', () => setListOpen(languageList.hidden))
document.addEventListener('click', (event) => {
  // Anything that is not the toggle button or an option dismisses the list: a click on the
  // list's own padding, on a menu row, or anywhere outside the dropdown closes it.
  const onToggle = event.target.closest('.language-select')
  const onOption = event.target.closest('.language-list button')
  if (!languageList.hidden && !onToggle && !onOption) setListOpen(false)
  if (!rowLanguages.hidden && !event.target.closest('#row-languages')) closeRowLanguages()
})
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    setListOpen(false)
    closeRowLanguages()
  }
})
for (const option of languageList.querySelectorAll('[data-language]')) {
  option.addEventListener('click', () => {
    // The click's first job is to dismiss the popover; the choice lands after it, so a pick
    // always closes the list even if applying the choice were to throw.
    setListOpen(false)
    clearTimeout(languageNoticeTimer)
    languageNotice.hidden = true
    const visible = sections.find((section) => !section.hidden)
    if (visible && !visible.dataset.languages.split(',').includes(option.dataset.language)) {
      // A receded pick: the shown scenario carries no test in the chosen language. Say so, take
      // the language as the scope, and land on the introduction in it. The toast rides the top
      // of the screen and disappears after a few seconds - never sticky.
      const label = LANGUAGE_LABELS[option.dataset.language] ?? option.dataset.language
      languageNotice.textContent = 'No test for ' + visible.dataset.code + ' in ' + label
        + '. Opening the introduction in ' + label + '.'
      languageNotice.hidden = false
      languageNoticeTimer = setTimeout(() => { languageNotice.hidden = true }, 4000)
      setLanguageScope(option.dataset.language)
      showIntroPage({ hash: false })
      writeViewHash('#' + option.dataset.language)
      return
    }
    chooseLanguage(option.dataset.language)
  })
}
`

// The menu's groups are the resolver families (see renderDocsPage) and the menu's icons are the
// RESOLUTION_LEVELS vocabulary above: outcome is not the grouping any more, because a case's
// automerge ability varies by variant and by language - what varies is what the row shows, as
// the set of level icons the case reaches, not where the row sits.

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
  DISJOINT_INSERTION_UNION: 'Git places an insertion by line number, not by member. One branch '
    + 'inserts a new method between two existing ones, and the other branch adds a parameter to a '
    + 'later method\'s signature. The two changes sit close together, so git\'s line-based diff '
    + 'fuses them into one flagged region, and diff3 can leave an empty side inside the block '
    + 'carrying base code the inserting branch never touched. Git has no notion of members, so '
    + '"one side added a method while the other edited a signature" is unreadable to it, and the '
    + 'reader stops at "both sides differ here". The structural reader proves both sides only '
    + 'added tokens, that the insertion is exactly one complete declaration, and that the two '
    + 'insertion boundaries are disjoint, then splices the union into the other branch\'s layout. '
    + 'No compiler.',
  STATEMENT_INSERTION: 'A statement inserted into a body the other side left alone still lands at '
    + 'a line position: if that position sits inside a region the other branch\'s diff touched, or '
    + 'between lines that moved, git flags the body as a both-sides change. One side contributed '
    + 'nothing semantically, and a line-based reader cannot say so.',
  STATEMENT_UNION: 'Both branches add a statement at the same spot in one body: git reads a single '
    + 'both-sides region, flags the add/add, and stops with markers, because a line-based reader '
    + 'has no notion of a whole statement and cannot see that the two additions are disjoint. The '
    + 'structural reader proves both sides only added tokens, that each addition is one or more '
    + 'complete statements inside one executable body, and that both land at the same boundary, '
    + 'then keeps branch 1\'s statements and branch 2\'s in one merged body.',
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
  REFACTORED_CONDITION_ADDITION: 'One branch rewrote the condition into named variables — the '
    + 'condition\'s lines are gone from it — while the other added a clause to the condition as '
    + 'the base carried it. Git reads lines: it flags the whole condition region as a both-sides '
    + 'change, or takes one side silently and loses the other\'s change, because the added clause '
    + 'names atoms the refactored side no longer writes inline. Read as structure the conflict is '
    + 'one added conjunct: the rule folds it into the declaration the refactor named the atoms '
    + 'after, and the refactored if stays as it was written.',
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
  // The language control is a custom dropdown, not a native select element: it cannot render
  // an image inside its options or in its collapsed face, and the ask is that every entry -
  // list and selection alike - carries the language's mark. The marks are inlined from the
  // icon tree; the hidden logos div is what the collapsed button clones its logo from.
  const languageName = (language) => escapeHtml(LANGUAGE_NAMES[language] ?? language)
  const languageListItems = languages.map((language) =>
    `<button type="button" role="option" id="language-option-${escapeHtml(language)}" data-language="${escapeHtml(language)}" aria-selected="false">`
    + `${languageLogoMarkup(language)} ${languageName(language)}</button>`).join('\n        ')
  const languageLogosSpans = languages.map((language) =>
    `<span data-language="${escapeHtml(language)}" hidden>${languageLogoMarkup(language)}</span>`).join('\n      ')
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
  // The family is no longer the menu's grouping - the rail is ONE flat list ordered by case
  // number - but it still counts in the byline. Outcome is deliberately not the grouping either:
  // a case's automerge ability varies by variant and by language (the same import merge
  // automerges in Java and stays manual in Python, where ordering is meaning), so a row carries
  // the coloured icon of every resolution level the case reaches in the chosen language instead,
  // each dot carrying the languages that reach it so the scope narrows the row to its language.
  const families = new Set()
  for (const entry of scenarios.values()) families.add(entry.variants[0].family)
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
  // shared import once. The lede below tells that story, so the hero is exactly mcc0015 or
  // nothing. Still pure catalog data: the fixtures, the captured git output and the candidate
  // are all measured at build time.
  const heroResultFor = (example) => results[indexById.get(example.id)] ?? null
  const heroExample = examples.find(
    (example) => example.code === 'mcc0015'
      && example.gitMerge?.conflicted && heroResultFor(example)?.text)
  const hero = heroExample ? renderHero(heroExample, heroResultFor(heroExample)) : ''
  // The left menu rail: ONE FLAT LIST ordered by case number - no grouping heads, no why links,
  // no language badges - with a search box above it filtering by title, code or language name.
  // Every scenario has exactly one link on the page.
  const orderedEntries = [...scenarios.values()].sort((a, b) => a.code.localeCompare(b.code))
  const menuSearchText = (entry) => {
    const languages = entry.variants.map((example) => LANGUAGE_NAMES[example.language] ?? example.language)
    return `${rowLabel(entry)} ${entry.code} ${languages.join(' ')}`.toLowerCase()
  }
  const menu = orderedEntries.map((entry) => {
    const languages = [...new Set(entry.variants.map((example) => example.language))].join(',')
    return `<li><button type="button" class="menu-example" data-code="${escapeHtml(entry.code)}"
            data-languages="${escapeHtml(languages)}" data-search="${escapeHtml(menuSearchText(entry))}" data-target="${escapeHtml(entry.variants[0].id)}">
            <span class="menu-title">${escapeHtml(rowLabel(entry))}</span>
            <span class="menu-meta">
              ${menuLevelRow(entry.variants)}
              <span class="menu-code">${escapeHtml(entry.code)}</span>
            </span></button></li>`
  }).join('')
  // The right pane: ONE section per mcc code in the SAME order as the menu, showing only that
  // merge. Its tabs are its VARIANTS - the language selector at the menu top narrows which of
  // them show - and each tab holds that variant's card. The header carries every resolution-level
  // icon the case allows, so the case's full reach is visible before a single tab is picked.
  // Hidden until its menu row picks it.
  let firstScenario = true
  const sections = orderedEntries.map((entry) => {
      const code = entry.code
      // The tabs are the case's VARIANTS and only its variants: a case without variants carries
      // no tab row at all, and its card sits directly under the header. A tab is named by the
      // SHAPE it studies, never by its language - the scope already says the language - and each
      // tab carries the single level dot its own variant decides: the combined dot row is gone,
      // the menu row holds the union and each card its one dot beside its pill.
      const hasVariants = entry.variants.some((example) => example.variant)
      const tabLabel = (example) => example.variantLabel ?? example.variant
        ?? (LANGUAGE_NAMES[example.language] ?? example.language)
      const tabKey = (example) => example.variant
        ? `${example.language}|${example.variant}`
        : example.language
      const tabs = hasVariants ? entry.variants.map((example, index) => {
        return `<button type="button" class="language-tab" role="tab" id="tab-${escapeHtml(code)}-${index}"
          aria-controls="panel-${escapeHtml(code)}-${index}" aria-selected="${index === 0}"
          tabindex="${index === 0 ? 0 : -1}" data-tab="${escapeHtml(tabKey(example))}"
          data-language-tab="${escapeHtml(example.language)}" data-variant="${escapeHtml(example.variant ?? '')}">${
          levelIcon(example.expectedKind)}${escapeHtml(tabLabel(example))}</button>`
      }).join('\n        ') : ''
      const panels = entry.variants.map((example, index) => {
        const card = renderExample(example, results[indexById.get(example.id)])
        return `<div class="language-panel"${hasVariants ? ` role="tabpanel" id="panel-${escapeHtml(code)}-${index}"
          aria-labelledby="tab-${escapeHtml(code)}-${index}"` : ''} data-tabpanel="${escapeHtml(tabKey(example))}"
          data-language-panel="${escapeHtml(example.language)}"${hasVariants && index !== 0 ? ' hidden' : ''}>
${card}
</div>`
      }).join('\n')
      const hidden = firstScenario ? '' : ' hidden'
      firstScenario = false
      return `<section class="scenario-section"${hidden} id="scenario-${escapeHtml(code)}" data-code="${escapeHtml(code)}"
  data-family="${escapeHtml(entry.variants[0].family)}"
  data-languages="${escapeHtml([...new Set(entry.variants.map((example) => example.language))].join(','))}"
  data-has-variants="${hasVariants}"
  aria-labelledby="scenario-${escapeHtml(code)}-title">
  <header class="family-header">
    <h2 id="scenario-${escapeHtml(code)}-title"><span class="section-code">${escapeHtml(code)}</span> ${escapeHtml(entry.variants[0].title)}</h2>
  </header>
  ${hasVariants ? `<div class="language-tabs" role="tablist" aria-label="${escapeHtml(code)} examples by variant">
        ${tabs}
  </div>` : ''}
  ${panels}
</section>`
  }).join('\n')
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>merge-syntax — generated resolver examples</title>
  <style>${STYLE}</style>
</head>
<body>
<p class="language-notice" id="language-notice" hidden role="status"></p>
<div class="row-languages" id="row-languages" role="listbox" aria-label="Languages for this case" hidden></div>
<button type="button" class="menu-burger" id="menu-burger" aria-controls="site-menu" aria-expanded="false">☰ menu</button>
<div class="menu-backdrop" id="menu-backdrop"></div>
<div class="shell">
  <nav class="sidebar" id="site-menu" aria-label="Resolver families and examples">
    <p class="sidebar-title">merge-syntax examples</p>
    <button type="button" class="menu-top" id="menu-intro-page"><span class="menu-home-icon" aria-hidden="true">${HOME_ICON_SVG}</span>home</button>
    <div class="menu-language">
      <button type="button" class="language-select" id="menu-language" aria-haspopup="listbox"
        aria-expanded="false">
        <span class="language-logo" id="menu-language-logo"></span>
        <span class="language-current" id="menu-language-current">Choose a language</span>
        <span class="language-caret" aria-hidden="true">▾</span>
      </button>
      <div class="language-list" id="language-list" role="listbox" aria-label="Language" hidden>
        ${languageListItems}
      </div>
    </div>
    <div class="language-logos" id="language-logos" hidden>
      ${languageLogosSpans}
    </div>
    <div class="menu-search">
      <input type="search" id="menu-search" placeholder="Search cases" aria-label="Search cases"
        autocomplete="off">
    </div>
    <ul class="menu-examples">
      ${menu}
    </ul>
    <p class="menu-empty" id="menu-empty" hidden>No cases match.</p>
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
      <p class="intro-col-text">Born from a dumb conflict: two branches add imports, Git stops. 
      The fix is obvious — take both. That was just the first case. 
      This tool now resolves many such non-conflicts — added methods, fields, annotations, reordered code, and more. 
      Git merges text. This merges syntax.</p>
    </div>
    <div class="explanation-col">
      <p class="col-label">Where the effort goes</p>
      <p class="intro-col-text">First, squeeze everything out of the syntax tree alone. No compiler, no types. 
      Compiler-backed resolution comes second, and for now it's Java-only..</p>
      <p class="intro-col-text">We don't want to rely on AI to resolve conflicts. 
      We want the tool itself to resolve more of them. AI is useful for turning a real, 
      private conflict into a synthetic public test case based real code.</p>
    </div>
  </div>
  ${hero}
  <p>Each card is generated by running the current compiler-free resolver against the
  same input fixture used by its contract test. The outcome badge, strategy, explanation,
  evidence, and candidate text below are actual result fields, not hand-written claims.</p>
  <p>The left menu is one flat list in case-number order, one row per case, its mcc code
  floating in the row's bottom-right corner. A row carries the coloured icon of every resolution
  level the case reaches in the chosen language: green where the resolver proves the merge, blue
  where it proposes one, yellow where it asks a reviewer's eyes, red where a human is left with it
  — a case whose variants decide differently shows every icon its variants in that language allow.
  Picking a row shows only that case on
  the right; its tabs are its variants, each carrying the single icon its own variant decides. The
  gallery shows one language at a time: the selector at the menu top narrows it, the choice
  rides the page address, and a load without a language in the address opens on this introduction
  with the cases disabled - clicking one opens the language selection instead.</p>
  <p>Every card also has an <strong>Open live UI</strong> button. It opens that exact example in
  the real review app's jsx6 three-pane interface, in an explicitly read-only example mode so
  nothing can be accepted or exported as a Java add-on decision.</p>
  <p class="byline">${examples.length} executed examples · ${scenarios.size} merge scenarios · ${families.size} resolver families · ${languages.length} languages · regenerated by <code>bun run docs:build</code></p>
</section>
    </main>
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
