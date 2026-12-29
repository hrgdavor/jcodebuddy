#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { EXAMPLES, liveFilePathFor, mergeScenarioKey } from '../examples/cases.js'
import { escapeHtml, renderExample } from '../src/docs.js'
import { mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const html = await Bun.file(new URL('../docs/site/index.html', import.meta.url)).text()
const snapshot = await Bun.file(new URL('../docs/site/examples.json', import.meta.url)).json()
const liveHtml = await Bun.file(new URL('../docs/site/live/index.html', import.meta.url)).text()
const liveReport = await Bun.file(new URL('../docs/site/live/report.json', import.meta.url)).json()

test('the generated gallery contains every catalog case with its generator id', () => {
  assert.equal(snapshot.generatedBy, 'scripts/build-docs.js')
  assert.equal(snapshot.examples.length, EXAMPLES.length)
  for (const example of EXAMPLES) {
    assert.ok(html.includes(`id="${example.id}"`), example.id)
    assert.ok(snapshot.examples.some((entry) => entry.id === example.id), example.id)
  }
})

test('every card carries the two-column story: what the resolver proves, and how git fails', () => {
  // The second column is the reason each rule exists: a one-sided change reads as trivial until
  // line numbers collide the addition with a region the other branch touched. Without it the
  // resolver looks pointless, so every card must carry a git-failure narrative — never an empty
  // one — and the grid must stack on narrow viewports.
  assert.equal((html.match(/class="explanation-grid"/g) ?? []).length, EXAMPLES.length)
  assert.equal((html.match(/What the resolver proves/g) ?? []).length, EXAMPLES.length)
  assert.equal((html.match(/How classic git fails here/g) ?? []).length, EXAMPLES.length)
  const gitFails = html.match(/<p class="git-fails">[^<]/g) ?? []
  assert.equal(gitFails.length, EXAMPLES.length, 'every git-fails narrative is non-empty')
  assert.ok(html.includes('grid-template-columns: 1fr 1fr'), 'the grid is two columns')
  assert.ok(html.includes('Git places an insertion by line number'),
    'the one-sided-insertion narrative explains the line-number collision')
})

test('menu clicks write a linkable mcc hash and incoming hashes select their scenario', () => {
  // The address bar names the shown scenario: a menu click (or the family view's row) pushes
  // #mccXXXX, a language tab refines it with /<language> (replaceState, no history pile), and an
  // incoming mcc hash — shared link, edited address, back/forward — selects without rewriting.
  assert.ok(html.includes("history.pushState(null, '', scenarioHash)"), 'selection writes the hash')
  assert.ok(html.includes('function scenarioFromHash'), 'the mcc hash is parsed')
  assert.ok(html.includes('/^#(mcc\\d{4})(?:\\/([a-z]+))?$/'), 'the hash grammar is pinned: #mccXXXX[/lang]')
  assert.ok(html.includes("window.addEventListener('hashchange', followHash)"), 'edited hashes follow')
  assert.ok(html.includes("window.addEventListener('popstate', followHash)"), 'back and forward follow')
  assert.ok(html.includes("history.replaceState(null, '', tabHash)"),
    'a language tab refines the hash without a history entry')
  // Nothing is remembered between loads: no stored page, no preselected scenario. A load with
  // no usable hash lands on the introduction, and an incoming hash still wins over it.
  assert.ok(html.includes('else if (!revealHash()) showIntroPage({ hash: false })'),
    'a load without a hash lands on the introduction, without rewriting the hash')
  assert.doesNotMatch(html, /firstRow/, 'the old first-scenario preselection is gone')
  assert.ok(html.includes('if (scenarioFromHash()) followHash()'), 'an incoming mcc hash wins on load')
})

test('the menu carries one entry per mcc code and the detail shows one scenario at a time', () => {
  // The menu has ONE row per scenario code (grouped by outcome, never by language variant), and
  // the right pane has ONE section per code with a tab per language variant of that merge.
  const scenarios = new Map()
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (!scenarios.has(scenario)) scenarios.set(scenario, { code: example.code, langs: new Set() })
    scenarios.get(scenario).langs.add(example.language)
  }
  assert.equal((html.match(/class="menu-example"/g) ?? []).length, scenarios.size,
    'one menu row per mcc code, never one per language variant')
  assert.equal((html.match(/class="scenario-section"/g) ?? []).length, scenarios.size,
    'one detail section per mcc code')
  for (const [scenario, entry] of scenarios) {
    assert.ok(html.includes(`id="scenario-${entry.code}" data-code="${entry.code}"`), scenario)
    // The code names the menu row and the section exactly once each (the cards carry it too, as
    // the article's own identity).
    assert.equal((html.match(new RegExp(`class="menu-example" data-code="${entry.code}"`, 'g')) ?? []).length, 1,
      `${entry.code}: one menu row`)
    assert.equal((html.match(new RegExp(`id="scenario-${entry.code}" data-code="${entry.code}"`, 'g')) ?? []).length, 1,
      `${entry.code}: one section`)
    for (const language of entry.langs) {
      assert.ok(html.includes(`data-language-tab="${language}"`), `${scenario}:${language} tab`)
      assert.ok(html.includes(`data-language-panel="${language}"`), `${scenario}:${language} panel`)
    }
  }
  // One tab per language variant, so one per example.
  assert.equal((html.match(/class="language-tab"/g) ?? []).length, EXAMPLES.length)
  assert.equal((html.match(/class="language-panel"/g) ?? []).length, EXAMPLES.length)
  // The tab row and the content box are ONE folder, not two floating pieces: the row carries the
  // shelf rule the tabs sit on, the selected tab drops a white bottom edge 1px over that rule so
  // its white runs into the card's white, and the card hangs from the row — square top corners,
  // no top margin — instead of floating under it with a gap.
  assert.match(html, /\.language-tab\[aria-selected="true"\] \{[^}]*border-color: var\(--line\) var\(--line\) var\(--panel\);[^}]*margin-bottom: -1px;/,
    'the selected tab merges into the card over the shelf rule')
  assert.match(html, /\.example \{[^}]*border-radius: 0 0 16px 16px;[^}]*margin: 0 0 16px;/,
    'the card hangs from the tab row: square top corners, no top gap')
  assert.doesNotMatch(html, /class="family-section"/)
  assert.doesNotMatch(html, /data-family-filter=/)
  assert.doesNotMatch(html, /id="language-filter"/)
})

