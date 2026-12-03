#!/usr/bin/env bun
/**
 * The parallel-compile planner's one entry point — P1 of
 * [`plans/ecj-parallel-compile.md`](../plans/ecj-parallel-compile.md).
 *
 * <p>It exists so a private project can be measured without entering this checkout: it runs the steps in
 * the user's own session and writes bounded, derived output under the project, never source and never a
 * class-name list.</p>
 *
 * <pre>
 * bun scripts/compile-plan.js index  --project &lt;dir&gt; [--module &lt;dir&gt;]... [--out &lt;dir&gt;]
 * bun scripts/compile-plan.js plan   --project &lt;dir&gt; [--out &lt;dir&gt;] [--max-groups 200]
 * bun scripts/compile-plan.js all    --project &lt;dir&gt; [--module &lt;dir&gt;]... [--out &lt;dir&gt;]
 * </pre>
 *
 * <p>The plan's § 4.1 lists four subcommands. `index` and `plan` are P1; `bench` and `report` belong to P2
 * (the strategies and the two-section report) and are refused here with the phase that owns them, rather than
 * accepted and silently ignored.</p>
 *
 * <h2>What each step reads and writes</h2>
 *
 * <ul>
 *   <li>{@code index} → the Java indexer ({@code IndexProjectMain}, module
 *       {@code jcodebuddy/jcodebuddy-compile-plan}): per module, {@code classes.json}, {@code imports.json} and
 *       {@code type-refs.json} under {@code <out>/index/<module>/}.</li>
 *   <li>{@code plan} → {@code plan()} from {@code project-automation/cycles/src/model.mjs}, written as
 *       {@code <out>/plan.json} and {@code <out>/plan.md}. No Maven, no JDK: it is a pure function of the
 *       index files, so it is the cheap step to re-run after an edit.</li>
 * </ul>
 *
 * <p>{@code --out} defaults to {@code <project>/.tmp/jcodebuddy-compile-plan/} — a temp folder **inside the
 * project**, not its {@code .jcodebuddy/}: the tables name every source file, and a project's file names are
 * its own. {@code .tmp} survives {@code mvn clean} (unlike {@code target/}), so a 3,000-file index is not
 * thrown away by the next build. **The tool writes nothing under version control and runs no git command**:
 * whether {@code .tmp/} is ignored is the project owner's decision. The indexer never writes into the project's
 * own {@code .jcodebuddy/index/} either: a measurement must not replace the table the project's generator
 * maintains (see {@code ClassIndex.forPassAt}).</p>
 *
 * <h2>What a report may say</h2>
 * <p>{@code plan.json} is the executor's input and names files; it stays in the project's temp folder.
 * Everything a person reads or pastes — {@code plan.md}, {@code report.md}, {@code report.json} and the
 * console — carries <strong>counts, module names and package names only</strong>: no source file, no type
 * name. A group row says "3 files, package a.b.c"; a cycle says how many files and which packages; an
 * unreadable file is reported as its package. That is enough to find the place in an IDE and nothing more.</p>
 */
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { basename, delimiter, dirname, join, resolve } from 'node:path'
import { ESTIMATE_DEFAULTS, PLAN_DEFAULTS, plan } from '../project-automation/cycles/src/model.mjs'
import { aggregatorRoot, resolveProjectClasspath } from './lib/maven-classpath.js'
import { reportDuration, stopwatch } from './lib/timing.js'

const REPO_ROOT = resolve(import.meta.dir, '..')
const MODULE_DIR = join(REPO_ROOT, 'jcodebuddy')
const MAIN_CLASS = 'hr.hrg.jcodebuddy.compile.plan.IndexProjectMain'
const TOOL_MODULES = ['jcodebuddy-core', 'jcodebuddy-compile', 'jcodebuddy-compile-plan']

/** § 4.3: the report stays under ~40 KB, and the step that exceeds it fails naming the flag that shrinks it. */
const REPORT_BYTES_LIMIT = 40 * 1024

/**
 * Reads the compiled ledger (<out>/compiled/<module>.json) as plan models — no index pass, no parse.
 *
 * <p>Each entry is one Java file with the compile's own facts: the classes it declared and every type its class
 * files name. That is enough for the graph: a declared FQN maps to its file, and a reference maps to the file that
 * declares it. The checksums are re-verified here (WyHash of the LF-normalised text, the ledger's own definition — AGENTS.md § 0.1),
 * so a plan is never built from stale metadata: any mismatch fails with the count, naming neither file nor path.</p>
 */
function readCompiledModels(opts) {
  const dir = join(opts.out, 'compiled')
  if (!existsSync(dir)) {
    throw new Error(`no ${dir}: run \`bench\` (or a compile that writes the ledger) first, or plan from the index`)
  }
  // Only the per-file ledgers: the <module>-types.json declaration tables sit in the same directory and are
  // not plan input (a plan built from them reported a phantom undefined module).
  const files = readdirSync(dir).filter((name) => name.endsWith('.json') && !name.endsWith('-types.json')).sort()
  if (files.length === 0) {
    throw new Error(`no compiled ledger under ${dir}: run \`bench\` first, or plan from the index`)
  }
  const models = []
  let checked = 0
  let stale = 0
  for (const name of files) {
    const ledger = JSON.parse(readFileSync(join(dir, name), 'utf8'))
    const host = ledger.host ?? {}
    const roots = String(host.root ?? '').split('|').filter(Boolean)
    const sourceRoots = String(host.sourceRoots ?? '').split(',').filter(Boolean)
    const root = roots[0] ?? ''
    const model = {
      moduleName: ledger.module,
      root,
      sourceRoots,
      unreadablePackages: [],
      files: [],
      index: { classes: {} },
      typeRefs: { sites: [] },
    }
    const sites = []
    for (const entry of ledger.files ?? []) {
      const sourceFile = join(opts.project, root, entry.path)
      const current = checksumOfFile(sourceFile)
      checked++
      if (current !== entry.checksum) {
        stale++
        continue
      }
      for (const fqn of entry.classes ?? []) {
        model.index.classes[fqn] = { path: entry.path, size: entry.bytes ?? 0 }
      }
      model.files.push({ path: entry.path })
      const owner = (entry.classes ?? [])[0]
      for (const reference of entry.references ?? []) {
        sites.push({ owner: owner ?? '', reference: { status: 'RESOLVED', resolved: reference, via: 'compile' } })
      }
    }
    model.typeRefs.sites = sites
    models.push(model)
  }
  if (stale > 0) {
    throw new Error(`the compiled ledger is stale: ${stale} of ${checked} file(s) no longer match their checksum — `
      + 'the compile has to run again (or plan from the index, which reads the sources)')
  }
  if (!opts.quiet) progress('plan', `read ${models.length} compiled ledger file(s); verified ${checked} checksum(s)`)
  return models
}

/**
 * The engine's content hash: WyHash64, seed 0, over the LF-normalised bytes — 16 lowercase hex characters.
 *
 * <p>The same primitive and the same normalisation as {@code ContentHash} in the engine (verified equal on a real
 * file: both answer 02037798eef4d6fc), so the ledger's checksum and the class index's checksum mean the same thing.
 * A second hash function would be a second answer to "is this file current", and this repository has one: WyHash.
 * Bun ships the implementation, so this uses the primitive rather than porting it.</p>
 */
function checksumOfFile(file) {
  const bytes = readFileSync(file)
  const normalised = Buffer.alloc(bytes.length)
  let at = 0
  for (let index = 0; index < bytes.length; index++) {
    if (bytes[index] === 0x0d) {
      normalised[at++] = 0x0a
      if (index + 1 < bytes.length && bytes[index + 1] === 0x0a) index++
    } else {
      normalised[at++] = bytes[index]
    }
  }
  return Bun.hash.wyhash(normalised.subarray(0, at), 0n).toString(16).padStart(16, '0')
}

/**
 * The compiled models, or {@code null} when there is no ledger or it is stale.
 *
 * <p>{@code all --from-compiled} must not fail on a fresh output directory: the ledger is written by a compile, so
 * the first run has none. This answers "can this run skip the index?" and leaves the reason on the options for the
 * note the caller prints.</p>
 */
/**
 * Bootstraps the compiled ledger with one ECJ compile — the fallback is the compiler, never a parse.
 *
 * <p>ECJ is the compiler the plan measures, and 3,000 files compile in seconds against minutes of OpenRewrite
 * parsing, so "no ledger yet" costs one compile rather than one parse. The source index stays available, but only
 * as an opt-in (`--from-source`) for the facts a class file cannot carry (declaration spans, written member
 * text).</p>
 */
async function runLedgerBootstrap(opts) {
  const moduleDir = opts.modules.length > 0 ? opts.modules[0] : opts.project
  // The bootstrap compiles one module: an aggregator root has no sources, and guessing which module was
  // meant is exactly the kind of silent choice this tool avoids. Say what to pass instead.
  if (!readdirSync(moduleDir).includes('src')) {
    throw new Error(`${moduleDir} has no src directory, so it is not a module: pass --module <module dir> (the ledger bootstrap compiles one module at a time)`)
  }
  const name = basename(moduleDir).replace(/[^A-Za-z0-9._-]/g, '_')
  let classpath = ''
  try {
    const resolved = resolveProjectClasspath({
      project: opts.mavenRoot ?? (existsSync(join(opts.project, 'pom.xml')) ? opts.project : aggregatorRoot(moduleDir)),
      module: moduleDir,
      out: join(opts.out, 'bench', 'classpaths'),
      name,
      quiet: opts.quiet,
    })
    classpath = resolved.classpath
  } catch (error) {
    if (!opts.quiet) {
      progress('plan', `classpath unavailable (${error.message}); bootstrapping with an empty classpath`)
    }
  }
  const tool = await buildTool(opts.out, opts.skipBuild, opts.quiet)
  const { run } = await toolchain()
  const ledger = join(opts.out, 'compiled', `${name}.json`)
  const args = ['-cp', tool.classpath, 'hr.hrg.jcodebuddy.compile.plan.LedgerMain',
    '--project', opts.project, '--module', moduleDir, '--out', ledger, '--classpath', classpath]
  if (opts.quiet) args.push('--quiet')
  const result = run(tool.java, args, { cwd: tool.root, env: tool.env, stdio: opts.quiet ? 'ignore' : 'inherit' })
  return result.status ?? 1
}

