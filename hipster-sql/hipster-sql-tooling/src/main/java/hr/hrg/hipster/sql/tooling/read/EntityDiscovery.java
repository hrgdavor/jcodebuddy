package hr.hrg.hipster.sql.tooling.read;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;
import hr.hrg.jcodebuddy.generator.SourceLister;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Discovers {@code @HipsterEntity} interfaces in a source root and builds the generator's model.
 *
 * <p>The pass is source-visible by construction: it reads every {@code .java} file through
 * {@link SourceReader}, indexes the type declarations, and resolves {@code extends} clauses against that
 * index. It does not attribute, load classes or walk a classpath unless a {@link TypeOracle} was given
 * for unresolved simple names (DEC-030).</p>
 *
 * <p><strong>Inheritance follows the legacy processor's rule.</strong> A super-interface contributes its
 * accessors only when it is itself annotated {@code @HipsterEntity}; an unannotated super-interface is
 * skipped, and the walk is depth-first with the ancestry before the entity's own accessors. The walk has
 * a visited set, so a cycle is an {@code inheritance_cycle} divergence that fails that entity instead of
 * overflowing the stack. A repeated getter keeps the subtype's declaration and its original slot.</p>
 *
 * <p><strong>Options are read, not resolved.</strong> The entity's annotation and the package's
 * {@code package-info.java} annotation are returned as written; the generator applies the legacy
 * precedence (type, package, CLI/config, built-in) through
 * {@link hr.hrg.hipster.sql.tooling.options.GenerationOptions#resolve}.</p>
 *
 * <p><strong>Generated output is not read.</strong> A compilation unit whose first line is DEC-035's
 * file marker ({@code // @generated file ...}) is dropped before parsing: it is not in the type
 * index and contributes no divergence, so a tree that generates into itself never parses its own
 * output. A hand-written file never carries the marker.</p>
 */
public final class EntityDiscovery {

    private static final String HIPSTER_ENTITY = "hr.hrg.hipster.entity.HipsterEntity";
    private static final String HIPSTER_COLUMN = "hr.hrg.hipster.entity.HipsterColumn";
    /**
     * DEC-035's file-marker prefix: every generated artifact of this repository carries it on the
     * first line ({@code // @generated file <generator-fqn> — ...}), so the skip needs no generator
     * knowledge beyond the prefix.
     */
    private static final String FILE_MARKER_PREFIX = "// @generated file";
    private static final String JPA_ID = "javax.persistence.Id";
    private static final String JPA_COLUMN = "javax.persistence.Column";
    private static final String JPA_TRANSIENT = "javax.persistence.Transient";
    private static final String BEANS_TRANSIENT = "java.beans.Transient";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final String JSON_TYPE_INFO = "com.fasterxml.jackson.annotation.JsonTypeInfo";

    private EntityDiscovery() {
    }

    /**
     * What one pass found.
     *
     * @param entities       the generatable entities, sorted by FQN
     * @param packageOptions the {@code @HipsterEntity} options written in each package's
     *                       {@code package-info.java}, keyed by package
     * @param divergences    every condition the pass refused to guess about
     */
    public record Result(List<EntityModel> entities, Map<String, GenOptions> packageOptions,
                         List<String> divergences) {

        public Result {
            entities = List.copyOf(entities);
            packageOptions = Map.copyOf(packageOptions);
            divergences = List.copyOf(divergences);
        }

        /** Compatibility constructor for a pass with no package-level options. */
        public Result(List<EntityModel> entities, List<String> divergences) {
            this(entities, Map.of(), divergences);
        }
    }

    /** Read one source root. */
    public static Result discover(Path sourceRoot) throws IOException {
        return discover(sourceRoot, TypeOracle.empty());
    }

    /** Read one source root, resolving unimported simple type names against a classpath. */
    public static Result discover(Path sourceRoot, TypeOracle oracle) throws IOException {
        if (sourceRoot == null || !Files.isDirectory(sourceRoot)) {
            throw new IOException("not a source directory: " + sourceRoot);
        }
        List<String> divergences = new ArrayList<>();
        // The one lister (P0 of the central-source-access plan): the same answer every pass in this
        // reactor gives — build output, tool output and the tree's .gitignore exclusions applied, sorted
        // by path — instead of this pass's own walk, which took every .java with no exclusions at all.
        List<Path> files = SourceLister.javaFiles(sourceRoot);

        Map<String, SourceType> byFqn = new LinkedHashMap<>();
        Map<String, Map<String, SourceType>> byPackage = new LinkedHashMap<>();
        Map<String, PackageLevel> packages = new LinkedHashMap<>();

        for (Path file : files) {
            Compilation compilation = read(sourceRoot, file, divergences);
            if (compilation == null) {
                continue;
            }
            if (!compilation.wildcardPackages().isEmpty()) {
                divergences.add("wildcard_import, location=" + compilation.relativePath()
                        + ", imports=" + String.join(",", compilation.wildcardPackages())
                        + ", action=copied to generated source");
            }
            J.Package packageDeclaration = compilation.unit().getPackageDeclaration();
            if (file.getFileName().toString().equals("package-info.java")) {
                List<AnnotationModel> annotations = packageDeclaration == null
                        ? List.of() : annotationsOf(packageDeclaration.getAnnotations());
                AnnotationResolver resolver = AnnotationResolver.of(compilation.packageName(),
                        compilation.imports(), compilation.wildcardPackages());
                packages.put(compilation.packageName(), new PackageLevel(compilation.packageName(),
                        compilation.relativePath(),
                        GenOptions.fromAnnotation(resolver.find(annotations, HIPSTER_ENTITY))));
                continue;
            }
            for (TreeQueries.EnclosedType enclosed : TreeQueries.typesWithEnclosing(compilation.unit())) {
                SourceType type = sourceType(compilation, enclosed);
                byFqn.put(type.fqn(), type);
                if (type.topLevel()) {
                    byPackage.computeIfAbsent(type.packageName(), ignored -> new LinkedHashMap<>())
                            .put(type.simpleName(), type);
                }
            }
        }

        List<EntityModel> entities = new ArrayList<>();
        for (SourceType type : byFqn.values()) {
            if (!TreeQueries.isKind(type.declaration(), J.ClassDeclaration.Kind.Type.Interface)
                    || !hasEntityAnnotation(type)) {
                continue;
            }
            EntityModel entity = entityOf(type, byFqn, byPackage, packages.get(type.packageName()),
                    oracle, divergences);
            if (entity != null) {
                entities.add(entity);
            }
        }
        entities.sort(Comparator.comparing(EntityModel::fqn));

        Map<String, GenOptions> packageOptions = new LinkedHashMap<>();
        packages.forEach((name, level) -> {
            if (!level.options().isEmpty()) {
                packageOptions.put(name, level.options());
            }
        });
        return new Result(entities, packageOptions, divergences);
    }

    private static Compilation read(Path sourceRoot, Path file, List<String> divergences) {
        if (isGenerated(file)) {
            return null;
        }
        SourceReader.Read read;
        try {
            read = SourceReader.read(file);
        } catch (Exception e) {
            divergences.add("unreadable source " + relative(sourceRoot, file) + ": " + e.getMessage());
            return null;
        }
        if (!read.readable()) {
            divergences.add("unreadable source " + relative(sourceRoot, file));
            return null;
        }
        J.CompilationUnit unit = read.unit();
        return new Compilation(relative(sourceRoot, file), TreeQueries.packageName(unit),
                importsOf(unit), wildcardPackagesOf(unit), unit);
    }

    /**
     * True when the file's first line is a DEC-035 file marker — generated output, not a source to
     * read. A file that cannot be read here falls through to the normal unreadable-source report.
     */
    private static boolean isGenerated(Path file) {
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            return lines.findFirst().orElse("").startsWith(FILE_MARKER_PREFIX);
        } catch (IOException e) {
            return false;
        }
    }

    private static SourceType sourceType(Compilation compilation, TreeQueries.EnclosedType enclosed) {
        J.ClassDeclaration declaration = enclosed.declaration();
        List<String> names = new ArrayList<>();
        for (J.ClassDeclaration parent : enclosed.enclosing()) {
            names.add(parent.getName().getSimpleName());
        }
        names.add(declaration.getName().getSimpleName());
        String simpleName = names.get(names.size() - 1);
        StringBuilder fqn = new StringBuilder();
        if (!compilation.packageName().isEmpty()) {
            fqn.append(compilation.packageName()).append('.');
        }
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                fqn.append('.');
            }
            fqn.append(names.get(i));
        }
        boolean topLevel = enclosed.enclosing().isEmpty();
        return new SourceType(compilation, declaration, List.copyOf(enclosed.enclosing()),
                fqn.toString(), compilation.packageName(), simpleName, topLevel,
                annotationsOf(declaration.getLeadingAnnotations()));
    }

    private static EntityModel entityOf(SourceType root, Map<String, SourceType> byFqn,
                                        Map<String, Map<String, SourceType>> byPackage,
                                        PackageLevel packageLevel, TypeOracle oracle,
                                        List<String> divergences) {
        Map<String, String> imports = new LinkedHashMap<>(root.compilation().imports());
        Set<String> mergedFiles = new LinkedHashSet<>();
        mergedFiles.add(root.compilation().relativePath());
        Map<String, PropertyModel> properties = new LinkedHashMap<>();
        Map<String, PropertyModel> skipped = new LinkedHashMap<>();
        AnnotationResolver resolver = AnnotationResolver.of(root.compilation().packageName(),
                root.compilation().imports(), root.compilation().wildcardPackages());
        AnnotationModel entityAnnotation = resolver.find(root.annotations(), HIPSTER_ENTITY);
        String tableName = entityAnnotation == null ? root.simpleName()
                : entityAnnotation.stringArg("table", root.simpleName());
        boolean defaultRequired = entityAnnotation != null
                && entityAnnotation.booleanArg("defaultColumnsRequired", false);
        Set<String> wildcardImports = new LinkedHashSet<>(root.compilation().wildcardPackages());
        boolean valid = collect(root, root, byFqn, byPackage, properties, skipped, imports, mergedFiles,
                new LinkedHashSet<>(), wildcardImports, defaultRequired, divergences);
        if (!valid) {
            return null;
        }

        List<PropertyModel> orderedProperties = new ArrayList<>();
        boolean primarySeen = false;
        int ordinal = 0;
        for (PropertyModel property : properties.values()) {
            boolean primary = property.primary() && !primarySeen;
            if (primary) {
                primarySeen = true;
            } else if (property.primary()) {
                divergences.add("multiple_id, location=" + root.fqn() + "." + property.getterName()
                        + ", action=first @Id wins");
            }
            orderedProperties.add(new PropertyModel(ordinal++, property.name(), property.getterName(),
                    property.typeText(), property.transient_(), property.keepRest(), primary,
                    property.annotations(), property.initial(), property.columnName(),
                    property.sourcePath(), property.required(), property.sql(), property.customType(),
                    property.customTypeKey(), property.jsonIgnore()));
        }

        AnnotationModel annotation = entityAnnotation;
        String packageInfo = packageLevel == null ? "" : packageLevel.sourcePath();

        Map<String, String> resolvedImports = new LinkedHashMap<>(imports);
        resolveTypes(root.packageName(), orderedProperties, resolvedImports, oracle, divergences,
                root.fqn());
        return new EntityModel(generatedPackage(root), root.simpleName(), tableName,
                root.compilation().relativePath(), TreeQueries.supertypeTexts(root.declaration()),
                resolvedImports, orderedProperties, new ArrayList<>(skipped.values()),
                GenOptions.fromAnnotation(annotation), packageInfo,
                resolver.find(root.annotations(), JSON_TYPE_INFO) != null,
                List.copyOf(wildcardImports), root.packageName(), root.fqn());
    }

    /**
     * The legacy generated package: a top-level entity stays in its package; a nested entity moves to
     * {@code pkg.Enclosing_}, matching {@code HipsterSqlUtil.entityNamesPrefixArray}.
     */
    private static String generatedPackage(SourceType type) {
        if (type.topLevel()) {
            return type.packageName();
        }
        String fqn = type.fqn();
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn + "_" : fqn.substring(0, dot) + "_";
    }

    private static boolean hasEntityAnnotation(SourceType type) {
        AnnotationResolver resolver = AnnotationResolver.of(type.compilation().packageName(),
                type.compilation().imports(), type.compilation().wildcardPackages());
        return resolver.find(type.annotations(), HIPSTER_ENTITY) != null;
    }

    /**
     * Depth-first accessor collection: annotated super-interfaces first, then this declaration.
     * Returns {@code false} when an inheritance cycle makes the entity impossible to generate.
     */
    private static boolean collect(SourceType root, SourceType type, Map<String, SourceType> byFqn,
                                   Map<String, Map<String, SourceType>> byPackage,
                                   Map<String, PropertyModel> properties,
                                   Map<String, PropertyModel> skipped, Map<String, String> imports,
                                   Set<String> mergedFiles, Set<String> visiting,
                                   Set<String> wildcardImports, boolean defaultRequired,
                                   List<String> divergences) {
        if (!visiting.add(type.fqn())) {
            divergences.add("inheritance_cycle, location=" + root.fqn() + ", through=" + type.fqn()
                    + ", action=artifacts not written");
            return false;
        }
        boolean valid = true;
        try {
            for (String superText : TreeQueries.supertypeTexts(type.declaration())) {
                SourceType superType = resolveSuper(superText, type, byFqn, byPackage, root, divergences);
                if (superType == null) {
                    continue;
                }
                if (!hasEntityAnnotation(superType)) {
                    continue;
                }
                if (mergedFiles.add(superType.compilation().relativePath())) {
                    mergeImports(imports, superType.compilation().imports(), root.fqn(), divergences);
                    wildcardImports.addAll(superType.compilation().wildcardPackages());
                }
                valid &= collect(root, superType, byFqn, byPackage, properties, skipped, imports,
                        mergedFiles, visiting, wildcardImports, defaultRequired, divergences);
            }

            Set<String> nestedTypeNames = nestedTypeNamesOf(type.declaration());
            String outerSimpleName = type.declaration().getSimpleName();
            for (J.MethodDeclaration method : TreeQueries.methodsOf(type.declaration())) {
                if (!isGetter(method)) {
                    continue;
                }
                String getterName = method.getName().getSimpleName();
                String typeText = qualifyNestedType(
                        TreeQueries.typeText(method.getReturnTypeExpression()),
                        nestedTypeNames, outerSimpleName);
                List<AnnotationModel> annotations = annotationsOf(method);
                AnnotationResolver resolver = AnnotationResolver.of(type.compilation().packageName(),
                        type.compilation().imports(), type.compilation().wildcardPackages());
                AnnotationModel column = resolver.find(annotations, HIPSTER_COLUMN);
                boolean transientField = resolver.find(annotations, JPA_TRANSIENT,
                        BEANS_TRANSIENT) != null;
                boolean keepRest = column != null && column.booleanArg("keepRest", false);
                boolean isId = resolver.find(annotations, JPA_ID) != null;
                String initial = column == null ? "" : firstInitial(column);
                String columnName = columnName(annotations, getterName, resolver);

                Boolean requiredArg = column == null ? null
                        : GenOptions.enumValue(column.writtenArg("required"));
                boolean required = requiredArg == null ? defaultRequired : requiredArg;
                String sql = column == null ? "" : column.stringArg("sql", "");
                String customTypeKey = column == null ? "" : column.stringArg("customTypeKey", "");
                String customType = customTypeText(column, type, imports);
                boolean jsonIgnore = resolver.find(annotations, JSON_IGNORE) != null;

                if (column != null && column.booleanArg("skip", false)) {
                    skipped.putIfAbsent(getterName, new PropertyModel(-1, propertyName(getterName),
                            getterName, typeText, transientField, keepRest, false, annotations, initial,
                            columnName, type.compilation().relativePath(), required, sql, customType,
                            customTypeKey, jsonIgnore));
                    continue;
                }
                properties.put(getterName, new PropertyModel(-1, propertyName(getterName), getterName,
                        typeText, transientField, keepRest, isId, annotations, initial, columnName,
                        type.compilation().relativePath(), required, sql, customType, customTypeKey,
                        jsonIgnore));
                if (type != root) {
                    // A type declared in the super-interface's own package is not imported in that
                    // file, but the generated child lives in another package and needs the import.
                    addSamePackageImport(imports, type.packageName(), typeText);
                }
            }
        } finally {
            visiting.remove(type.fqn());
        }
        return valid;
    }

    /** The simple names of the types {@code declaration} declares directly inside its own body. */
    private static Set<String> nestedTypeNamesOf(J.ClassDeclaration declaration) {
        Set<String> names = new LinkedHashSet<>();
        if (declaration == null || declaration.getBody() == null) {
            return names;
        }
        for (Statement statement : declaration.getBody().getStatements()) {
            if (statement instanceof J.ClassDeclaration nested) {
                names.add(nested.getSimpleName());
            }
        }
        return names;
    }

    /**
     * Qualify a property type whose leading simple name is a type declared inside the entity itself
     * (a nested enum, class or interface), matching the legacy processor's {@code Outer.Nested}
     * rendering. Only the leading identifier is considered; type arguments are left as written.
     */
    private static String qualifyNestedType(String typeText, Set<String> nestedNames, String outerName) {
        if (nestedNames.isEmpty() || typeText == null || typeText.isEmpty() || outerName == null
                || outerName.isEmpty()) {
            return typeText;
        }
        int end = 0;
        while (end < typeText.length() && Character.isJavaIdentifierPart(typeText.charAt(end))) {
            end++;
        }
        String leading = typeText.substring(0, end);
        return nestedNames.contains(leading) ? outerName + "." + typeText : typeText;
    }

    /** Resolve one written {@code extends} type against the source index. */
    private static SourceType resolveSuper(String superText, SourceType from,
                                           Map<String, SourceType> byFqn,
                                           Map<String, Map<String, SourceType>> byPackage,
                                           SourceType root, List<String> divergences) {
        String raw = rawType(superText);
        if (raw.isEmpty()) {
            return null;
        }
        SourceType exact = byFqn.get(raw);
        if (exact == null && !raw.contains(".") && !from.packageName().isEmpty()) {
            exact = byFqn.get(from.packageName() + "." + raw);
        }
        if (exact == null && raw.contains(".")) {
            String imported = from.compilation().imports().get(raw.substring(0, raw.indexOf('.')));
            if (imported != null) {
                exact = byFqn.get(imported);
            }
        }
        if (exact != null) {
            return exact;
        }
        if (!raw.contains(".")) {
            SourceType samePackage = byPackage.getOrDefault(from.packageName(), Map.of()).get(raw);
            if (samePackage != null) {
                return samePackage;
            }
            String imported = from.compilation().imports().get(raw);
            if (imported != null) {
                SourceType byImport = byFqn.get(imported);
                if (byImport != null) {
                    return byImport;
                }
            }
            SourceType wildcard = null;
            for (String packageName : from.compilation().wildcardPackages()) {
                SourceType candidate = byPackage.getOrDefault(packageName, Map.of()).get(raw);
                if (candidate == null) {
                    continue;
                }
                if (wildcard != null && wildcard != candidate) {
                    divergences.add("ambiguous_supertype, location=" + root.fqn() + ", type=" + raw
                            + ", candidates=" + wildcard.fqn() + "," + candidate.fqn()
                            + ", action=super-interface skipped");
                    return null;
                }
                wildcard = candidate;
            }
            if (wildcard != null) {
                return wildcard;
            }
        }
        divergences.add("unresolved_supertype, location=" + root.fqn() + ", type=" + superText
                + ", action=super-interface skipped");
        return null;
    }

    /**
     * Merge an inherited file's imports into the entity's table. The entity's own spelling wins; a
     * different type under the same simple name is reported, never silently swapped.
     */
    private static void mergeImports(Map<String, String> target, Map<String, String> inherited,
                                     String entityFqn, List<String> divergences) {
        for (Map.Entry<String, String> entry : inherited.entrySet()) {
            String existing = target.putIfAbsent(entry.getKey(), entry.getValue());
            if (existing != null && !existing.equals(entry.getValue())) {
                divergences.add("import_conflict, location=" + entityFqn + ", simple=" + entry.getKey()
                        + ", kept=" + existing + ", ignored=" + entry.getValue());
            }
        }
    }

    private static final java.util.regex.Pattern IDENTIFIER =
            java.util.regex.Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    /**
     * Add the imports a super-interface's own package supplies implicitly. A simple type that no
     * import in the child names is either from that package or from a wildcard; the guess is a
     * same-package FQN, and a later {@link TypeOracle} resolution overwrites it when a classpath is
     * available.
     */
    private static void addSamePackageImport(Map<String, String> imports, String packageName,
                                             String typeText) {
        if (packageName.isEmpty() || typeText == null) {
            return;
        }
        java.util.regex.Matcher matcher = IDENTIFIER.matcher(typeText);
        while (matcher.find()) {
            int start = matcher.start();
            if (start > 0 && typeText.charAt(start - 1) == '.') {
                continue;
            }
            String simple = matcher.group();
            if (!Character.isUpperCase(simple.charAt(0)) || isJavaLang(simple)
                    || isPrimitive(simple)) {
                continue;
            }
            imports.putIfAbsent(simple, packageName + "." + simple);
        }
    }

    private static void resolveTypes(String packageName, List<PropertyModel> properties,
                                     Map<String, String> imports, TypeOracle oracle,
                                     List<String> divergences, String entityFqn) {
        if (oracle == null || oracle.isEmpty()) {
            return;
        }
        for (PropertyModel property : properties) {
            String raw = rawType(property.typeText());
            if (raw.isEmpty() || raw.contains(".") || raw.contains("[]")
                    || imports.containsKey(raw) || isJavaLang(raw) || isPrimitive(raw)) {
                continue;
            }
            TypeOracle.Resolution resolution = oracle.resolve(raw);
            if (resolution.resolved()) {
                imports.put(raw, resolution.fqn());
            } else if (resolution.candidates().size() > 1) {
                divergences.add("ambiguous_type, location=" + entityFqn + "." + property.name()
                        + ", type=" + raw + ", candidates=" + resolution.candidates());
            } else {
                divergences.add("unresolved_type, location=" + entityFqn + "." + property.name()
                        + ", type=" + raw);
            }
        }
    }

    private static String rawType(String type) {
        String raw = type;
        int generic = raw.indexOf('<');
        if (generic >= 0) {
            raw = raw.substring(0, generic);
        }
        return raw.trim();
    }

    private static boolean isJavaLang(String simple) {
        return switch (simple) {
            case "String", "Object", "Boolean", "Byte", "Short", "Integer", "Long", "Float",
                 "Double", "Character", "Void", "Class", "Enum", "Record", "Iterable" -> true;
            default -> false;
        };
    }

    private static boolean isPrimitive(String simple) {
        return switch (simple) {
            case "int", "long", "short", "byte", "float", "double", "boolean", "char", "void" -> true;
            default -> false;
        };
    }

    /** The accessor's annotations, preserving a fully qualified spelling and written arguments. */
    private static List<AnnotationModel> annotationsOf(J.MethodDeclaration method) {
        return annotationsOf(method.getLeadingAnnotations());
    }

    private static List<AnnotationModel> annotationsOf(List<J.Annotation> leading) {
        List<AnnotationModel> annotations = new ArrayList<>();
        for (J.Annotation annotation : leading) {
            List<String> arguments = new ArrayList<>();
            if (annotation.getArguments() != null) {
                for (Expression argument : annotation.getArguments()) {
                    if (argument instanceof J.Empty) {
                        continue;
                    }
                    arguments.add(TreeQueries.expressionText(argument));
                }
            }
            annotations.add(new AnnotationModel(
                    TreeQueries.typeText(annotation.getAnnotationType()), arguments));
        }
        return List.copyOf(annotations);
    }

    /**
     * The old processor's accessor rule: no parameters, not a default or static method, a
     * {@code get} name, or an {@code is}/{@code has} name with a boolean/Boolean return type.
     */
    private static boolean isGetter(J.MethodDeclaration method) {
        if (!TreeQueries.hasNoParameters(method)
                || TreeQueries.isDefaultMethod(method)
                || TreeQueries.isStaticMethod(method)
                || method.getReturnTypeExpression() == null) {
            return false;
        }
        String name = method.getName().getSimpleName();
        String type = TreeQueries.typeText(method.getReturnTypeExpression());
        if (name.startsWith("get")) {
            return true;
        }
        return (name.startsWith("is") || name.startsWith("has"))
                && ("boolean".equals(type) || "Boolean".equals(type));
    }

    private static String propertyName(String getterName) {
        String base = getterName.startsWith("get") || getterName.startsWith("has")
                ? getterName.substring(3)
                : getterName.substring(2);
        String name = Character.toLowerCase(base.charAt(0)) + base.substring(1);
        return JAVA_KEYWORDS.contains(name) ? "_" + name : name;
    }

    /** The first written {@code initial} element, matching the legacy {@code initial()[0]}. */
    private static String firstInitial(AnnotationModel column) {
        String raw = column.writtenArg("initial");
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.startsWith("{") && value.endsWith("}")) {
            value = value.substring(1, value.length() - 1).trim();
            int comma = value.indexOf(',');
            if (comma >= 0) {
                value = value.substring(0, comma).trim();
            }
        }
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    /**
     * The SQL/Mongo column name: {@code @Column(name)} first, then {@code @HipsterColumn(name)}, then
     * the property name. The order matches the legacy {@code Property} constructor.
     */
    private static String columnName(List<AnnotationModel> annotations, String getterName,
                                     AnnotationResolver resolver) {
        String name = propertyName(getterName);
        AnnotationModel column = resolver.find(annotations, JPA_COLUMN);
        if (column != null) {
            String written = column.stringArg("name", "");
            if (!written.isEmpty()) {
                name = written;
            }
        }
        AnnotationModel hipsterColumn = resolver.find(annotations, HIPSTER_COLUMN);
        if (hipsterColumn != null) {
            String written = hipsterColumn.stringArg("name", "");
            if (!written.isEmpty()) {
                name = written;
            }
        }
        return name;
    }

    /**
     * The resolved {@code @HipsterColumn(customType=...)} value. The annotation's default,
     * {@code ICustomType.class}, means "no custom type" and is returned as empty. A simple name is
     * resolved through the declaring file's imports and then its own package.
     */
    private static String customTypeText(AnnotationModel column, SourceType type,
                                         Map<String, String> imports) {
        if (column == null) {
            return "";
        }
        String raw = column.writtenArg("customType");
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        if (text.endsWith(".class")) {
            text = text.substring(0, text.length() - ".class".length()).trim();
        }
        String simple = rawType(text);
        if (simple.isEmpty() || "ICustomType".equals(simple)
                || "hr.hrg.hipster.sql.ICustomType".equals(text)) {
            return "";
        }
        if (text.contains(".")) {
            // A qualified name whose first segment is capitalized is a nested type in this package
            // (Outer.Inner); a lower-case first segment is a package.
            return Character.isUpperCase(text.charAt(0)) && !type.packageName().isEmpty()
                    ? type.packageName() + "." + text : text;
        }
        String imported = imports.get(text);
        if (imported != null) {
            return imported;
        }
        return type.packageName().isEmpty() ? text : type.packageName() + "." + text;
    }

    private static Map<String, String> importsOf(J.CompilationUnit unit) {
        Map<String, String> imports = new LinkedHashMap<>();
        for (String line : TreeQueries.importLines(unit)) {
            String text = line.trim();
            if (!text.startsWith("import ")
                    || text.startsWith("import static ")
                    || text.endsWith(".*;")) {
                continue;
            }
            String fqn = text.substring("import ".length(), text.length() - 1).trim();
            int dot = fqn.lastIndexOf('.');
            if (dot > 0) {
                imports.put(fqn.substring(dot + 1), fqn);
            }
        }
        return Map.copyOf(imports);
    }

    private static List<String> wildcardPackagesOf(J.CompilationUnit unit) {
        List<String> packages = new ArrayList<>();
        for (String line : TreeQueries.importLines(unit)) {
            String text = line.trim();
            if (text.startsWith("import ") && !text.startsWith("import static ") && text.endsWith(".*;")) {
                packages.add(text.substring("import ".length(), text.length() - 3).trim());
            }
        }
        return List.copyOf(packages);
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private record Compilation(String relativePath, String packageName,
                               Map<String, String> imports, List<String> wildcardPackages,
                               J.CompilationUnit unit) {
    }

    private record SourceType(Compilation compilation, J.ClassDeclaration declaration,
                              List<J.ClassDeclaration> enclosing, String fqn, String packageName,
                              String simpleName, boolean topLevel,
                              List<AnnotationModel> annotations) {
    }

    private record PackageLevel(String packageName, String sourcePath, GenOptions options) {
    }

    private static final Set<String> JAVA_KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
            "null", "record", "sealed", "permits", "yield", "var");
}
