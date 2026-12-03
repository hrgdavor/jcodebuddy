#!/usr/bin/env bun
/**
 * Applies the JCodeBuddy patch set to an ECJ release and builds a locally installed compiler jar.
 *
 * <p>Source resolution is source-based: the release's **sources jar** from the local Maven repository is used when
 * present (and fetched with Maven when it is not); only when a release publishes no sources jar does the script
 * fall back to fetching the upstream tag with {@code git}.</p>
 *
 * <p>The patches are JavaScript transformation modules under {@code patches/}, applied in file-name order to the
 * unpacked source tree. They are anchored replacements that fail loudly when a new ECJ version moved the code, which
 * is the signal to re-anchor that one patch — re-running the script is then all that a version upgrade needs.</p>
 *
 * <pre>
 * bun jcodebuddy/ecj-patches/patch.js --version 3.46.100 [--work .tmp/ecj-work] [--install] [--checkout]
 * </pre>
 *
 * <p>{@code --checkout} fetches the sources even when the jar exists; {@code --install} installs the built jar as
 * {@code org.eclipse.jdt:ecj:<version>-jcb1} into the local Maven repository.</p>
 */
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { spawnSync } from 'node:child_process'

const args = process.argv.slice(2)
const option = (name, fallback) => {
  const index = args.indexOf(name)
  return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback
}
const version = option('--version', '3.46.100')
const work = resolve(option('--work', '.tmp/ecj-work'))
const install = args.includes('--install')
const forceCheckout = args.includes('--checkout')
const reuseSources = args.includes('--reuse-sources')
const suffix = option('--suffix', 'jcb1')
const patchedVersion = `${version}-${suffix}`
const repoRoot = resolve(import.meta.dir, '..', '..')
const patchesDir = join(import.meta.dir, 'patches')

const run = (command, commandArgs, options = {}) => {
  const result = spawnSync(command, commandArgs, { stdio: 'inherit', ...options })
  if (result.status !== 0) {
    throw new Error(`${command} ${commandArgs.join(' ')} failed with exit code ${result.status}`)
  }
  return result
}
const runQuiet = (command, commandArgs, options = {}) => {
  const result = spawnSync(command, commandArgs, { encoding: 'utf8', ...options })
  return { status: result.status, stdout: result.stdout ?? '', stderr: result.stderr ?? '' }
}

const javaHome = process.env.JAVA_HOME
if (!javaHome) {
  throw new Error('JAVA_HOME must point at the JDK used to build (for example the JDK 25 the build compiles at)')
}

const sourcesJar = join(
  process.env.USERPROFILE ?? process.env.HOME ?? '',
  '.m2', 'repository', 'org', 'eclipse', 'jdt', 'ecj', version, `ecj-${version}-sources.jar`,
)

const srcDir = join(work, `src-${version}`)
const classesDir = join(work, `classes-${version}`)
const jarFile = join(work, `ecj-${patchedVersion}.jar`)

// ── 1. Sources: Maven sources jar first, git fetch only as the fallback ───────────────────────────────────────
mkdirSync(work, { recursive: true })
const unpack = (from) => {
  rmSync(srcDir, { recursive: true, force: true })
  mkdirSync(srcDir, { recursive: true })
  // A jar is a zip; both Expand-Archive and unzip refuse the extension, so copy it first.
  const zip = join(work, `sources-${version}.zip`)
  cpSync(from, zip)
  if (process.platform === 'win32') {
    run('powershell', ['-NoProfile', '-NonInteractive', '-Command',
      `Expand-Archive -LiteralPath '${zip}' -DestinationPath '${srcDir}' -Force`])
  } else {
    run('unzip', ['-q', '-o', zip, '-d', srcDir])
  }
  rmSync(zip, { force: true })
}

const gitFetch = () => {
  const checkout = join(work, `git-${version}`)
  if (!existsSync(checkout)) {
    mkdirSync(dirname(checkout), { recursive: true })
    run('git', ['clone', '--filter=blob:none', '--no-checkout',
      'https://github.com/eclipse-jdt/eclipse.jdt.core.git', checkout])
  }
  // The release tag is R3_46_100 for 3.46.100; fall back to a branch name when the tag is absent.
  const tag = `R${version.replaceAll('.', '_')}`
  const hasTag = runQuiet('git', ['-C', checkout, 'ls-remote', '--tags', 'origin', `refs/tags/${tag}`])
  if (hasTag.status !== 0 || hasTag.stdout.trim().length === 0) {
    throw new Error(`no sources jar for ${version} and no tag ${tag} upstream; pass --version with a release that has one`)
  }
  run('git', ['-C', checkout, 'fetch', '--depth', '1', 'origin', `refs/tags/${tag}`])
  run('git', ['-C', checkout, 'checkout', '--detach', 'FETCH_HEAD'])
  rmSync(srcDir, { recursive: true, force: true })
  cpSync(join(checkout, 'org.eclipse.jdt.core.compiler.batch', 'src'), srcDir, { recursive: true })
}

