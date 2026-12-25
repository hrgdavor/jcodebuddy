#!/usr/bin/env bun
/**
 * The detail view's pane rules (`src/sourcePanes.js`): where a block sits in a whole source, the
 * result document's splice, the dim ranges, the jump dropdown's easy-vs-human split, and the
 * fallback when the report carries no whole-file sources.
 *
 * The fixtures are the two shapes the page must serve: the corpus case (`sources` present, the
 * side text verbatim inside the whole file — the shape `MergeReportWriter` writes now) and the
 * sample report's shape (no `sources` at all — today's side-text-only panes, nothing dimmed).
 *
 * Run from `merge-java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  blockDocStarts,
  blockRangeFor,
  cardIdFor,
  dimRanges,
  hunkEntryFor,
  hunkTheirsDelta,
  jumpEntries,
  reconstructHead,
  lineSpanRange,
  orderedBlockList,
  sideTextFor,
  spliceResult,
  selectionModelFor,
  textLineCount,
  allChangesRanges,
  changeAtLine,
  tagIndex,
  snapRangeToLines,
  wheelStep,
} from '../src/sourcePanes.js'

/** The corpus case's shape, shrunk: one block, the side text verbatim in the whole source. */
const corpusFile = () => ({
  filePath: 'conflicted.java',
  sources: {
    ours: 'package p;\n\nclass C {\n\t@Override\n\tvoid m() {}\n}\n',
    theirs: 'package p;\n\nclass C {\n\tvoid m() {}\n\tvoid extra() {}\n}\n',
    base: null,
  },
  conflicts: [
    {
      type: 'STRUCTURAL_CHANGE',
      region: { startLine: 4, endLine: 5 },
      sides: { base: '', branch1: '\t@Override', branch2: '\tvoid m() {}\n\tvoid extra() {}' },
    },
  ],
  resolutions: [
    {
      type: 'STRUCTURAL_CHANGE',
      kind: 'AUTO',
      region: { startLine: 4, endLine: 5 },
      resolvedCode: '\tvoid m() {}\n\tvoid extra() {}\n\t@Override',
    },
  ],
})

/** The sample report's shape: sides on the resolution, no file-level sources. */
const sampleFile = () => ({
  filePath: 'src/PaymentProcessor.java',
  conflicts: [{ type: 'IMPORT_ADD', region: { startLine: 3, endLine: 6 } }],
  resolutions: [
    {
      type: 'IMPORT_ADD',
      kind: 'AUTO',
      region: { startLine: 3, endLine: 6 },
      resolvedCode: 'import a;\nimport b;\n',
      sides: { base: null, branch1: 'import a;\n', branch2: 'import b;\n' },
    },
  ],
})

test('sideTextFor reads both spellings and says null when the side carries no text', () => {
  assert.equal(sideTextFor({ branch1: 'x', branch2: 'y' }, 'ours'), 'x')
  assert.equal(sideTextFor({ branch1: 'x', branch2: 'y' }, 'theirs'), 'y')
  assert.equal(sideTextFor({ branch1Code: 'c1', branch2Code: 'c2' }, 'ours'), 'c1')
  assert.equal(sideTextFor({ branch1Code: 'c1', branch2Code: 'c2' }, 'theirs'), 'c2')
  // The Code spelling wins when both are present.
  assert.equal(sideTextFor({ branch1: 'old', branch1Code: 'new' }, 'ours'), 'new')
  assert.equal(sideTextFor(null, 'ours'), null)
  assert.equal(sideTextFor({}, 'ours'), null)
  assert.equal(sideTextFor({ branch1: 42 }, 'ours'), null, 'a non-string side is no text')
})

test('textLineCount counts the lines a side text occupies, not its newlines', () => {
  assert.equal(textLineCount('a\nb'), 2)
  assert.equal(textLineCount('a\n'), 1, 'the trailing newline is the last line ending, not a line')
  assert.equal(textLineCount(''), 0)
  assert.equal(textLineCount(null), 0)
  assert.equal(textLineCount(undefined), 0)
})

/**
 * A consistent two-block file: the worktree is ours with each block's side replaced by its
 * marked-up block, so the walk's shifts are checkable against real line positions.
 *
 * worktree (1-based): 1-2 P, 3-8 MARK1 (wtLen 6: <<<<, o1, ====, t1, t2, >>>>), 9 mid,
 * 10-14 MARK2 (wtLen 5), 15-16 Q.
 * ours = P + o1 + mid + o2 + Q      → o1 at 0-based 2, o2 at 0-based 4.
 * theirs = P + t1 t2 + mid + t3 + Q → t1 at 0-based 2, t3 at 0-based 5.
 */
const walkFile = () => ({
  filePath: 'walk.java',
  sources: {
    ours: 'a\nb\no1\nm1\no2\nq1\n',
    theirs: 'a\nb\nt1\nt2\nm1\nt3\nq1\n',
    base: null,
  },
  conflicts: [
    { type: 'T1', region: { startLine: 3, endLine: 8 }, sides: { base: '', branch1: 'o1\n', branch2: 't1\nt2\n' } },
    { type: 'T2', region: { startLine: 10, endLine: 14 }, sides: { base: '', branch1: 'o2\n', branch2: 't3\n' } },
  ],
  resolutions: [
    { type: 'T1', kind: 'AUTO', region: { startLine: 3, endLine: 8 }, resolvedCode: 'r1\nr2\nr3\n' },
    { type: 'T2', kind: 'AUTO', region: { startLine: 10, endLine: 14 }, resolvedCode: 'r4\n' },
  ],
  changes: [
    // The report's contract (MergeReviewTool's lineChanges(HEAD, sources.ours)): the ours-side
    // coords walk HEAD, the theirs-side coords walk sources.ours. Both hunks are INSERTIONS of
    // lines sources.ours already carries that HEAD lacks: 'q1' at sources.ours 0-based 5, and 'a'
    // at 0 — so HEAD is sources.ours without those two lines.
    { kind: 'INSERTION', oursStart: 4, oursEnd: 4, theirsStart: 5, theirsEnd: 6, oursLines: [], theirsLines: ['q1'] },
    { kind: 'INSERTION', oursStart: 0, oursEnd: 0, theirsStart: 0, theirsEnd: 1, oursLines: [], theirsLines: ['a'] },
  ],
})

