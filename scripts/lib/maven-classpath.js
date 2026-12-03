#!/usr/bin/env bun
/**
 * The dependency classpath of one Maven module, **taken from its POM**.
 *
 * <p>Three callers need the same answer — the P0 benchmark, the P2 group benchmark, and anything that hands
 * {@code EcjIncrementalCompiler} a classpath — and none of them should ask a person to run a Maven goal and
 * paste a file. The POM already declares the dependencies; this asks Maven for the answer, from the project
 * that owns the module, so a sibling module resolves the way the project builds it.</p>
 *
 * <h2>How the two directories differ, and why both exist</h2>
 *
 * <ul>
 *   <li>{@code project} — the Maven **aggregator** root: the directory whose {@code pom.xml} lists the
 *       modules. Running there with {@code -pl <module> -am} puts the sibling modules in the reactor, so
 *       {@code dependency:build-classpath} sees them instead of requiring an installed jar. This is what a
 *       multi-module project needs, and it is the default the caller should pass.</li>
 *   <li>{@code module} — the module whose dependencies are wanted. Its own directory.</li>
 * </ul>
 *
 * <p>{@code -am} with a direct goal does not build the dependencies; it only includes them in the project
 * list, and the goal runs for each. That is deliberate — this helper answers a question about the POM, not a
 * build request — but a reactor sibling that is not installed then fails to resolve, and {@code -am} alone
 * does not help. The second attempt compiles the selected module and its reactor dependencies
 * ({@code -DskipTests compile}, no install), so the sibling exists as {@code target/classes} and resolves
 * from the reactor. It runs only when the first attempt failed, and it is the only way to answer without
 * installing anything into {@code ~/.m2} — a sibling packaged in a *previous* session is not enough, because
 * Maven only maps a reactor project to its output inside one invocation (measured).</p>
 *
 * <p>A module with no aggregator (a standalone project, or a module whose parent is not in the tree) is
 * asked directly with {@code -f <module>/pom.xml}.</p>
 *
 * <p><strong>The aggregator need not be above the modules.</strong> A project whose core module is the
 * project root while the aggregator lives in {@code modules_parent/} is legal Maven ({@code <module>..</module>}),
 * and a relative {@code -pl} path cannot express it from the aggregator — so a module that is not below the
 * aggregator is selected by its {@code <artifactId>} instead ({@code -pl :artifactId}).
 * {@code --maven-root} names that aggregator directory when it is not the project root.</p>
 */
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, isAbsolute, join, relative, resolve } from 'node:path'
import { delimiter, envWith, resolveJdk25, resolveMaven, run } from './toolchain.js'

/**
 * The nearest {@code pom.xml} at or above {@code start}, as a directory, or {@code null}.
 *
 * <p>This is what lets a caller that only knows a source root ({@code <module>/src/main/java}) find the
 * module that owns it without a second flag.</p>
 */
export function nearestPomDirectory(start) {
  let directory = resolve(start)
  for (;;) {
    if (existsSync(join(directory, 'pom.xml'))) return directory
    const parent = dirname(directory)
    if (parent === directory) return null
    directory = parent
  }
}

/**
 * The outermost {@code pom.xml} above {@code module} whose text declares a {@code <modules>} section — the
 * aggregator, if the project has one.
 *
 * <p>Text-based on purpose: adding an XML parser here would be a second reader of the POM, and the question
 * ("is there an aggregator above me") is answered well enough by the element's presence. A project whose
 * aggregator is above a directory with no {@code pom.xml} is not a Maven layout, so the walk stops there.</p>
 */
export function aggregatorRoot(module) {
  let directory = resolve(module)
  let candidate = null
  for (;;) {
    if (!existsSync(join(directory, 'pom.xml'))) break
    if (/<modules\b/.test(readFileSync(join(directory, 'pom.xml'), 'utf8'))) candidate = directory
    const parent = dirname(directory)
    if (parent === directory) break
    directory = parent
  }
  return candidate
}

/**
 * A module's own {@code <artifactId>} from its POM: the first one after the {@code <parent>} block.
 *
 * <p>Used as the reactor selector ({@code -pl :artifactId}) when the module is not a directory below the
 * aggregator — a layout Maven itself accepts ({@code <module>..</module>}), and the one case a relative path
 * cannot express. The read is the same deliberately small regex the aggregator check uses; a second XML
 * parser here would be a second reader of POMs that can disagree with the one next to it.</p>
 */
export function artifactIdOf(module) {
  const pom = readFileSync(join(resolve(module), 'pom.xml'), 'utf8')
    .replace(/<parent>[\s\S]*?<\/parent>/, '')
  const match = /<artifactId>\s*([^<\s]+)\s*<\/artifactId>/.exec(pom)
  if (!match) {
    throw new Error(`${module}/pom.xml declares no <artifactId>, so the reactor cannot select it`)
  }
  return match[1]
}

/**
 * Resolves {@code {file, classpath}} for one module's dependencies, writing the classpath to
 * {@code <out>/<name>.txt}.
 *
 * @param options.project  the aggregator root, or {@code null} to ask the module directly
 * @param options.module   the module directory (a directory holding a {@code pom.xml})
 * @param options.out      the directory the classpath file is written to
 * @param options.name     the file's base name (default: the module's directory name)
 * @param options.quiet    suppress the "[classpath]" line on stderr
 * @returns {{file: string, classpath: string, entries: string[], project: string|null}}
 *          {@code classpath} is the joined string; {@code entries} is the same content split, with every
 *          entry checked to exist — a classpath with a missing entry makes ECJ drop units silently
 * @throws when Maven fails, or an entry does not exist, naming what was tried
 */
