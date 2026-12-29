package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.coop.CooperativePass;
import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.hipster.sql.tooling.read.TypeOracle;
import org.junit.jupiter.api.Test;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cooperative codegen for the hipster-sql generator (DEC-020, DEC-021 § 6): the three states, the
 * whole-file freeze, force mode, and the idempotency the decision's acceptance criteria demand.
 *
 * <p>Like the reference's tests in {@code hipster-entity-tooling}, the survival tests are
 * <strong>run-twice</strong> tests: a single pass only shows a member was copied; the second pass is
 * what proves the copy is a fixed point, so a regeneration loop cannot erode the user's code one
 * pass at a time. And because the whole point of the mechanism is that the result is still real
 * source, the survival test compiles the tree with javac.</p>
 */
class CooperativeCodegenTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/basic/src");

    @Test
    void userAddedMembersSurviveRegenerationAndAreAFixedPoint() throws Exception {
        Path out = Files.createTempDirectory("coop-out");
        assertEquals(0, generate(out));
        Path immutable = out.resolve("demo/UserImmutable.java");
        assertTrue(Files.isRegularFile(immutable), "the pass emits the Immutable");

        // The developer adds their own method and nested class: no marker comment, no registry
        // entry, nothing the generator could key on except the shape of the file itself.
        String userMethod = """
                /**
                 * USER-METHOD doc - never generated, always preserved.
                 */
                public String userHelper() {
                    return "user";
                }""";
        String userType = """
                /** USER-CLASS doc - never generated, always preserved. */
                public static final class UserExtra { }""";
        appendBeforeFinalBrace(immutable, "\n" + userMethod + "\n\n" + userType + "\n");

        assertEquals(0, generate(out));
        String afterFirst = Files.readString(immutable);
        assertTrue(afterFirst.contains("userHelper()"),
                "a user's method inside the generated class must survive regeneration: " + afterFirst);
        assertTrue(afterFirst.contains("USER-METHOD doc"),
                "and its javadoc with it — the member is carried as text, not re-printed");
        assertTrue(afterFirst.contains("class UserExtra"),
                "a user's nested type must survive: " + afterFirst);
        assertTrue(afterFirst.contains("USER-CLASS doc"));
        assertTrue(afterFirst.contains("public final class UserImmutable"),
                "the generated class is still emitted");
        assertTrue(afterFirst.contains("getValue"), "and so is its generated body");
        assertFalse(afterFirst.contains("generator:begin"),
                "no strict marker pair is involved (DEC-020 discourages it)");

        // The carry-over must be a fixed point, or a regeneration loop erodes the user's code.
        assertEquals(0, generate(out));
        assertEquals(afterFirst, Files.readString(immutable),
                "the developer's text must come back byte for byte, not merely survive in spirit");

        // And the whole point of the mechanism is that the result is still real, compiling source.
        compileTree(out);
    }

    @Test
    void anEditToAGeneratedMemberIsReportedAndRevertedToTheCanonicalBody() throws Exception {
        Path out = Files.createTempDirectory("coop-diverged");
        assertEquals(0, generate(out));
        Path immutable = out.resolve("demo/UserImmutable.java");
        String text = Files.readString(immutable);
        String marker = "return id;";
        int index = text.indexOf(marker);
        assertTrue(index >= 0, "the generated getter must contain the marker: " + text);
        Files.writeString(immutable, text.substring(0, index)
                + "// USER-EDIT\n        " + marker + text.substring(index + marker.length()));

        // render() reports the edit by name and emits the canonical body — silently keeping it
        // would leave the file compiling against a stale shape the next time the emitter changes.
        HipsterSqlGenerator.RenderResult result = HipsterSqlGenerator.render(
                new HipsterSqlGenerator.RenderRequest(FIXTURES, out));
        assertTrue(result.divergences().stream()
                        .anyMatch(line -> line.startsWith("kind=generated_member_diverged")
                                && line.contains("UserImmutable.getId")),
                "the edit to a generator-owned member is reported by name: " + result.divergences());
        assertFalse(emitted(result, "UserImmutable.java").text().contains("USER-EDIT"),
                "the canonical body is emitted");

        // And the report is a one-off, not a permanent complaint: once the canonical body is on
        // disk, the next pass has nothing to say.
        assertEquals(0, generate(out));
        HipsterSqlGenerator.RenderResult second = HipsterSqlGenerator.render(
                new HipsterSqlGenerator.RenderRequest(FIXTURES, out));
        assertTrue(second.divergences().isEmpty(),
                "a healthy file must stop being reported: " + second.divergences());
    }

    @Test
    void aFrozenFileIsLeftAloneAndReported() throws Exception {
        Path out = Files.createTempDirectory("coop-frozen");
        assertEquals(0, generate(out));
        Path immutable = out.resolve("demo/UserImmutable.java");
        String text = Files.readString(immutable);
        assertTrue(text.contains("// {enabled:true, blockMarker: \"implicit\"}"),
                "the DEC-021 header is the freeze's spelling: " + text);
        String frozen = text
                .replace("// {enabled:true, blockMarker: \"implicit\"}",
                        "// {enabled:false, blockMarker: \"implicit\"}")
                .replace("return id;", "// USER-EDIT-AND-FROZEN\n        return id;");
        Files.writeString(immutable, frozen);

        HipsterSqlGenerator.RenderResult result = HipsterSqlGenerator.render(
                new HipsterSqlGenerator.RenderRequest(FIXTURES, out));
        assertTrue(result.divergences().stream().anyMatch(line -> line.startsWith("kind=file_frozen")),
                "the freeze is honoured, not a problem: " + result.divergences());
        assertEquals(frozen, emitted(result, "UserImmutable.java").text(),
                "a frozen file comes back byte for byte, the developer's edit included");

        assertEquals(0, generate(out));
        assertEquals(frozen, Files.readString(immutable), "the file on disk is untouched");

        // The escape hatch from the freeze is the freeze's own opt-out: enabled:true hands the
        // file back, and the edit inside it is then reported like any other.
        Files.writeString(immutable, frozen.replace("enabled:false", "enabled:true"));
        HipsterSqlGenerator.RenderResult thawed = HipsterSqlGenerator.render(
                new HipsterSqlGenerator.RenderRequest(FIXTURES, out));
        assertTrue(thawed.divergences().stream().anyMatch(line ->
                        line.startsWith("kind=generated_member_diverged")
                                && line.contains("UserImmutable.getId")),
                "thawed, the edit is reported: " + thawed.divergences());
        assertFalse(emitted(thawed, "UserImmutable.java").text().contains("USER-EDIT-AND-FROZEN"));
    }

    @Test
    void forceReplacesTheFileAndReportsEveryDiscardedMember() throws Exception {
        Path out = Files.createTempDirectory("coop-force");
        assertEquals(0, generate(out));
        Path immutable = out.resolve("demo/UserImmutable.java");
        appendBeforeFinalBrace(immutable,
                "\npublic String userHelper() {\n    return \"user\";\n}\n");

        HipsterSqlGenerator.RenderRequest forced = new HipsterSqlGenerator.RenderRequest(
                FIXTURES, out, null, null, false, GenOptions.NONE, List.of(),
                TypeOracle.empty(), null, true);
        HipsterSqlGenerator.RenderResult result = HipsterSqlGenerator.render(forced);
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("kind=force_discarded_member")
                                && line.contains("UserImmutable.userHelper")),
                "a force pass is loud about what it discards: " + result.divergences());
        assertFalse(emitted(result, "UserImmutable.java").text().contains("userHelper"));

        assertEquals(0, generate(out, "--force"));
        assertFalse(Files.readString(immutable).contains("userHelper"),
                "force mode writes the canonical text");
    }

    @Test
    void aCleanRegenerationIsByteIdentical() throws Exception {
        Path out = Files.createTempDirectory("coop-clean");
        assertEquals(0, generate(out));
        Map<String, String> before = allJava(out);
        assertFalse(before.isEmpty());

        assertEquals(0, generate(out));
        assertEquals(before, allJava(out),
                "a regenerated file with no user changes produces an empty diff (DEC-020 § 8)");
        HipsterSqlGenerator.RenderResult result = HipsterSqlGenerator.render(
                new HipsterSqlGenerator.RenderRequest(FIXTURES, out));
        assertTrue(result.divergences().isEmpty(),
                "and a clean file produces no divergence: " + result.divergences());
    }

    @Test
    void theHeaderReaderOnlyFreezesAnExplicitEnabledFalse() {
        // explicit false
        assertTrue(CooperativePass.isFrozen("// @generated file x\n// {enabled:false}\npackage p;"));
        // explicit true
        assertFalse(CooperativePass.isFrozen("// @generated file x\n// {enabled:true}\npackage p;"));
        // no header
        assertFalse(CooperativePass.isFrozen("package p;"));
        // a malformed blob freezes nothing
        assertFalse(CooperativePass.isFrozen("// @generated file x\n// {enabled:\npackage p;"));
        // the JSON5 subset, unquoted and single-quoted
        assertTrue(CooperativePass.isFrozen("// {enabled: false, blockMarker: 'implicit'}"));
    }

    private static int generate(Path out, String... extra) throws IOException {
        String[] args = new String[4 + extra.length];
        args[0] = "--source-root";
        args[1] = FIXTURES.toString();
        args[2] = "--java-out";
        args[3] = out.toString();
        System.arraycopy(extra, 0, args, 4, extra.length);
        return HipsterSqlGenerator.run(args);
    }

    private static void appendBeforeFinalBrace(Path file, String fragment) throws IOException {
        String text = Files.readString(file);
        int index = text.lastIndexOf('}');
        assertTrue(index > 0, "the file has a top-level type: " + file);
        Files.writeString(file, text.substring(0, index) + fragment + text.substring(index));
    }

    private static HipsterSqlGenerator.OutputFile emitted(HipsterSqlGenerator.RenderResult result,
                                                          String fileName) {
        return result.files().stream()
                .filter(file -> file.path().getFileName().toString().equals(fileName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no emitted file named " + fileName));
    }

    private static Map<String, String> allJava(Path dir) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".java")).toList()) {
                files.put(dir.relativize(path).toString().replace('\\', '/'), Files.readString(path));
            }
        }
        return files;
    }

    /** Compile the fixture sources and everything the pass generated, at the runtime's own level. */
    private static void compileTree(Path out) throws Exception {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(FIXTURES)) {
            sources.addAll(walk.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> walk = Files.walk(out)) {
            sources.addAll(walk.filter(path -> path.toString().endsWith(".java")).toList());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "the tests run on a JDK, so javac is available");
        Path classes = Files.createTempDirectory("coop-classes");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(sources);
            List<String> options = List.of(
                    "-proc:none",
                    "--release", "8",
                    "-classpath", System.getProperty("java.class.path"),
                    "-d", classes.toString());
            boolean compiled = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();
            assertTrue(compiled, diagnostics.getDiagnostics().toString());
        }
    }
}