const unlocatedFile = () => ({
  ...walkFile(),
  conflicts: [{ type: 'T1', region: null, sides: walkFile().conflicts[0].sides }],
  resolutions: [{ type: 'T1', kind: 'AUTO', region: null, resolvedCode: 'x\n' }],
})

test('orderedBlockList lays the blocks out in file order with the lengths the walk subtracts', () => {
  const file = walkFile()
  file.leftoverBlocks = [
    { startLine: 15, endLine: 16, outcome: 'LEFT_UNCLASSIFIED', sides: { branch1: 'q1\n', branch2: 'q1\n' } },
  ]
  const ordered = orderedBlockList(file)
  assert.deepEqual(ordered.map((e) => e.region.startLine), [3, 10, 15], 'file order, leftovers included')
  assert.deepEqual(
    ordered.map((e) => [e.wtLen, e.oursLen, e.theirsLen, e.resLen]),
    [[6, 1, 2, 3], [5, 1, 1, 1], [2, 1, 1, 0]],
  )
  // An unlocated block carries wtLen 0 and no start: the walk's "data missing" case.
  assert.equal(orderedBlockList(unlocatedFile())[0].wtLen, 0)
})

test('the offset walk shifts each pane by what every earlier block costs in it', () => {
  const ordered = orderedBlockList(walkFile())
  // ours: block 0's side at 0-based 2; block 1 at 9 - (6-1) = 4.
  assert.deepEqual(blockDocStarts(ordered, 'ours'), [2, 4])
  // theirs: block 0 at 2; block 1 at 9 - (6-2) = 5.
  assert.deepEqual(blockDocStarts(ordered, 'theirs'), [2, 5])
  // result: only the SELECTED block carries its code's length; the others keep ours-side lengths.
  // With block 0 spliced (3 code lines for its 1-line side), block 1 sits at 9 - (6-3) = 6; with
  // block 1 selected, block 0 keeps its ours-side length and block 1 starts at 9 - (6-1) = 4.
  assert.deepEqual(blockDocStarts(ordered, 'result', 0, 3), [2, 6])
  assert.deepEqual(blockDocStarts(ordered, 'result', 1, 1), [2, 4])
  assert.equal(blockDocStarts(orderedBlockList(unlocatedFile()), 'ours')[0], null)
})

test('blockRangeFor lands on the block\'s own line even when the side text occurs earlier too', () => {
  // The real report's failure: "\tOverride" occurs many times and the substring search lit the
  // FIRST one. Here the side text occurs on EVERY line; the block is the LAST.
  const file = {
    filePath: 'rep.java',
    sources: { ours: 'x\nx\nx\nx\nx\n', theirs: 'x\nx\nx\nx\nx\n', base: null },
    conflicts: [{ type: 'T', region: { startLine: 5, endLine: 5 }, sides: { base: '', branch1: 'x\n', branch2: 'x\n' } }],
    resolutions: [{ type: 'T', kind: 'AUTO', region: { startLine: 5, endLine: 5 }, resolvedCode: 'x\n' }],
  }
  const ordered = orderedBlockList(file)
  const oursRange = blockRangeFor(ordered, 0, 'ours', file.sources.ours)
  assert.deepEqual(oursRange, lineSpanRange(file.sources.ours, 4, 5))
  assert.ok(oursRange.from > 0, 'not the FIRST occurrence: the walk reads the region, not the text')
  assert.equal(file.sources.ours.slice(oursRange.from, oursRange.to), 'x\n', 'the range is a whole line')
})

test('hunkTheirsDelta crosses exactly the blocks that lie entirely before the hunk', () => {
  // The record's theirs coords walk sources.ours; the theirs-side panes show sources.theirs,
  // which costs one more line at block 0 (2 lines against ours' 1).
  const ordered = orderedBlockList(walkFile())
  assert.equal(hunkTheirsDelta(ordered, 3), 1, 'block 0 (theirs 2 lines for ours 1) lies before it')
  assert.equal(hunkTheirsDelta(ordered, 0), 0, 'before every block')
  assert.equal(hunkTheirsDelta(ordered, 5), 1, 'block 0 before it; block 1 starts AT it (ours 4..5), not before')
  assert.equal(hunkTheirsDelta(ordered, 2), 0, 'inside block 0\'s own span: nothing entirely before')
  assert.equal(hunkTheirsDelta(ordered, NaN), 0)
})

test('reconstructHead rebuilds HEAD by splicing the records back, last change first', () => {
  const file = walkFile()
  // sources.ours = a b o1 m1 o2 q1; the two INSERTION records remove q1 and a from it.
  assert.equal(reconstructHead(file), 'b\no1\nm1\no2\n')
  // A DELETION record (HEAD's line, an empty theirs range) splices the line back in.
  const del = {
    sources: { ours: 'a\nc\n' },
    changes: [{ kind: 'DELETION', theirsStart: 1, theirsEnd: 1, oursLines: ['b'] }],
  }
  assert.equal(reconstructHead(del), 'a\nb\nc\n')
  assert.equal(reconstructHead(sampleFile()), null, 'no whole source: nothing to rebuild')
  assert.equal(
    reconstructHead(corpusFile()),
    corpusFile().sources.ours,
    'no changes: HEAD IS the reconstruction',
  )
})