// A patched tree is never patched twice: each run unpacks a clean copy unless --reuse-sources is given, because a
// second application of the same anchored replacement would either duplicate code or fail on its own anchor.
if (existsSync(srcDir) && reuseSources) {
  console.log(`sources already unpacked (reused): ${srcDir}`)
} else if (existsSync(sourcesJar) || forceCheckout) {
  console.log(`sources jar: ${sourcesJar}`)
  unpack(sourcesJar)
} else {
  console.log(`no sources jar for ${version}; fetching the upstream tag`)
  const fetched = runQuiet('mvn', ['-q', '-B', 'dependency:get',
    `-Dartifact=org.eclipse.jdt:ecj:${version}:jar:sources`], { stdio: 'pipe' })
  if (fetched.status === 0 && existsSync(sourcesJar)) {
    unpack(sourcesJar)
  } else {
    gitFetch()
  }
}

// ── 2. Patches, in file-name order ───────────────────────────────────────────────────────────────────────────
const patchFiles = readdirSync(patchesDir).filter((name) => name.endsWith('.js')).sort()
if (patchFiles.length === 0) {
  throw new Error(`no patch modules in ${patchesDir}`)
}
const files = {
  path: (relative) => join(srcDir, relative),
  read: (relative) => readFileSync(join(srcDir, relative), 'utf8'),
  write: (relative, text) => {
    mkdirSync(dirname(join(srcDir, relative)), { recursive: true })
    writeFileSync(join(srcDir, relative), text, 'utf8')
  },
  exists: (relative) => existsSync(join(srcDir, relative)),
  /** Replaces {@code from} with {@code to} once, failing when the anchor is gone (a moved ECJ version). */
  replace(relative, from, to) {
    const text = files.read(relative)
    if (!text.includes(from)) {
      throw new Error(`patch anchor not found in ${relative}: ${JSON.stringify(from.slice(0, 80))}`)
    }
    files.write(relative, text.replace(from, to))
  },
  /** Inserts {@code text} right before the first occurrence of {@code anchor}. */
  insertBefore(relative, anchor, text) {
    const source = files.read(relative)
    const at = source.indexOf(anchor)
    if (at < 0) {
      throw new Error(`patch anchor not found in ${relative}: ${JSON.stringify(anchor.slice(0, 80))}`)
    }
    files.write(relative, source.slice(0, at) + text + source.slice(at))
  },
}

for (const name of patchFiles) {
  const patch = await import(join(patchesDir, name))
  if (typeof patch.apply !== 'function') {
    throw new Error(`${name} does not export apply(files)`)
  }
  console.log(`applying ${name}${patch.description ? ` — ${patch.description}` : ''}`)
  patch.apply(files)
}

// ── 3. Build: javac over the source tree, then a jar ────────────────────────────────────────────────────────
rmSync(classesDir, { recursive: true, force: true })
mkdirSync(classesDir, { recursive: true })
const sources = []
// The Ant adapter is part of the sources jar but not of the compiler jar.
const SKIPPED = new Set([join(srcDir, 'org', 'eclipse', 'jdt', 'core', 'JDTCompilerAdapter.java')
  .replaceAll('\\', '/')])
const collect = (directory) => {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const full = join(directory, entry.name)
    if (entry.isDirectory()) {
      collect(full)
    } else if (entry.name.endsWith('.java') && !SKIPPED.has(full.replaceAll('\\', '/'))) {
      sources.push(full)
    }
  }
}
collect(srcDir)
const sourceList = join(work, `sources-${version}.txt`)
writeFileSync(sourceList, sources.join('\n'), 'utf8')
console.log(`compiling ${sources.length} source file(s) to Java 21 bytecode`)
run(join(javaHome, 'bin', 'javac.exe'), ['-nowarn', '-proc:none', '-encoding', 'UTF-8', '-source', '21', '-target', '21',
  '-d', classesDir, `@${sourceList}`])
// The compiler reads message bundles and other resources from its own tree, so every non-source file comes along.
const copyResources = (directory) => {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const full = join(directory, entry.name)
    if (entry.isDirectory()) {
      copyResources(full)
    } else if (!entry.name.endsWith('.java') && !full.includes(`${join('META-INF', '')}`)) {
      const relative = full.slice(srcDir.length + 1)
      mkdirSync(dirname(join(classesDir, relative)), { recursive: true })
      cpSync(full, join(classesDir, relative), { force: true })
    }
  }
}
copyResources(srcDir)

// Only the manifest and the service registrations: the sources jar carries the release's signature files
// (*.SF, *.RSA), and copying those into a rebuilt jar makes every class load fail with "Invalid signature file
// digest" because the classes no longer match the signature.
for (const name of ['MANIFEST.MF', 'services']) {
  const source = join(srcDir, 'META-INF', name)
  if (existsSync(source)) {
    cpSync(source, join(classesDir, 'META-INF', name), { recursive: true, force: true })
  }
}
run(join(javaHome, 'bin', 'jar.exe'), ['--create', '--file', jarFile, '-C', classesDir, '.'])
console.log(`built ${jarFile}`)

// ── 4. Install under the patched version ────────────────────────────────────────────────────────────────────
if (install) {
  const pom = join(work, `ecj-${patchedVersion}.pom`)
  writeFileSync(pom, `<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.eclipse.jdt</groupId>
  <artifactId>ecj</artifactId>
  <version>${patchedVersion}</version>
  <packaging>jar</packaging>
  <description>ECJ ${version} with the JCodeBuddy patch set</description>
</project>
`, 'utf8')
  run('mvn', ['-q', '-B', 'install:install-file',
    `-Dfile=${jarFile}`, `-DpomFile=${pom}`])
  console.log(`installed org.eclipse.jdt:ecj:${patchedVersion}`)
}
