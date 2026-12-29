package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Same-simple-name annotations from another package must not change the entity semantics. */
class AnnotationNamespaceTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/namespaces/src");

    @Test
    void collidingSimpleNamesAreNotTheLibraryAnnotations() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(FIXTURES);
        assertEquals(1, result.entities().size(), result.divergences().toString());
        EntityModel entity = result.entities().get(0);

        assertNull(entity.primary(), "@demo.Id must not be javax.persistence.Id");
        assertEquals(5, entity.properties().size());
        assertTrue(entity.skipped().isEmpty(), "@demo.HipsterColumn must not skip a column");
        PropertyModel key = entity.properties().get(0);
        assertFalse(key.primary());
        assertFalse(key.transient_());
        assertEquals("key", key.columnName());
        PropertyModel label = entity.properties().get(2);
        assertEquals("label", label.columnName(), "@demo.Column(name) must be ignored");
        assertFalse(label.jsonIgnore());
        PropertyModel hidden = entity.properties().get(4);
        assertFalse(hidden.jsonIgnore(), "@demo.JsonIgnore must be ignored");
    }

    @Test
    void generatedCollidingAnnotationSetCompiles(@TempDir Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--gen-update", "--gen-builder", "--gen-visitor", "--gen-sql"}));

        List<Path> sources = new ArrayList<>();
        try (Stream<Path> generated = Files.walk(out)) {
            sources.addAll(generated.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> fixtures = Files.walk(FIXTURES)) {
            sources.addAll(fixtures.filter(path -> path.toString().endsWith(".java")).toList());
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path classes = Files.createTempDirectory("hipster-sql-namespace-classes");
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
