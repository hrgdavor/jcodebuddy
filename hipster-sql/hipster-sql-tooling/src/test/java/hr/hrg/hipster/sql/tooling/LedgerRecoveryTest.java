package hr.hrg.hipster.sql.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ledger files that do not belong to an entity are ignored; an unreadable one refuses the pass. */
class LedgerRecoveryTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/basic/src");

    @Test
    void anOrphanLedgerFileIsIgnored(@TempDir Path root) throws Exception {
        Path ledger = root.resolve("ledger");
        assertEquals(0, run(root.resolve("java1"), ledger));

        Files.createDirectories(ledger.resolve("demo"));
        Files.writeString(ledger.resolve("demo/Ghost.ledger.json"), """
                { "format": 1, "entity": "demo.Ghost",
                  "ledger": { "version": 1, "fields": [
                    { "name": "gone", "ordinal": 0 } ] } }
                """);

        assertEquals(0, run(root.resolve("java2"), ledger),
                "a ledger for an entity no longer in the source root is not a refusal");
        assertTrue(Files.isRegularFile(root.resolve("java2/demo/UserImmutable.java")));
    }

    @Test
    void aCorruptLedgerRefusesBeforeAnyJavaIsWritten(@TempDir Path root) throws Exception {
        Path ledger = root.resolve("ledger");
        assertEquals(0, run(root.resolve("java1"), ledger));
        Files.writeString(ledger.resolve("demo/User.ledger.json"), "{ not-json");

        Path javaOut = root.resolve("java2");
        assertEquals(1, run(javaOut, ledger));
        assertFalse(Files.exists(javaOut.resolve("demo/UserImmutable.java")),
                "a refused ledger pass must not write generated Java");
    }

    private static int run(Path javaOut, Path ledger) throws Exception {
        return HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", javaOut.toString(),
                "--ledger-out", ledger.toString()});
    }
}
