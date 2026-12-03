# Using the incremental compiler from IntelliJ IDEA

The IntelliJ integration is a packaged plugin, not a JSON report:

[`webview/webview-intellij-incremental`](../webview/webview-intellij-incremental/README.md)

It bundles `jcodebuddy-compile` (including **ECJ 3.46.100**) and `jcodebuddy-watch`, replaces IntelliJ's
Java auto-build with the fs-meta + ECJ loop, and publishes compiler diagnostics directly to the editor.
There is no diagnostics JSON and no file-watching round trip for error squiggles; a small TSV keeps the
last diagnostic set so the annotations can be restored after a project restart.

## What the plugin does

The plugin is installed for the IDE, but it is enabled **per project**. Open
`Settings | Tools | JCodeBuddy Incremental Build` and check **Enable the fs-meta + ECJ incremental build
for this project**. The setting lives in the project (`.idea/jcodebuddy-incremental.xml`).

When enabled, on project open the plugin:

1. It collects the project's Java source roots and module compiler outputs from IntelliJ — the configured
   output URL from the module model, whether or not that directory exists yet.
2. It creates one `EcjIncrementalCompiler` per source root, writing into the module's existing output.
3. It loads the persisted source-content hash map of successfully compiled files.
4. It hashes the current sources and compiles only changed/missing-output files (never a full rebuild).
5. It subscribes to fs-meta at the current head for subsequent changes.
6. It publishes diagnostics in memory and restarts IntelliJ highlighting.

The fs-meta batch marker positions the subscription; the hash map is the startup authority. A false fs-meta
change whose content hash is unchanged is logged and ignored. Only the explicit **Rebuild** button performs a
full compile (the first run with no hash state is the unavoidable bootstrap).

A failed compile adds red annotations. A successful compile replaces that source root's diagnostics with
an empty list, so the next highlighting pass removes them. A failed compile remembers only the files named by
ECJ diagnostics, not the whole changed batch. If a failed file returns to its last successfully compiled
hash, the plugin clears the stale diagnostic and skips ECJ entirely, so no class file is rewritten for an
external watcher. Only the explicit **Rebuild** button rewrites identical outputs. The diagnostics are
persisted in `.jcodebuddy/cache/incremental-build/diagnostics.tsv` and restored on project reopen, because
IntelliJ does not persist external-annotator output itself. Disabling the project setting clears that saved
state.

## Setup

### 1. Install the plugin

Build the plugin from its project:

```sh
cd webview/webview-intellij-incremental
./gradlew buildPlugin
```

On Windows:

```text
gradlew.bat buildPlugin
```

Install:

```text
build/distributions/JCodeBuddy Incremental Build-0.1.0.zip
```

via `Settings | Plugins | ⚙ | Install Plugin from Disk...`, then restart IntelliJ.

The bundle must contain:

```text
lib/ecj-3.46.100.jar
lib/jcodebuddy-compile-1.0-SNAPSHOT.jar
lib/jcodebuddy-watch-1.0-SNAPSHOT.jar
```

The plugin resolves those two JCodeBuddy modules from Maven local at build time. Install them first when
working from this checkout:

```sh
mvn -o -pl :jcodebuddy-compile,:jcodebuddy-watch -am install -DskipTests
```

### 2. Start the fs-meta daemon

The plugin does not start the daemon. Register the IntelliJ project root before opening the project:

```sh
fsmeta daemon start
fsmeta root add /path/to/project --tick 25
```

Register **one root that contains the project's source roots** (the project/aggregator root). The plugin currently
discovers one fs-meta root for the project and filters every module to it; per-module (nested) roots are not attached
yet — a nested root is excluded from its parent's guarded stream. The audit and the fix are in
[`doc/architecture/fs-meta-roots.md`](architecture/fs-meta-roots.md).

`--tick` is per root. 10–25 ms suits a fast local editor; 50–100 ms is safer for many roots or slower
storage. The plugin never starts a Java `WatchService`.

The root is the **project root**, and the daemon client is the only thing the compiler asks for — where the
fs-meta *checkout* lives does not change discovery. Keep that checkout **outside** any root a daemon serves
(the sibling `../fs-meta` layout): a root that contained its own `zig-out/` and `.zig-cache/` would watch its
own build. The examples and benchmarks resolve the `fsmeta` binary as `FSMETA_BIN`, then
`../fs-meta/zig-out/bin/fsmeta`, then `fsmeta` on `PATH` (`scripts/lib/fsmeta.js`).

