#!/usr/bin/env bun
/**
 * The git-failure companion fixtures: for the scenarios whose catalog fixture classic git merges
 * cleanly AND correctly, the tree carries a companion — the same merge shape with BOTH branches on
 * the same region — so every mcc still shows a genuine git failure. This test pins both halves per
 * scenario: the companion really conflicts under `git merge-file`, and the resolver's verdict on it
 * really is the pinned expectation. It also pins the gallery's core claim: no scenario ships
 * without SOME measured git failure.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { EXAMPLES, mergeScenarioKey } from '../examples/cases.js'
import { resolveMerge } from '../src/index.js'

const withCompanion = EXAMPLES.filter((example) => example.gitCompanion)
const companionScenarios = [...new Set(withCompanion.map(mergeScenarioKey))]

test('every git-failure companion genuinely conflicts under git merge-file', async () => {
  const dir = join(process.cwd(), '.tmp', 'git-companions-test')
  mkdirSync(dir, { recursive: true })
  try {
    for (const scenario of companionScenarios) {
      const companion = withCompanion.find((example) => mergeScenarioKey(example) === scenario).gitCompanion
      writeFileSync(join(dir, 'ours'), companion.ours)
      writeFileSync(join(dir, 'base'), companion.base)
      writeFileSync(join(dir, 'theirs'), companion.theirs)
      const run = Bun.spawnSync(['git', 'merge-file', '-p', join(dir, 'ours'), join(dir, 'base'), join(dir, 'theirs')],
        { stdio: ['ignore', 'pipe', 'ignore'] })
      assert.ok(run.exitCode > 0, `${scenario}: the companion must conflict under classic git`)
      assert.ok(run.stdout.toString().includes('<<<<<<<'), `${scenario}: markers present`)
      const result = await resolveMerge({
        language: companion.language, base: companion.base, ours: companion.ours, theirs: companion.theirs,
      })
      assert.equal(result.kind, companion.expectedKind, scenario)
      assert.equal(result.strategy, companion.expectedStrategy, scenario)
      if (companion.expectedText !== undefined) assert.equal(result.text, companion.expectedText, scenario)
    }
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('no mcc ships without a measured git failure', async () => {
  // The gallery's claim, measured across the built snapshot: every scenario shows SOME git
  // failure — a conflicted catalog fixture, a clean merge that differs from the resolver (the
  // silent wrong merge), or a companion fixture that conflicts.
  const snapshot = await Bun.file(new URL('../docs/site/examples.json', import.meta.url)).json()
  const gitById = new Map(snapshot.examples.map((entry) => [entry.id, entry.gitMerge]))
  const byCode = new Map()
  for (const example of EXAMPLES) {
    if (!byCode.has(example.code)) byCode.set(example.code, [])
    byCode.get(example.code).push(example)
  }
  for (const [code, variants] of byCode) {
    const failure = variants.some((example) => {
      const git = gitById.get(example.id)
      return git?.conflicted
        || (!git?.matchesExpected && example.expectedText !== undefined)
        || example.gitCompanion !== undefined
    })
    assert.ok(failure, `${code}: no measured git failure on any of its variants`)
  }
})