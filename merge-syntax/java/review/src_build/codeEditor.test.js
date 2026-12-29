#!/usr/bin/env bun
/**
 * The pure parts of `src/codeEditor.js`: the renderer decision, the WebGL2 probe, the theme and
 * font fallbacks, the editor state, the dimming toggle's range rule, and the mount guard.
 *
 * <p>The guard is the point of this file: under `bun test` there is no DOM, and the module must
 * stay importable and callable anyway — `mountCodeEditor` returns `null` without touching one,
 * and the canvas package is a dynamic import inside the canvas branch, so its top-level
 * `Element.prototype` access never runs here. What needs a real browser (a mounted view, a GPU)
 * is deliberately NOT asserted here; the fallback rules that decide it are.</p>
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  blockCodeReplacement,
  canUseCanvas,
  canvasFont,
  canvasTheme,
  classMarkField,
  classMarkSet,
  currentAlignment,
  dimDecorationSet,
  dimField,
  currentDimming,
  currentRenderMode,
  editorExtensions,
  editorStateFor,
  getBlockCode,
  jumpScrollLine,
  jumpScrollRow,
  lineHeightPxOf,
  lineAtClientYOf,
  mountCodeEditor,
  paneDecorations,
  pickRenderer,
  pushCodeToEditor,
  rowHeightOf,
  sameSpacerMap,
  scrollbarThumbTravel,
  setAlignment,
  setBlockCode,
  setClassMarks,
  setDimRanges,
  setDimming,
  setRenderMode,
  subtractRanges,
  topVisibleLineOf,
  updateCodeEditor,
} from '../src/codeEditor.js'
import { EDITOR_RENDER_STORAGE_KEY } from '../src/renderMode.js'
import { EditorState } from '@codemirror/state'
import { EditorView } from '@codemirror/view'

/** A Storage stand-in: the module only ever calls getItem and setItem. */
const fakeStorage = (initial = {}) => {
  const data = { ...initial }
  return {
    getItem: (key) => (key in data ? data[key] : null),
    setItem: (key, value) => {
      data[key] = String(value)
    },
    data,
  }
}

/** Run `body` with the two globals the probe asks for, restored whatever happens. */
function withProbeGlobals(documentValue, webglValue, body) {
  const hadDocument = 'document' in globalThis
  const hadWebgl = 'WebGL2RenderingContext' in globalThis
  try {
    globalThis.document = documentValue
    globalThis.WebGL2RenderingContext = webglValue
    body()
  } finally {
    if (!hadDocument) delete globalThis.document
    if (!hadWebgl) delete globalThis.WebGL2RenderingContext
  }
}

test('pickRenderer: the canvas only when the mode allows it AND the probe passes', () => {
  assert.equal(pickRenderer({ mode: 'canvas', canvasOk: true }), 'canvas')
  assert.equal(pickRenderer({ mode: 'canvas', canvasOk: false }), 'dom', 'no GPU, no canvas')
  assert.equal(pickRenderer({ mode: 'dom', canvasOk: true }), 'dom', 'an explicit dom opt-out wins over a GPU')
})

test('canUseCanvas is false without a DOM or without WebGL2 — the headless answer', () => {
  // The test process itself: no document at all, so the probe must answer false before it asks
  // for anything. This is the guard that keeps `bun test` away from the DOM.
  assert.equal(typeof globalThis.document, 'undefined')
  assert.equal(canUseCanvas({}), false)
})

test('canUseCanvas: the WebGL2 probe decides, and the probe context is released', () => {
  const WebGL2 = function WebGL2RenderingContext() {}
  let released = false
  const context = {
    getExtension: (name) => (name === 'WEBGL_lose_context' ? { loseContext: () => { released = true } } : null),
  }
  withProbeGlobals(
    { createElement: () => ({ getContext: (kind) => (kind === 'webgl2' ? context : null) }) },
    WebGL2,
    () => {
      assert.equal(canUseCanvas({}), true, 'a webgl2 context and a parent: canvas is usable')
      assert.equal(released, true, 'the probe context is released, so probing costs nothing')
      assert.equal(canUseCanvas(null), false, 'nothing to mount into is no')
    },
  )
  withProbeGlobals({ createElement: () => ({ getContext: () => null }) }, WebGL2, () => {
    assert.equal(canUseCanvas({}), false, 'no webgl2 context is no')
  })
  withProbeGlobals({ createElement: () => { throw new Error('no canvas here') } }, WebGL2, () => {
    assert.equal(canUseCanvas({}), false, 'a throwing probe is a false, never an exception')
  })
  withProbeGlobals({ createElement: () => ({ getContext: () => ({}) }) }, undefined, () => {
    assert.equal(canUseCanvas({}), false, 'without the WebGL2 implementation there is nothing to ask')
  })
})

test('the canvas theme and font fall back when there is no computed style to read', () => {
  // Headless: no getComputedStyle, so every colour is the fallback — and the function form keeps
  // the base theme's highlight specs, which is where the canvas colours Java tokens from.
  const theme = canvasTheme(null)({ background: '#base', foreground: '#fg', highlight: ['spec'] })
  assert.equal(theme.dark, false)
  assert.equal(theme.background, '#base', 'the base colour survives when no page variable sets one')
  assert.equal(theme.foreground, '#fg')
  assert.deepEqual(theme.highlight, ['spec'], 'the highlight specs are kept, not replaced')
  assert.equal(theme.cursor, '#526fff', 'the page fallback for the caret')
  assert.deepEqual(canvasFont(null), { family: 'monospace', size: 13 })
})

test('the canvas theme carries the dimming classes the canvas renderer resolves decorations by', () => {
  // canvas-view reads a decoration's classes through the theme's `classes` map, and supports
  // colour and background for them — not opacity — so the dimmed line is drawn in a muted colour.
  const theme = canvasTheme(null)({ background: '#base', classes: { 'custom-thing': { color: 'red' } } })
  assert.equal(theme.classes['cm-dimmed'].color, '#a9a9a8', 'the ~35% blend of foreground over background')
  // The active change's blue — the same value the DOM compound rules read via --cm-block-tint,
  // so the selection stands out identically in either renderer.
  assert.equal(theme.classes['cm-block-focus'].background, 'rgba(47, 111, 235, 0.18)')
  assert.deepEqual(theme.classes['custom-thing'], { color: 'red' }, 'the base theme\'s own classes survive')
  // The scroll marker is NOT a theme class any more (the ask of 2026-12-26, second report: the
  // underline was too noisy): it moved to a gutter icon (ClassMark), which the canvas draws from
  // MARK_COLORS through the marker's own toCanvas — no theme entry to resolve.
  assert.equal(theme.classes['cm-class-trivial'], undefined)
  assert.equal(theme.classes['cm-class-tool'], undefined)
  assert.equal(theme.classes['cm-class-conflict'], undefined)
})

