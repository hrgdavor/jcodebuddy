// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Runs ECJ's compile path a few times on a tiny throwaway fixture so the JIT has compiled it before the
 * first real build.
 *
 * <p>The measured reason: a 3,042-file module cost <strong>11.5 s</strong> in the IDE on its first build after a
 * restart and <strong>4.4 s</strong> from a warm CLI process on the same machine — the same code, ~2.6× apart.
 * A warm-up is the only way to make the JIT "react sooner": the JVM cannot be told to compile code that has
 * not run, so running the same ECJ methods on a few hundred tiny units (a few hundred milliseconds) moves the
 * tiered-compilation cost off the first real build. It is CPU work at startup, on a pooled thread, and it is
 * a setting because a project that never builds large modules should not pay it.</p>
 *
 * <p>The fixture is generated in a temp directory and deleted afterwards: it never touches the project, its
 * outputs or its caches.</p>
 */
final class CompilerWarmup {

    /** Units in the fixture: enough shapes (class, interface, enum, record, generics, lambdas) to reach the
     * parser's, resolver's and code generator's branches. */
    private static final int FILES = 24;

    /** Compile passes: each pass is one parse + resolve + analyze + generate of the fixture. */
    private static final int PASSES = 10;

    private CompilerWarmup() {
    }

    /**
     * Starts the warm-up on a pooled thread, returning immediately. Never throws: a failed warm-up is a lost
     * optimisation, not a broken project.
     */
    static void start(Project project, IncrementalLogService log) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                long startedAt = System.nanoTime();
                int classes = warm();
                log.add("JIT warm-up: " + PASSES + " compiles of " + classes + " class(es) in "
                        + (System.nanoTime() - startedAt) / 1_000_000 + "ms");
            } catch (Throwable unavailable) {
                // A warm-up that cannot run must not surface anywhere: the build works without it.
                log.add("JIT warm-up skipped: " + unavailable.getMessage());
            }
        });
    }

    /** Compiles the fixture {@link #PASSES} times and returns the class count. Package-private for the test. */
    static int warm() throws IOException {
        Path root = Files.createTempDirectory("jcodebuddy-warmup-");
        Path sources = root.resolve("src");
        Path classes = root.resolve("classes");
        try {
            Files.createDirectories(sources.resolve("warm"));
            Files.createDirectories(classes);
            for (int index = 0; index < FILES; index++) {
                Files.writeString(sources.resolve("warm").resolve("Warm" + index + ".java"),
                        source(index), StandardCharsets.UTF_8);
            }
            Set<Path> files = new LinkedHashSet<>();
            try (Stream<Path> walk = Files.walk(sources)) {
                walk.filter(path -> path.toString().endsWith(".java")).forEach(files::add);
            }
            EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(List.of(sources), classes, "");
            compiler.index();
            for (int pass = 0; pass < PASSES; pass++) {
                compiler.compile(files, false);
            }
            return files.size();
        } finally {
            deleteTree(root);
        }
    }

    /** One source with a different shape per index, so the fixture exercises the parser's and resolver's branches. */
    private static String source(int index) {
        String name = "Warm" + index;
        return switch (index % 6) {
            case 0 -> "package warm;\n\npublic class " + name + " {\n"
                    + "    private int count;\n"
                    + "    public int count(int delta) { return count + delta; }\n"
                    + "    public static class Nested { public void run() {} }\n"
                    + "}\n";
            case 1 -> "package warm;\n\npublic interface " + name + " {\n"
                    + "    int count(int delta);\n"
                    + "    default int twice(int value) { return count(value) * 2; }\n"
                    + "}\n";
            case 2 -> "package warm;\n\npublic enum " + name + " { A, B, C;\n"
                    + "    public int rank() { return ordinal(); }\n"
                    + "}\n";
            case 3 -> "package warm;\n\npublic record " + name + "(int x, String label) {\n"
                    + "    public " + name + " {\n        if (x < 0) { throw new IllegalArgumentException(); }\n    }\n"
                    + "}\n";
            case 4 -> "package warm;\n\nimport java.util.List;\nimport java.util.Map;\nimport java.util.function.Function;\n\n"
                    + "public class " + name + "<T extends Comparable<T>> {\n"
                    + "    private final List<T> values;\n"
                    + "    public " + name + "(List<T> values) { this.values = values; }\n"
                    + "    public Map<T, Integer> index(Function<T, Integer> weights) {\n"
                    + "        var result = new java.util.LinkedHashMap<T, Integer>();\n"
                    + "        for (T value : values) { result.put(value, weights.apply(value)); }\n"
                    + "        return result;\n"
                    + "    }\n"
                    + "}\n";
            default -> "package warm;\n\nimport java.util.Comparator;\nimport java.util.List;\n\n"
                    + "public final class " + name + " {\n"
                    + "    public int sum(List<Integer> values) {\n"
                    + "        return values.stream().filter(value -> value != null).mapToInt(Integer::intValue).sum();\n"
                    + "    }\n"
                    + "    public List<Integer> sorted(List<Integer> values) {\n"
                    + "        var copy = new java.util.ArrayList<>(values);\n"
                    + "        copy.sort(Comparator.naturalOrder());\n"
                    + "        return List.copyOf(copy);\n"
                    + "    }\n"
                    + "}\n";
        };
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
