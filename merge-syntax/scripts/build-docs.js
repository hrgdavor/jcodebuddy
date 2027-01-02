#!/usr/bin/env bun
/**
 * Build the generated resolver-example gallery.
 *
 * Every card calls the real resolveMerge. The catalog's expected outcome is checked
 * here as well as by tests, so publishing docs cannot silently publish a changed result.
 */
import { mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

import { EXAMPLES, liveFilePathFor } from '../examples/cases.js'
import { parseDocument, resolveMerge } from '../src/index.js'
import { missingLanguageIcons, renderDocsPage } from '../src/docs.js'
import { buildLiveReport } from './live-report.js'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const repoRoot = resolve(root, '..')
const outDir = join(root, 'docs', 'site')
const htmlPath = join(outDir, 'index.html')
const dataPath = join(outDir, 'examples.json')
const noJekyllPath = join(outDir, '.nojekyll')
const liveDir = join(outDir, 'live')
const liveHtmlPath = join(liveDir, 'index.html')
const liveReportPath = join(liveDir, 'report.json')
const liveWorkDir = join(root, '.tmp', 'docs-live')
const reviewRoot = join(repoRoot, 'merge-syntax', 'java', 'review')
const reviewBuildScript = join(reviewRoot, 'src_build', 'build.js')
const check = process.argv.includes('--check')

// The gallery inlines every language's mark from src/icons/language-icons; a language the tree
// carries no svg for falls back to a glyph, and the build says so rather than let it pass in
// silence.
const catalogLanguages = [...new Set(EXAMPLES.map((example) => example.language))]
for (const language of missingLanguageIcons(catalogLanguages)) {
  console.warn(`no icon for language "${language}" in src/icons/language-icons - the gallery falls back to a glyph`)
}

/**
 * The live page is the actual Java add-on review bundle, run in its explicit read-only
 * example mode. Build it into a scratch output first when checking, then compare the artifact.
 * The review app owns its jsx6 build setup; this script supplies only data and labels.
 */
function buildLivePage(reportFile, targetDir, generatedDir) {
  const run = Bun.spawnSync([
    'bun', 'run', reviewBuildScript,
    '--report', reportFile,
    '--out', targetDir,
    '--generated-dir', generatedDir,
    '--source-label', 'merge-syntax/examples/cases.js',
    '--repo-label', '',
  ], {
    cwd: reviewRoot,
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  const output = `${run.stdout?.toString() ?? ''}${run.stderr?.toString() ?? ''}`
  if (run.exitCode !== 0) {
    console.error(output.trim())
    console.error('the live UI could not be built; the review app needs its jsx6 checkout and `bun install`')
    process.exit(run.exitCode ?? 1)
  }
  return output
}

async function removeBuildExtras(dir) {
  await rm(join(dir, 'review.js'), { force: true })
  await rm(join(dir, 'review.js.map'), { force: true })
}

/**
 * The classic-git side of the "why we exist" family: run the real `git merge-file` textual
 * three-way merge on the example's three inputs and capture its genuine output — the `<<< / ===
 * / >>>` markers and the exit code (the conflict count). Computed at build time so the contrast
 * with the resolver is MEASURED, never hand-written. A machine without git degrades to null and
 * the card simply shows the resolver's result.
 *
 * The run is memoized: git's three-way merge is a deterministic function of the three input
 * texts, and each run costs a process spawn (measured ~27ms on Windows, ~6s across the catalog).
 * The cache is keyed by WyHash64 (the repo's one content hash) over the exact input bytes git
 * consumes, so a rebuild that leaves an example's fixtures untouched skips its git run. The key
 * uses raw bytes rather than EOL-normalized ones on purpose: this is a per-machine exact-byte
 * memo of git's behavior, and git's output depends on the exact bytes, so normalizing would risk
 * a stale hit if a fixture's line endings flipped. A changed input changes the key, so a stale
 * merge can never be served. The cache lives in .tmp (never committed) and is pruned to the keys
 * this build touched.
 */
const gitCachePath = join(root, '.tmp', 'git-merge-cache.json')
const gitCacheUsed = new Set()
let gitCache = {}
try { gitCache = JSON.parse(await readFile(gitCachePath, 'utf8')) } catch { gitCache = {} }

function gitCacheKey(base, ours, theirs) {
  const bytes = new TextEncoder().encode(JSON.stringify([base, ours, theirs]))
  return Bun.hash.wyhash(bytes, 0n).toString(16).padStart(16, '0')
}

async function gitMergeOutput(example) {
  const key = gitCacheKey(example.base, example.ours, example.theirs)
  gitCacheUsed.add(key)
  const cached = gitCache[key]
  if (cached) return cached
  const dir = join(root, '.tmp', 'git-merge', example.id)
  try {
    await mkdir(dir, { recursive: true })
    await writeFile(join(dir, 'ours'), example.ours, 'utf8')
    await writeFile(join(dir, 'base'), example.base, 'utf8')
    await writeFile(join(dir, 'theirs'), example.theirs, 'utf8')
    const run = Bun.spawnSync([
      'git', 'merge-file', '-p',
      '-L', 'ours (branch 1)', '-L', 'base', '-L', 'theirs (branch 2)',
      join(dir, 'ours'), join(dir, 'base'), join(dir, 'theirs'),
    ], { stdio: ['ignore', 'pipe', 'pipe'] })
    const result = {
      text: run.stdout.toString(),
      exitCode: run.exitCode,
      conflicted: run.exitCode > 0,
      conflicts: run.exitCode > 0 ? run.exitCode : 0,
    }
    gitCache[key] = result
    return result
  } catch {
    return null
  } finally {
    await rm(dir, { recursive: true, force: true })
  }
}

async function validate(example, result) {
  const failures = []
  if (result.kind !== example.expectedKind) {
    failures.push(`kind ${result.kind} != ${example.expectedKind}`)
  }
  if (result.strategy !== example.expectedStrategy) {
    failures.push(`strategy ${result.strategy} != ${example.expectedStrategy}`)
  }
  if (example.expectedText !== undefined && result.text !== example.expectedText) {
    failures.push('candidate text does not equal the expected exact text')
  }
  for (const fragment of example.contains ?? []) {
    if (!result.text?.includes(fragment)) failures.push(`result text does not include ${JSON.stringify(fragment)}`)
  }
  if (example.expectedDocs) {
    if (result.text === null) {
      failures.push('documentation example returned no text')
    } else {
      const reparsed = await parseDocument(example.language, result.text)
      const units = new Map(reparsed.units.map((unit) => [unit.name, unit]))
      for (const expected of example.expectedDocs) {
        if (units.get(expected.unit)?.docs[0]?.text !== expected.text) {
          failures.push(`${expected.unit} docs do not equal ${JSON.stringify(expected.text)}`)
        }
      }
    }
  }
  if (['AUTO', 'SUGGESTION'].includes(example.expectedKind) && typeof result.text !== 'string') {
    failures.push('candidate result has no text')
  }
  if (!['AUTO', 'SUGGESTION'].includes(example.expectedKind) && result.text !== null) {
    failures.push('non-candidate result carries text')
  }
  return failures
}

const results = []
const failures = []
for (const example of EXAMPLES) {
  const result = await resolveMerge({
    language: example.language,
    base: example.base,
    ours: example.ours,
    theirs: example.theirs,
  })
  const problems = await validate(example, result)
  if (problems.length) failures.push({ id: example.id, problems })
  results.push(result)
}

if (failures.length) {
  for (const { id, problems } of failures) console.error(`DRIFT ${id}: ${problems.join('; ')}`)
  process.exit(1)
}

// EVERY scenario carries the measured `git merge-file` output beside its inputs: clicking an mcc
// code in the menu shows what classic git actually does on that merge — conflict markers where the
// textual merge fails, or a clean result flagged against the resolver's answer where it does not.
// The comparison is measured too: git's clean output is checked against the catalog's expected
// text, so "git merged cleanly" never hides a semantic failure git could not see.
//
// A scenario whose fixture git merges cleanly AND correctly gets a git-failure COMPANION fixture
// (same shape, both branches on the same region) so every mcc still shows a genuine git failure.
// The companion's own git run must conflict and its resolver verdict must match the pinned
// expectation — a companion that quietly stops failing stops earning its place.
const renderExamples = []
const companionFailures = []
const variantsByCode = new Map()
for (const example of EXAMPLES) {
  const gitMerge = await gitMergeOutput(example)
  if (!gitMerge) {
    companionFailures.push(`${example.id}: git merge-file unavailable — the gallery cannot measure the contrast`)
    continue
  }
  const augmented = {
    ...example,
    gitMerge: { ...gitMerge, matchesExpected: gitMerge.text === example.expectedText },
  }
  if (example.gitCompanion) {
    const companion = example.gitCompanion
    const companionGit = await gitMergeOutput({ ...example, ...companion })
    if (!companionGit || !companionGit.conflicted) {
      companionFailures.push(`${example.id}: the companion does not conflict under git merge-file`)
    }
    const companionResult = await resolveMerge({
      language: companion.language, base: companion.base, ours: companion.ours, theirs: companion.theirs,
    })
    if (companionResult.kind !== companion.expectedKind
      || companionResult.strategy !== companion.expectedStrategy
      || (companion.expectedText !== undefined && companionResult.text !== companion.expectedText)) {
      companionFailures.push(`${example.id}: companion verdict drifted (${companionResult.kind}/${companionResult.strategy})`)
    }
    augmented.companionGit = companionGit
    augmented.companionResult = companionResult
  }
  if (!variantsByCode.has(example.code)) variantsByCode.set(example.code, [])
  variantsByCode.get(example.code).push(augmented)
  renderExamples.push(augmented)
}

// Persist the git-merge cache, pruned to the keys this build touched so a removed example's entry
// does not linger. .tmp is gitignored and survives clean; a cold or missing cache simply re-runs
// every git merge once, so this file is pure acceleration and never a correctness input.
await mkdir(join(root, '.tmp'), { recursive: true })
const prunedGitCache = Object.fromEntries(
  Object.entries(gitCache).filter(([key]) => gitCacheUsed.has(key)))
await writeFile(gitCachePath, `${JSON.stringify(prunedGitCache)}\n`, 'utf8')

const missingCompanions = []
for (const [code, entries] of variantsByCode) {
  const anyConflict = entries.some((entry) => entry.gitMerge.conflicted)
  if (anyConflict) continue
  // A clean merge that DIFFERS from the resolver is already a measured failure (the silent wrong
  // merge); a clean merge that matches, or one with no candidate to compare, is not — those
  // scenarios must carry a companion instead.
  const failureSignal = entries.some((entry) => !entry.gitMerge.matchesExpected && entry.expectedText !== undefined)
  const hasCompanion = entries.some((entry) => entry.gitCompanion)
  if (!failureSignal && !hasCompanion) missingCompanions.push(code)
}
if (companionFailures.length > 0 || missingCompanions.length > 0) {
  for (const failure of companionFailures) console.error(`DRIFT ${failure}`)
  for (const code of missingCompanions) {
    console.error(`MISSING-COMPANION ${code}: git merges this scenario cleanly and correctly — `
      + 'add a git-failure companion fixture so every mcc shows a genuine git failure')
  }
  process.exit(1)
}

const html = renderDocsPage(renderExamples, results)
const snapshot = {
  schemaVersion: 1,
  generatedBy: 'scripts/build-docs.js',
  note: 'Each result was produced by resolveMerge from the matching input; this is not a hand-authored listing.',
  examples: renderExamples.map((example, index) => ({
    id: example.id,
    code: example.code,
    variant: example.variant ?? null,
    variantLabel: example.variantLabel ?? null,
    tags: example.tags ?? [],
    family: example.family,
    gitMerge: example.gitMerge ?? null,
    title: example.title,
    language: example.language,
    liveFile: liveFilePathFor(example),
    testFile: example.testFile,
    testName: example.testName,
    base: example.base,
    ours: example.ours,
    theirs: example.theirs,
    result: results[index],
  })),
}
const snapshotText = `${JSON.stringify(snapshot, null, 2)}\n`
const liveReport = buildLiveReport(EXAMPLES, results)
liveReport.generatedBy = 'scripts/build-docs.js'
const liveReportText = `${JSON.stringify(liveReport, null, 2)}\n`

if (check) {
  const checks = await Promise.all([
    readFile(htmlPath, 'utf8').catch(() => null),
    readFile(dataPath, 'utf8').catch(() => null),
    readFile(noJekyllPath, 'utf8').catch(() => null),
  ])
  const drift = []
  if (checks[0] !== html) drift.push(htmlPath)
  if (checks[1] !== snapshotText) drift.push(dataPath)
  if (checks[2] !== '') drift.push(noJekyllPath)

  await rm(liveWorkDir, { recursive: true, force: true })
  await mkdir(liveWorkDir, { recursive: true })
  const probeReport = join(liveWorkDir, 'report.json')
  const probeOut = join(liveWorkDir, 'out')
  await writeFile(probeReport, liveReportText, 'utf8')
  buildLivePage(probeReport, probeOut, join(liveWorkDir, 'generated'))
  await removeBuildExtras(probeOut)
  const liveChecks = await Promise.all([
    readFile(join(probeOut, 'index.html'), 'utf8').catch(() => null),
    readFile(liveHtmlPath, 'utf8').catch(() => null),
    readFile(liveReportPath, 'utf8').catch(() => null),
  ])
  if (liveChecks[0] !== liveChecks[1]) drift.push(liveHtmlPath)
  if (liveChecks[2] !== liveReportText) drift.push(liveReportPath)
  if (drift.length) {
    console.error(`docs are stale: ${drift.join(', ')}\nrun: bun run docs:build`)
    process.exit(1)
  }
  console.log(`docs are current: ${EXAMPLES.length} examples, ${results.length} live resolver results`)
} else {
  await mkdir(outDir, { recursive: true })
  await rm(liveWorkDir, { recursive: true, force: true })
  await mkdir(liveDir, { recursive: true })
  await writeFile(htmlPath, html, 'utf8')
  await writeFile(dataPath, snapshotText, 'utf8')
  await writeFile(noJekyllPath, '', 'utf8')
  await writeFile(liveReportPath, liveReportText, 'utf8')
  buildLivePage(liveReportPath, liveDir, join(liveWorkDir, 'generated'))
  await removeBuildExtras(liveDir)
  console.log(`wrote ${htmlPath}`)
  console.log(`wrote ${dataPath}`)
  console.log(`wrote ${liveHtmlPath}`)
  console.log(`wrote ${liveReportPath}`)
  console.log(`${EXAMPLES.length} examples / ${results.length} live resolver results`)
  console.log('wrote the read-only live review UI for every example')
}
