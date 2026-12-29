import assert from 'node:assert/strict'
import { test } from 'bun:test'
import {
  CLASS_COMPARE_ONLY,
  CLASS_CONFLICT,
  CLASS_GENERATED,
  CLASS_LABELS,
  CLASS_TOOL,
  CLASS_TRIVIAL,
  CLASSES,
  MARK_COLORS,
  MARK_CONFLICT,
  MARK_DELETE,
  MARK_GLYPHS,
  MARK_INSERT,
  MARK_TOOL,
  blockClass,
  changeClasses,
  displayTally,
  isCompareOnlyFile,
  isGeneratedFile,
  paramAddView,
  sidesDiffer,
  MARK_GLYPHS_BY_PANE,
  classCounts,
  hunkMark,
  markGlyph,
} from '../src/classes.js'

/** A conflict entry with a concrete automatic answer. */
const answered = (code = 'fix') => ({ resolution: { kind: 'AUTO', resolvedCode: code }, conflict: {} })
/** A conflict entry with a suggestion the tool worked out and offers. */
const suggested = () => ({
  resolution: { kind: 'SUGGESTION', resolvedCode: '', suggestion: { code: 'offer', provenance: 'p' } },
  conflict: {},
})
/** A conflict entry with no answer: the manual marker, or emptiness. */
const unanswered = () => ({ resolution: { kind: 'MANUAL', resolvedCode: '' }, conflict: {} })

test('blockClass: every conflict answered is the tooling\'s, any unanswered is still conflict', () => {
  assert.equal(blockClass({ entries: [answered()] }), CLASS_TOOL)
  assert.equal(blockClass({ entries: [answered(), answered('other')] }), CLASS_TOOL)
  assert.equal(blockClass({ entries: [suggested()] }), CLASS_TOOL,
    'a suggestion is an answer the tool worked out — the work is done')
  assert.equal(blockClass({ entries: [answered(), unanswered()] }), CLASS_CONFLICT,
    'one unanswered conflict keeps the block a conflict on disk')
  assert.equal(blockClass({ entries: [unanswered()] }), CLASS_CONFLICT)
  assert.equal(blockClass({ entries: [] }), CLASS_CONFLICT, 'a block with no entries answers nothing')
  assert.equal(blockClass(null), CLASS_CONFLICT)
})

test('changeClasses: a clean file is all trivial, a conflicted file carries all three', () => {
  const clean = {
    filePath: 'clean.java',
    changes: [
      { kind: 'INSERTION', oursStart: 1, oursEnd: 1, theirsStart: 1, theirsEnd: 2, oursLines: [], theirsLines: ['x'] },
      { kind: 'DELETION', oursStart: 3, oursEnd: 4, theirsStart: 3, theirsEnd: 3, oursLines: ['y'], theirsLines: [] },
    ],
    conflicts: [],
    resolutions: [],
  }
  assert.deepEqual(changeClasses(clean), { trivial: 2, tool: 0, conflict: 0 })

  const conflicted = {
    filePath: 'conflicted.java',
    changes: [{ kind: 'INSERTION', oursStart: 0, oursEnd: 0, theirsStart: 0, theirsEnd: 1, oursLines: [], theirsLines: ['z'] }],
    conflicts: [
      { type: 'T1', region: { startLine: 2, endLine: 4 }, sides: {} },
      { type: 'T2', region: { startLine: 8, endLine: 9 }, sides: {} },
    ],
    resolutions: [
      { type: 'T1', kind: 'AUTO', region: { startLine: 2, endLine: 4 }, resolvedCode: 'a\nb\n' },
      { type: 'T2', kind: 'MANUAL', region: { startLine: 8, endLine: 9 }, resolvedCode: '' },
    ],
    leftoverBlocks: [
      { startLine: 12, endLine: 14, outcome: 'LEFT_MANUAL', branch1Code: 'l', branch2Code: 'r' },
    ],
  }
  assert.deepEqual(changeClasses(conflicted), { trivial: 1, tool: 1, conflict: 2 },
    'the answered block is the tooling\'s; the manual block AND the leftover are conflicts')
})

test('changeClasses: a missing changes list is empty, never an error (older reports)', () => {
  assert.deepEqual(changeClasses({ filePath: 'old.java', conflicts: [], resolutions: [] }),
    { trivial: 0, tool: 0, conflict: 0 })
  assert.deepEqual(changeClasses(null), { trivial: 0, tool: 0, conflict: 0 })
  assert.deepEqual(changeClasses(undefined), { trivial: 0, tool: 0, conflict: 0 })
})

