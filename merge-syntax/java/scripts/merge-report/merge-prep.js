#!/usr/bin/env bun
/**
 * merge-prep.js — the mechanical move-preparation pass for a real repository: gate on the state
 * the undo leaves, prepare the declared moves, one command.
 *
 *   bun run merge-syntax/java/scripts/merge-report/merge-prep.js <repoRoot> --theirs <ref> [options]
 *
 * The flow this exists for: a merge turned out to be problematic because one branch MOVED content
 * (methods, fields, whole files) while the other kept it, so the conflicts are removal-vs-keep
 * blocks the module cannot solve on its own. The mechanical recovery is:
 *
 *   1. the human undoes the merge (`git merge --abort`): automatic undo was removed by decision on
 *      2027-01-01, because the undo is the reviewer's step and a tool that performs it hides the
 *      state question instead of asking it. This wrapper gates on the state that step leaves:
 *      no merge in progress, and a clean working tree;
 *   2. run the preparation pass: the human-authored move map at `<repoRoot>/.jcodebuddy/merge-moves.json`
 *      is read, `MovePreparer` places the other side's change in the moved content on the three trees,
 *      and the manifest lands at `<repoRoot>/.jcodebuddy/merge-prep.json`;
 *   3. re-run the merge; the kickoff now stamps the prepared entries onto the blocks they explain,
 *      and the review page offers the prepared removals for acceptance.
 *
 * Options:
 *   --theirs <ref>   the ref being merged in (required: after an undo, git no longer remembers it)
 *   --ours <ref>     our side (default: HEAD)
 *   --help           this text
 *
 * Exit status: MovePrepTool's own (0 prepared or nothing to prepare - a map entry the trees
 * contradict is data, not a failure; 1 a repository failure; 2 the script refused the run: its own
 * misuse, or the state gate saying a merge is in progress or the tree is not clean). A repository
 * without the move map prepares nothing and says so, because the map is the human's declaration.
 */
import { existsSync, readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { delimiter, envWith, repoRoot, resolveJdk25, resolveMaven, run } from '../../../../scripts/lib/toolchain.js'
import { moduleClasspath } from './classpath.js'

const here = dirname(fileURLToPath(import.meta.url))
const mergeJavaRoot = resolve(here, '../..')
const root = repoRoot()

const args = process.argv.slice(2)
if (args.includes('--help') || args.includes('-h') || args.length === 0) {
  // The doc block is the usage text: drop the shebang and the block comment's own decoration.
  console.log(
    readFileSync(fileURLToPath(import.meta.url), 'utf8')
      .split('*/')[0]
      .replace(/^#![^\n]*\n/, '')
      .split('\n')
      .map((line) => line.replace(/^\s*\/?\*+\/?\s?/, ''))
      .join('\n')
      .trim(),
  )
  process.exit(args.length === 0 ? 2 : 0)
}

const valueOf = (flag, fallback = null) => {
  const index = args.indexOf(flag)
  return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback
}
const positional = args.filter((arg, i) => !arg.startsWith('--') && !(i > 0 && args[i - 1].startsWith('--')))
const target = positional[0]
if (!target) {
  console.error('usage: merge-prep.js <repoRoot> --theirs <ref> [--ours <ref>]')
  process.exit(2)
}
const repoRootDir = resolve(target)
const theirs = valueOf('--theirs')
if (!theirs) {
  console.error('merge-prep.js: --theirs <ref> is required: after an undo, git no longer remembers what was being merged')
  process.exit(2)
}
const ours = valueOf('--ours', 'HEAD')

// 1. The state gate. Preparation reads the refs, but the flow it serves starts from the tree the
// next merge begins with: no merge in progress, no half-applied resolution. The undo is the
// human's step, so a merge in progress or a dirty tree is complained about with the facts rather
// than papered over - a preparation run against state nobody meant to prepare from is worse than
// none. The map and the manifest are this tool's own untracked files: they are not dirt.
if (existsSync(join(repoRootDir, '.git', 'MERGE_HEAD'))) {
  console.error('[merge-prep] a merge is in progress: undo it first (git merge --abort), '
    + 'then run this again')
  process.exit(2)
}
const status = run('git', ['status', '--porcelain'], { cwd: repoRootDir, stdio: 'pipe' })
if ((status.status ?? 1) !== 0) {
  console.error(`[merge-prep] git status failed (exit ${status.status ?? 1}): `
    + `${(status.stderr || status.stdout || '').trim()}`)
  process.exit(status.status ?? 1)
}
const entries = (status.stdout ?? '')
  .split('\n')
  .map((line) => line.trimEnd())
  .filter((line) => line.trim())
  .filter((line) => !line.slice(3).replace(/\/+$/, '').startsWith('.jcodebuddy'))
if (entries.length) {
  console.error(`[merge-prep] the working tree is not clean (${entries.length} entries): `
    + 'undo, commit or stash first. First entries:')
  for (const entry of entries.slice(0, 10)) {
    console.error(`  ${entry}`)
  }
  process.exit(2)
}

// 2. The move map is the human's declaration: its absence is a fact, not a failure.
const moveMap = join(repoRootDir, '.jcodebuddy', 'merge-moves.json')
if (!existsSync(moveMap)) {
  console.log(`[merge-prep] no move map at ${moveMap}: nothing to prepare`)
  console.log('[merge-prep] declare the moves there (kind member/file, name, from, to) and run this again')
  process.exit(0)
}

// 3. The pass itself: compile the module (the classes must be the current source), then MovePrepTool.
const jdk = resolveJdk25()
const maven = resolveMaven()
const env = envWith(jdk)

const compiled = run(maven.command, ['-o', '-q', '-f', join(mergeJavaRoot, 'pom.xml'), 'compile'],
  { env, cwd: root, stdio: 'pipe' })
if ((compiled.status ?? 1) !== 0) {
  console.error(`[merge-prep] the module does not compile (exit ${compiled.status ?? 1})`)
  console.error(compiled.stderr || compiled.stdout || '')
  process.exit(compiled.status ?? 1)
}

const resolvedClasspath = moduleClasspath({
  moduleRoot: mergeJavaRoot, scratchDir: join(root, '.tmp', 'merge-review'), maven, env, cwd: root,
})
console.log(`[merge-prep] module classpath ${resolvedClasspath.fromCache ? 'from cache' : 'resolved'} (keyed by the POM)`)
const runClasspath = [
  join(mergeJavaRoot, 'target', 'classes'),
  resolvedClasspath.entries,
].filter(Boolean).join(delimiter)

console.log(`[merge-prep] preparing moves in ${repoRootDir}: ours=${ours}, theirs=${theirs}`)
const prep = run(jdk.java, [
  '-cp', runClasspath,
  'com.codebuddy.merge.MovePrepTool', repoRootDir, ours, theirs,
], { env, cwd: root })
const prepStatus = prep.status ?? 1

if (prepStatus === 0) {
  console.log('')
  console.log('  next: re-run the merge, then review with:')
  console.log(`    bun run merge-syntax/java/scripts/merge-report/app.js`)
  console.log('  the prepared removals appear on the page for acceptance; nothing is applied silently.')
}
process.exit(prepStatus)
