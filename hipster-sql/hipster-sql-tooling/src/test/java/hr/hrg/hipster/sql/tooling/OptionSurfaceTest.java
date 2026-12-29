package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.MetaEmitter;
import hr.hrg.hipster.sql.tooling.emit.UpdateEmitter;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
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
 * The option surface the legacy processor exposed, one option at a time.
 *
 * <p>These are shape assertions on emitted text; the behaviour tests for SQL, Mongo and Jackson stay
 * in {@link GeneratorSmokeTest}, where the generated classes are compiled and exercised.</p>
 */
class OptionSurfaceTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/basic/src");

    @Test
    void metaCanOmitSqlTheVisitorHookAndUpdate() throws Exception {
        String meta = MetaEmitter.render(user(), options(false, true, false, false, false, false, false,
                false, false, false, false));

        assertTrue(meta.contains("EntityMeta<User, Long, ColumnMeta, Object>"),
                "without genVisitor the visitor slot is Object");
        assertFalse(meta.contains("fromResultSet"));
        assertFalse(meta.contains("visitResult"));
        assertFalse(meta.contains("_typeHandler"));
        assertTrue(meta.contains("public final Class[] getImplClasses()"));
        assertFalse(meta.contains("UserUpdate.class"),
                "genMeta does not imply Update; the legacy getImplClasses is conditional");
        assertFalse(meta.contains("getUpdateClass"));
        assertFalse(meta.contains("Update mutableCopy"));
        assertFalse(meta.contains("Example visitor lambda:"),
                "the visitor example is only emitted when the visitor hook exists");
    }

    @Test
    void sqlAndTheVisitorHookAreGatedIndependently() throws Exception {
        String meta = MetaEmitter.render(user(), options(false, true, true, false, true, true, false,
                false, false, false, false));

        assertTrue(meta.contains("EntityMeta<User, Long, ColumnMeta, UserVisitor>"));
        assertTrue(meta.contains("fromResultSet(ResultSet rs)"));
        assertTrue(meta.contains("visitResult(ResultSet rs, UserVisitor visitor)"));
        assertTrue(meta.contains("UserUpdate.class"));
        assertTrue(meta.contains("getUpdateClass"));
    }

    @Test
    void inspectChangeGuardsAnUnchangedSetter() throws Exception {
        String update = UpdateEmitter.render(user(), options(false, true, false, false, false, false,
                false, false, true, false, false));

        assertTrue(update.contains("if (this.age == age) {"));
        assertTrue(update.contains("if (this.name != null && this.name.equals(name)) {"));
    }

    @Test
    void mongoNamesAndNullHandlingFollowTheOptions() throws Exception {
        String defaultMeta = MetaEmitter.render(user(), options(false, true, true, false, true, true,
                true, false, false, false, false));
        assertTrue(defaultMeta.contains("writer.writeName(\"user_name\");"),
                "the SQL column name is the default Mongo name");
        assertFalse(defaultMeta.contains("if(value.getName() != null){"),
                "skipNull=false writes the list without a null guard");

        String configured = MetaEmitter.render(user(), options(false, true, true, false, true, true,
                true, false, false, true, true));
        assertTrue(configured.contains("writer.writeName(\"name\");"),
                "mongoUseFieldName switches to the property name");
        assertFalse(configured.contains("writer.writeName(\"user_name\");"));
        assertTrue(configured.contains("if(value.getName() != null){"),
                "mongoSkipNull guards the list write with a null check");
    }

    @Test
    void cliConfigIsJson5AndCliOverridesTheConfig(@TempDir Path out, @TempDir Path meta,
                                                  @TempDir Path configDir) throws Exception {
        Path config = configDir.resolve("hipster-sql.json5");
        Files.writeString(config, """
                {
                  format: 1,
                  defaults: { genMeta: false, genVisitor: true },
                }
                """);

        assertTrue(HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--metadata-out", meta.toString(),
                "--config", config.toString()}) == 0);
        assertTrue(Files.isRegularFile(out.resolve("demo/UserVisitor.java")));
        assertFalse(Files.isRegularFile(out.resolve("demo/UserMeta.java")));

        assertTrue(HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString(),
                "--metadata-out", meta.toString(),
                "--config", config.toString(),
                "--gen-meta"}) == 0);
        assertTrue(Files.isRegularFile(out.resolve("demo/UserMeta.java")),
                "an explicit CLI flag overrides the config default");
    }

    @Test
    void builderCarriesTheLegacyDirectSerializerWhenJsonIsOn() throws Exception {
        GenerationOptions options = new GenerationOptions(true, true, false, true, false, false,
                false, false, false, false, false, GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        String builder = hr.hrg.hipster.sql.tooling.emit.BuilderEmitter.render(user(), options);

        assertTrue(builder.contains("@JsonSerialize(using = DirectSerializer.class)"), builder);
        assertTrue(builder.contains("implements User, IDirectSerializerReady"), builder);
        assertTrue(builder.contains("import com.fasterxml.jackson.databind.annotation.JsonSerialize;"));
        assertTrue(builder.contains("import hr.hrg.hipster.jackson.DirectSerializer;"));
        assertTrue(builder.contains("import hr.hrg.hipster.jackson.IDirectSerializerReady;"));

        String withoutJson = hr.hrg.hipster.sql.tooling.emit.BuilderEmitter.render(user());
        assertFalse(withoutJson.contains("@JsonSerialize"));
        assertFalse(withoutJson.contains("IDirectSerializerReady"));
    }

    @Test
    void configuredColumnMetaClassReplacesTheDefaultBase() throws Exception {
        GenerationOptions options = new GenerationOptions(false, true, false, false, false, false,
                false, false, false, false, false, "demo.MyColumnMeta");
        String meta = MetaEmitter.render(user(), options);

        assertTrue(meta.contains("EntityMeta<User, Long, MyColumnMeta, Object>"));
        assertTrue(meta.contains("public final MyColumnMeta<Long> id;"));
        assertTrue(meta.contains("new MyColumnMeta<Long>(0, \"id\", \"id\""));
    }

    @Test
    void defaultOptionSetCompilesAgainstTheRuntime(@TempDir Path out) throws Exception {
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.toString()}));

        List<Path> sources = new ArrayList<>();
        try (Stream<Path> generated = Files.walk(out)) {
            sources.addAll(generated.filter(path -> path.toString().endsWith(".java")).toList());
        }
        try (Stream<Path> fixtures = Files.walk(FIXTURES)) {
            sources.addAll(fixtures.filter(path -> path.toString().endsWith(".java")).toList());
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "the tests run on a JDK, so javac is available");
        Path classes = Files.createTempDirectory("hipster-sql-default-classes");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null,
                StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = manager.getJavaFileObjectsFromPaths(sources);
            boolean compiled = compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none", "--release", "8", "-classpath",
                            System.getProperty("java.class.path"), "-d", classes.toString()),
                    null, units).call();
            assertTrue(compiled, diagnostics.getDiagnostics().toString());
        }
    }

    private static EntityModel user() throws Exception {
        return EntityDiscovery.discover(FIXTURES).entities().stream()
                .filter(entity -> entity.fqn().equals("demo.User"))
                .findFirst()
                .orElseThrow();
    }

    private static GenerationOptions options(boolean genJson, boolean genMeta, boolean genUpdate,
                                             boolean genBuilder, boolean genVisitor, boolean genSql,
                                             boolean genMongo, boolean genAnnotations,
                                             boolean inspectChange, boolean mongoSkipNull,
                                             boolean mongoUseFieldName) {
        return new GenerationOptions(genJson, genMeta, genUpdate, genBuilder, genVisitor, genSql,
                genMongo, genAnnotations, inspectChange, mongoSkipNull, mongoUseFieldName,
                GenerationOptions.DEFAULT_COLUMN_META_CLASS);
    }
}
