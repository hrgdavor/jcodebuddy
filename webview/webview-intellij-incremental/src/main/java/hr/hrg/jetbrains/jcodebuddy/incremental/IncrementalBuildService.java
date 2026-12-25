package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.problems.WolfTheProblemSolver;
import com.intellij.util.messages.MessageBusConnection;
import hr.hrg.jcodebuddy.compile.CountingNameEnvironment;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;
import hr.hrg.jcodebuddy.compile.WriteRegistry;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonWatch;
import hr.hrg.jcodebuddy.watch.WatchBatch;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.IBinaryField;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The project-level incremental build loop.
 *
 * <p>On project open this service:</p>
 * <ol>
 *   <li>collects the Java source roots and module compiler-output directories from the IntelliJ project;</li>
 *   <li>creates one {@link EcjIncrementalCompiler} per source root into the module's existing compiler output;</li>
 *   <li>compiles the source roots once, then subscribes to the project's fs-meta daemon;</li>
 *   <li>compiles exactly the changed files from each batch into that same output;</li>
 *   <li>publishes diagnostics in memory and restarts IntelliJ highlighting.</li>
 * </ol>
 *
 * <p>There is no JSON report, no intermediate diagnostics file and no IntelliJ build invocation. IntelliJ's
 * auto-build must be disabled by the user; this service is the writer of the compiler output in that setup.</p>
 *
 * <p>The fs-meta subscription can be paused independently of the compile loop ({@link #pauseWatch()} and
 * {@link #resumeWatch()}), which is what lets an external Maven run rewrite sources and class outputs
 * without this loop compiling each file as it appears.</p>
 *
 * <p>The diagnose checks live in {@link DiagnoseTool}, which reads this service through its package-private
 * members; that seam is deliberate — one answer per question, no second copy of the logic.</p>
 */
@Service(Service.Level.PROJECT)
public final class IncrementalBuildService implements Disposable {

    private static final Logger LOG = Logger.getInstance(IncrementalBuildService.class);

    final Project project;
    /** Source of the Problems tool window's Project Errors entries; independent of the Wolf solver below. */
    final ProblemsViewBridge problemsView;
    final IncrementalDiagnosticsService diagnostics;
    private final IncrementalLogService logService;
    /** Publishes each pass's output to the diagnostics store, the views and the log; see its class. */
    private final DiagnosticsPublisher publisher = new DiagnosticsPublisher(this);
    /** Reads the IDE's imported module model — source roots, outputs and classpaths; see its class. */
    final ModuleModelReader model = new ModuleModelReader(this);
    /** Owns the fs-meta subscription lifecycle — discovery, subscribe, pause, retry, health, marker; see its class. */
    private final WatchCoordinator coordinator = new WatchCoordinator(this);
    /** The identity of the class files this compiler wrote, and their lifecycle; see its class. */
    private final ClassOutputStore classOutputs = new ClassOutputStore(this);
    /**
     * The build-wide class-file write registry: ONE per project, handed to every compiler this service creates,
     * whatever module or chunk it compiles for. Each module's compiler has its own reader cache (its SharedIndex
     * is keyed by classpath), so a write recorded here is what tells a sibling module's cache that a class file
     * it cached has been rewritten — see {@link WriteRegistry} and the staleness check in the compile module's
     * name environment. Reused across passes: the sequence numbers only grow, and an observation stamped by an
     * earlier pass compares correctly against the later ones.
     */
    private final WriteRegistry writeRegistry = new WriteRegistry();
    /**
     * Persists the authoritative stores — compiled source hashes, diagnostics, output stamps and the
     * class-hash identities — off the compile thread, debounced; see its class. The stores stay
     * authoritative in memory; a pass only flags which store changed (latency plan, T4).
     */
    private final DebouncedPersist persist = new DebouncedPersist(this::writePersisted, PERSIST_DEBOUNCE_MILLIS);
    /** {@link DebouncedPersist} flag bits: which store a pending write covers. */
    static final int PERSIST_HASHES = 1;
    static final int PERSIST_DIAGNOSTICS = 2;
    static final int PERSIST_STAMPS = 4;
    /**
     * The debounce window: a burst of passes coalesces into one write per quiet window. A crash inside
     * the window loses the last passes' store writes; each store documents what that heals into — for the
     * hash store, the next session's fresh hashes disagree with the stale file and those files recompile.
     */
    private static final long PERSIST_DEBOUNCE_MILLIS = 150;
    /** The latest snapshot of each store for the persist thread; captured on the compile thread, written off it. */
    private volatile Map<Path, String> pendingHashSnapshot;
    private volatile List<Diagnostic> pendingDiagnostics;
    /**
     * Coalesces the pass-driven UI work — the daemon highlighting restart and the Problems-view
     * publication — off the compile thread (latency plan, T5). A burst of passes produces one
     * restart/publication per quiet window instead of one per pass; the publisher's own threading
     * (it posts pooled work and write actions itself) is unchanged, only the thread that starts it moves.
     */
    private final DebouncedPersist uiRefresh = new DebouncedPersist(this::writeUiRefreshed, UI_REFRESH_DEBOUNCE_MILLIS);
    static final int UI_HIGHLIGHTING = 1;
    static final int UI_WOLF = 2;
    private static final long UI_REFRESH_DEBOUNCE_MILLIS = 150;
    /** Detects POM-versus-model drift and coordinates the one IDE Maven reload the plugin performs; see its class. */
    private final MavenReloadCoordinator reloader = new MavenReloadCoordinator(this);
    private final JcodeBuddySettings settings;
    private final IncrementalToolSocket toolSocket;
    private final Object lifecycle = new Object();
    private final MessageBusConnection busConnection;
    private final AtomicBoolean rootsRefreshPending = new AtomicBoolean();
    private volatile ExecutorService worker;
    /**
     * The breakdown of the changed-only pass running on this thread. Set at the entry of a measured pass
     * ({@link #compileFromHashes}, {@link #apply}); {@link #log} attributes its own lines' cost to it, so the
     * {@code log} stage of the breakdown sees every line the pass wrote. {@code null} everywhere else — a log
     * line outside a measured pass is not measured.
     */
    private static final ThreadLocal<PassBreakdown> passTiming = new ThreadLocal<>();

    /**
     * The boilerplate-log gate of the small pass running on this thread (latency plan, Phase 1 item 5).
     * Armed by {@link #apply} for the warm single-file edit; {@link #logQuiet} holds the pass's
     * boilerplate lines while the gate is active and the pass end decides: a success drops them and the
     * breakdown stands alone, a failure releases them so the failure detail prints with its context.
     * {@code null} everywhere else — a pass that is not the small one logs every line it writes.
     */
    private static final ThreadLocal<PassQuiet> passQuiet = new ThreadLocal<>();

    private final AtomicBoolean started = new AtomicBoolean();
    /** True while any build is running; the tool window's indicator polls it. */
    private final AtomicBoolean buildRunning = new AtomicBoolean();
    private volatile boolean lastBuildOk = true;
    /**
     * The compiler errors of the last pass, so List Failed can show what the compiler said even for a file ECJ did not
     * name. A failure recorded only as "this file failed" is invisible in the Problems view and a placeholder in the
     * listing; the raw messages are the one thing that always exists.
     */
    volatile List<String> lastCompileErrors = List.of();
    /** The raw messages recorded while a pass runs; copied to {@link #lastCompileErrors} when it ends. */
    private final List<String> passErrors = java.util.Collections.synchronizedList(new ArrayList<>());

    /** Whether a build is in progress right now. */
    public boolean isBuildRunning() {
        return buildRunning.get();
    }

    /** Whether the last finished build succeeded; drives the indicator's colour when idle. */
    public boolean lastBuildOk() {
        return lastBuildOk;
    }
    volatile Path projectRoot;
    volatile List<SourceRoot> sourceRoots = List.of();
    private volatile Map<Path, EcjIncrementalCompiler> compilers = Map.of();
    /**
     * A clean rebuild runs as a cold build: every output was deleted, every class is written back, and no persisted
     * name index is trusted. That is what "recompile as after a git pull" means — the answer must not depend on
     * anything this session or an earlier one derived.
     */
    private volatile boolean coldBuild;
    /** After a clean rebuild the outputs are deleted, so every class must be written back, never skipped as identical. */
    private volatile boolean forceWriteAll;

    /** A stable key for a group: module and its output, because main and test do not share imports. */
    private static String groupKey(List<SourceRoot> group) {
        SourceRoot first = group.get(0);
        return first.module().getName() + "|" + first.output();
    }

    /** Each group's effective classpath, so a parallel chunk compiles in the same environment. */
    volatile Map<Path, String> classpathByRoot = Map.of();

    /** The union classpath of the last compiler build, used by Diagnose. */
    volatile List<String> unionClasspath = List.of();
    final Set<Path> failedFiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The files behind the most recent pass's counts, kept for the on-demand <b>Dump Changed</b>. */
    private volatile PassReport lastPass;
    volatile String sourceSignature = "";
    private volatile String classpathSignature = "";
    private volatile DiagnosticStateStore diagnosticState;
    private volatile CompiledHashStore hashStore;
    private volatile Map<Path, String> compiledHashes = Map.of();
    private volatile boolean fullCompileRequired;

    public IncrementalBuildService(@NotNull Project project) {
        this.project = project;
        this.problemsView = new ProblemsViewBridge(project, this::log);
        this.diagnostics = project.getService(IncrementalDiagnosticsService.class);
        this.logService = project.getService(IncrementalLogService.class);
        this.settings = project.getService(JcodeBuddySettings.class);
        this.toolSocket = new IncrementalToolSocket(project, this);
        this.busConnection = project.getMessageBus().connect(this);
        this.busConnection.subscribe(ModuleRootListener.TOPIC, new ModuleRootListener() {
            @Override
            public void rootsChanged(@NotNull ModuleRootEvent event) {
                requestRootsRefresh();
            }
        });
    }

    /** Starts the loop once per project when the project-level setting is enabled. */
    public void start() {
        if (!settings.isEnabled()) {
            log("Start requested but the project setting is disabled");
            return;
        }
        synchronized (lifecycle) {
            if (!started.compareAndSet(false, true)) {
                log("Start requested but the incremental build is already started");
                applyToolSocketState();
                return;
            }
            String base = project.getBasePath();
            if (base == null) {
                started.set(false);
                notify("Project has no base directory; incremental build was not started.", NotificationType.WARNING);
                return;
            }
            projectRoot = Path.of(base).toAbsolutePath().normalize();
            log("Starting incremental build for " + projectRoot);
            Runtime runtime = Runtime.getRuntime();
            log("IDE heap: max=" + (runtime.maxMemory() / (1024 * 1024)) + "MB, used="
                    + ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)) + "MB");
            worker = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "jcodebuddy-incremental-build");
                thread.setDaemon(true);
                return thread;
            });
            worker.submit(this::initialize);
            coordinator.scheduleHealth();
            applyToolSocketState();
        }
    }

    /** Starts or stops the live tool endpoint to match the project settings; idempotent. */
    private void applyToolSocketState() {
        if (!settings.isEnabled() || !settings.isSocketEnabled()) {
            toolSocket.stop();
            return;
        }
        toolSocket.start();
    }

    /** Applies a changed project-level setting without restarting the IDE. */
    public void applyEnabledState() {
        if (settings.isEnabled()) {
            start();
        } else {
            stop();
            DiagnosticStateStore state = diagnosticState;
            if (state != null) {
                state.clear();
            }
        }
        applyToolSocketState();
    }

    /** Compiles every source root again, on the worker thread. */
    public void rebuild() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before rebuilding.", NotificationType.WARNING);
            return;
        }
        start();
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (!started.get()) {
                return;
            }
            log("Manual full rebuild requested");
            // A rebuild means "make the outputs match the sources", not "recompile everything": the hash store and
            // the class files on disk already say what is stale. When the setting is on, the rebuild compiles the
            // changed files and the ones whose class output is missing, and leaves the rest alone — the same
            // outputs, a fraction of the work. A genuinely clean rebuild clears the hash state (the
            // fullCompileRequired path) or is requested from the settings.
            Tally tally = JcodeBuddySettings.getInstance(project).isIncrementalRebuild()
                    ? compileFromHashes("manual rebuild")
                    : compileAll();
            // The class-hash store describes the files on disk, not the success of the pass. ECJ writes the classes it
            // managed to generate even when a unit fails, and a store that skipped those leaves the next Rebuild All
            // reporting classes as "not ours" that are already ours.
            // The Problems view and the Project view read Wolf, an editor's squiggles come from the annotator: both
            // views are fed here, so a compile failure cannot be visible in one and missing from the other.
            reportProjectViewProblems();
            if (tally.ok) {
                publishStageOutputs(tally);
                fullCompileRequired = false;
                coordinator.saveMarkerFromDaemon();
            } else {
                fullCompileRequired = true;
            }
        });
    }

    /**
     * Recompiles every source and rewrites each class file whose bytes differ from this compiler's output.
     *
     * <p>This is the "Maven has just overwritten my classes" action: an incremental rebuild skips unchanged
     * sources and would leave Maven's bytecode in place, while this pass recompiles everything and restores
     * the bytes our compiler produces — the variant that matches what the plugin normally emits.</p>
     */
    public void rebuildAllEcj() {
        submitRebuild("Rebuild All (ECJ) requested: every source is recompiled and differing class bytes rewritten",
                false);
    }

    /** Deletes the compiled classes first, then compiles everything: the from-scratch time. */
    public void cleanRebuild() {
        submitRebuild("Clean rebuild requested: class outputs are deleted, then every source is compiled", true);
    }

    private void submitRebuild(String message, boolean clean) {
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (!started.get()) {
                return;
            }
            log(message);
            // Only a clean rebuild pays for the POM-versus-model comparison: it is about to delete every output, so
            // compiling against a model that lags a POM edit would be destructive AND noisy (measured: POM
            // jetty-version 12.1.13, model Jetty 9.4.56, 119 bogus errors). Regular incremental and Rebuild All
            // passes stay exactly as fast as before; they already tolerate a POM change the way they always have.
            if (clean && reloader.reloadNeeded()) {
                log("A POM change or unresolved types from the previous pass suggest the IDE Maven model is behind "
                        + "the project; reloading it before the clean rebuild");
                boolean updated = reloader.reloadAndWait(10_000);
                if (updated) {
                    log("IDE Maven model updated; continuing with Clean Rebuild");
                } else {
                    log("The IDE Maven reload did not change the classpath within 20s; continuing the clean "
                            + "rebuild — if the compile reports missing types, reload the Maven project manually");
                }
            }
            long startedAt = System.nanoTime();
            // A requested rebuild is one batch; only the ordinary "unchanged files" path uses the pairs.
            singleBatchPass = !clean;
            if (!clean) {
                long verifyStart = System.nanoTime();
                // Rebuild All verifies against the saved class identities; a debounced write from the
                // previous pass must land before the comparison reads them.
                persist.flushPending();
                Map<String, String> stored = storedClassHashes();
                if (!stored.isEmpty()) {
                    Map<String, String> actual = classHashes();
                    int replaced = 0;
                    for (Map.Entry<String, String> entry : stored.entrySet()) {
                        if (!entry.getValue().equals(actual.get(entry.getKey()))) {
                            replaced++;
                        }
                    }
                    if (replaced == 0) {
                        log("Rebuild All (ECJ): all " + stored.size() + " class file(s) still carry this compiler's "
                                + "bytes, nothing to rewrite (verified in "
                                + millis(System.nanoTime() - verifyStart) + "ms)");
                        singleBatchPass = false;
                        return;
                    }
                    log("Rebuild All (ECJ): " + replaced + " of " + stored.size()
                            + " class file(s) no longer carry this compiler's bytes; recompiling");
                    // Only the sources that own the overwritten classes need recompiling. A few files after a partial
                    // Maven build is the common case, and that path is the incremental one.
                    Set<Path> owners = ownersOf(stored, actual);
                    if (owners != null && owners.size() <= 2400) {
                        singleBatchPass = false;
                        log("Rebuild All (ECJ): " + owners.size() + " source file(s) own the overwritten class(es); "
                                + "recompiling only them");
                        Tally ownerTally = compileChanged(new LinkedHashSet<>(owners), Set.of(),
                                PassBreakdown.start("rebuild owners"));
                        saveOwnClassHashes();
                        publishStageOutputs(ownerTally);
                        log("Rebuild All (ECJ) done: " + ownerTally.changedOutputs + " class file(s) rewritten to this "
                                + "compiler's bytes, " + ownerTally.unchangedOutputs + " were already identical, "
                                + (System.nanoTime() - startedAt) / 1_000_000 + "ms");
                        return;
                    }
                }
            }
            Map<String, String> previousClasses = Map.of();
            classOutputs.markForPrune();
            if (clean) {
                // The point of a clean build is to prove every class was rebuilt AND that rebuilding it
                // reproduces the same bytes. So the previous output is hashed before it is deleted, and
                // compared afterwards. Nothing else about the build state is cleared: the source hashes and
                // output stamps stay valid, because the same sources still produce the same outputs.
                previousClasses = classHashes();
                log("Clean rebuild: snapshotted " + previousClasses.size() + " class file hash(es), deleted "
                        + deleteClassOutputs() + " class file(s), kept " + classOutputs.keptForeignClassCount()
                        + " produced by another tool (no source in this build)");
            }
            boolean wasCold = coldBuild;
            if (clean) {
                coldBuild = true;
                forceWriteAll = true;
                // Delete **every** name index, not just the legacy single-file one. The compiler keeps one index per
                // classpath (`name-index-<key>.txt`), and that key is the classpath string, which does not change when
                // a clean rebuild empties and refills the directories. A surviving index then answers "this directory
                // has no such type" for a directory that now has it — measured on nexios-server: `nexios-api` held all
                // ten classes including DedicatedAgent, and the server still failed with "DedicatedAgent cannot be
                // resolved" because its index predated the rebuild.
                deleteNameIndexes();
                try {
                    compilers = createCompilers(sourceRoots);
                    compilers.values().forEach(chunk -> chunk.setOutputEmpty(true));
                } catch (RuntimeException | Error failed) {
                    log("Clean rebuild could not prepare the compilers: " + failed);
                    for (StackTraceElement frame : failed.getStackTrace()) {
                        if (frame.getClassName().startsWith("hr.hrg.")) {
                            log("  at " + frame);
                            break;
                        }
                    }
                    throw failed;
                }
            }
            if (!clean) {
            }
            Tally tally;
            try {
                tally = compileAll();
            } catch (RuntimeException | Error failed) {
                // A failure here used to disappear into the IDE log, leaving the tool window showing only the
                // lines before it (a build that "skips"). Say what failed, where, so it is diagnosable from the log.
                log("Full compile failed: " + failed);
                for (StackTraceElement frame : failed.getStackTrace()) {
                    if (frame.getClassName().startsWith("hr.hrg.")) {
                        log("  at " + frame);
                        break;
                    }
                }
                throw failed;
            } finally {
                coldBuild = wasCold;
            }
            long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
            if (tally.ok) {
                fullCompileRequired = false;
                coordinator.saveMarkerFromDaemon();
            } else {
                fullCompileRequired = true;
            }
            if (clean) {
                log("Full build (clean rebuild) done: " + tally.classes + " class(es) from " + tally.changedFiles
                        + " file(s) in " + elapsedMillis + "ms; " + compareClassHashes(previousClasses));
            } else {
                log("Rebuild All (ECJ) done: " + tally.changedOutputs + " class file(s) rewritten to this compiler's "
                        + "bytes, " + tally.unchangedOutputs + " were already identical, " + tally.classes
                        + " class(es) in " + elapsedMillis + "ms");
            }
            singleBatchPass = false;
        });
    }

    /**
     * The sources that own the class files whose bytes changed, or {@code null} when one cannot be mapped.
     *
     * <p>{@code pkg/Type$Inner.class} maps to {@code pkg/Type.java}; a class with no source in this build (a stale
     * output, a generated file whose source root is gone) makes the answer unknown, and a full rebuild is run.</p>
     */
    private Set<Path> ownersOf(Map<String, String> stored, Map<String, String> actual) {
        Set<Path> owners = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : stored.entrySet()) {
            if (entry.getValue().equals(actual.get(entry.getKey()))) {
                continue;
            }
            Path classFile = Path.of(entry.getKey());
            String relative = null;
            List<SourceRoot> owner = null;
            for (List<SourceRoot> group : sourceGroups()) {
                Path output = group.get(0).output().toAbsolutePath().normalize();
                if (classFile.startsWith(output)) {
                    relative = output.relativize(classFile).toString().replace('\\', '/');
                    owner = group;
                    break;
                }
            }
            if (relative == null || !relative.endsWith(".class")) {
                return null;
            }
            String typeName = relative.substring(0, relative.length() - ".class".length());
            int nested = typeName.indexOf('$');
            if (nested > 0) {
                typeName = typeName.substring(0, nested);
            }
            Path source = null;
            for (SourceRoot root : owner) {
                Path candidate = root.root().resolve(typeName + ".java");
                if (Files.isRegularFile(candidate)) {
                    source = candidate;
                    break;
                }
            }
            if (source == null) {
                return null;
            }
            owners.add(source);
        }
        return owners;
    }

    /**
     * Reports the class files this pass produced to the fs-meta build stage, so a later stage reacts to generated
     * output that the source stream never carries.
     *
     * <p>Only files actually written are named: an identical class file is not rewritten, so it produces no event and
     * no downstream work. Publishing uses the connection the watch already holds and requires the project to declare
     * its stages in {@code .fs-meta/build.json}.</p>
     */
    private void publishStageOutputs(Tally tally) {
        FsMetaDaemonWatch current = coordinator.currentWatch();
        if (current == null || projectRoot == null || tally == null) {
            return;
        }
        if (!Files.isRegularFile(projectRoot.resolve(".fs-meta").resolve("build.json"))) {
            return;
        }
        List<FsMetaDaemonWatch.StageFile> published = new ArrayList<>();
        for (String path : tally.changedOutputPaths) {
            Path file;
            try {
                file = Path.of(path);
            } catch (RuntimeException invalid) {
                continue;
            }
            Path absolute = file.isAbsolute() ? file : projectRoot.resolve(file);
            if (!absolute.startsWith(projectRoot) || !Files.isRegularFile(absolute)) {
                continue;
            }
            String name = projectRoot.relativize(absolute).toString().replace('\\', '/');
            published.add(new FsMetaDaemonWatch.StageFile(name, identityOf(absolute)));
        }
        if (published.isEmpty()) {
            return;
        }
        if (current.publishStageFiles(published)) {
            log("Stage " + (Integer.getInteger("jcodebuddy.stage.level", 0) + 1) + ": published "
                    + published.size() + " generated file(s) with their content hash");
        } else {
            log("Stage " + (Integer.getInteger("jcodebuddy.stage.level", 0) + 1) + ": " + published.size()
                    + " generated file(s) not published (no stage connection)");
        }
    }

    /**
     * The identity a produced file is published with: the WyHash of its raw bytes, its size, and its modification
     * time.
     *
     * <p>Raw bytes, not LF-normalised: a class file is binary, and the stage that owns class output declares
     * {@code hashMode: none}, which is the same thing. The size and mtime are what lets the daemon verify the stat and
     * refuse a stale identity instead of recording it.</p>
     */
    private FsMetaDaemonWatch.StageFile.Identity identityOf(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            long hash = hr.hrg.wyhash.Wyhash64.hash(0, bytes);
            java.nio.file.attribute.FileTime modified = Files.getLastModifiedTime(file);
            java.time.Instant instant = modified.toInstant();
            long mtimeNs = instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
            return new FsMetaDaemonWatch.StageFile.Identity(hash, bytes.length, mtimeNs);
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** Writes the identity of the classes this compiler wrote; see {@link ClassOutputStore#saveOwnClassHashes()}. */
    private int saveOwnClassHashes() {
        return classOutputs.saveOwnClassHashes();
    }

    /** Forgets the classes a source produced; see {@link ClassOutputStore#forgetClassesOf(Path)}. */
    private void forgetClassesOf(Path source) {
        classOutputs.forgetClassesOf(source);
    }

    Map<String, String> storedClassHashes() {
        return classOutputs.storedClassHashes();
    }

    /**
     * The hashes of one file, for an external watcher that wants to skip identical content.
     *
     * <p>Both identities are returned: the file's own content hash (WyHash over its bytes, LF-normalised) and, when
     * the file is a Java source this build owns, the class file it produces with the hash this compiler recorded.
     * A caller compares them with its own last-seen values and skips sending what did not change.</p>
     */
    public Map<String, Object> fileHashes(Path file) {
        Map<String, Object> answer = new LinkedHashMap<>();
        Path absolute = file.toAbsolutePath().normalize();
        answer.put("path", absolute.toString());
        try {
            answer.put("hash", CompiledHashStore.hash(absolute));
        } catch (IOException unreadable) {
            answer.put("hash", null);
            answer.put("error", unreadable.getMessage());
            return answer;
        }
        answer.put("recordedHash", compiledHashes.get(absolute));
        SourceRoot root = rootFor(absolute);
        if (root != null && absolute.toString().endsWith(".java")) {
            String relative = root.root().toAbsolutePath().normalize().relativize(absolute).toString()
                    .replace('\\', '/');
            String typeName = relative.substring(0, relative.length() - ".java".length());
            Path classFile = root.output().toAbsolutePath().normalize().resolve(typeName + ".class");
            answer.put("classFile", classFile.toString());
            if (Files.isRegularFile(classFile)) {
                try {
                    answer.put("classHash", CompiledHashStore.hash(classFile));
                } catch (IOException unreadable) {
                    answer.put("classHash", null);
                }
                answer.put("recordedClassHash", storedClassHashes().get(classFile.toString()));
            }
        }
        return answer;
    }

    Map<String, String> classHashes() {
        return classOutputs.classHashes();
    }

    /** How the freshly compiled classes compare with the snapshot taken before the clean rebuild. */
    private String compareClassHashes(Map<String, String> previous) {
        return classOutputs.compareClassHashes(previous);
    }

    /** Whether any module output was written by something other than this plugin since it last compiled. */
    private boolean outputsChangedExternally() {
        return classOutputs.outputsChangedExternally();
    }

    /** File count plus newest modification time of the {@code .class} files in an output directory. */
    static String outputSignature(Path output) {
        return ClassOutputStore.outputSignature(output);
    }

    /**
     * Records the outputs as this plugin left them — the walk and the writes happen on the persist thread,
     * debounced; see {@link ClassOutputStore#rememberOutputStamps()}. The pass-entry guard in
     * {@link #compileFromHashes} flushes whatever is pending before it compares disk signatures to the
     * saved stamps, so the ordering that guard needs holds.
     */
    private void rememberOutputStamps() {
        persist.request(PERSIST_STAMPS);
    }

    /** Deletes the class files this build can regenerate, and keeps the ones it cannot. */
    private int deleteClassOutputs() {
        return classOutputs.deleteClassOutputs();
    }

    /** Whether a source in {@code group} would produce this class file, so deleting it loses nothing. */
    boolean hasRegeneratingSource(Path classFile, List<SourceRoot> group) {
        return classOutputs.hasRegeneratingSource(classFile, group);
    }

    /** Checks the build's state against the disk on the worker thread; the checks live in {@link DiagnoseTool}. */
    public void diagnose() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before diagnosing it.",
                    NotificationType.WARNING);
            return;
        }
        log("Diagnose: checking class hashes, source ledger, output stamps, ownership and problem markers");
        submitToWorker(this::runDiagnose);
    }

    private void runDiagnose() {
        new DiagnoseTool(this).run();
    }

    /** Simple type name to declaring source, for every type this build owns. */
    /** Simple name to declaring source, rebuilt at most once per roots generation: a failing pass asks for it once. */
    private volatile Map<String, Path> projectTypeCache;
    private volatile List<SourceRoot> projectTypeRoots;

    Map<String, Path> projectTypes() {
        List<SourceRoot> roots = sourceRoots;
        Map<String, Path> cached = projectTypeCache;
        if (cached != null && projectTypeRoots == roots) {
            return cached;
        }
        Map<String, Path> types = new LinkedHashMap<>();
        for (SourceRoot root : roots) {
            for (Path file : javaFiles(root.root())) {
                String name = file.getFileName().toString();
                if (name.endsWith(".java")) {
                    types.putIfAbsent(name.substring(0, name.length() - ".java".length()), file);
                }
            }
        }
        projectTypeCache = Map.copyOf(types);
        projectTypeRoots = roots;
        return projectTypeCache;
    }

    DiagnosticTriage.Result currentTriage() {
        List<Diagnostic> all = diagnostics.snapshot();
        if (all.isEmpty()) {
            return null;
        }
        return DiagnosticTriage.analyse(all, projectTypes(), Set.copyOf(lastCompiledFiles));
    }

    /** Retries only the files currently recorded as failed, across all source roots, on the worker thread. */
    public void retryFailed() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before retrying.", NotificationType.WARNING);
            return;
        }
        start();
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (!started.get()) {
                return;
            }
            if (failedFiles.isEmpty()) {
                log("Retry failed: no failed files");
                notify("There are no failed classes to retry.", NotificationType.INFORMATION);
                return;
            }
            log("Retry failed: " + failedFiles.size() + " file(s)");
            int pass = 0;
            boolean progressed;
            do {
                pass++;
                progressed = false;
                Map<Path, Set<Path>> byRoot = new LinkedHashMap<>();
                for (Path failed : failedFiles) {
                    SourceRoot root = rootFor(failed);
                    if (root == null) {
                        log("Retry failed: no source root for " + failed);
                        continue;
                    }
                    byRoot.computeIfAbsent(root.root(), ignored -> new LinkedHashSet<>()).add(failed);
                }
                for (SourceRoot root : sourceRoots) {
                    Set<Path> files = byRoot.get(root.root());
                    EcjIncrementalCompiler compiler = compilers.get(root.root());
                    if (compiler == null) {
                        compiler = compilerForMissingRoot(root);
                    }
                    if (files == null || files.isEmpty() || compiler == null) {
                        continue;
                    }
                    log("Retry pass " + pass + " [" + root.module().getName() + "] "
                            + files.size() + " failed file(s)");
                    boolean ok = compileRoot(compiler, files, true);
                    if (ok) {
                        failedFiles.removeAll(files);
                        rememberHashes(javaFiles(root.root()));
                        clearProjectViewProblems(files);
                        publish(root, compiler);
                        progressed = true;
                    } else {
                        failedFiles.removeAll(files);
                        failedFiles.addAll(errorFiles(compiler, files, root.root()));
                        publish(root, compiler);
                    }
                }
                saveHashes();
            } while (progressed && !failedFiles.isEmpty() && pass < 5);

            refreshHighlighting();
            log("Retry failed finished: " + failedFiles.size() + " file(s) still failing");
            if (failedFiles.isEmpty()) {
                fullCompileRequired = false;
                clearProjectViewProblems(null);
                notify("Failed classes are fixed.", NotificationType.INFORMATION);
            } else {
                listFailed();
            }
        });
    }

    /** Logs every failed file and its compiler diagnostics in a form that can be copied from the tool window. */
    public void listFailed() {
        List<Path> failed = new ArrayList<>(failedFiles);
        failed.sort(java.util.Comparator.naturalOrder());
        log("Failed files: " + failed.size());
        DiagnosticTriage.Result triage = lastTriage;
        if (triage != null && (triage.hasCascade() || !triage.causes().isEmpty())) {
            log("Root cause summary: " + DiagnosticTriage.line(triage));
        }
        Map<String, Integer> byModule = new LinkedHashMap<>();
        for (Path file : failed) {
            SourceRoot root = rootFor(file);
            String module = root == null ? "<unknown module>" : root.module().getName();
            byModule.merge(module, 1, Integer::sum);
            // One line per failed file, not one per error: the Problems view already carries the per-error detail, and
            // a list of hundreds of diagnostics in a text area is something to scroll past rather than read. The path
            // is absolute so the log's path handling can open it.
            log(file.toString());
        }
        for (Map.Entry<String, Integer> entry : byModule.entrySet()) {
            log("Failed summary [" + entry.getKey() + "]: " + entry.getValue());
        }
    }

    /** The raw compiler messages of the last pass, deduplicated and bounded. */
    private static List<String> bounded(List<String> errors) {
        List<String> unique = new ArrayList<>();
        synchronized (errors) {
            for (String error : errors) {
                String text = error == null ? "" : error.trim();
                if (!text.isEmpty() && !unique.contains(text)) {
                    unique.add(text);
                }
            }
        }
        return List.copyOf(unique.size() > 50 ? unique.subList(0, 50) : unique);
    }

    /** Drops the current fs-meta subscription and attempts daemon discovery again. */
    public void reconnectFsMeta() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before reconnecting.", NotificationType.WARNING);
            return;
        }
        start();
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (!started.get()) {
                return;
            }
            log("Manual fs-meta reconnect requested");
            coordinator.stopWatch();
            coordinator.startWatch();
        });
    }

    /**
     * Stops the fs-meta subscription so an external build (for example {@code mvn generate-sources}) can
     * rewrite sources and class outputs without this loop compiling them as they appear.
     *
     * <p>Only the subscription stops. The compile loop, the compilers and the persisted state stay alive, so
     * <b>Rebuild</b>, <b>Refresh Roots</b> and the editor diagnostics keep working. This action does not move
     * the batch marker, so <b>Start Watch</b> replays every generation the daemon recorded during the pause;
     * those files are hash-checked, so a replay of an already compiled file costs no ECJ write.</p>
     */
    public void pauseWatch() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before pausing the watch.",
                    NotificationType.WARNING);
            return;
        }
        if (!coordinator.markPaused()) {
            log("Watch is already paused; nothing to stop");
            return;
        }
        coordinator.resetSkipLog();
        log("Watch paused at batch marker " + coordinator.appliedBatch()
                + ": fs-meta changes will not trigger a compile until Start Watch"
                + (worker == null ? "" : "; a compile that is already running finishes first"));
        submitToWorker(() -> {
            FsMetaDaemonWatch current = coordinator.currentWatch();
            if (current != null) {
                log("Stopped fs-meta subscription; it had read up to batch " + current.lastAppliedBatch());
            }
            coordinator.stopWatch();
        });
    }

    /**
     * Re-subscribes to fs-meta after {@link #pauseWatch()} and replays from the last applied batch marker,
     * so nothing that changed during the pause is lost. Called while the watch is not paused, it is a manual
     * re-subscribe from the same marker.
     */
    public void resumeWatch() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project before starting the watch.",
                    NotificationType.WARNING);
            return;
        }
        boolean wasPaused = coordinator.markResumed();
        if (wasPaused) {
            coordinator.resetSkipLog();
            log("Watch resumed: replaying fs-meta from batch marker " + coordinator.appliedBatch());
        } else {
            log("Watch is not paused; re-subscribing from batch marker " + coordinator.appliedBatch());
        }
        if (!started.get()) {
            start();
        }
        submitToWorker(() -> {
            if (!started.get()) {
                return;
            }
            long marker = coordinator.appliedBatch();
            coordinator.startWatch();
            if (wasPaused) {
                // The subscription replays every batch after the marker, but a replayed file whose content
                // hash matches the compiled generation is skipped. This hash pass is the authoritative
                // incremental build, so its counts describe what actually changed while the watch was
                // stopped — including changes the replay filters out and files that no longer exist.
                Tally tally = compileFromHashes("watch resumed");
                log("Start Watch: resumed from batch marker " + marker + "; " + tally.summary());
                rememberPass("Start Watch", tally);
            }
        });
    }

    /** Whether <b>Stop Watch</b> is in effect: the compile loop runs, but no fs-meta batch is consumed. */
    public boolean isWatchPaused() {
        return coordinator.isPaused();
    }

    /** Submits work to the loop's single thread; a stop between the click and the submit must not throw on the EDT. */
    private void submitToWorker(Runnable task) {
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        try {
            current.submit(task);
        } catch (RejectedExecutionException stopped) {
            log("Ignoring the request because the incremental build was stopped");
        }
    }

    /** The loop's single worker thread, or {@code null} when stopped; the watch coordinator submits batches to it. */
    ExecutorService worker() {
        return worker;
    }

    /** Whether the loop is started; the watch coordinator gates its lifecycle on this. */
    boolean isStarted() {
        return started.get();
    }

    /**
     * Re-runs editor highlighting against the current diagnostic map without compiling or rebuilding, and
     * clears the Project-view problem marks of files this loop has compiled
     * ({@link #clearProjectViewProblems(Collection)}).
     */
    public void refreshErrors() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project first.", NotificationType.WARNING);
            return;
        }
        List<Diagnostic> current = currentDiagnostics();
        log("Refreshing error markers (no compile): " + current.size() + " diagnostic(s)");
        // "Refresh Errors" is also the button a person presses to see *what* is wrong; logging only that a refresh
        // happened made it answer "nothing" while the list held sixteen errors.
        for (int shown = 0; shown < Math.min(current.size(), 25); shown++) {
            Diagnostic diagnostic = current.get(shown);
            log("  " + diagnostic.file() + ":" + diagnostic.line() + "  " + diagnostic.message());
        }
        if (current.size() > 25) {
            log("  ... " + (current.size() - 25) + " more; see the Errors tab");
        }
        // Publishing first, clearing second: the Problems view reads WolfTheProblemSolver, so a refresh that only
        // cleared could never bring back a diagnostic that was already known - which is what "refresh shows nothing"
        // looked like.
        reportProjectViewProblems();
        ApplicationManager.getApplication().executeOnPooledThread(() -> clearProjectViewProblems(null));
        refreshHighlighting();
    }

    /** Re-scans IntelliJ's module model for source roots added/removed by a branch or submodule change. */
    public void refreshRoots() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project first.", NotificationType.WARNING);
            return;
        }
        start();
        requestRootsRefresh();
    }

    /** Writes the currently available Java source roots and outputs to the build log. */
    public void listRoots() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project first.", NotificationType.WARNING);
            return;
        }
        start();
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (started.get()) {
                logCurrentRoots();
            }
        });
    }

    /**
     * Whether the incremental loop is running; the state the live tool socket reports as {@code running}.
     */
    public boolean isRunning() {
        return started.get();
    }

    /** Whether the project setting enables the build; a consumer reports this before offering commands. */
    public boolean isEnabledForProject() {
        return settings.isEnabled();
    }

    /**
     * The fs-meta subscription state, as a consumer renders it: {@code stopped}, {@code paused},
     * {@code not-attached}, {@code disconnected} or {@code watching}.
     */
    public String watchState() {
        return coordinator.watchState();
    }

    /** The last fs-meta batch a compile was applied for, or {@code -1} before the first one. */
    public long appliedBatch() {
        return coordinator.appliedBatch();
    }

    /** The daemon root the last subscription used, or {@code null}. */
    public Path daemonRootPath() {
        return coordinator.daemonRoot();
    }

    /** The fs-meta socket the last subscription used, or {@code null}. */
    public Path daemonSocketPath() {
        return coordinator.daemonSocket();
    }

    /** How many files are waiting for a retry after a failed compile. */
    public int failedFileCount() {
        return failedFiles.size();
    }

    /** The Java source roots this loop compiles, in dependency order; the data behind {@code build.roots}. */
    public List<SourceRootInfo> sourceRoots() {
        List<SourceRootInfo> roots = new ArrayList<>(sourceRoots.size());
        for (SourceRoot root : sourceRoots) {
            roots.add(new SourceRootInfo(root.module().getName(), root.root().toString(),
                    root.output().toString(), root.test()));
        }
        return List.copyOf(roots);
    }

    /** One source root as a consumer sees it, with absolute paths. */
    public record SourceRootInfo(String module, String root, String output, boolean test) {
    }

    private void requestRootsRefresh() {
        if (!started.get() || !rootsRefreshPending.compareAndSet(false, true)) {
            return;
        }
        ExecutorService current = worker;
        if (current == null) {
            rootsRefreshPending.set(false);
            return;
        }
        current.submit(() -> {
            rootsRefreshPending.set(false);
            if (started.get()) {
                refreshRootsOnWorker();
            }
        });
    }

    private void refreshRootsOnWorker() {
        List<SourceRoot> next = collectSourceRoots();
        Set<Path> oldPaths = new LinkedHashSet<>();
        for (SourceRoot root : sourceRoots) {
            oldPaths.add(root.root());
        }
        Set<Path> newPaths = new LinkedHashSet<>();
        for (SourceRoot root : next) {
            newPaths.add(root.root());
        }
        String nextSignature = signature(next);
        boolean changed = !oldPaths.equals(newPaths) || !nextSignature.equals(signature(sourceRoots));
        if (!changed) {
            log("Source roots unchanged (" + next.size() + " root(s))");
            return;
        }
        log("Source roots changed: " + sourceRoots.size() + " -> " + next.size());
        sourceRoots = next;
        compilers = createCompilers(next);
        // Roots refresh is a point a count may recompute (latency plan, T3): outputs may have moved with
        // the roots, and the hash pass that follows resyncs the source counts anyway.
        classOutputs.seedClassCounts();
        sourceSignature = signature(next) + "|" + classpathSignature;
        seedHashesForNewRoots(next, oldPaths);
        compileFromHashes("source roots refreshed");
        if (failedFiles.isEmpty()) {
            coordinator.saveMarker(coordinator.headFromDaemon());
        }
        coordinator.stopWatch();
        coordinator.startWatch();
    }

    private void seedHashesForNewRoots(List<SourceRoot> roots, Set<Path> oldRoots) {
        int seeded = 0;
        for (SourceRoot root : roots) {
            if (oldRoots.contains(root.root())) {
                continue;
            }
            for (Path file : javaFiles(root.root())) {
                if (!diagnostics.forFile(file.toString()).isEmpty()) {
                    continue;
                }
                Path classFile = primaryClassPath(root, file);
                if (classFile == null || !Files.isRegularFile(classFile)) {
                    continue;
                }
                try {
                    compiledHashes.put(file, CompiledHashStore.hash(file));
                    seeded++;
                } catch (IOException ignored) {
                    // Leave it unseeded; it will be compiled.
                }
            }
        }
        if (seeded > 0) {
            saveHashes();
            log("Seeded " + seeded + " hash(es) from existing classes in new source root(s)");
        }
    }

    private void logCurrentRoots() {
        log("Available Java source roots (" + sourceRoots.size() + "):");
        for (SourceRoot root : sourceRoots) {
            log("  " + (root.test() ? "TEST" : "MAIN") + " [" + root.module().getName() + "] "
                    + root.root() + " -> " + root.output());
        }
    }

    /** The running subscription for a daemon root, or {@code null} when this project is not subscribed. */
    public static IncrementalBuildService activeFor(Path daemonRoot) {
        WatchCoordinator coordinator = WatchCoordinator.activeFor(daemonRoot);
        return coordinator != null ? coordinator.service() : null;
    }

    /** Whether a live subscription exists right now. */
    public boolean isSubscribed() {
        return coordinator.isSubscribed();
    }

    /** Joins this project's batch stream instead of opening a second socket to the same daemon. */
    public void addBatchConsumer(java.util.function.Consumer<WatchBatch> consumer) {
        coordinator.addBatchConsumer(consumer);
    }

    public void removeBatchConsumer(java.util.function.Consumer<WatchBatch> consumer) {
        coordinator.removeBatchConsumer(consumer);
    }

    private void stop() {
        synchronized (lifecycle) {
            if (!started.compareAndSet(true, false)) {
                return;
            }
            log("Stopping incremental build");
            toolSocket.stop();
            // A pause is a property of the running loop: re-enabling the project setting must watch again.
            coordinator.resetPauseState();
            coordinator.stopWatch();
            ExecutorService currentWorker = worker;
            worker = null;
            if (currentWorker != null) {
                currentWorker.shutdownNow();
                try {
                    currentWorker.awaitTermination(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            diagnostics.clear();
            if (!project.isDisposed()) {
                refreshHighlighting();
            }
        }
    }

    private void initialize() {
        try {
            if (!started.get()) {
                return;
            }
            String watcherWarning = FsMetaVfsWatcher.duplicateWatcherWarning();
            if (watcherWarning != null) {
                log("================================================================================");
                log("!! JCodeBuddy WARNING: IntelliJ's native VFS watcher is ALSO running.");
                log("!! To use only fs-meta, add this VM option: -Didea.filewatcher.disabled=true");
                log("!! Help | Edit Custom VM Options, then restart IntelliJ.");
                log("!! This option is global for every project in this IDE.");
                log("================================================================================");
                notify(watcherWarning, NotificationType.WARNING);
            }
            sourceRoots = collectSourceRoots();
            if (sourceRoots.isEmpty() || !started.get()) {
                log("No Java source roots found; incremental build is idle");
                return;
            }
            log("Discovered " + sourceRoots.size() + " Java source root(s) across modules");
            compilers = createCompilers(sourceRoots);
            sourceSignature = signature(sourceRoots) + "|" + classpathSignature;
            coordinator.initBatchState();
            diagnosticState = new DiagnosticStateStore(projectRoot);
            hashStore = new CompiledHashStore(projectRoot);
            CompiledHashStore.State hashes = hashStore.load();
            compiledHashes = new LinkedHashMap<>(hashes.hashes());
            classOutputs.loadOwnClassHashes();
            // The incomplete-output check reads maintained counts, never a per-pass walk; this is one of
            // the points a count may recompute — startup — so the first pass reads real numbers (T3).
            classOutputs.seedClassCounts();
            // Diagnostics are persisted so a restart keeps the editor red, but a file deleted while the IDE was
            // closed (a branch switch, a module move) must not come back as a phantom error: two such files were
            // reported by Diagnose after a package move.
            List<Diagnostic> restored = new ArrayList<>();
            int dropped = 0;
            for (Diagnostic diagnostic : diagnosticState.load()) {
                if (Files.isRegularFile(diagnostic.file())) {
                    restored.add(diagnostic);
                } else {
                    dropped++;
                }
            }
            diagnostics.replaceAll(restored);
            if (dropped > 0) {
                log("Dropped " + dropped + " diagnostic(s) for files that no longer exist");
                saveDiagnostics();
            }
            if (!restored.isEmpty()) {
                log("Restored " + restored.size() + " diagnostic(s) from " + diagnosticState.file());
                refreshHighlighting();
            }

            FsMetaDaemonDiscovery.Attach discovered = coordinator.discover();
            FsMetaDaemonDiscovery.Attach attach =
                    discovered != null && discovered.attached() ? discovered : null;
            long head = -1;
            if (attach != null) {
                coordinator.setDaemon(attach.location().root(), attach.location().socket());
                head = coordinator.queryHead(attach.location().socket());
            }

            // The explicit Rebuild action is the only path that calls compileAll(). A missing hash state is
            // the unavoidable first bootstrap; it is still driven file-by-file through the hash path.
            if (compiledHashes.isEmpty()) {
                int seeded = seedHashesFromExistingClasses();
                log(seeded == 0
                        ? "No compiled-hash state or class outputs; performing the initial bootstrap compile"
                        : "Seeded " + seeded + " compiled hash(es) from existing class outputs; "
                                + "only missing/stale classes will be compiled");
                Tally bootstrap = compileFromHashes("bootstrap");
                if (!bootstrap.ok) {
                    fullCompileRequired = true;
                }
            } else {
                compileFromHashes("startup");
            }
            if (attach != null) {
                if (failedFiles.isEmpty()) {
                    coordinator.saveMarker(head);
                }
                coordinator.startWatchAtHead(attach, head);
            }
        } catch (OutOfMemoryError memory) {
            LOG.error("JCodeBuddy incremental build ran out of IDE heap", memory);
            notify("JCodeBuddy incremental build ran out of IDE heap. Increase Help | Change Memory Settings "
                    + "and reopen the project; the build log shows the project/module source roots. "
                    + "The compiler shares one dependency index, so this is the IDE heap limit, not a per-module cache.",
                    NotificationType.ERROR);
        } catch (Throwable failed) {
            LOG.error("JCodeBuddy incremental build failed to start", failed);
            notify("JCodeBuddy incremental build failed to start: " + failed, NotificationType.ERROR);
        }
    }

    private String signature(List<SourceRoot> roots) {
        StringBuilder signature = new StringBuilder();
        for (SourceRoot root : roots) {
            signature.append(root.module().getName()).append('|')
                    .append(root.root()).append('|')
                    .append(root.output()).append('|')
                    .append(root.test()).append('\n');
        }
        return Integer.toHexString(signature.toString().hashCode()) + ":" + signature.length();
    }

    /**
     * Compiles one root's files as a single batch — the minimal shape of the warm single-file pass (latency
     * plan, Phase 2 item 3). No pair/chunk split: the parallel arrangement serves unchanged-file rebuilds
     * above {@link #PARALLEL_MIN_FILES} files only. No streaming writer: the compiler starts one only for
     * batches of 200 units or more (EcjIncrementalCompiler's threshold), which a single-file pass never
     * reaches. No retry rounds: a failure is reported and the user's Retry Failed is the only retry; the
     * rebuild path's deferred-root retry never runs for a successful pass. Splitting a root would only add
     * compiler setup and break mutual main/generated references across batches.
     */
    private boolean compileRoot(EcjIncrementalCompiler compiler, Set<Path> files, boolean writeIdentical) {
        // One batch per module output. A measured 3,041-file module (main + generated roots) compiled in
        // 11-13s with a peak under 512 MB; splitting it only adds compiler setup and breaks mutual
        // main/generated references across batches.
        return compiler.compile(files, writeIdentical);
    }

    private Tally compileFromHashes(String reason) {
        // The previous pass's stamp write may still be debounced, and this guard compares the disk to the
        // saved stamps: the pending write must land first, or every fast second pass would read "outputs
        // changed outside the plugin" and rebuild everything.
        persist.flushPending();
        if (outputsChangedExternally()) {
            // Maven (or anything else) rewrote the class files; a source-hash pass would skip them all.
            log("Rebuilding everything because the class outputs changed outside the plugin");
            return compileAll();
        }
        PassBreakdown timing = PassBreakdown.start("hash-driven " + reason);
        passTiming.set(timing);
        try {
            long changeSetStart = System.nanoTime();
            Map<Path, String> current = hashSources(sourceRoots);
            Set<Path> changed = new LinkedHashSet<>();
            Set<Path> deleted = new LinkedHashSet<>();
            for (Map.Entry<Path, String> entry : current.entrySet()) {
                String previous = compiledHashes.get(entry.getKey());
                SourceRoot root = rootFor(entry.getKey());
                if (!entry.getValue().equals(previous)
                        || (root != null && primaryClassMissing(root, entry.getKey()))) {
                    changed.add(entry.getKey());
                } else if (failedFiles.remove(entry.getKey())
                        || !diagnostics.forFile(entry.getKey().toString()).isEmpty()) {
                    diagnostics.removeFile(entry.getKey());
                    log("Identical compiled hash; skipped ECJ write and cleared stale diagnostic: "
                            + entry.getKey());
                }
            }
            for (Path previous : compiledHashes.keySet()) {
                if (!current.containsKey(previous)) {
                    deleted.add(previous);
                }
            }
            timing.add(PassBreakdown.CHANGE_SET, System.nanoTime() - changeSetStart);
            if (changed.isEmpty() && deleted.isEmpty()) {
                log("No source hash changes (" + reason + ")");
                saveDiagnostics();
                refreshHighlighting();
                return new Tally();
            }
            log("Hash-driven compile (" + reason + "): " + changed.size() + " changed, "
                    + deleted.size() + " deleted");
            for (Path deletedSource : deleted) {
                forgetClassesOf(deletedSource);
            }
            Tally tally = compileChanged(changed, deleted, timing);
            // A failed pass still wrote classes, and the store must describe the bytes on disk. Skipping the save left
            // the next Diagnose reporting "hash differs from the store while the output stamp still matches" for classes
            // this compiler had itself written — a false alarm about our own output.
            long stampsStart = System.nanoTime();
            rememberOutputStamps();
            timing.add(PassBreakdown.REMEMBER_STAMPS, System.nanoTime() - stampsStart);
            // Keep the Problems view in step with every pass, not only with a requested rebuild.
            long problemsStart = System.nanoTime();
            reportProjectViewProblems();
            timing.add(PassBreakdown.REPORT_PROBLEMS, System.nanoTime() - problemsStart);
            if (changed.size() == 1) {
                // Phase 0 of the latency plan: one file changed, so the whole pass is one file's worth of work and
                // the stage split says where its latency lives. Larger passes log their summary line only.
                log(timing.line(timing.elapsedNanos()));
            }
            return tally;
        } finally {
            passTiming.remove();
        }
    }

    /** Repairs class files another compiler overwrote, for the sources a batch flagged as drifted. */
    private void repairDriftedClasses(Set<Path> owners) {
        if (owners.isEmpty()) {
            return;
        }
        log("Class drift detected (" + owners.size()
                + " source file(s) whose output another compiler replaced); restoring this compiler's bytes");
        Tally tally = compileChanged(new LinkedHashSet<>(owners), Set.of(),
                PassBreakdown.start("class drift repair"));
        publishStageOutputs(tally);
        log("Class drift repaired: " + tally.changedOutputs + " class file(s) rewritten");
    }

    /**
     * Whether the class file a source produces no longer has the bytes this compiler wrote;
     * see {@link ClassOutputStore#classOutputDrifted(Path)}. The comparison table is the store's
     * in-memory map, never the persisted file re-read per pass (latency round 2, thread B).
     */
    private boolean classOutputDrifted(Path source) {
        return classOutputs.classOutputDrifted(source);
    }
    /** Whether a root's output directory holds too few class files for the sources it owns. */
    private boolean outputIncomplete(SourceRoot root) {
        return classOutputs.outputIncomplete(root);
    }

    /** Number of class files under a directory; a missing directory is zero. */
    long classFileCount(Path output) {
        return classOutputs.classFileCount(output);
    }

    private Tally compileChanged(Set<Path> changed, Set<Path> deleted, PassBreakdown timing) {
        buildRunning.set(true);
        try {
            Tally tally = compileChangedInternal(changed, deleted, timing);
            lastBuildOk = tally.ok;
            // The same guarantee the full pass gives: every failed file ends the pass with a diagnostic, and it runs
            // here, after every group (and retry) has published, so no replaceRoot can wipe it again.
            ensureDiagnosticsForFailures();
            long problemsStart = System.nanoTime();
            reportProjectViewProblems();
            timing.add(PassBreakdown.REPORT_PROBLEMS, System.nanoTime() - problemsStart);
            if (!tally.ok) {
                DiagnosticTriage.Result triage = currentTriage();
                lastTriage = triage;
                for (String summary : triage.summary()) {
                    log(summary);
                }
                log(DiagnosticTriage.line(triage));
            }
            return tally;
        } finally {
            buildRunning.set(false);
        }
    }

    /** Files the most recent compile pass actually compiled; used to explain a cascade as "not compiled". */
    final java.util.Set<Path> lastCompiledFiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Triage of the most recent failed pass, so Diagnose can state the verdict without recompiling. */
    volatile DiagnosticTriage.Result lastTriage;

    private Tally compileChangedInternal(Set<Path> changed, Set<Path> deleted, PassBreakdown timing) {
        lastCompiledFiles.clear();
        passErrors.clear();
        projectTypeCache = null;
        long lookupStart = System.nanoTime();
        refreshCompilersIfPomsChanged();
        ensureCompilersMatchRoots();
        timing.add(PassBreakdown.COMPILER_LOOKUP, System.nanoTime() - lookupStart);
        Tally tally = new Tally();
        tally.changedFiles = changed.size();
        tally.deletedFiles = deleted.size();
        changed.forEach(tally::addChangedFile);
        deleted.forEach(tally::addDeletedFile);
        // The declaration shape of every changed file before it compiles. After the pass, a difference means other
        // sources may now be stale even though their own bytes did not change.
        Map<Path, String> apiBefore = new LinkedHashMap<>();
        Map<Path, Set<Path>> byRoot = new LinkedHashMap<>();
        for (Path file : changed) {
            SourceRoot root = rootFor(file);
            if (root != null) {
                byRoot.computeIfAbsent(root.root(), ignored -> new LinkedHashSet<>()).add(file);
            }
        }
        for (Path file : deleted) {
            SourceRoot root = rootFor(file);
            compiledHashes.remove(file);
            diagnostics.removeFile(file);
            if (root != null) {
                deleteCompiledClasses(root, file);
                classOutputs.forgetSourceCount(root);
            }
        }
        boolean success = true;
        for (SourceRoot root : sourceRoots) {
            Set<Path> files = byRoot.get(root.root());
            EcjIncrementalCompiler compiler = compilers.get(root.root());
            // A pass that compiles only the changed files can resolve an unchanged source only through its class file.
            // After a failed clean rebuild (outputs deleted, compile aborted) those class files do not exist, so the
            // changed-only pass reports hundreds of "type cannot be resolved" errors for types whose sources are
            // sitting right beside it. When the output holds far fewer classes than the root has sources, the output
            // is incomplete and the whole root is the honest input.
            if (files != null && !files.isEmpty()) {
                long incompleteStart = System.nanoTime();
                if (outputIncomplete(root)) {
                    Set<Path> all = new LinkedHashSet<>(javaFiles(root.root()));
                    if (!all.isEmpty() && all.size() > files.size()) {
                        log("Outputs incomplete [" + root.module().getName() + "]: " + files.size() + " changed file(s) "
                                + "but " + classFileCount(root.output()) + " class file(s) for " + all.size()
                                + " source(s); compiling the whole root");
                        files = all;
                    }
                }
                timing.add(PassBreakdown.OUTPUT_INCOMPLETE, System.nanoTime() - incompleteStart);
            }
            if (files == null || files.isEmpty()) {
                continue;
            }
            if (compiler == null) {
                long missingStart = System.nanoTime();
                compiler = compilerForMissingRoot(root);
                timing.add(PassBreakdown.COMPILER_LOOKUP, System.nanoTime() - missingStart);
            }
            if (compiler == null) {
                // Never fail a file without compiling it and without saying why: a root whose compiler is missing used
                // to be marked failed here, which is how 95 test files appeared in List Failed with no diagnostics and
                // an empty Problems view.
                String reason = "no compiler for source root " + root.root()
                        + " (the roots changed after the compilers were created; try Refresh Roots or Rebuild)";
                log(reason);
                passErrors.add(reason);
                lastCompileErrors = bounded(passErrors);
                ensureDiagnosticsForFailures();
                success = false;
                failedFiles.addAll(files);
                diagnostics.addDiagnostics(files.stream()
                        .map(file -> new Diagnostic(file, 0, 0, reason))
                        .toList());
                continue;
            }
            log("Compiling [" + root.module().getName() + "] " + files.size() + " hash-changed file(s)");
            for (Path file : files) {
                String before = apiSignature(primaryClassPath(root, file));
                if (before != null) {
                    apiBefore.put(file, before);
                }
            }
            lastCompiledFiles.addAll(files);
            long compileStart = System.nanoTime();
            boolean rootOk = compileRoot(compiler, files, forceWriteAll);
            timing.recordCompile(System.nanoTime() - compileStart,
                    compiler.lastPhaseTimings(), compiler.lastIoStats());
            tally.add(compiler.lastWriteStats());
            if (rootOk) {
                rememberHashes(files);
                failedFiles.removeAll(files);
                clearProjectViewProblems(files);
            } else {
                failedFiles.addAll(errorFiles(compiler, files, root.root()));
                passErrors.addAll(compiler.lastErrors());
            }
            success &= rootOk;
            long publishStart = System.nanoTime();
            publish(root, compiler);
            timing.add(PassBreakdown.PUBLISH, System.nanoTime() - publishStart);
            log("Outputs [" + root.module().getName() + "] " + compiler.lastWriteStats().summary()
                    + " (" + compiler.lastWriteStats().classes() + " class file(s))");
        }
        // A changed declaration invalidates the sources that use it, and they are not in `changed` because their own
        // bytes did not move. Removing an interface from a larger interface is the measured case: the edited file
        // compiled fine and every unchanged user kept a class that still saw the removed methods, so no error
        // appeared. Recompile the users of the changed types now and let their errors surface — grouped by the
        // module that declares them, because the module dependency graph decides whose sources are scanned.
        Map<String, Set<String>> apiChangedByModule = new LinkedHashMap<>();
        for (Map.Entry<Path, String> entry : apiBefore.entrySet()) {
            SourceRoot root = rootFor(entry.getKey());
            if (root == null) {
                continue;
            }
            String after = apiSignature(primaryClassPath(root, entry.getKey()));
            if (after != null && !after.equals(entry.getValue())) {
                apiChangedByModule.computeIfAbsent(root.module().getName(), ignored -> new LinkedHashSet<>())
                        .addAll(declaredTypeNames(entry.getKey()));
            }
        }
        // A deleted source removes a type entirely: every mention of it is stale, and the compile reports it.
        // A deleted file outside every current source root has no declaring module to anchor the graph query, and
        // the next full pass recompiles what it broke.
        for (Path file : deleted) {
            SourceRoot root = rootFor(file);
            if (root == null) {
                continue;
            }
            apiChangedByModule.computeIfAbsent(root.module().getName(), ignored -> new LinkedHashSet<>())
                    .addAll(declaredTypeNames(file));
        }
        if (!apiChangedByModule.isEmpty()) {
            Set<String> changedTypes = new LinkedHashSet<>();
            apiChangedByModule.values().forEach(changedTypes::addAll);
            Map<SourceRoot, Set<Path>> dependents = dependentsOf(apiChangedByModule, lastCompiledFiles);
            for (Map.Entry<SourceRoot, Set<Path>> entry : dependents.entrySet()) {
                SourceRoot root = entry.getKey();
                Set<Path> files = entry.getValue();
                EcjIncrementalCompiler compiler = compilers.get(root.root());
                if (compiler == null) {
                    continue;
                }
                log("API change [" + root.module().getName() + "] recompiling " + files.size()
                        + " dependent file(s) referencing " + changedTypes);
                lastCompiledFiles.addAll(files);
                long dependentsStart = System.nanoTime();
                boolean dependentsOk = compileRoot(compiler, files, forceWriteAll);
                timing.recordCompile(System.nanoTime() - dependentsStart,
                        compiler.lastPhaseTimings(), compiler.lastIoStats());
                tally.add(compiler.lastWriteStats());
                if (dependentsOk) {
                    rememberHashes(files);
                    failedFiles.removeAll(files);
                    clearProjectViewProblems(files);
                } else {
                    failedFiles.addAll(errorFiles(compiler, files, root.root()));
                    passErrors.addAll(compiler.lastErrors());
                }
                success &= dependentsOk;
                long dependentsPublishStart = System.nanoTime();
                publish(root, compiler);
                timing.add(PassBreakdown.PUBLISH, System.nanoTime() - dependentsPublishStart);
            }
        }
        long saveStart = System.nanoTime();
        saveHashes();
        timing.add(PassBreakdown.SAVE_HASHES, System.nanoTime() - saveStart);
        long highlightStart = System.nanoTime();
        refreshHighlighting();
        timing.add(PassBreakdown.REFRESH_HIGHLIGHTING, System.nanoTime() - highlightStart);
        tally.ok = success;
        lastCompileErrors = bounded(passErrors);
        log("Incremental compile: " + tally.summary());
        rememberPass("hash-driven compile", tally);
        return tally;
    }

    private Map<Path, String> hashSources(List<SourceRoot> roots) {
        Map<Path, String> hashes = new LinkedHashMap<>();
        for (SourceRoot root : roots) {
            Set<Path> files = javaFiles(root.root());
            // The walk is already done: the maintained source count for the root rides on it, so the
            // incomplete-output check never walks the source tree a second time (latency plan, T3).
            classOutputs.rememberSourceCount(root.root(), files.size());
            for (Path file : files) {
                try {
                    hashes.put(file, CompiledHashStore.hash(file));
                } catch (IOException failed) {
                    log("Cannot hash " + file + ": " + failed);
                }
            }
        }
        return hashes;
    }

    /**
     * On the first run after upgrading, there is no hash state but the module outputs may already be valid.
     * Seed hashes from existing class files, so the bootstrap does not rewrite every identical class and wake
     * an external output watcher. Only sources with no class output are compiled.
     */
    private int seedHashesFromExistingClasses() {
        int seeded = 0;
        for (Map.Entry<Path, String> entry : hashSources(sourceRoots).entrySet()) {
            SourceRoot root = rootFor(entry.getKey());
            if (root == null) {
                continue;
            }
            // Never seed over a file that has a restored error; it must be compiled so the marker is confirmed.
            if (!diagnostics.forFile(entry.getKey().toString()).isEmpty()) {
                continue;
            }
            Path classFile = primaryClassPath(root, entry.getKey());
            if (classFile == null || !Files.isRegularFile(classFile)) {
                continue;
            }
            compiledHashes.put(entry.getKey(), entry.getValue());
            seeded++;
        }
        if (seeded > 0) {
            saveHashes();
        }
        return seeded;
    }

    private void rememberHashes(Set<Path> files) {
        for (Path file : files) {
            try {
                compiledHashes.put(file, CompiledHashStore.hash(file));
            } catch (IOException failed) {
                compiledHashes.remove(file);
            }
        }
    }

    /**
     * Keeps the compiled-hash store authoritative in memory and hands the write to the persist thread.
     * The compile thread only copies the map — in-memory bookkeeping; the whole-store file rewrite, ~3.7k
     * lines on a large project, happens off the hot path, debounced (latency plan, T4).
     */
    private void saveHashes() {
        if (hashStore == null) {
            return;
        }
        pendingHashSnapshot = Map.copyOf(compiledHashes);
        persist.request(PERSIST_HASHES);
    }

    /**
     * Writes the flagged stores; runs on the persist thread (or the flush caller's), never mid-compile.
     * Each write is the one the synchronous version used to do inline, with the snapshot the compile
     * thread captured.
     */
    private void writePersisted(int flags) {
        if ((flags & PERSIST_HASHES) != 0 && hashStore != null) {
            Map<Path, String> snapshot = pendingHashSnapshot;
            if (snapshot != null) {
                try {
                    hashStore.save(sourceSignature, snapshot);
                } catch (IOException failed) {
                    LOG.warn("Cannot save compiled-hash state " + hashStore.file(), failed);
                    log("Cannot save compiled-hash state: " + failed);
                }
            }
        }
        if ((flags & PERSIST_DIAGNOSTICS) != 0 && diagnosticState != null) {
            List<Diagnostic> snapshot = pendingDiagnostics;
            if (snapshot != null) {
                try {
                    diagnosticState.save(snapshot);
                } catch (IOException failed) {
                    LOG.warn("Cannot persist diagnostics " + diagnosticState.file(), failed);
                    log("Cannot persist diagnostics: " + failed);
                }
            }
        }
        if ((flags & PERSIST_STAMPS) != 0) {
            classOutputs.rememberOutputStamps();
        }
    }

    /**
     * Runs the flagged UI work; runs on the uiRefresh thread, never on the compile thread. The publisher
     * methods are the same ones the passes used to call inline; only the calling thread moved.
     */
    private void writeUiRefreshed(int flags) {
        if ((flags & UI_WOLF) != 0) {
            publisher.reportProjectViewProblems();
        }
        if ((flags & UI_HIGHLIGHTING) != 0) {
            publisher.refreshHighlighting();
        }
    }

    /** Top-level type declarations, at column 0: nested types are reachable through their outer name. */
    private static final Pattern TOP_LEVEL_TYPE = Pattern.compile(
            "(?m)^(?:public\\s+|final\\s+|abstract\\s+|sealed\\s+|non-sealed\\s+|static\\s+)*"
                    + "(?:@interface|class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");

    /**
     * The shape of a compiled type that other sources can depend on: kind, supertypes, and non-synthetic members.
     *
     * <p>This exists to answer one question after a changed file compiles: did its <b>declaration</b> change? A body
     * edit does not, and must not drag the project through a second compile. Removing an interface from a larger
     * interface does — and then every unchanged source that names the larger interface is stale even though its own
     * bytes did not change, because the class it resolves against lost a supertype. An incremental pass that only
     * recompiles the edited file cannot see those users, so it reports no error where javac on the module reports many.</p>
     */
    static String apiSignature(Path classFile) {
        if (classFile == null || !Files.isRegularFile(classFile)) {
            return null;
        }
        try {
            ClassFileReader reader = ClassFileReader.read(classFile.toFile());
            StringBuilder text = new StringBuilder();
            text.append(reader.getModifiers()).append('\n');
            text.append(reader.getSuperclassName() == null ? "" : new String(reader.getSuperclassName())).append('\n');
            java.util.TreeSet<String> interfaces = new java.util.TreeSet<>();
            char[][] interfaceNames = reader.getInterfaceNames();
            if (interfaceNames != null) {
                for (char[] name : interfaceNames) {
                    interfaces.add(new String(name));
                }
            }
            text.append(interfaces).append('\n');
            java.util.TreeSet<String> members = new java.util.TreeSet<>();
            IBinaryMethod[] methods = reader.getMethods();
            for (IBinaryMethod method : methods == null ? new IBinaryMethod[0] : methods) {
                // Synthetic and bridge members are compiler output (lambdas, generics), not an API anyone names; a
                // body edit that adds a lambda must not look like a declaration change.
                if ((method.getModifiers() & 0x1040) != 0) {
                    continue;
                }
                members.add("M " + method.getModifiers() + " " + new String(method.getSelector())
                        + new String(method.getMethodDescriptor()));
            }
            IBinaryField[] fields = reader.getFields();
            for (IBinaryField field : fields == null ? new IBinaryField[0] : fields) {
                if ((field.getModifiers() & 0x1000) != 0) {
                    continue;
                }
                members.add("F " + field.getModifiers() + " " + new String(field.getName()) + ":"
                        + new String(field.getTypeName()));
            }
            text.append(members);
            return text.toString();
        } catch (IOException | ClassFormatException unreadable) {
            return null;
        }
    }

    /** The simple names a source file declares; the file name covers the type the rest of the project imports. */
    static Set<String> declaredTypeNames(Path source) {
        Set<String> names = new LinkedHashSet<>();
        String base = source.getFileName().toString();
        if (base.endsWith(".java")) {
            names.add(base.substring(0, base.length() - ".java".length()));
        }
        try {
            Matcher matcher = TOP_LEVEL_TYPE.matcher(Files.readString(source));
            while (matcher.find()) {
                names.add(matcher.group(1));
            }
        } catch (IOException unreadable) {
            // The file name is still a usable name; a full read failure is reported by the compile itself.
        }
        return names;
    }

    /**
     * Unchanged sources that may be stale after an API change, scoped by the module dependency graph.
     *
     * <p>For every module whose declarations changed, the scan covers that module's own roots — unchanged
     * siblings in the same module can still name the changed type — and the roots of every module that
     * transitively depends on it, read from the IDE's module model ({@link ModuleDependencyGraph}). A module
     * outside that set cannot resolve the changed type at all, so scanning it would only cost recompiles.
     * Within the scanned roots a word-boundary match on the simple name is deliberately generous: a false
     * positive costs one file recompile, while a miss leaves an error invisible.</p>
     */
    private Map<SourceRoot, Set<Path>> dependentsOf(Map<String, Set<String>> apiChangedByModule,
                                                    Set<Path> alreadyCompiled) {
        ModuleDependencyGraph graph = model.moduleDependencyGraph();
        Set<String> scanModules = new LinkedHashSet<>();
        Set<String> typeNames = new LinkedHashSet<>();
        for (Map.Entry<String, Set<String>> entry : apiChangedByModule.entrySet()) {
            scanModules.add(entry.getKey());
            scanModules.addAll(graph.dependentsOf(entry.getKey()));
            typeNames.addAll(entry.getValue());
        }
        List<Pattern> mentions = new ArrayList<>();
        for (String name : typeNames) {
            mentions.add(Pattern.compile("\\b" + Pattern.quote(name) + "\\b"));
        }
        Map<SourceRoot, Set<Path>> dependents = new LinkedHashMap<>();
        for (SourceRoot root : sourceRoots) {
            if (!scanModules.contains(root.module().getName())) {
                continue;
            }
            for (Path file : javaFiles(root.root())) {
                if (alreadyCompiled.contains(file)) {
                    continue;
                }
                String text;
                try {
                    text = Files.readString(file);
                } catch (IOException unreadable) {
                    continue;
                }
                for (Pattern mention : mentions) {
                    if (mention.matcher(text).find()) {
                        dependents.computeIfAbsent(root, ignored -> new LinkedHashSet<>()).add(file);
                        break;
                    }
                }
            }
        }
        return dependents;
    }

    private static Path primaryClassPath(SourceRoot root, Path source) {
        String relative = root.root().relativize(source).toString().replace('\\', '/');
        if (!relative.endsWith(".java")) {
            return null;
        }
        String className = relative.substring(0, relative.length() - 5) + ".class";
        return root.output().resolve(className.replace('/', File.separatorChar));
    }

    private static boolean primaryClassMissing(SourceRoot root, Path source) {
        Path classFile = primaryClassPath(root, source);
        return classFile == null || !Files.isRegularFile(classFile);
    }

    private static void deleteCompiledClasses(SourceRoot root, Path source) {
        String relative = root.root().relativize(source).toString().replace('\\', '/');
        if (!relative.endsWith(".java")) {
            return;
        }
        String base = relative.substring(0, relative.length() - 5);
        Path primary = root.output().resolve((base + ".class").replace('/', File.separatorChar));
        try {
            Files.deleteIfExists(primary);
            Path parent = primary.getParent();
            String prefix = primary.getFileName().toString();
            String simple = prefix.substring(0, prefix.length() - ".class".length()) + "$";
            if (parent != null && Files.isDirectory(parent)) {
                try (Stream<Path> stream = Files.list(parent)) {
                    stream.filter(path -> path.getFileName().toString().startsWith(simple))
                            .forEach(path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (IOException ignored) {
                                    // Best effort; the source hash is still removed.
                                }
                            });
                }
            }
        } catch (IOException ignored) {
            // Best effort; a stale class is not a correctness input for the next source hash check.
        }
    }

    /** The directory a module lives in, taken from its first content root; {@code null} when it has none. */
    static Path moduleDirectory(Module module) {
        VirtualFile[] roots = ModuleRootManager.getInstance(module).getContentRoots();
        if (roots.length == 0) {
            return null;
        }
        return Path.of(roots[0].getPath()).toAbsolutePath().normalize();
    }

    /** Collects the project's Java source roots from the IDE module model; see {@link ModuleModelReader}. */
    private List<SourceRoot> collectSourceRoots() {
        return model.collectSourceRoots();
    }

    /**
     * The type keys the previous build of this group resolved. The next build prefetches their class bytes, which
     * is cheap (a parallel read) and keeps the reads off the resolve path; a clean build ignores the file, because
     * a clean build is the one that must behave like a cold one.
     */
    private java.util.Set<String> readHotTypes(List<SourceRoot> group) {
        Path file = hotTypesFile(group);
        if (file == null || !Files.isRegularFile(file)) {
            return java.util.Set.of();
        }
        try {
            java.util.Set<String> types = new java.util.LinkedHashSet<>();
            for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    types.add(line.trim());
                }
            }
            return types;
        } catch (IOException unreadable) {
            return java.util.Set.of();
        }
    }

    private void rememberHotTypes(List<SourceRoot> group, java.util.Set<String> types) {
        Path file = hotTypesFile(group);
        if (file == null || types == null || types.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, types, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // A lost prefetch list costs one slower build.
        }
    }

    private Path hotTypesFile(List<SourceRoot> group) {
        if (projectRoot == null) {
            return null;
        }
        String key = groupKey(group).replaceAll("[^A-Za-z0-9._-]", "_");
        return cacheDir().resolve("hot-types-" + key + ".txt");
    }

    /** The plugin's cache directory for this project; derived state lives here, never in the project's sources. */
    Path cacheDir() {
        return projectRoot.resolve(".jcodebuddy").resolve("cache").resolve("incremental-build");
    }

    /**
     * A fingerprint of every classpath entry that is a directory: how many class files it holds and the newest of
     * them, so a repopulated output selects a fresh index instead of one built when the directory was empty.
     *
     * <p>This is the fix for the clean rebuild's failure mode. The classpath text is identical before and after a
     * clean rebuild; only the directory contents change. Keying the index by the text alone let a persisted index
     * describe an empty {@code target/classes}, and every lookup of a type from that module then failed as if the
     * class had never been compiled — the server compiled against a snapshot of {@code nexios-api} that said its ten
     * classes were absent.</p>
     */
    private static String directoryStamps(List<String> entries) {
        StringBuilder stamps = new StringBuilder();
        for (String entry : entries) {
            Path dir = Path.of(entry);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            int count = 0;
            long newest = 0;
            try (Stream<Path> stream = Files.walk(dir)) {
                for (Path file : (Iterable<Path>) stream.filter(path -> path.toString().endsWith(".class"))::iterator) {
                    count++;
                    long modified = Files.getLastModifiedTime(file).toMillis();
                    if (modified > newest) {
                        newest = modified;
                    }
                }
            } catch (IOException | RuntimeException unreadable) {
                stamps.append(entry).append(":unreadable;");
                continue;
            }
            stamps.append(dir.getFileName()).append(':').append(count).append(':').append(newest).append(';');
        }
        return Integer.toHexString(stamps.toString().hashCode());
    }

    /**
     * Deletes every persisted name index: the per-classpath {@code name-index-<key>.txt} files and the legacy single
     * one. A clean rebuild must not answer from an index it has invalidated by deleting the classes.
     */
    private void deleteNameIndexes() {
        Path dir = cacheDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().startsWith("name-index"))
                    .toList()) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException undelible) {
                    // The index key also covers directory stamps, so a file that could not be deleted is not reused
                    // blindly: its key no longer matches the directories it was built from.
                }
            }
        } catch (IOException unreadable) {
            // No readable cache directory means nothing is persisted.
        }
    }

    /** Every module output this build writes to; no compiler may trust a cached listing of one. */
    private Set<Path> buildOutputs = Set.of();

    /** A requested rebuild runs as one batch; the pair arrangement only serves ordinary unchanged-file rebuilds. */
    private volatile boolean singleBatchPass;

    /**
     * The compiler level per module directory, read once from the module's POM chain by {@link #levelFor}. An
     * {@link java.util.Optional#empty} value means the POMs declare no level this reader resolves.
     */
    private final Map<Path, java.util.Optional<PomCompilerLevel.Level>> compilerLevels =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The Java level to compile {@code group}'s module at, or {@code null} for the reactor default. The plugin
     * neither asks the IDE for a language level nor runs Maven: it reads the {@code maven.compiler.*} properties
     * the module's own build declares, from the same POM files {@link ClasspathLock} hashes. Cached per module
     * directory, so a module's main and test groups, and every parallel chunk, share one read.
     */
    PomCompilerLevel.Level levelFor(List<SourceRoot> group) {
        Path moduleDirectory = moduleDirectory(group.get(0).root());
        if (moduleDirectory == null) {
            return null;
        }
        return compilerLevels.computeIfAbsent(moduleDirectory.toAbsolutePath().normalize(),
                dir -> java.util.Optional.ofNullable(PomCompilerLevel.javaLevel(dir))).orElse(null);
    }

    /**
     * One line of the level report: the subject, the level the build decided, its class file version, and — when
     * the POM chain states none — the reactor default that stands in for it. The build log and Diagnose share this
     * formatter, so the two cannot spell one decision differently.
     */
    static String describeCompilerLevel(String subject, PomCompilerLevel.Level level) {
        if (level == null) {
            int fallback = EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE;
            return subject + ": POM chain declares none -> reactor default Java " + fallback
                    + " -> class file " + EcjIncrementalCompiler.classFileMajorVersion(fallback);
        }
        return subject + ": Java " + level.source()
                + (level.target() != level.source() ? " source, " + level.target() + " target" : "")
                + " -> class file " + EcjIncrementalCompiler.classFileMajorVersion(level.target())
                + " (" + level.declaredBy() + ")";
    }

    /**
     * The class file major version a level decides: the target's, or the reactor default's when the POM chain
     * states none. The rule lives here, next to the formatter, so the report line and the on-disk comparison
     * apply the same fallback.
     */
    static int classFileMajorOf(PomCompilerLevel.Level level) {
        return EcjIncrementalCompiler.classFileMajorVersion(
                level == null ? EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE : level.target());
    }

    private Map<Path, EcjIncrementalCompiler> createCompilers(List<SourceRoot> roots) {
        // One compiler per module output, not per source folder. `src/main/java` and
        // `src/generated/java` commonly reference each other in both directions; compiling them
        // separately makes both sides fail no matter which root runs first.
        List<List<SourceRoot>> groups = sourceGroups();
        // The classpath is the IDE's own module model, and nothing here starts Maven. A build must not pay a Maven
        // invocation per module, and Maven was not even the better answer: IntelliJ's Maven import resolves the same
        // reactor the user builds, while `mvn -f <module>/pom.xml` resolved installed sibling snapshots and produced a
        // different library version (measured: Jackson 2.22.4 instead of the reactor's 2.15.2). The model is read per
        // module, so one module's library generation can never bind in another module.
        Set<String> classpath = new LinkedHashSet<>();
        for (List<SourceRoot> group : groups) {
            Module module = group.get(0).module();
            Set<String> moduleClasspath = classpathFor(module);
            model.logClasspathSummary(module, moduleClasspath);
            classpath.addAll(moduleClasspath);
        }
        // The union is load-bearing: narrowing it to a module's own order entries (0.1.13) and then to its jars
        // plus all outputs (0.1.15) both lost jars this IDE model does not attach to every module — 0.1.15 failed
        // with 55,967 diagnostics ("The import dagger cannot be resolved"). It also did not help: resolve was
        // 6,149 ms with the union and 5,678 ms without. The slow phase is not classpath size, so the union stays.
        for (List<SourceRoot> group : groups) {
            classpath.add(group.get(0).output().toString());
        }
        List<String> extra = new ArrayList<>(classpath);
        unionClasspath = List.copyOf(extra);
        classpathSignature = Integer.toHexString(extra.hashCode()) + ":" + extra.size();
        model.writeClasspathDump(extra);
        // One index per classpath, never one index for all: a module compiled against Jetty 9 must not answer a
        // lookup from another module's Jetty 12 jars. Two groups with the same classpath share one index; different
        // classpaths get their own, each persisted under its own signature so a restart reloads instead of rescanning.
        Map<String, EcjIncrementalCompiler.SharedIndex> sharedByClasspath = new LinkedHashMap<>();
        // Main outputs and test outputs are kept apart: a production class must not see test classes, and only a
        // test group may see them. Mixing them was another way a stale or test-only class could be bound.
        List<String> reactorMainOutputs = new ArrayList<>();
        List<String> reactorTestOutputs = new ArrayList<>();
        for (List<SourceRoot> group : groups) {
            String output = group.get(0).output().toAbsolutePath().normalize().toString();
            if (group.get(0).test()) {
                reactorTestOutputs.add(output);
            } else {
                reactorMainOutputs.add(output);
            }
        }
        Map<Path, EcjIncrementalCompiler> created = new LinkedHashMap<>();
        Map<Path, String> groupClasspaths = new LinkedHashMap<>();
        java.util.Set<Path> lockedModules = new java.util.HashSet<>();
        // The reactor's modules by the artifactId their POM declares for itself: a sibling dependency the IDE
        // resolved to an installed jar is still an in-project dependency, and the lock must name the module's
        // build output (a root-relative reference), not a coordinate that only resolves where mvn install ran.
        Map<String, Path> reactorModules = new LinkedHashMap<>();
        for (List<SourceRoot> group : groups) {
            Path directory = moduleDirectory(group.get(0).root());
            if (directory == null) {
                continue;
            }
            String artifactId = ClasspathLock.artifactId(directory.resolve("pom.xml"));
            if (artifactId != null) {
                reactorModules.putIfAbsent(artifactId, directory);
            }
        }
        boolean indexed = false;
        // The project's own decided level — the root POM's chain — before the modules, so the base they inherit
        // from and the default they fall back to are on the line too.
        log(projectRoot == null
                ? "Compiler level [project]: root unknown"
                : describeCompilerLevel("Compiler level [project]", PomCompilerLevel.javaLevel(projectRoot)));
        for (List<SourceRoot> group : groups) {
            SourceRoot first = group.get(0);
            List<Path> sourceRoots = group.stream().map(SourceRoot::root).toList();
            String moduleName = groupKey(group);
            List<String> entries = new ArrayList<>();
            // The module's own classpath first, then the reactor outputs: a sibling module resolves from its build
            // directory, and the module model supplies the third-party jars at the versions IntelliJ imported.
            entries.addAll(reactorMainOutputs);
            if (first.test()) {
                entries.addAll(reactorTestOutputs);
            }
            Set<String> moduleEntries = classpathFor(first.module());
            if (!moduleEntries.isEmpty()) {
                entries.addAll(moduleEntries);
            } else {
                entries.addAll(extra);
            }
            if (moduleName.contains("test-classes")
                    && entries.stream().noneMatch(entry -> entry.contains("junit-jupiter"))) {
                try {
                    for (String jar : model.testScopedJars()) {
                        if (!entries.contains(jar)) {
                            entries.add(jar);
                        }
                    }
                } catch (RuntimeException unsupported) {
                    // A missing test-scope supplement costs diagnostics, never the build itself.
                    log("Test-scope jars not added: " + unsupported);
                }
            }
            String rootClasspath = EcjIncrementalCompiler.buildClasspath(first.output(), entries);
            groupClasspaths.put(first.output(), rootClasspath);
            Path moduleDirectory = moduleDirectory(first.root());
            if (moduleDirectory != null && lockedModules.add(moduleDirectory)) {
                try {
                    // The lock is the module's own resolved classpath, not the group's compiler classpath: the latter
                    // also carries the reactor outputs, which are not dependencies of this module. The reactor the
                    // lock names comes from the module's POM chain as well as the imported groups: a submodule
                    // checkout imported alone still names its siblings (nexios-server, 2026-12-24).
                    Map<String, Path> lockReactor = new LinkedHashMap<>(ClasspathLock.reactorModules(moduleDirectory));
                    lockReactor.putAll(reactorModules);
                    int lockEntries = ClasspathLock.writeWithHashes(moduleDirectory,
                            new ArrayList<>(classpathFor(first.module())), projectRoot, lockReactor,
                            ClasspathLock.siblings(moduleDirectory));
                    log("Classpath lock [" + first.module().getName() + "]: " + lockEntries
                            + " entries in " + ClasspathLock.file(moduleDirectory));
                } catch (IOException failed) {
                    log("Classpath lock not written for " + first.module().getName() + ": "
                            + failed.getMessage());
                }
            }
            PomCompilerLevel.Level level = levelFor(group);
            log(describeCompilerLevel("Compiler level [" + first.module().getName() + "]", level));
            // The key must cover what the index describes, not only the classpath text. A directory entry keeps its
            // path while the classes inside it change (Maven, the IDE's build, a clean rebuild), so an index keyed by
            // the path alone answers from a snapshot that no longer exists. Measured on nexios-server: after a clean
            // rebuild `nexios-api` held all ten classes including DedicatedAgent, and the server still failed with
            // "DedicatedAgent cannot be resolved" because its persisted index predated the rebuild.
            String indexKey = Integer.toHexString(rootClasspath.hashCode()) + "-" + rootClasspath.length()
                    + "-" + directoryStamps(entries);
            EcjIncrementalCompiler.SharedIndex groupShared = sharedByClasspath.computeIfAbsent(indexKey,
                    ignored -> new EcjIncrementalCompiler.SharedIndex());
            EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(
                    sourceRoots, first.output(), rootClasspath, groupShared,
                    level != null ? level.source() : EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE,
                    level != null ? level.target() : EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE);
            // One registry for the whole project: this module's cache must learn about the writes of the
            // modules whose output directories it resolves from, and their caches about its writes.
            compiler.setWriteRegistry(writeRegistry);
            compiler.useNameIndexCache(cacheDir().resolve("name-index-" + indexKey + ".txt"));
            // A file that fails still leaves the structure ECJ parsed, so its users compile against the members that
            // did resolve instead of all reporting "refers to the missing type". The pass remains failed and reports
            // the real errors; only the class output is kept.
            compiler.setProceedOnError(true);
            for (SourceRoot root : group) {
                created.put(root.root(), compiler);
            }
        }
        Set<Path> outputs = new LinkedHashSet<>();
        for (List<SourceRoot> group : groups) {
            outputs.add(group.get(0).output().toAbsolutePath().normalize());
        }
        // Maven also puts module outputs on the classpath as *directories*. They are build outputs too, and a clean
        // build deleted them, so they must be declared: otherwise every lookup against one is a filesystem probe
        // (measured 28,344 probes, 0.9 s of a clean build's resolve).
        for (String entry : extra) {
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) {
                outputs.add(path.toAbsolutePath().normalize());
            }
        }
        buildOutputs = Set.copyOf(outputs);
        // The persisted class store is the inventory the name environment answers output-directory presence
        // from: seed the build-wide registry with it, so a restart resolves siblings' classes from knowledge
        // instead of probing the disk. Idempotent — the registry records knowledge, not events.
        int seeded = classOutputs.seedWriteRegistry(writeRegistry, outputs);
        if (seeded > 0) {
            log("Output knowledge seeded: " + seeded + " class(es) from the persisted store");
        }
        try {
            for (EcjIncrementalCompiler compiler : created.values()) {
                compiler.setOutputDirectories(buildOutputs, coldBuild);
            }
        } catch (RuntimeException unsupported) {
            // Declaring outputs is an optimisation; a compiler that cannot accept it must not stop the build.
            log("Output directories not declared: " + unsupported);
        }
        for (EcjIncrementalCompiler compiler : created.values()) {
            // The bytes are in hand at this point, so recording the identity costs a hash and no I/O - which is the
            // whole reason the store is fed here instead of by a walk that reads every class again.
            compiler.addWrittenListener((binDir, typeKey, bytes) -> {
                try {
                    Path classFile = binDir.resolve(typeKey.replace('/', File.separatorChar) + ".class")
                            .toAbsolutePath().normalize();
                    classOutputs.recordOwnClass(binDir, classFile, bytes);
                } catch (RuntimeException unreadable) {
                    // A class whose identity cannot be recorded is simply not part of the verified set.
                }
            });
        }
        classpathByRoot = Map.copyOf(groupClasspaths);
        return Map.copyOf(created);
    }

    /** Source folders that share one module compiler output, in source-root order. */
    List<List<SourceRoot>> sourceGroups() {
        Map<String, List<SourceRoot>> groups = new LinkedHashMap<>();
        for (SourceRoot root : sourceRoots) {
            String key = root.module().getName() + "|" + root.output();
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(root);
        }
        return List.copyOf(groups.values());
    }

    /** The module's classpath from the IDE model; see {@link ModuleModelReader#classpathFor(Module)}. */
    private Set<String> classpathFor(Module module) {
        return model.classpathFor(module);
    }

    /**
     * The directory that holds a source root's module POM; see {@link ModuleModelReader#moduleDirectory(Path)}.
     */
    Path moduleDirectory(Path sourceRoot) {
        return model.moduleDirectory(sourceRoot);
    }

    /** Explicit user action: write every classpath entry for every module into the log. */
    public void logDetailedClasspath() {
        if (!settings.isEnabled()) {
            notify("Enable JCodeBuddy Incremental Build for this project first.", NotificationType.WARNING);
            return;
        }
        start();
        ExecutorService current = worker;
        if (current == null) {
            return;
        }
        current.submit(() -> {
            if (!started.get()) {
                return;
            }
            List<Module> modules = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (SourceRoot root : sourceRoots) {
                if (seen.add(root.module().getName())) {
                    modules.add(root.module());
                }
            }
            if (modules.isEmpty()) {
                log("Detailed classpath: no Java source roots/modules");
                return;
            }
            log("Detailed classpath requested for " + modules.size() + " module(s)");
            for (Module module : modules) {
                model.logDetailedClasspath(module, model.classpathFor(module));
            }
        });
    }




    /** Publishes one group's compiler output; see {@link DiagnosticsPublisher#publishGroup}. */
    private void publishGroup(List<SourceRoot> group, EcjIncrementalCompiler compiler) {
        publisher.publishGroup(group, compiler);
    }

    /** Where a parallel group compile lands: its own phases, I/O and write stats, plus how many chunks ran. */
    private record ParallelOutcome(boolean ok, int chunks, EcjIncrementalCompiler.PhaseTimings phases,
                                   EcjIncrementalCompiler.IoStats io,
                                   List<EcjIncrementalCompiler.WriteStats> writes) {
    }

    /** Files above which a group is split across compilers; below it, chunk overhead exceeds the gain. */
    private static final int PARALLEL_MIN_FILES = 600;

    /**
     * Pairs per group. Measured warm on 3,042 files with the sources split across independent compilers, each
     * writing its own class files inline: 1 pair 9,185 ms, 2 6,423 ms, 4 4,804 ms, 8 3,545 ms, 16 3,250 ms, and
     * no partition failed because the warm output resolved every cross-partition reference. Sixteen is the
     * measured knee; the file-count guard below keeps small groups on one batch.
     */
    private static final int PARALLEL_MAX_CHUNKS = 16;

    /**
     * Compiles one group in several chunks on separate compilers, concurrently.
     *
     * <p>ECJ cannot resolve one unit set on several threads — the bindings are one mutable graph — but separate
     * compilers are legal, and on a rebuild the cross-chunk types are already on disk from the previous build. So
     * the chunk split is only attempted when the output directory already holds classes; a first build, or any
     * failing chunk, returns {@code null} and the caller runs the single batch, which is the correct shape then.
     * A chunk failure is not reported here: the single batch re-runs the group and its diagnostics are the
     * authoritative ones.</p>
     *
     * @return the outcome when the chunks compiled cleanly, {@code null} when the caller must use one batch
     */
    private ParallelOutcome compileParallel(List<SourceRoot> group, Set<Path> files) {
        if (files.size() < PARALLEL_MIN_FILES) {
            return null;
        }
        Path output = group.get(0).output();
        String classpath = classpathByRoot.get(output);
        if (classpath == null || !containsClassFiles(output)) {
            return null;
        }
        // The pair split is attempted on every build, on the subset where it is provably safe: files whose
        // source hash still matches the hash recorded for their compiled output. Their compiled form is exactly
        // what is on disk, so a partition resolving a cross-partition type against it resolves what the sources
        // produce. Changed files compile afterwards as one batch, because only they could be resolved against a
        // signature that no longer exists.
        Set<Path> unchanged = new LinkedHashSet<>();
        Set<Path> changed = new LinkedHashSet<>();
        for (Path file : files) {
            String stored = compiledHashes.get(file);
            if (stored != null) {
                try {
                    if (stored.equals(CompiledHashStore.hash(file))) {
                        unchanged.add(file);
                        continue;
                    }
                } catch (IOException unreadable) {
                    // An unreadable source is not provably unchanged.
                }
            }
            changed.add(file);
        }
        if (unchanged.size() < PARALLEL_MIN_FILES) {
            return null;
        }
        List<Path> sorted = new ArrayList<>(unchanged);
        int pairs = Math.min(PARALLEL_MAX_CHUNKS, Math.max(2, Runtime.getRuntime().availableProcessors() - 1));
        pairs = Math.min(pairs, sorted.size() / 100);
        if (pairs < 2) {
            return null;
        }
        List<Path> roots = group.stream().map(SourceRoot::root).toList();
        List<EcjIncrementalCompiler> compilers = new ArrayList<>(pairs);
        List<Set<Path>> partitions = new ArrayList<>(pairs);
        // One index and one set of open archives for the whole group: the classpath is identical for every pair,
        // so building it sixteen times would repeat the jar scan and open every jar sixteen times.
        EcjIncrementalCompiler.SharedIndex sharedIndex = new EcjIncrementalCompiler.SharedIndex();
        for (int pair = 0; pair < pairs; pair++) {
            Set<Path> partition = new LinkedHashSet<>();
            for (int file = pair; file < sorted.size(); file += pairs) {
                partition.add(sorted.get(file));
            }
            partitions.add(partition);
            compilers.add(chunkCompiler(group, output, classpath, sharedIndex, pair == 0));
        }
        long startedAt = System.nanoTime();
        try {
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(pairs,
                    runnable -> {
                        Thread thread = new Thread(runnable, "jcodebuddy-compile-pair");
                        thread.setDaemon(true);
                        return thread;
                    });
            try {
                List<java.util.concurrent.Future<Boolean>> results = new ArrayList<>(pairs);
                for (int pair = 0; pair < pairs; pair++) {
                    EcjIncrementalCompiler compiler = compilers.get(pair);
                    Set<Path> partition = partitions.get(pair);
                    results.add(pool.submit(() -> compiler.compile(partition, false)));
                }
                for (java.util.concurrent.Future<Boolean> result : results) {
                    if (!result.get()) {
                        // A partition that fails means the split was wrong for this group; the single batch runs.
                        return null;
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            long pairMillis = (System.nanoTime() - startedAt) / 1_000_000L;
            if (!changed.isEmpty()) {
                EcjIncrementalCompiler rest = chunkCompiler(group, output, classpath, sharedIndex, false);
                if (!rest.compile(changed, false)) {
                    return null;
                }
                compilers.add(rest);
            }
            long parse = 0;
            long resolve = 0;
            long analyze = 0;
            long generate = 0;
            EcjIncrementalCompiler.IoStats io = EcjIncrementalCompiler.IoStats.NONE;
            List<EcjIncrementalCompiler.WriteStats> writes = new ArrayList<>();
            for (EcjIncrementalCompiler compiler : compilers) {
                EcjIncrementalCompiler.PhaseTimings phases = compiler.lastPhaseTimings();
                parse += phases.parseMs();
                resolve += phases.resolveMs();
                analyze += phases.analyzeMs();
                generate += phases.generateMs();
                io = io.plus(compiler.lastIoStats());
                writes.add(compiler.lastWriteStats());
            }
            long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
            log("Parallel group: " + unchanged.size() + " unchanged file(s) in " + pairs + " pair(s)"
                    + (changed.isEmpty() ? "" : " + " + changed.size() + " changed file(s) after them")
                    + " in " + pairMillis + "ms, total " + elapsedMillis + "ms");
            return new ParallelOutcome(true, pairs,
                    new EcjIncrementalCompiler.PhaseTimings(parse, resolve, analyze, generate, elapsedMillis),
                    io, List.copyOf(writes));
        } catch (Exception failed) {
            log("Parallel group failed, using one batch: " + failed);
            return null;
        }
    }

    /** A compiler for one chunk or repair pass: same roots, output and environment as the group's. */
    private EcjIncrementalCompiler chunkCompiler(List<SourceRoot> group, Path output, String classpath) {
        return chunkCompiler(group, output, classpath, new EcjIncrementalCompiler.SharedIndex(), true);
    }

    private EcjIncrementalCompiler chunkCompiler(List<SourceRoot> group, Path output, String classpath,
                                                 EcjIncrementalCompiler.SharedIndex sharedIndex, boolean index) {
        List<Path> roots = group.stream().map(SourceRoot::root).toList();
        PomCompilerLevel.Level level = levelFor(group);
        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(roots, output, classpath,
                new EcjIncrementalCompiler.SharedIndex(),
                level != null ? level.source() : EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE,
                level != null ? level.target() : EcjIncrementalCompiler.DEFAULT_JAVA_FEATURE);
        // The pair compilers of one group and the repair pass are modules like any other: they share the
        // project's write registry, so a class one chunk writes is re-read — never served stale — by another.
        compiler.setWriteRegistry(writeRegistry);
        compiler.setUseSingleThread(true);
        compiler.setProceedOnError(true);
        // The pair writes its own bytes: no writer thread, no queue, no cross-core handoff.
        compiler.setStreamingAllowed(false);
        compiler.setOutputEmpty(false);
        compiler.setOutputDirectories(buildOutputs, coldBuild);
        // Same reasoning as the group compiler: the cache file is per classpath, and its validity includes what the
        // classpath directories currently contain, so a repopulated output cannot be answered from an old snapshot.
        compiler.useNameIndexCache(cacheDir().resolve("name-index-chunk-"
                + Integer.toHexString(classpath.hashCode()) + "-" + classpath.length() + "-" + directoryStamps(
                        List.of(classpath.split(java.io.File.pathSeparator))) + ".txt"));
        if (index) {
            compiler.index();
        }
        return compiler;
    }

    /** Whether every file still has the hash recorded for its last compiled output. */
    private boolean hashesMatch(Set<Path> files) {
        for (Path file : files) {
            String stored = compiledHashes.get(file);
            if (stored == null) {
                return false;
            }
            try {
                if (!stored.equals(CompiledHashStore.hash(file))) {
                    return false;
                }
            } catch (IOException unreadable) {
                return false;
            }
        }
        return true;
    }

    /** Whether the output directory already holds compiled classes, i.e. a chunk split can resolve across chunks. */
    private static boolean containsClassFiles(Path output) {
        if (!Files.isDirectory(output)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(output, 6)) {
            return walk.anyMatch(path -> path.toString().endsWith(".class") && Files.isRegularFile(path));
        } catch (IOException unreadable) {
            return false;
        }
    }

    private Tally compileAll() {
        buildRunning.set(true);
        try {
            Tally tally = compileAllInternal();
            lastBuildOk = tally.ok;
            return tally;
        } finally {
            buildRunning.set(false);
        }
    }

    /**
     * Rebuilds the compilers when the reactor's POMs changed since their classpath lock was written. A
     * dependency added to any POM in the multi-module tree changes one line of the companion, and the module
     * classpaths must be re-derived before the next compile; the POM-versus-lock check itself lives in
     * {@link MavenReloadCoordinator#pomsChanged()}.
     */
    private void refreshCompilersIfPomsChanged() {
        if (projectRoot == null || compilers.isEmpty()) {
            return;
        }
        if (reloader.pomsChanged()) {
            compilers = createCompilers(sourceRoots);
        }
    }

    /**
     * Recreates the compilers when they no longer cover the current source roots.
     *
     * <p>A roots refresh can add, move or remove a source folder (a test root appearing after the project opens is the
     * common case). The compilers map is built from the roots at that moment, so without this the next pass finds no
     * compiler for the new root — and the old code marked every file of that root failed without compiling any of
     * them, which is exactly a listing full of test files with no diagnostics.</p>
     */
    private void ensureCompilersMatchRoots() {
        Map<Path, EcjIncrementalCompiler> current = compilers;
        for (SourceRoot root : sourceRoots) {
            if (!current.containsKey(root.root())) {
                log("Source roots changed since the compilers were created; recreating them");
                compilers = createCompilers(sourceRoots);
                return;
            }
        }
    }

    /** One rebuild attempt for a root whose compiler is missing; {@code null} when even that cannot provide one. */
    private EcjIncrementalCompiler compilerForMissingRoot(SourceRoot root) {
        ensureCompilersMatchRoots();
        EcjIncrementalCompiler compiler = compilers.get(root.root());
        if (compiler == null) {
            log("No compiler for " + root.root() + " even after rebuilding; the root may have been removed");
        }
        return compiler;
    }
    private Tally compileAllInternal() {
        refreshCompilersIfPomsChanged();
        long totalStart = System.nanoTime();
        long collectNanos = 0;
        long compileNanos = 0;
        long publishNanos = 0;
        long hashNanos = 0;
        long retryNanos = 0;
        int fileCount = 0;
        log("Full compile: " + sourceRoots.size() + " source root(s)");
        lastCompiledFiles.clear();
        projectTypeCache = null;
        // No single compiler describes the state before a multi-group rebuild — picking one from the map at
        // random is what made the old profile lines lie. The per-module Group timing lines carry the data.
        logCompilerMemory("before full compile", null);
        Tally tally = new Tally();
        // One entry per module output, overwritten by a retry: a deferred group's first attempt must not
        // double-count the class files its successful retry produces.
        Map<List<SourceRoot>, EcjIncrementalCompiler.WriteStats> groupStats = new LinkedHashMap<>();
        Map<List<SourceRoot>, Set<Path>> deferred = new LinkedHashMap<>();
        Set<List<SourceRoot>> unresolved = new LinkedHashSet<>();
        long groupsStart = System.nanoTime();
        List<List<SourceRoot>> groups = sourceGroups();
        ensureCompilersMatchRoots();
        boolean orphanedRoots = false;
        collectNanos += System.nanoTime() - groupsStart;
        for (List<SourceRoot> group : groups) {
            EcjIncrementalCompiler compiler = compilers.get(group.get(0).root());
            if (compiler == null) {
                compiler = compilerForMissingRoot(group.get(0));
            }
            if (compiler == null) {
                String reason = "no compiler for source group " + group.get(0).root()
                        + " (the roots changed after the compilers were created; try Refresh Roots or Rebuild)";
                log(reason);
                passErrors.add(reason);
                Set<Path> orphaned = new LinkedHashSet<>();
                for (SourceRoot root : group) {
                    orphaned.addAll(javaFiles(root.root()));
                }
                failedFiles.addAll(orphaned);
                diagnostics.addDiagnostics(orphaned.stream()
                        .map(file -> new Diagnostic(file, 0, 0, reason))
                        .toList());
                orphanedRoots = true;
                continue;
            }
            long collectStart = System.nanoTime();
            Set<Path> files = new LinkedHashSet<>();
            for (SourceRoot root : group) {
                files.addAll(javaFiles(root.root()));
            }
            collectNanos += System.nanoTime() - collectStart;
            fileCount += files.size();
            files.forEach(tally::addChangedFile);
            if (files.isEmpty()) {
                compiler.compile(Set.of(), true);
                groupStats.put(group, compiler.lastWriteStats());
                long publishStart = System.nanoTime();
                publishGroup(group, compiler);
                publishNanos += System.nanoTime() - publishStart;
                continue;
            }
            log("Compiling [" + group.get(0).module().getName() + "] " + files.size()
                    + " file(s) from " + group.size() + " source root(s)");
            lastCompiledFiles.addAll(files);
            long compileStart = System.nanoTime();
            // `writeIdentical = false`: a class file whose bytes equal the source's output is left alone. A full
            // rebuild was rewriting 3,720 unchanged class files (22 MB) and waking the VFS for each; measured
            // 2026-11-28, that write path is ~0.4 s of the compile and a large part of the IDE's file churn.
            // The classpath and the resolved types are stable between builds, so the previous build's resolved
            // types are prefetched on a pool before resolve starts. A clean build skips this: it is the one that
            // must behave like a cold run.
            if (!coldBuild) {
                java.util.Set<String> hot = readHotTypes(group);
                if (!hot.isEmpty()) {
                    compiler.preloadTypes(hot);
                }
            }
            // The layered build is not enabled: measured in the IDE it is slower than one batch (14.7 s against
            // 8.0 s on a 3,042-file clean build), because sequential layers split into partitions make every
            // partition resolve the whole classpath again while layers cannot overlap.
            ParallelOutcome parallel = singleBatchPass ? null : compileParallel(group, files);
            boolean rootOk = parallel != null || compileRoot(compiler, files, forceWriteAll);
            long groupCompileNanos = System.nanoTime() - compileStart;
            compileNanos += groupCompileNanos;
            // One line per module: the total is 99 % of a full rebuild, so which module and which ECJ phase the
            // time sits in is the only question worth logging. The bench's own one-batch measurement of the same
            // module is 4.4 s, so a group that reports far more is attributable here rather than guessed at.
            EcjIncrementalCompiler.PhaseTimings phases = parallel != null ? parallel.phases() : compiler.lastPhaseTimings();
            EcjIncrementalCompiler.IoStats io = parallel != null ? parallel.io() : compiler.lastIoStats();
            CountingNameEnvironment.FindStats finds = parallel != null
                    ? CountingNameEnvironment.FindStats.NONE : compiler.lastFindStats();
            log("Group timing [" + group.get(0).module().getName() + "]: " + files.size() + " file(s) "
                    + millis(groupCompileNanos) + "ms parse=" + phases.parseMs() + " resolve="
                    + phases.resolveMs() + " analyze=" + phases.analyzeMs() + " gen=" + phases.generateMs()
                    + " read=" + millis(io.readSourceNanos()) + " setup=" + millis(io.setupNanos()) + " compare="
                    + millis(io.compareClassNanos()) + " write=" + millis(io.writeClassNanos())
                    + " classMiB=" + (io.classBytes() / (1024 * 1024))
                    + " finds=" + finds.calls() + " miss=" + finds.misses() + " findMs="
                    + (finds.nanos() / 1_000_000) + " probes=" + compiler.lastLookupProbes());
            if (parallel != null) {
                parallel.writes().forEach(tally::add);
            } else {
                groupStats.put(group, compiler.lastWriteStats());
            }
            if (rootOk) {
                rememberHotTypes(group, compiler.resolvedTypes());
            }
            long hashStart = System.nanoTime();
            if (rootOk) {
                rememberHashes(files);
                failedFiles.removeAll(files);
            } else {
                Set<Path> errors = errorFiles(compiler, files, group.get(0).root());
                deferred.put(group, errors);
                unresolved.add(group);
                failedFiles.addAll(errors);
                passErrors.addAll(compiler.lastErrors());
            }
            hashNanos += System.nanoTime() - hashStart;
            long publishStart = System.nanoTime();
            publishGroup(group, compiler);
            long groupPublishNanos = System.nanoTime() - publishStart;
            publishNanos += groupPublishNanos;
            log("Timing [" + group.get(0).module().getName() + "]: files=" + files.size()
                    + " compileMs=" + millis(groupCompileNanos)
                    + " publishMs=" + millis(groupPublishNanos));
        }

        // Root order follows module dependencies, but a failed root can still be a dependency of a root
        // that already ran (a module cycle, a stale IntelliJ dependency graph, or a chunk that needed a
        // later root's output). Retry the deferred roots after every root has written its classes, in
        // dependency order, until no retry makes progress.
        long retryStart = System.nanoTime();
        int retries = 0;
        int rounds = 1;
        boolean progressed;
        while (!deferred.isEmpty()) {
            rounds++;
            progressed = false;
            for (Map.Entry<List<SourceRoot>, Set<Path>> entry : List.copyOf(deferred.entrySet())) {
                List<SourceRoot> group = entry.getKey();
                EcjIncrementalCompiler compiler = compilers.get(group.get(0).root());
                if (compiler == null) {
                    continue;
                }
                Set<Path> files = entry.getValue();
                // Silence during a retry: the counters at the end say how many rounds and retries it took.
                retries++;
                boolean ok = compileRoot(compiler, files, true);
                groupStats.put(group, compiler.lastWriteStats());
                if (ok) {
                    Set<Path> allFiles = new LinkedHashSet<>();
                    for (SourceRoot root : group) {
                        allFiles.addAll(javaFiles(root.root()));
                    }
                    rememberHashes(allFiles);
                    failedFiles.removeAll(files);
                    deferred.remove(group);
                    unresolved.remove(group);
                    publishGroup(group, compiler);
                    progressed = true;
                } else {
                    failedFiles.addAll(errorFiles(compiler, files, group.get(0).root()));
                }
            }
            if (!progressed) {
                break;
            }
        }
        retryNanos += System.nanoTime() - retryStart;

        boolean success = unresolved.isEmpty() && !orphanedRoots;
        for (EcjIncrementalCompiler.WriteStats stats : groupStats.values()) {
            tally.add(stats);
        }
        tally.changedFiles = fileCount;
        tally.ok = success;
        lastCompileErrors = bounded(passErrors);
        ensureDiagnosticsForFailures();
        rememberOutputStamps();
        reportProjectViewProblems();
        long saveStart = System.nanoTime();
        saveHashes();
        hashNanos += System.nanoTime() - saveStart;
        // Same reason as "before full compile": the per-module Group timing lines carry the data.
        logCompilerMemory("after full compile", null);
        log("Full compile timing: files=" + fileCount
                + " groups=" + groups.size()
                + " collectMs=" + millis(collectNanos)
                + " compileMs=" + millis(compileNanos)
                + " publishMs=" + millis(publishNanos)
                + " hashMs=" + millis(hashNanos)
                + " retryMs=" + millis(retryNanos)
                + " rounds=" + rounds + " retries=" + retries
                + " totalMs=" + millis(System.nanoTime() - totalStart));
        log("Full compile outputs: " + tally.summary());
        rememberPass("Rebuild", tally);
        if (success) {
            failedFiles.clear();
            fullCompileRequired = false;
            lastTriage = null;
            clearProjectViewProblems(null);
        }
        refreshHighlighting();
        return tally;
    }

    private static long millis(long nanos) {
        return nanos / 1_000_000;
    }

    /**
     * Logs the IDE heap and the index state of the compiler that RAN the pass, plus its lookup profile and
     * name-lookup costs.
     *
     * @param compiler the compiler the pass just ran — its counters describe exactly that pass. {@code null}
     *                 skips the line: a multi-group rebuild has no single compiler to describe, and picking
     *                 an arbitrary one from the (unordered) map is what made the old profile lines lie.
     */
    private void logCompilerMemory(String phase, EcjIncrementalCompiler compiler) {
        if (compiler == null) {
            return;
        }
        Runtime runtime = Runtime.getRuntime();
        log("Compiler memory " + phase + ": " + compiler.memoryStats().summary()
                + "; IDE heap used=" + ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024))
                + "MB/" + (runtime.maxMemory() / (1024 * 1024)) + "MB");
        // Where resolve time goes + whether the reader cache served this pass: the cold/warm label, per-step
        // reached/answered counts, and probes (disk reads) vs readerHits (cache hits) — see CachingNameEnvironment.
        // findMs is the slice of resolve spent inside our name environment (jar/jdk reads and parses included);
        // resolve − findMs is ECJ's own binding/inference work. pkg is the isPackage side-channel.
        CountingNameEnvironment.FindStats finds = compiler.lastFindStats();
        log("Lookup profile " + phase + ": " + compiler.lastLookupProfile()
                + ", finds=" + finds.calls() + " miss=" + finds.misses() + " findMs=" + millis(finds.nanos())
                + ", pkg=" + finds.packageCalls() + "/" + millis(finds.packageNanos()) + "ms");
    }


    /**
     * Applies one delivered batch.
     *
     * @param generation the generation this batch carries, read on the reader thread; it is the only safe
     *                   batch marker, because the reader may already be ahead of this worker
     */
    void applyBatch(WatchBatch batch, long generation) {
        // The POM drift check's triggers are recorded before any guard can skip the batch: a batch that
        // is not applied (not started, paused, recovering) still delivered its pom.xml changes, and they
        // must not be lost — the next drift check runs in full for them (latency plan, Phase 1 item 4).
        // A batch replayed after Start Watch records the same events again; the gate is a set.
        if (batch.overflow()) {
            // The delivered set may be incomplete — including POM changes it never named.
            reloader.noteWatchGap();
        }
        for (String name : batch.changed()) {
            Path file = coordinator.daemonRoot().resolve(name).toAbsolutePath().normalize();
            if (isPomFile(file)) {
                // The watcher is the drift check's trigger now: a delivered pom.xml change makes the
                // next pass read the chain for real. The batch loop itself has no use for a POM — it
                // compiles sources.
                reloader.notePomEvent(file);
            }
        }
        for (String name : batch.deleted()) {
            Path file = coordinator.daemonRoot().resolve(name).toAbsolutePath().normalize();
            if (isPomFile(file)) {
                // A deleted POM changes every chain that inherited it.
                reloader.notePomEvent(file);
            }
        }
        if (!started.get()) {
            return;
        }
        if (coordinator.isPaused()) {
            // Stop Watch was pressed: a batch that was already queued is not compiled, because Maven may start
            // rewriting its files at any moment. The marker still names the last applied generation, so
            // Start Watch replays this one.
            if (coordinator.logPausedSkipOnce()) {
                log("Watch is paused; a batch that had not been applied yet is replayed after Start Watch");
            }
            return;
        }
        if (fullCompileRequired) {
            log("Recovering from a failed bootstrap using source hashes (no full rebuild)");
            Tally recovery = compileFromHashes("bootstrap recovery");
            if (recovery.ok) {
                fullCompileRequired = false;
            }
            return;
        }
        coordinator.requestVfsRefresh(batch);
        Tally tally = apply(batch);
        if (tally.ok && failedFiles.isEmpty()) {
            coordinator.saveMarker(generation);
        }
    }

    /**
     * Applies one delivered batch with its stage breakdown armed; see {@link #applyBatchInternal(WatchBatch,
     * PassBreakdown, long)} for the pass itself. The breakdown lives only for this batch: the ThreadLocal is
     * removed here, whatever the batch did.
     */
    private Tally apply(WatchBatch batch) {
        // The moment the change is known: the fs-meta batch is in hand. The change-to-disk line reports the
        // latency from here to the pass's last disk write.
        long knownAt = System.nanoTime();
        PassBreakdown timing = PassBreakdown.start("fs-meta batch");
        passTiming.set(timing);
        if (batch.changed().size() == 1 && batch.deleted().isEmpty() && !batch.overflow()
                && failedFiles.isEmpty()) {
            // Latency plan, Phase 1 item 5: the warm single-file edit logs one summary line, not six. The
            // condition is the breakdown's own — one changed file, no deletion, no overflow — and the empty
            // failed set keeps it true: a failed file from an earlier pass would join the batch below and
            // make the pass no longer the small one this gate exists for.
            passQuiet.set(new PassQuiet());
        }
        try {
            return applyBatchInternal(batch, timing, knownAt);
        } finally {
            passTiming.remove();
            passQuiet.remove();
        }
    }

    private Tally applyBatchInternal(WatchBatch batch, PassBreakdown timing, long knownAt) {
        // The pass head is part of the changeSet stage: the batch header line used to stand before
        // changeSetStart, unattributed (latency round 2, thread A). During a quiet pass the header is held,
        // not logged, so what this now attributes is the string build and the hold.
        long changeSetStart = System.nanoTime();
        logQuiet("Batch: changed=" + batch.changed() + " deleted=" + batch.deleted()
                + (batch.overflow() ? " overflow" : ""));
        if (batch.overflow()) {
            return compileFromHashes("fs-meta overflow");
        }
        Map<Path, Set<Path>> changedByRoot = new LinkedHashMap<>();
        // Class files another tool overwrote are repaired after this batch; see the drift check in the loop.
        Set<Path> drifted = new LinkedHashSet<>();
        Tally tally = new Tally();
        int ignoredUnchanged = 0;
        boolean clearedDiagnostics = false;
        // A replay after Stop Watch can carry a whole Maven run. Per-file "false positive" lines are useful
        // for a handful of edits and useless for thousands, so a large batch keeps only the count.
        boolean verboseFalsePositives = batch.changed().size() + batch.deleted().size() <= 50;
        for (String name : batch.changed()) {
            Path file = coordinator.daemonRoot().resolve(name).toAbsolutePath().normalize();
            SourceRoot root = rootFor(file);
            if (root == null || !file.toString().endsWith(".java")) {
                continue;
            }
            if (!Files.isRegularFile(file)) {
                log("fs-meta reported a missing changed file (treating as deleted): " + file);
                removeHashAndClasses(root, file);
                continue;
            }
            String currentHash;
            try {
                currentHash = CompiledHashStore.hash(file);
            } catch (IOException failed) {
                log("Cannot hash changed file " + file + ": " + failed);
                currentHash = null;
            }
            String previousHash = compiledHashes.get(file);
            if (currentHash != null && currentHash.equals(previousHash)
                    && !primaryClassMissing(root, file)) {
                // Same content, but did another tool replace the class file this compiler wrote? fs-meta reports
                // source roots only, so a compiler's output never arrives as an event; a timestamp-only touch of a
                // source whose hash did not change is the visible signal.
                // The comparison table is the store's in-memory map, never a re-read of class-hashes.tsv:
                // the persisted file is a debounced mirror this plugin alone writes, so the map is both
                // complete and fresher (latency round 2, thread B).
                if (classOutputDrifted(file)) {
                    log("Source unchanged but its class file was overwritten by another compiler: " + file);
                    drifted.add(file);
                    continue;
                }
                boolean stale = failedFiles.remove(file)
                        || !diagnostics.forFile(file.toString()).isEmpty();
                diagnostics.removeFile(file);
                if (stale) {
                    clearedDiagnostics = true;
                    log("Identical compiled hash; skipped ECJ write and cleared stale diagnostic: " + file);
                } else {
                    ignoredUnchanged++;
                    if (verboseFalsePositives) {
                        log("fs-meta false positive: " + file
                                + " has the same hash as the compiled generation; ignored");
                    }
                }
                continue;
            }
            changedByRoot.computeIfAbsent(root.root(), ignored -> new LinkedHashSet<>()).add(file);
            tally.addChangedFile(file);
        }
        if (clearedDiagnostics) {
            long clearedStart = System.nanoTime();
            saveDiagnostics();
            refreshHighlighting();
            // Clearing stale diagnostics is UI bookkeeping, not change-set work; keep it out of the stage.
            changeSetStart += System.nanoTime() - clearedStart;
        }
        int deletedJava = 0;
        for (String name : batch.deleted()) {
            Path file = coordinator.daemonRoot().resolve(name).toAbsolutePath().normalize();
            SourceRoot root = rootFor(file);
            if (root != null) {
                if (Files.isRegularFile(file)) {
                    log("fs-meta false deletion: " + file + " still exists; ignored");
                    continue;
                }
                removeHashAndClasses(root, file);
                deletedJava++;
                tally.addDeletedFile(file);
            }
        }
        if (ignoredUnchanged > 0) {
            log("Ignored " + ignoredUnchanged + " fs-meta change(s) whose content hash is unchanged");
        }
        timing.add(PassBreakdown.CHANGE_SET, System.nanoTime() - changeSetStart);
        // The batch's own changed files, before failed files from earlier passes join them for the compile.
        int changedCount = 0;
        for (Set<Path> files : changedByRoot.values()) {
            changedCount += files.size();
        }
        failedFiles.removeIf(file -> !Files.isRegularFile(file));
        for (Path failed : failedFiles) {
            SourceRoot root = rootFor(failed);
            if (root != null) {
                changedByRoot.computeIfAbsent(root.root(), ignored -> new LinkedHashSet<>()).add(failed);
            }
        }
        tally.deletedFiles = deletedJava;
        if (changedByRoot.isEmpty()) {
            // A replayed batch after Start Watch lands here: the hash pass already compiled its files, so a
            // summary line would only repeat a zero result for every batch of the replay.
            log("Batch had no Java source changes");
            if (tally.deletedFiles > 0) {
                logQuiet("Batch compile: " + tally.summary());
                rememberPass("fs-meta batch", tally);
            }
            // The pass compiled nothing: the line above is its summary, so the held boilerplate is dropped.
            endQuietPass(true);
            return tally;
        }
        boolean success = true;
        // The compiler the batch's pass ran: its counters are what the profile line after the loop describes.
        // A multi-root batch reports its last root — the single-file edit, the case this line exists for, has one.
        EcjIncrementalCompiler ranCompiler = null;
        for (SourceRoot root : sourceRoots) {
            Set<Path> changed = changedByRoot.get(root.root());
            EcjIncrementalCompiler compiler = compilers.get(root.root());
            if (changed == null) {
                continue;
            }
            tally.changedFiles += changed.size();
            if (compiler == null) {
                log("No compiler for changed root " + root.root());
                success = false;
                continue;
            }
            logQuiet("Compiling [" + root.module().getName() + "] " + changed.size() + " changed file(s)");
            long compileStart = System.nanoTime();
            boolean rootOk = compileRoot(compiler, changed, forceWriteAll);
            ranCompiler = compiler;
            timing.recordCompile(System.nanoTime() - compileStart,
                    compiler.lastPhaseTimings(), compiler.lastIoStats());
            tally.add(compiler.lastWriteStats());
            if (rootOk) {
                // Post-compile bookkeeping: the hash remembers and the Project-view clear are IDE work on the
                // compile thread, and the view APIs can cost milliseconds; they were unattributed `other`
                // (latency round 2, thread A). measure() nets the LOG self-charge out of the clear's log line.
                timing.measure(PassBreakdown.POST_COMPILE, () -> {
                    rememberHashes(changed);
                    failedFiles.removeAll(changed);
                    clearProjectViewProblems(changed);
                });
            } else {
                // The pass failed: release the held boilerplate now, so the failure detail below — the
                // publish FAILED line and the per-diagnostic lines, which are never held — prints with
                // its context, and the rest of the pass logs normally.
                endQuietPass(false);
                failedFiles.addAll(errorFiles(compiler, changed, root.root()));
            }
            success &= rootOk;
            long publishStart = System.nanoTime();
            publish(root, compiler);
            timing.add(PassBreakdown.PUBLISH, System.nanoTime() - publishStart);
            logQuiet("Outputs [" + root.module().getName() + "] " + compiler.lastWriteStats().summary()
                    + " (" + compiler.lastWriteStats().classes() + " class file(s))");
        }
        long saveStart = System.nanoTime();
        saveHashes();
        timing.add(PassBreakdown.SAVE_HASHES, System.nanoTime() - saveStart);
        // The memory/profile diagnostic is a stage of its own: its memoryStats() walks the whole JAR index
        // map per pass, and that walk — pure CPU, scales with the core — was the largest unattributed suspect
        // left in `other` (latency round 2, thread A). The two log() lines inside self-charge to LOG;
        // measure() nets them out so neither stage double-counts.
        final EcjIncrementalCompiler reportedCompiler = ranCompiler;
        timing.measure(PassBreakdown.MEMORY_REPORT, () -> logCompilerMemory("after batch compile", reportedCompiler));
        long highlightStart = System.nanoTime();
        refreshHighlighting();
        timing.add(PassBreakdown.REFRESH_HIGHLIGHTING, System.nanoTime() - highlightStart);
        tally.ok = success;
        logQuiet("Batch compile: " + tally.summary());
        timing.measure(PassBreakdown.REMEMBER_PASS, () -> rememberPass("fs-meta batch", tally));
        // The number the developer feels, on its own line: fs-meta delivered the change → the classes on disk.
        // It is NOT the last byte of the pass any more: the hash store writes debounced off-thread (T4) and the
        // batch marker is saved by the caller after apply() returns — both past this line (latency round 2,
        // thread A corrected the comment, which still claimed marker). The breakdown line below stays for diagnostics.
        int classes = ranCompiler != null ? ranCompiler.lastWriteStats().classes() : 0;
        log("Change-to-disk: " + String.format(java.util.Locale.ROOT, "%.2f",
                (System.nanoTime() - knownAt) / 1_000_000.0) + "ms (known → saved: "
                + tally.changedFiles + " file(s), " + classes + " class(es))");
        // The gate ends here: a successful small pass drops its held boilerplate and the breakdown below
        // is the pass's one line; a failure released already — or releases now — and keeps full detail.
        endQuietPass(tally.ok);
        if (changedCount == 1) {
            // Phase 0 of the latency plan: the warm single-file edit is exactly this case — one file delivered,
            // one breakdown line saying which stage ate the milliseconds.
            log(timing.line(timing.elapsedNanos()));
        }
        return tally;
    }

    /**
     * A POM file the drift check hashes: the chain is every {@code pom.xml} from a module upward, so any
     * pom.xml event makes the next check run. A {@code <relativePath>} naming a non-pom.xml file is exotic;
     * the authoritative check re-derives the chain and catches what the event naming missed.
     */
    private static boolean isPomFile(Path file) {
        Path name = file.getFileName();
        return name != null && name.toString().equals("pom.xml");
    }

    /** The files named by ECJ diagnostics, not the whole batch that happened to contain them. */
    /** The files a failed compile blames, each guaranteed a diagnostic; see {@link DiagnosticsPublisher}. */
    private Set<Path> errorFiles(EcjIncrementalCompiler compiler, Set<Path> fallback, Path sourceRoot) {
        return publisher.errorFiles(compiler, fallback, sourceRoot);
    }

    /** Gives every failed file a diagnostic the compiler's problems did not name; see {@link DiagnosticsPublisher}. */
    private void ensureDiagnosticsForFailures() {
        publisher.ensureDiagnosticsForFailures();
    }

    /** The diagnostics currently held, for the tool window's Errors tab; see {@link DiagnosticsPublisher}. */
    public List<Diagnostic> currentDiagnostics() {
        return publisher.currentDiagnostics();
    }

    /** A cheap fingerprint of the held diagnostics; see {@link DiagnosticsPublisher}. */
    public long diagnosticsRevision() {
        return publisher.diagnosticsRevision();
    }

    private void removeHashAndClasses(SourceRoot root, Path file) {
        compiledHashes.remove(file);
        diagnostics.removeFile(file);
        failedFiles.remove(file);
        deleteCompiledClasses(root, file);
        classOutputs.forgetSourceCount(root);
    }

    SourceRoot rootFor(Path file) {
        for (SourceRoot root : sourceRoots) {
            if (file.startsWith(root.root())) {
                return root;
            }
        }
        return null;
    }

    void saveDiagnostics() {
        if (diagnosticState == null) {
            return;
        }
        pendingDiagnostics = diagnostics.snapshot();
        persist.request(PERSIST_DIAGNOSTICS);
    }

    /** Publishes one root's compiler output; see {@link DiagnosticsPublisher}. */
    private void publish(SourceRoot root, EcjIncrementalCompiler compiler) {
        publisher.publish(root, compiler);
    }

    /** Publishes this pass's diagnostics to the Problems view; see {@link DiagnosticsPublisher}. */
    private void reportProjectViewProblems() {
        // Off the compile thread, coalesced: a pass flags the publication, the uiRefresh thread does it
        // once per quiet window (latency plan, T5).
        uiRefresh.request(UI_WOLF);
    }

    private void clearProjectViewProblems(Collection<Path> only) {
        publisher.clearProjectViewProblems(only);
    }

    List<VirtualFile> problemMarkedFiles(WolfTheProblemSolver solver, Collection<Path> only) {
        return publisher.problemMarkedFiles(solver, only);
    }

    private void refreshHighlighting() {
        // The daemon restart coalesces like the Problems-view publication: passes in one window share
        // one restart, and none of them pays for it on the compile thread (latency plan, T5).
        uiRefresh.request(UI_HIGHLIGHTING);
    }

    /**
     * Keeps the files behind a pass so <b>Dump Changed</b> can list them later.
     *
     * <p>Only the most recent pass with work in it is kept: the dump answers "what did the last compile
     * count", so a batch that changed nothing must not erase a rebuild's lists.</p>
     */
    private void rememberPass(String label, Tally tally) {
        if (!tally.hasWork()) {
            return;
        }
        lastPass = PassReport.of(label, tally);
    }

    /**
     * Writes the remembered pass's four buckets on demand — changed files, deleted files, changed outputs,
     * unchanged outputs.
     *
     * <p>This is the inspection half of the counts: a full list is not a report to print on every compile.
     * The build log gets the head of each bucket and the path of the file that holds all of it; the file is
     * <code>&lt;project&gt;/.jcodebuddy/cache/incremental-build/last-pass.txt</code>.</p>
     */
    public void dumpChanged() {
        PassReport pass = lastPass;
        if (pass == null) {
            log("Dump changed: no compile has recorded files yet; press Rebuild or Start Watch first");
            return;
        }
        submitToWorker(() -> pass.writeDump(dumpFile(), this::log));
    }

    /** The file the remembered pass's full lists are written to, next to the build log. */
    private Path dumpFile() {
        Path parent = logService.file().getParent();
        return parent == null
                ? logService.file().resolveSibling("last-pass.txt")
                : parent.resolve("last-pass.txt");
    }

    void log(String message) {
        PassBreakdown timing = passTiming.get();
        long startedAt = timing == null ? 0L : System.nanoTime();
        LOG.info(message);
        logService.add(message);
        if (timing != null) {
            timing.add(PassBreakdown.LOG, System.nanoTime() - startedAt);
        }
    }

    /**
     * Logs one boilerplate line of the pass — the batch header, the per-root "Compiling" and "Outputs"
     * lines, the publish summary, the tally — which the quiet gate holds while the small pass runs and
     * ends by printing its summary alone. Outside a quiet pass, or after the gate released, this is
     * {@link #log}: failure detail never goes through here, so it is never held.
     */
    void logQuiet(String message) {
        PassQuiet quiet = passQuiet.get();
        if (quiet == null || !quiet.active()) {
            log(message);
            return;
        }
        quiet.hold(message);
    }

    /**
     * Ends the small-pass gate at the pass's exit. A successful pass discards its held boilerplate and
     * its summary line stands alone; a failed pass releases the held lines so the failure detail prints
     * with its context. Idempotent: a pass that released mid-pass finds the gate already off.
     */
    private void endQuietPass(boolean ok) {
        PassQuiet quiet = passQuiet.get();
        if (quiet == null || !quiet.active()) {
            return;
        }
        if (ok) {
            quiet.discard();
            return;
        }
        for (String line : quiet.release()) {
            log(line);
        }
    }

    void notify(String message, NotificationType type) {
        log(type + ": " + message);
        NotificationGroupManager.getInstance()
                .getNotificationGroup("JCodeBuddy Incremental Build")
                .createNotification(message, type)
                .notify(project);
    }

    static Set<Path> javaFiles(Path root) {
        if (!Files.isDirectory(root)) {
            return Set.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            Set<Path> files = new LinkedHashSet<>();
            stream.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .sorted()
                    .forEach(path -> files.add(path.toAbsolutePath().normalize()));
            return files;
        } catch (IOException failed) {
            return Set.of();
        }
    }

    @Override
    public void dispose() {
        toolSocket.stop();
        busConnection.disconnect();
        coordinator.shutdown();
        stop();
        // Best-effort: whatever the debounce still holds is written before the stores are torn down.
        persist.shutdown();
        uiRefresh.shutdown();
        // The wolf thread goes with them: queued mark/clear tasks die with the project.
        publisher.shutdown();
        compilers = Map.of();
        sourceRoots = List.of();
        compiledHashes = Map.of();
        diagnosticState = null;
        coordinator.clearBatchState();
        hashStore = null;
    }

    record SourceRoot(Module module, Path root, Path output, boolean test) {
    }

}
