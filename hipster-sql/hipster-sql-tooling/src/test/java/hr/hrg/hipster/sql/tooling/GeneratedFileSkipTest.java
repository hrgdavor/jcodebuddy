package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Discovery skips generated output (F3): a compilation unit whose first line is DEC-035's file
 * marker is dropped before parsing — from the type index and from the divergence scan — so a tree
 * that generates into itself never parses its own output. A hand-written entity interface never
 * carries the marker, freeze or no freeze, and is still discovered.
 */
class GeneratedFileSkipTest {

    private static final Path WILDCARD_FIXTURES = Path.of("src/test/resources/fixtures/wildcard/src");

    @Test
    void wildcardFixtureGeneratedIntoItselfProducesNoGeneratedFileDivergences(@TempDir Path work)
            throws Exception {
        Path tree = work.resolve("src");
        copyTree(WILDCARD_FIXTURES, tree);

        // The agent tool's default puts source and generated output in the same tree (DEC-026).
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", tree.toString(),
                "--java-out", tree.toString(),
                "--gen-visitor"}));

        EntityDiscovery.Result result = EntityDiscovery.discover(tree);

        // The hand-written fixture still reports its own wildcard import...
        assertTrue(result.divergences().stream()
                        .anyMatch(line -> line.startsWith("wildcard_import,") && line.contains("Wild.java")),
                result.divergences().toString());
        // ...but no divergence may point at a generated file: those are skipped before parsing,
        // so their copied wildcard imports cannot be reported against them.
        for (String divergence : result.divergences()) {
            assertFalse(divergence.contains("Immutable.java") || divergence.contains("Meta.java")
                            || divergence.contains("Visitor.java"),
                    "a generated file must not contribute divergences: " + divergence);
        }
        assertEquals(1, result.entities().size(), "the entity is still discovered from its source");

        // The second pass is a fixed point: the generated tree is read, skipped, and left alone.
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", tree.toString(),
                "--java-out", tree.toString(),
                "--gen-visitor"}));
    }

    @Test
    void frozenGeneratedFileIsStillSkipped(@TempDir Path root) throws Exception {
        Path demo = Files.createDirectories(root.resolve("demo"));
        Files.writeString(demo.resolve("GhostImmutable.java"), """
                // @generated file hr.hrg.hipster.sql.tooling.HipsterSqlGenerator — frozen output
                // {enabled:false}
                package demo;

                import hr.hrg.hipster.entity.*;

                public class GhostImmutable {
                    private String name;
                }
                """);

        EntityDiscovery.Result result = EntityDiscovery.discover(root);

        assertTrue(result.entities().isEmpty());
        assertTrue(result.divergences().stream().noneMatch(line -> line.contains("GhostImmutable")),
                "a frozen generated file is still generated output: " + result.divergences());
    }

    @Test
    void handWrittenEntityWithoutMarkerIsDiscovered(@TempDir Path root) throws Exception {
        Path demo = Files.createDirectories(root.resolve("demo"));
        Files.writeString(demo.resolve("Managed.java"), """
                // {enabled:false}
                package demo;

                import hr.hrg.hipster.entity.HipsterEntity;

                @HipsterEntity
                public interface Managed {
                    Long getId();
                }
                """);

        EntityDiscovery.Result result = EntityDiscovery.discover(root);

        assertEquals(1, result.entities().size());
        assertEquals("demo.Managed", result.entities().get(0).fqn());
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path path : paths.toList()) {
                Path target = to.resolve(from.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}