#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

const cases = {
  javascript: {
    base: "const options = { theme: 'dark', density: 1 };\n",
    ours: "const options = { theme: 'blue', density: 1 };\n",
    theirs: "const options = { theme: 'dark', density: 2 };\n",
    expected: "const options = { theme: 'blue', density: 2 };\n",
  },
  typescript: {
    base: "const options: Options = { theme: 'dark', density: 1 };\n",
    ours: "const options: Options = { theme: 'blue', density: 1 };\n",
    theirs: "const options: Options = { theme: 'dark', density: 2 };\n",
    expected: "const options: Options = { theme: 'blue', density: 2 };\n",
  },
  python: {
    base: "build(theme='dark', density=1)\n",
    ours: "build(theme='blue', density=1)\n",
    theirs: "build(theme='dark', density=2)\n",
    expected: "build(theme='blue', density=2)\n",
  },
}

for (const [language, scenario] of Object.entries(cases)) {
  test(`KEYED_ENTRY_MERGE per language: ${language}`, async () => {
    const result = await resolveMerge({ language, ...scenario })

    assert.equal(result.kind, 'SUGGESTION', result.explanation)
    assert.equal(result.strategy, 'KEYED_ENTRY_MERGE')
    assert.equal(result.text, scenario.expected)
    assert.equal((await parseDocument(language, result.text)).ok, true)
  })
}

test('named entries are matched by property name even when a changed value equals a sibling value', async () => {
  const result = await resolveMerge({
    language: 'javascript',
    base: 'const options = { a: 1, b: 2 };\n',
    ours: 'const options = { a: 2, b: 2 };\n',
    theirs: 'const options = { a: 1, b: 3 };\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'KEYED_ENTRY_MERGE')
  assert.equal(result.text, 'const options = { a: 2, b: 3 };\n')
})

test('two different edits to the same named entry are a review, not a value-based rematch', async () => {
  const result = await resolveMerge({
    language: 'typescript',
    base: "const options = { theme: 'dark', density: 1 };\n",
    ours: "const options = { theme: 'blue', density: 1 };\n",
    theirs: "const options = { theme: 'light', density: 1 };\n",
  })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'KEYED_ENTRY_MERGE')
  assert.equal(result.text, null)
  assert.match(result.explanation, /theme/)
})

test('a named-entry change already present on branch 1 is kept when branch 2 is base', async () => {
  const result = await resolveMerge({
    language: 'python',
    base: "build(theme='dark', density=1)\n",
    ours: "build(theme='blue', density=1)\n",
    theirs: "build(theme='dark', density=1)\n",
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'KEYED_ENTRY_MERGE')
  assert.equal(result.text, "build(theme='blue', density=1)\n")
})

test('adding a named property is not claimed by the existing-entry merge slice', async () => {
  const result = await resolveMerge({
    language: 'javascript',
    base: "const options = { theme: 'dark' };\n",
    ours: "const options = { theme: 'blue' };\n",
    theirs: "const options = { theme: 'light', fallbackTheme: 'dark' };\n",
  })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.text, null, 'no wrong merge or text may be produced')
  assert.match(result.explanation, /no structural rule/i)
})

test('object properties must have identifier keys and no mixing with spread or shorthand', async () => {
  const parsed = await parseDocument('javascript', 'const copy = { ...base, theme, color: 1 };\n')

  assert.equal(parsed.ok, true)
  assert.deepEqual(parsed.keyedLists, [])
})