test('classCounts: only the classes the file carries, in display order', () => {
  const conflicted = {
    filePath: 'f.java',
    changes: [{ kind: 'INSERTION', oursStart: 0, oursEnd: 0, theirsStart: 0, theirsEnd: 1, oursLines: [], theirsLines: ['z'] }],
    conflicts: [{ type: 'T', region: { startLine: 2, endLine: 3 }, sides: {} }],
    resolutions: [{ type: 'T', kind: 'AUTO', region: { startLine: 2, endLine: 3 }, resolvedCode: 'a\n' }],
  }
  assert.deepEqual(classCounts(conflicted), [
    { kind: CLASS_TRIVIAL, count: 1 },
    { kind: CLASS_TOOL, count: 1 },
  ])
  assert.deepEqual(classCounts({ filePath: 'c.java', changes: [], conflicts: [], resolutions: [] }), [],
    'a file with nothing in it carries no badges')
})

test('the vocabulary is the page\'s: three classes, labels for the badges', () => {
  assert.deepEqual(CLASSES, [CLASS_TRIVIAL, CLASS_TOOL, CLASS_CONFLICT])
  assert.equal(CLASS_LABELS[CLASS_TRIVIAL], 'trivial')
  assert.equal(CLASS_LABELS[CLASS_TOOL], 'tool-resolved')
  assert.equal(CLASS_LABELS[CLASS_CONFLICT], 'still conflict')
})

test('hunkMark reads the acting side off which side carries the hunk\'s lines', () => {
  // The record is a diff of the OURS document against the MERGE result, so the side with the
  // lines tells who acted: theirs filled + ours empty = the merge brought lines in; ours filled +
  // theirs empty = the merge dropped ours' content; both filled = the region was rewritten.
  assert.equal(hunkMark({ kind: 'INSERTION', oursLines: [], theirsLines: ['q1'] }), MARK_INSERT)
  assert.equal(hunkMark({ kind: 'DELETION', oursLines: ['X'], theirsLines: [] }), MARK_DELETE)
  assert.equal(hunkMark({ kind: 'REPLACEMENT', oursLines: ['a'], theirsLines: ['b'] }), MARK_INSERT,
    'a rewritten region brought new lines in — the result differs from ours')
  assert.equal(hunkMark({ kind: 'INSERTION', oursLines: [], theirsLines: [] }), null,
    'a hunk carrying no lines on either side carries no mark')
  assert.equal(hunkMark(null), null)
  assert.equal(hunkMark({}), null)
  assert.equal(hunkMark({ oursLines: 'not-a-list', theirsLines: ['x'] }), MARK_INSERT,
    'a non-array side counts as empty, not as a crash')
})

test('the mark vocabulary: four marks, glyphs paired with the canvas palette', () => {
  assert.deepEqual(Object.keys(MARK_GLYPHS).sort(), ['conflict', 'delete', 'insert', 'tool'])
  assert.equal(MARK_GLYPHS[MARK_INSERT], '←')
  assert.equal(MARK_GLYPHS[MARK_DELETE], '→')
  assert.equal(MARK_GLYPHS[MARK_TOOL], '●')
  assert.equal(MARK_GLYPHS[MARK_CONFLICT], '●')
  // MARK_COLORS is what the canvas marker's toCanvas draws from; index.html's --mark-* variables
  // hold the same hexes for the DOM rules — one value each, one palette.
  assert.equal(MARK_COLORS[MARK_INSERT], '#1a7f37')
  assert.equal(MARK_COLORS[MARK_DELETE], '#2f6feb')
  assert.equal(MARK_COLORS[MARK_TOOL], '#8250df')
  assert.equal(MARK_COLORS[MARK_CONFLICT], '#cf222e')
})

test('markGlyph: the result pane keeps arrows and dots, the sides carry plus/minus', () => {
  // The ask of 2026-12-26, third report: the arrows/dots are the RESULT editor's; ours and
  // theirs depict plus minus for the simple insertion or deletion instead.
  assert.equal(markGlyph(MARK_INSERT, 'result'), '←')
  assert.equal(markGlyph(MARK_DELETE, 'result'), '→')
  assert.equal(markGlyph(MARK_INSERT, 'ours'), '+')
  assert.equal(markGlyph(MARK_DELETE, 'ours'), '-')
  assert.equal(markGlyph(MARK_INSERT, 'theirs'), '+')
  assert.equal(markGlyph(MARK_DELETE, 'theirs'), '-')
  // The side glyphs are ASCII: the canvas glyph atlas draws them from any font.
  assert.ok(MARK_GLYPHS_BY_PANE.ours[MARK_INSERT].charCodeAt(0) < 128)
  assert.ok(MARK_GLYPHS_BY_PANE.theirs[MARK_DELETE].charCodeAt(0) < 128)
  // Blocks keep their dots in EVERY pane: the class vocabulary is one set across the page.
  assert.equal(markGlyph(MARK_TOOL, 'ours'), '●')
  assert.equal(markGlyph(MARK_CONFLICT, 'theirs'), '●')
  assert.equal(markGlyph(MARK_TOOL, 'result'), '●')
  // An unknown pane side falls back to the result set rather than drawing nothing.
  assert.equal(markGlyph(MARK_INSERT, 'diff'), '←')
  assert.equal(markGlyph(MARK_INSERT, null), '←')
})

