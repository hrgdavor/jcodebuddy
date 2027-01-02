#!/usr/bin/env bun
/**
 * Contract test for mcc0033 (refactored-condition-addition) in JavaScript.
 * Generated from the example tree at examples/cases/mcc0033/javascript/: the
 * fixtures and the expected outcomes live there, one folder per variant — the
 * language folder itself is the case's first variant, and variants/<slug>/
 * holds the rest. This file runs the current resolver against every variant
 * and asserts the catalog contract plus the checks each variant carries. The
 * case has several tests on purpose: its variants are the scenario's shape
 * studies — the fold by named clause, the fold by the term's own text, and the
 * boundary the rule refuses — and each one pins a different verdict.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { EXAMPLES } from '../../examples/cases.js'
import { parseDocument, resolveMerge } from '../../src/index.js'

const caseDir = join(import.meta.dirname, '..', '..', 'examples', 'cases', 'mcc0033', 'javascript')
const variants = EXAMPLES.filter((example) => example.code === 'mcc0033' && example.language === 'javascript')

for (const example of variants) {
  const dir = join(caseDir, example.variant ? 'variants' : '', example.variant ?? '')
  const read = (name) => readFileSync(join(dir, name), 'utf8')
  const base = read('base.txt')
  const ours = read('ours.txt')
  const theirs = read('theirs.txt')
  const expected = JSON.parse(read('example.json'))
  const checks = expected.checks ?? {}

  test(example.testName, async () => {
    const result = await resolveMerge({ language: 'javascript', base, ours, theirs })
    assert.equal(result.kind, expected.expectedKind, result.explanation)
    assert.equal(result.strategy, expected.expectedStrategy)
    if (expected.expectedText !== undefined) assert.equal(result.text, expected.expectedText)
    if (checks.textNull) assert.equal(result.text, null, 'a refused merge must not become a guessed candidate')
    if (checks.oursEqualsBase) assert.equal(base, ours, 'the untouched branch must match base')
    if (checks.theirsDiffersBase) assert.notEqual(base, theirs, 'branch 2 must reformat')
    if (checks.parseInputs) {
      assert.equal((await parseDocument('javascript', ours)).ok, true)
      assert.equal((await parseDocument('javascript', theirs)).ok, true)
    }
    if (checks.parseResult && result.text !== null) {
      assert.equal((await parseDocument('javascript', result.text)).ok, true)
    }
    if (expected.contains) {
      for (const fragment of expected.contains) {
        assert.equal(result.text.includes(fragment), true, fragment)
      }
    }
    if (expected.expectedDocs) {
      const reparsed = await parseDocument('javascript', result.text)
      const byName = new Map(reparsed.units.map((unit) => [unit.name, unit]))
      for (const doc of expected.expectedDocs) {
        assert.equal(byName.get(doc.unit).docs[0].text, doc.text)
      }
    }
    if (checks.imports) {
      const parsed = await parseDocument('javascript', result.text)
      assert.equal(parsed.ok, true)
      assert.equal(parsed.imports.length, checks.imports.count)
    }
  })
}