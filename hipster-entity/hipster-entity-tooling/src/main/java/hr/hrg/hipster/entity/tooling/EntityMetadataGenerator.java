package hr.hrg.hipster.entity.tooling;

import org.openrewrite.java.tree.J;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import hr.hrg.jcodebuddy.engine.index.ClassIndex;
import hr.hrg.jcodebuddy.engine.index.ClassRecord;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.engine.index.FileMetadata;
import hr.hrg.jcodebuddy.engine.index.MemberRecord;
import hr.hrg.jcodebuddy.engine.index.MetadataCache;
import hr.hrg.jcodebuddy.engine.index.TypeAnnotation;
import hr.hrg.jcodebuddy.engine.index.TypeFacts;
import hr.hrg.jcodebuddy.engine.index.TypeRelation;
import hr.hrg.jcodebuddy.generator.SourceLister;
import hr.hrg.hipster.entity.tooling.meta.EntityFieldMeta;
import hr.hrg.hipster.entity.tooling.meta.EntityMeta;
import hr.hrg.hipster.entity.tooling.meta.FieldConstraint;
import hr.hrg.hipster.entity.tooling.meta.InterfaceInfo;
import hr.hrg.hipster.entity.tooling.meta.Property;
import hr.hrg.hipster.entity.tooling.meta.TrackableType;
import hr.hrg.hipster.entity.api.GenLevel;
import hr.hrg.hipster.entity.api.meta.TypeDescriptor;
import hr.hrg.hipster.entity.tooling.meta.ViewAttributes;
import hr.hrg.hipster.entity.tooling.meta.ViewMeta;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import hr.hrg.jcodebuddy.engine.JcodebuddyDirectory;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;

public class EntityMetadataGenerator {
    /**
     * The shared JSON reader.
     *
     * <p>Public because the class index parses its own table with the same reader ({@link ClassIndex} lives
     * in its own package): two spellings of "how JSON is read" is how the table and the documents would
     * drift apart on the first value that needs unescaping.</p>
     */
    public static final ObjectMapper OBJECT_MAPPER = hr.hrg.jcodebuddy.engine.MetadataJson.mapper();

    // ── identity, and the flag surface a runner depends on ───────────────────

    /** The generator's stable name, used by the identity banner, {@code --version} and the run record. */
    public static final String GENERATOR_NAME = "hipster-entity-generator";

    /**
     * The output directory that must never receive generated {@code .java} (DEC-026, {@code AGENTS.md}
     * § 2): a {@code .jcodebuddy/} directory is a module's <em>metadata</em> root — entity JSON for
     * tooling consumers, indexes, caches — and the main output, generated source, belongs in the
     * normal source tree.
     */
    public static final String JCODEBUDDY_DIR = hr.hrg.jcodebuddy.engine.JcodebuddyDirectory.DIR;

    /** Every CLI flag this build understands; {@code --version} prints it. */
    public static final List<String> SUPPORTED_FLAGS = List.of(
            "<source-root>", "<output-dir>", "--packages", "--java-out", "--validate", "--mapper", "--merge",
            "--adapters", "--patch-appliers", "--dto-projections", "--run-record", "--force",
            "--incremental", "--full", "--check", "--watch", "--version");

    /**
     * The flags every documented invocation of this generator passes.
     *
     * <p>JCodeBuddy is a side-car: nothing here is bound to a build lifecycle. These are the flags
     * the module POM's explicit {@code exec:java} goals and {@code scripts/gen.cmd} pass, and they
     * are also the flags a caller reads out of that POM to learn the invocation contract.
     * {@link GeneratorPreflight} asserts this list against the tooling actually on the classpath,
     * so an <em>older</em> tooling — which silently ignores the flags it does not know, turning
     * them into positional arguments and writing generated Java into positional 2, the metadata
     * directory — fails loudly instead of mis-generating.</p>
     */
    public static final List<String> EXECUTION_FLAGS = List.of(
            "--java-out", "--packages", "--validate", "--run-record");

    /** Whether this build understands {@code flag} — the preflight's whole assertion. */
    public static boolean supportsFlag(String flag) {
        return SUPPORTED_FLAGS.contains(flag);
    }

