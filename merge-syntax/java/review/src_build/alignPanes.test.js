#!/usr/bin/env bun
/**
 * The pane alignment rules (`src/alignPanes.js`): the line LCS, the common-anchor walk, and the
 * spacer maps it produces — pure rules, no DOM, no CodeMirror.
 *
 * The invariant every fixture checks is the one the user asked for: EQUIVALENT LINES SIT AT THE
 * SAME ROW. A pane's row of a line is `lineNo - 1 + spacerRowsBefore(map, lineNo)` — the
 * spacer rows above it push it down — and for every line the LCS matched across the panes, those
 * rows must be equal.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { alignmentSpacers, emptyRegionTints, lcsLineMatches, splitLines } from '../src/alignPanes.js'
import { spacerRowsBefore } from '../src/spacers.js'

/** The row a 1-based line sits at once the pane's spacers are counted in. */
const rowOf = (map, lineNo) => lineNo - 1 + spacerRowsBefore(map, lineNo)

/** The spacer map for one pane index, or the empty map. */
const mapFor = (maps, index) => maps.get(index) ?? new Map()

test('splitLines counts lines the way CodeMirror does', () => {
  assert.deepEqual(splitLines('a\nb'), ['a', 'b'])
  assert.deepEqual(splitLines('a\nb\n'), ['a', 'b', ''], 'a trailing newline is a final empty line')
  assert.deepEqual(splitLines(''), [''], 'the empty document is one empty line')
  assert.deepEqual(splitLines(null), [], 'non-strings yield nothing')
})

test('lcsLineMatches matches identical lines and trims prefix and suffix first', () => {
  assert.deepEqual(lcsLineMatches(['a', 'b', 'c'], ['a', 'b', 'c']), [
    [0, 0],
    [1, 1],
    [2, 2],
  ])
  // The shared prefix and suffix cannot be part of a better alignment, so only the middle DPs:
  // an insertion in the middle matches around it.
  assert.deepEqual(lcsLineMatches(['a', 'b', 'x', 'c'], ['a', 'b', 'c']), [
    [0, 0],
    [1, 1],
    [3, 2],
  ])
  assert.deepEqual(lcsLineMatches([], ['a']), [], 'nothing to match against nothing')
  assert.deepEqual(lcsLineMatches(['a'], []), [], 'and the other way around')
})

test('lcsLineMatches gives up past its cell budget instead of grinding', () => {
  // A pathological pair (no shared structure) with a budget below the middle's size reports
  // NOTHING matched — the prefix/suffix matches stand, the middle does not run.
  const pairs = lcsLineMatches(['a', 'p', 'q'], ['a', 'x', 'y'], 1)
  assert.deepEqual(pairs, [[0, 0]], 'the common prefix still matches; the middle is skipped')
})

test('alignmentSpacers: fewer than two documents, or identical ones, align nothing', () => {
  assert.equal(alignmentSpacers([]).size, 0)
  assert.equal(alignmentSpacers(['a\nb']).size, 0)
  const same = alignmentSpacers(['a\nb\nc', 'a\nb\nc'])
  assert.equal(same.size, 0, 'identical documents need no spacer rows at all')
})

test('alignmentSpacers: an ours-only line costs theirs a spacer before the next matching line', () => {
  // ours has an extra line between B and C; theirs must pad so C sits at the same row in both.
  const maps = alignmentSpacers(['A\nB\nX\nC', 'A\nB\nC'])
  const ours = mapFor(maps, 0)
  const theirs = mapFor(maps, 1)
  assert.equal(ours.size, 0, 'the longer side shows its real lines, unpadded')
  assert.equal(theirs.get(3), 1, 'theirs gets one spacer row before its line 3 (C)')
  // The invariant: C (ours line 4) and C (theirs line 3) sit at the same row.
  assert.equal(rowOf(ours, 4), rowOf(theirs, 3))
  assert.equal(rowOf(ours, 1), rowOf(theirs, 1), 'and so does A')
})

test('alignmentSpacers: a theirs-only line costs ours a spacer', () => {
  const maps = alignmentSpacers(['A\nB\nC', 'A\nB\nX\nC'])
  const ours = mapFor(maps, 0)
  const theirs = mapFor(maps, 1)
  assert.equal(theirs.size, 0)
  assert.equal(ours.get(3), 1, 'ours pads before its line 3 (C)')
  assert.equal(rowOf(ours, 3), rowOf(theirs, 4))
})

test('alignmentSpacers: the tail gap uses the end-of-document sentinel', () => {
  // ours carries a line after the last anchor theirs has: the spacer goes AFTER theirs' last line.
  const maps = alignmentSpacers(['A\nB\nC', 'A\nB'])
  const ours = mapFor(maps, 0)
  const theirs = mapFor(maps, 1)
  assert.equal(ours.size, 0)
  assert.deepEqual([...theirs.entries()], [[3, 1]], 'theirs gets one row after its last line (sentinel key = lineCount + 1)')
  assert.equal(spacerRowsBefore(theirs, 2), 0, 'the sentinel pushes no REAL line down')
})

