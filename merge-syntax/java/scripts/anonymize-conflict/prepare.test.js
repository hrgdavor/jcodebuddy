#!/usr/bin/env bun
import { afterAll, test } from 'bun:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { existsSync, mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

import { PreparationError, prepareAnonymizeWorkspace } from './prepare.js'

const roots = []

function makeRoot() {
  const root = mkdtempSync(join(tmpdir(), 'anonymize-conflict-test-'))
  roots.push(root)
  return root
}

function git(cwd, args, allowed = [0]) {
  const result = spawnSync('git', ['-C', cwd, ...args], { encoding: 'utf8' })
  if (result.error) throw result.error
  if (!allowed.includes(result.status)) {
    throw new Error(`git ${args.join(' ')} failed: ${result.stderr}`)
  }
  return result.stdout
}

function initRepo() {
  const repo = join(makeRoot(), 'repo')
  mkdirSync(repo)
  git(repo, ['init', '-q', '-b', 'main'])
  git(repo, ['config', 'user.email', 'test@example.invalid'])
  git(repo, ['config', 'user.name', 'test'])
  git(repo, ['config', 'core.autocrlf', 'false'])
  return repo
}

function commitFile(repo, relative, text, message) {
  const path = join(repo, relative)
  mkdirSync(join(path, '..'), { recursive: true })
  writeFileSync(path, text, 'utf8')
  git(repo, ['add', relative])
  git(repo, ['commit', '-q', '-m', message])
  return git(repo, ['rev-parse', 'HEAD']).trim()
}

afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true })
})

test('a commit carrying conflict markers prepares private sources, mode, and prompt', () => {
  const repo = initRepo()
  const file = 'src/PrivateOrder.java'
  const marked = [
    'class PrivateOrder {',
    '<<<<<<< HEAD',
    '  int privateTotal = 1;',
    '=======',
    '  int privateTotal = 2;',
    '>>>>>>> feature/private-client',
    '}',
    '',
  ].join('\n')
  commitFile(repo, file, 'class PrivateOrder {}\n', 'base')
  commitFile(repo, file, marked, 'private conflict snapshot')

  const prepared = prepareAnonymizeWorkspace({ repo, commit: 'HEAD' })

  assert.equal(prepared.mode, 'conflict-markers')
  assert.equal(prepared.file, file)
  assert.equal(existsSync(prepared.promptPath), true)
  assert.equal(existsSync(join(prepared.workspace, '.gitignore')), true)
  assert.equal(readFileSync(join(prepared.workspace, '.gitignore'), 'utf8'), '*\n')
  assert.equal(readFileSync(join(prepared.workspace, 'source', 'conflicted.txt'), 'utf8'), marked)
  assert.equal(readFileSync(join(prepared.workspace, 'source', 'result-at-commit.txt'), 'utf8'), marked)
  assert.equal(existsSync(join(prepared.workspace, 'source', 'ours.txt')), false)
  const facts = JSON.parse(readFileSync(join(prepared.workspace, 'run.json'), 'utf8'))
  assert.equal(facts.privacy.includes('PRIVATE'), true)
  assert.equal(facts.mode, 'conflict-markers')
  assert.equal(facts.parents.length, 1)

  const prompt = readFileSync(prepared.promptPath, 'utf8')
  assert.equal(/\{\{[A-Z_]+\}\}/.test(prompt), false)
  assert.match(prompt, /Hard confidentiality rules/)
  assert.match(prompt, /Recreate, do not copy/)
  assert.match(prompt, /conflict-markers/)
  assert.match(prompt, new RegExp(prepared.workspace.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')))
})

test('a two-parent merge commit reconstructs base/ours/theirs without markers', () => {
  const repo = initRepo()
  const file = 'src/Order.java'
  const base = 'class Order {\n  int value = 0;\n}\n'
  commitFile(repo, file, base, 'base')
  git(repo, ['checkout', '-q', '-b', 'side'])
  commitFile(repo, file, 'class Order {\n  int value = 1;\n}\n', 'side change')
  git(repo, ['checkout', '-q', 'main'])
  commitFile(repo, file, 'class Order {\n  int value = 2;\n}\n', 'main change')
  const merge = spawnSync('git', ['-C', repo, 'merge', 'side'], { encoding: 'utf8' })
  assert.notEqual(merge.status, 0, 'the fixture must actually conflict')
  writeFileSync(join(repo, file), 'class Order {\n  int value = 3;\n}\n', 'utf8')
  git(repo, ['add', file])
  git(repo, ['commit', '-q', '-m', 'resolved merge'])

  const prepared = prepareAnonymizeWorkspace({ repo, commit: 'HEAD', file })

  assert.equal(prepared.mode, 'merge-parents')
  assert.equal(prepared.sources.conflicted, null)
  assert.equal(readFileSync(join(prepared.workspace, 'source', 'base.txt'), 'utf8'), base)
  assert.match(readFileSync(join(prepared.workspace, 'source', 'ours.txt'), 'utf8'), /value = 2/)
  assert.match(readFileSync(join(prepared.workspace, 'source', 'theirs.txt'), 'utf8'), /value = 1/)
  assert.match(readFileSync(join(prepared.workspace, 'source', 'result-at-commit.txt'), 'utf8'), /value = 3/)
  assert.equal(existsSync(join(prepared.workspace, 'source', 'conflicted.txt')), false)
  assert.equal(JSON.parse(readFileSync(join(prepared.workspace, 'run.json'), 'utf8')).baseRevision.length > 0, true)
})

test('the private output directory must be outside the source repository', () => {
  const repo = initRepo()
  commitFile(repo, 'a.txt', 'one\n', 'base')
  commitFile(repo, 'a.txt', '<<<<<<< HEAD\none\n=======\ntwo\n>>>>>>> side\n', 'conflicted snapshot')
  assert.throws(() => prepareAnonymizeWorkspace({
    repo,
    commit: 'HEAD',
    file: 'a.txt',
    outDir: join(repo, 'leak'),
  }), (error) => error instanceof PreparationError && /outside the repository/.test(error.message))
  assert.equal(existsSync(join(repo, 'leak')), false)
})

test('the prompt template names the confidentiality boundary and neutral export contract', () => {
  const template = readFileSync(new URL('./prompt.md', import.meta.url), 'utf8')
  assert.match(template, /Only files under `\{\{EXPORT_DIR\}\}` may leave the workspace/)
  assert.match(template, /Do not use web search/)
  assert.match(template, /candidate\.json/)
  assert.match(template, /base\/<GenericName>\.<ext>\.txt/)
})
