package hr.hrg.hipster.sql.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Freezes the basic fixture's metadata schema and values, including the JSON-only column field. */
class MetadataSchemaTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/basic/src");
    private static final Path EXPECTED = Path.of("src/test/resources/fixtures/basic/expected/metadata");

    @Test
    void metadataMatchesTheFrozenSchemaSnapshot(@TempDir Path out) throws Exception {
        Path metadata = out.resolve("metadata");
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", out.resolve("java").toString(),
                "--metadata-out", metadata.toString()}));

        assertEquals(Files.readString(EXPECTED.resolve("manifest.json")),
                Files.readString(metadata.resolve("manifest.json")));
        assertEquals(Files.readString(EXPECTED.resolve("demo/User.metadata.json")),
                Files.readString(metadata.resolve("demo/User.metadata.json")));
        assertEquals(Files.readString(EXPECTED.resolve("demo/Account.metadata.json")),
                Files.readString(metadata.resolve("demo/Account.metadata.json")));
    }
}
