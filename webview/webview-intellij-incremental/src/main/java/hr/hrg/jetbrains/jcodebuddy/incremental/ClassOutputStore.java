package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The identity of every class file this compiler wrote, and the lifecycle of those files: recording,
 * pruning, drift detection, external-change detection and clean-rebuild deletion.
 *
 * <p>Extracted from {@link IncrementalBuildService}. The rule this class exists to serve (AGENTS.md § 0.1):
 * the identity is WyHash64 over the file's bytes, CRLF normalised to LF, as 16 lowercase hex characters —
 * never a second content hash. Only this compiler's output belongs in the store. Another tool's classes
 * (Maven after a clean, an annotation processor) are deliberately absent: then a stored hash that no longer
 * matches the disk means exactly one thing — our bytes were replaced — which is what Rebuild All (ECJ)
 * verifies. Recording other tools' hashes as ours is what once made a Maven overwrite invisible.</p>
 *
 * <p>The store is fed where the bytes are in hand (the compiler's written-file listener), never by a walk
 * that reads every class again; the only walks are the verifications that need them.</p>
 */
final class ClassOutputStore {

    private final IncrementalBuildService service;
    private final Map<String, String> ownClassHashes = new ConcurrentHashMap<>();
    /**
     * The two counts {@link #outputIncomplete} needs, maintained incrementally instead of by a per-pass tree
     * walk: {@code .java} files per source root and {@code .class} files per output directory. The source
     * count rides the walk the hash pass already does and the deletion paths; the class count rides the
     * writer and the deletion/rebuild paths. A count re-reads the disk only at the points the latency plan
     * names — startup, roots refresh, full rebuild — or when no entry exists yet, once per root/output.
     */
    private final Map<Path, Long> sourceCountByRoot = new ConcurrentHashMap<>();
    private final Map<Path, Long> classCountByOutput = new ConcurrentHashMap<>();
    /**
     * The module outputs a pass wrote classes to since the last stamps write, as normalized path strings —
     * the stamps keys. The stamps write walks only these (latency plan, Phase 2 item 4): an output nobody
     * wrote keeps its saved stamp, because the plugin did not move it. Fed by {@link #recordOwnClass},
     * the one place the writer reports a class landing.
     */
    private final java.util.Set<String> stampsPending = ConcurrentHashMap.newKeySet();
    /** Set by a full compile: it is the one pass that can leave entries for class files that no longer exist. */
    private volatile boolean pruneOwnStore;
    /** The last clean rebuild's class deletion, split by whether this build can regenerate the class. */
    private int deletedClassCount;
    private int keptForeignClassCount;

    ClassOutputStore(IncrementalBuildService service) {
        this.service = service;
    }

    // ---------------------------------------------------------------- the persisted store

    private Path classHashFile() {
        return service.cacheDir().resolve("class-hashes.tsv");
    }

    /** Writes the identity of the classes this compiler wrote; no walk, no reads. */
    int saveOwnClassHashes() {
        Map<String, String> hashes = Map.copyOf(ownClassHashes);
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            text.append(entry.getValue()).append('\t').append(entry.getKey()).append('\n');
        }
        try {
            Files.createDirectories(service.cacheDir());
            Files.writeString(classHashFile(), text, java.nio.charset.StandardCharsets.UTF_8);
            return hashes.size();
        } catch (IOException failed) {
            service.log("Class hash state not saved: " + failed.getMessage());
        }
        return 0;
    }

    Map<String, String> storedClassHashes() {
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

    /** Loads the persisted store into memory; called once at startup, before any compile. */
    void loadOwnClassHashes() {
        ownClassHashes.putAll(storedClassHashes());
    }

    /**
     * Seeds the build-wide write registry with every class the persisted store has on record — the inventory
     * the name environment answers output-directory presence from, so a restart resolves a sibling's classes
     * from knowledge instead of probing the disk. The store is exactly "the classes this compiler wrote"
     * (class-hashes.tsv, fed by the writer, never by a walk); its keys are absolute class-file paths, so the
     * output directory and the type key are derived by relativizing against the declared outputs. The prefix
     * match is case-insensitive — the classpath and the IDE model may spell the same directory differently —
     * while the type key keeps the file's own casing.
     *
     * @return how many entries were seeded
     */
    int seedWriteRegistry(hr.hrg.jcodebuddy.compile.WriteRegistry registry, java.util.Set<Path> outputs) {
        int seeded = 0;
        for (String classFile : ownClassHashes.keySet()) {
            String loweredFile = classFile.toLowerCase(java.util.Locale.ROOT);
            for (Path output : outputs) {
                String loweredOut = output.toAbsolutePath().normalize().toString()
                        .toLowerCase(java.util.Locale.ROOT);
                if (loweredFile.startsWith(loweredOut + File.separator)) {
                    String relative = classFile.substring(loweredOut.length() + 1);
                    if (relative.endsWith(".class")) {
                        registry.seed(output, relative.substring(0, relative.length() - ".class".length())
                                .replace(File.separatorChar, '/'));
                        seeded++;
                    }
                    break;
                }
            }
        }
        return seeded;
    }

    /**
     * Records the identity of one class file this compiler just wrote, from the bytes in hand, and keeps the
     * maintained class count in step: a class file that is new to the store adds one to its output's count.
     *
     * @param outputDir the compiler's output directory the class was written to
     */
    void recordOwnClass(Path outputDir, Path classFile, byte[] bytes) {
        String previous = ownClassHashes.put(classFile.toString(), CompiledHashStore.hash(bytes));
        if (previous == null) {
            classCountByOutput.merge(outputDir.toAbsolutePath().normalize(), 1L, Long::sum);
        }
        // The writer reports the class landing here, so the stamps write knows which outputs to re-stamp.
        stampsPending.add(outputDir.toAbsolutePath().normalize().toString());
    }

    // ---------------------------------------------------------------- the maintained counts

    /** The maintained {@code .java} count of a source root; zero when no count has been kept yet. */
    long sourceCount(Path root) {
        return sourceCountByRoot.getOrDefault(root.toAbsolutePath().normalize(), 0L);
    }

    /** The maintained {@code .class} count of an output directory; zero when no count has been kept yet. */
    long classCount(Path output) {
        return classCountByOutput.getOrDefault(output.toAbsolutePath().normalize(), 0L);
    }

    /**
     * The source count of a root, set from a walk that happened anyway (the hash pass hashes every source
     * under it), so the incomplete-output check never walks the source tree a second time.
     */
    void rememberSourceCount(Path root, long count) {
        sourceCountByRoot.put(root.toAbsolutePath().normalize(), count);
    }

    /** The source count loses one file: a deletion on the watch path or in the hash pass's deleted set. */
    void forgetSourceCount(IncrementalBuildService.SourceRoot root) {
        sourceCountByRoot.computeIfPresent(root.root().toAbsolutePath().normalize(),
                (key, count) -> count > 0 ? count - 1 : 0);
    }

    /**
     * Re-reads the class count of every module output from disk. A count recomputes at the points the plan
     * names — startup, roots refresh, a clean rebuild's prune — never on a changed pass.
     */
    void seedClassCounts() {
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            classCountByOutput.put(output, classFileCount(output));
        }
    }

    /**
     * Forgets the classes a source produced, because the source and its class files are gone.
     *
     * <p>Deleting by name is what keeps the store exact without a walk: the entries are the classes under the source's
     * package in its own output, nested classes included.</p>
     */
    void forgetClassesOf(Path source) {
        IncrementalBuildService.SourceRoot root = service.rootFor(source);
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
        int before = ownClassHashes.size();
        ownClassHashes.keySet().removeIf(path -> path.equals(prefix + ".class") || path.startsWith(prefix + "$"));
        int removed = before - ownClassHashes.size();
        if (removed > 0) {
            classCountByOutput.computeIfPresent(root.output().toAbsolutePath().normalize(),
                    (key, count) -> Math.max(0, count - removed));
        }
    }

    // ---------------------------------------------------------------- verification

    /** The WyHash identity (AGENTS.md § 0.1) of every {@code .class} under the module outputs, keyed by path. */
    Map<String, String> classHashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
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
    String compareClassHashes(Map<String, String> previous) {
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
    boolean outputsChangedExternally() {
        if (service.projectRoot == null) {
            return false;
        }
        OutputStampStore store = new OutputStampStore(service.projectRoot);
        Map<String, String> saved = store.load();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output();
            String current = outputSignature(output);
            String previous = saved.get(output.toAbsolutePath().normalize().toString());
            if (previous != null && !previous.equals(current)) {
                service.log("Class output changed outside the plugin: " + output + " (was " + previous + ", now "
                        + current + ")");
                return true;
            }
        }
        return false;
    }

    /** File count plus newest modification time of the {@code .class} files in an output directory. */
    static String outputSignature(Path output) {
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

    /**
     * The stamps map for the next save: the saved stamps with every output written since the last write
     * re-stamped from disk. An output nobody wrote keeps its saved stamp — the plugin did not move it, so
     * the record of what it last left there is still true, and re-walking it would be a per-pass tree walk
     * for nothing (latency plan, Phase 2 item 4). The external-change detector only reads stamps for the
     * current groups, and an older stamp for an untouched output can only over-detect, never under.
     */
    Map<String, String> stampWritten(Map<String, String> saved) {
        Map<String, String> stamps = new LinkedHashMap<>(saved);
        for (String output : stampsPending) {
            stamps.put(output, outputSignature(Path.of(output)));
        }
        return stamps;
    }

    /** Records the outputs as this plugin left them, so the next rebuild can tell an external write apart. */
    void rememberOutputStamps() {
        if (service.projectRoot == null) {
            return;
        }
        Set<String> written = new LinkedHashSet<>(stampsPending);
        Map<String, String> stamps = stampWritten(new OutputStampStore(service.projectRoot).load());
        // A record that arrives while this write runs stays pending for the next one; nothing is lost.
        stampsPending.removeAll(written);
        new OutputStampStore(service.projectRoot).save(stamps);
        // Written with the stamps, never apart from them. No walk: the entries came from the writer, so this is a map
        // write and the file write. The duration is logged so the cost stays a number in the build log.
        if (pruneOwnStore) {
            pruneOwnStore = false;
            int before = ownClassHashes.size();
            ownClassHashes.keySet().removeIf(path -> !Files.isRegularFile(Path.of(path)));
            int pruned = before - ownClassHashes.size();
            if (pruned > 0) {
                service.log("Class hash store: forgot " + pruned + " class file(s) that no longer exist");
                // The pruned files left their output's disk state behind; the maintained counts re-read it
                // once. A clean rebuild is one of the points a count may recompute — a changed pass is not.
                seedClassCounts();
            }
        }
        long storeStart = System.nanoTime();
        int stored = saveOwnClassHashes();
        service.log("Class hash store: " + stored + " class file(s) in "
                + ((System.nanoTime() - storeStart) / 1_000_000L) + "ms");
    }

    /** A full compile can leave entries for class files that no longer exist; prune them with the next stamps. */
    void markForPrune() {
        pruneOwnStore = true;
    }

    // ---------------------------------------------------------------- drift and deletion

    /**
     * Whether the class file a source produces no longer has the bytes this compiler wrote.
     *
     * <p>A source whose content did not change is normally skipped. Another compiler's output is never reported by
     * fs-meta (the watch covers source roots only), so a timestamp-only touch of such a source is the visible
     * signal: the content hash still matches, and this check asks whether the class file still does.</p>
     *
     * <p>The comparison table is {@link #ownClassHashes} — the in-memory map, never the persisted
     * {@code class-hashes.tsv} re-read per pass (latency round 2, thread B). The file is a debounced mirror
     * of this map that only this plugin writes: reading it back was ~3,000 lines of parse per pass, and the
     * map is both complete and fresher — an identity recorded by this session's writer but not yet flushed
     * to the file is visible here, where the file-based check read as "no expectation, not drifted" and
     * missed a real overwrite inside the debounce window. {@link #storedClassHashes()} stays for the
     * recovery and diagnostic paths that must read the persisted file; they are not hot passes.</p>
     */
    boolean classOutputDrifted(Path source) {
        return classOutputDrifted(service.rootFor(source), source, ownClassHashes);
    }

    /** The in-memory identity map: the drift check's comparison table; callers must not mutate it. */
    Map<String, String> knownClassHashes() {
        return ownClassHashes;
    }

    /**
     * The check with the root already resolved and the comparison table injectable — the shape the tests
     * use, since resolving a root needs the service.
     */
    boolean classOutputDrifted(IncrementalBuildService.SourceRoot root, Path source, Map<String, String> classHashes) {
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
    boolean outputIncomplete(IncrementalBuildService.SourceRoot root) {
        Path rootPath = root.root().toAbsolutePath().normalize();
        Long sources = sourceCountByRoot.get(rootPath);
        if (sources == null) {
            // No count has been kept for this root yet — the one walk it ever costs, not a per-pass one.
            sources = (long) IncrementalBuildService.javaFiles(root.root()).size();
            sourceCountByRoot.put(rootPath, sources);
        }
        if (sources < 20) {
            return false;
        }
        Path output = root.output().toAbsolutePath().normalize();
        Long classes = classCountByOutput.get(output);
        if (classes == null) {
            classes = classFileCount(root.output());
            classCountByOutput.put(output, classes);
        }
        return classes * 2 < sources;
    }

    /** Number of class files under a directory; a missing directory is zero. */
    long classFileCount(Path output) {
        if (output == null || !Files.isDirectory(output)) {
            return 0;
        }
        try (Stream<Path> stream = Files.walk(output)) {
            return stream.filter(path -> path.toString().endsWith(".class")).count();
        } catch (IOException unreadable) {
            return 0;
        }
    }

    /**
     * Deletes every {@code .class} under the module outputs; resources and directories stay.
     *
     * <p>Deletes the class files this build can regenerate, and keeps the ones it cannot. A clean rebuild means
     * "as if this compiler had never run", not "as if no compiler had run". An annotation processor (Dagger, for
     * example) writes classes whose sources are not one of our source roots, so deleting them removes the only copy
     * and nothing here can put it back: the next compile of a dependent unit then fails with "cannot be resolved"
     * for a type that Maven had produced. A class is deletable when a source that would produce it exists in one of
     * the roots of the same output group; the rest are left to the tool that owns them.</p>
     */
    int deleteClassOutputs() {
        deletedClassCount = 0;
        keptForeignClassCount = 0;
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output();
            if (!Files.isDirectory(output)) {
                classCountByOutput.put(output.toAbsolutePath().normalize(), 0L);
                continue;
            }
            long remaining = 0;
            try (Stream<Path> walk = Files.walk(output)) {
                for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".class")).toList()) {
                    if (!hasRegeneratingSource(path, group)) {
                        keptForeignClassCount++;
                        remaining++;
                        continue;
                    }
                    try {
                        if (Files.deleteIfExists(path)) {
                            deletedClassCount++;
                            ownClassHashes.remove(path.toAbsolutePath().normalize().toString());
                        }
                        // A file that was already gone contributes nothing; one just deleted is gone.
                    } catch (IOException ignored) {
                        // A locked class file is skipped; the compile overwrites it anyway — and it still counts.
                        remaining++;
                    }
                }
            } catch (IOException ignored) {
                // An unreadable output directory contributes nothing.
            }
            // The walk already happened; the maintained count rides it instead of a second one.
            classCountByOutput.put(output.toAbsolutePath().normalize(), remaining);
        }
        return deletedClassCount;
    }

    /** How many class files the last clean rebuild kept because another tool owns them. */
    int keptForeignClassCount() {
        return keptForeignClassCount;
    }

    /** Whether a source in {@code group} would produce this class file, so deleting it loses nothing. */
    boolean hasRegeneratingSource(Path classFile, List<IncrementalBuildService.SourceRoot> group) {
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
        for (IncrementalBuildService.SourceRoot root : group) {
            Path candidate = directory.isEmpty()
                    ? root.root().resolve(fileName)
                    : root.root().resolve(directory).resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return true;
            }
        }
        return false;
    }
}