test('alignmentSpacers: a head gap pads before the first line', () => {
  const maps = alignmentSpacers(['X\nA', 'A'])
  const theirs = mapFor(maps, 1)
  assert.deepEqual([...theirs.entries()], [[1, 1]], 'theirs gets one row before its line 1')
  assert.equal(rowOf(mapFor(maps, 0), 2), rowOf(theirs, 1), 'A sits at the same row in both')
})

test('alignmentSpacers: three panes — a spliced result aligns with both sides', () => {
  // The page's shape: ours | result | theirs, the anchor the LAST. The result carries one extra
  // line (the spliced resolution); ours and theirs are identical.
  const maps = alignmentSpacers(['A\nB\nC\nD', 'A\nB\nX\nC\nD', 'A\nB\nC\nD'])
  const ours = mapFor(maps, 0)
  const result = mapFor(maps, 1)
  const theirs = mapFor(maps, 2)
  // The gap is between B and C: result has 1 line there (X), ours and theirs 0 — gapRows is 1.
  assert.equal(ours.get(3), 1, 'ours pads before C')
  assert.equal(theirs.get(3), 1, 'theirs pads before C')
  assert.equal(result.size, 0, 'the result is the longest side in the gap')
  // Every line the walks matched sits at the same ROW — the line NUMBERS differ across the panes
  // from X on (result carries the extra line), so the pairs are named, not shared indices:
  // ours' C is line 3, result's C is line 4; ours' D is line 4, result's D is line 5.
  assert.equal(rowOf(ours, 1), rowOf(result, 1), 'A aligns ours/result')
  assert.equal(rowOf(ours, 2), rowOf(result, 2), 'B aligns ours/result')
  assert.equal(rowOf(ours, 3), rowOf(result, 4), 'C aligns ours/result')
  assert.equal(rowOf(ours, 4), rowOf(result, 5), 'D aligns ours/result')
  assert.equal(rowOf(ours, 1), rowOf(theirs, 1), 'A aligns ours/theirs')
  assert.equal(rowOf(ours, 2), rowOf(theirs, 2), 'B aligns ours/theirs')
  assert.equal(rowOf(ours, 3), rowOf(theirs, 3), 'C aligns ours/theirs')
  assert.equal(rowOf(ours, 4), rowOf(theirs, 4), 'D aligns ours/theirs')
})

test('alignmentSpacers: a gap pads to the LONGEST side, every side', () => {
  // ours 2 extra lines, result 1, theirs 0 between the anchors: the gap is 2 rows tall in all
  // three panes — result pads by one, theirs by two.
  const maps = alignmentSpacers(['A\nP\nQ\nB', 'A\nR\nB', 'A\nB'])
  const ours = mapFor(maps, 0)
  const result = mapFor(maps, 1)
  const theirs = mapFor(maps, 2)
  assert.equal(ours.size, 0, 'the longest side is unpadded')
  assert.equal(result.get(3), 1, 'result pads one row before B')
  assert.equal(theirs.get(2), 2, 'theirs pads two rows before B')
  assert.equal(rowOf(ours, 4), rowOf(result, 3), 'B aligns ours/result')
  assert.equal(rowOf(ours, 4), rowOf(theirs, 2), 'B aligns ours/theirs')
})

test('alignmentSpacers: documents with nothing in common stack from the top, unpadded', () => {
  // No common anchor: one segment holds everything, and the sides are as long as they are —
  // the degenerate answer is "no alignment to compute", not a crash or a wrong pad.
  const maps = alignmentSpacers(['A', 'B'])
  assert.equal(maps.size, 0)
})

test('alignmentSpacers: a record hint re-keys the gap beside the pane\'s own change line', () => {
  // The mis-placed blank block of 2026-12-26: the walk keys a gap before the NEXT line every pane
  // matched, so a change whose own line sits inside the gap's segment ended up with the block
  // BELOW it. The model's hint names the line the gap must sit before; the walk re-keys only when
  // the hint falls inside that gap's segment.
  const docs = ['A\nX\nB', 'A\nP\nQ\nB']
  const plain = alignmentSpacers(docs)
  const plainOurs = mapFor(plain, 0)
  assert.equal(plainOurs.get(3), 1, 'without the hint the block sits below X, before B')
  assert.equal(plainOurs.has(2), false)
  const hinted = alignmentSpacers(docs, undefined, [[2], null])
  const ours = mapFor(hinted, 0)
  assert.equal(ours.get(2), 1, 'with the hint the block sits above X, where the record says')
  assert.equal(ours.has(3), false)
  // A hint outside the segment changes nothing: line 4 is past the document's last line.
  const outside = alignmentSpacers(docs, undefined, [[4], null])
  assert.equal(mapFor(outside, 0).get(3), 1)
  // The anchor pane carries no gap of its own here — a hint on it is inert.
  const anchorHinted = alignmentSpacers(docs, undefined, [null, [2]])
  assert.equal(mapFor(anchorHinted, 1).size, 0)
})