test('allChangesRanges lights every change in each pane document\'s own space', () => {
  const file = walkFile()
  const ordered = orderedBlockList(file)
  const texts = (doc, ranges) => (ranges ?? []).map((r) => doc.slice(r.from, r.to))
  // 'ours' (sources.ours): blocks on the ours-side walk, hunks on the records' theirs coords —
  // the two sides first, then the hunks (q1 at theirs 5, a at theirs 0).
  const oursDoc = file.sources.ours
  assert.deepEqual(
    texts(oursDoc, allChangesRanges({ ordered, changes: file.changes, doc: oursDoc, space: 'ours' })),
    ['o1\n', 'o2\n', 'q1\n', 'a\n'],
  )
  // 'head' (rebuilt HEAD = b/o1/m1/o2): hunks on the ours coords, blocks shifted across the
  // changes before them. The 'q1' hunk's anchor (HEAD line 4) is the blank last line, so it
  // falls back to the line it follows — 'o2', the same line the block lights: the overlap is the
  // point, the selected change lights twice over.
  const headDoc = reconstructHead(file)
  assert.deepEqual(
    texts(headDoc, allChangesRanges({ ordered, changes: file.changes, doc: headDoc, space: 'head' })),
    ['o1\n', 'o2\n', 'o2\n', 'b\n'],
  )
  // 'theirs' (sources.theirs): blocks on the theirs-side walk, hunks mapped across the block
  // deltas before them (block 0 costs one extra line: delta 1 for the q1 hunk).
  const theirsDoc = file.sources.theirs
  assert.deepEqual(
    texts(theirsDoc, allChangesRanges({ ordered, changes: file.changes, doc: theirsDoc, space: 'theirs' })),
    ['t1\nt2\n', 't3\n', 'q1\n', 'a\n'],
  )
  // 'result' (ours with block 0's 3 code lines spliced over its 1-line side): the selected block
  // lights as its code, block 1 shifts to line 6, and the hunks shift by the splice's delta (+2)
  // when they lie after the block.
  const r0 = blockRangeFor(ordered, 0, 'ours', oursDoc)
  const resultDoc = spliceResult(oursDoc, r0.from, r0.to, 'r1\nr2\nr3\n')
  assert.deepEqual(
    texts(resultDoc, allChangesRanges({
      ordered,
      changes: file.changes,
      doc: resultDoc,
      space: 'result',
      codeLines: 3,
      selectedIndex: 0,
    })),
    ['r1\nr2\nr3\n', 'o2\n', 'q1\n', 'a\n'],
  )
  // No document, no ranges: the fallback shapes carry nothing to light.
  assert.equal(allChangesRanges({ ordered, changes: file.changes, doc: null, space: 'ours' }), null)
  assert.equal(allChangesRanges({ ordered, changes: [], doc: '', space: 'ours' }), null)
})

test('the model carries every change\'s ranges per pane document', () => {
  const file = walkFile()
  const texts = (pane) => (pane.changes ?? []).map((r) => pane.doc.slice(r.from, r.to))
  // Block selection on block 0 (the dropdown's first entry for a conflicted file): the result
  // pane's changes light the spliced code, the ours pane the ours-side walk, theirs the
  // theirs-side walk — every change, in each pane's own document.
  // (The dropdown lists in file order now, so the first BLOCK entry — not the first entry —
  // is the block-0 selection.)
  const firstBlock = jumpEntries(file).find((e) => e.selKind === 'block')
  const m = selectionModelFor({ file, entry: firstBlock, code: 'r1\nr2\nr3\n' })
  assert.deepEqual(texts(m.panes[0]), ['o1\n', 'o2\n', 'q1\n', 'a\n'])
  assert.deepEqual(texts(m.panes[1]), ['r1\nr2\nr3\n', 'o2\n', 'q1\n', 'a\n'])
  assert.deepEqual(texts(m.panes[2]), ['t1\nt2\n', 't3\n', 'q1\n', 'a\n'])
  // A hunk selection on the corpus shape: the ours pane (rebuilt HEAD) carries the block's ours
  // side and the hunk's anchor — the same line twice; the merge panes the theirs side and the
  // inserted line. Side texts are referenced, never spelled, so no escape can drift.
  const cfile = corpusFile()
  cfile.changes = [
    { kind: 'INSERTION', oursStart: 2, oursEnd: 2, theirsStart: 2, theirsEnd: 3, oursLines: [], theirsLines: ['class C {'] },
  ]
  const hm = selectionModelFor({ file: cfile, entry: hunkEntryFor(cfile, 0) })
  const blockSide = sideTextFor(cfile.conflicts[0].sides, 'ours')
  const theirsSide = sideTextFor(cfile.conflicts[0].sides, 'theirs')
  assert.deepEqual(texts(hm.panes[0]), [blockSide + '\n', blockSide + '\n'])
  assert.deepEqual(texts(hm.panes[1]), [theirsSide + '\n', 'class C {\n'])
})

test('spliceResult replaces the block range with the code', () => {
  assert.equal(spliceResult('aa\nbb\ncc', 3, 5, 'XX'), 'aa\nXX\ncc')
  assert.equal(spliceResult('aa\nbb', 3, 5, ''), 'aa\n', 'an empty code deletes the block')
  assert.equal(spliceResult('aa\nbb', 0, 2, 'Z'), 'Z\nbb')
  assert.equal(spliceResult('aa', 0, 2, null), '', 'a null code is the empty code')
})

test('dimRanges covers every line: the block bright, everything else dimmed', () => {
  const doc = 'l1\nl2\nl3\nl4'
  // The block is line 2's text (offsets 3..5).
  const ranges = dimRanges(doc, 3, 5)
  assert.equal(ranges.length, 4, 'every line gets a range')
  assert.deepEqual(ranges[0], { from: 0, to: 3, className: 'cm-dimmed' }, 'line 1 including its newline')
  assert.deepEqual(ranges[1], { from: 3, to: 6, className: 'cm-block-focus' }, 'line 2, the block')
  assert.deepEqual(ranges[2], { from: 6, to: 9, className: 'cm-dimmed' }, 'line 3')
  assert.deepEqual(ranges[3], { from: 9, to: 11, className: 'cm-dimmed' }, 'the last line, no newline to cover')
  // A multi-line block keeps every line it touches bright.
  const multi = dimRanges('a\nbb\nccc\nd', 2, 7)
  assert.deepEqual(multi.map((r) => r.className), ['cm-dimmed', 'cm-block-focus', 'cm-block-focus', 'cm-dimmed'])
  // The whole document as the block: nothing dims.
  const all = dimRanges('a\nb', 0, 3)
  assert.ok(all.every((r) => r.className === 'cm-block-focus'))
  // Degenerate inputs produce no ranges rather than broken ones.
  assert.deepEqual(dimRanges('x', 5, 2), [])
  assert.deepEqual(dimRanges('x', NaN, 3), [])
  assert.deepEqual(dimRanges(null, 0, 1), [])
})

