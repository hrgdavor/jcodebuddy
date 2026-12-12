package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.problems.WolfTheProblemSolver;
import com.intellij.util.messages.MessageBusConnection;
import hr.hrg.jcodebuddy.compile.CountingNameEnvironment;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;
import hr.hrg.jcodebuddy.watch.FsMetaClient;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonWatch;
import hr.hrg.jcodebuddy.watch.PathFilter;
import hr.hrg.jcodebuddy.watch.WatchBatch;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.IBinaryField;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
 */
@Service(Service.Level.PROJECT)
public final class IncrementalBuildService implements Disposable {

    private static final Logger LOG = Logger.getInstance(IncrementalBuildService.class);
    private static final Pattern DIAGNOSTIC = Pattern.compile("^(.+):(\\d+)\\s{2}(.*)$");

    private final Project project;
    /** Source of the Problems tool window's Project Errors entries; independent of the Wolf solver below. */
    private final ProblemsViewBridge problemsView;
    private final IncrementalDiagnosticsService diagnostics;
    private final IncrementalLogService logService;
    private final JcodeBuddySettings settings;
    private final IncrementalToolSocket toolSocket;
    private final Object lifecycle = new Object();
    private final MessageBusConnection busConnection;
    private final AtomicBoolean rootsRefreshPending = new AtomicBoolean();
    private final AtomicBoolean watchRetryPending = new AtomicBoolean();
    private final AtomicInteger watchRetrySeconds = new AtomicInteger(2);
    private final AtomicBoolean watchFailureNotified = new AtomicBoolean();
    private final AtomicBoolean fsMetaSetupNotified = new AtomicBoolean();
    /** Set by <b>Stop Watch</b>: no subscription is opened and no new batch is read until <b>Start Watch</b>. */
    private final AtomicBoolean watchPaused = new AtomicBoolean();
    private final AtomicBoolean pausedSkipLogged = new AtomicBoolean();
    /** Watches the subscription itself: a dead reader is restarted, and every reconnect is logged. */
    private final ScheduledExecutorService watchHealth = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "jcodebuddy-fsmeta-health");
        thread.setDaemon(true);
        return thread;
    });
    private long seenReconnects;
    private final ScheduledExecutorService watchRetry = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "jcodebuddy-fsmeta-retry");
        thread.setDaemon(true);
        return thread;
    });
    private volatile ExecutorService worker;

    private final AtomicBoolean started = new AtomicBoolean();
    /** True while any build is running; the tool window's indicator polls it. */
    private final AtomicBoolean buildRunning = new AtomicBoolean();
    private volatile boolean lastBuildOk = true;
    /**
     * The compiler errors of the last pass, so List Failed can show what the compiler said even for a file ECJ did not
     * name. A failure recorded only as "this file failed" is invisible in the Problems view and a placeholder in the
     * listing; the raw messages are the one thing that always exists.
     */
    private volatile List<String> lastCompileErrors = List.of();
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
    private volatile Path projectRoot;
    private volatile Path daemonRoot;
    private volatile Path daemonSocket;
    private volatile List<SourceRoot> sourceRoots = List.of();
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
    private volatile Map<Path, String> classpathByRoot = Map.of();

    /** The union classpath of the last compiler build, used by Diagnose. */
    private volatile List<String> unionClasspath = List.of();
    private volatile FsMetaDaemonWatch watch;
    /** Serialises the subscription lifecycle: creating, replacing and closing a watch cannot interleave. */
    private final Object watchLock = new Object();

    /**
     * Batches are delivered to these as they arrive, on the reader thread, so a consumer must be quick.
     *
     * <p>The VFS watcher is one: it used to open its own socket to the same daemon, which made one IDE look like two
     * clients. There is one stream per daemon root and every consumer reads it.</p>
     */
    private final java.util.List<java.util.function.Consumer<WatchBatch>> batchConsumers =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The subscriptions that are running, by daemon root, so another component can join one instead of opening its own. */
    private static final Map<Path, IncrementalBuildService> ACTIVE = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<Path> failedFiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Modules already reported for having no compiler output, so a roots refresh warns once. */
    private final Set<String> missingOutputModules = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long lastAppliedBatch = -1;
    /** The files behind the most recent pass's counts, kept for the on-demand <b>Dump Changed</b>. */
    /**
     * The identity of every class file this compiler wrote, keyed by absolute path.
     *
     * <p>Only this compiler's output belongs here. Another tool's classes (Maven after a clean, an annotation
     * processor) are deliberately absent: then a stored hash that no longer matches the disk means exactly one thing -
     * our bytes were replaced - which is what Rebuild All (ECJ) verifies. Recording other tools' hashes as ours is
     * what once made a Maven overwrite invisible.</p>
     */
    private final Map<String, String> ownClassHashes = new java.util.concurrent.ConcurrentHashMap<>();

    /** Set by a full compile: it is the one pass that can leave entries for class files that no longer exist. */
    private volatile boolean pruneOwnStore;

    /** The last clean rebuild's class deletion, split by whether this build can regenerate the class. */
    private int deletedClassCount;
    private int keptForeignClassCount;

    private volatile PassReport lastPass;
    private static final DateTimeFormatter PASS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** How many entries of each bucket the dump prints into the log; the file gets all of them. */
    private static final int DUMP_LOG_LINES = 200;
    private volatile String sourceSignature = "";
    private volatile String classpathSignature = "";
    private volatile BatchStateStore batchState;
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
            watchHealth.scheduleWithFixedDelay(this::checkWatchHealth, 20, 20, TimeUnit.SECONDS);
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
                long head = daemonSocket == null ? -1 : queryHead(daemonSocket);
                FsMetaDaemonWatch currentWatch = watch;
                saveMarker(head >= 0 ? head
                        : currentWatch == null ? -1 : currentWatch.lastAppliedBatch());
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
            long startedAt = System.nanoTime();
            // A requested rebuild is one batch; only the ordinary "unchanged files" path uses the pairs.
            singleBatchPass = !clean;
            if (!clean) {
                long verifyStart = System.nanoTime();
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
                        Tally ownerTally = compileChanged(new LinkedHashSet<>(owners), Set.of());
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
        pruneOwnStore = true;
            if (clean) {
                // The point of a clean build is to prove every class was rebuilt AND that rebuilding it
                // reproduces the same bytes. So the previous output is hashed before it is deleted, and
                // compared afterwards. Nothing else about the build state is cleared: the source hashes and
                // output stamps stay valid, because the same sources still produce the same outputs.
                previousClasses = classHashes();
                log("Clean rebuild: snapshotted " + previousClasses.size() + " class file hash(es), deleted "
                        + deleteClassOutputs() + " class file(s), kept " + keptForeignClassCount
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
                long head = daemonSocket == null ? -1 : queryHead(daemonSocket);
                FsMetaDaemonWatch currentWatch = watch;
                saveMarker(head >= 0 ? head : currentWatch == null ? -1 : currentWatch.lastAppliedBatch());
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
        FsMetaDaemonWatch current = watch;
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

    private Path classHashFile() {
        return cacheDir().resolve("class-hashes.tsv");
    }

    /** Writes the identity of the classes this compiler wrote; no walk, no reads. */
    private int saveOwnClassHashes() {
        Map<String, String> hashes = Map.copyOf(ownClassHashes);
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            text.append(entry.getValue()).append('\t').append(entry.getKey()).append('\n');
        }
        try {
            Files.createDirectories(cacheDir());
            Files.writeString(classHashFile(), text, java.nio.charset.StandardCharsets.UTF_8);
            return hashes.size();
        } catch (IOException failed) {
            log("Class hash state not saved: " + failed.getMessage());
        }
        return 0;
    }

    /**
     * Forgets the classes a source produced, because the source and its class files are gone.
     *
     * <p>Deleting by name is what keeps the store exact without a walk: the entries are the classes under the source's
     * package in its own output, nested classes included.</p>
     */
    private void forgetClassesOf(Path source) {
        SourceRoot root = rootFor(source);
        if (root == null || !source.startsWith(root.root())) {
            return;
        }
        String relative = root.root().relativize(source).toString().replace('\\', '/');
        if (!relative.endsWith(".java")) {
            return;
        }
        String typePath = relative.substring(0, relative.length() - ".java".length());
        String prefix = root.output().toAbsolutePath().normalize().toString() + File.separator
                + typePath.replace('/', File.separatorChar);
        ownClassHashes.keySet().removeIf(path -> path.equals(prefix + ".class") || path.startsWith(prefix + "$"));
    }

    private Map<String, String> storedClassHashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        Path file = classHashFile();
        if (!Files.isRegularFile(file)) {
            return hashes;
        }
        try {
            for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab > 0) {
                    hashes.put(line.substring(tab + 1), line.substring(0, tab));
                }
            }
        } catch (IOException unreadable) {
            return Map.of();
        }
        return hashes;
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

    /** The WyHash identity (AGENTS.md § 0.1) of every {@code .class} under the module outputs, keyed by path. */
    private Map<String, String> classHashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output();
            if (!Files.isDirectory(output)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(output)) {
                for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".class")).toList()) {
                    try {
                        hashes.put(path.toAbsolutePath().normalize().toString(), CompiledHashStore.hash(path));
                    } catch (IOException unreadable) {
                        // A class file that cannot be read is simply not part of the comparison.
                    }
                }
            } catch (IOException ignored) {
                // An unreadable output contributes nothing.
            }
        }
        return hashes;
    }

    /** How the freshly compiled classes compare with the snapshot taken before the clean rebuild. */
    private String compareClassHashes(Map<String, String> previous) {
        Map<String, String> current = classHashes();
        int identical = 0;
        int different = 0;
        int fresh = 0;
        int missing = 0;
        for (Map.Entry<String, String> entry : current.entrySet()) {
            String before = previous.get(entry.getKey());
            if (before == null) {
                fresh++;
            } else if (before.equals(entry.getValue())) {
                identical++;
            } else {
                different++;
            }
        }
        for (String path : previous.keySet()) {
            if (!current.containsKey(path)) {
                missing++;
            }
        }
        return identical + " class file(s) identical to the previous output, " + different + " differ, "
                + fresh + " new, " + missing + " not produced";
    }

    /**
     * Whether any module output was written by something other than this plugin since it last compiled —
     * normally a Maven build. Source hashes cannot see that, so the incremental path would otherwise skip it.
     */
    private boolean outputsChangedExternally() {
        if (projectRoot == null) {
            return false;
        }
        OutputStampStore store = new OutputStampStore(projectRoot);
        Map<String, String> saved = store.load();
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output();
            String current = outputSignature(output);
            String previous = saved.get(output.toAbsolutePath().normalize().toString());
            if (previous != null && !previous.equals(current)) {
                log("Class output changed outside the plugin: " + output + " (was " + previous + ", now "
                        + current + ")");
                return true;
            }
        }
        return false;
    }

    /** File count plus newest modification time of the {@code .class} files in an output directory. */
    private static String outputSignature(Path output) {
        if (!Files.isDirectory(output)) {
            return "absent";
        }
        int count = 0;
        long newest = 0;
        try (Stream<Path> walk = Files.walk(output)) {
            for (Path path : walk.toList()) {
                if (!path.toString().endsWith(".class") || !Files.isRegularFile(path)) {
                    continue;
                }
                count++;
                try {
                    newest = Math.max(newest, Files.getLastModifiedTime(path).toMillis());
                } catch (IOException ignored) {
                    // A file that vanished mid-walk simply does not contribute.
                }
            }
        } catch (IOException unreadable) {
            return "unreadable";
        }
        return count + "|" + newest;
    }

    /** Records the outputs as this plugin left them, so the next rebuild can tell an external write apart. */
    private void rememberOutputStamps() {
        if (projectRoot == null) {
            return;
        }
        Map<String, String> stamps = new LinkedHashMap<>();
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            stamps.put(output.toString(), outputSignature(output));
        }
        new OutputStampStore(projectRoot).save(stamps);
        // Written with the stamps, never apart from them. No walk: the entries came from the writer, so this is a map
        // write and the file write. The duration is logged so the cost stays a number in the build log.
        if (pruneOwnStore) {
            pruneOwnStore = false;
            int before = ownClassHashes.size();
            ownClassHashes.keySet().removeIf(path -> !Files.isRegularFile(Path.of(path)));
            int pruned = before - ownClassHashes.size();
            if (pruned > 0) {
                log("Class hash store: forgot " + pruned + " class file(s) that no longer exist");
            }
        }
        long storeStart = System.nanoTime();
        int stored = saveOwnClassHashes();
        log("Class hash store: " + stored + " class file(s) in "
                + ((System.nanoTime() - storeStart) / 1_000_000L) + "ms");
    }
    /** Deletes every {@code .class} under the module outputs; resources and directories stay. */
    /**
     * Deletes the class files this build can regenerate, and keeps the ones it cannot.
     *
     * <p>A clean rebuild means "as if this compiler had never run", not "as if no compiler had run". An annotation
     * processor (Dagger, for example) writes classes whose sources are not one of our source roots, so deleting them
     * removes the only copy and nothing here can put it back: the next compile of a dependent unit then fails with
     * "cannot be resolved" for a type that Maven had produced. A class is deletable when a source that would produce it
     * exists in one of the roots of the same output group; the rest are left to the tool that owns them.</p>
     */
    private int deleteClassOutputs() {
        deletedClassCount = 0;
        keptForeignClassCount = 0;
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output();
            if (!Files.isDirectory(output)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(output)) {
                for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".class")).toList()) {
                    if (!hasRegeneratingSource(path, group)) {
                        keptForeignClassCount++;
                        continue;
                    }
                    try {
                        if (Files.deleteIfExists(path)) {
                            deletedClassCount++;
                            ownClassHashes.remove(path.toAbsolutePath().normalize().toString());
                        }
                    } catch (IOException ignored) {
                        // A locked class file is skipped; the compile overwrites it anyway.
                    }
                }
            } catch (IOException ignored) {
                // An unreadable output directory contributes nothing.
            }
        }
        return deletedClassCount;
    }

    /** Whether a source in {@code group} would produce this class file, so deleting it loses nothing. */
    private boolean hasRegeneratingSource(Path classFile, List<SourceRoot> group) {
        Path output = group.get(0).output();
        String key;
        try {
            key = output.relativize(classFile).toString().replace('\\', '/');
        } catch (IllegalArgumentException outside) {
            return false;
        }
        if (!key.endsWith(".class")) {
            return false;
        }
        key = key.substring(0, key.length() - ".class".length());
        int nested = key.indexOf('$');
        if (nested >= 0) {
            key = key.substring(0, nested);
        }
        int slash = key.lastIndexOf('/');
        String directory = slash < 0 ? "" : key.substring(0, slash);
        String fileName = key.substring(slash + 1) + ".java";
        for (SourceRoot root : group) {
            Path candidate = directory.isEmpty()
                    ? root.root().resolve(fileName)
                    : root.root().resolve(directory).resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks the build's state against the disk and reports every inconsistency it can prove.
     *
     * <p>This is the regression net for the failures this project has already hit. Each check asks a question whose
     * answer was once wrong: does the class-hash store describe the classes on disk, does every recorded source exist,
     * do the output stamps match, is a kept class really one we cannot regenerate, and does the Problems view agree
     * with the compiler's own diagnostics. It only reads; nothing here repairs anything.</p>
     */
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
        List<String> report = new ArrayList<>();
        int findings = 0;
        report.add("JCodeBuddy diagnose " + LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        report.add("project: " + projectRoot);
        report.add("source roots: " + sourceRoots.size() + ", outputs: " + sourceGroups().size());
        report.add("");
        diagnosticVerdict(report);

        // 1. The class-hash store must describe the classes on disk (regression: a failed pass wrote classes without
        // updating the store, so Rebuild All reported classes as foreign that were already ours).
        Map<String, String> stored = storedClassHashes();
        Map<String, String> current = classHashes();
        // An output whose stamp moved was written by another tool after our last pass. Every class mismatch in such an
        // output is that tool's doing and is repaired by the next Rebuild All, not a fault in this build; a mismatch in
        // an output whose stamp still matches is the real thing (a pass wrote classes without saving the store).
        java.util.Set<String> externallyWritten = new java.util.HashSet<>();
        int stampMoved = 0;
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            String saved = new OutputStampStore(projectRoot).load().get(output.toString());
            if (saved != null && !saved.equals(outputSignature(output))) {
                externallyWritten.add(output.toString());
                stampMoved++;
            }
        }
        List<String> unrecorded = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        List<String> missingOnDisk = new ArrayList<>();
        List<String> expectedAfterExternalBuild = new ArrayList<>();
        for (Map.Entry<String, String> entry : current.entrySet()) {
            String recorded = stored.get(entry.getKey());
            if (recorded == null) {
                (external(entry.getKey(), externallyWritten) ? expectedAfterExternalBuild : unrecorded)
                        .add(entry.getKey());
            } else if (!recorded.equals(entry.getValue())) {
                (external(entry.getKey(), externallyWritten) ? expectedAfterExternalBuild : mismatched)
                        .add(entry.getKey());
            }
        }
        for (String path : stored.keySet()) {
            if (!current.containsKey(path)) {
                (external(path, externallyWritten) ? expectedAfterExternalBuild : missingOnDisk).add(path);
            }
        }
        findings += addFinding(report, "class-hash store", stored.size(),
                "recorded class hash(es), " + current.size() + " class file(s) on disk",
                unrecorded, "on disk but not in the store (a pass wrote them without saving)",
                mismatched, "hash differs from the store while the output stamp still matches",
                missingOnDisk, "in the store but gone from disk while the output stamp still matches");
        if (!expectedAfterExternalBuild.isEmpty()) {
            report.add("  expected: " + expectedAfterExternalBuild.size() + " class file(s) changed in "
                    + stampMoved + " output(s) another compiler wrote after the last pass; Rebuild All (ECJ) "
                    + "restores them");
            for (int index = 0; index < Math.min(3, expectedAfterExternalBuild.size()); index++) {
                report.add("    " + expectedAfterExternalBuild.get(index));
            }
        }

        // 2. The source ledger must match the sources that exist (regression: a source changed but its recorded hash
        // came from another root, so an unchanged file was reported as changed).
        CompiledHashStore.State ledger = new CompiledHashStore(projectRoot).load();
        java.util.Set<Path> sources = new java.util.LinkedHashSet<>();
        for (SourceRoot root : sourceRoots) {
            if (!Files.isDirectory(root.root())) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root.root())) {
                walk.filter(path -> path.toString().endsWith(".java") && Files.isRegularFile(path))
                        .forEach(path -> sources.add(path.toAbsolutePath().normalize()));
            } catch (IOException ignored) {
                // An unreadable root contributes nothing.
            }
        }
        List<String> uncompiled = new ArrayList<>();
        for (Path source : sources) {
            if (!ledger.hashes().containsKey(source)) {
                uncompiled.add(source.toString());
            }
        }
        List<String> orphanedSources = new ArrayList<>();
        for (Path recorded : ledger.hashes().keySet()) {
            if (!Files.isRegularFile(recorded)) {
                orphanedSources.add(recorded.toString());
            }
        }
        findings += addFinding(report, "source ledger", ledger.hashes().size(),
                "recorded source hash(es), " + sources.size() + " source file(s) on disk",
                uncompiled, "source on disk with no recorded hash (never compiled here)",
                List.of(), "", orphanedSources, "recorded source that no longer exists");

        // 3. Output stamps must match, or the next rebuild will treat the outputs as another tool's.
        Map<String, String> stamps = new OutputStampStore(projectRoot).load();
        List<String> changedOutputs = new ArrayList<>();
        List<String> unstampedOutputs = new ArrayList<>();
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            String saved = stamps.get(output.toString());
            String now = outputSignature(output);
            if (saved == null) {
                // A missing stamp used to be skipped, which reported the check as ok while nothing was compared.
                unstampedOutputs.add(output + " (no stamp recorded; now " + now + ")");
            } else if (!saved.equals(now)) {
                changedOutputs.add(output + " (stamp " + saved + ", now " + now + ")");
            }
        }
        findings += addFinding(report, "output stamps", stamps.size(), "recorded output stamp(s)",
                changedOutputs, "output written outside the plugin since its stamp",
                unstampedOutputs, "output with no recorded stamp",
                List.of(), "");

        // 4. Ownership: a class with no source is another tool's and must have survived a clean rebuild.
        List<String> foreign = new ArrayList<>();
        for (List<SourceRoot> group : sourceGroups()) {
            Path output = group.get(0).output();
            if (!Files.isDirectory(output)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(output)) {
                for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".class")).toList()) {
                    if (!hasRegeneratingSource(path, group)) {
                        foreign.add(path.toString());
                    }
                }
            } catch (IOException ignored) {
                // An unreadable output contributes nothing.
            }
        }
        findings += addFinding(report, "ownership", foreign.size(),
                "class file(s) with no source in this build (another tool's, kept by a clean rebuild)",
                List.of(), "", List.of(), "", List.of(), "");

        // 5. The Problems view must agree with the compiler's diagnostics (regression: markers stayed after a green
        // build, and a recompiled class kept its old reader).
        List<String> staleMarkers = new ArrayList<>();
        List<String> orphanDiagnostics = new ArrayList<>();
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(project);
        if (solver != null && !project.isDisposed()) {
            Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
            for (Diagnostic diagnostic : diagnostics.snapshot()) {
                byFile.computeIfAbsent(diagnostic.file().toAbsolutePath().normalize(),
                        ignored -> new ArrayList<>()).add(diagnostic);
            }
            List<VirtualFile> marked = ApplicationManager.getApplication().runReadAction(
                    (Computable<List<VirtualFile>>) () -> problemMarkedFiles(solver, null));
            for (VirtualFile file : marked) {
                Path path = Path.of(file.getPath()).toAbsolutePath().normalize();
                if (!byFile.containsKey(path)) {
                    staleMarkers.add(path.toString());
                }
            }
            for (Path path : byFile.keySet()) {
                if (!Files.isRegularFile(path)) {
                    orphanDiagnostics.add(path.toString());
                }
            }
        }
        findings += addFinding(report, "problem markers", 0, "",
                staleMarkers, "marked in the Problems view but not reported by this compiler",
                orphanDiagnostics, "diagnostic for a file that no longer exists", List.of(), "");

        // 6. fs-meta: the replay marker must not be ahead of the daemon, which would mean silently missed batches.
        String stage = String.valueOf(Integer.getInteger("jcodebuddy.stage.level", 0) + 1);
        report.add("stage: publishes to " + stage + (daemonSocket == null ? " (no daemon)" : " via " + daemonSocket));

        // 7. An unresolved import is either a classpath gap or a compiler problem, and the two need different actions.
        //    This asks the classpath itself whether it contains the package, so the answer is a fact rather than a guess.
        findings += addFinding(report, "declaring jars", 0, "",
                declaringJars(), "which classpath jar actually provides the type a diagnostic names (a type from a "
                        + "version the source was not written for is the other half of a compile disagreement)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "output freshness", 0, "",
                outputFreshness(), "failed file whose class file is missing or older than its source (a class another "
                        + "tool already compiled is why an incremental build of the same tree can appear to succeed)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "unresolved imports", 0, "",
                missingPackages(), "package named by an unresolved import that no classpath jar contains "
                        + "(the plugin's classpath is incomplete; Refresh Roots, or the dependency is not in the "
                        + "IDE module model)",
                List.of(), "", List.of(), "");

        // 8. The same question asked the other way: which of Maven's classpath entries never reached the compiler.
        //    This is the difference the compiler cannot see for itself, and it needs no rebuild to measure.
        findings += addFinding(report, "compiler classpath", 0, "",
                compilerLibraryVersions(), "version the compiler actually loads for a library the project also "
                        + "builds against (compare with Maven's own answer before editing a pom)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "library versions", 0, "",
                multipleVersions(), "library put on one module's classpath in more than one version "
                        + "(Maven mediation should keep one; two mean a dependency declares the older one directly)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "duplicate classes", 0, "",
                duplicateClasses(), "simple name that more than one classpath jar defines (the compiler cannot "
                        + "choose, so the source fails; the entries and packages are listed)",
                List.of(), "", List.of(), "");

        Path reportFile = cacheDir().resolve("diagnose-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
        try {
            Files.createDirectories(cacheDir());
            List<String> all = new ArrayList<>(report);
            all.add("");
            all.add("summary: " + findings + " finding(s)");
            Files.write(reportFile, all, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException failed) {
            log("Diagnose: cannot write " + reportFile + ": " + failed);
        }
        for (String line : report) {
            log(line);
        }
        log("Diagnose done: " + findings + " finding(s); full report in " + reportFile);
    }

    /** Whether a class file lives in an output another compiler wrote after this plugin's last pass. */
    private static boolean external(String classPath, java.util.Set<String> externallyWritten) {
        for (String output : externallyWritten) {
            if (classPath.startsWith(output + java.io.File.separator)) {
                return true;
            }
        }
        return false;
    }

    /** Adds one check's result to the report and returns how many findings it contributed. */
    private int addFinding(List<String> report, String check, int recorded, String recordedLabel,
                           List<String> first, String firstWhy,
                           List<String> second, String secondWhy,
                           List<String> third, String thirdWhy) {
        int count = first.size() + second.size() + third.size();
        if (recorded > 0 && recordedLabel.isEmpty()) {
            recorded = 0;
        }
        report.add("");
        report.add("[" + check + "] " + (count == 0 ? "ok" : count + " finding(s)")
                + (recordedLabel.isEmpty() ? "" : " - " + recorded + " " + recordedLabel));
        appendSamples(report, first, firstWhy);
        appendSamples(report, second, secondWhy);
        appendSamples(report, third, thirdWhy);
        return count;
    }

    /**
     * Packages named by unresolved imports that no jar on the union classpath provides.
     *
     * <p>The diagnostics say what could not be resolved; the classpath says what could have been. Together the answer
     * distinguishes "the plugin is missing jars the Maven build has" from "the source needs generated code", and only
     * the first is fixed by refreshing roots.</p>
     */
    /**
     * The first thing a reader needs: what is actually wrong, in one block, before any measurement.
     *
     * <p>It answers three questions in order — are the outputs complete, is the failure a cascade, and which causes
     * remain — because those are the three that decided every previous investigation here. A report that starts with
     * "unresolved types: 443" sends the reader after the wrong file.</p>
     */
    private void diagnosticVerdict(List<String> report) {
        List<String> incomplete = new ArrayList<>();
        List<String> complete = new ArrayList<>();
        for (List<SourceRoot> group : sourceGroups()) {
            SourceRoot root = group.get(0);
            long sources = 0;
            for (SourceRoot inGroup : group) {
                sources += javaFiles(inGroup.root()).size();
            }
            long classes = classFileCount(root.output());
            String line = root.module().getName() + " -> " + root.output().getFileName() + ": " + classes
                    + " class file(s) for " + sources + " source(s)";
            if (sources >= 20 && classes * 2 < sources) {
                incomplete.add(line);
            } else {
                complete.add(line);
            }
        }
        if (!incomplete.isEmpty()) {
            report.add("verdict: OUTPUTS INCOMPLETE — a changed-only pass cannot resolve the sources it does not "
                    + "compile. Run Rebuild All; the next pass will compile the whole root.");
            for (String line : incomplete) {
                report.add("  incomplete: " + line);
            }
        }
        DiagnosticTriage.Result triage = lastTriage;
        if (triage == null) {
            triage = currentTriage();
        }
        if (triage != null && triage.hasCascade()) {
            report.add("verdict: CASCADE — " + triage.cascadeCount() + " diagnostic(s) name types this project "
                    + "declares; fixing the " + triage.causes().size() + " cause(s) below removes them.");
            for (String summary : triage.summary()) {
                report.add("  " + summary);
            }
        }
        if (triage != null && !triage.causes().isEmpty()) {
            report.add("causes (" + triage.causes().size() + "):");
            int shown = 0;
            for (Diagnostic cause : triage.causes()) {
                if (shown++ >= 10) {
                    report.add("  … " + (triage.causes().size() - 10) + " more");
                    break;
                }
                report.add("  " + cause.file().getFileName() + ":" + cause.line() + "  " + cause.message());
            }
        }
        if (incomplete.isEmpty() && (triage == null || triage.causes().isEmpty())) {
            report.add("verdict: no cascade and no incomplete output — remaining findings are classpath or state.");
        }
        report.add("");
    }

    /** Simple type name to declaring source, for every type this build owns. */
    /** Simple name to declaring source, rebuilt at most once per roots generation: a failing pass asks for it once. */
    private volatile Map<String, Path> projectTypeCache;
    private volatile List<SourceRoot> projectTypeRoots;

    private Map<String, Path> projectTypes() {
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

    private DiagnosticTriage.Result currentTriage() {
        List<Diagnostic> all = diagnostics.snapshot();
        if (all.isEmpty()) {
            return null;
        }
        return DiagnosticTriage.analyse(all, projectTypes(), Set.copyOf(lastCompiledFiles));
    }

    private List<String> missingPackages() {
        java.util.Set<String> packages = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern unresolved = java.util.regex.Pattern.compile(
                "(?:The import )?([A-Za-z_][\\w.]*)\\.([A-Z][\\w$]*) cannot be resolved(?: to a type)?");
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            java.util.regex.Matcher matcher = unresolved.matcher(diagnostic.message());
            while (matcher.find()) {
                packages.add(matcher.group(1));
            }
            if (packages.size() >= 20) {
                break;
            }
        }
        List<String> missing = new ArrayList<>();
        for (String packageName : packages) {
            if (!onClasspath(packageName)) {
                missing.add(packageName);
            }
        }
        return missing;
    }

    /** Whether any jar on the union classpath contains the package. */
    private boolean onClasspath(String packageName) {
        String entryName = packageName.replace('.', '/') + "/";
        for (String entry : unionClasspath) {
            if (!entry.endsWith(".jar")) {
                continue;
            }
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                if (zip.getEntry(entryName) != null) {
                    return true;
                }
            } catch (IOException unreadable) {
                // A jar that cannot be opened contributes nothing to the answer.
            }
        }
        return false;
    }

    /**
     * The entries Maven resolves for a module that are absent from the classpath the compiler was built with.
     *
     * <p>A generated source that says "streamWriteLock cannot be resolved", or a hand-written one whose Jetty import
     * fails, is usually a jar that Maven has and the IDE module model does not. Naming those jars turns the failure
     * into an edit — add the dependency to the model, or let the compiler read Maven's answer — instead of a mystery.</p>
     */
    /**
     * Simple names an "is ambiguous" diagnostic names, with every classpath entry that defines that name.
     *
     * <p>An ambiguous type is two jars answering to one simple name — usually two generations of one library, or two
     * servlet APIs. The diagnostic says only the name; the classpath can say which jars and packages, which is the fact
     * an edit needs (exclude one, or align the versions).</p>
     */
    /**
     * Libraries a single module's classpath holds in more than one version.
     *
     * <p>Maven mediates one version per artifact, so two versions of one artifact on one module's classpath means the
     * module declares the older one itself (or a plugin injected it). That is the fact that explains "method undefined
     * for the type" and "the type X is ambiguous" together — the source and the pom disagree about which generation is
     * current — and it is a project edit, not a compiler setting.</p>
     */
    /**
     * Which version of the libraries that decide compilation the compilers actually received.
     *
     * <p>When Maven compiles the same sources and the plugin does not, the two classpaths differ, and the useful fact
     * is not "the plugin is wrong" but "this compiler holds jetty-server-12.1.12 while Maven builds against 9.4.56".
     * Only libraries whose versions caused a diagnostic are listed, so the answer stays short.</p>
     */
    private List<String> compilerLibraryVersions() {
        List<String> interesting = List.of("jetty", "logback", "jackson", "javapoet", "kotlin-stdlib");
        List<String> findings = new ArrayList<>();
        for (List<SourceRoot> group : sourceGroups()) {
            SourceRoot root = group.get(0);
            String classpath = classpathByRoot.get(root.output());
            if (classpath == null) {
                continue;
            }
            List<String> versions = new ArrayList<>();
            for (String part : classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                String name = Path.of(part).getFileName() == null ? part : Path.of(part).getFileName().toString();
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                for (String library : interesting) {
                    if (lower.startsWith(library + "-") || lower.equals(library + ".jar")) {
                        versions.add(name);
                        break;
                    }
                }
            }
            if (!versions.isEmpty()) {
                findings.add((root.test() ? "TEST " : "MAIN ") + root.module().getName() + ": "
                        + String.join(", ", versions));
            }
        }
        return findings;
    }

    private List<String> multipleVersions() {
        if (projectRoot == null) {
            return List.of();
        }
        List<String> findings = new ArrayList<>();
        java.util.Set<Path> seen = new java.util.LinkedHashSet<>();
        for (List<SourceRoot> group : sourceGroups()) {
            Module module = group.get(0).module();
            Path moduleDir = moduleDirectory(module);
            if (moduleDir == null || !seen.add(moduleDir)) {
                continue;
            }
            // The module's own classpath, not the union: a duplicate in another module's list is its problem, and
            // reporting it against this module would send the reader to the wrong pom.
            String classpath = classpathByRoot.get(group.get(0).output());
            List<String> entries = classpath == null
                    ? new ArrayList<>(unionClasspath)
                    : List.of(classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)));
            Map<String, java.util.Set<String>> versions = new LinkedHashMap<>();
            for (String entry : entries) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                Path jar = Path.of(entry);
                Path versionDir = jar.getParent();
                Path artifactDir = versionDir == null ? null : versionDir.getParent();
                if (artifactDir == null || versionDir == null) {
                    continue;
                }
                versions.computeIfAbsent(artifactDir.getFileName().toString(), ignored -> new LinkedHashSet<>())
                        .add(versionDir.getFileName().toString());
            }
            for (Map.Entry<String, java.util.Set<String>> entry : versions.entrySet()) {
                if (entry.getValue().size() > 1) {
                    findings.add(module.getName() + ": " + entry.getKey() + " " + entry.getValue()
                            + " (this module's classpath holds two versions; align them)");
                }
            }
        }
        return findings;
    }

    /**
     * For every type a diagnostic names, the jar on the compiler classpath that really declares it.
     *
     * <p>"method X is undefined for the type Y" says nothing until it says which jar Y came from. When Y is from a
     * version the source predates, the source and the pom disagree — and that is an edit, not a compiler fault. When
     * the jar is the one the pom names, the API really is gone and the source must change.</p>
     */
    private List<String> declaringJars() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern named = java.util.regex.Pattern.compile(
                "for the type ([A-Z][\\w$]*)|The type ([A-Z][\\w$]*) is ambiguous"
                        + "|([A-Z][\\w$]*) cannot be resolved");
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            java.util.regex.Matcher matcher = named.matcher(diagnostic.message());
            while (matcher.find() && names.size() < 8) {
                for (int group = 1; group <= 3; group++) {
                    if (matcher.group(group) != null) {
                        names.add(matcher.group(group));
                        break;
                    }
                }
            }
        }
        List<String> findings = new ArrayList<>();
        for (String name : names) {
            for (String entry : unionClasspath) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entryName = entries.nextElement().getName();
                        if (entryName.endsWith("/" + name + ".class")) {
                            findings.add(name + "  <-  " + entryName.replace('/', '.').replaceAll("\\.class$", "")
                                    + "  in  " + Path.of(entry).getFileName());
                            break;
                        }
                    }
                } catch (IOException unreadable) {
                    // A jar that cannot be opened contributes nothing.
                }
            }
        }
        return findings;
    }

    /**
     * Whether the failed files' class files exist and whether they are older than their sources.
     *
     * <p>This is the fact that explains "Maven builds but the plugin fails" without any guessing: if the class file is
     * missing, Maven's previous build never wrote it and the next one compiles the source; if it is present and newer
     * than the source, some tool compiled it and an incremental build can skip the source that the plugin evaluates.</p>
     */
    private List<String> outputFreshness() {
        List<String> findings = new ArrayList<>();
        List<Path> failed = new ArrayList<>(failedFiles);
        failed.sort(java.util.Comparator.naturalOrder());
        int shown = 0;
        for (Path source : failed) {
            if (shown++ >= 10) {
                findings.add("… " + (failed.size() - 10) + " more failed file(s)");
                break;
            }
            SourceRoot root = rootFor(source);
            if (root == null || root.output() == null) {
                continue;
            }
            String base = source.getFileName().toString().replaceAll("\\.java$", "") + ".class";
            Path match = null;
            try (Stream<Path> stream = Files.walk(root.output())) {
                match = stream.filter(path -> path.getFileName().toString().equals(base)).findFirst().orElse(null);
            } catch (IOException unreadable) {
                // A missing output is itself "missing".
            }
            if (match == null) {
                findings.add(source.getFileName() + "  ->  no class file in " + root.output().getFileName());
            } else {
                try {
                    long sourceTime = Files.getLastModifiedTime(source).toMillis();
                    long classTime = Files.getLastModifiedTime(match).toMillis();
                    findings.add(source.getFileName() + "  ->  " + (classTime >= sourceTime ? "class newer" : "class OLDER")
                            + " than source (" + match.getFileName() + ")");
                } catch (IOException unreadable) {
                    findings.add(source.getFileName() + "  ->  class timestamp unreadable");
                }
            }
        }
        return findings;
    }

    private List<String> duplicateClasses() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher ambiguous = java.util.regex.Pattern
                .compile("The type (\\w+) is ambiguous")
                .matcher("");
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            ambiguous.reset(diagnostic.message());
            while (ambiguous.find() && names.size() < 5) {
                names.add(ambiguous.group(1));
            }
        }
        if (names.isEmpty()) {
            return List.of();
        }
        List<String> findings = new ArrayList<>();
        for (String name : names) {
            List<String> providers = new ArrayList<>();
            for (String entry : unionClasspath) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entryName = entries.nextElement().getName();
                        if (entryName.endsWith("/" + name + ".class")) {
                            providers.add(entryName.replace('/', '.').replaceAll("\\.class$", "")
                                    + "  in  " + Path.of(entry).getFileName());
                        }
                    }
                } catch (IOException unreadable) {
                    // A jar that cannot be opened contributes nothing.
                }
            }
            if (providers.size() > 1) {
                findings.add(name + " -> " + String.join(" | ", providers));
            }
        }
        return findings;
    }

    private static void appendSamples(List<String> report, List<String> paths, String why) {
        if (paths.isEmpty()) {
            return;
        }
        report.add("  " + paths.size() + " " + why);
        int limit = Math.min(10, paths.size());
        for (int index = 0; index < limit; index++) {
            report.add("    " + paths.get(index));
        }
        if (paths.size() > limit) {
            report.add("    ... " + (paths.size() - limit) + " more");
        }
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
            stopWatch();
            startWatch();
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
        if (!watchPaused.compareAndSet(false, true)) {
            log("Watch is already paused; nothing to stop");
            return;
        }
        pausedSkipLogged.set(false);
        log("Watch paused at batch marker " + lastAppliedBatch
                + ": fs-meta changes will not trigger a compile until Start Watch"
                + (worker == null ? "" : "; a compile that is already running finishes first"));
        submitToWorker(() -> {
            FsMetaDaemonWatch current = watch;
            if (current != null) {
                log("Stopped fs-meta subscription; it had read up to batch " + current.lastAppliedBatch());
            }
            stopWatch();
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
        boolean wasPaused = watchPaused.compareAndSet(true, false);
        if (wasPaused) {
            pausedSkipLogged.set(false);
            log("Watch resumed: replaying fs-meta from batch marker " + lastAppliedBatch);
        } else {
            log("Watch is not paused; re-subscribing from batch marker " + lastAppliedBatch);
        }
        if (!started.get()) {
            start();
        }
        submitToWorker(() -> {
            if (!started.get()) {
                return;
            }
            long marker = lastAppliedBatch;
            startWatch();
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
        return watchPaused.get();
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
        if (!started.get()) {
            return "stopped";
        }
        if (watchPaused.get()) {
            return "paused";
        }
        FsMetaDaemonWatch current = watch;
        if (current == null) {
            return "not-attached";
        }
        return current.isRunning() ? "watching" : "disconnected";
    }

    /** The last fs-meta batch a compile was applied for, or {@code -1} before the first one. */
    public long appliedBatch() {
        return lastAppliedBatch;
    }

    /** The daemon root the last subscription used, or {@code null}. */
    public Path daemonRootPath() {
        return daemonRoot;
    }

    /** The fs-meta socket the last subscription used, or {@code null}. */
    public Path daemonSocketPath() {
        return daemonSocket;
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
        sourceSignature = signature(next) + "|" + classpathSignature;
        seedHashesForNewRoots(next, oldPaths);
        compileFromHashes("source roots refreshed");
        if (failedFiles.isEmpty()) {
            saveMarker(daemonSocket == null ? -1 : queryHead(daemonSocket));
        }
        stopWatch();
        startWatch();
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

    private void stopWatch() {
        synchronized (watchLock) {
            FsMetaDaemonWatch current = watch;
            watch = null;
            Path root = daemonRoot;
            if (root != null) {
                ACTIVE.remove(root, this);
            }
            if (current != null) {
                current.stop();
            }
        }
    }

    /** The running subscription for a daemon root, or {@code null} when this project is not subscribed. */
    public static IncrementalBuildService activeFor(Path daemonRoot) {
        IncrementalBuildService service = ACTIVE.get(daemonRoot);
        return service != null && service.isSubscribed() ? service : null;
    }

    /** Whether a live subscription exists right now. */
    public boolean isSubscribed() {
        FsMetaDaemonWatch current = watch;
        return current != null && current.isRunning();
    }

    /** Joins this project's batch stream instead of opening a second socket to the same daemon. */
    public void addBatchConsumer(java.util.function.Consumer<WatchBatch> consumer) {
        batchConsumers.add(consumer);
    }

    public void removeBatchConsumer(java.util.function.Consumer<WatchBatch> consumer) {
        batchConsumers.remove(consumer);
    }

    private void stop() {
        synchronized (lifecycle) {
            if (!started.compareAndSet(true, false)) {
                return;
            }
            log("Stopping incremental build");
            toolSocket.stop();
            // A pause is a property of the running loop: re-enabling the project setting must watch again.
            watchPaused.set(false);
            pausedSkipLogged.set(false);
            stopWatch();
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
            batchState = new BatchStateStore(projectRoot);
            diagnosticState = new DiagnosticStateStore(projectRoot);
            hashStore = new CompiledHashStore(projectRoot);
            CompiledHashStore.State hashes = hashStore.load();
            compiledHashes = new LinkedHashMap<>(hashes.hashes());
            ownClassHashes.putAll(storedClassHashes());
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

            FsMetaDaemonDiscovery.Attach discovered = discover();
            FsMetaDaemonDiscovery.Attach attach =
                    discovered != null && discovered.attached() ? discovered : null;
            long head = -1;
            if (attach != null) {
                daemonRoot = attach.location().root();
                daemonSocket = attach.location().socket();
                head = queryHead(attach.location().socket());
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
                    saveMarker(head);
                }
                startWatch(attach, head >= 0 ? head : FsMetaClient.LATEST);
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

    private FsMetaDaemonDiscovery.Attach discover() {
        try {
            FsMetaDaemonDiscovery.Attach attach = FsMetaDaemonDiscovery.discoverAncestor(projectRoot);
            if (attach == null || !attach.attached()) {
                logFsMetaSetup(attach);
            }
            return attach;
        } catch (RuntimeException failed) {
            LOG.error("Cannot find the fs-meta daemon", failed);
            logFsMetaSetup(null, "daemon discovery failed: " + failed);
            return null;
        }
    }

    /**
     * Prints the exact commands needed when no daemon serves this project. The discovery problem distinguishes a
     * missing daemon from a daemon that is running but has no record for this root.
     */
    private void logFsMetaSetup(FsMetaDaemonDiscovery.Attach attach) {
        logFsMetaSetup(attach, attach == null ? "" : attach.problem());
    }

    private void logFsMetaSetup(FsMetaDaemonDiscovery.Attach attach, String problem) {
        String detail = problem == null || problem.isBlank()
                ? "no daemon serves this project" : problem;
        if (!fsMetaSetupNotified.compareAndSet(false, true)) {
            log("fs-meta still not attached: " + detail);
            return;
        }
        log("fs-meta is not attached: " + detail);
        log("Command 1 (start the daemon): fsmeta daemon start");
        boolean rootMissing = attach == null
                || problem == null
                || problem.contains("no fsmeta root list")
                || problem.contains("has no record for");
        if (rootMissing) {
            log("Command 2 (add this project root if it is not tracked): fsmeta root add \""
                    + projectRoot + "\" --mode always --idle 0 --tick 25");
        } else {
            log("Command 2 (root is already registered; no root add needed): "
                    + "the daemon is not running, or its socket is stale");
        }
        log("Then click Reconnect fs-meta. The hash-based compile still runs without a watcher.");
        notify("fs-meta is not serving this project. Run `fsmeta daemon start`."
                + (rootMissing
                        ? " If the root is not tracked, run `fsmeta root add \"" + projectRoot
                                + "\" --mode always --idle 0 --tick 25`."
                        : " This root is already registered; the daemon/socket is not live.")
                + " Then click Reconnect fs-meta.", NotificationType.WARNING);
    }

    private long queryHead(Path socket) {
        try (FsMetaClient client = FsMetaClient.connect(socket, FsMetaClient.LATEST)) {
            return client.serverGeneration();
        } catch (Exception failed) {
            log("Could not read fs-meta head: " + failed);
            return -1;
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

    /** A marker is only trusted when the compiler outputs have not been cleaned away. */

    private void saveMarker(long batch) {
        if (batch < 0 || batchState == null || daemonRoot == null) {
            return;
        }
        try {
            batchState.save(batch, daemonRoot.toString(), sourceSignature);
            lastAppliedBatch = batch;
            log("Saved fs-meta batch marker " + batch + " -> " + batchState.file());
        } catch (IOException failed) {
            LOG.warn("Cannot save fs-meta batch marker " + batchState.file(), failed);
            log("Cannot save fs-meta batch marker: " + failed);
        }
    }

    /**
     * Compares current source hashes with the last successfully compiled set. This is the automatic
     * compile path; it deliberately never calls {@link #compileAll()}.
     */
    /**
     * Compiles a root's files in bounded batches, retrying only the failed files until a pass makes no progress.
     * The cap bounds ECJ's AST/codegen peak; the retry handles a dependency that sat in a later batch. It is not
     * a claim that the IDE cannot OOM for another reason (classpath index, IDE heap settings).
     */
    private boolean compileRoot(EcjIncrementalCompiler compiler, Set<Path> files, boolean writeIdentical) {
        // One batch per module output. A measured 3,041-file module (main + generated roots) compiled in
        // 11-13s with a peak under 512 MB; splitting it only adds compiler setup and breaks mutual
        // main/generated references across batches.
        return compiler.compile(files, writeIdentical);
    }

    private Tally compileFromHashes(String reason) {
        if (outputsChangedExternally()) {
            // Maven (or anything else) rewrote the class files; a source-hash pass would skip them all.
            log("Rebuilding everything because the class outputs changed outside the plugin");
            return compileAll();
        }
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
        Tally tally = compileChanged(changed, deleted);
        // A failed pass still wrote classes, and the store must describe the bytes on disk. Skipping the save left
        // the next Diagnose reporting "hash differs from the store while the output stamp still matches" for classes
        // this compiler had itself written — a false alarm about our own output.
        rememberOutputStamps();
        // Keep the Problems view in step with every pass, not only with a requested rebuild.
        reportProjectViewProblems();
        return tally;
    }

    /** Repairs class files another compiler overwrote, for the sources a batch flagged as drifted. */
    private void repairDriftedClasses(Set<Path> owners) {
        if (owners.isEmpty()) {
            return;
        }
        log("Class drift detected (" + owners.size()
                + " source file(s) whose output another compiler replaced); restoring this compiler's bytes");
        Tally tally = compileChanged(new LinkedHashSet<>(owners), Set.of());
        publishStageOutputs(tally);
        log("Class drift repaired: " + tally.changedOutputs + " class file(s) rewritten");
    }

    /**
     * Whether the class file a source produces no longer has the bytes this compiler wrote.
     *
     * <p>A source whose content did not change is normally skipped. Another compiler's output is never reported by
     * fs-meta (the watch covers source roots only), so a timestamp-only touch of such a source is the visible
     * signal: the content hash still matches, and this check asks whether the class file still does.</p>
     */
    private boolean classOutputDrifted(Path source, Map<String, String> classHashes) {
        SourceRoot root = rootFor(source);
        if (root == null) {
            return false;
        }
        String relative = root.root().toAbsolutePath().normalize()
                .relativize(source.toAbsolutePath().normalize()).toString().replace('\\', '/');
        if (!relative.endsWith(".java")) {
            return false;
        }
        String typeName = relative.substring(0, relative.length() - ".java".length());
        Path classFile = root.output().toAbsolutePath().normalize().resolve(typeName + ".class");
        if (!Files.isRegularFile(classFile)) {
            return false;
        }
        String expected = classHashes.get(classFile.toString());
        if (expected == null) {
            return false;
        }
        try {
            return !expected.equals(CompiledHashStore.hash(classFile));
        } catch (IOException unreadable) {
            return false;
        }
    }
    /** Whether a root's output directory holds too few class files for the sources it owns. */
    private boolean outputIncomplete(SourceRoot root) {
        long sources = javaFiles(root.root()).size();
        if (sources < 20) {
            return false;
        }
        long classes = classFileCount(root.output());
        return classes * 2 < sources;
    }

    /** Number of class files under a directory; a missing directory is zero. */
    private long classFileCount(Path output) {
        if (output == null || !Files.isDirectory(output)) {
            return 0;
        }
        try (Stream<Path> stream = Files.walk(output)) {
            return stream.filter(path -> path.toString().endsWith(".class")).count();
        } catch (IOException unreadable) {
            return 0;
        }
    }

    private Tally compileChanged(Set<Path> changed, Set<Path> deleted) {
        buildRunning.set(true);
        try {
            Tally tally = compileChangedInternal(changed, deleted);
            lastBuildOk = tally.ok;
            // The same guarantee the full pass gives: every failed file ends the pass with a diagnostic, and it runs
            // here, after every group (and retry) has published, so no replaceRoot can wipe it again.
            ensureDiagnosticsForFailures();
            reportProjectViewProblems();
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
    private final java.util.Set<Path> lastCompiledFiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Triage of the most recent failed pass, so Diagnose can state the verdict without recompiling. */
    private volatile DiagnosticTriage.Result lastTriage;

    private Tally compileChangedInternal(Set<Path> changed, Set<Path> deleted) {
        lastCompiledFiles.clear();
        passErrors.clear();
        projectTypeCache = null;
        refreshCompilersIfPomsChanged();
        ensureCompilersMatchRoots();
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
            if (files != null && !files.isEmpty() && outputIncomplete(root)) {
                Set<Path> all = new LinkedHashSet<>(javaFiles(root.root()));
                if (!all.isEmpty() && all.size() > files.size()) {
                    log("Outputs incomplete [" + root.module().getName() + "]: " + files.size() + " changed file(s) "
                            + "but " + classFileCount(root.output()) + " class file(s) for " + all.size()
                            + " source(s); compiling the whole root");
                    files = all;
                }
            }
            if (files == null || files.isEmpty()) {
                continue;
            }
            if (compiler == null) {
                compiler = compilerForMissingRoot(root);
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
            boolean rootOk = compileRoot(compiler, files, forceWriteAll);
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
            publish(root, compiler);
            log("Outputs [" + root.module().getName() + "] " + compiler.lastWriteStats().summary()
                    + " (" + compiler.lastWriteStats().classes() + " class file(s))");
        }
        // A changed declaration invalidates the sources that use it, and they are not in `changed` because their own
        // bytes did not move. Removing an interface from a larger interface is the measured case: the edited file
        // compiled fine and every unchanged user kept a class that still saw the removed methods, so no error
        // appeared. Recompile the users of the changed types now and let their errors surface.
        Set<String> apiChanged = new LinkedHashSet<>();
        for (Map.Entry<Path, String> entry : apiBefore.entrySet()) {
            SourceRoot root = rootFor(entry.getKey());
            if (root == null) {
                continue;
            }
            String after = apiSignature(primaryClassPath(root, entry.getKey()));
            if (after != null && !after.equals(entry.getValue())) {
                apiChanged.addAll(declaredTypeNames(entry.getKey()));
            }
        }
        // A deleted source removes a type entirely: every mention of it is stale, and the compile reports it.
        for (Path file : deleted) {
            apiChanged.addAll(declaredTypeNames(file));
        }
        if (!apiChanged.isEmpty()) {
            Map<SourceRoot, Set<Path>> dependents = dependentsOf(apiChanged, lastCompiledFiles);
            for (Map.Entry<SourceRoot, Set<Path>> entry : dependents.entrySet()) {
                SourceRoot root = entry.getKey();
                Set<Path> files = entry.getValue();
                EcjIncrementalCompiler compiler = compilers.get(root.root());
                if (compiler == null) {
                    continue;
                }
                log("API change [" + root.module().getName() + "] recompiling " + files.size()
                        + " dependent file(s) referencing " + apiChanged);
                lastCompiledFiles.addAll(files);
                boolean dependentsOk = compileRoot(compiler, files, forceWriteAll);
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
                publish(root, compiler);
            }
        }
        saveHashes();
        refreshHighlighting();
        tally.ok = success;
        lastCompileErrors = bounded(passErrors);
        log("Incremental compile: " + tally.summary());
        rememberPass("hash-driven compile", tally);
        return tally;
    }

    private Map<Path, String> hashSources(List<SourceRoot> roots) {
        Map<Path, String> hashes = new LinkedHashMap<>();
        for (SourceRoot root : roots) {
            for (Path file : javaFiles(root.root())) {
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

    private void saveHashes() {
        if (hashStore == null) {
            return;
        }
        try {
            hashStore.save(sourceSignature, Map.copyOf(compiledHashes));
        } catch (IOException failed) {
            LOG.warn("Cannot save compiled-hash state " + hashStore.file(), failed);
            log("Cannot save compiled-hash state: " + failed);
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
     * Unchanged sources that name one of {@code typeNames}, grouped by source root and excluding files this pass
     * already compiled. A word-boundary match on the simple name is deliberately generous: a false positive costs one
     * file recompile, while a miss leaves an error invisible.
     */
    private Map<SourceRoot, Set<Path>> dependentsOf(Set<String> typeNames, Set<Path> alreadyCompiled) {
        List<Pattern> mentions = new ArrayList<>();
        for (String name : typeNames) {
            mentions.add(Pattern.compile("\\b" + Pattern.quote(name) + "\\b"));
        }
        Map<SourceRoot, Set<Path>> dependents = new LinkedHashMap<>();
        for (SourceRoot root : sourceRoots) {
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
    private static Path moduleDirectory(Module module) {
        VirtualFile[] roots = ModuleRootManager.getInstance(module).getContentRoots();
        if (roots.length == 0) {
            return null;
        }
        return Path.of(roots[0].getPath()).toAbsolutePath().normalize();
    }

    private List<SourceRoot> collectSourceRoots() {
        List<SourceRoot> roots = new ArrayList<>();
        for (Module module : modulesInDependencyOrder()) {
            List<SourceRoot> moduleRoots = new ArrayList<>();
            for (ContentEntry entry : ModuleRootManager.getInstance(module).getContentEntries()) {
                for (SourceFolder folder : entry.getSourceFolders()) {
                    VirtualFile root = folder.getFile();
                    if (root == null || !root.isDirectory()) {
                        continue;
                    }
                    boolean test = folder.isTestSource();
                    Path output = outputFor(module, test);
                    if (output == null) {
                        continue;
                    }
                    SourceRoot source = new SourceRoot(module, Path.of(root.getPath()).toAbsolutePath().normalize(),
                            output, test);
                    moduleRoots.add(source);
                    log("Source root [" + module.getName() + "] " + source.root()
                            + (test ? " (test)" : "") + " -> " + output);
                }
            }
            addGeneratedSourceRoots(module, moduleRoots);
            moduleRoots.sort(Comparator.comparing(SourceRoot::test));
            roots.addAll(moduleRoots);
        }
        return List.copyOf(roots);
    }

    /**
     * Adds the directories Maven's annotation processors write sources into.
     *
     * <p>{@code target/generated-sources/annotations} (and any sibling a processor uses) is a real source root for the
     * Maven build, but not usually an IntelliJ source folder. A class that refers to a generated type — a Dagger
     * component, a builder, a generated field — therefore failed here with "cannot be resolved" while Maven compiled
     * it fine, because the generated source was never part of the compile.</p>
     *
     * <p>Only directories that already exist under the module's content roots are added, so nothing is invented
     * before a processor has run; a generated source root discovered by the IDE is skipped by path.</p>
     */
    private void addGeneratedSourceRoots(Module module, List<SourceRoot> moduleRoots) {
        Path output = outputFor(module, false);
        if (output == null) {
            return;
        }
        Set<Path> known = new LinkedHashSet<>();
        for (SourceRoot root : moduleRoots) {
            known.add(root.root());
        }
        for (VirtualFile contentRoot : ModuleRootManager.getInstance(module).getContentRoots()) {
            Path base = Path.of(contentRoot.getPath()).toAbsolutePath().normalize();
            Path generated = base.resolve("target").resolve("generated-sources");
            if (!Files.isDirectory(generated)) {
                continue;
            }
            try (Stream<Path> children = Files.list(generated)) {
                for (Path child : children.toList()) {
                    if (!Files.isDirectory(child)) {
                        continue;
                    }
                    Path root = child.toAbsolutePath().normalize();
                    if (!known.add(root)) {
                        continue;
                    }
                    moduleRoots.add(new SourceRoot(module, root, output, false));
                    log("Generated source root [" + module.getName() + "] " + root + " -> " + output);
                }
            } catch (IOException ignored) {
                // An unreadable generated-sources directory contributes nothing.
            }
        }
    }

    /**
     * Topological module order: a dependency is visited before the module that needs its output. This is
     * what makes an initial multi-module compile work when IntelliJ has no previous class output.
     */
    private List<Module> modulesInDependencyOrder() {
        List<Module> ordered = new ArrayList<>();
        Map<Module, Boolean> visiting = new HashMap<>();
        for (Module module : ModuleManager.getInstance(project).getModules()) {
            visit(module, visiting, ordered);
        }
        return ordered;
    }

    private void visit(Module module, Map<Module, Boolean> visiting, List<Module> ordered) {
        Boolean state = visiting.get(module);
        if (state != null) {
            return; // already ordered, or a cycle; a cycle cannot improve on one pass
        }
        visiting.put(module, Boolean.TRUE);
        for (Module dependency : ModuleRootManager.getInstance(module).getDependencies()) {
            visit(dependency, visiting, ordered);
        }
        ordered.add(module);
    }

    /**
     * A module's compiler output, read from the IntelliJ module model instead of from the file system.
     *
     * <p>{@link CompilerModuleExtension#getCompilerOutputPath()} answers with a {@link VirtualFile}, and the
     * platform resolves one only for a directory that already exists — {@code VirtualFileUrls.getVirtualFile(url)}
     * returns {@code null} when the output directory is missing. Right after a clean, or on the first project open
     * before anything has been built, every configured output directory is missing, so that getter answers
     * {@code null} for a module whose output is configured perfectly well. Treating that as "no output" is what
     * made this plugin compile a second class tree into {@code <project>/out/test/<module>} while IntelliJ and
     * Maven used the configured output. The URL getters are part of the model: they answer where IntelliJ would
     * write — inherited output included — whether or not the directory exists yet. The directory is created here,
     * so a first compile after a clean has somewhere to go instead of the caller inventing a location.</p>
     *
     * @return the module's output directory, or {@code null} when nothing is configured and the root must be
     *         skipped rather than written to a made-up directory
     */
    private Path outputFor(Module module, boolean test) {
        CompilerModuleExtension extension = CompilerModuleExtension.getInstance(module);
        String url = extension == null ? null
                : test ? extension.getCompilerOutputUrlForTests() : extension.getCompilerOutputUrl();
        if (url == null || url.isBlank()) {
            warnMissingCompilerOutput(module);
            return null;
        }
        String expanded = PathMacroManager.getInstance(module).expandPath(url);
        Path output = Path.of(VfsUtilCore.urlToPath(expanded)).toAbsolutePath().normalize();
        try {
            Files.createDirectories(output);
        } catch (IOException failed) {
            log("Cannot create compiler output " + output + " for module [" + module.getName() + "]: " + failed);
            warnMissingCompilerOutput(module);
            return null;
        }
        missingOutputModules.remove(module.getName());
        return output;
    }

    /** One warning per module: a roots refresh re-collects the same roots and must not repeat it. */
    private void warnMissingCompilerOutput(Module module) {
        if (!missingOutputModules.add(module.getName())) {
            return;
        }
        String message = "Module [" + module.getName() + "] has no usable compiler output (none configured, or "
                + "the directory cannot be created), so this plugin skips its Java sources. Set Project "
                + "Structure | Modules | " + module.getName() + " | Compiler output, then Refresh Roots.";
        log(message);
        notify(message, NotificationType.WARNING);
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
    private Path cacheDir() {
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
            logClasspathSummary(module, moduleClasspath);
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
        writeClasspathDump(extra);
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
        boolean indexed = false;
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
                    for (String jar : testScopedJars()) {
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
                    // also carries the reactor outputs, which are not dependencies of this module.
                    int coordinates = ClasspathLock.writeWithHashes(moduleDirectory,
                            new ArrayList<>(classpathFor(first.module())));
                    log("Classpath lock [" + first.module().getName() + "]: " + coordinates
                            + " coordinate(s) in " + ClasspathLock.file(moduleDirectory));
                } catch (IOException failed) {
                    log("Classpath lock not written for " + first.module().getName() + ": "
                            + failed.getMessage());
                }
            }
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
                    sourceRoots, first.output(), rootClasspath, groupShared);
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
                    ownClassHashes.put(classFile.toString(), CompiledHashStore.hash(bytes));
                } catch (RuntimeException unreadable) {
                    // A class whose identity cannot be recorded is simply not part of the verified set.
                }
            });
        }
        classpathByRoot = Map.copyOf(groupClasspaths);
        return Map.copyOf(created);
    }

    /** Source folders that share one module compiler output, in source-root order. */
    private List<List<SourceRoot>> sourceGroups() {
        Map<String, List<SourceRoot>> groups = new LinkedHashMap<>();
        for (SourceRoot root : sourceRoots) {
            String key = root.module().getName() + "|" + root.output();
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(root);
        }
        return List.copyOf(groups.values());
    }

    /**
     * The JUnit 5 jars of the local Maven repository, for a test root.
     *
     * <p>This IDE model reports a module's production dependencies only — the union classpath contains JUnit 4 and
     * no {@code junit-jupiter} — so a test root cannot resolve {@code Test} and every test file fails. The test-scope
     * artifacts are therefore read from {@code ~/.m2}, newest version per artifact: api, engine, params, platform and
     * the two small API dependencies they need.</p>
     */
    private List<String> testScopedJars() {
        if (cachedTestJars != null) {
            return cachedTestJars;
        }
        List<String> jars = new ArrayList<>();
        String home = System.getProperty("user.home", "");
        if (home.isEmpty()) {
            cachedTestJars = List.of();
            return cachedTestJars;
        }
        Path repository = Path.of(home, ".m2", "repository");
        for (String group : List.of("org/junit/jupiter", "org/junit/platform", "org/opentest4j", "org/apiguardian")) {
            Path groupPath = repository.resolve(group);
            if (!Files.isDirectory(groupPath)) {
                continue;
            }
            List<Path> artifacts;
            try (var walk = Files.walk(groupPath, 2)) {
                artifacts = walk.filter(Files::isDirectory).toList();
            } catch (IOException unreadable) {
                continue;
            }
            for (Path artifact : artifacts) {
                List<Path> versions;
                try (var walk = Files.list(artifact)) {
                    versions = new ArrayList<>(walk.filter(Files::isDirectory).toList());
                } catch (IOException unreadable) {
                    continue;
                }
                versions.sort(java.util.Comparator.comparing((Path version) -> version.getFileName().toString())
                        .reversed());
                for (Path version : versions) {
                    Path chosen = null;
                    try (var walk = Files.list(version)) {
                        for (Path candidate : walk.toList()) {
                            String name = candidate.getFileName().toString();
                            if (name.endsWith(".jar") && !name.contains("-sources") && !name.contains("-javadoc")) {
                                chosen = candidate;
                                break;
                            }
                        }
                    } catch (IOException unreadable) {
                        continue;
                    }
                    if (chosen != null) {
                        jars.add(chosen.toString());
                        break;
                    }
                }
            }
        }
        cachedTestJars = List.copyOf(jars);
        return cachedTestJars;
    }

    /** The JUnit 5 jars, resolved once per build. */
    private List<String> cachedTestJars;

    private Set<String> classpathFor(Module module) {
        Set<String> entries = new LinkedHashSet<>();
        OrderEnumerator.orderEntries(module).recursively().forEach(entry -> {
            for (VirtualFile file : entry.getFiles(OrderRootType.CLASSES)) {
                entries.add(physicalPath(file));
            }
            return true;
        });
        return entries;
    }

    /**
     * The directory that holds a source root's module POM: the nearest ancestor with a {@code pom.xml}, never
     * above the project root. That directory is where the module's classpath lock belongs.
     */
    private Path moduleDirectory(Path sourceRoot) {
        if (projectRoot == null) {
            return null;
        }
        Path directory = sourceRoot.toAbsolutePath().normalize();
        while (directory != null && directory.startsWith(projectRoot)) {
            if (Files.isRegularFile(directory.resolve("pom.xml"))) {
                return directory;
            }
            directory = directory.getParent();
        }
        return null;
    }

    /**
     * Writes the exact classpath this build hands ECJ, so a CLI bench can replay the same environment:
     * <pre>
     * bun scripts/compile-bench.js --source-root ... --classpath-file .../compile-classpath.txt
     * </pre>
     * It is a diagnostic aid, never build input, and a failure to write it is ignored.
     */
    private void writeClasspathDump(List<String> classpath) {
        if (projectRoot == null) {
            return;
        }
        try {
            Path dir = projectRoot.resolve(".jcodebuddy").resolve("cache").resolve("incremental-build");
            Files.createDirectories(dir);
            Files.write(dir.resolve("compile-classpath.txt"), classpath,
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException ignored) {
            // Diagnostic aid only: a missing dump must not affect a build.
        }
    }

    /**
     * IntelliJ represents a JAR root as {@code .../foo.jar!/}; the compiler and {@link java.io.File}
     * need the physical {@code .../foo.jar} path. Passing the virtual path made every Maven JAR look
     * missing and kept it out of the ECJ index.
     */
    private static String physicalPath(VirtualFile file) {
        String path = file.getPath();
        int jarRoot = path.indexOf("!/");
        return jarRoot >= 0 ? path.substring(0, jarRoot) : path;
    }

    /**
     * Default logging is deliberately compact: a per-module count only. The full entry list is available
     * on demand through the <b>Detailed Classpath</b> toolbar action.
     */
    private void logClasspathSummary(Module module, Set<String> entries) {
        Counts counts = classpathCounts(entries);
        log("Classpath [" + module.getName() + "]: entries=" + entries.size()
                + ", jars=" + counts.jars + ", dirs=" + counts.directories
                + ", missing=" + counts.missing);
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
                logDetailedClasspath(module, classpathFor(module));
            }
        });
    }

    private void logDetailedClasspath(Module module, Set<String> entries) {
        Counts counts = new Counts();
        log("Classpath [" + module.getName() + "] " + entries.size() + " entries:");
        for (String entry : entries) {
            log("  " + classpathKind(entry, counts) + " " + entry);
        }
        log("Classpath summary [" + module.getName() + "]: jars=" + counts.jars
                + ", dirs=" + counts.directories + ", missing=" + counts.missing);
    }

    private Counts classpathCounts(Set<String> entries) {
        Counts counts = new Counts();
        for (String entry : entries) {
            classpathKind(entry, counts);
        }
        return counts;
    }

    private static String classpathKind(String entry, Counts counts) {
        Path path;
        try {
            path = Path.of(entry);
        } catch (RuntimeException malformed) {
            counts.missing++;
            return "MISSING";
        }
        if (Files.isDirectory(path)) {
            counts.directories++;
            return "DIR";
        }
        if (Files.isRegularFile(path)) {
            counts.jars++;
            return "JAR";
        }
        counts.missing++;
        return "MISSING";
    }

    private static final class Counts {
        private int jars;
        private int directories;
        private int missing;
    }




    /**
     * The compiler's problems as diagnostics, positions included.
     *
     * <p>No text is parsed: ECJ reports a file, a line, a message and a severity for every problem it finds, and that
     * is what the annotator, the Problems view and List Failed all read.</p>
     */
    private static List<Diagnostic> toDiagnostics(List<hr.hrg.jcodebuddy.compile.CompileProblem> problems,
                                                 Path fallbackRoot) {
        List<Diagnostic> converted = new ArrayList<>(problems.size());
        for (hr.hrg.jcodebuddy.compile.CompileProblem problem : problems) {
            if (!problem.error()) {
                continue;
            }
            Path file = problem.file();
            if (!Files.isRegularFile(file)) {
                file = fallbackRoot;
            }
            converted.add(new Diagnostic(file, problem.line(), problem.column(), problem.message()));
        }
        return converted;
    }

    private void publishGroup(List<SourceRoot> group, EcjIncrementalCompiler compiler) {
        List<Diagnostic> parsed = compiler.lastProblems().isEmpty()
                ? List.of()
                : toDiagnostics(compiler.lastProblems(), group.get(0).root());
        int total = parsed.size();
        // A broken classpath can produce tens of thousands of diagnostics (measured: 55,967). Storing all of them
        // costs memory and a large save while the compiler is still working; the first thousand localise the
        // problem just as well. The count in the log stays the real total.
        if (total > 1000) {
            parsed = new ArrayList<>(parsed.subList(0, 1000));
        }
        for (SourceRoot root : group) {
            diagnostics.replaceRoot(root.root(), List.of());
        }
        diagnostics.replaceRoot(group.get(0).root(), parsed);
        saveDiagnostics();
        String modules = group.stream().map(root -> root.module().getName()).distinct()
                .collect(java.util.stream.Collectors.joining(", "));
        int warnings = (int) compiler.lastProblems().stream().filter(problem -> !problem.error()).count();
        if (parsed.isEmpty()) {
            log("Compile OK [" + modules + "] " + group.get(0).root()
                    + (warnings == 0 ? "" : " (" + warnings + " warning(s))"));
        } else {
            log("Compile FAILED [" + modules + "] " + total
                    + " diagnostic(s)" + (warnings == 0 ? "" : ", " + warnings + " warning(s)")
                    + "; first: " + parsed.getFirst().message());
        }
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
        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(roots, output, classpath);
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
     * Rebuilds the compilers and regenerates the lock when the reactor's POMs changed since it was written.
     * A dependency added to any POM in the multi-module tree changes one line of the companion, and the module
     * classpaths must be re-derived before the next compile.
     */
    private void refreshCompilersIfPomsChanged() {
        if (projectRoot == null || compilers.isEmpty()) {
            return;
        }
        for (List<SourceRoot> group : sourceGroups()) {
            Path directory = moduleDirectory(group.get(0).root());
            if (directory == null) {
                continue;
            }
            Path hashesFile = ClasspathLock.hashFile(directory);
            if (!Files.isRegularFile(hashesFile)) {
                continue;
            }
            String previous;
            try {
                previous = Files.readString(hashesFile, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                continue;
            }
            if (!ClasspathLock.pomHashes(directory).equals(previous)) {
                log("Module POM chain changed since its classpath lock was written: rebuilding compilers and locks");
                compilers = createCompilers(sourceRoots);
                return;
            }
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
        logCompilerMemory("before full compile");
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
        logCompilerMemory("after full compile");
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

    private void logCompilerMemory(String phase) {
        EcjIncrementalCompiler compiler = compilers.values().stream().findFirst().orElse(null);
        if (compiler == null) {
            return;
        }
        Runtime runtime = Runtime.getRuntime();
        log("Compiler memory " + phase + ": " + compiler.memoryStats().summary()
                + "; IDE heap used=" + ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024))
                + "MB/" + (runtime.maxMemory() / (1024 * 1024)) + "MB");
    }

    /**
     * Keeps the subscription alive: reports a reader that stopped, logs each reconnect, and restarts the watch.
     *
     * <p>The daemon can go away for reasons the caller did not choose — an upgrade, a restart, a root that sleeps and
     * wakes. The client's own reconnect covers a connection that drops while the process is up; this covers the reader
     * thread itself ending, which otherwise left the tool silently disconnected from the daemon's point of view.</p>
     */
    private void checkWatchHealth() {
        if (!started.get() || watchPaused.get()) {
            return;
        }
        FsMetaDaemonWatch current = watch;
        if (current == null) {
            scheduleWatchRetry();
            return;
        }
        long reconnects = current.reconnects();
        if (reconnects != seenReconnects) {
            log("fs-meta subscription reconnected (" + reconnects + " time(s) since start)");
            seenReconnects = reconnects;
        }
        if (!current.isRunning()) {
            String reason = current.lastError().isEmpty() ? "no error reported" : current.lastError();
            log("fs-meta subscription stopped (" + reason + "); resubscribing");
            ExecutorService currentWorker = worker;
            if (currentWorker != null) {
                // On the worker, under the same lock every other lifecycle change takes.
                currentWorker.submit(() -> {
                    synchronized (watchLock) {
                        if (watch == current) {
                            stopWatch();
                        }
                        if (!watchPaused.get() && started.get()) {
                            startWatchLocked();
                        }
                    }
                });
            }
            return;
        }
        // The reader can fall back to the head after a replay refusal; the marker must follow it, or the next restart
        // asks for a batch the daemon has already rotated away and the refusal repeats.
        long applied = current.lastAppliedBatch();
        if (applied > lastAppliedBatch) {
            lastAppliedBatch = applied;
            saveMarker(applied);
        }
    }

    private void startWatch() {
        synchronized (watchLock) {
            startWatchLocked();
        }
    }

    private void startWatchLocked() {
        FsMetaDaemonWatch existing = watch;
        if (existing != null && existing.isRunning()) {
            // A duplicate start would open a second socket that nothing closes; one subscription per project.
            log("fs-meta is already subscribed; ignoring a duplicate start");
            return;
        }
        if (watchPaused.get()) {
            log("Watch is paused; fs-meta is not subscribed. Press Start Watch to resume");
            return;
        }
        FsMetaDaemonDiscovery.Attach attach = discover();
        if (attach == null || !attach.attached()) {
            scheduleWatchRetry();
            return;
        }
        startWatch(attach, lastAppliedBatch >= 0 ? lastAppliedBatch : FsMetaClient.LATEST);
    }

    private void startWatch(FsMetaDaemonDiscovery.Attach attach, long fromBatch) {
        synchronized (watchLock) {
            startWatchAttached(attach, fromBatch);
        }
    }

    private void startWatchAttached(FsMetaDaemonDiscovery.Attach attach, long fromBatch) {
        stopWatch();
        if (watchPaused.get()) {
            // Stop Watch must also survive a subscription attempt that a startup, a roots refresh or an
            // automatic retry happens to make after the user paused.
            log("Watch is paused; fs-meta is not subscribed. Press Start Watch to resume");
            return;
        }
        if (!started.get() || attach == null || !attach.attached()) {
            return;
        }
        daemonRoot = attach.location().root();
        daemonSocket = attach.location().socket();
        PathFilter filter = filterFor(daemonRoot);
        log("fs-meta daemon root: " + daemonRoot);
        log("fs-meta socket: " + attach.location().socket());
        log("fs-meta filter: " + filter);
        log("Subscribing to fs-meta from batch " + fromBatch);
        // The reader reports a batch on its own thread, and it keeps reading ahead while the worker compiles.
        // This holder lets the listener read the generation of the subscription it belongs to, even when the
        // service has already replaced the field with a newer one.
        FsMetaDaemonWatch[] reader = new FsMetaDaemonWatch[1];
        watch = new FsMetaDaemonWatch(filter, attach.location().socket(), fromBatch, batch -> {
            for (java.util.function.Consumer<WatchBatch> consumer : batchConsumers) {
                try {
                    consumer.accept(batch);
                } catch (RuntimeException failed) {
                    log("A batch consumer failed: " + failed);
                }
            }
            FsMetaDaemonWatch subscription = reader[0];
            long generation = subscription == null ? -1 : subscription.lastAppliedBatch();
            ExecutorService current = worker;
            if (current != null) {
                current.submit(() -> applyBatch(batch, generation));
            }
        });
        reader[0] = watch;
        try {
            watch.start();
            seenReconnects = 0;
            watchFailureNotified.set(false);
            fsMetaSetupNotified.set(false);
            watchRetrySeconds.set(2);
            long subscribedAt = watch.lastAppliedBatch();
            if (daemonRoot != null) {
                ACTIVE.put(daemonRoot, this);
                // The platform's file watcher starts before the project; it hands its own socket over so the daemon
                // sees one client, not two.
                FsMetaVfsWatcher.adoptSharedSubscription(daemonRoot);
            }
            lastAppliedBatch = subscribedAt;
            saveMarker(subscribedAt);
            log("Subscribed to fs-meta at generation " + subscribedAt);
        } catch (IOException failed) {
            LOG.warn("Cannot start the fs-meta subscription; will rediscover and retry", failed);
            log("fs-meta subscription failed: " + failed + "; retrying in "
                    + watchRetrySeconds.get() + "s");
            FsMetaDaemonWatch failedWatch = watch;
            watch = null;
            if (failedWatch != null) {
                failedWatch.stop();
            }
            if (watchFailureNotified.compareAndSet(false, true)) {
                notify("Cannot start the fs-meta subscription: " + failed
                        + ". The plugin will keep retrying; use Reconnect fs-meta to force a rediscovery.",
                        NotificationType.WARNING);
            }
            scheduleWatchRetry();
        }
    }

    private void scheduleWatchRetry() {
        if (watchPaused.get() || !started.get() || !watchRetryPending.compareAndSet(false, true)) {
            return;
        }
        int delay = watchRetrySeconds.get();
        watchRetry.schedule(() -> {
            watchRetryPending.set(false);
            ExecutorService current = worker;
            if (watchPaused.get() || !started.get() || current == null) {
                return;
            }
            current.submit(() -> {
                if (watchPaused.get() || (watch != null && watch.isRunning())) {
                    return;
                }
                watchRetrySeconds.set(Math.min(30, Math.max(2, watchRetrySeconds.get() * 2)));
                startWatch();
            });
        }, delay, TimeUnit.SECONDS);
    }

    /**
     * Applies one delivered batch.
     *
     * @param generation the generation this batch carries, read on the reader thread; it is the only safe
     *                   batch marker, because the reader may already be ahead of this worker
     */
    private void applyBatch(WatchBatch batch, long generation) {
        if (!started.get()) {
            return;
        }
        if (watchPaused.get()) {
            // Stop Watch was pressed: a batch that was already queued is not compiled, because Maven may start
            // rewriting its files at any moment. The marker still names the last applied generation, so
            // Start Watch replays this one.
            if (pausedSkipLogged.compareAndSet(false, true)) {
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
        requestVfsRefresh(batch);
        Tally tally = apply(batch);
        if (tally.ok && failedFiles.isEmpty()) {
            saveMarker(generation);
        }
    }

    /**
     * Asks IntelliJ's own VFS to refresh the paths of a batch.
     *
     * <p>Granular by construction: the set is exactly this batch's changed and deleted paths, filtered to the
     * project, and the refresh is non-recursive — no source root, directory or project-wide refresh. One default
     * call refreshes each file in the set. With the native VFS watcher disabled
     * ({@code -Didea.filewatcher.disabled=true}) the plugin's {@link FsMetaVfsWatcher} is the only bridge, and it
     * reports through the file-watcher sink; this is the compiler-side safety net for the same batch, so a file
     * created by a generator or Maven, or a source root the VFS bridge did not register, appears in the editor
     * and the project view without a manual "Reload from Disk".</p>
     */
    private void requestVfsRefresh(WatchBatch batch) {
        if (!Boolean.getBoolean("idea.filewatcher.disabled") || daemonRoot == null || projectRoot == null) {
            return;
        }
        Set<File> files = new LinkedHashSet<>();
        for (String name : batch.changed()) {
            addForRefresh(files, name, false);
        }
        for (String name : batch.deleted()) {
            addForRefresh(files, name, true);
        }
        if (files.isEmpty()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            LocalFileSystem fileSystem = LocalFileSystem.getInstance();
            Set<File> refresh = new LinkedHashSet<>(files);
            for (File file : files) {
                // A new file is not a VFS child yet; refreshing only the file can leave the parent's children
                // list stale. The parent refresh is non-recursive and stays inside the project. Deleted paths
                // already contributed their parent above.
                if (fileSystem.findFileByNioFile(file.toPath()) == null) {
                    addParent(refresh, file);
                }
            }
            fileSystem.refreshIoFiles(refresh, true, false, null);
        });
    }

    /** Adds one daemon-relative batch path, when it belongs to this project, to the refresh set. */
    private void addForRefresh(Set<File> files, String name, boolean deleted) {
        Path path = daemonRoot.resolve(name).toAbsolutePath().normalize();
        if (!path.startsWith(projectRoot)) {
            return;
        }
        File file = path.toFile();
        files.add(file);
        if (deleted) {
            addParent(files, file);
        }
    }

    /** The file's parent, when it is still inside the project; a new/deleted child needs its parent refreshed. */
    private void addParent(Set<File> files, File file) {
        File parent = file.getParentFile();
        if (parent != null && parent.toPath().startsWith(projectRoot)) {
            files.add(parent);
        }
    }

    private PathFilter filterFor(Path daemonRoot) {
        List<String> includes = new ArrayList<>();
        List<Path> uncovered = new ArrayList<>();
        for (SourceRoot sourceRoot : sourceRoots) {
            if (!sourceRoot.root().startsWith(daemonRoot)) {
                // The compiler attaches one root (the project root). A source root outside it is not a second
                // subscription, so say what the watch cannot see instead of silently dropping it. Per-root
                // subscriptions are the alternative; see doc/architecture/fs-meta-roots.md.
                uncovered.add(sourceRoot.root());
                continue;
            }
            String relative = daemonRoot.relativize(sourceRoot.root()).toString().replace('\\', '/');
            includes.add(relative.isEmpty() ? "**" : relative + "/**");
        }
        if (!uncovered.isEmpty()) {
            log("fs-meta root " + daemonRoot + " does not cover source root(s) " + uncovered
                    + "; the watch cannot deliver their changes. Register one root for the project, or a root"
                    + " that contains every source root (per-module roots need one subscription each).");
        }
        if (includes.isEmpty()) {
            includes.add("**");
        }
        // `target/` is NOT excluded: several source roots live under it (target/generated-sources/annotations), and a
        // blanket target exclusion meant Maven-regenerated sources were never delivered — they only appeared after a
        // manual Rebuild All. Non-source output is filtered where it belongs: apply() ignores every file that is not
        // under a source root.
        // One stream per daemon root is shared with the VFS watcher, so it must carry resource changes as well; the
        // compiler ignores every path that is not under a source root.
        return PathFilter.of(List.of(), List.of("**/out/**", "**/.jcodebuddy/**"));
    }

    private Tally apply(WatchBatch batch) {
        log("Batch: changed=" + batch.changed() + " deleted=" + batch.deleted()
                + (batch.overflow() ? " overflow" : ""));
        if (batch.overflow()) {
            return compileFromHashes("fs-meta overflow");
        }
        Map<Path, Set<Path>> changedByRoot = new LinkedHashMap<>();
        // Class files another tool overwrote are repaired after this batch; see the drift check in the loop.
        Set<Path> drifted = new LinkedHashSet<>();
        Map<String, String> classHashes = storedClassHashes();
        Tally tally = new Tally();
        int ignoredUnchanged = 0;
        boolean clearedDiagnostics = false;
        // A replay after Stop Watch can carry a whole Maven run. Per-file "false positive" lines are useful
        // for a handful of edits and useless for thousands, so a large batch keeps only the count.
        boolean verboseFalsePositives = batch.changed().size() + batch.deleted().size() <= 50;
        for (String name : batch.changed()) {
            Path file = daemonRoot.resolve(name).toAbsolutePath().normalize();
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
                if (classOutputDrifted(file, classHashes)) {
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
            saveDiagnostics();
            refreshHighlighting();
        }
        int deletedJava = 0;
        for (String name : batch.deleted()) {
            Path file = daemonRoot.resolve(name).toAbsolutePath().normalize();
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
                log("Batch compile: " + tally.summary());
                rememberPass("fs-meta batch", tally);
            }
            return tally;
        }
        boolean success = true;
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
            log("Compiling [" + root.module().getName() + "] " + changed.size() + " changed file(s)");
            boolean rootOk = compileRoot(compiler, changed, forceWriteAll);
            tally.add(compiler.lastWriteStats());
            if (rootOk) {
                rememberHashes(changed);
                failedFiles.removeAll(changed);
                clearProjectViewProblems(changed);
            } else {
                failedFiles.addAll(errorFiles(compiler, changed, root.root()));
            }
            success &= rootOk;
            publish(root, compiler);
            log("Outputs [" + root.module().getName() + "] " + compiler.lastWriteStats().summary()
                    + " (" + compiler.lastWriteStats().classes() + " class file(s))");
        }
        saveHashes();
        logCompilerMemory("after batch compile");
        refreshHighlighting();
        tally.ok = success;
        log("Batch compile: " + tally.summary());
        rememberPass("fs-meta batch", tally);
        return tally;
    }

    /** The files named by ECJ diagnostics, not the whole batch that happened to contain them. */
    /**
     * The files a failed compile blames, each guaranteed a diagnostic.
     *
     * <p>Both ECJ formats are read. A failure whose message names no file keeps the compiled set as the fallback, and
     * every file in it receives the best message available, because a file recorded as failed with no diagnostic is
     * invisible in the Problems view and a placeholder in List Failed.</p>
     */
    private Set<Path> errorFiles(EcjIncrementalCompiler compiler, Set<Path> fallback, Path sourceRoot) {
        List<String> errors = compiler.lastErrors();
        Set<Path> files = new LinkedHashSet<>();
        for (Diagnostic diagnostic : toDiagnostics(compiler.lastProblems(), sourceRoot)) {
            Path file = diagnostic.file();
            if (Files.isRegularFile(file)) {
                files.add(file);
            }
        }
        if (files.isEmpty()) {
            files.addAll(fallback);
        }
        List<Diagnostic> missing = new ArrayList<>();
        for (Path file : files) {
            if (!diagnostics.forFile(file.toString()).isEmpty()) {
                continue;
            }
            missing.add(new Diagnostic(file, 0, 0, messageFor(file, errors, sourceRoot)));
        }
        if (!missing.isEmpty()) {
            diagnostics.addDiagnostics(missing);
        }
        return files;
    }

    /** The message for a file no diagnostic named: the first error that mentions it, else the first error. */
    private static String messageFor(Path file, List<String> errors, Path sourceRoot) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        for (String error : errors) {
            if (error.contains(name)) {
                return error.trim();
            }
        }
        for (String error : errors) {
            String trimmed = error.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "compile failed (no message reported)";
    }

    /**
     * Gives every failed file a diagnostic if the compiler's problems did not name it.
     *
     * <p>A unit can fail because of another unit (a generated class that calls a method the hand-written type lacks),
     * and ECJ then reports the problem against the file it read. The failed file still has to be visible, so it gets the
     * best message available: a problem that mentions it, else the first problem of the pass.</p>
     */
    private void ensureDiagnosticsForFailures() {
        if (failedFiles.isEmpty()) {
            return;
        }
        String fallbackMessage = null;
        for (List<Diagnostic> diagnosticsForFile : snapshotDiagnosticsByFile().values()) {
            for (Diagnostic diagnostic : diagnosticsForFile) {
                if (fallbackMessage == null && !diagnostic.message().isBlank()) {
                    fallbackMessage = diagnostic.message();
                }
            }
        }
        if (fallbackMessage == null && !lastCompileErrors.isEmpty()) {
            // A file ECJ never parsed (a path it refused before the batch) leaves no IProblem at all; its raw message
            // is the only explanation, and without it the Problems view shows a generic entry.
            fallbackMessage = lastCompileErrors.get(0);
        }
        List<Diagnostic> added = new ArrayList<>();
        for (Path failed : failedFiles) {
            if (!diagnostics.forFile(failed.toString()).isEmpty()) {
                continue;
            }
            String message = failureMessage(failed);
            if (message == null) {
                message = fallbackMessage == null ? "compile failed" : fallbackMessage;
            }
            added.add(new Diagnostic(failed, 0, 0, message));
        }
        if (!added.isEmpty()) {
            diagnostics.addDiagnostics(added);
            saveDiagnostics();
        }
    }

    /** A diagnostic message that names this file, from the persisted set, or {@code null}. */
    private String failureMessage(Path file) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        for (List<Diagnostic> diagnosticsForFile : snapshotDiagnosticsByFile().values()) {
            for (Diagnostic diagnostic : diagnosticsForFile) {
                if (diagnostic.message().contains(name)) {
                    return diagnostic.message();
                }
            }
        }
        return null;
    }

    private Map<Path, List<Diagnostic>> snapshotDiagnosticsByFile() {
        Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            byFile.computeIfAbsent(diagnostic.file().toAbsolutePath().normalize(),
                    ignored -> new ArrayList<>()).add(diagnostic);
        }
        return byFile;
    }

    /**
     * The diagnostics currently held, for the tool window's Errors tab. The platform's Project Errors panel is not
     * writable by third-party plugins on 2026.3 (its collector is an internal module), so the plugin shows the same
     * entries where it can: here, in the editor and in the Project view.
     */
    public List<Diagnostic> currentDiagnostics() {
        List<Diagnostic> all = new ArrayList<>(diagnostics.snapshot());
        all.sort(java.util.Comparator.comparing((Diagnostic diagnostic) -> diagnostic.file().toString())
                .thenComparingInt(Diagnostic::line)
                .thenComparingInt(Diagnostic::column));
        return all;
    }

    /**
     * A cheap fingerprint of the diagnostics currently held, so a viewer can notice a change without polling the
     * sorted list. The Errors tab compares this every half second; it reloads only when a pass actually changed
     * something, and needs no log line as its trigger (startup restore, suppression and annotation updates all
     * change the store without a compile line being the last thing logged).
     */
    public long diagnosticsRevision() {
        long revision = 17;
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            revision = revision * 31 + diagnostic.file().hashCode();
            revision = revision * 31 + diagnostic.line();
            revision = revision * 31 + diagnostic.column();
            revision = revision * 31 + diagnostic.message().hashCode();
        }
        return revision;
    }

    private void removeHashAndClasses(SourceRoot root, Path file) {
        compiledHashes.remove(file);
        diagnostics.removeFile(file);
        failedFiles.remove(file);
        deleteCompiledClasses(root, file);
    }

    private SourceRoot rootFor(Path file) {
        for (SourceRoot root : sourceRoots) {
            if (file.startsWith(root.root())) {
                return root;
            }
        }
        return null;
    }

    private void saveDiagnostics() {
        if (diagnosticState == null) {
            return;
        }
        try {
            diagnosticState.save(diagnostics.snapshot());
        } catch (IOException failed) {
            LOG.warn("Cannot persist diagnostics " + diagnosticState.file(), failed);
            log("Cannot persist diagnostics: " + failed);
        }
    }

    private void publish(SourceRoot root, EcjIncrementalCompiler compiler) {
        List<Diagnostic> structuredDiagnostics = toDiagnostics(compiler.lastProblems(), root.root());
        if (!structuredDiagnostics.isEmpty() || compiler.lastProblems().isEmpty()) {
            // A file that failed keeps its own errors; every other file that merely *uses* a type from it gets a
            // follow-on diagnostic ("refers to the missing type", "cannot be resolved"). Those are consequences, not
            // independent mistakes: the declaring file is the one to edit. Publishing them puts the same root cause
            // under hundreds of squiggles, which is what makes a broken generated class look like a project-wide
            // failure. Suppress only when the declaring file is itself failing — a genuinely deleted type has no
            // declaring file in the project, so that case still reports in every user.
            int suppressed = 0;
            if (!structuredDiagnostics.isEmpty()) {
                Map<String, Path> types = projectTypes();
                List<Diagnostic> independent = new ArrayList<>();
                Set<Path> consequences = new LinkedHashSet<>();
                for (Diagnostic diagnostic : structuredDiagnostics) {
                    Path declaredIn = DiagnosticTriage.declaringFile(diagnostic.message(), types);
                    Path reporting = diagnostic.file().toAbsolutePath().normalize();
                    boolean consequence = declaredIn != null && !declaredIn.equals(reporting)
                            && (failedFiles.contains(declaredIn)
                                    || !diagnostics.forFile(declaredIn.toString()).isEmpty());
                    if (consequence) {
                        suppressed++;
                        consequences.add(reporting);
                        continue;
                    }
                    independent.add(diagnostic);
                }
                if (suppressed > 0) {
                    // A file whose only diagnostics were consequences did compile against a broken class; leaving it in
                    // the failed set would produce a generic fallback diagnostic for it in ensureDiagnosticsForFailures.
                    for (Path file : consequences) {
                        if (independent.stream().noneMatch(
                                diagnostic -> diagnostic.file().toAbsolutePath().normalize().equals(file))) {
                            failedFiles.remove(file);
                        }
                    }
                    structuredDiagnostics = independent;
                }
            }
            diagnostics.replaceRoot(root.root(), structuredDiagnostics);
            saveDiagnostics();
            int warnings = (int) compiler.lastProblems().stream().filter(problem -> !problem.error()).count();
            if (structuredDiagnostics.isEmpty()) {
                if (suppressed == 0) {
                    log("Compile OK [" + root.module().getName() + "] " + root.root()
                            + (warnings == 0 ? "" : " (" + warnings + " warning(s))"));
                } else {
                    log("Compile [" + root.module().getName() + "] " + suppressed + " cascade diagnostic(s) suppressed: "
                            + "the types they name are declared by files that failed in this pass");
                }
            } else {
                log("Compile FAILED [" + root.module().getName() + "] "
                        + structuredDiagnostics.size() + " diagnostic(s)"
                        + (suppressed == 0 ? "" : ", " + suppressed + " cascade suppressed")
                        + (warnings == 0 ? "" : ", " + warnings + " warning(s)")
                        + "; first: " + structuredDiagnostics.getFirst().message());
                for (Diagnostic diagnostic : structuredDiagnostics) {
                    log("  " + diagnostic.file() + ":" + diagnostic.line() + ":" + diagnostic.column()
                            + "  " + diagnostic.message());
                }
            }
            return;
        }
        List<Diagnostic> parsed = new ArrayList<>();
        for (String error : compiler.lastErrors()) {
            Matcher matcher = DIAGNOSTIC.matcher(error);
            if (matcher.matches()) {
                parsed.add(new Diagnostic(
                        Path.of(matcher.group(1)).toAbsolutePath().normalize(),
                        Integer.parseInt(matcher.group(2)),
                        0,
                        matcher.group(3)));
            } else {
                // A rendered compiler message that names no file stays on the root; structured problems never arrive
                // here, so this is the only remaining case.
                parsed.add(new Diagnostic(root.root(), 0, 0, error));
            }
        }
        diagnostics.replaceRoot(root.root(), parsed);
        saveDiagnostics();
        if (parsed.isEmpty()) {
            log("Compile OK [" + root.module().getName() + "] " + root.root());
        } else {
            log("Compile FAILED [" + root.module().getName() + "] " + parsed.size()
                    + " diagnostic(s); first: " + parsed.getFirst().message());
            for (Diagnostic diagnostic : parsed) {
                log("  " + diagnostic.file() + ":" + diagnostic.line() + ":" + diagnostic.column()
                        + "  " + diagnostic.message());
            }
        }
    }

    /**
     * Clears the Project-view problem marks (the red wavy underlines under a file, package or module name) for
     * Java files this loop compiles.
     *
     * <p>Those marks are not editor highlighting: IntelliJ keeps them in {@link WolfTheProblemSolver}, the
     * Project view renders them, and they survive a successful compile, an editor restart of the daemon and
     * {@link #refreshHighlighting()} — which is why a build can be clean while the tree still looks broken.
     * They are normally written by the IDE's own build, which this plugin replaces, so nothing else clears
     * them. Only files under this plugin's source roots are touched: a problem reported for a file this loop
     * does not compile is left alone.</p>
     *
     * @param only files to check, or {@code null} to clear every marked Java file under the project's sources
     */
    /**
     * Publishes the compiler's diagnostics to IntelliJ's Problems view.
     *
     * <p>The Project view's red underlines and the Problems view read {@code WolfTheProblemSolver}; an editor's
     * squiggles come from the external annotator. Only clearing problems was implemented, so a compile failure was
     * visible in the log and in the editor but absent from the Problems view. Files that are clean are cleared, so the
     * two views cannot drift apart.</p>
     */
    private void reportProjectViewProblems() {
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(project);
        if (solver == null || project.isDisposed()) {
            return;
        }
        Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
        for (Diagnostic diagnostic : diagnostics.snapshot()) {
            Path path = diagnostic.file().toAbsolutePath().normalize();
            byFile.computeIfAbsent(path, ignored -> new ArrayList<>()).add(diagnostic);
        }
        // The platform's Project Errors tab can still hold javac errors from an earlier IDE build, even when this
        // compiler has just built the same files cleanly. Withdraw those entries for the files of the last pass.
        IdeProblemsCleaner.clearObsolete(project, List.copyOf(lastCompiledFiles), byFile.keySet(), this::log);
        // Clear what the IDE still marks but this compiler no longer reports. Diagnostics only name problem files,
        // so a clean file can only be found by asking the solver which files it holds markers for: deriving it from
        // the diagnostics left every repaired file marked forever.
        List<VirtualFile> stillMarked = ApplicationManager.getApplication().runReadAction(
                (Computable<List<VirtualFile>>) () -> problemMarkedFiles(solver, null));
        List<VirtualFile> stale = new ArrayList<>();
        for (VirtualFile marked : stillMarked) {
            Path path = Path.of(marked.getPath()).toAbsolutePath().normalize();
            if (!byFile.containsKey(path)) {
                stale.add(marked);
            }
        }
        if (byFile.isEmpty() && stale.isEmpty()) {
            problemsView.publish(Map.of());
            return;
        }
        // A pooled thread, not the EDT: reportProblems and clearProblems both require a background thread, and the
        // write action goes inside it. Calling this from invokeLater threw "Access from EDT is not allowed" and left
        // the Problems view empty.
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (project.isDisposed()) {
                return;
            }
            LocalFileSystem files = LocalFileSystem.getInstance();
            for (VirtualFile file : stale) {
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (!project.isDisposed()) {
                        solver.clearProblems(file);
                    }
                });
            }
            for (Map.Entry<Path, List<Diagnostic>> entry : byFile.entrySet()) {
                // findFileByPath takes a system-independent path; Path.toString() on Windows is not one, and a null
                // result here silently skipped every file, which is why the Project view stayed clean after a failed
                // compile. The NIO lookup takes the Path exactly as the compiler stored it.
                VirtualFile file = files.findFileByNioFile(entry.getKey());
                if (file == null) {
                    continue;
                }
                List<com.intellij.problems.Problem> problems = new ArrayList<>();
                for (Diagnostic diagnostic : entry.getValue()) {
                    com.intellij.codeInsight.daemon.impl.HighlightInfo info = highlightInfo(file, diagnostic);
                    if (info != null) {
                        problems.add(new com.intellij.codeInsight.problems.ProblemImpl(file, info, true));
                    }
                }
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (project.isDisposed()) {
                        return;
                    }
                    if (problems.isEmpty()) {
                        solver.clearProblems(file);
                    } else {
                        solver.reportProblems(file, problems);
                    }
                });
            }
            problemsView.publish(byFile);
        });
    }

    /** The highlight a problem entry needs: the diagnostic's line, with the whole line as its range. */
    private com.intellij.codeInsight.daemon.impl.HighlightInfo highlightInfo(VirtualFile file,
                                                                           Diagnostic diagnostic) {
        try {
            String text = VfsUtilCore.loadText(file);
            int start = 0;
            for (int line = 1; line < Math.max(1, diagnostic.line()); line++) {
                int next = text.indexOf('\n', start);
                if (next < 0) {
                    break;
                }
                start = next + 1;
            }
            int end = text.indexOf('\n', start);
            if (end < 0) {
                end = text.length();
            }
            return com.intellij.codeInsight.daemon.impl.HighlightInfo
                    .newHighlightInfo(com.intellij.codeInsight.daemon.impl.HighlightInfoType.ERROR)
                    .range(start, Math.max(start, end))
                    .description(diagnostic.message())
                    .create();
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private void clearProjectViewProblems(Collection<Path> only) {
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(project);
        if (solver == null || project.isDisposed()) {
            return;
        }
        List<VirtualFile> marked = ApplicationManager.getApplication().runReadAction(
                (Computable<List<VirtualFile>>) () -> problemMarkedFiles(solver, only));
        List<VirtualFile> stale = new ArrayList<>();
        for (VirtualFile file : marked) {
            Path path = Path.of(file.getPath()).toAbsolutePath().normalize();
            if (diagnostics.forFile(path.toString()).isEmpty()) {
                stale.add(file);
            }
        }
        if (stale.isEmpty()) {
            return;
        }
        log("Clearing " + stale.size() + " stale Project-view problem marker(s)");
        // Background thread plus a write action, like reporting: clearProblems refuses the EDT as well.
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (project.isDisposed()) {
                return;
            }
            for (VirtualFile file : stale) {
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (!project.isDisposed()) {
                        solver.clearProblems(file);
                    }
                });
            }
        });
    }

    /** The read-action half of {@link #clearProjectViewProblems(Collection)}. */
    private List<VirtualFile> problemMarkedFiles(WolfTheProblemSolver solver, Collection<Path> only) {
        List<VirtualFile> marked = new ArrayList<>();
        LocalFileSystem files = LocalFileSystem.getInstance();
        if (only != null) {
            for (Path path : only) {
                VirtualFile file = files.findFileByNioFile(path);
                if (file != null && solver.isProblemFile(file)) {
                    marked.add(file);
                }
            }
            return marked;
        }
        for (SourceRoot root : sourceRoots) {
            VirtualFile dir = files.findFileByNioFile(root.root());
            if (dir == null) {
                continue;
            }
            VfsUtilCore.iterateChildrenRecursively(dir, VirtualFileFilter.ALL, file -> {
                if (!file.isDirectory()
                        && file.getName().endsWith(".java")
                        && solver.isProblemFile(file)) {
                    marked.add(file);
                }
                return true;
            });
        }
        return marked;
    }

    private void refreshHighlighting() {
        ApplicationManager.getApplication().invokeLater(
                () -> DaemonCodeAnalyzer.getInstance(project).restart());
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
        submitToWorker(() -> writeDump(pass));
    }

    private void writeDump(PassReport pass) {
        Path parent = logService.file().getParent();
        Path file = parent == null
                ? logService.file().resolveSibling("last-pass.txt")
                : parent.resolve("last-pass.txt");
        StringBuilder text = new StringBuilder(64 * 1024);
        text.append("# ").append(pass.header()).append('\n');
        bucket(text, "changed files", pass.changedFiles(), pass.changedFilePaths());
        bucket(text, "deleted files", pass.deletedFiles(), pass.deletedFilePaths());
        bucket(text, "changed outputs", pass.changedOutputs(), pass.changedOutputPaths());
        bucket(text, "unchanged outputs", pass.unchangedOutputs(), pass.unchangedOutputPaths());
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException failed) {
            log("Dump changed: cannot write " + file + ": " + failed);
            return;
        }
        log("Dump changed: " + pass.header());
        log("Dump changed: full list -> " + file);
        logBucket("changed file", pass.changedFilePaths(), pass.changedFiles());
        logBucket("deleted file", pass.deletedFilePaths(), pass.deletedFiles());
        logBucket("changed output", pass.changedOutputPaths(), pass.changedOutputs());
        logBucket("unchanged output", pass.unchangedOutputPaths(), pass.unchangedOutputs());
    }

    /** One section of the dump file: every remembered path, and how many the cap left out. */
    private static void bucket(StringBuilder text, String name, int count, List<String> paths) {
        text.append("\n## ").append(name).append(" (").append(count).append(")\n");
        if (paths.isEmpty() && count == 0) {
            text.append("(none)\n");
        }
        for (String path : paths) {
            text.append(path).append('\n');
        }
        if (paths.size() < count) {
            text.append("... ").append(count - paths.size())
                    .append(" more not remembered (list capped)\n");
        }
    }

    /** One bucket in the log: the first lines, then a pointer to the file for the rest. */
    private void logBucket(String label, List<String> paths, int count) {
        if (count == 0) {
            return;
        }
        log("Dump changed: " + count + " " + label + (count == 1 ? "" : "s"));
        int limit = Math.min(paths.size(), DUMP_LOG_LINES);
        for (int i = 0; i < limit; i++) {
            log("  " + paths.get(i));
        }
        if (count > paths.size()) {
            log("  ... " + (count - paths.size()) + " more not remembered (list capped)");
        } else if (count > limit) {
            log("  ... " + (count - limit) + " more in the file");
        }
    }

    void log(String message) {
        LOG.info(message);
        logService.add(message);
    }

    private void notify(String message, NotificationType type) {
        log(type + ": " + message);
        NotificationGroupManager.getInstance()
                .getNotificationGroup("JCodeBuddy Incremental Build")
                .createNotification(message, type)
                .notify(project);
    }

    private static Set<Path> javaFiles(Path root) {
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
        watchRetry.shutdownNow();
        watchHealth.shutdownNow();
        stopWatch();
        stop();
        compilers = Map.of();
        sourceRoots = List.of();
        compiledHashes = Map.of();
        diagnosticState = null;
        batchState = null;
        hashStore = null;
    }

    private record SourceRoot(Module module, Path root, Path output, boolean test) {
    }

    /**
     * One compile pass as the build log reports it: the source files it covered and what happened to the
     * class files ECJ produced for them.
     *
     * <p>{@code changedOutputs} are class files that are new or whose bytes differ; {@code unchangedOutputs}
     * were produced byte-identical to the file on disk. An incremental pass writes only the changed ones, a
     * rebuild rewrites all of them and still reports the split — which is what makes "the source changed" and
     * "the output changed" two different numbers a reader can compare.</p>
     *
     * <p>The paths behind those numbers are remembered here, not logged: a dump of a 3,000-file rebuild is
     * not a report to print on every compile, it is something a reader asks for. Counts stay exact; the lists
     * stop at {@link #MAX_REMEMBERED}, so a very large project cannot grow the heap through this.</p>
     */
    private static final class Tally {
        static final int MAX_REMEMBERED = 20_000;

        boolean ok = true;
        int changedFiles;
        int deletedFiles;
        int classes;
        int changedOutputs;
        int unchangedOutputs;
        boolean truncated;
        final List<String> changedFilePaths = new ArrayList<>();
        final List<String> deletedFilePaths = new ArrayList<>();
        final List<String> changedOutputPaths = new ArrayList<>();
        final List<String> unchangedOutputPaths = new ArrayList<>();

        void add(EcjIncrementalCompiler.WriteStats stats) {
            classes += stats.classes();
            changedOutputs += stats.changed();
            unchangedOutputs += stats.unchanged();
            for (String path : stats.changedFiles()) {
                if (changedOutputPaths.size() < MAX_REMEMBERED) {
                    changedOutputPaths.add(path);
                } else {
                    truncated = true;
                }
            }
            for (String path : stats.unchangedFiles()) {
                if (unchangedOutputPaths.size() < MAX_REMEMBERED) {
                    unchangedOutputPaths.add(path);
                } else {
                    truncated = true;
                }
            }
        }

        void addChangedFile(Path file) {
            if (changedFilePaths.size() < MAX_REMEMBERED) {
                changedFilePaths.add(file.toString());
            } else {
                truncated = true;
            }
        }

        void addDeletedFile(Path file) {
            if (deletedFilePaths.size() < MAX_REMEMBERED) {
                deletedFilePaths.add(file.toString());
            } else {
                truncated = true;
            }
        }

        boolean hasWork() {
            return changedFiles + deletedFiles + classes > 0;
        }

        String outputs() {
            return changedOutputs + " changed output(s), " + unchangedOutputs + " unchanged";
        }

        String summary() {
            return changedFiles + " changed file(s), " + deletedFiles + " deleted -> " + outputs()
                    + " (" + classes + " class file(s))";
        }
    }

    /** An immutable snapshot of one pass: the label a dump prints, and the files behind its counts. */
    private record PassReport(String label, String at,
                              int changedFiles, int deletedFiles,
                              int changedOutputs, int unchangedOutputs, int classes,
                              boolean truncated,
                              List<String> changedFilePaths, List<String> deletedFilePaths,
                              List<String> changedOutputPaths, List<String> unchangedOutputPaths) {

        static PassReport of(String label, Tally tally) {
            return new PassReport(label, PASS_TIME.format(LocalDateTime.now()),
                    tally.changedFiles, tally.deletedFiles, tally.changedOutputs, tally.unchangedOutputs,
                    tally.classes, tally.truncated,
                    List.copyOf(tally.changedFilePaths), List.copyOf(tally.deletedFilePaths),
                    List.copyOf(tally.changedOutputPaths), List.copyOf(tally.unchangedOutputPaths));
        }

        String header() {
            return label + " at " + at + " — " + changedFiles + " changed file(s), " + deletedFiles
                    + " deleted -> " + changedOutputs + " changed output(s), " + unchangedOutputs
                    + " unchanged (" + classes + " class file(s))"
                    + (truncated ? " (lists capped)" : "");
        }
    }
}
