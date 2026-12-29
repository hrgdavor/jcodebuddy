#!/usr/bin/env bun
/**
 * The gallery's core claim, pinned: every scenario's demo'd fixture IS a genuine git failure.
 * Classic `git merge-file` stops with markers on the same three inputs the resolver demos, so no
 * card manufactures a failure on a separate companion fixture. The scenarios that once leaned on a
 * companion were reshaped onto shapes where git genuinely fails on the demo'd code, and the
 * companion crutch is gone.
 *
 * The build measures every fixture with real `git merge-file` (that is how each snapshot entry's
 * gitMerge is produced); these tests read those measurements and pin that every fixture conflicts
 * on its own, so the claim cannot rot back into a silent clean merge or a fake companion failure.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { EXAMPLES } from '../examples/cases.js'

test('the catalog carries no companion crutches', () => {
  const carrying = EXAMPLES.filter((example) => example.gitCompanion).length
  assert.equal(carrying, 0, 'every fixture fails git on its own; no companion fixture is needed')
})

test('every fixture\'s own git merge conflicts, as measured at build', async () => {
  const snapshot = await Bun.file(new URL('../docs/site/examples.json', import.meta.url)).json()
  const gitById = new Map(snapshot.examples.map((entry) => [entry.id, entry.gitMerge]))
  for (const example of EXAMPLES) {
    const git = gitById.get(example.id)
    assert.ok(git, `${example.id}: the build measured a git merge for it`)
    assert.ok(git.conflicted, `${example.id}: the demo'd fixture itself must conflict under git`)
    assert.ok(git.exitCode > 0, `${example.id}: git exits non-zero on the demo'd fixture`)
  }
})

test('no mcc ships without a measured git failure', async () => {
  // The general guarantee across the built snapshot: every scenario shows SOME git failure - a
  // conflicted fixture, or (for a scenario whose shape git would merge) a clean merge that differs
  // from the resolver, the silent wrong merge classic git cannot see.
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