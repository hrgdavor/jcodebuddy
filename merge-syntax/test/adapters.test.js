#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument } from '../src/index.js'

const JAVA = `package demo;
import java.util.List;
import static java.util.Arrays.asList;
import java.util.*;
/** Type documentation. */
class A {
  /** Field documentation. */
  private int x;

  /** Detached documentation. */

  private int y;
  /** Method documentation. */
  void m(int value) {}
}`

test('Java attaches Javadoc to its declaration, not by global proximity', async () => {
  const document = await parseDocument('java', JAVA)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.deepEqual(document.units.map((unit) => unit.kind), ['class', 'field', 'field', 'method'])
  assert.equal(byName.get('A').docs[0].text, '/** Type documentation. */')
  assert.equal(byName.get('x').docs[0].text, '/** Field documentation. */')
  assert.equal(byName.get('x').docs[0].documentation, true)
  assert.deepEqual(byName.get('y').docs, [], 'a blank line detaches a comment')
  assert.equal(byName.get('m').docs[0].text, '/** Method documentation. */')
  assert.equal(byName.get('m').bodyRange !== null, true)
})

test('Java imports have canonical names and local binding names', async () => {
  const document = await parseDocument('java', JAVA)
  const kinds = document.imports.map((entry) => ({
    key: entry.key,
    wildcard: entry.wildcard,
    bindings: entry.bindings.map((binding) => binding.local),
  }))

  assert.deepEqual(kinds, [
    { key: 'java.util.List', wildcard: false, bindings: ['List'] },
    { key: 'static java.util.Arrays.asList', wildcard: false, bindings: ['asList'] },
    { key: 'java.util.*', wildcard: true, bindings: [] },
  ])
})

test('TypeScript attaches JSDoc and reads default, namespace and named import bindings', async () => {
  const source = `import {x as y, z} from './m';
import def, * as ns from './n';
import './side-effect';
/** Type documentation. */
class A {
  /** Property documentation. */
  x = 1;
  /** Method documentation. */
  m() {}
}`
  const document = await parseDocument('typescript', source)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.equal(byName.get('A').docs[0].text, '/** Type documentation. */')
  assert.equal(byName.get('x').docs[0].text, '/** Property documentation. */')
  assert.equal(byName.get('m').docs[0].text, '/** Method documentation. */')
  assert.equal(document.imports[0].source, './m')
  assert.deepEqual(document.imports[0].bindings.map((binding) => binding.local).sort(), ['y', 'z'])
  assert.deepEqual(document.imports[1].bindings.map((binding) => binding.local).sort(), ['def', 'ns'])
  assert.deepEqual(document.imports[2].bindings, [], 'a side-effect import has no binding')
  assert.equal(document.imports[2].source, './side-effect')
})

test('Python docstrings belong to the class or function whose body owns them', async () => {
  const source = `import os
from x import y as z
class A:
    """class docs"""
    x = 1
    def m(self):
        """method docs"""
        return x
`
  const document = await parseDocument('python', source)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.equal(byName.get('A').docs[0].text, '"""class docs"""')
  assert.equal(byName.get('A').docs[0].placement, 'inside')
  assert.equal(byName.get('m').docs[0].text, '"""method docs"""')
  assert.equal(document.imports.length, 2)
  assert.ok(document.imports[0].bindings.some((binding) => binding.local === 'os'))
  assert.ok(document.imports[1].bindings.some((binding) => binding.local === 'z'))
})
