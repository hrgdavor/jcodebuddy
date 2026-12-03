#!/usr/bin/env bun
/**
 * Runs the Phase-0 ECJ compile benchmark (CompileBenchMain) against a source tree.
 *
 * <p>This is the tool from [`plans/ecj-parallel-compile.md`](../plans/ecj-parallel-compile.md)
 * step P0: it compiles one batch, measures it, and writes the two-section report
 * (`bench.md` + `bench.json`) whose shape the plan fixes. It exists so the measurement can be
 * taken on a project that never enters this checkout: only the report is shared.</p>
 *
 * <p>Usage:</p>
 *
 *     bun scripts/compile-bench.js --source-root <dir> [--source-root <dir>]... \
 *         --out <dir> [--module <dir>] [--project <dir>] [--classpath-file <file>] \
 *         [--iterations 5] [--use-single-thread true|false|both] [--skip-build] [--quiet]
 *
 * <p><strong>The classpath comes from the POM.</strong> The benchmark compiles a module, so it needs that
 * module's dependency classpath; a person should not have to run a Maven goal and hand over a file when the
 * POM already declares it. The module is found by walking up from the first `--source-root` to its
 * `pom.xml`, and `scripts/lib/maven-classpath.js` asks Maven for the classpath — from the aggregator root
 * when the project has one (so sibling modules resolve the way the project builds them), or from the module
 * itself when it does not. `--classpath-file` remains as an explicit override for a layout Maven cannot
 * describe.</p>
 *
 * <p>The script builds `jcodebuddy-compile` first (the benchmark lives in it), then runs it with
 * the module's own runtime classpath, so ECJ and the compiler are the versions this checkout
 * pins — not whatever the project happens to have.</p>
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { delimiter, join, resolve } from 'node:path'
import { aggregatorRoot, nearestPomDirectory, resolveProjectClasspath } from './lib/maven-classpath.js'
import { envWith, repoRoot, resolveJdk25, resolveMaven, run } from './lib/toolchain.js'

const root = repoRoot()
const moduleDir = join(root, 'jcodebuddy', 'jcodebuddy-compile')
const mainClass = 'hr.hrg.jcodebuddy.compile.bench.CompileBenchMain'

const HELP = `compile-bench — Phase-0 ECJ benchmark

Usage: bun scripts/compile-bench.js --source-root <dir> [--source-root <dir>]...
                                    --out <dir> [--module <dir>] [--project <dir>]
                                    [--classpath-file <file>] [--iterations 5]
                                    [--use-single-thread true|false|both]
                                    [--skip-build] [--quiet] [--help]

Options:
  --source-root <dir>          a source root to compile (repeatable, required)
  --out <dir>                  report directory (required; bench.json + bench.md go here)
  --module <dir>               the module whose POM supplies the classpath
                               (default: the nearest pom.xml above the first --source-root)
  --project <dir>              the Maven aggregator root, so sibling modules resolve from the reactor
                               (default: the outermost aggregator above the module, if there is one)
  --maven-root <dir>           the aggregator pom's directory, when it is not above the module (a core
                               module at the project root with the aggregator in a subfolder is that shape)
  --classpath-file <file>      an explicit classpath file, overriding the POM-derived one
  --iterations <n>             measured runs after one warm-up (default 5)
  --use-single-thread <mode>   true, false, or both (default both)
  --skip-build                 reuse jcodebuddy-compile/target/classes as it is
  --quiet                      only the report paths are printed
  --help                       print this text
`

function options(argv) {
  const opts = {
    sourceRoots: [],
    out: null,
    module: null,
    project: null,
    classpathFile: null,
    iterations: '5',
    useSingleThread: 'both',
    skipBuild: false,
    quiet: false,
  }
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index]
    if (arg === '--source-root') opts.sourceRoots.push(required(argv, ++index, arg))
    else if (arg === '--out') opts.out = required(argv, ++index, arg)
    else if (arg === '--module') opts.module = required(argv, ++index, arg)
    else if (arg === '--project') opts.project = required(argv, ++index, arg)
    else if (arg === '--maven-root') opts.mavenRoot = required(argv, ++index, arg)
    else if (arg === '--classpath-file') opts.classpathFile = required(argv, ++index, arg)
    else if (arg === '--iterations') opts.iterations = required(argv, ++index, arg)
    else if (arg === '--use-single-thread') opts.useSingleThread = required(argv, ++index, arg)
    else if (arg === '--skip-build') opts.skipBuild = true
    else if (arg === '--quiet') opts.quiet = true
    else if (arg === '--help' || arg === '-h') {
      process.stdout.write(HELP)
      process.exit(0)
    } else throw new Error(`unknown argument: ${arg}\n${HELP}`)
  }
  if (opts.sourceRoots.length === 0) throw new Error(`--source-root is required\n${HELP}`)
  if (!opts.out) throw new Error(`--out is required\n${HELP}`)
  opts.out = resolve(process.cwd(), opts.out)
  opts.sourceRoots = opts.sourceRoots.map((dir) => resolve(process.cwd(), dir))
  if (opts.classpathFile) {
    opts.classpathFile = resolve(process.cwd(), opts.classpathFile)
    if (!existsSync(opts.classpathFile)) throw new Error(`no classpath file: ${opts.classpathFile}`)
  }
  if (opts.module) opts.module = resolve(process.cwd(), opts.module)
  if (opts.project) opts.project = resolve(process.cwd(), opts.project)
  if (opts.mavenRoot) opts.mavenRoot = resolve(process.cwd(), opts.mavenRoot)
  return opts
}

function required(argv, index, flag) {
  const value = argv[index]
  if (!value || value.startsWith('--')) throw new Error(`${flag} needs a value`)
  return value
}

/**
 * The classpath the compiled project needs: the explicit file when given, otherwise the one Maven derives
 * from the module's POM.
 */