test('isGeneratedFile: the report\'s per-file generated key, true only', () => {
  assert.equal(isGeneratedFile({ filePath: 'src/generated/A.java', generated: true }), true)
  assert.equal(isGeneratedFile({ filePath: 'src/main/A.java', generated: false }), false)
  assert.equal(isGeneratedFile({ filePath: 'src/main/A.java' }), false,
    'a report written before the key marks nothing generated — no default')
  assert.equal(isGeneratedFile(null), false)
})

test('isCompareOnlyFile: the report\'s per-file compareOnly key, true only', () => {
  assert.equal(isCompareOnlyFile({ filePath: 'doc/Guide.java', compareOnly: true }), true)
  assert.equal(isCompareOnlyFile({ filePath: 'doc/Guide.java', compareOnly: false }), false)
  assert.equal(isCompareOnlyFile({ filePath: 'doc/Guide.java' }), false,
    'a report written before the key marks nothing compare-only — no default')
  assert.equal(isCompareOnlyFile(null), false)
  assert.equal(CLASS_COMPARE_ONLY, 'compare-only')
})

test('displayTally: the generated AND compare-only files leave the needs-a-human tally', () => {
  const files = [
    {
      filePath: 'src/generated/Gen.java',
      generated: true,
      conflicts: [{}, {}],
      resolutions: [{ kind: 'AUTO' }, { kind: 'MANUAL' }],
    },
    {
      filePath: 'doc/Guide.java',
      compareOnly: true,
      conflicts: [{}],
      resolutions: [{ kind: 'MANUAL' }],
    },
    {
      filePath: 'src/main/Hand.java',
      generated: false,
      conflicts: [{}],
      resolutions: [{ kind: 'REVIEW' }, { kind: 'SUGGESTION' }],
    },
    {
      filePath: 'src/main/Clean.java',
      conflicts: [],
      resolutions: [{ kind: 'AUTO' }],
    },
  ]
  assert.deepEqual(displayTally(files), {
    conflicts: 1,
    auto: 1,
    review: 1,
    manual: 0,
    suggestions: 1,
  }, 'the generated and compare-only files\' blocks are out; the hand-written ones stay')
  assert.deepEqual(displayTally([]), { conflicts: 0, auto: 0, review: 0, manual: 0, suggestions: 0 })
  assert.equal(CLASS_GENERATED, 'generated')
})

test('sidesDiffer: latest generated against incoming, line endings aside', () => {
  assert.equal(sidesDiffer({ sources: { ours: 'a\r\nb\r\n', theirs: 'a\nb\n' } }), false,
    'CRLF against LF is the same content — the repository\'s one-hash rule')
  assert.equal(sidesDiffer({ sources: { ours: 'a\nb\n', theirs: 'a\nc\n' } }), true,
    'real content differs: the generator-drift signal')
  assert.equal(sidesDiffer({ sources: { ours: 'a\n', theirs: null } }), false,
    'no incoming side, no comparison')
  assert.equal(sidesDiffer({}), false)
  assert.equal(sidesDiffer(null), false)
})

test('paramAddView: the PARAM_ADD facts shaped for display, and null for every other type', () => {
  const conflict = {
    type: 'PARAM_ADD',
    method: 'contribute',
    paramAdd: {
      baseInferred: true,
      oursAdded: ['PolicyA policyA'],
      theirsAdded: ['PolicyC policyC'],
    },
    callSites: [
      {
        file: 'src/Caller.java',
        line: 12,
        ours: '"a", "x", "b"',
        theirs: '"a", "b", "y"',
        union: '"a", "x", "b", "y"',
        note: null,
      },
      { file: 'src/Other.java', line: null, ours: '"a"', theirs: null, union: null, note: 'review by hand' },
    ],
  }
  assert.deepEqual(paramAddView(conflict), {
    methodName: 'contribute',
    baseInferred: true,
    oursAdded: ['PolicyA policyA'],
    theirsAdded: ['PolicyC policyC'],
    callSites: [
      { file: 'src/Caller.java', line: 12, ours: '"a", "x", "b"', theirs: '"a", "b", "y"',
        union: '"a", "x", "b", "y"', note: null },
      { file: 'src/Other.java', line: null, ours: '"a"', theirs: null, union: null, note: 'review by hand' },
    ],
  })

  assert.equal(paramAddView({ type: 'STRUCTURAL_CHANGE' }), null, 'every other type has no panel')
  assert.equal(paramAddView(null), null)
  assert.equal(paramAddView({}), null)

  // The honest empties: a method that could not be named, and a scan that found no callers.
  const unnamed = paramAddView({ type: 'PARAM_ADD', method: null })
  assert.equal(unnamed.methodName, null)
  assert.deepEqual(unnamed.callSites, [])
  assert.deepEqual(unnamed.oursAdded, [], 'a missing paramAdd key is the honest empty')
  const noCallers = paramAddView({ type: 'PARAM_ADD', method: 'handle', paramAdd: { baseInferred: false } })
  assert.deepEqual(noCallers.callSites, [], 'the writer omits callSites when the scan found none')
  assert.equal(noCallers.baseInferred, false)
})