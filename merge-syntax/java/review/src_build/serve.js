#!/usr/bin/env bun
/**
 * Serve the review page and accept its decisions (plan step 4.13, deliverable 3).
 *
 * ```sh
 * bun run src_build/serve.js --report <report.json> [--port 8788] [--host 127.0.0.1] [--out <dir>] [--watch]
 * ```
 *
 * <p>{@code --watch} rebuilds the page whenever {@code src/} or {@code index.html} changes, so an editor
 * attached to this package (jsxed, through {@code merge-syntax/java/scripts/merge-report/edit-review.js}) sees
 * its edits on a browser refresh: the page reads {@code index.html} and {@code review.js} from disk on
 * every request, so a rebuild is all a refresh needs. This is the live-edit half of the loop; the
 * served page and the standalone file still come from one build and one source tree.</p>
 *
 * <p>It builds the page with `build.js` first, so the served document and the standalone file come from **one
 * build and one source tree** — a server with its own copy of the page is how the two drift apart. Then it
 * serves that page and exposes {@link DECISIONS_ENDPOINT}, which takes **the same payload** the `file://` page
 * downloads. Nothing about the page changes when it is served except where its payload goes (`src/save.js`),
 * and the standalone file keeps working untouched: the server is an enhancement, never the thing that makes the
 * tool work (AGENTS.md § 2).</p>
 *
  * <p>It also exposes {@link ANALYZE_ENDPOINT}, which starts the review itself: the folder to review — or a
  * classpath file alone, whose own directory is the folder — goes to {@link MergeReviewTool} (the Java tool,
  * run as a subprocess like the recorder),
 * its combined report becomes the report the served page renders, and the page is rebuilt so the next refresh
 * shows the fresh review. A folder should not have to be turned into a report by hand before a page can show
 * it; the served page can start the loop that produces its own data.</p>
 *
 * <h3>Why the default host is loopback only</h3>
 * <p>The endpoint takes write-intent payloads, so it is bound to `127.0.0.1` unless the caller says otherwise:
 * a review of a branch should not be reachable from the network because somebody ran a helper without
 * arguments. `--host 0.0.0.0` is available for a deliberate remote review, and the startup line prints what was
 * bound so that decision is visible rather than assumed.</p>
 *
 * <h3>What it does with a payload</h3>
 * <p>It writes it to `<out>/decisions-<branch>.json` and, unless `--no-record` is given, runs
 * {@link DecisionRecorder}'s CLI against it — the same command the standalone flow prints, so the served path
 * and the file path cannot diverge in what they do. Recording is what turns accepted decisions into sticky
 * replay; the page never touches a branch itself.</p>
 */
