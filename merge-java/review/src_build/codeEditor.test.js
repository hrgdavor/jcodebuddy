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
 * Run from `merge-java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  canUseCanvas,
  canvasFont,
  canvasTheme,
  dimDecorationSet,
  currentDimming,
  currentRenderMode,
  editorExtensions,
  editorStateFor,
  getBlockCode,
  jumpScrollLine,
  lineAtClientYOf,
  mountCodeEditor,
  paneDecorations,
  pickRenderer,
  pushCodeToEditor,
  scrollbarThumbTravel,
  setBlockCode,
  setDimming,
  setRenderMode,
  subtractRanges,
  topVisibleLineOf,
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
})

test('the dimming builder makes line-class marks that map through edits', () => {
  const set = dimDecorationSet([
    { from: 0, to: 3, className: 'cm-dimmed' },
    { from: 3, to: 6, className: 'cm-block-focus' },
  ])
  const seen = []
  set.between(0, 100, (from, to, value) => {
    seen.push([from, to, value.spec.class])
    return true
  })
  assert.deepEqual(seen, [
    [0, 3, 'cm-dimmed'],
    [3, 6, 'cm-block-focus'],
  ])
  // An edit BEFORE the block shifts both ranges with it: the dimming follows the text.
  const base = EditorState.create({ doc: 'l1\nl2\nl3' })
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

test('the dimming field joins the decorations facet only when dimming is asked for', () => {
  // The facet holds one entry per contribution, dynamic accessors (functions, which the view —
  // and canvas-view — call with the view) and sets alike; other extensions of this page already
  // contribute one. Dimming adds exactly one more entry, and only when it is asked for.
  const withDim = editorStateFor({ doc: 'x', dimming: [{ from: 0, to: 1, className: 'cm-dimmed' }] })
    .facet(EditorView.decorations)
  const withoutDim = editorStateFor({ doc: 'x' }).facet(EditorView.decorations)
  assert.equal(withDim.length, withoutDim.length + 1, 'the dimming field contributes one entry')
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

test('lineAtClientYOf maps a click to its line — exact via the view machinery, estimate as fallback', () => {
  const scroller = (scrollTop) => ({ scrollTop, getBoundingClientRect: () => ({ top: 100 }) })
  const exact = {
    scrollDOM: scroller(500),
    lineBlockAtHeight: (h) => ({ from: h * 2 }),
    state: { doc: { lineAt: (pos) => ({ number: pos / 2 + 1 }) } },
    lineHeight: 18,
  }
  // clientY 150 → height 150 - 100 + 500 = 550 → from 1100 → line 551.
  assert.equal(lineAtClientYOf(exact, 150), 551)
  // Above the scroller's top edge clamps to the document's first height.
  assert.equal(lineAtClientYOf({ ...exact, scrollDOM: scroller(0) }, 50), 1)
  // The fallback: no line machinery → the px estimate (h 550 / 20 → line 28).
  assert.equal(
    lineAtClientYOf({ scrollDOM: scroller(500), lineHeight: 20 }, 150),
    28,
  )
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
    lineHeight: 18,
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
  // The fallback: a view without the line machinery estimates from the px and the line height.
  assert.equal(topVisibleLineOf({ scrollDOM: { scrollTop: 100 }, lineHeight: 20 }), 6)
  // A throwing line machinery falls to the estimate rather than taking the toggle down.
  assert.equal(
    topVisibleLineOf({ scrollDOM: { scrollTop: 100 }, lineBlockAtHeight: () => { throw new Error('x') }, lineHeight: 25 }),
    5,
  )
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

test('mountCodeEditor returns null without a DOM and schedules nothing', () => {
  assert.equal(typeof globalThis.document, 'undefined')
  assert.equal(mountCodeEditor({ parent: { isConnected: false }, doc: 'x' }), null)
  assert.equal(mountCodeEditor({}), null, 'no parent is no mount')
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
