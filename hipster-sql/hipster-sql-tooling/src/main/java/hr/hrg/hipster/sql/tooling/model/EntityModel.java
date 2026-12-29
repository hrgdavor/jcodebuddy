package hr.hrg.hipster.sql.tooling.model;

import hr.hrg.hipster.sql.tooling.options.GenOptions;

import java.util.List;

/**
 * One {@code @HipsterEntity} interface as the generator sees it.
 *
 * <p>The model carries the entity's identity, the table (including the generated package for a nested
 * entity), the inherited and declared accessors, and the <em>written</em> generation options. The
 * options are not resolved here: the package level and the CLI/config level are separate so the
 * legacy precedence stays a pure function in {@code GenerationOptions.resolve}.</p>
 *
 * @param packageName the package the generated source belongs to, or {@code ""} for the default
 *                    package; for a nested entity this is the legacy {@code pkg.Enclosing_} package
 * @param simpleName  the entity's simple name
 * @param tableName   the table from {@code @HipsterEntity(table=...)}, or the simple name
 * @param sourcePath  the entity source's path, relative to the scanned source root, forward slashes
 * @param supertypes  the entity's {@code extends} clause as written, in declaration order
 * @param imports     imports of the entity's file (and of the annotated super-interfaces it inherits
 *                    accessors from), simple name to fully qualified name
 * @param properties  the accessors the emitters expose, in ordinal order; inherited accessors come
 *                    before the entity's own
 * @param skipped     accessors excluded from columns by {@code @HipsterColumn(skip = true)}; the
 *                    generated classes still implement them, but they have no ordinal
 * @param options     the options written on the entity's own {@code @HipsterEntity} annotation
 * @param packageInfo the relative path of the {@code package-info.java} the package options came
 *                    from, or {@code ""} when the package has none
 * @param jsonTypeInfo whether the entity carries {@code @JsonTypeInfo} (the direct serializers then
 *                     write the type discriminator)
 * @param wildcardImports the source file's non-static wildcard import packages, copied into generated
 *                        source so a wildcard-imported type still resolves there
 * @param sourcePackage the entity's source package; for a nested entity this is not the generated
 *                      package
 * @param entityFqn the entity's actual source FQN ({@code pkg.Outer.Inner}), never the generated
 *                  class FQN
 */
