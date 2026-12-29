#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'

const JAVA_CLASS = `package demo;
import java.util.List;
import java.util.Set;

class A {
  List<String> list;
  Set<String> set;
}
`

test('formatting-only differences are an automatic, byte-preserving choice', async () => {
  const base = 'class A { int x=1; }\n'
  const ours = base
  const theirs = 'class A {\n  int x = 1;\n}\n'
  const result = await resolveMerge({
    language: 'java',
    base,
    ours,
    theirs,
  })

  assert.equal(base, ours, 'branch 1 did not touch this section')
  assert.notEqual(theirs, base, 'branch 2 changed only the formatting')
  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'FORMATTING_EQUIVALENT')
  assert.equal(result.text, theirs, 'the incoming formatting is taken verbatim')
  assert.match(result.evidence.join('\n'), /took branch 2 formatting/)
})

test('branch 1 formatting is kept when branch 2 still matches base', async () => {
  const base = 'class A { int x=1; }\n'
  const ours = 'class A {\n  int x = 1;\n}\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs: base })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'FORMATTING_EQUIVALENT')
  assert.equal(result.text, ours)
  assert.match(result.evidence.join('\n'), /kept branch 1 formatting/)
})

test('identical sides are named as such rather than described as formatting noise', async () => {
  const source = 'class A {}\n'
  const result = await resolveMerge({ language: 'java', base: source, ours: source, theirs: source })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'IDENTICAL_SIDES')
  assert.equal(result.text, source)
})

test('formatting equivalence never ignores semantically significant layout', async () => {
  const pythonInside = 'if x:\n    a()\n    b()\n'
  const pythonOutside = 'if x:\n    a()\nb()\n'
  const python = await resolveMerge({
    language: 'python',
    base: pythonOutside,
    ours: pythonInside,
    theirs: pythonOutside,
  })
  assert.notEqual(python.kind, 'AUTO', 'indentation changed the Python syntax tree')

  const jsOneLine = 'function m() { return 1 }\n'
  const jsReturn = 'function m() { return\n1 }\n'
  const javascript = await resolveMerge({
    language: 'javascript',
    base: jsReturn,
    ours: jsOneLine,
    theirs: jsReturn,
  })
  assert.notEqual(javascript.kind, 'AUTO', 'the line break changes automatic semicolon insertion')
})

test('formatting equivalence is language-neutral when the syntax tree agrees', async () => {
  const pythonBefore = 'def m():\n  return 1\n'
  const pythonAfter = 'def m():\n    return 1\n'
  const python = await resolveMerge({
    language: 'python',
    base: pythonBefore,
    ours: pythonBefore,
    theirs: pythonAfter,
  })
  const typescriptBefore = 'function m():number{return 1}\n'
  const typescriptAfter = 'function m(): number { return 1 }\n'
  const typescript = await resolveMerge({
    language: 'typescript',
    base: typescriptBefore,
    ours: typescriptBefore,
    theirs: typescriptAfter,
  })

  assert.equal(python.kind, 'AUTO')
  assert.equal(typescript.kind, 'AUTO')
  assert.equal(python.text, pythonAfter)
  assert.equal(typescript.text, typescriptAfter)
})

test('disjoint formatting changes on different base lines compose', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A {\n  int x=1;\n  int y=2;\n}\n',
    ours: 'class A {\n    int x=1;\n  int y=2;\n}\n',
    theirs: 'class A {\n  int x=1;\n    int y=2;\n}\n',
  })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'FORMATTING_EQUIVALENT')
  assert.equal(result.text, 'class A {\n    int x=1;\n    int y=2;\n}\n')
})

test('both branches changing formatting on the same base line is a review', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { int x = 1; }\n',
    ours: 'class A {\n  int x = 1;\n}\n',
    theirs: 'class A { int x=1; }\n',
  })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'FORMATTING_EQUIVALENT')
  assert.equal(result.text, null)
  assert.match(result.explanation, /same section/)
})

test('a formatting-only branch plus one added declaration is an automatic merge', async () => {
  const result = await resolveMerge({
    language: 'java',
    base: 'class A { int x=1; }\n',
    ours: 'class A {\n  int x = 1;\n}\n',
    theirs: 'class A { int x=1; int y=2; }\n',
  })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'FORMATTING_PRESERVING_ADDITION')
  assert.equal(result.text, 'class A {\n  int x = 1;\n  int y = 2;\n}\n')
  assert.match(result.explanation, /branch 2 added field y/)
})

test('Java import reconciliation applies a three-way addition and removal', async () => {
  const base = JAVA_CLASS
  const ours = base.replace('import java.util.Set;',
    'import java.util.Set;\nimport java.time.Instant;')
  const theirs = base.replace('import java.util.Set;\n', '')
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.match(result.text, /import java\.time\.Instant;/)
  assert.doesNotMatch(result.text, /import java\.util\.Set;/)
  assert.match(result.text, /class A/)
  assert.equal((await parseDocument('java', result.text)).ok, true)
})

test('a change already present on branch 1 is resolved by keeping that branch', async () => {
  const base = JAVA_CLASS
  const theirs = base.replace('import java.util.Set;\n', '')
  const result = await resolveMerge({ language: 'java', base, ours: theirs, theirs: base })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.text, theirs)
})

test('a binding-name collision stops import reconciliation instead of guessing', async () => {
  const base = 'class A { }\n'
  const ours = 'import a.Foo;\nclass A { }\n'
  const theirs = 'import b.Foo;\nclass A { }\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'MANUAL')
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.equal(result.text, null)
  assert.match(result.explanation, /local name/)
})

