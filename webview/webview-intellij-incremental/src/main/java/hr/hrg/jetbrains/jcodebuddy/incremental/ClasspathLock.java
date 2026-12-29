// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes one module's resolved compile classpath as Maven coordinates, so a runner outside the IDE can rebuild
 * that module's classpath from the local {@code ~/.m2} cache — the role a lock file plays in a JavaScript project.
 *
 * <p><strong>One pair of files per module</strong>, in the module's own directory: {@code classpath-lock.txt} and
 * its companion {@code classpath-lock.hashes}. Both are plain text and meant to be committed. A module's
 * directory is the one holding its {@code pom.xml}, so {@code modules/campaign/classpath-lock.txt} is the
 * classpath of {@code modules/campaign} and the project root's file is the root module's; a runner started for a
 * module reads the file beside it and needs no central map.</p>
 *
 * <p>The lock's format is exactly what a resolver needs: one entry per line, sorted, no comments, no header.
 * <strong>The sort is a commit-stability requirement, not cosmetics:</strong> the classpath is resolved into a
 * set whose order is an implementation detail of the IDE, so a writer that emitted it as-is would produce a
 * different file on every session and every reordered resolution. Sorting means a commit of this file changes
 * only when the resolved entries change and never when their order does.</p>
 *
 * <p>Each line is one of two shapes. A <b>Maven coordinate</b> {@code groupId:artifactId:version} for a
 * third-party jar, located by the runner in the local {@code ~/.m2/repository}. Or a <b>project-relative
 * reference</b> — the dependency's directory under the project root, {@code <module>/target/classes} for a
 * reactor module — for every dependency that lives inside the project: a sibling module's build output, and a
 * reactor module the IDE resolved to an installed jar (a coordinate for one is a name that only resolves on a
 * machine that ran {@code mvn install}; observed 2026-12-24 in a committed lock). The reactor is read from the
 * POM chain — the module's POM leads to its aggregator through {@code <parent>}'s {@code relativePath}, and
 * the aggregator's {@code <modules>} list names the members — so a submodule checkout imported alone still
 * names its siblings (observed 2026-12-24: a server checkout opened alone, its aggregator inside
 * {@code modules_parent/}, siblings under {@code modules/}). A coordinate-less or reference-less lock left a
 * runner unable to rebuild the classpath from the file alone: the reader refused a pasted lock because it
 * named neither the sibling modules' build outputs nor anything else the module's type resolution needs. The
 * JDK and the module's own output are left out: the first is not the project's, the second the runner adds
 * itself. A coordinate is derived from the jar's path inside a Maven repository, which is where the resolved
 * classpath points anyway; a path without that shape is a reference rather than a wrong coordinate.</p>
 *
 * <p>The default can be overridden per module from the POM: {@code jcodebuddy.classpath-lock.siblings} set to
 * {@code coordinate} in the module's or an inherited POM's {@code <properties>} makes in-project dependencies
 * leave the lock as coordinates like every other dependency, for a runner that installs the reactor itself
 * before it reads the lock. The property is read in Maven's inheritance order — the module's POM first, then
 * each parent — and any other value, or none, keeps the default references.</p>
 *
 * <p>The companion is how the lock knows it is stale: it lists the module's POM and every POM above it in the
 * {@code <parent>} chain — dependency management lives in those, and a sibling module's POM is not an input to
 * this module's classpath — each with its WyHash (AGENTS.md § 0.1). A changed companion means the classpath must
 * be resolved again before the next compile.</p>
 */
final class ClasspathLock {

    private static final String FILE = "classpath-lock.txt";

    /** The companion that says whether the lock is still current: one WyHash per POM, path-ordered. */
    private static final String HASH_FILE = "classpath-lock.hashes";

    private static final Pattern REPOSITORY = Pattern.compile(".*[\\\\/]repository[\\\\/](.+)$");

