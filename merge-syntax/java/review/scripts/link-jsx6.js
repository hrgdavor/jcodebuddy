#!/usr/bin/env bun
/**
 * Link the jsx6 workspace packages into this package's `node_modules`, the way jsxed's
 * `scripts/link-jsx6.js` links them into its own repository.
 *
 * Why this exists: the review page's production build (`src_build/build.js`) **aliases** `@jsx6/*` to
 * the jsx6 checkout, so a plain `bun run build` needs nothing installed. But tooling that bundles the
 * page's entry the ordinary way — esbuild resolving `@jsx6/*` from the importing project's
 * `node_modules`, which is what jsxed's app server and proxy do when they attach to this package as
 * their project — finds nothing here, because the alias is a build argument, not a resolution.
 * Linking the sources by absolute path is the same answer jsxed gives the same problem (its
 * coupling note: the workspace packages declare `workspace:*`, which no outside project can install,
 * so local development links the checkout).
 *
 * The checkout is this repository's `.jsx6` by default (AGENTS.md § 2), overridable with
 * `JCODEBUDDY_JSX6_DIR`. Every `libs/*` directory carrying a `package.json` is linked under its own
 * package name, so a library the page grows an import of tomorrow resolves without a change here.
 *
 * Idempotent: re-running replaces nothing and creates nothing twice. Windows uses directory junctions
 * (no elevation needed), other platforms symlinks.
 *
 *   bun run scripts/link-jsx6.js            # from merge-syntax/java/review, or by absolute path
 */
import { existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, rmSync, symlinkSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const packageRoot = resolve(here, '..')
const repoRoot = resolve(packageRoot, '../../..')

/** The jsx6 checkout: env override first, then this repository's `.jsx6`, never a machine default. */
const jsx6Root = process.env.JCODEBUDDY_JSX6_DIR
  ? resolve(process.env.JCODEBUDDY_JSX6_DIR)
  : existsSync(join(repoRoot, '.jsx6', 'package.json'))
    ? resolve(join(repoRoot, '.jsx6'))
    : null

if (!jsx6Root) {
  console.error(
    '[link-jsx6] no jsx6 checkout found: set JCODEBUDDY_JSX6_DIR, or clone one to '
      + `${join(repoRoot, '.jsx6')} (AGENTS.md § 2).`,
  )
  process.exit(1)
}

const libsDir = join(jsx6Root, 'libs')
if (!existsSync(libsDir)) {
  console.error(`[link-jsx6] the checkout has no libs/ directory: ${jsx6Root}`)
  process.exit(1)
}

/** Every `libs/*` directory that is a package, keyed by the name its own manifest declares. */
const packages = []
for (const entry of readdirSync(libsDir, { withFileTypes: true })) {
  if (!entry.isDirectory()) continue
  const manifest = join(libsDir, entry.name, 'package.json')
  if (!existsSync(manifest)) continue
  let name
  try {
    name = JSON.parse(readFileSync(manifest, 'utf8')).name
  } catch {
    console.error(`[link-jsx6] unreadable package.json, skipped: ${manifest}`)
    continue
  }
  if (typeof name === 'string' && name.startsWith('@jsx6/')) {
    packages.push({ name, dir: join(libsDir, entry.name) })
  }
}

if (!packages.length) {
  console.error(`[link-jsx6] no @jsx6/* packages found under ${libsDir}`)
  process.exit(1)
}

const target = join(packageRoot, 'node_modules', '@jsx6')
mkdirSync(target, { recursive: true })
let linked = 0
for (const pkg of packages) {
  const link = join(target, pkg.name.slice('@jsx6/'.length))
  // A stale link (wrong target, or a leftover from a moved checkout) is replaced; a real directory
  // somebody installed there is left alone rather than deleted. Node reports a Windows junction as a
  // symbolic link, so one test covers both.
  const stat = lstatSync(link, { throwIfNoEntry: false })
  if (stat) {
    if (!stat.isSymbolicLink()) {
      console.error(`[link-jsx6] ${link} exists and is not a link; left alone, not overwritten`)
      continue
    }
    rmSync(link, { recursive: true, force: true })
  }
  try {
    // Junctions on Windows (no elevation), plain symlinks elsewhere; `undefined` is the POSIX form.
    symlinkSync(pkg.dir, link, process.platform === 'win32' ? 'junction' : undefined)
  } catch (error) {
    console.error(`[link-jsx6] cannot link ${pkg.name}: ${error.message}`)
    process.exit(1)
  }
  linked++
}
console.log(`[link-jsx6] linked ${linked} packages from ${jsx6Root} into ${target}`)