If no daemon is found, or the daemon runs but this root is not tracked, the plugin logs and notifies the
exact setup commands (`fsmeta daemon start`, and `fsmeta root add "<project>" --mode always --idle 0 --tick 25`
when the root is missing). It still performs the hash-based compile; only watching is unavailable. Run the
commands, then click **Reconnect fs-meta** in the log toolbar.

### 2b. Make fs-meta the only VFS watcher (optional)

IntelliJ's native VFS watcher cannot be disabled per project. To make IntelliJ depend on the plugin's fs-meta
stream, add this global VM option and restart:

```text
-Didea.filewatcher.disabled=true
```

The plugin registers `FsMetaVfsWatcher` as a `vfs.local.pluggableFileWatcher`. It subscribes to fs-meta for the
VFS roots and reports changed/deleted paths through `FileWatcherNotificationSink`; roots without a daemon are
registered for manual refresh and retried every 2 seconds. With the flag set, the build service also refreshes
each batch's **changed/deleted files only** — the exact set, filtered to the project, non-recursive — plus the
**parent folder** when a file was added or removed, so the parent's child list updates. It uses IntelliJ's
**default IO refresh** (`LocalFileSystem.refreshIoFiles`), so a generated file or a source root the VFS bridge
did not register still appears without a manual *Reload from Disk*. The option is global: every project in that
IDE then relies on this plugin/fs-meta for native change notifications, so keep the plugin installed while it is
enabled. Without the option both watchers run; the plugin warns in the JCodeBuddy Build log and in `idea.log`:

```text
JCodeBuddy fs-meta VFS watcher is active, but IntelliJ's native VFS watcher is also running.
To opt in to using only fs-meta, add -Didea.filewatcher.disabled=true to
Help | Edit Custom VM Options, then restart IntelliJ. This option is global for every project in this IDE.
```

### 3. Enable it for the project

`Settings | Tools | JCodeBuddy Incremental Build` → check
**Enable the fs-meta + ECJ incremental build for this project** → **Apply**.

The setting is project-scoped: another project can keep the plugin disabled. The plugin is not active
until this box is checked; it starts immediately when applied and does not require an IDE restart.

### 4. Disable IntelliJ's build

The plugin owns the compiler output, so IntelliJ must not compete with it:

1. `Settings | Build, Execution, Deployment | Compiler` → uncheck **Build project automatically**.
2. In every Run/Debug configuration → **Before launch** → remove the **Build** step.

IntelliJ remains the editor, test runner and debugger. Its own inspections still run; the plugin's
diagnostics are additive.

## Error hints

The plugin registers three pieces:

| component                        | role                                                                |
| -------------------------------- | ------------------------------------------------------------------- |
| `IncrementalBuildService`        | compiles changed files and publishes diagnostics                    |
| `IncrementalDiagnosticsService`  | in-memory map from file to diagnostics                              |
| `JcodeBuddyDiagnosticsAnnotator` | `ExternalAnnotator` that adds `HighlightSeverity.ERROR` annotations |

The data path is:

```text
EcjIncrementalCompiler.lastErrors()
        │
        ▼
IncrementalDiagnosticsService (in memory)
        │
        ▼
JcodeBuddyDiagnosticsAnnotator → IntelliJ editor
```

No JSON is involved. `IncrementalBuildService` calls `DaemonCodeAnalyzer.restart()` after each
compile, and the annotator reads the current in-memory diagnostics for the file being highlighted.
Line numbers are 1-based in compiler output and converted to zero-based editor offsets by the
annotator.