test('dimRanges emits nothing for the empty trailing line', () => {
  const ranges = dimRanges('a\n', 0, 1)
  assert.equal(ranges.length, 1)
  assert.deepEqual(ranges[0], { from: 0, to: 2, className: 'cm-block-focus' })
})

test('dimRanges keeps the change ranges out of the dimmed complement', () => {
  // Lines a(0) b(2) c(4) d(6) e(8); the block is line c (offsets 4..5).
  const doc = 'a\nb\nc\nd\ne\n'
  const base = dimRanges(doc, 4, 5)
  assert.equal(base.length, 5, 'five lines: four dimmed, one focus')
  // With lines a and e kept as changes, they leave the complement: the dimmed background is
  // b and d only — the changes stay visible under their own tint instead of fading with the
  // noise (the ask: in dimming mode the other changes must stay visible).
  const kept = dimRanges(doc, 4, 5, [
    { from: 0, to: 2 },
    { from: 8, to: 10 },
  ])
  assert.deepEqual(
    kept.filter((r) => r.className === 'cm-dimmed').map((r) => doc.slice(r.from, r.to)),
    ['b\n', 'd\n'],
  )
  // The block's own line stays in the complement as cm-block-focus — kept ranges never touch it.
  assert.ok(kept.some((r) => r.className === 'cm-block-focus' && doc.slice(r.from, r.to) === 'c\n'))
  // The block still wins where a kept range covers it: line c keeps cm-block-focus, never a
  // dimmed class.
  const overlap = dimRanges(doc, 4, 5, [{ from: 4, to: 6 }])
  assert.ok(overlap.some((r) => r.className === 'cm-block-focus'), 'the block keeps its focus class')
  assert.ok(!overlap.some((r) => r.className === 'cm-dimmed' && r.from === 4), 'and never gains a dimmed one')
})

test('allChangesRanges tags every range with the identity click-to-focus resolves', () => {
  const file = walkFile()
  const ordered = orderedBlockList(file)
  const ranges = allChangesRanges({ ordered, changes: file.changes, doc: file.sources.ours, space: 'ours' })
  // The blocks name the region the report carries (the stable key — object identity does not
  // survive the walk re-running blocksOf); the hunks their change index. tagIndex turns either
  // into the position jumpEntries builds its entries from.
  assert.deepEqual(ranges.map((r) => r.selKind), ['block', 'block', 'hunk', 'hunk'])
  assert.deepEqual(ranges[0].region, file.conflicts[0].region)
  assert.deepEqual(ranges[1].region, file.conflicts[1].region)
  assert.equal(tagIndex(file, ranges[0]), 0)
  assert.equal(tagIndex(file, ranges[1]), 1)
  assert.equal(ranges[2].index, 0)
  assert.equal(ranges[3].index, 1)
  assert.equal(tagIndex(file, ranges[2]), 0)
  assert.equal(tagIndex(file, ranges[3]), 1)
  assert.ok(ranges.every((r) => r.className === 'cm-change-focus'))
  // A tag that matches nothing resolves to -1, not a wrong position.
  assert.equal(tagIndex(file, { selKind: 'block', region: { startLine: 999, endLine: 1000 } }), -1)
  assert.equal(tagIndex(file, null), -1)
  assert.equal(tagIndex(file, { selKind: 'hunk' }), -1)
})

test('changeAtLine hits the change under a clicked line — first range wins, misses are null', () => {
  const file = walkFile()
  const ordered = orderedBlockList(file)
  const doc = file.sources.ours // lines: 1 a, 2 b, 3 o1, 4 m1, 5 o2, 6 q1
  const ranges = allChangesRanges({ ordered, changes: file.changes, doc, space: 'ours' })
  // Line 3 is o1 — block T1's ours line; line 5 is o2 — block T2.
  assert.equal(tagIndex(file, changeAtLine({ doc, changes: ranges, line: 3 })), 0)
  assert.equal(tagIndex(file, changeAtLine({ doc, changes: ranges, line: 5 })), 1)
  // The hunks: line 1 anchors the 'a' insertion (index 1), line 6 the 'q1' one (index 0).
  assert.equal(changeAtLine({ doc, changes: ranges, line: 1 }).index, 1)
  assert.equal(changeAtLine({ doc, changes: ranges, line: 6 }).index, 0)
  // Outside every change (line 4 is the mid line), past the document, malformed.
  assert.equal(changeAtLine({ doc, changes: ranges, line: 4 }), null)
  assert.equal(changeAtLine({ doc, changes: ranges, line: 99 }), null)
  assert.equal(changeAtLine({ doc, changes: ranges, line: 0 }), null)
  assert.equal(changeAtLine({ doc: null, changes: ranges, line: 1 }), null)
  assert.equal(changeAtLine({ doc, changes: null, line: 1 }), null)
})