export function resolveProjectClasspath(options) {
  const module = resolve(options.module)
  const out = resolve(options.out)
  if (!existsSync(join(module, 'pom.xml'))) {
    throw new Error(`${module} has no pom.xml, so its dependencies cannot be derived from it`)
  }
  const project = options.project ? resolve(options.project) : null
  if (project && !existsSync(join(project, 'pom.xml'))) {
    throw new Error(`${project} has no pom.xml, so it cannot be the Maven project root `
      + '(pass the directory that holds the aggregator pom as --maven-root)')
  }
  const name = options.name ?? (module.split(/[\\/]/).filter(Boolean).pop() || 'module')
  mkdirSync(out, { recursive: true })
  const file = join(out, `${name}-classpath.txt`)

  const jdk = resolveJdk25()
  const maven = resolveMaven()
  const env = envWith(jdk)
  const attempt = (candidate, withReactorPackage) => {
    if (!withReactorPackage) {
      if (existsSync(file)) rmSync(file)
    }
    const args = withReactorPackage
      ? ['-o', '-q', '-pl', candidate.selector, '-am', '-DskipTests', 'compile',
        'dependency:build-classpath', `-Dmdep.outputFile=${file}`]
      : candidate.direct
        ? ['-o', '-q', '-f', join(module, 'pom.xml'), 'dependency:build-classpath',
          `-Dmdep.outputFile=${file}`]
        : ['-o', '-q', '-pl', candidate.selector, '-am', 'dependency:build-classpath',
          `-Dmdep.outputFile=${file}`]
    const resolved = run(maven.command, args, { cwd: candidate.cwd, env, stdio: options.quiet ? 'ignore' : 'inherit' })
    return { status: resolved.status, args, candidate }
  }

  // Where Maven may be asked, most specific first. A module discovered under `--project` is not necessarily part
  // of the aggregator's reactor (a stray pom, a module at another place in the tree), and Maven's answer is then
  // "Could not find the selected project in the reactor" — not a classpath. So:
  //   1. the given aggregator (what the project builds from),
  //   2. the module's own nearest aggregator, if that is a different one,
  //   3. the module itself (`-f`), for a module no aggregator lists.
  const candidates = []
  if (project && project !== module) {
    // A module may sit **above** the aggregator: this project's core module is the project root while its
    // aggregator lives in `modules_parent/`, and Maven accepts that (`<module>..</module>`). A relative path
    // cannot express it from the aggregator, so the selector falls back to the reactor's `:artifactId`, which
    // names the module independently of directories.
    const relativePath = relative(project, module).split('\\').join('/')
    const selector = relativePath.startsWith('..') || isAbsolute(relativePath)
      ? `:${artifactIdOf(module)}`
      : relativePath
    candidates.push({ cwd: project, selector, direct: false })
    const own = aggregatorRoot(module)
    if (own && own !== project) {
      candidates.push({ cwd: own, selector: `:${artifactIdOf(module)}`, direct: false })
    }
  }
  candidates.push({ cwd: module, selector: null, direct: true })

  // First without building anything: when every dependency (siblings included) is installed, this is fast and
  // touches nothing. A reactor sibling that is not installed fails here, and `-am` alone does not build it —
  // `dependency:build-classpath` then cannot resolve it. The retry compiles the selected module and its reactor
  // dependencies (`-DskipTests compile`, no install) so the sibling resolves as `target/classes`, which is a
  // normal Maven compile of the project and the only way to answer without installing anything. A sibling
  // packaged in an *earlier* session is not enough: Maven only maps a reactor project to its output inside one
  // invocation (measured).
  let last = null
  for (const candidate of candidates) {
    last = attempt(candidate, false)
    if (last.status === 0 && existsSync(file)) {
      break
    }
    if (!options.quiet) {
      process.stderr.write(`[classpath] module '${name}': retrying with a reactor compile `
        + `(mvn compile -DskipTests, no install) in ${candidate.direct ? 'the module itself' : 'its aggregator'}\n`)
    }
    last = attempt(candidate, true)
    if (last.status === 0 && existsSync(file)) {
      break
    }
  }
  if (last.status !== 0 || !existsSync(file)) {
    throw new Error(`could not derive the classpath of ${module} from its POM `
      + `(mvn ${last.args.join(' ')} exited ${last.status}). Maven's own error is above. If the module is not `
      + 'part of the module list the aggregator builds, select the modules to measure with --module when '
      + 'indexing; for a layout Maven cannot describe, pass --classpaths <file> (a JSON map of module name to '
      + 'classpath)')
  }

  // A classpath file written by PowerShell carries a UTF-8 BOM (the P0 guard's measured failure: the first
  // entry became a path that does not exist and ECJ compiled a batch that silently lost units), and an entry
  // that is not on disk has the same effect. Both are refused here, before a measurement can be wrong.
  let text = readFileSync(file, 'utf8')
  if (text.startsWith('\uFEFF')) text = text.slice(1)
  const entries = text.split(delimiter).map((entry) => entry.trim()).filter(Boolean)
  const missing = entries.filter((entry) => !existsSync(entry))
  if (missing.length > 0) {
    throw new Error(`the classpath derived from ${module} names ${missing.length} entr(y|ies) that do not `
      + `exist: ${missing.slice(0, 5).join(', ')}${missing.length > 5 ? ' …' : ''}. A classpath with a `
      + 'missing entry makes ECJ silently drop compilation units, so it is refused rather than measured')
  }
  const classpath = entries.join(delimiter)
  writeFileSync(file, classpath, 'utf8')
  if (!options.quiet) {
    // The module and a count, never a path: this line is printed in a session that may be pasted, and a
    // project's directory names are its own.
    process.stderr.write(`[classpath] ${entries.length} entries for module '${name}'`
      + `${project && project !== module ? ' (resolved from the project reactor)' : ''}\n`)
  }
  return { file, classpath, entries, project }
}
