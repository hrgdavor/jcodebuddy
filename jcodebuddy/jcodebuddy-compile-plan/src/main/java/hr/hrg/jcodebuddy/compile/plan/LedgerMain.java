// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.plan;

import hr.hrg.jcodebuddy.compile.CompiledLedger;
import hr.hrg.jcodebuddy.compile.CompiledUnitListener;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;
import hr.hrg.jcodebuddy.engine.index.ContentHash;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Compiles a module once with ECJ and writes its metadata — the bootstrap when no build has run.
 *
 * <p>The rule this serves: the <strong>compiler</strong> is the metadata provider. When a plan is needed before
 * anything compiled, a one-batch ECJ compile is the substitute — never a source parse. ECJ compiles 3,042 files in
 * ~4.4 s against ~197 s of OpenRewrite parsing, and everything these tables hold comes out of that compile: the
 * runtime listener gives per-unit class names (with bytes) and error diagnostics, and the AST captured between
 * ECJ's own begin/finish phases gives each declaration's kind, modifiers, written supertypes, annotations,
 * {@code permits}, members and source span.</p>
 *
 * <p>Two files are written beside each other: {@code <module>.json} (the per-file ledger other tools guard on:
 * path, the engine's WyHash checksum, bytes, status, classes, referenced types) and {@code <module>-types.json}
 * (the declaration rows a generator or report links with).</p>
 *
 * <pre>
 * LedgerMain --project &lt;dir&gt; --module &lt;dir&gt; --out &lt;file.json&gt; [--classpath &lt;entries&gt;] [--quiet]
 * </pre>
 */
public final class LedgerMain {

    private static final String USAGE =
            "usage: LedgerMain --project <dir> --module <dir> --out <file.json> [--classpath <entries>] [--quiet]";

    private LedgerMain() {
    }

    public static void main(String[] args) {
        Path project = null;
        Path module = null;
        Path out = null;
        String classpath = "";
        boolean quiet = false;
        try {
            for (int index = 0; index < args.length; index++) {
                switch (args[index]) {
                    case "--project" -> project = Path.of(required(args, ++index, "--project"));
                    case "--module" -> module = Path.of(required(args, ++index, "--module"));
                    case "--out" -> out = Path.of(required(args, ++index, "--out"));
                    case "--classpath" -> classpath = required(args, ++index, "--classpath");
                    case "--quiet" -> quiet = true;
                    case "--help", "-h" -> {
                        System.out.println(USAGE);
                        return;
                    }
                    default -> {
                        System.err.println("unknown argument: " + args[index]);
                        System.err.println(USAGE);
                        System.exit(2);
                        return;
                    }
                }
            }
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        if (project == null || module == null || out == null) {
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        try {
            int files = write(project, module, out, classpath, quiet ? null : message -> System.err.println(message));
            if (!quiet) {
                System.out.println("ledger: " + files + " file(s) bootstrapped by one ECJ compile");
            }
        } catch (IOException failed) {
            System.err.println("ledger failed: " + failed.getMessage());
            System.exit(4);
        }
    }

    private static String required(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return args[index];
    }

    /** Compiles every production source of {@code module} into a temp dir and writes both metadata files. */
    static int write(Path project, Path module, Path out, String classpath, Consumer<String> progress)
            throws IOException {
        Path moduleRoot = module.toAbsolutePath().normalize();
        List<Path> sourceRoots = sourceRoots(moduleRoot);
        if (sourceRoots.isEmpty()) {
            throw new IOException("module " + moduleRoot + " has no production source root: expected src/*/java "
                    + "with 'test' excluded");
        }
        List<Path> files = javaFiles(sourceRoots);
        Path binDir = Files.createTempDirectory("jcodebuddy-ledger-");
        try {
            if (progress != null) {
                progress.accept("ledger: compiling " + files.size() + " file(s) once with ECJ");
            }
            Map<Path, List<CompiledLedger.ClassFacts>> units = new LinkedHashMap<>();
            Map<Path, Integer> unitErrors = new LinkedHashMap<>();
            Map<Path, List<CompiledUnitListener.TypeRow>> typeRows = new LinkedHashMap<>();
            EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(sourceRoots, binDir, classpath);
            compiler.setUnitListener(new CompiledUnitListener() {
                @Override
                public void unit(Path source, List<CompiledClass> classes, List<String> errors) {
                    List<CompiledLedger.ClassFacts> facts = new ArrayList<>(classes.size());
                    for (CompiledClass compiled : classes) {
                        CompiledLedger.ClassFacts factsForClass = CompiledLedger.facts(compiled.bytes());
                        if (!factsForClass.fqn().isEmpty()) {
                            facts.add(factsForClass);
                        }
                    }
                    if (source != null) {
                        units.put(source.toAbsolutePath().normalize(), facts);
                        if (!errors.isEmpty()) {
                            unitErrors.put(source.toAbsolutePath().normalize(), errors.size());
                        }
                    }
                }

                @Override
                public void typeRows(Path source, List<TypeRow> rows) {
                    if (source != null) {
                        typeRows.put(source.toAbsolutePath().normalize(), List.copyOf(rows));
                    }
                }
            });
            compiler.index();
            boolean ok = compiler.compile(new LinkedHashSet<>(files));
            if (!ok && progress != null) {
                progress.accept("ledger: the compile reported errors; the files that compiled still get their "
                        + "facts, and their status says failed");
            }
            Map<String, List<CompiledLedger.ClassFacts>> bySource = new TreeMap<>();
            for (Path source : files) {
                bySource.putIfAbsent(moduleRoot.relativize(source).toString().replace('\\', '/'),
                        new ArrayList<>());
            }
            for (Map.Entry<Path, List<CompiledLedger.ClassFacts>> unit : units.entrySet()) {
                String relative = moduleRoot.relativize(unit.getKey()).toString().replace('\\', '/');
                bySource.computeIfAbsent(relative, key -> new ArrayList<>()).addAll(unit.getValue());
            }
            Map<String, Integer> errorsBySource = new LinkedHashMap<>();
            for (Map.Entry<Path, Integer> unit : unitErrors.entrySet()) {
                String relative = moduleRoot.relativize(unit.getKey()).toString().replace('\\', '/');
                errorsBySource.merge(relative, unit.getValue(), Integer::sum);
            }
            Map<String, String> checksums = new TreeMap<>();
            for (String path : bySource.keySet()) {
                Path file = moduleRoot.resolve(path);
                if (Files.isRegularFile(file)) {
                    checksums.put(path, ContentHash.of(file));
                }
            }
            List<CompiledLedger.Entry> entries = CompiledLedger.entries(moduleRoot, bySource, errorsBySource,
                    checksums);
            Map<String, String> host = new LinkedHashMap<>();
            host.put("jdk", System.getProperty("java.version"));
            host.put("ecj", "3.46.100");
            host.put("source", "ecj-bootstrap");
            host.put("compileOk", Boolean.toString(ok));
            host.put("root", project.toAbsolutePath().normalize().relativize(moduleRoot).toString()
                    .replace('\\', '/'));
            host.put("sourceRoots", String.join(",", sourceRoots.stream()
                    .map(root -> moduleRoot.relativize(root).toString().replace('\\', '/')).toList()));
            String moduleName = moduleRoot.getFileName() == null ? moduleRoot.toString()
                    : moduleRoot.getFileName().toString();
            CompiledLedger.write(out, moduleName, entries, host);
            writeTypes(out, moduleRoot, typeRows, host, progress);
            return entries.size();
        } finally {
            deleteTree(binDir);
        }
    }

    /**
     * Writes the declaration rows the compile's AST carried, beside the ledger.
     *
     * <p>These are the facts a class file cannot hold: each declaration's kind, modifiers, written supertypes and
     * annotations, its {@code permits} clause, its members, and the source span that links to it. The planner does
     * not need them; generators and reports do. A second file keeps the ledger's shape stable.</p>
     */
    private static void writeTypes(Path ledger, Path moduleRoot, Map<Path, List<CompiledUnitListener.TypeRow>> rowsByFile,
                                   Map<String, String> host, Consumer<String> progress) throws IOException {
        String name = ledger.getFileName().toString();
        Path types = ledger.resolveSibling(name.endsWith(".json")
                ? name.substring(0, name.length() - 5) + "-types.json" : name + "-types.json");
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"format\": 1,\n  \"host\": {");
        int info = 0;
        for (Map.Entry<String, String> entry : host.entrySet()) {
            json.append(info++ == 0 ? "" : ", ").append('"').append(entry.getKey()).append("\": \"")
                    .append(escape(entry.getValue())).append('"');
        }
        json.append("},\n  \"types\": [");
        int written = 0;
        for (Map.Entry<Path, List<CompiledUnitListener.TypeRow>> unit : new TreeMap<>(rowsByFile).entrySet()) {
            String path = moduleRoot.relativize(unit.getKey()).toString().replace('\\', '/');
            for (CompiledUnitListener.TypeRow row : unit.getValue()) {
                json.append(written++ == 0 ? "\n" : ",\n");
                json.append("    {\"path\": \"").append(escape(path)).append('"')
                        .append(", \"fqn\": \"").append(escape(row.fqn())).append('"')
                        .append(", \"enclosing\": \"").append(escape(row.enclosing())).append('"')
                        .append(", \"kind\": \"").append(escape(row.kind())).append('"')
                        .append(", \"modifiers\": ").append(array(row.modifiers()))
                        .append(", \"supertypes\": ").append(array(row.supertypes()))
                        .append(", \"annotations\": ").append(array(row.annotations()))
                        .append(", \"permits\": ").append(array(row.permits()))
                        .append(", \"members\": ").append(members(row.members()))
                        .append(", \"startLine\": ").append(row.startLine())
                        .append(", \"startColumn\": ").append(row.startColumn())
                        .append(", \"endLine\": ").append(row.endLine())
                        .append(", \"endColumn\": ").append(row.endColumn())
                        .append(", \"sourceStart\": ").append(row.sourceStart())
                        .append(", \"sourceEnd\": ").append(row.sourceEnd())
                        .append('}');
            }
        }
        json.append(written == 0 ? "]\n}\n" : "\n  ]\n}\n");
        Files.writeString(types, json.toString(), StandardCharsets.UTF_8);
        if (progress != null) {
            progress.accept("ledger: " + written + " type row(s) with members and spans, written to " + types);
        }
    }

    /** One member row as JSON: what it is, as written, and where. */
    private static String members(List<CompiledUnitListener.MemberRow> members) {
        StringBuilder text = new StringBuilder("[");
        for (int index = 0; index < members.size(); index++) {
            CompiledUnitListener.MemberRow member = members.get(index);
            text.append(index == 0 ? "" : ",")
                    .append("{\"name\": \"").append(escape(member.name())).append('"')
                    .append(", \"kind\": \"").append(escape(member.kind())).append('"')
                    .append(", \"type\": \"").append(escape(member.writtenType())).append('"')
                    .append(", \"modifiers\": ").append(array(member.modifiers()))
                    .append(", \"parameters\": ").append(array(member.parameterTypes()))
                    .append(", \"startLine\": ").append(member.startLine())
                    .append(", \"startColumn\": ").append(member.startColumn())
                    .append(", \"endLine\": ").append(member.endLine())
                    .append(", \"endColumn\": ").append(member.endColumn())
                    .append('}');
        }
        return text.append(']').toString();
    }

    private static String array(List<String> values) {
        StringBuilder text = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            text.append(index == 0 ? "" : ",").append('"').append(escape(values.get(index))).append('"');
        }
        return text.append(']').toString();
    }

    private static String escape(String value) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> text.append("\\\"");
                case '\\' -> text.append("\\\\");
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                default -> {
                    if (current < 0x20) {
                        text.append(String.format("\\u%04x", (int) current));
                    } else {
                        text.append(current);
                    }
                }
            }
        }
        return text.toString();
    }

    /** A module's {@code src/<set>/java} directories, {@code test} sets excluded. */
    static List<Path> sourceRoots(Path moduleRoot) throws IOException {
        Path src = moduleRoot.resolve("src");
        if (!Files.isDirectory(src)) {
            return List.of();
        }
        List<Path> roots = new ArrayList<>();
        try (Stream<Path> sets = Files.list(src)) {
            for (Path set : sets.filter(Files::isDirectory).sorted().toList()) {
                String name = set.getFileName().toString();
                if (name.startsWith("test")) {
                    continue;
                }
                Path java = set.resolve("java");
                if (Files.isDirectory(java)) {
                    roots.add(java);
                }
            }
        }
        return List.copyOf(roots);
    }

    static List<Path> javaFiles(List<Path> sourceRoots) throws IOException {
        TreeSet<Path> files = new TreeSet<>();
        for (Path root : sourceRoots) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                        .forEach(files::add);
            }
        }
        return List.copyOf(files);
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
