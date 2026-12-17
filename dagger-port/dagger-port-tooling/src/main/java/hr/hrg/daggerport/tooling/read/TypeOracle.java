package hr.hrg.daggerport.tooling.read;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * A minimal classpath name oracle: simple type name to fully qualified candidates.
 *
 * <p>It answers the one question a textual source model cannot: when a source file writes
 * {@code Thing} under a wildcard import of a package the source tree does not contain — the JDK's
 * {@code java.sql}, or a library's {@code org.bson.codecs.configuration} — which {@code a.b.Thing}
 * is meant. The index is built from {@code .class} entry names only; it does not load classes, so it
 * works for a JDK 25 tool reading Java 8 jars.</p>
 *
 * <p>Two entry sources compose: the caller's classpath entries (directories and jars, scanned as
 * they are) and the running JVM's own modules, read from the {@code jrt:/} file system — JDK types
 * live in no jar on any classpath, so a classpath-only index verifies no {@code java.*} name.</p>
 *
 * <p>The consumer is the wildcard-import rule, not a name search: a file that writes
 * {@code Connection} under {@code import java.sql.*} resolves only if {@code java.sql.Connection}
 * is in the candidate list — the index answers "does this exact FQN exist", never "what else is
 * called this". A name with candidates in two wildcard packages is ambiguous, and the discovery
 * reports it rather than picking one.</p>
 */
public final class TypeOracle {

    public record Resolution(String fqn, List<String> candidates) {
        public Resolution {
            candidates = List.copyOf(candidates);
        }

        public boolean resolved() {
            return fqn != null;
        }
    }

    private final Map<String, List<String>> bySimpleName;

    private TypeOracle(Map<String, List<String>> bySimpleName) {
        this.bySimpleName = bySimpleName;
    }

    public static TypeOracle empty() {
        return new TypeOracle(Map.of());
    }

    /** Scans directories and jars; a missing entry is ignored (the caller reports it). */
    public static TypeOracle of(List<Path> entries) throws IOException {
        Map<String, List<String>> names = new LinkedHashMap<>();
        for (Path entry : entries) {
            if (Files.isDirectory(entry)) {
                try (var walk = Files.walk(entry)) {
                    for (Path file : walk.filter(path -> path.toString().endsWith(".class")).toList()) {
                        add(names, entry.relativize(file).toString());
                    }
                }
            } else if (Files.isRegularFile(entry)) {
                try (JarFile jar = new JarFile(entry.toFile())) {
                    jar.stream().filter(item -> item.getName().endsWith(".class"))
                            .forEach(item -> add(names, item.getName()));
                }
            }
        }
        return new TypeOracle(Map.copyOf(names));
    }

    /**
     * The JDK's own modules on top of the caller's entries: {@code of(entries)} merged with a
     * {@code jrt:/} scan of the running JVM. The FQNs of {@code java.*}/{@code javax.*} names are
     * stable across JDK versions, so the scan is deterministic enough to resolve names with; the
     * caller's entries still win nothing and lose nothing — a name in both lists stays one
     * candidate, because candidates are deduplicated.
     */
    public static TypeOracle ofClasspathAndJdk(List<Path> entries) throws IOException {
        TypeOracle classpath = of(entries);
        Map<String, List<String>> merged = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : classpath.bySimpleName.entrySet()) {
            merged.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        addJdk(merged);
        return new TypeOracle(Map.copyOf(merged));
    }

    public Resolution resolve(String simpleName) {
        List<String> candidates = bySimpleName.getOrDefault(simpleName, List.of());
        if (candidates.size() == 1) {
            return new Resolution(candidates.get(0), candidates);
        }
        return new Resolution(null, candidates);
    }

    public boolean isEmpty() {
        return bySimpleName.isEmpty();
    }

    private static void add(Map<String, List<String>> names, String classEntry) {
        String path = classEntry.replace('\\', '/');
        if (!path.endsWith(".class") || path.contains("$") || path.contains("module-info")) {
            return;
        }
        String fqn = path.substring(0, path.length() - ".class".length()).replace('/', '.');
        int dot = fqn.lastIndexOf('.');
        String simple = dot < 0 ? fqn : fqn.substring(dot + 1);
        List<String> candidates = names.computeIfAbsent(simple, key -> new ArrayList<>());
        if (!candidates.contains(fqn)) {
            candidates.add(fqn);
        }
    }

    /**
     * The running JVM's modules from {@code jrt:/}: every {@code classes} entry under
     * {@code /modules/<module>/} becomes a candidate FQN with the module prefix stripped.
     */
    private static void addJdk(Map<String, List<String>> names) throws IOException {
        URI jrt = URI.create("jrt:/");
        FileSystem fileSystem;
        try {
            fileSystem = FileSystems.getFileSystem(jrt);
        } catch (java.nio.file.FileSystemNotFoundException e) {
            fileSystem = FileSystems.newFileSystem(jrt, Map.of());
        }
        Path modules = fileSystem.getPath("/modules");
        try (Stream<Path> moduleDirs = Files.list(modules)) {
            for (Path moduleDir : moduleDirs.toList()) {
                try (Stream<Path> walk = Files.walk(moduleDir)) {
                    for (Path file : walk.filter(path -> path.toString().endsWith(".class")).toList()) {
                        String entry = modules.relativize(file).toString().replace('\\', '/');
                        int slash = entry.indexOf('/');
                        if (slash >= 0) {
                            add(names, entry.substring(slash + 1));
                        }
                    }
                }
            }
        }
    }
}