import { closeSync, existsSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, renameSync, rmSync, statSync, watch, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { agentSettingsFromEnv, runAgentRequest } from './agentEndpoint.js'

const here = dirname(fileURLToPath(import.meta.url))
const packageRoot = resolve(here, '..')
const repoRoot = resolve(packageRoot, '../../..')

const args = process.argv.slice(2)
const valueOf = (flag, fallback) => {
  const index = args.indexOf(flag)
  return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback
}
const valuesOf = (flag) => {
  const found = []
  for (let i = 0; i < args.length; i++) {
    if (args[i] === flag && i + 1 < args.length) found.push(args[i + 1])
  }
  return found
}

const outDir = resolve(valueOf('--out', join(packageRoot, 'build')))
const host = valueOf('--host', '127.0.0.1')
const port = Number(valueOf('--port', '8788'))
const branch = valueOf('--branch', '')
const historyRoot = valueOf('--history', '')
const noRecord = args.includes('--no-record')
/**
 * Build the page with the JSX dev runtime (`--jsx-dev`) so every element carries its `_source`
 * location. The jsxed editing loop needs this: the agent the proxy injects reports an Alt+click by
 * reading `element._source`, and the production runtime does not set it (only `jsxDEV` does). Off by
 * default, so a plain `serve.js` and the `file://` artifact stay the production build; the dev-loop
 * launcher (`scripts/merge-report/edit-review.js`) turns it on.
 */
const dev = args.includes('--dev')
const reportArg = valueOf('--report', null)
/**
 * The repository the apply endpoint falls back to when neither the payload nor a past analysis
 * names one: the decisions' filePaths are repository-relative, so applying needs a root.
 */
const repoArg = valueOf('--repo', '')
/**
 * The generated-directory prefixes, repeatable: files under one are REBUILT after the merge, not
 * merged. Passed to the review tool as --generated (the report marks them), and consulted by the
 * apply endpoint, which skips decided generated files and reports them as a rebuild list. No
 * default: nothing is generated until a prefix is named (the user's choice, 2026-12-28).
 */
const generatedArgs = valuesOf('--generated')

/** The endpoint `src/save.js` posts to; kept in step with that constant by a test. */
const DECISIONS_ENDPOINT = '/api/decisions'

/** The endpoint a served page posts a review request to; kept in step with that constant by a test. */
const ANALYZE_ENDPOINT = '/api/analyze'

/**
 * The endpoint a served page posts its accepted decisions to, to have them WRITTEN into the
 * repository: one MergeFileTool run per decided file (`--decisions` records, `--apply` writes the
 * blocks back). The command the standalone flow prints is what runs here, so the served button and
 * the file:// download feed the same tool. Kept in step with save.js's constant by a test.
 */
const APPLY_ENDPOINT = '/api/apply'

/** The served-only, explicit OpenAI-compatible proposal/verification endpoint. */
const AGENT_ENDPOINT = '/api/agent'

/**
 * The endpoint a served page asks the server to run the move-preparation pass for the repository
 * under review: the wrapper gates on the state the flow expects (no merge in progress, a clean
 * tree - the undo is the human's step), reads that repository's move map and runs MovePreparer
 * over the two refs, so the mechanical recovery flow is one click. Kept in step with save.js's
 * constant by a test.
 */
const MERGE_PREP_ENDPOINT = '/api/merge-prep'

function usage(stream) {
  stream.write(
    'usage: bun run src_build/serve.js [--report <report.json>] [--out <dir>] [--host <addr>] '
      + '[--port <n>] [--branch <name>] [--history <dir>] [--no-record] [--dev] [--watch] '
      + '[--generated <dir>]\n',
  )
}

// One build, so the served page is the page the standalone file is.
const watchSources = args.includes('--watch')

/** The report the served page renders. The analyze endpoint replaces it with the fresh review. */
let currentReport = reportArg
const buildArgs = () => {
  const args = ['run', join(here, 'build.js'), '--out', outDir]
  if (currentReport) {
    args.push('--report', currentReport)
  }
  if (dev) args.push('--dev')
  return args
}

/**
 * Rebuild the page with the same arguments the initial build used. The served document is read from
 * disk per request, so a rebuild is visible on the next refresh without restarting the server.
 */
function rebuildPage(reason) {
  const built = Bun.spawnSync(['bun', ...buildArgs()], { stdio: ['ignore', 'pipe', 'pipe'], cwd: packageRoot })
  if (built.exitCode !== 0) {
    // A failed rebuild leaves the previous build in place: the page a reviewer is reading stays the
    // last one that built, and the failure is said rather than swallowed into a stale render.
    console.error(`[serve] rebuild failed${reason ? ` (${reason})` : ''}:\n${built.stderr?.toString() ?? ''}`)
    return false
  }
  console.log(`[serve] rebuilt${reason ? ` (${reason})` : ''}`)
  return true
}

/**
 * The watcher's coalescing state, hoisted so the request handlers can reach it. One save produces a
 * burst of events; they are coalesced into one rebuild after a short quiet period. A refresh that
 * races that period would be answered with the previous bundle — observed in the edit loop as "the
 * refresh after a save is one edit late" — so the page handlers flush the pending debounce
 * synchronously first ({@link flushPendingRebuild}) and a request that lands while a rebuild blocks
 * the loop is queued behind it anyway.
 */
let rebuildTimer = null
let rebuildPending = ''
/** Flush a pending watcher debounce now; a no-op when nothing is pending or there is no watcher. */
let flushPendingRebuild = () => {}

const built = Bun.spawnSync(['bun', ...buildArgs()], { stdio: ['ignore', 'pipe', 'pipe'], cwd: packageRoot })
if (built.exitCode !== 0) {
  process.stderr.write(`[serve] the page build failed:\n${built.stderr?.toString() ?? ''}\n`)
  usage(process.stderr)
  process.exit(built.exitCode ?? 1)
}

const pagePath = join(outDir, 'index.html')
const scriptPath = join(outDir, 'review.js')
if (!existsSync(pagePath) || !existsSync(scriptPath)) {
  process.stderr.write(`[serve] the build did not produce ${pagePath} and ${scriptPath}\n`)
  process.exit(1)
}

/**
 * Record a payload with the Java command, so the served flow and the file flow do the same thing.
 *
 * <p>Failure is reported, never swallowed: a reviewer told "sent" whose decisions were refused would believe a
 * branch carries decisions it does not.</p>
 */
function record(payload) {
  const decisionsFile = join(outDir, `decisions-${(payload.branchName || 'branch').replace(/[^\w.-]+/g, '-')}.json`)
  writeFileSync(decisionsFile, JSON.stringify(payload, null, 2), 'utf8')
  if (noRecord) {
    return { ok: true, detail: `written to ${decisionsFile} (--no-record: not recorded)` }
  }
  if (!branch || !historyRoot) {
    return {
      ok: true,
      detail: `written to ${decisionsFile}; pass --branch and --history to also record it`,
    }
  }
  const run = Bun.spawnSync(['bun', join(repoRoot, 'scripts', 'mvn-jdk25.js'), '-o', '-q',
    '-pl', ':merge-syntax-java', '-am', 'compile'], { stdio: ['ignore', 'ignore', 'ignore'], cwd: repoRoot })
  if (run.exitCode !== 0) {
    return { ok: false, detail: `written to ${decisionsFile}, but the recorder could not be compiled` }
  }
  // The recorder reads and writes through the same classes as the tool (BranchConflictStore, and
  // Jackson to parse the payload), so it runs on the SAME classpath the analyzer does — classes
  // alone was one NoClassDefFoundError short of the same crash the analyze endpoint hit.
  if (!ensureDependencyClasspath()) {
    return { ok: false, detail: `written to ${decisionsFile}, but the dependency classpath could not be built` }
  }
  const recorded = Bun.spawnSync([
    javaBin, '-cp', `${toolClasses}${dependencySuffix()}`,
    'com.codebuddy.merge.DecisionRecorder',
    '--decisions', decisionsFile, '--history', historyRoot, '--branch', branch,
    '--repo', String(payload.repoPath || repoRoot),
  ], { stdio: ['ignore', 'pipe', 'pipe'], cwd: repoRoot })
  const text = `${recorded.stdout?.toString() ?? ''}${recorded.stderr?.toString() ?? ''}`.trim()
  return { ok: recorded.exitCode === 0, detail: `${decisionsFile}\n${text}` }
}

/**
 * The JVM the analyzer runs on: JAVA_HOME when the environment knows it, PATH otherwise. The fallback
 * exists because the served page should still come up on a machine that has no JAVA_HOME — but a JVM
 * that cannot LOAD the tool's classes is not a machine to come up on: {@link checkJdkVersion} below
 * stops the server at startup, naming the fix, when the two do not meet (observed 2026-12-28: the
 * server process had inherited JAVA_HOME=21, the classes are Java 25, and every analyze answered a
 * named 500 instead of the server refusing at the door).
 */
const javaBin = process.env.JAVA_HOME
  ? join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  : 'java'
const toolClasses = join(repoRoot, 'merge-syntax', 'java', 'target', 'classes')
const toolClass = join(toolClasses, 'com', 'codebuddy', 'merge', 'MergeReviewTool.class')
const dependencyClasspath = join(repoRoot, 'merge-syntax', 'java', 'target', 'cp.txt')
const mergePom = join(repoRoot, 'merge-syntax', 'java', 'pom.xml')
const rootPom = join(repoRoot, 'pom.xml')

/** The review tool's classes, compiled when this checkout has never built them or an edit postdates them. */
function ensureToolClasses() {
  if (existsSync(toolClass) && !toolClassesAreStale()) {
    return true
  }
  // Bun.spawnSync wants stdio as an ARRAY — the string 'ignore' this used to pass threw
  // "stdio must be an array" on every call that reached it (found 2026-12-28: the analyze
  // endpoint's 500 when the merge had touched a POM newer than cp.txt).
  const run = Bun.spawnSync(['bun', join(repoRoot, 'scripts', 'mvn-jdk25.js'), '-o', '-q',
    '-pl', ':merge-syntax-java', '-am', 'compile'], { stdio: ['ignore', 'ignore', 'ignore'], cwd: repoRoot })
  return run.exitCode === 0 && existsSync(toolClass)
}

/**
 * Whether the compiled classes predate an edit to the tool's sources. `existsSync(toolClass)` alone
 * accepted classes compiled BEFORE a fix (observed 2026-12-28: an apply ran the pre-fix classes and
 * reported success over markers the fix removes, because nothing recompiled the edited tool).
 * mtime is the same staleness hint {@link ensureDependencyClasspath} reads, not a checksum: a source
 * newer than the class means the class never saw the edit, and the compile is cheap when wrong.
 */
function toolClassesAreStale() {
  const newest = newestSourceMtime(join(repoRoot, 'merge-syntax', 'java', 'src'))
  return newest != null && statSync(toolClass).mtimeMs < newest
}

/** The newest `.java` mtime under `dir`, or null when the tree holds none. */
function newestSourceMtime(dir) {
  let newest = null
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name)
    if (entry.isDirectory()) {
      const inner = newestSourceMtime(path)
      if (inner != null && (newest == null || inner > newest)) newest = inner
    } else if (entry.isFile() && entry.name.endsWith('.java')) {
      const mtime = statSync(path).mtimeMs
      if (newest == null || mtime > newest) newest = mtime
    }
  }
  return newest
}

