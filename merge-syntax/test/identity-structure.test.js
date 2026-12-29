#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { suggestIdentityCandidatesWithStructure } from '../src/index.js'

const OLD = 'src/Order.java'
const NEW = 'src/domain/Order.java'
const BASE = 'class Order {\n  int x = 1;\n}\n'

function input(oursFiles, base = BASE) {
  return {
    manifest: { schemaVersion: 1, artifacts: [] },
    snapshots: {
      base: [{ path: OLD, language: 'java', text: base }],
      ours: oursFiles,
      theirs: [{ path: OLD, language: 'java', text: base }],
    },
  }
}

test('different content with the same unit sequence and token-type shape is a structural suggestion', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: NEW, language: 'java', text: 'class Order {\n    int x = 2;\n}\n' },
  ]))

  assert.equal(result.ok, true)
  assert.equal(result.suggestions.length, 1)
  const [suggestion] = result.suggestions
  assert.deepEqual(suggestion.evidence, ['IDENTITY_STRUCTURE'])
  assert.equal(suggestion.sides.ours.path, NEW)
  assert.equal(suggestion.sides.theirs.path, OLD)
  assert.equal(suggestion.target.path, NEW)
  assert.match(suggestion.note, /Advisory only/)
})

test('a unique exact candidate wins over another structurally matching destination', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: NEW, language: 'java', text: BASE },
    { path: 'src/Other.java', language: 'java', text: 'class Order {\n    int x = 2;\n}\n' },
  ]))

  assert.equal(result.suggestions.length, 1)
  assert.deepEqual(result.suggestions[0].evidence, ['IDENTITY_EXACT'])
  assert.equal(result.suggestions[0].target.path, NEW)
  assert.equal(result.ambiguous.length, 0)
})

test('two structurally matching destinations are ambiguous and produce no suggestion', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: NEW, language: 'java', text: 'class Order {\n  int x = 2;\n}\n' },
    { path: 'src/Copy.java', language: 'java', text: 'class Order {\n  int x = 3;\n}\n' },
  ]))

  assert.equal(result.suggestions.length, 0)
  assert.equal(result.ambiguous.length, 1)
  assert.equal(result.ambiguous[0].candidates.length, 2)
  assert.deepEqual(result.ambiguous[0].evidence, ['IDENTITY_STRUCTURE'])
})

test('different declaration names are not a structural identity candidate', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: 'src/domain/Renamed.java', language: 'java', text: 'class Renamed {\n  int x = 1;\n}\n' },
  ]))

  assert.equal(result.suggestions.length, 0)
  assert.equal(result.ambiguous.length, 0)
})

test('a candidate that does not parse is not a structural identity suggestion', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: 'src/domain/Broken.java', language: 'java', text: 'class Order { int x = ; }\n' },
  ]))

  assert.equal(result.ok, true)
  assert.equal(result.suggestions.length, 0)
})

test('overlapping declaration symbols produce an IDENTITY_SYMBOLS suggestion after structure fails', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    {
      path: NEW,
      language: 'java',
      text: 'class Order {\n  int x;\n  int y;\n  void pay() {}\n}\n',
    },
  ], 'class Order {\n  int x;\n  void pay() {}\n}\n'))

  assert.equal(result.suggestions.length, 1)
  assert.deepEqual(result.suggestions[0].evidence, ['IDENTITY_SYMBOLS'])
  assert.equal(result.suggestions[0].target.path, NEW)
  assert.match(result.suggestions[0].note, /symbol overlap/)
})

test('a same file stem is the last-resort IDENTITY_PATH hint', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    { path: NEW, language: 'java', text: 'class OtherName {\n  String z;\n}\n' },
  ], 'class OldName {\n  int a;\n}\n'))

  assert.equal(result.suggestions.length, 1)
  assert.deepEqual(result.suggestions[0].evidence, ['IDENTITY_PATH'])
  assert.equal(result.suggestions[0].note, `same file stem ignoring extension; ours path changed from ${OLD} to ${NEW}. Weak hint only; no move was applied.`)
})

test('stronger symbol evidence wins over a weaker path-only candidate', async () => {
  const result = await suggestIdentityCandidatesWithStructure(input([
    {
      path: NEW,
      language: 'java',
      text: 'class Order {\n  int x;\n  int y;\n  void pay() {}\n}\n',
    },
    {
      path: 'src/elsewhere/Order.java',
      language: 'java',
      text: 'class OtherName {\n  String z;\n}\n',
    },
  ], 'class Order {\n  int x;\n  void pay() {}\n}\n'))

  assert.equal(result.suggestions.length, 1)
  assert.deepEqual(result.suggestions[0].evidence, ['IDENTITY_SYMBOLS'])
  assert.equal(result.ambiguous.length, 0)
})
