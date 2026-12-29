package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.ImmutableEmitter;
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
 * The legacy transient contract: the field and getter are generated, Immutable gets a setter, and
 * the property is not copied into the constructors or into Meta's column set.
 */
class TransientPropertyTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/transient/src");

    @Test
    void immutableHasASetterButDoesNotCopyOrConstructTransient() throws Exception {
        String immutable = ImmutableEmitter.render(item(), false);

        assertTrue(immutable.contains("public ItemImmutable(Long id, String name)"),
                "the all-args constructor excludes the transient property");
        assertTrue(immutable.contains("public void setCache(String cache)"),
                "Immutable keeps the legacy transient setter");
        assertFalse(immutable.contains("this.cache = v.getCache();"),
                "the copy constructor does not copy the transient property");
        assertTrue(immutable.contains("private String cache;"));
        assertTrue(immutable.contains("public String getCache()"));
    }

    @Test
    void updateConstructorsExcludeTransientButKeepItsSetter() throws Exception {
        GenerationOptions options = new GenerationOptions(false, true, true, false, true, false,
                false, false, false, false, false, GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        String update = UpdateEmitter.render(item(), options);

        assertTrue(update.contains("public ItemUpdate(Long id, String name)"),
                "the all-args constructor excludes the transient property");
        assertFalse(update.contains("this.cache = v.getCache();"),
                "the copy constructor does not copy the transient property");
        assertTrue(update.contains("public void setCache(String cache)"));
    }

    @Test
    void metaColumnsAndResultSetIgnoreTransient() throws Exception {
        GenerationOptions options = new GenerationOptions(false, true, false, false, true, true,
                false, false, false, false, false, GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        String meta = MetaEmitter.render(item(), options);

        assertTrue(meta.contains("public static final int COLUMN_COUNT = 2;"));
        assertFalse(meta.contains("ColumnMeta<String> cache;"));
        assertFalse(meta.contains("cache = new ColumnMeta"));
        assertFalse(meta.contains("_columnArray = new ColumnMeta[]{id,cache,name}"));
        assertFalse(meta.contains("_typeHandler[2]"),
                "the transient property adds no third type handler");
        assertFalse(meta.contains("__col = \"cache\""));
        assertTrue(meta.contains("new ItemImmutable(id,name)"),
                "fromResultSet constructs the non-transient parameter list");
    }

    @Test
    void generatedTransientSetCompiles(@TempDir Path out) throws Exception {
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
        Path classes = Files.createTempDirectory("hipster-sql-transient-classes");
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

    private static EntityModel item() throws Exception {
        return EntityDiscovery.discover(FIXTURES).entities().stream()
                .filter(entity -> entity.fqn().equals("demo.Item"))
                .findFirst()
                .orElseThrow();
    }
}
