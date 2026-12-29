#!/usr/bin/env bun
/**
 * Contract test for mcc0033 (classic-git-formatting-vs-change) in TypeScript.
 * Generated from the example tree at examples/cases/mcc0033/typescript/: the
 * fixtures and the expected outcome live there; this file runs the current resolver
 * against them and asserts the catalog contract plus the checks this case carries.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { parseDocument, resolveMerge } from '../../src/index.js'

const dir = join(import.meta.dirname, '..', '..', 'examples', 'cases', 'mcc0033', 'typescript')
const read = (name) => readFileSync(join(dir, name), 'utf8')
const base = read('base.txt')
const ours = read('ours.txt')
const theirs = read('theirs.txt')
const expected = JSON.parse(read('example.json'))
const checks = expected.checks ?? {}

test("classic git leaves markers where the resolver keeps the incoming change over a reformat (TypeScript)", async () => {
  const result = await resolveMerge({ language: 'typescript', base, ours, theirs })
  assert.equal(result.kind, expected.expectedKind, result.explanation)
  assert.equal(result.strategy, expected.expectedStrategy)
  if (expected.expectedText !== undefined) assert.equal(result.text, expected.expectedText)
  if (checks.textNull) assert.equal(result.text, null, 'a documented gap must not become a guessed candidate')
  if (checks.oursEqualsBase) assert.equal(base, ours, 'the untouched branch must match base')
  if (checks.theirsDiffersBase) assert.notEqual(base, theirs, 'branch 2 must reformat')
  if (checks.parseInputs) {
    assert.equal((await parseDocument('typescript', ours)).ok, true)
    assert.equal((await parseDocument('typescript', theirs)).ok, true)
  }
  if (checks.parseResult) {
    assert.equal((await parseDocument('typescript', result.text)).ok, true)
  }
  if (expected.contains) {
    for (const fragment of expected.contains) {
      assert.equal(result.text.includes(fragment), true, fragment)
    }
  }
  if (expected.expectedDocs) {
    const reparsed = await parseDocument('typescript', result.text)
    const byName = new Map(reparsed.units.map((unit) => [unit.name, unit]))
    for (const doc of expected.expectedDocs) {
      assert.equal(byName.get(doc.unit).docs[0].text, doc.text)
    }
  }
  if (checks.imports) {
    const parsed = await parseDocument('typescript', result.text)
    assert.equal(parsed.ok, true)
    assert.equal(parsed.imports.length, checks.imports.count)
  }
})