public record EntityModel(
        String packageName,
        String simpleName,
        String tableName,
        String sourcePath,
        List<String> supertypes,
        java.util.Map<String, String> imports,
        List<PropertyModel> properties,
        List<PropertyModel> skipped,
        GenOptions options,
        String packageInfo,
        boolean jsonTypeInfo,
        List<String> wildcardImports,
        String sourcePackage,
        String entityFqn) {

    public EntityModel {
        supertypes = List.copyOf(supertypes);
        imports = java.util.Map.copyOf(imports);
        properties = List.copyOf(properties);
        skipped = List.copyOf(skipped);
        options = options == null ? GenOptions.NONE : options;
        packageInfo = packageInfo == null ? "" : packageInfo;
        wildcardImports = List.copyOf(wildcardImports == null ? List.of() : wildcardImports);
        sourcePackage = sourcePackage == null ? packageName : sourcePackage;
        entityFqn = entityFqn == null || entityFqn.isBlank()
                ? derivedFqn(sourcePackage, simpleName) : entityFqn;
    }

    /** Compatibility constructor for the pre-nested-entity model. */
    public EntityModel(String packageName, String simpleName, String tableName, String sourcePath,
                       List<String> supertypes, java.util.Map<String, String> imports,
                       List<PropertyModel> properties, List<PropertyModel> skipped,
                       GenOptions options, String packageInfo, boolean jsonTypeInfo,
                       List<String> wildcardImports) {
        this(packageName, simpleName, tableName, sourcePath, supertypes, imports, properties, skipped,
                options, packageInfo, jsonTypeInfo, wildcardImports, packageName,
                derivedFqn(packageName, simpleName));
    }

    /** Compatibility constructor for a model with no options and no package info. */
    public EntityModel(String packageName, String simpleName, String tableName, String sourcePath,
                       List<String> supertypes, java.util.Map<String, String> imports,
                       List<PropertyModel> properties, List<PropertyModel> skipped) {
        this(packageName, simpleName, tableName, sourcePath, supertypes, imports, properties, skipped,
                GenOptions.NONE, "", false, List.of(), packageName,
                derivedFqn(packageName, simpleName));
    }

    /** Compatibility constructor from the pre-JsonTypeInfo model. */
    public EntityModel(String packageName, String simpleName, String tableName, String sourcePath,
                       List<String> supertypes, java.util.Map<String, String> imports,
                       List<PropertyModel> properties, List<PropertyModel> skipped,
                       GenOptions options, String packageInfo) {
        this(packageName, simpleName, tableName, sourcePath, supertypes, imports, properties, skipped,
                options, packageInfo, false, List.of(), packageName,
                derivedFqn(packageName, simpleName));
    }

    /** Compatibility constructor from the pre-wildcard-import model. */
    public EntityModel(String packageName, String simpleName, String tableName, String sourcePath,
                       List<String> supertypes, java.util.Map<String, String> imports,
                       List<PropertyModel> properties, List<PropertyModel> skipped,
                       GenOptions options, String packageInfo, boolean jsonTypeInfo) {
        this(packageName, simpleName, tableName, sourcePath, supertypes, imports, properties, skipped,
                options, packageInfo, jsonTypeInfo, List.of(), packageName,
                derivedFqn(packageName, simpleName));
    }

    /** The entity's fully qualified source name, the key every document and diagnostic uses. */
    public String fqn() {
        return entityFqn;
    }

    /**
     * The entity type as the generated file refers to it: {@code User} for a top-level entity and
     * {@code Outer.Item} for a nested one, matching the legacy {@code GenImmutable} spelling.
     */
    public String entityType() {
        if (entityFqn.equals(simpleName)) {
            return simpleName;
        }
        if (!sourcePackage.isEmpty() && entityFqn.startsWith(sourcePackage + ".")) {
            return entityFqn.substring(sourcePackage.length() + 1);
        }
        return entityFqn;
    }

    /**
     * The single-type import that makes {@link #entityType()} resolvable, or the top-level FQN when
     * the entity is not nested. The collector skips it when it is in the generated package.
     */
    public String entityImportFqn() {
        String type = entityType();
        int dot = type.lastIndexOf('.');
        if (dot < 0) {
            return entityFqn;
        }
        // Import the top-level enclosing type, not the immediate parent: `Outer.Inner.Deep`
        // resolves through `import pkg.Outer`.
        String topLevel = type.substring(0, type.indexOf('.'));
        return sourcePackage.isEmpty() ? topLevel : sourcePackage + "." + topLevel;
    }

    /** Whether this entity was declared inside another type. */
    public boolean nested() {
        return !entityFqn.equals(derivedFqn(sourcePackage, simpleName));
    }

    /** The generated visitor's simple name. */
    public String visitorName() {
        return simpleName + "Visitor";
    }

    /** The first {@code @Id} property, or {@code null} when the entity has none. */
    public PropertyModel primary() {
        return properties.stream().filter(PropertyModel::primary).findFirst().orElse(null);
    }

    /** This entity with a new property list; every other fact, including options, is kept. */
    public EntityModel withProperties(List<PropertyModel> properties) {
        return new EntityModel(packageName, simpleName, tableName, sourcePath, supertypes, imports,
                properties, skipped, options, packageInfo, jsonTypeInfo, wildcardImports,
                sourcePackage, entityFqn);
    }

    /** This entity with a new skipped-accessor list. */
    public EntityModel withSkipped(List<PropertyModel> skipped) {
        return new EntityModel(packageName, simpleName, tableName, sourcePath, supertypes, imports,
                properties, skipped, options, packageInfo, jsonTypeInfo, wildcardImports,
                sourcePackage, entityFqn);
    }

    private static String derivedFqn(String packageName, String simpleName) {
        return packageName == null || packageName.isEmpty()
                ? simpleName : packageName + "." + simpleName;
    }
}
