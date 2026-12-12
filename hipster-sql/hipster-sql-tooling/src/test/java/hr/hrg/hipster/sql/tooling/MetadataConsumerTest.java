package hr.hrg.hipster.sql.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A metadata consumer builds an entity/field/artifact view from the JSON documents alone. This is
 * the UI-facing contract: no generated Java is parsed and no source text is present.
 */
class MetadataConsumerTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/basic/src");

    @Test
    void rendersEntityFieldsAndArtifactsFromMetadata(@TempDir Path out) throws Exception {
        Path javaOut = out.resolve("java");
        Path metadata = out.resolve("metadata");
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", FIXTURES.toString(),
                "--java-out", javaOut.toString(),
                "--metadata-out", metadata.toString()}));

        ObjectMapper mapper = new ObjectMapper();
        JsonNode manifest = mapper.readTree(Files.readString(metadata.resolve("manifest.json")));
        JsonNode manifestEntity = manifest.get("entities").get(0);
        assertEquals("demo.Account", manifestEntity.get("fqn").asText());
        assertEquals("demo/Account.metadata.json", manifestEntity.get("metadata").asText());
        assertTrue(manifestEntity.get("artifacts").size() > 0);

        JsonNode entity = mapper.readTree(Files.readString(
                metadata.resolve("demo/User.metadata.json")));
        assertEquals(1, entity.get("format").asInt());
        assertEquals("demo.User", entity.get("entity").asText());
        assertEquals("demo", entity.get("package").asText());
        assertEquals("id", entity.get("primary").asText());
        assertTrue(entity.get("options").get("genMeta").asBoolean());

        JsonNode name = null;
        for (JsonNode property : entity.get("properties")) {
            if ("name".equals(property.get("name").asText())) {
                name = property;
            }
            assertNotNull(property.get("type"), property.toString());
            assertNotNull(property.get("getter"), property.toString());
            assertNotNull(property.get("location"), property.toString());
        }
        assertNotNull(name, "the consumer sees the name field");
        assertEquals("getName", name.get("getter").asText());
        assertEquals("user_name", name.get("column").asText());
        assertTrue(name.get("location").get("file").asText().endsWith("User.java"));

        String html = render(entity);
        assertTrue(html.contains("<h1>demo.User</h1>"), html);
        assertTrue(html.contains("name"), html);
        assertTrue(html.contains("UserImmutable"), html);
        assertFalse(Files.readString(metadata.resolve("demo/User.metadata.json"))
                .contains("public interface User"), "metadata must not carry source text");
    }

    @Test
    void javadocMentionDoesNotWinOverTheDeclaration(@TempDir Path out) throws Exception {
        Path sourceRoot = Files.createTempDirectory("location-source");
        Path demo = Files.createDirectories(sourceRoot.resolve("demo"));
        Files.writeString(demo.resolve("Doc.java"), """
                package demo;

                import hr.hrg.hipster.entity.HipsterEntity;

                /**
                 * The {@code Doc} entity. Call {@code getId()} to obtain the id — this Javadoc
                 * mentions getId() before the declaration exists.
                 */
                @HipsterEntity
                public interface Doc {
                    Long getId();
                }
                """);
        Path metadata = out.resolve("metadata");
        assertEquals(0, HipsterSqlGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(),
                "--java-out", out.resolve("java").toString(),
                "--metadata-out", metadata.toString()}));

        ObjectMapper mapper = new ObjectMapper();
        JsonNode entity = mapper.readTree(Files.readString(metadata.resolve("demo/Doc.metadata.json")));
        // The Javadoc mention sits on line 6, the interface declaration on line 10, the accessor on
        // line 11. A location is a javac position (F4), so the mention cannot win over the
        // declaration the way a substring scan let it.
        assertEquals(10, entity.get("location").get("line").asInt());
        assertEquals(18, entity.get("location").get("column").asInt());
        JsonNode id = entity.get("properties").get(0);
        assertEquals("getId", id.get("getter").asText());
        assertEquals(11, id.get("location").get("line").asInt());
        assertEquals(10, id.get("location").get("column").asInt());
    }

    /** A deliberately tiny consumer: all facts come from the JSON, never from the generated Java. */
    private static String render(JsonNode entity) {
        StringBuilder html = new StringBuilder("<h1>").append(entity.get("entity").asText())
                .append("</h1>\n<ul>\n");
        for (JsonNode property : entity.get("properties")) {
            html.append("<li>").append(property.get("name").asText()).append(": ")
                    .append(property.get("type").asText()).append("</li>\n");
        }
        html.append("</ul>\n<ul>\n");
        for (JsonNode artifact : entity.get("artifacts")) {
            html.append("<li>").append(artifact.get("name").asText()).append("</li>\n");
        }
        return html.append("</ul>\n").toString();
    }
}