/**
 * The tool's dependency classpath file, regenerated when it is missing or older than either POM
 * (mtimes are a staleness hint, not a checksum — the fact they decide is cheap to re-derive).
 * target/classes alone is NOT a runnable classpath: the tool's own dependencies (wyhash, Jackson,
 * OpenRewrite, JGit) are what make its classes load, and a cp.txt written before a dependency was
 * added to a POM leaves the spawned JVM one NoClassDefFoundError short — observed 2026-12-27, the
 * analyze endpoint answering 500 because merge-java's wyhash dependency postdated the file. A
 * failed regeneration leaves the previous file in place; the caller says so rather than spawning
 * a JVM known to crash.
 */
function ensureDependencyClasspath() {
  const poms = [mergePom, rootPom].filter((pom) => existsSync(pom))
  const newestPom = poms.length ? Math.max(...poms.map((pom) => statSync(pom).mtimeMs)) : 0
  if (existsSync(dependencyClasspath) && statSync(dependencyClasspath).mtimeMs >= newestPom) {
    return true
  }
  const run = Bun.spawnSync(['bun', join(repoRoot, 'scripts', 'mvn-jdk25.js'), '-o', '-q',
    '-pl', ':merge-syntax-java', 'dependency:build-classpath',
    `-Dmdep.outputFile=${dependencyClasspath}`], { stdio: ['ignore', 'ignore', 'ignore'], cwd: repoRoot })
  return run.exitCode === 0 && existsSync(dependencyClasspath)
}