test('selectionModelFor on a two-block file: every pane dims around ITS side of the selected block', () => {
  const file = walkFile()
  // File order: pick the block entries by kind, not by position in the list.
  const blocks = jumpEntries(file).filter((e) => e.selKind === 'block')
  const first = selectionModelFor({ file, entry: blocks[0], code: file.resolutions[0].resolvedCode })
  assert.deepEqual(first.panes.map((p) => p.key), ['ours', 'result', 'theirs'])
  const bright = (pane) => pane.dim.filter((r) => r.className === 'cm-block-focus')
    .map((r) => pane.doc.slice(r.from, r.to).trim())
  assert.deepEqual(bright(first.panes[0]), ['o1'], 'ours: the block\'s own line')
  assert.deepEqual(bright(first.panes[1]), ['r1', 'r2', 'r3'], 'result: the spliced code')
  assert.deepEqual(bright(first.panes[2]), ['t1', 't2'], 'theirs: the block\'s other side')
  // The SECOND block walks past the first: different lines brighten.
  const second = selectionModelFor({ file, entry: blocks[1], code: file.resolutions[1].resolvedCode })
  assert.deepEqual(bright(second.panes[0]), ['o2'])
  assert.deepEqual(bright(second.panes[2]), ['t3'])
  // Each pane carries its OWN scroll line: the line its focus starts on (1-based).
  assert.deepEqual(first.panes.map((p) => p.scrollLine), [3, 3, 3])
  assert.deepEqual(second.panes.map((p) => p.scrollLine), [5, 5, 6])
})

test('selectionModelFor on a conflicted file\'s hunk: the ours pane carries HEAD, the merge panes the merge', () => {
  const file = walkFile()
  // Hunk 0 inserts sources.ours's 'q1' (0-based 5) into the merge: HEAD lacks it. The ours pane
  // is the rebuilt HEAD (b o1 m1 o2), the insertion's empty ours range anchors on HEAD's last
  // content line (the anchor at HEAD 4 is blank, so the fallback line lights); the merge panes
  // light 'q1' in their own document. The line numbers differ by the drift: HEAD's anchor is
  // line 4, the merge's lit line 7.
  const first = selectionModelFor({ file, entry: hunkEntryFor(file, 0) })
  assert.deepEqual(first.panes.map((p) => p.key), ['ours', 'result', 'theirs'],
    'every change type keeps the three-pane frame')
  assert.equal(first.panes[0].doc, 'b\no1\nm1\no2\n', 'ours: branch 1\'s actual file, rebuilt')
  const bright = (pane) => pane.dim.filter((r) => r.className === 'cm-block-focus')
    .map((r) => pane.doc.slice(r.from, r.to).trim())
  assert.deepEqual(bright(first.panes[0]), ['o2'], 'ours: the line the insertion follows in HEAD')
  assert.deepEqual(bright(first.panes[1]), ['q1'], 'result: the inserted line, lit in the merge')
  assert.deepEqual(bright(first.panes[2]), ['q1'], 'theirs: the same')
  assert.deepEqual(first.panes.map((p) => p.scrollLine), [4, 7, 7],
    'each pane scrolls to its OWN document\'s line for the same change')
  // Hunk 1 inserts sources.ours's 'a' (0-based 0): HEAD's head line lights, the merge's 'a' too.
  const second = selectionModelFor({ file, entry: hunkEntryFor(file, 1) })
  assert.equal(second.panes[0].doc, 'b\no1\nm1\no2\n')
  assert.deepEqual(bright(second.panes[0]), ['b'])
  assert.deepEqual(bright(second.panes[1]), ['a'])
  assert.deepEqual(bright(second.panes[2]), ['a'])
})

test('jumpEntries lists a conflicted file\'s changes in FILE order, hunks between the blocks', () => {
  // No kind priority (reported 2026-12-25: a block listed first while its lines sat mid-file):
  // walkFile's hunks sit at ours L0-0 and ours L4-4, its blocks at lines 3-8 and 10-14, so the
  // list interleaves them by position: hunk(0), block(3-8), hunk(4), block(10-14).
  const file = walkFile()
  const entries = jumpEntries(file)
  assert.deepEqual(entries.map((e) => e.selKind), ['hunk', 'block', 'hunk', 'block'])
  assert.equal(entries[0].label, 'silent merge: INSERTION ours L0-0')
  assert.equal(entries[2].label, 'silent merge: INSERTION ours L4-4')
  assert.equal(entries[0].id, hunkEntryFor(file, 1).id)
  assert.equal(entries[2].id, hunkEntryFor(file, 0).id)
})

test('cardIdFor names a card by its lines, or by its index when the report is silent', () => {
  assert.equal(cardIdFor('a.java', 'block', { startLine: 9, endLine: 24 }, 0), 'card::a.java::block::9-24')
  assert.equal(cardIdFor('a.java', 'leftover', { startLine: 1, endLine: 2 }, 3), 'card::a.java::leftover::1-2')
  assert.equal(cardIdFor('a.java', 'block', null, 2), 'card::a.java::block::idx2')
  assert.equal(cardIdFor('a.java', 'block', { startLine: 1.5, endLine: 2 }, 0), 'card::a.java::block::idx0',
    'a fractional line number is no address')
})

test('jumpEntries lists every change, easy against needs-a-human', () => {
  const file = corpusFile()
  file.leftoverBlocks = [{ startLine: 30, endLine: 35, outcome: 'LEFT_UNCLASSIFIED' }]
  const entries = jumpEntries(file)
  assert.equal(entries.length, 2)
  const [conflict, leftover] = entries
  assert.equal(conflict.kind, 'conflict')
  assert.equal(conflict.difficulty, 'easy', 'an AUTO block resolves easy')
  assert.equal(conflict.label, 'lines 4–5 · STRUCTURAL_CHANGE · easy')
  assert.equal(conflict.id, cardIdFor('conflicted.java', 'block', { startLine: 4, endLine: 5 }, 0))
  assert.equal(leftover.kind, 'leftover')
  assert.equal(leftover.difficulty, 'manual')
  assert.equal(leftover.label, 'lines 30–35 · unclassified · needs a human')
})