This is the part that cannot be done with IntelliJ's External Tools configuration alone. IntelliJ's
documented extension point for external validation is
[`ExternalAnnotator`](https://plugins.jetbrains.com/docs/intellij/syntax-highlighting-and-error-highlighting.html.md#external-annotator);
the plugin implements exactly that.

## Multi-module Maven projects

The plugin uses IntelliJ's modules:

- every Java source root in every module gets its own `EcjIncrementalCompiler`;
- each compiler writes to that module's own compiler output;
- the classpath is built **per module** from `OrderEnumerator.orderEntries(module)`;
- initial compilation follows module dependency order, so a dependency module is compiled before a
  module that consumes its output;
- a multi-module batch is compiled in that same order.

Register the **project/aggregator root** with fs-meta once, not each Maven module. A change in module B
does not automatically recompile an unchanged module A that depends on it; the plugin compiles only the
changed batch.

## Logs

Use **View | Tool Windows | JCodeBuddy Build** for the in-IDE log. It includes source-root discovery,
module classpaths, fs-meta daemon/socket/filter values, batches, compile results and failures. Lines carry
a full date/time, and the same lines are appended to
`<project>/.jcodebuddy/cache/incremental-build/build.log`. Its toolbar provides **Rebuild** (compile all
source roots again), **Stop Watch** and **Start Watch** (drop and restore the fs-meta subscription around an
external Maven run), **Reconnect fs-meta** (drop the current subscription and retry daemon discovery),
**Refresh Roots** (re-scan module roots after a branch/submodule change), **Refresh Errors** (restart
highlighting from the current diagnostics and clear stale Project-view problem marks, without compiling),
**List Roots** (log the current source roots
and outputs), **Dump Changed** (list the files behind the most recent pass's counts — changed/deleted
sources, changed/unchanged class files — with the full list in
`.jcodebuddy/cache/incremental-build/last-pass.txt`), **Detailed Classpath** (per-entry classpath list),
**Open Log Folder** and **Clear Log**.

Stop the watch before a Maven run that generates sources or writes class files: while it is stopped no new
fs-meta batch is read, a batch that was already queued is replayed afterwards instead of compiled, and
**Start Watch** replays whatever the daemon published in the meantime (already compiled files are skipped
by content hash), and then runs one hash-driven incremental compile whose counts are the report:

```text
Start Watch: resumed from batch marker 1234; 812 changed file(s), 3 deleted -> 74 changed output(s), 1902 unchanged (1976 class file(s))
```

The hash map is the authority for those numbers, not the replay: it counts what changed while the watch was
stopped, including files the batch filter drops and files that were deleted. Every compile pass reports the
same split (`Incremental compile: …`, `Batch compile: …`, `Full compile outputs: …`): class files that are
new or byte-different, and class files produced identical to the file on disk. A **Rebuild** rewrites all
class files and still reports the identical ones as unchanged, so "the source changed" and "the output
changed" remain two comparable numbers. **Rebuild** is the full compile to press between the two, and it
saves the current daemon head when the daemon is reachable.

The red wavy underlines in the Project view are a separate IntelliJ state (`WolfTheProblemSolver`, normally
written by the IDE's own build): they survive both a successful external compile and a daemon restart. A
successful compile clears them for the files it compiled, and **Refresh Errors** clears every marked `.java`
file under this plugin's source roots, so a clean ECJ build leaves the Project view clean as well. Marks on
files another compiler owns (Kotlin, JavaScript, …) are left alone.

The same messages are written through IntelliJ's `Logger`, so they also appear in `idea.log`
(**Help | Show Log in Explorer** on Windows); search for `JCodeBuddy`. Normal startup logs per-module
classpath **counts** only. Press **Detailed Classpath** in the log toolbar to append every entry as `JAR`,
`DIR`, or `MISSING`; that is the first place to inspect when a Maven dependency appears unresolved.
IntelliJ's virtual JAR root (`...jar!/`) is normalized to the physical `.jar` path before logging and
compiling.

The compiled-source hashes are stored at
`.jcodebuddy/cache/incremental-build/compiled-hashes.tsv`. Startup compiles only files whose hash or primary
class output differs from that map. When the hash state is absent but existing classes are present, those
hashes are seeded instead of rewriting every class. A fs-meta change whose hash is unchanged is reported as a
false positive and skipped; a false deletion for an existing file is likewise ignored. If the hash matches
and the class exists, ECJ is not invoked. During incremental compiles the class writer also compares produced
bytes and leaves byte-identical class files untouched; only **Rebuild** rewrites them.

## Live tool socket and page (DEC-053)

While the build is enabled for the project, the plugin also publishes its state and actions on a Unix domain
socket — no TCP port, no token, a file the operating system scopes to the user:

```text
<project>/.jcodebuddy/ipc/jcodebuddy-incremental-build.sock
<project>/.jcodebuddy/ipc/jcodebuddy-incremental-build.json    the descriptor
```

The protocol is newline-delimited JSON-RPC 2.0; every endpoint answers `tool.info` (its descriptor), and this
tool adds `build.status`, `build.log` (a sequence cursor), `build.diagnostics`, `build.roots`, and the
commands `build.rebuild`, `build.watch.stop`, `build.watch.start`, `build.refreshErrors`,
`build.refreshRoots`, `build.listClasspath`. The log is **pushed**: the endpoint declares the `log` topic and
`tool.subscribe` turns that connection into `tool.event` notifications (from a `since` sequence, with the
retained backlog replayed), so a consumer does not poll; a consumer that falls behind is ended with
`tool.event-error` rather than silently skipped. The contract is
[`jcodebuddy-ipc/README.md`](../jcodebuddy/jcodebuddy-ipc/README.md); a second IDE window on the same project
does not bind, it logs the live occupant. The setting is a second checkbox in
**Settings | Tools | JCodeBuddy Incremental Build**.

The default page is `project-automation/compiler-console/`, built by Bun into the project's derived
`.jcodebuddy/app/` and served at `/app/incremental-build.html?token=<host token>`:

```sh
bun project-automation/compiler-console/src_build/build.js --link-base .
```

`webviewd`, the JetBrains WebView Explorer host and the standalone Bun metadata server all expose the same
proxy (`GET /api/tools`, `POST /api/tools/<tool>/call`, `GET /api/tools/<tool>/events`; calls and streams are
token-only, and EventSource sends the token in the query). The page renders the tail once and then the stream.

## Configuration and limits

- **Source roots and output** come from the IntelliJ project, and the output is read from the **module model**
  (the configured output URL), not from the directory that happens to exist on disk. The platform's
  `getCompilerOutputPath()` resolves a `VirtualFile` and answers `null` when the directory is missing — which is
  the normal state after `mvn clean` — so a plugin that trusted it would compile a second class tree under
  `<project>/out/<test|production>/<module>` while IntelliJ and Maven used the configured output. The URL getter
  answers where IntelliJ would write (inherited module output included), and the plugin creates that directory
  when it is absent. A module with no compiler output configured at all is skipped with one warning rather than
  written to a made-up location.
- **Classpath** is built per module from that module's `OrderEnumerator.orderEntries(module)` and
  `OrderRootType.CLASSES`; all module output directories are included. `jcodebuddy-compile` resolves the
  JDK itself.
- **No classloader reload.** Unlike `examples/fsmeta-reload`, the plugin has no separate project
  classloader; IntelliJ loads the compiled classes when a run configuration starts.
- **No dependency recompilation.** Only files in the fs-meta batch are compiled.
- **Memory.** One dependency/JDK index is shared by every source root; JAR class bytes are read on demand
  and kept in a bounded hot cache. The initial compile is chunked to bound ECJ's transient AST peak; the
  chunk size is `-Djcodebuddy.intellij.initialCompileChunk` (default 64). If startup reports
  `OutOfMemoryError`, raise the IDE heap with `Help | Change Memory Settings` and inspect the memory lines in
  the JCodeBuddy Build log.
- **Generated sources** are compiled only if their source root is part of the IntelliJ module.
- **Automatic daemon retry.** If the daemon starts after the project is open, the plugin retries discovery and
  subscription with backoff (2s up to 30s); **Reconnect fs-meta** forces an immediate rediscovery. The log prints
  the exact daemon/root commands when discovery fails.
- **The plugin is a separate Gradle project.** It is not in the root Maven reactor or the Maven gate.

## Troubleshooting

| symptom                                                  | cause                                                                                       | fix                                                                                              |
| -------------------------------------------------------- | ------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------ |
| no squiggles at all                                      | plugin disabled for this project, the watch is stopped, or the daemon was absent at startup | enable it in Settings → Tools → JCodeBuddy Incremental Build; press Start Watch if it was stopped; run the logged `fsmeta` commands; click Reconnect fs-meta |
| files changed by Maven were not compiled                 | the watch was stopped for the Maven run and never restarted                                 | press Start Watch (replays from the batch marker) or Rebuild to compile every source root        |
| red underlines in the Project view survive a clean build | the IDE build's file-problem state (`WolfTheProblemSolver`) was never cleared; a daemon restart does not touch it | press Refresh Errors, or Rebuild; files under the plugin's source roots are cleared |
| old errors remain after a good compile                   | highlighting was not restarted, or the file is not open                                     | check the notification/event log; reopen the file; re-run the compile                            |
| errors are on the wrong line                             | line/column convention mismatch                                                             | report it; compiler lines are 1-based and columns are 0-based here                               |
| IDE still builds on save                                 | auto-build or a Run configuration's Build step is still enabled                             | disable both                                                                                     |
| unresolved project classes                               | plugin output is not the module output IntelliJ uses                                        | align `Project Structure → Modules → Paths` with the plugin output, or set the module output     |
| IntelliJ build overwrites plugin classes                 | an explicit Build still runs and shares the output directory                                | remove the before-launch Build step, or use a separate module output for the external loop       |

For building, running in a sandbox IDE, and the exact bundled jars, see the plugin's own
[README](../webview/webview-intellij-incremental/README.md).

## Optional JSON report

`examples/fsmeta-reload` still writes
`project/target/jcodebuddy-diagnostics.json` because it is a standalone example and other tools may want
a file-based diagnostics contract. The IntelliJ plugin does **not** read that report. If you are using
the plugin, the report is unnecessary for editor errors.