function compiledModelsOrNull(opts) {
  const dir = join(opts.out, 'compiled')
  if (!existsSync(dir)) {
    opts.compiledReason = `no compiled ledger under ${dir} yet`
    return null
  }
  if (readdirSync(dir).filter((name) => name.endsWith('.json')).length === 0) {
    opts.compiledReason = `no compiled ledger under ${dir} yet`
    return null
  }
  try {
    return readCompiledModels(opts)
  } catch (error) {
    opts.compiledReason = error.message
    return null
  }
}

const HELP = `compile-plan — dependency-aware ECJ compile plan (P1) and group bench (P2)

Usage:
  bun scripts/compile-plan.js index  --project <dir> [--module <dir>]... [--out <dir>]
  bun scripts/compile-plan.js plan   --project <dir> [--out <dir>] [options]
  bun scripts/compile-plan.js bench  --project <dir> [--out <dir>] [--iterations 3] [--sweep 5,25,100,400]
  bun scripts/compile-plan.js report --project <dir> [--out <dir>]
  bun scripts/compile-plan.js probe  --project <dir> --file <path.java> [--file <path.java>]...
  bun scripts/compile-plan.js all    --project <dir> [--module <dir>]... [--out <dir>] [options]

Steps:
  index   index every module into <out>/index/<module>/{classes,imports,type-refs,module}.json
  plan    compute the SCC/layer/group plan from that index into <out>/plan.json and <out>/plan.md
  bench   compile the plan's groups and compare them with one batch (P2.2); needs plan.json
  report  merge plan + bench into <out>/report.json and <out>/report.md (the pasteable artefact)
  probe   parse the given source files with the engine's reader and say whether each is readable; the
          one-file loop for a file the index refuses (exit 3 when one fails, the same as the index step)
  all     index, plan, bench (the plan's group size), report

Options:
  --project <dir>        the project root (required)
  --module <dir>         a module directory; repeatable, and overrides module discovery
  --out <dir>            temp output (default <project>/.tmp/jcodebuddy-compile-plan)
  --maven-root <dir>     the directory holding the aggregator pom, when it is not the project root:
                         discovery follows that pom's <modules>, and the classpath step runs Maven there
  --bisect               probe: report the line range of the smallest member that fails to parse
  --classpaths <file>    a JSON map of module name to classpath, instead of deriving it from the POMs
  --cold                 bench: skip the warm-up, so the run is the first compile of the process (JIT included)
  --no-syntax-check      index: accept OpenRewrite's recovered trees (F-34 guard off, ~24% faster parse)
  --from-source          plan/all: plan from the source index (OpenRewrite) instead of the compiled ledger;
                         opt-in, for the facts a class file cannot carry (spans, written member text)
  --from-compiled        plan/all: the default; kept so an old command line still reads the same. Without a
                         ledger the first run bootstraps one with a single ECJ compile
                         every checksum re-verified; skips the index pass entirely
  --skip-build           reuse the tool's target/classes instead of running Maven
  --allow-unreadable     write the index even when a source file could not be read
  --max-groups <n>       at most this many groups in the plan (default ${PLAN_DEFAULTS.maxGroups})
  --min-group-files <n>  merge a group below this into a neighbour in the same layer (default ${PLAN_DEFAULTS.minGroupFiles})
  --max-group-files <n>  the most files one group may hold (default ${PLAN_DEFAULTS.maxGroupFiles})
  --max-scc <n>          an SCC above this becomes one stubs group (default ${PLAN_DEFAULTS.maxScc})
  --overhead-ms <n>      estimate: fixed cost per group (default ${ESTIMATE_DEFAULTS.overheadMs})
  --files-per-ms <n>     estimate: milliseconds per file (default ${ESTIMATE_DEFAULTS.filesPerMs})
  --bytes-per-ms <n>     estimate: milliseconds per byte (default ${ESTIMATE_DEFAULTS.bytesPerMs})
  --iterations <n>       bench: measured runs after one warm-up (default 3)
  --modes <list>         bench: one-batch,sequential-groups (default both; parallel-* is P3)
  --sweep <list>         bench: measure several --min-group-files values, e.g. 5,25,100,400 (P2.2's curve)
  --label <text>         record this run under this label in <out>/measurements.md (default: UTC timestamp)
  --quiet                print only the output paths
  --help                 print this text

The classpath a bench needs is derived from each module's POM; nothing here asks for one.
The plan's estimate is a hint, not a measurement: the bench replaces it with measured numbers.
`

// ── command line ────────────────────────────────────────────────────────────────────────────────

function requireValue(argv, at, flag) {
  const value = argv[at]
  if (value === undefined || value.startsWith('--')) throw new Error(`${flag} needs a value`)
  return value
}

function number(value, flag) {
  const parsed = Number(value)
  if (!Number.isFinite(parsed) || parsed < 0) throw new Error(`${flag} needs a non-negative number, got ${value}`)
  return parsed
}

function options(argv) {
  const command = argv[0]
  if (!command || command === '--help' || command === '-h') {
    process.stdout.write(HELP)
    process.exit(0)
  }
  if (!['index', 'plan', 'all', 'bench', 'report', 'probe'].includes(command)) {
    throw new Error(`unknown subcommand: ${command}\n${HELP}`)
  }
  const opts = {
    command,
    project: null,
    modules: [],
    out: null,
    skipBuild: false,
    allowUnreadable: false,
    quiet: false,
    label: null,
    noSyntaxCheck: false,
    fromCompiled: false,
    fromSource: false,
    cold: false,
    mavenRoot: null,
    classpathsFile: null,
    files: [],
    plan: { ...PLAN_DEFAULTS },
    iterations: 3,
    modes: ['one-batch', 'sequential-groups'],
    sweep: [],
  }
  for (let at = 1; at < argv.length; at++) {
    const flag = argv[at]
    if (flag === '--project') opts.project = resolve(requireValue(argv, ++at, flag))
    else if (flag === '--module') opts.modules.push(resolve(requireValue(argv, ++at, flag)))
    else if (flag === '--out') opts.out = resolve(requireValue(argv, ++at, flag))
    else if (flag === '--skip-build') opts.skipBuild = true
    else if (flag === '--allow-unreadable') opts.allowUnreadable = true
    else if (flag === '--quiet') opts.quiet = true
    else if (flag === '--label') opts.label = requireValue(argv, ++at, flag)
    else if (flag === '--file') opts.files.push(resolve(requireValue(argv, ++at, flag)))
    else if (flag === '--bisect') opts.bisect = true
    else if (flag === '--no-syntax-check') opts.noSyntaxCheck = true
    else if (flag === '--from-compiled') opts.fromCompiled = true
    else if (flag === '--from-source') opts.fromSource = true
    else if (flag === '--cold') opts.cold = true
    else if (flag === '--maven-root') opts.mavenRoot = resolve(requireValue(argv, ++at, flag))
    else if (flag === '--classpaths') opts.classpathsFile = resolve(requireValue(argv, ++at, flag))
    else if (flag === '--max-groups') opts.plan.maxGroups = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--min-group-files') opts.plan.minGroupFiles = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--max-group-files') opts.plan.maxGroupFiles = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--max-scc') opts.plan.maxScc = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--overhead-ms') opts.plan.overheadMs = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--files-per-ms') opts.plan.filesPerMs = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--bytes-per-ms') opts.plan.bytesPerMs = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--iterations') opts.iterations = number(requireValue(argv, ++at, flag), flag)
    else if (flag === '--modes') opts.modes = requireValue(argv, ++at, flag).split(',').map((mode) => mode.trim()).filter(Boolean)
    else if (flag === '--sweep') {
      opts.sweep = requireValue(argv, ++at, flag).split(',')
        .map((value) => number(value.trim(), flag))
        .filter((value) => Number.isInteger(value) && value > 0)
    } else if (flag === '--help' || flag === '-h') {
      process.stdout.write(HELP)
      process.exit(0)
    } else throw new Error(`unknown argument: ${flag}\n${HELP}`)
  }
  if (!opts.project) throw new Error(`--project is required\n${HELP}`)
  if (!existsSync(opts.project)) throw new Error(`--project is not a directory: ${opts.project}`)
  if (!Number.isInteger(opts.iterations) || opts.iterations < 1) {
    throw new Error(`--iterations needs a positive integer, got ${opts.iterations}`)
  }
  for (const mode of opts.modes) {
    if (mode.startsWith('parallel-')) {
      throw new Error(`mode '${mode}' arrives with P3's executor; this build measures one-batch and `
        + 'sequential-groups')
    }
    if (!['one-batch', 'sequential-groups'].includes(mode)) {
      throw new Error(`unknown bench mode '${mode}': one-batch or sequential-groups`)
    }
  }
  if (opts.sweep.length === 0 && argv.includes('--sweep')) {
    throw new Error('--sweep needs at least one positive integer, e.g. --sweep 5,25,100,400')
  }
  opts.out = opts.out ?? join(opts.project, '.tmp', 'jcodebuddy-compile-plan')
  return opts
}

