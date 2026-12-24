// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.IErrorHandlingPolicy;
import org.eclipse.jdt.internal.compiler.IProblemFactory;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.impl.CompilerStats;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A standalone ECJ incremental compiler for file-change triggered recompiles.
 *
 * <p>This is a benchmark and dev-time helper, not a build tool and not a watcher.
 * It knows nothing about where the changed files came from: the caller passes the
 * files that changed, and the compiler compiles exactly those. Watching is
 * <b>fs-meta's</b> job — the daemon reports batches of changed paths and a caller
 * feeds them here.
 *
 * <h2>Architecture</h2>
 * <pre>
 *   EcjIncrementalCompiler
 *   ├── CachingNameEnvironment   (one instance; index() runs once)
 *   │     ├── jarTypeCache      (JAR class bytes, loaded once at index())
 *   │     ├── jdkTypeCache      (JDK class bytes, loaded on demand, cached)
 *   │     └── packageSet        (JAR packages + ModuleLayer.boot() packages)
 *   ├── ClassFileWriter          (one instance, reset() and reused each compile)
 *   └── CompilerOptions          (built once, reused)
 *
 *   per compile():
 *     new Compiler(nameEnvironment, ...)   ← lightweight; fresh ECJ state
 *     compiler.compile(units)              ← parses the changed .java files, resolves
 *                                            types through the caches, writes .class
 * </pre>
 *
 * <h2>What makes it incremental</h2>
 * <ul>
 *   <li>{@link #index()} reads the dependency JARs once; no compile re-scans a JAR.</li>
 *   <li>A fresh ECJ {@link Compiler} is created per call, so no type binding from the
 *       previous round leaks into the next one; the name environment (the expensive
 *       part) is reused.</li>
 *   <li>The {@link ClassFileWriter} is reused and reset, not recreated.</li>
 *   <li>Types compiled by an earlier call are resolved from the bin directory, so a
 *       change to one file does not require the files that depend on it.</li>
 * </ul>
 *
 * <h2>Timing</h2>
 * {@link #lastCompileNanos()} is the wall-clock duration of the last
 * {@link #compile(Set)} call, measured around source reading and ECJ's compile, so a
 * benchmark can quote the compile cost without the one-time index cost.
 * {@link #lastIndexNanos()} is the duration of the last {@link #index()} call.
 *
 * <h2>Lifecycle</h2>
 * Call {@link #index()} once before the first compile, or let the first
 * {@code compile()} do it. {@code compile()} never re-indexes.
 *
 * <h2>Thread safety</h2>
 * Not thread-safe. Use from the single thread that owns the compiler.
 */
public final class EcjIncrementalCompiler {

    /**
     * The Java feature level a compiler uses when its caller names none: the level this reactor compiles at. A
     * module whose build declares a different level is compiled at that level instead — the IntelliJ plugin reads
     * it from the module's POM chain and passes it to the full constructor. This constant is the fallback and the
     * default of the no-level constructors, so a caller that does not care still gets the reactor's level.
     */
    public static final int DEFAULT_JAVA_FEATURE = 25;

    /** Source roots the changed files' packages are derived from. */
    private final List<Path> sourceRoots;

    /** Output directory for {@code .class} files. */
    private final Path binDir;

    private final CachingNameEnvironment nameEnvironment;
    /** Counts the lookups resolve performs; see {@link CountingNameEnvironment}. */
    private CountingNameEnvironment counting;
    private final ClassFileWriter classFileWriter;
    private CompiledUnitListener pendingUnitListener;
    private final CompilerOptions options;
    private final IErrorHandlingPolicy errorPolicy;
    private final IProblemFactory problemFactory;

    private long lastCompileNanos;
    private long lastIndexNanos;
    private List<String> lastErrors = List.of();
    /**
     * The problems of the last compile as ECJ reported them: file, line, message, severity.
     *
     * <p>This is the structured form a caller should read. {@link #lastErrors()} stays as the rendered text for a log
     * line, never as something to parse back into a file and a position.</p>
     */
    private List<CompileProblem> lastProblems = List.of();
    private volatile boolean useSingleThread = true;

    /** Batches at least this big write their class files on a pool instead of inline. */
    /** Whether the output directory is known to be empty before this compile (clean build, fresh run). */
    public void setOutputEmpty(boolean outputEmpty) {
        this.outputEmpty = outputEmpty;
    }

    private volatile boolean outputEmpty;

    /**
     * Whether this compiler may stream its class-file writes to a writer thread. A pair compiler sets this to
     * false so the generating thread writes its own bytes: measured warm on 3,042 files, sixteen pairs finish in
     * 3,250 ms where one compiler takes 9,185 ms, and each pair keeps its own data on its own core.
     */
    private volatile boolean streamingAllowed = true;

    /** Turns streaming on or off for this compiler; see {@link #streamingAllowed}. */
    public void setStreamingAllowed(boolean streamingAllowed) {
        this.streamingAllowed = streamingAllowed;
    }

    /** Batches at least this big hand their class files to one streaming writer thread. */
    private static final int STREAM_WRITES_MIN_UNITS = 200;
    private volatile PhaseTimings lastPhaseTimings = PhaseTimings.NONE;
    private volatile WriteStats lastWriteStats = WriteStats.NONE;
    private volatile IoStats lastIoStats = IoStats.NONE;
    /** Source-read counters of the call in progress; reset per compile, never shared across compiles. */
    private final SourceIo sourceIo = new SourceIo();

    /**
     * Output accounting of the last {@link #compile(Set)} call: what ECJ produced and what the class file
     * writer then did with it.
     *
     * <p>{@code changed} counts class files that are new or whose bytes differ from the file on disk;
     * {@code unchanged} counts byte-identical ones. {@code written} is {@code changed} for an incremental
     * compile ({@code writeIdentical=false}, identical files are left untouched) and {@code classes} for a
     * rebuild, where every produced class file is rewritten. A rebuild therefore reports both how many
     * exports changed and how many were rewritten without changing.</p>
     *
     * @param classes      class files ECJ produced for the compiled units
     * @param changed      those that are new or byte-different from the existing file
     * @param unchanged    those whose bytes equal the existing file
     * @param written      those actually written to disk
     * @param changedFiles the changed class files' paths, relative to the output directory, POSIX-separated;
     *                     capped (see {@code jcodebuddy.compile.rememberedOutputs}) while {@code changed} stays
     *                     the exact count
     * @param unchangedFiles the unchanged class files' paths, under the same cap
     * @param classBytes   the total bytes ECJ produced for those class files
     * @param compareNanos time spent reading the existing class files to decide "identical"
     * @param writeNanos   time spent creating directories and writing class files
     */
    public record WriteStats(int classes, int changed, int unchanged, int written,
                             List<String> changedFiles, List<String> unchangedFiles,
                             long classBytes, long compareNanos, long writeNanos) {
        /** The value before any compile has run. */
        public static final WriteStats NONE = new WriteStats(0, 0, 0, 0, List.of(), List.of(), 0L, 0L, 0L);

        public WriteStats {
            changedFiles = List.copyOf(changedFiles);
            unchangedFiles = List.copyOf(unchangedFiles);
        }

        /** {@code "X changed output(s), Y unchanged"} — the phrasing the build log and a UI both use. */
        public String summary() {
            return changed + " changed output(s), " + unchanged + " unchanged";
        }

        /** The output-side I/O of the round: bytes produced, read-for-compare and written, with their times. */
        public IoStats outputIo() {
            return new IoStats(0L, 0L, 0L, classBytes, compareNanos, writeNanos);
        }
    }

    /**
     * The I/O of the last {@link #compile(Set)} call: sources read and class files written.
     *
     * <p>Exists so a measurement can say how much of a build is file I/O rather than compiler work. The
     * numbers are per call, in nanoseconds and bytes; a caller summing runs (a benchmark) adds them. They are
     * deliberately <strong>wall-clock within one thread</strong>, so in a parallel executor they are additive
     * across workers rather than a wall time.</p>
     *
     * @param sourceBytes     bytes of source text read (the files' on-disk sizes)
     * @param readSourceNanos time spent reading and decoding those files
     * @param setupNanos      time spent resolving a unit's real path, package and type name (syscalls included)
     * @param classBytes      bytes of class files produced
     * @param compareClassNanos time spent reading existing class files to decide "identical"
     * @param writeClassNanos time spent writing class files (directory creation included)
     */
    public record IoStats(long sourceBytes, long readSourceNanos, long setupNanos,
                          long classBytes, long compareClassNanos, long writeClassNanos) {
        /** The value before any compile has run. */
        public static final IoStats NONE = new IoStats(0L, 0L, 0L, 0L, 0L, 0L);

        /** {@code this + other}, for a benchmark summing runs or groups. */
        public IoStats plus(IoStats other) {
            return new IoStats(sourceBytes + other.sourceBytes, readSourceNanos + other.readSourceNanos,
                    setupNanos + other.setupNanos, classBytes + other.classBytes,
                    compareClassNanos + other.compareClassNanos, writeClassNanos + other.writeClassNanos);
        }
    }

    /**
     * ECJ's own per-phase split of the last {@link #compile(Set)} call, in milliseconds.
     *
     * <p>ECJ measures these itself ({@link CompilerStats}) around parse, type-binding resolution,
     * flow analysis and code generation, so a caller gets the split without instrumenting the compiler.
     * They are {@code System.currentTimeMillis()} deltas: whole milliseconds, wall clock, and zero
     * before the first compile.</p>
     *
     * @param parseMs    time in {@code beginToCompile}/{@code process} spent parsing
     * @param resolveMs  time building type bindings
     * @param analyzeMs  time in flow analysis
     * @param generateMs time in code generation plus class-file acceptance
     * @param overallMs  ECJ's own total for the call (may exceed the four phases)
     */
    public record PhaseTimings(long parseMs, long resolveMs, long analyzeMs, long generateMs,
                               long overallMs) {
        /** The value before any compile has run. */
        public static final PhaseTimings NONE = new PhaseTimings(0, 0, 0, 0, 0);

        static PhaseTimings of(CompilerStats stats) {
            if (stats == null) {
                return NONE;
            }
            return new PhaseTimings(stats.parseTime, stats.resolveTime, stats.analyzeTime,
                    stats.generateTime, stats.overallTime);
        }
    }

    /**
     * @param sourceRoot the source root the changed files live under
     * @param binDir     the directory to write {@code .class} files to
     * @param classpath  the effective classpath (JARs and directories), typically
     *                   {@code java.class.path} plus extra entries; see
     *                   {@link #buildClasspath(Path, List)}
     */
    public EcjIncrementalCompiler(Path sourceRoot, Path binDir, String classpath) {
        this(List.of(Objects.requireNonNull(sourceRoot, "sourceRoot")), binDir, classpath, new SharedIndex());
    }

    /**
     * Creates a compiler whose source files may come from several source roots feeding one module output
     * (for example {@code src/main/java} and {@code src/generated/java}). A per-root compiler cannot compile
     * types that references cross those roots in both directions; one shared batch can.
     */
    public EcjIncrementalCompiler(List<Path> sourceRoots, Path binDir, String classpath) {
        System.getLogger(EcjIncrementalCompiler.class.getName()).log(System.Logger.Level.DEBUG, CustomEcj.describe());
        this(sourceRoots, binDir, classpath, new SharedIndex());
    }

    public EcjIncrementalCompiler(List<Path> sourceRoots, Path binDir, String classpath, SharedIndex shared) {
        this(sourceRoots, binDir, classpath, shared, DEFAULT_JAVA_FEATURE, DEFAULT_JAVA_FEATURE);
    }

    /**
     * @param sourceFeature the Java language level for ECJ's {@code -source} and {@code -compliance} — which syntax
     *                      and APIs the compiler admits — as a feature number: 8, 11, 17, 21, 25 …
     * @param targetFeature the bytecode level for ECJ's {@code -target}, the same numbering; normally equal to
     *                      {@code sourceFeature}, lower only when a build deliberately emits older bytecode
     */
    public EcjIncrementalCompiler(List<Path> sourceRoots, Path binDir, String classpath, SharedIndex shared,
                                  int sourceFeature, int targetFeature) {
        if (sourceRoots == null || sourceRoots.isEmpty()) {
            throw new IllegalArgumentException("at least one source root is required");
        }
        this.sourceRoots = sourceRoots.stream()
                .map(root -> Objects.requireNonNull(root, "sourceRoot"))
                .map(root -> root.toAbsolutePath().normalize())
                .sorted(java.util.Comparator.comparingInt(Path::getNameCount).reversed())
                .toList();
        this.binDir = Objects.requireNonNull(binDir, "binDir").toAbsolutePath().normalize();
        this.nameEnvironment = new CachingNameEnvironment(classpath, this.binDir,
                Objects.requireNonNull(shared, "shared").shared);
        this.classFileWriter = new ClassFileWriter(this.binDir);
        // Always: a class this compiler writes must join the directory listing and the written set, or a second
        // compile in the same environment cannot resolve it.
        this.writtenListener = this.nameEnvironment::markWritten;
        this.classFileWriter.setWrittenListener(this.writtenListener);
        if (pendingUnitListener != null) {
            this.classFileWriter.setUnitListener(pendingUnitListener);
        }
        this.options = buildOptions(sourceFeature, targetFeature);
        this.errorPolicy = DefaultErrorHandlingPolicies.proceedWithAllProblems();
        this.problemFactory = new DefaultProblemFactory(Locale.getDefault());
    }

    /**
     * Adds a listener beside the name environment's own.
     *
     * <p>The compiler must hear about every written class itself (that is how a second compile in the same
     * environment resolves it), so a caller cannot simply set its own listener; this composes with it. The plugin uses
     * it to record the class file's identity as it is written, which is the only place the bytes are already in hand.</p>
     */
    public void addWrittenListener(ClassFileWriter.WrittenListener extra) {
        ClassFileWriter.WrittenListener previous = this.writtenListener;
        this.writtenListener = (binDir, typeKey, bytes) -> {
            previous.written(binDir, typeKey, bytes);
            extra.written(binDir, typeKey, bytes);
        };
        this.classFileWriter.setWrittenListener(this.writtenListener);
    }

    private ClassFileWriter.WrittenListener writtenListener;

    private Path rootFor(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        for (Path root : sourceRoots) {
            if (normalized.startsWith(root)) {
                return root;
            }
        }
        return null;
    }

    /** An index that several compilers can share; create one and pass it to their constructors. */
    public static final class SharedIndex {
        private final CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * Pre-indexes the dependency JARs and the JDK packages. Idempotent: the first
     * call does the work and every later call returns immediately.
     *
     * <p>This is the one-time cost the incremental design pays up front. It is safe
     * to call it after the application has started, and it is also called by the
     * first {@link #compile(Set)} if the caller did not call it explicitly.
     */
    /**
     * Told about every compiled unit as it happens: per-file class names (with bytes) and error diagnostics,
     * from the compile itself — no class-file scan and no source parse follow it.
     */
    public void setUnitListener(CompiledUnitListener listener) {
        this.pendingUnitListener = listener;
        this.classFileWriter.setUnitListener(listener);
    }

    /**
     * Tells the environment which directories the build writes to, so none is served from a cached listing.
     */
    /**
     * Whether the writer should compare each produced class with the file on disk.
     *
     * @param skip true when the caller has already established that every produced class differs (a rebuild after
     *             another compiler overwrote the outputs)
     */
    public void setSkipComparison(boolean skip) {
        classFileWriter.setSkipComparison(skip);
    }

    /**
     * ECJ's {@code proceedOnError}: keep the class files generated for a compilation unit that reported errors.
     *
     * <p>ECJ already generates code for a unit with errors (problem methods throw {@code Error}); the default here
     * discarded those files so a broken source could not poison the next compile. An incremental IDE build prefers the
     * partial structure: when a type is missing, the files that merely use the declaring class can then compile
     * against the members that did resolve instead of each reporting "refers to the missing type". The compile still
     * returns {@code false} and still reports every problem; only the output is retained.</p>
     */
    public void setProceedOnError(boolean proceedOnError) {
        classFileWriter.setWriteOnError(proceedOnError);
    }

    public void setOutputDirectories(java.util.Collection<Path> directories) {
        nameEnvironment.setOutputDirectories(directories);
    }

    /**
     * Hands this compiler's name environment the build-wide {@link WriteRegistry}: one instance per project,
     * shared by every module's compiler, so a class file one module writes invalidates the cached readers of its
     * siblings instead of only the writer's own index. Each module of a multi-module build gets its own
     * {@link SharedIndex} — and therefore its own reader cache — and the shared registry is what keeps a sibling's
     * rewrite from being answered by a stale cached reader. Without it each compiler observes writes through a
     * private registry: correct within one module, blind to the others.
     *
     * <p>Call before the first {@link #compile(Set)}: replacing the registry after writes have been recorded
     * severs the observations from the writes that made them.</p>
     */
    public void setWriteRegistry(WriteRegistry registry) {
        nameEnvironment.setWriteRegistry(registry);
    }

    /**
     * Declares the output directories and whether a clean rebuild emptied them.
     *
     * @param emptyAtStart true when the build deleted every output before compiling
     */
    public void setOutputDirectories(java.util.Collection<Path> directories, boolean emptyAtStart) {
        nameEnvironment.setOutputDirectories(directories, emptyAtStart);
    }

    public void index() {
        long startedAt = System.nanoTime();
        try {
            nameEnvironment.index();
        } finally {
            lastIndexNanos = System.nanoTime() - startedAt;
        }
    }

    // ── Compile ───────────────────────────────────────────────────────────────

    /**
     * Compiles one changed file immediately, before the rest of an fs-meta batch is known.
     *
     * <p>This is the START_BATCH fast path: it resolves against the class files already in
     * {@code binDir}, so it can produce a class for the first changed unit while the remaining
     * CHANGE_ENTRY frames are still arriving. The caller must still compile the complete changed
     * set at END_BATCH when more than one file changed, because this call cannot see a sibling
     * type that is also being changed in the same batch.</p>
     */
    public boolean compileOne(Path changedFile) {
        return compile(Set.of(Objects.requireNonNull(changedFile, "changedFile")));
    }

    /**
     * Starts the internal ECJ phase split for one file: {@code beginToCompile} parses the source and builds its
     * type bindings immediately, while {@link #completeEarly(EarlyCompilation)} runs ECJ's resolution/cross-check
     * and codegen later. This is for a one-file fs-meta batch: it overlaps the parse with the rest of the batch
     * window, not a replacement for the changed-set compile when several files changed.
     *
     * <p>This is deliberately opt-in and isolated in {@link PhaseCompiler}: the methods are ECJ internals, not a
     * stable public API. If a future ECJ changes or removes them, only this adapter needs a fork or a fallback;
     * the normal {@link #compile(Set)} path is independent of them.</p>
     *
     * @return a handle for {@link #completeEarly(EarlyCompilation)}, or {@code null} when the early phase could
     * not start; {@link #lastErrors()} then explains why and the caller should fall back to {@link #compile(Set)}
     */
    public EarlyCompilation beginEarly(Path changedFile) {
        Objects.requireNonNull(changedFile, "changedFile");
        long startedAt = System.nanoTime();
        try {
            classFileWriter.reset();
            lastProblems = List.of();
            if (!nameEnvironment.isIndexed()) {
                index();
            }
            SourceUnit unit = new SourceUnit(changedFile, rootFor(changedFile), sourceIo);
            nameEnvironment.setSourceUnits(new SourceUnit[]{unit});
            PhaseCompiler compiler = new PhaseCompiler(countingEnvironment(), errorPolicy, options,
                    classFileWriter, problemFactory);
            compiler.useSingleThread = useSingleThread;
            compiler.begin(new ICompilationUnit[]{unit});
            lastErrors = List.of();
            return new EarlyCompilation(compiler, unit, changedFile, startedAt);
        } catch (Exception e) {
            lastErrors = List.of("ECJ early compile failed: " + messageOf(e));
            nameEnvironment.cleanup();
            return null;
        }
    }

    /**
     * Completes an {@link #beginEarly(Path)} compilation: ECJ resolves types, reports cross-check problems and
     * writes the class file. The handle is single-use.
     */
    public boolean completeEarly(EarlyCompilation early) {
        Objects.requireNonNull(early, "early");
        if (early.completed) {
            throw new IllegalStateException("this early compilation was already completed");
        }
        early.completed = true;
        try {
            early.compiler.finish();
            lastWriteStats = classFileWriter.writeStats();
            lastIoStats = sourceIo.toStats().plus(lastWriteStats.outputIo());
            List<String> problems = new ArrayList<>(classFileWriter.errors());
            lastErrors = List.copyOf(problems);
            lastProblems = classFileWriter.problems();
            return !classFileWriter.hasErrors() && problems.isEmpty();
        } catch (RuntimeException e) {
            lastErrors = List.of("ECJ early completion failed: " + messageOf(e));
            return false;
        } finally {
            lastCompileNanos = System.nanoTime() - early.startedAt;
            nameEnvironment.cleanup();
        }
    }

    /**
     * One opt-in early compilation. It owns a dedicated ECJ {@link Compiler}; completing it is the only operation
     * that writes class files.
     */
    public static final class EarlyCompilation {

        private final PhaseCompiler compiler;
        @SuppressWarnings("unused")
        private final SourceUnit unit;
        private final Path file;
        private final long startedAt;
        private boolean completed;

        private EarlyCompilation(PhaseCompiler compiler, SourceUnit unit, Path file, long startedAt) {
            this.compiler = compiler;
            this.unit = unit;
            this.file = file;
            this.startedAt = startedAt;
        }

        /** The source this early compilation belongs to. */
        public Path file() {
            return file;
        }
    }

    /**
     * The one place that depends on ECJ's protected phase methods. A future ECJ that removes them breaks this
     * adapter at compile time, which is the intended fork boundary: the rest of the compiler does not change.
     */
    private static final class PhaseCompiler extends Compiler {

        PhaseCompiler(INameEnvironment nameEnvironment, IErrorHandlingPolicy policy, CompilerOptions options,
                      ClassFileWriter requestor, IProblemFactory problemFactory) {
            super(nameEnvironment, policy, options, requestor, problemFactory);
        }

        void begin(ICompilationUnit[] units) {
            beginToCompile(units);
        }

        void finish() {
            processCompiledUnits(0, false);
        }
    }

    /**
     * Incrementally compiles the given set of changed source files.
     *
     * <p>Exactly the files passed are compiled. A file that is not under the source
     * root, is not a {@code .java} file, or cannot be read is reported as a failure
     * with a diagnostic rather than an exception; so is an ECJ internal error.
     *
     * @param changedFiles the {@code .java} files to compile
     * @return {@code true} when every file compiled without an error
     * @throws NullPointerException if {@code changedFiles} is {@code null}
     */
    public boolean compile(Set<Path> changedFiles) {
        return compile(changedFiles, true);
    }

    /**
     * Compiles the changed files and optionally rewrites byte-identical class files.
     *
     * @param changedFiles   the {@code .java} files to compile
     * @param writeIdentical {@code false} to leave an existing class file untouched when the newly produced
     *                       bytes are identical; {@code true} for a forced rebuild
     * @return {@code true} when every file compiled without an error
     */
    public boolean compile(Set<Path> changedFiles, boolean writeIdentical) {
        Objects.requireNonNull(changedFiles, "changedFiles");
        long startedAt = System.nanoTime();
        try {
            classFileWriter.reset();
            classFileWriter.setWriteIdentical(writeIdentical);
            lastWriteStats = WriteStats.NONE;
            lastIoStats = IoStats.NONE;
            sourceIo.reset();
            if (changedFiles.isEmpty()) {
                lastErrors = List.of();
                lastProblems = List.of();
                return true;
            }

            // A caller that did not index explicitly still gets the index exactly once.
            // It runs before the compile timer starts, so lastCompileNanos() never
            // carries the one-time index cost even on this lazy path.
            if (!nameEnvironment.isIndexed()) {
                index();
                startedAt = System.nanoTime();
            }

            List<String> problems = new ArrayList<>();
            // ECJ resolves a batch as one unit, but a Set's iteration order is unspecified. Sorting keeps
            // diagnostics and any order-sensitive ECJ behaviour deterministic; it is not a substitute for
            // ordering separate source roots, which is the caller's multi-root scheduling job.
            List<Path> ordered = changedFiles.stream()
                    .map(file -> file.toAbsolutePath().normalize())
                    .sorted()
                    .toList();
            SourceUnit[] units = new SourceUnit[ordered.size()];
            int next = 0;
            for (Path file : ordered) {
                try {
                    Path root = rootFor(file);
                    if (root == null) {
                        problems.add(file + "  source file is not under the source root");
                        continue;
                    }
                    units[next++] = new SourceUnit(file, root, sourceIo);
                } catch (Exception e) {
                    // Reading a source file, or deriving its package, is caller input:
                    // report it, never let it escape as an exception.
                    problems.add(file + "  " + messageOf(e));
                }
            }
            if (!problems.isEmpty()) {
                lastErrors = List.copyOf(problems);
                return false;
            }

            nameEnvironment.setSourceUnits(units);

            // Fresh compiler per call: the lookup environment and type bindings are
            // per-compilation state. The name environment is the expensive half and it
            // is reused, so this constructor is cheap.
            boolean captureRows = pendingUnitListener != null;
            Compiler compiler;
            if (captureRows) {
                // The AST is only alive between beginToCompile and the resolution/codegen pass, and a listener
                // that collects source rows needs it. PhaseCompiler is the module's existing split of ECJ's
                // internal phases, so the rows cost is the walk, not a second parse.
                PhaseCompiler phase = new PhaseCompiler(countingEnvironment(), errorPolicy, options,
                        classFileWriter, problemFactory);
                phase.useSingleThread = useSingleThread;
                phase.begin(units);
                try {
                    for (var unit : phase.unitsToProcess) {
                        if (unit == null || unit.compilationResult == null
                                || unit.compilationResult.compilationUnit == null) {
                            continue;
                        }
                        char[] fileName = unit.compilationResult.compilationUnit.getFileName();
                        if (fileName == null) {
                            continue;
                        }
                        pendingUnitListener.typeRows(Path.of(new String(fileName)).toAbsolutePath().normalize(),
                                TypeRowExtractor.rows(unit));
                    }
                } finally {
                    phase.finish();
                    nameEnvironment.cleanup();
                    lastPhaseTimings = PhaseTimings.of(phase.stats);
                }
                compiler = phase;
            } else {
                compiler = new Compiler(countingEnvironment(), errorPolicy, options, classFileWriter, problemFactory);
            }
            // ECJ defaults to its single-threaded unit loop. The batch compiler sets this from
            // -Djdt.compiler.useSingleThread and therefore runs process(unit) on a worker thread by
            // default; a caller that constructs Compiler directly gets the serial path. This switch
            // exists so the benchmark can measure both without a code change.
            // A batch this size hands each generated class file to one background writer, so the write of
            // unit N overlaps the generation of unit N+1. One writer, not a pool: parallel writes contend on the
            // filesystem and lose (measured 2,038 ms on eight threads against 617 ms inline).
            // Per-compile state is reset here, not left to cleanup(): ECJ does not call it in every path, and a
            // reader cached for a mutable class file is exactly what makes a recompiled class look unchanged.
            nameEnvironment.beginCompile();
            classFileWriter.setOutputEmpty(outputEmpty);
            nameEnvironment.setBinEmpty(outputEmpty);
            // Inline is the default: the generating thread writes its own bytes. A caller that wants a separate
            // writer thread instead can enable it with `-Djcodebuddy.compile.streaming=true`.
            boolean streamingWrites = streamingAllowed && units.length >= STREAM_WRITES_MIN_UNITS
                    && Boolean.parseBoolean(System.getProperty("jcodebuddy.compile.streaming", "true"));
            if (streamingWrites) {
                // One writer by default: measured warm on 3,042 files, 1/2/3/4 writers give 7,500/7,593/7,366/7,598 ms
                // wall — the write subsystem is faster with four (196 vs 438 ms standalone) but in the build the
                // extra writers steal CPU from code generation, so one streaming writer is the best arrangement.
                int writerCount = Integer.getInteger("jcodebuddy.compile.writers", 1);
                classFileWriter.startStreamingWrites(writerCount);
            }
            try {
                if (!captureRows) {
                    compiler.useSingleThread = useSingleThread;
                    // ECJ 3.46.100's Compiler.compile() does NOT call nameEnvironment.cleanup() — the only
                    // upstream caller is the batch entry point (batch/Main). The reset above (beginCompile) is
                    // what makes a recompiled class look changed; do not rely on a finally block inside ECJ.
                    compiler.compile(units);
                }
                if (!captureRows) {
                    lastPhaseTimings = PhaseTimings.of(compiler.stats);
                }
            } finally {
                if (streamingWrites) {
                    classFileWriter.finishStreamingWrites();
                }
            }
            lastWriteStats = classFileWriter.writeStats();
            lastIoStats = sourceIo.toStats().plus(lastWriteStats.outputIo());

            problems.addAll(classFileWriter.errors());
            lastErrors = List.copyOf(problems);
            lastProblems = classFileWriter.problems();
            return !classFileWriter.hasErrors() && problems.isEmpty();
        } catch (RuntimeException e) {
            // A compile error is a problem, not an exception: convert ECJ's internal
            // failures to a diagnostic so a caller can report and continue.
            lastErrors = List.of("ECJ compilation failed: " + messageOf(e));
            return false;
        } finally {
            lastCompileNanos = System.nanoTime() - startedAt;
        }
    }

    // ── Results ───────────────────────────────────────────────────────────────

    /**
     * Wall-clock nanoseconds of the last {@link #compile(Set)} call, excluding the
     * one-time {@link #index()} cost. {@code 0} before the first compile.
     *
     * <p>Measured around reading the source files and ECJ's compile, which is the
     * duration a benchmark wants to attribute to "recompile the changed files".
     */
    public long lastCompileNanos() {
        return lastCompileNanos;
    }

    /** Nanoseconds of the last {@link #index()} call ({@code 0} before the first). */
    public long lastIndexNanos() {
        return lastIndexNanos;
    }

    /** The problems of the last compile, as ECJ reported them; empty before the first and after a clean one. */
    public List<CompileProblem> lastProblems() {
        return lastProblems;
    }

    /** ECJ's phase split of the last {@link #compile(Set)} call; {@link PhaseTimings#NONE} before the first. */
    /**
     * Persists the dependency type index to this file and loads it on the next run when the JAR set is
     * unchanged; see {@link CachingNameEnvironment#useIndexCache(Path)}.
     */
    public void useNameIndexCache(Path file) {
        nameEnvironment.useIndexCache(file);
    }

    /**
     * Parses the files and returns, for each, the type names its syntax tree mentions — without resolving anything.
     *
     * <p>This is the dependency input a layered build needs before it has any class files. It is available only on
     * the patched ECJ (see {@link CustomEcj}); on the upstream release it returns {@code null}, and the caller keeps
     * its single-batch behaviour.</p>
     *
     * <p>A parser instance serves one unit at a time, so the set is split into chunks and scanned on a pool: each
     * chunk has its own compiler and therefore its own parser, and the maps are merged afterwards. Measured on a
     * 3,042-file module: 927 ms on one thread, which is the cost a clean build pays for a dependency order it can
     * then use.</p>
     *
     * @return the type names per source file, or {@code null} when the compiler has no parse-only entry point
     */
    public java.util.Map<Path, java.util.Set<String>> scanDependencies(java.util.Set<Path> files) {
        if (!CustomEcj.supportsDependencyScan()) {
            return null;
        }
        int threads = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
        int chunks = Math.max(1, Math.min(threads, files.size() / 200));
        try {
            java.util.List<Path> ordered = new java.util.ArrayList<>(files);
            java.util.List<java.util.Set<Path>> parts = new java.util.ArrayList<>(chunks);
            for (int chunk = 0; chunk < chunks; chunk++) {
                parts.add(new java.util.LinkedHashSet<>());
            }
            for (int index = 0; index < ordered.size(); index++) {
                parts.get(index % chunks).add(ordered.get(index));
            }
            java.util.Map<Path, java.util.Set<String>> byPath =
                    new java.util.concurrent.ConcurrentHashMap<>();
            if (chunks == 1) {
                scanChunk(parts.get(0), byPath);
            } else {
                java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(chunks,
                        runnable -> {
                            Thread thread = new Thread(runnable, "jcodebuddy-scan");
                            thread.setDaemon(true);
                            return thread;
                        });
                try {
                    java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>(chunks);
                    for (java.util.Set<Path> part : parts) {
                        futures.add(pool.submit(() -> {
                            try {
                                scanChunk(part, byPath);
                            } catch (Exception failure) {
                                throw new RuntimeException(failure);
                            }
                        }));
                    }
                    for (java.util.concurrent.Future<?> future : futures) {
                        future.get();
                    }
                } finally {
                    pool.shutdownNow();
                }
            }
            return byPath;
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | InterruptedException
                | java.util.concurrent.ExecutionException unavailable) {
            lastErrors = java.util.List.of("dependency scan unavailable: " + messageOf(unavailable));
            return null;
        }
    }

    /** Scans one chunk with its own compiler, so its parser has one unit at a time. */
    private void scanChunk(java.util.Set<Path> files, java.util.Map<Path, java.util.Set<String>> into)
            throws ReflectiveOperationException, java.io.IOException {
        java.util.List<SourceUnit> units = new java.util.ArrayList<>(files.size());
        for (Path file : files) {
            units.add(new SourceUnit(file, rootFor(file), null));
        }
        PhaseCompiler compiler = new PhaseCompiler(countingEnvironment(), errorPolicy, options, classFileWriter,
                problemFactory);
        compiler.useSingleThread = true;
        Object raw = compiler.getClass()
                .getMethod("parseOnly", org.eclipse.jdt.internal.compiler.env.ICompilationUnit[].class)
                .invoke(compiler, (Object) units.toArray(new SourceUnit[0]));
        for (Map.Entry<?, ?> entry : ((java.util.Map<?, ?>) raw).entrySet()) {
            @SuppressWarnings("unchecked")
            java.util.Set<String> names = (java.util.Set<String>) entry.getValue();
            into.put(Path.of(String.valueOf(entry.getKey())).toAbsolutePath().normalize(), names);
        }
    }

    /** The type keys the last compile resolved, to hand back to {@link #preloadTypes} on a later build. */
    public java.util.Set<String> resolvedTypes() {
        return nameEnvironment.answeredTypes();
    }

    /**
     * Reads these type keys' bytes into the caches before the next compile, on a pool; see
     * {@link CachingNameEnvironment#preload}. Called with the previous build's {@link #resolvedTypes()}.
     */
    public void preloadTypes(java.util.Collection<String> typeKeys) {
        nameEnvironment.preload(typeKeys);
    }
    /** How many filesystem probes the last compile's lookups caused; a clean build should keep this near zero. */
    /** How many class files the writer reported to the environment in the last compile. */
    public long lastWrittenCount() {
        return nameEnvironment.writtenCount();
    }

    public long lastLookupProbes() {
        return nameEnvironment.lookupProbes();
    }

    /** Per-step profile of the lookup path for the last compile; see {@link CachingNameEnvironment}. */
    public String lastLookupProfile() {
        return nameEnvironment.lookupProfile();
    }

    /** The name lookups of the last compile, with their cost; the counters reset per compile. */
    public CountingNameEnvironment.FindStats lastFindStats() {
        return counting == null ? CountingNameEnvironment.FindStats.NONE : counting.stats();
    }

    private INameEnvironment countingEnvironment() {
        if (counting == null) {
            counting = new CountingNameEnvironment(nameEnvironment);
        }
        counting.reset();
        return counting;
    }

    public PhaseTimings lastPhaseTimings() {
        return lastPhaseTimings;
    }

    /** What the last {@link #compile(Set)} call produced and wrote; {@link WriteStats#NONE} before the first. */
    public WriteStats lastWriteStats() {
        return lastWriteStats;
    }

    /**
     * The file I/O of the last {@link #compile(Set)} call: sources read and class files written.
     *
     * <p>Measured so a benchmark can say how much of a build is I/O rather than compiler work — the numbers a
     * decision about caching source bytes in RAM, memory-mapping an index, or skipping the "identical" read
     * depends on. They are per call and per thread; a caller summing runs adds them with
     * {@link IoStats#plus}.</p>
     */
    public IoStats lastIoStats() {
        return lastIoStats;
    }

    /**
     * Whether ECJ runs its serial unit loop ({@code true}, the default) or its worker-thread path.
     *
     * <p>{@code false} makes ECJ process units on a worker thread while the calling thread accepts
     * results, which is what the batch compiler does by default. It changes no diagnostics and no class
     * bytes; it is a scheduling choice, exposed so a benchmark can measure it rather than assume it.</p>
     */
    public void setUseSingleThread(boolean useSingleThread) {
        this.useSingleThread = useSingleThread;
    }

    /** The current ECJ unit-loop scheduling choice; see {@link #setUseSingleThread(boolean)}. */
    public boolean isUseSingleThread() {
        return useSingleThread;
    }

    /**
     * Diagnostics of the last {@link #compile(Set)} call: empty on success, one entry
     * per error otherwise. Each entry is {@code "&lt;file&gt;:&lt;line&gt;  &lt;message&gt;"}
     * for an ECJ problem, or a read/write failure message. The returned list is an
     * immutable snapshot and never {@code null}.
     */
    public List<String> lastErrors() {
        return lastErrors;
    }

    /** Approximate heap use of the shared dependency/JDK index and hot class cache. */
    public CompilerMemory memoryStats() {
        return nameEnvironment.memoryStats();
    }

    // ── Options ───────────────────────────────────────────────────────────────

    /**
     * Builds the ECJ options used for every compile. They are tuned for the
     * incremental case:
     * <ul>
      *   <li>the caller's source/compliance and target levels, so a module a build compiles at 17 is neither held
      *       to 25 nor emitted as 25 bytecode; {@link #ecjVersion} maps the feature number to ECJ's spelling</li>
     *   <li>Warnings disabled, since each one costs an extra analysis pass and this
     *       compiler's contract is "did it compile", not "is it tidy".</li>
     *   <li>Annotation processing and doc-comment parsing disabled
     *       ({@code -proc:none} and no Javadoc work).</li>
     *   <li>Line numbers, source file and local variable attributes kept, so compiled
     *       classes remain debuggable.</li>
     * </ul>
     */
    private static CompilerOptions buildOptions(int sourceFeature, int targetFeature) {
        Map<String, String> settings = new HashMap<>();

        String source = ecjVersion(sourceFeature);
        String target = ecjVersion(targetFeature);
        settings.put(CompilerOptions.OPTION_Source, source);
        settings.put(CompilerOptions.OPTION_Compliance, source);
        settings.put(CompilerOptions.OPTION_TargetPlatform, target);
        settings.put(CompilerOptions.OPTION_Encoding, "UTF-8");

        // Annotation processing: the equivalent of -proc:none.
        settings.put(CompilerOptions.OPTION_Process_Annotations, CompilerOptions.DISABLED);

        // Debug attributes (kept for IDE/debugger integration).
        settings.put(CompilerOptions.OPTION_LineNumberAttribute, CompilerOptions.GENERATE);
        settings.put(CompilerOptions.OPTION_SourceFileAttribute, CompilerOptions.GENERATE);
        settings.put(CompilerOptions.OPTION_LocalVariableAttribute, CompilerOptions.GENERATE);

        // Null analysis.
        settings.put(CompilerOptions.OPTION_ReportNullReference, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportPotentialNullReference, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportRedundantNullCheck, CompilerOptions.IGNORE);

        // Unused-code warnings.
        settings.put(CompilerOptions.OPTION_ReportUnusedImport, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportUnusedLocal, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportUnusedPrivateMember, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportUnusedDeclaredThrownException, CompilerOptions.IGNORE);

        // Dead code.
        settings.put(CompilerOptions.OPTION_ReportDeadCode, CompilerOptions.IGNORE);

        // Generics / raw types.
        settings.put(CompilerOptions.OPTION_ReportUncheckedTypeOperation, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportRawTypeReference, CompilerOptions.IGNORE);

        // Deprecation.
        settings.put(CompilerOptions.OPTION_ReportDeprecation, CompilerOptions.IGNORE);

        // Style warnings.
        settings.put(CompilerOptions.OPTION_ReportUnnecessaryElse, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportFieldHiding, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportLocalVariableHiding, CompilerOptions.IGNORE);

        // Javadoc parsing overhead.
        settings.put(CompilerOptions.OPTION_DocCommentSupport, CompilerOptions.DISABLED);
        settings.put(CompilerOptions.OPTION_ReportMissingJavadocComments, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_ReportMissingJavadocTags, CompilerOptions.IGNORE);

        // Suppress whatever warning is left.
        settings.put(CompilerOptions.OPTION_SuppressWarnings, CompilerOptions.ENABLED);

        return new CompilerOptions(settings);
    }

    /**
     * ECJ's version string for a Java feature number: {@code 1.N} through 8 (ECJ's spelling of Java 8 and below),
     * the plain {@code N} from 9 on. ECJ 3.46 recognises 1.3 through 26, so every level a reactor or a module's
     * POM names within that range maps cleanly; a number outside it is ECJ's to reject, not silently rounded.
     */
    static String ecjVersion(int javaFeature) {
        return javaFeature <= 8 ? "1." + javaFeature : String.valueOf(javaFeature);
    }

    /**
     * The class file major version a Java feature number emits: 44 plus the feature (Java 8 -> 52, Java 17 -> 61,
     * Java 21 -> 65, Java 25 -> 69). ECJ writes this number into bytes 6-7 of every class file it emits for the
     * target; callers that report or verify a build's decided output version use it so the report and the bytecode
     * cannot disagree about the mapping.
     */
    public static int classFileMajorVersion(int javaFeature) {
        return 44 + javaFeature;
    }

    // ── Classpath helper ──────────────────────────────────────────────────────

    /**
     * Builds a classpath string that puts {@code binDir} first (so types compiled by
     * an earlier run resolve from the project before any dependency JAR), then the
     * current {@code java.class.path}, then the extra entries.
     *
     * <p>Empty entries are skipped: an empty classpath element means "the current
     * directory" to some tools, which is never what a compiler's classpath should
     * silently pick up.
     *
     * @param binDir         the compiler output directory
     * @param extraClasspath additional entries, or {@code null}
     */
    public static String buildClasspath(Path binDir, List<String> extraClasspath) {
        Objects.requireNonNull(binDir, "binDir");
        StringBuilder classpath = new StringBuilder(binDir.toAbsolutePath().toString());
        String runtimeClasspath = System.getProperty("java.class.path", "");
        if (!runtimeClasspath.isEmpty()) {
            classpath.append(File.pathSeparatorChar).append(runtimeClasspath);
        }
        if (extraClasspath != null) {
            for (String entry : extraClasspath) {
                if (entry == null || entry.isEmpty()) {
                    continue;
                }
                classpath.append(File.pathSeparatorChar).append(entry);
            }
        }
        return classpath.toString();
    }

    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isEmpty() ? throwable.toString() : message;
    }
}
