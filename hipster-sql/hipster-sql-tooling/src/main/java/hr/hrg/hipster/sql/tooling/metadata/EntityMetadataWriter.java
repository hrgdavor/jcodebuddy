package hr.hrg.hipster.sql.tooling.metadata;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
import hr.hrg.jcodebuddy.engine.MetadataJson;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.engine.source.JavaSyntaxCheck;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders the entity metadata document: the model a project-understanding UI or report reads. The
 * generator's write path ({@code writeOrCompare}) is the only writer; this class produces the text.
 *
 * <p>The document is the model a renderer reads: identity, source and its hash, table, primary,
 * effective options, the package-info source, inherited/declared fields with ordinals and validating
 * locations, and the artifact inventory. It deliberately contains no source text. A location is a
 * javac position — the declaration's line from {@link JavaSyntaxCheck}'s line map and the name's
 * column on it — never a text search, because a Javadoc mention of the member wins over the
 * declaration in a substring scan (AGENTS.md § 2, DEC-030).</p>
 */
public final class EntityMetadataWriter {

    private EntityMetadataWriter() {
    }

    /** The stable per-entity JSON text, used by both the writer and {@code --check}. */
    public static String render(EntityModel entity, GenerationOptions options, Path sourceRoot,
                                Path javaOut) throws IOException {
        String hash = ContentHash.of(sourceRoot.resolve(entity.sourcePath()));
        Map<Path, String> texts = new HashMap<>();
        StringBuilder out = new StringBuilder();
        out.append("{\n");
        out.append("  \"format\": 1,\n");
        out.append("  \"entity\": ").append(quote(entity.fqn())).append(",\n");
        out.append("  \"package\": ").append(quote(entity.sourcePackage())).append(",\n");
        out.append("  \"kind\": \"interface\",\n");
        out.append("  \"jsonTypeInfo\": ").append(entity.jsonTypeInfo()).append(",\n");
        out.append("  \"source\": ").append(quote(entity.sourcePath())).append(",\n");
        if (!entity.packageInfo().isEmpty()) {
            out.append("  \"packageInfo\": ").append(quote(entity.packageInfo())).append(",\n");
        }
        out.append("  \"sourceHash\": { \"algo\": \"").append(ContentHash.ALGO)
                .append("\", \"normalize\": \"").append(ContentHash.NORMALIZE)
                .append("\", \"value\": ").append(quote(hash)).append(" },\n");
        out.append("  \"table\": ").append(quote(entity.tableName())).append(",\n");
        PropertyModel primary = entity.primary();
        out.append("  \"primary\": ")
                .append(primary == null ? "null" : quote(primary.name())).append(",\n");
        out.append("  \"location\": ");
        appendTypeLocation(out, sourceRoot, entity.sourcePath(), entity.simpleName(),
                entity.fqn(), entity.sourcePackage(), texts);
        out.append(",\n");
        out.append("  \"options\": { \"genVisitor\": ").append(options.genVisitor())
                .append(", \"genUpdate\": ").append(options.genUpdate())
                .append(", \"genBuilder\": ").append(options.genBuilder())
                .append(", \"genMeta\": ").append(options.genMeta())
                .append(", \"genJson\": ").append(options.genJson())
                .append(", \"genMongo\": ").append(options.genMongo())
                .append(", \"genAnnotations\": ").append(options.genAnnotations())
                .append(", \"genSql\": ").append(options.genSql())
                .append(", \"inspectChange\": ").append(options.inspectChange())
                .append(", \"mongoSkipNull\": ").append(options.mongoSkipNull())
                .append(", \"mongoUseFieldName\": ").append(options.mongoUseFieldName())
                .append(", \"columnMetaClass\": ").append(quote(options.columnMetaClass()))
                .append(" },\n");
        out.append("  \"supertypes\": ");
        appendArray(out, entity.supertypes());
        out.append(",\n");
        out.append("  \"inputs\": ");
        List<String> inputs = new ArrayList<>();
        inputs.add(entity.fqn());
        inputs.addAll(entity.supertypes());
        appendArray(out, inputs);
        out.append(",\n");
        out.append("  \"properties\": [");
        List<PropertyModel> ordered = new ArrayList<>(entity.properties());
        ordered.sort(Comparator.comparingInt(PropertyModel::ordinal));
        for (int i = 0; i < ordered.size(); i++) {
            PropertyModel property = ordered.get(i);
            out.append(i == 0 ? "\n" : ",\n");
            out.append("    { \"name\": ").append(quote(property.name()))
                    .append(", \"ordinal\": ").append(property.ordinal())
                    .append(", \"column\": ").append(quote(property.columnName()))
                    .append(", \"type\": ").append(quote(property.typeText()))
                    .append(", \"getter\": ").append(quote(property.getterName()))
                    .append(", \"transient\": ").append(property.transient_())
                    .append(", \"keepRest\": ").append(property.keepRest())
                    .append(", \"primary\": ").append(property.primary())
                    .append(", \"required\": ").append(property.required())
                    .append(", \"jsonIgnore\": ").append(property.jsonIgnore())
                    .append(", \"sql\": ").append(quote(property.sql()))
                    .append(", \"customType\": ").append(quote(property.customType()))
                    .append(", \"customTypeKey\": ").append(quote(property.customTypeKey()))
                    .append(", \"initial\": ").append(quote(property.initial()))
                    .append(", \"declaredIn\": ").append(quote(
                            property.sourcePath().isEmpty() ? entity.sourcePath() : property.sourcePath()))
                    .append(", \"location\": ");
            appendMemberLocation(out, sourceRoot,
                    property.sourcePath().isEmpty() ? entity.sourcePath() : property.sourcePath(),
                    property.getterName(), texts);
            out.append(", \"annotations\": [");
            for (int j = 0; j < property.annotations().size(); j++) {
                if (j > 0) {
                    out.append(", ");
                }
                AnnotationModel annotation = property.annotations().get(j);
                out.append("{ \"name\": ").append(quote(annotation.name()))
                        .append(", \"arguments\": [");
                for (int k = 0; k < annotation.arguments().size(); k++) {
                    if (k > 0) {
                        out.append(", ");
                    }
                    out.append(quote(annotation.arguments().get(k)));
                }
                out.append("] }");
            }
            out.append("] }");
        }
        if (!ordered.isEmpty()) {
            out.append('\n').append("  ");
        }
        out.append("],\n");
        out.append("  \"skippedAccessors\": [");
        for (int i = 0; i < entity.skipped().size(); i++) {
            PropertyModel skipped = entity.skipped().get(i);
            out.append(i == 0 ? "\n" : ",\n");
            out.append("    { \"name\": ").append(quote(skipped.name()))
                    .append(", \"type\": ").append(quote(skipped.typeText()))
                    .append(", \"getter\": ").append(quote(skipped.getterName()))
                    .append(" }");
        }
        if (!entity.skipped().isEmpty()) {
            out.append('\n').append("  ");
        }
        out.append("],\n");
        out.append("  \"artifacts\": [");
        List<String> artifacts = artifactNames(entity, options);
        for (int i = 0; i < artifacts.size(); i++) {
            String name = artifacts.get(i);
            out.append(i == 0 ? "\n" : ",\n");
            out.append("    { \"name\": ").append(quote(name))
                    .append(", \"kind\": \"").append(name.endsWith("Visitor") ? "interface" : "class")
                    .append("\", \"file\": ")
                    .append(quote(artifactFile(entity, name, javaOut)))
                    .append(", \"generated\": true }");
        }
        if (!artifacts.isEmpty()) {
            out.append('\n').append("  ");
        }
        out.append("]\n");
        out.append("}\n");
        return out.toString();
    }