// ── shared output plumbing ──────────────────────────────────────────────────────────────────────

/**
 * Creates the temp output directory. **This is the whole of its job** — the tool reads sources and writes
 * derived output, and it never touches the project's version control: no `.gitignore`, no `git` command, no
 * commit check. Whether a `temp/` directory is ignored is the project owner's decision, not this tool's.
 *
 * <p>The default location is {@code <project>/.tmp/jcodebuddy-compile-plan/}: inside the project (the output
 * describes that project) and not under {@code target/}, because {@code mvn clean} deletes {@code target/} and
 * a 3,000-file index is expensive to rebuild.</p>
 */
function ensureOut(out) {
  mkdirSync(out, { recursive: true })
  return out
}

// ── the Java step ───────────────────────────────────────────────────────────────────────────────

/** The toolchain is resolved only for `index`/`all`: `plan` must stay a pure function of the index files. */
async function toolchain() {
  return import('./lib/toolchain.js')
}

/**
 * Builds `jcodebuddy-compile-plan` and its reactor dependencies, then returns the classpath to run it.
 *
 * <p>The three modules' own {@code target/classes} come <strong>first</strong>, and the {@code jcodebuddy-*}
 * jars are removed from the resolved dependency list. Reason, measured: an installed snapshot in
 * {@code ~/.m2} can be older than this tree, and a test run that resolved {@code jcodebuddy-core} from the
 * repository failed with {@code NoSuchMethodError} on a method that existed in the source it had just
 * compiled. A tool that measures a tree must run that tree's classes.</p>
 */
async function buildTool(out, skipBuild, quiet) {
  const { envWith, repoRoot, resolveJdk25, resolveMaven, run } = await toolchain()
  const root = repoRoot()
  const jdk = resolveJdk25()
  const maven = resolveMaven()
  const env = envWith(jdk)
  ensureOut(out)
  if (!quiet) progress('build', `tool classpath (${maven.distribution}, ${jdk.home.split(/[\\/]/).pop()})`)

  if (!skipBuild) {
    if (!quiet) progress('build', 'jcodebuddy-compile-plan: Maven package (offline)')
    const build = run(maven.command, ['-o', '-q', '-pl', ':jcodebuddy-compile-plan', '-am', 'package',
      '-DskipTests'], { cwd: root, env, stdio: quiet ? 'ignore' : 'inherit' })
    if (build.status !== 0) throw new Error(`building jcodebuddy-compile-plan failed (exit ${build.status})`)
  }

  const classpathFile = join(out, 'tool-classpath.txt')
  const deps = run(maven.command, ['-o', '-q', '-pl', ':jcodebuddy-compile-plan', '-am',
    'dependency:build-classpath', `-Dmdep.outputFile=${classpathFile}`],
    { cwd: root, env, stdio: quiet ? 'ignore' : 'inherit' })
  if (deps.status !== 0 || !existsSync(classpathFile)) {
    throw new Error(`could not resolve jcodebuddy-compile-plan's classpath (exit ${deps.status})`)
  }
  const reactorClasses = TOOL_MODULES.map((module) => join(MODULE_DIR, module, 'target', 'classes'))
  for (const classes of reactorClasses) {
    if (!existsSync(classes)) throw new Error(`missing ${classes}: run the build without --skip-build`)
  }
  const dependencies = readFileSync(classpathFile, 'utf8')
    .trim()
    .split(delimiter)
    .filter((entry) => entry && !/jcodebuddy-(core|compile)/.test(basename(entry)))
  return { java: jdk.java, env, root, classpath: [...reactorClasses, ...dependencies].join(delimiter) }
}

async function runIndexer(opts) {
  if (!opts.quiet) progress('index', `preparing the indexer (Maven${opts.skipBuild ? ' skipped' : ', offline'})`)
  const tool = await buildTool(opts.out, opts.skipBuild, opts.quiet)
  const args = ['-cp', tool.classpath, MAIN_CLASS, '--project', opts.project, '--out', opts.out]
  if (opts.mavenRoot) args.push('--maven-root', opts.mavenRoot)
  for (const module of opts.modules) args.push('--module', module)
  if (opts.allowUnreadable) args.push('--allow-unreadable')
  if (opts.noSyntaxCheck) args.push('--no-syntax-check')
  if (opts.quiet) args.push('--quiet')
  const { run } = await toolchain()
  const result = run(tool.java, args, { cwd: tool.root, env: tool.env, stdio: opts.quiet ? 'ignore' : 'inherit' })
  return result.status ?? 1
}

/**
 * The files a run could not use, as its last block: unreadable sources and duplicate types.
 *
 * <p>Paths appear here and nowhere else — in a report they would name the project's sources, but a person who
 * has to fix one file needs to know which file, and the end of the log is the block that is easy to leave out
 * of a paste. Both lists are also on disk ({@code index/unreadable.txt}, {@code duplicates.txt}) so a later
 * command prints them again.</p>
 */
function printProblemFiles(out) {
  const blocks = []
  const unreadable = join(out, 'index', 'unreadable.txt')
  if (existsSync(unreadable)) {
    const lines = readFileSync(unreadable, 'utf8').split(/\r?\n/).filter((line) => line.trim() !== '')
    if (lines.length > 0) {
      const block = ['files the index could not read:']
      for (const line of lines) {
        const tab = line.indexOf('\t')
        if (tab < 0) {
          block.push(`  ${line}`)
        } else {
          block.push(`  ${line.slice(0, tab)}`)
          block.push(`    reason: ${line.slice(tab + 1)}`)
        }
      }
      blocks.push(block)
    }
  }
  const duplicates = join(out, 'duplicates.txt')
  if (existsSync(duplicates)) {
    const lines = readFileSync(duplicates, 'utf8').split(/\r?\n/).filter((line) => line.trim() !== '')
    if (lines.length > 0) {
      blocks.push(['types declared by more than one module (check whether the copy belongs):', ...lines.map((line) => `  ${line}`)])
    }
  }
  if (blocks.length === 0) return 0
  process.stderr.write('\n')
  process.stderr.write('--- files the run could not use (omit this block when pasting) ---\n')
  let count = 0
  for (const block of blocks) {
    for (const line of block) {
      process.stderr.write(`${line}\n`)
      count++
    }
    process.stderr.write('\n')
  }
  process.stderr.write('--- end of problem files ---\n')
  return count
}

/**
 * One progress line per phase, on stderr, so a long step never looks like a hang.
 *
 * <p>stdout carries the summary a caller parses; these lines are for the person watching. The heavy steps
 * print their own finer progress (the indexer per 250 files, the bench per module), so this is the phase
 * marker around them.</p>
 */
function progress(step, message) {
  process.stderr.write(`[${step}] ${message}\n`)
}

/**
 * Records one pipeline step's wall time in `<out>/pipeline.json`, merged with the steps already recorded.
 *
 * <p>Separate steps are separate processes, so no single one can report the others; the file is what lets
 * `report` show where the time went across `index → plan → bench → report`. It is a measurement, rewritten on
 * every run, and deliberately not part of any table whose bytes are compared.</p>
 */
function recordStep(out, name, millis) {
  const file = join(out, 'pipeline.json')
  let steps = {}
  if (existsSync(file)) {
    try {
      steps = JSON.parse(readFileSync(file, 'utf8')).steps ?? {}
    } catch {
      steps = {}
    }
  }
  steps[name] = { ms: Math.round(millis) }
  writeFileSync(file, `${JSON.stringify({ steps }, null, 2)}\n`, 'utf8')
}

/**
 * `probe`: parse specific files with the engine's reader and say whether each is readable.
 *
 * <p>The index parses a whole module, so one file that defeats the parser costs a module re-index per attempt
 * to narrow it. This runs the same {@code SourceReader} on the files given, which is the loop for bisecting a
 * single suspect construct: a second per try, not minutes.</p>
 */
async function runProbe(opts) {
  if (opts.files.length === 0) {
    throw new Error('probe needs at least one --file <path.java>')
  }
  const tool = await buildTool(opts.out, opts.skipBuild, opts.quiet)
  const { run } = await toolchain()
  const args = ['-cp', tool.classpath, 'hr.hrg.jcodebuddy.compile.plan.ParseProbeMain']
  for (const file of opts.files) args.push('--file', file)
  if (opts.bisect) args.push('--bisect')
  const result = run(tool.java, args, { cwd: tool.root, env: tool.env, stdio: opts.quiet ? 'ignore' : 'inherit' })
  return result.status ?? 1
}

// ── the plan step ───────────────────────────────────────────────────────────────────────────────

/**
 * Every indexed module, as the model's input.
 *
 * <p>It reads the tool's own derived output with a plain directory walk, deliberately not
 * {@code scripts/lib/file-walk/}: that walker skips what the project's {@code .gitignore} covers, and a project
 * that ignores its temp folder would then make this tool unable to read back what it just wrote. The tree read
 * here is our own output, a few kilobytes per module, so there is nothing to skip.</p>
 */