    /**
     * The property that overrides how in-project dependencies leave the lock, read from the module's POM and
     * then each inherited POM in Maven's order; see {@link #siblings(Path)}.
     */
    static final String SIBLINGS_PROPERTY = "jcodebuddy.classpath-lock.siblings";

    /**
     * How in-project dependencies leave the lock. {@link #REFERENCE} (the default) names them as
     * {@code <module>/target/classes} references under the project root; {@link #COORDINATE} names them as
     * coordinates like every other dependency — the shape a lock takes when the runner installs the reactor
     * itself and the reference directories would be stale the moment it reads the file.
     */
    enum Siblings { REFERENCE, COORDINATE }

    private ClasspathLock() {
    }

    /** The lock, in the module's own directory because it is a committed artifact of that module. */
    static Path file(Path moduleDirectory) {
        return moduleDirectory.resolve(FILE);
    }

    /** The companion hash file beside the lock; a mismatch means the lock must be regenerated. */
    static Path hashFile(Path moduleDirectory) {
        return moduleDirectory.resolve(HASH_FILE);
    }

    /**
     * The POMs whose content decides this module's resolved classpath: its own, then each {@code <parent>} in
     * turn. No filesystem walk and no sibling modules — those are separate locks.
     */
    static List<Path> pomFiles(Path moduleDirectory) {
        LinkedHashSet<Path> poms = new LinkedHashSet<>();
        Path pom = moduleDirectory.toAbsolutePath().normalize().resolve("pom.xml");
        while (pom != null && Files.isRegularFile(pom) && poms.add(pom)) {
            pom = parentPom(pom, pom.getParent());
        }
        return List.copyOf(poms);
    }

    /** The {@code <module>} entries of one POM, in document order. */
    private static List<String> modules(Path pom) {
        List<String> modules = new ArrayList<>();
        String content;
        try {
            content = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return modules;
        }
        Matcher matcher = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>").matcher(content);
        while (matcher.find()) {
            String module = matcher.group(1).trim();
            if (!module.isEmpty()) {
                modules.add(module);
            }
        }
        return modules;
    }

