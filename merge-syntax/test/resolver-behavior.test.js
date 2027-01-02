#!/usr/bin/env bun
/**
 * Resolver behaviour tests that are NOT catalog examples: standalone probes of rules and
 * boundaries, kept apart from the per-mcc contract tests under test/mccNNNN/ (which are
 * generated from the example tree). These carry their own inline fixtures and the research
 * notes behind them.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { parseDocument, resolveMerge } from '../src/index.js'

// New-container union details (the family's catalog cases live under test/mcc0008/; the J#
// telling joined it as a language): the union's order and the shapes the plain-name rule
// must NOT claim.

test('new-container union keeps branch 1 order and adds only missing branch 2 names', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A {}\n',
    ours: 'class A implements Foo, B {\n}\n',
    theirs: 'class A implements B, Baz {\n}\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'NEW_CONTAINER_UNION')
  assert.equal(result.text, 'class A implements Foo, B, Baz {\n}\n')
})

test('a new implements clause is inserted after an existing extends clause', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A extends Base {}\n',
    ours: 'class A extends Base implements Foo {}\n',
    theirs: 'class A extends Base implements Bar {}\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'NEW_CONTAINER_UNION')
  assert.equal(result.text, 'class A extends Base implements Foo, Bar {}\n')
})

test('a generic implements list is not claimed by the plain-name container rule', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A {}\n',
    ours: 'class A implements Foo<Bar> {}\n',
    theirs: 'class A implements Baz {}\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.strategy, 'NO_COMPILER_FREE_RULE')
  assert.equal(result.text, null)
})

test('a new implements clause does not merge with an unrelated new extends clause', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A {}\n',
    ours: 'class A implements Foo {}\n',
    theirs: 'class A extends Base {}\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.strategy, 'NO_COMPILER_FREE_RULE')
  assert.equal(result.text, null)
})

// Research-gap evidence (the catalog's gap examples live under test/mcc0025/…/mcc0029/):

// Mergiraf add_imports_and_classes (Left.java/Right.java/Expected.java at commit 69c523cb):
// the desired composition is
//   import java.lang.String;
//   import org.json.Node;
//   import com.pear.IMessage;
//   ... class Foo, class Bar, class Baz
// The current additive rule accepts one inserted declaration per side, not an import run plus
// a class run; import reconciliation cannot also add the class. Stay MANUAL until composed.

// Mergiraf's current simple_independent_changes_on_same_line fixture is Scala:
//   base:     def bar(input: String) = input
//   left:     def bar(newname: String) = newname
//   right:    def baz(input: String) = input
//   expected: def baz(newname: String) = newname
// This repository has no Scala adapter. The Java example in the catalog is an explicit
// analogue, not a copy. Future field slots would need method-name / parameter-name-and-use ranges.

// Mercurial relaxed-block-sync evidence allows add/modify cases. Our additive rule is pure
// insertion only, so adding y while the other side changes x remains MANUAL, not a candidate.

test('GumTree #212: leaf-height imports remain anchor-eligible for one-sided insertion', async () => {
  const imported = await parseDocument('java', 'import java.util.List;\nclass A {}\n')
  assert.equal(imported.ok, true)
  assert.equal(imported.imports.length, 1)
  assert.equal(imported.imports[0].bindings[0].local, 'List')

  const result = await resolveMerge({
    language: 'java',
    base: 'class A {}\n',
    ours: 'class A {}\n',
    theirs: 'import java.util.List;\nclass A {}\n',
  })
  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.equal(result.text, 'import java.util.List;\nclass A {}\n')
})