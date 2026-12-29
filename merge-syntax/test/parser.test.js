#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import {
  enclosingUnit,
  parseDocument,
  supportedLanguages,
} from '../src/index.js'

test('the configured tree-sitter WASM grammars parse all supported languages', async () => {
  assert.deepEqual(supportedLanguages().sort(),
    ['c3', 'csharp', 'java', 'javascript', 'jsharp', 'python', 'typescript', 'zig'])
  const sources = {
    java: 'class A { void m() {} }',
    typescript: 'class A { m(): void {} }',
    javascript: 'function m() { return 1 }',
    python: 'def m():\n    return 1\n',
    csharp: 'class A { void M() {} }',
    c3: 'module demo;\nfn void main() {}\n',
    zig: 'pub fn main() void {}\n',
    jsharp: 'class A { void m() {} }',
  }
  for (const [language, text] of Object.entries(sources)) {
    const document = await parseDocument(language, text)
    assert.equal(document.ok, true, `${language}: ${JSON.stringify(document.errors)}`)
  }
})

test('parse errors are returned as data and are never accepted as evidence', async () => {
  const document = await parseDocument('java', 'class Broken { void m( {')

  assert.equal(document.ok, false)
  assert.ok(document.errors.length > 0)
  assert.ok(document.errors.some((error) => error.type === 'ERROR' || error.type === 'MISSING'))
})

test('range offsets are JavaScript string indices through non-ASCII text', async () => {
  const source = 'class A {\n  // 中文\n  void m() { String s = "😀"; }\n}\n'
  const document = await parseDocument('java', source)
  const method = document.units.find((unit) => unit.name === 'm')

  assert.ok(method)
  assert.equal(source.slice(method.startIndex, method.endIndex),
    'void m() { String s = "😀"; }')
  assert.equal(method.docs[0].text, '// 中文')
  assert.equal(source.slice(method.docs[0].startIndex, method.docs[0].endIndex), '// 中文')
})

test('enclosingUnit finds the narrowest function or declaration for an offset', async () => {
  const source = 'class A {\n  int field;\n  void method() {\n    int local = 1;\n  }\n}\n'
  const document = await parseDocument('java', source)
  const localOffset = source.indexOf('local')

  const unit = enclosingUnit(document, localOffset)
  assert.equal(unit.kind, 'method')
  assert.equal(unit.name, 'method')
  assert.ok(unit.bodyRange.startIndex <= localOffset)
  assert.ok(localOffset <= unit.bodyRange.endIndex)
  assert.equal(enclosingUnit(document, source.length + 20), null)
  assert.equal(document.units.find((candidate) => candidate.name === 'A').bodyRange !== null, true)
})

test('function bodies are grammar nodes in every supported family, not brace guesses', async () => {
  const cases = [
    ['typescript', 'class A { m(): void { const local = 1 } }', 'm', 'const local'],
    ['javascript', 'function m() { const local = 1 }', 'm', 'const local'],
    ['python', 'def m():\n    local = 1\n    return local\n', 'm', 'local = 1'],
  ]
  for (const [language, source, name, inside] of cases) {
    const document = await parseDocument(language, source)
    const unit = document.units.find((candidate) => candidate.name === name)
    const offset = source.indexOf(inside)
    assert.ok(unit?.bodyRange, `${language}: missing body range`)
    assert.ok(unit.bodyRange.startIndex <= offset && offset <= unit.bodyRange.endIndex,
      `${language}: offset is not inside the grammar body`)
    assert.equal(enclosingUnit(document, offset).name, name)
  }
})