    /** The POM a module inherits from, from its {@code <parent>} element, or null when it names none. */
    private static Path parentPom(Path pom, Path directory) {
        String content;
        try {
            content = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return null;
        }
        Matcher parent = Pattern.compile("<parent>(.*?)</parent>", Pattern.DOTALL).matcher(content);
        if (!parent.find()) {
            return null;
        }
        Matcher relative = Pattern.compile("<relativePath>\\s*([^<]+?)\\s*</relativePath>")
                .matcher(parent.group(1));
        String relativePath = relative.find() ? relative.group(1).trim() : "../pom.xml";
        if (relativePath.isEmpty()) {
            return null;
        }
        Path candidate = directory.resolve(relativePath).normalize();
        if (Files.isDirectory(candidate)) {
            candidate = candidate.resolve("pom.xml");
        }
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    /**
     * The reactor this module belongs to, by the artifactId each member's POM declares for itself: the
     * module's own POM leads to its aggregator through {@code <parent>}'s {@code relativePath}, and the
     * aggregator's {@code <modules>} list — relative to the aggregator's directory — names the members,
     * recursively. A submodule checkout imported alone still learns its siblings this way, which is what
     * lets the lock name them as references instead of {@code ~/.m2} coordinates. Never throws: a POM shape
     * this reader does not know leaves the map smaller, never the build broken.
     */
    static Map<String, Path> reactorModules(Path moduleDirectory) {
        Path module = moduleDirectory.toAbsolutePath().normalize();
        Map<String, Path> map = new LinkedHashMap<>();
        String own = artifactId(module.resolve("pom.xml"));
        if (own != null) {
            map.put(own, module);
        }
        Path aggregator = parentPom(module.resolve("pom.xml"), module);
        walkReactor(aggregator, aggregator == null ? null : aggregator.getParent(), map,
                new LinkedHashSet<>(), 0);
        return map;
    }

    private static void walkReactor(Path pom, Path baseDirectory, Map<String, Path> map, Set<Path> visited,
            int depth) {
        if (pom == null || baseDirectory == null || depth > 6
                || !visited.add(pom.toAbsolutePath().normalize())) {
            return;
        }
        String artifact = artifactId(pom);
        if (artifact != null) {
            map.putIfAbsent(artifact, baseDirectory.toAbsolutePath().normalize());
        }
        for (String declared : modules(pom)) {
            Path child = baseDirectory.resolve(declared).normalize();
            if (child.getFileName().toString().endsWith(".xml")) {
                walkReactor(child, child.getParent(), map, visited, depth + 1);
            } else {
                walkReactor(child.resolve("pom.xml"), child, map, visited, depth + 1);
            }
        }
    }

    /**
     * How in-project dependencies leave this module's lock: the value of {@link #SIBLINGS_PROPERTY} in the
     * module's POM, or in the POM it inherits from, in Maven's order. Absent or any other value keeps the
     * default references.
     */
    static Siblings siblings(Path moduleDirectory) {
        for (Path pom : pomFiles(moduleDirectory.toAbsolutePath().normalize())) {
            String value = property(pom, SIBLINGS_PROPERTY);
            if (value != null) {
                return "coordinate".equalsIgnoreCase(value) ? Siblings.COORDINATE : Siblings.REFERENCE;
            }
        }
        return Siblings.REFERENCE;
    }

    private static String property(Path pom, String name) {
        String content;
        try {
            content = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return null;
        }
        Matcher properties = Pattern.compile("<properties>(.*?)</properties>", Pattern.DOTALL).matcher(content);
        while (properties.find()) {
            Matcher property = Pattern
                    .compile("<" + Pattern.quote(name) + ">\\s*([^<]+?)\\s*</" + Pattern.quote(name) + ">")
                    .matcher(properties.group(1));
            if (property.find()) {
                return property.group(1).trim();
            }
        }
        return null;
    }

    /**
     * The companion's text: {@code <wyhash>  <path relative to the module>} per line, in parent order
     * ({@code pom.xml}, then {@code ../pom.xml}, …). Comparing it with the file on disk is the "does the lock
     * need rebuilding" test.
     */
    static String pomHashes(Path moduleDirectory) {
        Path root = moduleDirectory.toAbsolutePath().normalize();
        StringBuilder text = new StringBuilder();
        for (Path pom : pomFiles(root)) {
            String relative = root.relativize(pom).toString().replace('\\', '/');
            try {
                text.append(CompiledHashStore.hash(pom)).append("  ").append(relative).append('\n');
            } catch (IOException unreadable) {
                text.append("unreadable  ").append(relative).append('\n');
            }
        }
        return text.toString();
    }

    /** Writes the lock and its companion for one module; returns the number of lines the file has. */
    static int writeWithHashes(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules) throws IOException {
        return writeWithHashes(moduleDirectory, classpath, projectRoot, reactorModules, Siblings.REFERENCE);
    }

    static int writeWithHashes(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules, Siblings siblings) throws IOException {
        int entries = write(moduleDirectory, classpath, projectRoot, reactorModules, siblings);
        Path hashes = hashFile(moduleDirectory);
        Files.createDirectories(hashes.getParent());
        writeAtomically(hashes, pomHashes(moduleDirectory));
        return entries;
    }

    /** The same, for a caller that has no reactor map: in-project jars then stay coordinates. */
    static int writeWithHashes(Path moduleDirectory, Collection<String> classpath, Path projectRoot)
            throws IOException {
        return writeWithHashes(moduleDirectory, classpath, projectRoot, Map.of());
    }

    /**
     * Writes the lock's lines and returns how many it has. An unreadable or unwritable file is reported as a
     * log line by the caller, never as a build failure.
     */
    static int write(Path moduleDirectory, Collection<String> classpath, Path projectRoot) throws IOException {
        return write(moduleDirectory, classpath, projectRoot, Map.of());
    }

    static int write(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules) throws IOException {
        return write(moduleDirectory, classpath, projectRoot, reactorModules, Siblings.REFERENCE);
    }

    static int write(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules, Siblings siblings) throws IOException {
        List<String> lines = lines(moduleDirectory, classpath, projectRoot, reactorModules);
        Path file = file(moduleDirectory);
        Files.createDirectories(file.getParent());
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            text.append(line).append('\n');
        }
        writeAtomically(file, text.toString());
        return lines.size();
    }

