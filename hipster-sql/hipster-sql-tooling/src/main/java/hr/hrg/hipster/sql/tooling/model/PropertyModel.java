package hr.hrg.hipster.sql.tooling.model;

import java.util.List;

/**
 * One accessor of an entity, as far as the emitters need it.
 *
 * <p>{@code typeText} is the type exactly as the source wrote it, with OpenRewrite's printer
 * normalisation applied by {@code TreeQueries.typeText} (no space after a generic comma). The
 * generator never guesses a type: an unresolved name stays the text the author wrote.</p>
 *
 * <p>{@code ordinal} is assigned by discovery/ledger, not by the emitter. It is the
 * {@code ColumnMeta} slot and the change-set bit; see the plan's ledger section.</p>
 *
 * @param ordinal       the persisted property slot
 * @param name          the property name (the getter minus its prefix, first letter lowercased)
 * @param getterName    the accessor's method name
 * @param typeText      the accessor's return type as source text
 * @param transient_    whether the accessor is marked transient
 * @param keepRest      whether the accessor is the entity's catch-all field
 * @param primary       whether the accessor is the entity's {@code @Id} primary
 * @param annotations   the accessor's leading annotations, in source order, copied to generated getters
 * @param initial       the source-written initial value, or {@code ""} when none
 * @param columnName    the SQL/Mongo column name from {@code @Column(name=...)},
 *                      {@code @HipsterColumn(name=...)} or the property name
 * @param sourcePath    the file that <em>declares</em> the accessor, relative to the source root; an
 *                      inherited accessor points at the super-interface, so a metadata link resolves
 *                      to the declaration instead of to a child that only inherits it
 * @param required      whether the column is required: {@code @HipsterEntity(defaultColumnsRequired)}
 *                      overridden by {@code @HipsterColumn(required=...)}
 * @param sql           the {@code @HipsterColumn(sql=...)} column expression, or {@code ""}
 * @param customType    the resolved {@code @HipsterColumn(customType=...)} type, or {@code ""}
 * @param customTypeKey the {@code @HipsterColumn(customTypeKey=...)} registry key, or {@code ""}
 * @param jsonIgnore    {@code @com.fasterxml.jackson.annotation.JsonIgnore} on the accessor
 */
public record PropertyModel(
        int ordinal,
        String name,
        String getterName,
        String typeText,
        boolean transient_,
        boolean keepRest,
        boolean primary,
        List<AnnotationModel> annotations,
        String initial,
        String columnName,
        String sourcePath,
        boolean required,
        String sql,
        String customType,
        String customTypeKey,
        boolean jsonIgnore) {

    public PropertyModel {
        annotations = List.copyOf(annotations);
        initial = initial == null ? "" : initial;
        columnName = columnName == null || columnName.isBlank() ? name : columnName;
        sourcePath = sourcePath == null ? "" : sourcePath;
        sql = sql == null ? "" : sql;
        customType = customType == null ? "" : customType;
        customTypeKey = customTypeKey == null ? "" : customTypeKey;
    }

    /** Compatibility constructor for the ordinary non-primary accessor. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, false, List.of(), "", name,
                "", false, "", "", "", false);
    }

    /** Compatibility constructor for an accessor without annotations. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, List.of(), "", name,
                "", false, "", "", "", false);
    }

    /** Compatibility constructor for an accessor without an initial value. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary,
                         List<AnnotationModel> annotations) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, annotations, "", name,
                "", false, "", "", "", false);
    }

    /** Compatibility constructor from the pre-column-name model. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary,
                         List<AnnotationModel> annotations, String initial) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, annotations, initial,
                name, "", false, "", "", "", false);
    }

    /** Compatibility constructor from the pre-declaring-file model. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary,
                         List<AnnotationModel> annotations, String initial, String columnName) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, annotations, initial,
                columnName, "", false, "", "", "", false);
    }

    /** Compatibility constructor from the pre-required model. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary,
                         List<AnnotationModel> annotations, String initial, String columnName,
                         String sourcePath) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, annotations, initial,
                columnName, sourcePath, false, "", "", "", false);
    }

    /** Compatibility constructor from the pre-column-details model. */
    public PropertyModel(int ordinal, String name, String getterName, String typeText,
                         boolean transient_, boolean keepRest, boolean primary,
                         List<AnnotationModel> annotations, String initial, String columnName,
                         String sourcePath, boolean required) {
        this(ordinal, name, getterName, typeText, transient_, keepRest, primary, annotations, initial,
                columnName, sourcePath, required, "", "", "", false);
    }

    /** This accessor at a new ordinal; every other fact, including its declaring file, is kept. */
    public PropertyModel withOrdinal(int ordinal) {
        return new PropertyModel(ordinal, name, getterName, typeText, transient_, keepRest, primary,
                annotations, initial, columnName, sourcePath, required, sql, customType, customTypeKey,
                jsonIgnore);
    }

    /** The legacy setter name: {@code set} plus the property name with its first letter uppercased. */
    public String setterName() {
        return "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}
