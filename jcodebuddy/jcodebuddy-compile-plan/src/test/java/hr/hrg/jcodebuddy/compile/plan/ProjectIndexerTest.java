// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.plan;

import hr.hrg.jcodebuddy.engine.index.ClassIndex;
import hr.hrg.jcodebuddy.engine.index.TypeReferencesIndex;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * P1.1's gate at the unit level: one project, two modules, two source roots in one module, and the three
 * tables each module produces — plus the two properties the plan's gate depends on.
 *
 * <p>The properties are the point, not the counts:</p>
 * <ul>
 *   <li><strong>determinism</strong> — a second pass over an unchanged tree rewrites the same bytes, so a
 *       plan computed from the index can be compared between runs;</li>
 *   <li><strong>the project's own index is never touched</strong> — the tool that measures a project must
 *       not replace the table that project's generator maintains, even when its own output sits under the
 *       same {@code .jcodebuddy} marker.</li>
 * </ul>
 */
class ProjectIndexerTest {

    @TempDir
    Path temp;

    // ── fixtures ────────────────────────────────────────────────────────────────────────────────

    private Path module(String name) throws IOException {
        Path module = temp.resolve(name);
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"), "<project/>\n", StandardCharsets.UTF_8);
        return module;
    }

    /** A root pom that declares {@code modules}, the way Maven defines the project. */
    private static void writeAggregator(Path root, String... modules) throws IOException {
        StringBuilder xml = new StringBuilder("<project><modelVersion>4.0.0</modelVersion><modules>");
        for (String module : modules) {
            xml.append("<module>").append(module).append("</module>");
        }
        xml.append("</modules></project>\n");
        Files.writeString(root.resolve("pom.xml"), xml, StandardCharsets.UTF_8);
    }

    private static void write(Path root, String relative, String source) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    /**
     * The measured project: {@code alpha} declares two types from {@code src/main/java} and a third from a
     * generated root; {@code beta} references one of alpha's types across the module boundary.
     */
    private Path project() throws IOException {
        Path alpha = module("alpha");
        write(alpha, "src/main/java/demo/a/Alpha.java",
                "package demo.a;\n"
                        + "public interface Alpha {\n"
                        + "  Beta beta();\n"
                        + "}\n");
        write(alpha, "src/main/java/demo/a/Beta.java",
                "package demo.a;\n"
                        + "public interface Beta {\n"
                        + "  Alpha alpha();\n"
                        + "}\n");
        write(alpha, "src/generated/java/demo/a/Generated.java",
                "package demo.a;\n"
                        + "public final class Generated {\n"
                        + "  public Beta beta() { return null; }\n"
                        + "}\n");
        write(alpha, "src/main/java/demo/a/package-info.java",
                "/** The demo package. */\n"
                        + "package demo.a;\n");
        // Test sources are not a compile unit of the module and must not reach the index.
        write(alpha, "src/test/java/demo/a/IgnoredTest.java",
                "package demo.a;\n"
                        + "class IgnoredTest {}\n");

        Path beta = module("beta");
        write(beta, "src/main/java/demo/b/Gamma.java",
                "package demo.b;\n"
                        + "public interface Gamma {\n"
                        + "  demo.a.Alpha alpha();\n"
                        + "}\n");
        writeAggregator(temp, "alpha", "beta");
        return temp;
    }

    // ── the pass ────────────────────────────────────────────────────────────────────────────────

