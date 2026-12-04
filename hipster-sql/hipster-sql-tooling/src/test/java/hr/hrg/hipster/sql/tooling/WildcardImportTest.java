package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.ImmutableEmitter;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A wildcard import is reported and copied into generated source, so a type that only a wildcard
 * resolves still compiles in the generated file.
 */
class WildcardImportTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/wildcard/src");

    @Test
    void reportsAndKeepsWildcardImports() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(FIXTURES);

        assertTrue(result.divergences().stream().anyMatch(line -> line.startsWith("wildcard_import,")),
                result.divergences().toString());
        EntityModel entity = result.entities().get(0);
        assertEquals(List.of("java.util", "hr.hrg.hipster.entity"), entity.wildcardImports());

        String immutable = ImmutableEmitter.render(entity, false);
        assertTrue(immutable.contains("import java.util.*;"), immutable);
        assertTrue(immutable.contains("import hr.hrg.hipster.entity.*;"), immutable);
    }

    @Test
    void generatedWildcardSetCompiles(@TempDir Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--gen-visitor"}));

        List<Path> sources = new ArrayList<>();
        try (Stream<Path> generated = Files.walk(out)) {
            sources.addAll(generated.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> fixtures = Files.walk(FIXTURES)) {
            sources.addAll(fixtures.filter(path -> path.toString().endsWith(".java")).toList());
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path classes = Files.createTempDirectory("hipster-sql-wildcard-classes");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null,
                StandardCharsets.UTF_8)) {
            boolean compiled = compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none", "--release", "8", "-classpath",
                            System.getProperty("java.class.path"), "-d", classes.toString()),
                    null, manager.getJavaFileObjectsFromPaths(sources)).call();
            assertTrue(compiled, diagnostics.getDiagnostics().toString());
        }
    }
}