test('alignmentSpacers: empty side texts are one empty line each, like CodeMirror counts them', () => {
  const maps = alignmentSpacers(['', 'a'])
  // '' splits to [''] — one empty line; 'a' is one line; nothing matches, nothing pads.
  assert.equal(maps.size, 0)
})

// The offsets below name lines of 'alpha\nbeta\ngamma\ndelta': line 1 spans [0, 6), line 2 [6, 11),
// line 3 [11, 17), line 4 [17, 22) — a triple's `to` includes the trailing newline, the way
// sourcePanes.lineSpanRange builds them.

test('emptyRegionTints: a single-line tint paints the widget AND stays on its line', () => {
  // The 2026-12-26 rule (reversing the 2026-12-25 move): the participant line keeps its
  // background — the reported mis-mark was the left pane's annotation losing it to the blank
  // block beside it — and the block carries the same tint, because the two say different
  // things: the block is the region's visual body on this pane, the line its participant.
  const map = new Map([[3, 2]])
  const triple = { from: 11, to: 17, className: 'cm-change-focus' }
  const { tints, kept } = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], map)
  assert.equal(tints.get(3), 'cm-change-focus')
  assert.deepEqual(kept, [triple], 'the line keeps its tint — losing it was the mis-mark')
})

test('emptyRegionTints: the dimmed complement never tints a widget, whatever the map says', () => {
  const map = new Map([[3, 2]])
  const dim = { from: 11, to: 17, className: 'cm-dimmed' }
  const { tints, kept } = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [dim], map)
  assert.equal(tints.size, 0, 'a dim is not a mark')
  assert.deepEqual(kept, [dim])
})

test('emptyRegionTints: multi-line and unkeyed triples stay on their lines', () => {
  const doc = 'alpha\nbeta\ngamma\ndelta'
  const map = new Map([[3, 2]])
  // Two lines (2-3): a real region with real lines — the tint cannot ride one widget.
  const multi = { from: 6, to: 17, className: 'cm-change-focus' }
  // One line (4) whose key has no spacer rows: alignment off or no gap ends there.
  const unkeyed = { from: 17, to: 22, className: 'cm-change-focus' }
  const { tints, kept } = emptyRegionTints(doc, [multi, unkeyed], map)
  assert.equal(tints.size, 0)
  assert.deepEqual(kept, [multi, unkeyed])
})

test('emptyRegionTints: the selection\'s focus wins the widget over a change\'s tint', () => {
  // paneDecorations merges changes FIRST and the selection's focus after, so iterating in order
  // and letting the later triple overwrite gives the block precedence — the lines' precedence.
  const map = new Map([[3, 2]])
  const change = { from: 11, to: 17, className: 'cm-change-focus' }
  const focus = { from: 11, to: 17, className: 'cm-block-focus' }
  const { tints, kept } = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [change, focus], map)
  assert.equal(tints.get(3), 'cm-block-focus')
  assert.deepEqual(kept, [change, focus], 'both lines keep their tints')
  // The reverse order — focus first — leaves the change winning, the same as the lines.
  const reversed = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [focus, change], map)
  assert.equal(reversed.tints.get(3), 'cm-change-focus')
})

test('emptyRegionTints: the end-of-document sentinel takes the last line\'s tint', () => {
  // An insertion after the final line anchors the last line; the gap's rows sit at the sentinel
  // key (lineCount + 1), so the widget keyed there carries the tint as well.
  const map = new Map([[5, 1]])
  const triple = { from: 17, to: 22, className: 'cm-change-focus' }
  const { tints, kept } = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], map)
  assert.equal(tints.get(5), 'cm-change-focus')
  assert.deepEqual(kept, [triple])
  // The same triple with NO key for line 4 and no sentinel key stays on the line — the gap does
  // not end at the document's end, so there is no block beside it.
  const noSentinel = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], new Map([[2, 1]]))
  assert.equal(noSentinel.tints.size, 0)
  assert.deepEqual(noSentinel.kept, [triple])
  // A key AT line 4 (rows before the last line) also carries the tint — the rule keys on the
  // line the triple covers, sentinel or not.
  const atLine = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], new Map([[4, 1]]))
  assert.equal(atLine.tints.get(4), 'cm-change-focus')
})