    @Test
    void indexesEveryModuleWithItsTypesImportsAndResolvedReferences() throws Exception {
        Path project = project();
        Path out = temp.resolve(".jcodebuddy/cache/compile-plan");

        ProjectIndexer.Result result = ProjectIndexer.index(project, List.of(), out);

        Assertions.assertEquals(List.of("alpha", "beta"),
                result.modules().stream().map(ProjectIndexer.ModuleIndex::module).toList(),
                "both modules with a pom.xml and a src/main/java are discovered, in name order");
        Assertions.assertEquals(5, result.files(),
                "alpha's two roots hold four files (package-info included) and beta one: test sources are not "
                        + "counted");
        Assertions.assertEquals(4, result.types());
        Assertions.assertEquals(List.of(), result.problems());

        Path alphaIndex = out.resolve("index/alpha");
        Assertions.assertTrue(Files.isRegularFile(alphaIndex.resolve(ClassIndex.FILE_NAME)));
        Assertions.assertTrue(Files.isRegularFile(alphaIndex.resolve(ClassIndex.IMPORTS_FILE_NAME)));
        Assertions.assertTrue(Files.isRegularFile(alphaIndex.resolve(TypeReferencesIndex.FILE_NAME)));
        Assertions.assertTrue(Files.isRegularFile(alphaIndex.resolve(ProjectIndexer.MODULE_FILE_NAME)),
                "the complete unit list goes beside the class index, because a file with no type has no row");
        Assertions.assertFalse(Files.exists(alphaIndex.resolve(ClassIndex.README_NAME)),
                "a tool's derived index seeds no README: it is not a DEC-026 module layout");

        ClassIndex alpha = ClassIndex.readAt(alphaIndex.resolve(ClassIndex.FILE_NAME), temp.resolve("alpha"),
                null);
        Assertions.assertNotNull(alpha);
        Assertions.assertEquals(List.of("demo.a.Alpha", "demo.a.Beta", "demo.a.Generated"),
                alpha.rows().stream().map(row -> row.fqn()).toList(),
                "a generated source root is part of the module's types");
        Assertions.assertEquals("src/generated/java,src/main/java", alpha.sourceRoot(),
                "the header names both production roots (the field is a diagnostic, and one table is one "
                        + "module's type set)");
        Assertions.assertEquals("src/generated/java/demo/a/Generated.java",
                alpha.row("demo.a.Generated").path(),
                "and each row records the file it is declared in, from whichever root that is");
        Assertions.assertFalse(alpha.rows().stream().anyMatch(row -> row.path().endsWith("package-info.java")),
                "a file that declares no type has no row in a table keyed by FQN");

        String units = Files.readString(alphaIndex.resolve(ProjectIndexer.MODULE_FILE_NAME));
        Assertions.assertTrue(units.contains("src/main/java/demo/a/package-info.java"),
                "but module.json lists every compilation unit, so the planner schedules it: " + units);

        TypeReferencesIndex references = TypeReferencesIndex.read(alphaIndex);
        Assertions.assertTrue(references.sites().stream().anyMatch(site ->
                        "demo.a.Beta".equals(site.reference().resolvedFqn())
                                && "RESOLVED".equals(site.reference().status().name())),
                "Alpha.beta()'s return type resolves to a type this module declares: " + references.sites());
        Assertions.assertTrue(references.sites().stream().anyMatch(site ->
                        "same-package".equals(site.reference().via())),
                "and it resolves through the same package, without a classpath: " + references.sites());
    }

    @Test
    void aSecondPassOverAnUnchangedTreeWritesByteIdenticalTables() throws Exception {
        Path project = project();
        Path out = temp.resolve(".jcodebuddy/cache/compile-plan");

        ProjectIndexer.index(project, List.of(), out);
        byte[] firstClasses = Files.readAllBytes(out.resolve("index/alpha").resolve(ClassIndex.FILE_NAME));
        byte[] firstImports = Files.readAllBytes(out.resolve("index/alpha").resolve(ClassIndex.IMPORTS_FILE_NAME));
        byte[] firstRefs = Files.readAllBytes(out.resolve("index/alpha").resolve(TypeReferencesIndex.FILE_NAME));

        ProjectIndexer.index(project, List.of(), out);
        Assertions.assertArrayEquals(firstClasses,
                Files.readAllBytes(out.resolve("index/alpha").resolve(ClassIndex.FILE_NAME)),
                "an unchanged tree must not rewrite one hashCalculatedAt: the table is compared between runs");
        Assertions.assertArrayEquals(firstImports,
                Files.readAllBytes(out.resolve("index/alpha").resolve(ClassIndex.IMPORTS_FILE_NAME)));
        Assertions.assertArrayEquals(firstRefs,
                Files.readAllBytes(out.resolve("index/alpha").resolve(TypeReferencesIndex.FILE_NAME)));
    }

