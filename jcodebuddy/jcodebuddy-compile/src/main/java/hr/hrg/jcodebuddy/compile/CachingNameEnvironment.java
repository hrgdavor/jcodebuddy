// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * A persistent {@link INameEnvironment} that indexes dependency type locations and reads class bytes
 * on demand, after a one-time {@link #index()} call.
 *
 * <h2>Why this exists</h2>
 * ECJ's {@code BatchCompiler} builds a fresh name environment on every invocation,
 * which re-scans every classpath JAR on every compile. For a project with a handful
 * of Jackson and SLF4J JARs (a few thousand class files), that is tens of
 * milliseconds before ECJ parses a single source line.
 *
 * <p>The index stores entry locations, not class bytes; classes are read on demand and kept in a
 * bounded LRU hot cache.</p>
 *
 * <h2>Type resolution order</h2>
 * <ol>
 *   <li>{@link #setSourceUnits(SourceUnit[]) Source units} currently being compiled
 *       (so units in one batch can resolve each other).</li>
 *   <li>The bin directory — classes written by earlier compiles of this project.
 *       Their parsed readers are cached across compiles and invalidated when a pass writes
 *       the class, so a class replaced by the previous compile is the one that is seen.</li>
 *   <li>The JAR type index — entry locations; class bytes are read on demand from the JAR and cached
 *       only in a bounded hot set.</li>
 *   <li>JDK class files, read on demand through the {@link Module} that owns the
 *       package (a {@code .class} resource is never encapsulated) and cached from
 *       then on. This deliberately does not depend on a class loader: under a test
 *       runner or another launcher the system loader may be a custom one that does
 *       not serve JDK module resources.</li>
 *   <li>Any other class the system or context class loader can answer for.</li>
 * </ol>
 *
 * <h2>Package discovery</h2>
 * {@link #isPackage} answers from:
 * <ul>
 *   <li>The prefix packages of every class found in every indexed JAR.</li>
 *   <li>Every package exposed by the JDK modules in {@link ModuleLayer#boot()}, so a
 *       JDK package needs no I/O and no class load.</li>
 *   <li>A directory probe of the bin directory, for packages this project compiled
 *       itself — they are not in any JAR and must still be recognised when a source
 *       imports them.</li>
 * </ul>
 *
 * <h2>Thread safety</h2>
 * Not thread-safe by design. An incremental compile is a single-threaded operation;
 * the caches are mutable and the source-unit map is replaced per compile.
 */
final class CachingNameEnvironment implements INameEnvironment, AutoCloseable {

    private static final Logger log = System.getLogger(CachingNameEnvironment.class.getName());

    /** Whether the output directory is known to hold no classes, so its stat can be skipped. */
    private volatile boolean binEmpty;

    /** Tells the environment that the output directory is empty; see {@link #binEmpty}. */
    void setBinEmpty(boolean binEmpty) {
        this.binEmpty = binEmpty;
    }

    /** Whether a lookup the index and the JDK cannot answer is still offered to the class loaders. */
    private static final boolean LOADER_FALLBACK =
            Boolean.parseBoolean(System.getProperty("jcodebuddy.compile.loaderFallback", "false"));

    /** Dependency JAR files to index; directories are probed through the filesystem. */
    private final List<File> jarFiles = new ArrayList<>();

    /** Classpath directories (module outputs, exploded libraries); classes are read on demand. */
    private final List<Path> classDirectories = new ArrayList<>();

    /**
     * The expensive half: JAR/JDK class bytes and package information. Several compilers over the same
     * project classpath share one instance; the per-compiler {@link CachingNameEnvironment} keeps only
     * its output directory and current source units.
     */
    static final class SharedIndex {
        private static final long MAX_JAR_CACHE_BYTES =
                Long.getLong("jcodebuddy.compile.jarCacheBytes", 32L * 1024 * 1024);
        private final Map<String, JarLocation> jarTypes = new HashMap<>();
        /**
         * Open archives, one per jar, reused for every class read of the compile. Opening a JarFile parses its
         * central directory; doing that per resolved class cost hundreds of milliseconds on a large module.
         * Closed by {@link #cleanup()} so no handle outlives the compile.
         */
        private final Map<File, java.util.zip.ZipFile> openArchives = new java.util.concurrent.ConcurrentHashMap<>();
        /** Type names that were probed against every classpath directory and were not there. */
        private final java.util.Set<String> notInDirectories = new java.util.HashSet<>();
        /** Types already proven absent from the JDK modules, so a miss is a set lookup rather than a probe. */
        private final java.util.Set<String> notInJdk = new java.util.HashSet<>();
        /** Types already proven absent from every fallback loader. */
        private final java.util.Set<String> notInClassLoader = new java.util.HashSet<>();
        /**
         * Parsed class files, by type key. Constructing a {@link ClassFileReader} is the expensive half of
         * answering a lookup — it decodes the constant pool and the whole class structure — and on a large module
         * the same ~1,500 types are resolved by every build, so the readers are kept with the environment instead
         * of being rebuilt for each compile. Capped so an unusual classpath cannot grow without limit.
         *
         * <p>Only the IMMUTABLE sources land here: {@code toAnswer} serves JAR entries, nested-type spellings of
         * them, JDK module classes and loader-fallback classes — none of which can change under a build. The
         * mutable output-directory classes live in {@link #outputReaders} instead, with the write-registry
         * staleness check that comes with them; the two caches never meet, so this one needs no check.</p>
         */
        private final java.util.Map<String, ClassFileReader> readers = new java.util.concurrent.ConcurrentHashMap<>();
        /**
         * Parsed class files from the output directories. They survive across compiles: an incremental edit
         * rewrites only a handful of classes, and re-reading every referenced class for each edit was the measured
         * cost of the resolve phase.
         *
         * <p>These are the mutable classes: recompiling one replaces its bytes. Two invariants keep a cached reader
         * correct. At the write of this module's own classes, {@link #markWritten} replaces the entry of every class
         * a pass writes with a reader parsed from the bytes just written. Across modules — a module's classpath
         * carries its siblings' output directories, whose files this index never sees written — the lookup checks
         * the entry against the build-wide {@link WriteRegistry} before serving it (see {@link #readerSeq}): if any
         * module recorded a write for the type since this index last observed its on-disk state, the entry is
         * dropped and the class file is re-read. A class whose source did not change keeps its valid reader: within
         * the incremental model a class file changes only when its source is recompiled.</p>
         */
        private final java.util.Map<String, ClassFileReader> outputReaders =
                new java.util.concurrent.ConcurrentHashMap<>();
        /**
         * Per-type write-sequence observations for {@link #outputReaders}: the {@link WriteRegistry#lastWrittenSeq}
         * value as of when this index LAST observed the type's state — by reading its class file from disk (the miss
         * path of {@code readClassFile}) or by writing it itself ({@link #markWritten}). A lookup serves the cached
         * reader only while the registry holds no higher sequence number for the type; a higher number means some
         * module wrote the type since this observation, and the entry is stale.
         *
         * <p>An entry exists only for a type this index has actually cached, and leaves with the reader when the
         * entry is invalidated or the cache is reset ({@link CachingNameEnvironment#setOutputDirectories}).</p>
         */
        private final java.util.Map<String, Long> readerSeq = new java.util.concurrent.ConcurrentHashMap<>();
        private static final int MAX_READERS = 8_000;
        /**
         * Each classpath directory's type keys, listed once per compile and cleared by {@link #cleanup()}.
         *
         * <p>A directory entry answered by a stat per lookup is what a 3,042-file cold build measured: the directory
         * step was reached 31,256 times and the first lookup of every distinct absent key paid one stat, i.e. about
         * thirty thousand of them. One walk per directory replaces all of it, and clearing it per compile keeps it
         * fresh for the classes an earlier group wrote into a shared output directory.</p>
         */
        private final java.util.Map<Path, java.util.Set<String>> directoryTypes =
                new java.util.concurrent.ConcurrentHashMap<>();
        /** Where the lookup time of a cold compile goes: class-file parsing and the nested-type probe. */
        private long parseNanos;
        private long nestedNanos;
        /** How many times a lookup touched the filesystem, and how often a cached reader answered. */
        private long diskProbes;
        private long readerHits;
        private long writtenCalls;
        /** Probes per call site. */
        private long probesBin;
        private long probesDirs;
        /** Stat probes the declared-output fallback makes per lookup — filesystem calls {@code diskProbes} never sees. */
        private long dirStats;
        /** Listings built for non-declared classpath directories, and the time those walks took. */
        private long dirListings;
        private long dirListNanos;
        /** Classpath directories this build writes to; never served from a cached listing. */
        private final java.util.Set<Path> outputDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /**
         * The directory keys of {@link #outputDirectories}, rebuilt by {@code setOutputDirectories}: the
         * declared-output question is a set lookup on the lookup path, not a walk rebuilding each key per
         * visit (latency round 2, thread C). bin/ is deliberately not in it — binDir belongs to the
         * environment, not to the shared index — and the environment compares its own {@code binKey} first.
         */
        private final java.util.Set<String> declaredOutputKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /**
         * The type keys this build wrote into each output directory, and whether those directories started empty.
         * A clean build deletes every output first, so a key that is not here cannot exist: that is what removes the
         * per-lookup filesystem probe (30k probes, ~3 s of a clean build's resolve) without the stale-listing hazard
         * of an earlier attempt.
         */
        private final java.util.Map<Path, java.util.Set<String>> writtenOutputs =
                new java.util.concurrent.ConcurrentHashMap<>();
        /** How often each step of the lookup path was reached: source, bin, directories, jar, jdk, loader. */
        private final long[] stepReached = new long[6];
        /** How often a step produced the answer. */
        private final long[] stepAnswered = new long[6];
        /**
         * Where the lookup wall time goes, per step (latency round 2, thread C): the counts above say how
         * often a step ran, the nanos say what a step cost — the split the profile line was missing, so the
         * dominant step of a single-file pass's finds could be found by measurement instead of guessed.
         * One clock read per step transition in {@link #findByKey}; the same single-threaded discipline as
         * the counters beside it.
         */
        private final long[] stepNanos = new long[6];
        /** Lookups rescued by rewriting a nested type's compound key into its binary {@code Outer$Inner} form. */
        private long nestedRescued;
        /**
         * The type keys this environment has answered, in the order they were asked. A build resolves very nearly
         * the same set as the build before it, so this set is the prefetch list for the next build: loading those
         * bytes up front overlaps the I/O with parsing instead of paying it inside resolve.
         */
        private final java.util.Set<String> answeredTypes = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** Package probes answered per compile; cleared by {@link #cleanup()}. */
        private final Map<String, Boolean> packageProbes = new HashMap<>();
        /** The signature the persisted index was written for, or null when it was just rebuilt. */
        private String persistedSignature;
        private final LinkedHashMap<String, byte[]> jarBytes = new LinkedHashMap<>(256, 0.75f, true);
        private long jarBytesSize;
        private final Map<String, byte[]> jdkTypeCache = new HashMap<>();
        private long jdkBytesSize;
        private final Set<String> packageSet = new HashSet<>();
        private final Map<String, Module> packageModules = new HashMap<>();
        private boolean indexed;

        private byte[] cachedJarType(String typeKey) {
            return jarBytes.get(typeKey);
        }

        private void rememberJdkType(String typeKey, byte[] bytes) {
            byte[] previous = jdkTypeCache.put(typeKey, bytes);
            if (previous != null) {
                jdkBytesSize -= previous.length;
            } else {
                jdkIndexBytes += 48 + 2L * typeKey.length();
            }
            jdkBytesSize += bytes.length;
        }

        /**
         * The index's approximate heap cost, maintained incrementally instead of walked per call (latency
         * round 2, thread A): the per-pass {@code memoryReport} stage measured 7.8 ms for the walk of
         * 153,493 types — half a warm pass — and the index only changes while {@link #recomputeJarIndexBytes}
         * runs (indexing) and when the package and JDK caches fill, so the counters move with those
         * mutations and {@link #memoryStats} stays O(1). Same formula, same constants as the walk this
         * replaced; an estimate, not a measurement.
         */
        private long jarIndexBytes;
        private long packageBytes;
        private long jdkIndexBytes;

        /** Charges a package's entry cost; returns true when the package was new to the set. */
        private boolean addPackage(String packagePath) {
            if (packageSet.add(packagePath)) {
                packageBytes += 40 + 2L * packagePath.length();
                return true;
            }
            return false;
        }

        /** One walk of the JAR index — runs when the index is (re)built, never per pass. */
        private void recomputeJarIndexBytes() {
            long total = 0;
            for (Map.Entry<String, JarLocation> entry : jarTypes.entrySet()) {
                total += 48 + 2L * entry.getKey().length();
                total += 96 + 2L * entry.getValue().entryName().length();
            }
            jarIndexBytes = total;
        }

        private CompilerMemory memoryStats() {
            // The module→package map is filled at index time and read-only afterwards; its size is an
            // O(1) term, charged live so the formula stays the one the per-pass walk used.
            long estimated = jarBytesSize + jdkBytesSize + jarIndexBytes + packageBytes + jdkIndexBytes
                    + packageModules.size() * 64L;
            return new CompilerMemory(jarTypes.size(), jarBytesSize, jdkBytesSize, estimated);
        }

        private void rememberJarType(String typeKey, byte[] bytes) {
            byte[] previous = jarBytes.put(typeKey, bytes);
            if (previous != null) {
                jarBytesSize -= previous.length;
            }
            jarBytesSize += bytes.length;
            // The JAR is the backing store; this map is only a bounded hot set. Evict in access order
            // until the budget is met, so a large classpath cannot pin every dependency class in heap.
            var iterator = jarBytes.entrySet().iterator();
            while (jarBytesSize > MAX_JAR_CACHE_BYTES && iterator.hasNext()) {
                Map.Entry<String, byte[]> eldest = iterator.next();
                if (eldest.getKey().equals(typeKey)) {
                    continue;
                }
                jarBytesSize -= eldest.getValue().length;
                iterator.remove();
            }
        }
    }

    private record JarLocation(File jar, String entryName) {
    }

    /**
     * A snapshot of the shared counters taken at {@link #beginCompile()}. {@link #lookupProfile()} reports the
     * difference from it, so the profile line describes the compile that just ran instead of the whole life of
     * the index. The counters themselves stay cumulative — {@link #lookupProbes()}, {@link #readerHitCount()}
     * and friends read them as they are, and their tests assert cumulative values.
     */
    private record CounterBaseline(long[] stepReached, long[] stepAnswered, long[] stepNanos,
                                   long diskProbes, long readerHits, long writtenCalls,
                                   long probesBin, long probesDirs, long parseNanos,
                                   long nestedNanos, long nestedRescued, long dirStats, long dirListings,
                                   long dirListNanos) {

        static final CounterBaseline EMPTY =
                new CounterBaseline(new long[6], new long[6], new long[6], 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        static CounterBaseline capture(SharedIndex s) {
            return new CounterBaseline(s.stepReached.clone(), s.stepAnswered.clone(), s.stepNanos.clone(),
                    s.diskProbes, s.readerHits, s.writtenCalls, s.probesBin, s.probesDirs, s.parseNanos,
                    s.nestedNanos, s.nestedRescued, s.dirStats, s.dirListings, s.dirListNanos);
        }
    }

    private volatile CounterBaseline counterBaseline = CounterBaseline.EMPTY;

    /** Difference from the {@link #counterBaseline} snapshot, clamped: a full reset may overtake the snapshot. */
    private static long since(long base, long current) {
        return Math.max(0L, current - base);
    }

    private final SharedIndex shared;

    /**
     * The build-wide write registry this environment records its writes in and checks its cached readers against.
     * Defaults to a private registry — correct within one environment, but blind to the writes of every other
     * module — so a multi-module build must hand every environment of the build the SAME instance via
     * {@link #setWriteRegistry}; the plugin creates one per project and passes it to every compiler it makes.
     */
    private volatile WriteRegistry registry = new WriteRegistry();

    /**
     * Hands this environment the build-wide {@link WriteRegistry}: one instance per project, shared by every
     * module's environment, so a class file one module writes invalidates the cached readers of its siblings
     * instead of only the writer's own index.
     *
     * <p>Set before the first lookup or write: replacing the registry after writes have been recorded severs this
     * environment's observations from the ones that made them, and a stale reader could be served.</p>
     */
    void setWriteRegistry(WriteRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** The output directory of the project; also a source of already-compiled types. */
    private final Path binDir;

    /** bin/'s directory key: built once, because the lookup path compares against it on every visit. */
    private final String binKey;

    /** Source units of the compile in progress, keyed by internal type name. */
    private Map<String, SourceUnit> sourceUnits = Collections.emptyMap();

    /** Where the index is persisted between runs, or null for an in-memory-only environment. */
    private Path indexCache;

    /**
     * Persists the index to this file and loads it on the next {@link #index()} when the JAR set is
     * unchanged. Optional: without it the index is rebuilt from the JARs each run (the measured cost).
     */
    void useIndexCache(Path file) {
        this.indexCache = file;
    }

    /**
     * @param classpathString effective {@code -cp} string (JARs and directories),
     *                        typically {@code java.class.path} plus extra entries
     * @param binDir          the output directory whose classes are part of type
     *                        resolution
     */
    CachingNameEnvironment(String classpathString, Path binDir) {
        this(classpathString, binDir, new SharedIndex());
    }

    CachingNameEnvironment(String classpathString, Path binDir, SharedIndex shared) {
        this.binDir = Objects.requireNonNull(binDir, "binDir").toAbsolutePath().normalize();
        this.binKey = dirKey(this.binDir);
        this.shared = Objects.requireNonNull(shared, "shared");
        String classpath = classpathString == null ? "" : classpathString;
        for (String entry : classpath.split(Pattern.quote(File.pathSeparator))) {
            String candidate = entry.trim();
            if (candidate.isEmpty()) {
                continue;
            }
            File file = new File(candidate);
            if (file.isFile() && (candidate.endsWith(".jar") || candidate.endsWith(".zip"))) {
                jarFiles.add(file);
            } else if (file.isDirectory()) {
                classDirectories.add(file.toPath().toAbsolutePath().normalize());
            }
            // Directories (including the bin directory) are checked through the filesystem.
        }
    }

    /**
     * Scans every indexed JAR's central directory, records each class's type name and entry location,
     * records package paths, and enumerates every package of every JDK module in {@link ModuleLayer#boot()}.
     * Class bytes are not loaded here; they are read from their JAR on first use.
     *
     * <p>Idempotent, and cheap after the first call. Nothing here is re-done per compile.</p>
     */
    void index() {
        if (shared.indexed) {
            return;
        }
        shared.indexed = true;
        // The index being (re)built means the classpath is new or was re-created after a change
        // (close() resets this flag); the negatives for the immutable steps start from scratch with it.
        // Within one index's life they survive every compile (latency plan, Phase 2 item 1).
        shared.notInJdk.clear();
        shared.notInClassLoader.clear();
        long startedAt = System.nanoTime();
        if (loadPersistedIndex()) {
            shared.recomputeJarIndexBytes();
            return;
        }
        int typeCount = scanJarsInParallel();
        int packageCount = registerJdkPackages();
        savePersistedIndex();
        shared.recomputeJarIndexBytes();
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        log.log(Level.DEBUG, "indexed " + typeCount + " dependency types from " + jarFiles.size()
                + " JARs and " + packageCount + " JDK packages in " + elapsedMillis + " ms");
    }

    /**
     * Registers every package of every boot-layer module, with its prefix packages and owning module.
     *
     * <p>Prefix packages matter: resolving `java.lang.Object` first asks `isPackage("java")`, then
     * `isPackage("java.lang")`. Without the prefixes ECJ treats `java` as a type name and never resolves
     * Object.</p>
     */
    private int registerJdkPackages() {
        int added = 0;
        for (Module module : ModuleLayer.boot().modules()) {
            for (String packageName : module.getPackages()) {
                String packagePath = packageName.replace('.', '/');
                if (shared.addPackage(packagePath)) {
                    added++;
                }
                registerPackagePath(packagePath);
                shared.packageModules.putIfAbsent(packagePath, module);
            }
        }
        return added;
    }

    boolean isIndexed() {
        return shared.indexed;
    }

    /**
     * The JAR set the persisted index belongs to: absolute path, size and modification time of every JAR.
     * A JAR that is rebuilt or replaced changes this string, so the stale index is ignored rather than
     * trusted.
     */
    private String jarSignature() {
        StringBuilder signature = new StringBuilder();
        for (File jar : jarFiles) {
            signature.append(jar.getAbsolutePath()).append('|').append(jar.length()).append('|')
                    .append(jar.lastModified()).append('\n');
        }
        return signature.toString();
    }

    /** Loads the index when the persisted one matches this JAR set; false means "rebuild it". */
    private boolean loadPersistedIndex() {
        if (indexCache == null || !Files.isRegularFile(indexCache)) {
            return false;
        }
        long startedAt = System.nanoTime();
        String expected = "signature=" + jarSignature().replace("\n", "\\n");
        int count = 0;
        try (var reader = Files.newBufferedReader(indexCache, java.nio.charset.StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null || !header.equals(expected)) {
                return false;
            }
            String line;
            while ((line = reader.readLine()) != null) {
                int firstTab = line.indexOf('\t');
                int secondTab = line.lastIndexOf('\t');
                if (firstTab <= 0 || secondTab <= firstTab) {
                    continue;
                }
                String typeKey = line.substring(0, firstTab);
                File jar = new File(line.substring(firstTab + 1, secondTab));
                String entryName = line.substring(secondTab + 1);
                shared.jarTypes.put(typeKey, new JarLocation(jar, entryName));
                registerPackage(typeKey);
                count++;
            }
        } catch (IOException | RuntimeException unreadable) {
            log.log(Level.DEBUG, "ignoring unreadable name index " + indexCache + ": " + unreadable);
            return false;
        }
        registerJdkPackages();
        shared.persistedSignature = expected;
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        log.log(Level.DEBUG, "loaded " + count + " dependency types from " + indexCache + " in "
                + elapsedMillis + " ms");
        return true;
    }

    /** Writes the index for the next run, atomically, only when it was rebuilt for a new JAR set. */
    private void savePersistedIndex() {
        if (indexCache == null || indexCache.getParent() == null) {
            return;
        }
        long startedAt = System.nanoTime();
        String signature = "signature=" + jarSignature().replace("\n", "\\n");
        try {
            Files.createDirectories(indexCache.getParent());
            Path temporary = indexCache.resolveSibling(indexCache.getFileName() + ".tmp");
            try (var writer = Files.newBufferedWriter(temporary, java.nio.charset.StandardCharsets.UTF_8)) {
                writer.write(signature);
                writer.newLine();
                for (var entry : shared.jarTypes.entrySet()) {
                    JarLocation location = entry.getValue();
                    writer.write(entry.getKey());
                    writer.write('\t');
                    writer.write(location.jar().getAbsolutePath());
                    writer.write('\t');
                    writer.write(location.entryName());
                    writer.newLine();
                }
            }
            Files.move(temporary, indexCache, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
            log.log(Level.DEBUG, "wrote " + shared.jarTypes.size() + " dependency types to " + indexCache
                    + " in " + elapsedMillis + " ms");
        } catch (IOException failed) {
            log.log(Level.DEBUG, "could not write name index " + indexCache + ": " + failed);
        }
    }

    /** Approximate heap use of the shared index; see {@link CompilerMemory}. */
    CompilerMemory memoryStats() {
        return shared.memoryStats();
    }

    /**
     * Injects the source units of the compile in progress so they can resolve each
     * other's types (e.g. {@code Main} referencing {@code Helper} in the same batch).
     * Must be called before each {@code Compiler.compile()}.
     */
    /**
     * Declares the directories this build writes to, so no listing of them is ever trusted.
     *
     * <p>The plugin compiles module by module into its own output directories; a later module reads an earlier
     * one's directory through its classpath. Those directories change during the build, and a cached listing is how
     * a clean build ended up resolving against an empty directory.</p>
     */
    /**
     * Records a class file this build wrote, with its bytes.
     *
     * <p>Both the bytes and the parsed reader are cached, so a later lookup for this type is answered from memory —
     * no stat, no read, no re-parse. This is the difference between "the file is where we put it" and "we already
     * know what is in it".</p>
     *
     * <p>This is also the reader cache's invalidation point for this module's own classes: the entry for this type
     * is replaced by a reader parsed from the bytes just written, or removed when parsing fails, so the next lookup
     * either answers with the new structure or re-reads the file from disk. That is what lets {@link #beginCompile}
     * keep the cache across compiles without ever serving a rewritten class stale.</p>
     *
     * <p>The write is additionally recorded in the build-wide {@link WriteRegistry} ({@link #setWriteRegistry}),
     * and this index's {@code readerSeq} observation for the type is stamped with the same sequence number: the
     * writer's own next lookup is never invalidated by its own write, while every other module's environment —
     * sharing the registry — sees the bump, refuses its stale cached reader for the type, and re-reads the class
     * file from disk. The registry bump is what makes the write visible beyond this index; it is safe to fire it
     * from the writer only once the bytes are on disk, so {@link ClassFileWriter} reports a written class after
     * the file write, not before.</p>
     */
    void markWritten(Path directory, String typeKey, byte[] bytes) {
        shared.writtenCalls++;
        Path normalized = directory.toAbsolutePath().normalize();
        shared.writtenOutputs.computeIfAbsent(normalized,
                ignored -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(typeKey);
        java.util.Set<String> listed = shared.directoryTypes.get(normalized);
        if (listed != null) {
            listed.add(typeKey);
        }
        {
            // Remove before parsing: the old entry describes bytes that no longer exist on disk, and a failed parse
            // must not leave it behind to serve. The next lookup then re-reads the written file from disk.
            shared.outputReaders.remove(typeKey);
            try {
                ClassFileReader reader = new ClassFileReader(bytes, typeKey.toCharArray(), false);
                if (shared.outputReaders.size() < SharedIndex.MAX_READERS) {
                    shared.outputReaders.put(typeKey, reader);
                }
            } catch (ClassFormatException unexpected) {
                // A class file this compiler produced is well formed; a failure here is a bug worth seeing, not a
                // reason to lose the file. The lookup falls back to reading it from disk.
                log.log(Level.WARNING, "could not parse the class file just written for " + typeKey, unexpected);
            }
            // The registry bump is what makes the write visible to every other module's index; stamping this
            // index's observation with the same number keeps the writer's own cached reader from self-invalidating.
            // The directory attribution rides the same call: the registry is also where the directories step
            // asks "is this type in this output?" instead of probing the disk.
            shared.readerSeq.put(typeKey, registry.recordWrite(normalized, typeKey));
        }
    }

    void setOutputDirectories(java.util.Collection<Path> directories) {
        setOutputDirectories(directories, false);
    }

    /**
     * Declares the directories this build writes to. Presence in one is answered from the build's knowledge —
     * the written set and the registry's attribution — never from a listing or a probe.
     *
     * @param emptyAtStart kept for the callers' clean-build flag; presence no longer depends on it, because
     *                     nothing lists the outputs any more
     */
    void setOutputDirectories(java.util.Collection<Path> directories, boolean emptyAtStart) {
        shared.writtenOutputs.clear();
        // A listing taken before this declaration may be of one of these directories; it is dropped. The walk
        // that used to stand here was dead code — this method cleared directoryTypes right after building it —
        // and presence is knowledge-answered now, so there is nothing to list.
        shared.directoryTypes.clear();
        shared.outputReaders.clear();
        // The write-sequence observations leave with the readers they describe: an entry without a cached reader
        // describes nothing this index would serve.
        shared.readerSeq.clear();
        shared.outputDirectories.clear();
        shared.declaredOutputKeys.clear();
        for (Path directory : directories) {
            Path normalized = directory.toAbsolutePath().normalize();
            shared.outputDirectories.add(normalized);
            shared.declaredOutputKeys.add(dirKeyCached(normalized));
        }
    }

    /** The packages the source units of the compile in progress declare; refreshed by {@link #setSourceUnits}. */
    private final java.util.Set<String> sourcePackages = new java.util.HashSet<>();

    void setSourceUnits(SourceUnit[] units) {
        sourcePackages.clear();
        if (units == null || units.length == 0) {
            sourceUnits = Collections.emptyMap();
            return;
        }
        Map<String, SourceUnit> byTypeName = new HashMap<>(units.length * 2);
        for (SourceUnit unit : units) {
            String internalName = unit.getInternalTypeName();
            byTypeName.put(internalName, unit);
            // ECJ asks isPackage for a unit's package before it asks findType for its types; a package only
            // this compile's sources declare would otherwise read as absent.
            int slash = internalName.indexOf('/');
            while (slash > 0) {
                sourcePackages.add(internalName.substring(0, slash));
                slash = internalName.indexOf('/', slash + 1);
            }
        }
        sourceUnits = byTypeName;
    }

    // ── INameEnvironment ──────────────────────────────────────────────────────

    @Override
    public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
        return findByKey(toKey(compoundTypeName));
    }

    @Override
    public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
        return findByKey(toKey(packageName, typeName));
    }

    @Override
    public boolean isPackage(char[][] parentPackageName, char[] packageName) {
        String key = toKey(parentPackageName, packageName);
        if (key.isEmpty()) {
            return false;
        }
        // Answered from the build's knowledge, never from the disk: the index's package set (JDK and jars),
        // the packages the source units of this compile declare, and the registry's packages — every package
        // any class the build knows about lives under. The stat probe this replaced cost ~0.6 ms per package
        // per compile (79 calls ≈ 47 ms on a reference project) and was invisible to dirStats, because it never ran
        // through lookupInDirectory. Same tradeoff as the directories step: a package directory some other
        // tool wrote, that this build never compiled and never seeded, reads as absent.
        return shared.packageSet.contains(key)
                || sourcePackages.contains(key)
                || registry.isKnownPackage(key);
    }

    /** The type keys this environment has answered; the prefetch list for a later build. */
    java.util.Set<String> answeredTypes() {
        return java.util.Set.copyOf(shared.answeredTypes);
    }

    /**
     * Reads the bytes of {@code typeKeys} into the caches up front, on a pool.
     *
     * <p>This is the whole point of tracking {@link #answeredTypes()}: a build resolves very nearly the same types
     * as the build before it, so loading those few hundred class files concurrently before resolve starts is
     * cheaper than the same reads happening one by one inside it. Unknown keys are skipped, a failure is not an
     * error, and the memory stays inside the same bounded caches a lookup uses.</p>
     */
    void preload(java.util.Collection<String> typeKeys) {
        if (typeKeys == null || typeKeys.isEmpty()) {
            return;
        }
        int threads = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads,
                runnable -> {
                    Thread thread = new Thread(runnable, "jcodebuddy-preload");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>(typeKeys.size());
            for (String typeKey : typeKeys) {
                futures.add(pool.submit(() -> preloadOne(typeKey)));
            }
            for (java.util.concurrent.Future<?> future : futures) {
                future.get();
            }
        } catch (Exception failed) {
            log.log(Level.DEBUG, "preload incomplete: " + failed);
        } finally {
            pool.shutdownNow();
        }
    }

    private void preloadOne(String typeKey) {
        if (shared.jarBytes.containsKey(typeKey) || shared.jdkTypeCache.containsKey(typeKey)) {
            return;
        }
        JarLocation location = shared.jarTypes.get(typeKey);
        if (location != null) {
            byte[] bytes = readJarType(location);
            if (bytes != null) {
                shared.rememberJarType(typeKey, bytes);
            }
            return;
        }
        if (shared.packageModules.containsKey(packagePath(typeKey))) {
            byte[] bytes = loadFromModule(typeKey);
            if (bytes != null) {
                shared.rememberJdkType(typeKey, bytes);
            }
        }
    }

    /**
     * Clears everything that is only valid for one compile.
     *
     * <p>Called at the start of every compile. The jar and JDK caches are untouched — those files cannot change
     * under us.</p>
     *
     * <p>The negatives for the immutable resolution steps survive too (latency plan, Phase 2 item 1): the JDK
     * modules and the fallback loaders do not change within an environment's life, so "this type is not in them"
     * stays true across compiles — a full compile measured 30,045 misses, and each one used to re-probe every
     * compile. They are cleared when {@link #index()} rebuilds for a new classpath.</p>
     *
     * <p>The mutable output-directory negatives — {@code notInDirectories}, {@code directoryTypes},
     * {@code packageProbes} — stay per-compile: this pass writes into them. {@code outputReaders} no longer does:
     * the reader cache survives across compiles, because an incremental edit rewrites only a handful of classes
     * while every referenced class was being re-read for each one. Its staleness invariant lives at the write and
     * at the lookup instead: {@link #markWritten} invalidates (and re-caches from the written bytes) the entry of
     * every class a pass writes, and a lookup of a cached reader checks it against the build-wide {@link
     * WriteRegistry} — a class another module has written since this index last observed it is re-read, never
     * served stale, while an unchanged one keeps its valid reader. The full reset in {@link #setOutputDirectories}
     * still wipes the cache: a rebuild that re-declares its outputs is entitled to start from nothing.</p>
     *
     * <p>It also snapshots the cumulative lookup counters ({@link CounterBaseline}): {@link #lookupProfile()}
     * reports the difference from that snapshot, so the profile line describes this compile instead of the
     * whole life of the index. The counters themselves are NOT reset — {@link #lookupProbes()},
     * {@link #readerHitCount()} and friends are read as they are by callers and tests that track cache
     * behaviour across compiles.</p>
     */
    void beginCompile() {
        shared.directoryTypes.clear();
        shared.notInDirectories.clear();
        shared.packageProbes.clear();
        counterBaseline = CounterBaseline.capture(shared);
    }

    /** How many class files the writer reported, i.e. how often {@link #markWritten} ran. */
    long writtenCount() {
        return shared.writtenCalls;
    }

    /** Filesystem probes the lookups of the last compile caused. */
    long lookupProbes() {
        return shared.diskProbes;
    }

    /** Lookups answered from a cached reader rather than the filesystem; see {@link #lookupProbes()}. */
    long readerHitCount() {
        return shared.readerHits;
    }

    /** Adds this compile's measured lookup costs — differences from the {@link #counterBaseline} snapshot. */
    private void appendCosts(StringBuilder text, CounterBaseline base) {
        text.append(", probes=").append(since(base.diskProbes, shared.diskProbes))
                .append(" (bin=").append(since(base.probesBin, shared.probesBin))
                .append(", dirs=").append(since(base.probesDirs, shared.probesDirs)).append(")")
                .append(", dirStats=").append(since(base.dirStats, shared.dirStats))
                .append(", dirListings=").append(since(base.dirListings, shared.dirListings))
                .append("(").append(since(base.dirListNanos, shared.dirListNanos) / 1_000_000).append("ms)")
                .append(", readerHits=").append(since(base.readerHits, shared.readerHits))
                .append(", written=").append(since(base.writtenCalls, shared.writtenCalls));
        text.append(", parse=").append(since(base.parseNanos, shared.parseNanos) / 1_000_000)
                .append("ms, nested=").append(since(base.nestedNanos, shared.nestedNanos) / 1_000_000).append("ms");
    }

    /** One line per step of the lookup path: this compile's reached and answered counts, as deltas of the
     *  {@link #counterBaseline} snapshot — a profile line read after pass N describes pass N, not every pass
     *  the index ever ran. */
    String lookupProfile() {
        CounterBaseline base = counterBaseline;
        String[] names = {"source", "bin", "directories", "jar", "jdk", "loader"};
        StringBuilder text = new StringBuilder();
        // cold/warm: did the reader cache serve any hit during this pass — warm = at least one output-directory
        // lookup answered from outputReaders; cold = every such lookup went to disk (or there were none).
        text.append("cache=").append(since(base.readerHits, shared.readerHits) > 0 ? "warm" : "cold").append(", ");
        for (int step = 0; step < names.length; step++) {
            if (step > 0) {
                text.append(", ");
            }
            text.append(names[step]).append(" reached=").append(since(base.stepReached[step], shared.stepReached[step]))
                    .append(" answered=").append(since(base.stepAnswered[step], shared.stepAnswered[step]))
                    // Per-step wall time (latency round 2, thread C): one decimal of a millisecond, because
                    // the question this split answers — which step dominates the finds — is routinely about
                    // sub-millisecond steps, and a zero there is a finding, not an omission.
                    .append(" (").append(String.format(java.util.Locale.ROOT, "%.1f",
                            since(base.stepNanos[step], shared.stepNanos[step]) / 1_000_000.0)).append("ms)");
        }
        appendCosts(text, base);
        return text.append(", nestedRescued=").append(since(base.nestedRescued, shared.nestedRescued)).toString();
    }

    /**
     * Clears the per-compile source-unit map; the JAR cache and the package set are persistent and must
     * survive.
     *
     * <p>Not called by ECJ itself: {@code Compiler.compile()} in 3.46.100 does not invoke
     * {@code INameEnvironment.cleanup()} — the only upstream caller is the batch entry point,
     * {@code org.eclipse.jdt.internal.compiler.batch.Main}. This driver calls it where it tears down or
     * rebuilds an environment; the per-compile state that must not survive a compile is reset by
     * {@link #beginCompile()} at the start of every compile instead.</p>
     */
    @Override
    public void cleanup() {
        sourceUnits = Collections.emptyMap();
        shared.packageProbes.clear();
        shared.notInDirectories.clear();
        shared.directoryTypes.clear();
        // The JDK and loader negatives (notInJdk, notInClassLoader), the open archives and the type index are
        // deliberately kept: the classpath, the boot layer and the loaders are static for this environment's
        // lifetime, and re-probing the misses of a 3,000-file compile was the expensive half of a lookup.
        // close() releases them when the owner re-creates the environment because the classpath changed.
    }

    /** Releases every open archive; the environment is unusable afterwards. */
    @Override
    public void close() {
        for (java.util.zip.ZipFile archive : shared.openArchives.values()) {
            try {
                archive.close();
            } catch (java.io.IOException ignored) {
                // The handle is going away either way.
            }
        }
        shared.openArchives.clear();
        shared.indexed = false;
    }

    // ── Internal resolution ───────────────────────────────────────────────────

    private NameEnvironmentAnswer findByKey(String typeKey) {
        // Per-step wall time (latency round 2, thread C): one clock read per step transition, so the
        // measurement itself costs at most six nanoTime calls per find — a fraction of a microsecond
        // against the ~13 µs a find costs — and every step's share is attributable, answered or
        // fell-through. `entered` is the step's start; `now` both closes the step just left and opens
        // the next one, so a fall-through path pays one read per step, never two.
        long entered = System.nanoTime();
        // 1. A source unit of the current batch has the highest priority.
        shared.stepReached[0]++;
        SourceUnit sourceUnit = sourceUnits.get(typeKey);
        if (sourceUnit != null) {
            shared.stepAnswered[0]++;
            shared.stepNanos[0] += System.nanoTime() - entered;
            return new NameEnvironmentAnswer(sourceUnit, null);
        }
        long now = System.nanoTime();
        shared.stepNanos[0] += now - entered;
        entered = now;

        // 2. A class already compiled into bin/ — read every time on purpose, so the
        //    class file written by the previous compile is what the next one sees.
        // A stat per lookup is the whole cost of this step when the output directory is empty (a clean build,
        // a fresh benchmark run): nothing there can answer.
        shared.stepReached[1]++;
        NameEnvironmentAnswer fromBin = binEmpty ? null : lookupInBinDir(typeKey);
        if (fromBin != null) {
            shared.stepAnswered[1]++;
            shared.stepNanos[1] += System.nanoTime() - entered;
            return fromBin;
        }
        now = System.nanoTime();
        shared.stepNanos[1] += now - entered;
        entered = now;

        // 2b. A class in a classpath directory (a module output or an exploded dependency). Each type is
        // probed against the directories once: with the reactor union that is ten directories per lookup, and
        // a miss was paying all ten before the O(1) JAR map was consulted.
        shared.stepReached[2]++;
        if (!shared.notInDirectories.contains(typeKey)) {
            boolean found = false;
            for (Path directory : classDirectories) {
                NameEnvironmentAnswer fromDirectory = lookupInDirectory(directory, typeKey);
                if (fromDirectory != null) {
                    shared.stepAnswered[2]++;
                    shared.stepNanos[2] += System.nanoTime() - entered;
                    return fromDirectory;
                }
                found = true;
            }
            if (found) {
                shared.notInDirectories.add(typeKey);
            }
        }
        now = System.nanoTime();
        shared.stepNanos[2] += now - entered;
        entered = now;

        // 3. A dependency class: read it from its JAR now, then keep it in the bounded hot cache.
        shared.stepReached[3]++;
        JarLocation jarLocation = shared.jarTypes.get(typeKey);
        if (jarLocation != null) {
            byte[] jarBytes = shared.cachedJarType(typeKey);
            if (jarBytes == null) {
                jarBytes = readJarType(jarLocation);
                if (jarBytes != null) {
                    shared.rememberJarType(typeKey, jarBytes);
                }
            }
            if (jarBytes != null) {
                shared.stepAnswered[3]++;
                shared.answeredTypes.add(typeKey);
                NameEnvironmentAnswer answer = toAnswer(jarBytes, typeKey);
                shared.stepNanos[3] += System.nanoTime() - entered;
                return answer;
            }
        }

        // 3b. A nested type asked as a compound name: {"a","b","Outer","Inner"} is a/b/Outer$Inner in a jar.
        //     Trying the "$" spellings is a few map lookups and rescues the most common false miss.
        long nestedStart = System.nanoTime();
        byte[] nestedBytes = lookupNested(typeKey);
        shared.nestedNanos += System.nanoTime() - nestedStart;
        if (nestedBytes != null) {
            shared.nestedRescued++;
            shared.stepAnswered[3]++;
            NameEnvironmentAnswer answer = toAnswer(nestedBytes, typeKey);
            shared.stepNanos[3] += System.nanoTime() - entered;
            return answer;
        }
        now = System.nanoTime();
        shared.stepNanos[3] += now - entered;
        entered = now;

        // 4. A JDK type: the boot-layer module that owns its package serves the bytes. A package no module owns
        //    cannot be answered by a module probe, and a type already proven absent is not probed again — most
        //    lookups of a large compile are misses, and a probe costs far more than a set lookup.
        // The cache check stays ahead of the step's reach count, as it always was: a hit is served without
        // "reaching" the probe. Its time is step 4's, even on the hit path where stepReached stays flat.
        byte[] cachedBytes = shared.jdkTypeCache.get(typeKey);
        if (cachedBytes != null) {
            NameEnvironmentAnswer answer = toAnswer(cachedBytes, typeKey);
            shared.stepNanos[4] += System.nanoTime() - entered;
            return answer;
        }
        shared.stepReached[4]++;
        String packagePath = packagePath(typeKey);
        if (!shared.notInJdk.contains(typeKey) && shared.packageModules.containsKey(packagePath)) {
            byte[] moduleBytes = loadFromModule(typeKey);
            if (moduleBytes != null) {
                shared.rememberJdkType(typeKey, moduleBytes);
                registerPackage(typeKey);
                shared.stepAnswered[4]++;
                shared.answeredTypes.add(typeKey);
                NameEnvironmentAnswer answer = toAnswer(moduleBytes, typeKey);
                shared.stepNanos[4] += System.nanoTime() - entered;
                return answer;
            }
            shared.notInJdk.add(typeKey);
        }
        now = System.nanoTime();
        shared.stepNanos[4] += now - entered;
        entered = now;

        // 5. A last resort the class loaders can serve, off by default: measured on a large project it answered
        //    0 of 29,789 lookups while costing ~100 us each, because the jar index already covers the configured
        //    classpath and the JDK probe covers the modules. It stays available with
        //    -Djcodebuddy.compile.loaderFallback=true for a launcher whose extra classpath is not in the index.
        shared.stepReached[5]++;
        if (LOADER_FALLBACK && !shared.notInClassLoader.contains(typeKey)) {
            byte[] loadedBytes = loadViaClassLoader(typeKey);
            if (loadedBytes != null) {
                shared.rememberJdkType(typeKey, loadedBytes);
                registerPackage(typeKey);
                shared.stepAnswered[5]++;
                NameEnvironmentAnswer answer = toAnswer(loadedBytes, typeKey);
                shared.stepNanos[5] += System.nanoTime() - entered;
                return answer;
            }
            shared.notInClassLoader.add(typeKey);
        }
        // The miss path ends here: whatever wall time remained belongs to this last step.
        shared.stepNanos[5] += System.nanoTime() - entered;

        return null;
    }

    /**
     * Reads one class file from its JAR on demand. The JAR stays on disk; the OS page cache is the
     * real backing store, so only the bounded hot set in {@link SharedIndex} occupies Java heap.
     */
    /**
     * Scans every JAR in parallel and merges the per-thread maps. The index is a few hundred thousand entries on a
     * large classpath, and each thread works on a disjoint set of archives, so the merge is the only shared step.
     */
    private int scanJarsInParallel() {
        // One thread measured faster than eight for a 220-jar classpath (50-61 ms against 100-115 ms): the jar
        // scan is short enough that pool startup and merging dominate. Raise it with
        // -Djcodebuddy.compile.indexThreads=N for a classpath of thousands of jars.
        int threads = Math.max(1, Math.min(Integer.getInteger("jcodebuddy.compile.indexThreads", 1),
                Math.max(1, jarFiles.size())));
        int count = 0;
        if (threads <= 1) {
            for (File jar : jarFiles) {
                count += scanJar(jar, shared.jarTypes);
            }
        } else {
            java.util.List<java.util.Map<String, JarLocation>> slices = new java.util.ArrayList<>(threads);
            for (int slice = 0; slice < threads; slice++) {
                slices.add(new java.util.HashMap<>());
            }
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads,
                    runnable -> {
                        Thread thread = new Thread(runnable, "jcodebuddy-jar-index");
                        thread.setDaemon(true);
                        return thread;
                    });
            try {
                java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>(threads);
                for (int slice = 0; slice < threads; slice++) {
                    final int index = slice;
                    futures.add(pool.submit(() -> {
                        for (int jar = index; jar < jarFiles.size(); jar += threads) {
                            scanJar(jarFiles.get(jar), slices.get(index));
                        }
                        return null;
                    }));
                }
                for (java.util.concurrent.Future<?> future : futures) {
                    future.get();
                }
            } catch (Exception failed) {
                throw new IllegalStateException("parallel JAR indexing failed", failed);
            } finally {
                pool.shutdownNow();
            }
            for (java.util.Map<String, JarLocation> slice : slices) {
                shared.jarTypes.putAll(slice);
                count += slice.size();
            }
        }
        for (String typeKey : shared.jarTypes.keySet()) {
            registerPackage(typeKey);
        }
        return count;
    }

    /** Adds one JAR's class entries to {@code target}; returns how many it added. */
    private static int scanJar(File jar, java.util.Map<String, JarLocation> target) {
        int added = 0;
        try (JarFile jarFile = new JarFile(jar)) {
            var entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class")) {
                    continue;
                }
                String typeKey = name.substring(0, name.length() - ".class".length());
                target.put(typeKey, new JarLocation(jar, name));
                added++;
            }
        } catch (IOException failed) {
            log.log(Level.WARNING, "failed to index JAR " + jar + ": " + failed);
        }
        return added;
    }

    /**
     * The bytes of a nested type whose compound key was asked as if every segment were a package name.
     *
     * <p>For {@code a/b/Outer/Inner} the candidate is {@code a/b/Outer$Inner}; for a deeper nest the split is
     * tried at every segment boundary from the right, since only the boundary between a package and its first type
     * is unknowable from the key alone. Returns null when no spelling exists.</p>
     */
    private byte[] lookupNested(String typeKey) {
        int lastSlash = typeKey.lastIndexOf('/');
        if (lastSlash <= 0) {
            return null;
        }
        for (int boundary = lastSlash; boundary > 0; boundary = typeKey.lastIndexOf('/', boundary - 1)) {
            String packagePart = typeKey.substring(0, boundary);
            String typePart = typeKey.substring(boundary + 1).replace('/', '$');
            String candidate = packagePart + '/' + typePart;
            JarLocation location = shared.jarTypes.get(candidate);
            if (location == null) {
                continue;
            }
            byte[] bytes = shared.cachedJarType(candidate);
            if (bytes == null) {
                bytes = readJarType(location);
                if (bytes != null) {
                    shared.rememberJarType(candidate, bytes);
                }
            }
            return bytes;
        }
        return null;
    }

    /** The package part of a type key; the empty string for a type in the default package. */
    private static String packagePath(String typeKey) {
        int lastSlash = typeKey.lastIndexOf('/');
        return lastSlash <= 0 ? "" : typeKey.substring(0, lastSlash);
    }

    private byte[] readJarType(JarLocation location) {
        java.util.zip.ZipFile archive = shared.openArchives.get(location.jar());
        if (archive == null) {
            java.util.zip.ZipFile opened;
            try {
                opened = new java.util.zip.ZipFile(location.jar());
            } catch (java.io.IOException unreadable) {
                return readJarTypeUncached(location);
            }
            java.util.zip.ZipFile existing = shared.openArchives.putIfAbsent(location.jar(), opened);
            if (existing != null) {
                try {
                    opened.close();
                } catch (java.io.IOException ignored) {
                    // The instance we keep is already open; this one is redundant.
                }
                archive = existing;
            } else {
                archive = opened;
            }
        }
        try {
            java.util.zip.ZipEntry entry = archive.getEntry(location.entryName());
            if (entry == null) {
                return null;
            }
            try (java.io.InputStream in = archive.getInputStream(entry)) {
                return in.readAllBytes();
            }
        } catch (java.io.IOException failed) {
            log.log(Level.DEBUG, "could not read " + location.entryName() + " from " + location.jar() + ": "
                    + failed);
            return null;
        }
    }

    /** The original per-file read, used only when the archive could not be cached. */
    private static byte[] readJarTypeUncached(JarLocation location) {
        try (JarFile jar = new JarFile(location.jar())) {
            JarEntry entry = jar.getJarEntry(location.entryName());
            if (entry == null) {
                return null;
            }
            try (InputStream in = jar.getInputStream(entry)) {
                return in.readAllBytes();
            }
        } catch (IOException failed) {
            log.log(Level.DEBUG, "could not read " + location.entryName() + " from " + location.jar()
                    + ": " + failed);
            return null;
        }
    }

    private NameEnvironmentAnswer lookupInBinDir(String typeKey) {
        if (binEmpty) {
            return null;
        }
        // The output directory is one of the declared outputs, so it is served by the same listing logic: a warm
        // build lists it once, and a key that is not in the listing and not written by this build is absent.
        return lookupInDirectory(binDir, typeKey);
    }

    /** Reads one class file and answers with its reader; the reader is cached with the environment. */
    private NameEnvironmentAnswer readClassFile(Path classFile, String typeKey) {
        return readClassFile(classFile, typeKey, "other");
    }

    private NameEnvironmentAnswer readClassFile(Path classFile, String typeKey, String origin) {
        ClassFileReader cached = shared.outputReaders.get(typeKey);
        if (cached != null) {
            if (!staleSinceObserved(typeKey)) {
                shared.readerHits++;
                return new NameEnvironmentAnswer(cached, null);
            }
            // Another module wrote this type since this index last observed its on-disk state: the cached reader
            // describes bytes that no longer exist. Drop it — and its observation with it — and fall through to
            // the disk read, which re-caches from the current file and stamps a fresh observation.
            shared.outputReaders.remove(typeKey);
            shared.readerSeq.remove(typeKey);
        }
        shared.diskProbes++;
        if ("bin".equals(origin)) {
            shared.probesBin++;
        } else if ("dirs".equals(origin)) {
            shared.probesDirs++;
        }
        if (!Files.isRegularFile(classFile)) {
            return null;
        }
        try {
            // Captured BEFORE the read: a write recorded after this point must never be stamped onto the bytes
            // read here, which may predate it. An older observation only costs a redundant re-read at the next
            // lookup; a newer one would serve stale bytes as fresh.
            long observedSeq = registry.lastWrittenSeq(typeKey);
            byte[] bytes = Files.readAllBytes(classFile);
            ClassFileReader reader = shared.outputReaders.get(typeKey);
            if (reader == null) {
                long parseStart = System.nanoTime();
                reader = new ClassFileReader(bytes, typeKey.toCharArray(), false);
                shared.parseNanos += System.nanoTime() - parseStart;
                if (shared.outputReaders.size() < SharedIndex.MAX_READERS) {
                    shared.outputReaders.put(typeKey, reader);
                    shared.readerSeq.put(typeKey, observedSeq);
                }
            }
            return new NameEnvironmentAnswer(reader, null);
        } catch (IOException | ClassFormatException e) {
            log.log(Level.DEBUG, "could not read " + classFile + ": " + e);
            return null;
        }
    }

    /**
     * Whether the cached reader of {@code typeKey} predates a recorded write: the build-wide registry holds a
     * higher sequence number for the type than this index observed when it last cached the reader or read its
     * class file. The writer's own entry is never stale — {@link #markWritten} stamps the observation with the
     * number of the write it made — so this fires only for a class another module wrote.
     */
    private boolean staleSinceObserved(String typeKey) {
        Long observed = shared.readerSeq.get(typeKey);
        return registry.lastWrittenSeq(typeKey) > (observed == null ? 0L : observed);
    }

    /** The lower-cased absolute key of a directory: the IDE and the classpath may spell the same path differently. */
    private static String dirKey(Path directory) {
        return directory.toAbsolutePath().normalize().toString().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The lookup path's directory keys, cached per Path — the same shape {@link WriteRegistry} uses for the
     * same reason (latency round 2, thread C): every find of every compile asks the same directories, and
     * the key is pure string work — toAbsolutePath + normalize + toString + toLowerCase, three or four
     * allocations per call — that measured at 14.9 ms of a 31 ms warm single-file pass on a reference project, in
     * the directories step. The first visit builds; every visit after is a hash lookup. The cache holds only
     * the directories the lookup path itself names — classpath entries, declared outputs, written
     * directories — so its size is bounded by the classpath, not by the compiles.
     */
    private final java.util.concurrent.ConcurrentHashMap<Path, String> dirKeyCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String dirKeyCached(Path directory) {
        return dirKeyCache.computeIfAbsent(directory, CachingNameEnvironment::dirKey);
    }

    private boolean isDeclaredOutput(String key) {
        if (key.equals(binKey)) {
            return true;
        }
        return shared.declaredOutputKeys.contains(key);
    }

    /** Which probe counter a read from this directory belongs to: bin/ is its own step, every other declared
     *  output or classpath directory is a directories probe. The bin step delegates here, so without this the
     *  per-call-site counters stayed zero for every read the environment ever made. */
    private String originOf(String key) {
        return key.equals(binKey) ? "bin" : "dirs";
    }

    private java.util.Set<String> writtenOf(String key) {
        for (java.util.Map.Entry<Path, java.util.Set<String>> entry : shared.writtenOutputs.entrySet()) {
            if (dirKeyCached(entry.getKey()).equals(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private java.util.Set<String> listedOf(String key) {
        for (java.util.Map.Entry<Path, java.util.Set<String>> entry : shared.directoryTypes.entrySet()) {
            if (dirKeyCached(entry.getKey()).equals(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
    private NameEnvironmentAnswer lookupInDirectory(Path directory, String typeKey) {
        Path normalized = directory.toAbsolutePath().normalize();
        // The key is built (or looked up) once per visit and shared by every question this method asks about
        // the directory — the per-question rebuild was the measured directories-step cost (thread C).
        String key = dirKeyCached(normalized);
        if (isDeclaredOutput(key)) {
            // A build output: what this build wrote is known exactly, and a clean build emptied it first, so an
            // unwritten key is absent. The written set is shared by every compiler of the build, which is what makes
            // a sibling module's output safe to answer from it.
            java.util.Set<String> written = writtenOf(key);
            if (written != null && written.contains(typeKey)) {
                return readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"),
                        typeKey, originOf(key));
            }
            // Everything the written set did not answer comes from the build's own knowledge: the registry is
            // build-wide (one per project), so it records every module's writes as they happen — and the plugin
            // seeds it from the persisted class store for the sessions before. Presence is answered from that
            // knowledge, never from the disk: measured on a reference project, the per-lookup stat probe that used to
            // stand here was 12,067 filesystem stats per pass — ~400 ms of a 464 ms single-file compile — for
            // lookups that were almost all misses. A type the knowledge says is absent costs one set lookup and
            // falls through to the jar and JDK steps; a type it says is present is read through, so a phantom
            // entry (the file deleted behind the build's back) costs a bounded stat miss and falls through too.
            if (registry.writtenTo(normalized, typeKey)) {
                return readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"),
                        typeKey, originOf(key));
            }
            return null;
        }
        // Not a build output: a classpath directory (the JDK, a library folder). It does not change while this
        // compile runs, so it is listed once and answered from the listing — a probe per lookup here was 226,000
        // filesystem calls in the reference project.
        java.util.Set<String> listed = listedOf(key);
        if (listed == null) {
            listed = listDirectory(directory);
        }
        return listed.contains(typeKey)
                ? readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"),
                        typeKey, "dirs")
                : null;
    }

    /**
     * Lists a directory's class files and caches the listing for this compile ({@code beginCompile} clears it —
     * a listing is a snapshot of one compile's disk state and is never carried across compiles). Counted so the
     * profile line attributes the walk: {@code dirListings} and its milliseconds.
     */
    private java.util.Set<String> listDirectory(Path directory) {
        java.util.Set<String> keys = java.util.concurrent.ConcurrentHashMap.newKeySet();
        long walkStart = System.nanoTime();
        if (Files.isDirectory(directory)) {
            try (java.util.stream.Stream<Path> walk = Files.walk(directory)) {
                for (Path file : walk.toList()) {
                    if (file.toString().endsWith(".class")) {
                        String name = directory.relativize(file).toString().replace('\\', '/');
                        keys.add(name.substring(0, name.length() - ".class".length()));
                    }
                }
            } catch (IOException unreadable) {
                // An unreadable directory answers nothing; the jar and JDK steps still run.
            }
        }
        shared.dirListings++;
        shared.dirListNanos += System.nanoTime() - walkStart;
        java.util.Set<String> existing = shared.directoryTypes.putIfAbsent(directory.toAbsolutePath().normalize(), keys);
        return existing == null ? keys : existing;
    }

    private NameEnvironmentAnswer toAnswer(byte[] bytes, String typeKey) {
        ClassFileReader reader = shared.readers.get(typeKey);
        try {
            if (reader == null) {
                reader = new ClassFileReader(bytes, typeKey.toCharArray(), false);
                if (shared.readers.size() < SharedIndex.MAX_READERS) {
                    shared.readers.put(typeKey, reader);
                }
            }
            return new NameEnvironmentAnswer(reader, null);
        } catch (ClassFormatException e) {
            log.log(Level.DEBUG, "not a class file at " + typeKey + ": " + e);
            return null;
        }
    }

    /**
     * Reads a JDK class file from the boot-layer module that owns its package.
     *
     * <p>{@link Module#getResourceAsStream} serves a {@code .class} resource even
     * when the package is not open, and it does not involve the class loader chain a
     * launcher may have replaced. That is what makes JDK resolution work under
     * surefire as well as under a plain {@code java -cp}.
     */
    private byte[] loadFromModule(String typeKey) {
        int lastSlash = typeKey.lastIndexOf('/');
        String packagePath = lastSlash < 0 ? "" : typeKey.substring(0, lastSlash);
        Module module = shared.packageModules.get(packagePath);
        if (module == null) {
            return null;
        }
        try (InputStream in = module.getResourceAsStream(typeKey + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            log.log(Level.DEBUG, "could not read " + typeKey + " from module " + module.getName() + ": " + e);
            return null;
        }
    }

    private static byte[] loadViaClassLoader(String typeKey) {
        String resource = typeKey + ".class";
        // The system loader covers the application classpath and every JDK module's
        // `.class` resources (a `.class` resource is not subject to module opens).
        try (InputStream in = ClassLoader.getSystemResourceAsStream(resource)) {
            if (in != null) {
                return in.readAllBytes();
            }
        } catch (IOException ignored) {
            // fall through to the context loader
        }
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null && context != ClassLoader.getSystemClassLoader()) {
            try (InputStream in = context.getResourceAsStream(resource)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (IOException ignored) {
                // type is not resolvable through the loaders
            }
        }
        return null;
    }

    // ── Package registration ──────────────────────────────────────────────────

    /**
     * Registers all prefix packages of a type's internal name. For
     * {@code "com/fasterxml/jackson/core/JsonParser"} it registers
     * {@code "com"}, {@code "com/fasterxml"}, {@code "com/fasterxml/jackson"}, ...
     */
    private void registerPackage(String typeKey) {
        int lastSlash = typeKey.lastIndexOf('/');
        if (lastSlash <= 0) {
            return;
        }
        registerPackagePath(typeKey.substring(0, lastSlash));
    }

    /** Registers a package path and each of its prefixes as a package. */
    private void registerPackagePath(String packagePath) {
        int start = 0;
        while (start <= packagePath.length()) {
            int next = packagePath.indexOf('/', start);
            if (next < 0) {
                next = packagePath.length();
            }
            shared.addPackage(packagePath.substring(0, next));
            if (next == packagePath.length()) {
                break;
            }
            start = next + 1;
        }
    }

    // ── Key helpers ───────────────────────────────────────────────────────────

    private static String toKey(char[][] parts) {
        if (parts == null || parts.length == 0) {
            return "";
        }
        StringBuilder key = new StringBuilder();
        for (char[] part : parts) {
            if (key.length() > 0) {
                key.append('/');
            }
            key.append(part);
        }
        return key.toString();
    }

    private static String toKey(char[][] packageParts, char[] typeName) {
        StringBuilder key = new StringBuilder();
        if (packageParts != null) {
            for (char[] part : packageParts) {
                if (key.length() > 0) {
                    key.append('/');
                }
                key.append(part);
            }
        }
        if (key.length() > 0) {
            key.append('/');
        }
        key.append(typeName);
        return key.toString();
    }
}
