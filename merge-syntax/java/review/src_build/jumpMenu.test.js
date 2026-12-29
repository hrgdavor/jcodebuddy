#!/usr/bin/env bun
/**
 * The jump menu's per-entry class (src/jumpMenu.js): the detail view's change picker carries the
 * summary's badge vocabulary — a block's class is its block's class, a leftover is a conflict, a
 * hunk is trivial by definition.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { entryClass } from '../src/jumpMenu.js'
import { CLASS_TRIVIAL, CLASS_TOOL, CLASS_CONFLICT } from '../src/classes.js'

const region = { startLine: 10, endLine: 12 }

const fileWith = (resolutions) => ({
  filePath: 'A.java',
  conflicts: resolutions.map((_, index) => ({
    type: 'X', signature: `s${index}`, region,
  })),
  resolutions,
  changes: [],
})

const manualResolution = { kind: 'MANUAL', signature: 's0', conflictIndex: 0, region, resolvedCode: '' }
const autoResolution = { kind: 'AUTO', signature: 's0', conflictIndex: 0, region, resolvedCode: 'fixed\n' }

test('a block entry carries its block\'s class', () => {
  const manual = fileWith([manualResolution])
  assert.equal(entryClass(manual, { selKind: 'block', index: 0 }), CLASS_CONFLICT)
  const answered = fileWith([autoResolution])
  assert.equal(entryClass(answered, { selKind: 'block', index: 0 }), CLASS_TOOL)
})

test('a leftover entry is a conflict on disk full stop', () => {
  const file = { filePath: 'A.java', conflicts: [], resolutions: [], leftoverBlocks: [{ entries: [] }] }
  assert.equal(entryClass(file, { selKind: 'leftover', index: 0 }), CLASS_CONFLICT)
})

test('a hunk entry is trivial by definition', () => {
  const file = { filePath: 'A.java', conflicts: [], resolutions: [], changes: [{ kind: 'INSERTION' }] }
  assert.equal(entryClass(file, { selKind: 'hunk', index: 0 }), CLASS_TRIVIAL)
  assert.equal(entryClass(file, undefined), CLASS_TRIVIAL)
})

test('a block index past the blocks does not throw — it reads as needing a person', () => {
  const file = fileWith([manualResolution])
  assert.equal(entryClass(file, { selKind: 'block', index: 7 }), CLASS_CONFLICT)
})
