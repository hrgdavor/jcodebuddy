#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { EXAMPLES, liveFilePathFor, mergeScenarioKey } from '../examples/cases.js'
import { escapeHtml, renderExample, LANGUAGE_LOGOS, languageIconSvg } from '../src/docs.js'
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
  assert.ok(html.includes('/^#(mcc\\d{4})(?:\\/([a-z]+))?(?:\\/([a-z-]+))?$/'),
    'the hash grammar is pinned: #mccXXXX[/lang][/variant]')
  // The language choice rides the address too: a bare #<language> names the scope and the
  // introduction view, and a pick rewrites the shown scenario's segment.
  assert.ok(html.includes('/^#([a-z]+)$/'), 'a bare language hash is parsed')
  assert.ok(html.includes('function languageFromHash'), 'the bare language hash has a reader')
  assert.ok(
    html.includes("langHash = '#' + visible.dataset.code + '/' + language + (variant ? '/' + variant : '')"),
    'the language choice rides the address, the selected variant included')
  assert.ok(html.includes("scenarioHash += '/' + variant"), 'the selected variant rides the address')
  assert.ok(html.includes('candidate.dataset.variant === scenario.variant'),
    'an incoming variant hash picks its tab')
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
  // The menu is ONE FLAT row per scenario code in case-number order, and the right pane has ONE
  // section per code with a tab per language variant of that merge.
  const scenarios = new Map()
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (!scenarios.has(scenario)) {
      scenarios.set(scenario, { code: example.code, langs: new Set(), variants: false })
    }
    const entry = scenarios.get(scenario)
    entry.langs.add(example.language)
    entry.variants = entry.variants || Boolean(example.variant)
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
      assert.ok(html.includes(`data-language-panel="${language}"`), `${scenario}:${language} panel`)
      // Tabs exist only for variants: a variant-less case carries panels but no tabs.
      if (entry.variants) {
        assert.ok(html.includes(`data-language-tab="${language}"`), `${scenario}:${language} tab`)
      }
    }
  }
  // Tabs exist only for cases that carry variants, and inside them one tab per shape: the
  // language folder's own fixture included (mcc0009 shows one per language and shape). A
  // variant-less case carries no tab row at all; panels stay one per catalog entry.
  const variantScenarioKeys = new Set(
    EXAMPLES.filter((example) => example.variant).map((example) => mergeScenarioKey(example)))
  assert.equal((html.match(/class="language-tab"/g) ?? []).length,
    EXAMPLES.filter((example) => variantScenarioKeys.has(mergeScenarioKey(example))).length)
  assert.equal((html.match(/class="language-panel"/g) ?? []).length, EXAMPLES.length)
  const mcc0002 = html.slice(html.indexOf('id="scenario-mcc0002"'), html.indexOf('id="scenario-mcc0003"'))
  assert.ok(mcc0002.includes('data-has-variants="false"'), 'a case without variants says so')
  assert.ok(!mcc0002.includes('class="language-tab"'), 'a case without variants carries no tab row')
  const mcc0009Section = html.slice(html.indexOf('id="scenario-mcc0009"'), html.indexOf('</main>'))
  assert.ok(mcc0009Section.includes('data-has-variants="true"'), 'the variants case says so')
  assert.ok(mcc0009Section.includes('class="language-tabs"'), 'the variants case carries its tab row')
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