test('the dimming builder makes line-class marks that map through edits', () => {
  const set = dimDecorationSet([
    { from: 0, to: 3, className: 'cm-dimmed' },
    { from: 3, to: 6, className: 'cm-block-focus' },
    // The gutter mark (classes.js) is NOT a decoration class: the tint decoration carries
    // className alone, the icon rides the gutter column. An extra field on the range must not
    // leak into the class string — the tint classes' exact comparisons stay exact.
    { from: 6, to: 9, className: 'cm-change-focus', mark: 'tool' },
    { from: 9, to: 12, className: 'cm-change-focus', mark: 'conflict' },
  ])
  const seen = []
  set.between(0, 100, (from, to, value) => {
    seen.push([from, to, value.spec.class])
    return true
  })
  assert.deepEqual(seen, [
    [0, 3, 'cm-dimmed'],
    [3, 6, 'cm-block-focus'],
    [6, 9, 'cm-change-focus'],
    [9, 12, 'cm-change-focus'],
  ])
  // An edit BEFORE the block shifts both ranges with it: the dimming follows the text.
  const base = EditorState.create({ doc: 'l1\nl2\nl3\nl4\nl5' })
  const mapped = set.map(base.update({ changes: { from: 0, to: 0, insert: 'xx\n' } }).changes)
  let firstFrom = null
  mapped.between(0, 100, (from) => {
    if (firstFrom === null) firstFrom = from
    return true
  })
  assert.equal(firstFrom, 3, 'the line that was dimmed at 0 is dimmed at 3 after the insert')
  // Ranges that are not sane are dropped rather than decorating nothing.
  const dropped = dimDecorationSet([
    { from: 5, to: 2, className: 'x' },
    { from: 0, to: 1 },
    { from: 0, to: 1, className: '' },
    { from: NaN, to: 1, className: 'x' },
  ])
  let count = 0
  dropped.between(0, 10, () => {
    count++
    return true
  })
  assert.equal(count, 0)
  assert.equal(dimDecorationSet(null).size, 0, 'no dimming is an empty set, not a crash')
})

test('classMarkSet drops one icon per LINE of every region and skips what it cannot draw', () => {
  // The gutter marker's geometry (the ask of 2026-12-26, sixth report): the region's tint is
  // rather thin, so the icon rides EVERY line of the region — not just its first. Two ranges
  // covering one line share one icon (canvas draws at most one marker per line per column; the
  // DOM would stack two) and the FIRST wins: blocks are pushed before hunks, so the dot outranks.
  const doc = 'aaa\nbbb\nccc\n'
  const set = classMarkSet([
    { from: 4, to: 7, mark: 'tool' }, // line 1 ('bbb') — the class dot
    { from: 0, to: 7, mark: 'insert' }, // lines 0-1 — line 0's arrow, line 1 already taken
    { from: 8, to: 11, mark: 'nonsense' }, // not in the vocabulary — skipped
    { from: 8, to: 11 }, // no mark — skipped
    { mark: 'insert' }, // no offset — skipped
  ], doc)
  const seen = []
  set.between(0, 20, (from, to, value) => {
    seen.push([from, to, value.mark])
    return true
  })
  assert.deepEqual(seen, [
    [0, 0, 'insert'],
    [4, 4, 'tool'],
  ], 'line 0 the arrow, line 1 the dot — first range wins the overlap')
  // One icon per line of a single region: lines 0 and 1 both carry the arrow.
  const multiSeen = []
  classMarkSet([{ from: 0, to: 7, mark: 'insert' }], doc).between(0, 20, (from, to, value) => {
    multiSeen.push([from, value.mark])
    return true
  })
  assert.deepEqual(multiSeen, [[0, 'insert'], [4, 'insert']], 'every line of the region')
  assert.equal(classMarkSet(null, doc).size, 0)
  assert.equal(classMarkSet([], doc).size, 0)
  assert.equal(classMarkSet([{ from: 0, mark: 'insert' }], null).size, 0, 'no document, no icons')
})

test('the pane picks the glyph: result arrows, sides plus/minus, dots everywhere', () => {
  // The ask of 2026-12-26, third report: the arrows/dots are the result editor's; ours and
  // theirs depict plus minus for the simple insertion or deletion. The PLACEMENT is already
  // presence-aware for free — a range sits on the lines where the pane carries them and at the
  // anchor where it does not — so the glyph is all the pane changes.
  const marks = [
    { from: 0, mark: 'insert' },
    { from: 4, mark: 'delete' },
    { from: 8, mark: 'tool' },
    { from: 12, mark: 'conflict' },
  ]
  const doc = 'aaa\nbbb\nccc\nddd\n'
  const glyphsOf = (pane) => {
    const seen = []
    classMarkSet(marks, doc, pane).between(0, 20, (from, to, value) => {
      seen.push(value.glyph)
      return true
    })
    return seen
  }
  assert.deepEqual(glyphsOf('result'), ['←', '→', '●', '●'])
  assert.deepEqual(glyphsOf('ours'), ['+', '-', '●', '●'])
  assert.deepEqual(glyphsOf('theirs'), ['+', '-', '●', '●'])
  assert.deepEqual(glyphsOf(undefined), ['←', '→', '●', '●'], 'no pane side: the result set')
  assert.deepEqual(glyphsOf('diff'), ['←', '→', '●', '●'], 'an unknown pane falls back to the arrows')
})

