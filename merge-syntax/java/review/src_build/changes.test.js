#!/usr/bin/env bun
/**
 * The git-changes strip's rules (`src/changes.js`) and the summary row's badge (`status.js`'
 * `fileBadge`): what a hunk's header says, which lines carry which marker, what an empty changes
 * list says per context, the hunk's DOM id, and the awareness badge the summary list shows.
 *
 * The fixtures are hand-built plain objects on purpose: the committed reports are older than the
 * `changes` key (the sample lacks it — a legitimate fixture for the "missing is empty" rule), and
 * the page must serve both shapes from one code path.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  CLEAN_NO_CHANGES_NOTE,
  CONFLICT_NO_CHANGES_NOTE,
  changesFor,
  hunkCardId,
  hunkLabel,
  hunkLines,
  hunkOps,
} from '../src/changes.js'
import { fileBadge } from '../src/status.js'
import { jumpEntries } from '../src/sourcePanes.js'

/** A file git merged alone: no blocks, and the changes it merged vs HEAD. */
const cleanMerged = () => ({
  filePath: 'src/M.java',
  conflicts: [],
  resolutions: [],
  changes: [
    {
      kind: 'INSERTION',
      oursStart: 2,
      oursEnd: 2,
      theirsStart: 0,
      theirsEnd: 3,
      oursLines: [],
      theirsLines: ['import java.time.Instant;', 'import java.util.List;', 'import java.math.BigDecimal;'],
    },
    {
      kind: 'REPLACEMENT',
      oursStart: 9,
      oursEnd: 10,
      theirsStart: 8,
      theirsEnd: 9,
      oursLines: ['\tprivate final TreeSet<Payment> payments = new TreeSet<>();'],
      theirsLines: ['\tprivate final NavigableSet<Payment> payments = new TreeSet<>();'],
    },
  ],
})

/** A conflicted file: one block git could not resolve, PLUS changes it merged silently around it. */
const conflictedWithChanges = () => ({
  filePath: 'src/C.java',
  conflicts: [
    {
      type: 'STRUCTURAL_CHANGE',
      region: { startLine: 4, endLine: 5 },
      sides: { base: 'b', branch1: 'x', branch2: 'y' },
    },
  ],
  resolutions: [
    {
      type: 'STRUCTURAL_CHANGE',
      kind: 'AUTO',
      resolvedCode: 'x\n',
      region: { startLine: 4, endLine: 5 },
    },
  ],
  changes: [
    {
      kind: 'DELETION',
      oursStart: 12,
      oursEnd: 13,
      theirsStart: 11,
      theirsEnd: 11,
      oursLines: ['\t// stale comment'],
      theirsLines: [],
    },
  ],
})

test('changesFor treats a missing or malformed key as empty, never as an error', () => {
  // The older-report contract: no `changes` key at all is an empty list, not a crash.
  assert.deepEqual(changesFor({ filePath: 'old.java' }), [])
  assert.deepEqual(changesFor(null), [])
  assert.deepEqual(changesFor(undefined), [])
  assert.deepEqual(changesFor({ changes: null }), [])
  assert.deepEqual(changesFor({ changes: 'nope' }), [])
  // An entry that is not an object is dropped rather than rendered as garbage.
  const list = changesFor({ changes: [null, 3, { kind: 'INSERTION' }, 'x'] })
  assert.equal(list.length, 1)
  assert.equal(list[0].kind, 'INSERTION')
})

test('hunkLabel says the kind and where it sits, with the empty side marked as the insertion or deletion point', () => {
  // The example shape from the report's own convention: an insertion at ours position 2, three
  // lines at theirs 0–3 (half-open, end-exclusive, exactly as the report gives it).
  assert.equal(
    hunkLabel({ kind: 'INSERTION', oursStart: 2, oursEnd: 2, theirsStart: 0, theirsEnd: 3 }),
    'INSERTION after ours L2 / theirs L0-3',
  )
  assert.equal(
    hunkLabel({ kind: 'DELETION', oursStart: 4, oursEnd: 7, theirsStart: 2, theirsEnd: 2 }),
    'DELETION ours L4-7 / after theirs L2',
  )
  assert.equal(
    hunkLabel({ kind: 'REPLACEMENT', oursStart: 4, oursEnd: 7, theirsStart: 2, theirsEnd: 5 }),
    'REPLACEMENT ours L4-7 / theirs L2-5',
  )
  // A hunk whose ranges are not sane numbers says only its kind — a label that guesses line
  // numbers would be worse than none. An unknown kind is labelled plainly, not trusted.
  assert.equal(hunkLabel({ kind: 'INSERTION', oursStart: 2, theirsStart: 0, theirsEnd: 3 }), 'INSERTION')
  assert.equal(hunkLabel({}), 'CHANGE')
  assert.equal(
    hunkLabel({ kind: 'MYSTERY', oursStart: 0, oursEnd: 1, theirsStart: 0, theirsEnd: 1 }),
    'CHANGE ours L0-1 / theirs L0-1',
  )
})

test('hunkLines marks the ours side − and the theirs side +, ours first', () => {
  const lines = hunkLines({
    oursLines: ['old one', 'old two'],
    theirsLines: ['new one'],
  })
  assert.deepEqual(lines, [
    { marker: '−', text: 'old one' },
    { marker: '−', text: 'old two' },
    { marker: '+', text: 'new one' },
  ])
  // An insertion carries no ours lines; a deletion carries no theirs lines. Missing arrays are
  // empty, and a non-string entry is coerced rather than rendering "undefined".
  assert.deepEqual(
    hunkLines({ theirsLines: ['only'] }),
    [{ marker: '+', text: 'only' }],
  )
  assert.deepEqual(hunkLines({}), [])
  assert.deepEqual(hunkLines({ oursLines: [null, 7] }), [
    { marker: '−', text: '' },
    { marker: '−', text: '7' },
  ])
})

