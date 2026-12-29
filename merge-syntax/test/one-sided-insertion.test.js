#!/usr/bin/env bun
/**
 * ONE_SIDED_INSERTION: one branch inserts exactly one complete declaration while the other adds
 * nothing semantically — the one-sided-insertion shape of the 2026-12-28 merge at file level (the block's
 * HEAD side empty, DEV inserting one complete method).
 *
 * The mechanism is compiler-free: the token map proves purity (every base token remains in order,
 * the unmatched tokens are exactly one declaration's), the declaration units prove completeness,
 * and the re-parse verification checks the candidate. No compiler, no classpath, no type model.
 * The Java add-on answers the same shape at block level (its ONE_SIDE_ADD); the three-way fixture
 * is anchored through `src/java-anchor.js`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

const BASE = 'class A {\n  int canPing() {\n    return 1;\n  }\n}\n'
const INSERT = 'class A {\n  int canPing() {\n    return 1;\n  }\n\n  int canPong() {\n    return 2;\n  }\n}\n'
const RESULT = 'class A {\n  int canPing() {\n    return 1;\n  }\n  int canPong() {\n    return 2;\n  }\n}\n'

test('the inserting side is the union, and the untouched side keeps its layout', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs: INSERT })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'ONE_SIDED_INSERTION')
  assert.equal(result.text, RESULT)
  assert.equal((await parseDocument('java', result.text)).ok, true)
  assert.ok(result.evidence.some((line) => line.includes('pure insertion')),
    `the evidence names the purity proof: ${JSON.stringify(result.evidence)}`)
})

test('the shape is symmetric: branch 1 may be the inserting side', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: INSERT, theirs: BASE })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'ONE_SIDED_INSERTION')
  assert.equal(result.text, RESULT)
})

test('a body statement is not this family\'s, but the statement family claims it', async () => {
  // ONE_SIDED_INSERTION's unit is a declaration: a bare statement inside a body is not its
  // shape, and it still declines this one. Before STATEMENT_INSERTION existed the shape stayed
  // MANUAL; the statement family now claims whole-statement insertions inside an executable
  // body, so the family boundary moved rather than any proof weakening.
  const base = 'class A {\n  int run() {\n    return 1;\n  }\n}\n'
  const theirs = 'class A {\n  int run() {\n    log();\n    return 1;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base, ours: base, theirs })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'STATEMENT_INSERTION')
})

test('a declaration whose identity exists in base is not an insertion', async () => {
  // Adding a second method under a name base already declares is not "the other branch added
  // nothing here" - it is a duplicate, and a human decides.
  const theirs = 'class A {\n  int canPing() {\n    return 1;\n  }\n\n  int canPing() {\n    return 2;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs })
  assert.equal(result.kind, 'MANUAL')
})

test('an untouched side that changed is not this shape', async () => {
  // Both branches changed: this is not a one-sided insertion, and the family declines rather
  // than guessing which change owns the region.
  const ours = 'class A {\n  int canPing() {\n    return 9;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours, theirs: INSERT })
  assert.equal(result.kind, 'MANUAL')
})

test('CRLF input keeps its line endings', async () => {
  const crlf = (text) => text.replaceAll('\n', '\r\n')
  const result = await resolveMerge({
    language: 'java', base: crlf(BASE), ours: crlf(BASE), theirs: crlf(INSERT),
  })
  assert.equal(result.kind, 'AUTO')
  assert.ok(result.text.includes('\r\n'), 'the result carries CRLF')
  assert.ok(!/[^\r]\n/.test(result.text), 'no lone LF in a CRLF result')
})