function readIndexedModels(out) {
  const indexRoot = join(out, 'index')
  if (!existsSync(indexRoot)) {
    throw new Error(`no index at ${indexRoot}: run \`bun scripts/compile-plan.js index --project ...\` first`)
  }
  const classesFiles = []
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true }).sort((left, right) => left.name.localeCompare(right.name))) {
      const path = join(dir, entry.name)
      if (entry.isDirectory()) walk(path)
      else if (entry.name === 'classes.json') classesFiles.push(path)
    }
  }
  walk(indexRoot)
  if (classesFiles.length === 0) throw new Error(`no classes.json under ${indexRoot}: the index step wrote nothing`)
  return classesFiles.map((file) => {
    const dir = dirname(file)
    const index = JSON.parse(readFileSync(file, 'utf8'))
    const importsFile = join(dir, 'imports.json')
    const referencesFile = join(dir, 'type-refs.json')
    const moduleFile = join(dir, 'module.json')
    if (!existsSync(referencesFile)) {
      throw new Error(`${file} has no type-refs.json beside it; the index step writes all three tables, so `
        + 'this module was indexed by something else and a plan cannot be computed from it')
    }
    // `module.json` is the complete compilation-unit list, which is what makes a `package-info.java` a unit:
    // the class index cannot hold one, because it is keyed by FQN. It also carries the module's place in the
    // project and its production roots, which the executor needs to resolve a path back to a file.
    let files
    let root
    let sourceRoots
    let unreadablePackages
    let indexBytes = 0
    for (const table of ['classes.json', 'imports.json', 'type-refs.json', 'module.json']) {
      const tableFile = join(dir, table)
      if (existsSync(tableFile)) indexBytes += statSync(tableFile).size
    }
    if (existsSync(moduleFile)) {
      const table = JSON.parse(readFileSync(moduleFile, 'utf8'))
      if (table.format !== 1) {
        throw new Error(`${moduleFile} has format ${table.format}; this build understands only 1`)
      }
      files = Array.isArray(table.files) ? table.files : []
      root = typeof table.root === 'string' ? table.root : undefined
      sourceRoots = Array.isArray(table.sourceRoots) ? table.sourceRoots : undefined
      unreadablePackages = Array.isArray(table.unreadablePackages) ? table.unreadablePackages : undefined
    }
    return {
      moduleName: index.module || basename(dir),
      modulePrefix: dir,
      index,
      imports: existsSync(importsFile) ? JSON.parse(readFileSync(importsFile, 'utf8')).imports ?? {} : {},
      typeRefs: JSON.parse(readFileSync(referencesFile, 'utf8')),
      ...(files ? { files } : {}),
      ...(typeof root === 'string' ? { root } : {}),
      ...(sourceRoots ? { sourceRoots } : {}),
      ...(unreadablePackages ? { unreadablePackages } : {}),
      indexBytes,
    }
  })
}

/**
 * Writes one plan (the reported one, or a group-size variant) as `plan.json` + `plan.md`.
 *
 * <p>No size bound here: `plan.json` is the **executor's** input, and it carries every group's unit paths, so
 * a 3,000-file module is ~150 KB of paths that an executor needs and a person never pastes. The ~40 KB bound
 * (§ 4.3) is on `report.json`, which is the artefact a session reads; `runReport` enforces it there.</p>
 */
function writePlanArtifacts(outDir, grouping, planOptions, { markdown = true } = {}) {
  const json = `${JSON.stringify({ grouping }, null, 2)}\n`
  mkdirSync(outDir, { recursive: true })
  const jsonFile = join(outDir, 'plan.json')
  writeFileSync(jsonFile, json, 'utf8')
  const markdownFile = markdown ? join(outDir, 'plan.md') : null
  if (markdownFile) writeFileSync(markdownFile, renderPlan(grouping, planOptions), 'utf8')
  return { jsonFile, markdownFile, bytes: Buffer.byteLength(json, 'utf8') }
}

/**
 * Writes {@code duplicates.txt}: every type declared by more than one module, with the modules and the files.
 *
 * <p>The plan accepts a cross-module duplicate (each module compiles on its own) and counts it, but a
 * duplicate is also the signature of a copied class, and a person has to see *which* files to judge it. The
 * list is a side file printed as the run's last block, so no report carries a path while the person fixing it
 * has the full path and module of each declaration.</p>
 */
function writeDuplicateList(out, models, opts) {
  const byFqn = new Map()
  for (const model of models) {
    const moduleRoot = join(opts.project, typeof model.root === 'string' ? model.root : model.moduleName)
    for (const [fqn, entry] of Object.entries(model.index.classes ?? {})) {
      const list = byFqn.get(fqn) || []
      list.push({ module: String(model.moduleName), path: join(moduleRoot, entry.path ?? '') })
      byFqn.set(fqn, list)
    }
  }
  const lines = []
  let types = 0
  for (const [fqn, declarations] of [...byFqn].sort(([left], [right]) => left.localeCompare(right))) {
    if (declarations.length < 2) continue
    if (new Set(declarations.map((declaration) => declaration.module)).size < 2) continue
    types++
    lines.push(fqn)
    const ordered = [...declarations].sort((left, right) => left.module.localeCompare(right.module)
      || left.path.localeCompare(right.path))
    for (const declaration of ordered) {
      lines.push(`  ${declaration.module}  ${declaration.path}`)
    }
  }
  writeFileSync(join(out, 'duplicates.txt'), lines.length > 0 ? `${lines.join('\n')}\n` : '', 'utf8')
  return types
}

function runPlan(opts) {
  const models = opts.fromSource
    ? readIndexedModels(opts.out)
    : (opts.compiledModels ?? readCompiledModels(opts))
  const grouping = plan(models, opts.plan)
  const duplicates = writeDuplicateList(opts.out, models, opts)
  const { jsonFile, markdownFile, bytes } = writePlanArtifacts(opts.out, grouping, opts)
  if (!opts.quiet) {
    const graph = grouping.graph
    process.stdout.write(`plan: ${grouping.modules.length} module(s), ${graph.units} units, ${graph.edges} `
      + `edges (${graph.selfEdges} self, ${graph.crossModuleEdges} cross-module), ${grouping.scc.cyclicCount} `
      + `cycle(s), ${grouping.groups.length} group(s)\n`)
    process.stdout.write(`plan: ${grouping.layers.count} layer(s), max parallel width `
      + `${grouping.layers.maxParallelWidth}, critical path ${grouping.planning.criticalPathGroups} group(s), `
      + `estimated wall ${grouping.planning.estimatedWallMs} ms (hint)\n`)
    if (grouping.planning.needsStubs.length > 0) {
      process.stdout.write(`plan: needs stubs for ${grouping.planning.needsStubs.join(', ')} (P2.3)\n`)
    }
    if (duplicates > 0) {
      const types = (grouping.planning.duplicateTypes ?? []).map((entry) => `${entry.fqn} (${entry.modules.join(', ')})`)
      process.stdout.write(`plan: ${duplicates} type(s) are declared by more than one module — legal, resolved `
        + `per module; check whether each copy belongs: ${types.join('; ')}\n`)
      process.stdout.write(`plan: their files are listed at the end of this run (and in `
        + `${join(opts.out, 'duplicates.txt')})\n`)
    }
    if (grouping.planning.unreadableCount > 0) {
      process.stdout.write(`plan: ${grouping.planning.unreadableCount} package(s) have files that could not be `
        + `parsed (${grouping.planning.unreadablePackages.join(', ')}); their types are missing\n`)
    }
    process.stdout.write(`plan: wrote ${jsonFile} and ${markdownFile} (${bytes} bytes; the executor's input, `
      + 'unbounded; report.json is the bounded artefact)\n')
  }
  return { jsonFile, markdownFile, grouping, bytes, duplicates }
}

// ── the bench step (P2) ─────────────────────────────────────────────────────────────────────────

/**
 * Each module's dependency classpath, derived from its POM.
 *
 * <p>The benchmark compiles modules, so it needs their classpaths, and a person should not have to hand them
 * over: `module.json` records where each module sits in the project, and {@code scripts/lib/maven-classpath.js}
 * asks Maven for the rest. The map is written once and shared by every group-size variant, because the
 * grouping changes the groups, never the dependencies.</p>
 */
function moduleClasspaths(grouping, opts) {
  const map = {}
  for (const module of grouping.modules) {
    const moduleRoot = join(opts.project, module.root ?? module.name)
    // Where Maven should run for this module. `--maven-root` is the answer when the aggregator is not the
    // project root (a core module at the root with the aggregator in `modules_parent/` is legal Maven and
    // exactly that shape); without it, the project root is used only when its pom actually lists modules,
    // and otherwise the nearest aggregator above the module. Null asks the module directly (`-f`).
    let mavenRoot = opts.mavenRoot
    if (!mavenRoot) {
      const projectPom = join(opts.project, 'pom.xml')
      mavenRoot = existsSync(projectPom) && /<modules\b/.test(readFileSync(projectPom, 'utf8'))
        ? opts.project
        : aggregatorRoot(moduleRoot)
    }
    if (mavenRoot && !existsSync(join(mavenRoot, 'pom.xml'))) {
      throw new Error(`--maven-root ${mavenRoot} has no pom.xml; it must be the directory holding the `
        + 'aggregator pom')
    }
    const safe = String(module.name).replace(/[^A-Za-z0-9._-]/g, '_')
    if (!opts.quiet) progress('classpath', `module ${module.name}: asking Maven for its dependencies`)
    const resolved = resolveProjectClasspath({
      project: mavenRoot === moduleRoot ? null : mavenRoot,
      module: moduleRoot,
      out: join(opts.out, 'bench', 'classpaths'),
      name: safe,
      quiet: opts.quiet,
    })
    map[module.name] = resolved.classpath
  }
  return map
}

/**
 * `bench`: compile the plan's groups and compare them with one batch — P2.2's measurement.
 *
 * <p>With `--sweep`, it measures several `--min-group-files` values and records the curve P2.2 asks for:
 * the smallest value whose wall time is within 2 % of the best. Each value gets its own plan, so a run is
 * always a plan that could be executed, not an estimate.</p>
 */
