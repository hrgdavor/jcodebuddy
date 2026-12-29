#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { resolveMerge } from '../src/index.js'

test('formatting-only branch accepts an incoming declaration without a template', async () => {
  const theirs = 'class A { int x=1; void m() {} }\n'
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { int x=1; }\n',
    ours: 'class A {\n  int x = 1;\n}\n',
    theirs,
  })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'INCOMING_ON_FORMATTING_ONLY')
  assert.equal(result.text, theirs)
})

test('formatting-only branch accepts statements and several incoming declarations', async () => {
  const statementTheirs = 'class A { void m() { int x=1; int y=2; } }\n'
  const statement = await resolveMerge({
    language: 'java',
    base: 'class A { void m() { int x=1; } }\n',
    ours: 'class A {\n  void m() {\n    int x = 1;\n  }\n}\n',
    theirs: statementTheirs,
  })
  assert.equal(statement.kind, 'AUTO')
  assert.equal(statement.strategy, 'INCOMING_ON_FORMATTING_ONLY')
  assert.equal(statement.text, statementTheirs)

  const severalTheirs = 'class A { int x=1; int y=2; int z=3; }\n'
  const several = await resolveMerge({
    language: 'java',
    base: 'class A { int x=1; }\n',
    ours: 'class A {\n  int x = 1;\n}\n',
    theirs: severalTheirs,
  })
  assert.equal(several.kind, 'AUTO')
  assert.equal(several.strategy, 'INCOMING_ON_FORMATTING_ONLY')
  assert.equal(several.text, severalTheirs)
})

test('NO_COMPILER_FREE_RULE explains the compiler-backed Java engine scope', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { int x; int y; }',
    ours: 'class A { int x = 1; int y; }',
    theirs: 'class A { int x; int y = 2; }',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.strategy, 'NO_COMPILER_FREE_RULE')
  assert.match(result.explanation, /scoped to this compiler-free engine/)
  assert.match(result.explanation, /Java add-on module \(merge-syntax\/java\)/)
  assert.match(result.explanation, /compiler-backed type-aware resolvers/)
  assert.match(result.explanation, /not consulted here/)
})
