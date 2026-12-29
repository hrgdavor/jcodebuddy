#!/usr/bin/env bun
/**
 * Prepare a private, outside-the-repository workspace and prompt for anonymizing one
 * merge conflict from a commit or from a file at that commit.
 *
 *   bun run merge-syntax/java/scripts/anonymize-conflict/prepare.js \
 *     --repo <git-repo> --commit <rev> [--file <repo-relative-path>] [--out <private-dir>]
 *
 * The original blobs are written only inside the private workspace. The helper never
 * edits the source repository, stages, commits, or sends anything to a network service.
 * The prompt itself tells the agent to export only its newly recreated neutral sample.
 */
import { spawnSync } from 'node:child_process'
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const promptPath = fileURLToPath(new URL('./prompt.md', import.meta.url))

export class PreparationError extends Error {
  constructor(message) {
    super(message)
    this.name = 'PreparationError'
  }
}

function git(repo, args, allowedStatuses = [0]) {
  const result = spawnSync('git', ['-C', repo, ...args], {
    encoding: 'utf8',
    maxBuffer: 64 * 1024 * 1024,
  })
  if (result.error) throw new PreparationError(`cannot run git: ${result.error.message}`)
  if (!allowedStatuses.includes(result.status)) {
    const detail = (result.stderr || result.stdout || '').trim().split(/\r?\n/).slice(-3).join(' ')
    throw new PreparationError(`git ${args[0]} failed (${result.status}): ${detail}`)
  }
  return result
}

function gitText(repo, args, allowedStatuses = [0]) {
  return git(repo, args, allowedStatuses).stdout.trim()
}

