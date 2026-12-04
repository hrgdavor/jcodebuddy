package hr.hrg.hipster.sql.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code --model-dump} is the portable, path-free model view used for model-parity checks. */
class ModelDumpTest {

    private static final Path TRANSIENT = Path.of("src/test/resources/fixtures/transient/src");

    @Test
    void writesTheResolvedModelWithoutSourcePaths(@TempDir Path out) throws Exception {
        Path dump = out.resolve("model.json");
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", TRANSIENT.toString(),
                "--java-out", out.resolve("java").toString(),
                "--model-dump", dump.toString()}));

        String text = Files.readString(dump);
        JsonNode root = new ObjectMapper().readTree(text);
        assertEquals(1, root.get("format").asInt());
        JsonNode entity = root.get("entities").get(0);
        assertEquals("demo.Item", entity.get("entity").asText());
        assertFalse(entity.get("table").asText().isBlank());
        assertTrue(entity.get("options").get("genMeta").asBoolean());

        JsonNode properties = entity.get("properties");
        assertEquals(3, properties.size());
        assertEquals("id", properties.get(0).get("name").asText());
        assertEquals(0, properties.get(0).get("ordinal").asInt());
        assertEquals("cache", properties.get(1).get("name").asText());
        assertEquals(1, properties.get(1).get("ordinal").asInt());
        assertTrue(properties.get(1).get("transient").asBoolean());
        assertEquals("name", properties.get(2).get("name").asText());
        assertFalse(text.contains(out.toString()), "the dump must not embed absolute paths");
        assertFalse(text.contains("sourceHash"));
    }

    @Test
    void isDeterministicAndCheckable(@TempDir Path out) throws Exception {
        Path first = out.resolve("first.json");
        Path second = out.resolve("second.json");
        assertEquals(0, run(first, out));
        assertEquals(0, run(second, out));
        assertEquals(Files.readString(first), Files.readString(second));

        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", TRANSIENT.toString(),
                "--java-out", out.resolve("java").toString(),
                "--model-dump", first.toString(),
                "--check"}));
    }

    private static int run(Path dump, Path out) throws Exception {
        return HipsterSqlGenerator.run(new String[]{
                "--source-root", TRANSIENT.toString(),
                "--java-out", out.resolve("java").toString(),
                "--model-dump", dump.toString()});
    }
}
