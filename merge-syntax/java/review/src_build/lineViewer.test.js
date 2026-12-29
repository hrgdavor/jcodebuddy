#!/usr/bin/env bun
/**
 * The current-line viewer's rules (quality plan Phase 5, note 3): the gate fixtures.
 *
 * The vectors are the module's own shapes — a one-sided stretch, a two-sided one, a contested
 * one — carried as the composition `MergeReportWriter` emits (`BlockComposition.segments` in
 * base/ours/theirs coordinates). The rules under test are what the page shows for the current
 * line: which rows carry which lines, what "changed stretch" covers, and the two degradations
 * that must be said out loud rather than rendered as empty columns.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { lineRows, segmentForLine } from '../src/lineViewer.js'

/** Ours adds a line; theirs keeps the base. The segment shape the differ emits for it. */
const oneSided = {
  sides: {
    base: 'int total = 0;',
    branch1: '    int total = 0;\n    total += 1;',
    branch2: 'int total = 0;',
  },
  composition: {
    composable: true,
    segments: [
      { kind: 'UNCHANGED', baseStart: 0, baseEnd: 1, leftStart: 0, leftEnd: 1, rightStart: 0, rightEnd: 1 },
      { kind: 'LEFT_ONLY', baseStart: 1, baseEnd: 1, leftStart: 1, leftEnd: 2, rightStart: 1, rightEnd: 1 },
    ],
  },
  resolution: null,
}

/** Only theirs changed the line. */
const rightOnly = {
  sides: { base: 'int total = 0;', branch1: 'int total = 0;', branch2: 'int total = 1;' },
  composition: {
    composable: true,
    segments: [
      { kind: 'RIGHT_ONLY', baseStart: 0, baseEnd: 1, leftStart: 0, leftEnd: 1, rightStart: 0, rightEnd: 1 },
    ],
  },
  resolution: null,
}

/** Both sides changed the line differently — the resolution has to answer. */
const contested = {
  sides: { base: 'int total = 0;', branch1: 'int total = 1;', branch2: 'int total = 2;' },
  composition: {
    composable: true,
    segments: [
      { kind: 'CONTESTED', baseStart: 0, baseEnd: 1, leftStart: 0, leftEnd: 1, rightStart: 0, rightEnd: 1 },
    ],
  },
  resolution: { resolvedCode: 'int total = 9;', type: 'METHOD_BODY_CHANGE' },
}

test('a one-sided stretch: the local line stands, and the stretch is the change', () => {
  const added = lineRows(oneSided, 1)
  assert.equal(added.lineCount, 2)
  assert.equal(added.current, 1)
  assert.equal(added.segmentStart, 1)
  assert.equal(added.segmentEnd, 2)
  assert.equal(added.changed, true, 'the inserted line is a changed stretch')
  assert.deepEqual(added.finalLines, ['    total += 1;'], 'the local line stands')
  assert.deepEqual(added.incomingLines, [], 'theirs has nothing here')
  assert.equal(added.note, null)

  const kept = lineRows(oneSided, 0)
  assert.equal(kept.changed, false, 'the unchanged line is not the change')
  assert.deepEqual(kept.finalLines, ['    int total = 0;'])
  assert.deepEqual(kept.incomingLines, ['int total = 0;'])
})

test('the only-theirs case: the final line is the incoming one', () => {
  const rows = lineRows(rightOnly, 0)
  assert.equal(rows.changed, true)
  assert.deepEqual(rows.finalLines, ['int total = 1;'], 'theirs moved it, so theirs is the answer')
  assert.deepEqual(rows.incomingLines, ['int total = 1;'])
})

test('the contested case: the final line is the resolution\'s answer, suggestion included', () => {
  const rows = lineRows(contested, 0)
  assert.equal(rows.changed, true)
  assert.deepEqual(rows.finalLines, ['int total = 9;'])
  assert.equal(rows.finalNote, "the resolution's answer for this block")

  // A resolution carrying a suggestion has an EMPTY resolvedCode — the suggestion's code is the
  // proposed result (decisions.js's rule), and the viewer reads the same vocabulary.
  const suggested = lineRows({ ...contested, resolution: { resolvedCode: '', suggestion: { code: 'int total = 8;' } } }, 0)
  assert.deepEqual(suggested.finalLines, ['int total = 8;'])

  // Contested with no answer yet: said out loud, never an empty column.
  const unanswered = lineRows({ ...contested, resolution: { resolvedCode: '' } }, 0)
  assert.equal(unanswered.finalNote, 'contested — no composed answer yet')
})

test('a block with no base is not composable, and says so', () => {
  const rows = lineRows({ sides: rightOnly.sides, composition: { composable: false, segments: [] }, resolution: null }, 0)
  assert.equal(rows.note, 'not composable — the block has no base side')
  assert.equal(rows.changed, false)
})

test('a base git never recorded says how to get one (A4)', () => {
  // Git's default merge style writes markers without the base, so the per-line view degrades to two
  // columns. The note must name the fix — zdiff3 records the base — instead of just reporting the
  // degradation (2026-12-24, real merge: every block came from a default-style merge).
  const rows = lineRows({
    sides: { base: '', branch1: 'int total = 1;', branch2: 'int total = 2;' },
    composition: { composable: false, segments: [] },
    resolution: null,
  }, 0)
  assert.ok(rows.note.includes('zdiff3'), 'the fix must be named: ' + rows.note)
  assert.ok(rows.note.includes('merge.conflictStyle'), 'and the exact setting: ' + rows.note)
  assert.ok(rows.note.startsWith('not composable'), 'the degradation is still said first: ' + rows.note)
})

test('a report without the composition key says so rather than showing silence', () => {
  const rows = lineRows({ sides: rightOnly.sides, composition: null, resolution: null }, 0)
  assert.equal(rows.note, 'the report carries no per-line composition for this conflict')
})

test('the current line clamps into the local side', () => {
  const rows = lineRows(oneSided, 50)
  assert.equal(rows.current, 1)
  const negative = lineRows(oneSided, -3)
  assert.equal(negative.current, 0)
})

test('segmentForLine finds the stretch and nothing outside it', () => {
  assert.equal(segmentForLine(oneSided.composition, 0).kind, 'UNCHANGED')
  assert.equal(segmentForLine(oneSided.composition, 1).kind, 'LEFT_ONLY')
  assert.equal(segmentForLine(oneSided.composition, 2), null, 'outside the block: no segment')
  assert.equal(segmentForLine(null, 0), null)
})