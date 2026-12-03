package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.ImmutableEmitter;
import hr.hrg.hipster.sql.tooling.emit.MetaEmitter;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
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

/**
 * The column/annotation details the legacy processor read and the first option slice did not:
 * {@code sql}, {@code customType}, {@code customTypeKey}, {@code @JsonIgnore} and
 * {@code @JsonTypeInfo}.
 */
class ColumnDetailsTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/annotations/src");

    @Test
    void discoveryReadsTheColumnDetails() throws Exception {
        EntityModel secret = secret();

        assertEquals("UPPER(secret_name)", property(secret, "name").sql());
        assertEquals("upper", property(secret, "name").customTypeKey());
        assertEquals("demo.DemoType", property(secret, "score").customType());
        assertEquals("score * 10", property(secret, "score").sql());
        assertTrue(property(secret, "hidden").jsonIgnore());
        assertTrue(secret.jsonTypeInfo());
    }

    @Test
    void jsonIgnoreAndJsonTypeInfoShapeTheDirectSerializer() throws Exception {
        String immutable = ImmutableEmitter.render(secret(), true);

        assertTrue(immutable.contains("jgen.writeStringField(\"@type\", \"Secret\");"));
        assertFalse(immutable.contains("jgen.writeFieldName(\"hidden\")"),
                "@JsonIgnore must not be serialized");
        assertTrue(immutable.contains("jgen.writeFieldName(\"name\")"));
    }

    @Test
    void columnAnnotationsSurviveOnTheGeneratedGetters() throws Exception {
        String immutable = ImmutableEmitter.render(secret(), true);
        assertTrue(immutable.contains("@HipsterColumn(sql = \"score * 10\", "
                + "customType = DemoType.class)"), immutable);
        assertTrue(immutable.contains("@javax.persistence.Column(name = \"score_col\")"), immutable);
    }

    @Test
    void metaNamesTheCustomTypeHandlerAndUsesTheColumnSql() throws Exception {
        GenerationOptions options = new GenerationOptions(false, true, false, false, true, true, true,
                false, false, false, false, GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        String meta = MetaEmitter.render(secret(), options);

        assertTrue(meta.contains("_typeHandler[2] = (ICustomType<String>) "
                + "_typeSource.getNamedRequired(\"upper\");"), meta);
        assertTrue(meta.contains("_typeHandler[3] = (ICustomType<Integer>) "
                + "_typeSource.getInstanceRequired(DemoType.class);"), meta);
        assertTrue(meta.contains("\"UPPER(secret_name)\""));
        assertTrue(meta.contains("new ColumnMeta<String>(2,"), meta);
        assertTrue(meta.contains("_typeHandler[2]"));
        assertTrue(meta.contains("writer.writeString(\"_t\", \"Secret\");"),
                "Mongo encode writes the @JsonTypeInfo discriminator");
        assertFalse(meta.contains("writer.writeName(\"hidden\");"),
                "@JsonIgnore must not be Mongo-encoded");
    }

    @Test
    void metadataCarriesTheColumnDetails() throws Exception {
        Path out = Files.createTempDirectory("hipster-sql-annotations");
        Path metadata = Files.createTempDirectory("hipster-sql-annotations-meta");
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--metadata-out", metadata.toString(),
                "--gen-sql"}));

        String text = Files.readString(metadata.resolve("demo/Secret.metadata.json"));
        assertTrue(text.contains("\"jsonTypeInfo\": true"));
        assertTrue(text.contains("\"jsonIgnore\": true"));
        assertTrue(text.contains("\"sql\": \"UPPER(secret_name)\""));
        assertTrue(text.contains("\"customType\": \"demo.DemoType\""));
        assertTrue(text.contains("\"customTypeKey\": \"upper\""));
    }

    @Test
    void generatedColumnDetailsCompile(@TempDir Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--gen-sql", "--gen-mongo", "--gen-json", "--gen-visitor"}));

        List<Path> sources = new ArrayList<>();
        try (Stream<Path> generated = Files.walk(out)) {
            sources.addAll(generated.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> fixtures = Files.walk(FIXTURES)) {
            sources.addAll(fixtures.filter(path -> path.toString().endsWith(".java")).toList());
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path classes = Files.createTempDirectory("hipster-sql-annotation-classes");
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

    private static EntityModel secret() throws Exception {
        return EntityDiscovery.discover(FIXTURES).entities().stream()
                .filter(entity -> entity.fqn().equals("demo.Secret"))
                .findFirst()
                .orElseThrow();
    }

    private static PropertyModel property(EntityModel entity, String name) {
        List<PropertyModel> properties = entity.properties().stream()
                .filter(property -> property.name().equals(name))
                .toList();
        assertEquals(1, properties.size(), "one property named " + name);
        return properties.get(0);
    }
}