async function runBench(opts) {
  const planFile = join(opts.out, 'plan.json')
  if (!existsSync(planFile)) {
    throw new Error(`no ${planFile}: run the \`plan\` step first — the bench measures a plan, it does not guess one`)
  }
  const planJson = JSON.parse(readFileSync(planFile, 'utf8'))
  const reported = planJson.grouping ?? planJson
  // The bench re-plans for each sweep value, so it needs the same source the plan used: the compiled ledger by
  // default, the index only when that was the opt-in path.
  const models = opts.compiledModels
    ?? (opts.fromSource ? readIndexedModels(opts.out) : compiledModelsOrNull(opts))
  if (!models) {
    throw new Error(`the bench needs the source its plan came from: a compiled ledger (re-run \`plan\`) or the `
      + `index (${opts.compiledReason ?? 'no ledger'})`)
  }
  const values = opts.sweep.length > 0
    ? opts.sweep
    : [reported.planning?.minGroupFiles ?? opts.plan.minGroupFiles]
  const { run } = await toolchain()
  if (!opts.quiet) progress('bench', 'building the bench (Maven, offline unless --skip-build)')
  const tool = await buildTool(opts.out, opts.skipBuild, opts.quiet)
  const benchRoot = join(opts.out, 'bench')
  mkdirSync(benchRoot, { recursive: true })

  // `--classpaths` is the escape hatch for a layout Maven cannot describe: a JSON map of module name to
  // classpath, exactly what the Java side takes. Without it, the map is derived from each module's POM.
  const classpaths = opts.classpathsFile
    ? JSON.parse(readFileSync(opts.classpathsFile, 'utf8'))
    : moduleClasspaths(reported, opts)
  const classpathFile = join(benchRoot, 'classpaths.json')
  writeFileSync(classpathFile, `${JSON.stringify(classpaths, null, 2)}\n`, 'utf8')

  const curve = []
  for (const value of values) {
    const grouping = plan(models, { ...opts.plan, minGroupFiles: value })
    const dir = join(benchRoot, `min${value}`)
    const { jsonFile } = writePlanArtifacts(dir, grouping, { ...opts, plan: { ...opts.plan, minGroupFiles: value } },
      { markdown: false })
    if (!opts.quiet) {
      progress('bench', `min-group-files ${value}: ${grouping.groups.length} group(s) over `
        + `${grouping.layers.count} layer(s); compiling ${grouping.graph.units} unit(s) per mode, `
        + `${opts.iterations} measured run(s) after one warm-up`)
    }
    const args = ['-cp', tool.classpath, 'hr.hrg.jcodebuddy.compile.plan.CompilePlanBenchMain',
      '--project', opts.project,
      '--plan', jsonFile,
      '--out', dir,
      '--classpaths', classpathFile,
      '--ledger', join(opts.out, 'compiled'),
      '--index', join(opts.out, 'index'),
      '--iterations', String(opts.iterations),
      '--modes', opts.modes.join(',')]
    if (opts.cold) args.push('--cold')
    if (opts.quiet) args.push('--quiet')
    const measured = run(tool.java, args, { cwd: tool.root, env: tool.env, stdio: opts.quiet ? 'ignore' : 'inherit' })
    if (measured.status !== 0) process.exit(measured.status ?? 1)
    const modes = {}
    for (const mode of opts.modes) {
      const resultFile = join(dir, `bench-${mode}.json`)
      if (!existsSync(resultFile)) {
        throw new Error(`the bench wrote no ${resultFile}: the Java bench and this script disagree about modes`)
      }
      modes[mode] = JSON.parse(readFileSync(resultFile, 'utf8'))
    }
    curve.push({ minGroupFiles: value, groups: grouping.groups.length, modes })
  }
  writeFileSync(join(benchRoot, 'curve.json'), `${JSON.stringify(curve, null, 2)}\n`, 'utf8')

  if (!opts.quiet) {
    for (const point of curve) {
      const row = Object.entries(point.modes)
        .map(([mode, result]) => `${mode} ${result.wallMs} ms`).join(', ')
      process.stdout.write(`bench: min-group-files ${point.minGroupFiles}: ${row}\n`)
    }
    process.stdout.write(`bench: wrote ${join(benchRoot, 'curve.json')}\n`)
  }
  return { root: benchRoot, curve }
}

// ── the measurement record ─────────────────────────────────────────────────────────────────────

/**
 * Appends one run's numbers to `<out>/measurements.json` and renders `<out>/measurements.md`.
 *
 * <p>The report is per-run (the next run overwrites it); this is the comparison record. One compact row per
 * run, labelled by `--label` (or the UTC timestamp), with the volumes and the timings that decide an
 * optimisation: source/index/class bytes, the index pass's read/parse/write split, the compile's I/O split, the
 * modes' wall times and whether the bytes matched. Numbers only — no project file, no project name: a row is
 * comparable across projects and safe to paste.</p>
 *
 * <p>A repeat of the same label replaces that row, so re-running a label after a fix does not need a new one;
 * a different label adds one. The file survives `mvn clean` with the rest of {@code .tmp}.</p>
 */
function recordMeasurement(opts, report) {
  const { grouping, timings } = report
  const label = opts.label ?? `auto ${new Date().toISOString().slice(0, 16).replace('T', ' ')}Z`
  const modes = (timings.modes ?? []).map((mode) => ({
    mode: mode.mode,
    threads: mode.threads,
    wallMs: mode.wallMs,
    cpuMs: mode.cpuMs,
    sourceBytes: mode.io?.sourceBytes ?? 0,
    classBytes: mode.io?.classBytes ?? 0,
    readSourceMs: mode.io?.readSourceMs ?? 0,
    setupMs: mode.io?.setupMs ?? 0,
    compareClassesMs: mode.io?.compareClassesMs ?? 0,
    writeClassesMs: mode.io?.writeClassesMs ?? 0,
    phasesMs: mode.phasesMs ?? {},
  }))
  const entry = {
    label,
    at: new Date().toISOString(),
    modules: grouping.modules?.length ?? 0,
    units: grouping.graph?.units ?? 0,
    types: (grouping.modules ?? []).reduce((total, module) => total + (module.types ?? 0), 0),
    sourceBytes: timings.volumes?.sourceBytes ?? 0,
    indexBytes: timings.volumes?.indexBytes ?? 0,
    classBytes: timings.volumes?.classBytes ?? 0,
    classes: timings.volumes?.classes ?? 0,
    classToSourceRatio: timings.volumes?.classToSourceRatio ?? 0,
    cycleCount: grouping.scc?.cyclicCount ?? 0,
    largestScc: grouping.scc?.largest?.[0]?.size ?? 0,
    groups: grouping.groups?.length ?? 0,
    layers: grouping.layers?.count ?? 0,
    index: timings.indexWork ?? null,
    steps: timings.steps ?? {},
    modes,
    verification: timings.verification ?? {},
  }
  const file = join(opts.out, 'measurements.json')
  let runs = []
  if (existsSync(file)) {
    try {
      runs = JSON.parse(readFileSync(file, 'utf8')).runs ?? []
    } catch {
      runs = []
    }
  }
  const existing = runs.findIndex((run) => run.label === label)
  if (existing >= 0) runs[existing] = entry
  else runs.push(entry)
  // Bounded history: a development loop can run this many times. Auto-labelled rows (a default label) are the
  // first to go, so the labels a person chose survive.
  while (runs.length > 50) {
    const auto = runs.findIndex((run) => run.label.startsWith('auto '))
    runs.splice(auto >= 0 ? auto : 0, 1)
  }
  writeFileSync(file, `${JSON.stringify({ format: 1, runs }, null, 2)}\n`, 'utf8')
  const markdown = join(opts.out, 'measurements.md')
  writeFileSync(markdown, renderMeasurements(runs), 'utf8')
  return { file, markdown, label }
}

/** The Markdown table of every recorded run — the "side" artefact a person compares optimisations with. */
function renderMeasurements(runs) {
  const mb = (bytes) => (bytes / (1024 * 1024)).toFixed(1)
  const lines = []
  lines.push('# Compile-plan measurements')
  lines.push('')
  lines.push('One row per recorded run (`report --label <text>`), numbers only — no project or file name, so a')
  lines.push('row is comparable across projects and safe to paste. Compare an optimisation by the column it is')
  lines.push('supposed to move, not by the total: `index parse` for I1/I2/I3, `class compare/write` for C1/C3,')
  lines.push('`classpath+build` (= steps.index − index total) for O1/O2, `index MB` for M1/I6.')
  lines.push('')
  lines.push('| label | units | source MB | index MB | class MB | index ms | read | parse | write | refs '
    + '| classpath+build ms | one-batch ms | grouped ms | class/source | bytes equal |')
  lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |')
  for (const run of runs) {
    const index = run.index ?? {}
    const oneBatch = run.modes.find((mode) => mode.mode === 'one-batch')
    const grouped = run.modes.find((mode) => mode.mode === 'sequential-groups')
    const stepIndex = run.steps?.index?.ms ?? 0
    const overhead = Math.max(0, stepIndex - (index.totalMs ?? 0))
    lines.push(`| ${cell(run.label)} | ${run.units} | ${mb(run.sourceBytes)} | ${mb(run.indexBytes)} `
      + `| ${mb(run.classBytes)} | ${index.totalMs ?? 0} | ${index.readMs ?? 0} | ${index.parseMs ?? 0} `
      + `| ${index.writeIndexMs ?? 0} | ${index.refsMs ?? 0} | ${overhead} `
      + `| ${oneBatch?.wallMs ?? 0} | ${grouped?.wallMs ?? 0} `
      + `| ${run.classToSourceRatio} | ${run.verification?.classBytesEqual ?? 'n/a'} |`)
  }
  lines.push('')
  return `${lines.join('\n')}\n`
}

// ── the report step (P2) ───────────────────────────────────────────────────────────────────────