test('a side pane carries no icon at the change\'s anchor — the side did not contribute', () => {
  // The ask of 2026-12-26, fourth report: an empty range (allChangesRanges tags it `anchor`)
  // means the side carries none of the change's lines — it did not contribute — so a +/− there
  // would mark a line the side never had. The result pane keeps its arrow at the anchor: → is
  // the merge's own story, lines left the result, told in the document the arrows describe.
  const doc = 'aaa\nbbb\nccc\nddd\n'
  const marks = [
    { from: 0, to: 0, mark: 'insert', anchor: true }, // an insertion this pane carries no lines of
    { from: 4, to: 7, mark: 'delete' },               // the pane carries the deleted line
    { from: 8, to: 8, mark: 'insert', anchor: true }, // a second anchor, another line
  ]
  const glyphsOf = (pane) => {
    const seen = []
    classMarkSet(marks, doc, pane).between(0, 20, (from, to, value) => {
      seen.push([from, value.glyph])
      return true
    })
    return seen
  }
  assert.deepEqual(glyphsOf('ours'), [[4, '-']], 'the anchor pluses are gone, the carried line keeps its minus')
  assert.deepEqual(glyphsOf('theirs'), [[4, '-']])
  assert.deepEqual(
    glyphsOf('result'),
    [[0, '←'], [4, '→'], [8, '←']],
    'result keeps every arrow, anchor included',
  )
})

test('classMarkField rebuilds on the selection effect and maps icons through edits', () => {
  const field = classMarkField([{ from: 4, mark: 'insert' }], 'aaa\nbbb\nccc\n')
  const state = EditorState.create({ doc: 'aaa\nbbb\nccc\n', extensions: [field] })
  let at = null
  state.field(field).between(0, 20, (from) => {
    at = from
    return false
  })
  assert.equal(at, 4, 'the icon sits at line 1\'s start')
  // An edit BEFORE the line shifts the icon with it: the mark follows the text.
  const mapped = state.update({ changes: { from: 0, to: 0, insert: 'xx\n' } }).state.field(field)
  let shifted = null
  mapped.between(0, 30, (from) => {
    shifted = from
    return false
  })
  assert.equal(shifted, 7, 'the line that held the icon at 4 holds it at 7 after the insert')
  // The selection effect rebuilds the set from the fresh range list, against the live document.
  const rebuilt = state.update({ effects: setClassMarks.of([{ from: 8, mark: 'delete' }]) }).state.field(field)
  let now = null
  rebuilt.between(0, 30, (from) => {
    now = from
    return false
  })
  assert.equal(now, 8, 'the new mark sits at the new region\'s first line')
})

test('the gutter marker draws its glyph in the DOM and its shape or text in the canvas', () => {
  // ClassMark is module-private; the set is how the tests reach its instances (the same shape
  // dimField's tests reach the decorations they build).
  const pick = (marks, doc) => {
    let marker = null
    classMarkSet(marks, doc).between(0, 50, (from, to, value) => {
      marker = value
      return false
    })
    return marker
  }
  // The DOM half: a span carrying the mark's class and the glyph character.
  const created = []
  const origDoc = globalThis.document
  globalThis.document = {
    createElement: () => {
      const el = { className: '', textContent: '', setAttribute(k, v) { this[k] = v } }
      created.push(el)
      return el
    },
  }
  try {
    const insertMark = pick([{ from: 0, mark: 'insert' }], 'aaa\n')
    assert.equal(insertMark.elementClass, 'cm-mark-insert')
    const dom = insertMark.toDOM()
    assert.equal(dom.className, 'cm-class-mark cm-mark-insert')
    assert.equal(dom.textContent, '←')
    assert.equal(dom['aria-label'], 'change: insert')
    // The canvas half: an arrow is TEXT in the mark's colour; a dot is a SHAPE in its background.
    assert.deepEqual(insertMark.toCanvas(), { text: '←', style: { color: '#1a7f37' } })
    const toolMark = pick([{ from: 0, mark: 'tool' }], 'aaa\n')
    assert.deepEqual(toolMark.toCanvas(), { shape: 'dot', style: { background: '#8250df' } })
    const conflictMark = pick([{ from: 0, mark: 'conflict' }], 'aaa\n')
    assert.deepEqual(conflictMark.toCanvas(), { shape: 'dot', style: { background: '#cf222e' } })
    // eq compares the mark, so CM6 keeps a rendered element when the same mark comes back.
    assert.equal(insertMark.eq({ mark: 'insert' }), true)
    assert.equal(insertMark.eq({ mark: 'tool' }), false)
    assert.equal(insertMark.compare(pick([{ from: 0, mark: 'insert' }], 'aaa\n')), true)
  } finally {
    globalThis.document = origDoc
  }
})

test('the dimming field joins the decorations facet on every mount', () => {
  // The facet holds one entry per contribution, dynamic accessors (functions, which the view —
  // and canvas-view — call with the view) and sets alike; other extensions of this page already
  // contribute one. The dimming field rides EVERY mount, empty range list included (the rule at
  // codeEditor.editorExtensions): a selection change repaints the highlight on the LIVE view
  // through `setDimRanges`, and a field that only exists when the list is non-empty would drop
  // those updates. An empty set decorates nothing, so carrying it costs nothing.
  const withDim = editorStateFor({ doc: 'x', dimming: [{ from: 0, to: 1, className: 'cm-dimmed' }] })
    .facet(EditorView.decorations)
  const withoutDim = editorStateFor({ doc: 'x' }).facet(EditorView.decorations)
  assert.equal(withDim.length, withoutDim.length, 'the field contributes one entry either way')
  assert.ok(withDim.some((entry) => typeof entry === 'function'), 'a field contributes dynamically')
})

test('paneDecorations: on carries the model set; off carries every change plus the selection focus', () => {
  // The toggle's two states: ON dims the noise around the changes BUT keeps every change
  // visible under its tint — the model's `dim` set already excludes the change lines, so
  // nothing is double-dimmed. OFF drops the dimmed ranges entirely: every change bright, the
  // selection focus on top. These fixtures do not overlap, so the subtraction is a no-op here;
  // the next test carries the overlapping case.
  const dim = [
    { from: 0, to: 10, className: 'cm-dimmed' },
    { from: 10, to: 20, className: 'cm-block-focus' },
    { from: 20, to: 30, className: 'cm-dimmed' },
  ]
  const changes = [
    { from: 30, to: 40, className: 'cm-change-focus' },
    { from: 40, to: 50, className: 'cm-change-focus' },
  ]
  assert.deepEqual(
    paneDecorations(dim, changes, true),
    [...changes, ...dim],
    'on: the dimmed background PLUS every change — the changes stay visible, the focus rides last',
  )
  assert.deepEqual(
    paneDecorations(dim, changes, false),
    [...changes, { from: 10, to: 20, className: 'cm-block-focus' }],
    'off: every change bright, the selection focus on top, no dimmed range',
  )
  assert.equal(paneDecorations(null, null, false), null, 'nothing to carry, either way')
  assert.equal(
    paneDecorations([{ from: 0, to: 5, className: 'cm-dimmed' }], null, false),
    null,
    'off with only a dimmed selection leaves the pane bare rather than an empty set',
  )
  assert.deepEqual(
    paneDecorations(null, changes, true),
    changes,
    'on with no model set carries the changes alone — visible even with nothing selected',
  )
})