test('the intro carries a hash url of its own', () => {
  // Every view the menu opens is a link: the mcc hashes name a scenario and #intro the
  // introduction. The clicks write them and the same hashchange/popstate readers land on them
  // without a rewrite. The family/why hashes are gone with the family views — a scenario now
  // has exactly one menu link — and an unrecognized hash is ignored rather than showing an
  // empty page.
  assert.ok(html.includes('function viewFromHash'), 'the non-scenario hash is parsed')
  assert.ok(html.includes("history.pushState(null, '', hash)"), 'the view writes go through one writer')
  assert.ok(html.includes("writeViewHash('#intro', options)"), 'the intro page writes #intro')
  assert.ok(html.includes('else if (viewFromHash()) followHash()'), 'an incoming view hash wins on load')
  assert.doesNotMatch(html, /#family\//, 'the family hash is gone')
  assert.doesNotMatch(html, /#why\//, 'the why hash is gone')
})

test('the intro page shows a genuine merge where git fails and the resolver fixes it', () => {
  // The hero is the introduction's proof: the import merge that started the tool — both branches
  // add imports, one of them the same — with the catalog's own fixtures, the captured git failure
  // and the live candidate side by side. It carries none of the cards' chrome, so the pinned
  // catalog counts (diff modes, language-tagged panels) keep describing the catalog exactly.
  assert.ok(html.includes('<section class="intro-demo" id="intro-demo">'), 'the hero rides the intro page')
  const start = html.indexOf('<section class="intro-demo"')
  const cta = html.indexOf('intro-demo-cta', start)
  const end = html.indexOf('</section>', cta)
  assert.ok(start >= 0 && cta > start && end > cta, 'the hero block is complete')
  const hero = html.slice(start, end)
  const heroExample = EXAMPLES.find((example) => example.code === 'mcc0015' && example.expectedText)
  assert.ok(heroExample, 'the catalog still carries the import flagship')
  assert.ok(hero.includes('mcc0015 · Imports'), 'the hero IS the import flagship, not a fallback')
  assert.ok(hero.includes('git-marker git-ours'), 'the hero shows git\'s real conflict markers')
  assert.ok(hero.includes('git stops with markers'), 'with its measured verdict')
  assert.ok(hero.includes(escapeHtml(heroExample.expectedText.trimEnd())),
    'and the live resolver candidate, not a hand-written fix')
  // The intro's story: the origin (a dumb both-sides import conflict git stops on) and the
  // direction (going beyond git merge and simple text to structure analysis).
  assert.ok(html.includes('Born from a dumb conflict'), 'the intro tells why the tool exists')
  assert.ok(html.includes('Git merges text. This merges syntax.'), 'the intro states the thesis')
  assert.ok(html.includes('Going beyond git merge and simple text'), 'the h1 sets the direction')
  // The second column under the title states the mission: squeeze everything from the syntax tree
  // first, compiler-backed resolution second (Java-only for now).
  assert.ok(html.includes('Where the effort goes'), 'the intro carries the mission column')
  assert.ok(html.includes('squeeze everything out of the syntax tree alone'),
    'the mission is syntax-tree-first')
  assert.ok(html.includes('Compiler-backed resolution comes second'),
    'the compiler step is stated as second, Java-only for now')
  // The AI stance: the tool itself should resolve more conflicts; AI only turns a real private
  // conflict into a synthetic public test case.
  assert.ok(html.includes("We don't want to rely on AI to resolve conflicts"),
    'the mission does not want AI-dependent resolution')
  assert.ok(html.includes('synthetic public test case'),
    'the mission scopes AI to synthesizing public test cases from private conflicts')
  assert.ok(hero.includes('one of them the same import'), 'the hero lede tells the import story')
  assert.ok(!hero.includes('data-git-mode'), 'no diff-mode buttons inside the hero')
  assert.ok(!hero.includes('data-language'), 'no language-tagged panels inside the hero')
})

test('the menu groups by outcome and every scenario has exactly one link', () => {
  // The ask of 2026-12-29: the groups describe what the resolver DECIDED (Auto-merged, Suggested
  // merge, Left to a human), not resolver families or merge-shape tags — the tags ride the card
  // footer. The family views and why links are gone, so no scenario is reachable through two
  // places: one row per mcc code, and the group heads are labels, not links.
  assert.equal((html.match(/class="menu-group"/g) ?? []).length, 3, 'three outcome groups')
  const menuHtml = html.slice(html.indexOf('<nav'), html.indexOf('</nav>'))
  const groupOrder = [...menuHtml.matchAll(/class="menu-outcome"[^>]*>([^<]+)</g)].map((m) => m[1])
  assert.deepEqual(groupOrder, ['Auto-merged', 'Suggested merge', 'Left to a human'],
    'the outcome order a reader cares: proven, proposed, then left to a human')
  assert.doesNotMatch(html, /class="family-view"/, 'the family views are gone')
  assert.doesNotMatch(html, /class="menu-intro"/, 'the why links are gone')
  assert.doesNotMatch(html, /class="menu-family"/, 'the family heads are gone')
  assert.doesNotMatch(html, /function showFamily/, 'the script no longer opens family views')
  assert.doesNotMatch(html, /function showIntro\(/, 'the script no longer opens family motivations')
  // The grouping is reproducible from the catalog, not hand-picked: a scenario lands in the
  // group of its leading variant's kind, catalog order held within each group.
  const OUTCOME_OF_KIND = {
    AUTO: 'auto', SUGGESTION: 'suggestion', REVIEW: 'human', MANUAL: 'human', UNSUPPORTED: 'human',
  }
  const expected = { auto: 0, suggestion: 0, human: 0 }
  const seen = new Set()
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (seen.has(scenario)) continue
    seen.add(scenario)
    expected[OUTCOME_OF_KIND[example.expectedKind] ?? 'human']++
  }
  const parts = menuHtml.split('<div class="menu-group" data-outcome="')
  assert.equal(parts.length, 4, 'the menu carries exactly three groups')
  const keys = ['auto', 'suggestion', 'human']
  for (let i = 0; i < keys.length; i++) {
    const rows = (parts[i + 1].match(/class="menu-example"/g) ?? []).length
    assert.equal(rows, expected[keys[i]], `the ${keys[i]} group carries its scenarios`)
  }
})

test('the intro lives behind a top-level menu item and the language chooser behind a floating icon', () => {
  // The header is GONE from the examples: the page's introduction exists only behind the
  // top-level "intro" menu item, and the default-language chooser is folded into the floating
  // icon's popover on EVERY page — the intro included, which no longer inlines it.
  assert.doesNotMatch(html, /class="hero"/, 'the always-on header is removed from the examples')
  assert.ok(html.includes('id="menu-intro-page"'), 'the top-level intro menu item exists')
  assert.ok(html.includes('class="intro-page" hidden id="intro-page-view"'), 'the intro page starts hidden')
  assert.ok(html.includes('id="float-menu"'), 'the floating menu icon exists')
  assert.ok(html.includes('id="float-popover"'), 'its popover exists')
  // The chooser itself still persists with localStorage, wherever it currently sits.
  assert.ok(html.includes('id="default-language"'))
  assert.ok(html.includes('id="language-preference"'))
  assert.match(html, /<option value="">First available<\/option>/)
  for (const language of new Set(EXAMPLES.map((example) => example.language))) {
    assert.match(html, new RegExp(`<option value="${language}">`))
  }
  assert.ok(html.includes('merge-syntax.docs.defaultLanguage'))
  assert.ok(html.includes('localStorage.getItem(STORAGE_KEY)'))
  assert.ok(html.includes('localStorage.setItem(STORAGE_KEY, language)'))
  // The chooser has ONE home: the floating popover, markup-side. The intro page no longer
  // inlines it and the script no longer moves it.
  assert.doesNotMatch(html, /function placePreference/, 'the dual-home placement is gone')
  assert.match(html, /<div class="float-slot" id="float-slot">\s*<div class="language-preference"/,
    'the chooser rides the floating popover on every page')
  assert.doesNotMatch(html, /floatMenu\.hidden = intro/, 'the floating icon is never hidden')
})

test('the gallery is self-contained and publishes actual result fields', () => {
  assert.doesNotMatch(html, /<script\s+src=/i)
  assert.doesNotMatch(html, /<link\s+rel=["']stylesheet/i)
  // Self-contained at VIEW time: nothing is fetched. The vendored microlighter rides inlined in
  // the page's bytes and its provenance comments carry upstream URLs, and its CSS grammar's
  // rule strings contain "@import" as TEXT — none of that is a request, so the rule is "no
  // resource is loaded": no external script or stylesheet, no CSS @import inside <style>, no
  // remote url() in the page's own CSS.
  assert.doesNotMatch(html, /<link[^>]+\bhref=/i)
  const styleBlock = html.slice(html.indexOf('<style>'), html.indexOf('</style>'))
  assert.doesNotMatch(styleBlock, /@import/i)
  assert.doesNotMatch(styleBlock, /url\(\s*['"]?https?:/i)

  const example = EXAMPLES.find((candidate) => candidate.id === 'imports-csharp')
  const entry = snapshot.examples.find((candidate) => candidate.id === example.id)
  assert.match(html, new RegExp(`<code class="strategy">${entry.result.strategy}</code>`))
  assert.match(html, new RegExp(`>${entry.result.kind}</span>`))
  assert.ok(entry.result.text.includes('using System.Text;'))
})

test('every example has a button that deep-links its own live review UI file', () => {
  for (const example of EXAMPLES) {
    const file = liveFilePathFor(example)
    assert.ok(html.includes(`href="live/index.html?file=${encodeURIComponent(file)}"`), example.id)
    assert.ok(liveReport.files.some((entry) => entry.filePath === file), example.id)
  }
  assert.equal(liveReport.files.length, EXAMPLES.length)
  assert.equal(liveReport.exampleMode, true)
})

test('the live UI back link hash-navigates home to the example, and the gallery reveals it', () => {
  // The live report carries each example's gallery card id so the review app's "← docs" link can
  // point home at that exact card; the built report must not have dropped the field.
  for (const [index, example] of EXAMPLES.entries()) {
    assert.equal(liveReport.files[index].docsAnchor, example.id)
  }
  // The gallery, opened at #<example-id>, must reveal that card's family tab — its panel may be
  // hidden behind another language — and scroll to the card. These are the script's markers.
  assert.ok(html.includes('function revealHash()'), 'the gallery handles an incoming #hash')
  assert.ok(html.includes('location.hash'), 'and reads the id from the URL')
  assert.ok(html.includes("card.classList.contains('example')"), 'and treats only example cards as hash targets')
  assert.ok(html.includes('card.scrollIntoView'), 'and scrolls the revealed card into view')
})

test('the menu row wraps its title and floats the mcc code in the bottom-right corner', () => {
  // No language badge rides the menu rows: the card's language tabs already show it, and a
  // single-language case names the language in its title. The row is the wrapping title plus the
  // mcc code, which floats in the row's bottom-right corner — smaller and in a lighter grey than
  // the page's muted text, clear of the text by the row's deeper bottom padding.
  const menuHtml = html.slice(0, html.indexOf('</nav>'))
  assert.equal((menuHtml.match(/class="menu-lang"/g) ?? []).length, 0,
    'the language badge is gone from the menu rows')
  for (const row of menuHtml.match(/class="menu-example"[\s\S]*?<\/button>/g) ?? []) {
    assert.ok(row.indexOf('menu-title') < row.indexOf('menu-code'), 'the code badge follows the name')
  }
  assert.match(html, /\.menu-code \{ position: absolute; right: 8px; bottom: 3px;[^}]*color: #9ca3af;/,
    'the code floats in the bottom-right corner and recedes into a light grey')
  assert.doesNotMatch(html, /\.menu-title \{[^}]*white-space/, 'the title wraps across lines')
  assert.doesNotMatch(html, /\.menu-title \{[^}]*text-overflow/, 'the title is never truncated')
  assert.match(html, /\.menu-title \{[^}]*color: #030712; font-weight: 600; \}/,
    'the unselected title is dark and semi-bold')
})

test('clicking a menu row highlights the page it opens, not only the group', () => {
  // The shown scenario's row carries the active tint alongside its outcome group's head tint —
  // the click marks the page — and the intro page is the only view that clears the row mark.
  assert.ok(html.includes('function markActiveRow'), 'the script marks the shown row')
  assert.ok(html.includes('markActiveRow(code)'), 'selectScenario marks the clicked row')
  assert.ok(html.includes('function markActiveGroup'), 'the script tints the outcome group too')
  assert.ok(html.includes('markActiveGroup(section.dataset.outcome)'), 'selectScenario marks the group')
  assert.equal((html.match(/markActiveRow\(''\)/g) ?? []).length, 1,
    'the intro page is the only view that clears the row mark')
  assert.match(html, /\.menu-example\.active \{ background: var\(--accent-tint\); \}/, 'the active row is tinted')
  assert.match(html, /\.menu-example\.active \.menu-title \{ color: var\(--accent\); font-weight: 600; \}/,
    'and its title takes the accent')
})

test('the menu rides a hamburger on mobile and the live link leaves the card there', () => {
  // On small screens the rail is a drawer behind a hamburger (fixed top-left) over a dimmed
  // backdrop; picking a row, the intro item, the backdrop or Escape closes it, so a phone lands
  // on the card it chose. On desktop the burger and the backdrop are display:none — the rail is
  // always in the grid there. The live review UI button is a desktop affordance: the mobile
  // media block hides it, nothing more.
  assert.ok(html.includes('id="menu-burger"'), 'the hamburger exists')
  assert.ok(html.includes('aria-controls="site-menu"'), 'it names the rail it toggles')
  assert.ok(html.includes('id="site-menu"'), 'the rail carries the id the hamburger names')
  assert.ok(html.includes('function setMenuOpen'), 'one function owns the drawer state')
  assert.ok(html.includes("burger.addEventListener('click', () => setMenuOpen(!menuRail.classList.contains('open')))"),
    'the hamburger toggles the drawer')
  assert.ok(html.includes("menuBackdrop.addEventListener('click', () => setMenuOpen(false))"),
    'the backdrop closes the drawer')
  assert.ok(html.includes("if (event.key === 'Escape') setMenuOpen(false)"), 'Escape closes the drawer')
  // The handler's own close is the `})` at its line indent — the selectScenario call inside
  // ends with `})` mid-line, which must not end the capture early.
  const rowHandler = html.match(/row\.addEventListener\('click', \(\) => \{[\s\S]*?\n    \}\)/)[0]
  assert.ok(rowHandler.includes('setMenuOpen(false)'), 'picking a row closes the drawer on the way')
  assert.match(html, /\.menu-burger \{ display: none; \}/, 'desktop hides the hamburger')
  assert.match(html, /@media \(max-width: 820px\) \{[\s\S]*?\.menu-burger \{ display: inline-flex;/,
    'mobile shows the hamburger')
  assert.ok(html.includes('.sidebar.open { transform: none; }'), 'the drawer slides in when open')
  assert.ok(html.includes('.menu-backdrop.open { display: block;'), 'the backdrop dims the page when open')
  assert.match(html, /@media \(max-width: 820px\) \{[\s\S]*?\.live-link \{ display: none; \}/,
    'mobile hides the live UI button')
})

test('the live page is the self-contained review app in read-only example mode', () => {
  assert.ok(liveHtml.includes('Read-only generated docs example'))
  assert.ok(liveHtml.includes('generated example'))
  assert.ok(liveHtml.includes('read only'))
  assert.ok(liveHtml.includes('exampleMode'))
  assert.doesNotMatch(liveHtml, /<script\s+src=/i)
  assert.doesNotMatch(liveHtml, /<link\s+rel=["']stylesheet/i)
  assert.equal((html.match(/class="live-link"/g) ?? []).length, EXAMPLES.length)
})

test('code panels are coloured by the inlined microlighter, every catalog language', () => {
  assert.ok(html.includes('window.microlighter = (function'),
    'the vendored highlighter (DEC-043) is inlined, not linked')
  // The four grammars the vendored asset lacks are merge-syntax's own registrations.
  for (const name of ['python', 'csharp', 'c3', 'zig']) {
    assert.ok(html.includes(`register('${name}'`), `the demo grammar for ${name} is inlined`)
  }
  // TypeScript and J# ride JavaScript and Java (the DEC-043 same-family rule).
  assert.match(html, /languageAliases: \{ typescript: 'javascript', jsharp: 'java' \}/)
  // microlighter renders through CSS.highlights: the theme rules must ride the page too.
  assert.ok(html.includes('::highlight(keyword)'))
  assert.ok(html.includes('--syntax-keyword:'))
  // base, ours and theirs always; the result panel carries one whenever there IS a candidate
  // text — a no-candidate result renders prose, not code.
  const codeWithLanguage = (html.match(/<pre><code data-language="/g) ?? []).length
  const expectedPanels = snapshot.examples.reduce(
    (sum, entry) => sum + 3 + (entry.result.text === null ? 0 : 1), 0)
  assert.equal(codeWithLanguage, expectedPanels)
})

test('the git merge view offers three diff modes on every card', () => {
  // The git merge conflict view is the main reason the project exists: EVERY mcc card carries
  // it, with buttons switching between git's markers, the unified base→branch diff, and the
  // side-by-side of the two branches — three buttons and three views per example, exactly.
  assert.equal((html.match(/class="git-mode"/g) ?? []).length, EXAMPLES.length * 3)
  for (const mode of ['markers', 'unified', 'side-by-side']) {
    assert.equal((html.match(new RegExp(`data-git-mode="${mode}"`, 'g')) ?? []).length, EXAMPLES.length,
      `one ${mode} view per example`)
  }
  // The mode switcher rides IN the verdict title bar — one bar per panel, buttons inside the h4,
  // no dedicated row eating space from the view.
  const heads = html.match(/<h4 class="git-head">[\s\S]*?<\/h4>/g) ?? []
  assert.equal(heads.length, EXAMPLES.length, 'one title bar per git panel')
  for (const head of heads) {
    assert.ok(head.includes('class="git-modes"'), 'the mode buttons sit inside the title bar')
  }
  // The side-by-side of the two branches is the DEFAULT view: its button starts pressed and its
  // pane starts visible, while markers and unified start hidden behind their buttons.
  assert.equal((html.match(/data-mode="side-by-side" aria-pressed="true"/g) ?? []).length, EXAMPLES.length)
  assert.equal((html.match(/<pre data-git-mode="markers" hidden>/g) ?? []).length, EXAMPLES.length)
  assert.equal((html.match(/<div class="git-view" data-git-mode="unified" hidden>/g) ?? []).length, EXAMPLES.length)
  // The mode switcher rides the page script: buttons flip aria-pressed and the matching view.
  assert.ok(html.includes('view.hidden = view.dataset.gitMode !== mode'), 'the buttons switch views')
  // The choice is remembered while moving through examples: saved like the language preference
  // and applied to every panel the moment it changes.
  assert.ok(html.includes('merge-syntax.docs.gitMode'), 'the mode choice has a storage key')
  assert.ok(html.includes('function setGitMode'), 'and one function applies it everywhere')
  assert.ok(html.includes('localStorage.setItem(GIT_MODE_KEY, mode)'), 'persisted on click')
  assert.ok(html.includes('localStorage.getItem(GIT_MODE_KEY)'), 'restored on load')
  // A clean textual merge is tinted differently from a conflict. Every catalog fixture is now a
  // genuine git failure (the one-sided scenario's clean-merge variants were inconsistent fixtures,
  // reshaped into the fusion case that conflicts under git), so every card renders the conflict
  // verdict; the clean shape is the renderer's other branch, pinned here so its tint stays honest.
  assert.ok(html.includes('git stops with markers'), 'conflict verdicts render')
  const cleanRendered = renderExample(
    { ...EXAMPLES[0], gitMerge: { conflicted: false, conflicts: 0, exitCode: 0, text: EXAMPLES[0].base } },
    { kind: 'AUTO', strategy: 'FORMATTING_EQUIVALENT', text: EXAMPLES[0].base, explanation: '', evidence: [], diagnostics: [] },
  )
  assert.ok(cleanRendered.includes('clean merge'), 'the renderer produces the clean verdict shape')
})

test('the diff modes render real diffs from the real git merge-file', () => {
  // A genuine conflict fixture through the ACTUAL `git merge-file` and then through the
  // renderer: the markers view carries git's markers, the unified view carries +/− lines per
  // branch, and the side-by-side pairs the two branches' differing lines.
  const example = EXAMPLES.find((candidate) => candidate.id === 'classic-git-both-add-imports-java')
  const dir = join(process.cwd(), '.tmp', 'docs-test-git', example.id)
  mkdirSync(dir, { recursive: true })
  try {
    writeFileSync(join(dir, 'ours'), example.ours)
    writeFileSync(join(dir, 'base'), example.base)
    writeFileSync(join(dir, 'theirs'), example.theirs)
    const run = Bun.spawnSync(['git', 'merge-file', '-p', join(dir, 'ours'), join(dir, 'base'), join(dir, 'theirs')],
      { stdio: ['ignore', 'pipe', 'ignore'] })
    assert.ok(run.exitCode > 0, 'the fixture genuinely conflicts under classic git')
    const withGit = {
      ...example,
      gitMerge: {
        text: run.stdout.toString(),
        exitCode: run.exitCode,
        conflicted: run.exitCode > 0,
        conflicts: run.exitCode,
        matchesExpected: run.stdout.toString() === example.expectedText,
      },
    }
    const rendered = renderExample(withGit, {
      kind: 'AUTO',
      strategy: 'IMPORT_SET_RECONCILIATION',
      text: example.expectedText,
      explanation: '',
      evidence: [],
      diagnostics: [],
    })
    assert.ok(rendered.includes('git-marker git-ours'), 'markers view tints git\'s <<<<<<< line')
    assert.ok(rendered.includes('data-git-mode="unified"'), 'unified view present')
    assert.ok(rendered.includes('diff-add'), 'unified view marks added lines')
    assert.ok(rendered.includes('data-git-mode="side-by-side"'), 'side-by-side view present')
    assert.ok(rendered.includes('sbs-cell diff-del'), 'side-by-side marks the ours line the branches disagree on')
    assert.ok(rendered.includes('sbs-cell diff-add'), 'side-by-side marks the theirs line they disagree with')
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('the git panel sits at the bottom of every card and shows the fixture\'s own conflict', async () => {
  // The git merge view is the card's punchline and its bottom: after the result and evidence,
  // before the meta line, on every card.
  const cards = html.split('<article class="example"').slice(1)
  assert.equal(cards.length, EXAMPLES.length)
  for (const card of cards) {
    const gitAt = card.indexOf('code-panel git-panel')
    const resultAt = card.indexOf('code-panel result-panel')
    const metaAt = card.indexOf('class="example-meta"')
    assert.ok(gitAt > resultAt && gitAt < metaAt, 'the git merge view is the card bottom')
  }
  // Every scenario's demo'd fixture IS the git failure: classic git stops with markers on the same
  // three inputs the resolver demos, so the card never needs a companion fixture to manufacture a
  // failure. The companion crutch is gone from the catalog (carrying === 0), no companion panel
  // renders, and each fixture genuinely conflicts on its own. This is the honest shape the split
  // scenarios were reshaped into.
  const snapshot = await Bun.file(new URL('../docs/site/examples.json', import.meta.url)).json()
  const gitById = new Map(snapshot.examples.map((entry) => [entry.id, entry.gitMerge]))
  const carrying = EXAMPLES.filter((example) => example.gitCompanion).length
  assert.equal(carrying, 0, 'no scenario leans on a companion fixture anymore')
  for (const example of EXAMPLES) {
    const git = gitById.get(example.id)
    assert.ok(git && git.conflicted, `${example.id}: the demo'd fixture itself conflicts under git`)
  }
  assert.equal((html.match(/git stops with markers on the companion/g) ?? []).length, 0,
    'no companion panel renders')
})

test('fixture text is escaped in generated code panels', () => {
  const example = {
    ...EXAMPLES[0],
    title: '<script>bad()</script>',
    base: 'class A { String x = "</script><script>bad()</script>"; }',
  }
  const result = {
    kind: 'AUTO',
    strategy: 'FORMATTING_EQUIVALENT',
    text: example.base,
    explanation: 'uses </script> safely',
    evidence: ['<img src=x onerror=bad()>'],
    diagnostics: [],
  }
  const rendered = renderExample(example, result)

  assert.doesNotMatch(rendered, /<script>bad\(\)<\/script>/)
  assert.doesNotMatch(rendered, /<img src=x/)
  assert.match(rendered, /&lt;script&gt;bad\(\)&lt;\/script&gt;/)
  assert.match(rendered, /&lt;img src=x onerror=bad\(\)&gt;/)
})
