# ECJ patch set

A reproducible way to build a **patched ECJ** from a release's sources and consume it from `jcodebuddy-compile`,
while keeping the unpatched release a fully supported target.

The proposals behind the patches are in [`plans/ecj-custom-build-proposals.md`](../../plans/ecj-custom-build-proposals.md).

## Source resolution is source-based

`patch.js` never builds from an opaque binary: it obtains the release's **sources** and patches those.

1. **Maven sources jar** — `~/.m2/repository/org/eclipse/jdt/ecj/<version>/ecj-<version>-sources.jar`.
2. **Fetch it with Maven** when missing (`dependency:get` with `:jar:sources`).
3. **`git fetch`** — only when the release publishes no sources jar (or with `--checkout`): a blobless clone of
   `eclipse-jdt/eclipse.jdt.core` and the release tag `R<version with underscores>`.

## Usage

```bash
# Build (and install) the patched compiler for the pinned release:
bun jcodebuddy/ecj-patches/patch.js --version 3.46.100 --install

# Maven: choose the patched compiler with the profile (it sets <ecj.version>):
mvn -Pcustom-ecj -pl :jcodebuddy-compile -am test

# Gradle plugin build: the same choice, as a Gradle property:
./gradlew buildPlugin -PcustomEcj                                  # 3.46.100-jcb1
./gradlew buildPlugin -PecjVersion=3.46.100-jcb1                  # explicit
./gradlew buildPlugin                                              # upstream

# ... or pin it for the whole reactor by changing <ecj.version> in the root pom.
```

Flags:

| flag              | meaning                                                                                |
| ----------------- | -------------------------------------------------------------------------------------- |
| `--version <v>`   | the ECJ release to patch (default `3.46.100`); the patched artifact is `<v>-jcb1`      |
| `--work <dir>`    | working directory (default `.tmp/ecj-work`, gitignored)                                |
| `--install`       | install the built jar as `org.eclipse.jdt:ecj:<v>-jcb1` via `mvn install:install-file` |
| `--checkout`      | fetch the upstream tag even when a sources jar exists                                  |
| `--reuse-sources` | reuse an already unpacked, already patched tree (never patches twice)                  |
| `--suffix <s>`    | patch-set suffix on the artifact version (default `jcb1`)                              |

## Updating to a new ECJ version

1. `bun jcodebuddy/ecj-patches/patch.js --version <new> --install`
2. If a patch module fails, its anchored replacement names the file and the exact text it could not find. Re-anchor
   that one patch against the new source and re-run; every other patch stays untouched.
3. Run the compiler tests against both compilers and compare:

   ```bash
   mvn -pl :jcodebuddy-compile -am test                                     # upstream
   mvn -pl :jcodebuddy-compile -am -Decj.version=<new>-jcb1 test           # patched
   ```

   Both must be green: the plugin has to work with the unpatched release, so a new patch entry point is used only
   when `CustomEcj.available()` says it is there.

## The patch modules

Patches live in `patches/`, are applied in file-name order, and each is a JavaScript module exporting
`apply(files)` — the `files` helper provides `read`, `write`, `replace` (anchored, fails loudly) and
`insertBefore`. Written as transformations rather than `.patch` diffs, a patch either applies exactly or stops with
the anchor it lost, which is what makes re-patching across versions a small, local edit instead of a merge.

| patch                         | adds | why |
| ----------------------------- | ---- | --- |
| `0001-custom-build-marker.js` | `org.eclipse.jdt.internal.compiler.CustomBuild` (`PATCH_SET`, `BASE_VERSION`) and `Compiler.parse(ICompilationUnit[])` — declarations retained (note: it calls `beginToCompile`, so it also resolves) | capability detection without a compile-time dependency |
| `0002-parsed-dependencies.js` | `Compiler.parseOnly(ICompilationUnit[])` — parses, walks each syntax tree for its type names and imports, discards the tree; no resolve, no binding | the clean build's dependency order without a previous build and without reading any source twice |

## What the build does

- compiles every source file of the release's `ecj` sources with the repository's JDK (`-source 21 -target 21`,
  which is the level `jcodebuddy-compile` expects of ECJ), skipping the Ant adapter (`JDTCompilerAdapter`, whose
  Ant classes are not part of the compiler jar);
- copies every non-source resource (message bundles, `META-INF/services`) and the manifest — **not** the release's
  `*.SF`/`*.RSA` signature files, which would make every class load fail with *Invalid signature file digest*;
- jars and, with `--install`, installs the artifact under the patched version.

## Detecting the patched build at runtime

`hr.hrg.jcodebuddy.compile.CustomEcj` reads the marker class reflectively:

```
upstream:  ECJ: upstream 3.46.100                    available=false
patched:   ECJ: custom build (patches 1 on 3.46.100)  available=true patchSet=1 base=3.46.100
```

`EcjIncrementalCompiler` logs that line at construction (debug level), so a build log says which compiler produced it.

## Status: attempted, paused (2026-11-28)

The pipeline works — it builds, patches, installs and the patched build passes the compiler tests — but the patched
compiler currently buys **no measurable performance**. Measured on the reference project with the same code:

| build     | resolve | findMs |
| --------- | ------: | -----: |
| upstream  | 5,899 / 6,032 ms | 3,360 / 3,446 ms |
| patched   | 5,834 / 5,878 ms | 3,373 / 3,359 ms |

The difference is run-to-run noise. Our patches add *capabilities*, not speed:

- `0001` — `CustomBuild` marker and `Compiler.parse(...)` (which calls `beginToCompile`, so it also resolves);
- `0002` — `Compiler.parseOnly(...)`, the parse-only dependency scan.

Their only consumer was the layered build, which measured **slower** in the IDE (14.7 s against 8.0 s for one batch,
because sequential layers split into partitions make every partition resolve the whole classpath again) and was
removed. Nothing in production calls the scan today, so the default plugin bundles the **upstream** artifact and
this patch set is opt-in:

```bash
./gradlew buildPlugin              # upstream ECJ (default, what ships)
./gradlew buildPlugin -PcustomEcj  # patched build, for experiments
mvn -Pcustom-ecj …                 # Maven modules against the patched build
```

### How to resume

The infrastructure is unchanged and still works: `bun jcodebuddy/ecj-patches/patch.js --version <v> --install`
rebuilds the patched artifact for a new release, and a failing patch names the anchor it lost so it can be
re-anchored. Resume when a proposal earns its place — the candidates, with what each needs, are in
[`plans/ecj-custom-build-proposals.md`](../../plans/ecj-custom-build-proposals.md):

- **P3 parallel generation** — smallest useful patch: `gen` is ~0.6 s of a 3.8 s clean compile.
- **P1 resolved-binding cache** — the only multi-second lever left (`resolve` 1.97 s, of which 0.16 s is the name
  environment), but it is three increments because a `BinaryTypeBinding` is environment-scoped and its graph has to
  be expressed as names to be rebuilt.
- **P6 determinism** — a clean rebuild reports `identical` exactly today, so a regression would be visible.

What the plugin side already achieves without any patch (same project): clean rebuild **12.6 s → 4.86 s**, in-session
rebuild `findMs` **3.3 s → 56 ms**, incremental edits **sub-second**. That is the baseline a future patch has to beat.