/** The dependency classpath as a -cp suffix ('' when the file is missing): classes plus dependencies. */
function dependencySuffix() {
  return existsSync(dependencyClasspath) ? `;${readFileSync(dependencyClasspath, 'utf8').trim()}` : ''
}

/**
 * The JDK check (AGENTS.md § 2: a script that runs repository Java checks the JDK's major version
 * against the release the classes were compiled at, and stops with an actionable message rather than
 * producing a wall of errors). The requirement is read from the classes THEMSELVES — the class file
 * major version, the one fact that decides — and the JVM's from `javaBin -version`. A mismatch stops
 * the server before it answers anything; a JVM that cannot be asked at all is a note, not a refusal
 * (the page may still be useful, and the analyze endpoint's crash text names the rest).
 */
function checkJdkVersion() {
  if (!existsSync(toolClass)) {
    return // nothing compiled yet: the first analysis compiles it, and the check runs next time
  }
  let classMajor
  try {
    const head = Buffer.alloc(8)
    const fd = openSync(toolClass, 'r')
    try {
      readSync(fd, head, 0, 8, 0)
    } finally {
      closeSync(fd)
    }
    // A class file: bytes 0-3 magic, 4-5 minor, 6-7 major (big-endian).
    classMajor = head.readUInt16BE(6)
  } catch {
    return // unreadable class file: not this check's problem to report
  }
  const probe = Bun.spawnSync([javaBin, '-version'], { stdio: ['ignore', 'pipe', 'pipe'] })
  const versionText = `${probe.stdout?.toString() ?? ''}${probe.stderr?.toString() ?? ''}`
  if (probe.exitCode !== 0 && !versionText.trim()) {
    console.error(`[serve] note: could not ask ${javaBin} for its version; the JDK check is skipped`)
    return
  }
  const jvmMajor = parseJavaMajor(versionText)
  // Class file major 69 = Java 25 (69 - 44); the JVM's major is the Java version directly.
  const jvmClassEquivalent = jvmMajor == null ? null : jvmMajor >= 9 ? jvmMajor + 44 : null
  if (jvmClassEquivalent != null && jvmClassEquivalent < classMajor) {
    process.stderr.write(
      `[serve] the JVM cannot run the review tool — refusing to start rather than answering a crash per request:\n`
      + `  JVM:     ${javaBin} (Java ${jvmMajor})\n`
      + `  classes: ${toolClasses} compiled at Java ${classMajor - 44} (class file version ${classMajor})\n`
      + `  fix:     set JAVA_HOME to a JDK that meets the classes (on Windows:\n`
      + `           $env:JAVA_HOME = 'C:\\Program Files\\Java\\jdk-${classMajor - 44}') and restart this server\n`,
    )
    process.exit(1)
  }
}

