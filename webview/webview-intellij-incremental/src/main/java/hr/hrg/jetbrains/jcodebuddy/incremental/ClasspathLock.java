// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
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
 * <p>The lock's format is exactly what a resolver needs: {@code groupId:artifactId:version}, one entry per line,
 * sorted, no comments, no header. <strong>The sort is a commit-stability requirement, not cosmetics:</strong> the
 * classpath is resolved into a set whose order is an implementation detail of the IDE, so a writer that emitted it
 * as-is would produce a different file on every session and every reordered resolution. Sorting means a commit of
 * this file changes only when the resolved coordinates change and never when their order does. Entries that are not
 * Maven artifacts (the JDK, module output directories, a project's own classes) are not coordinates and are left
 * out; the runner adds the module's own build output itself. A coordinate is derived from the jar's path inside a
 * Maven repository, which is where the resolved classpath points anyway; a path without that shape is skipped
 * rather than turned into a wrong coordinate.</p>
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

    /** Writes the lock and its companion for one module; returns the coordinate count. */
    static int writeWithHashes(Path moduleDirectory, Collection<String> classpath) throws IOException {
        int entries = write(moduleDirectory, classpath);
        Path hashes = hashFile(moduleDirectory);
        Files.createDirectories(hashes.getParent());
        writeAtomically(hashes, pomHashes(moduleDirectory));
        return entries;
    }

    /**
     * Writes the coordinates of every Maven artifact in {@code classpath} and returns how many lines the file
     * has. An unreadable or unwritable file is reported as a log line by the caller, never as a build failure.
     */
    static int write(Path moduleDirectory, Collection<String> classpath) throws IOException {
        List<String> coordinates = coordinates(classpath);
        // Sort here as well, at the one place that saves the file. `coordinates()` already returns a sorted list, but
        // the property that matters — "the committed file is sorted" — must be guaranteed by the save path itself and
        // not by an upstream helper whose contract could change. Natural String order is locale-independent, so the
        // bytes do not depend on the machine that produced them.
        coordinates = new ArrayList<>(coordinates);
        coordinates.sort(String::compareTo);
        Path file = file(moduleDirectory);
        Files.createDirectories(file.getParent());
        StringBuilder text = new StringBuilder();
        for (String coordinate : coordinates) {
            text.append(coordinate).append('\n');
        }
        writeAtomically(file, text.toString());
        return coordinates.size();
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