test('jumpEntries marks a block manual when any resolution asks for a person', () => {
  const file = corpusFile()
  file.resolutions[0].kind = 'MANUAL'
  const [entry] = jumpEntries(file)
  assert.equal(entry.difficulty, 'manual')
  assert.ok(entry.label.endsWith('needs a human'))
  // A suggestion is a judgement a person makes, however the tool phrased it.
  file.resolutions[0].kind = 'SUGGESTION'
  assert.equal(jumpEntries(file)[0].difficulty, 'manual')
  // REVIEW is the tool asking for a nod, and the dropdown counts it easy.
  file.resolutions[0].kind = 'REVIEW'
  assert.equal(jumpEntries(file)[0].difficulty, 'easy')
})

test('jumpEntries on a file with nothing to jump to is an empty list', () => {
  assert.deepEqual(jumpEntries({ filePath: 'clean.java', conflicts: [], resolutions: [] }), [])
  assert.deepEqual(jumpEntries(null), [])
})

test('lineSpanRange covers whole lines of a half-open 0-based range, and anchors empty ones', () => {
  const doc = 'a\nbb\nccc\nd'
  assert.deepEqual(lineSpanRange(doc, 1, 2), { from: 2, to: 5 }, 'line 1, whole, with its newline')
  assert.deepEqual(lineSpanRange(doc, 0, 1), { from: 0, to: 2 }, 'the first line')
  // An empty range (the insertion/deletion point) anchors the ONE line the position names.
  assert.deepEqual(lineSpanRange(doc, 2, 2), { from: 5, to: 9 }, 'the anchor is line 2')
  assert.deepEqual(lineSpanRange(doc, 0, 0), { from: 0, to: 2 }, 'position 0 anchors line 0')
  // A range past the text clamps; nonsense is null rather than a guess.
  const past = lineSpanRange(doc, 2, 9)
  assert.deepEqual(past, { from: 5, to: doc.length })
  assert.equal(lineSpanRange(doc, NaN, 2), null)
  assert.equal(lineSpanRange(doc, -1, 2), null)
  assert.equal(lineSpanRange(null, 0, 1), null)
  assert.equal(lineSpanRange('', 0, 1), null)
})

test('hunkEntryFor shapes a hunk as a selection entry, and refuses a missing one', () => {
  const file = { filePath: 'c.java', changes: [{ kind: 'INSERTION', oursStart: 1, oursEnd: 1, theirsStart: 1, theirsEnd: 2, oursLines: [], theirsLines: ['x'] }] }
  const entry = hunkEntryFor(file, 0)
  assert.equal(entry.id, 'hunk::c.java::0')
  assert.equal(entry.selKind, 'hunk')
  assert.equal(entry.index, 0)
  assert.equal(entry.kind, 'change')
  assert.ok(entry.label.startsWith('INSERTION'))
  assert.equal(hunkEntryFor(file, 5), null, 'no such hunk')
  assert.equal(hunkEntryFor(null, 0), null)
})

/** A clean-merged file with whole sources and two hunks — Task-5's two-pane shape. */
const cleanFile = () => ({
  filePath: 'src/Clean.java',
  sources: {
    ours: 'l1\nl2\nl3\nl4\nl5\nl6\n',
    theirs: 'l1\nl2\nNEW\nl3\nl4\nl5\nl6\n',
    base: null,
  },
  conflicts: [],
  resolutions: [],
  changes: [
    { kind: 'INSERTION', oursStart: 2, oursEnd: 2, theirsStart: 2, theirsEnd: 3, oursLines: [], theirsLines: ['NEW'] },
    { kind: 'REPLACEMENT', oursStart: 4, oursEnd: 5, theirsStart: 5, theirsEnd: 6, oursLines: ['l5'], theirsLines: ['FIVE'] },
  ],
})

test('selectionModelFor on a clean file: three panes, dimmed around the hunk, per selection', () => {
  const file = cleanFile()
  const first = selectionModelFor({ file, entry: hunkEntryFor(file, 0) })
  assert.equal(first.fallback, false)
  assert.equal(first.twoPane, false, 'the three-pane frame is the frame for every change type')
  assert.deepEqual(first.panes.map((p) => p.key), ['ours', 'result', 'theirs'],
    'ours (HEAD) | merged result | theirs — the frame never shrinks')
  assert.equal(first.panes[0].doc, file.sources.ours)
  assert.equal(first.panes[1].doc, file.sources.theirs, 'the merged result IS theirs')
  assert.equal(first.panes[1].label, 'merged result')
  assert.equal(first.panes[2].doc, file.sources.theirs, 'theirs carries the same merge document')
  assert.equal(first.panes[2].label, 'theirs')
  // The insertion's ours range is empty: the ours pane anchors line 2 ('l3'); the theirs range
  // brightens the inserted line ('NEW') in the result pane.
  const brightOurs = first.panes[0].dim.filter((r) => r.className === 'cm-block-focus')
  const brightResult = first.panes[1].dim.filter((r) => r.className === 'cm-block-focus')
  assert.equal(brightOurs.length, 1)
  assert.equal(brightResult.length, 1)
  const brightTheirs = first.panes[2].dim.filter((r) => r.className === 'cm-block-focus')
  assert.deepEqual(brightTheirs, brightResult, 'theirs lights the same lines as the result')
  assert.equal(first.scrollLine, 3, 'the hunk anchors ours line 2 (1-based 3)')
  // The SECOND hunk dims around different lines — the decoration follows the selection.
  const second = selectionModelFor({ file, entry: hunkEntryFor(file, 1) })
  const bright2Ours = second.panes[0].dim.filter((r) => r.className === 'cm-block-focus')
  const bright2Result = second.panes[1].dim.filter((r) => r.className === 'cm-block-focus')
  assert.notDeepEqual(bright2Ours, brightOurs, 'a different hunk brightens different lines')
  assert.notDeepEqual(bright2Result, brightResult)
  assert.equal(second.scrollLine, 5)
})