/** The mode order the report prints: the baseline first, then what it is compared with. */
const MODE_ORDER = ['one-batch', 'sequential-groups', 'parallel-t2', 'parallel-t4', 'parallel-t8', 'parallel-t16']

/**
 * The grouping as the pasteable artefact carries it: counts and estimates, never a unit path, and at most
 * the 20 slowest groups — § 4.3 says the report shows the slowest 20 and stays under ~40 KB, and the full
 * group list (with the paths an executor needs) is in `plan.json`.
 */
function pasteableGrouping(grouping) {
  const slowest = [...grouping.groups]
    .sort((left, right) => right.estimatedMs - left.estimatedMs || left.id.localeCompare(right.id))
    .slice(0, 20)
    .map(({ paths, ...group }) => group)
  return {
    ...grouping,
    // `root` and `sourceRoots` are executor data (where a unit path resolves from); a pasted report carries
    // counts, module names and package names only.
    modules: grouping.modules.map(({ root, sourceRoots, ...module }) => module),
    groups: slowest,
    planning: { ...grouping.planning, groupCount: grouping.groups.length },
  }
}

function normaliseModes(measured) {
  const modes = MODE_ORDER.filter((mode) => measured[mode]).map((mode) => ({ ...measured[mode] }))
  const baseline = modes.find((mode) => mode.mode === 'one-batch')
  for (const mode of modes) {
    mode.speedup = baseline && baseline.wallMs > 0
      ? Number((baseline.wallMs / Math.max(1, mode.wallMs)).toFixed(2))
      : 1
    mode.efficiency = Number((mode.speedup / Math.max(1, mode.threads || 1)).toFixed(2))
  }
  return modes
}

function mergeVerification(modes) {
  const verification = modes.map((mode) => mode.verification).filter(Boolean)
  return {
    diagnosticsEqual: verification.every((entry) => entry.diagnosticsEqual),
    classBytesEqual: verification.every((entry) => entry.classBytesEqual),
    classesCompared: verification.reduce((max, entry) => Math.max(max, entry.classesCompared ?? 0), 0),
    missingClasses: verification.reduce((sum, entry) => sum + (entry.missingClasses ?? 0), 0),
    extraClasses: verification.reduce((sum, entry) => sum + (entry.extraClasses ?? 0), 0),
  }
}

/**
 * `report`: merge the plan and the bench into the two-section artefact (§ 4.3).
 *
 * <p>The grouping comes from `plan.json` and the timings from `bench/curve.json`, so the two can never
 * disagree about what was measured. What a person pastes is this file; what an executor reads is
 * `plan.json`, which is why the unit paths are dropped here and kept there.</p>
 */
function runReport(opts) {
  const planFile = join(opts.out, 'plan.json')
  if (!existsSync(planFile)) {
    throw new Error(`no ${planFile}: run the \`plan\` step first`)
  }
  const parsed = JSON.parse(readFileSync(planFile, 'utf8'))
  const grouping = parsed.grouping ?? parsed
  // The bench is optional here on purpose: the volumes and the index timings are worth recording even when a
  // grouped compile could not finish (an unreadable file whose types are referenced does that), and the report
  // says which numbers are missing instead of inventing them.
  const curveFile = join(opts.out, 'bench', 'curve.json')
  const benchRan = existsSync(curveFile)
  const curve = benchRan ? JSON.parse(readFileSync(curveFile, 'utf8')) : []
  const chosen = grouping.planning?.minGroupFiles ?? PLAN_DEFAULTS.minGroupFiles
  const point = curve.find((candidate) => candidate.minGroupFiles === chosen) ?? curve[0] ?? { modes: {} }
  const modes = normaliseModes(point.modes)
  const first = modes[0] ?? {}

  // The pipeline's own steps (written by each step into pipeline.json) and the index pass's own breakdown
  // (index/timings.json). Both are measurements, so they live outside plan.json/module.json, whose bytes are
  // compared between runs.
  const pipelineFile = join(opts.out, 'pipeline.json')
  const pipeline = existsSync(pipelineFile) ? JSON.parse(readFileSync(pipelineFile, 'utf8')).steps ?? {} : {}
  const indexTimingsFile = join(opts.out, 'index', 'timings.json')
  // A plan built from the compiled ledger carries no index volumes: reading the previous run's timings file
  // would put a stale index number beside a current compile (measured: 1,558 ms on a run that indexed nothing).
  const indexWork = (grouping.planning?.indexBytes ?? 0) > 0 && existsSync(indexTimingsFile)
    ? JSON.parse(readFileSync(indexTimingsFile, 'utf8')).total
    : null

  // The volumes a caching decision reads: source text, the index tables, the class output. `classBytes` is
  // measured by the one-batch compile, which is the baseline the grouped modes are compared with.
  const baseline = point.modes['one-batch'] ?? first
  const sourceBytes = grouping.planning?.sourceBytes ?? 0
  const indexBytes = grouping.planning?.indexBytes ?? 0
  const classBytes = baseline.io?.classBytes ?? 0
  const volumes = {
    sourceFiles: grouping.graph?.units ?? 0,
    sourceBytes,
    indexBytes,
    classBytes,
    classes: baseline.output?.classes ?? 0,
    classToSourceRatio: sourceBytes > 0 ? Number((classBytes / sourceBytes).toFixed(2)) : 0,
  }
  for (const mode of modes) {
    mode.io = mode.io ?? {}
    mode.output = mode.output ?? {}
  }

  const timings = {
    host: {
      jdk: first.jdk ?? 'unknown',
      // The ECJ this checkout pins (jcodebuddy-compile's POM, managed by the parent), as P0's bench reports it.
      ecj: '3.46.100',
      cpus: first.cpus ?? 0,
      iterations: first.iterations ?? 0,
      statistic: 'median',
    },
    modes,
    volumes,
    steps: pipeline,
    indexWork,
    // The measured per-group rows (the grouped mode's), slowest first, bounded to 20 by the bench itself.
    groups: (point.modes['sequential-groups']?.groups ?? []).slice(0, 20),
    verification: benchRan ? mergeVerification(modes) : null,
    groupSizeCurve: curve.map((entry) => ({
      minGroupFiles: entry.minGroupFiles,
      groups: entry.groups,
      modes: Object.fromEntries(Object.entries(entry.modes)
        .map(([mode, result]) => [mode, { wallMs: result.wallMs, cpuMs: result.cpuMs }])),
    })),
  }
  const report = { grouping: pasteableGrouping(grouping), timings }
  const json = `${JSON.stringify(report, null, 2)}\n`
  const bytes = Buffer.byteLength(json, 'utf8')
  if (bytes > REPORT_BYTES_LIMIT) {
    throw new Error(`report.json would be ${bytes} bytes, over the ${REPORT_BYTES_LIMIT}-byte bound: lower `
      + '--max-groups (fewer group rows), or raise --max-group-files (fewer, larger groups)')
  }
  const jsonFile = join(opts.out, 'report.json')
  const markdownFile = join(opts.out, 'report.md')
  writeFileSync(jsonFile, json, 'utf8')
  writeFileSync(markdownFile, renderReport(report, opts), 'utf8')
  const recorded = recordMeasurement(opts, report)
  if (!opts.quiet) {
    for (const mode of timings.modes) {
      process.stdout.write(`report: ${mode.mode} (t${mode.threads}) wall ${mode.wallMs} ms, speedup `
        + `${mode.speedup}×, efficiency ${mode.efficiency}\n`)
    }
    process.stdout.write(timings.verification
      ? `report: verification classBytesEqual=${timings.verification.classBytesEqual}, `
        + `diagnosticsEqual=${timings.verification.diagnosticsEqual}\n`
      : 'report: verification not measured (the bench did not run; volumes were still recorded)\n')
    process.stdout.write(`report: wrote ${jsonFile} and ${markdownFile} (${bytes} bytes)\n`)
    process.stdout.write(`report: recorded '${recorded.label}' in ${recorded.markdown}\n`)
  }
  return { jsonFile, markdownFile, report, recorded }
}

