package hr.hrg.hipster.sql.tooling;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A nested entity keeps its source FQN and moves its generated classes to the legacy pkg_ package. */
class NestedEntityTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/nested/src");

    @Test
    void nestedEntityKeepsSourceIdentityAndGeneratedPackage() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(FIXTURES);
        assertEquals(1, result.entities().size(), result.divergences().toString());
        EntityModel entity = result.entities().get(0);

        assertEquals("demo.Outer.Item", entity.fqn());
        assertEquals("demo", entity.sourcePackage());
        assertEquals("demo.Outer_", entity.packageName());
        assertEquals("Item", entity.simpleName());
        assertFalse(result.divergences().stream().anyMatch(line -> line.contains("nested entity")),
                result.divergences().toString());
    }

    @Test
    void generatedNestedEntityCompiles(@TempDir Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--metadata-out", out.resolve("metadata").toString(),
                "--gen-update", "--gen-builder", "--gen-visitor", "--gen-sql"}));

        Path immutable = out.resolve("demo/Outer_/ItemImmutable.java");
        assertTrue(Files.isRegularFile(immutable), "generated class uses demo.Outer_");
        String source = Files.readString(immutable);
        assertTrue(source.contains("package demo.Outer_;"), source);
        assertTrue(source.contains("import demo.Outer;"), source);
        assertTrue(source.contains("implements Outer.Item,"), source);

        Path metadata = out.resolve("metadata/demo/Outer/Item.metadata.json");
        assertTrue(Files.isRegularFile(metadata), "metadata keeps the source FQN");
        String metadataText = Files.readString(metadata);
        assertTrue(metadataText.contains("\"entity\": \"demo.Outer.Item\""), metadataText);
        assertTrue(metadataText.contains("\"package\": \"demo\""), metadataText);
        assertTrue(metadataText.contains("demo/Outer_/ItemImmutable.java"), metadataText);

        List<Path> sources = new ArrayList<>();
        try (Stream<Path> generated = Files.walk(out)) {
            sources.addAll(generated.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> fixtures = Files.walk(FIXTURES)) {
            sources.addAll(fixtures.filter(path -> path.toString().endsWith(".java")).toList());
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path classes = Files.createTempDirectory("hipster-sql-nested-classes");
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