    /**
     * The lock's lines: one per classpath entry, in the shape of the entry. A third-party jar is a Maven
     * coordinate; a dependency that lives inside the project is a reference relative to the <b>project root</b>
     * — {@code <module>/target/classes} for a reactor module, whether the classpath named the module's build
     * directory or an installed jar of it — or, under {@link Siblings#COORDINATE}, the coordinate its POM
     * declares for itself, like every other dependency. The JDK, entries outside the project and the module's
     * own output are left out: the first is not the project's, the second the runner adds itself. A sorted set,
     * so the committed bytes depend on the entries and never on the order the IDE resolved them in.
     */
    static List<String> lines(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules) {
        return lines(moduleDirectory, classpath, projectRoot, reactorModules, Siblings.REFERENCE);
    }

    static List<String> lines(Path moduleDirectory, Collection<String> classpath, Path projectRoot,
            Map<String, Path> reactorModules, Siblings siblings) {
        java.util.TreeSet<String> lines = new java.util.TreeSet<>();
        if (projectRoot == null) {
            for (String entry : classpath) {
                String coordinate = coordinate(entry);
                if (coordinate != null) {
                    lines.add(coordinate);
                }
            }
            return List.copyOf(lines);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        Path module = moduleDirectory.toAbsolutePath().normalize();
        for (String entry : classpath) {
            if (entry == null) {
                continue;
            }
            String coordinate = coordinate(entry);
            if (coordinate != null) {
                Path dependency = reactorModules.get(coordinate.split(":")[1]);
                lines.add(dependency != null && siblings == Siblings.REFERENCE
                        ? relative(root, dependency.resolve("target/classes"))
                        : coordinate);
                continue;
            }
            Path path;
            try {
                path = Path.of(entry);
            } catch (java.nio.file.InvalidPathException unreadable) {
                continue;
            }
            if (!path.isAbsolute()) {
                continue;
            }
            Path absolute = path.toAbsolutePath().normalize();
            // The module's own build output is left out: the runner adds it itself. Only its own output — the
            // target tree under the module — counts: a submodule checkout imported alone has the root as its
            // module, and the siblings' outputs live under it too (a server checkout, 2026-12-24), so a bare
            // "under the module" test would drop every sibling reference with it.
            if (!absolute.startsWith(root) || absolute.equals(module)
                    || absolute.startsWith(module.resolve("target"))) {
                continue;
            }
            if (siblings == Siblings.COORDINATE && isBuildOutput(absolute)) {
                String derived = moduleCoordinate(absolute.getParent().getParent());
                lines.add(derived != null ? derived : relative(root, absolute));
            } else {
                lines.add(relative(root, absolute));
            }
        }
        return List.copyOf(lines);
    }

    /** Whether the path is a module's build output directory, {@code <module>/target/classes}. */
    private static boolean isBuildOutput(Path path) {
        return path.getFileName().toString().equals("classes")
                && path.getParent() != null
                && path.getParent().getFileName().toString().equals("target");
    }

    /** A path under {@code root} as the reference the lock writes for it: forward slashes, root-relative. */
    static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    /**
     * The artifactId a POM declares for itself: the {@code <parent>} block's artifactId is the parent's, not
     * this module's, so the block is dropped before the first {@code <artifactId>} is read.
     */
    static String artifactId(Path pom) {
        if (pom == null || !Files.isRegularFile(pom)) {
            return null;
        }
        String content;
        try {
            content = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return null;
        }
        String own = content.replaceAll("(?s)<parent>.*?</parent>", "");
        Matcher matcher = Pattern.compile("<artifactId>\\s*([^<]+?)\\s*</artifactId>").matcher(own);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    /**
     * The coordinate a module's POM declares for itself, written the way a third-party jar's is: the
     * artifactId its own POM names, and the groupId and version it inherits from the {@code <parent>} chain
     * when its own POM does not name them. Null when the POMs name none of the three — a caller then keeps the
     * reference form rather than invent a coordinate.
     */
    static String moduleCoordinate(Path moduleDirectory) {
        Path module = moduleDirectory.toAbsolutePath().normalize();
        String artifact = artifactId(module.resolve("pom.xml"));
        if (artifact == null) {
            return null;
        }
        String groupId = null;
        String version = null;
        for (Path pom : pomFiles(module)) {
            String content;
            try {
                content = Files.readString(pom, StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                continue;
            }
            String own = content.replaceAll("(?s)<parent>.*?</parent>", "");
            if (groupId == null) {
                groupId = firstTag(own, "groupId");
            }
            if (version == null) {
                version = firstTag(own, "version");
            }
            if (groupId != null && version != null) {
                break;
            }
        }
        return groupId == null || version == null ? null : groupId + ":" + artifact + ":" + version;
    }

    /** The first {@code <tag>value</tag>} in content whose {@code <parent>} block is already dropped. */
    private static String firstTag(String content, String tag) {
        Matcher matcher = Pattern.compile("<" + tag + ">\\s*([^<]+?)\\s*</" + tag + ">").matcher(content);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private static void writeAtomically(Path file, String content) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, content, StandardCharsets.UTF_8);
        Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** {@code groupId:artifactId:version} for every jar that lives in a Maven repository, sorted and unique. */
    static List<String> coordinates(Collection<String> classpath) {
        Set<String> coordinates = new LinkedHashSet<>();
        for (String entry : classpath) {
            String coordinate = coordinate(entry);
            if (coordinate != null) {
                coordinates.add(coordinate);
            }
        }
        List<String> sorted = new ArrayList<>(coordinates);
        sorted.sort(String::compareTo);
        return List.copyOf(sorted);
    }

    /** One entry's coordinate, or {@code null} when it is not a jar inside a Maven repository. */
    static String coordinate(String entry) {
        if (entry == null || !entry.toLowerCase().endsWith(".jar")) {
            return null;
        }
        Matcher matcher = REPOSITORY.matcher(entry.replace('\\', '/'));
        if (!matcher.matches()) {
            return null;
        }
        List<String> segments = new ArrayList<>();
        for (String segment : matcher.group(1).split("/")) {
            if (!segment.isEmpty()) {
                segments.add(segment);
            }
        }
        // <group...>/<artifact>/<version>/<artifact>-<version>[-classifier].jar
        if (segments.size() < 4) {
            return null;
        }
        String fileName = segments.get(segments.size() - 1);
        String version = segments.get(segments.size() - 2);
        String artifact = segments.get(segments.size() - 3);
        if (artifact.isEmpty() || version.isEmpty() || !fileName.startsWith(artifact + "-" + version)) {
            return null;
        }
        String lower = fileName.toLowerCase();
        if (lower.contains("-sources.jar") || lower.contains("-javadoc.jar")) {
            return null;
        }
        StringBuilder group = new StringBuilder();
        for (int index = 0; index < segments.size() - 3; index++) {
            group.append(group.length() == 0 ? "" : ".").append(segments.get(index));
        }
        if (group.length() == 0) {
            return null;
        }
        return group + ":" + artifact + ":" + version;
    }
}