/** The report as Markdown: exactly the two sections § 4.3 names. */
function renderReport(report, opts) {
  const { grouping, timings } = report
  const name = basename(opts.project)
  const lines = []
  lines.push(`# ECJ compile report — ${cell(name)}`)
  lines.push('')
  lines.push(`jdk ${timings.host.jdk} · ecj ${timings.host.ecj} · ${timings.host.cpus} cpus · `
    + `median of ${timings.host.iterations} runs · plan estimate: ${grouping.planning.estimatedWallMs} ms (hint)`)
  lines.push('')
  lines.push('## Grouping')
  lines.push('')
  lines.push('| what | value |')
  lines.push('| --- | ---: |')
  lines.push(`| modules | ${grouping.modules.length} |`)
  lines.push(`| compilation units | ${grouping.graph.units} |`)
  lines.push(`| unit edges | ${grouping.graph.edges} |`)
  lines.push(`| self edges (dropped) | ${grouping.graph.selfEdges} |`)
  lines.push(`| cross-module edges (P2.1) | ${grouping.graph.crossModuleEdges} |`)
  lines.push(`| SCCs | ${grouping.scc.count} |`)
  lines.push(`| cyclic SCCs | ${grouping.scc.cyclicCount} |`)
  lines.push(`| layers | ${grouping.layers.count} |`)
  lines.push(`| groups | ${grouping.planning.groupCount ?? grouping.groups.length} |`)
  lines.push(`| max parallel width | ${grouping.layers.maxParallelWidth} |`)
  lines.push(`| needs stubs | ${grouping.planning.needsStubs.length} |`)
  lines.push('')
  lines.push(table(['module', 'files', 'types', 'external refs', 'unresolved'],
    grouping.modules.map((row) => [row.name, row.files, row.types, row.externalRefs, row.unresolved])))
  lines.push('')
  if ((grouping.planning.unreadableCount ?? 0) > 0) {
    lines.push(`Unreadable packages (their files were not parsed; their types are missing from the graph, so `
      + `this plan under-measures them): ${grouping.planning.unreadablePackages.join(', ')}.`)
    lines.push('')
  }
  if ((grouping.planning.ambiguousTypes ?? 0) > 0) {
    const list = (grouping.planning.duplicateTypes ?? [])
      .map((entry) => `${entry.fqn} (${entry.modules.join(', ')})`)
    lines.push(`${grouping.planning.ambiguousTypes} type(s) are declared by more than one module: `
      + `${list.join('; ')}. That is legal in a multi-module project and each module resolves its own; a `
      + `reference to one from a module that does not declare it has no single target, so it contributes no edge `
      + `(${grouping.planning.ambiguousSites} reference site(s)). The files are in \`duplicates.txt\` beside `
      + 'plan.json.')
    lines.push('')
  }
  const sizes = Object.entries(grouping.scc.sizes).sort(([left], [right]) => Number(left) - Number(right))
  lines.push(table(['SCC size', 'count'], sizes))
  lines.push('')
  if (grouping.scc.largest.length > 0) {
    lines.push(table(['SCC size', 'internal edges', 'entry edges', 'packages'],
      grouping.scc.largest.map((scc) => [scc.size, scc.internalEdges, scc.entryEdges,
        packagesCell(scc)])))
    lines.push('')
  }
  lines.push(table(['layer', 'groups', 'files', 'max group files', 'estimated wall ms'],
    grouping.layers.table.map((layer) => [layer.layer, layer.groups, layer.files, layer.maxGroupFiles,
      layer.wallMs])))
  lines.push('')
  const slowest = [...grouping.groups].sort((left, right) => right.estimatedMs - left.estimatedMs).slice(0, 20)
  lines.push(`Groups, slowest ${slowest.length} of ${grouping.planning.groupCount ?? grouping.groups.length} `
    + 'by the plan\'s estimate (measured times are below; `plan.json` has every group and its files):')
  lines.push('')
  lines.push(table(['group', 'module', 'layer', 'kind', 'files', 'estimated ms', 'depends on'],
    slowest.map((group) => [group.id, group.module, group.layer, group.kind, group.files, group.estimatedMs,
      list(group.dependsOn)])))
  lines.push('')
  if (grouping.planning.needsStubs.length > 0) {
    lines.push(`Stubs (P2.3) would be tried for: ${grouping.planning.needsStubs.join(', ')}.`)
    lines.push('')
  }

  lines.push('## Timings')
  lines.push('')
  lines.push('| mode | threads | wall ms | cpu ms | speedup | efficiency | parse | resolve | analyze | generate |')
  lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |')
  for (const mode of timings.modes) {
    lines.push(`| ${cell(mode.mode)} | ${mode.threads} | ${mode.wallMs} | ${mode.cpuMs} | ${mode.speedup}× | `
      + `${mode.efficiency} | ${mode.phasesMs?.parse ?? 0} | ${mode.phasesMs?.resolve ?? 0} | `
      + `${mode.phasesMs?.analyze ?? 0} | ${mode.phasesMs?.generate ?? 0} |`)
  }
  lines.push('')
  const volumes = timings.volumes ?? {}
  lines.push('### Volumes and I/O')
  lines.push('')
  lines.push('What a caching decision reads: the source text, the index tables that describe it, and the class')
  lines.push('output. An index kept in RAM or memory-mapped is `index bytes`; source bytes is what a source cache')
  lines.push('would hold.')
  lines.push('')
  lines.push(table(['volume', 'bytes'], [
    ['source files', volumes.sourceFiles ?? 0],
    ['source bytes', volumes.sourceBytes ?? 0],
    ['index bytes (4 tables)', volumes.indexBytes ?? 0],
    ['class bytes', volumes.classBytes ?? 0],
    ['class files', volumes.classes ?? 0],
    ['class / source', volumes.classToSourceRatio ?? 0],
  ]))
  lines.push('')
  lines.push('| mode | source bytes | class bytes | read source ms | setup ms | compare classes ms | write classes ms '
    + '| changed / written of produced |')
  lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |')
  for (const mode of timings.modes) {
    const io = mode.io ?? {}
    const output = mode.output ?? {}
    lines.push(`| ${cell(mode.mode)} | ${io.sourceBytes ?? 0} | ${io.classBytes ?? 0} | ${io.readSourceMs ?? 0} `
      + `| ${io.setupMs ?? 0} | ${io.compareClassesMs ?? 0} | ${io.writeClassesMs ?? 0} `
      + `| ${output.changed ?? 0} / ${output.written ?? 0} of ${output.classes ?? 0} |`)
  }
  lines.push('')
  if (!timings.indexWork) {
    lines.push('Index pass: not run this time — the plan was built from the compiled ledger');
    lines.push('(`plan --from-compiled`), so the volumes above are the compile\'s own per-file facts.')
    lines.push('')
  }
  if (timings.indexWork) {
    lines.push(`Index pass: ${timings.indexWork.files} files, ${timings.indexWork.sourceBytes} source bytes, `
      + `${timings.indexWork.tableBytes} table bytes; read ${timings.indexWork.readMs ?? 0} ms, parse `
      + `${timings.indexWork.parseMs ?? 0} ms, write ${timings.indexWork.writeIndexMs} ms, type refs `
      + `${timings.indexWork.refsMs} ms.`)
    lines.push('')
  }
  if (timings.steps && Object.keys(timings.steps).length > 0) {
    lines.push(table(['step', 'wall ms'],
      Object.entries(timings.steps).map(([name, step]) => [name, step.ms ?? 0])))
    lines.push('')
  }
  if (timings.groups.length > 0) {
    const measured = [...timings.groups].sort((left, right) => right.wallMs - left.wallMs).slice(0, 10)
    lines.push('Slowest measured groups:')
    lines.push('')
    lines.push(table(['group', 'mode', 'wall ms', 'classes'],
      measured.map((group) => [group.id, group.mode, group.wallMs, group.classes])))
    lines.push('')
  }
  if (timings.groupSizeCurve.length > 1) {
    lines.push('Group-size curve (P2.2): the smallest `--min-group-files` whose wall time is within 2 % of the best.')
    lines.push('')
    lines.push(table(['min group files', 'groups', 'one-batch ms', 'sequential-groups ms', 'ratio'],
      timings.groupSizeCurve.map((point) => {
        const baseline = point.modes['one-batch']?.wallMs ?? 0
        const grouped = point.modes['sequential-groups']?.wallMs ?? 0
        return [point.minGroupFiles, point.groups, baseline, grouped,
          baseline > 0 && grouped > 0 ? `${(grouped / baseline).toFixed(2)}×` : '—']
      })))
    lines.push('')
  }
  const verification = timings.verification
  if (verification) {
    lines.push(`Verification: classBytesEqual=${verification.classBytesEqual}, `
      + `diagnosticsEqual=${verification.diagnosticsEqual}, classes compared ${verification.classesCompared}, `
      + `missing ${verification.missingClasses}, extra ${verification.extraClasses}.`)
  } else {
    lines.push('Verification: not measured — the bench did not run (its grouped compile may have failed on a '
      + 'reference to a type from an unreadable file). The volumes above are still measured.')
  }
  lines.push('')
  lines.push('The parallel modes (`parallel-t2/t4/…`) arrive with P3\'s executor; this report measures the '
    + 'single-threaded question P2.2 asks — what grouping costs against one batch.')
  lines.push('')
  return `${lines.join('\n')}\n`
}

// ── plan.md ─────────────────────────────────────────────────────────────────────────────────────

/** A cell's text kept on one Markdown line: no newlines, and no `|` that would split a table row. */
function cell(value) {
  return String(value ?? '').replace(/\|/g, '\\|').replace(/\s+/g, ' ').trim()
}

function table(headers, rows) {
  return [
    `| ${headers.map(cell).join(' | ')} |`,
    `| ${headers.map(() => '---').join(' | ')} |`,
    ...rows.map((row) => `| ${row.map(cell).join(' | ')} |`),
  ].join('\n')
}

function list(values, limit = 4) {
  if (!values || values.length === 0) return '—'
  const shown = values.slice(0, limit).join(', ')
  return values.length > limit ? `${shown} (+${values.length - limit})` : shown
}

/**
 * An SCC's packages as one cell: the first three, and how many the summary leaves out.
 *
 * <p>Packages, not type names: the cycle is in an area of the project, and a type name would name the file it
 * lives in. The count keeps the summary honest when three is not the whole story.</p>
 */
function packagesCell(scc) {
  const shown = list(scc.packages, 3)
  const total = scc.packageCount ?? scc.packages?.length ?? 0
  return total > 3 ? `${shown} (+${total - 3} packages)` : shown
}

/**
 * The plan as Markdown: the same numbers as `plan.json`, laid out for a person (and for a session that only
 * reads this file). Every value comes from the plan object, so the two artefacts cannot disagree.
 */