test('subtractRanges splits a range around the cuts and passes untouched ones through', () => {
  // The split the decorations rely on: one cut inside a range leaves two pieces with the range's
  // class; a cut covering the range leaves nothing; a cut before or after leaves the range whole;
  // several cuts split into several pieces in order.
  const ranges = [
    { from: 10, to: 40, className: 'cm-change-focus' },
    { from: 60, to: 70, className: 'cm-change-focus' },
  ]
  assert.deepEqual(
    subtractRanges(ranges, [{ from: 20, to: 30, className: 'cm-block-focus' }]),
    [
      { from: 10, to: 20, className: 'cm-change-focus' },
      { from: 30, to: 40, className: 'cm-change-focus' },
      { from: 60, to: 70, className: 'cm-change-focus' },
    ],
    'the cut splits the first range in two, the untouched second passes through',
  )
  assert.deepEqual(
    subtractRanges(ranges, [{ from: 5, to: 100, className: 'cm-block-focus' }]),
    [],
    'a cut covering everything leaves nothing',
  )
  assert.deepEqual(
    subtractRanges(ranges, [{ from: 45, to: 55, className: 'cm-block-focus' }]),
    ranges,
    'a cut between the ranges touches neither',
  )
  assert.deepEqual(
    subtractRanges(ranges, [
      { from: 15, to: 20, className: 'cm-block-focus' },
      { from: 25, to: 35, className: 'cm-block-focus' },
    ]),
    [
      { from: 10, to: 15, className: 'cm-change-focus' },
      { from: 20, to: 25, className: 'cm-change-focus' },
      { from: 35, to: 40, className: 'cm-change-focus' },
      { from: 60, to: 70, className: 'cm-change-focus' },
    ],
    'two cuts inside one range leave three pieces in order',
  )
  assert.deepEqual(subtractRanges(ranges, []), ranges, 'no cuts, no work')
  assert.deepEqual(subtractRanges([], [{ from: 0, to: 5 }]), [], 'nothing to cut')
  // The split fragments keep every field the range carried — the gutter mark above all: the
  // subtraction splits a change tint, and a piece that lost its fields would read as a different
  // change to anything downstream of the split.
  assert.deepEqual(
    subtractRanges(
      [{ from: 10, to: 40, className: 'cm-change-focus', mark: 'tool' }],
      [{ from: 20, to: 30, className: 'cm-block-focus' }],
    ),
    [
      { from: 10, to: 20, className: 'cm-change-focus', mark: 'tool' },
      { from: 30, to: 40, className: 'cm-change-focus', mark: 'tool' },
    ],
    'the mark rides the fragments through the split',
  )
})

test('paneDecorations subtracts the selection out of the change tints — one class per line', () => {
  // The measurement behind this (2026-12-25): the canvas view merges the decorations a line
  // carries in RangeSet span order — the ranges' start order, not the array order — so an
  // overlapping focus range LOST to the change tint and the active hunk drew amber like every
  // other one, while the DOM's nested spans painted the focus blue. Subtracting the selection
  // out of the change tints leaves one class per line in both renderers: the selection's lines
  // carry the focus ALONE, the other changes keep their tint.
  // The model's shape: the dimmed complement already EXCLUDES every change (dimRanges' keep),
  // so the only overlap in play is a change range under the selection's focus range.
  const dim = [
    { from: 0, to: 10, className: 'cm-dimmed' },
    { from: 10, to: 20, className: 'cm-block-focus' },
    { from: 40, to: 50, className: 'cm-dimmed' },
  ]
  const changes = [
    { from: 10, to: 30, className: 'cm-change-focus' },
    { from: 30, to: 40, className: 'cm-change-focus' },
  ]
  assert.deepEqual(
    paneDecorations(dim, changes, true),
    [
      { from: 20, to: 30, className: 'cm-change-focus' },
      { from: 30, to: 40, className: 'cm-change-focus' },
      ...dim,
    ],
    'on: the selection span left the first change (it keeps the piece after it), the rest keeps its tint',
  )
  assert.deepEqual(
    paneDecorations(dim, changes, false),
    [
      { from: 20, to: 30, className: 'cm-change-focus' },
      { from: 30, to: 40, className: 'cm-change-focus' },
      { from: 10, to: 20, className: 'cm-block-focus' },
    ],
    'off: same subtraction — the selection carries the focus alone, the other changes the tint',
  )
  // No range in the result carries both classes: that is the whole point.
  const on = paneDecorations(dim, changes, true)
  const perOffset = new Map()
  for (const range of on) {
    for (let at = range.from; at < range.to; at += 1) {
      const seen = perOffset.get(at) ?? []
      seen.push(range.className)
      perOffset.set(at, seen)
    }
  }
  for (const [at, classes] of perOffset) {
    assert.equal(classes.length, 1, `offset ${at} carries one decoration class, not ${classes.length}`)
  }
})

/** Stub the page's computed style for one block: the scroller's line-height, as the browser resolves it. */
const withComputedLineStyle = (style, body) => {
  const had = 'getComputedStyle' in globalThis
  const original = globalThis.getComputedStyle
  try {
    globalThis.getComputedStyle = () => style
    body()
  } finally {
    if (had) globalThis.getComputedStyle = original
    else delete globalThis.getComputedStyle
  }
}

test('lineAtClientYOf maps a click to its line — exact via the view machinery, estimate as fallback', () => {
  const scroller = (scrollTop) => ({ scrollTop, getBoundingClientRect: () => ({ top: 100 }) })
  const exact = {
    scrollDOM: scroller(500),
    lineBlockAtHeight: (h) => ({ from: h * 2 }),
    state: { doc: { lineAt: (pos) => ({ number: pos / 2 + 1 }) } },
  }
  // clientY 150 → height 150 - 100 + 500 = 550 → from 1100 → line 551.
  assert.equal(lineAtClientYOf(exact, 150), 551)
  // Above the scroller's top edge clamps to the document's first height.
  assert.equal(lineAtClientYOf({ ...exact, scrollDOM: scroller(0) }, 50), 1)
  // The fallback: no line machinery → the px estimate against the scroller's RENDERED row box
  // (h 550 / 20 → line 28) — rowHeightOf reads the computed line-height, not a view property.
  withComputedLineStyle({ lineHeight: '20px' }, () => {
    assert.equal(lineAtClientYOf({ scrollDOM: scroller(500) }, 150), 28)
  })
  // Nothing to measure.
  assert.equal(lineAtClientYOf(null, 150), null)
  assert.equal(lineAtClientYOf({ scrollDOM: { scrollTop: 500 } }, 150), null, 'no rect to measure')
  assert.equal(lineAtClientYOf(exact, 'x'), null, 'a non-finite coordinate')
})

