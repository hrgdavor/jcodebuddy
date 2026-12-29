#!/usr/bin/env bun
/**
 * The summary file list's view filters (src/filters.js): hide generated, hide trivial.
 *
 * The assertion that matters most is the one about what "trivial" does NOT hide: a file whose
 * block carries a tool-resolved answer is still work the reviewer owes (the answer is the
 * tooling's until they accept it), so the trivial toggle must keep it visible. The generated
 * toggle's subject is the report's own `generated` key — one vocabulary with the file list's
 * badge — and neither toggle may ever hide a compare-only file.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  DEFAULT_FILTERS,
  FILTERS_STORAGE_KEY,
  fileHidden,
  filterFiles,
  filterTotals,
  isTrivialFile,
  loadFilters,
  normalizeFilters,
  saveFilters,
} from '../src/filters.js'

const change = {
  oursStart: 0,
  oursEnd: 1,
  theirsStart: 0,
  theirsEnd: 2,
  kind: 'INSERTION',
  oursLines: [],
  theirsLines: ['b'],
}

/** A file git merged alone: its whole content is trivial. */
const cleanTrivial = { filePath: 'src/clean.txt', changes: [change], conflicts: [], resolutions: [] }
/** A file git touched and merged with nothing to show. */
const emptyFile = { filePath: 'src/empty.txt', changes: [] }
/** A conflicted file whose block carries no answer: still conflict. */
const conflictFile = {
  filePath: 'src/conflict.txt',
  changes: [],
  conflicts: [{ type: 'PARAM_ADD', signature: 's1', region: { startLine: 3, endLine: 4 } }],
  resolutions: [
    { kind: 'MANUAL', signature: 's1', conflictIndex: 0, region: { startLine: 3, endLine: 4 }, resolvedCode: '' },
  ],
}
/** A conflicted file the tooling answered: tool-resolved, NOT trivial — the reviewer still owes an accept. */
const toolFile = {
  filePath: 'src/tool.txt',
  changes: [],
  conflicts: [{ type: 'PARAM_ADD', signature: 's2', region: { startLine: 5, endLine: 6 } }],
  resolutions: [
    { kind: 'AUTO', signature: 's2', conflictIndex: 0, region: { startLine: 5, endLine: 6 }, resolvedCode: 'fixed\n' },
  ],
}
/** A file with a leftover block: a conflict on disk full stop. */
const leftoverFile = { filePath: 'src/leftover.txt', changes: [], leftoverBlocks: [{ entries: [] }] }
/** A generated file (the report's own key) that is also trivial in its changes. */
const generatedFile = { filePath: 'src/generated/g.txt', generated: true, changes: [change], conflicts: [], resolutions: [] }
/** A compare-only file: answerable to neither toggle. */
const compareFile = { filePath: 'doc/readme.md', compareOnly: true, changes: [change], conflicts: [], resolutions: [] }

const ALL = [cleanTrivial, emptyFile, conflictFile, toolFile, leftoverFile, generatedFile, compareFile]

test('isTrivialFile: only silently-merged changes, no block, no leftover', () => {
  assert.equal(isTrivialFile(cleanTrivial), true)
  assert.equal(isTrivialFile(emptyFile), true)
  // The ask's trap: a tool-resolved block is NOT trivial — the decision is still the reviewer's.
  assert.equal(isTrivialFile(toolFile), false)
  assert.equal(isTrivialFile(conflictFile), false)
  assert.equal(isTrivialFile(leftoverFile), false)
  // Generatedness is orthogonal to triviality: the generated file's CHANGES are trivial.
  assert.equal(isTrivialFile(generatedFile), true)
  assert.equal(isTrivialFile(compareFile), true)
  assert.equal(isTrivialFile(null), true)
  assert.equal(isTrivialFile(undefined), true)
})

