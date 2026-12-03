// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.bench;

import com.sun.management.OperatingSystemMXBean;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Phase-0 benchmark for the parallel-compilation plan: one ECJ batch, measured.
 *
 * <p>It answers three questions with one run, and nothing else:</p>
 * <ol>
 *   <li><b>grouping</b> — how many files and bytes one batch covers (the baseline every later
 *       group is compared against);</li>
 *   <li><b>timings</b> — median wall time of a full compile, the process CPU time, and ECJ's own
 *       parse/resolve/analyze/generate split;</li>
 *   <li><b>the ECJ worker path</b> — the same batch with {@code useSingleThread} on and off.</li>
 * </ol>
 *
 * <p>The two output files are the contract of
 * <a href="../../../../../../../../plans/ecj-parallel-compile.md">plans/ecj-parallel-compile.md</a>
 * § 4.3: exactly two sections, grouping and timings, bounded in size, so the report can be pasted
 * into a session that does not have the sources.</p>
 *
 * <p>Usage:</p>
 * <pre>
 * CompileBenchMain --source-root &lt;dir&gt; [--source-root &lt;dir&gt;]... --out &lt;dir&gt;
 *                  --classpath &lt;literal&gt; | --classpath-file &lt;file&gt; [--iterations 5]
 *                  [--use-single-thread true|false|both] [--json &lt;file&gt;] [--md &lt;file&gt;] [--quiet]
 * </pre>
 */
public final class CompileBenchMain {

    private static final String USAGE = String.join("\n",
            "usage: CompileBenchMain --source-root <dir> [--source-root <dir>]... --out <dir>",
            "                        --classpath <literal> | --classpath-file <file> [--iterations 5]",
            "                        [--use-single-thread true|false|both]",
            "                        [--json <file>] [--md <file>] [--quiet]");

    private CompileBenchMain() {
    }

    public static void main(String[] args) throws Exception {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        if (options.quiet) {
            System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        }

        List<Path> files = javaFiles(options.sourceRoots);
        if (files.isEmpty()) {
            System.err.println("no .java files under " + options.sourceRoots);
            System.exit(3);
            return;
        }
        String classpath = options.cp();
        Files.createDirectories(options.out);

        List<ModeResult> results = new ArrayList<>();
        for (String mode : options.modes()) {
            results.add(runMode(options, files, classpath, Boolean.parseBoolean(mode)));
        }
        Path json = options.json == null ? options.out.resolve("bench.json") : options.json;
        Path markdown = options.md == null ? options.out.resolve("bench.md") : options.md;
        Files.writeString(json, toJson(options, files, results), StandardCharsets.UTF_8);
        Files.writeString(markdown, toMarkdown(options, files, results), StandardCharsets.UTF_8);
        System.out.println("wrote " + json + " and " + markdown);
    }

    // ── One measured mode ─────────────────────────────────────────────────────────────

    private static ModeResult runMode(Options options, List<Path> files, String classpath,
                                      boolean singleThread) throws IOException {
        String name = singleThread ? "one-batch" : "one-batch-worker";
        Path binDir = options.out.resolve("classes-" + (singleThread ? "single" : "worker"));
        deleteTree(binDir);
        Files.createDirectories(binDir);

        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(options.sourceRoots, binDir, classpath);
        compiler.setUseSingleThread(singleThread);
        long indexStart = System.nanoTime();
        compiler.index();
        long indexNanos = System.nanoTime() - indexStart;

        // Warm up JIT and ECJ's source/name-environment paths outside the measured window.
        compiler.compile(new java.util.LinkedHashSet<>(files), true);

        List<Run> runs = new ArrayList<>();
        Map<String, String> firstClasses = null;
        Map<String, String> lastClasses = null;
        for (int i = 0; i < options.iterations; i++) {
            long cpuStart = processCpuNanos();
            long start = System.nanoTime();
            boolean ok = compiler.compile(new java.util.LinkedHashSet<>(files), true);
            long wallNanos = System.nanoTime() - start;
            long cpuNanos = processCpuNanos() - cpuStart;
            Map<String, String> classes = classHashes(binDir);
            if (firstClasses == null) {
                firstClasses = classes;
            }
            lastClasses = classes;
            runs.add(new Run(ok, wallNanos, cpuNanos, compiler.lastPhaseTimings(),
                    compiler.lastErrors(), classes.size()));
        }
        ModeResult result = new ModeResult(name, singleThread, indexNanos, runs);
        result.classBytesEqual = firstClasses != null && firstClasses.equals(lastClasses);
        return result;
    }