test('topVisibleLineOf preserves the top line — exact via the view machinery, estimate as fallback', () => {
  // The exact path: lineBlockAtHeight names the position, doc.lineAt the 1-based line.
  const exact = {
    scrollDOM: { scrollTop: 2773 },
    lineBlockAtHeight: () => ({ from: 4619 }),
    state: { doc: { lineAt: () => ({ number: 154 }) } },
  }
  assert.equal(topVisibleLineOf(exact), 154)
  // The top of the document IS a position: line 1, not "nothing to preserve" — a toggle while
  // at the top must keep the view at the top, not jump it back to the selection.
  assert.equal(
    topVisibleLineOf({
      scrollDOM: { scrollTop: 0 },
      lineBlockAtHeight: () => ({ from: 0 }),
      state: { doc: { lineAt: () => ({ number: 1 }) } },
    }),
    1,
  )
  // The fallback: a view without the line machinery estimates from the px and the scroller's
  // rendered row height (100 / 20 → line 6).
  withComputedLineStyle({ lineHeight: '20px' }, () => {
    assert.equal(topVisibleLineOf({ scrollDOM: { scrollTop: 100 } }), 6)
  })
  // A throwing line machinery falls to the estimate rather than taking the toggle down.
  withComputedLineStyle({ lineHeight: '25px' }, () => {
    assert.equal(
      topVisibleLineOf({ scrollDOM: { scrollTop: 100 }, lineBlockAtHeight: () => { throw new Error('x') } }),
      5,
    )
  })
  // Nothing to preserve: no view, no scroller, no finite position.
  assert.equal(topVisibleLineOf(null), null)
  assert.equal(topVisibleLineOf({}), null)
  assert.equal(topVisibleLineOf({ scrollDOM: { scrollTop: undefined } }), null)
})

test('the dimming toggle is on by default and setDimming moves it (headless: no editors to re-create)', () => {
  // setDimming re-creates the mounted editors through the registry; nothing is mounted under
  // `bun test`, so the pass is a no-op here and the state itself is what the rule turns on.
  assert.equal(currentDimming(), true, 'on by default')
  assert.equal(setDimming(false), true)
  assert.equal(currentDimming(), false)
  assert.equal(setDimming(false), false, 'the same value changes nothing')
  assert.equal(setDimming(true), true)
  assert.equal(currentDimming(), true)
})

test('blockCodeReplacement keeps a whole-line replacement whole-line-shaped', () => {
  // RoleEnum 2026-12-28: the custom proposer's single-line answer carries no line ending, and the
  // tracked block range's end sits at the NEXT line's start — inserting the code as-is replaced
  // the COUNT line's terminator with it and pulled the static_values line up onto the same line,
  // two statements on one. A non-empty code without ending gets one; an ending-carrying code
  // passes; empty code leaves the empty line a code-less fix path says the reviewer writes on.
  assert.equal(blockCodeReplacement('private static final int COUNT = 76;'), 'private static final int COUNT = 76;\n')
  assert.equal(blockCodeReplacement('a\nb'), 'a\nb\n')
  assert.equal(blockCodeReplacement('a\n'), 'a\n', 'an ending-carrying code is inserted as it is')
  assert.equal(blockCodeReplacement('\n'), '\n')
  assert.equal(blockCodeReplacement(''), '\n', 'empty code leaves a line to write on, not a deleted block')
})

test('the block-code APIs are silent without a mounted editor', () => {
  // Nothing is mounted headless, so there is no view to read or dispatch into; the calls must
  // answer null/false rather than throw — the card's handlers run whether or not a pane mounted.
  assert.equal(getBlockCode('no-such-key'), null)
  assert.equal(getBlockCode(null), null)
  assert.equal(setBlockCode('no-such-key', 'code'), false)
  assert.equal(setBlockCode(null, 'code'), false)
})

test('editorStateFor carries the document and the read-only facet', () => {
  const editable = editorStateFor({ doc: 'class A {}' })
  assert.equal(editable.doc.toString(), 'class A {}')
  assert.equal(editable.readOnly, false)
  const locked = editorStateFor({ doc: 'int x = 1;', readOnly: true })
  assert.equal(locked.doc.toString(), 'int x = 1;')
  assert.equal(locked.readOnly, true, 'the side panes mount read-only')
  assert.equal(editorStateFor().doc.toString(), '', 'an empty document is empty, not a crash')
})

test('dimField: setDimRanges rebuilds the decoration set in place', () => {
  // The selection-change repaint (codeEditor.updateCodeEditor): the effect replaces the whole
  // range list on the LIVE state — no view goes away, the highlight just moves. Headless: the
  // field is a state-side value; the ranges are read back through `between`, the same way the
  // dimDecorationSet test above reads them.
  const read = (set, docLength) => {
    const seen = []
    set.between(0, docLength, (from, to, value) => {
      seen.push([from, to, value.spec.class])
      return true
    })
    return seen
  }
  const field = dimField([{ from: 0, to: 5, className: 'cm-dimmed' }])
  const state = EditorState.create({ doc: 'alpha\nbeta\n', extensions: [field] })
  assert.deepEqual(read(state.field(field), 11), [[0, 5, 'cm-dimmed']])
  // The selection moved: the new list replaces the old set entirely.
  const moved = state.update({
    effects: setDimRanges.of([{ from: 6, to: 10, className: 'cm-change-focus' }]),
  }).state
  assert.deepEqual(
    read(moved.field(field), 11),
    [[6, 10, 'cm-change-focus']],
    'the effect replaces the whole set — the repaint lands on the live state',
  )
  // An edit after the repaint still maps the REBUILT set through the changes.
  const edited = moved.update({ changes: { from: 0, insert: 'x\n' } }).state
  assert.deepEqual(read(edited.field(field), 13), [[8, 12, 'cm-change-focus']])
  // An empty list empties the field — a selection with nothing to highlight.
  const cleared = moved.update({ effects: setDimRanges.of([]) }).state
  assert.equal(cleared.field(field).size, 0)
  // The document is never touched by any of it.
  assert.equal(cleared.doc.toString(), 'alpha\nbeta\n')
})