    /** The stable manifest text. */
    public static String renderManifest(List<EntityModel> entities,
                                        Map<String, GenerationOptions> optionsByFqn,
                                        Path javaOut) {
        StringBuilder out = new StringBuilder();
        out.append("{\n");
        out.append("  \"format\": 1,\n");
        out.append("  \"entities\": [");
        for (int i = 0; i < entities.size(); i++) {
            EntityModel entity = entities.get(i);
            out.append(i == 0 ? "\n" : ",\n");
            out.append("    { \"fqn\": ").append(quote(entity.fqn()))
                    .append(", \"metadata\": ").append(quote(metadataPath(entity.fqn())))
                    .append(", \"source\": ").append(quote(entity.sourcePath()))
                    .append(", \"artifacts\": [");
            List<String> artifacts = artifactNames(entity,
                    optionsByFqn.getOrDefault(entity.fqn(), GenerationOptions.DEFAULTS));
            for (int j = 0; j < artifacts.size(); j++) {
                if (j > 0) {
                    out.append(", ");
                }
                out.append(quote(artifacts.get(j)));
            }
            out.append("] }");
        }
        if (!entities.isEmpty()) {
            out.append('\n').append("  ");
        }
        out.append("]\n");
        out.append("}\n");
        return out.toString();
    }

    /**
     * The entity type's location: the declaration's name line from javac's line map, matched by the
     * entity's FQN — name, enclosing chain and package — and the name's column on that line.
     */
    private static void appendTypeLocation(StringBuilder out, Path sourceRoot, String sourcePath,
                                           String typeName, String entityFqn, String entityPackage,
                                           Map<Path, String> texts) throws IOException {
        String text = sourceText(sourceRoot, sourcePath, texts);
        if (text == null) {
            out.append("null");
            return;
        }
        int line = -1;
        for (JavaSyntaxCheck.TypePosition position : JavaSyntaxCheck.typeNameLines(text)) {
            if (position.simpleName().equals(typeName) && matchesFqn(position, entityPackage, entityFqn)) {
                line = position.nameLine();
                break;
            }
        }
        appendFound(out, sourcePath, text, line, typeName);
    }

