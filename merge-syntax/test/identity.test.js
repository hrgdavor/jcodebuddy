#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { planFileIdentities, resolveIdentityMerge, suggestIdentityCandidates } from '../src/index.js'

const OLD_PATH = 'src/acme/Order.java'
const NEW_PATH = 'src/domain/Order.java'
const BASE = 'class Order {\n  int x;\n  int y;\n}\n'
const OURS = 'class Order {\n  /** x docs */\n  int x;\n  int y;\n}\n'
const THEIRS = 'class Order {\n  int x;\n  /** y docs */\n  int y;\n}\n'

function renameInput() {
  return {
    manifest: {
      schemaVersion: 1,
      artifacts: [{
        id: 'order',
        declared: true,
        sides: {
          base: { path: OLD_PATH, language: 'java' },
          ours: { path: NEW_PATH, language: 'java' },
          theirs: { path: OLD_PATH, language: 'java' },
        },
        target: { path: NEW_PATH, language: 'java' },
      }],
    },
    snapshots: {
      base: [{ path: OLD_PATH, language: 'java', text: BASE }],
      ours: [{ path: NEW_PATH, language: 'java', text: OURS }],
      theirs: [{ path: OLD_PATH, language: 'java', text: THEIRS }],
    },
  }
}

test('a declared rename feeds the renamed triple to resolveMerge', async () => {
  const result = await resolveIdentityMerge(renameInput())

  assert.equal(result.ok, true)
  assert.equal(result.artifacts.length, 1)
  const [artifact] = result.artifacts
  assert.equal(artifact.identity.id, 'order')
  assert.deepEqual(artifact.identity.evidence, ['IDENTITY_DECLARED'])
  assert.equal(artifact.identity.target.path, NEW_PATH)
  assert.equal(artifact.result.kind, 'AUTO')
  assert.equal(artifact.result.strategy, 'DOCUMENTATION_ATTACHMENT')
  assert.match(artifact.result.text, /\/\*\* x docs \*\//)
  assert.match(artifact.result.text, /\/\*\* y docs \*\//)
  assert.deepEqual(artifact.pathActions, [
    { action: 'write', path: NEW_PATH },
    { action: 'delete', path: OLD_PATH },
  ])
  assert.deepEqual(result.unresolved, { base: [], ours: [], theirs: [] })
})

test('the planner reports unclaimed snapshot files instead of silently absorbing them', () => {
  const input = renameInput()
  input.snapshots.ours.push({ path: 'src/unrelated/Other.java', language: 'java', text: 'class Other {}\n' })
  const plan = planFileIdentities(input)

  assert.equal(plan.ok, true)
  assert.deepEqual(plan.unresolved.ours, ['src/unrelated/Other.java'])
  assert.equal(plan.artifacts[0].versions.ours.path, NEW_PATH)
})

test('invalid identity manifests are named diagnostics and are never resolved', async () => {
  const input = renameInput()
  input.manifest.artifacts[0].sides.ours.path = '../outside.java'
  const result = await resolveIdentityMerge(input)

  assert.equal(result.ok, false)
  assert.ok(result.diagnostics.some((entry) => entry.code === 'INVALID_PATH'))
  assert.equal(result.artifacts.length, 0)
})

test('duplicate identities, targets and side paths are rejected by the planner', () => {
  const input = renameInput()
  input.manifest.artifacts.push({
    ...input.manifest.artifacts[0],
    sides: {
      base: { path: OLD_PATH, language: 'java' },
      ours: { path: NEW_PATH, language: 'java' },
      theirs: { path: OLD_PATH, language: 'java' },
    },
  })
  const plan = planFileIdentities(input)

  assert.equal(plan.ok, false)
  const codes = plan.diagnostics.map((entry) => entry.code)
  assert.ok(codes.includes('DUPLICATE_ID'))
  assert.ok(codes.includes('DUPLICATE_TARGET'))
  assert.ok(codes.includes('DUPLICATE_SIDE_PATH'))
})

test('a declared cross-language conversion is REVIEW, not a same-language merge', async () => {
  const input = renameInput()
  input.manifest.artifacts[0].sides.ours.language = 'javascript'
  input.manifest.artifacts[0].target.language = 'javascript'
  input.snapshots.ours[0].language = 'javascript'
  const result = await resolveIdentityMerge(input)

  assert.equal(result.ok, true)
  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'REVIEW')
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION')
  assert.equal(artifact.result.text, null)
  assert.deepEqual(artifact.pathActions, [])
})

function conversionInput(bridge, versions) {
  const texts = versions ?? {
    base: 'class A {\n  x = 1;\n  y = 2;\n}\n',
    ours: 'class A {\n  /** x docs */\n  x = 1;\n  y = 2;\n}\n',
    theirs: 'class A {\n  x = 1;\n  /** y docs */\n  y = 2;\n}\n',
  }
  return {
    manifest: {
      schemaVersion: 1,
      artifacts: [{
        id: 'a',
        ...(bridge ? { conversionBridge: bridge } : {}),
        sides: {
          base: { path: 'src/A.js', language: 'javascript' },
          ours: { path: 'src/A.ts', language: 'typescript' },
          theirs: { path: 'src/A.js', language: 'javascript' },
        },
        target: { path: 'src/A.ts', language: 'typescript' },
      }],
    },
    snapshots: {
      base: [{ path: 'src/A.js', language: 'javascript', text: texts.base }],
      ours: [{ path: 'src/A.ts', language: 'typescript', text: texts.ours }],
      theirs: [{ path: 'src/A.js', language: 'javascript', text: texts.theirs }],
    },
  }
}

test('the explicit JS-to-TS documentation bridge merges docs and records its id', async () => {
  const result = await resolveIdentityMerge(
    conversionInput('javascript-to-typescript-docs-v1'))

  assert.equal(result.ok, true)
  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'SUGGESTION', artifact.result.explanation)
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE')
  assert.equal(artifact.result.text, [
    'class A {',
    '  /** x docs */',
    '  x = 1;',
    '  /** y docs */',
    '  y = 2;',
    '}',
    '',
  ].join('\n'))
  assert.deepEqual(artifact.result.bridge, {
    id: 'javascript-to-typescript-docs-v1',
    from: 'javascript',
    to: 'typescript',
    capability: 'documentation',
  })
  assert.deepEqual(artifact.pathActions, [
    { action: 'write', path: 'src/A.ts' },
    { action: 'delete', path: 'src/A.js' },
  ])
})