test('a changed wildcard import needs name resolution and is never automatic', async () => {
  const base = 'import java.util.List;\nclass A { List<String> xs; }\n'
  const ours = 'import java.util.*;\nimport java.util.List;\nclass A { List<String> xs; }\n'
  const theirs = 'import java.util.List;\nimport java.time.Instant;\nclass A { List<String> xs; }\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.equal(result.text, null)
  assert.match(result.evidence.join('\n'), /wildcard imports changed/)
})

test('TypeScript import union is a suggestion because module evaluation order is observable', async () => {
  const base = "import {x} from './a';\nconst value = 1;\n"
  const ours = "import {x} from './a';\nimport {y} from './b';\nconst value = 1;\n"
  const theirs = "import {z} from './c';\nimport {x} from './a';\nconst value = 1;\n"
  const result = await resolveMerge({ language: 'typescript', base, ours, theirs })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.match(result.text, /from '\/b'|from '\.\/b'/)
  assert.match(result.text, /from '\.\/c'/)
  assert.equal((await parseDocument('typescript', result.text)).ok, true)
})

test('Python import union is a suggestion and keeps import aliases as parsed bindings', async () => {
  const base = 'import os as operating_system\nvalue = 1\n'
  const ours = 'import os as operating_system\nimport sys as system\nvalue = 1\n'
  const theirs = 'import os as operating_system\nimport json as json_module\nvalue = 1\n'
  const result = await resolveMerge({ language: 'python', base, ours, theirs })

  assert.equal(result.kind, 'SUGGESTION', result.explanation)
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.match(result.text, /import sys as system/)
  assert.match(result.text, /import json as json_module/)
  assert.equal((await parseDocument('python', result.text)).ok, true)
})

test('an import added where branch 1 has no import block is inserted at the grammar anchor', async () => {
  const base = 'class A {}\n'
  const ours = 'class A {}\n'
  const theirs = 'import java.util.List;\nclass A {}\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'AUTO')
  assert.equal(result.strategy, 'IMPORT_SET_RECONCILIATION')
  assert.equal(result.text, 'import java.util.List;\nclass A {}\n')
  assert.match(result.explanation, /first import block/)
})

test('documentation attaches to declarations and disjoint Javadoc changes merge', async () => {
  const base = 'class A {\n  int x;\n  int y;\n}\n'
  const ours = 'class A {\n  /** x docs */\n  int x;\n  int y;\n}\n'
  const theirs = 'class A {\n  int x;\n  /** y docs */\n  int y;\n}\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.match(result.text, /\/\*\* x docs \*\/\n  int x;/)
  assert.match(result.text, /\/\*\* y docs \*\/\n  int y;/)

  const parsed = await parseDocument('java', result.text)
  const byName = new Map(parsed.units.map((unit) => [unit.name, unit]))
  assert.equal(byName.get('x').docs[0].text, '/** x docs */')
  assert.equal(byName.get('y').docs[0].text, '/** y docs */')
})

test('a single-sided documentation change already on branch 1 is kept', async () => {
  const base = '/** old */\nclass A {}\n'
  const ours = '/** new */\nclass A {}\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs: base })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.text, ours)
})

test('a single-sided documentation deletion on branch 2 is applied on branch 1', async () => {
  const base = '/** old */\nclass A {}\n'
  const theirs = 'class A {}\n'
  const result = await resolveMerge({ language: 'java', base, ours: base, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.text, theirs)
})

test('different documentation edits on the same member are a review, not a merge', async () => {
  const base = '/** old */\nclass A {}\n'
  const ours = '/** branch one */\nclass A {}\n'
  const theirs = '/** branch two */\nclass A {}\n'
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'REVIEW')
  assert.equal(result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.equal(result.text, null)
  assert.match(result.explanation, /changed differently/)
})

test('documentation and import claims compose on branch 1 without overlap', async () => {
  const base = `import java.util.List;
class A {
  int x;
  int y;
}
`
  const ours = `import java.util.List;
import java.math.BigDecimal;
class A {
  /** x docs */
  int x;
  int y;
}
`
  const theirs = `import java.util.List;
import java.time.Instant;
class A {
  int x;
  /** y docs */
  int y;
}
`
  const result = await resolveMerge({ language: 'java', base, ours, theirs })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.match(result.strategy, /DOCUMENTATION_ATTACHMENT/)
  assert.match(result.strategy, /IMPORT_SET_RECONCILIATION/)
  assert.match(result.text, /import java\.math\.BigDecimal;/)
  assert.match(result.text, /import java\.time\.Instant;/)
  assert.match(result.text, /\/\*\* x docs \*\/\n  int x;/)
  assert.match(result.text, /\/\*\* y docs \*\/\n  int y;/)
})

test('parse errors and unhandled code changes refuse to produce a candidate', async () => {
  const parseFailure = await resolveMerge({
    language: 'java',
    base: 'class A {}',
    ours: 'class A { void broken( {',
    theirs: 'class A {}',
  })
  assert.equal(parseFailure.kind, 'UNSUPPORTED')
  assert.equal(parseFailure.strategy, 'PARSE_ERROR')
  assert.equal(parseFailure.text, null)

  const changed = await resolveMerge({
    language: 'java',
    base: 'class A { int x; int y; }',
    ours: 'class A { int x = 1; int y; }',
    theirs: 'class A { int x; int y = 2; }',
  })
  assert.equal(changed.kind, 'MANUAL')
  assert.equal(changed.strategy, 'NO_COMPILER_FREE_RULE')
  assert.equal(changed.text, null)
})