    /**
     * Where the running generator's classes came from: a jar path, or a module's
     * {@code target/classes}.
     *
     * <p>This is the fact that identifies the wrong tooling. A pass that reports
     * {@code from .../.m2/repository/...} is running an installed revision, which is not necessarily
     * the revision in the working tree; {@code from .../hipster-entity/hipster-entity-tooling/target/classes} is the
     * reactor's own output.</p>
     */
    public static String generatorClasspath() {
        try {
            java.security.CodeSource source =
                    EntityMetadataGenerator.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                return source.getLocation().toString();
            }
        } catch (RuntimeException unreadable) {
            // A security manager or a stripped class loader: report "unknown" rather than fail a pass
            // over a diagnostic.
        }
        return "unknown";
    }

    /**
     * The tooling revision: the jar manifest's {@code Implementation-Version}, or the timestamp of the
     * class file when there is no manifest.
     *
     * <p>The fallback matters because the reactor's own output is a {@code target/classes}
     * <em>directory</em>, which has no manifest at all — and "which revision is this?" is exactly the
     * question a mis-generated tree raises. A timestamp is enough to spot a directory left over from
     * an earlier build.</p>
     */
    public static String generatorVersion() {
        Package module = EntityMetadataGenerator.class.getPackage();
        String version = module == null ? null : module.getImplementationVersion();
        if (version != null && !version.isBlank()) {
            return version;
        }
        return "unversioned classes dated " + generatorClassTimestamp();
    }

    /**
     * The class file's last-modified time as an ISO instant, or the artifact's when the classes came
     * from a jar, or {@code "unknown"}.
     */
    private static String generatorClassTimestamp() {
        try {
            java.net.URL own = EntityMetadataGenerator.class
                    .getResource("EntityMetadataGenerator.class");
            if (own != null && "file".equals(own.getProtocol())) {
                return Files.getLastModifiedTime(Path.of(own.toURI())).toInstant().toString();
            }
        } catch (Exception unreadable) {
            // A jar entry, or a loader that will not resolve the resource: fall through.
        }
        try {
            java.security.CodeSource source =
                    EntityMetadataGenerator.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                Path artifact = Path.of(source.getLocation().toURI());
                if (Files.isRegularFile(artifact)) {
                    return Files.getLastModifiedTime(artifact).toInstant().toString();
                }
            }
        } catch (Exception unreadable) {
            // Nothing resolvable to a timestamp: "unknown" is the honest answer, and the classpath
            // still names the artifact.
        }
        return "unknown";
    }

    /** The one-line identity banner: name, version, and where the classes came from. */
    public static String generatorIdentity() {
        return GENERATOR_NAME + " " + generatorVersion() + " from " + generatorClasspath();
    }

    /**
     * Refuses to write generated {@code .java} under a {@link #JCODEBUDDY_DIR} directory.
     *
     * <p>Called before the first write of every pass, so every entry point is covered — the CLI, the
     * module POM's explicit {@code exec:java} goals, {@code scripts/gen.cmd}, and
     * {@code EntityRegenerationWatcher}. The rule it enforces is the layout rule, not a preference:
     * {@code .jcodebuddy/} holds the module's auxiliary metadata, and generated source is ordinary
     * committed Java that belongs next to the view it came from.</p>
     *
     * <p>In practice this fires when the invocation has no {@code --java-out} and no other place to
     * put source, so positional 2 — the metadata directory — is all that is left. The message says
     * both things, because which one it is decides the fix.</p>
     */
    static void rejectJavaOutputUnderJcodebuddy(Path javaOutputRoot) throws IOException {
        if (javaOutputRoot == null) {
            return;
        }
        for (Path part : javaOutputRoot.toAbsolutePath().normalize()) {
            if (JCODEBUDDY_DIR.equals(part.toString())) {
                throw new IOException("refusing to write generated .java into " + javaOutputRoot
                        + ": a " + JCODEBUDDY_DIR + "/ directory is a module's metadata root and never"
                        + " holds generated source (DEC-026, AGENTS.md section 2). Pass --java-out with"
                        + " the source root, as `scripts\\gen.cmd` and the module POM's exec:java goal"
                        + " both do. If --java-out was passed and still lost, the tooling on the"
                        + " classpath is older than the invocation: it does not know the flag and writes"
                        + " generated Java into positional 2. Rebuild it with"
                        + " `scripts\\mvn-jdk25.cmd -o -pl hipster-entity-tooling -am compile`, or let"
                        + " `scripts\\gen.cmd` compile and export the classpath for you.");
            }
        }
    }

    /**
     * Reads a marker document written before the class index existed.
     *
     * <p>Kept as its own entry point because it is what a Java consumer that has a document but no index
     * can call: the references stay <strong>unresolved</strong> — the model's path fields are
     * {@code null} — rather than the reader inventing a path it cannot know.
     * {@link #fromJson(String, Map)} resolves them when the caller has the table.</p>
     */
    public static EntityMeta fromJson(String json) throws java.io.IOException {
        return fromJson(json, null);
    }

    /**
     * Reads a marker document (DEC-029).
     *
     * <p><strong>Paths in the model, FQNs in the JSON</strong>: that is the single conversion point, and
     * the reason {@code Property.sourcePath} and friends keep their meaning for every existing Java
     * caller and test. A type is named in the document by its fully qualified name, which resolves
     * through the module's class index — so a caller that wants paths passes {@code classIndex} (the
     * {@code classes} object of {@code .jcodebuddy/index/classes.json}, which the document's
     * {@code classIndex} pointer locates, or the raw {@code FQN → path} map). Without it the references
     * are left unresolved rather than guessed.</p>
     *
     * <p><strong>Legacy documents still parse.</strong> {@code markerSourcePath}/{@code sourcePath}
     * (plain relative paths) are accepted wherever the FQN keys are absent, so a document written before
     * this change reads exactly as it did; and a document written while {@code files.json} existed
     * carries the DEC-028 readable ids and {@code fileIndex}, which the caller can pass as a second map
     * ({@link #fromJson(String, Map, Map)}). A document never carries two spellings of the same fact, so
     * there is no precedence rule to remember — the FQN key is read when it is there, the id or path key
     * otherwise.</p>
     */
    public static EntityMeta fromJson(String json, Map<String, String> fqnToPath) throws java.io.IOException {
        return fromJson(json, fqnToPath, Map.of());
    }

    /**
     * {@link #fromJson(String, Map)} that also resolves the DEC-028 readable ids of a legacy document.
     *
     * @param fqnToPath        FQN → module-relative path, from the class index
     * @param legacyIdToPath   readable id → module-relative path, from a DEC-028 {@code files.json}
     */
    public static EntityMeta fromJson(String json, Map<String, String> fqnToPath,
                                      Map<String, String> legacyIdToPath) throws java.io.IOException {
        JsonNode root = OBJECT_MAPPER.readTree(json);

        String entityName = root.path("entityName").asText();
        String packageName = root.path("package").asText();
        String markerInterface = root.path("markerInterface").asText();
        String idType = root.path("idType").asText();
        String markerSourcePath = sourcePath(root, "markerFile", fqnToPath, legacyIdToPath, "markerSourcePath");
        int markerLine = root.path("markerLine").asInt(-1);

        List<ViewMeta> views = new ArrayList<>();
        for (JsonNode viewNode : root.path("views")) {
            String viewName = viewNode.path("name").asText();
            List<String> extendsTypes = new ArrayList<>();
            for (JsonNode ext : viewNode.path("extends")) {
                extendsTypes.add(ext.asText());
            }
            GenLevel gen = parseGenLevel(viewNode.path("gen").asText(null));
            String discriminatorField = viewNode.path("discriminatorField").asText("");
            List<String> addons = new ArrayList<>();
            for (JsonNode addon : viewNode.path("addons")) {
                addons.add(addon.asText());
            }
            // The projection marker rides the metadata JSON so a consumer reading only the metadata (a
            // report, a second generator) can tell a DTO view from a materialization target without
            // re-parsing the source. Absent means false, exactly as it does in the annotation.
            boolean dto = viewNode.path("dto").asBoolean(false);
            int viewLineNumber = viewNode.path("lineNumber").asInt(-1);

            List<Property> properties = new ArrayList<>();
            for (JsonNode propNode : viewNode.path("properties")) {
                String name = propNode.path("name").asText();
                String type = parseTypeText(propNode.path("type"));
                String fieldKind = propNode.has("fieldKind") ? propNode.path("fieldKind").asText(null) : null;
                String column = propNode.has("column") ? propNode.path("column").asText(null) : null;
                String relation = propNode.has("relation") ? propNode.path("relation").asText(null) : null;
                String expression = propNode.has("expression") ? propNode.path("expression").asText(null) : null;
                int lineNumber = propNode.path("lineNumber").asInt(-1);
                // § 12.3/7.9: the constraints ride the metadata JSON so a regeneration pass reproduces
                // them, and so a consumer can see what the generated artifacts were annotated with.
                List<FieldConstraint> constraints = new ArrayList<>();
                for (JsonNode constraintNode : propNode.path("constraints")) {
                    constraints.add(new FieldConstraint(
                            constraintNode.path("annotation").asText(),
                            constraintNode.path("arguments").asText("")));
                }
                // § 8.2/3.6: the resolved type imports ride the JSON too, so a consumer reading the
                // metadata can reproduce a generated declaration without re-parsing the view source.
                List<String> typeImports = new ArrayList<>();
                for (JsonNode importNode : propNode.path("typeImports")) {
                    typeImports.add(importNode.asText());
                }
                properties.add(new Property(name, type, fieldKind, column, relation, expression,
                        lineNumber, constraints, typeImports,
                        sourcePath(propNode, "file", fqnToPath, legacyIdToPath, "sourcePath")));
            }

            List<hr.hrg.hipster.entity.tooling.meta.ArtifactMeta> artifacts = new ArrayList<>();
            for (JsonNode artifactNode : viewNode.path("artifacts")) {
                artifacts.add(new hr.hrg.hipster.entity.tooling.meta.ArtifactMeta(
                        artifactNode.path("id").asInt(-1),
                        artifactNode.path("name").asText(),
                        artifactNode.path("kind").asText(),
                        sourcePath(artifactNode, "file", fqnToPath, legacyIdToPath, null),
                        artifactNode.path("line").asInt(-1),
                        artifactNode.path("generated").asBoolean(false),
                        artifactNode.path("own").asBoolean(true),
                        artifactNode.has("header") ? artifactNode.path("header").asText(null) : null));
            }

            List<hr.hrg.hipster.entity.tooling.meta.ViewFieldMeta> fields = new ArrayList<>();
            for (JsonNode fieldNode : viewNode.path("fields")) {
                Map<Integer, Map<String, Integer>> at = new LinkedHashMap<>();
                for (Iterator<Map.Entry<String, JsonNode>> it = fieldNode.path("at").propertyStream().iterator(); it.hasNext(); ) {
                    Map.Entry<String, JsonNode> artifactEntry = it.next();
                    Map<String, Integer> roles = new LinkedHashMap<>();
                    for (Iterator<Map.Entry<String, JsonNode>> rolesIt = artifactEntry.getValue().propertyStream().iterator(); rolesIt.hasNext(); ) {
                        Map.Entry<String, JsonNode> role = rolesIt.next();
                        roles.put(role.getKey(), role.getValue().asInt(-1));
                    }
                    try {
                        at.put(Integer.valueOf(artifactEntry.getKey()), roles);
                    } catch (NumberFormatException notAnArtifactId) {
                        // An `at` key that is not an artifact id cannot be resolved against anything;
                        // dropping it is honest, and keeping it would make the map's contract a guess.
                    }
                }
                fields.add(new hr.hrg.hipster.entity.tooling.meta.ViewFieldMeta(
                        fieldNode.path("name").asText(),
                        fieldNode.path("ordinal").asInt(-1),
                        parseTypeText(fieldNode.path("type")),
                        fieldNode.has("fieldKind") ? fieldNode.path("fieldKind").asText(null) : null,
                        fieldNode.has("column") ? fieldNode.path("column").asText(null) : null,
                        fieldNode.has("relation") ? fieldNode.path("relation").asText(null) : null,
                        fieldNode.has("expression") ? fieldNode.path("expression").asText(null) : null,
                        at));
            }

            views.add(new ViewMeta(viewName, extendsTypes, gen, discriminatorField, addons, dto, properties,
                    viewLineNumber, sourcePath(viewNode, "file", fqnToPath, legacyIdToPath, "sourcePath"),
                    artifacts, fields));
        }

        List<EntityFieldMeta> allFields = new ArrayList<>();
        for (JsonNode fieldNode : root.path("allFields")) {
            String name = fieldNode.path("name").asText();
            String type = parseTypeText(fieldNode.path("type"));
            String fieldKind = fieldNode.path("fieldKind").asText(null);
            String column = fieldNode.path("column").asText(null);
            String relation = fieldNode.path("relation").asText(null);
            String expression = fieldNode.path("expression").asText(null);
            int lineNumber = fieldNode.path("lineNumber").asInt(-1);

            List<String> fieldViews = new ArrayList<>();
            for (JsonNode v : fieldNode.path("views")) {
                fieldViews.add(v.asText());
            }

            Map<String,String> typeByView = new LinkedHashMap<>();
            for (Iterator<Map.Entry<String, JsonNode>> it = fieldNode.path("typeByView").propertyStream().iterator(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> entry = it.next();
                typeByView.put(entry.getKey(), parseTypeText(entry.getValue()));
            }

            allFields.add(new EntityFieldMeta(name, type, fieldKind, column, relation, expression, lineNumber, fieldViews, typeByView,
                    sourcePath(fieldNode, "file", fqnToPath, legacyIdToPath, "sourcePath")));
        }

        return new EntityMeta(entityName, packageName, markerInterface, idType, views, allFields,
                markerSourcePath, markerLine);
    }

    /**
     * The path a node's file key names (DEC-029).
     *
     * <p>Three spellings are accepted, because they are three revisions of one fact and a reader that
     * answered differently at two call sites would resolve one file and not another:</p>
     * <ol>
     *   <li>{@code file}/{@code markerFile} — a fully qualified type name, resolved through the class
     *       index (the current spelling);</li>
     *   <li>the same key — the DEC-028 readable id, resolved through a {@code files.json} table, for a
     *       document written while that table existed;</li>
     *   <li>{@code sourcePath}/{@code markerSourcePath} — a plain module-relative path, as documents
     *       carried before any index existed.</li>
     * </ol>
     *
     * <p>A key that is present but unresolvable yields {@code null} rather than the key: rendering an
     * FQN as if it were a path is the failure {@code html_index_missing} exists to prevent.</p>
     */
    private static String sourcePath(JsonNode node, String key, Map<String, String> fqnToPath,
                                     Map<String, String> legacyIdToPath, String legacyPathKey) {
        if (node.hasNonNull(key)) {
            String value = node.path(key).asText(null);
            if (value == null || value.isBlank()) {
                return null;
            }
            if (fqnToPath != null && fqnToPath.containsKey(value)) {
                return fqnToPath.get(value);
            }
            if (legacyIdToPath != null && legacyIdToPath.containsKey(value)) {
                return legacyIdToPath.get(value);
            }
            return null;
        }
        return legacyPathKey == null ? null : node.path(legacyPathKey).asText(null);
    }

    private static String parseTypeText(JsonNode typeNode) {
        if (typeNode.isTextual()) {
            return typeNode.asText();
        }
        if (typeNode.isObject()) {
            return typeNode.path("type").asText();
        }
        return null;
    }

    // metadata classes are now top-level in same package (Property, ViewMeta, EntityMeta, EntityFieldMeta)

    private static TypeDescriptor parseTypeDescriptor(String rawType) {
        String type = rawType.trim();
        boolean array = false;
        while (type.endsWith("[]")) {
            array = true;
            type = type.substring(0, type.length() - 2).trim();
        }

        int genericStart = type.indexOf('<');
        if (genericStart < 0) {
            boolean primitive = isPrimitiveType(type) || isBoxedPrimitiveType(type);
            String typeName;
            if (primitive) {
                typeName = boxedPrimitiveClass(type);
                if (typeName == null) {
                    typeName = classLiteral(type);
                }
            } else {
                typeName = classLiteral(type);
            }
            return new TypeDescriptor(typeName, List.of(), array, primitive, List.of());
        }

        String raw = type.substring(0, genericStart).trim();
        String inner = type.substring(genericStart + 1, type.lastIndexOf('>'));
        String[] generics = splitGenerics(inner);
        List<TypeDescriptor> args = new ArrayList<>();

        for (String g : generics) {
            args.add(parseTypeDescriptor(g));
        }

        return new TypeDescriptor(classLiteral(raw), args, array, false, List.of());
    }

    private static void appendJsonType(StringBuilder sb, TypeDescriptor td, boolean trailingComma, int indent) {
        String indentStr = " ".repeat(indent);
        if (!td.isParameterized() && !td.array()) {
            if (td.primitive()) {
                sb.append(indentStr).append("{\n");
                sb.append(indentStr).append("  \"type\": \"").append(td.typeName()).append("\",").append("\n");
                sb.append(indentStr).append("  \"unboxed\": \"").append(unboxedPrimitiveType(td.typeName())).append("\",").append("\n");
                sb.append(indentStr).append("  \"primitive\": true\n");
                sb.append(indentStr).append("}");
                if (trailingComma) sb.append(",");
                sb.append("\n");
                return;
            }
            sb.append(indentStr).append("\"").append(td.typeName()).append("\"");
            if (trailingComma) sb.append(",");
            sb.append("\n");
            return;
        }

        sb.append(indentStr).append("{\n");
        sb.append(indentStr).append("  \"type\": \"").append(td.typeName()).append("\",").append("\n");
        if (td.array()) {
            sb.append(indentStr).append("  \"array\": true,").append("\n");
        }
        if (td.isParameterized()) {
            sb.append(indentStr).append("  \"genericArguments\": [\n");
            for (int i = 0; i < td.typeArguments().size(); i++) {
                appendJsonType(sb, td.typeArguments().get(i), i < td.typeArguments().size() - 1, indent + 4);
            }
            sb.append(indentStr).append("  ]\n");
        }
        sb.append(indentStr).append("}");
        if (trailingComma) sb.append(",");
        sb.append("\n");
    }

    /**
     * Package filter for <strong>generation</strong> (plan.dsflash § 4.3/X3, § 4.7/DR-1).
     *
     * <p>Crucially this filters generation, <em>not</em> indexing: every source file under the
     * source root is still parsed into {@code interfaceMap}, so cross-package supertypes and addons
     * stay resolvable. Only view discovery and output are restricted, which is what keeps the
     * example's documentation-sample packages and its {@code example/} package untouched.</p>
     *
     * <p>Empty means "generate everything", which is the historical behaviour.</p>
     */
    private static java.util.Set<String> generationPackages = java.util.Set.of();

    /** Sets the generation package filter; an empty or null set disables the filter. */
    public static void setGenerationPackages(java.util.Collection<String> packages) {
        generationPackages = packages == null || packages.isEmpty()
                ? java.util.Set.of()
                : java.util.Set.copyOf(packages);
    }

    /** Whether a view declared in {@code packageName} is a generation target. */
    private static boolean isGenerationTarget(String packageName) {
        return generationPackages.isEmpty() || generationPackages.contains(packageName);
    }

    /**
     * Whether SQL generation (the positional {@code <View>RowAdapter} / {@code <View>Binder} pair) is
     * enabled for this pass.
     *
     * <p><strong>Status: draft / exploration, and strictly opt-in.</strong> SQL materialization is not
     * a supported generator: it emits only when a project asks for it with {@code --adapters}, it is
     * off in the default pass (this field's initial value), and the example project deliberately does
     * not enable it. Whatever SQL support comes later must keep that shape — an explicit request, never
     * a default — so a project never receives generated SQL classes it did not choose. The opt-in rule
     * is pinned by {@code ViewAdapterGeneratorTest#sqlGenerationIsOptInAndOffByDefault}.</p>
     */
    private static boolean generateAdapters = false;

    /**
     * Whether to emit {@code <View>PatchApplier} — the inverse of the deep change serializer (DEC-048 § 2).
     *
     * <p><strong>Off by default, and for a module-boundary reason</strong> rather than maturity: the document is JSON,
     * so the emitted class imports {@code tools.jackson.databind.JsonNode}, and generating it for every project would
     * put a Jackson dependency into code the project never asked for. Enabled with {@code --patch-appliers}.</p>
     */
    private static boolean generatePatchAppliers = false;

    /**
     * Whether to emit {@code <View>Json} — the direct JSON writer for a read projection (DEC-003/DEC-007).
     *
     * <p><strong>Two conditions, and neither alone emits anything</strong>: the pass must carry
     * {@code --dto-projections} <em>and</em> the view must carry the marker
     * ({@code @View(dto = true)}). The flag is what makes the feature opt-in — the emitted class
     * imports Jackson, and generating it for every project would put that dependency into code the
     * project never asked for, which is the same module-boundary reason
     * {@link #generatePatchAppliers} is opt-in. The marker is what keeps one project's pass from
     * writing a writer for every view in it: the projection is a <em>chosen</em> read contract, not a
     * by-product of being a view.</p>
     */
    private static boolean generateDtoProjections = false;

    /**
     * Enables or disables generated JDBC adapters ({@code --adapters}).
     *
     * <p>The flag exists so tests and a manual run can exercise the draft; production projects are
     * expected to leave it alone until SQL support is settled.</p>
     */
    public static void setGenerateAdapters(boolean enabled) {
        generateAdapters = enabled;
    }

    /** Enables or disables generated deep-change patch appliers ({@code --patch-appliers}). */
    public static void setGeneratePatchAppliers(boolean enabled) {
        generatePatchAppliers = enabled;
    }

    /** Enables or disables generated read-projection JSON writers ({@code --dto-projections}). */
    public static void setGenerateDtoProjections(boolean enabled) {
        generateDtoProjections = enabled;
    }

    /** Whether this pass emits patch appliers ({@code --patch-appliers}). */
    public static boolean isGeneratePatchAppliers() {
        return generatePatchAppliers;
    }

    /** Whether SQL generation is currently opted in (its own flag, never a default). */
    public static boolean isGenerateAdapters() {
        return generateAdapters;
    }

    /** Whether this pass emits read-projection JSON writers ({@code --dto-projections}). */
    public static boolean isGenerateDtoProjections() {
        return generateDtoProjections;
    }

    /**
     * Requested view-to-view mappers (§ 12.2/7.5), as {@code <sourceView>:<targetView>[:<ClassName>]}
     * entries.
     *
     * <p>A mapper is requested rather than derived because there is no way to know which of the
     * n×(n-1) view pairs a project actually wants, and generating all of them would be noise. The flag
     * is repeatable and is the same surface every documented invocation uses (§ 8.8/3.23).</p>
     */
    private static List<String> mapperRequests = new ArrayList<>();

    /** Sets the requested mappers ({@code --mapper}). */
    public static void setMapperRequests(List<String> requests) {
        mapperRequests = requests == null ? new ArrayList<>() : new ArrayList<>(requests);
    }

    /**
     * The requested builder merges ({@code --merge}), each {@code <hostView>:<partnerView>} (plan step 7.3).
     *
     * <p>The same shape as {@link #mapperRequests} and for the same reason: a merge is between two views a developer
     * chose, and generating every pair would be noise. It is repeatable, and a host may name several partners — each
     * one becomes its own {@code merge(ViewN other)} method on that host's builders (both the untracked builder and
     * the tracking proxy, which share {@link ViewMergeGenerator} so they merge the same fields).
     */
    private static List<String> mergeRequests = new ArrayList<>();

    /** Sets the requested builder merges ({@code --merge}). */
    public static void setMergeRequests(List<String> requests) {
        mergeRequests = requests == null ? new ArrayList<>() : new ArrayList<>(requests);
    }

    /**
     * What a merge request needs in order to re-emit a view's builders (plan step 7.3).
     *
     * <p>Recorded per view as the pass emits it, because a merge needs <b>both</b> views and the partner may be
     * resolved later in the same pass. Every field is one the builder emitters were given at that moment, so
     * re-running them here cannot emit anything different from the first emission apart from the merge methods.
     */
    private record MergeModel(String packageName, ViewMeta view, List<Property> properties, boolean nestedRecord,
                              java.util.Map<String, TrackableType> trackableTypes,
                              java.util.Set<String> nonTrackableViewNames, boolean trackingBuilder,
                              Path viewSource) {
    }

    /** The per-view builder inputs of this pass, for {@link #generateRequestedMerges}. */
    private static final java.util.Map<String, MergeModel> mergeModels = new java.util.LinkedHashMap<>();

    /**
     * How the entity-rules validator participates in a generation pass (plan.dsflash § 6.3/1.13).
     *
     * <p>Task 1.13 says <em>"wire the validator into {@code EntityMetadataGenerator.generate(...)}:
     * collect {@code ValidationIssues} and fail (or warn behind a {@code strict} flag) before writing
     * files"</em>. That task was recorded as done while {@link
     * hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator} was in fact instantiated only from
     * tests: nothing in {@code src/main} constructed it, there was no {@code validate} subcommand, and
     * the four rules (plus the enum-order rule) therefore had no way to report anything about a real
     * tree. Running them by hand over the committed example produced <strong>20 issues</strong> that no
     * build had ever shown.</p>
     *
     * <p>The plan left the failure policy as a choice between "fail" and "warn behind a strict flag".
     * The choice made here is the one that makes validation real without making the existing example
     * unbuildable while its advisory rules are reconciled:</p>
     * <ul>
     *   <li>{@link Policy#OFF} — the rules do not run. This is the default for a <em>library</em>
     *       caller that did not ask for validation, and for the generator's own unit tests, so
     *       introducing validation cannot change unrelated fixtures.</li>
     *   <li>{@link Policy#REPORT} — the rules run, every issue is printed once, and generation
     *       continues. This is what the example's invocation uses: it makes the validator's output
     *       part of every pass log, which is how a newly broken rule becomes visible.</li>
     *   <li>{@link Policy#STRICT} — the rules run and a <strong>contract</strong> violation fails the pass
     *       <em>before</em> any file is written, so a violating tree is never half-regenerated. This is the mode an
     *       adopting project gates its build with (the example's own invocation in {@code scripts/gen.js} uses it), and
     *       the mode the {@code validate} subcommand exits non-zero on.</li>
     * </ul>
     *
     * <p><strong>What STRICT does not fail on, decided per rule on 2026-10-08 (plan step 6.3).</strong> Each
     * {@link hr.hrg.hipster.entity.tooling.validation.EntityRule} declares its
     * {@link hr.hrg.hipster.entity.tooling.validation.EntityRule.Nature}: a {@code CONTRACT} rule's violation makes the
     * generated model wrong and can fail a pass, while a {@code CONVENTION} rule's — the view hierarchy naming rule,
     * the Auditable package convention — is <em>always reported and never fatal</em>, in every policy, because the
     * framework must not dictate style and a build that fails on taste is a build people work around. The maintainer's
     * words: enforce *"the core entity contract"*, leave *"the view hierarchy naming rule"* advisory.</p>
     *
     * <p>Validation is deliberately a policy rather than a hard failure: the rules encode naming and
     * package conventions that a project may legitimately not want, and a generator that refused to run
     * because a view is named {@code PersonSummary} rather than {@code PersonSummaryEntity} would be
     * the framework dictating style. {@link Policy#REPORT} gives the diagnostics; {@link Policy#STRICT}
     * is the opt-in gate.</p>
     */
    public enum Policy {
        OFF, REPORT, STRICT
    }

    private static Policy validationPolicy = Policy.OFF;

    private static List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue>
            lastValidationIssues = List.of();

    /** Selects the validation policy; null means {@link Policy#OFF}. */
    public static void setValidationPolicy(Policy policy) {
        validationPolicy = policy == null ? Policy.OFF : policy;
    }

    /** The selected validation policy. */
    public static Policy validationPolicy() {
        return validationPolicy;
    }

    /**
     * The issues the last validation pass found, in file order — the assertion hook for tests and for
     * a caller that wants to inspect rather than print. Empty when validation was off or clean.
     */
    public static List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue>
            lastValidationIssues() {
        return lastValidationIssues;
    }

    /**
     * Runs the entity rules over {@code sourceRoot} according to {@link #validationPolicy}, records the
     * issues, prints them, and fails the pass when the policy is {@link Policy#STRICT}.
     *
     * <p>Called at the <em>start</em> of generation, before the first file is written: a strict failure
     * must not leave a half-regenerated tree behind, and a report is more useful next to the source
     * root it describes than at the end of a long log.</p>
     */
    private static void runValidation(Path sourceRoot) throws IOException {
        lastValidationIssues = List.of();
        if (validationPolicy == Policy.OFF) {
            return;
        }
        List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues =
                new hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator().validate(sourceRoot);
        lastValidationIssues = issues;

        if (issues.isEmpty()) {
            System.out.println("Validation: no issues in " + sourceRoot);
            return;
        }
        System.out.println("Validation: " + issues.size() + " issue(s) in " + sourceRoot
                + " (policy " + validationPolicy + ")");
        for (hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue issue : issues) {
            // One line per issue, `file :: message`, so the report is greppable in a build log and
            // stable enough for the docs' own example to be checked against it. An issue from a
            // CONVENTION rule says so, because a reader who sees it in a STRICT pass needs to know
            // why the pass did not fail (plan step 6.3).
            System.out.println("  validation: " + sourceRoot.relativize(issue.file) + " :: " + issue.message
                    + (issue.nature == hr.hrg.hipster.entity.tooling.validation.EntityRule.Nature.CONVENTION
                            ? " [advisory]" : ""));
        }
        // STRICT fails on a violation but not on a warning: `allowReorder` is an escape hatch a
        // project sets on purpose, and R1.3 says warnings go to stderr without failing, while
        // `--strict` (the CLI's flag) is what promotes them.
        if (validationPolicy == Policy.STRICT && !blockingIssues(issues).isEmpty()) {
            throw new ValidationFailedException(blockingIssues(issues));
        }
    }

    /**
     * The issues that fail a strict pass: a <strong>contract</strong> rule's violations, plus its warnings when the
     * caller asked for them (plan step 6.3).
     *
     * <p>Two filters, two different questions, and keeping them apart is the decision this step records:</p>
     * <ol>
     *   <li><strong>Is this a rule whose violation makes the model wrong?</strong> Only a {@code CONTRACT} rule can
     *       fail a pass. The view hierarchy naming rule and the Auditable package convention are advice a project may
     *       take or leave, and they are <em>always reported and never fatal</em> — a build that fails on taste is a
     *       build people work around.</li>
     *   <li><strong>Is this particular issue one the caller promoted?</strong> Within a contract rule, the R1
     *       {@code allowReorder} escape hatch is a deliberate, visible choice, so it needs {@code --strict} to become
     *       fatal. That is a different question from whether the rule is a contract at all, which is why it is a
     *       second filter rather than a second classification.</li>
     * </ol>
     */
    private static List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue>
            blockingIssues(List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues) {
        return issues.stream()
                .filter(issue -> issue.nature == hr.hrg.hipster.entity.tooling.validation.EntityRule.Nature.CONTRACT)
                .filter(issue -> strictWarnings || !issue.isWarning())
                .toList();
    }

    /**
     * Whether the advisory kinds ({@link
     * hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue#isWarning()}) are
     * promoted to failures. Set by the {@code validate --strict} CLI form and by
     * {@code --validate=STRICT}; R1.3 requires {@code allowReorder} to be visible without failing the
     * build until someone says it should.
     */
    private static boolean strictWarnings = false;

    /**
     * Signal that the entity rules rejected the tree. A named exception rather than a bare
     * {@link IllegalStateException} so a failed pass says which layer refused,
     * and so a caller can catch exactly this and still read {@link #lastValidationIssues()}.
     */
    public static class ValidationFailedException extends IOException {
        private final transient List<
                hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues;

        public ValidationFailedException(List<
                hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues) {
            super("entity validation failed with " + issues.size() + " issue(s); the first is: "
                    + (issues.isEmpty() ? "-" : issues.get(0)));
            this.issues = List.copyOf(issues);
        }

        public List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue>
                issues() {
            return issues;
        }
    }

    public static void main(String[] args) throws IOException {
        // Sub-command dispatch. The generator remains the default so every existing invocation
        // keeps working; `enum-order` is the R1 checker CLI (§ 6.3/1.16), wired next to the
        // generator's entry point rather than into a separate launcher.
        if (args.length > 0 && "enum-order".equals(args[0])) {
            String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
            System.exit(hr.hrg.hipster.entity.tooling.validation.EnumConstantOrderCli.run(rest));
        }
        if (args.length > 0 && "enum-compact".equals(args[0])) {
            // § 12.4/7.13–7.16: the deliberate compaction mode. It is a subcommand and not a flag so it
            // can never be reached by adding an argument to a normal generation run.
            String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
            System.exit(hr.hrg.hipster.entity.tooling.validation.EnumCompactionCli.run(rest));
        }
        if (args.length > 0 && "validate".equals(args[0])) {
            // § 6.3/1.13, as a subcommand: the entity rules as a gate an adopting project can run
            // from a pre-commit hook or a build step. It exits 0 on a clean tree and 1 when any rule
            // reports, so it composes with `&&` the way the other two subcommands do.
            String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
            System.exit(runValidateSubcommand(rest));
        }

        // CLI flags may appear anywhere after the two positional arguments (§ 8.8/3.23), so one
        // flag surface serves every invocation: the module POM's exec:java goals, scripts\gen.cmd,
        // and the watcher.
        // A flag belongs to one invocation, never to the process: a second pass in the same JVM (a
        // test, a watcher run) must not inherit the first pass's mode.
        // Force mode lives on CooperativeCodegen, which the reconciliation reads directly, so it is reset
        // here with the rest: a `--force` pass followed by a normal one in the same JVM must not leave the
        // second one overwriting members the first was allowed to.
        CooperativeCodegen.setForce(false);
        // Plan step 7.3: this pass's view inputs for --merge. Cleared here rather than at the end, so a pass that
        // throws leaves nothing behind for the next one to merge against.
        mergeModels.clear();
        List<String> positional = new ArrayList<>();
        List<String> packages = new ArrayList<>();
        List<String> mappers = new ArrayList<>();
        List<String> merges = new ArrayList<>();
        Path javaOutputOverride = null;
        Path runRecord = null;
        boolean incrementalRequested = false;
        boolean fullRequested = false;
        boolean checkRequested = false;
        boolean watchRequested = false;
        boolean adaptersRequested = false;
        boolean patchAppliersRequested = false;
        boolean dtoProjectionsRequested = false;
        boolean forceRequested = false;
        Policy validationPolicy = Policy.OFF;
        boolean strictWarnings = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--version".equals(arg)) {
                // Identity without side effects: no pass, no write, no exit call (a `--version` that
                // killed the JVM would take the Maven JVM with it under exec:java).
                System.out.println(generatorIdentity());
                System.out.println("flags: " + String.join(" ", SUPPORTED_FLAGS));
                return;
            } else if ("--packages".equals(arg) && i + 1 < args.length) {
                for (String pkg : args[++i].split(",")) {
                    if (!pkg.isBlank()) {
                        packages.add(pkg.trim());
                    }
                }
            } else if (arg.startsWith("--packages=")) {
                for (String pkg : arg.substring("--packages=".length()).split(",")) {
                    if (!pkg.isBlank()) {
                        packages.add(pkg.trim());
                    }
                }
            } else if ("--patch-appliers".equals(arg)) {
                patchAppliersRequested = true;
            } else if ("--adapters".equals(arg)) {
                adaptersRequested = true;
            } else if ("--dto-projections".equals(arg)) {
                dtoProjectionsRequested = true;
            } else if ("--validate".equals(arg)) {
                validationPolicy = Policy.REPORT;
            } else if (arg.startsWith("--validate=")) {
                // `--validate=strict` is the gate form; `--validate=off` exists so a project can pass
                // one flag surface everywhere and still switch the rules off in one profile.
                String mode = arg.substring("--validate=".length()).trim().toUpperCase(java.util.Locale.ROOT);
                try {
                    validationPolicy = Policy.valueOf(mode);
                    strictWarnings = validationPolicy == Policy.STRICT;
                } catch (IllegalArgumentException e) {
                    System.err.println("Unknown --validate mode '" + mode + "'; expected OFF, REPORT or STRICT.");
                    System.exit(1);
                }
            } else if ("--mapper".equals(arg) && i + 1 < args.length) {
                mappers.add(args[++i]);
            } else if (arg.startsWith("--mapper=")) {
                mappers.add(arg.substring("--mapper=".length()));
            } else if ("--merge".equals(arg) && i + 1 < args.length) {
                merges.add(args[++i]);
            } else if (arg.startsWith("--merge=")) {
                merges.add(arg.substring("--merge=".length()));
            } else if ("--run-record".equals(arg) && i + 1 < args.length) {
                // Opt-in, so a library caller and every test are unaffected: a record of what this
                // pass ran with, in the same JSON metadata tree the rest of the tooling reads.
                runRecord = Path.of(args[++i]);
            } else if (arg.startsWith("--run-record=")) {
                runRecord = Path.of(arg.substring("--run-record=".length()));
            } else if ("--java-out".equals(arg) && i + 1 < args.length) {
                // Where generated .java goes, independently of where the metadata JSON goes. The
                // two always differ for this project (§ 8.8/3.23): source is regenerated in place
                // under src/main/java, while the JSON belongs in the module's
                // `.jcodebuddy/metadata/entity` (DEC-026), so a pass never drops generated source
                // into the metadata tree.
                javaOutputOverride = Path.of(args[++i]);
            } else if (arg.startsWith("--java-out=")) {
                javaOutputOverride = Path.of(arg.substring("--java-out=".length()));
            } else if ("--force".equals(arg)) {
                // Stop preserving previous members: the generator becomes the authority on every file it
                // writes. The documented remedy for wanting a generator fix to reach an existing file is to
                // delete the member and regenerate, which still works; this flag exists for when that is
                // large or touches many files, and for testing an emitter change in the output first. It is
                // never implied — losing a developer's edit to a generated block is silent. See
                // CooperativeCodegen.setForce.
                forceRequested = true;
            } else if ("--check".equals(arg)) {
                // The dry run a driver project's CI needs: a full reference pass into a temporary copy,
                // compared with the committed generated source and manifest. It writes nothing here.
                checkRequested = true;
            } else if ("--watch".equals(arg)) {
                // The daemon is the only watcher (E11): this flag subscribes to the fs-meta daemon's
                // batch stream, runs the same incremental pass, and never starts a Java WatchService.
                // Combining it with --check is refused below, because one writes nothing by definition
                // and the other regenerates in place.
                watchRequested = true;
            } else if ("--incremental".equals(arg)) {
                // Plan step E2: answer from the fs-meta build state before any parse. The pass that runs
                // when the state says either "incremental" or "full" is still the existing full pass in
                // E2 — selective emission is E4 — but the decision, and the no-op, are this flag's.
                incrementalRequested = true;
            } else if ("--full".equals(arg)) {
                // The explicit override. Naming both is not an error: a `--full` that wins is the same
                // answer either way, and a build script that appends `--full` to a shared argument list
                // must not have to remove `--incremental` first.
                fullRequested = true;
            } else {
                positional.add(arg);
            }
        }
        if (watchRequested && checkRequested) {
            // One writes nothing by definition, the other regenerates in place: combining them would make
            // the process's exit status mean two different things. Usage, so 2, like the other parse errors.
            System.err.println("--watch cannot be combined with --check: --check compares a temporary copy and"
                    + " writes nothing, while --watch regenerates in place. Run --check separately.");
            System.exit(2);
        }
        if (fullRequested) {
            // `--full` wins when both are named; see the parse arm above.
            incrementalRequested = false;
        }

        if (positional.size() < 2) {
            printUsage();
            // Usage is distinct from a stale tree: a caller that scripts --check needs to tell them
            // apart, and the generator's own contract says 2 for usage.
            System.exit(2);
        }

        Path inputPath = Path.of(positional.get(0));
        Path outputDir = Path.of(positional.get(1));
        Path sourceRoot = deriveSourceRoot(inputPath);
        // Where generated .java goes: the source root for a single-file input, --java-out when given,
        // and positional 2 otherwise (the historical default the guard below exists to catch).
        Path javaOutputRoot = inputPath.toString().endsWith(".java")
                ? sourceRoot
                : (javaOutputOverride != null ? javaOutputOverride : outputDir);

        // The pass resolves its daemon through `EntityBuildState.forPass`, which keeps the test/CLI seam
        // (`setDaemonFactory`) working exactly as before. `--watch` needs the daemon eagerly, for discovery and
        // for the head-settle between passes, so that branch attaches the process daemon explicitly.
        PassInvocation invocation = new PassInvocation(inputPath, sourceRoot, outputDir, javaOutputRoot,
                javaOutputOverride, packages, mappers, merges, adaptersRequested, patchAppliersRequested,
                dtoProjectionsRequested, forceRequested, validationPolicy, strictWarnings, runRecord,
                null, args);

        if (checkRequested) {
            // `--check` is a comparison, not a pass: the temporary tree is the only thing written.
            int checkStatus;
            applyPassStatics(invocation);
            try {
                checkStatus = checkGeneratedSource(sourceRoot, outputDir, javaOutputRoot);
            } finally {
                resetPassStatics();
            }
            System.exit(checkStatus);
        }
        if (watchRequested) {
            // E11: the daemon is the watcher. The initial pass honours --full/--incremental (the default is
            // still the normal pass); every pass after a batch is incremental. The process daemon is attached
            // explicitly because watch needs it for discovery and for the settle between passes, not only
            // inside the pass.
            runWatch(invocation.withDaemon(EntityBuildState.processDaemon(sourceRoot)), incrementalRequested);
            return;
        }
        runPass(invocation, incrementalRequested);
    }

    /**
     * One generator pass, callable more than once in a JVM — the one-shot CLI and the watch loop's initial and
     * subsequent passes all go through here.
     *
     * <p>The invocation is a value rather than process-global state, and every flag this pass reads is applied at
     * the start and reset at the end. That is what lets a watch loop run the same pass on every batch without the
     * second pass inheriting the first one's mode ({@code --incremental} being the one that matters). Defaults and
     * output are unchanged from the pre-watch entry point: the identity banner, the decision lines and the run
     * record are the same text in the same order.</p>
     *
     * @param incremental {@code true} for {@code --incremental} semantics, {@code false} for the normal pass
     */
    static PassOutcome runPass(PassInvocation invocation, boolean incremental) throws IOException {
        long startedAt = System.currentTimeMillis();
        applyPassStatics(invocation);
        EntityBuildState.Config buildConfig = new EntityBuildState.Config(
                invocation.outputDir(), invocation.javaOutputRoot(), invocation.packages(),
                invocation.adapters(), invocation.dtoProjections(), invocation.mappers(), invocation.merges(),
                invocation.patchAppliers(), invocation.force(), invocation.validationPolicy());
        EntityBuildState buildState = invocation.daemon() == null
                ? EntityBuildState.forPass(invocation.sourceRoot(), invocation.outputDir())
                : EntityBuildState.forPass(invocation.sourceRoot(), invocation.outputDir(), invocation.daemon());
        String passMode = incremental ? "incremental" : "full";
        List<String> changed = List.of();
        String fallbackReason = null;
        // Identity first, on every run: when a build misbehaves, the first question is which
        // generator revision ran, and this line answers it without a second invocation.
        System.out.println(generatorIdentity());
        System.out.println("Using source root: " + invocation.sourceRoot());
        if (!generationPackages.isEmpty()) {
            System.out.println("Generating only for packages: " + generationPackages);
        }
        if (invocation.javaOutputOverride() != null && !invocation.inputPath().toString().endsWith(".java")) {
            // § 8.8/3.23: a pass regenerates the committed source in place and keeps the
            // metadata JSON in `.jcodebuddy/metadata/entity`, so it never drops untracked files
            // into src/main/java.
            System.out.println("Writing generated java to: " + invocation.javaOutputOverride());
        }
        try {
            if (incremental) {
                EntityBuildState.Decision decision = buildState.decide(buildConfig);
                if (decision.mode() == EntityBuildState.Mode.NOOP) {
                    // A no-op is the whole of this flag's first deliverable: no parse, no validation, no
                    // generated output and no state write. Printing the reason is what distinguishes it
                    // from a pass that silently did nothing.
                    System.out.println("Incremental: no-op — " + decision.reason());
                    writeRunRecord(invocation.runRecord(), "ok", null, invocation.sourceRoot(),
                            invocation.outputDir(), invocation.javaOutputRoot(), invocation.packages(),
                            invocation.mappers(), startedAt, invocation.args(),
                            new PassReport("noop", decision.changed(), List.of(), 0, 0, decision.reason(),
                                    ParseReuse.none(), null));
                    return new PassOutcome("noop", null);
                }
                changed = decision.changed();
                if (decision.mode() == EntityBuildState.Mode.FULL) {
                    // E2 has no selective emission, so an "incremental" decision and a full pass are the
                    // same work; the mode is still recorded, because E4 changes only the work.
                    passMode = "full";
                    fallbackReason = decision.reason();
                    System.out.println("Incremental: full pass — " + decision.reason());
                } else {
                    passMode = "incremental";
                    System.out.println("Incremental: " + decision.reason());
                }
            }
            GenerationReport report = generateIncremental(invocation.sourceRoot(), invocation.outputDir(),
                    invocation.javaOutputRoot(), "incremental".equals(passMode) ? new HashSet<>(changed) : null);
            // State after the pass, never before it: the post-pass daemon generation includes the pass's own
            // writes, and a failed pass must leave the previous state alone so the next run retries the same
            // work. A not-recorded result is only a warning for an invocation that wanted the baseline.
            EntityBuildState.Publish published = publishBuildState(buildState, buildConfig,
                    new EntityBuildState.Selection(passMode, changed, report.affected()), incremental);
            writeRunRecord(invocation.runRecord(), "ok", null, invocation.sourceRoot(),
                    invocation.outputDir(), invocation.javaOutputRoot(), invocation.packages(),
                    invocation.mappers(), startedAt, invocation.args(),
                    new PassReport(passMode, changed, report.affected(), report.emitted(), report.reused(),
                            fallbackReason, report.parseReuse(), published));
            return new PassOutcome(passMode, published.recorded() ? published.generation() : null);
        } catch (IOException | RuntimeException failure) {
            // A failed pass is the run a reader most wants a record of, so the record is written
            // before the failure is rethrown.
            writeRunRecord(invocation.runRecord(), "failed", failure, invocation.sourceRoot(),
                    invocation.outputDir(), invocation.javaOutputRoot(), invocation.packages(),
                    invocation.mappers(), startedAt, invocation.args(),
                    new PassReport(passMode, changed, null, null, null, fallbackReason, null, null));
            throw failure;
        } finally {
            resetPassStatics();
        }
    }

    /** Applies one invocation's flag surface to the generator's process-global knobs. */
    private static void applyPassStatics(PassInvocation invocation) {
        validationPolicy = invocation.validationPolicy();
        strictWarnings = invocation.strictWarnings();
        setGenerationPackages(invocation.packages());
        setMapperRequests(invocation.mappers());
        setMergeRequests(invocation.merges());
        setGenerateAdapters(invocation.adapters());
        setGeneratePatchAppliers(invocation.patchAppliers());
        setGenerateDtoProjections(invocation.dtoProjections());
        CooperativeCodegen.setForce(invocation.force());
        // Plan step 7.3: this pass's view inputs for --merge. Cleared per pass, so a pass that throws
        // leaves nothing behind for the next one to merge against.
        mergeModels.clear();
    }

    /**
     * Resets the knobs a pass applied, so a second pass in the same JVM (a test, a watch iteration) does not
     * inherit the first pass's mode. {@code dtoProjections} and {@code force} are deliberately not reset here:
     * the one-shot entry point has always left them as the invocation set them, and the watch loop applies its
     * own values at the start of every pass.
     */
    private static void resetPassStatics() {
        validationPolicy = Policy.OFF;
        strictWarnings = false;
        setGenerationPackages(List.of());
        setMapperRequests(List.of());
        setMergeRequests(List.of());
        setGenerateAdapters(false);
        setGeneratePatchAppliers(false);
    }

    /**
     * Runs {@code --watch}: the initial pass, then the daemon-fed loop (E11).
     *
     * <p>The fs-meta daemon is a hard requirement here rather than a fallback: a watch that silently starts a
     * Java {@code WatchService} would be the second watcher this repository forbids, and a one-shot poll loop
     * would not be the live stream a developer expects. Without a daemon the command says what to start and
     * exits non-zero.</p>
     */
    private static void runWatch(PassInvocation invocation, boolean initialIncremental) throws IOException {
        WatchCommand command = new WatchCommand(invocation.daemon(), invocation.sourceRoot(),
                full -> runPass(invocation, !full), initialIncremental, WatchCommand.DEFAULT_DEBOUNCE_MS);
        // Ctrl+C closes the loop cleanly. The hook is removed on a normal return, and the IllegalStateException
        // during shutdown is the expected answer when the hook itself is what is closing the loop.
        Thread shutdown = new Thread(command::close, "entity-watch-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            command.run();
        } catch (WatchCommand.NoDaemonException noDaemon) {
            System.err.println("--watch requires an fs-meta daemon serving the project root: "
                    + noDaemon.getMessage());
            System.err.println("Start one with `fsmeta daemon start` and register the project root with");
            System.err.println("`fsmeta root add <project root>`; then re-run with --watch.");
            System.exit(3);
        } catch (IOException failure) {
            System.err.println("[watch] stopped: " + failure.getMessage());
            System.exit(1);
        } finally {
            command.close();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            } catch (IllegalStateException alreadyShuttingDown) {
                // The hook is what called close(); there is nothing left to remove during shutdown.
            }
        }
    }

    /**
     * One invocation's parsed, immutable flag surface.
     *
     * <p>It exists so {@link #runPass} can run more than once from the same command line — the watch loop's
     * initial and subsequent passes — without re-parsing or re-reading process-global statics. The daemon is a
     * field rather than a factory lookup so a test can attach one under private runtime/config directories.
     * </p>
     */
    record PassInvocation(Path inputPath, Path sourceRoot, Path outputDir, Path javaOutputRoot,
                          Path javaOutputOverride, List<String> packages, List<String> mappers,
                          List<String> merges, boolean adapters, boolean patchAppliers,
                          boolean dtoProjections, boolean force, Policy validationPolicy,
                          boolean strictWarnings, Path runRecord, EntityBuildState.Daemon daemon,
                          String[] args) {

        PassInvocation {
            packages = List.copyOf(packages == null ? List.of() : packages);
            mappers = List.copyOf(mappers == null ? List.of() : mappers);
            merges = List.copyOf(merges == null ? List.of() : merges);
        }

        /** The same invocation with an explicitly attached daemon (the watch branch needs the same one twice). */
        PassInvocation withDaemon(EntityBuildState.Daemon attached) {
            return new PassInvocation(inputPath, sourceRoot, outputDir, javaOutputRoot, javaOutputOverride,
                    packages, mappers, merges, adapters, patchAppliers, dtoProjections, force,
                    validationPolicy, strictWarnings, runRecord, attached, args);
        }
    }

    /**
     * What one pass did, for the watch loop's log: the mode it settled on, and the daemon generation recorded as
     * the next baseline ({@code null} for a no-op or a pass that could not record one).
     */
    record PassOutcome(String mode, Long generation) {
    }

    /**
     * What an invocation decided, for the run record (plan § 3.6).
     *
     * <p>{@code affected}, {@code emitted} and {@code reused} come from the pass's
     * {@link GenerationReport}; a no-op writes an empty affected list and zero counts, a full pass
     * writes the total as emitted, and an incremental pass records what it reused.</p>
     */
    private record PassReport(String mode, List<String> changed, List<String> affected,
                              Integer emitted, Integer reused, String fallbackReason,
                              ParseReuse parseReuse, EntityBuildState.Publish published) {
    }

    /**
     * Records the incremental baseline, treating "no daemon" or a failed write as a warning.
     *
     * <p>The generation itself already succeeded; failing the invocation because a cache could not be
     * refreshed would turn a disposable artifact into a correctness input in the other direction. Without a
     * baseline the next {@code --incremental} run does a full pass, which is the safe direction, and the run
     * record still says the pass succeeded. The warning is printed for an {@code --incremental} invocation —
     * the one that asked for a baseline — so a plain full pass in a project with no daemon stays quiet.</p>
     */
    private static EntityBuildState.Publish publishBuildState(EntityBuildState state,
                                                              EntityBuildState.Config config,
                                                              EntityBuildState.Selection selection,
                                                              boolean warnWhenNotRecorded) {
        EntityBuildState.Publish published;
        try {
            published = state.publish(config, EntityBuildState.validationOutcome(validationPolicy), selection);
        } catch (RuntimeException publishFailure) {
            published = EntityBuildState.Publish.not("the incremental build state could not be recorded ("
                    + publishFailure.getMessage() + ")");
        }
        if (!published.recorded() && warnWhenNotRecorded) {
            System.err.println("warning: the incremental baseline at " + state.stateFile()
                    + " was not recorded (" + published.problem()
                    + "); the next --incremental run will do a full pass.");
        }
        return published;
    }

    /**
     * Writes the opt-in run record ({@code --run-record <file>}).
     *
     * <p>It is the answer to "what generated this tree, with which flags, from which artifact, and
     * what did it report?" — the question a reviewer asks of a regenerated diff, and the one a
     * stale-artifact build cannot answer after the fact. It lands in the module's metadata tree
     * alongside the entity JSON, because that is what the tree is for: machine-readable facts for
     * tooling, not source.</p>
     *
     * <p>Written on success <em>and</em> on failure, and a no-op when the flag is absent, so a
     * library caller and every existing test is unaffected by its existence.</p>
     */
    private static void writeRunRecord(Path recordFile, String status, Exception failure, Path sourceRoot,
                                       Path outputDir, Path javaOutputRoot, List<String> packages,
                                       List<String> mappers, long startedAt, String[] args,
                                       PassReport report)
            throws IOException {
        if (recordFile == null) {
            return;
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("generator", GENERATOR_NAME);
        record.put("version", generatorVersion());
        record.put("classpath", generatorClasspath());
        record.put("status", status);
        record.put("startedAt", java.time.Instant.ofEpochMilli(startedAt).toString());
        record.put("durationMs", System.currentTimeMillis() - startedAt);
        record.put("sourceRoot", sourceRoot == null ? null : sourceRoot.toString());
        record.put("reportDir", outputDir == null ? null : outputDir.toString());
        record.put("javaOut", javaOutputRoot == null ? null : javaOutputRoot.toString());
        record.put("packages", packages);
        record.put("mappers", mappers);
        record.put("adapters", generateAdapters);
        record.put("patchAppliers", generatePatchAppliers);
        record.put("dtoProjections", generateDtoProjections);
        record.put("validate", validationPolicy.name());
        record.put("args", List.of(args));
        if (report != null) {
            record.put("mode", report.mode());
            record.put("changed", report.changed());
            if (report.affected() != null) {
                record.put("affected", report.affected());
            }
            if (report.emitted() != null) {
                record.put("emitted", report.emitted());
            }
            if (report.reused() != null) {
                record.put("reused", report.reused());
            }
            if (report.fallbackReason() != null) {
                record.put("fallbackReason", report.fallbackReason());
            }
            // E10's measurement: what the base cache answered for this pass's files. Written as the same
            // object the report returns, so a reader of the run record and a caller of the API cannot see
            // two different numbers for one pass.
            ParseReuse parseReuse = report.parseReuse();
            if (parseReuse != null) {
                Map<String, Object> reuse = new LinkedHashMap<>();
                reuse.put("files", parseReuse.parses() + parseReuse.hits());
                reuse.put("parses", parseReuse.parses());
                reuse.put("hits", parseReuse.hits());
                reuse.put("statHits", parseReuse.statHits());
                reuse.put("misses", parseReuse.misses());
                reuse.put("fallbacks", parseReuse.fallbacks());
                record.put("parseReuse", reuse);
            }
            // The daemon generation the pass left behind, for the same reason the flags are here: "what
            // lets the next --incremental run no-op, and from where?" is the question a stale baseline
            // raises, and a no-op or a failed ack must be distinguishable in the record rather than by rerun.
            EntityBuildState.Publish published = report.published();
            if (published != null) {
                Map<String, Object> state = new LinkedHashMap<>();
                state.put("recorded", published.recorded());
                if (published.recorded()) {
                    state.put("generation", published.generation());
                } else {
                    state.put("problem", published.problem());
                }
                record.put("buildState", state);
            }
        }
        if (failure == null) {
            if (report != null && "noop".equals(report.mode())) {
                // No pass ran, so this invocation has no validation or divergence report of its own.
                // Writing the previous invocation's counts here would attribute them to a tree that was
                // never parsed.
                record.put("validationIssues", 0);
                record.put("divergences", List.of());
            } else {
                record.put("validationIssues", lastValidationIssues.size());
                record.put("divergences", lastDivergences.entries());
            }
        } else {
            // No divergence report exists for a pass that threw, but the reason must not be lost.
            record.put("failure", failure.getClass().getName() + ": " + failure.getMessage());
        }
        Path parent = recordFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(recordFile, OBJECT_MAPPER.writeValueAsString(record) + "\n");
    }

    private static void printUsage() {
        System.err.println("Usage: java -jar hipster-entity-tooling.jar <source-root|java-source-file> <output-dir>");
        System.err.println("       [--watch] [--incremental|--full] [--check] [--java-out <dir>]");
        System.err.println("If the first argument is a .java file, the tool will locate the source root by searching for src/main/java or src/test/java.");
        System.err.println("Generated view boilerplate for a single Java file is written back into the source tree using the underscore suffix convention.");
        System.err.println();
        System.err.println("Flags:");
        System.err.println("  --packages <a.b,c.d>  generate only for views in these packages (indexing is unaffected)");
        System.err.println("  --adapters            [DRAFT/EXPLORATION, opt-in] also emit the positional JDBC adapters and binders.");
        System.err.println("  --dto-projections     [opt-in] also emit <View>Json for every view marked @View(dto = true):");
        System.err.println("                        a direct-call writer to a caller-owned JsonGenerator (DEC-003/DEC-007).");
        System.err.println("  --java-out <dir>      write generated .java here instead of <output-dir>");
        System.err.println("  --mapper <Src>:<Tgt>[:<ClassName>]");
        System.err.println("                        also emit a statically-dispatched mapper between two views");
        System.err.println("  --validate[=MODE]     run the entity rules before writing (MODE: OFF, REPORT, STRICT).");
        System.err.println("                        Bare --validate means REPORT: print and continue. STRICT refuses");
        System.err.println("                        to write anything until the reported issues are fixed.");
        System.err.println("  --run-record <file>   also write what this pass ran with (revision, flags, counts)");
        System.err.println("                        as JSON. A generation pass writes");
        System.err.println("                        .jcodebuddy/metadata/entity/generation.json.");
        System.err.println("  --force               stop preserving members from a previous revision: this pass is the");
        System.err.println("                        authority on every file it writes, and the canonical text replaces");
        System.err.println("                        what is there. Normally a member the generator no longer recognises");
        System.err.println("                        (a changed arity, or a name an earlier revision spelled differently)");
        System.err.println("                        is carried through as the developer's own, so a generator fix cannot");
        System.err.println("                        reach it — deleting that member and regenerating is the usual remedy.");
        System.err.println("                        This flag is for when that is large or touches many files, and for");
        System.err.println("                        trying an emitter change in the output before changing the generator.");
        System.err.println("                        It discards edits to generated members, silently, so it is never");
        System.err.println("                        implied by another flag.");
        System.err.println("  --incremental         answer from the fs-meta daemon's generation before running: a");
        System.err.println("                        no-op when the daemon is still at the generation the last pass");
        System.err.println("                        recorded, the normal pass otherwise. The daemon must serve the");
        System.err.println("                        project root (`fsmeta daemon start` + `fsmeta root add <root>`);");
        System.err.println("                        without it every --incremental run is a full pass, and the");
        System.err.println("                        baseline lives in <module>/.jcodebuddy/cache/entity-build/run.json.");
        System.err.println("  --full                force the normal pass and refresh the build state; this is also");
        System.err.println("                        the default when neither --incremental nor --full is given.");
        System.err.println("  --watch               run one pass, then subscribe to the fs-meta daemon serving the");
        System.err.println("                        project root and re-run the incremental pass after each batch of");
        System.err.println("                        .java changes under the source root. The daemon is required: this");
        System.err.println("                        flag never starts a Java watcher. Ctrl+C stops it. Cannot be");
        System.err.println("                        combined with --check.");
        System.err.println("  --version             print the generator identity and its flag surface, then stop.");
        System.err.println();
        System.err.println("Generated .java is never written under a .jcodebuddy/ directory: that is the");
        System.err.println("module's metadata root, not a source tree (DEC-026). Pass --java-out.");
        System.err.println();
        System.err.println("Entity rules:");
        System.err.println("  java -jar hipster-entity-tooling.jar validate [<source-root>] [--strict]");
        System.err.println("  Exits 0 on a clean tree, 1 when a rule reports, 2 on a usage error.");
        System.err.println();
        System.err.println("R1 order checker:");
        System.err.println("  java -jar hipster-entity-tooling.jar enum-order --repo <path> --baseline <ref> [--target <ref>] [--strict]");
        System.err.println("  Exits non-zero on any enum_order_shuffled / enum_constant_removed / "
                + "enum_ordinal_taken violation.");
        System.err.println();
        System.err.println("Field-enum compaction (a deliberate ordinal migration; needs BOTH acknowledgements):");
        System.err.println("  java -jar hipster-entity-tooling.jar enum-compact --repo <path> --allow-reorder \\");
        System.err.println("        --acknowledge-drained-data [--target <path-substring>]");
    }

    /**
     * The module directory that a recorded source path is relative to.
     *
     * <p>Resolution order, and the reasoning is DEC-026 § 2 applied to one more output:</p>
     * <ol>
     *   <li>a {@code .jcodebuddy/} marker at or above the <em>report</em> directory — the pass already
     *       writes there, so the module that owns the report is the module that owns the paths, and a
     *       report directory outside the module (a temp dir, a test) still yields module-relative paths
     *       because the marker above the source root wins;</li>
     *   <li>a {@code .jcodebuddy/} marker at or above the source root;</li>
     *   <li>the nearest {@code pom.xml} above the source root — a converted-but-not-yet-marked module;</li>
     *   <li>the {@code …/src/main/java} (or {@code …/src/test/java}) convention: the ancestor above
     *       {@code src};</li>
     *   <li>otherwise the source root itself, so a source tree outside any project still gets paths
     *       relative to something meaningful.</li>
     * </ol>
     *
     * <p>Module-relative and not project-relative on purpose: in a multi-module build a consumer — a
     * report, an IDE plugin, the module's own {@code .jcodebuddy/} output — resolves against the module
     * that holds the class, and that is the only base that is correct in <em>every</em> module. A
     * project-relative path would need the project root at read time, which no metadata file knows.</p>
     */
    private static Path resolveModuleRoot(Path sourceRoot, Path outputDir) {
        // A marker, not merely a directory of that name: a page host publishes its port in
        // `<project>/.jcodebuddy/webview/` (DEC-032), and a project that is not a converted module must not
        // become one because a browser was pointed at it. See JcodebuddyDirectory.
        Path marker = JcodebuddyDirectory.nearestMarker(outputDir);
        if (marker == null) {
            marker = JcodebuddyDirectory.nearestMarker(sourceRoot);
        }
        if (marker != null && marker.getParent() != null) {
            return marker.getParent();
        }
        Path pom = nearestFileNamed(sourceRoot, "pom.xml");
        if (pom != null && pom.getParent() != null) {
            return pom.getParent();
        }
        Path source = sourceRoot.toAbsolutePath().normalize();
        Path parent = source.getParent();
        Path grandParent = parent == null ? null : parent.getParent();
        if (parent != null && grandParent != null && "java".equals(fileName(source))
                && ("main".equals(fileName(parent)) || "test".equals(fileName(parent)))
                && "src".equals(fileName(grandParent))) {
            return grandParent.getParent() == null ? grandParent : grandParent.getParent();
        }
        return source;
    }

    /**
     * The path of {@code file} relative to {@code moduleRoot}, with forward slashes.
     *
     * <p>Never absolute: an absolute path in metadata is a path that is wrong on the next machine, and
     * the JSON is a report about a module, not about a disk. A file outside the module (a source root
     * pointed somewhere else in one invocation) still yields a relative path, because that is what the
     * caller asked for; only a file on a different Windows drive, where no relative path exists, falls
     * back to the file name.</p>
     * <p>Package-private rather than private because {@link MetadataLocations} needs the same answer
     * when it reads an artifact back: two spellings of "relative to what?" is how the index and a
     * document's ids would drift apart.</p>
     */
    static String moduleRelativePath(Path moduleRoot, Path file) {
        try {
            Path base = moduleRoot.toAbsolutePath().normalize();
            Path target = file.toAbsolutePath().normalize();
            return base.relativize(target).toString().replace('\\', '/');
        } catch (IllegalArgumentException noRelativePath) {
            // Two roots that share no ancestor (a different drive): the honest answer is the file name.
            return file.getFileName() == null ? file.toString() : file.getFileName().toString();
        }
    }

    /** The nearest ancestor (inclusive) that is a directory with this name, or {@code null}. */
    private static Path nearestDirectoryNamed(Path start, String name) {
        for (Path cursor = absoluteOrNull(start); cursor != null; cursor = cursor.getParent()) {
            if (name.equals(fileName(cursor)) && Files.isDirectory(cursor)) {
                return cursor;
            }
        }
        return null;
    }

    /** The nearest ancestor (inclusive) that contains a file with this name, or {@code null}. */
    private static Path nearestFileNamed(Path start, String name) {
        for (Path cursor = absoluteOrNull(start); cursor != null; cursor = cursor.getParent()) {
            Path candidate = cursor.resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static Path absoluteOrNull(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    private static String fileName(Path path) {
        return path == null || path.getFileName() == null ? null : path.getFileName().toString();
    }

    private static Path deriveSourceRoot(Path inputPath) {
        if (Files.isDirectory(inputPath)) {
            return inputPath;
        }

        if (inputPath.toString().endsWith(".java")) {
            Path current = inputPath.getParent();
            while (current != null) {
                if (current.getFileName() != null && "java".equals(current.getFileName().toString())) {
                    Path parent = current.getParent();
                    if (parent != null && "main".equals(parent.getFileName().toString())
                            && parent.getParent() != null
                            && "src".equals(parent.getParent().getFileName().toString())) {
                        return current;
                    }
                    if (parent != null && "test".equals(parent.getFileName().toString())
                            && parent.getParent() != null
                            && "src".equals(parent.getParent().getFileName().toString())) {
                        return current;
                    }
                }
                current = current.getParent();
            }

            // If no standard Maven source root is found, derive the source root from the package declaration.
            try {
                // Only the package name is wanted, and `TreeQueries.packageName` reads it off the LST.
                // The old code asked JavaParser for a result and then for the package declaration; the
                // shape of the question is unchanged, only the tree it is asked of (phase 6).
                J.CompilationUnit parsed = SourceReader.readSourceText(Files.readString(inputPath));
                if (parsed != null) {
                    String packageName = TreeQueries.packageName(parsed);
                    Path parent = inputPath.getParent();
                    String[] segments = packageName.split("\\.");
                    for (int i = segments.length - 1; i >= 0 && parent != null; i--) {
                        if (segments[i].equals(parent.getFileName().toString())) {
                            parent = parent.getParent();
                        } else {
                            parent = null;
                        }
                    }
                    if (parent != null) {
                        return parent;
                    }
                }
            } catch (IOException ignored) {
                // Fall back to the file's parent directory if package parsing fails.
            }
            return inputPath.getParent();
        }

        return inputPath;
    }

    public static void generate(Path sourceRoot, Path outputDir) throws IOException {
        generate(sourceRoot, outputDir, outputDir);
    }

    /**
     * Interface accessors that belong to the framework surface rather than to the view's field set
     * (plan.dsflash § 8.2/3.5). Collected by declaration origin — a method whose erased signature
     * matches one of these — rather than by matching against a hand-kept list of view names.
     *
     * <p>The {@code default}-method filter alone is not enough: an <em>abstract</em> zero-arg
     * accessor declared by a view that also extends a write/tracking surface is collected as a
     * field too. The live witness is
     * {@code PersonUpdatableView_.changes(TypeUtils.parameterizedType(EEnumSet.class, ...))}, which
     * comes from {@code PersonUpdatableView.changes()}.</p>
     */
    private static final Set<String> FRAMEWORK_ACCESSORS = Set.of(
            "isChanged", "changes", "changesBuilder", "changedValues", "clearChanges",
            "currentValue", "get", "set");

    /**
     * The framework interfaces whose declared accessors are never view fields. A method is
     * framework-owned when it is declared by — or inherited from — one of them.
     */
    private static final Set<String> FRAMEWORK_TYPES = Set.of(
            "ViewReader", "ViewWriter", "ViewChangeTracking",
            "hr.hrg.hipster.entity.api.ViewReader",
            "hr.hrg.hipster.entity.api.ViewWriter",
            "hr.hrg.hipster.entity.core.ViewChangeTracking");

    /**
     * Whether a zero-arg, non-void method is a view <em>field</em> accessor.
     *
     * <p>Two exclusions, both required by § 8.2/3.5:</p>
     * <ol>
     *   <li>a {@code default} method is implementation, not a field — this is what produced the
     *       bogus {@code toBuilder}/{@code toBuilderTracking} constants in the example;</li>
     *   <li>an accessor the view inherits from the read/write/tracking surface is framework
     *       plumbing, not a field — the {@code changes()} leak in {@code PersonUpdatableView_}.</li>
     * </ol>
     */
    private static boolean isFieldAccessor(J.MethodDeclaration method) {
        if (!TreeQueries.hasNoParameters(method)) {
            return false;
        }
        if (TreeQueries.isVoidReturn(method)) {
            return false;
        }
        if (TreeQueries.isDefaultMethod(method)) {
            return false;
        }
        if (TreeQueries.isStaticMethod(method)) {
            return false;
        }
        String name = method.getSimpleName();
        if (!FRAMEWORK_ACCESSORS.contains(name)) {
            return true;
        }
        // The name is a framework name: exclude it only when it is not redeclared as a genuine
        // view field with a view's own return type. Declaring a real field that happens to be
        // called `get` is unusual but must stay representable; the safe reading is to exclude the
        // framework name (a view field named `changes` would otherwise silently become a field
        // constant that the array path can never fill).
        return false;
    }

    /**
     * Whether any declared supertype of {@code decl} is a framework surface.
     *
     * <p>Phase 6: {@code TreeQueries.supertypeNames} reads both the {@code extends} and the
     * {@code implements} clause, because the LST holds an <em>interface's</em> {@code extends} in
     * {@code getImplements()} (MIGRATION-CAVEATS.md § 1.3). Reading {@code getExtends()} alone would
     * find no supertype for any interface, so every view would look like it does not extend the
     * surface it plainly does.</p>
     */
    private static boolean extendsFrameworkSurface(J.ClassDeclaration decl) {
        for (String supertype : TreeQueries.supertypeNames(decl)) {
            if (FRAMEWORK_TYPES.contains(supertype)) {
                return true;
            }
        }
        return false;
    }

    public static void generate(Path sourceRoot, Path outputDir, Path javaOutputRoot) throws IOException {
        // § 6.3/1.13: validate BEFORE the first write. A STRICT failure must not leave a
        // half-regenerated tree behind, and REPORT mode's output is most useful next to the source
        // root it describes rather than at the end of the pass.
        runValidation(sourceRoot);
        DivergenceReporter divergences = new DivergenceReporter();
        try {
            generate(sourceRoot, outputDir, javaOutputRoot, divergences);
            // DEC-006 (accepted 2026-10-08, plan step 6.4): a missing converter for an incompatible pair is a
            // CONTRACT-class finding, so a STRICT pass fails on it — through the policy machinery step 6.3 built
            // rather than a second failure mechanism. Checked after the pass because a mapper requirement is
            // discovered by resolving views, which is what the pass does.
            failOnContractDivergences(divergences);
        } finally {
            reportDivergences(divergences);
        }
    }

    /**
     * The divergence kinds that make the generated model <strong>wrong</strong> rather than untidy — DEC-006 (accepted
     * 2026-10-08) for the mapper's missing converter, and the same split step 6.3 gave the entity rules a
     * {@code Nature} for.
     *
     * <p>A divergence is normally a report: it is printed, counted and the pass continues, which is why the example's
     * committed run reports three to five of them and still succeeds. These kinds are different in <em>what they mean</em>
     * rather than in how loud they are: a source/target pair the mapper cannot convert means the mapped view does not
     * exist as code, so a pass that claims to enforce the contract must not stay green. The list is deliberately short
     * and named: widening the classification is how a kind becomes fatal, and the amendment to DEC-006 says why this one
     * is.</p>
     */
    private static final java.util.List<String> CONTRACT_DIVERGENCE_KINDS = java.util.List.of(
            "mapper_type_incompatible");

    /**
     * Fails a {@code STRICT} pass when a contract-class divergence was reported, reported as the same
     * {@link ValidationFailedException} the entity rules raise so a caller has one failure to catch.
     */
    private static void failOnContractDivergences(DivergenceReporter divergences)
            throws ValidationFailedException {
        if (validationPolicy != Policy.STRICT) {
            return;
        }
        java.util.List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues =
                new java.util.ArrayList<>();
        for (String kind : CONTRACT_DIVERGENCE_KINDS) {
            for (String entry : divergences.ofKind(kind)) {
                issues.add(new hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue(
                        hr.hrg.hipster.entity.tooling.validation.EntityRule.Nature.CONTRACT, null, entry));
            }
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
    }

    /**
     * The {@code validate} subcommand (§ 6.3/1.13): run the entity rules over a source root and exit
     * non-zero when any of them reports.
     *
     * <pre>{@code
     * java -cp hipster-entity-tooling.jar hr.hrg.hipster.entity.tooling.EntityMetadataGenerator \
     *      validate [<source-root>] [--strict]
     * }</pre>
     *
     * <p>{@code --strict} promotes the advisory kinds (the R1 {@code allowReorder} escape hatch) to
     * failures. The default source root is the working directory, matching the other two subcommands'
     * {@code --repo} default.</p>
     *
     * @return the process exit code: 0 clean, 1 issues found, 2 usage error
     */
    public static int runValidateSubcommand(String[] args) throws IOException {
        Path sourceRoot = Path.of(".");
        boolean strict = false;
        for (String arg : args) {
            if ("--strict".equals(arg)) {
                strict = true;
            } else if (arg.startsWith("--")) {
                System.err.println("Unknown validate option: " + arg);
                printUsage();
                return 2;
            } else {
                sourceRoot = Path.of(arg);
            }
        }
        strictWarnings = strict;
        List<hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue> issues =
                new hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator().validate(sourceRoot);
        lastValidationIssues = issues;
        if (issues.isEmpty()) {
            System.out.println("Validation: no issues in " + sourceRoot);
            return 0;
        }
        System.out.println("Validation: " + issues.size() + " issue(s) in " + sourceRoot
                + (strict ? " (strict)" : ""));
        for (hr.hrg.hipster.entity.tooling.validation.EntityRulesValidator.ValidationIssue issue : issues) {
            System.out.println("  validation: " + issue.file + " :: " + issue.message);
        }
        // Without `--strict` an advisory-only report is not a failure (R1.3: an `allowReorder` escape
        // hatch goes to the log without failing), which is what makes this subcommand usable in a
        // pre-commit hook before a project has settled every ledger.
        return blockingIssues(issues).isEmpty() ? 0 : 1;
    }

    /**
     * The divergence report of the most recent generation pass (plan.dsflash § 8.7/3.20).
     *
     * <p>Populated by {@link #generate(Path, Path)} and readable afterwards, so a test or a build
     * step can assert on what a regeneration actually changed — an appended constant, a retired
     * field, an accepted reorder. Without this the ledger planner's entries would be computed and
     * then dropped, which is precisely the "failures are diagnostics, not silence" rule (§ 4.5/G5)
     * inverted.</p>
     */
    private static DivergenceReporter lastDivergences = new DivergenceReporter();

    /** The divergences produced by the most recent {@link #generate(Path, Path)} call. */
    public static List<String> lastDivergences() {
        return lastDivergences.entries();
    }

    private static void reportDivergences(DivergenceReporter divergences) {
        lastDivergences = divergences;
        if (divergences.isEmpty()) {
            return;
        }
        // Printed, not thrown: a divergence is a report about what the generator did to committed
        // source, and the plan makes it reviewable rather than fatal. The uniform DEC-022 shape is
        // what a build step greps.
        System.out.println("hipster-entity generator divergences (" + divergences.size() + "):");
        System.out.println(divergences.render());
    }

    /**
     * The pass's divergence reporter, reachable from the recursive property collector so an addon
     * diagnostic can be recorded where it is detected rather than threaded through four call sites.
     * {@code null} outside a pass.
     */
    private static DivergenceReporter activeDivergences;

    /**
     * The class table of the pass that is running, or {@code null} outside a pass (E10).
     *
     * <p>It is pass state for one reason: {@link #declaresAbstractAccessor} needs an interface's
     * <em>members</em>, and a cached view has no syntax tree to read them from. The table is the same
     * projection of the same entries, so asking it is not a second source of truth — it is the source
     * (DEC-041 D8). A parsed interface answers from its tree, unchanged.</p>
     */
    private static ClassIndex activeClassIndex;

    /**
     * The discriminator each cached view declares, keyed by qualified name (E10).
     *
     * <p>A discriminator's value is a method <strong>body</strong>, which the base layer does not store;
     * the reconstruction recovers it from the member's recorded range. It is resolved <em>after</em> the
     * interface map is complete because deciding whether the accessor really is a discriminator needs the
     * supertype chain — the same rule for a parsed and a reconstructed view, so a cached view's value is
     * kept here rather than guessed at its emitter. Empty for a full pass over parsed files.</p>
     */
    private static Map<String, Discriminator> activeDiscriminators = Map.of();

    /** Every compilation unit the current pass parsed, retained for lookups that need a non-interface. */
    private static final List<J.CompilationUnit> parsedCompilationUnits = new ArrayList<>();

    /**
     * One parsed source file, with the two facts a property reader needs from it
     * (plan.dsflash § 8.2/3.6).
     *
     * <p>The pass is split into "parse every file" and "read every interface" so the second half can
     * consult an index of the <em>whole</em> source set. Reading while walking cannot: a property name
     * may refer to a type declared in a file that has not been visited yet, which is exactly the
     * cross-package case the import table alone cannot resolve.</p>
     */
    /**
     * One parsed source file and everything the pass needs from it.
     *
     * <p>Phase 6: {@code cu} is an LST and {@code source} is the exact text it was parsed from. The
     * text is not redundant — it is the only input from which a declaration's line can be recovered,
     * because the LST exposes no positions (MIGRATION-CAVEATS.md § 4.5). Carrying it here means the
     * position queries never have to re-read the file.</p>
     */
    private record ParsedUnit(String packageName, Map<String, String> importTable, J.CompilationUnit cu,
                              String sourcePath, String source) {
    }

    /**
     * Every type the pass's own source declares, by simple name (plan.dsflash § 8.2/3.6).
     *
     * <p>This is the offline substitute for JavaParser's symbol solver: it does not answer "what does
     * this name mean in that file", it answers the weaker and still sufficient "does the source set
     * declare a type of this name, and where". A view in {@code b.hr} may hold an accessor inherited
     * from an addon in {@code a.hr}, and that addon's accessor may name one of its own package's types
     * without an import — {@code LocalThing thing();} where {@code LocalThing} is
     * {@code a.hr.LocalThing}. The import table has no entry for it (nothing was imported), yet the
     * generated {@code b.hr.X_} that writes {@code LocalThing.class} needs the import. Only the
     * package the accessor was declared in can disambiguate it, and that is what this index supplies.
     * </p>
     *
     * <p>Keys are simple names and values are fully-qualified names, nested types included
     * ({@code p.Outer.Inner} is indexed under {@code Inner}), sorted so a report is reproducible.</p>
     */
    private static Map<String, List<String>> declaredTypesBySimpleName(List<ClassRecord> rows) {
        Map<String, TreeSet<String>> byName = new TreeMap<>();
        for (ClassRecord row : rows) {
            String simpleName = simpleNameOf(row.fqn());
            if (!simpleName.isEmpty()) {
                byName.computeIfAbsent(simpleName, __ -> new TreeSet<>()).add(row.fqn());
            }
        }
        Map<String, List<String>> index = new TreeMap<>();
        byName.forEach((name, fqns) -> index.put(name, List.copyOf(fqns)));
        return index;
    }

    /**
     * The one declaration of {@code simpleName} that a file of {@code declaringPackage} can mean
     * without an import, or {@code null} when the name is not the declaring package's to claim.
     *
     * <p>Java's own resolution order leaves at most one candidate here: same-package types win over
     * imports and over {@code java.lang}. Two candidates can only mean two nested types of different
     * outer types in the same package, and then emitting either would be a guess — so the caller is
     * told about the ambiguity instead.</p>
     */
    private static List<String> declaringPackageCandidates(String simpleName, String declaringPackage,
                                                           Map<String, List<String>> declaredTypes) {
        if (declaringPackage == null || declaringPackage.isEmpty()) {
            return List.of();
        }
        String prefix = declaringPackage + ".";
        return declaredTypes.getOrDefault(simpleName, List.of()).stream()
                .filter(fqn -> fqn.startsWith(prefix))
                .toList();
    }

    public static void generate(Path sourceRoot, Path outputDir, Path javaOutputRoot, DivergenceReporter divergences)
            throws IOException {
        generateIncremental(sourceRoot, outputDir, javaOutputRoot, null, divergences);
    }

    /**
     * One pass that may emit only the views whose recorded inputs intersect {@code changedPaths}
     * (plan E4). A {@code null} set is the reference full pass; a non-null set is the source-root-relative
     * change list {@code EntityBuildState} produced.
     *
     * <p>The pass still parses the whole source set in the MVP — E10 is the parse-reuse step — but it does
     * not run an emitter for a view that cannot have changed. The class index and the documents are still
     * written, so the result is the same complete metadata with less writing.</p>
     */
    public static GenerationReport generateIncremental(Path sourceRoot, Path outputDir, Path javaOutputRoot,
                                                       Set<String> changedPaths, DivergenceReporter divergences)
            throws IOException {
        activeDivergences = divergences;
        parsedCompilationUnits.clear();
        typeDivergences.clear();
        activeDiscriminators = Map.of();
        try {
            GenerationReport report = generateInternal(sourceRoot, outputDir, javaOutputRoot, divergences,
                    changedPaths);
            writeConverterManifest(outputDir);
            return report;
        } finally {
            activeDivergences = null;
            activeClassIndex = null;
            activeDiscriminators = Map.of();
        }
    }

    /**
     * Plan E5's `--check`: a full reference pass into a temporary copy, compared with the committed
     * generated source and the tracked converter manifest. Nothing under the real source or
     * {@code .jcodebuddy/} is written.
     *
     * @return {@code 0} when current, {@code 1} when any file differs or is missing
     */
    public static int checkGeneratedSource(Path sourceRoot, Path outputDir, Path javaOutputRoot) {
        Path temp = null;
        try {
            temp = Files.createTempDirectory("entity-check-");
            Path tempSource = temp.resolve("src");
            Path tempReport = temp.resolve(".jcodebuddy").resolve("metadata").resolve("entity");
            copyJavaTree(sourceRoot, tempSource);
            // Generate in place inside the temporary module: an output tree outside the module is
            // refused by the class index, and the comparison needs the artifacts registered there.
            generate(tempSource, tempReport, tempSource);

            List<String> differences = new ArrayList<>();
            Map<String, byte[]> generated = readJavaTree(javaOutputRoot);
            generated.entrySet().removeIf(entry -> !isGeneratedSource(
                    new String(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8)));
            Map<String, byte[]> reference = readJavaTree(tempSource);
            reference.entrySet().removeIf(entry -> !isGeneratedSource(
                    new String(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8)));
            for (Map.Entry<String, byte[]> entry : reference.entrySet()) {
                byte[] committed = generated.get(entry.getKey());
                if (committed == null) {
                    differences.add("missing committed generated file: " + entry.getKey());
                } else if (!java.util.Arrays.equals(committed, entry.getValue())) {
                    differences.add("generated source differs: " + entry.getKey());
                }
            }
            for (Map.Entry<String, byte[]> entry : generated.entrySet()) {
                if (!reference.containsKey(entry.getKey())) {
                    differences.add("stale generated file (no longer produced): " + entry.getKey());
                }
            }

            Path tempConf = temp.resolve(".jcodebuddy").resolve("conf").resolve("converters.json");
            Path committedConf = jcodebuddyRoot(outputDir) == null
                    ? null
                    : jcodebuddyRoot(outputDir).resolve("conf").resolve("converters.json");
            byte[] tempManifest = Files.isRegularFile(tempConf) ? Files.readAllBytes(tempConf) : null;
            byte[] committedManifest = committedConf != null && Files.isRegularFile(committedConf)
                    ? Files.readAllBytes(committedConf) : null;
            if (!java.util.Arrays.equals(tempManifest, committedManifest)) {
                differences.add("tracked converter manifest differs: conf/converters.json");
            }

            if (differences.isEmpty()) {
                System.out.println("check: generated source and converter manifest are current");
                return 0;
            }
            for (String difference : differences) {
                System.out.println("check: " + difference);
            }
            System.out.println("check: " + differences.size() + " difference(s); run the generator without --check");
            return 1;
        } catch (IOException | RuntimeException failure) {
            System.err.println("check: could not complete the reference pass: " + failure.getMessage());
            return 1;
        } finally {
            deleteTree(temp);
        }
    }

    /**
     * Render the generated Java for one module into a temporary source copy and return its relative paths
     * and text. Nothing under the real source or {@code .jcodebuddy/} is written.
     *
     * <p>This is the preview half the agent needs: it uses the same generator and the same generated-file
     * filter as {@link #checkGeneratedSource}, not a second code emitter. It is intentionally a full pass;
     * a module's generated output is small compared with its source, and a partial preview that misses a
     * stale file would be worse than a slower one.</p>
     *
     * @param sourceRoot the module's {@code src/main/java}
     * @return generated files, keyed by source-root-relative forward-slash paths
     */
    public static Map<String, String> renderGeneratedSource(Path sourceRoot) throws IOException {
        Path temp = Files.createTempDirectory("entity-preview-");
        try {
            Path tempSource = temp.resolve("src");
            Path tempReport = temp.resolve(".jcodebuddy").resolve("metadata").resolve("entity");
            copyJavaTree(sourceRoot, tempSource);
            generate(tempSource, tempReport, tempSource);
            Map<String, byte[]> generated = readJavaTree(tempSource);
            Map<String, String> result = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : generated.entrySet()) {
                String text = new String(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8);
                if (isGeneratedSource(text)) {
                    result.put(entry.getKey(), text);
                }
            }
            // The entity pass may also splice a nested Write into the developer-owned view. That file is
            // not a generated source by header, but the preview must propose it or the generated builder
            // would reference a Write that exists only in the temporary tree.
            for (Map.Entry<String, byte[]> entry : generated.entrySet()) {
                if (result.containsKey(entry.getKey())) continue;
                Path original = sourceRoot.resolve(entry.getKey());
                if (!Files.isRegularFile(original)) continue;
                if (java.util.Arrays.equals(Files.readAllBytes(original), entry.getValue())) continue;
                result.put(entry.getKey(), new String(entry.getValue(),
                        java.nio.charset.StandardCharsets.UTF_8));
            }
            return result;
        } finally {
            deleteTree(temp);
        }
    }

    private static void copyJavaTree(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
    }

    private static Map<String, byte[]> readJavaTree(Path root) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        if (!Files.isDirectory(root)) {
            return files;
        }
        try (var walk = Files.walk(root)) {
            for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                files.put(relative, Files.readAllBytes(file));
            }
        }
        return files;
    }

    private static Path jcodebuddyRoot(Path start) {
        for (Path at = start == null ? null : start.toAbsolutePath(); at != null; at = at.getParent()) {
            if (at.getFileName() != null && ".jcodebuddy".equals(at.getFileName().toString())) {
                return at;
            }
        }
        return null;
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            // A temp directory that cannot be removed is not a result; the comparison already ran.
        }
    }

    /**
     * The validated form of {@link #generateIncremental(Path, Path, Path, Set, DivergenceReporter)}, for
     * the CLI and for tests that want the same validation gate as a full pass.
     */
    public static GenerationReport generateIncremental(Path sourceRoot, Path outputDir, Path javaOutputRoot,
                                                       Set<String> changedPaths) throws IOException {
        runValidation(sourceRoot);
        DivergenceReporter divergences = new DivergenceReporter();
        try {
            GenerationReport report = generateIncremental(sourceRoot, outputDir, javaOutputRoot, changedPaths,
                    divergences);
            failOnContractDivergences(divergences);
            return report;
        } finally {
            reportDivergences(divergences);
        }
    }

    /**
     * What one pass emitted or reused (plan E4, § 3.6 step 8).
     *
     * @param mode           {@code full} or {@code incremental}
     * @param changed        source-root-relative paths the run was given, empty on a full pass
     * @param affected       qualified view names selected for emission
     * @param emitted        views whose emitters ran
     * @param reused         views whose existing artifacts and metadata were reused
     * @param fallbackReason why an incremental request became a full pass, or {@code null}
     * @param parseReuse     what the base cache answered about the files this pass read (E10)
     */
    public record GenerationReport(String mode, List<String> changed, List<String> affected,
                                   int emitted, int reused, String fallbackReason,
                                   ParseReuse parseReuse) {
    }

    /**
     * The parse-reuse counters of one pass (E10): the measurement the step's gate is stated in.
     *
     * <p>A <strong>warm</strong> pass over unchanged files reports {@code parses == 0} and its hits equal
     * to its file count; a one-file edit reports exactly one parse. They are reported rather than
     * asserted because a cache that silently stopped working looks exactly like one that works — which is
     * the failure DEC-041's acceptance criteria exist to make visible.</p>
     *
     * @param parses    files this pass read through the parser
     * @param hits      files whose stored facts described their current content
     * @param statHits  of the hits, those decided by a `stat` alone — no read and no hash
     * @param misses    files with no usable entry, so a parse was the only answer
     * @param fallbacks of the misses, files whose entry WAS current but could not supply a fact the view
     *                  needs — the reason is printed once per file, and every one of them is a fact
     *                  DEC-041's base layer does not hold
     */
    public record ParseReuse(int parses, int hits, int statHits, int misses, int fallbacks) {

        /** The counters of a run that parsed nothing because it ran no pass at all. */
        public static ParseReuse none() {
            return new ParseReuse(0, 0, 0, 0, 0);
        }
    }

    /**
     * Writes the converter manifest — DEC-006 (accepted 2026-10-08), plan step 6.4 — into the module's
     * <strong>tracked</strong> {@code .jcodebuddy/conf/}.
     *
     * <p>Where it goes is a rule rather than taste: DEC-026 puts every pass output in the derived, ignored
     * {@code metadata/}, but this step's gate asks for a manifest that is <em>generated <b>and committed</b></em>, and
     * {@code conf/} is the one per-module subtree that is tracked precisely because its contents must survive a clone.
     * A manifest records which converter requirements a project's mapping has, which is a fact about the project that a
     * reviewer should see in a diff — a converter that disappears because a field's type changed is exactly the change
     * this file exists to make visible.</p>
     *
     * <p><strong>Nothing is written when nothing was resolved</strong>, so a module with no mapper requests gains no
     * empty file on every pass — the common case costs nothing, and the file's presence means "this project maps views
     * and here is what that costs".</p>
     */
    private static void writeConverterManifest(Path outputDir) throws IOException {
        if (typeDivergences.isEmpty() || outputDir == null) {
            return;
        }
        Path jcodebuddy = null;
        for (Path at = outputDir.toAbsolutePath(); at != null; at = at.getParent()) {
            if (at.getFileName() != null && ".jcodebuddy".equals(at.getFileName().toString())) {
                jcodebuddy = at;
                break;
            }
        }
        if (jcodebuddy == null) {
            // An output directory outside a module's `.jcodebuddy/` is a caller's own layout: a manifest has no home
            // there, and inventing one would put a tracked-looking file in a directory nobody tracks.
            return;
        }
        Path conf = jcodebuddy.resolve("conf");
        Files.createDirectories(conf);
        Files.writeString(conf.resolve("converters.json"), renderConverterManifest());
    }

    /**
     * The manifest's text: the document format DEC-026's readers already expect, with the pair list plus the counts a
     * reviewer scans first.
     *
     * <p><strong>Ordering is part of the format.</strong> Pairs are sorted by source type, then target type, then
     * location. The manifest is compared byte-for-byte with a committed copy (plan step 6.9), so the same set of pairs
     * must render the same bytes whatever order the mappers happened to resolve them in; "the order the pass saw them"
     * was the earlier behaviour and could not support that comparison.</p>
     */
    private static String renderConverterManifest() {
        java.util.List<hr.hrg.hipster.entity.tooling.meta.TypeDivergence> ordered =
                new java.util.ArrayList<>(typeDivergences);
        ordered.sort(java.util.Comparator
                .comparing(hr.hrg.hipster.entity.tooling.meta.TypeDivergence::sourceType)
                .thenComparing(hr.hrg.hipster.entity.tooling.meta.TypeDivergence::targetType)
                .thenComparing(hr.hrg.hipster.entity.tooling.meta.TypeDivergence::location));
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"generator\": \"").append(EntityMetadataGenerator.class.getName()).append("\",\n");
        long required = ordered.stream()
                .filter(hr.hrg.hipster.entity.tooling.meta.TypeDivergence::converterRequired).count();
        sb.append("  \"pairs\": ").append(ordered.size()).append(",\n");
        sb.append("  \"convertersRequired\": ").append(required).append(",\n");
        sb.append("  \"resolved\": [\n");
        for (int i = 0; i < ordered.size(); i++) {
            var pair = ordered.get(i);
            sb.append("    {\"source\": \"").append(jsonEscape(pair.sourceType()))
                    .append("\", \"target\": \"").append(jsonEscape(pair.targetType()))
                    .append("\", \"location\": \"").append(jsonEscape(pair.location()))
                    .append("\", \"converterRequired\": ").append(pair.converterRequired())
                    .append(", \"reason\": \"").append(jsonEscape(pair.reason())).append("\"}")
                    .append(i + 1 < ordered.size() ? "," : "")
                    .append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** A JSON string's body, so a type or a reason cannot break the manifest this class writes by hand. */
    private static String jsonEscape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * Every source/target type pair this pass resolved, in the order it resolved them — DEC-006 (accepted 2026-10-08,
     * plan step 6.4).
     *
     * <p>Collected per pass, because converter <em>coverage</em> is a property of one pass's mapping: the list is what
     * the converter manifest is rendered from, and what a caller can assert without parsing the divergence report's
     * prose. Entries carry both outcomes — a pair that needed no converter is coverage too (see
     * {@link hr.hrg.hipster.entity.tooling.meta.TypeDivergence}).</p>
     */
    private static final java.util.List<hr.hrg.hipster.entity.tooling.meta.TypeDivergence> typeDivergences =
            new java.util.ArrayList<>();

    /** The pairs this pass resolved, in order; empty until a pass that has mapper requests resolves them. */
    public static java.util.List<hr.hrg.hipster.entity.tooling.meta.TypeDivergence> typeDivergences() {
        return java.util.List.copyOf(typeDivergences);
    }

    /** Records one resolved pair; called by the mapper generator, which is the only place that resolves them. */
    static void noteTypeDivergence(hr.hrg.hipster.entity.tooling.meta.TypeDivergence divergence) {
        typeDivergences.add(divergence);
    }

    private static GenerationReport generateInternal(Path sourceRoot, Path outputDir, Path javaOutputRoot,
                                                     DivergenceReporter divergences, Set<String> changedPaths)
            throws IOException {
        // Before the first write, and before anything is parsed: generated source must never land in
        // a module's metadata root, whatever entry point asked for it.
        rejectJavaOutputUnderJcodebuddy(javaOutputRoot);
        Map<String, InterfaceInfo> interfaceMap = new HashMap<>();

        // The base every recorded source path is relative to: the MODULE that holds the sources, not
        // the project above it. In a multi-module build the module is what a consumer resolves against
        // — it is also where that module's own `.jcodebuddy/` output lives (DEC-026) — so a
        // project-relative path would be wrong in every module but one. Resolved once, here, because
        // both the walk below and a reader of the JSON need the same answer.
        Path moduleRoot = resolveModuleRoot(sourceRoot, outputDir);

        // The module's class index (DEC-029): one row per type the module compiles, keyed by its fully
        // qualified name, carrying the declaring file's path and content identity and the type's kind and
        // modifiers. Every document this pass writes names its files by an FQN that resolves here, which
        // is what keeps a path from being repeated once per location — and it is why the index has to be
        // complete before the first document is written, i.e. why the writes moved to the end of the pass
        // (§ 4.5). The previous table is read first so a row whose content did not change keeps the
        // instant its checksum was calculated at, and so the pass can report what changed for free.
        // A missing table is the normal state of a first pass, not a diagnostic: the previous table is an
        // optimisation (it carries the timestamp of content that did not change), and its absence only
        // means every row is stamped now. A table that is *present but unusable* is different — it means a
        // stale or unknown revision is on disk — and that is reported below.
        Path classIndexFile = ClassIndex.Readers.defaultIndexFile(moduleRoot);
        List<String> indexProblems = new ArrayList<>();
        ClassIndex previousIndex = Files.isRegularFile(classIndexFile)
                ? ClassIndex.read(classIndexFile, outputDir, moduleRoot, sourceRoot, indexProblems)
                : null;
        ClassIndex classIndex = ClassIndex.forPass(outputDir, moduleRoot, sourceRoot)
                .merge(previousIndex);
        // The table is this pass's projection of the base entries (DEC-041 D8), so the rules that need an
        // interface's MEMBERS can ask it instead of a syntax tree — which is what lets a view
        // reconstructed from its entry answer the same question a parsed one does (E10).
        activeClassIndex = classIndex;
        // The detail the emission loop produces per view, keyed by the view's qualified name. Each view
        // is emitted exactly once for the whole pass (the `alreadyFound` set below), so the key is
        // unique; a view skipped by the `--packages` filter gets an empty detail, which is the honest
        // answer to "what did this pass produce for it".
        Map<String, MetadataLocations.Detail> detailByView = new LinkedHashMap<>();
        // The documents are assembled in the marker loop but written after it, because an id cannot be
        // resolved until the index is complete and the index cannot be complete until every artifact
        // exists. Writing the JSON first would force either a second pass over the emitters or a second
        // source scan, which is exactly what this change deletes.
        List<EntityMeta> pendingDocuments = new ArrayList<>();

        // E4's selection state. `changedPaths` is source-root-relative (the fs-meta state is scanned
        // there); the class index is module-relative, so a changed path is translated once below.
        boolean full = changedPaths == null;
        String fallbackReason = null;
        Set<String> changedFqns = new java.util.TreeSet<>();
        Set<String> affectedKeys = new LinkedHashSet<>();
        List<String> affectedNames = new ArrayList<>();
        Set<String> generatedPaths = new HashSet<>();
        int totalViews = 0;
        int emittedCount = 0;

        // Pass 1: every file's facts — parsed, or reconstructed from its base entry (E10).
        //
        // The unit of reuse is the file, which is the unit DEC-041 defines: `MetadataCache.entryFor`
        // decides from the file's own content hash whether the facts stored for it still describe it,
        // and a miss is the only thing that costs a parse. A cache is an optimisation and nothing else,
        // so every branch that cannot answer from the entry parses instead — the answer is the same
        // either way, and only the work differs.
        //
        // Reading an interface is still deferred to pass 2 because a property's type may be declared in a
        // file this walk has not reached yet, and the resolution that needs is against the whole source
        // set (plan.dsflash § 8.2/3.6).
        List<ParsedUnit> units = new ArrayList<>();
        // One entry per file whose facts were reused. Its source text is kept because the base layer
        // stores RANGES, not text (DEC-041 D2): a nested record's components and a discriminator's
        // literal are recovered by slicing the file at the range the entry recorded, and the checksum
        // the cache already matched is what makes the slice trustworthy.
        List<FileMetadata> reusedEntries = new ArrayList<>();
        Map<String, String> reusedSourceByPath = new LinkedHashMap<>();
        // The type-parameter names the REUSED files declare, decoded from their recorded declaration
        // ranges as each file is reused. They are unioned with the parsed units' names below, because the
        // pass-wide set must describe the whole source set whether a file was read as a tree or
        // reconstructed from its entry — a name missing from it turns a bare type into `<Name>.class`.
        Set<String> decodedTypeParameterNames = new LinkedHashSet<>();
        // Files the parse path could not read cleanly. Collected rather than reported inline so the
        // report is emitted once per file, not once per marker iteration — and collected at all
        // because the silent version of this skip is the failure F-23 records: an unparseable file
        // contributes no interfaces and no declared types, so the pass produces a PARTIAL tree with
        // no error and the only symptom is an absent file in a diff.
        List<String> unparsedFiles = new ArrayList<>();
        // The parse counters this step's gate is measured by: a warm pass over unchanged files must
        // report zero parses, and one edit must report exactly one. They are printed at the end of the
        // pass and written to the run record, so the claim is a measurement rather than a description.
        // Counters the walk increments from a lambda, read once it finishes.
        java.util.concurrent.atomic.AtomicInteger parsedCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger fallbackCount = new java.util.concurrent.atomic.AtomicInteger();
        MetadataCache cache = MetadataCache.beside(outputDir);
        // The one lister (P0 of the central-source-access plan): the same answer every pass in this reactor
        // gives — build output, tool output and the tree's .gitignore exclusions applied, sorted by path
        // (the old walk was unordered, so report lines could reorder between runs).
        SourceLister.javaFiles(sourceRoot)
                .forEach(filePath -> {
                    try {
                        String unitPath = moduleRelativePath(moduleRoot, filePath);
                        String source = Files.readString(filePath);
                        FileMetadata entry = cache.entryFor(unitPath, filePath, indexProblems);
                        // An entry is reused only when every view fact it must supply can be reached
                        // from what it stores — a stored field, or a range pointing at the file. When it
                        // cannot, the file is parsed (the safe direction) and the reason counted, so a
                        // project whose sources use a shape the base layer does not hold still gets the
                        // right answer and a visible reason.
                        //
                        // The check also answers which type-parameter names the file declares, decoded
                        // from its own declaration ranges: a decidable answer is the file's contribution
                        // to the pass-wide set below, and an undecidable one is a parse (the names are then
                        // the parser's to supply).
                        ReuseCheck reuseCheck = entry == null ? null : checkReuse(entry, source);
                        if (entry != null && reuseCheck.reusable()) {
                            reusedEntries.add(entry);
                            reusedSourceByPath.put(unitPath, source);
                            decodedTypeParameterNames.addAll(reuseCheck.typeParameters());
                            if (entry.generated()) {
                                generatedPaths.add(unitPath);
                            }
                            if (ClassIndex.isModuleRelative(unitPath)) {
                                classIndex.addFile(unitPath);
                                classIndex.absorb(entry);
                            }
                            return;
                        }
                        if (entry != null) {
                            fallbackCount.incrementAndGet();
                            System.out.println("[parse] " + unitPath + ": parsed because " + reuseCheck.problem());
                        }
                        parsedCount.incrementAndGet();
                        SourceReader.Read read = SourceReader.readText(source);
                        if (!read.readable()) {
                            // Fail safe: the file contributes nothing, and the report says which one.
                            unparsedFiles.add(sourceRoot.relativize(filePath).toString().replace('\\', '/'));
                            return;
                        }
                        J.CompilationUnit cu = read.unit();
                        parsedCompilationUnits.add(cu);

                        String packageName = TreeQueries.packageName(cu);
                        // The declaring unit's import table, carried to the property reader because that
                        // is the only place a type name can be resolved correctly: an inherited accessor's
                        // declared type comes from its own supertype's source, so resolving a whole view's
                        // property list against the view's own imports would attribute the wrong imports
                        // to it (plan.dsflash § 8.2/3.6).
                        //
                        // The unit's module-relative path travels with it for the same reason: the JSON
                        // records where each class and each accessor is declared, and only the walk knows
                        // the file a declaration came from (DEC-027's amendment).
                        boolean generated = isGeneratedSource(source);
                        if (generated) {
                            generatedPaths.add(unitPath);
                        }
                        // Every file the pass read is named by the class index, before its types are
                        // known: a file that declares no type (a package-info.java) or could not be read
                        // is then reported rather than silently absent from the pass's own record. A file
                        // the pass indexed but did not register would have no FQN, and the writer would
                        // fail loudly rather than write a path into a document.
                        if (ClassIndex.isModuleRelative(unitPath)) {
                            classIndex.addFile(unitPath);
                            // One entry for the file, and the table is a PROJECTION of it (DEC-041 D8):
                            // the entry is stored for the next pass and absorbed into this pass's table,
                            // so a parsed file and a reused one leave the index in exactly the same state
                            // — rows that carry the checksum of the revision they describe. That checksum
                            // is what lets a later step notice that this pass rewrote the file.
                            FileMetadata parsedEntry = FileMetadata.of(unitPath, ContentHash.of(filePath),
                                    Files.size(filePath), Files.getLastModifiedTime(filePath).toMillis(),
                                    generated, ClassIndex.factsOf(cu, source),
                                    TreeQueries.importLines(cu));
                            cache.store(parsedEntry, indexProblems);
                            classIndex.absorb(parsedEntry);
                        }
                        units.add(new ParsedUnit(packageName, importTableOf(cu), cu, unitPath, source));

                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });

        // The pass-wide type index. Only the declaring package can disambiguate an unimported simple
        // name, so the index is consulted with the accessor's own package, never the view's. Built from
        // the completed table rather than from the parsed units, because a reconstructed file's types
        // are in the table too and a cached view's accessor may name one of them.
        int parsedFiles = parsedCount.get();
        int fallbackFiles = fallbackCount.get();
        Map<String, List<String>> declaredTypes = declaredTypesBySimpleName(classIndex.rows());

        // The same import tables, keyed by the file they belong to, for the input-set writer (E3). A
        // property's source path is its declaring file, so a view inheriting an accessor from another
        // package resolves that accessor's types against the declaring unit, not the view's.
        Map<String, Map<String, String>> importTablesByPath = new HashMap<>();
        for (ParsedUnit unit : units) {
            importTablesByPath.put(unit.sourcePath(), unit.importTable());
        }
        for (FileMetadata entry : reusedEntries) {
            importTablesByPath.put(entry.path(), importTableOf(entry.imports()));
        }

        // The pass's type-parameter index (follow-up plan § 2.1): computed from the units just parsed, so a
        // bare name that is a type parameter is recognized without a hand-maintained list — `ID` was
        // special-cased by name, and a list of one is the shape that produced F-43 — and then UNIONED with
        // the names decoded from the reused files' declaration ranges. The union is what makes a warm pass
        // resolve a bare name exactly as a cold pass over the same tree does: a file the parse path would
        // have contributed names from is either parsed (so `TreeQueries` counts it) or reused (so its
        // decoded set is added here), never neither. A file whose decode was undecidable was parsed for
        // exactly this reason (see `checkReuse`).
        Set<String> parsedTypeParameterNames = TypeLiterals.typeParameterNames(
                units.stream().map(ParsedUnit::cu).toList());
        if (decodedTypeParameterNames.isEmpty()) {
            typeParameterNames = parsedTypeParameterNames;
        } else {
            Set<String> allTypeParameterNames = new LinkedHashSet<>(parsedTypeParameterNames);
            allTypeParameterNames.addAll(decodedTypeParameterNames);
            typeParameterNames = allTypeParameterNames;
        }


        // E4: turn the change list into class-index FQNs before any emitter can run. An add/delete/rename
        // already fell back in E2; a generated file or a path with no type is also a full pass here,
        // because the class index cannot attribute it to a view without guessing.
        if (!full) {
            for (String changed : changedPaths) {
                String moduleRelative = classIndex.byPath(changed).isEmpty()
                        ? moduleRelativePath(moduleRoot, sourceRoot.resolve(changed))
                        : changed;
                if (generatedPaths.contains(moduleRelative)) {
                    full = true;
                    fallbackReason = "a generated source file changed: " + changed;
                    break;
                }
                List<ClassRecord> rows = classIndex.byPath(moduleRelative);
                if (rows.isEmpty()) {
                    full = true;
                    fallbackReason = "the changed file has no class-index row: " + changed;
                    break;
                }
                for (ClassRecord row : rows) {
                    changedFqns.add(row.fqn());
                }
                if (changedFqns.isEmpty()) {
                    full = true;
                    fallbackReason = "the changed file has no type FQN: " + changed;
                    break;
                }
            }
        }

        // Pass 2: read every interface the pass parsed.
        for (ParsedUnit unit : units) {
            String packageName = unit.packageName();
            Map<String, String> importTable = unit.importTable();
            // `typesWithEnclosing`, not `interfaces`: discovery must skip nested declarations, and the
            // LST gives a node no way back to its parent — so the ancestry is captured during traversal
            // rather than read off the node afterwards (MIGRATION-CAVEATS.md § 1.4).
            for (TreeQueries.EnclosedType enclosed : TreeQueries.typesWithEnclosing(unit.cu())) {
                J.ClassDeclaration decl = enclosed.declaration();
                if (decl.getKind() != J.ClassDeclaration.Kind.Type.Interface) {
                    continue;
                }
                // Discovery never descends into a nested type of a view file (§ 4.5/G8
                // rule 2): the generator's own emitted nested Write/tracking surfaces
                // must not become a discovery input on the next pass.
                if (isNested(enclosed.enclosing())) {
                    continue;
                }

                InterfaceInfo info = new InterfaceInfo(
                        packageName,
                        decl.getSimpleName(),
                        // The written form, type arguments included: `Identifiable<Long>` is what tells a
                        // markerless view its id type, and `supertypeNames` has already discarded it.
                        TreeQueries.supertypeTexts(decl),
                        TreeQueries.methodsOf(decl).stream()
                                .filter(EntityMetadataGenerator::isFieldAccessor)
                                .map(method -> parseProperty(method, packageName, importTable, declaredTypes,
                                        unit.sourcePath(), unit.source(), decl.getSimpleName()))
                                .collect(Collectors.toList()),
                        parseViewAnnotation(decl),
                        parseEntityBaseIdType(decl),
                        // `getBegin().line`, annotations included — NOT the name line and not the
                        // class-index line. The two differ for every annotated view, and this one is the
                        // recorded metadata contract (TreeQueries.declarationLineOf).
                        TreeQueries.declarationLineOfChained(decl,
                                enclosed.enclosing().stream().map(J.ClassDeclaration::getSimpleName).toList(),
                                unit.source()),
                        nestedRecordComponents(decl),
                        decl.hasModifier(J.Modifier.Type.Public),
                        decl,
                        unit.sourcePath()
                );
                interfaceMap.put(getQualifiedName(packageName, info.name()), info);
            }
        }

        // Pass 2b: every interface whose file was reused — reconstructed from its base entry.
        //
        // The reconstruction produces the SAME InterfaceInfo the parse path produces, from the facts
        // DEC-041 stores plus the ranges it stores instead of text. It cannot invent a fact: anything it
        // cannot read faithfully made the walk parse the file instead (`cannotReconstruct`), so a view
        // here has every fact its emitters ask for. The only components that differ are the two that
        // only a syntax tree can hold — `declaration` is null, and the discriminator (a method body) is
        // resolved below from `reusedDiscriminatorCandidates`.
        Map<String, List<Discriminator>> reusedDiscriminatorCandidates = new LinkedHashMap<>();
        for (FileMetadata entry : reusedEntries) {
            String source = reusedSourceByPath.get(entry.path());
            for (ClassRecord row : entry.types()) {
                if (!"interface".equals(row.kind()) || row.depth() != 0) {
                    continue;
                }
                InterfaceInfo info = reconstructInterface(entry, row, source, declaredTypes,
                        reusedDiscriminatorCandidates);
                interfaceMap.put(getQualifiedName(info.packageName(), info.name()), info);
            }
        }

        // A cached view's discriminator, resolved once the whole interface map exists: whether a
        // literal-carrying `default` accessor is the family's discriminator depends on an accessor a
        // MARKER declares, and that marker may be in another file and therefore in another entry.
        activeDiscriminators = resolveReconstructedDiscriminators(reusedDiscriminatorCandidates,
                interfaceMap);

        // Sorted, so two runs over the same tree visit the markers in the same order. A HashMap here
        // made the pass order depend on hash iteration: the SAME view can be claimed by more than one
        // marker (the discovery predicate's `@View` half admits an annotated view to every marker's
        // list), and the pass-wide dedup below means the first claim wins — so an unstable order
        // produced byte-different output on different runs. That is what made the example's
        // `PersonSummary_.id` alternate between `Long.class` (the real marker's type) and
        // `Object.class` (the doc-sample `Auditable<ID>` marker's type parameter) from run to run.
        Map<String, List<InterfaceInfo>> packageToMarkers = new java.util.TreeMap<>();



        // A marker is an interface that reaches `EntityBase` WITHOUT passing through another marker.
        // That is the precise reading of "the package's marker" (§ 4.5/G8 rule 0), and it is what
        // makes the example's `PaymentMethod extends PaymentMethodEntity extends EntityBase<Long>` a
        // marker root rather than a view. Testing only the DIRECT `extends` clause classified
        // `PaymentMethod` as a view, so the generator emitted a `PaymentMethod_` carrying none of the
        // discriminator wiring the hand-written root provides, and the polymorphic family lost its
        // hand-off (§ 9/4.9). Testing mere reachability would be too broad the other way: it would
        // make every entity view a marker and hide all of them from discovery.
        List<InterfaceInfo> markers = interfaceMap.values().stream()
                .filter(info -> isMarkerEntityOrRoot(info, interfaceMap))
                .toList();

        // The polymorphic families a patch can address: a marker root, its concrete builder-level views with
        // a Write, and the discriminator each one declares. Computed before the emission loop so the
        // dispatchers can be written once, after every member's own applier exists.
        List<ViewPatchApplierGenerator.Family> applierFamilies = generatePatchAppliers
                ? patchFamilies(interfaceMap, moduleRoot)
                : List.of();

        for (InterfaceInfo info : markers) {
            boolean derivedFromAnotherMarker = markers.stream()
                    .anyMatch(other -> other != info && isDerivedFrom(info, other, interfaceMap));
            if (!derivedFromAnotherMarker) {
                packageToMarkers.computeIfAbsent(info.packageName(), __ -> new ArrayList<>()).add(info);
            }
        }

        // Every view this pass emitted, keyed by simple name and by qualified name. The mapper phase
        // runs after the marker loop because a mapping is a relationship BETWEEN views, which may live
        // under different markers; the registry is also what makes a mapper reference only
        // materializations that actually exist — a view filtered out by the `packages` knob is absent
        // here, so a request naming it is reported rather than half-generated.
        Map<String, ViewMapperGenerator.ViewRef> emittedViews = new LinkedHashMap<>();

        // § 11/6.5's precondition: which of this project's views are generated at a tracking level.
        // Collected once, before the marker loop, because a nested tracked field can live in a
        // different package (and under a different marker) than the view that holds it.
        Map<String, TrackableType> trackableTypes = collectTrackableTypes(interfaceMap);
        // Views the author annotated but did not give a tracking level. Only these are worth telling
        // about: a nested view the author never asked to track is the normal case.
        Set<String> nonTrackableViewNames = interfaceMap.values().stream()
                .filter(info -> info.view() != null && !trackableTypes.containsKey(info.name()))
                .map(InterfaceInfo::name)
                .collect(Collectors.toSet());

        // One emission per view for the WHOLE pass, not per marker. The discovery predicate's `@View`
        // half admits an annotated view to every marker's list — `PersonSummary` carries `@View`, so it
        // is claimed both by `person.entity.Person` (its real marker, id type `Long`) and by
        // `example.Auditable` (id type the type parameter `ID`). With the set scoped to the marker loop
        // the same file was emitted twice, once per marker, from two different property lists, and the
        // last write won. The comment further down has always said "one emission per view, even when
        // two markers apply"; this is that rule actually implemented. Together with the sorted marker
        // order above, the winner is now stable rather than hash-order dependent.
        Set<String> alreadyFound = new HashSet<>();

        for (List<InterfaceInfo> roots : packageToMarkers.values()) {
            if (System.getProperty("hipster.traceMarkers") != null) {
                System.out.println("TM roots=" + roots.stream()
                        .map(r -> r.packageName() + "." + r.name()).toList());
            }
            for (InterfaceInfo marker : roots) {
                String entityName = marker.name().endsWith("Entity") ? marker.name().substring(0, marker.name().length() - 6) : marker.name();

                // The view predicate is marker-derivation **or** a @View annotation (plan.dsflash
                // § 4.5/G8 rule 0). The @View half is not decoration: `PersonCreateForm` carries a
                // bare @View and extends nothing marker-derived, so a marker-only predicate
                // silently excludes it and the `PersonCreateForm_` the plan expects is never
                // emitted.
                //
                // The @View half is additionally restricted to a view that actually reaches an
                // entity root: an `@View`-annotated interface with no path to `EntityBase` has no
                // ordinals, no identity and no `ViewMeta` type arguments, so the array-backed
                // creator the metadata enum would otherwise emit cannot typecheck. The live cases
                // are the example's documentation samples (`person.iface.Person`,
                // `person.record.Person`), which § 4.3/X3 keeps OUT of the generator's scan
                // precisely because they are tutorial narrative. Requiring an entity root makes the
                // predicate right on its own merits, so the doc samples stay inert even when the
                // `packages` filter is not applied.
                // Predicate: marker-derivation **OR** a @View annotation, exactly as § 4.5/G8 rule 0
                // states. The two halves must be composed with OR and neither may require the
                // other: `PersonCreateForm` is a live view that extends NOTHING, so requiring
                // marker-derivation of an annotated view would drop precisely the view the @View
                // seed exists to find. Symmetrically, requiring an entity root of an annotated view
                // would drop it too, because it has no supertypes at all.
                //
                // What the entity-root requirement is actually for is the *doc samples*, and they are
                // already excluded twice over: `person.iface.Person` is package-private (and cannot
                // carry a public generated type), and X3's `packages` knob keeps both sample
                // packages out of generation. So it is not expressed here — an earlier revision did,
                // and it silently removed `PersonCreateForm_` from the census.
                // `alreadyFound` is hoisted above the marker loop on purpose: see the note there. A set
                // scoped to this loop made the same view emit once per marker that claimed it.
                // Every entity marker is excluded, not just the one being iterated. A marker derives
                // from `EntityBase` itself, so from another marker's point of view it looks like a
                // derived view — the example's `PaymentMethod` (a marker in its own package) showed
                // up in the view lists of both `example.Auditable` and `person.entity.Person`, which
                // generated a `PaymentMethod_` with none of its hand-written discriminator wiring.
                // § 4.5/G8 rule 0 says the marker is not a view; that is a property of the type, not
                // of the loop.
                Set<String> markerNames = markers.stream()
                        .map(m -> getQualifiedName(m.packageName(), m.name()))
                        .collect(Collectors.toSet());
                List<ViewMeta> views = interfaceMap.values().stream()
                        .filter(i -> !markerNames.contains(getQualifiedName(i.packageName(), i.name())))
                        .filter(i -> !isFrameworkSurface(i))
                        // A package-private interface cannot carry a public generated type, and the
                        // emitted metadata enum is public.
                        .filter(InterfaceInfo::isPublic)
                        // The `@View` half exists because `PersonCreateForm` carries a bare @View and
                        // extends nothing marker-derived, so a marker-only predicate would drop
                        // precisely the view the seed is for. Taken literally it also admitted a view
                        // that *is* marker-derived to EVERY marker's list — `PersonSummary` derives
                        // from `person.entity.Person`, so it was also claimed by `example.Auditable`,
                        // and under that marker its inherited `id` resolved to `Auditable`'s type
                        // parameter instead of `Long`. Which one won depended on marker order.
                        //
                        // The refinement: an annotated view is a fallback candidate only when NO marker
                        // claims it by derivation. A view with a real marker always belongs to that
                        // marker. A view with no marker at all is still generated exactly once — the
                        // pass-wide dedup takes the first marker in sorted package order, and such a
                        // view has no entity root, so no proxy and no id contract is involved.
                        .filter(i -> isDerivedFrom(i, marker, interfaceMap)
                                || (i.view() != null && markers.stream()
                                        .noneMatch(other -> isDerivedFrom(i, other, interfaceMap))))
                        .filter(i -> {
                            // One emission per view for the whole pass (§ 4.5/G8): see the hoisted
                            // `alreadyFound`. A set scoped to this loop emitted the same file once per
                            // claiming marker, from different property lists, and the last write won.
                            return alreadyFound.add(getQualifiedName(i.packageName(), i.name()));
                        })
                        .map(i -> new ViewMeta(i.name(), i.extendsTypes(),
                                i.view() == null ? GenLevel.META : i.view().gen(),
                                i.view() == null ? "" : i.view().discriminatorField(),
                                i.view() == null ? List.of() : i.view().addons(),
                                i.view() != null && i.view().dto(),
                                i.properties(), i.lineNumber(), i.sourcePath()))
                        .collect(Collectors.toList());

                // The per-view property lists the marker-level union is built from, keyed exactly as the
                // union has always looked a view up. Collected here so the union does not compute
                // `collectViewProperties` a second time — which would report every unusable constraint
                // and every dropped type parameter twice (§ 4.5 trap c, § 4.8).
                Map<String, List<Property>> unionPropertiesByView = new LinkedHashMap<>();

                if (!full) {
                    // The pre-emission model has no artifact inventory yet, and does not need one: a view's
                    // source inputs are what decide whether it is affected. Generated-file changes already
                    // forced a full pass above.
                    EntityMeta pre = new EntityMeta(entityName, marker.packageName(), marker.name(),
                            marker.entityBaseIdType(), views, List.of(), marker.sourcePath(),
                            markerLineOf(marker));
                    Map<String, ViewInputs.Inputs> inputs = ViewInputs.collect(pre, interfaceMap, classIndex,
                            importTablesByPath, mapperRequests, mergeRequests, divergences);
                    for (ViewMeta view : views) {
                        ViewInputs.Inputs viewInputs = inputs.get(ViewInputs.key(view));
                        boolean hit = viewInputs == null || !viewInputs.resolved()
                                || viewInputs.inputs().stream().anyMatch(changedFqns::contains);
                        if (hit) {
                            affectedKeys.add(ViewInputs.key(view));
                            InterfaceInfo info = ViewInputs.infoOf(interfaceMap, view);
                            String pkg = info != null ? info.packageName() : marker.packageName();
                            affectedNames.add(getQualifiedName(pkg, view.name()));
                            affectedNames.add(view.name());
                        }
                    }
                }

                for (ViewMeta view : views) {
                    InterfaceInfo viewInfo = findViewInfo(interfaceMap, marker.packageName(), view.name());
                    List<Property> fullProperties = collectViewProperties(viewInfo, marker, interfaceMap);
                    // The generated file goes into the package the VIEW actually lives in, not the
                    // marker's: a view may be declared in a different package from its entity
                    // marker (the example's `person.entity.PersonAuditable` is marker-derived from
                    // `example.Auditable`), and the emitted META references the view as a class
                    // literal. Using the marker's package produced `example.PersonAuditable_`
                    // referring to a non-existent `example.PersonAuditable`.
                    String viewPackage = viewInfo != null ? viewInfo.packageName() : marker.packageName();
                    // X3's `packages` knob filters GENERATION, not indexing: a view outside the
                    // filter emits nothing, but every source was still indexed, so its supertypes
                    // and addons resolved.
                    if (!isGenerationTarget(viewPackage)) {
                        continue;
                    }
                    totalViews++;
                    boolean emit = full || affectedKeys.contains(ViewInputs.key(view));
                    if (emit) {
                        emittedCount++;
                    }

                    // The materialization is chosen from the resolved GenLevel, never hardcoded
                    // (§ 8.5/3.13). Level order: META < RECORD < WRITABLE < BUILDER <
                    // BUILDER_TRACKED < BUILDER_ALL, so each step is a superset of the one below.
                    boolean wantsRecord = view.gen() != GenLevel.META && view.gen() != GenLevel.WRITABLE;
                    boolean wantsTrackingBuilder =
                            view.gen() == GenLevel.BUILDER_TRACKED || view.gen() == GenLevel.BUILDER_ALL;

                    // R1: a field's ordinal is defined by the field enum's constant order, not by the
                    // interface's declaration order, and the two diverge as soon as a constant is
                    // retired. Everything that maps a field to an ordinal — the builders' mutable
                    // fields and setters, the record's components, the JDBC binder's ORDINALS — is
                    // driven by this list. The field ENUM itself keeps the declaration-ordered
                    // accessors, because the ledger planner is the thing that decides where the
                    // tombstones go.
                    // § 12.3/7.9–7.12: the constraints are filtered ONCE, before anything is emitted, so
                    // a constraint that cannot be honoured is reported exactly once and appears in no
                    // artifact. Filtering the declaration-ordered list first and deriving the ledger
                    // order from it afterwards keeps the record, the builders and the validator from
                    // disagreeing about which constraints exist.
                    fullProperties = ValidationGenerator.reportAndFilter(view.name(), fullProperties,
                            divergences);
                    LedgerOrder ledger = ledgerOrderedProperties(
                            javaOutputRoot, viewPackage, view.name(), fullProperties);
                    List<Property> ordinalProperties = ledger.fields();
                    // The union's own input, looked up the way `collectEntityFields` has always looked a
                    // view up — the marker's package first. When the view really is in that package the
                    // two lookups are the same object, so the list is shared rather than recomputed.
                    String unionKey = getQualifiedName(marker.packageName(), view.name());
                    InterfaceInfo unionInfo = interfaceMap.get(unionKey);
                    unionPropertiesByView.put(unionKey, unionInfo == viewInfo
                            ? fullProperties
                            : collectViewProperties(unionInfo, marker, interfaceMap));

                    // § 8.4/3.10: if the view already declares a matching nested record, do NOT emit
                    // a second one — target it from create() instead.
                    List<String> nestedComponents = nestedRecordComponents(viewInfo, interfaceMap);
                    boolean nestedRecordUsable = ViewRecordGenerator.hasNestedRecord(
                            nestedComponents, ordinalProperties.stream().map(Property::name).toList());
                    if (nestedRecordUsable) {
                        divergences.report("nested_record_reused",
                                viewPackage + "." + view.name(),
                                "the view declares a nested record whose components match the field order",
                                nestedComponents.toString(),
                                "no top-level record is emitted; create() targets the nested one",
                                "keep the nested record in sync with the field enum");
                    }

                    // The array-backed read proxy needs the view to be an `EntityBase`, because
                    // `createRead`'s type parameter is bound by `EntityBase<ID>`. A view discovered
                    // by the @View seed need not extend anything at all — `PersonCreateForm`, the
                    // live case, extends nothing — so for such a view the creator must be a concrete
                    // record rather than a proxy. That is also the honest reading of the level
                    // ladder: a view with no entity root has no array contract to be proxied over.
                    boolean hasEntityRoot = reachesEntityRoot(viewInfo, interfaceMap)
                            || isDerivedFromMarker(viewInfo, marker, interfaceMap);

                    String creatorBody;
                    if (!emit) {
                        creatorBody = "";
                    } else if (wantsRecord || !hasEntityRoot) {
                        if (nestedRecordUsable) {
                            creatorBody = nestedRecordCreatorBody(view, ordinalProperties);
                        } else {
                            creatorBody = ViewRecordGenerator
                                    .generate(javaOutputRoot, viewPackage, view, ordinalProperties)
                                    .creatorBody();
                        }
                    } else {
                        creatorBody = proxyCreatorBody(view);
                    }

                    if (emit) {
                        generateViewPropertyEnum(javaOutputRoot, viewPackage, view, fullProperties,
                                creatorBody, divergences, viewInfo, interfaceMap);
                    }

                    if (emit && generateDtoProjections && view.dto()) {
                        // The read-projection writer (DEC-003/DEC-007, plan step 6.5): both halves are
                        // required — the pass opt-in and the view's own marker — so a project that never
                        // asks gains no Jackson dependency, and a marked view in a pass that did not ask
                        // stays untouched. The writer takes the DEVELOPER's view interface and calls its
                        // accessors, so no positional array is built on the way to JSON: that is the
                        // whole point, since a SQL row or a Mongo document is not a ViewReader.
                        ViewJsonGenerator.generate(javaOutputRoot, viewPackage, view, ordinalProperties,
                                divergences);
                    }
                    if (emit && generateAdapters) {
                        // DRAFT / EXPLORATION, and opt-in only: reached exclusively through
                        // `--adapters`. Generated adapters are ordinary committed Java in the view's
                        // own package (G5) and use java.sql only, so no JDBC driver or connection-pool
                        // dependency enters any library POM. The example project does not enable this.
                        // The reporter is passed in because these two files are written directly rather
                        // than through CooperativeCodegen, so a file frozen by `enabled:false` is skipped
                        // there and has to be announced here (DEC-018/DEC-021 § 6).
                        ViewAdapterGenerator.generate(javaOutputRoot, viewPackage, view, ordinalProperties,
                                divergences);
                    }
                    Path viewSource = view.sourcePath() == null || view.sourcePath().isBlank()
                            ? null
                            : moduleRoot.resolve(view.sourcePath());
                    if (emit && viewSource != null
                            && (view.gen() == GenLevel.BUILDER
                                    || view.gen() == GenLevel.BUILDER_TRACKED
                                    || view.gen() == GenLevel.BUILDER_ALL)
                            && Files.readString(viewSource).matches("(?s).*@(?:[\\w.]+\\.)?GenerateEntity\\b.*")) {
                        ViewWriteGenerator.generate(viewSource, view.name(), ordinalProperties);
                    }
                    if (emit && generatePatchAppliers
                            && (view.gen() == GenLevel.BUILDER
                                    || view.gen() == GenLevel.BUILDER_TRACKED
                                    || view.gen() == GenLevel.BUILDER_ALL)) {
                        // The inverse of the deep change serializer (DEC-048 section 2): a direct-call switch over
                        // the view's own writable fields, so a patch operation reaches a typed setter an IDE can
                        // navigate to. Off unless --patch-appliers asked for it, because the document is JSON. A
                        // builder level is REQUIRED because the applier writes through the view's own `Write`
                        // interface, which the developer declares (the example's `PersonSummary.Write` is the live
                        // case): emitting one for a view with no setters would emit code that cannot compile, and a
                        // view without them is already reported by ViewBuilderGenerator.reportMissingSetters.
                        // The view's own source is passed so the applier emits an arm only for the setters that
                        // interface DECLARES — a writable field it omits gets a `missing_setter` report instead of a
                        // call that would not compile. The view names are what let it tell a NESTED VIEW (whose leaves
                        // it hands to the child's own applier, with a writer the caller supplies) from a type it
                        // simply cannot convert: `trackableTypes` holds the views at a tracking level and
                        // `nonTrackableViewNames` the rest, so their union is every view this pass generated.
                        java.util.Set<String> viewNames = new java.util.LinkedHashSet<>(trackableTypes.keySet());
                        viewNames.addAll(nonTrackableViewNames);
                        // The applier's only writer route is `view.toBuilder()`, so the builder must actually
                        // implement the view's Write (DEC-048's amendment). A Write the builder cannot satisfy
                        // (a primitive accessor, a setter type mismatch) is reported and skipped rather than
                        // generating a class that calls a Write the builder does not implement.
                        if (!ViewBuilderGenerator.implementsWrite(view, ordinalProperties, viewSource, null)) {
                            divergences.report("patch_applier_without_builder_write", view.name(),
                                    "the view's Write cannot be implemented by its builder, so view.toBuilder() "
                                            + "is not a Write target",
                                    "incompatible Write/builder", "a Write whose setters match the builder's fields",
                                    "fix the Write or the field types, then regenerate");
                        } else {
                            ViewPatchApplierGenerator.generate(javaOutputRoot, viewPackage, view, viewSource,
                                    ViewPatchApplierGenerator.writableOf(ordinalProperties), viewNames, divergences);
                        }
                    }
                    if (emit && wantsTrackingBuilder) {
                        ViewTrackingBuilderGenerator.Result tracking = ViewTrackingBuilderGenerator.generate(
                                javaOutputRoot, viewPackage, view, ordinalProperties, trackableTypes,
                                nonTrackableViewNames, divergences);
                        ViewTrackingBuilderGenerator.addWrite(tracking.builderFile(), view.name(), viewSource);
                    }
                    // BUILDER and everything above it emit the plain builder as well. The ladder is
                    // cumulative (each level is a superset of the one below), so a level that
                    // includes tracking must not DROP the untracked builder a lower level provides —
                    // that is what the cumulative-ladder assertion in AllLevelsCompileTest checks,
                    // and BUILDER_ALL is documented as "both builders in one pass" (§ 8.6/3.17).
                    if (emit && (view.gen() == GenLevel.BUILDER
                            || view.gen() == GenLevel.BUILDER_TRACKED
                            || view.gen() == GenLevel.BUILDER_ALL)) {
                        ViewBuilderGenerator.generate(javaOutputRoot, viewPackage, view, ordinalProperties,
                                nestedRecordUsable, List.of(), divergences, viewSource);
                    }
                    // Plan step 7.3: keep what a merge request will need to re-emit this view's builders. A merge is
                    // between two views, and the partner may be resolved after this one, so the pass records the
                    // inputs now and applies the merges once every view is known - the same "after all views" shape
                    // the mapper requests already use.
                    if (emit) {
                        mergeModels.put(view.name(), new MergeModel(viewPackage, view, ordinalProperties,
                                nestedRecordUsable, trackableTypes, nonTrackableViewNames, wantsTrackingBuilder,
                                viewSource));
                        // § 8.2/G2 + § 8.6/3.17a: the two builder entry points are `default` methods on
                        // the VIEW interface — the one file the developer owns. The emitter recognises an
                        // existing method by shape and only writes when one is actually missing, so a
                        // hand-written pair (the example's) survives regeneration byte for byte. The view
                        // file is looked up under `sourceRoot`, not `javaOutputRoot`, because the view's
                        // interface is indexed input, not generated output.
                        ViewInterfaceGenerator.generate(sourceRoot, viewPackage, view.name(),
                                ViewInterfaceGenerator.entryPointsFor(view.gen(), view.name()), divergences);

                        // § 12.3/7.11: the imperative half of the validation contract. Emitted only when
                        // there is something mechanical to check, so an unconstrained view gains no file.
                        ValidationGenerator.generate(javaOutputRoot, viewPackage, view, ordinalProperties,
                                divergences);
                    }

                    // The mapper phase's catalogue entry (§ 12.2/7.5). `recordConstruction` is the only
                    // thing a mapper needs to know about the target's materialization, and it is known
                    // exactly here: a level that emits neither a nested nor a top-level record leaves it
                    // null, and the mapper then goes through the view's own META.create.
                    String recordConstruction = null;
                    if (wantsRecord || !hasEntityRoot) {
                        recordConstruction = nestedRecordUsable
                                ? view.name() + ".Record"
                                : view.name() + "Record";
                    }
                    ViewMapperGenerator.ViewRef reference = new ViewMapperGenerator.ViewRef(
                            viewPackage == null || viewPackage.isBlank()
                                    ? view.name()
                                    : viewPackage + "." + view.name(),
                            viewPackage, view.name(), ordinalProperties, recordConstruction);
                    emittedViews.put(reference.qualifiedName(), reference);
                    emittedViews.putIfAbsent(view.name(), reference);

                    // § 4.5: every emitter for this view has now run, so the files exist and can be read
                    // back. This is the information the pass has and the renderer used to guess — the
                    // view's artifact inventory and, per field, every location the pass recorded. It is
                    // collected here, at the only moment it can be, and consumed after the whole pass
                    // when the documents are written.
                    detailByView.put(getQualifiedName(viewPackage, view.name()),
                            MetadataLocations.collect(moduleRoot, javaOutputRoot, viewPackage, view.name(),
                                    viewInfo, ordinalProperties, ledger.ledgerSize(), classIndex, divergences));
                }

                // The marker's document is assembled in memory here and written after the whole pass:
                // its views now carry the detail the emission loop produced, and its field ids can only
                // be resolved once the central index is complete (§ 4.5).
                List<ViewMeta> viewsWithDetail = views.stream()
                        .map(view -> {
                            MetadataLocations.Detail detail = detailByView.getOrDefault(
                                    viewDetailKey(interfaceMap, marker, view),
                                    MetadataLocations.Detail.empty());
                            return view.withDetails(detail.artifacts(), detail.fields());
                        })
                        .collect(Collectors.toList());
                List<EntityFieldMeta> allFields =
                        collectEntityFields(viewsWithDetail, marker, interfaceMap, unionPropertiesByView);
                pendingDocuments.add(new EntityMeta(entityName, marker.packageName(), marker.name(),
                        marker.entityBaseIdType(), viewsWithDetail, allFields, marker.sourcePath(),
                        markerLineOf(marker)));
            }
        }

        // Reported once per file, after the marker loop, because the scan happens once. A file the
        // generator could not read is a fact about the pass, not about one marker.
        for (String unparsed : unparsedFiles) {
            divergences.report("source_not_parsed", unparsed,
                    "the source file could not be parsed, so it contributed no interfaces and no "
                            + "declared types to this pass",
                    "unparseable source", "a readable compilation unit",
                    "fix the syntax: nothing is generated for this file, and its types are invisible "
                            + "to every other file's resolution");
        }

        for (ViewPatchApplierGenerator.Family family : applierFamilies) {
            ViewPatchApplierGenerator.generateDispatcher(javaOutputRoot, family, divergences);
        }

        generateRequestedMappers(javaOutputRoot, emittedViews, full, affectedNames, divergences);

        // Plan step 7.3: the merges, once every view is resolved - a merge names two views, and the partner may be
        // resolved after the host.
        generateRequestedMerges(javaOutputRoot, divergences);

        // ── artifacts → index → documents (§ 4.5) ──────────────────────────────────────────────────
        // Every artifact now exists, so the index can be resolved over the complete set of files and
        // written. Only then can a document name its files by FQN: resolving a reference against a
        // partial table is how a document ends up with a dangling reference, and there is no fallback for
        // that — a file the pass did not index has no FQN, and `toJson` fails loudly rather than writing
        // the path into the document and quietly breaking the "a path is stated once" rule.
        classIndex.write();
        for (String problem : indexProblems) {
            divergences.report("class_index_ignored", EntityMetadataGenerator.GENERATOR_NAME + " index",
                    "the class index from the previous pass could not be used, so this pass re-read and "
                            + "re-hashed every file and re-stamped every timestamp",
                    problem, "a readable class index with a format and hash contract this build knows",
                    "delete .jcodebuddy/index/classes.json and re-run if the table is stale or corrupt");
        }
        // The index summary is a fact about what this pass saw, not a divergence: it goes to the log
        // (which is where a generator pass is read from) rather than into the divergence report, whose
        // counts `gen.cmd` asserts on. A first pass has nothing to compare against and says nothing.
        if (previousIndex != null) {
            System.out.println("[index] " + classIndex.size() + " type(s) in "
                    + classIndex.indexFile().getFileName() + " — "
                    + ClassIndex.summarize(classIndex.changedSince(previousIndex)));
        }
        for (String typeLess : classIndex.typeLessFiles()) {
            System.out.println("[index] no type declared in " + typeLess
                    + ", so the class index has no row for it (the table's key space is types)");
        }
        // The parse-reuse measurement (E10). Printed on every pass, because the number a reader cares
        // about — how much work the cache actually saved — is invisible otherwise, and a cache nobody
        // measures is a cache that stops working without a symptom. A fallback is subtracted from the
        // hits: its entry WAS current, but the file was parsed anyway, so counting it as a parse avoided
        // would make the one number this step is measured by mean two things.
        int reusedCount = cache.hits() - fallbackFiles;
        System.out.println("[parse-reuse] " + (reusedCount + parsedFiles) + " file(s): "
                + reusedCount + " reused (" + cache.statHits() + " decided by stat), "
                + cache.misses() + " missing entr(ies), " + parsedFiles + " parse(s), "
                + fallbackFiles + " fallback(s)");
        for (EntityMeta entityMeta : pendingDocuments) {
            Files.createDirectories(outputDir);
            Path outFile = outputDir.resolve(entityMeta.entityName() + ".metadata.json");
            Map<String, ViewInputs.Inputs> inputs = ViewInputs.collect(entityMeta, interfaceMap, classIndex,
                    importTablesByPath, mapperRequests, mergeRequests, divergences);
            Files.writeString(outFile, toJson(entityMeta, classIndex, inputs));
        }
        return new GenerationReport(full ? "full" : "incremental",
                changedPaths == null ? List.of() : List.copyOf(changedPaths),
                List.copyOf(affectedNames), emittedCount, Math.max(0, totalViews - emittedCount),
                fallbackReason,
                new ParseReuse(parsedFiles, Math.max(0, cache.hits() - fallbackFiles), cache.statHits(),
                        cache.misses(), fallbackFiles));
    }

    /**
     * Whether a source file carries DEC-021's file header. The walk uses this to keep the class index's
     * {@code generated} flag true for a file a selective pass did not rewrite; the spelling is the
     * marker vocabulary's, so a second recognizer cannot drift from it.
     */
    private static boolean isGeneratedSource(String source) {
        return source != null && source.stripLeading().startsWith("// @generated file ");
    }

    /**
     * The key {@link #generateInternal}'s detail map uses for one view: its package and name.
     *
     * <p>Resolved the same way in the emission loop and when the document is assembled, which is why it
     * is one method rather than two spellings of the same expression — a view may be declared outside
     * its marker's package, so "the view's package" is not simply the marker's.</p>
     */
    private static String viewDetailKey(Map<String, InterfaceInfo> interfaceMap, InterfaceInfo marker,
                                        ViewMeta view) {
        InterfaceInfo viewInfo = findViewInfo(interfaceMap, marker.packageName(), view.name());
        String viewPackage = viewInfo != null ? viewInfo.packageName() : marker.packageName();
        return getQualifiedName(viewPackage, view.name());
    }

    /**
     * The marker interface's declaration line: the line of its <em>name</em>, not of its begin.
     *
     * <p>A marker carrying an annotation begins on the annotation's line, and the page's link has always
     * pointed at the declaration itself. Recording the begin would open the wrong line — and, because
     * the renderer verifies every link against the member name, it would be rejected rather than shown,
     * which is the failure mode that makes a wrong line worse than a missing one.</p>
     */
    private static int markerLineOf(InterfaceInfo marker) {
        if (marker == null) {
            return -1;
        }
        // `marker.lineNumber()` is the declaration's own line, recorded by the discovery pass through
        // javac's line map (the LST exposes no positions). It is the same value the removed
        // `getName().getBegin().line` produced, so there is nothing left to recompute here.
        return marker.lineNumber();
    }

    /**
     * Emits one mapper per {@code --mapper} request (plan.dsflash § 12.2/7.5–7.8).
     *
     * <p>Resolution is by simple name first, then by qualified name, so a request can be written the
     * way a developer thinks of the pair ({@code PersonSummary:PersonDto}) without the generator
     * guessing which of two same-named views in different packages was meant: an ambiguous simple name
     * matches the first registration and the qualified form is available when it matters.</p>
     */
    private static void generateRequestedMappers(Path javaOutputRoot,
                                                 Map<String, ViewMapperGenerator.ViewRef> emittedViews,
                                                 boolean full,
                                                 List<String> affectedViews,
                                                 DivergenceReporter divergences) throws IOException {
        for (String request : mapperRequests) {
            String[] parts = request.split(":");
            if (parts.length < 2 || parts[0].isBlank() || parts[1].isBlank()) {
                divergences.report("mapper_request_malformed", request,
                        "the request is not <sourceView>:<targetView>[:<ClassName>]",
                        request, "<Source>:<Target>[:<ClassName>]",
                        "rewrite the --mapper flag");
                continue;
            }
            String sourceName = parts[0].trim();
            String targetName = parts[1].trim();
            ViewMapperGenerator.ViewRef source = emittedViews.get(sourceName);
            ViewMapperGenerator.ViewRef target = emittedViews.get(targetName);
            if (source == null) {
                divergences.report("mapper_view_not_found", sourceName,
                        "no view of that name was emitted in this pass",
                        sourceName, "an emitted view",
                        "check the name and the --packages filter");
                continue;
            }
            if (target == null) {
                divergences.report("mapper_view_not_found", targetName,
                        "no view of that name was emitted in this pass",
                        targetName, "an emitted view",
                        "check the name and the --packages filter");
                continue;
            }
            if (!full && !affectedViews.contains(sourceName) && !affectedViews.contains(targetName)
                    && !affectedViews.contains(source.qualifiedName())
                    && !affectedViews.contains(target.qualifiedName())) {
                // Neither endpoint was selected by E4, so the mapper's inputs are unchanged and its
                // existing class remains the answer. A full pass still emits every mapper.
                continue;
            }
            String className = parts.length > 2 && !parts[2].isBlank()
                    ? parts[2].trim()
                    : ViewMapperGenerator.defaultClassName(source.simpleName(), target.simpleName());
            String methodName = ViewMapperGenerator.defaultMethodName(target.simpleName());
            ViewMapperGenerator.Result result = ViewMapperGenerator.generate(
                    javaOutputRoot, className, methodName, source, target, divergences);
            if (javaOutputRoot != null) {
                System.out.println("Generated mapper " + result.className() + "." + result.methodName()
                        + " -> " + result.file());
            }
        }
    }

    /**
     * Apply every {@code --merge} request (plan step 7.3), after all views are resolved.
     *
     * <p>Each request is {@code <hostView>:<partnerView>}, and each one re-emits the <b>host's</b> builders with that
     * partner attached — the untracked builder when the view's level includes one, and the tracking proxy when it
     * includes tracking, both deciding through {@link ViewMergeGenerator} so they merge the same fields and report the
     * same diagnostics. Re-emitting rather than patching is what keeps the result identical to a pass that knew the
     * partners from the start: the emitters are deterministic and reconcile an existing file member by member, so a
     * hand-edited member survives and an edited generated one is reported.
     *
     * <p>A host with several partners gets one method per partner, in the order the requests were given; the same
     * partner named twice is emitted once, because two identical methods would not compile.
     */
    private static void generateRequestedMerges(Path javaOutputRoot, DivergenceReporter divergences)
            throws IOException {
        if (mergeRequests.isEmpty()) {
            return;
        }
        java.util.Map<String, List<ViewMergeGenerator.Partner>> partnersByHost = new java.util.LinkedHashMap<>();
        for (String request : mergeRequests) {
            String[] parts = request.split(":");
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                divergences.report("merge_request_malformed", request,
                        "the request is not <hostView>:<partnerView>",
                        request, "<HostView>:<PartnerView>",
                        "rewrite the --merge flag");
                continue;
            }
            String hostName = parts[0].trim();
            String partnerName = parts[1].trim();
            MergeModel host = mergeModels.get(hostName);
            MergeModel partnerModel = mergeModels.get(partnerName);
            if (host == null) {
                divergences.report("merge_view_not_found", hostName,
                        "no view of that name was resolved in this pass, so its builder cannot be merged",
                        hostName, "a view with a builder", "check the name and the --packages filter");
                continue;
            }
            if (partnerModel == null) {
                divergences.report("merge_view_not_found", partnerName,
                        "no view of that name was resolved in this pass, so it has nothing to merge from",
                        partnerName, "a view with a builder", "check the name and the --packages filter");
                continue;
            }
            String qualified = partnerModel.packageName() == null || partnerModel.packageName().isBlank()
                    ? partnerModel.view().name()
                    : partnerModel.packageName() + "." + partnerModel.view().name();
            List<ViewMergeGenerator.Partner> partners = partnersByHost.computeIfAbsent(hostName,
                    ignored -> new ArrayList<>());
            ViewMergeGenerator.Partner newPartner = new ViewMergeGenerator.Partner(partnerModel.view().name(),
                    qualified, partnerModel.properties());
            boolean alreadyThere = partners.stream()
                    .anyMatch(existing -> existing.simpleName().equals(newPartner.simpleName()));
            if (!alreadyThere) {
                partners.add(newPartner);
            }
        }
        for (java.util.Map.Entry<String, List<ViewMergeGenerator.Partner>> entry : partnersByHost.entrySet()) {
            MergeModel model = mergeModels.get(entry.getKey());
            if (model == null) {
                continue;
            }
            if (model.trackingBuilder()) {
                ViewTrackingBuilderGenerator.generate(javaOutputRoot, model.packageName(), model.view(),
                        model.properties(), model.trackableTypes(), model.nonTrackableViewNames(),
                        entry.getValue(), divergences);
            }
            if (model.view().gen() == GenLevel.BUILDER
                    || model.view().gen() == GenLevel.BUILDER_TRACKED
                    || model.view().gen() == GenLevel.BUILDER_ALL) {
                ViewBuilderGenerator.generate(javaOutputRoot, model.packageName(), model.view(),
                        model.properties(), model.nestedRecord(), entry.getValue(), divergences,
                        model.viewSource());
            }
            System.out.println("Merged into " + entry.getKey() + "Builder: "
                    + entry.getValue().stream().map(ViewMergeGenerator.Partner::simpleName).toList());
        }
    }

    /**
     * The view's fields in <strong>ledger order</strong> — the order the field enum's constants
     * occupy — with a {@code RETIRED} placeholder for every tombstoned constant (plan.dsflash § 4.6/R1,
     * § 4.7/DR-2).
     *
     * <p>This exists because a field's ordinal is defined by the enum and not by the interface, and
     * the two stop agreeing the moment R1 retires a constant. Every emitter computed the ordinal from
     * the index of the field in the interface's resolved list, while the enum's {@code create()} and
     * the runtime {@code values[field.ordinal()]} use the ledger. Those agree exactly while no
     * tombstone precedes a live field; retire a middle accessor and the enum says "email is ordinal 3"
     * while the binder says "email is ordinal 2" — so the binder reads the retired slot and writes it
     * into the email column. Nothing about the generated code looks wrong, and no compiler catches it.</p>
     *
     * <p>Making the ordinal space explicit in the one place that can see both the interface and the
     * committed enum is the fix. A retired constant becomes a placeholder property of kind
     * {@code RETIRED}, which {@link ViewAdapterGenerator#isWritable} already excludes: the tombstone
     * keeps its slot in {@code get(int)}, in the record's components and in the positional array, and
     * gets no setter, no read accessor and no column — exactly the R1.4 contract.</p>
     *
     * <p>When the enum is missing, unreadable, or carries no {@code entityFieldEnum} marker, the
     * declaration order <em>is</em> the ledger — a marker-less enum is bootstrapped from the resolved
     * fields (§ 4.5/G7) — so the list is returned unchanged.</p>
     */
    /**
     * A view's fields in DEC-023 ledger order, and how many of them the field enum actually carries.
     *
     * <p>The count is the second half of the answer the metadata needs: a field the ledger does not
     * carry has <strong>no ordinal</strong>, and reporting one would be a positional claim about a
     * constant that does not exist. The ledger's own length is the only thing that can tell the two
     * apart, so it is returned beside the list rather than re-derived from it.</p>
     */
    private record LedgerOrder(List<Property> fields, int ledgerSize) {
    }

    private static LedgerOrder ledgerOrderedProperties(Path javaOutputRoot, String viewPackage,
                                                       String viewName, List<Property> accessors) {
        Path packageDir = viewPackage == null || viewPackage.isBlank()
                ? javaOutputRoot
                : javaOutputRoot.resolve(viewPackage.replace('.', '/'));
        Path enumFile = packageDir.resolve(viewName + "_.java");
        if (!Files.exists(enumFile)) {
            // No committed ledger: the emitter is about to create one carrying every accessor in
            // declaration order, so every field does have an ordinal.
            return new LedgerOrder(accessors, accessors.size());
        }
        try {
            // The shared read (SourceReader), for the reason F-34 records: a parser that recovers from
            // broken source returns a partial unit, and a partial unit whose constant list failed to
            // parse would look like an empty ledger and silently renumber everything. An unreadable
            // enum therefore keeps the declaration order and the ledger path reports it separately.
            SourceReader.Read read = SourceReader.read(enumFile);
            if (!read.readable()) {
                return new LedgerOrder(accessors, accessors.size());
            }
            J.CompilationUnit cu = read.unit();
            if (!hr.hrg.hipster.entity.tooling.validation.EnumConstantOrderChecker.readHeader(cu).marked()) {
                return new LedgerOrder(accessors, accessors.size());
            }
            // The constants in declaration order. The LST groups every constant of one enum into a
            // single `J.EnumValueSet` statement, which is the same list JavaParser's `getEntries()`
            // returned — and `enums(cu)` keeps the old `findAll(EnumDeclaration.class)` reach, nested
            // declarations included (MIGRATION-CAVEATS.md § 1.10).
            List<String> existing = new ArrayList<>();
            for (J.ClassDeclaration declaration : TreeQueries.enums(cu)) {
                if (declaration.getBody() == null) {
                    continue;
                }
                for (org.openrewrite.java.tree.Statement statement : declaration.getBody().getStatements()) {
                    if (statement instanceof J.EnumValueSet values) {
                        for (J.EnumValue value : values.getEnums()) {
                            existing.add(value.getName().getSimpleName());
                        }
                    }
                }
            }
            if (existing.isEmpty()) {
                return new LedgerOrder(accessors, accessors.size());
            }

            Map<String, Property> byName = new LinkedHashMap<>();
            for (Property property : accessors) {
                byName.put(property.name(), property);
            }
            List<Property> ordered = new ArrayList<>();
            int ledgerSize = 0;
            for (String name : existing) {
                Property property = byName.remove(name);
                // A tombstone keeps its slot: the constant is still there, so the position is still
                // taken, and the placeholder is what every positional artifact is driven by.
                ordered.add(property != null ? property : retiredPlaceholder(name));
                ledgerSize++;
            }
            // A genuinely new field is appended, exactly as the ledger planner appends its constant.
            // Appended fields have no ordinal yet, which is what `ledgerSize` says.
            ordered.addAll(byName.values());
            return new LedgerOrder(ordered, ledgerSize);
        } catch (IOException | RuntimeException ignored) {
            // No ordering information is better than a wrong one; the declaration order is what every
            // pass used before this method existed, and it is correct whenever no tombstone is present.
            return new LedgerOrder(accessors, accessors.size());
        }
    }

    /** The placeholder that preserves a retired constant's slot in every positional artifact. */
    private static Property retiredPlaceholder(String name) {
        return new Property(name, "java.lang.Object", "RETIRED", null, null, null, -1, List.of(), List.of());
    }

    /**
     * The views whose generated tracking builder a deep walk can reach (plan.dsflash § 11/6.5).
     *
     * <p>Keyed by simple name, because that is how a field's declared type refers to them. The
     * criterion is the <strong>requested generation level</strong>: {@code BUILDER_TRACKED} or
     * {@code BUILDER_ALL} is what makes the pass emit a {@code <View>BuilderTracking} implementing
     * {@code ViewChangeTracking}, and a nested value has to be such an implementation for the walk to
     * find anything.</p>
     *
     * <p>Two things this deliberately is not:</p>
     * <ul>
     *   <li><strong>Not "the interface declares the contract."</strong> G8 rule 1 excludes any
     *       interface extending a framework surface ({@code ViewReader}, {@code ViewWriter},
     *       {@code ViewChangeTracking}) from discovery, so a rule phrased that way could never match a
     *       generated view — only a hand-written fixture. See {@link TrackableType}.</li>
     *   <li><strong>Not the resolved level.</strong> {@code DEFAULT} never resolves to a tracking
     *       level ({@code GenLevelResolver} stops at {@code BUILDER}), so reading the annotation's own
     *       level before the marker loop is exactly equivalent and available without resolving
     *       anything.</li>
     * </ul>
     *
     * <p>Nothing is reported for a nested view that is simply not at a tracking level — that is the
     * normal case and warning about it would drown the report. The classification reports the one
     * case where the author asked for tracking on the parent and cannot get it for a field.</p>
     */
    private static Map<String, TrackableType> collectTrackableTypes(Map<String, InterfaceInfo> interfaceMap) {
        Map<String, TrackableType> trackable = new LinkedHashMap<>();
        for (InterfaceInfo info : interfaceMap.values()) {
            if (info.view() == null) {
                continue;
            }
            GenLevel requested = info.view().gen();
            if (requested != GenLevel.BUILDER_TRACKED && requested != GenLevel.BUILDER_ALL) {
                continue;
            }
            String packageName = info.packageName() == null || info.packageName().isBlank()
                    ? ""
                    : info.packageName() + ".";
            trackable.put(info.name(), new TrackableType(
                    info.name(),
                    packageName + info.name(),
                    packageName + info.name() + "_",
                    declaresIdentifiable(info, interfaceMap, new HashSet<>())));
        }
        return trackable;
    }

    /** Whether the interface extends {@code Identifiable}, directly or through a supertype. */
    private static boolean declaresIdentifiable(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap,
                                                Set<String> visited) {
        if (info == null || !visited.add(getQualifiedName(info.packageName(), info.name()))) {
            return false;
        }
        for (String ext : info.extendsTypes()) {
            String simple = simpleNameOf(ext.replaceAll("<.*>$", "").trim());
            if ("Identifiable".equals(simple)) {
                return true;
            }
            InterfaceInfo parent = findViewInfo(interfaceMap, info.packageName(), simple);
            if (parent != null && declaresIdentifiable(parent, interfaceMap, visited)) {
                return true;
            }
        }
        return false;
    }

    private static Property parseProperty(J.MethodDeclaration method, String declaringPackage,
                                         Map<String, String> importTable,
                                         Map<String, List<String>> declaredTypes,
                                         String sourcePath, String source, String declaringName) {
        String name = method.getSimpleName();
        // `typeText`, not `toString()`: JavaParser's `getType().asString()` separated type arguments
        // with a bare comma, and the emitted text is both compared byte-for-byte against the committed
        // example and used to RECOGNISE the generator's own previous output, so the printer's comma
        // space is not a cosmetic difference (MIGRATION-CAVEATS.md § 2.4).
        String type = method.getReturnTypeExpression() == null
                ? "void"
                : TreeQueries.typeText(method.getReturnTypeExpression());
        String fieldKind = null;
        String column = null;
        String relation = null;
        String expression = null;
        int annotationLine = -1;

        J.Annotation fs = TreeQueries.annotationNamed(method, "FieldSource");
        if (fs != null) {
            // The @FieldSource line itself, which is a DIFFERENT line from the accessor's when the
            // annotation sits above it: `PersonSummary.age` is 17 for `Integer age();` and 16 for the
            // annotation. Neither can be recovered from `lineNumber`, which is the declaration start,
            // annotations included — so both are recorded here.
            annotationLine = TreeQueries.annotationLineOf(declaringName, name, "FieldSource", source);
            // The LST has one annotation node where JavaParser had four, and the forms are told apart
            // by the argument list (MIGRATION-CAVEATS.md § 1.7): a single unnamed member is the
            // retired `@FieldSource(FieldKind.X)` form, named assignments are the normal form.
            if (!TreeQueries.hasAnnotationArguments(fs)) {
                // A bare marker: no kind, no column, no relation.
            } else {
                boolean named = false;
                for (org.openrewrite.java.tree.Expression argument : fs.getArguments()) {
                    if (argument instanceof J.Empty) {
                        continue;
                    }
                    if (argument instanceof J.Assignment assignment) {
                        named = true;
                        String value = String.valueOf(assignment.getAssignment());
                        switch (TreeQueries.assignmentName(assignment)) {
                            case "kind" -> fieldKind = extractEnumValue(value);
                            case "column" -> column = stripQuotes(value);
                            case "relation" -> relation = stripQuotes(value);
                            case "expression" -> expression = stripQuotes(value);
                            default -> { }
                        }
                    }
                }
                if (!named) {
                    // The single-member form: the one argument is the kind.
                    for (org.openrewrite.java.tree.Expression argument : fs.getArguments()) {
                        if (!(argument instanceof J.Empty)) {
                            fieldKind = extractEnumValue(String.valueOf(argument));
                            break;
                        }
                    }
                }
            }
        }
        int lineNumber = TreeQueries.methodLineOf(method, declaringName, source);

        // The interface half of "where is this field". The accessor's own line is read from the NAME
        // token, never from the declaration's start: an accessor carrying `@FieldSource` (or any other
        // annotation) begins on the annotation's line, which is exactly the conflation F-46 records.
        List<hr.hrg.jcodebuddy.engine.meta.SourceLocation> locations = new ArrayList<>();
        if (sourcePath != null) {
            locations.add(new hr.hrg.jcodebuddy.engine.meta.SourceLocation(
                    declaringName, "accessor", sourcePath, lineNumber));
            if (annotationLine > 0) {
                locations.add(new hr.hrg.jcodebuddy.engine.meta.SourceLocation(
                        declaringName, "annotation", sourcePath, annotationLine));
            }
        }

        return new Property(name, type, fieldKind, column, relation, expression, lineNumber,
                // Plan step 6.7: the constraint's arguments are resolved against the declaring unit's
                // imports here, because this is the one place that has both the annotation and the
                // import table — and a consumer of the emitted text has neither.
                ValidationGenerator.constraintsOn(method, importTable,
                        declaringName + "." + name, activeDivergences),
                typeImportsFor(name, type, declaringPackage, importTable, declaredTypes),
                sourcePath, locations);
    }

    /**
     * The imports a declared type needs in a generated file (plan.dsflash § 8.2/3.6).
     *
     * <p>The declared type is emitted as the author wrote it, which is what keeps generated code
     * readable — and which is exactly why the import has to travel with it. {@code import a.hr.Node;}
     * plus {@code Node head()} reaches the emitter as the bare {@code Node}, and a generated file in
     * another package that writes {@code private Node head;} without the import does not compile. The
     * generated builders for a view in {@code b.hr} holding a view type from {@code a.hr} were
     * precisely that: uncompilable, with no diagnostic, because nothing in the pass looked at the
     * declaring unit's import table.</p>
     *
     * <p><strong>Three sources, in Java's own resolution order.</strong> A simple name is resolved
     * from the declaring unit's import table first; failing that, from the pass's own declared types
     * <em>of the declaring package</em>, which is what covers an accessor inherited from an addon in
     * another package that names one of its own package's types without an import (§ 4.5/G6) and a
     * nested type such as {@code Outer.Inner}; failing both, nothing is emitted, because the name is
     * then either a {@code java.lang} type, a type variable, or a type from outside the source set —
     * all of which the compile gate reports better than a guess would. A name that the declaring
     * package declares twice is the one genuinely ambiguous case, and it is reported rather than
     * guessed (§ 8.7/3.20).</p>
     *
     * <p>On-demand ({@code import a.b.*;}) imports are deliberately not resolved: an offline reader
     * cannot tell which of several packages a name came from, and the compiler will say so.</p>
     */
    private static List<String> typeImportsFor(String propertyName, String declaredType, String declaringPackage,
                                               Map<String, String> importTable,
                                               Map<String, List<String>> declaredTypes) {
        List<String> imports = new ArrayList<>();
        if (declaredType == null) {
            return imports;
        }
        for (String simpleName : simpleTypeNames(declaredType)) {
            String resolved = importTable == null ? null : importTable.get(simpleName);
            if (resolved != null) {
                boolean samePackage = declaringPackage != null
                        && resolved.equals(declaringPackage + "." + simpleName);
                if (!samePackage && !imports.contains(resolved)) {
                    imports.add(resolved);
                }
                continue;
            }
            // The emitters add the JDK imports themselves, and adding a same-named source type beside
            // one would be a duplicate single-type import — a compile error, not a fix.
            if (JdkImportSupport.isKnownJdkType(simpleName)) {
                continue;
            }
            List<String> candidates = declaringPackageCandidates(simpleName, declaringPackage, declaredTypes);
            if (candidates.size() == 1) {
                imports.add(candidates.get(0));
            } else if (candidates.size() > 1 && activeDivergences != null) {
                activeDivergences.report("type_ambiguous", declaringPackage + "." + propertyName,
                        "the declared type `" + declaredType + "` names " + simpleName
                                + " without an import and the declaring package declares more than one type of that name",
                        String.join(", ", candidates),
                        "a fully-qualified type name in the view source",
                        "qualify the type, or rename one of the colliding types");
            }
        }
        return imports;
    }

    /** Every capitalized identifier in a declared type: {@code Map<String, List<Long>>} yields three. */
    private static List<String> simpleTypeNames(String declaredType) {
        List<String> names = new ArrayList<>();
        for (String token : declaredType.split("[<>,\\[\\]\\s?&]+")) {
            String name = token.trim();
            int dot = name.lastIndexOf('.');
            if (dot >= 0) {
                name = name.substring(dot + 1);
            }
            // A qualified spelling already carries its package, so it needs no import.
            if (!name.isEmpty() && Character.isUpperCase(name.charAt(0)) && !token.contains(".")) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The simple-name to fully-qualified-name map of one compilation unit's non-static imports.
     *
     * <p>Phase 6: the LST reports an import through {@link J.Import#getTypeName()} and exposes the
     * wildcard/static flags as booleans on the node rather than on a qualified name. The map this builds
     * is unchanged — a wildcard or static import contributes no simple-name entry, which is what makes
     * the table a resolution aid rather than a compiler.</p>
     */
    private static Map<String, String> importTableOf(J.CompilationUnit cu) {
        Map<String, String> table = new LinkedHashMap<>();
        if (cu.getImports() == null) {
            return table;
        }
        for (J.Import importDeclaration : cu.getImports()) {
            if (importDeclaration.isStatic() || importDeclaration.getTypeName().endsWith(".*")) {
                continue;
            }
            String qualified = importDeclaration.getTypeName();
            int dot = qualified.lastIndexOf('.');
            if (dot > 0) {
                table.put(qualified.substring(dot + 1), qualified);
            }
        }
        return table;
    }

    // ── E10: a view reconstructed from its file's base entry ──────────────────────────────────────
    //
    // The parse path reads a syntax tree per file. This path reads the file's BASE ENTRY instead — the
    // strict file-local subset DEC-041 stores — and produces the same InterfaceInfo. It is the same model
    // from a second source, not a second model: every fact below comes from a stored field or from a
    // RANGE the entry recorded, sliced out of the file the entry's checksum already matched (DEC-041 D2:
    // the entry carries positions, the hash says whether they describe the file, and the slice is the
    // read).
    //
    // Two facts the generator needs are NOT stored, and both are reached through a range:
    //
    //   - a nested record's component names (a record's primary-constructor parameters are not members,
    //     so no MemberRecord holds them; the nested type's own row holds its declaration range);
    //   - a discriminator's value (a method BODY is not metadata; the member's range covers the whole
    //     declaration, body included).
    //
    // Both are decoded by the narrow scanners in this block, and "narrow" is the contract:
    // a shape a scanner cannot read makes the file be PARSED rather than reused (see
    // cannotReconstruct), so the reuse path can be wrong about speed and never about the answer.
    //
    // One fact is absent from the base layer as a *field*: a declaration's type-parameter names
    // (`TreeQueries.typeParameterNames`). It is recoverable the same way the two above are, from the
    // ranges the entry already records: a type's `span()` covers its declaration header, so
    // `interface Auditable<ID> extends EntityBase<ID>` carries `<ID>` in the slice, and a generic
    // method's `<T>` sits inside the member's own span. `decodeDeclaredTypeParameters` reads those lists
    // with a STRICT header reader (see `DeclarationReader`) and returns an undecidable answer — never an
    // empty one — for any shape it cannot read, which is the only case that keeps the old fallback.
    //
    // The decoded names go into the pass-wide set the emitters consult (`TypeLiterals.typeParameterNames`
    // unioned with the decoded per-file sets), so a reconstructed file's bare type name resolves exactly
    // as the parse path would resolve it: `EntityBase<ID>` is `java.lang.Object` and its class literal
    // agrees with the pass that parsed the same tree. A file whose decode is undecidable is PARSED rather
    // than reused, because the union would otherwise be missing a name the parse path would have found —
    // the direction is fixed: a false decode is a wrong answer, a false fallback is only a parse.

    /**
     * A file's declared type-parameter names, decoded from the declaration ranges its base entry records.
     *
     * @param names   every name the file declares, on a type or on one of its methods/constructors
     * @param problem why the ranges could not be read, or {@code null} when the set is complete
     */
    private record DeclaredTypeParameters(Set<String> names, String problem) {

        static DeclaredTypeParameters decided(Set<String> names) {
            return new DeclaredTypeParameters(java.util.Collections.unmodifiableSet(names), null);
        }

        static DeclaredTypeParameters undecidable(String problem) {
            return new DeclaredTypeParameters(Set.of(), problem);
        }

        /** Whether the set is complete, which is the only condition under which it may be reused. */
        boolean decidable() {
            return problem == null;
        }
    }

    /**
     * The declared type-parameter names of one file, read from the ranges its entry records.
     *
     * <p>Every named type of the file is a {@link ClassRecord} row, so every type-level list is reachable
     * from a row's {@link ClassRecord#span()}; every method and constructor of those types is a
     * {@link MemberRecord}, so every method-level list is reachable from a member's
     * {@link MemberRecord#span()}. A range that is absent or unreadable makes the answer
     * <strong>undecidable</strong>, never partially empty: the caller then parses the file, whose tree
     * supplies the names {@code TreeQueries.typeParameterNames} reads. The one shape this cannot see is a
     * type parameter declared by a method inside an anonymous class — no row describes an anonymous class
     * — and that name is never in scope for an accessor's declared type, which is the only place the set
     * is consulted.</p>
     */
    private static DeclaredTypeParameters decodeDeclaredTypeParameters(FileMetadata entry, String source) {
        Set<String> names = new LinkedHashSet<>();
        for (ClassRecord row : entry.types()) {
            String simpleName = simpleNameOf(row.fqn());
            String declaration = slice(source, row.span());
            if (declaration == null) {
                return DeclaredTypeParameters.undecidable("the declaration of `" + simpleName
                        + "` records no readable range, so the file's type parameters cannot be decoded");
            }
            List<String> typeParameters = DeclarationReader.typeParameters(declaration, simpleName, row.kind());
            if (typeParameters == null) {
                return DeclaredTypeParameters.undecidable("the declaration range of `" + simpleName
                        + "` does not read as a " + row.kind() + " declaration, so the file's type"
                        + " parameters cannot be decoded");
            }
            names.addAll(typeParameters);
            for (MemberRecord member : row.members()) {
                if (member.kind() != MemberRecord.Kind.METHOD
                        && member.kind() != MemberRecord.Kind.CONSTRUCTOR) {
                    // Only a callable can declare type parameters of its own.
                    continue;
                }
                String memberDeclaration = slice(source, member.span());
                if (memberDeclaration == null) {
                    return DeclaredTypeParameters.undecidable("the declaration of `" + simpleName + "."
                            + member.name() + "` records no readable range, so the file's type parameters"
                            + " cannot be decoded");
                }
                List<String> callableParameters = DeclarationReader.callableTypeParameters(memberDeclaration);
                if (callableParameters == null) {
                    return DeclaredTypeParameters.undecidable("the declaration range of `" + simpleName + "."
                            + member.name() + "` does not read as a method or constructor declaration, so the"
                            + " file's type parameters cannot be decoded");
                }
                names.addAll(callableParameters);
            }
        }
        return DeclaredTypeParameters.decided(names);
    }

    /**
     * A strict reader for the declaration headers a type-parameter list can sit in.
     *
     * <p>It reads exactly two shapes and refuses everything else. A type declaration is an annotation and
     * modifier prefix, then {@code class}/{@code interface}/{@code enum}/{@code record} (or
     * {@code @interface}) and the declared name, then an optional {@code <…>} list, then the header token
     * that must follow it ({@code {}}, {@code (}, {@code extends}, {@code implements} or
     * {@code permits}). A callable is an annotation and modifier prefix, then an optional {@code <…>}
     * list, then a return type or the type's own name.</p>
     *
     * <p><strong>Only the names are taken; bounds are skipped.</strong> {@code <K, V extends Map<String,
     * List<Long>>>} yields {@code K} and {@code V} — a bound is not a name and cannot become one, and a
     * bound's nested {@code >} must not end the list. Every entry is validated as an identifier, and the
     * text after the list is validated as a header token, so a range that points into something else is
     * <strong>undecidable</strong> rather than an empty list. Strings, chars, comments and balanced
     * parentheses are handled where an annotation or a bound can contain them; a text block is refused
     * rather than guessed at, and an unterminated comment is refused rather than read past. This class
     * exists instead of a regex for the reason the E10 note gives: a false decode is a wrong answer, and
     * a false fallback is only a parse.</p>
     *
     * <p>Package-private rather than private so the decoder's own tests can exercise the shapes it must
     * read and the shapes it must refuse without building a whole {@code FileMetadata} for each one.</p>
     */
    static final class DeclarationReader {

        /** The keywords that begin a type declaration. */
        private static final Set<String> TYPE_KEYWORDS = Set.of("class", "interface", "enum", "record");

        /**
         * The modifier keywords a declaration can carry — types and callables together, because the same
         * prefix reader is used for both. A word that is neither a modifier nor a type keyword ends the
         * prefix, which is what makes {@code String value()} a callable with no type parameters.
         */
        private static final Set<String> MODIFIERS = Set.of(
                "public", "protected", "private", "abstract", "static", "final", "sealed", "strictfp",
                "default", "synchronized", "native", "transient", "volatile");

        private final String text;
        private int at;

        private DeclarationReader(String text) {
            this.text = text;
        }

        /**
         * The type-parameter names a type declaration's header carries.
         *
         * @param simpleName the name the row recorded, which must be the name the header declares
         * @param kind       the row's kind ({@code class}/{@code interface}/{@code enum}/{@code record}/
         *                   {@code annotation}); the keyword must agree with it
         * @return the names (empty when the declaration declares none), or {@code null} when the text is
         *         not that declaration
         */
        static List<String> typeParameters(String declaration, String simpleName, String kind) {
            return new DeclarationReader(declaration).typeDeclaration(simpleName, kind);
        }

        /** The type-parameter names a method or constructor declares, or {@code null} when unreadable. */
        static List<String> callableTypeParameters(String declaration) {
            return new DeclarationReader(declaration).callable();
        }

        private List<String> typeDeclaration(String simpleName, String kind) {
            while (true) {
                if (!skipTrivia() || atEnd()) {
                    return null;
                }
                char c = peek();
                if (c == '@') {
                    // `@interface` is the annotation-type keyword; anything else is an annotation to skip.
                    int mark = at;
                    at++;
                    if (!skipTrivia()) {
                        return null;
                    }
                    if ("interface".equals(identifier())) {
                        return annotationTypeDeclaration(simpleName, kind);
                    }
                    at = mark;
                    if (!skipAnnotation()) {
                        return null;
                    }
                    continue;
                }
                if (c == 'n' && text.startsWith("non-sealed", at)) {
                    // A hyphenated modifier, which `identifier()` would read as the word `non`.
                    at += "non-sealed".length();
                    continue;
                }
                if (!Character.isJavaIdentifierStart(c)) {
                    return null;
                }
                String word = identifier();
                if (word == null) {
                    return null;
                }
                if (MODIFIERS.contains(word)) {
                    continue;
                }
                if (!TYPE_KEYWORDS.contains(word) || !kindMatches(word, kind)) {
                    return null;
                }
                if (!skipTrivia()) {
                    return null;
                }
                String name = identifier();
                if (name == null || !name.equals(simpleName)) {
                    return null;
                }
                return typeParametersThen(true);
            }
        }

        /** {@code @interface Name { … }}: the only header an annotation type has, and it has no type parameters. */
        private List<String> annotationTypeDeclaration(String simpleName, String kind) {
            if (!"annotation".equals(kind)) {
                return null;
            }
            // `at` sits just past the word `interface`, after the `@`.
            if (!skipTrivia()) {
                return null;
            }
            String name = identifier();
            if (name == null || !name.equals(simpleName)) {
                return null;
            }
            if (!skipTrivia() || atEnd()) {
                return null;
            }
            // An annotation type cannot declare type parameters, so a `{` is the only valid follower.
            return peek() == '{' ? List.of() : null;
        }

        private List<String> callable() {
            while (true) {
                if (!skipTrivia() || atEnd()) {
                    return null;
                }
                char c = peek();
                if (c == '@') {
                    if (!skipAnnotation()) {
                        return null;
                    }
                    continue;
                }
                if (c == '<') {
                    List<String> names = new ArrayList<>();
                    if (!readTypeParameterList(names)) {
                        return null;
                    }
                    // The list is this callable's own only if a return type (or the constructor's type name)
                    // follows it; a type-use annotation there is a shape this reader refuses.
                    if (!skipTrivia() || atEnd() || !Character.isJavaIdentifierStart(peek())) {
                        return null;
                    }
                    return List.copyOf(names);
                }
                if (c == 'n' && text.startsWith("non-sealed", at)) {
                    at += "non-sealed".length();
                    continue;
                }
                if (!Character.isJavaIdentifierStart(c)) {
                    return null;
                }
                String word = identifier();
                if (word == null) {
                    return null;
                }
                if (MODIFIERS.contains(word)) {
                    continue;
                }
                // The first non-modifier word is the return type (or a constructor's type name): no list.
                return List.of();
            }
        }

        /**
         * The optional {@code <…>} list after a type's declared name, then the header token that must
         * follow it.
         *
         * @param requireHeader whether the token after the list must be one a type header can carry — the
         *                      check that turns a range pointing at something else into an undecidable
         *                      answer instead of a silent "no type parameters"
         */
        private List<String> typeParametersThen(boolean requireHeader) {
            if (!skipTrivia() || atEnd()) {
                return null;
            }
            List<String> names = new ArrayList<>();
            if (peek() == '<') {
                if (!readTypeParameterList(names)) {
                    return null;
                }
                if (!skipTrivia() || atEnd()) {
                    return null;
                }
            }
            if (requireHeader && !isTypeHeaderToken()) {
                return null;
            }
            return List.copyOf(names);
        }

        /** Whether the reader is at {@code {}}, {@code (}, {@code extends}, {@code implements} or {@code permits}. */
        private boolean isTypeHeaderToken() {
            char c = peek();
            if (c == '{' || c == '(') {
                return true;
            }
            if (!Character.isJavaIdentifierStart(c)) {
                return false;
            }
            int mark = at;
            String word = identifier();
            at = mark;
            return "extends".equals(word) || "implements".equals(word) || "permits".equals(word);
        }

        /**
         * Read one {@code <…>} type-parameter list at {@code at}, adding its declared names to
         * {@code into}; {@code false} when the text is not a list this reader can read faithfully.
         */
        private boolean readTypeParameterList(List<String> into) {
            if (atEnd() || peek() != '<') {
                return false;
            }
            at++;
            while (true) {
                if (!skipTrivia() || atEnd()) {
                    return false;
                }
                String name = identifier();
                // A keyword, an annotation on the parameter (`<@NonNull T>`) or anything else that is not a
                // plain identifier is a shape this reader refuses rather than guesses at.
                if (name == null || MODIFIERS.contains(name) || TYPE_KEYWORDS.contains(name)) {
                    return false;
                }
                into.add(name);
                if (!skipTrivia() || atEnd()) {
                    return false;
                }
                if (peek() == '>') {
                    at++;
                    return true;
                }
                if (peek() != ',') {
                    String word = Character.isJavaIdentifierStart(peek()) ? identifier() : null;
                    if (!"extends".equals(word)) {
                        return false;
                    }
                    if (!skipBound()) {
                        return false;
                    }
                    while (true) {
                        if (!skipTrivia() || atEnd()) {
                            return false;
                        }
                        if (peek() != '&') {
                            break;
                        }
                        at++;
                        if (!skipBound()) {
                            return false;
                        }
                    }
                    if (!skipTrivia() || atEnd()) {
                        return false;
                    }
                }
                if (peek() == ',') {
                    at++;
                    continue;
                }
                if (peek() == '>') {
                    at++;
                    return true;
                }
                return false;
            }
        }

        /**
         * Skip one type after {@code extends}: a (possibly generic or qualified) type name, up to the
         * top-level {@code &}, {@code ,} or {@code >} that the caller handles. Anything that is not type
         * syntax is refused.
         */
        private boolean skipBound() {
            int depth = 0;
            boolean sawTypeName = false;
            while (!atEnd()) {
                char c = peek();
                if (c == '"') {
                    if (!skipStringLiteral()) {
                        return false;
                    }
                    continue;
                }
                if (c == '\'') {
                    if (!skipCharacterLiteral()) {
                        return false;
                    }
                    continue;
                }
                if (c == '/' && at + 1 < text.length()
                        && (text.charAt(at + 1) == '/' || text.charAt(at + 1) == '*')) {
                    if (!skipTrivia()) {
                        return false;
                    }
                    continue;
                }
                if (depth > 0) {
                    // Inside a type-argument list only the angle brackets carry structure.
                    if (c == '<') {
                        depth++;
                    } else if (c == '>') {
                        depth--;
                    }
                    at++;
                    continue;
                }
                if (c == '<') {
                    depth++;
                    at++;
                    continue;
                }
                if (c == '>') {
                    return sawTypeName;
                }
                if (c == ',' || c == '&') {
                    return sawTypeName;
                }
                if (Character.isJavaIdentifierStart(c)) {
                    identifier();
                    sawTypeName = true;
                    continue;
                }
                if (c == '?' || c == '.' || c == '[' || c == ']' || Character.isWhitespace(c)) {
                    at++;
                    continue;
                }
                return false;
            }
            return false;
        }

        /** Skip {@code @Name}, {@code @a.b.Name} and a parenthesised argument list; {@code at} is the {@code @}. */
        private boolean skipAnnotation() {
            at++;
            if (!skipTrivia() || qualifiedIdentifier() == null) {
                return false;
            }
            if (!skipTrivia()) {
                return false;
            }
            return atEnd() || peek() != '(' || skipBalanced('(', ')');
        }

        private String qualifiedIdentifier() {
            String first = identifier();
            if (first == null) {
                return null;
            }
            StringBuilder name = new StringBuilder(first);
            while (true) {
                int mark = at;
                if (!skipTrivia()) {
                    return null;
                }
                if (atEnd() || peek() != '.') {
                    at = mark;
                    return name.toString();
                }
                at++;
                if (!skipTrivia()) {
                    return null;
                }
                String next = identifier();
                if (next == null) {
                    return null;
                }
                name.append('.').append(next);
            }
        }

        /** Skip a balanced {@code open}…{@code close} pair, strings, chars and comments included. */
        private boolean skipBalanced(char open, char close) {
            int depth = 0;
            while (!atEnd()) {
                char c = peek();
                if (c == '"') {
                    if (!skipStringLiteral()) {
                        return false;
                    }
                } else if (c == '\'') {
                    if (!skipCharacterLiteral()) {
                        return false;
                    }
                } else if (c == '/' && at + 1 < text.length()
                        && (text.charAt(at + 1) == '/' || text.charAt(at + 1) == '*')) {
                    if (!skipTrivia()) {
                        return false;
                    }
                } else if (c == open) {
                    depth++;
                    at++;
                } else if (c == close) {
                    depth--;
                    at++;
                    if (depth == 0) {
                        return true;
                    }
                } else {
                    at++;
                }
            }
            return false;
        }

        /** Skip a single-line or block comment and the whitespace around it; {@code false} when unterminated. */
        private boolean skipTrivia() {
            while (!atEnd()) {
                char c = peek();
                if (Character.isWhitespace(c)) {
                    at++;
                } else if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                    int newline = text.indexOf('\n', at + 2);
                    at = newline < 0 ? text.length() : newline + 1;
                } else if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '*') {
                    int close = text.indexOf("*/", at + 2);
                    if (close < 0) {
                        return false;
                    }
                    at = close + 2;
                } else {
                    break;
                }
            }
            return true;
        }

        /** Skip one string literal; {@code false} for a text block or an unterminated literal. */
        private boolean skipStringLiteral() {
            if (text.startsWith("\"\"\"", at)) {
                // A text block's value depends on incidental indentation and escapes; refused, not guessed.
                return false;
            }
            at++;
            while (!atEnd()) {
                char c = text.charAt(at);
                if (c == '\\') {
                    at += 2;
                } else {
                    at++;
                    if (c == '"') {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Skip one character literal; {@code false} when unterminated. */
        private boolean skipCharacterLiteral() {
            at++;
            while (!atEnd()) {
                char c = text.charAt(at);
                if (c == '\\') {
                    at += 2;
                } else {
                    at++;
                    if (c == '\'') {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Read a Java identifier, or {@code null} when the next character does not start one. */
        private String identifier() {
            if (atEnd() || !Character.isJavaIdentifierStart(peek())) {
                return null;
            }
            int start = at++;
            while (!atEnd() && Character.isJavaIdentifierPart(peek())) {
                at++;
            }
            return text.substring(start, at);
        }

        private static boolean kindMatches(String keyword, String kind) {
            return switch (keyword) {
                case "class" -> "class".equals(kind);
                case "interface" -> "interface".equals(kind);
                case "enum" -> "enum".equals(kind);
                case "record" -> "record".equals(kind);
                default -> false;
            };
        }

        private boolean atEnd() {
            return at >= text.length();
        }

        private char peek() {
            return text.charAt(at);
        }
    }

    /**
     * The reuse decision for one file: whether its entry may be reused, why not when it may not, and the
     * type-parameter names it declares when it may.
     *
     * <p>Two answers in one value on purpose: the decoded names are what the pass-wide set needs, and a
     * file whose names are undecidable is exactly the file that must be parsed to obtain them.</p>
     */
    private record ReuseCheck(Set<String> typeParameters, String problem) {

        static ReuseCheck reuse(Set<String> typeParameters) {
            return new ReuseCheck(typeParameters, null);
        }

        static ReuseCheck parse(String problem) {
            return new ReuseCheck(Set.of(), problem);
        }

        /** Whether the file's facts may be reconstructed instead of parsed. */
        boolean reusable() {
            return problem == null;
        }
    }

    /**
     * Whether a file whose base entry is current may be reused, and if not, why.
     *
     * <p>It answers two things the walk needs together: whether the entry can supply every fact the
     * reconstruction reads, and, when it can, which type-parameter names it declares — the second being
     * the file's contribution to the pass-wide set the emitters resolve bare names against. A decode that
     * is undecidable is a parse, never a partial set.</p>
     */
    private static ReuseCheck checkReuse(FileMetadata entry, String source) {
        DeclaredTypeParameters declared = decodeDeclaredTypeParameters(entry, source);
        if (!declared.decidable()) {
            return ReuseCheck.parse(declared.problem());
        }
        String structural = cannotReconstruct(entry, declared.names(), source);
        return structural == null ? ReuseCheck.reuse(declared.names()) : ReuseCheck.parse(structural);
    }

    /**
     * Why a file whose base entry is current cannot be reused, or {@code null} when it can.
     *
     * <p>The check is the contract the reuse path depends on: every fact {@link #reconstructInterface}
     * reads must either be stored or be readable at a recorded range, and a fact it cannot read is a
     * parse rather than an approximation. It is deliberately conservative — a false "no" costs a parse,
     * a false "yes" costs a wrong generated tree.</p>
     *
     * @param declaredTypeParameters the names this file declares, decoded from its own declaration ranges
     *                               by {@link #decodeDeclaredTypeParameters}; a bare name's class literal
     *                               depends on whether it is one of them
     */
    private static String cannotReconstruct(FileMetadata entry, Set<String> declaredTypeParameters,
                                            String source) {
        for (ClassRecord row : entry.types()) {
            if (row.depth() != 0 || !"interface".equals(row.kind())) {
                continue;
            }
            String reason = cannotReconstruct(entry, row, declaredTypeParameters, source);
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    private static String cannotReconstruct(FileMetadata entry, ClassRecord row,
                                            Set<String> declaredTypeParameters, String source) {
        String view = simpleNameOf(row.fqn());
        if (row.span() == null) {
            return "the declaration of " + view + " records no range, so its recorded line is not recoverable";
        }
        for (TypeRelation relation : row.relations()) {
            String written = slice(source, relation.span());
            if (written == null) {
                return "the supertype " + relation.name() + " of " + view + " records no written range";
            }
            // The range must still name the relation the row records, or it points at something else.
            if (!TypeFacts.withoutTypeArguments(written.trim()).equals(relation.name())) {
                return "the recorded range of " + view + "'s supertype " + relation.name()
                        + " does not contain it";
            }
            if ("EntityBase".equals(simpleNameOf(relation.name()))) {
                String argument = typeArgument(written);
                if (argument == null || argument.contains("<") || argument.contains(",")) {
                    return "the id type of " + view + " is a type argument the base layer does not store"
                            + " and this range cannot read faithfully";
                }
                // The id type becomes a class literal (`toFullTypeName`), and a BARE name's literal
                // depends on the pass's type-parameter names. The names this file declares were decoded
                // from its declaration ranges, so `EntityBase<ID>` in a file that declares `<ID>` is
                // decided; a bare name that is NOT one of this file's type parameters is not, because
                // the pass-wide set also holds names declared in other files (and in an anonymous
                // class's methods, which no row describes). See the note at the head of this block.
                if (TypeLiterals.resolutionOf(argument, declaredTypeParameters)
                        == TypeLiterals.Resolution.DECLARED) {
                    return "the id type `" + argument + "` of " + view + " is a bare name that this file"
                            + " does not declare as a type parameter, so its class literal cannot be"
                            + " decided from the recorded ranges";
                }
            }
        }
        for (MemberRecord member : row.members()) {
            if (!isFieldAccessor(member)) {
                continue;
            }
            for (TypeAnnotation annotation : member.annotations()) {
                if ("FieldSource".equals(annotation.simpleName())
                        || ValidationGenerator.RECOGNISED.contains(annotation.simpleName())) {
                    continue;
                }
                // An annotation outside the recognised constraint vocabulary is read for its NAMESPACE,
                // which the entry does not store: only the range knows whether it was written qualified.
                if (annotation.span() == null) {
                    return "the annotation @" + annotation.simpleName() + " on " + view + "." + member.name()
                            + " records no range, so its namespace is not recoverable";
                }
            }
            // The same fact as the marker's id type: a bare type name's class literal depends on whether
            // it is a declared type parameter. The names this file declares were decoded, so a name that is
            // one of them is decided; one that is not may still be a type parameter of another file in the
            // pass-wide set, so it keeps the fallback.
            if (TypeLiterals.resolutionOf(member.type(), declaredTypeParameters)
                    == TypeLiterals.Resolution.DECLARED) {
                return "the declared type `" + member.type() + "` of " + view + "." + member.name()
                        + " is a bare name that this file does not declare as a type parameter, so its"
                        + " resolution cannot be decided from the recorded ranges";
            }
        }
        for (MemberRecord member : row.members()) {
            if (!isDiscriminatorCandidate(member)) {
                continue;
            }
            String declarationText = slice(source, member.span());
            if (declarationText == null) {
                return "the body of " + view + "." + member.name()
                        + " records no range, so its discriminator value is not recoverable";
            }
            if (!returnedStringLiteral(declarationText).decidable()) {
                return "the body of " + view + "." + member.name()
                        + " is a returned string literal this build cannot read, so its discriminator"
                        + " value is not recoverable";
            }
        }
        ClassRecord nestedRecord = nestedRecordRow(entry, row.fqn());
        if (nestedRecord != null) {
            String header = slice(source, nestedRecord.span());
            if (header == null || recordComponents(header) == null) {
                return "the component list of the nested record " + nestedRecord.fqn()
                        + " is not readable from its recorded range";
            }
        }
        return null;
    }

    /** Whether a member is a {@code default}, no-argument, non-void method — the shape a discriminator has. */
    private static boolean isDiscriminatorCandidate(MemberRecord member) {
        return member.kind() == MemberRecord.Kind.METHOD
                && member.parameters().isEmpty()
                && !"void".equals(member.type())
                && member.modifiers().contains("default")
                && member.hasBody();
    }

    /** The record {@code outerFqn} declares as a direct member, or {@code null}. */
    private static ClassRecord nestedRecordRow(FileMetadata entry, String outerFqn) {
        for (ClassRecord row : entry.types()) {
            if (outerFqn.equals(row.enclosing()) && "record".equals(row.kind())) {
                return row;
            }
        }
        return null;
    }

    /** Whether a member is a view field accessor, read from its base-layer facts (see {@link #isFieldAccessor}). */
    private static boolean isFieldAccessor(MemberRecord member) {
        if (member.kind() != MemberRecord.Kind.METHOD || !member.parameters().isEmpty()) {
            return false;
        }
        if ("void".equals(member.type())) {
            return false;
        }
        if (member.modifiers().contains("default") || member.modifiers().contains("static")) {
            return false;
        }
        return !FRAMEWORK_ACCESSORS.contains(member.name());
    }

    /**
     * The {@link InterfaceInfo} one base-entry row describes, with the property and attribute rules the
     * parse path applies — reached through {@link #reconstructProperty} and
     * {@link #reconstructViewAttributes}, so a rule has one owner and two sources.
     */
    private static InterfaceInfo reconstructInterface(FileMetadata entry, ClassRecord row, String source,
                                                     Map<String, List<String>> declaredTypes,
                                                     Map<String, List<Discriminator>> candidates) {
        String name = simpleNameOf(row.fqn());
        String packageName = packageOfFqn(row.fqn(), name);
        Map<String, String> importTable = importTableOf(entry.imports());

        List<MemberRecord> accessors = new ArrayList<>();
        for (MemberRecord member : row.members()) {
            if (isFieldAccessor(member)) {
                accessors.add(member);
            }
        }
        List<Property> properties = new ArrayList<>(accessors.size());
        for (MemberRecord accessor : accessors) {
            properties.add(reconstructProperty(entry, name, packageName, accessor, source, importTable,
                    declaredTypes));
        }

        List<Discriminator> declared = new ArrayList<>();
        for (MemberRecord member : row.members()) {
            if (!isDiscriminatorCandidate(member)) {
                continue;
            }
            String literal = returnedStringLiteral(slice(source, member.span())).value();
            if (literal != null) {
                declared.add(new Discriminator(member.name(), literal));
            }
        }
        if (!declared.isEmpty()) {
            candidates.put(row.fqn(), declared);
        }

        List<String> supertypes = new ArrayList<>(row.relations().size());
        for (TypeRelation relation : row.relations()) {
            supertypes.add(slice(source, relation.span()));
        }
        ClassRecord nestedRecord = nestedRecordRow(entry, row.fqn());
        return new InterfaceInfo(packageName, name, supertypes, properties,
                reconstructViewAttributes(entry, row, accessors, source), entityBaseIdType(row, source),
                row.span() == null ? -1 : lineAt(source, row.span().start()),
                nestedRecord == null ? null : recordComponents(slice(source, nestedRecord.span())),
                row.modifiers().contains("public"), null, entry.path());
    }

    /** {@code hr.a.b.Outer} → {@code hr.a.b}, given the row's own simple name. */
    private static String packageOfFqn(String fqn, String simpleName) {
        return fqn.length() > simpleName.length() ? fqn.substring(0, fqn.length() - simpleName.length() - 1) : "";
    }

    /**
     * The {@code EntityBase<Id>} type argument, read from the written supertype the row's range points at.
     *
     * <p>{@code cannotReconstruct} has already refused a file whose argument is not a plain type name, so
     * this cannot disagree with the parse path's {@code arguments.get(0).toString()}.</p>
     */
    private static String entityBaseIdType(ClassRecord row, String source) {
        for (TypeRelation relation : row.relations()) {
            if (!"EntityBase".equals(simpleNameOf(relation.name()))) {
                continue;
            }
            String argument = typeArgument(slice(source, relation.span()));
            if (argument != null) {
                return argument;
            }
        }
        return null;
    }

    /**
     * One accessor's {@link Property}, from its base-layer member row.
     *
     * <p>The {@code @FieldSource} decoding is the parse path's rule expressed over written argument text:
     * a named argument is {@code name = value}, an unnamed one is the retired single-member form whose
     * single value is the kind. {@code typeImportsFor} is the same method the parse path calls, with the
     * same import table (from {@code imports.json} / the entry) and the same declared-type index.</p>
     */
    private static Property reconstructProperty(FileMetadata entry, String declaringName,
                                                String declaringPackage,
                                                MemberRecord member, String source,
                                                Map<String, String> importTable,
                                                Map<String, List<String>> declaredTypes) {
        String name = member.name();
        String type = member.type();
        String fieldKind = null;
        String column = null;
        String relation = null;
        String expression = null;
        int annotationLine = -1;

        TypeAnnotation fieldSource = annotationNamed(member.annotations(), "FieldSource");
        if (fieldSource != null) {
            annotationLine = fieldSource.span() == null ? -1 : lineAt(source, fieldSource.span().start());
            boolean named = false;
            for (Argument argument : arguments(fieldSource.arguments())) {
                if (argument.name() == null) {
                    continue;
                }
                named = true;
                String value = argument.value();
                switch (argument.name()) {
                    case "kind" -> fieldKind = extractEnumValue(value);
                    case "column" -> column = stripQuotes(value);
                    case "relation" -> relation = stripQuotes(value);
                    case "expression" -> expression = stripQuotes(value);
                    default -> { }
                }
            }
            if (!named) {
                for (Argument argument : arguments(fieldSource.arguments())) {
                    if (argument.name() == null) {
                        fieldKind = extractEnumValue(argument.value());
                        break;
                    }
                }
            }
        }

        List<hr.hrg.jcodebuddy.engine.meta.SourceLocation> locations = new ArrayList<>();
        locations.add(new hr.hrg.jcodebuddy.engine.meta.SourceLocation(
                declaringName, "accessor", entry.path(), member.line()));
        if (annotationLine > 0) {
            locations.add(new hr.hrg.jcodebuddy.engine.meta.SourceLocation(
                    declaringName, "annotation", entry.path(), annotationLine));
        }
        return new Property(name, type, fieldKind, column, relation, expression, member.line(),
                reconstructConstraints(member, source, importTable, declaringName + "." + name),
                typeImportsFor(name, type, declaringPackage, importTable, declaredTypes),
                entry.path(), locations);
    }

    /**
     * The constraint annotations on one accessor, rebuilt from the stored names and argument text.
     *
     * <p>The namespace is the one part a stored name does not carry (the entry keeps the SIMPLE name), so
     * an annotation outside the recognised vocabulary is looked up at its own range — that is the fact
     * that decides whether a constraint the generator has no semantics for is still reported as one. The
     * recognition rule itself stays in {@link ValidationGenerator}.</p>
     */
    private static List<FieldConstraint> reconstructConstraints(MemberRecord member, String source,
                                                               Map<String, String> importTable,
                                                               String location) {
        List<FieldConstraint> constraints = new ArrayList<>();
        for (TypeAnnotation annotation : member.annotations()) {
            FieldConstraint constraint = ValidationGenerator.constraintOfWritten(
                    writtenAnnotationName(annotation, source), renderedArguments(annotation.arguments()),
                    importTable, location, activeDivergences);
            if (constraint != null) {
                constraints.add(constraint);
            }
        }
        return constraints;
    }

    /**
     * The annotation's name as the source spells it: the stored simple name, or — when the entry recorded
     * a range — the qualified name read back from the file, which is the only way the namespace survives.
     */
    private static String writtenAnnotationName(TypeAnnotation annotation, String source) {
        String written = slice(source, annotation.span());
        if (written == null) {
            return annotation.name();
        }
        String text = written.trim();
        if (text.startsWith("@")) {
            text = text.substring(1).trim();
        }
        int end = 0;
        while (end < text.length() && (Character.isJavaIdentifierPart(text.charAt(end)) || text.charAt(end) == '.')) {
            end++;
        }
        return end == 0 ? annotation.name() : text.substring(0, end);
    }

    /**
     * A view's {@code @View} attributes, decoded from the stored annotation arguments.
     *
     * <p>The shape is the one the parse path sees: a named argument is {@code name = value}, and an
     * argument with no name is the form the real annotation does not declare. {@code DEFAULT} is still
     * resolved by {@link GenLevelResolver} — never here — so validation and generation cannot disagree
     * about a level.</p>
     */
    private static ViewAttributes reconstructViewAttributes(FileMetadata entry, ClassRecord row,
                                                           List<MemberRecord> accessors, String source) {
        TypeAnnotation view = annotationNamed(row.annotations(), "View");
        if (view == null) {
            return null;
        }
        ViewAnnotationReader.Parsed parsed = ViewAnnotationReader.parseText(view.arguments());
        ViewAttributes attributes = parsed.attributes();
        List<String> fieldNames = new ArrayList<>(accessors.size());
        for (MemberRecord accessor : accessors) {
            fieldNames.add(accessor.name());
        }
        ClassRecord nestedRecord = nestedRecordRow(entry, row.fqn());
        boolean hasWrite = false;
        for (ClassRecord nested : entry.types()) {
            if (row.fqn().equals(nested.enclosing()) && "interface".equals(nested.kind())
                    && "Write".equals(simpleNameOf(nested.fqn()))) {
                hasWrite = true;
                break;
            }
        }
        GenLevelResolver.Resolved resolved = GenLevelResolver.resolve(attributes.gen(),
                nestedRecord == null ? null : recordComponents(slice(source, nestedRecord.span())),
                nestedRecord == null ? null : simpleNameOf(nestedRecord.fqn()),
                hasWrite, fieldNames);
        return new ViewAttributes(resolved.level(), attributes.discriminatorField(), attributes.addons(),
                attributes.dto());
    }

    /**
     * The discriminators the reconstructed views declare, resolved once the whole interface map exists.
     *
     * <p>The rule is {@link #discriminatorOf}'s, in its order: an explicit
     * {@code @View(discriminatorField = …)} names the accessor, otherwise the accessor must override an
     * abstract one a marker declares — a question about the view's supertype chain, which is why this
     * cannot be answered while a file is being reconstructed on its own.</p>
     */
    private static Map<String, Discriminator> resolveReconstructedDiscriminators(
            Map<String, List<Discriminator>> candidates, Map<String, InterfaceInfo> interfaceMap) {
        if (candidates.isEmpty()) {
            return Map.of();
        }
        Map<String, Discriminator> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, List<Discriminator>> entry : candidates.entrySet()) {
            InterfaceInfo view = interfaceMap.get(entry.getKey());
            if (view == null) {
                continue;
            }
            String explicit = view.view() == null ? null : view.view().discriminatorField();
            boolean explicitGiven = explicit != null && !explicit.isBlank();
            for (Discriminator candidate : entry.getValue()) {
                if (explicitGiven ? candidate.field().equals(explicit)
                        : overridesMarkerAccessor(view, candidate.field(), interfaceMap)) {
                    resolved.put(entry.getKey(), candidate);
                    break;
                }
            }
        }
        return resolved;
    }

    /** A written annotation argument: its attribute name, or {@code null} for the unnamed member form. */
    private record Argument(String name, String value) {
    }

    /** The written arguments of an annotation, split into {@code name = value} pairs the way they were written. */
    private static List<Argument> arguments(List<String> written) {
        List<Argument> arguments = new ArrayList<>(written.size());
        for (String argument : written) {
            int assignment = assignmentSplit(argument);
            arguments.add(assignment < 0 ? new Argument(null, argument.trim())
                    : new Argument(argument.substring(0, assignment).trim(),
                            argument.substring(assignment + 1).trim()));
        }
        return arguments;
    }

    /** The index of the {@code =} that makes an annotation argument a named one, or {@code -1}. */
    private static int assignmentSplit(String argument) {
        int depth = 0;
        for (int i = 0; i < argument.length(); i++) {
            char c = argument.charAt(i);
            if (c == '(' || c == '{' || c == '[' || c == '<') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']' || c == '>') {
                depth = Math.max(0, depth - 1);
            } else if (c == '=' && depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Annotation argument text in the rendered form {@code ValidationGenerator} qualifies. */
    private static String renderedArguments(List<String> written) {
        StringBuilder sb = new StringBuilder();
        for (Argument argument : arguments(written)) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            if (argument.name() != null) {
                sb.append(argument.name()).append(" = ");
            }
            sb.append(argument.value());
        }
        return sb.toString();
    }

    /** The named annotation on a member, by simple name, or {@code null}. */
    private static TypeAnnotation annotationNamed(List<TypeAnnotation> annotations, String simpleName) {
        for (TypeAnnotation annotation : annotations) {
            if (annotation.simpleName().equals(simpleName)) {
                return annotation;
            }
        }
        return null;
    }

    /** The text {@code span} names, or {@code null} when the entry recorded no usable range (DEC-040 D4). */
    private static String slice(String source, TreeQueries.SourceSpan span) {
        if (source == null || span == null || span.start() < 0 || span.end() > source.length()
                || span.end() < span.start()) {
            return null;
        }
        return source.substring(span.start(), span.end());
    }

    /** The 1-based line {@code offset} sits on, or {@code -1} when it is outside the text. */
    private static int lineAt(String source, int offset) {
        if (source == null || offset < 0 || offset > source.length()) {
            return -1;
        }
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** {@code EntityBase<Long>} → {@code Long}; {@code null} when the written form declares no type argument. */
    private static String typeArgument(String written) {
        if (written == null) {
            return null;
        }
        String text = written.trim();
        int generic = text.indexOf('<');
        if (generic < 0 || !text.endsWith(">")) {
            return null;
        }
        String argument = text.substring(generic + 1, text.length() - 1).trim();
        return argument.isEmpty() ? null : argument;
    }

    /**
     * A record header's component names, decoded from the declaration slice.
     *
     * <p>Narrow by contract: it splits the parenthesised list at TOP-LEVEL commas only (so a generic
     * component's {@code Map<String, List<Long>>} stays one entry) and takes the last identifier of each
     * entry as the name (so an annotation or a modifier does not matter). {@code null} means "this build
     * cannot read it", which makes the file be parsed instead — never an empty or partial list.</p>
     */
    private static List<String> recordComponents(String header) {
        if (header == null) {
            return null;
        }
        int open = indexOfTopLevel(header, '(', 0);
        if (open < 0) {
            return null;
        }
        int close = matching(header, open, '(', ')');
        if (close < 0) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (String entry : splitTopLevel(header.substring(open + 1, close))) {
            String name = lastIdentifier(entry);
            if (name == null) {
                return null;
            }
            names.add(name);
        }
        return names;
    }

    /**
     * What a method declaration's body returns, as three answers rather than two.
     *
     * @param value     the returned string literal, when the body is exactly one {@code return "…";}
     * @param decidable {@code false} when this build cannot read the body, which is the only case that
     *                  makes the caller parse the file; {@code true} with a {@code null} value means the
     *                  body is definitely NOT a discriminator — the same answer the parse path reaches
     *                  for every shape that is not a single returned string literal
     */
    private record Returned(String value, boolean decidable) {
    }

    private static Returned returnedStringLiteral(String declarationText) {
        if (declarationText == null) {
            return new Returned(null, false);
        }
        int brace = indexOfTopLevel(declarationText, '{', 0);
        if (brace < 0) {
            return new Returned(null, true);
        }
        int close = matching(declarationText, brace, '{', '}');
        if (close < 0) {
            return new Returned(null, false);
        }
        String body = stripComments(declarationText.substring(brace + 1, close)).trim();
        if (!body.startsWith("return") || !body.endsWith(";")) {
            // More than one statement, or no return at all: the parse path requires exactly one
            // statement and it must be a return, so this is a definite "not a discriminator".
            return new Returned(null, true);
        }
        String statement = body.substring("return".length()).trim();
        statement = statement.substring(0, statement.length() - 1).trim();
        if (indexOfTopLevel(statement, ';', 0) >= 0) {
            return new Returned(null, true);
        }
        return stringLiteral(statement);
    }

    /**
     * The value of a single Java string literal expression, or a definite "not one".
     *
     * <p>A text block is reported as undecidable rather than guessed at: the parse path would accept it
     * (it is a {@code J.Literal} whose value is a String), and an incidental-indentation rule guessed
     * wrong would silently emit a different discriminator.</p>
     */
    private static Returned stringLiteral(String expression) {
        if (!expression.startsWith("\"")) {
            return new Returned(null, true);
        }
        if (expression.startsWith("\"\"\"")) {
            return new Returned(null, false);
        }
        int end = -1;
        for (int i = 1; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '"') {
                end = i;
                break;
            }
        }
        if (end != expression.length() - 1) {
            // Not one literal on its own: a concatenation, or text after the closing quote.
            return new Returned(null, end >= 0);
        }
        String value = unescape(expression.substring(1, end));
        // A literal whose escapes this build cannot read is UNDECIDABLE (value null, decidable false);
        // `unescape` answering null is the only way a real string literal fails to decode here.
        return new Returned(value, value != null);
    }

    private static String unescape(String literal) {
        StringBuilder out = new StringBuilder(literal.length());
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (c != '\\' || i + 1 >= literal.length()) {
                out.append(c);
                continue;
            }
            char next = literal.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 's' -> out.append(' ');
                case '"' -> out.append('"');
                case '\'' -> out.append('\'');
                case '\\' -> out.append('\\');
                case 'u' -> {
                    if (i + 4 >= literal.length()) {
                        return null;
                    }
                    out.append((char) Integer.parseInt(literal.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                // An octal escape or an escape this build does not know: the literal is real and its
                // value is not readable here, so it is UNDECIDABLE rather than "not a discriminator".
                default -> {
                    return null;
                }
            }
        }
        return out.toString();
    }

    /** The index of {@code wanted} at bracket depth zero, or {@code -1}. */
    private static int indexOfTopLevel(String text, char wanted, int from) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (depth == 0 && c == wanted) {
                return i;
            }
            if (c == '(' || c == '<' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == '>' || c == ']' || c == '}') {
                depth = Math.max(0, depth - 1);
            }
        }
        return -1;
    }

    /** The index of the bracket that closes the one at {@code open}, or {@code -1}. */
    private static int matching(String text, int open, char opening, char closing) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == opening) {
                depth++;
            } else if (c == closing) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** A comma-separated list split at bracket depth zero. */
    private static List<String> splitTopLevel(String text) {
        List<String> entries = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '<' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == '>' || c == ']' || c == '}') {
                depth = Math.max(0, depth - 1);
            }
            if (c == ',' && depth == 0) {
                entries.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        if (!current.toString().isBlank()) {
            entries.add(current.toString());
        }
        return entries;
    }

    /** The last identifier in an entry — a record component's name, whatever precedes it. */
    private static String lastIdentifier(String entry) {
        String text = stripComments(entry).trim();
        int end = text.length();
        while (end > 0 && !Character.isJavaIdentifierPart(text.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        return start == end ? null : text.substring(start, end);
    }

    /** The text without its comments — so a comma or a brace inside one cannot be read as structure. */
    private static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ");
    }

    /**
     * The same table, built from the import LINES the base layer stores.
     *
     * <p>{@code FileMetadata.imports} is {@code TreeQueries.importLines}'s output — {@code import a.b.C;}
     * / {@code import static …;} / {@code import a.b.*;} — so this reads the same rule back rather than
     * inventing a second one: a static or wildcard import contributes no simple-name entry, exactly as
     * {@link #importTableOf(J.CompilationUnit)} decides. It exists because a reconstructed view (E10) has
     * the lines and no unit.</p>
     */
    private static Map<String, String> importTableOf(List<String> importLines) {
        Map<String, String> table = new LinkedHashMap<>();
        if (importLines == null) {
            return table;
        }
        for (String line : importLines) {
            String text = line == null ? "" : line.trim();
            if (!text.startsWith("import ")) {
                continue;
            }
            text = text.substring("import ".length()).trim();
            if (text.endsWith(";")) {
                text = text.substring(0, text.length() - 1).trim();
            }
            if (text.startsWith("static ") || text.endsWith(".*")) {
                continue;
            }
            int dot = text.lastIndexOf('.');
            if (dot > 0) {
                table.put(text.substring(dot + 1), text);
            }
        }
        return table;
    }

    private static String extractEnumValue(String value) {
        // Handle FieldKind.DERIVED or just DERIVED
        int dot = value.lastIndexOf('.');
        return dot >= 0 ? value.substring(dot + 1) : value;
    }

    private static String stripQuotes(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        return v.isEmpty() ? null : v;
    }

    /**
     * The marker-level union of every view's fields.
     *
     * <p><strong>The union's semantics are unchanged</strong> (DEC-028 § 0.3): a non-derived
     * declaration wins over a derived one, the first view to declare a field owns its location, and a
     * view is looked up in the marker's own package — the lookup this method has always used, which
     * {@code unionPropertiesByView} therefore reproduces exactly rather than replaces.</p>
     *
     * <p>What changed is only <em>where the property lists come from</em>. They are the ones the
     * emission loop already computed, so this method no longer calls
     * {@link #collectViewProperties} a second time — which reported every dropped type parameter and
     * every unusable constraint a second time, and was the reason § 4.5's trap (c) says
     * {@code reportAndFilter} must run once per view (plan.metadata-locations § 4.8).</p>
     */
    private static List<EntityFieldMeta> collectEntityFields(List<ViewMeta> views, InterfaceInfo marker,
                                                             Map<String, InterfaceInfo> interfaceMap,
                                                             Map<String, List<Property>> unionPropertiesByView) {
        // Merge all fields from all views into entity-wide map
        LinkedHashMap<String, EntityFieldMeta> fieldMap = new LinkedHashMap<>();

        // id field is always first
        String idType = marker != null && marker.entityBaseIdType() != null ? toFullTypeName(marker.entityBaseIdType()) : "java.lang.Object";
        List<String> idViews = views.stream().map(ViewMeta::name).collect(Collectors.toList());
        EntityFieldMeta idField = new EntityFieldMeta("id", idType, "COLUMN", null, null, null, -1, idViews);
        for (String vn : idViews) idField.typeByView.put(vn, idType);
        fieldMap.put("id", idField);

        for (ViewMeta view : views) {
            // The marker's-package lookup, preserved: `unionPropertiesByView` was filled with exactly
            // this key by the marker loop, and the fallback keeps the method usable on its own.
            String unionKey = getQualifiedName(marker.packageName(), view.name());
            List<Property> fullProps = unionPropertiesByView != null
                    ? unionPropertiesByView.getOrDefault(unionKey, List.of())
                    : collectViewProperties(interfaceMap.get(unionKey), marker, interfaceMap);
            for (Property prop : fullProps) {
                String propKind = prop.fieldKind() != null ? prop.fieldKind() : "COLUMN";
                if (fieldMap.containsKey(prop.name())) {
                    EntityFieldMeta existing = fieldMap.get(prop.name());
                    if (!existing.views.contains(view.name())) {
                        existing.views.add(view.name());
                    }
                    existing.typeByView.put(view.name(), prop.type());
                    // Non-derived field takes priority over derived for primary type
                    if ("DERIVED".equals(existing.fieldKind) && !"DERIVED".equals(propKind)) {
                        existing.type = prop.type();
                        existing.fieldKind = propKind;
                        existing.column = prop.column();
                        existing.relation = prop.relation();
                        existing.expression = prop.expression();
                        existing.sourcePath = prop.sourcePath();
                    } else if (existing.sourcePath == null) {
                        // The first view to declare a field owns its location; a view that only
                        // inherits it must not leave the field without a path when one is known.
                        existing.sourcePath = prop.sourcePath();
                    }
                } else {
                    List<String> viewList = new ArrayList<>();
                    viewList.add(view.name());
                    EntityFieldMeta fm = new EntityFieldMeta(prop.name(), prop.type(), propKind, prop.column(), prop.relation(), prop.expression(), prop.lineNumber(), viewList);
                    fm.sourcePath = prop.sourcePath();
                    fm.typeByView.put(view.name(), prop.type());
                    fieldMap.put(prop.name(), fm);
                }
            }
        }

        return new ArrayList<>(fieldMap.values());
    }

    /**
     * Reads {@code @View} through the shared, shape-blind {@link ViewAnnotationReader}
     * (plan.dsflash § 8.1/3.2, § 4.5/G9) — never by casting to a {@code NormalAnnotationExpr},
     * because the bare {@code @View} marker form is live on {@code PersonDto} and
     * {@code PersonUpdateForm} and a shape-restricted parser drops both views and their enums.
     *
     * <p>{@code DEFAULT} is resolved by {@link GenLevelResolver} (the single owner, § 4.7/DR-3);
     * this method supplies the field names rule 1 needs.</p>
     */
    private static ViewAttributes parseViewAnnotation(J.ClassDeclaration decl) {
        J.Annotation generateEntity = TreeQueries.annotationNamed(decl, "GenerateEntity");
        if (generateEntity != null) {
            return new ViewAttributes(entityBuilderLevel(generateEntity), "", List.of(), false);
        }
        J.Annotation view = TreeQueries.annotationNamed(decl, "View");
        if (view == null) {
            return null;
        }
        ViewAnnotationReader.Parsed parsed = ViewAnnotationReader.parse(view);
        ViewAttributes attributes = parsed.attributes();

        List<String> fieldNames = TreeQueries.methodsOf(decl).stream()
                .filter(EntityMetadataGenerator::isFieldAccessor)
                .map(J.MethodDeclaration::getSimpleName)
                .collect(Collectors.toList());

        GenLevelResolver.Resolved resolved = GenLevelResolver.resolve(attributes.gen(), decl, fieldNames);
        // `dto` is carried through verbatim: it is not a generation level, so nothing resolves it, and
        // dropping it here is what a reader would notice last — the view would simply behave as if it
        // carried no marker, and the projection pass would emit nothing for it.
        return new ViewAttributes(resolved.level(), attributes.discriminatorField(), attributes.addons(),
                attributes.dto());
    }

    /** Map {@code @GenerateEntity(variant = ...)} to the existing cumulative builder levels. */
    private static GenLevel entityBuilderLevel(J.Annotation annotation) {
        String value = "BUILDER";
        if (annotation.getArguments() != null) {
            for (org.openrewrite.java.tree.Expression argument : annotation.getArguments()) {
                if (argument instanceof J.Assignment assignment
                        && assignment.getVariable() instanceof J.Identifier name
                        && "variant".equals(name.getSimpleName())) {
                    value = assignment.getAssignment().toString();
                }
            }
        }
        value = value.substring(value.lastIndexOf('.') + 1);
        return switch (value) {
            case "TRACKING" -> GenLevel.BUILDER_TRACKED;
            case "BOTH" -> GenLevel.BUILDER_ALL;
            default -> GenLevel.BUILDER;
        };
    }

    /**
     * The type argument {@code decl} passes to {@code EntityBase}, or {@code null}.
     *
     * <p>Phase 6: {@code getExtendedTypes()} becomes {@link TreeQueries#supertypeTypes} — the LST holds
     * an <em>interface's</em> {@code extends} clause in {@code getImplements()} and leaves
     * {@code getExtends()} {@code null}, so reading {@code getExtends()} alone (MIGRATION-CAVEATS.md
     * § 1.3) finds no supertype for the commonest shape in this module: {@code interface PersonEntity
     * extends EntityBase<Long>}. That is not a near miss — it makes every marker interface look like a
     * non-marker, which empties the whole pass with no exception raised. The <em>type argument</em> then
     * comes from the LST's own node: a generic supertype is a {@code J.ParameterizedType} whose type
     * parameters are on {@code getTypeParameters()}, while a bare supertype has none.</p>
     */
    private static String parseEntityBaseIdType(J.ClassDeclaration decl) {
        for (org.openrewrite.java.tree.TypeTree supertype : TreeQueries.supertypeTypes(decl)) {
            if (supertype instanceof J.ParameterizedType parameterized
                    && "EntityBase".equals(TreeQueries.simpleTypeName(parameterized.getClazz()))) {
                List<org.openrewrite.java.tree.Expression> arguments = parameterized.getTypeParameters();
                if (arguments != null && !arguments.isEmpty()) {
                    return arguments.get(0).toString();
                }
            }
        }
        return null;
    }

    private static String getQualifiedName(String pkg, String name) {
        return (pkg.isEmpty() ? "" : pkg + ".") + name;
    }

    /** Reads a {@code gen} value back from the metadata JSON, defaulting to META. */
    private static GenLevel parseGenLevel(String text) {
        if (text != null) {
            for (GenLevel level : GenLevel.values()) {
                if (level.name().equals(text)) {
                    return level;
                }
            }
        }
        return GenLevel.META;
    }

    /**
     * Whether an interface is an entity-marker <strong>root</strong>.
     *
     * <p>Two ways, and they are the same idea applied to different depths:</p>
     * <ul>
     *   <li>it declares {@code EntityBase<Id>} among its own supertypes (the common case — the
     *       example's {@code PaymentMethod} after the hierarchy was flattened, and every
     *       {@code *Entity} marker);</li>
     *   <li>or it reaches such an interface through a chain of supertypes that contains no other
     *       marker — i.e. it <em>is</em> the first thing between {@code EntityBase} and the views.
     *       The example's {@code PaymentMethod extends PaymentMethodEntity extends
     *       EntityBase<Long>} is the case, where {@code PaymentMethodEntity} is the declaring
     *       interface.</li>
     * </ul>
     *
     * <p>Deliberately <strong>not</strong> "reaches {@code EntityBase} transitively": that would
     * also be true of every view, and would hide the whole view set from discovery.</p>
     */
    private static boolean isMarkerEntityOrRoot(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap) {
        if (info.isMarkerEntity()) {
            return true;
        }
        Set<String> visited = new HashSet<>();
        return isMarkerEntityOrRootRecursive(info, interfaceMap, visited);
    }

    private static boolean isMarkerEntityOrRootRecursive(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap,
                                                         Set<String> visited) {
        if (info == null || !visited.add(getQualifiedName(info.packageName(), info.name()))) {
            return false;
        }
        for (String extName : info.extendsTypes()) {
            String simple = extName.replaceAll("<.*>$", "").trim();
            String simpleName = simpleNameOf(simple);
            if ("EntityBase".equals(simpleName)) {
                return true;
            }
            InterfaceInfo parent = interfaceMap.containsKey(simple)
                    ? interfaceMap.get(simple)
                    : findViewInfo(interfaceMap, info.packageName(), simpleName);
            if (parent == null) {
                continue;
            }
            // A parent that is itself a marker is the marker; this interface is a view under it.
            if (parent.isMarkerEntity()) {
                continue;
            }
            if (isMarkerEntityOrRootRecursive(parent, interfaceMap, visited)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the view is (transitively) derived from the given marker — the "belongs to this
     * entity" test, as distinct from {@link #reachesEntityRoot} which asks "is this an entity at
     * all".
     */
    private static boolean isDerivedFromMarker(InterfaceInfo info, InterfaceInfo marker,
                                               Map<String, InterfaceInfo> interfaceMap) {
        if (info == null) {
            return false;
        }
        return isDerivedFrom(info, marker, interfaceMap);
    }

    /**
     * Whether an interface has a path (through its declared supertypes) to {@code EntityBase}.
     *
     * <p>This is the "is this an entity at all" test, and it decides which creator a view's metadata
     * enum can carry: the array-backed proxy requires {@code EntityBase<ID>}, so a view without one
     * is materialized by a concrete record instead. It is deliberately <strong>not</strong> part of
     * the discovery predicate — `PersonCreateForm` extends nothing and is still a view (§ 4.5/G8
     * rule 0).</p>
     */
    private static boolean reachesEntityRoot(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap) {
        Set<String> visited = new HashSet<>();
        return reachesEntityRootRecursive(info, interfaceMap, visited);
    }

    private static boolean reachesEntityRootRecursive(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap,
                                                      Set<String> visited) {
        if (info == null || !visited.add(getQualifiedName(info.packageName(), info.name()))) {
            return false;
        }
        if (info.entityBaseIdType() != null) {
            return true; // this IS an entity marker
        }
        for (String extName : info.extendsTypes()) {
            if (extName.contains("<")) {
                extName = extName.substring(0, extName.indexOf('<'));
            }
            int dot = extName.lastIndexOf('.');
            String simple = dot >= 0 ? extName.substring(dot + 1) : extName;
            if ("EntityBase".equals(simple.trim())) {
                return true;
            }
            InterfaceInfo parent = interfaceMap.get(getQualifiedName(info.packageName(), extName));
            if (parent == null) {
                // Try the dotted form the source may carry.
                parent = findViewInfo(interfaceMap, info.packageName(), simple.trim());
            }
            if (reachesEntityRootRecursive(parent, interfaceMap, visited)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Finds a view's {@link InterfaceInfo}, preferring the marker's package and falling back to a
     * simple-name search.
     *
     * <p>The fallback is required because a view may be declared in a different package from the
     * marker it derives from: the example's {@code paymentMethod.entity.PaymentMethodAuditable} is
     * marker-derived from {@code example.Auditable}, and the pre-fix lookup
     * ({@code interfaceMap.get(marker.package + "." + view.name)}) simply missed it, which made the
     * emitter fall back to the marker's package and emit a META referring to a class that does not
     * exist.</p>
     */
    private static InterfaceInfo findViewInfo(Map<String, InterfaceInfo> interfaceMap, String markerPackage, String viewName) {
        InterfaceInfo direct = interfaceMap.get(getQualifiedName(markerPackage, viewName));
        if (direct != null) {
            return direct;
        }
        for (InterfaceInfo info : interfaceMap.values()) {
            if (info.name().equals(viewName)) {
                return info;
            }
        }
        return null;
    }

    /**
     * The discriminator value a concrete polymorphic view declares.
     *
     * <p>§ 9/4.9 requires generation to supply each subclass's {@code discriminatorValue}. The
     * example declares it the way a hand-written sealed hierarchy naturally does — a
     * {@code default} accessor overriding an accessor the family's root declares abstract, and
     * returning a plain string literal:</p>
     *
     * <pre>{@code
     * public sealed interface PaymentMethod extends EntityBase<Long> {
     *     String type();                                  // the root declares the accessor
     * }
     * @View()
     * public non-sealed interface PayPalPaymentMethod extends PaymentMethod {
     *     default String type() { return "PAYPAL"; }       // the view declares the value
     * }
     * }</pre>
     *
     * <p><strong>Recognised by shape, not by name.</strong> The generator does not look for a field
     * called {@code type}: it looks for a {@code default} no-arg method whose body is a single
     * {@code return} of a string literal <em>and</em> whose name overrides an abstract accessor
     * declared by a marker interface in the view's supertype chain. That is what makes the accessor
     * the discriminator rather than an ordinary computed property, and it means a family may name its
     * discriminator whatever it likes (the {@code PolymorphicGenerationTest} fixture names it
     * {@code kind}). An explicit {@code @View(discriminatorField = "…")} still wins when present, as
     * the declarative spelling of the same fact.</p>
     *
     * <p>Deliberately <strong>no {@code "type"} fallback</strong>: an earlier version defaulted the
     * accessor name to the literal {@code "type"}, which is a naming convention the generator would
     * have had to publish and which silently mis-read any family that named the field otherwise.</p>
     *
     * @param view         the concrete view, as discovered by the pass
     * @param interfaceMap every parsed interface in the pass, keyed by qualified name
     * @return the literal, or {@code null} when the view declares no discriminator
     */
    private static String discriminatorValueOf(InterfaceInfo view, Map<String, InterfaceInfo> interfaceMap) {
        Discriminator discriminator = discriminatorOf(view, interfaceMap);
        return discriminator == null ? null : discriminator.value();
    }

    /** A polymorphic view's discriminator field and the value its own default accessor returns. */
    private record Discriminator(String field, String value) {
    }

    private static Discriminator discriminatorOf(InterfaceInfo view, Map<String, InterfaceInfo> interfaceMap) {
        if (view == null) {
            return null;
        }
        if (view.declaration() == null) {
            // A view reconstructed from its base entry (E10): the literal was recovered from the member's
            // recorded range, and whether it really is the discriminator was decided once the interface
            // map existed — by this same method's rule, in `resolveReconstructedDiscriminators`.
            return activeDiscriminators.get(getQualifiedName(view.packageName(), view.name()));
        }
        String explicit = view.view() == null ? null : view.view().discriminatorField();
        boolean explicitGiven = explicit != null && !explicit.isBlank();

        for (J.MethodDeclaration method : TreeQueries.methodsOf(view.declaration())) {
            if (!TreeQueries.isDefaultMethod(method)
                    || !TreeQueries.hasNoParameters(method)
                    || TreeQueries.isVoidReturn(method)) {
                continue;
            }
            if (explicitGiven) {
                if (!method.getSimpleName().equals(explicit)) {
                    continue;
                }
            } else if (!overridesMarkerAccessor(view, method.getSimpleName(), interfaceMap)) {
                continue;
            }
            var body = method.getBody();
            if (body == null || body.getStatements() == null || body.getStatements().size() != 1) {
                continue;
            }
            var statement = body.getStatements().get(0);
            if (statement instanceof org.openrewrite.java.tree.J.Return returnStatement) {
                var expression = returnStatement.getExpression();
                // A string literal is one `J.Literal` discriminated by its primitive, not a dedicated
                // `StringLiteralExpr` node (MIGRATION-CAVEATS.md § 2).
                if (expression instanceof J.Literal literal && literal.getValue() instanceof String text) {
                    return new Discriminator(method.getSimpleName(), text);
                }
            }
        }
        return null;
    }

    /**
     * Whether {@code methodName} overrides an abstract, no-arg, non-void accessor declared by a
     * <em>marker</em> interface in the view's supertype chain.
     *
     * <p>The marker requirement is what separates a discriminator from an ordinary {@code default}
     * property: only the family's root declares the accessor that every member must answer, so only
     * there does a literal-carrying override mean "this is my discriminant".</p>
     */
    private static boolean overridesMarkerAccessor(InterfaceInfo view, String methodName,
                                                   Map<String, InterfaceInfo> interfaceMap) {
        return overridesMarkerAccessorRecursive(view, methodName, interfaceMap, new HashSet<>());
    }

    private static boolean overridesMarkerAccessorRecursive(InterfaceInfo info, String methodName,
                                                            Map<String, InterfaceInfo> interfaceMap,
                                                            Set<String> visited) {
        if (info == null || !visited.add(getQualifiedName(info.packageName(), info.name()))) {
            return false;
        }
        for (String extName : info.extendsTypes()) {
            String simple = simpleNameOf(extName.replaceAll("<.*>$", "").trim());
            InterfaceInfo parent = findViewInfo(interfaceMap, info.packageName(), simple);
            if (parent == null) {
                continue;
            }
            if (parent.isMarkerEntity() && declaresAbstractAccessor(parent, methodName)) {
                return true;
            }
            if (overridesMarkerAccessorRecursive(parent, methodName, interfaceMap, visited)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the interface declares the named accessor with no body — i.e. requires an answer. */
    private static boolean declaresAbstractAccessor(InterfaceInfo info, String methodName) {
        if (info == null) {
            return false;
        }
        J.ClassDeclaration decl = info.declaration();
        if (decl == null) {
            // A reconstructed interface has no tree; its members come from the base entry, which records
            // the same facts this loop tests (modifiers, parameters, return type, whether there is a
            // body). The class table is that projection, so this asks the same model (DEC-041 D8).
            ClassRecord row = activeClassIndex == null ? null
                    : activeClassIndex.row(getQualifiedName(info.packageName(), info.name()));
            if (row == null) {
                return false;
            }
            for (MemberRecord member : row.members()) {
                if (!member.name().equals(methodName)
                        || member.kind() != MemberRecord.Kind.METHOD
                        || member.modifiers().contains("default")
                        || member.modifiers().contains("static")
                        || member.hasBody()
                        || !member.parameters().isEmpty()
                        || "void".equals(member.type())) {
                    continue;
                }
                return true;
            }
            return false;
        }
        for (J.MethodDeclaration method : TreeQueries.methodsOf(decl)) {
            if (!method.getSimpleName().equals(methodName)
                    || TreeQueries.isDefaultMethod(method)
                    || TreeQueries.isStaticMethod(method)
                    // An abstract interface method has no body: the LST models that as a null body,
                    // where JavaParser had an empty Optional.
                    || method.getBody() != null
                    || !TreeQueries.hasNoParameters(method)
                    || TreeQueries.isVoidReturn(method)) {
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * Whether the marker's hand-written field enum exists and declares permitted subtypes.
     *
     * <p>The enum is a <strong>separate file</strong> from the marker interface, so it cannot be
     * found in the marker's own compilation unit — an earlier version looked there and therefore
     * always answered "no", which silently dropped every discriminant. The search walks the parsed
     * units the pass already holds.</p>
     */
    private static boolean rootDeclaresPermittedSubtypes(InterfaceInfo marker, Map<String, InterfaceInfo> interfaceMap) {
        String rootEnumName = marker.name() + "_";
        // The enum is a separate file from the marker interface, so it cannot be found in the marker's
        // own unit — an earlier version looked there and always answered "no", silently dropping every
        // discriminant. The pass's retained units are the search space; every unit it parsed is in
        // `parsedCompilationUnits`, so there is nothing to gather from the interface map.
        for (J.CompilationUnit cu : parsedCompilationUnits) {
            for (J.ClassDeclaration decl : TreeQueries.typeDeclarations(cu)) {
                if (decl.getKind() != J.ClassDeclaration.Kind.Type.Enum
                        || !decl.getSimpleName().equals(rootEnumName)) {
                    continue;
                }
                return declaresPopulatedDefaultViewMeta(decl);
            }
        }
        return false;
    }

    /**
     * Whether an enum's constants build a {@code DefaultViewMeta} with a non-empty discriminator array.
     *
     * <p>Phase 6: JavaParser answered this with {@code findAll(ObjectCreationExpr.class)} plus a check of
     * the argument's {@code ArrayInitializerExpr}. The LST collapses the construction and its initialiser
     * differently — an object creation is a {@link J.NewClass} and an array literal is a
     * {@link J.NewArray} whose initialiser may be <strong>null</strong> when the array is only
     * dimensioned (the same null-instead-of-empty shape MIGRATION-CAVEATS.md § 1.6 records), so the
     * emptiness test is null-safe rather than {@code isEmpty()}.</p>
     */
    private static boolean declaresPopulatedDefaultViewMeta(J.ClassDeclaration enumDeclaration) {
        for (J.NewClass creation : TreeQueries.findAll(enumDeclaration, J.NewClass.class)) {
            if (creation.getClazz() == null
                    || !"DefaultViewMeta".equals(TreeQueries.simpleTypeName(creation.getClazz()))) {
                continue;
            }
            List<org.openrewrite.java.tree.Expression> arguments = creation.getArguments();
            if (arguments == null) {
                continue;
            }
            for (org.openrewrite.java.tree.Expression argument : arguments) {
                if (!(argument instanceof J.NewArray array)) {
                    continue;
                }
                if (array.getInitializer() != null && !array.getInitializer().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }
    /**
     * Whether this interface is a write/tracking <em>surface</em> rather than a view
     * (plan.dsflash § 4.5/G8 rule 1). The live witness is
     * {@code person.entity.PersonSummary.Write extends PersonSummary, ViewWriter}: it derives from
     * the marker, so the marker-only predicate discovered it as a view and produced the orphan
     * {@code Write_.java} with exactly {@code PersonSummary_}'s constants.
     */
    private static boolean isFrameworkSurface(InterfaceInfo info) {
        for (String ext : info.extendsTypes()) {
            String simple = ext.contains("<") ? ext.substring(0, ext.indexOf('<')) : ext;
            int dot = simple.lastIndexOf('.');
            if (dot >= 0) {
                simple = simple.substring(dot + 1);
            }
            if (FRAMEWORK_TYPES.contains(simple.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a declaration is nested inside another type — the generator's own emitted output lives
     * there.
     *
     * <p>Phase 6: decided from the enclosing chain the traversal captured, because an LST node does not
     * know its parent. Callers must therefore come through
     * {@link TreeQueries#typesWithEnclosing} rather than asking for a flat type list.</p>
     */
    private static boolean isNested(List<J.ClassDeclaration> enclosing) {
        return enclosing != null && !enclosing.isEmpty();
    }

    private static boolean isDerivedFrom(InterfaceInfo candidate, InterfaceInfo marker, Map<String, InterfaceInfo> interfaceMap) {
        if (candidate.name().equals(marker.name())) {
            return false;
        }

        Set<String> visited = new HashSet<>();
        return isDerivedFromRecursive(candidate, marker, interfaceMap, visited);
    }

    private static boolean isDerivedFromRecursive(InterfaceInfo candidate, InterfaceInfo marker, Map<String, InterfaceInfo> interfaceMap, Set<String> visited) {
        if (visited.contains(candidate.name())) {
            return false;
        }
        visited.add(candidate.name());

        for (String extName : candidate.extendsTypes()) {
            if (extName.contains("<")) {
                extName = extName.substring(0, extName.indexOf('<'));
            }

            if (extName.equals(marker.name()) || extName.equals(marker.packageName() + "." + marker.name())) {
                return true;
            }

            InterfaceInfo parent = interfaceMap.get(getQualifiedName(candidate.packageName(), extName));
            if (parent != null && isDerivedFromRecursive(parent, marker, interfaceMap, visited)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Writes one marker document (DEC-029).
     *
     * <p><strong>No source path appears in the output.</strong> Every file the document mentions is named
     * by the <strong>fully qualified name</strong> of the type that file declares, and the paths
     * themselves are written once, in {@code .jcodebuddy/index/classes.json}. The single path-like value
     * here is {@code classIndex}, the pointer to that table, and it points at the index rather than at a
     * source file.</p>
     *
     * <p>The FQN is not an id and is not deliberately opaque: it is the name an IDE's rename refactor
     * updates in a text file, which is the reason this document has no surrogate key
     * ({@link ClassIndex}'s class comment states the trade).</p>
     *
     * <p>A file the index does not know is a <strong>bug</strong>, not a fallback: {@link #fileFqn} fails
     * loudly rather than writing the path into the document, because doing so would quietly break the one
     * rule the index exists to keep and would leave a consumer with two sources of truth that can
     * disagree.</p>
     */
    private static String toJson(EntityMeta entityMeta, ClassIndex index,
                                 Map<String, ViewInputs.Inputs> inputsByView) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        appendJsonField(sb, "entityName", entityMeta.entityName(), true);
        appendJsonField(sb, "package", entityMeta.packageName(), true);
        appendJsonField(sb, "markerInterface", entityMeta.markerInterface(), true);
        appendJsonField(sb, "idType", entityMeta.idType(), true, 2);
        // The marker is a class like any other the metadata is about, so it gets the same pair every
        // other link on the page is made of: its file (by FQN) and its declaration line. REC-027's
        // "no scan for the marker's link" is what `markerLine` is for.
        appendJsonField(sb, "markerFile", fileFqn(index, entityMeta.markerSourcePath()), true, 2);
        appendJsonField(sb, "markerLine", entityMeta.markerLine(), true, 2);
        appendJsonField(sb, "classIndex", index.documentPointer(), true, 2);

        sb.append("  \"views\": [\n");
        for (int i = 0; i < entityMeta.views().size(); i++) {
            ViewMeta view = entityMeta.views().get(i);
            sb.append("    {\n");
            appendJsonField(sb, "name", view.name(), true, 6);
            appendJsonField(sb, "lineNumber", view.lineNumber(), true, 6);
            appendJsonField(sb, "file", fileFqn(index, view.sourcePath()), true, 6);
            sb.append("      \"extends\": [");

            sb.append(view.extendsTypes().stream().map(EntityMetadataGenerator::escapeJson).map(s -> "\"" + s + "\"").collect(Collectors.joining(", ")));
            sb.append("],\n");
            appendJsonField(sb, "gen", view.genName(), true, 6);
            appendJsonField(sb, "discriminatorField", view.discriminatorField(), true, 6);
            sb.append("      \"addons\": [");
            sb.append(view.addons().stream().map(EntityMetadataGenerator::escapeJson).map(s -> "\"" + s + "\"").collect(Collectors.joining(", ")));
            sb.append("],\n");
            appendJsonField(sb, "dto", view.dto(), true, 6);
            appendJsonInputs(sb, "inputs", inputsByView.get(ViewInputs.key(view)), true, 6);
            sb.append("      \"properties\": [\n");
            for (int j = 0; j < view.properties().size(); j++) {
                Property prop = view.properties().get(j);
                sb.append("        {\n");
                appendJsonField(sb, "name", prop.name(), true, 8);
                // DEC-047 (plan step 6.10): the accessor's Bean Validation annotations are a fact the
                // source pass already resolved and the enum already emits. They were missing from the
                // document, so a consumer reading only the JSON could not see what the generated enum
                // carries. Written before `type` so every existing key keeps its comma decision.
                if (!prop.constraints().isEmpty()) {
                    appendJsonConstraints(sb, prop.constraints(), 8);
                }
                sb.append("        \"type\": ");
                boolean hasFieldKind = prop.fieldKind() != null;
                appendJsonType(sb, parseTypeDescriptor(prop.type()), true, 0);
                appendJsonField(sb, "lineNumber", prop.lineNumber(), true, 8);
                // The file that declares THIS accessor: an inherited field is declared in a different
                // interface than the view that exposes it, so the view's own file is not the answer.
                appendJsonField(sb, "file", fileFqn(index, prop.sourcePath()), hasFieldKind, 8);
                if (prop.fieldKind() != null) {
                    appendJsonField(sb, "fieldKind", prop.fieldKind(), prop.column() != null || prop.relation() != null || prop.expression() != null, 8);
                    if (prop.column() != null) {
                        appendJsonField(sb, "column", prop.column(), prop.relation() != null || prop.expression() != null, 8);
                    }
                    if (prop.relation() != null) {
                        appendJsonField(sb, "relation", prop.relation(), prop.expression() != null, 8);
                    }
                    if (prop.expression() != null) {
                        appendJsonField(sb, "expression", prop.expression(), false, 8);
                    }
                }
                sb.append("        }");
                if (j < view.properties().size() - 1) sb.append(",");
                sb.append("\n");
            }
            sb.append("      ],\n");
            appendJsonArtifacts(sb, view.artifacts(), index,
                    inputsByView.get(ViewInputs.key(view)));
            sb.append(",\n");
            appendJsonViewFields(sb, view.fields(), index);
            sb.append("\n");
            sb.append("    }");
            if (i < entityMeta.views().size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append("  ],\n");

        // Entity-wide field summary
        sb.append("  \"allFields\": [\n");
        for (int i = 0; i < entityMeta.allFields().size(); i++) {
            EntityFieldMeta f = entityMeta.allFields().get(i);
            sb.append("    {\n");
            appendJsonField(sb, "name", f.name, true, 6);
            sb.append("      \"type\": ");
            appendJsonType(sb, parseTypeDescriptor(f.type), true, 0);
            appendJsonField(sb, "lineNumber", f.lineNumber, true, 6);
            appendJsonField(sb, "file", fileFqn(index, f.sourcePath), true, 6);
            appendJsonField(sb, "fieldKind", f.fieldKind, true, 6);
            if (f.column != null) {
                appendJsonField(sb, "column", f.column, true, 6);
            }
            if (f.relation != null) {
                appendJsonField(sb, "relation", f.relation, true, 6);
            }
            if (f.expression != null) {
                appendJsonField(sb, "expression", f.expression, true, 6);
            }
            sb.append("      \"views\": [");
            sb.append(f.views.stream().map(v -> "\"" + escapeJson(v) + "\"").collect(Collectors.joining(", ")));
            sb.append("],\n");
            // typeByView: always present, shows type per view
            sb.append("      \"typeByView\": {\n");
            int tvIdx = 0;
            for (Map.Entry<String, String> entry : f.typeByView.entrySet()) {
                sb.append("        \"" + escapeJson(entry.getKey()) + "\": ");
                appendJsonType(sb, parseTypeDescriptor(entry.getValue()), tvIdx < f.typeByView.size() - 1, 0);
                tvIdx++;
            }
            sb.append("      }\n");
            sb.append("    }");
            if (i < entityMeta.allFields().size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append("  ]\n");
        sb.append("}");
        return sb.toString();
    }

    /**
     * The fully qualified name of the primary type of the file at {@code moduleRelativePath}, or
     * {@code null} for a path the pass did not record (a synthesised field such as the inherited
     * {@code id}).
     *
     * <p>{@code null} is the convention {@code allFields[].file} already had for "declared outside this
     * source root", so a genuinely unknown file keeps the spelling it had rather than gaining a third
     * one — and it is the only case in which a null may reach the JSON: an <em>unregistered</em> path
     * throws, because that is a bug in the pass rather than a fact about the tree.</p>
     */
    private static String fileFqn(ClassIndex index, String moduleRelativePath) {
        if (moduleRelativePath == null || moduleRelativePath.isBlank()) {
            return null;
        }
        return index.fqnForPath(moduleRelativePath);
    }

    /**
     * The artifact inventory of one view, one artifact per line.
     *
     * <p>{@code header} is omitted for a hand-written artifact, which is how a consumer tells a
     * generated file from one the developer owns without reading either: the generator's own DEC-021
     * header is the only source of a description.</p>
     */
    private static void appendJsonArtifacts(StringBuilder sb, List<hr.hrg.hipster.entity.tooling.meta.ArtifactMeta> artifacts,
                                            ClassIndex index, ViewInputs.Inputs inputs) {
        sb.append("      \"artifacts\": [");
        if (artifacts.isEmpty()) {
            sb.append("]");
            return;
        }
        sb.append("\n");
        for (int i = 0; i < artifacts.size(); i++) {
            hr.hrg.hipster.entity.tooling.meta.ArtifactMeta artifact = artifacts.get(i);
            sb.append("        { \"id\": ").append(artifact.id())
                    .append(", \"name\": \"").append(escapeJson(artifact.name()))
                    .append("\", \"kind\": \"").append(escapeJson(artifact.kind()))
                    .append("\", \"file\": \"").append(escapeJson(fileFqn(index, artifact.file())))
                    .append("\", \"line\": ").append(artifact.line())
                    .append(", \"generated\": ").append(artifact.generated())
                    .append(", \"own\": ").append(artifact.own());
            if (artifact.header() != null) {
                sb.append(", \"header\": \"").append(escapeJson(artifact.header())).append("\"");
            }
            appendJsonInputsInline(sb, "inputs", inputs);
            sb.append(" }");
            sb.append(i < artifacts.size() - 1 ? ",\n" : "\n");
        }
        sb.append("      ]");
    }

    /**
     * The per-field location maps of one view, in DEC-023 ledger order.
     *
     * <p>{@code at} is written as quoted object keys ({@code "2": { … }}) so any JSON parser reads it the
     * same way: a JSON object's keys are strings, and a consumer that iterates with
     * {@code Object.keys} must see the same artifact ids the writer put in.</p>
     *
     * <p><strong>Comma discipline</strong> (§ 3.2.7): this writer is a {@code StringBuilder} with an
     * explicit trailing-comma decision per insertion, and there is no formatter to catch a mistake — a
     * wrong comma produces a document only the tests reject.</p>
     */
    private static void appendJsonViewFields(StringBuilder sb,
                                             List<hr.hrg.hipster.entity.tooling.meta.ViewFieldMeta> fields,
                                             ClassIndex index) {
        sb.append("      \"fields\": [");
        if (fields.isEmpty()) {
            sb.append("]");
            return;
        }
        sb.append("\n");
        for (int i = 0; i < fields.size(); i++) {
            hr.hrg.hipster.entity.tooling.meta.ViewFieldMeta field = fields.get(i);
            sb.append("        {\n");
            appendJsonField(sb, "name", field.name(), true, 8);
            appendJsonField(sb, "ordinal", field.ordinal(), true, 8);
            // Every key here is followed by at least `at`, so every one of them carries its comma; the
            // last insertion before `at` must not be the one that forgets it. `fieldKind` is always
            // written — an unannotated accessor is a COLUMN, which is a fact rather than an absence.
            sb.append("        \"type\": ");
            appendJsonType(sb, parseTypeDescriptor(field.type()), true, 0);
            appendJsonField(sb, "fieldKind", field.fieldKind(), true, 8);
            if (field.column() != null) {
                appendJsonField(sb, "column", field.column(), true, 8);
            }
            if (field.relation() != null) {
                appendJsonField(sb, "relation", field.relation(), true, 8);
            }
            if (field.expression() != null) {
                appendJsonField(sb, "expression", field.expression(), true, 8);
            }
            appendJsonAt(sb, field);
            sb.append("        }");
            sb.append(i < fields.size() - 1 ? ",\n" : "\n");
        }
        sb.append("      ]");
    }

    /**
     * One field's {@code at} map: artifact id → role → line, in artifact order then role order.
     *
     * <p>Written on <strong>one line</strong> rather than one artifact per line, which is what keeps the
     * map cheap: it is the densest part of the document (a field has up to eight locations) and the
     * only part whose shape is fixed by grouping rather than by pretty-printing. The grouping is what
     * makes it small — the artifact's name, kind and file are stated once, in the inventory, instead of
     * being repeated per location.</p>
     */
    private static void appendJsonAt(StringBuilder sb,
                                     hr.hrg.hipster.entity.tooling.meta.ViewFieldMeta field) {
        sb.append("        \"at\": {");
        if (field.at().isEmpty()) {
            sb.append("}\n");
            return;
        }
        int artifactIndex = 0;
        for (Map.Entry<Integer, Map<String, Integer>> artifact : field.at().entrySet()) {
            sb.append(artifactIndex == 0 ? " " : ", ");
            sb.append("\"").append(artifact.getKey()).append("\": {");
            int roleIndex = 0;
            for (Map.Entry<String, Integer> role : artifact.getValue().entrySet()) {
                sb.append(roleIndex == 0 ? " " : ", ");
                sb.append("\"").append(escapeJson(role.getKey())).append("\": ").append(role.getValue());
                roleIndex++;
            }
            sb.append(" }");
            artifactIndex++;
        }
        sb.append(" }\n");
    }

    private static void appendJsonField(StringBuilder sb, String key, String value, boolean trailingComma) {
        appendJsonField(sb, key, value, trailingComma, 2);
    }

    /**
     * The view's generated-from set (plan E3), written as a sorted FQN array.
     *
     * <p>Ordering is part of the format: two passes over the same tree must produce byte-identical
     * documents, and an FQN set that comes out in hash order would not. An unresolved set is still
     * written — E4 treats such a view as always affected — so an empty array means "fully resolved",
     * not "not computed".</p>
     */
    private static void appendJsonInputs(StringBuilder sb, String key, ViewInputs.Inputs inputs,
                                         boolean trailingComma, int indent) {
        sb.append(" ".repeat(indent)).append('"').append(escapeJson(key)).append("\": [");
        appendInputValues(sb, inputs);
        sb.append(']').append(trailingComma ? "," : "").append('\n');
    }

    /** The same array as an inline object member: {@code , "inputs": [ ... ]}. */
    private static void appendJsonInputsInline(StringBuilder sb, String key, ViewInputs.Inputs inputs) {
        sb.append(", \"").append(escapeJson(key)).append("\": [");
        appendInputValues(sb, inputs);
        sb.append(']');
    }

    private static void appendInputValues(StringBuilder sb, ViewInputs.Inputs inputs) {
        if (inputs == null || inputs.inputs().isEmpty()) {
            return;
        }
        List<String> values = new ArrayList<>(inputs.inputs());
        java.util.Collections.sort(values);
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('"').append(escapeJson(values.get(i))).append('"');
        }
    }

    private static void appendJsonField(StringBuilder sb, String key, String value, boolean trailingComma, int indent) {
        String indentStr = " ".repeat(indent);
        sb.append(indentStr).append("\"").append(key).append("\": ");
        if (value == null) {
            sb.append("null");
        } else {
            sb.append("\"").append(escapeJson(value)).append("\"");
        }
        if (trailingComma) sb.append(",");
        sb.append("\n");
    }

    private static void appendJsonField(StringBuilder sb, String key, Boolean value, boolean trailingComma, int indent) {
        String indentStr = " ".repeat(indent);
        sb.append(indentStr).append("\"").append(key).append("\": ");
        if (value == null) {
            sb.append("null");
        } else {
            sb.append(value);
        }
        if (trailingComma) sb.append(",");
        sb.append("\n");
    }

    private static void appendJsonField(StringBuilder sb, String key, int value, boolean trailingComma, int indent) {
        String indentStr = " ".repeat(indent);
        sb.append(indentStr).append("\"").append(key).append("\": ").append(value);
        if (trailingComma) sb.append(",");
        sb.append("\n");
    }

    /**
     * One property's Bean Validation constraints, in declaration order (DEC-047, plan step 6.10).
     *
     * <p>The key is {@code annotation} and its value is the {@link FieldConstraint#simpleName() simple
     * name}, which is the shape {@link #fromJson(String)} already reads ({@code "annotation"} →
     * {@code FieldConstraint.annotation}) — the document is the reader's contract, not a second
     * spelling. The argument text is the source text, unparsed, so a consumer sees exactly what the
     * author wrote: {@code "min = 1, max = 64"} rather than a re-rendered approximation.</p>
     *
     * <p>Only written when the field has at least one constraint, so an unconstrained field's document
     * is unchanged and the common case costs no keys.</p>
     */
    private static void appendJsonConstraints(StringBuilder sb,
                                              List<FieldConstraint> constraints,
                                              int indent) {
        String pad = " ".repeat(indent);
        sb.append(pad).append("\"constraints\": [\n");
        for (int i = 0; i < constraints.size(); i++) {
            FieldConstraint constraint = constraints.get(i);
            sb.append(pad).append("  { \"annotation\": \"").append(escapeJson(constraint.simpleName()))
                    .append("\", \"arguments\": \"").append(escapeJson(constraint.arguments()))
                    .append("\" }")
                    .append(i < constraints.size() - 1 ? "," : "")
                    .append("\n");
        }
        sb.append(pad).append("],\n");
    }

    /**
     * Escapes a value for the hand-rolled JSON writer.
     *
     * <p>Public because the class index writes its own table with the same escaping ({@link ClassIndex}
     * lives in its own package): two spellings of "how a string reaches JSON" is how the table and the
     * documents would drift apart on the first value that needs escaping.</p>
     */
    public static String escapeJson(String value) {
        if (value == null) {
            return null;
        }
        return hr.hrg.jcodebuddy.engine.MetadataJson.escape(value);
    }

    /**
     * Emits the {@code META} level for one view: the field enum in the shape
     * plan.dsflash § 8.3/3.7 requires ({@code implements FieldDef}, {@code javaType()},
     * {@code forName}, {@code NAME_MAPPER}, {@code META}) plus the DEC-021 header.
     *
     * <p><strong>Correction to the pre-3.7 behaviour:</strong> this used to route through
     * {@code withPropertyEnumMode()}, which emits {@code getPropertyType()}/{@code getPropertyName()}
     * and does <em>not</em> implement {@code FieldDef} — exactly what produced the broken
     * {@code hipster-entity-example} enums (§ 2.4). {@code propertyEnumMode} is retained only for
     * the tooling's own internal {@code Property} model, never for a view enum.</p>
     */
    /**
     * The creator expression for a view with no concrete record: the array-backed read proxy, which
     * is what {@code META}/{@code WRITABLE} levels materialize on.
     */
    static String proxyCreatorBody(ViewMeta view) {
        return "(Object[] values) -> ArrayBackedViewProxyFactory.createRead("
                + view.name() + ".class, "
                + "new EntityReadArray<" + view.name() + ", " + view.name() + "_>("
                + view.name() + "_.class, values), "
                + "NAME_MAPPER)";
    }

    /** The creator expression targeting an existing nested {@code <View>.Record}. */
    private static String nestedRecordCreatorBody(ViewMeta view, List<Property> allProperties) {
        StringBuilder sb = new StringBuilder();
        sb.append("(Object[] values) -> new ").append(view.name()).append(".Record(");
        for (int i = 0; i < allProperties.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('(').append(ViewTrackingBuilderGenerator.castType(allProperties.get(i).type()))
                    .append(") values[").append(i).append(']');
        }
        sb.append(')');
        return sb.toString();
    }

    /**
     * The component names of a usable nested {@code record} on the view, or {@code null}.
     *
     * <p>Read from the parsed source rather than assumed: § 8.4/3.10 says to recognize an existing
     * nested record <em>by shape</em> and generate {@code create()} against it, and § 4.5/G1 uses the
     * same component list to resolve {@code GenLevel.DEFAULT} to {@code RECORD}.</p>
     */
    private static List<String> nestedRecordComponents(InterfaceInfo viewInfo, Map<String, InterfaceInfo> interfaceMap) {
        if (viewInfo == null) {
            return null;
        }
        return viewInfo.nestedRecordComponents();
    }

    /**
     * The component names of the view's nested {@code record}, or {@code null} when it declares none.
     *
     * <p>Read from the syntax tree, not guessed: both the {@code DEFAULT} resolution rule
     * (§ 4.5/G1 rule 1) and the {@code RECORD} level's "recognize an existing nested record and do
     * not emit a second one" rule (§ 8.4/3.10) compare this list against the field enum order.</p>
     */
    private static List<String> nestedRecordComponents(J.ClassDeclaration decl) {
        if (decl.getBody() == null) {
            return null;
        }
        // Direct members only, and a record is a kind of J.ClassDeclaration rather than its own type —
        // so the test is the kind, not an `instanceof` (MIGRATION-CAVEATS.md § 1.4). The component list
        // is the primary constructor's parameters, which is the only place a record keeps them.
        for (org.openrewrite.java.tree.Statement member : decl.getBody().getStatements()) {
            if (!(member instanceof J.ClassDeclaration nested)
                    || nested.getKind() != J.ClassDeclaration.Kind.Type.Record) {
                continue;
            }
            List<String> components = new ArrayList<>();
            List<org.openrewrite.java.tree.Statement> primary = nested.getPrimaryConstructor();
            if (primary != null) {
                for (org.openrewrite.java.tree.Statement component : primary) {
                    if (component instanceof J.VariableDeclarations declarations) {
                        declarations.getVariables().forEach(variable ->
                                components.add(variable.getName().getSimpleName()));
                    }
                }
            }
            return components;
        }
        return null;
    }

    private static void generateViewPropertyEnum(Path outputDir, String packageName, ViewMeta view,
                                                 List<Property> fullProperties, String creatorBody,
                                                 DivergenceReporter divergences,
                                                 InterfaceInfo viewInfo,
                                                 Map<String, InterfaceInfo> interfaceMap)
            throws IOException {
        FieldBoilerplateGenerator.Builder builder = FieldBoilerplateGenerator
                .builder(packageName, view.name(), fullProperties)
                .withEnumTypeName(view.name() + "_")
                .withMetaCreatorBody(creatorBody)
                // § 2.1 of the follow-up plan: the field enum resolves a type name to a class literal, so
                // it must know which bare names are type parameters and therefore have none.
                .withTypeParameterNames(typeParameterNames)
                .withAdditionalImports(
                        "hr.hrg.hipster.entity.core.ArrayBackedViewProxyFactory",
                        "hr.hrg.hipster.entity.core.EntityReadArray")
                // The append-only ledger planner's entries (appended / retired / bootstrap-dropped
                // constants) flow into the pass's divergence report (R1.3, § 8.3/3.7a).
                .withDivergenceSink(divergences::addAll);

        // § 9/4.9: a concrete polymorphic view's META supplies the discriminator VALUE, read by shape
        // from the view's own `default <field>() { return "…"; }` (see discriminatorValueOf).
        //
        // The discriminator FIELD slot is deliberately left as a literal `null`. It belongs to the
        // root's hand-written enum, which is the artifact that binds the family together, and
        // DefaultViewMeta's fifth parameter is typed as the view's OWN field enum: a subclass could
        // only fill it by naming a constant of the root enum, which is a different type. An earlier
        // version emitted that reference and failed to compile; widening the parameter to FieldDef
        // instead broke every hand-written call site. Emitting `null` is also what the committed
        // example's generated subclasses do, so regeneration is a no-op.
        String discriminatorValue = discriminatorValueOf(viewInfo, interfaceMap);
        if (discriminatorValue != null) {
            builder = builder.withDiscriminatorValue(discriminatorValue);
            // The permitted-subtype list belongs to the ROOT only; a concrete subclass carries its
            // own value and an empty array, which is what `DefaultViewMeta.permittedSubtypes()`'s
            // documented default is for.
        }

        builder.generate(outputDir);
    }

    private static String toEnumConstant(String propertyName) {
        return propertyName
                .replaceAll("[^A-Za-z0-9]", "_")
                .replaceAll("([a-z])([A-Z])", "$1_$2")
                .toUpperCase();
    }

    /** The simple names an entity id legitimately uses; anything else single-identifier is a type parameter. */
    private static final Set<String> KNOWN_ID_TYPE_NAMES = Set.of(
            "Long", "Integer", "Short", "Byte", "String", "Object", "BigInteger", "BigDecimal",
            "UUID", "Character", "Boolean", "Double", "Float",
            "long", "int", "short", "byte", "char", "boolean", "double", "float");

    /**
     * The marker's id type as something that can appear in a generated declaration.
     *
     * <p>A generic marker reports its own type parameter — {@code example.Auditable<ID>} says its id
     * is {@code ID} — which is correct in the marker's source and meaningless in generated code: the
     * field enum's {@code classLiteral} maps that name to {@code java.lang.Object}, while a record
     * component or a builder field would be declared {@code ID id} and fail to compile. Resolving the
     * argument the view actually binds ({@code Auditable<Long>}) is § 8.2/3.6's symbol work; until
     * then {@code java.lang.Object} is the honest answer, and it is the same answer the metadata
     * already gives for that name, so the declaration and the enum agree.</p>
     */
    private static String emitSafeIdType(String idType) {
        String erased = idType.replaceAll("<.*>$", "").trim();
        if (erased.equals(simpleNameOf(erased)) && !KNOWN_ID_TYPE_NAMES.contains(erased)) {
            return "java.lang.Object";
        }
        return toFullTypeName(idType);
    }

    /**
     * The id type a view binds through {@code Identifiable<X>}, or {@code null} when it binds none.
     *
     * <p>For a markerless view this is the only knowable answer to "what is the id type?": the view
     * declares {@code extends Identifiable<Long>}, so the generated record's {@code id} component has
     * to be {@code Long} or the record does not implement the interface it claims to.</p>
     */
    private static String identifiableIdType(InterfaceInfo info, Map<String, InterfaceInfo> interfaceMap,
                                             Set<String> visited) {
        if (info == null || !visited.add(getQualifiedName(info.packageName(), info.name()))) {
            return null;
        }
        for (String ext : info.extendsTypes()) {
            String simple = simpleNameOf(ext.replaceAll("<.*>$", "").trim());
            if ("Identifiable".equals(simple)) {
                List<String> arguments = ViewTrackingBuilderGenerator.typeArguments(ext);
                if (arguments.size() == 1) {
                    return emitSafeIdType(arguments.get(0));
                }
            }
            String inherited = identifiableIdType(
                    findViewInfo(interfaceMap, info.packageName(), simple), interfaceMap, visited);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /**
     * The polymorphic families a patched view can address (DEC-048's 2026-10-09 amendment).
     *
     * <p>A family is a marker root plus the concrete views that declare a discriminator value, are at a
     * builder level, and declare a {@code Write}. Only roots that are <em>not</em> themselves views are
     * dispatched here: a view root has its own generated applier, and two classes with the same name would
     * be a collision. Members without an applier are excluded rather than emitted as a cast that cannot
     * call anything.</p>
     */
    private static List<ViewPatchApplierGenerator.Family> patchFamilies(
            Map<String, InterfaceInfo> interfaceMap, Path moduleRoot) throws IOException {
        Map<String, InterfaceInfo> roots = new LinkedHashMap<>();
        Map<String, String> fields = new LinkedHashMap<>();
        Map<String, List<ViewPatchApplierGenerator.Member>> members = new LinkedHashMap<>();
        for (InterfaceInfo view : interfaceMap.values()) {
            if (view.view() == null || !isBuilderLevel(view.view().gen())) {
                continue;
            }
            Discriminator discriminator = discriminatorOf(view, interfaceMap);
            if (discriminator == null) {
                continue;
            }
            InterfaceInfo root = discriminatorRoot(view, discriminator.field(), interfaceMap);
            if (root == null || root.view() != null) {
                continue;
            }
            Path source = view.sourcePath() == null || view.sourcePath().isBlank()
                    ? null
                    : moduleRoot.resolve(view.sourcePath());
            ViewWriteInterface write = ViewWriteInterface.readOrNull(source);
            if (write == null || write.setters().isEmpty()) {
                continue;
            }
            if (!ViewBuilderGenerator.implementsWrite(new ViewMeta(view.name(), view.extendsTypes(),
                    view.view().gen(), view.view().discriminatorField(), view.view().addons(), view.view().dto(),
                    view.properties(), view.lineNumber(), view.sourcePath()), view.properties(), source, null)) {
                continue;
            }
            String rootFqn = getQualifiedName(root.packageName(), root.name());
            roots.putIfAbsent(rootFqn, root);
            fields.putIfAbsent(rootFqn, discriminator.field());
            members.computeIfAbsent(rootFqn, ignored -> new ArrayList<>())
                    .add(new ViewPatchApplierGenerator.Member(view.packageName(), view.name(),
                            getQualifiedName(view.packageName(), view.name()), discriminator.value()));
        }
        List<ViewPatchApplierGenerator.Family> families = new ArrayList<>();
        for (Map.Entry<String, List<ViewPatchApplierGenerator.Member>> entry : members.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            InterfaceInfo root = roots.get(entry.getKey());
            families.add(new ViewPatchApplierGenerator.Family(root.packageName(), root.name(),
                    entry.getKey(), fields.get(entry.getKey()), entry.getValue()));
        }
        return families;
    }

    /** The nearest supertype that declares the discriminator accessor as an abstract method. */
    private static InterfaceInfo discriminatorRoot(InterfaceInfo view, String field,
                                                   Map<String, InterfaceInfo> interfaceMap) {
        for (InterfaceInfo candidate : interfaceMap.values()) {
            if (candidate == view || !isDerivedFrom(view, candidate, interfaceMap)) {
                continue;
            }
            // `declaresAbstractAccessor` answers from a syntax tree or, for a view reconstructed from its
            // base entry, from the class table — one rule, two sources (E10).
            if (declaresAbstractAccessor(candidate, field)) {
                return candidate;
            }
        }
        return null;
    }

    /** Whether a generation level emits the plain builder, hence a {@code toBuilder()} writer. */
    private static boolean isBuilderLevel(GenLevel level) {
        return level == GenLevel.BUILDER || level == GenLevel.BUILDER_TRACKED || level == GenLevel.BUILDER_ALL;
    }

    private static List<Property> collectViewProperties(InterfaceInfo viewInfo, InterfaceInfo marker, Map<String, InterfaceInfo> interfaceMap) {
        LinkedHashMap<String, Property> merged = new LinkedHashMap<>();

        // The `id` slot's type comes from, in order: the marker the view ACTUALLY derives from; the
        // `Identifiable<X>` the view (or a supertype) binds; `java.lang.Object`.
        //
        // The middle case matters for a view discovered by the `@View` seed alone. Such a view has no
        // marker, so there is no marker id type to borrow — and borrowing one is wrong twice over: the
        // claiming marker may be unrelated (`PersonCreateForm` extends nothing, so any marker may claim
        // it), and when that marker is generic it hands over a type parameter (`Auditable<ID>`), which
        // is not a class and cannot be declared in a record component. What IS knowable is the view's
        // own `Identifiable<Long>`: reading it is the small, targeted piece of type resolution § 8.2/3.6
        // asks for, applied only where a declaration cannot be emitted without it.
        boolean derivesFromMarker = marker != null && viewInfo != null
                && isDerivedFrom(viewInfo, marker, interfaceMap);
        String idType;
        if (derivesFromMarker && marker.entityBaseIdType() != null) {
            idType = emitSafeIdType(marker.entityBaseIdType());
        } else {
            String identified = identifiableIdType(viewInfo, interfaceMap, new HashSet<>());
            idType = identified != null ? identified : "java.lang.Object";
        }
        merged.put("id", new Property("id", idType, -1));

        Set<String> visited = new HashSet<>();
        collectInterfaceProperties(viewInfo, merged, interfaceMap, visited);

        // Addons are appended AFTER every own and inherited accessor (plan.dsflash § 4.5/G6).
        // This is the only placement compatible with R1: ordinals are append-only, so an addon field
        // may never be inserted into the middle of an existing run. An addon accessor whose name
        // already exists is skipped and the view's own declaration wins — a duplicate enum constant
        // would not compile.
        if (viewInfo != null && viewInfo.view() != null) {
            for (String addon : viewInfo.view().addons()) {
                InterfaceInfo addonInfo = findViewInfo(interfaceMap,
                        viewInfo.packageName(), addon);
                if (addonInfo == null) {
                    // Reported rather than silently skipped: an unresolvable addon is almost always a
                    // typo, and G6 requires the diagnostic.
                    activeDivergences.report("unresolved_addon", viewInfo.name(),
                            "@View(addons = " + addon + ".class) cannot be resolved to an indexed interface",
                            addon, "an interface in the indexed source", "fix the addon reference");
                    continue;
                }
                LinkedHashMap<String, Property> addonProperties = new LinkedHashMap<>();
                collectInterfaceProperties(addonInfo, addonProperties, interfaceMap, new HashSet<>());
                for (Property property : addonProperties.values()) {
                    if (merged.containsKey(property.name())) {
                        activeDivergences.report("addon_field_collision", viewInfo.name() + "." + property.name(),
                                "the addon " + addon + " declares an accessor the view already has",
                                property.name(), "the view's own declaration wins",
                                "no action: the addon field was skipped");
                        continue;
                    }
                    merged.put(property.name(), property);
                }
            }
        }

        return dropUnresolvedTypeParameters(viewInfo, new ArrayList<>(merged.values()));
    }

    /**
     * Removes accessors whose declared type is a type parameter, and reports each one
     * (plan.dsflash § 2.1 of the follow-up).
     *
     * <p>A type parameter is not a field type: it has no class literal for the field enum, and no
     * declaration for a record component or a builder field (a builder cannot repeat the view's
     * <em>method</em> type parameter, so {@code T value;} in the builder is an unbound symbol). The
     * first version of this fix only changed the class literal, which left the enum correct and the
     * builders uncompilable — the compile gate in {@code UnresolvedTypeNameTest} is what makes that
     * difference visible.</p>
     *
     * <p>Dropping the accessor is the honest answer because there is nothing the generator could emit
     * for it: a view that wants such a field has to name a concrete type, which is exactly what the
     * report line says. Dropping it also keeps the ordinal space consistent, because every emitter is
     * driven by this one list.</p>
     */
    private static List<Property> dropUnresolvedTypeParameters(InterfaceInfo viewInfo, List<Property> properties) {
        List<Property> resolvable = new ArrayList<>(properties.size());
        for (Property property : properties) {
            if (!TypeLiterals.isUnresolved(property.type(), typeParameterNames)) {
                resolvable.add(property);
                continue;
            }
            if (activeDivergences != null) {
                activeDivergences.report("type_unresolved",
                        (viewInfo == null ? "?" : viewInfo.name()) + "." + property.name(),
                        "the accessor's declared type is a type parameter of this source set, so it has "
                                + "no class literal and no declarable field type",
                        property.type() + " " + property.name() + "()",
                        "the accessor is not a field: name a concrete type instead",
                        "replace the type parameter with the concrete type the accessor returns, or "
                                + "bind it in the view's supertype");
            }
        }
        return resolvable;
    }

    private static void collectInterfaceProperties(InterfaceInfo current, LinkedHashMap<String, Property> merged, Map<String, InterfaceInfo> interfaceMap, Set<String> visited) {
        if (current == null || !visited.add(current.name())) {
            return;
        }

        for (String extName : current.extendsTypes()) {
            // Strip the type arguments FIRST. The example's `PersonAuditable extends Person,
            // Auditable<Long>` is the case: `extName` is the text `Auditable<Long>`, which contains
            // no dot, but an earlier version tested `extName.contains(".")` on the raw text and then
            // only stripped generics on the unqualified branch — so a parameterized supertype was
            // looked up verbatim under its generic spelling and never found, and the view silently
            // lost every accessor it inherited from that supertype.
            String simple = extName.replaceAll("<.*>$", "").trim();
            InterfaceInfo parent = interfaceMap.get(simple);
            if (parent == null) {
                parent = interfaceMap.get(getQualifiedName(current.packageName(), simple));
            }
            if (parent == null) {
                // A dotted declaration (`addon.other.Auditable`): try the simple name last, which is
                // what makes a cross-package supertype resolvable without an import table.
                parent = findViewInfo(interfaceMap, current.packageName(), simpleNameOf(simple));
            }
            collectInterfaceProperties(parent, merged, interfaceMap, visited);
        }

        for (Property prop : current.properties()) {
            if (merged.containsKey(prop.name())) {
                merged.remove(prop.name());
            }
            merged.put(prop.name(), prop);
        }
    }

    /** {@code addon.other.Auditable} &rarr; {@code Auditable}. */
    private static String simpleNameOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    private static String typeExpression(String rawType) {
        String type = rawType.trim();
        if (type.endsWith("[]")) {
            String element = typeExpression(type.substring(0, type.length() - 2));
            return "java.lang.reflect.Array.newInstance(" + element + ", 0).getClass()";
        }

        int genericStart = type.indexOf('<');
        if (genericStart < 0) {
            if (isPrimitiveType(type)) {
                return boxedPrimitiveClass(type) + ".class";
            }
            String literal = classLiteral(type);
            return literal + ".class";
        }

        String raw = type.substring(0, genericStart).trim();
        String args = type.substring(genericStart + 1, type.lastIndexOf('>'));
        String[] generics = splitGenerics(args);
        StringBuilder argExpr = new StringBuilder();
        for (int i = 0; i < generics.length; i++) {
            argExpr.append(typeExpression(generics[i]));
            if (i < generics.length - 1) argExpr.append(", ");
        }

        return "TypeUtils.parameterizedType(" + classLiteral(raw) + ".class, " + argExpr + ")";
    }

    private static String[] splitGenerics(String args) {
        List<String> tokens = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (char c : args.toCharArray()) {
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            }

            if (c == ',' && depth == 0) {
                tokens.add(current.toString().trim());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        if (current.length() > 0) {
            tokens.add(current.toString().trim());
        }
        return tokens.toArray(new String[0]);
    }

    private static boolean isPrimitiveType(String typeName) {
        return switch (typeName) {
            case "byte", "short", "int", "long", "float", "double", "boolean", "char" -> true;
            default -> false;
        };
    }

    private static boolean isBoxedPrimitiveType(String typeName) {
        return switch (typeName) {
            case "Byte", "Short", "Integer", "Long", "Float", "Double", "Boolean", "Character",
                 "java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.Long",
                 "java.lang.Float", "java.lang.Double", "java.lang.Boolean", "java.lang.Character" -> true;
            default -> false;
        };
    }

    private static String boxedPrimitiveClass(String typeName) {
        return switch (typeName) {
            case "byte" -> "java.lang.Byte";
            case "short" -> "java.lang.Short";
            case "int" -> "java.lang.Integer";
            case "long" -> "java.lang.Long";
            case "float" -> "java.lang.Float";
            case "double" -> "java.lang.Double";
            case "boolean" -> "java.lang.Boolean";
            case "char" -> "java.lang.Character";
            default -> null;
        };
    }

    private static String unboxedPrimitiveType(String boxedTypeName) {
        return switch (boxedTypeName) {
            case "java.lang.Byte" -> "byte";
            case "java.lang.Short" -> "short";
            case "java.lang.Integer" -> "int";
            case "java.lang.Long" -> "long";
            case "java.lang.Float" -> "float";
            case "java.lang.Double" -> "double";
            case "java.lang.Boolean" -> "boolean";
            case "java.lang.Character" -> "char";
            default -> null;
        };
    }

    /**
     * Every type-parameter name declared in the source set being generated (see
     * {@link TypeLiterals#typeParameterNames}).
     *
     * <p>A pass-level value, not a per-view one: it is a property of the tree that was read, and the
     * emitters that turn a type name into a class literal are static helpers. It is recomputed at the
     * start of every pass, so two passes over the same tree agree.</p>
     */
    private static Set<String> typeParameterNames = Set.of();

    /**
     * The literal a {@code .class} expression uses for a source type name.
     *
     * <p>Delegates to {@link TypeLiterals}, the one implementation, so the two emitters cannot drift
     * apart again (the follow-up plan's § 2.1). The type-parameter set travels with the pass; see
     * {@link #typeParameterNames}.</p>
     */
    private static String classLiteral(String typeName) {
        return TypeLiterals.classLiteral(typeName, typeParameterNames);
    }

    private static String toFullTypeName(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            return rawType;
        }

        String type = rawType.trim();
        if (type.endsWith("[]")) {
            String element = toFullTypeName(type.substring(0, type.length() - 2));
            return element + "[]";
        }

        int genericStart = type.indexOf('<');
        if (genericStart < 0) {
            return classLiteral(type);
        }

        String raw = type.substring(0, genericStart).trim();
        String args = type.substring(genericStart + 1, type.lastIndexOf('>'));
        String[] generics = splitGenerics(args);
        StringBuilder builder = new StringBuilder();
        builder.append(classLiteral(raw)).append("<");
        for (int i = 0; i < generics.length; i++) {
            builder.append(toFullTypeName(generics[i]));
            if (i < generics.length - 1) builder.append(", ");
        }
        builder.append(">");
        return builder.toString();
    }
}