test('the JS-to-TS bridge is opt-in and absent means REVIEW conversion', async () => {
  const result = await resolveIdentityMerge(conversionInput(null))

  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'REVIEW')
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION')
  assert.equal(artifact.result.text, null)
  assert.deepEqual(artifact.pathActions, [])
})

test('the documentation bridge refuses a code change outside owned docs', async () => {
  const result = await resolveIdentityMerge(conversionInput('javascript-to-typescript-docs-v1', {
    base: 'class A {\n  x = 1;\n}\n',
    ours: 'class A {\n  /** x docs */\n  x = 10;\n}\n',
    theirs: 'class A {\n  x = 1;\n}\n',
  }))

  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'REVIEW')
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION')
  assert.equal(artifact.result.text, null)
  assert.match(artifact.result.explanation, /text outside the owned documentation ranges differs/)
  assert.equal(artifact.result.bridge.id, 'javascript-to-typescript-docs-v1')
  assert.deepEqual(artifact.pathActions, [])
})

test('the documentation bridge returns REVIEW for conflicting docs on one declaration', async () => {
  const result = await resolveIdentityMerge(conversionInput('javascript-to-typescript-docs-v1', {
    base: 'class A {\n  x = 1;\n}\n',
    ours: 'class A {\n  /** ours docs */\n  x = 1;\n}\n',
    theirs: 'class A {\n  /** theirs docs */\n  x = 1;\n}\n',
  }))

  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'REVIEW')
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE')
  assert.equal(artifact.result.text, null)
  assert.equal(artifact.result.bridge.id, 'javascript-to-typescript-docs-v1')
})

test('an unknown explicit bridge remains REVIEW and says it is not registered', async () => {
  const result = await resolveIdentityMerge(conversionInput('no-such-bridge'))

  const [artifact] = result.artifacts
  assert.equal(artifact.result.kind, 'REVIEW')
  assert.equal(artifact.result.strategy, 'LANGUAGE_CONVERSION')
  assert.match(artifact.result.explanation, /not registered/)
})

test('exact same-language content can suggest a single identity candidate', () => {
  const result = suggestIdentityCandidates({
    manifest: { schemaVersion: 1, artifacts: [] },
    snapshots: {
      base: [{ path: OLD_PATH, language: 'java', text: BASE }],
      ours: [{ path: NEW_PATH, language: 'java', text: BASE.replace(/\n/g, '\r\n') }],
      theirs: [{ path: OLD_PATH, language: 'java', text: THEIRS }],
    },
  })

  assert.equal(result.ok, true)
  assert.equal(result.suggestions.length, 1)
  const [suggestion] = result.suggestions
  assert.deepEqual(suggestion.evidence, ['IDENTITY_EXACT'])
  assert.deepEqual(suggestion.sides.ours, { path: NEW_PATH, language: 'java' })
  assert.equal(suggestion.sides.theirs.path, OLD_PATH)
  assert.equal(suggestion.target.path, NEW_PATH)
})

test('two exact-content destinations are ambiguous and produce no identity suggestion', () => {
  const result = suggestIdentityCandidates({
    manifest: { schemaVersion: 1, artifacts: [] },
    snapshots: {
      base: [{ path: OLD_PATH, language: 'java', text: BASE }],
      ours: [
        { path: NEW_PATH, language: 'java', text: BASE },
        { path: 'src/domain/Copy.java', language: 'java', text: BASE },
      ],
      theirs: [{ path: OLD_PATH, language: 'java', text: THEIRS }],
    },
  })

  assert.equal(result.ok, true)
  assert.equal(result.suggestions.length, 0)
  assert.equal(result.ambiguous.length, 1)
  assert.equal(result.ambiguous[0].candidates.length, 2)
})
