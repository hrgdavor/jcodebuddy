#!/usr/bin/env bun
/**
 * The enum-constant union rule (src/resolvers/enum-constants.js): the branches add distinct bare
 * constants to one enum's list, and the rule merges the union - branch 1's list style, the
 * terminator after the last constant left where it sits, and the kind carrying the ordinal truth
 * (both branches adding is a branch-1-then-branch-2 choice; a one-sided middle insertion shifts
 * ordinals; a one-sided append preserves every existing order and is AUTO). The declines pin the
 * narrow slice: valued constants, removals, and more than one enum in the file.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { resolveMerge } from '../src/index.js'

const JAVA_MULTILINE = {
  language: 'java',
  base: 'enum Color {\n  RED,\n  GREEN;\n}\n',
  ours: 'enum Color {\n  RED,\n  GREEN,\n  BLUE;\n}\n',
  theirs: 'enum Color {\n  RED,\n  GREEN,\n  YELLOW;\n}\n',
}

test('both branches adding distinct enum constants unions them in branch 1 style', async () => {
  const result = await resolveMerge(JAVA_MULTILINE)

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'ENUM_CONSTANT_UNION')
  assert.equal(result.text, 'enum Color {\n  RED,\n  GREEN,\n  BLUE,\n  YELLOW;\n}\n')
  // The multiline trailing `;` shape: the terminator stays after the last constant, and the
  // suggestion says why - constant order can carry ordinal meaning.
  assert.match(result.explanation, /ordinal/)
  assert.ok(result.evidence.includes('base constants in order: RED, GREEN'))
})

test('a single-line enum list stays single-line', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'enum Color { RED, GREEN }\n',
    ours: 'enum Color { RED, GREEN, BLUE }\n',
    theirs: 'enum Color { RED, GREEN, YELLOW }\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.text, 'enum Color { RED, GREEN, BLUE, YELLOW }\n')
})

test('a one-sided append preserves every existing order and is AUTO', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'enum Color { RED, GREEN }\n',
    ours: 'enum Color { RED, GREEN, BLUE }\n',
    theirs: 'enum Color { RED, GREEN }\n',
  })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'ENUM_CONSTANT_UNION')
  assert.equal(result.text, 'enum Color { RED, GREEN, BLUE }\n')
})

test('a one-sided middle insertion keeps the position the changing side wrote', async () => {
  // Branch 1 changed nothing; branch 2 inserted BLUE between RED and GREEN. The union must keep
  // that position, not push BLUE to the end - and it is a suggestion, because the insertion
  // shifts the ordinals of GREEN and everything after it.
  const result = await resolveMerge({
    language: 'java',
    base: 'enum Color { RED, GREEN }\n',
    ours: 'enum Color { RED, GREEN }\n',
    theirs: 'enum Color { RED, BLUE, GREEN }\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.text, 'enum Color { RED, BLUE, GREEN }\n')
})

test('both branches appending keeps a shared constant once', async () => {
  // Both branches added BLUE (shared) and branch 2 also added YELLOW: the union is branch 1's
  // list followed by branch 2's additions, BLUE appearing once.
  const result = await resolveMerge({
    language: 'java',
    base: 'enum Color { RED }\n',
    ours: 'enum Color { RED, BLUE }\n',
    theirs: 'enum Color { RED, BLUE, YELLOW }\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.text, 'enum Color { RED, BLUE, YELLOW }\n')
  assert.ok(result.evidence.some((line) => line.includes('shared BLUE kept once')),
    `evidence names the shared constant: ${result.evidence.join(' | ')}`)
})

test('a valued constant declines the rule', async () => {
  // TypeScript members spelled `NORTH = 1` carry a value: the adapter declines the list, so the
  // rule never sees it and the merge stays with a human.
  const result = await resolveMerge({
    language: 'typescript',
    base: 'enum Color { RED = 1, GREEN }\n',
    ours: 'enum Color { RED = 1, GREEN, BLUE }\n',
    theirs: 'enum Color { RED = 1, GREEN, YELLOW }\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})

test('a removal on one side declines the rule', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'enum Color { RED, GREEN }\n',
    ours: 'enum Color { RED }\n',
    theirs: 'enum Color { RED, GREEN, YELLOW }\n',
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})

test('two enums in one file decline the rule', async () => {
  // The slice is one enum per side: two declarations make the position question too broad, so
  // the rule steps aside even though each list individually looks mergeable.
  const twoEnums = (extra) => `enum Color { RED, GREEN${extra} }\nenum Size { SMALL }\n`
  const result = await resolveMerge({
    language: 'java',
    base: twoEnums(''),
    ours: twoEnums(', BLUE'),
    theirs: twoEnums(', YELLOW'),
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null)
})

test('every enum language extracts its constants and unions them', async () => {
  const shapes = {
    typescript: {
      base: 'enum Color { RED, GREEN }\n',
      ours: 'enum Color { RED, GREEN, BLUE }\n',
      theirs: 'enum Color { RED, GREEN, YELLOW }\n',
      expected: 'enum Color { RED, GREEN, BLUE, YELLOW }\n',
    },
    csharp: {
      base: 'enum Color { RED, GREEN }\n',
      ours: 'enum Color { RED, GREEN, BLUE }\n',
      theirs: 'enum Color { RED, GREEN, YELLOW }\n',
      expected: 'enum Color { RED, GREEN, BLUE, YELLOW }\n',
    },
    zig: {
      base: 'const Color = enum { red, green };\n',
      ours: 'const Color = enum { red, green, blue };\n',
      theirs: 'const Color = enum { red, green, yellow };\n',
      expected: 'const Color = enum { red, green, blue, yellow };\n',
    },
    c3: {
      // The grammar's type-name rule needs a lowercase letter in the enum name (`Color`, not `D`).
      base: 'module demo;\nenum Color { RED, GREEN }\n',
      ours: 'module demo;\nenum Color { RED, GREEN, BLUE }\n',
      theirs: 'module demo;\nenum Color { RED, GREEN, YELLOW }\n',
      expected: 'module demo;\nenum Color { RED, GREEN, BLUE, YELLOW }\n',
    },
  }
  for (const [language, shape] of Object.entries(shapes)) {
    const result = await resolveMerge({ language, ...shape })
    assert.equal(result.kind, 'SUGGESTION', `${language}: ${result.explanation}`)
    assert.equal(result.strategy, 'ENUM_CONSTANT_UNION', language)
    assert.equal(result.text, shape.expected, language)
  }
})