#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import {
  acceptIdentitySuggestion,
  resolveIdentityMerge,
  suggestIdentityCandidates,
} from '../src/index.js'

const OLD_PATH = 'src/acme/Order.java'
const NEW_PATH = 'src/domain/Order.java'
const BASE = 'class Order {\n  int x;\n  int y;\n}\n'
const THEIRS = 'class Order {\n  int x;\n  /** y docs */\n  int y;\n}\n'

function input() {
  return {
    manifest: { schemaVersion: 1, artifacts: [] },
    snapshots: {
      base: [{ path: OLD_PATH, language: 'java', text: BASE }],
      ours: [{ path: NEW_PATH, language: 'java', text: BASE }],
      theirs: [{ path: OLD_PATH, language: 'java', text: THEIRS }],
    },
  }
}

test('an accepted exact suggestion becomes a declared artifact and merges through its target', async () => {
  const { manifest, snapshots } = input()
  const [suggestion] = suggestIdentityCandidates({ manifest, snapshots }).suggestions
  const artifact = acceptIdentitySuggestion(suggestion, { id: 'accepted-order' })

  assert.equal(artifact.id, 'accepted-order')
  assert.deepEqual(artifact.sides.ours, { path: NEW_PATH, language: 'java' })
  assert.deepEqual(artifact.target, { path: NEW_PATH, language: 'java' })
  assert.deepEqual(artifact.acceptedFrom.evidence, ['IDENTITY_EXACT'])

  const result = await resolveIdentityMerge({
    manifest: { schemaVersion: 1, artifacts: [artifact] },
    snapshots,
  })
  assert.equal(result.ok, true)
  const [resolved] = result.artifacts
  assert.equal(resolved.result.kind, 'AUTO', resolved.result.explanation)
  assert.equal(resolved.result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.match(resolved.result.text, /int y;/)
  assert.deepEqual(resolved.identity.evidence, ['IDENTITY_DECLARED', 'IDENTITY_EXACT'])
  assert.deepEqual(resolved.identity.acceptedFrom.evidence, ['IDENTITY_EXACT'])
  assert.deepEqual(resolved.pathActions, [
    { action: 'write', path: NEW_PATH },
    { action: 'delete', path: OLD_PATH },
  ])
})

test('acceptance provenance survives a JSON round-trip and invalid input is rejected', () => {
  const { manifest, snapshots } = input()
  const [suggestion] = suggestIdentityCandidates({ manifest, snapshots }).suggestions
  const artifact = acceptIdentitySuggestion(suggestion, { id: 'accepted-order' })
  const restored = JSON.parse(JSON.stringify({ schemaVersion: 1, artifacts: [artifact] }))

  assert.equal(restored.artifacts[0].acceptedFrom.evidence[0], 'IDENTITY_EXACT')
  assert.throws(() => acceptIdentitySuggestion(suggestion), /non-empty artifact id/)
  assert.throws(() => acceptIdentitySuggestion({ ...suggestion, evidence: ['UNKNOWN'] }, { id: 'x' }),
    /identity inference evidence/)
  assert.throws(() => acceptIdentitySuggestion({
    ...suggestion,
    target: { ...suggestion.target, path: '../outside.java' },
  }, { id: 'x' }), /target path/)
})
