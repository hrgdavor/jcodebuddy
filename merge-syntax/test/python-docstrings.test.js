#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

const q = '"""'
const without = ['def f():', '    return 1', ''].join('\n')
const mine = ['def f():', `    ${q}mine${q}`, '    return 1', ''].join('\n')
const theirs = ['def f():', `    ${q}theirs${q}`, '    return 1', ''].join('\n')
const changed = ['def f():', `    ${q}changed${q}`, '    return 1', ''].join('\n')

test('a Python docstring is inserted at the owning body', async () => {
  const result = await resolveMerge({ language: 'python', base: without, ours: without, theirs })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.equal(result.text, theirs)
})

test('a Python docstring replacement stays at the owning declaration', async () => {
  const result = await resolveMerge({ language: 'python', base: mine, ours: mine, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.match(result.text, /"""theirs"""/)
  assert.doesNotMatch(result.text, /"""mine"""/)
})

test('different Python docstring edits on the same owner are a review', async () => {
  const result = await resolveMerge({ language: 'python', base: mine, ours: changed, theirs })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.equal(result.text, null)
})

test('a one-sided Python docstring deletion is applied', async () => {
  const result = await resolveMerge({ language: 'python', base: mine, ours: mine, theirs: without })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.doesNotMatch(result.text, /"""mine"""/)
})

function attrDoc(name) {
  return `${q}${name} docs${q}`
}

const attrBase = [
  'class A:',
  '    foo = 1',
  '    bar = 2',
  '',
].join('\n')
const attrFoo = ['class A:', '    foo = 1', `    ${attrDoc('foo')}`, '    bar = 2', ''].join('\n')
const attrBar = ['class A:', '    foo = 1', '    bar = 2', `    ${attrDoc('bar')}`, ''].join('\n')

test('a bare string after a Python attribute belongs to that attribute', async () => {
  const parsed = await parseDocument('python', attrFoo)

  const foo = parsed.units.find((unit) => unit.name === 'foo')
  const bar = parsed.units.find((unit) => unit.name === 'bar')
  assert.equal(foo.kind, 'attribute')
  assert.equal(foo.docs[0].text, attrDoc('foo'))
  assert.equal(bar.docs.length, 0)
})

test('separate Python attribute docstrings merge on their own attributes', async () => {
  const result = await resolveMerge({
    language: 'python', base: attrBase, ours: attrFoo, theirs: attrBar,
  })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.match(result.text, /foo = 1\n    """foo docs"""/)
  assert.match(result.text, /bar = 2\n    """bar docs"""/)
})

test('a Python attribute docstring insertion uses its own line', async () => {
  const result = await resolveMerge({
    language: 'python', base: attrBase, ours: attrBase, theirs: attrFoo,
  })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.text, attrFoo)
})

test('two different Python attribute docstrings on the same attribute are a review', async () => {
  const result = await resolveMerge({
    language: 'python',
    base: attrBase,
    ours: attrFoo,
    theirs: attrFoo.replace('foo docs', 'theirs docs'),
  })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
})

test('both branches can add distinct Python attributes with their docstrings', async () => {
  const base = ['class A:', '    foo = "FOO"', `    ${q}foo docs${q}`, ''].join('\n')
  const ours = [
    'class A:', '    foo = "FOO"', `    ${q}foo docs${q}`,
    '    bar = None', `    ${q}bar docs${q}`, '',
  ].join('\n')
  const theirs = [
    'class A:', '    foo = "FOO"', `    ${q}foo docs${q}`,
    '    baz = 14', `    ${q}baz docs${q}`, '',
  ].join('\n')

  const result = await resolveMerge({ language: 'python', base, ours, theirs })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'ADDITIVE_DECLARATIONS')
  assert.match(result.text, /bar = None\n    """bar docs"""/)
  assert.match(result.text, /baz = 14\n    """baz docs"""/)
  assert.match(result.text, /foo = "FOO"/)
})
