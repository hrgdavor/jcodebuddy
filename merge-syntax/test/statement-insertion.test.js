#!/usr/bin/env bun
/**
 * STATEMENT_INSERTION: one branch inserts one or more complete statements inside a method/function
 * body while the other adds nothing semantically — the STATEMENT_ADD shape of the 2026-12-28 merge
 * (the DispatchModule handlerTable `conf.add` lines) at file level.
 *
 * The mechanism is compiler-free: the token map proves purity (every base token remains in order,
 * the unmatched tokens are exactly one or more whole statements), the statement ranges prove
 * completeness, and the re-parse verification checks the candidate. No compiler, no classpath, no
 * type model. Declaration-level insertions are claimed earlier by ONE_SIDED_INSERTION. A both-sides
 * addition at the same spot is not this rule's shape (it needs one untouched side); STATEMENT_UNION
 * claims that collision and composes the two additions, which the test below pins.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

const BASE = 'class A {\n  int run() {\n    int x = 1;\n    return x;\n  }\n}\n'
const INSERT = 'class A {\n  int run() {\n    int x = 1;\n    x = x + 1;\n    return x;\n  }\n}\n'
const RESULT = INSERT

test('the inserting statement travels into the untouched body, with evidence', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs: INSERT })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'STATEMENT_INSERTION')
  assert.equal(result.text, RESULT)
  assert.ok(result.evidence.some((line) => line.includes('complete statement(s) inside a method body')),
    `evidence must name the statement insertion: ${JSON.stringify(result.evidence)}`)
  assert.equal((await parseDocument('java', result.text)).ok, true)
})

test('the orientation is symmetric: branch 1 may be the inserting side', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: INSERT, theirs: BASE })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'STATEMENT_INSERTION')
  assert.equal(result.text, RESULT)
})

test('several inserted statements compose into one union', async () => {
  const multi = 'class A {\n  int run() {\n    int x = 1;\n    x = x + 1;\n    x = x + 2;\n    return x;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs: multi })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'STATEMENT_INSERTION')
  assert.equal(result.text, multi)
})

test('a changed untouched side is not a one-sided insertion', async () => {
  const otherChange = 'class A {\n  int run() {\n    int x = 9;\n    return x;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours: otherChange, theirs: INSERT })
  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})

test('both sides inserting different statements at the same spot is a STATEMENT_UNION, not this rule', async () => {
  const ours = 'class A {\n  int run() {\n    int x = 1;\n    x = x + 1;\n    return x;\n  }\n}\n'
  const theirs = 'class A {\n  int run() {\n    int x = 1;\n    x = x + 2;\n    return x;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours, theirs })
  assert.notEqual(result.strategy, 'STATEMENT_INSERTION',
    'STATEMENT_INSERTION needs one untouched side; a both-sides addition is the union rule\'s shape')
  assert.equal(result.kind, 'SUGGESTION')
  assert.equal(result.strategy, 'STATEMENT_UNION')
  assert.equal(result.text,
    'class A {\n  int run() {\n    int x = 1;\n    x = x + 1;\n    x = x + 2;\n    return x;\n  }\n}\n')
  assert.equal((await parseDocument('java', result.text)).ok, true)
})

test('a declaration insertion is still ONE_SIDED_INSERTION, not a statement', async () => {
  const decl = 'class A {\n  int run() {\n    int x = 1;\n    return x;\n  }\n\n  int extra() {\n    return 2;\n  }\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs: decl })
  assert.equal(result.strategy, 'ONE_SIDED_INSERTION')
})

test('an insertion outside an executable body is not a statement insertion', async () => {
  // A bare statement at class-body level does not parse in Java, so the parse gate declines it;
  // either way it must not be claimed as a statement insertion.
  const classLevel = 'class A {\n  int run() {\n    int x = 1;\n    return x;\n  }\n  x = 2;\n}\n'
  const result = await resolveMerge({ language: 'java', base: BASE, ours: BASE, theirs: classLevel })
  assert.notEqual(result.strategy, 'STATEMENT_INSERTION')
})

test('a documentation statement belongs to the documentation family, not this one', async () => {
  // A Python docstring is a statement the owning function unit claims as documentation. The
  // engine's docs policy (DOCUMENTATION_ATTACHMENT) owns its placement and its per-unit
  // three-way rule, so this family declines the shape instead of re-answering it.
  const without = 'def f():\n    return 1\n'
  const withDoc = 'def f():\n    """the docs"""\n    return 1\n'
  const result = await resolveMerge({ language: 'python', base: without, ours: without, theirs: withDoc })
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.equal(result.text, withDoc)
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