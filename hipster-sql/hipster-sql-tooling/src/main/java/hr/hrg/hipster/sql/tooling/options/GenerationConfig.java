package hr.hrg.hipster.sql.tooling.options;

import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The optional {@code --config} document: CLI/config defaults and the package filter.
 *
 * <p>The format is deliberately the small JSON5 subset DEC-021 pins — unquoted field names, single
 * quotes, trailing commas, leading decimal point, leading plus sign, non-numeric numbers and
 * backslash escaping of any character. It is read with exactly those {@link JsonReadFeature}s, so a
 * document that a stricter JSON parser rejects still reads, and one that uses a feature outside the
 * set is rejected rather than silently accepted.</p>
 *
 * <pre>{@code
 * {
 *   format: 1,
 *   columnMetaClass: "hr.hrg.hipster.entity.ColumnMeta",
 *   defaults: { genMeta: true, genVisitor: false, genSql: false },
 *   packages: ["com.example.entities"],
 * }
 * }</pre>
 *
 * <p>The {@code style} block in the full plan is not consumed yet: the writer owns its one style, and
 * accepting a style option that changes nothing would be a promise the tool does not keep.</p>
 */
public record GenerationConfig(GenOptions defaults, List<String> packages) {

    private static final int FORMAT = 1;

    public GenerationConfig {
        defaults = defaults == null ? GenOptions.NONE : defaults;
        packages = List.copyOf(packages == null ? List.of() : packages);
    }

    public static GenerationConfig none() {
        return new GenerationConfig(GenOptions.NONE, List.of());
    }

    /**
     * The mapper for the DEC-021 JSON5 subset — the one place the pinned feature set is built.
     *
     * <p>Both the {@code --config} document and the DEC-021 header blob of a generated file are read
     * with it, so the two cannot drift: a header a config file would accept is accepted here, and a
     * feature outside the set is rejected by both.</p>
     */
    public static JsonMapper json5() {
        return JsonMapper.builder()
                .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
                .enable(JsonReadFeature.ALLOW_UNQUOTED_PROPERTY_NAMES)
                .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
                .enable(JsonReadFeature.ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS)
                .enable(JsonReadFeature.ALLOW_LEADING_PLUS_SIGN_FOR_NUMBERS)
                .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
                .enable(JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
                .build();
    }

    public static GenerationConfig read(Path file) throws IOException {
        if (file == null) {
            return none();
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("no config file at " + file);
        }
        JsonMapper mapper = json5();
        JsonNode root;
        try {
            root = mapper.readTree(Files.readString(file, StandardCharsets.UTF_8));
        } catch (RuntimeException malformed) {
            throw new IOException("cannot read config " + file + ": " + malformed.getMessage(), malformed);
        }
        if (root == null || !root.isObject()) {
            throw new IOException("config " + file + " is not a JSON object");
        }
        if (root.has("format") && root.get("format").asInt() != FORMAT) {
            throw new IOException("config " + file + " has format " + root.get("format").asInt()
                    + ", expected " + FORMAT);
        }
        JsonNode defaults = root.path("defaults");
        GenOptions options = new GenOptions(
                bool(defaults, "genJson"),
                bool(defaults, "genMeta"),
                bool(defaults, "genUpdate"),
                bool(defaults, "genBuilder"),
                bool(defaults, "genVisitor"),
                bool(defaults, "genSql"),
                bool(defaults, "genMongo"),
                bool(defaults, "genAnnotations"),
                bool(defaults, "inspectChange"),
                bool(defaults, "mongoSkipNull"),
                bool(defaults, "mongoUseFieldName"),
                text(root, "columnMetaClass"));
        return new GenerationConfig(options, strings(root.path("packages")));
    }

    private static Boolean bool(JsonNode node, String field) {
        if (node == null || !node.isObject() || !node.has(field)) {
            return null;
        }
        return node.get(field).asBoolean();
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject() || !node.has(field)) {
            return null;
        }
        return node.get(field).asString();
    }

    private static List<String> strings(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node.values()) {
            if (item.isString() && !item.asString().isBlank()) {
                values.add(item.asString().trim());
            }
        }
        return values;
    }
}