    @Test
    void neverWritesIntoTheProjectsOwnJcodebuddyIndex() throws Exception {
        Path project = project();
        // A converted project: its own index already exists, and the tool's output lives under the same marker.
        Path ownIndex = project.resolve(".jcodebuddy/index");
        Files.createDirectories(ownIndex);
        Files.writeString(ownIndex.resolve(ClassIndex.FILE_NAME), "{\"format\": 1, \"classes\": {}}");
        byte[] own = Files.readAllBytes(ownIndex.resolve(ClassIndex.FILE_NAME));

        ProjectIndexer.index(project, List.of(), project.resolve(".jcodebuddy/cache/compile-plan"));

        Assertions.assertArrayEquals(own, Files.readAllBytes(ownIndex.resolve(ClassIndex.FILE_NAME)),
                "the project's own class index is the generator's table, not a measurement's");
        Assertions.assertFalse(Files.exists(ownIndex.resolve(TypeReferencesIndex.FILE_NAME)),
                "and nothing else is written beside it");
        Assertions.assertTrue(Files.isRegularFile(project.resolve(".jcodebuddy/cache/compile-plan/index/alpha")
                .resolve(ClassIndex.FILE_NAME)), "the tool's table is where --out said it would be");
    }

    @Test
    void anUnreadableFileIsReportedRatherThanSilentlyMissing() throws Exception {
        Path project = project();
        write(project.resolve("beta"), "src/main/java/demo/b/Broken.java",
                "package demo.b;\npublic interface Broken { void x( ; }\n");

        ProjectIndexer.Result result = ProjectIndexer.index(project, List.of(), temp.resolve("out"));

        Assertions.assertEquals(1, result.problems().size(), "exactly the broken file: " + result.problems());
        Assertions.assertTrue(result.problems().get(0).startsWith("unparseable package=demo.b"),
                "the report names the package, never the project's file name: " + result.problems().get(0));
        Assertions.assertFalse(result.problems().get(0).contains("Broken.java"),
                "a file name is the project's own and does not leave it");
        String moduleFile = Files.readString(temp.resolve("out/index/beta")
                .resolve(ProjectIndexer.MODULE_FILE_NAME));
        Assertions.assertTrue(moduleFile.contains("\"unreadablePackages\": [\"demo.b\"]"),
                "the plan can carry the package so the unparsed file is visible there: " + moduleFile);
        ClassIndex beta = ClassIndex.readAt(temp.resolve("out/index/beta").resolve(ClassIndex.FILE_NAME),
                project.resolve("beta"), null);
        Assertions.assertNull(beta.row("demo.b.Broken"),
                "an unreadable file contributes no type — and that is why the run fails instead of passing");
        Assertions.assertNotNull(beta.row("demo.b.Gamma"),
                "the rest of the module is indexed, so one broken file does not hide the plan");
    }

    @Test
    void anExplicitModuleListOverridesDiscovery() throws Exception {
        Path project = project();
        Path alpha = project.resolve("alpha");

        List<ProjectIndexer.ModuleLayout> layouts = ProjectIndexer.layouts(project, List.of(alpha));

        Assertions.assertEquals(List.of("alpha"), layouts.stream().map(ProjectIndexer.ModuleLayout::name).toList());
        Assertions.assertEquals(List.of(alpha.resolve("src/generated/java"), alpha.resolve("src/main/java")),
                layouts.get(0).sourceRoots(), "both production roots, test roots excluded");
    }

