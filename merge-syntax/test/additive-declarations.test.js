#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { resolveMerge } from '../src/index.js'

const BASE = 'class A {\n  int x = 1;\n}\n'

test('both branches adding the same field key is a review, not a doubled member', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: BASE,
    ours: 'class A {\n  int x = 1;\n  int y = 2;\n}\n',
    theirs: 'class A {\n  int x = 1;\n  int y = 3;\n}\n',
  })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'ADDITIVE_DECLARATIONS')
  assert.equal(result.text, null)
  assert.match(result.explanation, /same field declaration/)
})

test('additive declarations at different anchors are not yet claimed', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A {\n  int a = 1;\n  int b = 2;\n}\n',
    ours: 'class A {\n  int a = 1;\n  int y = 4;\n  int b = 2;\n}\n',
    theirs: 'class A {\n  int a = 1;\n  int b = 2;\n  int z = 3;\n}\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})