function projectClasspath(opts) {
  if (opts.classpathFile) {
    return opts.classpathFile
  }
  const module = opts.module ?? nearestPomDirectory(opts.sourceRoots[0])
  if (!module) {
    throw new Error(`no pom.xml above ${opts.sourceRoots[0]}, so there is no POM to take a classpath from; `
      + 'pass --module <dir> (the module that owns the source root) or --classpath-file <file>')
  }
  const project = opts.mavenRoot ?? opts.project ?? aggregatorRoot(module)
  return resolveProjectClasspath({ project, module, out: opts.out, quiet: opts.quiet }).file
}

function main() {
  const opts = options(process.argv.slice(2))
  const jdk = resolveJdk25()
  const maven = resolveMaven()
  const java = jdk.java
  const env = envWith(jdk)
  mkdirSync(opts.out, { recursive: true })

  if (!opts.skipBuild) {
    const built = run(maven.command, ['-o', '-q', '-pl', ':jcodebuddy-compile', '-am', 'package', '-DskipTests'], {
      cwd: root,
      env,
      stdio: 'inherit',
    })
    if (built.status !== 0) throw new Error(`building jcodebuddy-compile failed (exit ${built.status})`)
  }

  const toolClasspathFile = join(opts.out, 'tool-classpath.txt')
  const deps = run(maven.command, ['-o', '-q', '-pl', ':jcodebuddy-compile', 'dependency:build-classpath',
    `-Dmdep.outputFile=${toolClasspathFile}`], { cwd: root, env, stdio: 'pipe' })
  if (deps.status !== 0 || !existsSync(toolClasspathFile)) {
    throw new Error(`could not resolve jcodebuddy-compile's classpath (exit ${deps.status})`)
  }
  const classes = join(moduleDir, 'target', 'classes')
  const toolClasspath = `${classes}${delimiter}${readFileSync(toolClasspathFile, 'utf8').trim()}`
  writeFileSync(join(opts.out, 'tool-classpath-resolved.txt'), toolClasspath)

  const classpathFile = projectClasspath(opts)
  const args = ['-cp', toolClasspath, mainClass,
    ...opts.sourceRoots.flatMap((dir) => ['--source-root', dir]),
    '--out', opts.out,
    '--classpath-file', classpathFile,
    '--iterations', opts.iterations,
    '--use-single-thread', opts.useSingleThread]
  if (opts.quiet) args.push('--quiet')

  const measured = run(java, args, { cwd: root, env, stdio: 'inherit' })
  if (measured.status !== 0) process.exit(measured.status ?? 1)
  else process.stdout.write(`report: ${join(opts.out, 'bench.md')}\n`)
}

try {
  main()
} catch (failed) {
  console.error(`compile-bench: ${failed.message}`)
  process.exit(1)
}