    @Test
    void collidingModuleDirectoryNamesAreDisambiguatedByPath() throws Exception {
        Path project = module("project");
        for (String side : List.of("left", "right")) {
            Path core = project.resolve(side).resolve("core");
            Files.createDirectories(core);
            Files.writeString(core.resolve("pom.xml"), "<project/>\n");
            write(core, "src/main/java/demo/Core.java", "package demo;\npublic interface Core {}\n");
        }
        writeAggregator(project, "left/core", "right/core");

        List<String> names = ProjectIndexer.layouts(project, List.of()).stream()
                .map(ProjectIndexer.ModuleLayout::name).toList();

        Assertions.assertEquals(List.of("left/core", "right/core"), names,
                "two modules named 'core' are named by their path instead of being merged into one row");
    }

    @Test
    void onlyTheModulesTheRootPomDeclaresAreDiscovered() throws Exception {
        Path project = project();
        // A directory elsewhere in the tree with a pom.xml and sources, but not a module of the build.
        Path stray = module("stray");
        write(stray, "src/main/java/demo/s/Stray.java", "package demo.s;\npublic interface Stray {}\n");

        List<String> names = ProjectIndexer.layouts(project, List.of()).stream()
                .map(ProjectIndexer.ModuleLayout::name).toList();

        Assertions.assertEquals(List.of("alpha", "beta"), names,
                "the project is the root pom's <modules>, not every directory under it");
    }

    @Test
    void aDeclaredAggregatorIsTraversedAndIsAModuleOnlyWhenItHasSources() throws Exception {
        Path project = module("nested");
        Path left = project.resolve("left");
        Files.createDirectories(left);
        writeAggregator(left, "core");
        Path core = left.resolve("core");
        Files.createDirectories(core);
        Files.writeString(core.resolve("pom.xml"), "<project/>\n");
        write(core, "src/main/java/demo/Core.java", "package demo;\npublic interface Core {}\n");
        writeAggregator(project, "left");

        List<String> names = ProjectIndexer.layouts(project, List.of()).stream()
                .map(ProjectIndexer.ModuleLayout::name).toList();

        Assertions.assertEquals(List.of("core"), names,
                "a pom module with no production sources compiles nothing, so it is a route and not a module");
    }

    @Test
    void aTypeUsedOnlyInABodyIsRecordedAsAReference() throws Exception {
        // The measured failure (2026-11-27): a generated aggregator whose only references are X.class literals
        // inside a method body had no edges at all, so it was planned into layer 0 and compiled before the types
        // it names existed. The declarations of `Uses` name only `Object`, so without the body walk this table
        // holds nothing for the edge the plan needs.
        Path project = module("bodysolo");
        write(project, "src/main/java/demo/Target.java",
                "package demo;\npublic final class Target {}\n");
        write(project, "src/main/java/demo/Uses.java",
                "package demo;\n"
                        + "public final class Uses {\n"
                        + "  public Object[] all() { return new Object[] { Target.class }; }\n"
                        + "}\n");

        ProjectIndexer.index(project, List.of(), temp.resolve("out"));

        TypeReferencesIndex references = TypeReferencesIndex.read(temp.resolve("out/index/bodysolo"));
        Assertions.assertTrue(references.sites().stream().anyMatch(site ->
                        "demo.Target".equals(site.reference().resolvedFqn()) && "body".equals(site.role())),
                "a type named only inside a body is a compile-graph edge: " + references.sites());
    }

    @Test
    void aBodyNameThatIsNotATypeOfThisModuleAddsNoSite() throws Exception {
        Path project = module("bodynoise");
        write(project, "src/main/java/demo/Quiet.java",
                "package demo;\n"
                        + "public final class Quiet {\n"
                        + "  public int count(java.util.List<String> items) {\n"
                        + "    int total = 0;\n"
                        + "    for (String item : items) { total += item.length(); }\n"
                        + "    return total;\n"
                        + "  }\n"
                        + "}\n");

        ProjectIndexer.index(project, List.of(), temp.resolve("out"));

        TypeReferencesIndex references = TypeReferencesIndex.read(temp.resolve("out/index/bodynoise"));
        Assertions.assertTrue(references.sites().stream().noneMatch(site -> "body".equals(site.role())),
                "locals, parameters, method names and library types are not edges of this module: "
                        + references.sites());
    }