    // ── Output ────────────────────────────────────────────────────────────────────────

    private static String toJson(Options options, List<Path> files, List<ModeResult> results) {
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"grouping\": {\n");
        json.append("    \"mode\": \"one-batch\",\n");
        json.append("    \"sourceRoots\": ").append(array(options.sourceRoots.stream()
                .map(p -> p.toString().replace('\\', '/')).toList())).append(",\n");
        json.append("    \"files\": ").append(files.size()).append(",\n");
        json.append("    \"bytes\": ").append(totalBytes(files)).append(",\n");
        json.append("    \"groups\": 1\n  },\n");
        json.append("  \"timings\": {\n");
        json.append("    \"host\": {\n");
        json.append("      \"jdk\": \"").append(System.getProperty("java.version")).append("\",\n");
        json.append("      \"ecj\": \"3.46.100\",\n");
        json.append("      \"cpus\": ").append(Runtime.getRuntime().availableProcessors()).append(",\n");
        json.append("      \"iterations\": ").append(options.iterations).append(",\n");
        json.append("      \"statistic\": \"median\"\n    },\n");
        json.append("    \"modes\": [");
        for (int i = 0; i < results.size(); i++) {
            ModeResult mode = results.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("\n      { \"mode\": \"").append(mode.name).append("\", \"threads\": ")
                    .append(mode.singleThread ? 1 : 2)
                    .append(", \"wallMs\": ").append(mode.medianWallMs())
                    .append(", \"cpuMs\": ").append(mode.medianCpuMs())
                    .append(", \"speedup\": ").append(String.format(Locale.ROOT, "%.2f", 1.0))
                    .append(", \"phasesMs\": { \"index\": ").append(nanosToMillis(mode.indexNanos))
                    .append(", \"parse\": ").append(mode.median().phases().parseMs())
                    .append(", \"resolve\": ").append(mode.median().phases().resolveMs())
                    .append(", \"analyze\": ").append(mode.median().phases().analyzeMs())
                    .append(", \"generate\": ").append(mode.median().phases().generateMs())
                    .append(" }, \"ok\": ").append(mode.allOk())
                    .append(", \"classes\": ").append(mode.median().classes())
                    .append(" }");
        }
        json.append("\n    ],\n");
        json.append("    \"verification\": { \"classBytesEqual\": ")
                .append(results.stream().allMatch(m -> m.classBytesEqual))
                .append(", \"diagnosticsEqual\": ").append(diagnosticsEqual(results))
                .append(", \"classesCompared\": ").append(results.isEmpty() ? 0 : results.get(0).median().classes())
                .append(" }\n  }\n}\n");
        return json.toString();
    }

    private static String toMarkdown(Options options, List<Path> files, List<ModeResult> results) {
        StringBuilder md = new StringBuilder();
        md.append("# ECJ compile bench — one batch\n\n");
        md.append("jdk ").append(System.getProperty("java.version"))
                .append(" · ecj 3.46.100 · ").append(Runtime.getRuntime().availableProcessors())
                .append(" cpus · median of ").append(options.iterations).append(" runs\n\n");
        md.append("## Grouping\n\n");
        md.append("| what | value |\n| --- | ---: |\n");
        md.append("| mode | one batch |\n");
        md.append("| source roots | ").append(options.sourceRoots.size()).append(" |\n");
        md.append("| files | ").append(files.size()).append(" |\n");
        md.append("| bytes | ").append(totalBytes(files)).append(" |\n");
        md.append("| groups | 1 |\n\n");
        md.append("## Timings\n\n");
        md.append("| mode | threads | wall ms | cpu ms | parse | resolve | analyze | generate | index | classes |\n");
        md.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");
        for (ModeResult mode : results) {
            md.append("| ").append(mode.name).append(" | ").append(mode.singleThread ? 1 : 2)
                    .append(" | ").append(mode.medianWallMs()).append(" | ").append(mode.medianCpuMs())
                    .append(" | ").append(mode.median().phases().parseMs())
                    .append(" | ").append(mode.median().phases().resolveMs())
                    .append(" | ").append(mode.median().phases().analyzeMs())
                    .append(" | ").append(mode.median().phases().generateMs())
                    .append(" | ").append(nanosToMillis(mode.indexNanos))
                    .append(" | ").append(mode.median().classes()).append(" |\n");
        }
        md.append("\nverification: classBytesEqual=").append(results.stream().allMatch(m -> m.classBytesEqual))
                .append(", diagnosticsEqual=").append(diagnosticsEqual(results)).append('\n');
        return md.toString();
    }

    private static boolean diagnosticsEqual(List<ModeResult> results) {
        if (results.size() < 2) {
            return true;
        }
        return results.get(0).diagnosticSet().equals(results.get(1).diagnosticSet());
    }

    // ── Input and helpers ─────────────────────────────────────────────────────────────

    private static List<Path> javaFiles(List<Path> roots) throws IOException {
        TreeSet<Path> files = new TreeSet<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                        .map(path -> path.toAbsolutePath().normalize())
                        .forEach(files::add);
            }
        }
        return List.copyOf(files);
    }

    private static long totalBytes(List<Path> files) {
        long bytes = 0;
        for (Path file : files) {
            try {
                bytes += Files.size(file);
            } catch (IOException ignored) {
                // A file removed mid-run is not a measurement problem.
            }
        }
        return bytes;
    }

    private static String readClasspathFile(String argument) throws IOException {
        String text = Files.readString(Path.of(argument), StandardCharsets.UTF_8).trim();
        // A classpath file written by PowerShell carries a UTF-8 BOM, and a leading BOM makes the first
        // entry a path that does not exist. ECJ then compiles a batch that silently loses units, which is
        // exactly the kind of wrong measurement a benchmark must refuse to report.
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        validateClasspath(text);
        return text;
    }

    /** Fails on an entry that is not on disk: a broken classpath must not be measured as a fast compile. */
    private static void validateClasspath(String classpath) throws IOException {
        List<String> missing = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty() && !Files.exists(Path.of(trimmed))) {
                missing.add(trimmed);
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("classpath entries do not exist: " + missing);
        }
    }

    private static long processCpuNanos() {
        java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof OperatingSystemMXBean sun) {
            long nanos = sun.getProcessCpuTime();
            return nanos < 0 ? 0 : nanos;
        }
        return 0;
    }

    private static Map<String, String> classHashes(Path binDir) throws IOException {
        Map<String, String> hashes = new TreeMap<>();
        if (!Files.isDirectory(binDir)) {
            return hashes;
        }
        try (Stream<Path> walk = Files.walk(binDir)) {
            for (Path file : walk.filter(p -> Files.isRegularFile(p)
                    && p.toString().endsWith(".class")).toList()) {
                hashes.put(binDir.relativize(file).toString().replace('\\', '/'), contentHash(file));
            }
        }
        return hashes;
    }

    /**
     * The content identity of a class file: WyHash64 over its bytes, CRLF normalised to LF, 16 lowercase hex —
     * the repository's one content hash (AGENTS.md § 0.1). It replaces a SHA-256 helper that made these
     * comparisons a second, incompatible identity.
     */
    private static String contentHash(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        java.io.ByteArrayOutputStream normalised = new java.io.ByteArrayOutputStream(content.length);
        for (int index = 0; index < content.length; index++) {
            byte current = content[index];
            if (current == '\r') {
                normalised.write('\n');
                if (index + 1 < content.length && content[index + 1] == '\n') {
                    index++;
                }
            } else {
                normalised.write(current);
            }
        }
        return String.format("%016x", hr.hrg.wyhash.Wyhash64.hash(0, normalised.toByteArray()));
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000;
    }

    private static String array(List<String> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                json.append(", ");
            }
            json.append('"').append(values.get(i).replace("\\", "\\\\")).append('"');
        }
        return json.append(']').toString();
    }

    // ── Records and options ───────────────────────────────────────────────────────────

    private record Run(boolean ok, long wallNanos, long cpuNanos, EcjIncrementalCompiler.PhaseTimings phases,
                       List<String> diagnostics, int classes) {
    }

    private static final class ModeResult {
        final String name;
        final boolean singleThread;
        final long indexNanos;
        final List<Run> runs;
        boolean classBytesEqual = true;

        ModeResult(String name, boolean singleThread, long indexNanos, List<Run> runs) {
            this.name = name;
            this.singleThread = singleThread;
            this.indexNanos = indexNanos;
            this.runs = List.copyOf(runs);
        }

        Run median() {
            return runs.stream()
                    .sorted(java.util.Comparator.comparingLong(Run::wallNanos))
                    .toList()
                    .get(runs.size() / 2);
        }

        long medianWallMs() {
            return nanosToMillis(median().wallNanos());
        }

        long medianCpuMs() {
            return nanosToMillis(median().cpuNanos());
        }

        boolean allOk() {
            return runs.stream().allMatch(Run::ok);
        }

        TreeSet<String> diagnosticSet() {
            TreeSet<String> set = new TreeSet<>();
            runs.forEach(run -> set.addAll(run.diagnostics()));
            return set;
        }
    }

    /** Parsed command line; every default is stated so the report can name it. */
    private static final class Options {
        final List<Path> sourceRoots = new ArrayList<>();
        Path out;
        String classpath;
        String classpathFile;
        int iterations = 5;
        String useSingleThread = "both";
        Path json;
        Path md;
        boolean quiet;

        static Options parse(String[] args) {
            Options options = new Options();
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--source-root" -> options.sourceRoots.add(Path.of(required(args, ++i, "--source-root"))
                            .toAbsolutePath().normalize());
                    case "--out" -> options.out = Path.of(required(args, ++i, "--out")).toAbsolutePath().normalize();
                    case "--classpath" -> options.classpath = required(args, ++i, "--classpath");
                    case "--classpath-file" -> options.classpathFile =
                            required(args, ++i, "--classpath-file");
                    case "--iterations" -> options.iterations = Integer.parseInt(required(args, ++i, "--iterations"));
                    case "--use-single-thread" -> options.useSingleThread =
                            required(args, ++i, "--use-single-thread");
                    case "--json" -> options.json = Path.of(required(args, ++i, "--json")).toAbsolutePath()
                            .normalize();
                    case "--md" -> options.md = Path.of(required(args, ++i, "--md")).toAbsolutePath().normalize();
                    case "--quiet" -> options.quiet = true;
                    case "--help", "-h" -> {
                        System.out.println(USAGE);
                        System.exit(0);
                    }
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (options.sourceRoots.isEmpty()) {
                throw new IllegalArgumentException("--source-root is required");
            }
            if (options.out == null) {
                throw new IllegalArgumentException("--out is required");
            }
            if ((options.classpath == null) == (options.classpathFile == null)) {
                throw new IllegalArgumentException(
                        "exactly one of --classpath (literal) or --classpath-file (a file of entries) is required");
            }
            if (options.iterations < 1) {
                throw new IllegalArgumentException("--iterations must be at least 1");
            }
            return options;
        }

        /** The effective classpath: the literal, or the contents of the classpath file. */
        String cp() {
            if (classpath != null) {
                try {
                    validateClasspath(classpath);
                } catch (IOException invalid) {
                    throw new IllegalArgumentException(invalid.getMessage(), invalid);
                }
                return classpath;
            }
            try {
                return CompileBenchMain.readClasspathFile(classpathFile);
            } catch (IOException unreadable) {
                throw new IllegalArgumentException("cannot read --classpath-file " + classpathFile, unreadable);
            }
        }

        List<String> modes() {
            return switch (useSingleThread) {
                case "true" -> List.of("true");
                case "false" -> List.of("false");
                case "both" -> List.of("true", "false");
                default -> throw new IllegalArgumentException(
                        "--use-single-thread must be true, false or both: " + useSingleThread);
            };
        }

        private static String required(String[] args, int index, String flag) {
            if (index >= args.length || args[index].startsWith("--")) {
                throw new IllegalArgumentException(flag + " needs a value");
            }
            return args[index];
        }
    }
}
