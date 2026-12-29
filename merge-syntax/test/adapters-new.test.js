#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument } from '../src/index.js'

const CSHARP = `using System;
using static System.Math;
using Alias = System.Collections.Generic.List<int>;
/// <summary>Type docs.</summary>
public class A {
  /// <summary>Field docs.</summary>
  private int x;

  /// <summary>Method docs.</summary>
  public void M(int value) {}
}`

test('C# attaches XML doc comments and recognises using directives', async () => {
  const document = await parseDocument('csharp', CSHARP)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.equal(document.ok, true, JSON.stringify(document.errors))
  assert.equal(byName.get('A').docs[0].text, '/// <summary>Type docs.</summary>')
  assert.equal(byName.get('A').docs[0].documentation, true)
  assert.equal(byName.get('x').docs[0].text, '/// <summary>Field docs.</summary>')
  assert.equal(byName.get('M').docs[0].text, '/// <summary>Method docs.</summary>')
  assert.equal(document.imports.length, 3)
  assert.deepEqual(document.imports.map((entry) => entry.bindings[0].local).sort(),
    ['Alias', 'Math', 'System'])
})

test('C3 recognises declaration docs and module imports', async () => {
  const source = `module demo;
import std::io;
/**
 * Function docs.
 */
fn void main() {
    int x = 1;
}
struct Foo {
    int field;
}
`
  const document = await parseDocument('c3', source)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.equal(document.ok, true, JSON.stringify(document.errors))
  assert.equal(byName.get('main').docs[0].text, '/**\n * Function docs.\n */')
  assert.equal(byName.get('Foo').kind, 'struct')
  assert.equal(document.imports[0].source, 'std::io')
  assert.equal(document.imports[0].bindings[0].local, 'io')
})

test('Zig recognises @import variables, doc comments and nested declaration bodies', async () => {
  const source = `const std = @import("std");
/// Type docs.
const Foo = struct {
    /// Field docs.
    x: i32,
    /// Function docs.
    pub fn run(self: Foo) void {}
};
`
  const document = await parseDocument('zig', source)
  const byName = new Map(document.units.map((unit) => [unit.name, unit]))

  assert.equal(document.ok, true, JSON.stringify(document.errors))
  assert.equal(document.imports.length, 1)
  assert.equal(document.imports[0].source, 'std')
  assert.equal(document.imports[0].bindings[0].local, 'std')
  assert.equal(byName.get('Foo').docs[0].text, '/// Type docs.')
  assert.equal(byName.get('x').docs[0].text, '/// Field docs.')
  assert.equal(byName.get('run').docs[0].text, '/// Function docs.')
  assert.ok(byName.get('run').bodyRange)
})

test('J# is a clearly labelled Java-grammar compatibility profile', async () => {
  const source = `package demo;
import java.util.List;
/** Type docs. */
class A {
  /** Method docs. */
  void m() {}
}
`
  const document = await parseDocument('jsharp', source)

  assert.equal(document.ok, true, JSON.stringify(document.errors))
  assert.equal(document.units.find((unit) => unit.name === 'm').docs[0].text, '/** Method docs. */')
  assert.equal(document.imports[0].key, 'java.util.List')
})