test('selectionModelFor on a clean file without sources: nothing to show, the strip carries it', () => {
  const file = cleanFile()
  delete file.sources
  const model = selectionModelFor({ file, entry: hunkEntryFor(file, 0) })
  assert.equal(model.fallback, true)
  assert.deepEqual(model.panes, [])
})

test('selectionModelFor on a conflicted file: three panes for a block, the selection changes them', () => {
  const file = corpusFile()
  const model = selectionModelFor({ file, entry: jumpEntries(file)[0], code: file.resolutions[0].resolvedCode })
  assert.equal(model.twoPane, false)
  assert.deepEqual(model.panes.map((p) => p.key), ['ours', 'result', 'theirs'])
  assert.equal(model.panes[0].doc, file.sources.ours)
  assert.equal(model.panes[1].doc.includes(file.resolutions[0].resolvedCode), true,
    'the result document is the spliced whole file')
  assert.equal(model.scrollLine, 4, 'the block region names the scroll line')
  // Every pane dims outside its located block: the block's lines bright, the rest dimmed.
  for (const pane of model.panes) {
    assert.ok(pane.dim && pane.dim.length > 0, 'a located block dims')
    assert.ok(pane.dim.some((r) => r.className === 'cm-block-focus'), 'the block stays bright')
    assert.ok(pane.dim.some((r) => r.className === 'cm-dimmed'), 'the surroundings dim')
  }
  // A leftover selection keeps the three-pane frame too: result and theirs both carry the
  // merge document with the leftover region lit.
  file.leftoverBlocks = [{ startLine: 1, endLine: 2, outcome: 'LEFT_UNCLASSIFIED', sides: file.conflicts[0].sides }]
  // File order: the leftover (line 1) now lists BEFORE the block (line 4).
  const leftover = selectionModelFor({ file, entry: jumpEntries(file)[0] })
  assert.deepEqual(leftover.panes.map((p) => p.key), ['ours', 'result', 'theirs'])
  assert.equal(leftover.scrollLine, 1)
})

test('selectionModelFor on a conflicted file with a hunk selection: three panes around the hunk', () => {
  const file = corpusFile()
  // The record's contract: theirs coords walk sources.ours ('class C {' at 0-based 2), ours
  // coords walk the rebuilt HEAD, where the insertion anchors on '\tOverride' (0-based 2).
  file.changes = [{ kind: 'INSERTION', oursStart: 2, oursEnd: 2, theirsStart: 2, theirsEnd: 3, oursLines: [], theirsLines: ['class C {'] }]
  const model = selectionModelFor({ file, entry: hunkEntryFor(file, 0) })
  assert.deepEqual(model.panes.map((p) => p.key), ['ours', 'result', 'theirs'],
    'the frame stays three-wide; the hunk is git\'s silent merge in all three')
  assert.equal(model.panes[0].doc, reconstructHead(file), 'ours: HEAD, rebuilt from the records')
  assert.notEqual(model.panes[0].doc, file.sources.ours, 'the reconstruction is not HEAD')
  assert.equal(model.panes[1].doc, file.sources.theirs)
  assert.equal(model.panes[1].label, 'result')
  assert.equal(model.panes[2].doc, file.sources.theirs)
  assert.equal(model.panes[2].label, 'theirs (branch 2)')
  const bright = (pane) => pane.dim.filter((r) => r.className === 'cm-block-focus')
    .map((r) => pane.doc.slice(r.from, r.to).trim())
  assert.deepEqual(bright(model.panes[0]), ['@Override'], 'ours: the anchor line in HEAD')
  assert.deepEqual(bright(model.panes[1]), ['class C {'], 'result: the inserted line in the merge')
  assert.deepEqual(bright(model.panes[2]), ['class C {'])
})

test('selectionModelFor: an INSERTION whose ours anchor line is blank falls back to the line it follows', () => {
  // The real report (2026-12-24): "INSERTION after ours L1155" anchored on the blank line 1156 and
  // lit nothing in ours. An insertion's ours side is an empty range, so lineSpanRange anchors it on
  // the line the position names; when that line is blank there is nothing to highlight, so the ours
  // pane falls back to the line the insertion follows — the content the new lines attach to.
  const blank = {
    filePath: 'blank-anchor.java',
    conflicts: [],
    leftoverBlocks: [],
    sources: { ours: 'a\n\nb\n', theirs: 'a\nx\n\nb\n' },
    changes: [{ kind: 'INSERTION', oursStart: 1, oursEnd: 1, theirsStart: 1, theirsEnd: 2, oursLines: [], theirsLines: ['x'] }],
  }
  const blankModel = selectionModelFor({ file: blank, entry: hunkEntryFor(blank, 0) })
  // ours line 1 (0-based) is the blank "\n" at offset 2; the fallback lights line 0 ('a') at offset 0.
  assert.equal(blankModel.panes[0].block.from, 0, 'the blank anchor is skipped for the line before it')

  // A content anchor does NOT fall back: the insertion at ours position 2 names line 2 ('c'), which
  // stands at offset 4 and is lit where it is.
  const solid = {
    filePath: 'solid-anchor.java',
    conflicts: [],
    leftoverBlocks: [],
    sources: { ours: 'a\nb\nc\n', theirs: 'a\nb\nc\n' },
    changes: [{ kind: 'INSERTION', oursStart: 2, oursEnd: 2, theirsStart: 2, theirsEnd: 3, oursLines: [], theirsLines: ['x'] }],
  }
  const solidModel = selectionModelFor({ file: solid, entry: hunkEntryFor(solid, 0) })
  assert.equal(solidModel.panes[0].block.from, 4, 'a content anchor line is lit where it stands')
})

test('selectionModelFor without sources keeps the sides-text fallback for a block', () => {
  const file = sampleFile()
  const model = selectionModelFor({ file, entry: jumpEntries(file)[0], code: 'import a;\nimport b;\n' })
  assert.equal(model.fallback, true)
  assert.deepEqual(model.panes.map((p) => p.key), ['ours', 'result', 'theirs'])
  assert.equal(model.panes[0].doc, 'import a;\n', 'the side text, as the fallback always showed')
  assert.equal(model.panes[0].dim, null, 'nothing to dim against')
})