test('emptyRegionTints: an anchor one line above its gap tints the block below it too', () => {
  // Measured 2026-12-25 (SampleManager change [6]): an insertion anchored ours line 1155 while
  // the gap's spacer key was 1156 — the block sits BELOW the anchor line. The L+1 fallback puts
  // the tint on that block; the line keeps its own tint beside it (2026-12-26).
  const map = new Map([[4, 1]])
  const triple = { from: 11, to: 17, className: 'cm-change-focus' } // line 3
  const { tints, kept } = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], map)
  assert.equal(tints.get(4), 'cm-change-focus')
  assert.deepEqual(kept, [triple])
  // L wins over L+1 when both keys exist: the triple's own line is the block it marks.
  const both = emptyRegionTints('alpha\nbeta\ngamma\ndelta', [triple], new Map([[3, 1], [4, 1]]))
  assert.equal(both.tints.get(3), 'cm-change-focus')
  assert.equal(both.tints.has(4), false)
})

test('emptyRegionTints: CRLF documents measure in the normalised space', () => {
  // lineSpanRange and editorStateFor normalise before measuring, so the triple's offsets are
  // normalised-space offsets; the bridge must not shift them back by the carriage returns.
  const doc = 'alpha\r\nbeta\r\ngamma'
  const map = new Map([[2, 1]])
  const triple = { from: 6, to: 11, className: 'cm-block-focus' }
  const { tints, kept } = emptyRegionTints(doc, [triple], map)
  assert.equal(tints.get(2), 'cm-block-focus')
  assert.deepEqual(kept, [triple])
})

test('emptyRegionTints: no map or nothing keyed is a passthrough', () => {
  const triple = { from: 11, to: 17, className: 'cm-change-focus' }
  const doc = 'alpha\nbeta\ngamma\ndelta'
  for (const map of [null, undefined, new Map()]) {
    const { tints, kept } = emptyRegionTints(doc, [triple], map)
    assert.equal(tints.size, 0)
    assert.deepEqual(kept, [triple], 'without spacer rows the line keeps its tint')
  }
  const none = emptyRegionTints(doc, null, new Map([[3, 2]]))
  assert.equal(none.tints.size, 0)
  assert.equal(none.kept, null, 'no decorations is nothing to keep')
})

test('emptyRegionTints: no dimmed complement is ever added any more', () => {
  // The 2026-12-25 second pass added a cm-dimmed complement to every line a tint moved off; the
  // 2026-12-26 reversal keeps the tint ON the line, so there is no vacated line to complement —
  // the decoration list passes through unchanged whatever the toggle says (the argument is gone).
  const doc = 'alpha\nbeta\ngamma\ndelta'
  const map = new Map([[3, 2]])
  const triple = { from: 11, to: 17, className: 'cm-block-focus' }
  const { tints, kept } = emptyRegionTints(doc, [triple], map)
  assert.equal(tints.get(3), 'cm-block-focus')
  assert.deepEqual(kept, [triple], 'the line keeps its mark; no complement rides along')
})

test('emptyRegionTints: an anchor triple tints its widget and stays OFF its line', () => {
  // The anchor exception (the asks of 2026-12-26, second and third reports): an empty range's
  // side carries no lines, so its anchor line must stay unlit ("the NextPreview line is actually
  // untouched") — but the blank block standing in for the other side's content must still read
  // as part of the change ("blank blocks we inject have no coloring to be discernable"). So the
  // anchor paints its widget carrying the tint and is STRIPPED from the line list: the block says
  // "this gap is the change" while the line beside it stays ordinary source.
  const doc = 'alpha\nbeta\ngamma\ndelta'
  const map = new Map([[3, 2]])
  const anchor = { from: 11, to: 17, className: 'cm-change-focus', anchor: true }
  const { tints, kept } = emptyRegionTints(doc, [anchor], map)
  assert.equal(tints.get(3), 'cm-change-focus', 'the block beside the anchor carries the tint')
  assert.equal(kept, null, 'the anchor leaves NOTHING on its line')
  // A participant beside it keeps its line's tint: the anchor does not displace it.
  const participant = { from: 11, to: 17, className: 'cm-block-focus' }
  const both = emptyRegionTints(doc, [anchor, participant], map)
  assert.equal(both.tints.get(3), 'cm-block-focus', 'the later participant wins the widget')
  assert.deepEqual(both.kept, [participant], 'the participant stays on its line, the anchor does not')
  // The L+1 keying works for anchors too: the block sitting BELOW the anchor line.
  const below = emptyRegionTints(doc, [anchor], new Map([[4, 1]]))
  assert.equal(below.tints.get(4), 'cm-change-focus')
  assert.equal(below.kept, null)
  // Without spacer rows there is no block to carry the tint — the anchor vanishes with the map.
  const plain = emptyRegionTints(doc, [anchor], null)
  assert.equal(plain.tints.size, 0)
  assert.equal(plain.kept, null)
})