test('mountCodeEditor returns null without a DOM and schedules nothing', () => {
  assert.equal(typeof globalThis.document, 'undefined')
  assert.equal(mountCodeEditor({ parent: { isConnected: false }, doc: 'x' }), null)
  assert.equal(mountCodeEditor({}), null, 'no parent is no mount')
})

test('updateCodeEditor without a live mount is a no-op', () => {
  // The selection subscription calls this on every jump; with no mount (no DOM headless, or a
  // pruned entry) it must simply refuse — the host's own lifecycle owns the rest.
  assert.equal(updateCodeEditor(null, { doc: 'x' }), false)
  assert.equal(updateCodeEditor(undefined, {}), false)
  assert.equal(
    updateCodeEditor({ destroyed: true, parent: { isConnected: false } }, { doc: 'x' }),
    false,
  )
  assert.equal(
    updateCodeEditor({ destroyed: false, parent: { isConnected: false } }, { doc: 'x' }),
    false,
    'a host that left the document carries no update',
  )
})

test('updateCodeEditor: the re-creation path captures the prior scroll before the view goes', async () => {
  // The 2026-12-26 jump report: a jump that changes a pane's document (hunk 5's reconstructed
  // HEAD against the card's raw source) escalates to the re-creation path, and that path used to
  // destroy the view WITHOUT recording where the reviewer was — the re-created mount then made
  // its stay/center decision from the prior the ORIGINAL mount had captured, so the pane whose
  // document changed landed on a different row than its synced peers (the misaligned left side).
  // The capture now mirrors the in-place path: the live view's top line and row are read before
  // the destroy. Headless: the fake view answers the scroller reads (no DOM, so the row height is
  // the fallback), and the queued instantiate abandons itself into unmount because the entry is
  // destroyed the moment the call returns.
  let destroyed = 0
  const view = {
    scrollDOM: { scrollTop: 348 },
    destroy() {
      destroyed++
    },
  }
  const entry = {
    destroyed: false,
    parent: { isConnected: true },
    gen: 0,
    view,
    renderer: null,
    doc: 'a\n',
    readOnly: true,
    block: null,
    dimming: null,
    changeHighlight: null,
    scrollToLine: null,
    scrollRow: null,
    scrollRowHeight: null,
    syncKey: null,
    onChange: null,
    paneKey: 'ours',
    fileKey: 'f.java',
    alignment: null,
    priorScrollLine: 999,
    priorScrollRow: 999,
  }
  assert.equal(updateCodeEditor(entry, { doc: 'b\n', scrollRow: 885, scrollRowHeight: 2 }), true)
  // The capture happened BEFORE the destroy — the old view is gone by the time the call returns.
  assert.equal(destroyed, 1)
  const lineHeight = rowHeightOf(view)
  assert.equal(entry.priorScrollLine, Math.max(1, Math.floor(348 / lineHeight) + 1))
  assert.equal(entry.priorScrollRow, Math.max(0, Math.round(348 / lineHeight)))
  assert.equal(entry.jumpRow, null, 'the kept row decision clears for the new target')
  // Let the queued instantiate run: the entry is destroyed the moment the call returns, so the
  // abandoned generation unmounts instead of building a view headless (where EditorView would
  // throw). The old view already went with the re-creation path, so nothing is torn a second
  // time — the point is that the abandoned pass mounts NOTHING.
  entry.destroyed = true
  await new Promise((resolve) => setTimeout(resolve, 0))
  assert.equal(entry.view, null, 'the abandoned generation mounts nothing')
})

test('pushCodeToEditor without a mounted editor is a no-op', () => {
  // Nothing is mounted headless, so there is nothing to dispatch into; the call must simply not
  // throw — the card's pushCode runs on every keystroke whether or not a pane is mounted.
  pushCodeToEditor('no-such-key', 'code')
  pushCodeToEditor(null, 'code')
})

test('setRenderMode persists under this page\'s key, refuses nonsense, and keeps the mode', () => {
  const storage = fakeStorage()
  assert.equal(setRenderMode('dom', storage), true)
  assert.equal(storage.data[EDITOR_RENDER_STORAGE_KEY], 'dom')
  assert.equal(currentRenderMode(), 'dom')
  assert.equal(setRenderMode('nonsense', storage), false, 'a value that is not one of the two changes nothing')
  assert.equal(storage.data[EDITOR_RENDER_STORAGE_KEY], 'dom')
  assert.equal(currentRenderMode(), 'dom')
  // Restore the default for whatever runs after this file.
  assert.equal(setRenderMode('canvas', storage), true)
  assert.equal(currentRenderMode(), 'canvas')
})

test('jumpScrollLine: stay when the change is already visible, center when it fits, top-stick otherwise', () => {
  // The selection jump's landing rule (asked 2026-12-25): a jump must not scroll the group for
  // a change the reviewer can already see, and a change that fits the viewport must not be
  // stuck to its top.
  // Fully visible where the reviewer was: the view STAYS — the group does not move.
  assert.equal(jumpScrollLine(10, 12, 14, 20), 10, 'focus 12-14 inside viewport 10-29: stay put')
  assert.equal(jumpScrollLine(10, 10, 29, 20), 10, 'exactly filling the viewport: still stay')
  // Partially visible (the range pokes past the viewport's bottom, 29): not a stay — it fits,
  // so it centers: pad = floor((20-5)/2) = 7, top = 28-7 = 21.
  assert.equal(jumpScrollLine(10, 28, 32, 20), 21, 'focus 28-32 pokes past 29: center at 21')
  // Centering: a 2-line block in a 20-line viewport sits with pad = floor((20-2)/2) = 9 above.
  assert.equal(jumpScrollLine(10, 30, 31, 20), 21, 'center: 30-9 = 21')
  // The first jump of a file (no prior view): it fits, so it centers too — never the old top-stick.
  assert.equal(jumpScrollLine(null, 30, 31, 20), 21)
  // Centering cannot run past the document's start: the clamp holds.
  assert.equal(jumpScrollLine(null, 3, 4, 20), 1, 'a block at the top centers to line 1, not -8')
  // Taller than the viewport: nothing to center — top-stick, the old behaviour.
  assert.equal(jumpScrollLine(10, 40, 46, 5), 40, 'a 7-line block in 5 visible lines: top-stick')
  assert.equal(jumpScrollLine(10, 40, 44, 5), 40, 'exactly filling the viewport: top-stick (not shorter than it)')
  // No prior view and the block does not fit: top-stick.
  assert.equal(jumpScrollLine(null, 40, 46, 5), 40)
  // Malformed input: no decision — the caller keeps its plain line.
  assert.equal(jumpScrollLine(10, null, 12, 20), null)
  assert.equal(jumpScrollLine(10, 14, 12, 20), null, 'an inverted range is no focus')
  // No measurement of the viewport: no stay check, no centering — top-stick.
  assert.equal(jumpScrollLine(10, 30, 31, null), 30)
  assert.equal(jumpScrollLine(10, 30, 31, 0), 30)
})