test('the empty-changes notes are said per context, because the two contexts are different facts', () => {
  assert.equal(CONFLICT_NO_CHANGES_NOTE, 'git merged nothing around the blocks')
  assert.equal(CLEAN_NO_CHANGES_NOTE, 'git merged it with nothing to review')
})

test('hunkCardId names a hunk by its file and position, like cardIdFor names a card', () => {
  assert.equal(hunkCardId('src/M.java', 0), 'hunk::src/M.java::0')
  assert.equal(hunkCardId('src/M.java', 4), 'hunk::src/M.java::4')
})

test('jumpEntries lists a clean-merged file\'s hunks, labelled by kind and ranges', () => {
  const entries = jumpEntries(cleanMerged())
  assert.equal(entries.length, 2)
  assert.deepEqual(entries[0], {
    id: 'hunk::src/M.java::0',
    // The ordinal leads every title (the ask of 2026-12-26): the place in the list as displayed.
    label: '1/2 · INSERTION after ours L2 / theirs L0-3',
    difficulty: 'easy',
    kind: 'change',
    // Task-5: the selection fields — selKind says what the entry selects, index where.
    selKind: 'hunk',
    index: 0,
  })
  assert.equal(entries[1].id, 'hunk::src/M.java::1')
  assert.equal(entries[1].label, '2/2 · REPLACEMENT ours L9-10 / theirs L8-9')
  // The ids match what the strip renders, so the dropdown selects the right hunk.
  assert.equal(entries[0].id, hunkCardId('src/M.java', 0))
})

test('jumpEntries lists the BLOCKS of a conflicted file AND its silent hunks', () => {
  const file = conflictedWithChanges()
  const entries = jumpEntries(file)
  // Task-6: "only conflicts are selectable" was the complaint — the hunks join the dropdown
  // after the blocks, labelled as silent merges with ours-side coordinates.
  assert.equal(entries.length, 1 + (file.changes ?? []).length, 'the block, then every silent hunk')
  assert.equal(entries[0].kind, 'conflict')
  assert.ok(entries[0].id.startsWith('card::src/C.java::block::'))
  const hunk = entries[1]
  assert.equal(hunk.selKind, 'hunk')
  assert.equal(hunk.index, 0)
  assert.ok(hunk.label.startsWith(`2/${entries.length} · silent merge:`), hunk.label)
  // And a file with neither blocks nor changes has nothing to jump to.
  assert.deepEqual(jumpEntries({ filePath: 'quiet.java', conflicts: [], resolutions: [] }), [])
})

test('fileBadge is the awareness fact: conflicted counts its blocks, clean counts its changes', () => {
  const one = fileBadge(conflictedWithChanges())
  assert.equal(one.kind, 'conflicted')
  assert.equal(one.label, 'conflicted — 1 block')

  // Leftover blocks count as blocks git could not resolve: they are markers still on disk.
  const many = fileBadge({
    ...conflictedWithChanges(),
    leftoverBlocks: [
      { startLine: 30, endLine: 33 },
      { startLine: 40, endLine: 41 },
    ],
  })
  assert.equal(many.blocks, 3, 'one conflict block plus two leftovers')
  assert.equal(many.label, 'conflicted — 3 blocks')

  const clean = fileBadge(cleanMerged())
  assert.equal(clean.kind, 'clean')
  assert.equal(clean.label, 'clean — git merged alone, 2 changes')

  const oneChange = fileBadge({
    ...cleanMerged(),
    changes: [cleanMerged().changes[0]],
  })
  assert.equal(oneChange.label, 'clean — git merged alone, 1 change')

  // The older-report shape: no changes key at all is "no changes", not unknown.
  const old = fileBadge({ filePath: 'old.java', conflicts: [], resolutions: [] })
  assert.equal(old.kind, 'clean')
  assert.equal(old.label, 'clean — git merged alone, no changes')
  assert.equal(old.changes, 0)
})

test('a hunk becomes diff ops, so the strip renders through the page\'s diff component', () => {
  const ops = hunkOps({
    kind: 'REPLACEMENT',
    oursStart: 555, oursEnd: 557, theirsStart: 553, theirsEnd: 563,
    oursLines: ['a', 'b'],
    theirsLines: ['c', 'd', 'e'],
  })
  assert.deepEqual(ops, [
    { t: 'del', text: 'a', a: 555 },
    { t: 'del', text: 'b', a: 556 },
    { t: 'add', text: 'c', b: 553 },
    { t: 'add', text: 'd', b: 554 },
    { t: 'add', text: 'e', b: 555 },
  ], 'each side\'s lines carry that side\'s number from the hunk\'s own half-open range')
  assert.deepEqual(hunkOps(null), [], 'no hunk, no ops')
  assert.deepEqual(
    hunkOps({ oursStart: 3, oursEnd: 4, theirsStart: 0, theirsEnd: 0, oursLines: ['x'], theirsLines: [] }),
    [{ t: 'del', text: 'x', a: 3 }],
    'a pure deletion is a deletion run with nothing to pair against')
})