test('fileHidden: each toggle hides exactly its own subject, and composes', () => {
  const none = { hideGenerated: false, hideTrivial: false }
  assert.equal(fileHidden(generatedFile, none), false)
  assert.equal(fileHidden(cleanTrivial, none), false)
  assert.equal(fileHidden(generatedFile, { hideGenerated: true }), true)
  assert.equal(fileHidden(cleanTrivial, { hideGenerated: true }), false)
  assert.equal(fileHidden(conflictFile, { hideGenerated: true }), false)
  assert.equal(fileHidden(cleanTrivial, { hideTrivial: true }), true)
  assert.equal(fileHidden(toolFile, { hideTrivial: true }), false)
  assert.equal(fileHidden(conflictFile, { hideTrivial: true }), false)
  assert.equal(fileHidden(generatedFile, { hideTrivial: true }), true)
  // Both on: the union of the two subjects.
  assert.equal(fileHidden(generatedFile, { hideGenerated: true, hideTrivial: true }), true)
  assert.equal(fileHidden(toolFile, { hideGenerated: true, hideTrivial: true }), false)
  // A compare-only file is review-by-design: never hidden by either toggle.
  assert.equal(fileHidden(compareFile, { hideGenerated: true, hideTrivial: true }), false)
  // Absent keys read as the defaults (shown).
  assert.equal(fileHidden(generatedFile, {}), false)
  assert.equal(fileHidden(generatedFile, undefined), false)
})

test('filterFiles: report order kept, hidden rows dropped', () => {
  const visible = filterFiles(ALL, { hideGenerated: true, hideTrivial: true })
  assert.deepEqual(visible.map((f) => f.filePath), ['src/conflict.txt', 'src/tool.txt', 'src/leftover.txt', 'doc/readme.md'])
  assert.deepEqual(filterFiles(ALL, DEFAULT_FILTERS), ALL)
  assert.deepEqual(filterFiles(null, { hideTrivial: true }), [])
})

test('filterTotals: per-toggle counts, computed independently', () => {
  // generated: only generatedFile. trivial: cleanTrivial, emptyFile, generatedFile — compareFile
  // is exempt from both toggles, so it is never counted (a label counts what flipping hides).
  assert.deepEqual(filterTotals(ALL), { generated: 1, trivial: 3 })
  assert.deepEqual(filterTotals([]), { generated: 0, trivial: 0 })
  assert.deepEqual(filterTotals(null), { generated: 0, trivial: 0 })
})

test('normalizeFilters: missing or non-boolean reads as the default', () => {
  assert.deepEqual(normalizeFilters(undefined), DEFAULT_FILTERS)
  assert.deepEqual(normalizeFilters(null), DEFAULT_FILTERS)
  assert.deepEqual(normalizeFilters('nonsense'), DEFAULT_FILTERS)
  assert.deepEqual(normalizeFilters({ hideGenerated: 'yes' }), DEFAULT_FILTERS)
  assert.deepEqual(normalizeFilters({ hideTrivial: true }), { hideGenerated: false, hideTrivial: true })
})

const fakeStorage = (initial = {}) => {
  const map = new Map(Object.entries(initial))
  return {
    map,
    getItem: (key) => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(key, String(value)),
  }
}

test('loadFilters/saveFilters: round-trip, corrupt value, denied storage', () => {
  const store = fakeStorage()
  assert.deepEqual(loadFilters(store), DEFAULT_FILTERS)
  assert.equal(saveFilters({ hideGenerated: true, hideTrivial: false }, store), true)
  assert.ok(store.map.has(FILTERS_STORAGE_KEY))
  assert.deepEqual(loadFilters(store), { hideGenerated: true, hideTrivial: false })
  // A corrupt stored value keeps the page honest: everything shown.
  store.setItem(FILTERS_STORAGE_KEY, '{not json')
  assert.deepEqual(loadFilters(store), DEFAULT_FILTERS)
  // A storage that throws on read keeps the default rather than failing the view.
  const denied = { getItem: () => { throw new Error('denied') }, setItem: () => {} }
  assert.deepEqual(loadFilters(denied), DEFAULT_FILTERS)
  assert.equal(saveFilters({ hideTrivial: true }, { setItem: () => { throw new Error('denied') } }), false)
  // No storage at all (undefined injected): defaults, no crash.
  assert.deepEqual(loadFilters(null), DEFAULT_FILTERS)
})