    @Test
    void namingAPomModuleExplicitlyExpandsToTheModulesItDeclares() throws Exception {
        // A parent is `<packaging>pom</packaging>` and has no sources by design: naming it must mean "the
        // modules it declares", not "a module whose sources are missing".
        Path project = module("expand");
        Path left = project.resolve("left");
        Files.createDirectories(left);
        Files.writeString(left.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><packaging>pom</packaging>"
                        + "<modules><module>core</module></modules></project>\n");
        Path core = left.resolve("core");
        Files.createDirectories(core);
        Files.writeString(core.resolve("pom.xml"), "<project/>\n");
        write(core, "src/main/java/demo/Core.java", "package demo;\npublic interface Core {}\n");
        writeAggregator(project, "left");

        List<String> names = ProjectIndexer.layouts(project, List.of(left)).stream()
                .map(ProjectIndexer.ModuleLayout::name).toList();

        Assertions.assertEquals(List.of("core"), names,
                "a pom module is a route: naming it expands to the modules it declares");
    }

    @Test
    void aFullyQualifiedNameInABodyIsRecordedAsAReference() throws Exception {
        // A fully-qualified use has no import, so its simple name never resolves; the dotted chain is the only
        // form that can. Measured 2026-11-27: one generated aggregator referenced this way got no edge, and its
        // referrer was planned before it.
        Path project = module("fqnbody");
        write(project, "src/main/java/demo/Target.java",
                "package demo;\npublic final class Target {\n  public static final int X = 1;\n}\n");
        write(project, "src/main/java/demo/Uses.java",
                "package demo;\npublic final class Uses {\n"
                        + "  public int x() { return demo.Target.X; }\n"
                        + "}\n");

        ProjectIndexer.index(project, List.of(), temp.resolve("out"));

        TypeReferencesIndex references = TypeReferencesIndex.read(temp.resolve("out/index/fqnbody"));
        Assertions.assertTrue(references.sites().stream().anyMatch(site ->
                        "demo.Target".equals(site.reference().resolvedFqn()) && "body".equals(site.role())),
                "a fully-qualified name in a body is a compile-graph edge: " + references.sites());
    }

    @Test
    void aModuleDeclaredAsAPomPathIsTheDirectoryThatHoldsIt() throws Exception {
        // Maven accepts `<module>../pom.xml</module>`; a real project declares exactly that and builds fine, so
        // discovery must read it as the module, not as "a module that is not a directory".
        Path project = module("pompath");
        Path left = project.resolve("left");
        Files.createDirectories(left);
        Files.writeString(left.resolve("pom.xml"), "<project/>\n");
        write(left, "src/main/java/demo/Left.java", "package demo;\npublic interface Left {}\n");
        writeAggregator(project, "left/pom.xml");

        List<String> names = ProjectIndexer.layouts(project, List.of()).stream()
                .map(ProjectIndexer.ModuleLayout::name).toList();

        Assertions.assertEquals(List.of("left"), names,
                "a module entry may name the pom, not only the directory");
    }

    @Test
    void onlyProductionSourceSetsAreIndexed() throws Exception {
        Path project = module("solo");
        write(project, "src/main/java/demo/Solo.java", "package demo;\npublic interface Solo {}\n");
        write(project, "src/othersets/java/demo/Other.java", "package demo;\npublic interface Other {}\n");
        write(project, "src/test/java/demo/SoloTest.java", "package demo;\nclass SoloTest {}\n");
        write(project, "src/testSupport/java/demo/Support.java", "package demo;\nclass Support {}\n");

        ProjectIndexer.Result result = ProjectIndexer.index(project, List.of(), temp.resolve("out"));

        ClassIndex index = ClassIndex.readAt(temp.resolve("out/index/solo").resolve(ClassIndex.FILE_NAME), project,
                null);
        Assertions.assertEquals(List.of("demo.Other", "demo.Solo"),
                index.rows().stream().map(row -> row.fqn()).toList(),
                "a non-test source set is production; 'test' and 'testSupport' are not");
        Assertions.assertEquals(2, result.files());
    }
}
