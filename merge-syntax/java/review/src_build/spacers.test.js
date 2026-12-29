#!/usr/bin/env bun
/**
 * The spacer mechanism (`src/spacers.js`): the widget's contract, the ranges one map asks for,
 * and the direct decoration set the mount provides. All headless: the decorations are state-side
 * values; `toDOM` and `retintSpacerDom` touch the DOM, and those run against minimal fakes.
 *
 * The hard requirements from the spec, asserted here: the spacers are DECORATIONS (the document
 * text is byte-identical with and without them), the widget is inert (`ignoreEvent`), the DOM
 * height is `floor(count * lineHeight)` — so canvas-view's INTEGER-offsetHeight row count comes
 * out exactly `count` (see the row-count test below) — and `estimatedHeight` is the exact
 * `count * lineHeight`, which that same count already reads as `count` rows.
 *
 * The set is provided DIRECTLY to the decorations facet, never via a field: the facet's doc
 * reserves vertical-layout influence for directly-provided sets (spacers.js's header — the
 * measured history of the invisible-spacers bug of 2026-12-25, whose real cause was the
 * row→pixel drift `codeEditor.rowHeightOf` fixes). The tint is read from the SHARED map at
 * render time and the rendered DOM is patched on a selection change (`retintSpacerDom`) — the
 * set itself is fixed for the state's lifetime.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { buildSpacers, retintSpacerDom, SpacerWidget, spacerRanges, spacerRowsBefore } from '../src/spacers.js'

const DOC = 'alpha\nbeta\ngamma\ndelta' // 4 lines, offsets: 0, 6, 11, 17

test('SpacerWidget: eq by count, height and line, inert to events, exact height', () => {
  const w = new SpacerWidget(3, 17.4)
  assert.ok(w.eq(new SpacerWidget(3, 17.4)), 'the same count at the same height is the same spacer')
  assert.ok(!w.eq(new SpacerWidget(2, 17.4)), 'a different count redraws')
  assert.ok(!w.eq(new SpacerWidget(3, 18)), 'a different line height redraws — the heights would drift')
  assert.ok(!w.eq({ lines: 3, lineHeight: 17.4 }), 'a non-widget is never equal')
  // A GETTER, not a method — the height map reads `widget.estimatedHeight` as a property, and a
  // method there puts a function in the height arithmetic (the DOM-renderer crash of 2026-12-25).
  assert.equal(typeof w.estimatedHeight, 'number', 'estimatedHeight is a property, per WidgetType\'s contract')
  assert.equal(w.estimatedHeight, 3 * 17.4, 'the measure pass gets the same number the DOM will have')
  assert.equal(w.ignoreEvent(), true, 'no cursor, no selection, no drag ever lands on a spacer')
})

test('SpacerWidget: eq ignores the tint — a retint is a class patch, not a redraw', () => {
  // The set is fixed for the state's lifetime, so a selection change cannot rebuild it: it mutates
  // the shared tint map and patches the rendered DOM (retintSpacerDom). CodeMirror must NOT treat
  // the tint change as a redraw — the widget at a line is the same spacer whatever it wears.
  const tintsA = new Map([[2, 'cm-change-focus']])
  const tintsB = new Map([[2, 'cm-block-focus']])
  const w = new SpacerWidget(3, 17.4, tintsA, 2)
  assert.ok(w.eq(new SpacerWidget(3, 17.4, tintsB, 2)), 'the same spacer under a new tint is equal')
  assert.ok(w.eq(new SpacerWidget(3, 17.4, undefined, 2)), 'and under no tint at all')
  assert.ok(!w.eq(new SpacerWidget(3, 17.4, tintsA, 3)), 'a different line is a different spacer')
})

test('SpacerWidget.toDOM: the class, the data attribute and the exact inline height', () => {
  // The DOM-touching piece, against the smallest fake that answers createElement: a spacer row is
  // a div with the page's class, the line attribute the retint patches by, and a height of
  // count × lineHeight — the number the pane's code lines are laid out at, or the two panes drift
  // apart row by row.
  const hadDocument = 'document' in globalThis
  const created = []
  try {
    globalThis.document = {
      createElement: () => {
        const attrs = {}
        const el = { style: {}, setAttribute: (name, value) => { attrs[name] = value } }
        Object.defineProperty(el, 'className', {
          set: (v) => created.push(v),
          get: () => created[created.length - 1],
        })
        el.attrs = attrs
        return el
      },
    }
    // The tint is read from the SHARED map AT RENDER TIME — the set is fixed for the state's
    // lifetime, so a later selection mutates the very map the widget holds.
    const tints = new Map()
    const w = new SpacerWidget(2, 17.4, tints, 2)
    const plain = w.toDOM()
    assert.equal(plain.className, 'cm-diff-spacer')
    assert.equal(plain.attrs['data-spacer-line'], '2', 'the attribute retintSpacerDom patches by')
    // FLOORED, not the exact 34.8px: canvas counts the widget's rows off its integer offsetHeight,
    // and an exact height whose fraction rounds up past the rowsOf tolerance counts a row too many.
    assert.equal(plain.style.height, '34px', '2 rows at the host line height, floored to whole px')
    // The selection arrives: the shared map gains the tint — the SAME widget renders it now.
    tints.set(2, 'cm-block-focus')
    const tinted = w.toDOM()
    assert.equal(tinted.className, 'cm-diff-spacer cm-block-focus', 'the render-time read picks up the mutation')
    // A key without a tint entry keeps the plain hatch.
    const untinted = new SpacerWidget(1, 17.4, tints, 3).toDOM()
    assert.equal(untinted.className, 'cm-diff-spacer')
  } finally {
    if (!hadDocument) delete globalThis.document
  }
})

test('SpacerWidget: the floored DOM height counts as exactly `lines` rows in canvas-view', () => {
  // canvas-view's BlockLayer.rowsOf counts a block widget's rows as
  //   Math.max(1, Math.ceil(offsetHeight / lineHeight - 0.01))
  // off the element's INTEGER offsetHeight. toDOM floors its height so offsetHeight never exceeds
  // lines * lineHeight; this pins that the count is exactly `lines` across gap sizes. (It mirrors
  // the dependency's formula — update it here if canvas-view ever changes rowsOf.)
  const rowsOf = (h, lh) => Math.max(1, Math.ceil(h / lh - 0.01))
  const LH = 17.4
  for (const lines of [1, 2, 3, 15, 16, 17, 31, 32, 33, 47, 64, 100, 251]) {
    const offsetHeight = Math.floor(lines * LH) // toDOM writes this many px; offsetHeight reads it back
    assert.equal(rowsOf(offsetHeight, LH), lines, `${lines} rows at ${LH}px must count as ${lines}`)
  }
  // The exact estimate reads as `lines` too — 32 * 17.4 / 17.4 is exact (32 is a power of two),
  // so the pre-measure height and the measured one agree on the count and scrolling never jumps.
  assert.equal(rowsOf(new SpacerWidget(32, LH).estimatedHeight, LH), 32)
  // The bug this prevents: an UNFLOORED 32 * 17.4 = 556.8px box has offsetHeight 557, and
  // 557 / 17.4 - 0.01 = 32.0015 -> ceil 33. The spacer came out a row taller than the lines it
  // stands for, pushing everything below it in the pane off the panes it aligns with.
  assert.equal(Math.round(32 * LH), 557, 'offsetHeight of a 556.8px box rounds up to 557')
  assert.equal(rowsOf(557, LH), 33, 'the unfloored spacer counts a row too many — the extra line')
  assert.equal(rowsOf(Math.floor(32 * LH), LH), 32, 'flooring is what pulls the count back to 32')
})

test('spacerRanges: block widgets before the named lines, sentinel at the end', () => {
  const ranges = spacerRanges(new Map([[2, 3], [4, 1]]), DOC, 17.4)
  assert.equal(ranges.length, 2)
  // Line 2 ("beta") starts at offset 6: a point range there, side -1, carrying the widget.
  const beforeBeta = ranges.find((r) => r.from === 6)
  assert.ok(beforeBeta, 'the spacer for line 2 sits at line 2\'s start')
  assert.equal(beforeBeta.value.spec.block, true, 'block: between lines, not inline inside one')
  assert.equal(beforeBeta.value.spec.side, -1, 'side -1: before the line')
  assert.equal(beforeBeta.value.widget.lines, 3)
  // Line 4 ("delta") starts at 17.
  assert.ok(ranges.some((r) => r.from === 17 && r.value.widget.lines === 1))
})

test('spacerRanges: the widget holds the SHARED tint map and its line, not a baked tint', () => {
  // The set is fixed for the state's lifetime, so the tint cannot be baked into the widget at
  // build time: the widget keeps the map's reference (mutated in place on a selection change) and
  // the line it stands before — the key the render-time read and the DOM patch use.
  const tints = new Map([[2, 'cm-change-focus']])
  const ranges = spacerRanges(new Map([[2, 3], [4, 1]]), DOC, 17.4, tints)
  const beforeBeta = ranges.find((r) => r.from === 6)
  assert.equal(beforeBeta.value.widget.lineNo, 2)
  assert.equal(beforeBeta.value.widget.tints, tints, 'the very map the mount stores on the entry')
  const beforeDelta = ranges.find((r) => r.from === 17)
  assert.equal(beforeDelta.value.widget.lineNo, 4, 'a key without a tint entry still names its line')
  // Without the tints argument every widget reads an empty map — the plain hatch.
  const plain = spacerRanges(new Map([[2, 3]]), DOC, 17.4)
  assert.equal(plain[0].value.widget.tints.size, 0)
  // The end-of-document sentinel names the sentinel key (lineCount + 1) — the same key a tint
  // would use.
  const sentinel = spacerRanges(new Map([[5, 2]]), DOC, 17.4, tints)
  assert.equal(sentinel[0].value.widget.lineNo, 5)
})

test('spacerRanges: the end-of-document sentinel attaches at doc.length with side 1', () => {
  // The sentinel key is lineCount + 1: past the last line, the rows go AFTER the document.
  const ranges = spacerRanges(new Map([[5, 2]]), DOC, 17.4)
  assert.equal(ranges.length, 1)
  assert.equal(ranges[0].from, DOC.length)
  assert.equal(ranges[0].value.spec.side, 1)
  assert.equal(ranges[0].value.widget.lines, 2)
})

test('spacerRanges: non-positive, non-integer and classless entries are dropped', () => {
  assert.equal(spacerRanges(new Map([[1, 0]]), DOC, 17.4).length, 0, 'zero rows ask for nothing')
  assert.equal(spacerRanges(new Map([[1, -2]]), DOC, 17.4).length, 0)
  assert.equal(spacerRanges(new Map([[1, 2.5]]), DOC, 17.4).length, 0, 'a fractional count is not a row count')
  assert.equal(spacerRanges(new Map([['x', 2]]), DOC, 17.4).length, 0, 'a non-integer line names nothing')
  assert.equal(spacerRanges(null, DOC, 17.4).length, 0, 'no map, no ranges')
})

test('buildSpacers: the set is sorted and the document is untouched by it', () => {
  // Ranges out of order still land sorted (Decoration.set's contract), and a decoration set is a
  // VIEW-side value: the document it decorates does not carry a single byte of it.
  const map = new Map([[4, 1], [2, 3]])
  const set = buildSpacers(map, DOC, 17.4)
  const starts = []
  set.between(0, DOC.length, (from) => {
    starts.push(from)
    return true
  })
  assert.deepEqual(starts, [6, 17], 'sorted by position')
  assert.equal(set.size, 2)
})

test('spacerRowsBefore: the rows a line is pushed down by', () => {
  const map = new Map([[1, 2], [3, 1]])
  assert.equal(spacerRowsBefore(map, 1), 2, 'rows before line 1 push line 1 down')
  assert.equal(spacerRowsBefore(map, 2), 2)
  assert.equal(spacerRowsBefore(map, 3), 3, 'line 3 counts its own spacer too')
  assert.equal(spacerRowsBefore(null, 3), 0)
  assert.equal(spacerRowsBefore(map, 'x'), 0, 'a non-integer line counts nothing')
})

test('retintSpacerDom: patches the rendered spacers\' classes from the shared map', () => {
  // The selection-change channel on the DOM side: the caller mutates the shared map, then this
  // patches the spacers already rendered under the root — found by their data attribute, the same
  // spelling toDOM writes. A second mutation repaints again; a missing key is the plain hatch.
  const makeEl = (lineNo) => {
    const el = {
      _class: '',
      getAttribute: (name) => (name === 'data-spacer-line' ? String(lineNo) : null),
    }
    Object.defineProperty(el, 'className', {
      set: (v) => { el._class = v },
      get: () => el._class,
    })
    return el
  }
  const el2 = makeEl(2)
  const el4 = makeEl(4)
  const root = { querySelectorAll: () => [el2, el4] }
  const tints = new Map([[2, 'cm-block-focus']])
  retintSpacerDom(root, tints)
  assert.equal(el2._class, 'cm-diff-spacer cm-block-focus', 'the keyed spacer wears the tint')
  assert.equal(el4._class, 'cm-diff-spacer', 'the unkeyed spacer keeps the plain hatch')
  // The selection moves: the map mutates in place, the patch runs again.
  tints.clear()
  tints.set(4, 'cm-change-focus')
  retintSpacerDom(root, tints)
  assert.equal(el2._class, 'cm-diff-spacer', 'the spacer whose tint left fades back to the hatch')
  assert.equal(el4._class, 'cm-diff-spacer cm-change-focus', 'the new tint lands')
  // Headless / no root / no map: a no-op, never a throw — a canvas view's widget DOM is patched
  // through its own re-render (toDOM reads the same mutated map).
  retintSpacerDom(null, tints)
  retintSpacerDom({}, tints)
  retintSpacerDom(root, null)
})