function normalizeRepoPath(repo, input) {
  if (typeof input !== 'string' || !input.trim()) throw new PreparationError('--file must be a non-empty repo-relative path')
  const slashed = input.trim().replace(/\\/g, '/')
  if (slashed.startsWith('/') || /^[A-Za-z]:/.test(slashed) || isAbsolute(slashed)) {
    throw new PreparationError('--file must be relative to the repository, not absolute')
  }
  if (slashed.split('/').includes('..')) throw new PreparationError('--file must not contain ..')
  return slashed.replace(/^\.\//, '')
}

function readBlob(repo, revision, file) {
  const result = git(repo, ['cat-file', '-p', `${revision}:${file}`], [0, 128])
  if (result.status !== 0) return null
  if (result.stdout.includes('\u0000')) {
    throw new PreparationError(`${file} at ${revision} is binary; this prompt workflow needs text source`)
  }
  return result.stdout
}

function discoverMarkerFiles(repo, commit) {
  const result = git(repo, ['grep', '-l', '-F', '<<<<<<< ', commit, '--'], [0, 1])
  if (result.status === 1 || !result.stdout.trim()) return []
  const prefix = `${commit}:`
  return result.stdout.split(/\r?\n/).filter(Boolean).map((line) =>
    line.startsWith(prefix) ? line.slice(prefix.length) : line)
}

function realOrNearest(path) {
  let current = resolve(path)
  const missing = []
  while (!existsSync(current)) {
    missing.unshift(basename(current))
    const parent = dirname(current)
    if (parent === current) break
    current = parent
  }
  return join(realpathSync(current), ...missing)
}

function pathInside(parent, child) {
  const rel = relative(parent, child)
  return rel === '' || (!rel.startsWith(`..${sep}`) && rel !== '..' && !isAbsolute(rel))
}

function timestampFor(date) {
  return date.toISOString().replace(/[-:]/g, '').replace(/\.\d+Z$/, 'Z')
}

function workspacePath({ repoRoot, outDir, commit, file, now }) {
  if (outDir) {
    const target = resolve(outDir)
    if (pathInside(realpathSync(repoRoot), realOrNearest(target))) {
      throw new PreparationError('--out must be outside the repository; the raw conflict may never be written inside it')
    }
    if (existsSync(target) && readdirSync(target).length) {
      throw new PreparationError(`--out is not empty: ${target}`)
    }
    mkdirSync(target, { recursive: true })
    return target
  }
  const root = join(tmpdir(), 'merge-java-anonymize')
  mkdirSync(root, { recursive: true })
  const stem = `${timestampFor(now)}-${commit.slice(0, 10)}-${basename(file).replace(/[^A-Za-z0-9._-]+/g, '_')}`
  return mkdtempSync(join(root, `${stem}-`))
}

/**
 * Materialize a private workspace for one commit/file conflict and its agent prompt.
 * Returns paths only; the raw sides live only in the returned (outside-repo) workspace.
 */
export function prepareAnonymizeWorkspace({
  repo = process.cwd(),
  commit,
  file,
  outDir,
  now = new Date(),
} = {}) {
  if (!commit || typeof commit !== 'string') throw new PreparationError('--commit is required')
  const repoRoot = realpathSync(gitText(repo, ['rev-parse', '--show-toplevel']))
  const fullCommit = gitText(repoRoot, ['rev-parse', '--verify', `${commit}^{commit}`])
  const parentLine = gitText(repoRoot, ['rev-list', '--parents', '-n', '1', fullCommit])
  const [listed, ...parents] = parentLine.split(/\s+/)
  if (listed !== fullCommit) throw new PreparationError('could not read the commit parentage')

  let filePath = file
  if (!filePath) {
    const candidates = discoverMarkerFiles(repoRoot, fullCommit)
    if (candidates.length === 1) filePath = candidates[0]
    else if (candidates.length > 1) {
      throw new PreparationError(`several files carry conflict markers in that commit; pass --file with one of:\n${candidates.join('\n')}`)
    } else {
      throw new PreparationError('no conflict-marked file found in that commit tree; pass --file (for a two-parent merge the parent side versions will be reconstructed)')
    }
  }
  filePath = normalizeRepoPath(repoRoot, filePath)
  const commitText = readBlob(repoRoot, fullCommit, filePath)
  if (commitText === null) throw new PreparationError(`${filePath} does not exist at ${fullCommit}`)
  const hasMarkers = /^<{7}(?: |\r?$)/m.test(commitText) && /^>{7}(?: |\r?$)/m.test(commitText)
  if (!hasMarkers && parents.length !== 2) {
    throw new PreparationError('no conflict markers and not a two-parent merge commit: cannot reconstruct a three-way conflict')
  }
  if (parents.length > 2) {
    throw new PreparationError('octopus merges are not supported by this prompt preparation step; choose the two relevant parents and use --file/blobs manually')
  }

  const sources = { conflicted: hasMarkers ? 'source/conflicted.txt' : null }
  let baseRevision = null
  let baseText = null
  let oursText = null
  let theirsText = null
  if (parents.length === 2) {
    const baseResult = git(repoRoot, ['merge-base', parents[0], parents[1]], [0, 1])
    baseRevision = baseResult.status === 0 ? baseResult.stdout.trim() : null
    baseText = baseRevision ? readBlob(repoRoot, baseRevision, filePath) : null
    oursText = readBlob(repoRoot, parents[0], filePath)
    theirsText = readBlob(repoRoot, parents[1], filePath)
    sources.base = baseText === null ? null : 'source/base.txt'
    sources.ours = oursText === null ? null : 'source/ours.txt'
    sources.theirs = theirsText === null ? null : 'source/theirs.txt'
  }
  if (hasMarkers) sources.conflicted = 'source/conflicted.txt'
  sources.resultAtCommit = 'source/result-at-commit.txt'

  const workspace = workspacePath({ repoRoot, outDir, commit: fullCommit, file: filePath, now })
  const sourceDir = join(workspace, 'source')
  const exportDir = join(workspace, 'export')
  mkdirSync(sourceDir, { recursive: true })
  mkdirSync(exportDir, { recursive: true })
  writeFileSync(join(workspace, '.gitignore'), '*\n', 'utf8')
  if (hasMarkers) writeFileSync(join(sourceDir, 'conflicted.txt'), commitText, 'utf8')
  writeFileSync(join(sourceDir, 'result-at-commit.txt'), commitText, 'utf8')
  if (baseText !== null) writeFileSync(join(sourceDir, 'base.txt'), baseText, 'utf8')
  if (oursText !== null) writeFileSync(join(sourceDir, 'ours.txt'), oursText, 'utf8')
  if (theirsText !== null) writeFileSync(join(sourceDir, 'theirs.txt'), theirsText, 'utf8')

  const mode = hasMarkers ? 'conflict-markers' : 'merge-parents'
  const facts = {
    schemaVersion: 1,
    privacy: 'PRIVATE: contains original source or source-derived metadata; do not commit or share',
    createdAt: now.toISOString(),
    repoRoot,
    commit: fullCommit,
    file: filePath,
    parents,
    baseRevision,
    mode,
    sources,
  }
  writeFileSync(join(workspace, 'run.json'), JSON.stringify(facts, null, 2) + '\n', 'utf8')
  const template = readFileSync(promptPath, 'utf8')
  const prompt = template
    .replaceAll('{{REPO}}', repoRoot)
    .replaceAll('{{COMMIT}}', fullCommit)
    .replaceAll('{{FILE}}', filePath)
    .replaceAll('{{MODE}}', mode)
    .replaceAll('{{WORKSPACE}}', workspace)
    .replaceAll('{{EXPORT_DIR}}', exportDir)
  if (/\{\{[A-Z_]+\}\}/.test(prompt)) throw new PreparationError('the prompt template has an unresolved placeholder')
  writeFileSync(join(workspace, 'PROMPT.md'), prompt, 'utf8')
  return {
    workspace,
    promptPath: join(workspace, 'PROMPT.md'),
    exportDir,
    mode,
    file: filePath,
    commit: fullCommit,
    sources,
    baseRevision,
  }
}

function parseArgs(args) {
  const options = {}
  const names = new Set(['--repo', '--commit', '--file', '--out'])
  for (let index = 0; index < args.length; index++) {
    const arg = args[index]
    if (arg === '--help' || arg === '-h') return { help: true }
    const equals = arg.indexOf('=')
    const key = equals >= 0 ? arg.slice(0, equals) : arg
    if (!names.has(key)) throw new PreparationError(`unknown argument: ${arg}`)
    const value = equals >= 0 ? arg.slice(equals + 1) : args[++index]
    if (value === undefined) throw new PreparationError(`${key} needs a value`)
    options[key.slice(2)] = value
  }
  return options
}

const USAGE = 'usage: bun run merge-syntax/java/scripts/anonymize-conflict/prepare.js '
  + '--repo <git-repo> --commit <rev> [--file <repo-relative-path>] [--out <private-dir>]\n'
  + '\n'
  + 'Creates a private outside-repo workspace with source snapshots and PROMPT.md.\n'
  + 'The prompt tells a local coding agent to export only a freshly recreated neutral example.'

if (import.meta.main) {
  try {
    const args = parseArgs(process.argv.slice(2))
    if (args.help) {
      console.log(USAGE)
      process.exit(0)
    }
    const result = prepareAnonymizeWorkspace(args)
    console.log(`private workspace: ${result.workspace}`)
    console.log(`prompt:            ${result.promptPath}`)
    console.log(`source mode:       ${result.mode}`)
    console.log(`export root:       ${result.exportDir}`)
    console.log('Open a local coding agent with PROMPT.md and this private workspace. Do not commit the workspace.')
  } catch (error) {
    console.error(error instanceof PreparationError ? error.message : error.stack ?? String(error))
    console.error(USAGE)
    process.exit(1)
  }
}
