package hr.hrg.jcodebuddy.engine.index;

import tools.jackson.databind.JsonNode;

import hr.hrg.jcodebuddy.engine.JcodebuddyDirectory;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;
import org.openrewrite.java.tree.J;
import hr.hrg.jcodebuddy.engine.MetadataJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The module's class index: one row per type the module compiles, keyed by fully qualified name
 * (DEC-029).
 *
 * <h3>What problem this solves</h3>
 * <p>The metadata recorded <em>where a field's locations are</em> and almost nothing about <em>the
 * classes those locations live in</em>: nothing knew a file's content identity, nothing knew a type's
 * kind or modifiers, and the only name a document carried for a file was an id derived from the set of
 * paths one pass happened to index. So every other generator had to re-walk and re-parse the tree to
 * answer "does this type exist, what is it, has it changed", and a path was stated in a table nobody
 * could join against by name.</p>
 *
 * <p>This class answers those questions from one JSON table:</p>
 *
 * <pre>{@code
 * // <module>/.jcodebuddy/index/classes.json
 * { "format": 1, "module": "hipster-entity-example", "sourceRoot": "src/main/java",
 *   "hash": { "algo": "wyhash64", "normalize": "lf", "of": "content" },
 *   "classes": {
 *     "com.example.Person": { "path": "src/main/java/com/example/Person.java", "kind": "interface",
 *       "modifiers": ["abstract", "public"], "line": 14, "depth": 0, "size": 1837,
 *       "checksum": "3f2c8d91a4b7e601",
 *       "hashCalculatedAt": "2026-05-14T09:12:33Z" } } }
 * }</pre>
 *
 * <h3>Why the key is the FQN and not an id</h3>
 * <p>An id — 4 bytes, a hash, a counter, a positional index — is a fact about <em>our pass</em>: it
 * changes when a file moves, when a row is inserted, when the id scheme's salt changes, and it means
 * nothing to a tool that cannot run our writer. A fully qualified name is a fact about the code, and it
 * is the one reference a Java IDE's rename refactor updates everywhere it appears, <strong>including in
 * text files that are not Java</strong>. Choosing a shorter key here would hand this project a class of
 * silent stale references that DEC-019 and DEC-022 exist to prevent. The cost is stated in DEC-029: an
 * FQN is longer than a hash, and a package or type rename changes the key.</p>
 *
 * <h3>Where it is written</h3>
 * <p>{@code <nearest .jcodebuddy above the report directory>/index/classes.json}; when the report
 * directory is not inside a {@code .jcodebuddy} at all — a temp directory in a test — it goes to
 * {@code <report directory>/index/classes.json}. That is why each document carries an emitted
 * {@code classIndex} pointer rather than assuming the layout.</p>
 *
 * <p>The directory's own {@code README.md} is part of DEC-026's layout, so it is written only when the
 * table actually lives in one. A fallback {@code <report dir>/index} is not a module layout, gets no
 * README, and therefore keeps "a report directory holds JSON only" true
 * ({@code GeneratorGuardTest}).</p>
 *
 * <h3>Timestamps</h3>
 * <p>{@code hashCalculatedAt} changes <strong>if and only if</strong> the row's checksum changes (or the
 * row is new): {@link #merge} carries the previous instant forward on unchanged content. That is what
 * makes the table byte-identical across two passes on an unchanged tree, and therefore committable and
 * reviewable in a diff. The clock is injectable so a test can assert it.</p>
 */
public final class ClassIndex {

    /** The table's own version. An unknown value means "do not trust this table" — never guess. */
    public static final int FORMAT = 1;

    /** The table's file name inside {@link #INDEX_DIR_NAME}. */
    public static final String FILE_NAME = "classes.json";

    /**
     * The file-modification sidecar beside the table: FQN to the file's last-modified time.
     *
     * <p>Separate from {@link #FILE_NAME} because of one hard fact: an {@code mtime} is a property of
     * <em>a working tree</em>, not of the source. It cannot survive a fresh checkout or a branch switch,
     * so writing it into the table would make a committed table differ from a regenerated one on every
     * machine — the opposite of what this table is for. Keeping it here lets the table itself stay a
     * content-addressed, portable artifact while a watcher still gets the cheap pre-filter (compare a
     * timestamp before hashing a file) that {@code plan.metadata-locations.md} § 2.3.2 asked for.</p>
     *
     * <p>Written by the same pass as the table, and never read as a correctness input: a missing or
     * mismatched sidecar costs a full hash, which is the only safe answer.</p>
     */
    public static final String MTIME_FILE_NAME = "mtimes.json";

    /**
     * The import lines of each declaring file, as written, in {@code imports.json} beside the table.
     *
     * <p>Absent for a file whose imports were never recorded, and an empty array for a file that writes none: the
     * two are different facts, and a consumer that must name a type has to be able to tell them apart
     * (DEC-040 D4).</p>
     */
    public static final String IMPORTS_FILE_NAME = "imports.json";


    /** The directory name, a sibling of {@code metadata/} under a module's {@code .jcodebuddy/}. */
    public static final String INDEX_DIR_NAME = "index";

    /** The directory's README, required by DEC-026 for every {@code .jcodebuddy/} subfolder. */
    public static final String README_NAME = "README.md";

    /** The instant format of {@code hashCalculatedAt}: ISO-8601 UTC, second precision. */
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);

    /**
     * The index directory's purpose, its table, and what is reserved but not built (DEC-029 § 2.5).
     *
     * <p>Tracked and human-owned: the pass creates this file when it is absent and never overwrites it,
     * so a human's edit survives every later pass (DEC-020's rule applied to this directory).</p>
     */
    public static final String README_TEXT = """
            # The module index

            The module's **class index**, written by the `hipster-entity-generator` pass. Derived output,
            like `metadata/`: ignored by default, and opt-in together with the metadata subtree (see
            `../README.md`, "Track policy").

            ## `classes.json` — the class index

            One row per **type** the module compiles, keyed by its **fully qualified name**: the file that
            declares it, that file's content identity, and the type's kind and modifiers. This is the only
            place in the whole metadata tree where a source path is written — every `file` value in a
            `<Marker>.metadata.json` is an FQN that resolves here, which is what keeps a path from being
            repeated once per location.

            * `format` — the table's own version. A consumer that does not recognise it must refuse the
              table and say why, never guess.
            * `module`, `sourceRoot` — diagnostics, so the file is self-describing when opened directly.
            * `hash` — the content-identity contract: `algo` (the algorithm the checksums use),
              `normalize` (`lf`, i.e. CRLF is normalised to LF before hashing) and `of` (`content`). A
              table whose `hash` does not match the reading build must force a full pass, never a guess.
            * `classes` — FQN to row, sorted by key.

            A row carries:

            * `path` — the declaring file, module-relative with forward slashes, never absolute and never
              `..`.
            * `kind` — `class`, `interface`, `enum`, `record` or `annotation`.
            * `modifiers` — the declaration's Java modifier keywords, **sorted** (`public`, `protected`,
              `private`, `abstract`, `static`, `final`, `sealed`, `non-sealed`, `strictfp`). Sorted so a
              reordered modifier list is not a diff.
            * `enclosing`, `depth` — a member type's enclosing type and how deeply it is nested; `null`
              and `0` for a top-level type. A member type is its own row, so a document can reference
              `…PersonSummary.Record` and have it resolve.
            * `line` — the declaration's start line (its name), 1-based.
            * `generated` — `1` when the pass wrote the file (it carries a DEC-021 header), `0` otherwise.
            * `checksum` — 16 hex characters: `Wyhash64` over the file's bytes with CRLF normalised to LF.
              The same algorithm and the same normalisation the watch agent's own tables use, so the two
              agree about what "the same content" means.
            * `hashCalculatedAt` — the ISO-8601 UTC instant that checksum was **calculated**. It changes if
              and only if `checksum` changes (or the row is new), so it dates the content rather than the
              build: an unchanged tree produces a byte-identical table on every pass.
            * `size` — the file's size in bytes, as hashed.

            The file's last-modified time is **not** in this table: an `mtime` belongs to a working tree
            and cannot survive a checkout, so writing it here would make a committed table differ from a
            regenerated one on every machine. It lives in `mtimes.json` beside this file, which a watcher
            may use as a cheap pre-filter and which nothing treats as a correctness input.

            ### Why the key is a fully qualified name and not an id

            An id — a hash, a counter, a 4-byte value, a positional index — is a fact about the pass that
            wrote it: it changes when a file moves, when a row is inserted, or when the id scheme changes,
            and it means nothing to a tool that cannot run our writer. A fully qualified name is a fact
            about the code, and it is the one reference a Java IDE's rename refactor updates everywhere it
            appears — including in text files that are not Java. That is the trade this index makes, and
            the cost is stated: **a package or type rename changes the key**, so a reference in a document
            is stale until the next pass regenerates it. The pass reports that as a removed row plus an
            added row, and the document it rewrites carries the new name.

            ## `mtimes.json` — the working-tree sidecar

            FQN to the file's last-modified time in epoch milliseconds, written by the same pass as the
            table. It is **not** part of the class index, and deliberately so: an `mtime` is a property of a
            working tree rather than of the source, so a value committed to git would differ on every
            checkout while the content it describes did not. A watcher may compare it against the
            filesystem as a cheap pre-filter before hashing anything; nothing may treat it as a
            correctness input, and a missing or unreadable sidecar simply costs a full hash.

            ## `imports.json` — the file's import lines

            Declaring file to the import lines written in it, in order, as source reads them
            (`import java.util.List;`, `import static java.util.Collections.emptyList;`, `import java.io.*;`).
            A **file** fact like the checksum, which is why it is a sidecar rather than a field repeated on
            every row of a file that declares several types — and it is here rather than left to the reader
            because a consumer that emits source naming the types a declaration names must not have to parse
            the file again (DEC-030, DEC-040 D1).

            A path with **no entry** means the imports were not recorded; an entry with an **empty array**
            means the file writes none. The two are different answers, and DEC-040 D4 is the rule that keeps
            them apart.

            ## Extended tables
            The directory is a *directory of tables*. These depend on more than one file's bytes (resolution,
            a classpath, or the generator graph), so they are separate from `classes.json` and a tool that
            only needs file-local facts can ignore them:

            * `type-refs.json` — resolved type occurrences (`TypeReference`/`TypeReferenceSite`): written
              form, raw type, resolved FQN, resolution status, how it was resolved, candidates. A consumer
              links `List<String>` without re-implementing name resolution.
            * `type-uses.json` — body-level dependency edges (`TypeUseRecord`): method calls, constructor
              calls and capitalized type references, with owner/member.
            * `artifacts.json` — generated artifacts (`ArtifactRecord`): artifact FQN/path, generator and
              version, input FQNs, option names and options hash. This is the graph an incremental pass and
              a UI need; `generated` on a class row stays a boolean.
            * `packages.json` — `package-info.java` facts (`PackageRecord`): package name, file, checksum,
              annotations as written.
            * `modules.json` — `module-info.java` directives (`ModuleRecord`): name, requires, exports,
              opens, uses, provides. OpenRewrite's current Java model does not expose a module declaration,
              so these are read from directive lines and kept as written.
            * `generator` — still reserved: a run-level tooling revision/flags header. Artifact records
              carry the per-artifact generator/version/options; the run-level header is not written yet.
            * a pointer in a generated artifact's DEC-021 header naming the class index row it came from
              — still reserved; the machine-readable form of DEC-019's navigability rule for generated Java.

            `metadata/watch/<toolSet>/metadata.db` remains the watch agent's own cache and is not replaced
            by this directory.

            This README is tracked and human-owned: the pass creates it when it is absent and never
            overwrites it.
            """;

    private final Path indexDir;
    private final Path indexFile;
    private final Path reportDir;
    private final Path moduleRoot;
    private final String moduleName;
    private final String sourceRoot;
    private final boolean insideJcodebuddy;
    private final Clock clock;

    /** Every row, by FQN. Iterated in key order when written, so the file's order is the key sort. */
    private final Map<String, ClassRecord> byFqn = new TreeMap<>();

    /** Every row's FQN, by declaring path — what {@link #fqnForPath} and {@link #byPath} answer from. */
    private final Map<String, List<String>> byPath = new HashMap<>();

    /**
     * The table this pass read before it started, when there was one.
     *
     * <p>It is the reason {@code hashCalculatedAt} can date content rather than the build: the instant is
     * decided at {@link #write} time, once the row's checksum is known, by comparing against this
     * table.</p>
     */
    private ClassIndex previous;

    /**
     * The last-modified times this pass resolved, by FQN — the {@link #MTIME_FILE_NAME} sidecar's content.
     *
     * <p>A row's value is the previous sidecar's when the row's content is unchanged, and the file's own
     * {@code mtime} otherwise: the sidecar answers "when did this row's content last change, as this pass
     * saw it", which is what a pre-filter needs and is stable across passes that changed nothing.</p>
     */
    private final Map<String, Long> mtimes = new TreeMap<>();

    /** The import lines of each declaring file, as written — the {@link #IMPORTS_FILE_NAME} sidecar. */
    private final Map<String, List<String>> imports = new TreeMap<>();


    /** Paths this pass read or wrote that declared no type at all — reported, never given a row. */
    private final TreeSet<String> typeLessFiles = new TreeSet<>();

    private ClassIndex(Path indexDir, Path reportDir, Path moduleRoot, String moduleName, String sourceRoot,
                       boolean insideJcodebuddy, Clock clock) {
        this.indexDir = indexDir;
        this.indexFile = indexDir.resolve(FILE_NAME);
        this.reportDir = reportDir;
        this.moduleRoot = moduleRoot == null ? reportDir : moduleRoot;
        this.moduleName = moduleName == null ? "" : moduleName;
        this.sourceRoot = sourceRoot == null ? "" : sourceRoot;
        this.insideJcodebuddy = insideJcodebuddy;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Resolves the index location for a pass and creates the index.
     *
     * @param reportDir  the directory the marker documents are written to
     * @param moduleRoot the module the recorded paths are relative to
     * @param sourceRoot the module's source root, recorded as a diagnostic
     */
    public static ClassIndex forPass(Path reportDir, Path moduleRoot, Path sourceRoot) {
        return forPass(reportDir, moduleRoot, sourceRoot, Clock.systemUTC());
    }

    /** {@link #forPass(Path, Path, Path)} with an injectable clock, so a test can pin the timestamp. */
    public static ClassIndex forPass(Path reportDir, Path moduleRoot, Path sourceRoot, Clock clock) {
        Path jcodebuddy = nearestJcodebuddy(reportDir);
        Path dir;
        boolean inside;
        if (jcodebuddy != null) {
            dir = jcodebuddy.resolve(INDEX_DIR_NAME);
            inside = true;
        } else {
            dir = reportDir.resolve(INDEX_DIR_NAME);
            inside = false;
        }
        String module = moduleRoot == null || moduleRoot.getFileName() == null
                ? ""
                : moduleRoot.getFileName().toString();
        String relativeSourceRoot = moduleRoot == null || sourceRoot == null
                ? ""
                : moduleRelative(moduleRoot, sourceRoot);
        return new ClassIndex(dir, reportDir, moduleRoot, module, relativeSourceRoot, inside, clock);
    }

    /**
     * A pass whose table is written to <strong>exactly</strong> {@code indexDir}, with no marker rule.
     *
     * <p>{@link #forPass} answers "where does a module keep its index", and that is the right answer for a
     * pass that owns the module it indexes. It is the wrong answer for a <em>tool</em> that measures a
     * project it does not own: the nearest {@code .jcodebuddy} marker would redirect the table into the
     * project's own {@code .jcodebuddy/index/}, replacing a table the project's generator maintains with
     * one written by a measurement run (the parallel-compile planner indexes a tree on demand and writes
     * its tables under its own derived output — see {@code plans/ecj-parallel-compile.md} P1.1).</p>
     *
     * <p>So the directory is a constructor argument here rather than a search result, and the two
     * consequences are deliberate:</p>
     *
     * <ul>
     *   <li>no {@code README.md} is seeded — the directory is a tool's derived output, not a DEC-026 module
     *       layout, and "a report directory holds JSON only" stays true ({@code GeneratorGuardTest});</li>
     *   <li>{@code reportDir}, which only {@link #documentPointer()} and {@link #pointerFrom} read, is the
     *       index directory itself: this pass writes no documents.</li>
     * </ul>
     *
     * @param indexDir   the directory {@code classes.json} and its sidecars are written to
     * @param moduleRoot the module the recorded paths are relative to
     * @param sourceRoot the source root label recorded in the table's header — for a module whose types come
     *                   from several roots, the module-relative roots joined with {@code ,}, because the
     *                   field is a diagnostic and one table describes one module's type set
     */
    public static ClassIndex forPassAt(Path indexDir, Path moduleRoot, String sourceRoot) {
        return forPassAt(indexDir, moduleRoot, sourceRoot, Clock.systemUTC());
    }

    /** {@link #forPassAt(Path, Path, String)} with an injectable clock, so a test can pin the timestamp. */
    public static ClassIndex forPassAt(Path indexDir, Path moduleRoot, String sourceRoot, Clock clock) {
        if (indexDir == null) {
            throw new NullPointerException("indexDir");
        }
        String module = moduleRoot == null || moduleRoot.getFileName() == null
                ? ""
                : moduleRoot.getFileName().toString();
        return new ClassIndex(indexDir, indexDir, moduleRoot, module,
                sourceRoot == null ? "" : sourceRoot, false, clock);
    }

    /**
     * The nearest ancestor (inclusive) that is a {@code .jcodebuddy} <b>marker</b>, or {@code null}.
     *
     * <p>{@link JcodebuddyDirectory#nearestMarker} owns the rule, because a directory of that name is not
     * always a module marker: a page host publishes its port in {@code <project>/.jcodebuddy/webview/}
     * (DEC-032, DEC-033), and the index must not follow a host into a project that was never converted.
     */
    private static Path nearestJcodebuddy(Path start) {
        return JcodebuddyDirectory.nearestMarker(start);
    }

    /** {@code file} relative to {@code base}, with forward slashes; never absolute. */
    public static String moduleRelative(Path base, Path file) {
        try {
            return base.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException noRelativePath) {
            return file.getFileName() == null ? file.toString() : file.getFileName().toString();
        }
    }

    /**
     * Whether {@code path} is a module-relative path this index can hold.
     *
     * <p>The contract is DEC-028 § 3.2.2: forward slashes, never absolute, never {@code ..}, never
     * project-relative. A file outside the module has no such path, and the honest thing is to say so
     * rather than to write a {@code ..} path that means nothing in another module's table.</p>
     */
    public static boolean isModuleRelative(String path) {
        if (path == null || path.isBlank() || path.startsWith("/") || path.startsWith("\\")) {
            return false;
        }
        if (path.contains("\\") || path.matches("^[A-Za-z]:.*")) {
            return false;
        }
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    // ── the writer's API ────────────────────────────────────────────────────────────────────────────

    /**
     * Registers one file's type declarations. Called once per file the pass read or wrote.
     *
     * <p>A file that declares no type (a {@code package-info.java}, a file of only comments)
     * contributes <strong>no row</strong>: the table's key space is types, and a file with none has no
     * key. It is remembered so {@link #typeLessFiles()} can report it rather than let it vanish.</p>
     *
     * <p><strong>Throws when two different paths claim one FQN.</strong> The language makes FQNs unique,
     * so a duplicate means two source roots declare the same type — the case F-44 in this repository is
     * the recorded cost of resolving by iteration order ("last one wins"). A pass that cannot say which
     * of two files it means must not produce a table that pretends there is only one.</p>
     */
    public void addTypes(String moduleRelativePath, List<TypeFacts> types, boolean generated) {
        requireModuleRelative(moduleRelativePath);
        if (types == null || types.isEmpty()) {
            typeLessFiles.add(moduleRelativePath);
            return;
        }
        // A file that declares a type is not type-less, even if an earlier call registered it as such.
        typeLessFiles.remove(moduleRelativePath);
        for (TypeFacts type : types) {
            put(new ClassRecord(type.fqn(), moduleRelativePath, type.kind(), type.modifiers(),
                    type.enclosing(), type.line(), type.depth(), generated, "", null, -1L, type.relations(),
                    type.annotations(), type.members(), type.span(), type.permits()));
        }
    }

    /**
     * Remembers a file the pass read, before (or instead of) its types are known.
     *
     * <p>The walk calls this for every file it visits, so a file that turns out to declare nothing — a
     * {@code package-info.java}, or one the parser could not read — is still named by the pass's report
     * rather than disappearing. {@link #addTypes} upgrades the entry when the file turns out to declare
     * types.</p>
     */
    public void addFile(String moduleRelativePath) {
        requireModuleRelative(moduleRelativePath);
        typeLessFiles.add(moduleRelativePath);
    }

    /**
     * Registers one file's type declarations, reading them from a parsed unit.
     *
     * <p>Phase 6: the unit is an LST, and the source it came from is required alongside it. The
     * declaration's line number is the one fact the LST cannot supply — a node carries no line — so it
     * is resolved against the text (see {@link hr.hrg.jcodebuddy.engine.source.TreeQueries#lineOf}). The
     * FQN and the enclosing chain need no symbol solver: {@code TreeQueries.typesWithEnclosing}
     * captures the ancestry from the traversal cursor, which is what replaces JavaParser's
     * {@code getParentNode()} walk.</p>
     *
     * @param source the exact text {@code unit} was parsed from
     */
    public void addTypes(String moduleRelativePath, J.CompilationUnit unit, String source, boolean generated) {
        List<TypeFacts> types = new ArrayList<>();
        collectTypes(unit, source, types);
        addTypes(moduleRelativePath, types, generated);
        // Recorded here, where the parse is: a file's imports are a fact about the file, and a consumer that
        // must name a type (a generator emitting an implementation) reads them from the sidecar rather than
        // parsing the file again (DEC-040 D1).
        imports.put(moduleRelativePath, TreeQueries.importLines(unit));
    }

    /**
     * Registers one file the pass <strong>wrote</strong>, reading it back from disk.
     *
     * <p>A generated artifact is a file like any other in this table — it declares types, it has content
     * and it can change — so it gets the same treatment, with {@code generated = true}. The caller must
     * invoke this <em>after</em> the file exists, or its size and checksum describe the previous
     * revision.</p>
     */
    public void addGeneratedArtifact(String moduleRelativePath, Path fileOnDisk) throws IOException {
        requireModuleRelative(moduleRelativePath);
        String source = Files.readString(fileOnDisk);
        J.CompilationUnit unit = SourceReader.readSourceText(source);
        if (unit == null) {
            // A generated file this pass cannot read is a bug in an emitter rather than a fact about the
            // tree, and giving it a type-less row would hide it. The pass's own divergence reporter
            // already reports unreadable files, so here the file is simply remembered as type-less —
            // named by the table rather than silently absent from it.
            typeLessFiles.add(moduleRelativePath);
            return;
        }
        addTypes(moduleRelativePath, unit, source, true);
    }

    private void put(ClassRecord row) {
        ClassRecord previous = byFqn.get(row.fqn());
        if (previous != null && !previous.path().equals(row.path())) {
            throw new IllegalStateException("two files declare " + row.fqn() + ": "
                    + previous.path() + " and " + row.path()
                    + ". A fully qualified name is unique in Java, so this is two source roots holding "
                    + "the same type — resolve it (drop one root, or rename one type) rather than "
                    + "letting the pass pick a winner by iteration order.");
        }
        // One FQN per path, whatever order the rows arrive in. Re-registering a file is a normal event —
        // a pass that rewrote an artifact re-reads it, and a base entry absorbed at the start of a pass
        // may be replaced later in the same pass — so the reverse map must be a set, not an append-only
        // list: a duplicate here makes `byPath` report one file's types twice.
        byFqn.put(row.fqn(), row);
        List<String> fqns = byPath.computeIfAbsent(row.path(), __ -> new ArrayList<>());
        if (!fqns.contains(row.fqn())) {
            fqns.add(row.fqn());
        }
    }

    private void requireModuleRelative(String moduleRelativePath) {
        if (!isModuleRelative(moduleRelativePath)) {
            throw new IllegalArgumentException(
                    "not a module-relative path, so it cannot be indexed: " + moduleRelativePath);
        }
    }

    /**
     * Takes one file's base entry into this table — its rows and its import lines — without reading the file.
     *
     * <p>This is DEC-041's D8 in code: the class table is a <strong>projection</strong> of the base entries, so a
     * pass whose entries are all current builds its table by absorbing them and parses nothing. Absorbing is not a
     * second way to add facts and it cannot invent one: it takes {@link FileMetadata} — the strict file-local
     * subset — so a value in the table that the entries do not imply would have to be written here, in this
     * method, in the open.</p>
     *
     * <p>The file facts a row carries (its checksum, size, timestamp) are still resolved from disk by the pass
     * before it writes ({@link #stampFileFacts}); absorbing brings the <em>type</em> facts and the imports, which
     * are the expensive part. Hashing a file is cheap next to parsing it, and it keeps one authority for what the
     * table says about the file's bytes.</p>
     */
    public void absorb(FileMetadata entry) {
        requireModuleRelative(entry.path());
        if (entry.types().isEmpty()) {
            // The same bookkeeping `addTypes` does, so absorbing an entry leaves the table in the state a
            // parse would: a file that declares no type is reported, and one that declares types is not.
            typeLessFiles.add(entry.path());
        } else {
            typeLessFiles.remove(entry.path());
        }
        for (ClassRecord row : entry.types()) {
            put(row);
        }
        // A base entry always records its imports, so absorbing one always answers "none" for a file that writes
        // none rather than leaving it "not recorded" — the entry is the fact, not a guess (DEC-040 D4).
        imports.put(entry.path(), List.copyOf(entry.imports()));
    }

    /**
     * One file's declaration facts, member types included — the row set of one file.
     *
     * <p>Replaces the recursive {@code getMembers()} walk with the cursor-captured tree, so the
     * enclosing chain each FQN needs is already computed. A nested type of a nested type is included,
     * which is what the old recursion did, and the order is source order.</p>
     */
    private static void collectTypes(J.CompilationUnit unit, String source, List<TypeFacts> into) {
        // One javac parse for the whole file: every type's and member's line and span comes from it, so asking
        // per declaration would parse the same text once per declaration (DEC-040 D6).
        hr.hrg.jcodebuddy.engine.source.JavacPositions positions =
                hr.hrg.jcodebuddy.engine.source.JavacPositions.of(source);
        for (TreeQueries.EnclosedType enclosed : TreeQueries.typesWithEnclosing(unit)) {
            into.add(TypeFacts.of(enclosed.declaration(), enclosed.enclosing(), source, positions));
        }
    }

    /**
     * Every fact one file's parse yields, in source order — the base set of DEC-041 D2, before a table is
     * involved.
     *
     * <p>The same one-javac-parse extraction {@link #addTypes} uses, exposed because a base entry needs the facts
     * <em>without</em> a module index to put them in: a per-file cache entry is written from a parse, and the
     * module table is then built from the entries (DEC-041 D4/D8). Exposing this rather than duplicating it is
     * what keeps one extraction path.</p>
     */
    public static List<TypeFacts> factsOf(J.CompilationUnit unit, String source) {
        if (unit == null) {
            return List.of();
        }
        List<TypeFacts> types = new ArrayList<>();
        collectTypes(unit, source, types);
        return List.copyOf(types);
    }

    // ── the reader's API ────────────────────────────────────────────────────────────────────────────

    /** The row {@code fqn} names, or {@code null} when this module has no such type. */
    public ClassRecord row(String fqn) {
        return fqn == null ? null : byFqn.get(fqn);
    }

    /**
     * Every indexed type that names {@code writtenName} as a supertype — the reverse direction 3.0b exists for
     * ("who implements {@code CtxModule}"), answered from the table alone, without parsing a file.
     *
     * <p><strong>The match is on the spelling the source used.</strong> A row records the name as written
     * ({@link TypeRelation} says why), so a caller asking about {@code a.b.CtxModule} finds the types that
     * wrote {@code a.b.CtxModule} and not the ones that wrote {@code CtxModule} after importing it. That is a
     * real limit, stated rather than papered over: closing it needs name resolution over imports, which is
     * search's work (3.0h), and a helper here that guessed would be the confident-wrong-answer this index
     * already learned to avoid. Matching is case-sensitive and includes {@code extends} and {@code implements}
     * edges alike, because "is A a subtype of B" does not depend on which clause made it so.</p>
     *
     * <p>The result is in the table's own order, so two runs answer identically.</p>
     */
    public List<ClassRecord> subtypesOf(String writtenName) {
        if (writtenName == null) {
            return List.of();
        }
        List<ClassRecord> subtypes = new ArrayList<>();
        for (ClassRecord row : byFqn.values()) {
            for (TypeRelation relation : row.relations()) {
                if (writtenName.equals(relation.name())) {
                    subtypes.add(row);
                    break;
                }
            }
        }
        return List.copyOf(subtypes);
    }

    /**
     * What this index can say about {@code fqn} — a fact, or that it cannot answer.
     *
     * <p>This is the shape a consumer should ask in, and {@link #row(String)} is the shape it should not:
     * {@code null} cannot distinguish "this index has no such type" from "this type is not something this
     * index covers" (a JDK type, another module's type, a type the pass has not reached), and a consumer that
     * reads it as the first produces a confident wrong answer. The cause in a {@link TypeAnswer.NotIndexed}
     * therefore names what the index does cover rather than saying the type does not exist.</p>
     *
     * <p>It is deliberately the <em>only</em> answered lookup so far. Members and relations are not row fields
     * yet (3.0b and 3.0h), and the rule that makes this contract worth having is that asking for them must
     * also answer "cannot", never "none".</p>
     */
    public TypeAnswer answer(String fqn) {
        ClassRecord row = row(fqn);
        if (row != null) {
            return TypeAnswer.found(row);
        }
        String module = moduleName() == null ? "this index" : "the index of module '" + moduleName() + "'";
        return TypeAnswer.notIndexed(fqn,
                "not a type in " + module + "; it may be a JDK type, a type of another module, or a type this"
                        + " module's sources do not declare — the engine is not saying it does not exist");
    }

    /** Every row of the file at {@code moduleRelativePath}, in declaration order. */
    public List<ClassRecord> byPath(String moduleRelativePath) {
        List<String> fqns = byPath.get(moduleRelativePath);
        if (fqns == null) {
            return List.of();
        }
        List<ClassRecord> rows = new ArrayList<>(fqns.size());
        for (String fqn : fqns) {
            rows.add(byFqn.get(fqn));
        }
        return rows;
    }

    /** Every row, in FQN order — the order the table is written in. */
    public List<ClassRecord> rows() {
        return List.copyOf(byFqn.values());
    }

    /** How many types the table describes. */
    public int size() {
        return byFqn.size();
    }

    /**
     * The FQN a document should use for the file at {@code moduleRelativePath}: the type the file's
     * first top-level declaration introduces (its primary type).
     *
     * <p>A document names a <em>type</em>, and this is the one the file is named after — a Java file
     * holding {@code PersonSummary.Record} is {@code PersonSummary.java}, so its primary type is
     * {@code …PersonSummary}. A file that declares no type has no FQN to name; that is a bug in the
     * caller (a document referencing a file the table cannot describe), so it fails loudly rather than
     * returning a path that would put a filesystem path back into a document.</p>
     */
    public String fqnForPath(String moduleRelativePath) {
        if (moduleRelativePath == null || moduleRelativePath.isBlank()) {
            return null;
        }
        List<ClassRecord> rows = byPath(moduleRelativePath);
        if (rows.isEmpty()) {
            throw new IllegalStateException("the file has no type in this pass's class index, so no "
                    + "document can name it by FQN: " + moduleRelativePath + " (" + byFqn.size()
                    + " type(s) indexed in " + indexFile + "). Every file a document mentions must be "
                    + "registered with its types before toJson runs.");
        }
        ClassRecord primary = rows.get(0);
        for (ClassRecord candidate : rows) {
            if (candidate.depth() == 0) {
                return candidate.fqn();
            }
        }
        return primary.fqn();
    }

    /** Every path this pass read that declared no type at all — reported, never given a row. */
    public List<String> typeLessFiles() {
        return List.copyOf(typeLessFiles);
    }

    /** The table's file, {@code <index dir>/classes.json}. */
    public Path indexFile() {
        return indexFile;
    }

    /** The directory the table lives in. */
    public Path indexDir() {
        return indexDir;
    }

    /** The {@code module} header value. */
    public String moduleName() {
        return moduleName;
    }

    /** The {@code sourceRoot} header value. */
    public String sourceRoot() {
        return sourceRoot;
    }

    /**
     * The pointer every document of this pass carries: the table's path relative to the report
     * directory, with forward slashes ({@code ../../index/classes.json}).
     *
     * <p>Emitted rather than assumed, so a consumer that has only a document can find the table without
     * knowing the {@code .jcodebuddy} layout — and so the answer stays right for the fallback layout,
     * where the table sits inside the report directory instead of beside it.</p>
     */
    public String documentPointer() {
        return pointerFrom(reportDir);
    }

    /**
     * The pointer a document carries: the table's path relative to the document's own directory, with
     * forward slashes ({@code ../../index/classes.json}). Emitted rather than assumed so a consumer
     * never has to guess the {@code .jcodebuddy} layout.
     */
    public String pointerFrom(Path documentDir) {
        try {
            return documentDir.toAbsolutePath().normalize().relativize(indexFile.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException noRelativePath) {
            return indexFile.getFileName().toString();
        }
    }

    // ── timestamps, merging and change reporting ────────────────────────────────────────────────────

    /** The instant {@code hashCalculatedAt} is written with, at second precision. */
    private String now() {
        return TIMESTAMP.format(Instant.now(clock));
    }

    /**
     * Remembers {@code previous} as the table this pass started from, and returns this index for
     * chaining.
     *
     * <p><strong>This is the only place a timestamp can be carried forward.</strong> The instant is not
     * decided here — at this point no row has a checksum yet, because a checksum is read from the file
     * during the walk and the row may well be about a file the pass has not written yet. It is decided in
     * {@link #write}, where the rule is exact and checkable: a row keeps the previous table's
     * {@code hashCalculatedAt} if and only if its {@code checksum} is unchanged.</p>
     *
     * <p>Without that rule every pass would rewrite every timestamp, the table would differ on every run,
     * and it could neither be committed nor reviewed in a diff.</p>
     */
    public ClassIndex merge(ClassIndex previous) {
        this.previous = previous;
        return this;
    }

    /** What changed between two tables. */
    public enum ChangeKind {
        /** The FQN is in this table and was not in the previous one. */
        ADDED,
        /** The FQN was in the previous table and is not in this one. */
        REMOVED,
        /** The FQN is in both and its file's checksum differs. */
        CONTENT,
        /** The same file appears with a different FQN in the two tables — a type or package rename. */
        RENAMED_TYPE
    }

    /**
     * One difference between two tables.
     *
     * @param kind the difference
     * @param fqn  the FQN in the newer table (for {@link ChangeKind#REMOVED}, the one that left)
     * @param path the declaring file
     */
    public record Change(ChangeKind kind, String fqn, String path) {
        @Override
        public String toString() {
            return kind.name().toLowerCase(java.util.Locale.ROOT) + " " + fqn + " (" + path + ")";
        }
    }

    /**
     * Every difference between {@code previous} and this table, in FQN order — the kernel an incremental
     * pass needs, answered without reading the tree.
     *
     * <p>{@code kind}, {@code modifiers} and {@code generated} are deliberately <em>not</em> change
     * signal of their own: a change to any of them also changes the file's content, which
     * {@link ChangeKind#CONTENT} already reports.</p>
     */
    public List<Change> changedSince(ClassIndex previous) {
        if (previous == null) {
            return List.of();
        }
        List<Change> changes = new ArrayList<>();
        for (ClassRecord current : byFqn.values()) {
            ClassRecord old = previous.row(current.fqn());
            if (old == null) {
                changes.add(new Change(ChangeKind.ADDED, current.fqn(), current.path()));
            } else if (!old.checksum().isBlank() && !current.checksum().isBlank()
                    && !old.checksum().equals(current.checksum())) {
                changes.add(new Change(ChangeKind.CONTENT, current.fqn(), current.path()));
            } else if (!old.path().equals(current.path())) {
                changes.add(new Change(ChangeKind.RENAMED_TYPE, current.fqn(), current.path()));
            }
        }
        for (ClassRecord old : previous.rows()) {
            if (row(old.fqn()) == null) {
                changes.add(new Change(ChangeKind.REMOVED, old.fqn(), old.path()));
            }
        }
        changes.sort((a, b) -> {
            int byFqn = a.fqn().compareTo(b.fqn());
            return byFqn != 0 ? byFqn : a.kind().compareTo(b.kind());
        });
        return changes;
    }

    /** A one-line summary of {@link #changedSince}, for the pass's note. */
    public static String summarize(List<Change> changes) {
        int added = 0;
        int removed = 0;
        int content = 0;
        int renamed = 0;
        for (Change change : changes) {
            switch (change.kind()) {
                case ADDED -> added++;
                case REMOVED -> removed++;
                case CONTENT -> content++;
                case RENAMED_TYPE -> renamed++;
            }
        }
        return added + " added, " + content + " content change(s), " + removed + " removed, "
                + renamed + " renamed";
    }

    // ── writing ─────────────────────────────────────────────────────────────────────────────────────

    /**
     * Writes {@code classes.json} (and, in a module, the directory's README when it is absent).
     *
     * <p>Every row's file facts are resolved here, from the files the pass registered: the checksum, the
     * size and the mtime are read once, and {@code hashCalculatedAt} is stamped only where
     * {@link #merge} did not carry an older instant forward. Deterministic bytes for an unchanged tree:
     * rows in FQN order, no pass-level timestamp, no walk order.</p>
     *
     * @throws IOException when the table cannot be written, or when a registered file cannot be read —
     *                     a row with an invented checksum would be a claim about content nobody looked at
     */
    public void write() throws IOException {
        stampFileFacts();
        writeReadmeIfAbsent();
        Files.createDirectories(indexDir);
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"format\": ").append(FORMAT).append(",\n");
        sb.append("  \"module\": \"").append(MetadataJson.escape(moduleName)).append("\",\n");
        sb.append("  \"sourceRoot\": \"").append(MetadataJson.escape(sourceRoot)).append("\",\n");
        sb.append("  \"hash\": { \"algo\": \"").append(ContentHash.ALGO)
                .append("\", \"normalize\": \"").append(ContentHash.NORMALIZE)
                .append("\", \"of\": \"content\" },\n");
        sb.append("  \"classes\": {");
        if (byFqn.isEmpty()) {
            sb.append("}\n");
        } else {
            sb.append("\n");
            int index = 0;
            for (ClassRecord row : byFqn.values()) {
                appendRow(sb, row, "    ");
                sb.append(index < byFqn.size() - 1 ? ",\n" : "\n");
                index++;
            }
            sb.append("  }\n");
        }
        sb.append("}\n");
        Files.writeString(indexFile, sb.toString(), StandardCharsets.UTF_8);
        writeMtimes();
        writeImports();
    }

    /**
     * Writes the {@code imports.json} sidecar: declaring file to the import lines written in it, in key order.
     *
     * <p>A <strong>file</strong> fact, like the checksum (§ 4) and the mtime ({@link #MTIME_FILE_NAME}) — which is
     * why it is a sidecar rather than a field on every row of the file. It is here because a consumer that emits
     * source naming the types a declaration names has to know how they were named, and reading the file for that
     * is the second parse DEC-030 forbids (DEC-040 D1). A path with no entry means <em>not recorded</em>; an
     * entry with an empty array means the file writes no imports.</p>
     */
    private void writeImports() throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"format\": ").append(FORMAT).append(",\n");
        sb.append("  \"of\": \"").append(FILE_NAME).append("\",\n");
        sb.append("  \"imports\": {");
        if (imports.isEmpty()) {
            sb.append("}\n");
        } else {
            sb.append("\n");
            int index = 0;
            for (Map.Entry<String, List<String>> entry : imports.entrySet()) {
                sb.append("    \"").append(MetadataJson.escape(entry.getKey())).append("\": ");
                appendStrings(sb, entry.getValue());
                sb.append(index < imports.size() - 1 ? ",\n" : "\n");
                index++;
            }
            sb.append("  }\n");
        }
        sb.append("}\n");
        Files.writeString(indexDir.resolve(IMPORTS_FILE_NAME), sb.toString(), StandardCharsets.UTF_8);
    }

    /**
     * Writes the {@code mtimes.json} sidecar: FQN to last-modified time, in key order.
     *
     * <p>Separate from the table because an {@code mtime} belongs to a working tree and cannot be
     * committed; see {@link #MTIME_FILE_NAME}.</p>
     */
    private void writeMtimes() throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"format\": ").append(FORMAT).append(",\n");
        sb.append("  \"of\": \"").append(FILE_NAME).append("\",\n");
        sb.append("  \"mtimes\": {");
        if (mtimes.isEmpty()) {
            sb.append("}\n");
        } else {
            sb.append("\n");
            int index = 0;
            for (Map.Entry<String, Long> entry : mtimes.entrySet()) {
                sb.append("    \"").append(MetadataJson.escape(entry.getKey()))
                        .append("\": ").append(entry.getValue());
                sb.append(index < mtimes.size() - 1 ? ",\n" : "\n");
                index++;
            }
            sb.append("  }\n");
        }
        sb.append("}\n");
        Files.writeString(indexDir.resolve(MTIME_FILE_NAME), sb.toString(), StandardCharsets.UTF_8);
    }

    /**
     * Resolves every row's file facts from disk, and decides what is carried forward from the previous
     * table.
     *
     * <p>The rule, applied per row: <strong>if the checksum is unchanged, {@code hashCalculatedAt} and the
     * sidecar's {@code mtime} are the previous table's</strong>; otherwise both are this pass's.</p>
     *
     * <p>{@code hashCalculatedAt} is the requirement — it dates the content, not the build, or the table
     * would differ on every pass and could not be committed.</p>
     *
     * <p>{@code mtime} follows it for the same reason, and that is a deliberate trade worth stating: a
     * generated artifact is rewritten on every pass, so its filesystem mtime moves even though its bytes
     * do not, and keeping the fresh value would make the sidecar differ on every run for files that did
     * not change. The value the sidecar carries therefore means "when this row's <em>content</em> last
     * changed, as this pass saw it", which is exactly what a pre-filter needs.</p>
     */
    private void stampFileFacts() throws IOException {
        for (Map.Entry<String, ClassRecord> entry : byFqn.entrySet()) {
            ClassRecord row = entry.getValue();
            Path file = moduleRoot.resolve(row.path());
            if (!Files.isRegularFile(file)) {
                throw new IOException("the class index cannot describe " + row.fqn() + ": its file is "
                        + "not there: " + file + ". A row whose size and checksum describe a file nobody "
                        + "read is worse than no row.");
            }
            String checksum = ContentHash.of(file);
            long size = Files.size(file);
            ClassRecord old = previous == null ? null : previous.row(row.fqn());
            boolean unchanged = old != null && checksum.equals(old.checksum())
                    && old.hashCalculatedAt() != null && !old.hashCalculatedAt().isBlank();
            Long oldMtime = previous == null ? null : previous.mtimeOf(row.fqn());
            entry.setValue(row.withFileFacts(checksum,
                    unchanged ? old.hashCalculatedAt() : now(), size));
            mtimes.put(row.fqn(), unchanged && oldMtime != null
                    ? oldMtime
                    : Files.getLastModifiedTime(file).toMillis());
        }
    }

    /** The sidecar's value for {@code fqn}, or {@code null} when this table has none. */
    public Long mtimeOf(String fqn) {
        return mtimes.get(fqn);
    }

    /**
     * The import lines written in {@code moduleRelativePath}, in order — or {@code null} when they were not
     * recorded.
     *
     * <p>{@code null} and an empty list are different answers and a caller must be able to tell them apart: the
     * first says "this table does not carry the file's imports", the second says "this file writes none". That
     * distinction is DEC-040 D4 at the sidecar, and it is why this method is not a defaulted getter.</p>
     */
    public List<String> importsOf(String moduleRelativePath) {
        return imports.get(moduleRelativePath);
    }

    /** The module root every row's path is relative to — the root the pass resolved. */
    public Path moduleRoot() {
        return moduleRoot;
    }

    /**
     * One row, as the table writes it: an indented {@code "fqn": { … } } property, with no trailing comma and no
     * newline.
     *
     * <p>Package-private and reused by a base entry ({@link FileMetadata}), because the alternative is a second
     * row shape for the per-file cache: two writers, two readers, and a class of bug where they disagree about
     * what a row is. One shape costs three repeated file facts inside one file's entry — which is the cheaper
     * mistake, and the entry's own checksum stays the single authority for whether it may be reused (DEC-041).</p>
     */
    static void appendRow(StringBuilder sb, ClassRecord row, String indent) {
        // Key order is fixed and chosen so the fields that repeat a fact already visible in the row are
        // left out when they carry no information: `enclosing: null` and `generated: 0` are the common
        // case for a top-level hand-written type (by far the majority of rows), and writing them would
        // add a line per row to a table whose whole purpose is to be read.
        sb.append(indent).append("\"").append(MetadataJson.escape(row.fqn())).append("\": { \"path\": \"")
                .append(MetadataJson.escape(row.path())).append("\", \"kind\": \"")
                .append(MetadataJson.escape(row.kind())).append("\", \"modifiers\": [");
        for (int i = 0; i < row.modifiers().size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("\"").append(MetadataJson.escape(row.modifiers().get(i))).append("\"");
        }
        sb.append("], \"line\": ").append(row.line()).append(", \"depth\": ").append(row.depth());
        // A sealed type's permitted subtypes, as written (DEC-040 D1). Always emitted, an empty array for a type
        // that is not sealed, so "not sealed" and "not recorded" stay distinguishable the way every other
        // always-emitted field keeps them.
        sb.append(", \"permits\": ");
        appendStrings(sb, row.permits());
        // The declaration's own range, so a consumer can point at the type and not only at its members
        // (DEC-040 D6). Always emitted, `null` when the walk recorded none (D4).
        sb.append(", \"span\": ");
        appendSpan(sb, row.span());
        // Always emitted, even when empty: a table without the field is one written before 3.0b, and "no
        // relations recorded" must not read the same as "this type has no supertypes" (3.0b's whole point).
        sb.append(", \"relations\": [");
        for (int i = 0; i < row.relations().size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            TypeRelation relation = row.relations().get(i);
            // A name, a clause and a RANGE, never the source text: the span is how the written form — type
            // arguments included — is recovered from the file, and the row's checksum says whether that slice is
            // still current (DEC-040 D2/D6).
            sb.append("{ \"name\": \"").append(MetadataJson.escape(relation.name()))
                    .append("\", \"kind\": \"").append(relation.kind().json()).append("\", \"span\": ");
            appendSpan(sb, relation.span());
            sb.append(" }");
        }
        sb.append("]");
        // Always emitted, like relations and for the same reason: a table without the field is one written
        // before annotations were recorded, and "not recorded" must not read as "carries none".
        sb.append(", \"annotations\": ");
        appendAnnotations(sb, row.annotations());
        // Always emitted for the third time, and for the third time the same reason: a table without the field
        // was written before members were recorded, and "not recorded" must not read as "declares none"
        // (plan step 3.0r).
        sb.append(", \"members\": [");
        for (int i = 0; i < row.members().size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            MemberRecord member = row.members().get(i);
            sb.append("{ \"name\": \"").append(MetadataJson.escape(member.name()))
                    .append("\", \"kind\": \"").append(member.kind().json())
                    // Emitted even when empty: a constructor has no type and a field has no parameters, and a
                    // reader that had to tell "empty" from "absent" would be guessing at the member's kind.
                    .append("\", \"type\": \"").append(MetadataJson.escape(member.type()))
                    .append("\", \"parameters\": [");
            for (int p = 0; p < member.parameters().size(); p++) {
                if (p > 0) {
                    sb.append(", ");
                }
                MemberParameter parameter = member.parameters().get(p);
                sb.append("{ \"type\": \"").append(MetadataJson.escape(parameter.type()))
                        .append("\", \"name\": \"").append(MetadataJson.escape(parameter.name()))
                        .append("\", \"annotations\": ");
                appendAnnotations(sb, parameter.annotations());
                sb.append(" }");
            }
            sb.append("], \"modifiers\": ");
            appendStrings(sb, member.modifiers());
            sb.append(", \"annotations\": ");
            appendAnnotations(sb, member.annotations());
            // The kind-specific facts DEC-040 D1 added, each always emitted so a reader never has to tell
            // "empty" from "absent": whether a field declares an initialiser (its text is inside the member's
            // span, recovered by slicing — an arbitrary expression has no faithful text form, DEC-040 D2), a
            // callable's throws clause and whether it has a body.
            sb.append(", \"hasInitializer\": ").append(member.hasInitializer());
            sb.append(", \"throws\": ");
            appendStrings(sb, member.throwsClause());
            sb.append(", \"hasBody\": ").append(member.hasBody());
            // Always emitted: a consumer has to be able to POINT at a member (DEC-040 D6), so an unknown line is
            // written as -1 and a span that was never recorded as null — a fact a reader can tell from a
            // position, rather than a field that is simply absent (D4).
            sb.append(", \"line\": ").append(member.line()).append(", \"span\": ");
            appendSpan(sb, member.span());
            sb.append(" }");
        }
        sb.append("]");
        if (row.generated()) {
            sb.append(", \"generated\": 1");
        }
        if (row.enclosing() != null) {
            sb.append(", \"enclosing\": \"").append(MetadataJson.escape(row.enclosing())).append("\"");
        }
        sb.append(", \"size\": ").append(row.size())
                .append(", \"checksum\": \"").append(row.checksum()).append("\", \"hashCalculatedAt\": \"")
                .append(row.hashCalculatedAt()).append("\" }");
    }

    /**
     * One position on one line: {@code { "start": …, "end": … }}, or {@code null} when the walk recorded none.
     *
     * <p>Shared by a member's and a relation's span so the format has one spelling of a range, and so an
     * unrecorded range is written as an explicit {@code null} rather than omitted — a reader must be able to tell
     * "no range was recorded" from "this row predates ranges" (DEC-040 D4).</p>
     */
    private static void appendSpan(StringBuilder sb, hr.hrg.jcodebuddy.engine.source.TreeQueries.SourceSpan span) {
        if (span == null) {
            sb.append("null");
            return;
        }
        sb.append("{ \"start\": ").append(span.start()).append(", \"end\": ").append(span.end()).append(" }");
    }

    /**
     * A JSON array of strings read back into a list, empty when the node is absent or not an array.
     *
     * <p>One reader for the three places the format writes a list of written facts (a permitted subtype, an enum
     * constant's arguments, a callable's throws clause), so the "not recorded" reading has one home rather than
     * three that can drift — the lesson DEC-040's guard records.</p>
     */
    private static List<String> readStrings(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(node.size());
        for (JsonNode value : node) {
            values.add(value.asText(""));
        }
        return List.copyOf(values);
    }

    /**
     * One span from a table node, or {@code null} when the node is absent, null, or not a range.
     *
     * <p>One reader for every range in the format (a member's, a relation's, a type's, an annotation's), so the
     * "not recorded" reading has one home rather than four that can drift.</p>
     */
    private static hr.hrg.jcodebuddy.engine.source.TreeQueries.SourceSpan readSpan(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        return new hr.hrg.jcodebuddy.engine.source.TreeQueries.SourceSpan(
                node.path("start").asInt(-1), node.path("end").asInt(-1));
    }

    /** A JSON array of strings, one line, in the order given. */
    private static void appendStrings(StringBuilder sb, List<String> values) {
        sb.append("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("\"").append(MetadataJson.escape(values.get(i))).append("\"");
        }
        sb.append("]");
    }

    /**
     * A JSON array of {@code { "name": …, "args": […] }} objects, shared by a declaration's annotations and a
     * member's: one spelling of an annotation in this format, so the two can never drift.
     */
    private static void appendAnnotations(StringBuilder sb, List<TypeAnnotation> annotations) {
        sb.append("[");
        for (int i = 0; i < annotations.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            TypeAnnotation annotation = annotations.get(i);
            sb.append("{ \"name\": \"").append(MetadataJson.escape(annotation.name())).append("\", \"args\": ");
            appendStrings(sb, annotation.arguments());
            // The annotation's own range, so its written form — arguments and all — is recoverable from the
            // source rather than copied (DEC-040 D2/D6).
            sb.append(", \"span\": ");
            appendSpan(sb, annotation.span());
            sb.append(" }");
        }
        sb.append("]");
    }

    /**
     * Creates the directory's README when it is absent, and <strong>never</strong> overwrites one.
     *
     * <p>{@code .jcodebuddy/index/README.md} is a tracked, human-owned file: rewriting it on every pass
     * would silently revert a human's edit, which is exactly what DEC-020 forbids for generated blocks.
     * The pass owns {@code classes.json} and only seeds the README.</p>
     */
    private void writeReadmeIfAbsent() throws IOException {
        if (!insideJcodebuddy) {
            // A fallback <report dir>/index is not a module layout, so it is not a DEC-026 subfolder and
            // needs no README — which is also what keeps "a report directory holds JSON only" true.
            return;
        }
        Files.createDirectories(indexDir);
        Path readme = indexDir.resolve(README_NAME);
        if (Files.exists(readme)) {
            return;
        }
        Files.writeString(readme, README_TEXT, StandardCharsets.UTF_8);
    }

    // ── reading ─────────────────────────────────────────────────────────────────────────────────────

    /**
     * Reads a table written by {@link #write}, or returns {@code null} when there is none or it cannot be
     * trusted.
     *
     * <p>Lenient about unknown extra keys, strict about {@code format} and the {@code hash} contract: a
     * table whose version or algorithm this build does not recognise must force a full pass rather than
     * be half-believed. The reason is carried in {@link Readers} so a caller can report it.</p>
     */
    public static ClassIndex read(Path indexFile, Path reportDir, Path moduleRoot, Path sourceRoot) {
        return read(indexFile, reportDir, moduleRoot, sourceRoot, null);
    }

    /** {@link #read(Path, Path, Path, Path)} that records why a table was refused, when it was. */
    public static ClassIndex read(Path indexFile, Path reportDir, Path moduleRoot, Path sourceRoot,
                                  List<String> problems) {
        if (indexFile == null || !Files.isRegularFile(indexFile)) {
            if (problems != null) {
                problems.add("no class index at " + indexFile);
            }
            return null;
        }
        String text;
        try {
            text = Files.readString(indexFile, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            if (problems != null) {
                problems.add("the class index at " + indexFile + " could not be read: " + unreadable.getMessage());
            }
            return null;
        }
        // Where the table lives, found the way a pass finds it: beside the module's `.jcodebuddy/`, not
        // under the directory a caller happens to pass as `reportDir`. The sidecars are read from beside
        // the table (`mtimes.json`, `imports.json`), so a reader that resolved the directory differently
        // would read the table and silently miss both — which is what happened to the entity pass, whose
        // report directory is `.jcodebuddy/metadata/entity` while the table is in `.jcodebuddy/index`.
        Path jcodebuddy = nearestJcodebuddy(reportDir);
        Path indexDir = jcodebuddy != null
                ? jcodebuddy.resolve(INDEX_DIR_NAME)
                : reportDir.resolve(INDEX_DIR_NAME);
        return parse(text, indexDir, reportDir, moduleRoot, sourceRoot, problems);
    }

    /**
     * Reads a table from an index directory the caller already knows — the reader half of
     * {@link #forPassAt}.
     *
     * <p>Written and read through the same explicit directory, so a tool's own derived table is read back
     * from where it was written. Passing the table's own directory to {@link #read} would not do that once
     * the directory sits under a {@code .jcodebuddy} marker: the marker rule would send the reader to the
     * <em>module's</em> index instead, which is a different table on a different tree.</p>
     *
     * @param indexFile   the {@code classes.json} to read; its directory supplies the sidecars
     * @param moduleRoot  the module the table's paths are relative to
     * @param problems    the caller's diagnostic list, or {@code null} to ignore refusals
     * @return the table, or {@code null} when it is absent or this build cannot trust it
     */
    public static ClassIndex readAt(Path indexFile, Path moduleRoot, List<String> problems) {
        if (indexFile == null || !Files.isRegularFile(indexFile)) {
            if (problems != null) {
                problems.add("no class index at " + indexFile);
            }
            return null;
        }
        String text;
        try {
            text = Files.readString(indexFile, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            if (problems != null) {
                problems.add("the class index at " + indexFile + " could not be read: " + unreadable.getMessage());
            }
            return null;
        }
        Path indexDir = indexFile.toAbsolutePath().normalize().getParent();
        return parse(text, indexDir, indexDir, moduleRoot, null, problems);
    }

    /**
     * Reads the {@code (FQN → module-relative path)} map a document's references resolve through.
     *
     * <p>This is the shape {@code EntityMetadataGenerator.fromJson} consumes: the model keeps paths, the
     * JSON carries FQNs, and this is the one conversion table between them. Reading the DEC-028
     * {@code files.json} as well is the one-revision legacy path (DEC-029 § "legacy reading"): a document
     * written before this table existed still resolves.</p>
     */
    public static Map<String, String> pathsByFqn(Path indexFile) {
        Map<String, String> paths = new LinkedHashMap<>();
        if (indexFile == null || !Files.isRegularFile(indexFile)) {
            return paths;
        }
        ClassIndex read = read(indexFile, indexFile.getParent(), indexFile.getParent(), null, null);
        if (read == null) {
            return paths;
        }
        for (ClassRecord row : read.rows()) {
            paths.put(row.fqn(), row.path());
        }
        return paths;
    }

    /** The DEC-028 readable-id table, for the one-revision legacy read. */
    public static Map<String, String> legacyPathsById(Path filesJson) {
        Map<String, String> paths = new LinkedHashMap<>();
        if (filesJson == null || !Files.isRegularFile(filesJson)) {
            return paths;
        }
        try {
            JsonNode root = MetadataJson.mapper().readTree(
                    Files.readString(filesJson, StandardCharsets.UTF_8));
            for (Map.Entry<String, JsonNode> entry : root.path("files").properties()) {
                paths.put(entry.getKey(), entry.getValue().asText());
            }
        } catch (IOException | RuntimeException unreadable) {
            return paths;
        }
        return paths;
    }

    /**
     * One row from a table's node, or {@code null} when this contract has no case for something in it.
     *
     * <p>Package-private and shared with {@link FileMetadata}: a base entry writes its rows with
     * {@link #appendRow} and reads them back with this, so a cache entry and the class table cannot disagree
     * about what a row is — the alternative is a second row shape, which means two writers, two readers and a
     * class of bug where they drift. A {@code null} answer means the caller must refuse its whole artifact: the
     * rule an unknown member or relation kind has always had, because "I do not know this kind" and "there is no
     * such member" must not read alike (DEC-040 D4).</p>
     */
    static ClassRecord readRow(String fqn, JsonNode node, List<String> problems) {
        List<String> modifiers = new ArrayList<>();
        for (JsonNode modifier : node.path("modifiers")) {
            modifiers.add(modifier.asText());
        }
        List<TypeRelation> relations = new ArrayList<>();
        for (JsonNode relation : node.path("relations")) {
            TypeRelation.Kind kind = TypeRelation.Kind.fromJson(relation.path("kind").asText(null));
            if (kind == null) {
                // Refuse rather than guess, exactly as an unknown format version is refused: a relation kind this
                // contract has no case for would silently become an absence of a relation.
                if (problems != null) {
                    problems.add("the class index cannot describe " + fqn + ": its relations carry the unknown"
                            + " kind '" + relation.path("kind").asText("") + "'");
                }
                return null;
            }
            relations.add(new TypeRelation(relation.path("name").asText(""), kind,
                    // A table written before relation spans existed has no `span`: no range is what it actually
                    // recorded, which is a fact rather than a guess (DEC-040 D4).
                    readSpan(relation.path("span"))));
        }
        List<TypeAnnotation> annotations = new ArrayList<>();
        for (JsonNode annotation : node.path("annotations")) {
            List<String> arguments = new ArrayList<>();
            for (JsonNode argument : annotation.path("args")) {
                arguments.add(argument.asText(""));
            }
            annotations.add(new TypeAnnotation(annotation.path("name").asText(""), arguments,
                    readSpan(annotation.path("span"))));
        }
        List<MemberRecord> members = new ArrayList<>();
        for (JsonNode member : node.path("members")) {
            MemberRecord.Kind kind = MemberRecord.Kind.fromJson(member.path("kind").asText(null));
            if (kind == null) {
                // Refuse rather than guess, exactly as an unknown relation kind is refused: a member kind this
                // contract has no case for would silently become an absent member.
                if (problems != null) {
                    problems.add("the class index cannot describe " + fqn + ": its members carry the unknown kind"
                            + " '" + member.path("kind").asText("") + "'");
                }
                return null;
            }
            members.add(new MemberRecord(member.path("name").asText(""), kind,
                    member.path("type").asText(""), readParameters(member),
                    readStrings(member.path("modifiers")), readAnnotations(member.path("annotations")),
                    // A table written before the initialiser question, the throws clause or the body question
                    // existed has no such field: false and empty are what it actually recorded, which is a fact
                    // rather than a guess (DEC-040 D4).
                    member.path("hasInitializer").asBoolean(false),
                    readStrings(member.path("throws")),
                    member.path("hasBody").asBoolean(false),
                    // A table written before positions existed has no `line`/`span`: an unknown line and no span
                    // is what it actually recorded (DEC-040 D4).
                    member.path("line").asInt(hr.hrg.jcodebuddy.engine.source.JavacPositions.UNKNOWN_LINE),
                    readSpan(member.path("span"))));
        }
        return new ClassRecord(fqn, node.path("path").asText(""),
                node.path("kind").asText(""), modifiers,
                node.hasNonNull("enclosing") ? node.path("enclosing").asText() : null,
                node.path("line").asInt(-1), node.path("depth").asInt(0),
                node.path("generated").asInt(0) == 1, node.path("checksum").asText(""),
                node.path("hashCalculatedAt").asText(null), node.path("size").asLong(-1L), relations,
                annotations, members,
                // A table written before the declaration range existed has no `span`: no range is what it
                // recorded, which is a fact rather than a guess (DEC-040 D4). The same reading for `permits`: a
                // table without the field recorded no permitted-subtype list.
                readSpan(node.path("span")), readStrings(node.path("permits")));
    }

    /** A member's parameters, each with its own annotations — one reader, so a parameter reads one way. */
    private static List<MemberParameter> readParameters(JsonNode member) {
        List<MemberParameter> parameters = new ArrayList<>();
        for (JsonNode parameter : member.path("parameters")) {
            parameters.add(new MemberParameter(parameter.path("type").asText(""),
                    parameter.path("name").asText(""), readAnnotations(parameter.path("annotations"))));
        }
        return parameters;
    }

    /** Written annotations — a name, its arguments as text, and the range it is written at. */
    private static List<TypeAnnotation> readAnnotations(JsonNode node) {
        List<TypeAnnotation> annotations = new ArrayList<>();
        for (JsonNode annotation : node) {
            List<String> arguments = new ArrayList<>();
            for (JsonNode argument : annotation.path("args")) {
                arguments.add(argument.asText(""));
            }
            annotations.add(new TypeAnnotation(annotation.path("name").asText(""), arguments,
                    readSpan(annotation.path("span"))));
        }
        return annotations;
    }

    /**
     * Parses a table whose index directory the caller already knows.
     *
     * <p>{@code indexDir} is a parameter rather than a search result: it is the sidecar half of
     * {@link #forPassAt}, and the one thing a reader must not re-derive differently from the writer. A
     * caller that resolved the directory by the marker rule would read a table from one place and its
     * sidecars from another — the entity pass's bug, recorded below — and a tool that owns its own derived
     * output must be able to read that output back without the rule redirecting it.</p>
     */
    private static ClassIndex parse(String text, Path indexDir, Path reportDir, Path moduleRoot, Path sourceRoot,
                                    List<String> problems) {
        JsonNode root;
        try {
            root = MetadataJson.mapper().readTree(text);
        } catch (RuntimeException notJson) {
            if (problems != null) {
                problems.add("the class index is not valid JSON: " + notJson.getMessage());
            }
            return null;
        }
        int format = root.path("format").asInt(-1);
        if (format != FORMAT) {
            if (problems != null) {
                problems.add("the class index has format " + format + ", and this build understands only "
                        + FORMAT);
            }
            return null;
        }
        String algo = root.path("hash").path("algo").asText("");
        String normalize = root.path("hash").path("normalize").asText("");
        if (!ContentHash.ALGO.equals(algo) || !ContentHash.NORMALIZE.equals(normalize)) {
            if (problems != null) {
                problems.add("the class index was hashed with " + algo + "/" + normalize
                        + ", and this build hashes with " + ContentHash.ALGO + "/" + ContentHash.NORMALIZE
                        + " — its checksums are not comparable, so it must force a full pass");
            }
            return null;
        }

        ClassIndex index = new ClassIndex(indexDir, reportDir, moduleRoot,
                root.path("module").asText(""), root.path("sourceRoot").asText(""),
                false, Clock.systemUTC());
        for (Map.Entry<String, JsonNode> entry : root.path("classes").properties()) {
            ClassRecord row = readRow(entry.getKey(), entry.getValue(), problems);
            if (row == null) {
                // A row this contract cannot describe makes the whole table unusable, as it always has: an
                // unknown kind must not read as an absent member or relation.
                return null;
            }
            index.put(row);
        }

        index.readMtimes(index.indexFile.resolveSibling(MTIME_FILE_NAME), problems);
        index.readImports(index.indexFile.resolveSibling(IMPORTS_FILE_NAME), problems);
        return index;
    }

    /** Reads the {@code imports.json} sidecar beside {@code file}, when there is one. */
    private void readImports(Path importsFile, List<String> problems) {
        if (!Files.isRegularFile(importsFile)) {
            return;
        }
        try {
            JsonNode root = MetadataJson.mapper().readTree(
                    Files.readString(importsFile, StandardCharsets.UTF_8));
            for (Map.Entry<String, JsonNode> entry : root.path("imports").properties()) {
                List<String> lines = new ArrayList<>();
                for (JsonNode line : entry.getValue()) {
                    lines.add(line.asText(""));
                }
                imports.put(entry.getKey(), List.copyOf(lines));
            }
        } catch (IOException | RuntimeException unreadable) {
            // Never a correctness input: a consumer that needs the imports can read the file it names, which is
            // what it would do without the sidecar at all. Reported so a corrupt file is not a silent mystery.
            if (problems != null) {
                problems.add("the imports sidecar at " + importsFile + " could not be read ("
                        + unreadable.getMessage() + ")");
            }
        }
    }

    /** Reads the {@code mtimes.json} sidecar beside {@code file}, when there is one. */
    private void readMtimes(Path mtimeFile, List<String> problems) {
        if (!Files.isRegularFile(mtimeFile)) {
            return;
        }
        try {
            JsonNode root = MetadataJson.mapper().readTree(
                    Files.readString(mtimeFile, StandardCharsets.UTF_8));
            for (Map.Entry<String, JsonNode> entry : root.path("mtimes").properties()) {
                mtimes.put(entry.getKey(), entry.getValue().asLong(-1L));
            }
        } catch (IOException | RuntimeException unreadable) {
            // The sidecar is never a correctness input: a value it cannot provide costs one extra hash
            // per row, which is the safe answer. Reported so a corrupt file is not a silent mystery.
            if (problems != null) {
                problems.add("the mtime sidecar at " + mtimeFile + " could not be read (" 
                        + unreadable.getMessage() + "), so every row's content will be hashed again");
            }
        }
    }

    /** Writes the extended tables beside this index. The caller owns what the pass derived. */
    public void writeExtended(ExtendedMetadataIndex extended) throws IOException {
        if (extended != null) {
            extended.write(indexDir);
        }
    }

    /** Reads the extended tables beside a module's index directory. */
    public static ExtendedMetadataIndex readExtended(Path indexDir) throws IOException {
        return ExtendedMetadataIndex.read(indexDir);
    }

    /** A consumer's view of why a table could not be used, for a diagnostic in DEC-022's format. */
    public static final class Readers {
        private Readers() {
        }

        /** The default table path of a module root. */
        public static Path defaultIndexFile(Path moduleRoot) {
            return moduleRoot.resolve(JcodebuddyDirectory.DIR)
                    .resolve(INDEX_DIR_NAME).resolve(FILE_NAME);
        }
    }
}
