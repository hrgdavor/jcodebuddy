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
 *       Read from the filesystem on every lookup, so a class replaced by the
 *       previous compile is the one that is seen.</li>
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
         */
        private final java.util.Map<String, ClassFileReader> readers = new java.util.concurrent.ConcurrentHashMap<>();
        /**
         * Parsed class files from the output directories, cleared every compile.
         *
         * <p>These are the mutable classes: recompiling one replaces its bytes, so a reader cached across builds is
         * exactly how a caller ends up told a method is missing after it was added. They are cached within one compile
         * (a class may be resolved more than once) and never across compiles, which is what the jar cache is for.</p>
         */
        private final java.util.Map<String, ClassFileReader> outputReaders =
                new java.util.concurrent.ConcurrentHashMap<>();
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
        /** Classpath directories this build writes to; never served from a cached listing. */
        private final java.util.Set<Path> outputDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet();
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
            }
            jdkBytesSize += bytes.length;
        }

        private CompilerMemory memoryStats() {
            long jarIndexBytes = 0;
            for (Map.Entry<String, JarLocation> entry : jarTypes.entrySet()) {
                jarIndexBytes += 48 + 2L * entry.getKey().length();
                jarIndexBytes += 96 + 2L * entry.getValue().entryName().length();
            }
            long packageBytes = 0;
            for (String packageName : packageSet) {
                packageBytes += 40 + 2L * packageName.length();
            }
            packageBytes += packageModules.size() * 64L;
            long jdkIndexBytes = 0;
            for (String typeName : jdkTypeCache.keySet()) {
                jdkIndexBytes += 48 + 2L * typeName.length();
            }
            long estimated = jarBytesSize + jdkBytesSize + jarIndexBytes + packageBytes + jdkIndexBytes;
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

    private final SharedIndex shared;

    /** The output directory of the project; also a source of already-compiled types. */
    private final Path binDir;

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
            return;
        }
        int typeCount = scanJarsInParallel();
        int packageCount = registerJdkPackages();
        savePersistedIndex();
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
                if (shared.packageSet.add(packagePath)) {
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
            try {
                shared.outputReaders.put(typeKey, new ClassFileReader(bytes, typeKey.toCharArray(), false));
            } catch (ClassFormatException unexpected) {
                // A class file this compiler produced is well formed; a failure here is a bug worth seeing, not a
                // reason to lose the file. The lookup falls back to reading it from disk.
                log.log(Level.WARNING, "could not parse the class file just written for " + typeKey, unexpected);
            }
        }
    }

    void setOutputDirectories(java.util.Collection<Path> directories) {
        setOutputDirectories(directories, false);
    }

    /**
     * Declares the output directories and whether they were empty when the build started.
     *
     * @param emptyAtStart true for a clean rebuild: every output was deleted first, so there is nothing to list
     */
    void setOutputDirectories(java.util.Collection<Path> directories, boolean emptyAtStart) {
        shared.writtenOutputs.clear();
        // A warm build starts with the outputs populated: list each once now. A clean build deleted them, so there is
        // nothing to list; a class written later by another compiler of this build is found by the disk probe in
        // lookupInDirectory, because the written set is per compiler and cannot describe a sibling's output.
        for (Path directory : directories) {
            Path normalized = directory.toAbsolutePath().normalize();
            if (emptyAtStart || shared.directoryTypes.containsKey(normalized)) {
                continue;
            }
            java.util.Set<String> keys = java.util.concurrent.ConcurrentHashMap.newKeySet();
            if (Files.isDirectory(normalized)) {
                try (java.util.stream.Stream<Path> walk = Files.walk(normalized)) {
                    for (Path file : walk.toList()) {
                        if (file.toString().endsWith(".class")) {
                            String name = normalized.relativize(file).toString().replace('\\', '/');
                            keys.add(name.substring(0, name.length() - ".class".length()));
                        }
                    }
                } catch (IOException unreadable) {
                    // An unreadable directory answers nothing; the jar and JDK steps still run.
                }
            }
            shared.directoryTypes.putIfAbsent(normalized, keys);
        }
        // A listing taken before this declaration may be of one of these directories; it is dropped.
        shared.directoryTypes.clear();
        shared.outputReaders.clear();
        shared.outputDirectories.clear();
        for (Path directory : directories) {
            shared.outputDirectories.add(directory.toAbsolutePath().normalize());
        }
    }

    void setSourceUnits(SourceUnit[] units) {
        if (units == null || units.length == 0) {
            sourceUnits = Collections.emptyMap();
            return;
        }
        Map<String, SourceUnit> byTypeName = new HashMap<>(units.length * 2);
        for (SourceUnit unit : units) {
            byTypeName.put(unit.getInternalTypeName(), unit);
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
        if (shared.packageSet.contains(key)) {
            return true;
        }
        // A package this project compiled itself lives under bin/, not in any JAR; the same is true of a
        // sibling module's output. One stat per package per compile, not per isPackage call.
        return shared.packageProbes.computeIfAbsent(key, probe -> {
            if (Files.isDirectory(binDir.resolve(probe.replace('/', File.separatorChar)))) {
                return true;
            }
            for (Path directory : classDirectories) {
                if (Files.isDirectory(directory.resolve(probe.replace('/', File.separatorChar)))) {
                    return true;
                }
            }
            return false;
        });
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
     * <p>Called at the start of every compile. It cannot wait for {@code cleanup()}: a reader cached for a mutable
     * class file must not survive into the next compile, or a caller is told a method is missing after it was added.
     * The jar and JDK caches are untouched — those files cannot change under us.</p>
     *
     * <p>The negatives for the immutable resolution steps survive too (latency plan, Phase 2 item 1): the JDK
     * modules and the fallback loaders do not change within an environment's life, so "this type is not in them"
     * stays true across compiles — a full compile measured 30,045 misses, and each one used to re-probe every
     * compile. They are cleared when {@link #index()} rebuilds for a new classpath. The mutable
     * output-directory negatives — {@code notInDirectories}, {@code directoryTypes}, {@code packageProbes},
     * {@code outputReaders} — stay per-compile: this pass writes into them.</p>
     */
    void beginCompile() {
        shared.outputReaders.clear();
        shared.directoryTypes.clear();
        shared.notInDirectories.clear();
        shared.packageProbes.clear();
    }

    /** How many class files the writer reported, i.e. how often {@link #markWritten} ran. */
    long writtenCount() {
        return shared.writtenCalls;
    }

    /** Filesystem probes the lookups of the last compile caused. */
    long lookupProbes() {
        return shared.diskProbes;
    }

    /** Adds the measured lookup costs to the profile line. */
    private void appendCosts(StringBuilder text) {
        text.append(", probes=").append(shared.diskProbes).append(" (bin=").append(shared.probesBin)
                .append(", dirs=").append(shared.probesDirs).append("), readerHits=").append(shared.readerHits)
                .append(", written=").append(shared.writtenCalls);
        text.append(", parse=").append(shared.parseNanos / 1_000_000).append("ms, nested=")
                .append(shared.nestedNanos / 1_000_000).append("ms");
    }

    /** One line per step of the lookup path: reached and answered counts. */
    String lookupProfile() {
        String[] names = {"source", "bin", "directories", "jar", "jdk", "loader"};
        StringBuilder text = new StringBuilder();
        for (int step = 0; step < names.length; step++) {
            if (step > 0) {
                text.append(", ");
            }
            text.append(names[step]).append(" reached=").append(shared.stepReached[step])
                    .append(" answered=").append(shared.stepAnswered[step]);
        }
        appendCosts(text);
        return text.append(", nestedRescued=").append(shared.nestedRescued).toString();
    }

    /**
     * Called by ECJ after {@code Compiler.compile()} (in a {@code finally} block).
     * Only the per-compile source-unit map is cleared; the JAR cache and the package
     * set are persistent and must survive.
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
        // 1. A source unit of the current batch has the highest priority.
        shared.stepReached[0]++;
        SourceUnit sourceUnit = sourceUnits.get(typeKey);
        if (sourceUnit != null) {
            shared.stepAnswered[0]++;
            return new NameEnvironmentAnswer(sourceUnit, null);
        }

        // 2. A class already compiled into bin/ — read every time on purpose, so the
        //    class file written by the previous compile is what the next one sees.
        // A stat per lookup is the whole cost of this step when the output directory is empty (a clean build,
        // a fresh benchmark run): nothing there can answer.
        shared.stepReached[1]++;
        NameEnvironmentAnswer fromBin = binEmpty ? null : lookupInBinDir(typeKey);
        if (fromBin != null) {
            shared.stepAnswered[1]++;
            return fromBin;
        }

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
                    return fromDirectory;
                }
                found = true;
            }
            if (found) {
                shared.notInDirectories.add(typeKey);
            }
        }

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
                return toAnswer(jarBytes, typeKey);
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
            return toAnswer(nestedBytes, typeKey);
        }

        // 4. A JDK type: the boot-layer module that owns its package serves the bytes. A package no module owns
        //    cannot be answered by a module probe, and a type already proven absent is not probed again — most
        //    lookups of a large compile are misses, and a probe costs far more than a set lookup.
        byte[] cachedBytes = shared.jdkTypeCache.get(typeKey);
        if (cachedBytes != null) {
            return toAnswer(cachedBytes, typeKey);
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
                return toAnswer(moduleBytes, typeKey);
            }
            shared.notInJdk.add(typeKey);
        }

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
                return toAnswer(loadedBytes, typeKey);
            }
            shared.notInClassLoader.add(typeKey);
        }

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
            shared.readerHits++;
            return new NameEnvironmentAnswer(cached, null);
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
            byte[] bytes = Files.readAllBytes(classFile);
            ClassFileReader reader = shared.outputReaders.get(typeKey);
            if (reader == null) {
                long parseStart = System.nanoTime();
                reader = new ClassFileReader(bytes, typeKey.toCharArray(), false);
                shared.parseNanos += System.nanoTime() - parseStart;
                if (shared.outputReaders.size() < SharedIndex.MAX_READERS) {
                    shared.outputReaders.put(typeKey, reader);
                }
            }
            return new NameEnvironmentAnswer(reader, null);
        } catch (IOException | ClassFormatException e) {
            log.log(Level.DEBUG, "could not read " + classFile + ": " + e);
            return null;
        }
    }

    /** The lower-cased absolute key of a directory: the IDE and the classpath may spell the same path differently. */
    private static String dirKey(Path directory) {
        return directory.toAbsolutePath().normalize().toString().toLowerCase(java.util.Locale.ROOT);
    }

    private boolean isDeclaredOutput(Path directory) {
        if (dirKey(directory).equals(dirKey(binDir))) {
            return true;
        }
        String key = dirKey(directory);
        for (Path declared : shared.outputDirectories) {
            if (dirKey(declared).equals(key)) {
                return true;
            }
        }
        return false;
    }

    private java.util.Set<String> writtenOf(Path directory) {
        String key = dirKey(directory);
        for (java.util.Map.Entry<Path, java.util.Set<String>> entry : shared.writtenOutputs.entrySet()) {
            if (dirKey(entry.getKey()).equals(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private java.util.Set<String> listedOf(Path directory) {
        String key = dirKey(directory);
        for (java.util.Map.Entry<Path, java.util.Set<String>> entry : shared.directoryTypes.entrySet()) {
            if (dirKey(entry.getKey()).equals(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
    private NameEnvironmentAnswer lookupInDirectory(Path directory, String typeKey) {
        Path normalized = directory.toAbsolutePath().normalize();
        if (isDeclaredOutput(normalized)) {
            // A build output: what this build wrote is known exactly, and a clean build emptied it first, so an
            // unwritten key is absent. The written set is shared by every compiler of the build, which is what makes
            // a sibling module's output safe to answer from it.
            java.util.Set<String> written = writtenOf(normalized);
            if (written != null && written.contains(typeKey)) {
                return readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"), typeKey);
            }
            java.util.Set<String> listed = listedOf(normalized);
            if (listed != null) {
                // The listing is everything that was there when the build started plus everything the build wrote.
                return listed.contains(typeKey)
                        ? readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"), typeKey)
                        : null;
            }
            // The written set above is this compiler's own writes. In a clean build every module output is a declared
            // output of every compiler, but the bytes in a sibling module's output were written by a *different*
            // compiler, whose SharedIndex holds the record. Concluding "unwritten therefore absent" here made a clean
            // build compile the project against empty sibling outputs: measured on nexios-server, `nexios-api` held
            // its ten classes and the server still failed with "DedicatedAgent cannot be resolved". The disk is the
            // only authority shared across the compilers of one build, so probe it — a stat for the few output
            // directories, not a listing of everything.
            Path classFile = directory.resolve(typeKey.replace('/', File.separatorChar) + ".class");
            if (Files.isRegularFile(classFile)) {
                return readClassFile(classFile, typeKey);
            }
            return null;
        }
        // Not a build output: a classpath directory (the JDK, a library folder). It does not change while this
        // compile runs, so it is listed once and answered from the listing — a probe per lookup here was 226,000
        // filesystem calls in the reference project.
        java.util.Set<String> listed = listedOf(directory);
        if (listed == null) {
            java.util.Set<String> keys = java.util.concurrent.ConcurrentHashMap.newKeySet();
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
            java.util.Set<String> existing = shared.directoryTypes.putIfAbsent(directory.toAbsolutePath().normalize(), keys);
            listed = existing == null ? keys : existing;
        }
        return listed.contains(typeKey)
                ? readClassFile(directory.resolve(typeKey.replace('/', File.separatorChar) + ".class"), typeKey)
                : null;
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
            shared.packageSet.add(packagePath.substring(0, next));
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