    /** The accessor's location: the declaration's name line from javac's line map, same rule. */
    private static void appendMemberLocation(StringBuilder out, Path sourceRoot, String sourcePath,
                                             String getterName, Map<Path, String> texts)
            throws IOException {
        String text = sourceText(sourceRoot, sourcePath, texts);
        if (text == null) {
            out.append("null");
            return;
        }
        int line = -1;
        for (JavaSyntaxCheck.MethodPosition position : JavaSyntaxCheck.inspect(text).methods()) {
            if (position.simpleName().equals(getterName) && position.parameterCount() == 0) {
                line = position.nameLine();
                break;
            }
        }
        appendFound(out, sourcePath, text, line, getterName);
    }

    /** The javac type entry composes the entity's FQN from its package and the enclosing chain. */
    private static boolean matchesFqn(JavaSyntaxCheck.TypePosition position, String entityPackage,
                                      String entityFqn) {
        StringBuilder fqn = new StringBuilder();
        if (!entityPackage.isEmpty()) {
            fqn.append(entityPackage).append('.');
        }
        for (String enclosing : position.enclosingNames()) {
            fqn.append(enclosing).append('.');
        }
        fqn.append(position.simpleName());
        return fqn.toString().equals(entityFqn);
    }

    /** The declaring file's text, read at most once per pass (the text search re-read it per member). */
    private static String sourceText(Path sourceRoot, String sourcePath, Map<Path, String> texts)
            throws IOException {
        Path source = sourceRoot.resolve(sourcePath);
        if (!Files.isRegularFile(source)) {
            return null;
        }
        String text = texts.get(source);
        if (text == null) {
            text = Files.readString(source, StandardCharsets.UTF_8);
            texts.put(source, text);
        }
        return text;
    }

    /**
     * The located line with the member's name column on it, or {@code null} when no honest position
     * exists: a line javac does not give, or a name's own line that does not carry the name, which
     * contradicts the position. DEC-028 verifies every recorded line against the text, so the
     * honest answer is none rather than a guess (F4).
     */
    private static void appendFound(StringBuilder out, String sourcePath, String text, int line,
                                    String member) {
        if (line < 1) {
            out.append("null");
            return;
        }
        String[] lines = text.split("\n", -1);
        if (line > lines.length) {
            out.append("null");
            return;
        }
        int column = nameColumn(lines[line - 1], member);
        if (column < 0) {
            out.append("null");
            return;
        }
        out.append("{ \"file\": ").append(quote(sourcePath))
                .append(", \"line\": ").append(line)
                .append(", \"column\": ").append(column).append(" }");
    }

    /** The 1-based column of the member's name as a whole token on the line, or -1. */
    private static int nameColumn(String line, String member) {
        int from = 0;
        int at;
        while ((at = line.indexOf(member, from)) >= 0) {
            int end = at + member.length();
            boolean wholeToken = (at == 0 || !Character.isJavaIdentifierPart(line.charAt(at - 1)))
                    && (end >= line.length() || !Character.isJavaIdentifierPart(line.charAt(end)));
            if (wholeToken) {
                return at + 1;
            }
            from = at + 1;
        }
        return -1;
    }

    /** The artifacts this pass emitted for one entity, in a stable order. */
    private static List<String> artifactNames(EntityModel entity, GenerationOptions options) {
        List<String> names = new ArrayList<>();
        if (options.genVisitor()) {
            names.add(entity.visitorName());
        }
        names.add(entity.simpleName() + "Immutable");
        if (options.genBuilder()) {
            names.add(entity.simpleName() + "Builder");
            names.add(entity.simpleName() + "Update");
        } else if (options.emitsUpdate()) {
            names.add(entity.simpleName() + "Update");
        }
        if (options.genMeta()) {
            names.add(entity.simpleName() + "Meta");
        }
        return names;
    }

    public static Path fileFor(Path metadataDir, String fqn) {
        return metadataDir.resolve(fqn.replace('.', '/') + ".metadata.json");
    }

    private static String metadataPath(String fqn) {
        return fqn.replace('.', '/') + ".metadata.json";
    }

    private static String artifactFile(EntityModel entity, String artifactName, Path javaOut) {
        Path target = javaOut
                .resolve(entity.packageName().replace('.', '/'))
                .resolve(artifactName + ".java");
        return javaOut.relativize(target).toString().replace('\\', '/');
    }

    private static void appendArray(StringBuilder out, List<String> values) {
        out.append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(quote(values.get(i)));
        }
        out.append(']');
    }

    private static String quote(String value) {
        return "\"" + MetadataJson.escape(value) + "\"";
    }
}
