#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { runJavaAnchor } from '../src/java-anchor.js'

test('the Java add-on fixtures are an independent Java safety anchor', async () => {
  const results = await runJavaAnchor()
  for (const { fixture, result, problems } of results) {
    assert.deepEqual(problems, [], `${fixture}: ${result.explanation}`)
  }
  const byFixture = new Map(results.map((entry) => [entry.fixture, entry.result]))
  assert.equal(byFixture.get('import-add-remove-same').kind, 'AUTO')
  assert.equal(byFixture.get('import-add-both').kind, 'REVIEW')
  assert.equal(byFixture.get('import-add-both').text, null,
    'the compiler-free engine must not choose between two rewritten class Javadocs')
  assert.equal(byFixture.get('one-side-method-insert').kind, 'AUTO')
  assert.equal(byFixture.get('one-side-method-insert').strategy, 'ONE_SIDED_INSERTION')
  assert.ok(byFixture.get('one-side-method-insert').text.includes('public boolean canPong()'),
    'the one-sided insertion must travel into the result verbatim')
})
