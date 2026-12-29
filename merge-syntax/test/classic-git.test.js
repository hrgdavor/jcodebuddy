#!/usr/bin/env bun
/**
 * The classic-git motivation family (examples/cases.js classicGitExamples): the merges where
 * classic git's textual three-way merge fails. This test pins BOTH halves of the contrast — that
 * `git merge-file` on the very inputs leaves conflict markers (the measured failure), and that
 * resolveMerge produces the catalog's expected union (the reason the code exists). Neither half
 * is hand-written: the git side is run, the resolver side is the catalog's contract.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { EXAMPLES } from '../examples/cases.js'
import { resolveMerge } from '../src/index.js'

const classic = EXAMPLES.filter((example) => example.family === 'classicGit')
const dir = join(process.cwd(), '.tmp', 'classic-git-test')

const gitAvailable = (() => {
  try {
    return Bun.spawnSync(['git', '--version'], { stdio: ['ignore', 'pipe', 'ignore'] }).exitCode === 0
  } catch {
    return false
  }
})()

/** Run the real textual three-way merge on one example's inputs and return git's output. */
function gitMerge(example) {
  mkdirSync(dir, { recursive: true })
  try {
    writeFileSync(join(dir, 'ours'), example.ours)
    writeFileSync(join(dir, 'base'), example.base)
    writeFileSync(join(dir, 'theirs'), example.theirs)
    const run = Bun.spawnSync(
      ['git', 'merge-file', '-p', join(dir, 'ours'), join(dir, 'base'), join(dir, 'theirs')],
      { stdio: ['ignore', 'pipe', 'pipe'] },
    )
    return { exitCode: run.exitCode, text: run.stdout.toString() }
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
}

test('the catalog carries the classic-git motivation family', () => {
  assert.ok(classic.length >= 3, 'the family exists with its union contrasts')
  for (const example of classic) {
    assert.ok(example.gitNote, `${example.id} explains why git fails here`)
  }
})

test('classic git leaves conflict markers on every classic-git fixture', () => {
  if (!gitAvailable) {
    console.log('[classic-git] skipped: git is not on PATH')
    return
  }
  for (const example of classic) {
    const git = gitMerge(example)
    assert.ok(git.exitCode > 0, `${example.id}: git merge-file must conflict (exit ${git.exitCode})`)
    assert.match(git.text, /^<{7}/m, `${example.id}: git output carries an ours marker`)
    assert.match(git.text, /^={7}\s*$/m, `${example.id}: git output carries the separator`)
    assert.match(git.text, /^>{7}/m, `${example.id}: git output carries a theirs marker`)
  }
})

test('the resolver unions where classic git fails', async () => {
  for (const example of classic) {
    const result = await resolveMerge({
      language: example.language,
      base: example.base,
      ours: example.ours,
      theirs: example.theirs,
    })
    assert.equal(result.kind, example.expectedKind, example.id)
    assert.equal(result.strategy, example.expectedStrategy, example.id)
    if (example.expectedText !== undefined) assert.equal(result.text, example.expectedText, example.id)
  }
})