test('a case with variants shows each variant as its own labelled card and its own tab', () => {
  // The variants are the scenario's shape studies: one scenario code, one mcc entry, a card
  // each - and the badge is what tells the reader which shape the card underneath is. Every
  // variant carries its own tab and panel; a case without variants carries neither.
  const variants = EXAMPLES.filter((example) => example.variant)
  assert.ok(variants.length > 0, 'the catalog carries at least one variant')
  assert.equal((html.match(/class="variant-badge"/g) ?? []).length, variants.length,
    'every variant card is labelled')
  for (const example of variants) {
    assert.ok(html.includes(`data-variant="${example.variant}"`), example.id)
    assert.ok(html.includes(`variant · ${example.variantLabel}`), example.id)
  }
  // The tabs are the variants: mcc0009's variants are three shapes in each of the eight
  // languages - twenty-four tabs, each naming the shape it studies, each with its own panel.
  assert.equal((html.match(/data-tabpanel="java\|raw-term"/g) ?? []).length, 1,
    'mcc0009 carries its raw-term variant as its own tab panel')
  assert.equal((html.match(/data-tabpanel="java\|two-disjuncts-refusal"/g) ?? []).length, 1,
    'mcc0009 carries its boundary variant as its own tab panel')
  assert.ok(html.includes('>fold by named clause</button>'),
    'the first shape tab names its shape, not its language')
  assert.ok(html.includes('>raw-term fold</button>'), 'the variant tab names its shape, not its language')
  assert.ok(html.includes('>boundary: two disjuncts</button>'),
    'the boundary tab names its shape, not its language')
  assert.doesNotMatch(html, /Java · /, 'no tab carries a language name')
  // The dots belong to each TAB: exactly one per tab, the level its own variant decides, and no
  // combined dot row anywhere - the menu row holds the union, each card its one dot.
  const mcc0009 = html.slice(html.indexOf('id="scenario-mcc0009"'), html.indexOf('</main>'))
  const tabRow = (mcc0009.match(/<div class="language-tabs"[\s\S]*?<\/div>/) ?? [''])[0]
  assert.ok(!tabRow.includes('section-levels'), 'the tab row carries no combined dot row')
  const tabButtons = tabRow.match(/<button[\s\S]*?<\/button>/g) ?? []
  assert.equal(tabButtons.length, EXAMPLES.filter((example) => example.code === 'mcc0009').length,
    'mcc0009 carries one tab per language and shape')
  for (const tab of tabButtons) {
    assert.equal((tab.match(/class="level-icon"/g) ?? []).length, 1, 'each tab carries exactly one dot')
  }
  assert.ok(tabButtons[0].includes('var(--suggestion)') && tabButtons[1].includes('var(--suggestion)')
    && tabButtons[2].includes('var(--manual)'), 'each tab carries its own variant\'s level')
  assert.match(html, /\.language-tab \.level-icon \{ margin-right: 6px; \}/,
    'the tab dot leads its label')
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

test('the menu is one flat list ordered by case number with a search box', () => {
  // The grouping heads are gone: the rail is ONE flat list in case-number order, one row per mcc
  // code, with a search box above it filtering the rows by title, code or language name. The
  // family still rides the cards' eyebrows and the byline count, not the menu.
  const menuHtml = html.slice(html.indexOf('<nav'), html.indexOf('</nav>'))
  assert.equal((menuHtml.match(/class="menu-group"/g) ?? []).length, 0, 'the group heads are gone')
  assert.doesNotMatch(html, /class="menu-family"/, 'the family heads are gone')
  const codes = [...menuHtml.matchAll(/class="menu-example" data-code="(mcc\d{4})"/g)].map((m) => m[1])
  const expected = [...new Set(EXAMPLES.map((example) => example.code))].sort()
  assert.deepEqual(codes, expected, 'one row per mcc code, ordered by case number')
  assert.equal((menuHtml.match(/class="menu-example"/g) ?? []).length, codes.length,
    'one row per mcc code, never one per variant')
  // The right pane follows the same order: the menu row and its section never disagree.
  const sectionCodes = [...html.matchAll(/id="scenario-(mcc\d{4})" data-code="(mcc\d{4})"/g)].map((m) => m[1])
  assert.deepEqual(sectionCodes, expected, 'the sections follow the menu order')
  // The section header has no rule above it and no amber eyebrow: the h2 opens with the mcc code
  // as a gray span, and the family label rides only the cards' eyebrows and the byline.
  assert.doesNotMatch(html, /border-top: 2px solid var\(--ink\)/, 'no rule above the section header')
  assert.doesNotMatch(html, /<header class="family-header">\s*<p class="eyebrow">/,
    'the header carries no eyebrow above the title')
  assert.match(html, /<h2 id="scenario-mcc0009-title"><span class="section-code">mcc0009<\/span>/,
    'the code is the title\'s first words')
  assert.match(html, /\.family-header h2 \.section-code \{ color: var\(--muted\); \}/,
    'the code inside the title is gray')
  assert.ok(menuHtml.includes('id="menu-search"'), 'the search box rides above the list')
  assert.ok(menuHtml.includes('id="menu-empty"'), 'the empty-list note exists')
  // A non-empty query hides only the rows it does not match; the language scope hides NOTHING -
  // unavailable cases stay on the rail disabled and without their level dots, and clicking one
  // does nothing.
  assert.ok(html.includes("row.classList.toggle('scope-hidden', !searchOk)"),
    'search hides only the rows it does not match')
  assert.ok(html.includes("const available = selectedLanguage !== '' && row.dataset.languages.split(',').includes(selectedLanguage)"),
    'the scope decides availability, not visibility')
  assert.ok(html.includes('levels.hidden = !available'), 'unavailable cases lose their dots')
  assert.ok(html.includes("if (!row.dataset.languages.split(',').includes(selectedLanguage)) {")
    && html.includes('openRowLanguages(row)'),
    'a click on an unavailable case opens its language popover')
  assert.match(html, /\.menu-levels\[hidden\] \{ display: none; \}/, 'hidden dots take no space')
  // Every row carries its search text; the row label and its languages ride it.
  for (const match of menuHtml.matchAll(/data-code="(mcc\d{4})"[\s\S]*?data-search="([^"]*)"/g)) {
    assert.ok(match[2].includes(match[1]), `${match[1]}: the search text carries the code`)
  }
  const mcc0015Search = (menuHtml.match(/data-code="mcc0015"[\s\S]*?data-search="([^"]*)"/) ?? ['', ''])[1]
  assert.ok(mcc0015Search.includes('both branches add imports'), 'the search text carries the row label')
  assert.ok(mcc0015Search.includes('java'), 'the search text carries its languages')
  assert.doesNotMatch(html, /class="menu-outcome"/, 'the outcome groups are gone')
  assert.doesNotMatch(html, /data-outcome=/, 'no outcome data rides the menu any more')
  assert.doesNotMatch(html, /class="family-view"/, 'the family views are gone')
  assert.doesNotMatch(html, /class="menu-intro"/, 'the why links are gone')
  assert.doesNotMatch(html, /function showFamily/, 'the script no longer opens family views')
  assert.doesNotMatch(html, /function showIntro\(/, 'the script no longer opens family motivations')
})

test('every case row and section header carries the resolution levels the case reaches', () => {
  // The icons are the categorization: a row shows every level its variants and language variants
  // reach, so a case that automerges in one language and stays manual in another shows both
  // dots. mcc0009 is the pinned example: its variants fold (SUGGESTION) and refuse (MANUAL).
  const menuHtml = html.slice(0, html.indexOf('</nav>'))
  const mcc0009Row = (menuHtml.match(/class="menu-example" data-code="mcc0009"[\s\S]*?<\/button>/) ?? [''])[0]
  assert.ok(mcc0009Row.includes('data-code="mcc0009"'), 'the row exists')
  assert.equal((mcc0009Row.match(/class="level-icon"/g) ?? []).length, 2,
    'the refactored-condition case shows both levels it reaches')
  assert.ok(mcc0009Row.includes('title="Suggested: A candidate merge is proposed; a human accepts it."'),
    'the suggested level\'s icon carries its meaning')
  assert.ok(mcc0009Row.includes('title="Left to a human: No compiler-free rule claims it; a human resolves it."'),
    'the manual level\'s icon carries its meaning')
  const scenarioCount = new Set(EXAMPLES.map(mergeScenarioKey)).size
  const rows = menuHtml.match(/class="menu-example"[\s\S]*?<\/button>/g) ?? []
  assert.equal(rows.length, scenarioCount)
  for (const row of rows) {
    assert.ok((row.match(/class="level-icon"/g) ?? []).length >= 1, 'every row carries its levels')
  }
  // The menu row's dots narrow to the chosen language: every dot carries the languages that
  // reach it and the filter hides the ones the scope excludes, so a single-language test shows a
  // single dot instead of the scenario's union. mcc0015 is the pinned example: java, csharp and
  // jsharp auto-merge it while the other five languages only suggest it.
  assert.ok(html.includes("icon.hidden = !icon.dataset.langs.split(',').includes(selectedLanguage)"),
    'the row dots narrow to the chosen language')
  assert.match(html, /\.level-icon\[hidden\] \{ display: none; \}/, 'a narrowed-out dot takes no space')
  const mcc0015Row = (menuHtml.match(/class="menu-example" data-code="mcc0015"[\s\S]*?<\/button>/) ?? [''])[0]
  const dotLangs = (mcc0015Row.match(/data-langs="[^"]+"/g) ?? [])
    .map((attr) => attr.slice('data-langs="'.length, -1).split(','))
  assert.equal(dotLangs.length, 2, 'mcc0015 carries the union of the two levels it reaches')
  assert.ok(dotLangs.some((langs) => langs.includes('java') && !langs.includes('javascript')),
    'the auto dot is java\'s: java auto-merges mcc0015')
  assert.ok(dotLangs.some((langs) => langs.includes('javascript') && !langs.includes('java')),
    'the suggestion dot is javascript\'s: javascript only suggests mcc0015')
  assert.equal((html.match(/class="section-levels"/g) ?? []).length, 0,
    'the combined dot row is gone: the menu holds the union, tab and card one dot each')
  // Cards: every card shows its own level icon beside its kind pill.
  assert.equal((html.match(/class="result-badges">\s*<span class="level-row"><span class="level-icon"/g) ?? [])
    .length, EXAMPLES.length)
  // The outcome hues are separated by hue AND by lightness, so the dots never blur together:
  // the warm band holds a single bright yellow (review) and suggestion takes blue out of it,
  // leaving red alone in the warm-dark band. The yellow pill carries dark ink - white on
  // yellow fails contrast - while the other pills keep white.
  assert.match(html, /--suggestion: #2563eb;/, 'suggestion is blue, out of the warm band')
  assert.match(html, /--review: #eab308;/, 'review is the warm band\'s single bright yellow')
  assert.match(html, /--manual: #b91c1c;/, 'manual keeps its red')
  assert.match(html, /\.kind-review \{ background: var\(--review\); color: #422006; \}/,
    'the yellow pill carries dark ink')
})

test('the home item and the language selector sit at the menu top, cases disabled until a language', () => {
  // The header is GONE from the examples: the page's introduction exists only behind the
  // top-level HOME menu item, house icon and all. The language chooser sits at the MENU TOP
  // with no label above it - the selection and its name are the label now, larger to take the
  // space the label had - narrowing the whole gallery to one language.
  assert.doesNotMatch(html, /class="hero"/, 'the always-on header is removed from the examples')
  assert.ok(html.includes('id="menu-intro-page"><span class="menu-home-icon"'), 'the home item carries its icon')
  assert.ok(html.includes('</span>home</button>'), 'the top-level item is named home')
  assert.ok(html.includes('class="intro-page" hidden id="intro-page-view"'), 'the intro page starts hidden')
  assert.ok(html.includes('id="menu-language"'), 'the language selector rides the menu top')
  // The control is a custom dropdown, not a native select: a native select cannot render an
  // image inside its options or in its collapsed face. The button face shows the chosen
  // language's mark and name; the not-chosen face asks for one.
  assert.ok(html.includes('class="language-select" id="menu-language"'), 'the selector is a dropdown button')
  assert.ok(html.includes('id="menu-language-current">Choose a language<'), 'the not-chosen face asks')
  assert.doesNotMatch(html, /<select/, 'the language control is not a native select')
  assert.doesNotMatch(html, /menu-language-label/, 'the label above the selector is gone')
  assert.match(html, /\.language-select \{[^}]*font-size: 15px; \}/, 'the selection and its name are larger')
  // Every list entry and the collapsed button's logo source carry the language's mark - the
  // icon tree's inlined svg, or the glyph fallback for a language the tree carries none for.
  for (const language of new Set(EXAMPLES.map((example) => example.language))) {
    assert.ok(html.includes(`id="language-option-${language}"`), `${language}: the list carries it`)
    const mark = languageIconSvg(language)
    const logo = mark
      ? `<span class="language-logo">${mark}</span>`
      : `<span class="language-logo language-glyph">${LANGUAGE_LOGOS[language] ?? ''}</span>`
    assert.ok(html.includes(`<span data-language="${language}" hidden>${logo}`),
      `${language}: the collapsed button clones its mark from here`)
  }
  // No covering modal: with no language chosen the page opens on the introduction with the
  // cases DISABLED, and every click on one opens the language selection instead.
  assert.doesNotMatch(html, /id="language-ask"/, 'the covering ask dialog is gone')
  assert.ok(html.includes("row.setAttribute('aria-disabled', String(!available))"),
    'the cases are disabled while no language is chosen or the case is unavailable')
  assert.ok(html.includes('if (!selectedLanguage) {') && html.includes('setListOpen(true)')
    && html.includes('event.stopPropagation()'),
    'a click on a disabled case opens the language selection and keeps it open')
  // Every click that is not the toggle button or an option dismisses the popover: the list's own
  // padding included, and an option pick dismisses first and lands the choice after it.
  assert.ok(html.includes("const onOption = event.target.closest('.language-list button')")
    && html.includes('if (!languageList.hidden && !onToggle && !onOption) setListOpen(false)'),
    'a click on the list padding, a row or outside dismisses the popover')
  assert.ok(html.includes('setListOpen(false)\n    clearTimeout(languageNoticeTimer)'),
    'the option pick dismisses the popover first')
  // The popover rows carry the selector face's style and size; the shown scenario recedes the
  // languages it lacks; a receded pick announces itself and lands on the introduction in the
  // chosen language under #<language>.
  assert.match(html, /\.language-list button, \.row-languages button \{[^}]*padding: 11px 12px; font-weight: 700;[\s\S]*?font-size: 15px;/,
    'the popover rows carry the button face\'s size')
  assert.match(html, /\.language-list \.language-logo svg, \.row-languages \.language-logo svg \{ width: 18px; height: 18px; \}/,
    'the popover rows carry the button face\'s mark size')
  assert.ok(html.includes('function refreshLanguageOptions') && html.includes('if (open) {\n    refreshLanguageOptions()'),
    'the list narrows to the shown scenario on open and on scenario change')
  assert.match(html, /\.language-list button\.language-option-receded, \.row-languages button\.language-option-receded \{ color: var\(--muted\); \}/,
    'a language with no case for the shown scenario recedes to gray')
  const menuLanguageBlock = html.slice(html.indexOf('<div class="menu-language">'), html.indexOf('<div class="language-logos"'))
  assert.ok(!menuLanguageBlock.includes('language-notice'),
    'the notice is a top-of-screen toast, not a sticky panel under the selector')
  assert.match(html, /\.language-notice \{ position: fixed; top: 14px; left: 50%;/,
    'the notice rides the top of the screen')
  assert.ok(html.includes('setTimeout(() => { languageNotice.hidden = true }, 4000)'),
    'the notice disappears after a few seconds')
  assert.ok(html.includes("'No test for ' + visible.dataset.code + ' in ' + label"),
    'the receded pick names the scenario and the language it redirects to')
  assert.ok(html.includes("showIntroPage({ hash: false })\n      writeViewHash('#' + option.dataset.language)"),
    'the receded pick lands on the introduction in the chosen language')
  // A gray menu row opens a popover anchored to the row: gray for the languages that hold no
  // case for it, navigable for the ones that do - viewing and navigation in one control.
  assert.ok(html.includes('openRowLanguages(row)'), 'a gray row opens its language popover')
  assert.ok(html.includes('function openRowLanguages') && html.includes('function closeRowLanguages'),
    'the row popover has its open and close')
  assert.match(html, /\.row-languages \{ position: fixed; z-index: 61;/, 'the row popover anchors to the viewport')
  assert.ok(html.includes('const code = rowLanguagesCode')
    && html.includes('selectScenario(code, { language: option.dataset.language })'),
    'the row popover navigates to the chosen language, the code captured before the close')
  assert.ok(html.includes("'No test for ' + code + ' in ' + label + '.'"),
    'a gray pick in the row popover says the case has no test there')
  // Neither list scrolls: eight rows fit the selector's face stack without a scrollbar, ever.
  assert.doesNotMatch(html, /\.language-list \{[^}]*max-height/, 'the selector list carries no scrollbar')
  assert.doesNotMatch(html, /\.row-languages \{[^}]*max-height/, 'the row popover carries no scrollbar')
  assert.ok(html.includes("if (!rowLanguages.hidden && !event.target.closest('#row-languages')) closeRowLanguages()"),
    'a click outside the row popover closes it')
  assert.match(html, /\.menu-example\[aria-disabled="true"\] \.menu-title \{ color: var\(--muted\); \}/,
    'the disabled cases recede to the muted grey')
  // The choice is NOT saved in the browser: the hash is its only carrier, so a load without a
  // language in the address forces the selection again.
  assert.doesNotMatch(html, /merge-syntax\.docs\.defaultLanguage/, 'no browser-saved language')
  assert.doesNotMatch(html, /localStorage\.getItem\(STORAGE_KEY\)/, 'nothing is read back on load')
  assert.doesNotMatch(html, /function placePreference/, 'the dual-home placement is gone')
  assert.doesNotMatch(html, /id="float-menu"/, 'the floating icon is gone')
  assert.doesNotMatch(html, /id="float-popover"/, 'the floating popover is gone')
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
    // The dots and the code share the row's corner as ONE group, the dots left of the code.
    assert.ok(row.indexOf('menu-meta') < row.indexOf('menu-levels'), 'the corner wraps dots and code')
    assert.ok(row.indexOf('menu-levels') < row.indexOf('menu-code'), 'the dots sit left of the code')
  }
  assert.match(html, /\.menu-meta \{ position: absolute; right: 8px; bottom: 4px; display: inline-flex;\n  align-items: center; gap: 6px; \}/,
    'the corner holds the dots and the code in one bottom-right group')
  assert.match(html, /\.menu-code \{ font: 500 10\.5px\/1\.5 ui-monospace, monospace; color: #9ca3af; \}/,
    'the code recedes into a light grey inside the corner')
  assert.doesNotMatch(html, /\.menu-title \{[^}]*white-space/, 'the title wraps across lines')
  assert.doesNotMatch(html, /\.menu-title \{[^}]*text-overflow/, 'the title is never truncated')
  assert.match(html, /\.menu-title \{[^}]*color: #030712; font-weight: 600; \}/,
    'the unselected title is dark and semi-bold')
})

test('clicking a menu row highlights the page it opens', () => {
  // The shown scenario's row carries the active tint — the click marks the page — and the intro
  // page is the only view that clears the row mark. The group tinting is gone with the grouping.
  assert.ok(html.includes('function markActiveRow'), 'the script marks the shown row')
  assert.ok(html.includes('markActiveRow(code)'), 'selectScenario marks the clicked row')
  assert.doesNotMatch(html, /markActiveGroup/, 'the group tinting is gone with the grouping')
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
  const rowHandler = html.match(/row\.addEventListener\('click', \(event\) => \{[\s\S]*?\n    \}\)/)[0]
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
