package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.hipster.sql.tooling.orphans.OrphanScan;
import hr.hrg.hipster.sql.tooling.read.TypeOracle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Orphan reconciliation (port plan § 9.3, follow-up F2): an entity that is deleted or renamed
 * leaves everything it ever produced behind, and the pass must name every piece of it — generated
 * sources, the ledger, the metadata document — without deleting anything on its own.
 */
class OrphanScanTest {

    private static final String USER = """
            package demo;

            import hr.hrg.hipster.entity.HipsterEntity;

            @HipsterEntity
            public interface User {

                Long getId();
            }
            """;

    private static final String ACCOUNT = """
            package demo;

            import hr.hrg.hipster.entity.HipsterEntity;

            @HipsterEntity
            public interface Account {

                String getEmail();
            }
            """;

    private static final String PERSON = """
            package demo;

            import hr.hrg.hipster.entity.HipsterEntity;

            @HipsterEntity
            public interface Person {

                Long getId();
            }
            """;

    @Test
    void aDeletedEntityIsReportedAndCheckFails(@TempDir Path root) throws Exception {
        Path sourceRoot = root.resolve("src");
        Path javaOut = root.resolve("out");
        Path ledgerOut = root.resolve("ledger");
        Path metadataOut = root.resolve("metadata");
        write(sourceRoot.resolve("demo/User.java"), USER);
        Path account = write(sourceRoot.resolve("demo/Account.java"), ACCOUNT);

        String[] args = args(sourceRoot, javaOut, ledgerOut, metadataOut);
        assertEquals(0, HipsterSqlGenerator.run(args), "the first pass writes");
        assertEquals(0, HipsterSqlGenerator.run(withCheck(args)), "the tree is clean");

        Files.delete(account);

        // Write mode reports, it does not fail — and it never deletes.
        assertEquals(0, HipsterSqlGenerator.run(args));
        assertTrue(Files.exists(javaOut.resolve("demo/AccountImmutable.java")),
                "the pass never deletes on its own");

        // The files on disk are unchanged, so differing is 0: a failing check can only come from
        // the orphans.
        assertEquals(1, HipsterSqlGenerator.run(withCheck(args)));

        HipsterSqlGenerator.RenderResult result =
                HipsterSqlGenerator.render(request(sourceRoot, javaOut, ledgerOut, metadataOut));
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_artifact")
                                && divergence.contains("AccountImmutable")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_metadata")
                                && divergence.contains("Account.ledger.json")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_metadata")
                                && divergence.contains("Account.metadata.json")),
                result.divergences().toString());
        assertTrue(result.orphanArtifacts().stream().anyMatch(artifact ->
                        artifact.getFileName().toString().equals("AccountImmutable.java")),
                result.orphanArtifacts().toString());

        // Restore the entity. The delete pass had rewritten the registry and the manifest without
        // it, so one write pass brings those two back in line first; check is clean afterwards.
        write(account, ACCOUNT);
        assertEquals(0, HipsterSqlGenerator.run(args));
        assertEquals(0, HipsterSqlGenerator.run(withCheck(args)));
        HipsterSqlGenerator.RenderResult clean =
                HipsterSqlGenerator.render(request(sourceRoot, javaOut, ledgerOut, metadataOut));
        assertTrue(clean.divergences().stream().noneMatch(OrphanScan::isOrphanDivergence),
                clean.divergences().toString());
    }

    @Test
    void aRenamedEntityLeavesItsOldArtifactsBehind(@TempDir Path root) throws Exception {
        Path sourceRoot = root.resolve("src");
        Path javaOut = root.resolve("out");
        Path ledgerOut = root.resolve("ledger");
        Path metadataOut = root.resolve("metadata");
        Path user = write(sourceRoot.resolve("demo/User.java"), USER);
        String[] args = args(sourceRoot, javaOut, ledgerOut, metadataOut);
        assertEquals(0, HipsterSqlGenerator.run(args));

        // The rename: User is gone, Person takes its place.
        Files.delete(user);
        write(sourceRoot.resolve("demo/Person.java"), PERSON);

        HipsterSqlGenerator.RenderResult result =
                HipsterSqlGenerator.render(request(sourceRoot, javaOut, ledgerOut, metadataOut));
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_artifact")
                                && divergence.contains("UserImmutable")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=orphan_metadata")
                                && divergence.contains("User.ledger.json")),
                result.divergences().toString());
        assertTrue(result.files().stream().anyMatch(file ->
                        file.path().getFileName().toString().equals("PersonImmutable.java")),
                "the new entity is emitted");
    }

    @Test
    void aMissingLedgerRefusesToBootstrap(@TempDir Path root) throws Exception {
        Path sourceRoot = root.resolve("src");
        Path javaOut = root.resolve("out");
        Path ledgerOut = root.resolve("ledger");
        Path metadataOut = root.resolve("metadata");
        write(sourceRoot.resolve("demo/User.java"), USER);
        write(sourceRoot.resolve("demo/Account.java"), ACCOUNT);
        String[] args = args(sourceRoot, javaOut, ledgerOut, metadataOut);
        assertEquals(0, HipsterSqlGenerator.run(args));

        // The ledger file is tracked; losing it must not silently renumber the entity.
        Files.delete(ledgerOut.resolve("demo/Account.ledger.json"));

        HipsterSqlGenerator.RenderResult result =
                HipsterSqlGenerator.render(request(sourceRoot, javaOut, ledgerOut, metadataOut));
        assertTrue(result.divergences().stream().anyMatch(divergence ->
                        divergence.startsWith("kind=ledger_missing")
                                && divergence.contains("demo.Account")),
                result.divergences().toString());
        assertTrue(result.files().stream().noneMatch(file ->
                        file.path().getFileName().toString().startsWith("Account")),
                "the pass writes nothing for the entity");
        // The entity is still discovered, so its files are not orphans — they are simply not
        // emitted this pass.
        assertTrue(result.divergences().stream().noneMatch(divergence ->
                        divergence.startsWith("kind=orphan_artifact")
                                && divergence.contains("Account")),
                result.divergences().toString());
        // And --check fails on it: a tree whose ordinals cannot be recovered is not clean.
        assertEquals(1, HipsterSqlGenerator.run(withCheck(args)));
    }

    @Test
    void pruneMetadataDeletesOrphanedDocumentsAndNeverLedgers(@TempDir Path root) throws Exception {
        Path sourceRoot = root.resolve("src");
        Path javaOut = root.resolve("out");
        Path ledgerOut = root.resolve("ledger");
        Path metadataOut = root.resolve("metadata");
        write(sourceRoot.resolve("demo/User.java"), USER);
        Path account = write(sourceRoot.resolve("demo/Account.java"), ACCOUNT);
        String[] args = args(sourceRoot, javaOut, ledgerOut, metadataOut);
        assertEquals(0, HipsterSqlGenerator.run(args));

        Files.delete(account);
        assertEquals(0, HipsterSqlGenerator.run(withPrune(args)));

        assertFalse(Files.exists(metadataOut.resolve("demo/Account.metadata.json")),
                "the orphaned metadata document is gone");
        assertTrue(Files.exists(ledgerOut.resolve("demo/Account.ledger.json")),
                "the tracked ledger is never pruned");
        assertTrue(Files.exists(metadataOut.resolve("demo/User.metadata.json")));
        assertTrue(Files.exists(metadataOut.resolve("manifest.json")));
        assertTrue(Files.exists(javaOut.resolve("demo/AccountImmutable.java")),
                "--prune-metadata does not touch generated sources");
    }

    @Test
    void foreignAndHandWrittenFilesAreNotOrphans(@TempDir Path root) throws Exception {
        Path sourceRoot = root.resolve("src");
        Path javaOut = root.resolve("out");
        write(sourceRoot.resolve("demo/User.java"), USER);
        assertEquals(0, HipsterSqlGenerator.run(args(sourceRoot, javaOut, null, null)));

        // Another generator's marker is not this pass's to judge, and a hand-written file carries
        // no marker at all.
        write(javaOut.resolve("demo/Foreign.java"), """
                // @generated file hr.hrg.hipster.entity.tooling.OtherGenerator — not this pass's.
                package demo;

                public class Foreign {
                }
                """);
        write(javaOut.resolve("demo/Handwritten.java"), """
                package demo;

                public class Handwritten {
                }
                """);

        HipsterSqlGenerator.RenderResult result =
                HipsterSqlGenerator.render(request(sourceRoot, javaOut, null, null));
        assertTrue(result.divergences().stream().noneMatch(
                        divergence -> divergence.startsWith("kind=orphan")),
                result.divergences().toString());
        assertTrue(result.orphanArtifacts().isEmpty());
    }

    private static String[] args(Path sourceRoot, Path javaOut, Path ledgerOut, Path metadataOut) {
        List<String> args = new ArrayList<>(List.of("--source-root", sourceRoot.toString(),
                "--java-out", javaOut.toString()));
        if (ledgerOut != null) {
            args.add("--ledger-out");
            args.add(ledgerOut.toString());
        }
        if (metadataOut != null) {
            args.add("--metadata-out");
            args.add(metadataOut.toString());
        }
        return args.toArray(String[]::new);
    }

    private static String[] withCheck(String[] args) {
        List<String> extended = new ArrayList<>(List.of(args));
        extended.add("--check");
        return extended.toArray(String[]::new);
    }

    private static String[] withPrune(String[] args) {
        List<String> extended = new ArrayList<>(List.of(args));
        extended.add("--prune-metadata");
        return extended.toArray(String[]::new);
    }

    private static HipsterSqlGenerator.RenderRequest request(Path sourceRoot, Path javaOut,
                                                             Path ledgerOut, Path metadataOut) {
        return new HipsterSqlGenerator.RenderRequest(sourceRoot, javaOut, metadataOut, ledgerOut,
                false, GenOptions.NONE, List.of(), TypeOracle.empty());
    }

    private static Path write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }
}