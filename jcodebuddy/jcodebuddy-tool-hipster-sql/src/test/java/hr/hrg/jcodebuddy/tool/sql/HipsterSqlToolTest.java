package hr.hrg.jcodebuddy.tool.sql;

import hr.hrg.jcodebuddy.tool.FileProposal;
import hr.hrg.jcodebuddy.tool.ToolProposal;
import hr.hrg.jcodebuddy.tool.ToolRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HipsterSqlToolTest {

    @Test
    void previewsTheGeneratedJavaAndLedgerWithoutWriting(@TempDir Path root) throws Exception {
        Path module = module(root);
        Path source = module.resolve("src/main/java/demo/User.java");
        writeSource(source);

        ToolProposal proposal = new HipsterSqlTool().preview(
                new ToolRequest(module, source, 1, Map.of()));

        assertFalse(proposal.empty());
        List<String> paths = proposal.files().stream()
                .map(file -> module.relativize(file.path()).toString().replace('\\', '/'))
                .toList();
        assertTrue(paths.contains("src/main/java/demo/UserImmutable.java"), paths.toString());
        assertTrue(paths.contains("src/main/java/demo/UserMeta.java"), paths.toString());
        assertTrue(paths.contains("src/main/java/demo/AllEntitiesInPackage.java"), paths.toString());
        assertTrue(paths.contains(".jcodebuddy/conf/hipster-sql/demo/User.ledger.json"),
                paths.toString());
        assertFalse(Files.exists(module.resolve("src/main/java/demo/UserImmutable.java")),
                "preview must not write the module");
        assertFalse(Files.exists(module.resolve(".jcodebuddy/conf/hipster-sql")),
                "preview must not create the ledger directory");
    }

    @Test
    void configAndPerRequestOverridesSelectTheArtifacts(@TempDir Path root) throws Exception {
        Path module = module(root);
        Path source = module.resolve("src/main/java/demo/User.java");
        writeSource(source);
        Path config = module.resolve(".jcodebuddy/conf/hipster-sql.json5");
        Files.createDirectories(config.getParent());
        Files.writeString(config, """
                {
                  format: 1,
                  defaults: { genMeta: false, genVisitor: true },
                }
                """);

        List<String> fromConfig = paths(new HipsterSqlTool().preview(
                new ToolRequest(module, source, 1, Map.of())), module);
        assertTrue(fromConfig.contains("src/main/java/demo/UserVisitor.java"), fromConfig.toString());
        assertFalse(fromConfig.contains("src/main/java/demo/UserMeta.java"), fromConfig.toString());

        List<String> overridden = paths(new HipsterSqlTool().preview(
                new ToolRequest(module, source, 1,
                        Map.of("genVisitor", false, "genMeta", true))), module);
        assertFalse(overridden.contains("src/main/java/demo/UserVisitor.java"),
                overridden.toString());
        assertTrue(overridden.contains("src/main/java/demo/UserMeta.java"), overridden.toString());
    }

    @Test
    void aSecondPreviewOverItsOwnOutputIsEmpty(@TempDir Path root) throws Exception {
        Path module = module(root);
        Path source = module.resolve("src/main/java/demo/User.java");
        writeSource(source);
        HipsterSqlTool tool = new HipsterSqlTool();
        ToolProposal first = tool.preview(new ToolRequest(module, source, 1, Map.of()));
        for (FileProposal file : first.files()) {
            Files.createDirectories(file.path().getParent());
            Files.writeString(file.path(), file.afterContent());
        }

        ToolProposal second = tool.preview(new ToolRequest(module, source, 1, Map.of()));
        assertTrue(second.empty(), "the pass is idempotent over its own output");
    }

    @Test
    void refusesASourceRootThatDoesNotExist(@TempDir Path root) throws Exception {
        Path module = module(root);
        assertThrows(hr.hrg.jcodebuddy.tool.ToolRefusal.class,
                () -> new HipsterSqlTool().preview(new ToolRequest(module, module.resolve("A.java"),
                        1, Map.of("sourceRoot", "src/main/java"))));
    }

    @Test
    void refusesAnOutputThatEscapesTheModule(@TempDir Path root) throws Exception {
        Path module = module(root);
        Path source = module.resolve("src/main/java/demo/User.java");
        writeSource(source);
        assertThrows(hr.hrg.jcodebuddy.tool.ToolRefusal.class,
                () -> new HipsterSqlTool().preview(new ToolRequest(module, source, 1,
                        Map.of("javaOut", "../outside"))));
    }

    @Test
    void previewsDeletionOfAnOrphanedArtifact(@TempDir Path root) throws Exception {
        Path module = module(root);
        Path user = module.resolve("src/main/java/demo/User.java");
        Path gone = module.resolve("src/main/java/demo/Gone.java");
        writeSource(user);
        writeSource(gone, "Gone");
        HipsterSqlTool tool = new HipsterSqlTool();

        // Materialize the first preview, then delete the entity: its generated files stay.
        ToolProposal first = tool.preview(new ToolRequest(module, user, 1, Map.of()));
        for (FileProposal file : first.files()) {
            Files.createDirectories(file.path().getParent());
            Files.writeString(file.path(), file.afterContent());
        }
        Files.delete(gone);

        ToolProposal second = tool.preview(new ToolRequest(module, user, 1, Map.of()));
        List<String> deleted = second.files().stream()
                .filter(file -> file.changeType() == FileProposal.ChangeType.DELETE)
                .map(file -> module.relativize(file.path()).toString().replace('\\', '/'))
                .toList();
        assertTrue(deleted.contains("src/main/java/demo/GoneImmutable.java"), deleted.toString());
        assertTrue(deleted.contains("src/main/java/demo/GoneMeta.java"), deleted.toString());
        // The ledger and the metadata of the gone entity are reported, never proposed for
        // deletion: a tracked ledger belongs to the project.
        @SuppressWarnings("unchecked")
        List<String> divergences = (List<String>) second.metadata().get("divergences");
        assertTrue(divergences.stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_metadata")
                                && divergence.contains("Gone.ledger.json")),
                divergences.toString());
        assertTrue(second.summary().contains("orphan"), second.summary());
    }

    private static Path module(Path root) throws Exception {
        Path module = root.resolve("app");
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"), "<project/>");
        return module;
    }

    private static void writeSource(Path source) throws Exception {
        writeSource(source, "User");
    }

    private static void writeSource(Path source, String typeName) throws Exception {
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
                package demo;

                import hr.hrg.hipster.entity.HipsterEntity;

                @HipsterEntity
                public interface %s {

                    Long getId();
                }
                """.formatted(typeName));
    }

    private static List<String> paths(ToolProposal proposal, Path module) {
        return proposal.files().stream()
                .map(file -> module.relativize(file.path()).toString().replace('\\', '/'))
                .toList();
    }
}
