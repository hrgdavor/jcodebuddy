// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.plan;

import hr.hrg.jcodebuddy.engine.MetadataJson;
import hr.hrg.jcodebuddy.engine.index.ClassIndex;
import hr.hrg.jcodebuddy.engine.index.ClassRecord;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.engine.index.FileMetadata;
import hr.hrg.jcodebuddy.engine.index.MetadataCache;
import hr.hrg.jcodebuddy.engine.index.TypeReference;
import hr.hrg.jcodebuddy.engine.index.TypeReferenceExtractor;
import hr.hrg.jcodebuddy.engine.index.TypeReferenceSite;
import hr.hrg.jcodebuddy.engine.index.TypeReferencesIndex;
import hr.hrg.jcodebuddy.engine.query.IndexTypeResolver;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;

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
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Indexes a project's modules into the engine's class index, so a compile plan can be computed from
 * <strong>resolved type references</strong> rather than from imports, file counts or package names.
 *
 * <p>This is P1.1 of
 * <a href="../../../../../../../../plans/ecj-parallel-compile.md">plans/ecj-parallel-compile.md</a>: the
 * headless half of the planner. It parses Java through {@link SourceReader} — the one Java reader this
 * repository allows (§ R1) — and writes, per module, into
 * {@code <out>/index/<module>/}:</p>
 *
 * <ul>
 *   <li>{@code classes.json} — one row per type, the declaring file, its content identity, relations and
 *       members ({@link ClassIndex});</li>
 *   <li>{@code imports.json} — the file's import lines, so a name can be resolved without re-reading the
 *       file;</li>
 *   <li>{@code type-refs.json} — every written type name resolved against the module's own index, which is
 *       the compile-graph edge source (owner FQN → resolved FQN, with {@code via}/{@code status}).</li>
 * </ul>
 *
 * <h3>What it deliberately does not do</h3>
 * <p>It never writes into the project's own {@code .jcodebuddy/index/}. A measurement run must not replace
 * the table the project's generator maintains, so the index directory is passed explicitly
 * ({@link ClassIndex#forPassAt}) instead of being searched for through the {@code .jcodebuddy} marker rule.
 * For the same reason no {@code README.md} is seeded: this is a tool's derived output, not a module's
 * DEC-026 layout.</p>
 *
 * <p>It reads no classpath. {@code TypeReferenceExtractor} resolves a name from the written form, the
 * file's imports, {@code java.lang} and the same package, so a reference to an external library is
 * {@code RESOLVED} through its import without the library being present — and a reference this module's
 * own sources do not declare stays {@code UNRESOLVED}, which the plan reports as an external edge rather
 * than inventing one.</p>
 */
public final class ProjectIndexer {

    /** The production source-set directories a module is expected to have: {@code src/<set>/java}. */
    private static final String SRC = "src";

    /**
     * The tool's own table beside the class index: every compilation unit of the module, with its size.
     *
     * @see #writeModuleFile
     */
    public static final String MODULE_FILE_NAME = "module.json";

    /** {@link #MODULE_FILE_NAME}'s version. An unknown value is a table the planner must refuse to guess at. */
    public static final int MODULE_FILE_FORMAT = 1;

    /**
     * Beside the index: the files this pass could not read, as {@code absolute path TAB reason}, one per line.
     *
     * <p>Separate from {@code module.json} because it is a <strong>log</strong>, not a table: a caller prints it
     * after the step that produced it, at the very end, so a path (which a report never carries) is available
     * exactly where it is useful. Empty when every file was read.</p>
     */
    public static final String UNREADABLE_FILE_NAME = "unreadable.txt";

    /**
     * Beside the index: per module, the bytes read and written and the time each phase took.
     *
     * <p>A measurement file, not a table: it is rewritten every pass (timings differ) and read by the report, 
     * which is where a decision about caching the index in RAM or memory-mapping it gets its numbers.</p>
     */
    public static final String TIMINGS_FILE_NAME = "timings.json";

    /** The tables one module's index consists of, in the order a report lists them. */
    private static final List<String> TABLE_NAMES = List.of(ClassIndex.FILE_NAME,
            ClassIndex.IMPORTS_FILE_NAME, ClassIndex.MTIME_FILE_NAME, TypeReferencesIndex.FILE_NAME,
            MODULE_FILE_NAME);

    private ProjectIndexer() {
    }

    /**
     * One module of the project, and the source roots its types come from.
     *
     * @param name        the module's unique name in the plan (see {@link #layouts})
     * @param root        the module directory (the base recorded paths are relative to)
     * @param sourceRoots the module's production source roots, sorted
     */
    public record ModuleLayout(String name, Path root, List<Path> sourceRoots) {

        public ModuleLayout {
            sourceRoots = sourceRoots == null ? List.of() : List.copyOf(sourceRoots);
        }

        /**
         * The roots as the class index's {@code sourceRoot} header records them: module-relative, sorted,
         * joined with {@code ,} when there is more than one.
         *
         * <p>One table describes one module's type set, and a module may compile types from several roots
         * ({@code src/main/java} plus a generated root). The header is a diagnostic, so it names all of
         * them rather than pretending the first is the only one.</p>
         */
        public String sourceRootLabel() {
            List<String> labels = new ArrayList<>();
            for (Path sourceRoot : sourceRoots) {
                labels.add(ClassIndex.moduleRelative(root, sourceRoot));
            }
            return String.join(",", labels);
        }
    }

    /**
     * What one module's index pass produced.
     *
     * @param module       the module name (also the {@code classes.json} header)
     * @param indexDir     the directory the three tables were written to
     * @param files        source files the pass read (parsed or reported)
     * @param types        rows in {@code classes.json}
     * @param referenceSites resolved/unresolved reference rows in {@code type-refs.json}
     * @param unresolvedSites the subset whose resolution status is not {@code RESOLVED}
     * @param problems     files that could not be read, as package plus reason — a line that may be printed
     * @param unreadableFiles the same files as absolute path plus reason, for the **end** of the log: a path is
     *                     allowed there, where it is easy to omit from a paste or to open and fix, and nowhere
     *                     else
     */
    public record ModuleIndex(String module, Path indexDir, int files, int types, int referenceSites,
                              int unresolvedSites, List<String> problems, List<String> unreadableFiles) {

        public ModuleIndex {
            problems = problems == null ? List.of() : List.copyOf(problems);
            unreadableFiles = unreadableFiles == null ? List.of() : List.copyOf(unreadableFiles);
        }
    }

    /**
     * The whole run: every module it indexed, and whether any file defeated the read.
     *
     * @param projectRoot the project the module paths are relative to
     * @param outRoot     the derived directory the plan's index lives under
     * @param modules     one row per module, in module-name order
     */
    public record Result(Path projectRoot, Path outRoot, List<ModuleIndex> modules) {

        public Result {
            modules = modules == null ? List.of() : List.copyOf(modules);
        }

        public int files() {
            return modules.stream().mapToInt(ModuleIndex::files).sum();
        }

        public int types() {
            return modules.stream().mapToInt(ModuleIndex::types).sum();
        }

        /** Every unreadable file across the modules: an index that misses types must not look complete. */
        public List<String> problems() {
            List<String> all = new ArrayList<>();
            for (ModuleIndex module : modules) {
                all.addAll(module.problems());
            }
            return List.copyOf(all);
        }

        /**
         * Every unreadable file as {@code absolute path + TAB + reason} — the block a run prints last.
         *
         * <p>Paths are allowed here and only here: a report names packages, but a person who has to fix one file
         * needs its path, and the end of the log is where it can be omitted from a paste or opened in an IDE.
         * The same list is written beside the index ({@link #UNREADABLE_FILE_NAME}) so a caller can print it
         * after the step that produced it.</p>
         */
        public List<String> unreadableFiles() {
            List<String> all = new ArrayList<>();
            for (ModuleIndex module : modules) {
                all.addAll(module.unreadableFiles());
            }
            return List.copyOf(all);
        }
    }

    // ── the pass ──────────────────────────────────────────────────────────────────────────────

    /**
     * Indexes every module of {@code projectRoot} into {@code outRoot/index/…}.
     *
     * @param projectRoot the project root
     * @param modules     explicit module directories, or empty to discover them
     * @param outRoot     the derived directory (the plan's {@code --out})
     */
    public static Result index(Path projectRoot, List<Path> modules, Path outRoot) throws IOException {
        return index(projectRoot, modules, outRoot, null, null, true);
    }

    /**
     * {@link #index(Path, List, Path)} that reports progress, so a long run never looks like a hang.
     *
     * <p>The sink receives one line per module and then every 250 files: a 3,000-file module takes minutes
     * when it is first read, and a silent run is indistinguishable from a stuck one. It is a parameter rather
     * than {@code System.out} because a test must not print, and because the caller decides whether progress
     * belongs on stdout, stderr, or nowhere.</p>
     *
     * @param progress the sink, or {@code null} for silence
     */
    public static Result index(Path projectRoot, List<Path> modules, Path outRoot,
                               java.util.function.Consumer<String> progress) throws IOException {
        return index(projectRoot, modules, outRoot, progress, null, true);
    }

    /**
     * {@link #index(Path, List, Path, java.util.function.Consumer)} with the aggregator directory named.
     *
     * <p>{@code aggregator} is the directory whose {@code pom.xml} lists the modules, when that is not the
     * project root — the core-module-at-the-root layout. Discovery follows <em>that</em> pom's
     * {@code <modules>} and nothing else; without it, the project root's own pom is the definition of the
     * project.</p>
     */
    public static Result index(Path projectRoot, List<Path> modules, Path outRoot,
                               java.util.function.Consumer<String> progress, Path aggregator) throws IOException {
        return index(projectRoot, modules, outRoot, progress, aggregator, true);
    }

    /**
     * {@link #index(Path, List, Path, java.util.function.Consumer, Path)} with the javac syntax check optional.
     *
     * <p>{@code syntaxCheck=false} accepts OpenRewrite's recovered trees: the check is ~24 % of the parse cost
     * (measured 2026-11-27) and the only serial part of a parallel parse, so a caller may trade it for speed.
     * It must say so in its output — a silently unchecked index is a graph with a possible hole in it (F-34:
     * OpenRewrite returns a well-formed tree for source with a syntax error, and javac is the only witness).</p>
     */
    public static Result index(Path projectRoot, List<Path> modules, Path outRoot,
                               java.util.function.Consumer<String> progress, Path aggregator,
                               boolean syntaxCheck) throws IOException {
        if (projectRoot == null) {
            throw new IllegalArgumentException("--project is required");
        }
        if (outRoot == null) {
            throw new IllegalArgumentException("--out is required");
        }
        Path project = projectRoot.toAbsolutePath().normalize();
        Path out = outRoot.toAbsolutePath().normalize();
        List<ModuleIndex> indexed = new ArrayList<>();
        List<ModuleTiming> timings = new ArrayList<>();
        for (ModuleLayout layout : layouts(project, modules, aggregator)) {
            ModuleRun run = indexModule(project, layout, out, progress, syntaxCheck);
            indexed.add(run.index());
            timings.add(run.timing());
        }
        indexed.sort(Comparator.comparing(ModuleIndex::module));
        Result result = new Result(project, out, indexed);
        writeUnreadableFile(out, result);
        writeTimingsFile(out, timings);
        return result;
    }

    /**
     * What one module's pass cost and produced: the unit of {@link #TIMINGS_FILE_NAME}.
     *
     * @param module       the module name
     * @param files        compilation units walked
     * @param sourceBytes  bytes of source read (the files' on-disk sizes)
     * @param tableBytes   bytes of the four tables this pass wrote
     * @param readMs       reading every file's text (the read half of the pass)
     * @param parseMs      parsing that text into the engine's tree (the CPU half)
     * @param writeIndexMs writing {@code classes.json}, its sidecars and {@code module.json}
     * @param refsMs       resolving references into {@code type-refs.json} and writing it
     * @param totalMs      the whole pass
     */
    private record ModuleTiming(String module, int files, long sourceBytes, long tableBytes,
                                long readMs, long parseMs, long writeIndexMs, long refsMs, int parserRetries,
                                int cacheHits, long totalMs, Path indexDir) {
    }

    private record ModuleRun(ModuleIndex index, ModuleTiming timing) {
    }

    /**
     * Writes {@link #UNREADABLE_FILE_NAME}: the run's failures as {@code absolute path TAB reason}, each on one
     * line, empty when every file was read.
     *
     * <p>It exists so the caller can print that block <strong>after</strong> every other line, including the
     * duration: an index run in an {@code all} pass is followed by the plan, the bench and the report, and a
     * failure list buried in the middle is the thing the user cannot easily skip when pasting. The file is also
     * why the paths never have to be printed by the Java step itself.</p>
     */
    private static void writeUnreadableFile(Path out, Result result) throws IOException {
        Path directory = out.resolve("index");
        Files.createDirectories(directory);
        List<String> lines = new ArrayList<>(result.unreadableFiles());
        lines.sort(Comparator.naturalOrder());
        String text = lines.isEmpty() ? "" : String.join(System.lineSeparator(), lines) + System.lineSeparator();
        Files.writeString(directory.resolve(UNREADABLE_FILE_NAME), text, StandardCharsets.UTF_8);
    }

    /**
     * Writes {@link #TIMINGS_FILE_NAME}: per module, the sizes the index touched and the time each phase took.
     *
     * <p>Deliberately not in {@code module.json}: that table is compared between runs, and a millisecond makes
     * every run different. This is a measurement file, replaced each pass, and it is what a decision about
     * caching (RAM vs mmap vs nothing) reads: source bytes and table bytes are the two volumes that decide
     * whether an in-memory index is acceptable.</p>
     */
    private static void writeTimingsFile(Path out, List<ModuleTiming> timings) throws IOException {
        Path directory = out.resolve("index");
        Files.createDirectories(directory);
        List<ModuleTiming> sorted = new ArrayList<>(timings);
        sorted.sort(Comparator.comparing(ModuleTiming::module));
        long sourceBytes = 0;
        long tableBytes = 0;
        long files = 0;
        long readMs = 0;
        long parseMs = 0;
        long writeIndexMs = 0;
        long refsMs = 0;
        int parserRetries = 0;
        int cacheHits = 0;
        long totalMs = 0;
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"format\": 1,\n  \"modules\": [");
        for (int index = 0; index < sorted.size(); index++) {
            ModuleTiming timing = sorted.get(index);
            sourceBytes += timing.sourceBytes();
            tableBytes += timing.tableBytes();
            files += timing.files();
            readMs += timing.readMs();
            parseMs += timing.parseMs();
            writeIndexMs += timing.writeIndexMs();
            refsMs += timing.refsMs();
            parserRetries += timing.parserRetries();
            cacheHits += timing.cacheHits();
            totalMs += timing.totalMs();
            json.append(index == 0 ? "\n" : ",\n");
            json.append("    { \"module\": \"").append(MetadataJson.escape(timing.module()))
                    .append("\", \"files\": ").append(timing.files())
                    .append(", \"sourceBytes\": ").append(timing.sourceBytes())
                    .append(", \"tableBytes\": ").append(timing.tableBytes())
                    .append(", \"readMs\": ").append(timing.readMs())
                    .append(", \"parseMs\": ").append(timing.parseMs())
                    .append(", \"writeIndexMs\": ").append(timing.writeIndexMs())
                    .append(", \"refsMs\": ").append(timing.refsMs())
                    .append(", \"parserRetries\": ").append(timing.parserRetries())
                    .append(", \"cacheHits\": ").append(timing.cacheHits())
                    .append(", \"totalMs\": ").append(timing.totalMs())
                    .append(" }");
        }
        json.append(sorted.isEmpty() ? "],\n" : "\n  ],\n");
        // Per-table totals: which table a caching decision would have to hold (or memory-map) is the question,
        // and `type-refs.json` and `classes.json` are very different sizes.
        Map<String, Long> tables = new LinkedHashMap<>();
        for (String name : TABLE_NAMES) {
            long bytes = 0;
            for (ModuleTiming timing : sorted) {
                Path file = timing.indexDir().resolve(name);
                if (Files.isRegularFile(file)) {
                    bytes += Files.size(file);
                }
            }
            tables.put(name, bytes);
        }
        json.append("  \"tables\": {");
        int tableIndex = 0;
        for (Map.Entry<String, Long> table : tables.entrySet()) {
            json.append(tableIndex++ == 0 ? "" : ", ");
            json.append('"').append(MetadataJson.escape(table.getKey())).append("\": ").append(table.getValue());
        }
        json.append("},\n");
        json.append("  \"total\": { \"files\": ").append(files)
                .append(", \"sourceBytes\": ").append(sourceBytes)
                .append(", \"tableBytes\": ").append(tableBytes)
                .append(", \"readMs\": ").append(readMs)
                .append(", \"parseMs\": ").append(parseMs)
                .append(", \"writeIndexMs\": ").append(writeIndexMs)
                .append(", \"refsMs\": ").append(refsMs)
                .append(", \"parserRetries\": ").append(parserRetries)
                .append(", \"cacheHits\": ").append(cacheHits)
                .append(", \"totalMs\": ").append(totalMs).append(" }\n}\n");
        Files.writeString(directory.resolve(TIMINGS_FILE_NAME), json.toString(), StandardCharsets.UTF_8);
    }

    /** One module: read its files, write its three tables, resolve its references. */
    private static ModuleRun indexModule(Path projectRoot, ModuleLayout layout, Path outRoot,
            java.util.function.Consumer<String> progress, boolean syntaxCheck) throws IOException {
        long moduleStart = System.nanoTime();
        if (layout.sourceRoots().isEmpty()) {
            throw new IOException("module " + layout.name() + " has no production source root under " + layout.root()
                    + ": expected one of src/*/java with 'test' excluded. A <packaging>pom</packaging> parent is a "
                    + "route, not a module: pass its modules, the aggregator root as --maven-root, or the whole "
                    + "project and let discovery follow the root pom.");
        }
        Path indexDir = outRoot.resolve("index").resolve(layout.name());
        Path indexFile = indexDir.resolve(ClassIndex.FILE_NAME);
        // Carry the previous table forward so a row whose content is unchanged keeps the instant its
        // checksum was calculated at: two runs over an unchanged tree then produce the same bytes, which is
        // what makes the index (and everything derived from it) comparable between runs.
        ClassIndex previous = Files.isRegularFile(indexFile)
                ? ClassIndex.readAt(indexFile, layout.root(), null)
                : null;
        ClassIndex index = ClassIndex.forPassAt(indexDir, layout.root(), layout.sourceRootLabel());
        if (previous != null) {
            index.merge(previous);
        }

        List<Path> files = javaFiles(layout.sourceRoots());
        if (progress != null) {
            progress.accept("index " + layout.name() + ": " + files.size() + " file(s) to read");
        }
        List<String> problems = new ArrayList<>();
        // Packages, not paths, for the lines printed during the run and for the plan: a project's file names are
        // its own. The paths are collected separately, for the block the run prints LAST (a person fixing one
        // file needs its path, and the end of the log is where it can be left out of a paste).
        TreeSet<String> unreadablePackages = new TreeSet<>();
        List<String> unreadableFiles = new ArrayList<>();
        List<UnitFile> units = new ArrayList<>(files.size());
        // The type names each file's *bodies* use, collected while the tree is in hand. Resolved after every file
        // is in the index, because a same-package name is only resolvable once the module's types are known.
        Map<String, Set<String>> bodyNames = new LinkedHashMap<>();
        // Per-file cache. The engine's MetadataCache decides whether a file's stored facts are current (stat
        // first, hash only when the stat moved — DEC-041), and this pass keeps the body names it cannot carry in
        // a small TSV keyed by the same checksum. A hit skips read and parse; the rows are already in the table
        // because `merge(previous)` copied them, which is also what keeps their timestamps stable.
        MetadataCache cache = new MetadataCache(outRoot.resolve("cache"));
        Map<String, BodyNames> previousBodies = readBodies(outRoot, layout.name());
        Map<String, BodyNames> nextBodies = new LinkedHashMap<>();
        int cacheHits = 0;
        int processed = 0;
        int parserRetries = 0;
        long readNanos = 0;
        long parseNanos = 0;
        for (Path file : files) {
            if (progress != null && ++processed % 250 == 0) {
                progress.accept("index " + layout.name() + ": " + processed + "/" + files.size() + " files");
            }
            String relative = ClassIndex.moduleRelative(layout.root(), file);
            long bytes;
            try {
                bytes = Files.size(file);
            } catch (IOException statFailed) {
                bytes = -1L;
            }
            // A hit needs all three: the cache says the file is current, the body names were stored for that same
            // checksum, and the previous table is what supplies the rows we are about to skip parsing.
            FileMetadata cached = previous == null ? null : cache.entryFor(relative, file, null);
            BodyNames cachedBody = previousBodies.get(relative);
            if (cached != null && cachedBody != null && cached.checksum().equals(cachedBody.hash())) {
                // The facts are the cache's, not the table's: absorbing them is what makes "skip the parse" also
                // keep the rows, and it is the same entry the previous pass wrote (same checksum, same set).
                index.absorb(cached);
                units.add(new UnitFile(relative, bytes));
                bodyNames.put(relative, new LinkedHashSet<>(cachedBody.names()));
                nextBodies.put(relative, cachedBody);
                cacheHits++;
                continue;
            }
            String source;
            long readStart = System.nanoTime();
            try {
                source = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                readNanos += System.nanoTime() - readStart;
                String packageName = packageOf(layout, relative);
                unreadablePackages.add(packageName);
                String reason = firstLine(unreadable.getMessage());
                problems.add("unreadable package=" + packageLabel(packageName) + " reason=" + reason);
                unreadableFiles.add(absolutize(layout, relative) + "\t" + reason);
                index.addFile(relative);
                units.add(new UnitFile(relative, bytes));
                continue;
            }
            readNanos += System.nanoTime() - readStart;
            units.add(new UnitFile(relative, bytes));
            long parseStart = System.nanoTime();
            SourceReader.Read read = SourceReader.readText(source, syntaxCheck);
            if (!read.readable() || read.unit() == null) {
                // A failure after thousands of parses in one JVM can be the visitor's accumulated state, not the
                // file: measured 2026-11-27, a file that parses in a fresh process failed here with a javac
                // NullPointerException, and the same file parsed once the parser was rebuilt. A fresh parser
                // costs one classpath scan, and only a failing file pays it.
                SourceReader.resetParser();
                read = SourceReader.readText(source, syntaxCheck);
                parserRetries++;
            }
            parseNanos += System.nanoTime() - parseStart;
            if (!read.readable() || read.unit() == null) {
                String packageName = packageOf(layout, relative);
                unreadablePackages.add(packageName);
                List<String> reasons = SourceReader.problemsIn(source);
                String reason = reasons.isEmpty() ? "javac rejected the text" : firstLine(reasons.get(0));
                problems.add("unparseable package=" + packageLabel(packageName) + " reason=" + reason);
                unreadableFiles.add(absolutize(layout, relative) + "\t" + reason);
                // Registered as a file with no type, so the pass's own report names it rather than letting it
                // vanish from a count. The table keeps no row for it: a file that declares no type has no key
                // in a table keyed by FQN (ClassIndex's contract), which is why the run fails on it instead.
                index.addFile(relative);
                continue;
            }
            // `false` for generated: this tool did not write the file, so it says nothing about it. A DEC-021
            // header on a file is the pass that wrote it asserting that, not this one.
            index.addTypes(relative, read.unit(), source, false);
            Set<String> names = usedNames(read.unit());
            bodyNames.put(relative, names);
            try {
                long lastModified = Files.getLastModifiedTime(file).toMillis();
                String checksum = ContentHash.of(ContentHash.normalizeLineEndings(ContentHash.utf8(source)));
                cache.store(FileMetadata.of(relative, checksum, bytes, lastModified, false,
                        ClassIndex.factsOf(read.unit(), source), TreeQueries.importLines(read.unit())), null);
                nextBodies.put(relative, new BodyNames(checksum, List.copyOf(names)));
            } catch (IOException | RuntimeException cacheFailed) {
                // Best effort: a missed cache entry costs a parse next run, never a wrong answer.
                nextBodies.remove(relative);
            }
        }
        writeBodies(outRoot, layout.name(), nextBodies);
        long writeStart = System.nanoTime();
        index.write();
        writeModuleFile(indexDir, projectRoot, layout, units, unreadablePackages);
        long writeIndexNanos = System.nanoTime() - writeStart;

        long refsStart = System.nanoTime();
        TypeReferencesIndex references = referencesOf(index, bodyNames);
        references.write(index.indexDir());
        long refsNanos = System.nanoTime() - refsStart;
        int unresolved = 0;
        for (TypeReferenceSite site : references.sites()) {
            if (site.reference().status() != TypeReference.Resolution.RESOLVED) {
                unresolved++;
            }
        }
        long sourceBytes = 0;
        for (UnitFile unit : units) {
            if (unit.bytes() >= 0) {
                sourceBytes += unit.bytes();
            }
        }
        ModuleIndex moduleIndex = new ModuleIndex(layout.name(), indexDir, files.size(), index.size(),
                references.sites().size(), unresolved, problems, unreadableFiles);
        ModuleTiming timing = new ModuleTiming(layout.name(), files.size(), sourceBytes, tableBytes(indexDir),
                millis(readNanos), millis(parseNanos), millis(writeIndexNanos), millis(refsNanos), parserRetries,
                cacheHits, millis(System.nanoTime() - moduleStart), indexDir);
        return new ModuleRun(moduleIndex, timing);
    }

    private static long millis(long nanos) {
        return nanos / 1_000_000;
    }

    /** The four tables of one module, in bytes — what an in-memory or memory-mapped index would have to hold. */
    private static long tableBytes(Path indexDir) throws IOException {
        long bytes = 0;
        for (String name : TABLE_NAMES) {
            Path file = indexDir.resolve(name);
            if (Files.isRegularFile(file)) {
                bytes += Files.size(file);
            }
        }
        return bytes;
    }

    /** The failed file as an absolute path: the form a person can open, printed only in the last block. */
    private static String absolutize(ModuleLayout layout, String relative) {
        return layout.root().resolve(relative).toAbsolutePath().normalize().toString();
    }

    /**
     * One file the pass walked: its module-relative path and its size.
     *
     * @param bytes the file's size, or {@code -1} when it could not be `stat`ed
     */
    private record UnitFile(String path, long bytes) {
    }

    /**
     * Writes {@code module.json} beside the class index: <strong>every</strong> compilation unit of the module,
     * including the ones that declare no type.
     *
     * <p>The class index is keyed by FQN, so a {@code package-info.java} or a {@code module-info.java} has no
     * row in it — correctly, because a file with no type has no key. But the compile plan schedules
     * <em>files</em>, and those files are compiled into the module's output like any other; a plan built from
     * the class index alone would schedule their compilation under nothing, and P3's byte-equality gate would
     * discover the omission as a missing class instead of here as a number. So the tool records the file set
     * it walked, with each file's size, and the planner takes its units from both tables: the type rows say
     * what each file declares, this list says that the file is part of the module.</p>
     *
     * <p>It is the tool's own table, not the engine's: it lives under the tool's {@code --out} and never in a
     * module's committed {@code .jcodebuddy/index/} (whose contents {@code GeneratorGuardTest} pins).</p>
     *
     * <p>{@code root} is the module directory relative to the project root, so an executor can turn a
     * module-relative unit path back into a file: {@code project.resolve(root).resolve(path)}. It is
     * project-relative rather than absolute because this table travels with the project's derived output and
     * an absolute path would describe one machine.</p>
     */
    private static void writeModuleFile(Path indexDir, Path projectRoot, ModuleLayout layout, List<UnitFile> units,
                                        Set<String> unreadablePackages) throws IOException {
        Files.createDirectories(indexDir);
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"format\": ").append(MODULE_FILE_FORMAT).append(",\n");
        json.append("  \"module\": \"").append(MetadataJson.escape(layout.name())).append("\",\n");
        json.append("  \"root\": \"").append(MetadataJson.escape(projectRelative(projectRoot, layout.root())))
                .append("\",\n");
        json.append("  \"sourceRoots\": [");
        for (int at = 0; at < layout.sourceRoots().size(); at++) {
            if (at > 0) {
                json.append(", ");
            }
            json.append('"').append(MetadataJson.escape(ClassIndex.moduleRelative(layout.root(),
                    layout.sourceRoots().get(at)))).append('"');
        }
        json.append("],\n  \"unreadablePackages\": [");
        int at = 0;
        for (String packageName : unreadablePackages) {
            if (at++ > 0) {
                json.append(", ");
            }
            json.append('"').append(MetadataJson.escape(packageName)).append('"');
        }
        json.append("],\n  \"files\": [");
        List<UnitFile> sorted = new ArrayList<>(units);
        sorted.sort(Comparator.comparing(UnitFile::path));
        for (int index = 0; index < sorted.size(); index++) {
            UnitFile file = sorted.get(index);
            json.append(index == 0 ? "\n" : ",\n");
            json.append("    { \"path\": \"").append(MetadataJson.escape(file.path()))
                    .append("\", \"bytes\": ").append(file.bytes()).append(" }");
        }
        json.append(sorted.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
        Files.writeString(indexDir.resolve(MODULE_FILE_NAME), json.toString(), StandardCharsets.UTF_8);
    }

    /**
     * The module's resolved reference table, built from the finished index and nothing else.
     *
     * <p>The resolver is the index itself, which is what makes a same-package or wildcard-imported name
     * resolvable without a classpath and what keeps an external type external: the question "does this
     * module declare the candidate" is answered by the table, never by a guess.</p>
     *
     * <p>Two sources, because a compile graph needs both: the <strong>declarations</strong> of every row
     * (supertypes, field and method signatures — the row extractor) and the <strong>bodies</strong> (every
     * identifier and field-access name the file uses, resolved against this index — the measured gap that made a
     * generated aggregator compile before the types it references existed). A body name that is not a type this
     * module declares is dropped, so the graph gains edges and noise does not.</p>
     */
    private static TypeReferencesIndex referencesOf(ClassIndex index, Map<String, Set<String>> bodyNames) {
        IndexTypeResolver resolver = IndexTypeResolver.over(List.of(index));
        // Deduplicated: the graph needs one edge per (owner, target), and a file that names the same type fifty
        // times produced fifty sites. Measured 2026-11-27 on a 3,042-file module: 140,941 sites for 18,373 edges,
        // 44.8 MB of `type-refs.json` mostly repetition. The first site keeps its role/via, so nothing readable
        // is lost; the unresolved count becomes "distinct unresolved names", which is the number a report means.
        Map<String, TypeReferenceSite> unique = new LinkedHashMap<>();
        Map<String, ClassRecord> ownerByPath = new LinkedHashMap<>();
        for (ClassRecord row : index.rows()) {
            for (TypeReferenceSite site : TypeReferenceExtractor.of(row, index.importsOf(row.path()), resolver)) {
                unique.putIfAbsent(siteKey(site), site);
            }
            ownerByPath.putIfAbsent(row.path(), row);
        }
        for (Map.Entry<String, Set<String>> entry : bodyNames.entrySet()) {
            ClassRecord owner = ownerByPath.get(entry.getKey());
            if (owner == null) {
                continue;
            }
            for (TypeReferenceSite site : TypeReferenceExtractor.bodyOf(owner.fqn(),
                    TypeReferenceExtractor.packageOf(owner), index.importsOf(entry.getKey()), entry.getValue(),
                    resolver)) {
                unique.putIfAbsent(siteKey(site), site);
            }
        }
        return new TypeReferencesIndex(index.moduleName(), List.copyOf(unique.values()));
    }

    /** One reference site's identity: the owner, and either the resolved type or the written name. */
    private static String siteKey(TypeReferenceSite site) {
        TypeReference reference = site.reference();
        String target = reference.status() == TypeReference.Resolution.RESOLVED && reference.resolvedFqn() != null
                ? reference.resolvedFqn()
                : "?" + reference.written();
        return site.ownerFqn() + '\u0000' + target;
    }

    /**
     * Every identifier and field-access name a compiled unit uses, for the body half of the reference table.
     *
     * <p>Deliberately a <em>set of written names</em>, not a resolved graph: resolution needs the whole index
     * (a same-package name is only resolvable once every file is in), while the tree is only in hand during the
     * pass. The names are over-approximate on purpose — a variable named like a type resolves to that type and
     * adds an edge, which can only delay a group, never break it.</p>
     */
    private static Set<String> usedNames(J.CompilationUnit unit) {
        Set<String> names = new LinkedHashSet<>();
        new JavaIsoVisitor<Set<String>>() {
            @Override
            public J.Identifier visitIdentifier(J.Identifier identifier, Set<String> sink) {
                if (identifier.getSimpleName() != null) {
                    sink.add(identifier.getSimpleName());
                }
                return super.visitIdentifier(identifier, sink);
            }

            @Override
            public J.FieldAccess visitFieldAccess(J.FieldAccess fieldAccess, Set<String> sink) {
                if (fieldAccess.getSimpleName() != null) {
                    sink.add(fieldAccess.getSimpleName());
                }
                // A fully-qualified use (`com.example.Target.FIELD`) has no import to resolve its simple name, so
                // the dotted chain of the target is what can resolve: `com.example.Target`. Measured 2026-11-27 —
                // one generated aggregator referenced that way stayed an unresolved name, got no edge, and its
                // referrer was planned before it (one ECJ diagnostic: "cannot be resolved to a variable").
                String dotted = dotted(fieldAccess.getTarget());
                if (dotted != null && !dotted.isEmpty()) {
                    sink.add(dotted);
                }
                return super.visitFieldAccess(fieldAccess, sink);
            }
        }.visit(unit, names);
        return names;
    }

    /** The dotted text of a name chain ({@code com.example.Target}), or {@code null} for anything else. */
    private static String dotted(J tree) {
        if (tree instanceof J.Identifier identifier) {
            return identifier.getSimpleName();
        }
        if (tree instanceof J.FieldAccess fieldAccess) {
            String target = dotted(fieldAccess.getTarget());
            if (target == null || target.isEmpty()) {
                return fieldAccess.getSimpleName();
            }
            return target + "." + fieldAccess.getSimpleName();
        }
        if (tree instanceof J.ParameterizedType parameterized) {
            return dotted(parameterized.getClazz());
        }
        return null;
    }

    /**
     * One file's body names, keyed by the checksum they were collected from.
     *
     * <p>The engine's {@link MetadataCache} holds the file-local facts, but its entry shape has no field for this
     * set — it is the pass's own notion of what the compile graph needs. Storing it beside the cache, keyed by
     * the same checksum, is what lets a cache hit skip the parse without losing an edge.</p>
     */
    private record BodyNames(String hash, List<String> names) {
    }

    /** One line per file: {@code hash<TAB>path<TAB>name,name,...}; a bad line is skipped, never guessed. */
    private static Map<String, BodyNames> readBodies(Path outRoot, String module) {
        Path file = bodiesFile(outRoot, module);
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        Map<String, BodyNames> bodies = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int first = line.indexOf('\t');
                int second = first < 0 ? -1 : line.indexOf('\t', first + 1);
                if (second < 0) {
                    continue;
                }
                String hash = line.substring(0, first);
                String path = line.substring(first + 1, second);
                String joined = line.substring(second + 1);
                bodies.put(path, new BodyNames(hash, joined.isEmpty() ? List.of() : List.of(joined.split(","))));
            }
        } catch (IOException unreadable) {
            return Map.of();
        }
        return bodies;
    }

    private static void writeBodies(Path outRoot, String module, Map<String, BodyNames> bodies) {
        Path file = bodiesFile(outRoot, module);
        try {
            Files.createDirectories(file.getParent());
            StringBuilder text = new StringBuilder();
            for (Map.Entry<String, BodyNames> entry : new TreeMap<>(bodies).entrySet()) {
                text.append(entry.getValue().hash()).append('\t').append(entry.getKey()).append('\t')
                        .append(String.join(",", entry.getValue().names())).append('\n');
            }
            Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unwritable) {
            // Best effort: without the file the next pass parses again, which is slow and still correct.
        }
    }

    private static Path bodiesFile(Path outRoot, String module) {
        return outRoot.resolve("bodies").resolve(module.replaceAll("[^A-Za-z0-9._-]", "_") + ".tsv");
    }

    // ── discovery ─────────────────────────────────────────────────────────────────────────────

    /**
     * The project's modules, in module-name order.
     *
     * <p>With no {@code --module}, the module set is the root POM's <strong>reactor</strong>: the root pom's
     * {@code <modules>}, each declared module followed recursively through its own {@code <modules>}. Nothing
     * else is looked at — a directory elsewhere in the tree holding a {@code pom.xml} and sources is not part
     * of this build and is not a module of the plan. That is Maven's own definition of the project, and it is
     * the one that matters here: a module the aggregator does not list cannot be compiled from the aggregator,
     * so measuring it would fail at the last step instead of the first.</p>
     *
     * <p>When the root pom declares no {@code <modules>}, the root is the project's only module (the
     * single-module layout) and it is indexed alone. {@code aggregator} names the directory whose pom lists the
     * modules when that pom is not the project root's — a core module at the project root with the aggregator in
     * {@code modules_parent/} is legal Maven and exactly that shape.</p>
     *
     * <p>A module's <strong>production</strong> source roots are its {@code src/<set>/java} directories with
     * {@code <set>} not starting with {@code test}. That includes a generated root
     * ({@code src/generated/java}) when a project has one, and excludes test sources, which are not compiled
     * into the module's output and therefore are not a compile unit of the plan.</p>
     *
     * <p><strong>Names must be unique.</strong> The simple directory name is the module name — {@code core}
     * reads better in a group id than {@code impl/core} — and when two modules share one, all colliding
     * modules are named by their project-relative path instead. That is deterministic and never silently
     * merges two modules into one row of the report.</p>
     */
    public static List<ModuleLayout> layouts(Path projectRoot, List<Path> modules) throws IOException {
        return layouts(projectRoot, modules, null);
    }

    /** {@link #layouts(Path, List)} with the aggregator directory named explicitly (see its doc). */
    public static List<ModuleLayout> layouts(Path projectRoot, List<Path> modules, Path aggregator) throws IOException {
        Path project = projectRoot.toAbsolutePath().normalize();
        List<Path> roots = new ArrayList<>();
        if (modules == null || modules.isEmpty()) {
            roots.addAll(discover(project, aggregator == null ? null : aggregator.toAbsolutePath().normalize()));
        } else {
            for (Path module : modules) {
                Path resolved = module.isAbsolute() ? module : project.resolve(module);
                resolved = resolved.toAbsolutePath().normalize();
                if (!Files.isDirectory(resolved)) {
                    throw new IOException("--module is not a directory: " + resolved);
                }
                // A `pom` module is a parent, not code: it has no production sources by design, and naming it is
                // asking for the modules it lists. Expanding it (rather than failing on it) is what makes
                // `--module <aggregator>` mean "the project that aggregator defines".
                if (sourceRootsOf(resolved).isEmpty() && "pom".equals(packagingOf(resolved))) {
                    int before = roots.size();
                    collectModules(resolved, roots, new LinkedHashSet<>());
                    if (roots.size() == before) {
                        throw new IOException("--module " + resolved + " is a pom module that declares no module "
                                + "with production sources, so there is nothing to index");
                    }
                    continue;
                }
                roots.add(resolved);
            }
        }
        roots = roots.stream().distinct().sorted().toList();

        Map<Path, List<Path>> sourceRoots = new LinkedHashMap<>();
        for (Path root : roots) {
            sourceRoots.put(root, sourceRootsOf(root));
        }

        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Path root : roots) {
            counts.merge(root.getFileName() == null ? root.toString() : root.getFileName().toString(), 1, Integer::sum);
        }
        List<ModuleLayout> layouts = new ArrayList<>();
        for (Path root : roots) {
            String simple = root.getFileName() == null ? root.toString() : root.getFileName().toString();
            String name = counts.getOrDefault(simple, 0) > 1 ? projectRelative(project, root) : simple;
            layouts.add(new ModuleLayout(name, root, sourceRoots.get(root)));
        }
        layouts.sort(Comparator.comparing(ModuleLayout::name));
        return List.copyOf(layouts);
    }

    /**
     * The modules the root POM's reactor declares, each followed through its own {@code <modules>}.
     *
     * <p>A declared module that does not exist is a broken build and is reported as such, naming the directory
     * and the pom that declared it — Maven refuses the build for the same reason. A directory that only
     * aggregates (a {@code pom} module with no production sources) is traversed but is not itself a module of
     * the plan: it compiles nothing.</p>
     */
    private static List<Path> discover(Path project, Path aggregator) throws IOException {
        Path start = aggregator == null ? project : aggregator;
        Path pom = start.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            throw new IOException("no pom.xml in " + start + (aggregator == null
                    ? " (the project root; a single-module project must have one)"
                    : " (--maven-root must name the directory that holds the aggregator pom)"));
        }
        List<Path> found = new ArrayList<>();
        collectModules(start, found, new LinkedHashSet<>());
        return found;
    }

    private static void collectModules(Path directory, List<Path> found, Set<Path> visited) throws IOException {
        if (!visited.add(directory)) {
            return;
        }
        Path pom = directory.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return;
        }
        // A directory is a module of the plan when it has production sources; an aggregator compiles nothing and
        // is only a route to the modules under it.
        if (!sourceRootsOf(directory).isEmpty()) {
            found.add(directory);
        }
        for (String declared : declaredModules(pom)) {
            Path child = directory.resolve(declared).normalize().toAbsolutePath();
            // Maven accepts a module entry as either a directory or a path to a `pom.xml` (a project here declares
            // `<module>../pom.xml</module>` and builds fine). The module is the directory that holds the pom.
            if (Files.isRegularFile(child) && "pom.xml".equals(child.getFileName() == null ? null
                    : child.getFileName().toString())) {
                child = child.getParent();
            }
            if (!Files.isDirectory(child)) {
                throw new IOException("module '" + declared + "' declared by " + pom + " is not a directory: "
                        + child);
            }
            collectModules(child, found, visited);
        }
    }

    /**
     * The {@code <module>} entries of one {@code pom.xml}, in declaration order.
     *
     * <p>A JDK parser rather than a walk or a regex: the set of modules is the definition of the project, so it
     * is read as XML, with DTDs and external entities refused (a pom is untrusted input to a measurement tool).
     * Missing or malformed XML is reported as a broken build rather than treated as "no modules".</p>
     */
    private static List<String> declaredModules(Path pom) throws IOException {
        NodeList nodes = parsePom(pom).getElementsByTagName("module");
        List<String> modules = new ArrayList<>(nodes.getLength());
        for (int at = 0; at < nodes.getLength(); at++) {
            String text = nodes.item(at).getTextContent();
            if (text != null && !text.isBlank()) {
                modules.add(text.trim());
            }
        }
        return modules;
    }

    /**
     * The module's {@code <packaging>} element, {@code jar} when absent (Maven's default).
     *
     * <p>A {@code pom} module is a parent or aggregator: it has no production sources by design, and naming it
     * must expand to the modules it lists rather than fail for missing sources.</p>
     */
    private static String packagingOf(Path moduleDir) throws IOException {
        Path pom = moduleDir.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return "jar";
        }
        NodeList nodes = parsePom(pom).getElementsByTagName("packaging");
        if (nodes.getLength() == 0) {
            return "jar";
        }
        String text = nodes.item(0).getTextContent();
        return text == null || text.isBlank() ? "jar" : text.trim();
    }

    /** One POM document, read with DTDs and external entities refused (a POM is untrusted input). */
    private static Document parsePom(Path pom) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            return factory.newDocumentBuilder().parse(pom.toFile());
        } catch (ParserConfigurationException | SAXException failed) {
            throw new IOException("could not read " + pom + ": " + firstLine(failed.getMessage()), failed);
        }
    }

    /** The module's {@code src/<set>/java} directories, {@code test} sets excluded, sorted. */
    private static List<Path> sourceRootsOf(Path moduleRoot) throws IOException {
        Path src = moduleRoot.resolve(SRC);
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

    /** Every {@code .java} file under the roots, absolute and sorted, so two runs see one order. */
    private static List<Path> javaFiles(List<Path> sourceRoots) throws IOException {
        TreeSet<Path> files = new TreeSet<>();
        for (Path root : sourceRoots) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                        .filter(path -> path.toString().endsWith(".java"))
                        .map(path -> path.toAbsolutePath().normalize())
                        .forEach(files::add);
            }
        }
        return List.copyOf(files);
    }

    /** {@code path} relative to {@code project} with forward slashes. */
    private static String projectRelative(Path project, Path path) {
        try {
            return project.relativize(path).toString().replace('\\', '/');
        } catch (IllegalArgumentException noRelativePath) {
            return path.getFileName() == null ? path.toString() : path.getFileName().toString();
        }
    }

    /**
     * The Java package a module-relative source path belongs to — the only part of a project's layout this
     * tool is allowed to print.
     *
     * <p>A file's path is the project's own business; its package is what identifies the area to a person and
     * is what a report may say. The answer is the path below the source root, minus the file name, with
     * {@code /} as {@code .}; a file directly under a root is the default package, printed as
     * {@code (default)}.</p>
     *
     * <p>It is derived from the path rather than from a parsed declaration, so it answers for a file whose
     * parse failed — which is exactly when it is needed.</p>
     */
    private static String packageOf(ModuleLayout layout, String relative) {
        for (Path sourceRoot : layout.sourceRoots()) {
            String prefix = ClassIndex.moduleRelative(layout.root(), sourceRoot);
            if (relative.equals(prefix) || relative.startsWith(prefix + "/")) {
                String below = relative.length() <= prefix.length() ? "" : relative.substring(prefix.length() + 1);
                int slash = below.lastIndexOf('/');
                return slash < 0 ? "" : below.substring(0, slash).replace('/', '.');
            }
        }
        int slash = relative.lastIndexOf('/');
        return slash < 0 ? "" : relative.substring(0, slash).replace('/', '.');
    }

    private static String packageLabel(String packageName) {
        return packageName == null || packageName.isEmpty() ? "(default)" : packageName;
    }

    /** The first line of a message: a stack trace's first line names the failure, later lines are its dump. */
    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