/** The Java major version out of `java -version` output, or null when it carries none. */
function parseJavaMajor(text) {
  const match = text.match(/version "(\d+)(?:\.(\d+))?/)
  if (!match) return null
  // The old 1.8 numbering: the major is the second number.
  return match[1] === '1' && match[2] ? Number(match[2]) : Number(match[1])
}

checkJdkVersion()

/** One analysis at a time: a second request while the first runs would write the same report twice. */
let analyzing = false

/** One application at a time: a second request while the first runs would write the same files twice. */
let applying = false

/** One preparation at a time: a second request while the first runs would undo or prepare twice. */
let preparing = false

/**
 * The folder the last analysis ran on — the apply endpoint's fallback repository root, for the
 * reports whose payload carries no repoPath (a report written before the field existed, or empty).
 */
let lastAnalyzedFolder = ''

const server = Bun.serve({
  hostname: host,
  port,
  async fetch(request) {
    const url = new URL(request.url)
    if (url.pathname === DECISIONS_ENDPOINT) {
      if (request.method !== 'POST') {
        return new Response('the decisions endpoint takes POST\n', { status: 405 })
      }
      let payload
      try {
        payload = await request.json()
      } catch (failure) {
        return new Response(`the body is not JSON: ${failure.message}\n`, { status: 400 })
      }
      if (payload?.schemaVersion !== 1 || !Array.isArray(payload?.decisions)) {
        return new Response('that is not a decisions document (schemaVersion 1 with a decisions list)\n',
          { status: 400 })
      }
      const result = record(payload)
      return new Response(`${result.detail}\n`, { status: result.ok ? 200 : 500 })
    }
    if (url.pathname === ANALYZE_ENDPOINT) {
      if (request.method !== 'POST') {
        return new Response('the analyze endpoint takes POST\n', { status: 405 })
      }
      let payload
      try {
        payload = await request.json()
      } catch (failure) {
        return new Response(`the body is not JSON: ${failure.message}\n`, { status: 400 })
      }
      const folder = typeof payload?.folder === 'string' ? payload.folder.trim() : ''
      const givenClasspath = typeof payload?.classpathFile === 'string' ? payload.classpathFile.trim() : ''
      // A lock is written into the module it classifies, so a classpath file alone names the folder to
      // review: the file's own directory (2026-12-24: given only sample-repo's classpath-lock.txt).
      const reviewFolder = folder || givenClasspath.replace(/[\\/][^\\/]*$/, '')
      if (!reviewFolder) {
        return new Response('the payload needs the folder to review, or a classpath file in a directory\n',
          { status: 400 })
      }
      if (!existsSync(reviewFolder)) {
        return new Response(`the folder does not exist: ${reviewFolder}\n`, { status: 400 })
      }
      if (givenClasspath && !existsSync(givenClasspath)) {
        return new Response(`the classpath file does not exist: ${givenClasspath}\n`, { status: 400 })
      }
      if (analyzing) {
        return new Response('an analysis is already running; wait for it to finish\n', { status: 409 })
      }
      analyzing = true
      try {
        if (!ensureToolClasses()) {
          return new Response('the review tool could not be compiled\n', { status: 500 })
        }
        if (!ensureDependencyClasspath()) {
          return new Response('the dependency classpath could not be built (target/cp.txt)\n', { status: 500 })
        }
        const reportOut = join(outDir, 'review-report.json')
        // The tool writes to a temporary path and the file is moved into place only when the run succeeded:
        // a failed run (a missing classpath entry, a JVM that died loading) must leave the report the page
        // currently renders untouched — deleting it up front meant one refused request took the page's data
        // away with it, and every rebuild after that failed on a file that was no longer there.
        const reportTmp = join(outDir, 'review-report.json.tmp')
        rmSync(reportTmp, { force: true })
        const javaArgs = ['-cp', `${toolClasses}${dependencySuffix()}`,
          'com.codebuddy.merge.MergeReviewTool', '--repo', reviewFolder, '--report', reportTmp]
        if (givenClasspath) {
          javaArgs.push('--classpath-file', givenClasspath)
        }
        for (const prefix of generatedArgs) {
          javaArgs.push('--generated', prefix)
        }
        const child = Bun.spawn([javaBin, ...javaArgs], { stdout: 'pipe', stderr: 'pipe' })
        const [stdout, stderr] = await Promise.all([
          new Response(child.stdout).text(),
          new Response(child.stderr).text(),
        ])
        const exitCode = await child.exited
        const detail = `${stdout}${stderr}`.trim()
        // 0 and 1 both mean the review ran: 1 is "a human is needed", which is the answer, not a failure.
        if (exitCode === 2) {
          rmSync(reportTmp, { force: true })
          return new Response(`${detail}\n`, { status: 400 })
        }
        if (exitCode !== 0 && exitCode !== 1) {
          rmSync(reportTmp, { force: true })
          return new Response(`${detail}\n`, { status: 500 })
        }
        // The exit code alone cannot tell "the review ran" from "the JVM died loading it" — a LinkageError
        // also settles as 1 — so the report the page needs is the fact that decides: no report, no success,
        // whatever the code said. (Observed 2026-12-24: a Java 21 PATH fallback met Java 25 classes and the
        // endpoint answered 200 with the crash in its body.)
        if (!existsSync(reportTmp)) {
          return new Response(`the review did not write its report (${javaBin}):\n${detail}\n`, { status: 500 })
        }
        renameSync(reportTmp, reportOut)
        currentReport = reportOut
        // The apply endpoint's fallback root: the decisions' filePaths are repository-relative, and
        // a report written before repoPath existed carries none.
        lastAnalyzedFolder = reviewFolder
        rebuildPage('analyze')
        return new Response(`${detail}\n`, { status: 200 })
      } finally {
        analyzing = false
      }
    }
    if (url.pathname === MERGE_PREP_ENDPOINT) {
      if (request.method !== 'POST') {
        return new Response('the merge-prep endpoint takes POST\n', { status: 405 })
      }
      let payload
      try {
        payload = await request.json()
      } catch (failure) {
        return new Response(`the body is not JSON: ${failure.message}\n`, { status: 400 })
      }
      // The repository to prepare: the page names it when it knows one, then the folder this
      // server's last analysis ran on, then --repo. The wrapper is the same command the flow
      // prints, so the click and the terminal cannot diverge in what they run.
      const folder = (typeof payload?.folder === 'string' && payload.folder.trim())
        || lastAnalyzedFolder
        || repoArg
      if (!folder || !existsSync(folder)) {
        return new Response('the payload names no repository to prepare: analyze a folder first, '
          + 'or pass folder\n', { status: 400 })
      }
      // The ref being merged in: only what the payload carries. After the human's undo nothing in
      // the repository discovers it - the merge is gone, MERGE_HEAD with it - so a missing ref is
      // not an error to swallow but a question to ask: the marker lets the page prompt for the
      // ref and retry once, and a caller that wants no prompt reads the marker itself.
      const theirs = typeof payload?.theirs === 'string' ? payload.theirs.trim() : ''
      if (!theirs) {
        return new Response(JSON.stringify({
          ok: false,
          needTheirs: true,
          detail: 'the ref being merged in is not known: nothing in the repository discovers it '
            + 'after an undo, so it has to be named',
        }), { status: 400, headers: { 'content-type': 'application/json' } })
      }
      if (preparing) {
        return new Response('a preparation is already running; wait for it to finish\n', { status: 409 })
      }
      preparing = true
      try {
        const wrapper = join(packageRoot, '..', 'scripts', 'merge-report', 'merge-prep.js')
        const child = Bun.spawn(['bun', wrapper, folder, '--theirs', theirs],
          { stdout: 'pipe', stderr: 'pipe' })
        const [stdout, stderr] = await Promise.all([
          new Response(child.stdout).text(),
          new Response(child.stderr).text(),
        ])
        const exitCode = await child.exited
        const detail = `${stdout}${stderr}`.trim()
        // The page shows a summary; the terminal keeps the run's full per-entry output.
        console.log(`[serve] merge-prep (exit ${exitCode}):\n${detail}`)
        // 0 is prepared (or nothing to prepare: a map entry the trees contradict is data), 2 is
        // misuse, anything else failed. The detail travels as JSON so the page shows it verbatim.
        const status = exitCode === 0 ? 200 : exitCode === 2 ? 400 : 500
        return new Response(JSON.stringify({ ok: exitCode === 0, detail }),
          { status, headers: { 'content-type': 'application/json' } })
      } finally {
        preparing = false
      }
    }
    if (url.pathname === APPLY_ENDPOINT) {
      if (request.method !== 'POST') {
        return new Response('the apply endpoint takes POST\n', { status: 405 })
      }
      let payload
      try {
        payload = await request.json()
      } catch (failure) {
        return new Response(`the body is not JSON: ${failure.message}\n`, { status: 400 })
      }
      if (payload?.schemaVersion !== 1 || !Array.isArray(payload?.decisions)) {
        return new Response('that is not a decisions document (schemaVersion 1 with a decisions list)\n',
          { status: 400 })
      }
      const moveDecisions = Array.isArray(payload.moveDecisions) ? payload.moveDecisions : []
      if (!payload.decisions.length && !moveDecisions.length) {
        return new Response('there is nothing to apply: no decisions were accepted\n', { status: 400 })
      }
      // The repository to apply to, chosen by what the decisions' files SAY. The payload's repoPath
      // is the root the page was BUILT from — jcodebuddy itself when no --repo-label said otherwise,
      // which is exactly why it cannot be trusted first (observed 2026-12-27: the payload named the
      // page's own build checkout and every decided file "did not exist in the repository"). Each
      // candidate is scored by how many decided files exist under it; the best score wins and ties
      // go to the earlier candidate — the folder this server's last analysis ran on first, then the
      // payload's, then --repo. Per-file misses still surface in the results below.
      const decidedFiles = payload.decisions.map((decision) => decision?.filePath).filter(Boolean)
      const candidates = [lastAnalyzedFolder, payload.repoPath, repoArg]
        .filter((candidate) => typeof candidate === 'string' && candidate)
      let repo = null
      let best = 0
      for (const candidate of candidates) {
        if (!existsSync(candidate)) continue
        const score = decidedFiles
          .filter((relative) => existsSync(resolve(candidate, relative)))
          .length
        if (score > best) {
          best = score
          repo = candidate
        }
      }
      if (!repo && !decidedFiles.length) {
        // A moves-only apply has no decided files to score the candidates against: the first
        // existing candidate is the root (the last analyzed folder leads, then --repo, then the
        // payload's). The moves' destinations are decided by the manifest, not by decided files.
        repo = candidates.find((candidate) => existsSync(candidate)) ?? null
      }
      if (!repo) {
        return new Response('the repository to apply to is unknown, or none of the candidates carries '
          + `the decided files: looked under ${candidates.length ? candidates.join(', ') : 'no candidate root'}`
          + ` and ${decidedFiles[0] ?? '(no decided file)'} was not found in any of them\n`, { status: 400 })
      }
      // The declared sets, from two facts: the last analyzed report's own per-file `generated` /
      // `compareOnly` flags (written when the review ran with the config or the --generated
      // prefixes), and this server's own --generated prefixes (a report written before the feature,
      // or by a server started without them, marks nothing). Generated output is rebuilt after the
      // merge rather than merged, and compare-only files are never merged or applied — decided
      // files under either are SKIPPED here, never written, and reported by name.
      const generatedSet = new Set()
      const compareOnlySet = new Set()
      if (currentReport && existsSync(currentReport)) {
        try {
          const report = JSON.parse(readFileSync(currentReport, 'utf8'))
          for (const file of report.files ?? []) {
            if (!file?.filePath) continue
            if (file.generated === true) generatedSet.add(file.filePath)
            else if (file.compareOnly === true) compareOnlySet.add(file.filePath)
          }
        } catch {
          // A report that cannot be read marks nothing; the prefixes below still apply.
        }
      }
      const normalized = (path) => String(path).replace(/\\/g, '/')
      for (const prefix of generatedArgs) {
        const p = normalized(prefix).replace(/\/+$/, '') + '/'
        for (const decision of payload.decisions) {
          const fp = decision?.filePath
          if (fp && normalized(fp).startsWith(p)) generatedSet.add(fp)
        }
      }
      if (applying) {
        return new Response('an application is already running; wait for it to finish\n', { status: 409 })
      }
      applying = true
      try {
        if (!ensureToolClasses()) {
          return new Response('the review tool could not be compiled\n', { status: 500 })
        }
        if (!ensureDependencyClasspath()) {
          return new Response('the dependency classpath could not be built (target/cp.txt)\n', { status: 500 })
        }
        const decisionsFile = join(outDir,
          `apply-decisions-${(payload.branchName || 'run').replace(/[^\w.-]+/g, '-')}.json`)
        writeFileSync(decisionsFile, JSON.stringify(payload, null, 2), 'utf8')
        // ONE MergeFileTool run per decided file — the same command the standalone flow prints:
        // --decisions records the payload's decisions into the branch's history, --apply writes the
        // blocks they resolve back to the file. Blocks nobody decided keep their conflict markers.
        const files = [...new Set(payload.decisions.map((decision) => decision?.filePath).filter(Boolean))]
        const results = []
        for (const relative of files) {
          if (generatedSet.has(relative)) {
            results.push({
              filePath: relative,
              ok: true,
              generated: true,
              detail: 'generated - skipped; rebuild it after the merge',
            })
            continue
          }
          if (compareOnlySet.has(relative)) {
            results.push({
              filePath: relative,
              ok: true,
              compareOnly: true,
              detail: 'compare-only - skipped; it stays for review, update it by hand',
            })
            continue
          }
          const absolute = resolve(repo, relative)
          if (!existsSync(absolute)) {
            results.push({ filePath: relative, ok: false, detail: 'the file does not exist in the repository' })
            continue
          }
          const args = [javaBin, '-cp', `${toolClasses}${dependencySuffix()}`,
            'com.codebuddy.merge.MergeFileTool', absolute, '--decisions', decisionsFile, '--apply']
          if (branch) {
            args.push('--branch', branch)
          }
          const run = Bun.spawnSync(args, { cwd: repo, stdio: ['ignore', 'pipe', 'pipe'] })
          const text = `${run.stdout?.toString() ?? ''}${run.stderr?.toString() ?? ''}`.trim()
          // 0 and 1 both mean the run happened: 1 is "something is still left for a human", which is
          // the answer, not a failure — the same reading the analyze endpoint gives the review tool.
          // But the exit code ALONE cannot tell that from "the JVM died loading the class" (also 1:
          // observed 2026-12-27, a Java 21 PATH fallback met Java 25 classes and the endpoint
          // answered ok:true with the crash in its detail). The analyze endpoint has the report
          // file as its deciding fact; here the crash text is the fact.
          const crashed = /LinkageError|UnsupportedClassVersionError|Exception in thread/.test(text)
          // SLF4J's no-provider warnings ride every run's output and would otherwise be the last
          // lines the reviewer reads instead of the tool's own summary.
          const lines = text.split('\n').map((line) => line.trim())
            .filter((line) => line && !line.startsWith('SLF4J:'))
          results.push({
            filePath: relative,
            ok: !crashed && (run.exitCode === 0 || run.exitCode === 1),
            detail: lines.slice(-2).join(' · ') || `exit ${run.exitCode}`,
          })
        }
        // The moves view's decisions ride the same document: every entry the reviewer confirmed
        // AND chose prepared-patch for gets its prepared destination content written into the
        // working tree, one window splice per entry (MoveApplyTool). Refusals are data: the tool
        // lists them with reasons and applies the rest, and the whole pass rides the response
        // top-level so the page can show what happened at the destinations.
        let moves = null
        if (moveDecisions.length) {
          const moveRun = Bun.spawnSync([javaBin, '-cp', `${toolClasses}${dependencySuffix()}`,
            'com.codebuddy.merge.MoveApplyTool', repo, decisionsFile],
            { cwd: repo, stdio: ['ignore', 'pipe', 'pipe'] })
          const text = `${moveRun.stdout?.toString() ?? ''}${moveRun.stderr?.toString() ?? ''}`.trim()
          // Same crash reading as the per-file runs: exit 0 with the JVM's own failure text is a
          // failure, and SLF4J's no-provider lines are not the reviewer's news.
          const crashed = /LinkageError|UnsupportedClassVersionError|Exception in thread/.test(text)
          const moveLines = text.split('\n').map((line) => line.trim())
            .filter((line) => line && !line.startsWith('SLF4J:'))
          moves = {
            ok: !crashed && moveRun.exitCode === 0,
            detail: moveLines.join(' · ') || `exit ${moveRun.exitCode}`,
          }
        }
        // The rebuild list rides along top-level: the decided files that are generated, skipped
        // above, in the order the merge examined them. The page shows it beside the outcomes.
        const rebuild = results.filter((entry) => entry.generated).map((entry) => entry.filePath)
        // And when files were skipped for rebuild, the repository's own config names the command
        // that does it: merge-config.json at the root, its rebuild sets' `regenerate` commands.
        // MergeRegenerateTool is the guarded way to run them; this just points at them.
        let regenerate = []
        if (rebuild.length) {
          try {
            const config = JSON.parse(readFileSync(resolve(repo, 'merge-config.json'), 'utf8'))
            regenerate = Object.entries(config)
              .filter(([, set]) => set?.handling === 'rebuild' && typeof set?.regenerate === 'string')
              .map(([name, set]) => ({ set: name, command: set.regenerate }))
          } catch {
            // No config or one that cannot be read: the rebuild list stands on its own.
          }
        }
        return new Response(JSON.stringify({
          ok: results.every((entry) => entry.ok) && (moves?.ok ?? true),
          results, rebuild, regenerate, moves,
        }), { headers: { 'content-type': 'application/json' } })
      } finally {
        applying = false
      }
    }
    if (url.pathname === AGENT_ENDPOINT) {
      if (request.method !== 'POST') {
        return new Response(JSON.stringify({ ok: false, error: 'method-not-allowed', detail: 'the agent endpoint takes POST' }),
          { status: 405, headers: { 'content-type': 'application/json' } })
      }
      let payload
      try {
        payload = await request.json()
      } catch (failure) {
        return new Response(JSON.stringify({ ok: false, error: 'invalid-json', detail: `the body is not JSON: ${failure.message}` }),
          { status: 400, headers: { 'content-type': 'application/json' } })
      }
      const result = await runAgentRequest(payload, { env: process.env })
      return new Response(JSON.stringify(result.body), {
        status: result.status,
        headers: { 'content-type': 'application/json' },
      })
    }
    if (url.pathname === '/' || url.pathname === '/index.html' || url.pathname === '/review.js') {
      // A refresh that races a save must not be answered with the previous bundle: flush the
      // watcher's pending debounce now, so the bytes on disk are this save's before they are read.
      flushPendingRebuild()
      const isScript = url.pathname === '/review.js'
      return new Response(readFileSync(isScript ? scriptPath : pagePath, 'utf8'), {
        headers: { 'content-type': isScript ? 'text/javascript' : 'text/html' },
      })
    }
    return new Response('not found\n', { status: 404 })
  },
})

if (watchSources) {
  // One save produces a burst of events; they are coalesced into one rebuild. Only `src/` and
  // `index.html` are watched: the build's own output (.generated/, the out dir) is not an input, and
  // watching it would have every rebuild trigger the next one.
  const schedule = (reason) => {
    rebuildPending = rebuildPending ? `${rebuildPending}, ${reason}` : reason
    if (rebuildTimer) return
    rebuildTimer = setTimeout(() => {
      rebuildTimer = null
      const why = rebuildPending
      rebuildPending = ''
      rebuildPage(why)
    }, 150)
  }
  flushPendingRebuild = () => {
    if (!rebuildTimer) return
    clearTimeout(rebuildTimer)
    rebuildTimer = null
    const why = rebuildPending
    rebuildPending = ''
    rebuildPage(why)
  }
  // Editors save atomically: a temp file beside the target, then a swap. Those events name the temp
  // file, not the edit, and rebuilding on them would report a change that never happened (observed
  // with both the DSH edit tool and jsxed's local backend). A real change always arrives as its own
  // event naming the real file, so filtering the noise loses nothing.
  const isSaveNoise = (name) => {
    const base = name.replace(/^.*[\\/]/, '')
    return base.startsWith('.') || base.includes('~') || base.toLowerCase().endsWith('.tmp')
  }
  watch(join(packageRoot, 'src'), { recursive: true }, (_event, filename) => {
    const name = filename ?? 'src'
    if (!isSaveNoise(name)) schedule(name)
  })
  watch(join(packageRoot, 'index.html'), (_event, filename) => {
    if (!isSaveNoise(filename ?? 'index.html')) schedule('index.html')
  })
  console.log('[serve] watching src/ and index.html; a refresh picks up each rebuild')
}

console.log(`[serve] page      http://${host}:${server.port}/`)
console.log(`[serve] decisions POST http://${host}:${server.port}${DECISIONS_ENDPOINT}`)
console.log(`[serve] analyze   POST http://${host}:${server.port}${ANALYZE_ENDPOINT}`)
console.log(`[serve] prep      POST http://${host}:${server.port}${MERGE_PREP_ENDPOINT}`)
console.log(`[serve] agent     POST http://${host}:${server.port}${AGENT_ENDPOINT}`)
{
  const agentSettings = agentSettingsFromEnv(process.env)
  console.log(agentSettings
    ? `[serve] agent endpoint: configured for model ${agentSettings.model} `
      + `(context ${agentSettings.contextTokens} tokens, output reserve ${agentSettings.outputReserveTokens})`
    : '[serve] agent endpoint: disabled until MERGE_AGENT_BASE_URL + MERGE_AGENT_MODEL (or OPENAI_BASE_URL + OPENAI_MODEL) are set')
}
console.log(`[serve] page from ${outDir}`)
if (host !== '127.0.0.1' && host !== 'localhost') {
  console.log(`[serve] NOTE: bound to ${host}, so the endpoint is reachable from the network`)
}
if (!noRecord && (!branch || !historyRoot)) {
  console.log('[serve] no --branch/--history: payloads are written beside the page and not recorded')
}
