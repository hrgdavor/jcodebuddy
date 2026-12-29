package hr.hrg.hipster.sql.tooling;

import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural parity against frozen legacy-processor output.
 *
 * <p>The legacy processor generated the files under each fixture's {@code expected/legacy}; the new
 * pass generates into a temporary directory. Formatting and Javadoc are intentionally different, so
 * this compares the API shape: type declarations, supertypes, public/protected fields, and declared
 * method signatures (parameter names and modifiers ignored). The skipped-accessor pass-through is a
 * deliberate extension and is filtered out by method name.</p>
 */
class LegacyOracleTest {

    private static final Path BASIC_SRC = Path.of("src/test/resources/fixtures/basic/src");
    private static final Path BASIC_LEGACY = Path.of("src/test/resources/fixtures/basic/expected/legacy");
    private static final Path TRANSIENT_SRC = Path.of("src/test/resources/fixtures/transient/src");
    private static final Path TRANSIENT_LEGACY =
            Path.of("src/test/resources/fixtures/transient/expected/legacy");
    private static final Path WILDCARD_SRC = Path.of("src/test/resources/fixtures/wildcard/src");
    private static final Path WILDCARD_LEGACY =
            Path.of("src/test/resources/fixtures/wildcard/expected/legacy");
    private static final Path ANNOTATIONS_SRC = Path.of("src/test/resources/fixtures/annotations/src");
    private static final Path ANNOTATIONS_LEGACY =
            Path.of("src/test/resources/fixtures/annotations/expected/legacy");
    private static final Path SKIP_SRC = Path.of("src/test/resources/fixtures/skip/src");
    private static final Path SKIP_LEGACY = Path.of("src/test/resources/fixtures/skip/expected/legacy");
    private static final Path INHERITANCE_SRC = Path.of("src/test/resources/fixtures/inheritance/src");
    private static final Path INHERITANCE_LEGACY =
            Path.of("src/test/resources/fixtures/inheritance/expected/legacy");
    private static final Path NESTED_SRC = Path.of("src/test/resources/fixtures/nested/src");
    private static final Path NESTED_LEGACY =
            Path.of("src/test/resources/fixtures/nested/expected/legacy");
    private static final Path NAMESPACES_SRC = Path.of("src/test/resources/fixtures/namespaces/src");
    private static final Path NAMESPACES_LEGACY =
            Path.of("src/test/resources/fixtures/namespaces/expected/legacy");

    @Test
    void basicFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(BASIC_SRC, BASIC_LEGACY, out);
    }

    @Test
    void transientFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(TRANSIENT_SRC, TRANSIENT_LEGACY, out);
    }

    @Test
    void wildcardFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(WILDCARD_SRC, WILDCARD_LEGACY, out);
    }

    @Test
    void annotationsFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(ANNOTATIONS_SRC, ANNOTATIONS_LEGACY, out);
    }

    @Test
    void skipFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(SKIP_SRC, SKIP_LEGACY, out);
    }

    @Test
    void inheritanceFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(INHERITANCE_SRC, INHERITANCE_LEGACY, out);
    }

    @Test
    void nestedFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(NESTED_SRC, NESTED_LEGACY, out);
    }

    @Test
    void namespaceFixtureMatchesTheFrozenLegacyShape(@TempDir Path out) throws Exception {
        verify(NAMESPACES_SRC, NAMESPACES_LEGACY, out);
    }

    private static void verify(Path sourceRoot, Path legacyRoot, Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(),
                "--java-out", out.toString()}));

        EntityDiscovery.Result discovered = EntityDiscovery.discover(sourceRoot);
        Set<String> skippedGetters = discovered.entities().stream()
                .flatMap(entity -> entity.skipped().stream())
                .map(PropertyModel::getterName)
                .collect(Collectors.toSet());

        try (Stream<Path> files = Files.walk(legacyRoot)) {
            for (Path legacy : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Path relative = legacyRoot.relativize(legacy);
                Path actual = out.resolve(relative);
                assertTrue(Files.isRegularFile(actual), "new output is missing " + relative);
                assertEquals(signatures(legacy, Set.of()), signatures(actual, skippedGetters),
                        "public shape differs for " + relative);
            }
        }
    }

    private static Set<String> signatures(Path file, Set<String> ignoredMethods) throws Exception {
        SourceReader.Read read = SourceReader.read(file);
        assertTrue(read.readable(), "unreadable oracle/generated source: " + file);
        Set<String> signatures = new TreeSet<>();
        new JavaIsoVisitor<Set<String>>() {
            private int typeDepth;
            private int methodDepth;

            @Override
            public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration declaration,
                                                            Set<String> out) {
                typeDepth++;
                String supertypes = String.join(",", TreeQueries.supertypeTexts(declaration));
                out.add("type " + declaration.getKind() + " "
                        + declaration.getName().getSimpleName() + " :: " + normalize(supertypes));
                J.ClassDeclaration visited = super.visitClassDeclaration(declaration, out);
                typeDepth--;
                return visited;
            }

            @Override
            public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration method,
                                                              Set<String> out) {
                methodDepth++;
                String methodName = method.getName().getSimpleName();
                if (!ignoredMethods.contains(methodName)) {
                    String returnType = method.getReturnTypeExpression() == null
                            ? "<init>"
                            : normalize(TreeQueries.typeText(method.getReturnTypeExpression()));
                    String parameters = method.getParameters().stream()
                            .map(parameter -> parameter instanceof J.VariableDeclarations variable
                                    ? normalize(TreeQueries.typeText(variable.getTypeExpression()))
                                    : "?")
                            .reduce((left, right) -> left + "," + right)
                            .orElse("");
                    out.add("method " + returnType + " " + methodName + "(" + parameters + ")");
                }
                J.MethodDeclaration visited = super.visitMethodDeclaration(method, out);
                methodDepth--;
                return visited;
            }

            @Override
            public J.VariableDeclarations visitVariableDeclarations(
                    J.VariableDeclarations declarations, Set<String> out) {
                if (typeDepth == 1 && methodDepth == 0) {
                    boolean visible = declarations.getModifiers().stream()
                            .anyMatch(modifier -> modifier.getType() == J.Modifier.Type.Public
                                    || modifier.getType() == J.Modifier.Type.Protected);
                    if (visible) {
                        String modifiers = declarations.getModifiers().stream()
                                .map(modifier -> modifier.getType().toString().toLowerCase())
                                .sorted()
                                .reduce((left, right) -> left + " " + right)
                                .orElse("");
                        String type = normalize(TreeQueries.typeText(
                                declarations.getTypeExpression()));
                        String names = declarations.getVariables().stream()
                                .map(variable -> variable.getSimpleName())
                                .reduce((left, right) -> left + "," + right)
                                .orElse("");
                        out.add("field " + modifiers + " " + type + " " + names);
                    }
                }
                return super.visitVariableDeclarations(declarations, out);
            }
        }.visit(read.unit(), signatures);
        return signatures;
    }

    /** Ignore the formatting differences the new writer is allowed to introduce. */
    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ")
                .replaceAll("\\s*([<>,()\\[\\]])\\s*", "$1")
                .trim();
    }
}
