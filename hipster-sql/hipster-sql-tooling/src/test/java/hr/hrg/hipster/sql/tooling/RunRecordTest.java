package hr.hrg.hipster.sql.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The opt-in run record ({@code --run-record <file>}). Two properties matter and are asserted
 * here: it is opt-in — a pass without the flag writes no record, so every existing caller is
 * untouched — and it is written for a failed pass as well as a successful one, because the
 * failure is the run somebody will want to read.
 */
class RunRecordTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Path entitySource(Path root) throws IOException {
        Path sourceRoot = Files.createDirectories(root.resolve("source"));
        Path demo = Files.createDirectories(sourceRoot.resolve("demo"));
        Files.writeString(demo.resolve("Thing.java"), """
                package demo;

                import hr.hrg.hipster.entity.HipsterEntity;

                @HipsterEntity
                public interface Thing {
                    Long getId();
                }
                """);
        return sourceRoot;
    }

    @Test
    void aSuccessfulPassRecordsWhatItRanWith(@TempDir Path out) throws Exception {
        Path sourceRoot = entitySource(out);
        Path record = out.resolve("run.json");

        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(),
                "--java-out", out.resolve("java").toString(),
                "--run-record", record.toString()}));

        assertTrue(Files.exists(record), "the record is written where it was asked for");
        JsonNode rec = MAPPER.readTree(Files.readString(record));
        assertEquals("ok", rec.path("status").asText());
        assertEquals("hr.hrg.hipster.sql.tooling.HipsterSqlGenerator", rec.path("generator").asText());
        assertEquals(HipsterSqlGenerator.VERSION, rec.path("version").asText());
        assertEquals(sourceRoot.toString(), rec.path("sourceRoot").asText());
        assertEquals(1, rec.path("entities").asInt());
        assertTrue(rec.path("divergences").isArray(), "present even when it is empty");
        assertEquals(0, rec.path("divergences").size());
    }

    @Test
    void aFailedPassStillRecordsWhy(@TempDir Path out) throws Exception {
        Path sourceRoot = entitySource(out);
        Path record = out.resolve("run.json");

        assertThrows(IOException.class, () -> HipsterSqlGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(),
                "--java-out", out.resolve("java").toString(),
                "--config", out.resolve("missing.json5").toString(),
                "--run-record", record.toString()}),
                "the missing config file fails the pass");

        assertTrue(Files.exists(record),
                "the record is written anyway: a failed pass is the one a reader wants");
        JsonNode rec = MAPPER.readTree(Files.readString(record));
        assertEquals("failed", rec.path("status").asText());
        assertTrue(rec.path("failure").asText().contains("missing.json5"),
                "with the reason, naming the file: " + rec.path("failure").asText());
        assertTrue(rec.path("entities").isNull(), "the counts a failed pass never reached are null");
    }

    @Test
    void withoutTheFlagNoRecordIsWritten(@TempDir Path out) throws Exception {
        Path sourceRoot = entitySource(out);

        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(),
                "--java-out", out.resolve("java").toString()}));

        try (Stream<Path> files = Files.walk(out)) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().endsWith(".json")),
                    "the run record is opt-in: no record appears");
        }
    }
}