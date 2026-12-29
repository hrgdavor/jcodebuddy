#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

test('GRAMMAR_FIELD_MERGE combines Java return-type and parameter-type edits', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'interface Api {\n  void callback(int status);\n}\n',
    ours: 'interface Api {\n  int callback(int status);\n}\n',
    theirs: 'interface Api {\n  void callback(long status);\n}\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'GRAMMAR_FIELD_MERGE')
  assert.equal(result.text, 'interface Api {\n  int callback(long status);\n}\n')
  assert.equal((await parseDocument('java', result.text)).ok, true)
})

test('GRAMMAR_FIELD_MERGE works through the J# compatibility profile', async () => {
  const result = await resolveMerge({
    language: 'jsharp',
    base: 'class A { void callback(int status) { } }\n',
    ours: 'class A { int callback(int status) { } }\n',
    theirs: 'class A { void callback(long status) { } }\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'GRAMMAR_FIELD_MERGE')
  assert.equal(result.text, 'class A { int callback(long status) { } }\n')
})

test('different parameter positions are independent grammar fields', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { void f(int a, int b) { } }\n',
    ours: 'class A { void f(long a, int b) { } }\n',
    theirs: 'class A { void f(int a, String b) { } }\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'GRAMMAR_FIELD_MERGE')
  assert.equal(result.text, 'class A { void f(long a, String b) { } }\n')
})

test('two different edits to the same grammar field are a review', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { void callback(int status) { } }\n',
    ours: 'class A { int callback(int status) { } }\n',
    theirs: 'class A { long callback(int status) { } }\n',
  })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'GRAMMAR_FIELD_MERGE')
  assert.equal(result.text, null)
  assert.match(result.explanation, /return type/)
})

test('a method rename outside the field ranges is not combined with a return-type edit', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { void f(int a) { } }\n',
    ours: 'class A { int f(int a) { } }\n',
    theirs: 'class A { void g(int a) { } }\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
  assert.match(result.explanation, /no structural rule/i)
})

test('the first field slice handles exactly one method declaration per document', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { void f(int a) { } void g(int b) { } }\n',
    ours: 'class A { int f(int a) { } void g(int b) { } }\n',
    theirs: 'class A { void f(long a) { } void g(int b) { } }\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})