test('selectionModelFor with no selection: the full sources undimmed, or nothing', () => {
  const clean = cleanFile()
  const undimmed = selectionModelFor({ file: clean, entry: null })
  assert.deepEqual(undimmed.panes.map((p) => p.key), ['ours', 'result', 'theirs'],
    'the frame is three-wide with no selection either')
  assert.equal(undimmed.panes[0].doc, clean.sources.ours)
  assert.equal(undimmed.panes[0].dim, null, 'no selection: nothing dims')
  assert.equal(undimmed.panes[1].label, 'merged result')
  assert.equal(undimmed.panes[2].label, 'theirs')
  assert.equal(undimmed.panes[2].doc, clean.sources.theirs)
  const conflicted = corpusFile()
  const three = selectionModelFor({ file: conflicted, entry: null })
  assert.deepEqual(three.panes.map((p) => p.key), ['ours', 'result', 'theirs'])
  const noSources = sampleFile()
  assert.deepEqual(selectionModelFor({ file: noSources, entry: null }).panes, [], 'no sources, no selection: nothing')
})

test('jumpEntries entries carry the selection fields the dropdown and the strip share', () => {
  const file = corpusFile()
  file.leftoverBlocks = [{ startLine: 30, endLine: 35, outcome: 'LEFT_UNCLASSIFIED' }]
  // File order: the block (line 4) sits before the leftover (line 30), so the block lists first.
  const [block, leftover] = jumpEntries(file)
  assert.equal(block.selKind, 'block')
  assert.equal(block.index, 0)
  assert.equal(leftover.selKind, 'leftover')
  assert.equal(leftover.index, 0)
  const clean = cleanFile()
  const [hunk] = jumpEntries(clean)
  assert.equal(hunk.selKind, 'hunk')
  assert.equal(hunk.index, 0)
})

test('jumpEntries lists the changes by where they sit in the file, not by kind', () => {
  // The reviewer reads the code top to bottom: a block between two hunks must list BETWEEN them
  // (reported 2026-12-25 — the block sat first in the box while its lines sat mid-file).
  const file = corpusFile() // block at region line 4
  file.changes = [
    { oursStart: 1, theirsStart: 1, oursEnd: 2, theirsEnd: 2, kind: 'REPLACEMENT', theirsLines: [] },
    { oursStart: 6, theirsStart: 7, oursEnd: 6, theirsEnd: 8, kind: 'INSERTION', theirsLines: [] },
  ]
  const entries = jumpEntries(file)
  assert.deepEqual(entries.map((e) => e.selKind), ['hunk', 'block', 'hunk'],
    'hunk (line 1), block (line 4), hunk (line 6): file order beats kind priority')
  // The per-kind index each consumer relies on (tagIndex, the dropdown, shift+wheel) is the
  // position within its own kind, so reordering must not renumber it.
  assert.deepEqual(entries.map((e) => e.index), [0, 0, 1])
  // The sort's position key is internal — it must not leak into the entries.
  assert.ok(entries.every((e) => !('pos' in e)), 'no internal position field survives')
})

test('snapRangeToLines finds where the record\'s lines actually sit, one line off or not', () => {
  // The real report's asymmetry, shrunk: a blank line the modeled delta did not account for
  // (sources.theirs carries one more than sources.ours at a block), so the modeled range sits
  // one line early and the highlight lands on the line BEFORE the change.
  const doc = 'a\nb\nc\n\nd\ne\n' // 0-based: 0 a, 1 b, 2 c, 3 blank, 4 d, 5 e
  const span = (line) => {
    let from = 0
    for (let n = 0; n < line; n++) from = doc.indexOf('\n', from) + 1
    return from
  }
  // Modeled one line early (the extra blank at 3), record lines d,e: snaps to 4..5.
  const snapped = snapRangeToLines(doc, { from: span(3), to: span(3) + 2 }, ['d', 'e'])
  assert.deepEqual(snapped, { from: span(4), to: span(6) })
  // A contiguous multi-line match spans all of its lines.
  const multi = snapRangeToLines(doc, { from: span(0), to: span(1) }, ['b', 'c'])
  assert.deepEqual(multi, { from: span(1), to: span(3) })
  // No match anywhere near: the modeled range stands — the snap never invents a position.
  const modeled = { from: span(3), to: span(4) }
  assert.equal(snapRangeToLines(doc, modeled, ['zzz', 'yyy']), modeled)
  // No lines to search for: the modeled range stands (deletion records carry none on this side).
  assert.equal(snapRangeToLines(doc, modeled, []), modeled)
  assert.equal(snapRangeToLines(doc, modeled, null), modeled)
  // Nothing modeled: nothing to snap.
  assert.equal(snapRangeToLines(doc, null, ['d']), null)
  // A window that cannot reach the match: the modeled range stands, not a far-away one.
  assert.equal(snapRangeToLines(doc, modeled, ['e'], 1), modeled, 'e sits two lines past a 1-line window')
})

test('wheelStep steps ONE discrete wheel event — one click, one change', () => {
  // The reviewer's mouse steps discretely (~100px per physical click); the accumulated-threshold
  // rule this replaced made every step take two clicks (the threshold sat just above a notch —
  // "it reacts on every second scroll", measured 2026-12-25). So the sign of ONE event is the
  // step: smooth-scroller bursts walk the changes one event at a time, on purpose.
  assert.equal(wheelStep(100), 1, 'one down notch: the next change')
  assert.equal(wheelStep(-100), -1, 'one up notch: the previous change')
  assert.equal(wheelStep(3), 1, 'a line-mode notch steps too — discrete stepping, no threshold')
  assert.equal(wheelStep(0), 0, 'a delta of none steps nothing')
  assert.equal(wheelStep(Number.NaN), 0, 'no delta, no step')
})