test('jumpScrollRow: the row-space landing rule — stay, center, top-stick on the shared grid', () => {
  // The row-space twin of jumpScrollLine (asked 2026-12-25): with spacers the change region
  // occupies the SAME rows in every pane, so the jump targets one row and each pane writes
  // `row * lineHeight` — the group's scrollTop lands identically. Rows are 0-based; the clamp
  // holds at 0 (there is no row -1), where the line rule clamps at 1.
  // Fully visible where the reviewer was: STAY.
  assert.equal(jumpScrollRow(10, 12, 14, 20), 10, 'region 12-14 inside viewport 10-29: stay put')
  assert.equal(jumpScrollRow(10, 10, 29, 20), 10, 'exactly filling the viewport: still stay')
  // Pokes past the viewport's bottom (29): fits, so center — pad = floor((20-5)/2) = 7, top 21.
  assert.equal(jumpScrollRow(10, 28, 32, 20), 21, 'region 28-32 pokes past 29: center at 21')
  // Centering: a 2-row region in a 20-row viewport, pad = floor((20-2)/2) = 9.
  assert.equal(jumpScrollRow(10, 30, 31, 20), 21, 'center: 30-9 = 21')
  assert.equal(jumpScrollRow(null, 30, 31, 20), 21)
  // Centering clamps at row 0 — the row analogue of the line rule's clamp at 1.
  assert.equal(jumpScrollRow(null, 3, 4, 20), 0, 'a region at the top centers to row 0, not -6')
  assert.equal(jumpScrollRow(null, 0, 1, 20), 0, 'a region starting at row 0 stays at row 0')
  // Taller than the viewport: nothing to center — top-stick.
  assert.equal(jumpScrollRow(10, 40, 46, 5), 40, 'a 7-row region in 5 visible rows: top-stick')
  assert.equal(jumpScrollRow(10, 40, 44, 5), 40, 'exactly filling the viewport: top-stick')
  assert.equal(jumpScrollRow(null, 40, 46, 5), 40)
  // Malformed input: no decision — the caller keeps its plain row.
  assert.equal(jumpScrollRow(10, null, 12, 20), null)
  assert.equal(jumpScrollRow(10, 14, 12, 20), null, 'an inverted range is no region')
  assert.equal(jumpScrollRow(10, -1, 5, 20), null, 'a negative row is no region')
  // No measurement of the viewport: no stay check, no centering — top-stick.
  assert.equal(jumpScrollRow(10, 30, 31, null), 30)
  assert.equal(jumpScrollRow(10, 30, 31, 0), 30)
})

test('the two landing paths agree branch for branch across a grid of inputs', () => {
  // Archived 2026-12-26 with the align math (merge-syntax/java/review/alignment-math.md): the row-space
  // rule exists only to land the group's shared scrollTop on a lazily-measured canvas — when the
  // panes are ideally aligned, scroll sync IS simple scrollTop and the two rules must name the
  // same top, or the alignment is a lie. Rows are the lines shifted by one (row = line - 1), so
  // the cross-check runs the line rule on (prior, from, to) and the row rule on the same geometry
  // shifted down, and demands the same answer back.
  for (const visible of [1, 8, 20, 30, 40]) {
    for (const prior of [null, 1, 10, 50, 882]) {
      for (const [from, to] of [[1, 1], [3, 4], [100, 100], [100, 109], [100, 140], [885, 886], [1500, 1502]]) {
        const lineTop = jumpScrollLine(prior, from, to, visible)
        const rowTop = jumpScrollRow(prior === null ? null : prior - 1, from - 1, to - 1, visible)
        assert.equal(
          rowTop === null ? null : rowTop + 1,
          lineTop,
          `visible ${visible} prior ${prior} focus ${from}-${to}`,
        )
      }
    }
  }
})

test('scrollbarThumbTravel mirrors canvas-view\'s own thumb sizing', () => {
  // canvas-view draws the thumb `max(24, box²/content)` long and slides it over `box - size`
  // (dist: vSize/vY for the vertical strip, hSize/hX for the horizontal — the horizontal content
  // being room + maxScrollLeft). The page's drag maps pointer px × range ÷ this travel, so a
  // drag of the drawn thumb moves the content exactly under the pointer.
  // Vertical: a 500px viewport over a 2000px document — thumb 125px, travel 375px.
  assert.equal(scrollbarThumbTravel(500, 2000, 1500), 375)
  // The thumb never shrinks under 24px however long the document: travel 476px.
  assert.equal(scrollbarThumbTravel(500, 100000, 99500), 476)
  // Horizontal: room 400 with a 600px range — content 1000, thumb 160px, travel 240px.
  assert.equal(scrollbarThumbTravel(400, 400 + 600, 600), 240)
  // Nothing to scroll: no travel, and the drag refuses (the caller checks maxScroll first).
  assert.equal(scrollbarThumbTravel(500, 2000, 0), 0)
  assert.equal(scrollbarThumbTravel(500, 0, 100), 0)
  assert.equal(scrollbarThumbTravel(0, 2000, 100), 0)
  // A degenerate track still yields a usable travel, never a division by zero or a negative.
  assert.ok(scrollbarThumbTravel(500, 300, 100) >= 1)
})

test('editors carry no word wrap: long lines scroll sideways, not fold', () => {
  // The ask of 2026-12-25. Line space is also the scroll metric's home: with wrapping off one
  // line is one height, so the jump's line-space centering (jumpScrollLine) is exact.
  const extensions = editorExtensions({ readOnly: true })
  assert.ok(!extensions.includes(EditorView.lineWrapping), 'the DOM view must not fold lines')
})

