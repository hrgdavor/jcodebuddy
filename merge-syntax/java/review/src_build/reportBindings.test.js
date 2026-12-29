#!/usr/bin/env bun
/**
 * The v2 report binds each resolution to a conflict by an explicit index and signature. A v1
 * report, whose arrays can be sparse without saying so, remains displayable and can still pair —
 * by SIGNATURE EQUALITY, the one proof a positionless report carries — but never through a guessed
 * positional pair.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { blocksOf } from '../src/blocks.js'
import {
  acceptAllResolved,
  blockClaim,
  conflictForResolution,
  decisionKey,
} from '../src/decisions.js'

const conflict = (type, signature) => ({ type, signature, region: { startLine: 1, endLine: 2 }, sides: {} })

test('a sparse resolution binds to its explicit conflict, not to the same array index', () => {
  const file = {
    schemaVersion: 2,
    filePath: 'A.java',
    conflicts: [conflict('API_INCOMPATIBILITY', 'api_incompatibility-one'), conflict('MEMBER_ADD', 'member_add-two')],
    resolutions: [{
      type: 'MEMBER_ADD',
      kind: 'AUTO',
      resolvedCode: 'void extra() {}',
      region: { startLine: 1, endLine: 2 },
      conflictIndex: 1,
      conflictSignature: 'member_add-two',
    }],
  }

  const [block] = blocksOf(file)
  assert.equal(block.entries.length, 1)
  assert.equal(block.entries[0].conflict.type, 'MEMBER_ADD')
  assert.equal(block.entries[0].conflict.signature, 'member_add-two')
  assert.equal(decisionKey(file.filePath, block.entries[0].resolution, block.entries[0].conflict),
    'A.java::member_add-two')
  assert.equal(acceptAllResolved([file])[0].conflict.signature, 'member_add-two')
})

test('a missing, out-of-range or mismatched binding never becomes a positional pair', () => {
  const file = {
    schemaVersion: 1,
    conflicts: [conflict('MEMBER_ADD', 'member_add-one')],
    resolutions: [{
      type: 'MEMBER_ADD',
      kind: 'AUTO',
      resolvedCode: 'void extra() {}',
      region: { startLine: 1, endLine: 2 },
    }],
  }

  assert.equal(conflictForResolution(file.conflicts, file.resolutions[0]), null)
  const [block] = blocksOf(file)
  assert.equal(block.entries[0].conflict, null)
  assert.equal(acceptAllResolved([file]).length, 0)
  assert.equal(blockClaim(block, 'A.java').blocked.length, 1)

  assert.equal(conflictForResolution(file.conflicts, {
    conflictIndex: 1,
    conflictSignature: 'member_add-one',
  }), null)
  assert.equal(conflictForResolution(file.conflicts, {
    conflictIndex: 0,
    conflictSignature: 'a different conflict',
  }), null)
})

test('a report without the v2 binding pairs by signature equality — the proof, not position', () => {
  // The 2026-12-27 fix: a real report written before the writer emitted conflictIndex left
  // conflictForResolution pairing NOTHING — signatures matched exactly, yet "Apply all resolved"
  // counted 0 and the click did nothing. The resolution's own signature is computed from both
  // sides' code, so equality with a conflict's signature IS the pairing proof; array position
  // remains never a proof.
  const file = {
    schemaVersion: 1,
    filePath: 'A.java',
    conflicts: [
      conflict('API_INCOMPATIBILITY', 'api_incompatibility-one'),
      conflict('MEMBER_ADD', 'member_add-two'),
    ],
    resolutions: [{
      type: 'MEMBER_ADD',
      kind: 'AUTO',
      resolvedCode: 'void extra() {}',
      region: { startLine: 1, endLine: 2 },
      signature: 'member_add-two',
    }],
  }

  assert.equal(conflictForResolution(file.conflicts, file.resolutions[0]), file.conflicts[1])
  const [block] = blocksOf(file)
  assert.equal(block.entries[0].conflict.signature, 'member_add-two')
  assert.equal(acceptAllResolved([file])[0].conflict.signature, 'member_add-two')
  // A signature no conflict carries pairs nothing: a replayed resolution whose sides moved on.
  assert.equal(
    conflictForResolution(file.conflicts, { ...file.resolutions[0], signature: 'member_add-stale' }),
    null,
  )
})
