package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    /** Records the identity of one class file this compiler just wrote, from the bytes in hand. */
    void recordOwnClass(Path classFile, byte[] bytes) {
        ownClassHashes.put(classFile.toString(), CompiledHashStore.hash(bytes));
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
        ownClassHashes.keySet().removeIf(path -> path.equals(prefix + ".class") || path.startsWith(prefix + "$"));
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

    /** Records the outputs as this plugin left them, so the next rebuild can tell an external write apart. */
    void rememberOutputStamps() {
        if (service.projectRoot == null) {
            return;
        }
        Map<String, String> stamps = new LinkedHashMap<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            stamps.put(output.toString(), outputSignature(output));
        }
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
     */
    boolean classOutputDrifted(Path source, Map<String, String> classHashes) {
        IncrementalBuildService.SourceRoot root = service.rootFor(source);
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
        long sources = IncrementalBuildService.javaFiles(root.root()).size();
        if (sources < 20) {
            return false;
        }
        long classes = classFileCount(root.output());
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