// ---------------------------------------------------------------------------
// The line-alignment toggle (2026-12-25): equivalent lines of the panes sit at the same vertical
// position via block-widget spacer rows. The toggle is the dimming toggle's shape — module state
// read at instantiate, the registry's re-creation pass carrying the switch — and the spacer maps
// are alignPanes' pure rules; what lives here is the toggle's own contract and the field's ride.
// ---------------------------------------------------------------------------

test('the alignment toggle is ON by default, moves once per flip, and restores', () => {
  assert.equal(currentAlignment(), true, 'equivalent lines align out of the box (the ask)')
  assert.equal(setAlignment(false), true, 'the first flip moves')
  assert.equal(currentAlignment(), false)
  assert.equal(setAlignment(false), false, 'a second flip to the same state does not')
  assert.equal(setAlignment(true), true)
  assert.equal(currentAlignment(), true, 'and back — the suite leaves the default behind')
  // Headless, the re-creation pass has nothing to re-create: the toggle must not throw.
})

test('sameSpacerMap compares counts per line, not identity', () => {
  assert.equal(sameSpacerMap(new Map([[2, 3]]), new Map([[2, 3]])), true)
  assert.equal(sameSpacerMap(new Map([[2, 3]]), new Map([[2, 4]])), false, 'a different count moved')
  assert.equal(sameSpacerMap(new Map([[2, 3]]), new Map([[3, 3]])), false, 'a different line moved')
  assert.equal(sameSpacerMap(new Map([[2, 3]]), new Map([[2, 3], [5, 1]])), false, 'a different size moved')
  assert.equal(sameSpacerMap(new Map(), null), true, 'no map and nothing is the same nothing')
  assert.equal(sameSpacerMap(new Map([[1, 1]]), null), false)
})

test('lineHeightPxOf reads the host line height, then the font size, then the fallback', () => {
  // No DOM: the fallback — the number a headless state still carries without guessing wrong.
  assert.equal(lineHeightPxOf(undefined), 18)
  assert.equal(lineHeightPxOf({}), 18)
  const hadGetComputedStyle = 'getComputedStyle' in globalThis
  const originalGetComputedStyle = globalThis.getComputedStyle
  const withStyle = (style, body) => {
    try {
      globalThis.getComputedStyle = () => style
      body()
    } finally {
      if (hadGetComputedStyle) globalThis.getComputedStyle = originalGetComputedStyle
      else delete globalThis.getComputedStyle
    }
  }
  // The page sets `font: 12px/1.45` on .editor-host: the computed line-height IS the spacer's
  // unit, and it must be taken as-is — 12 × 1.45 = 17.4, the exact box both renderers lay out at.
  withStyle({ lineHeight: '17.4px', fontSize: '12px' }, () => {
    assert.equal(lineHeightPxOf({}), 17.4)
  })
  // A host whose line-height resolves to nothing: the font size times the page's ratio.
  withStyle({ lineHeight: 'normal', fontSize: '12px' }, () => {
    assert.equal(lineHeightPxOf({}), 12 * 1.45)
  })
  // Nothing readable at all: the fallback, never NaN.
  withStyle({}, () => {
    assert.equal(lineHeightPxOf({}, 20), 20)
  })
})

test('rowHeightOf reads the rendered row box off the scroller, never a view property', () => {
  // view.lineHeight is not a CodeMirror property — the old `Number(view.lineHeight) || 18`
  // fallback computed every row→pixel write against 18 while the rows render at 17.4, drifting
  // ~3.5% of the scroll depth (the invisible hunk 7 of 2026-12-25). The helper reads the
  // scroller's computed line-height: the rendered box, in both renderers.
  withComputedLineStyle({ lineHeight: '17.3945px', fontSize: '12px' }, () => {
    assert.equal(
      rowHeightOf({ scrollDOM: {}, lineHeight: 18 }),
      17.3945,
      'the rendered box wins — there is no view.lineHeight to read',
    )
  })
  // No scroller: the view's own dom answers.
  withComputedLineStyle({ lineHeight: '16.8px' }, () => {
    assert.equal(rowHeightOf({ dom: {} }), 16.8)
  })
  // Headless (no computed style to ask): the fallback, never a throw.
  assert.equal(rowHeightOf({ scrollDOM: {} }), 18)
  assert.equal(rowHeightOf(null), 18)
})

test('the spacer set joins the decorations facet DIRECTLY when the mount carries alignment materials', () => {
  // One more facet entry per contribution. An aligned mount carries the set even with an EMPTY
  // map — the shape is uniform — while an unaligned mount carries nothing. The set is provided
  // DIRECTLY (`decorations.of`), never through a field: the facet's doc reserves vertical-layout
  // influence for directly-provided sets (spacers.js's header), and the direct set is what the
  // in-place tint channel and the map-moved escalation are built around. The dimming field's
  // resolved set rides beside it (also a non-function entry — this test counts the spacer's by
  // the widget it carries, which the dimming set never has).
  const aligned = editorStateFor({ doc: 'a\nb', spacers: new Map([[2, 3]]) })
    .facet(EditorView.decorations)
  const alignedEmptyState = editorStateFor({ doc: 'a\nb', spacers: new Map() })
  const alignedEmpty = alignedEmptyState.facet(EditorView.decorations)
  const plain = editorStateFor({ doc: 'a\nb' }).facet(EditorView.decorations)
  assert.equal(aligned.length, plain.length + 1, 'an aligned pane contributes one entry')
  assert.equal(alignedEmpty.length, plain.length + 1, 'the empty map still carries the entry')
  const direct = aligned.filter((entry) => typeof entry !== 'function')
  const withWidget = direct.filter((set) => {
    let size = 0
    set.between(0, 3, () => { size += 1; return true })
    return size > 0
  })
  assert.equal(withWidget.length, 1, 'exactly one direct entry carries the map\'s spacer widget')
  // The spacers are decorations: the document they ride is byte-identical without them.
  assert.equal(alignedEmptyState.doc.toString(), 'a\nb')
  assert.equal(plain.length, aligned.length - 1, 'the unaligned pane carries no spacer entry')
})

test('mountCodeEditor takes the alignment materials and stays null headless', () => {
  assert.equal(
    mountCodeEditor({
      parent: { isConnected: false },
      doc: 'a\nb',
      alignment: { group: 'g', index: 0, docs: ['a\nb', 'a\nb\nc'] },
    }),
    null,
    'the materials ride the options; without a DOM nothing mounts, as always',
  )
})
