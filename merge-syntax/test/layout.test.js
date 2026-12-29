#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { resolveMerge } from '../src/index.js'

const toCrlf = (text) => text.replace(/\r?\n/g, '\r\n')

const crlfScenarios = {
  documentation: {
    language: 'python',
    base: 'class A:\n    def f(self):\n        return 1\n',
    ours: 'class A:\n    def f(self):\n        return 1\n',
    theirs: 'class A:\n    def f(self):\n        """f docs"""\n        return 1\n',
  },
  attributeDocumentation: {
    language: 'python',
    base: 'class A:\n    foo = 1\n    bar = 2\n',
    ours: 'class A:\n    foo = 1\n    """foo docs"""\n    bar = 2\n',
    theirs: 'class A:\n    foo = 1\n    bar = 2\n    """bar docs"""\n',
  },
  importReconciliation: {
    language: 'java',
    base: 'import java.util.List;\nimport java.util.Set;\nclass A {}\n',
    ours: 'import java.util.List;\nimport java.math.BigDecimal;\nclass A {}\n',
    theirs: 'import java.util.List;\nimport java.time.Instant;\nclass A {}\n',
  },
  firstImportAfterPackage: {
    language: 'java',
    base: 'package demo;\n\nclass A {}\n',
    ours: 'package demo;\n\nclass A {}\n',
    theirs: 'package demo;\n\nimport java.util.List;\nclass A {}\n',
  },
  firstImportAtTop: {
    language: 'javascript',
    base: 'const value = 1;\n',
    ours: 'const value = 1;\n',
    theirs: "import { x } from './x';\nconst value = 1;\n",
  },
  additiveDeclarations: {
    language: 'java',
    base: 'class A {\n  int x = 1;\n}\n',
    ours: 'class A {\n  int x = 1;\n  int y = 2;\n}\n',
    theirs: 'class A {\n  int x = 1;\n  int z = 3;\n}\n',
  },
  grammarFields: {
    language: 'java',
    base: 'interface Api {\n  void callback(int status);\n}\n',
    ours: 'interface Api {\n  int callback(int status);\n}\n',
    theirs: 'interface Api {\n  void callback(long status);\n}\n',
  },
  keyedEntries: {
    language: 'javascript',
    base: "const options = { theme: 'dark', density: 1 };\n",
    ours: "const options = { theme: 'blue', density: 1 };\n",
    theirs: "const options = { theme: 'dark', density: 2 };\n",
  },
  formatting: {
    language: 'java',
    base: 'class A {\n  int x;\n}\n',
    ours: 'class A {\n    int x;\n}\n',
    theirs: 'class A {\n  int x;\n}\n',
  },
}

for (const [name, scenario] of Object.entries(crlfScenarios)) {
  test(`CRLF line endings survive ${name}`, async () => {
    const crlfScenario = Object.fromEntries(
      Object.entries(scenario).map(([key, value]) => [key, key === 'language' ? value : toCrlf(value)]),
    )
    const lf = await resolveMerge(scenario)
    const crlf = await resolveMerge(crlfScenario)

    assert.equal(lf.kind, crlf.kind, crlf.explanation)
    assert.equal(lf.strategy, crlf.strategy)
    assert.equal(typeof lf.text, 'string')
    assert.equal(crlf.text, toCrlf(lf.text))
    assert.doesNotMatch(crlf.text, /(^|[^\r])\n/)
  })
}

test('untouched leading blank lines and trailing whitespace survive a documentation merge', async () => {
  const base = '\nclass A {\n  int x;   \n  int y;\t\n}\n\n'
  const ours = '\nclass A {\n  /** x docs */\n  int x;   \n  int y;\t\n}\n\n'
  const theirs = '\nclass A {\n  int x;   \n  /** y docs */\n  int y;\t\n}\n\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.text,
    '\nclass A {\n  /** x docs */\n  int x;   \n  /** y docs */\n  int y;\t\n}\n\n')
})

test('adding declarations does not drop a leading blank line or the indentation prefix', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: '\nclass A {\n  int x = 1;\n}\n',
    ours: '\nclass A {\n  int x = 1;\n  int y = 2;\n}\n',
    theirs: '\nclass A {\n  int x = 1;\n  int z = 3;\n}\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.ok(result.text.startsWith('\nclass A {\n'))
  assert.ok(result.text.endsWith('\n}\n'))
})

test('Python import reconciliation neither adds nor removes a leading newline', async () => {
  const result = await resolveMerge({
    language: 'python',
    base: 'import a\nimport b\nimport c\n',
    ours: 'import a\nimport c\n',
    theirs: 'import b\nimport c\nimport d\n',
  })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.text, 'import c\nimport d\n')
  assert.doesNotMatch(result.text, /^\s/)
})