function renderPlan(grouping, opts) {
  const name = basename(opts.project)
  const lines = []
  lines.push(`# Compile plan — ${cell(name)}`)
  lines.push('')
  lines.push(`Index: ${grouping.graph.units} compilation unit(s) in ${grouping.modules.length} module(s) · `
    + `${grouping.planning.sourceBytes ?? 0} source bytes · ${grouping.planning.indexBytes ?? 0} index bytes · `
    + 'estimate constants: overhead '
    + `${grouping.planning.estimate.overheadMs} ms, ${grouping.planning.estimate.filesPerMs} ms/unit, `
    + `${grouping.planning.estimate.bytesPerMs} ms/byte (a planning hint — the bench replaces it, P2)`)
  lines.push('')
  lines.push('## Grouping')
  lines.push('')
  lines.push('| what | value |')
  lines.push('| --- | ---: |')
  lines.push(`| modules | ${grouping.modules.length} |`)
  lines.push(`| compilation units | ${grouping.graph.units} |`)
  lines.push(`| unit edges | ${grouping.graph.edges} |`)
  lines.push(`| self edges (dropped) | ${grouping.graph.selfEdges} |`)
  lines.push(`| cross-module edges (P2.1) | ${grouping.graph.crossModuleEdges} |`)
  lines.push(`| SCCs | ${grouping.scc.count} |`)
  lines.push(`| cyclic SCCs | ${grouping.scc.cyclicCount} |`)
  lines.push(`| layers | ${grouping.layers.count} |`)
  lines.push(`| groups | ${grouping.planning.groupCount ?? grouping.groups.length} |`)
  lines.push(`| max parallel width | ${grouping.layers.maxParallelWidth} |`)
  lines.push(`| critical path (groups) | ${grouping.planning.criticalPathGroups} |`)
  lines.push(`| estimated wall | ${grouping.planning.estimatedWallMs} ms |`)
  lines.push('')

  lines.push('### Modules')
  lines.push('')
  lines.push(table(['module', 'files', 'types', 'external refs', 'unresolved'],
    grouping.modules.map((row) => [row.name, row.files, row.types, row.externalRefs, row.unresolved])))
  lines.push('')

  lines.push('### Cycles')
  lines.push('')
  lines.push('An SCC is one group and one layer: its members cannot be separated by scheduling. A large SCC is '
    + 'where P2.3\'s signature stubs would be tried; a thin internal edge is the page\'s cut candidate. A '
    + 'compilation unit that declares no type (a package declaration) has no references, so it is a group of '
    + 'kind `files` in its module\'s last layer rather than a node of this graph.')
  lines.push('')
  const sizes = Object.entries(grouping.scc.sizes)
    .sort(([left], [right]) => Number(left) - Number(right))
  lines.push('| SCC size | count |')
  lines.push('| --- | ---: |')
  for (const [size, count] of sizes) lines.push(`| ${size} | ${count} |`)
  lines.push('')
  if (grouping.scc.largest.length > 0) {
    lines.push(table(['SCC size', 'internal edges', 'entry edges', 'packages'],
      grouping.scc.largest.map((scc) => [scc.size, scc.internalEdges, scc.entryEdges, packagesCell(scc)])))
    lines.push('')
    const thin = grouping.scc.largest.filter((scc) => scc.thinEdges && scc.thinEdges.length > 0)
    if (thin.length > 0) {
      lines.push('Thin edges inside the largest SCCs (one reference each):')
      lines.push('')
      for (const scc of thin) {
        for (const edge of scc.thinEdges) lines.push(`- ${cell(edge.from)} → ${cell(edge.to)} (${edge.count})`)
      }
      lines.push('')
    }
  } else {
    lines.push('No cycle: the module graph is acyclic, so every SCC is a single compilation unit.')
    lines.push('')
  }

  lines.push('### Layers')
  lines.push('')
  lines.push('A group may only depend on an earlier layer; groups inside one layer can compile in parallel. '
    + 'Layer indices are per module in P1 — module-level ordering is P2.1, which is what the cross-module edge '
    + 'count is for.')
  lines.push('')
  lines.push(table(['layer', 'groups', 'files', 'max group files', 'estimated wall ms'],
    grouping.layers.table.map((layer) => [layer.layer, layer.groups, layer.files, layer.maxGroupFiles,
      layer.wallMs])))
  lines.push('')

  lines.push('### Groups')
  lines.push('')
  const ordered = [...grouping.groups].sort((left, right) => left.layer - right.layer
    || right.estimatedMs - left.estimatedMs || left.id.localeCompare(right.id))
  const shown = ordered.length > 40 ? [...ordered].sort((left, right) => right.estimatedMs - left.estimatedMs).slice(0, 40) : ordered
  lines.push(shown.length < ordered.length
    ? `Slowest 40 of ${ordered.length} groups — the full list is in plan.json.`
    : `All ${ordered.length} groups.`)
  lines.push('')
  lines.push(table(['group', 'module', 'layer', 'kind', 'files', 'bytes', 'estimated ms', 'depends on'],
    shown.map((group) => [group.id, group.module, group.layer, group.kind, group.files, group.bytes,
      group.estimatedMs, list(group.dependsOn)])))
  lines.push('')

  lines.push('### Validation and stubs')
  lines.push('')
  lines.push('- every compilation unit is in exactly one group — asserted by `plan()`, which fails the run '
    + 'rather than writing a plan that omits a file;')
  lines.push('- every group depends only on groups in an earlier layer — asserted the same way, per module;')
  lines.push(`- groups above \`--max-scc\` (${opts.plan.maxScc}): `
    + `${grouping.planning.needsStubs.length === 0 ? 'none' : grouping.planning.needsStubs.join(', ')}`
    + '; P2.3 tries signature stubs for each;')
  lines.push(`- group bounds: at most \`--max-group-files\` ${opts.plan.maxGroupFiles} files `
    + `(smallest allowed ${opts.plan.minGroupFiles}), at most \`--max-groups\` ${opts.plan.maxGroups};`)
  lines.push(`- unresolved reference sites: ${grouping.planning.unresolvedSites}; resolved to types no indexed `
    + `module declares (external): ${grouping.planning.externalTypes};`)
  lines.push(`- unreadable packages (their files could not be parsed, so their types are missing and a `
    + `grouped compile may fail on a reference to one): ${grouping.planning.unreadableCount === 0 ? 'none'
      : `${grouping.planning.unreadableCount} — ${grouping.planning.unreadablePackages.join(', ')}`}.`)
  lines.push(`- types declared by more than one module (legal; resolved per module, no cross-module edge where a `
    + `reference has no single target): ${grouping.planning.ambiguousTypes ?? 0} type(s), `
    + `${grouping.planning.ambiguousSites ?? 0} reference site(s);`)
  lines.push('')
  return `${lines.join('\n')}\n`
}

// ── entry point ─────────────────────────────────────────────────────────────────────────────────

async function main() {
  const elapsed = stopwatch()
  const opts = options(process.argv.slice(2))
  ensureOut(opts.out)
  // The step timings are this run's: a step that does not run must not show the previous run's number.
  const stalePipeline = join(opts.out, 'pipeline.json')
  if (existsSync(stalePipeline)) rmSync(stalePipeline)

  if (opts.command === 'probe') {
    process.exit(await runProbe(opts))
  }

  if (!opts.fromSource) {
    let models = compiledModelsOrNull(opts)
    if (!models) {
      if (!opts.quiet) {
        progress('plan', `${opts.compiledReason ?? 'no compiled ledger'} — bootstrapping it with one ECJ compile`)
      }
      const status = await runLedgerBootstrap(opts)
      if (status !== 0) {
        throw new Error('the ledger bootstrap compile failed; fix that compile first, or pass --from-source to plan '
          + 'from the source index (the opt-in parse path)')
      }
      models = compiledModelsOrNull(opts)
      if (!models) {
        throw new Error(`the bootstrap wrote no ledger under ${join(opts.out, 'compiled')}`)
      }
    }
    opts.compiledModels = models
  }

  let units = 0
  if (opts.command === 'index' || (opts.command === 'all' && opts.fromSource)) {
    const started = performance.now()
    const status = await runIndexer(opts)
    recordStep(opts.out, 'index', performance.now() - started)
    if (status !== 0) {
      // The index refused (exit 3, unreadable files): print the one block that names them, as the last output
      // of this run, then fail with the indexer's code.
      if (!opts.quiet) printProblemFiles(opts.out)
      process.exit(status)
    }
  }
  if (opts.command === 'plan' || opts.command === 'all') {
    if (!opts.quiet) progress('plan', `reading the index under ${opts.out}`)
    const started = performance.now()
    const result = runPlan(opts)
    recordStep(opts.out, 'plan', performance.now() - started)
    units = result.grouping.graph.units
    if (!opts.quiet && result.grouping.planning.unreadableCount > 0) {
      progress('plan', `${result.grouping.planning.unreadableCount} package(s) have unreadable files: `
        + `${result.grouping.planning.unreadablePackages.join(', ')} - their types are missing, so the plan is `
        + 'an under-measurement for those areas')
    }
  }
  if (opts.command === 'bench' || opts.command === 'all') {
    const started = performance.now()
    await runBench(opts)
    recordStep(opts.out, 'bench', performance.now() - started)
  }
  if (opts.command === 'report' || opts.command === 'all') {
    if (!opts.quiet) progress('report', 'merging plan and bench')
    const started = performance.now()
    runReport(opts)
    recordStep(opts.out, 'report', performance.now() - started)
  }
  if (!opts.quiet) {
    const what = {
      index: 'module index',
      plan: 'compile plan',
      bench: 'group bench',
      report: 'compile report',
      all: 'index, plan, bench and report',
    }[opts.command]
    process.stdout.write(reportDuration(elapsed(), {
      what,
      ...(units > 0 ? { files: units } : {}),
    }) + '\n')
    // Deliberately AFTER the duration line: the duration is the last line of the summary, and the failure block
    // is a postscript a person must be able to leave out of a paste or act on before re-running.
    printProblemFiles(opts.out)
  }
}

try {
  await main()
} catch (failed) {
  process.stderr.write(`compile-plan: ${failed.message}\n`)
  process.exit(1)
}


