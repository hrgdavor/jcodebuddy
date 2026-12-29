package hr.hrg.hipster.sql.tooling.emit;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Emits the minimal {@code <Entity>Meta} and the package registry, enough to compile against the
 * untouched runtime and expose columns, implementations and copy methods.
 *
 * <p><strong>Scope of this slice:</strong> SQL's {@code fromResultSet}/{@code visitResult} and the
 * Jackson/Mongo sections are not emitted yet. The class inherits the runtime's
 * {@code UnsupportedOperationException} stubs for those; the next phase fills them. The column
 * objects, ordinal order and implementation-class list are real, so a consumer can compile and
 * inspect the metadata even before row decoding lands.</p>
 */
public final class MetaEmitter {

    public static final String GENERATOR = "hr.hrg.hipster.sql.tooling.HipsterSqlGenerator";

    private MetaEmitter() {
    }

    public static String render(EntityModel entity) {
        return render(entity, false, false, false);
    }

    /**
     * The legacy flag overload: it keeps the first slice's behaviour (SQL and the visitor hook
     * always on) so a caller that has not resolved options yet gets the old shape.
     */
    public static String render(EntityModel entity, boolean genJson, boolean genMongo) {
        return render(entity, genJson, genMongo, false);
    }

    /** The legacy flag overload; see {@link #render(EntityModel, boolean, boolean)}. */
    public static String render(EntityModel entity, boolean genJson, boolean genMongo,
                                boolean genAnnotations) {
        GenerationOptions options = new GenerationOptions(genJson, true, true, false, true, true,
                genMongo, genAnnotations, false, false, false,
                GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        return render(entity, options);
    }

    public static String render(EntityModel entity, GenerationOptions options) {
        boolean genJson = options.genJson();
        boolean genMongo = options.genMongo();
        boolean genAnnotations = options.genAnnotations();
        boolean genSql = options.genSql();
        boolean genVisitor = options.genVisitor();
        // Legacy GenMeta keys these sections off genUpdate, not genBuilder: a builder-only
        // configuration still generates Update/Builder but Meta keeps the IUpdatable fallback.
        boolean genUpdate = options.genUpdate();
        boolean mongoSkipNull = options.mongoSkipNull();
        String columnMeta = options.columnMetaSimpleName();
        String meta = entity.simpleName() + "Meta";
        PropertyModel primary = entity.primary();
        if (primary != null && primary.transient_()) {
            primary = null;
        }
        List<PropertyModel> columns = entity.properties().stream()
                .filter(property -> !property.transient_()).toList();
        String idType = primary == null ? "Object" : TypeTexts.boxed(primary.typeText());
        JavaSourceWriter out = JavaSourceWriter.defaultWriter();
        out.line("// @generated file " + GENERATOR + " \u2014 Meta implementation for the "
                + entity.simpleName() + " entity.");
        out.line("// {enabled:true, blockMarker: \"implicit\"}");
        if (!entity.packageName().isEmpty()) {
            out.line("package " + entity.packageName() + ";");
            out.blank();
        }

        ImportCollector imports = new ImportCollector(entity.packageName());
        for (PropertyModel property : columns) {
            imports.collect(property.typeText(), entity.imports());
        }
        imports.add(entity.entityImportFqn());
        if (genAnnotations) {
            collectAnnotationImports(imports, entity);
        }
        imports.add(options.columnMetaClass());
        imports.add("hr.hrg.hipster.entity.EntityMeta");
        for (PropertyModel property : columns) {
            if (!property.customType().isEmpty()) {
                imports.add(property.customType());
            }
        }
        if (!genUpdate) {
            imports.add("hr.hrg.hipster.entity.IUpdatable");
        }
        imports.add("hr.hrg.hipster.sql.HipsterSql");
        imports.add("hr.hrg.hipster.sql.ImmutableList");
        if (genSql) {
            imports.add("hr.hrg.hipster.type.ICustomType");
            imports.add("hr.hrg.hipster.type.TypeSource");
            imports.add("java.sql.ResultSet");
            imports.add("java.sql.SQLException");
        }
        if (genAnnotations) {
            imports.add("hr.hrg.hipster.sql.HipsterSqlUtil");
        }
        if (genJson) {
            imports.add("com.fasterxml.jackson.databind.ObjectMapper");
            imports.add("hr.hrg.hipster.jackson.WithMapper");
        }
        if (genMongo) {
            imports.add("hr.hrg.hipster.entity.MongoEntityMeta");
            imports.add("hr.hrg.hipster.entity.MongoDecode");
            if (columns.stream().anyMatch(property -> isCollection(property.typeText()))) {
                imports.add("hr.hrg.hipster.entity.MongoEncode");
            }
            imports.add("org.bson.BsonReader");
            imports.add("org.bson.BsonType");
            imports.add("org.bson.BsonWriter");
            imports.add("org.bson.codecs.Codec");
            imports.add("org.bson.codecs.DecoderContext");
            imports.add("org.bson.codecs.EncoderContext");
            imports.add("org.bson.codecs.configuration.CodecRegistry");
        }
        imports.add("java.util.Arrays");
        for (String wildcard : entity.wildcardImports()) {
            imports.addWildcard(wildcard);
        }
        for (String imported : imports.imports()) {
            out.line("import " + imported + ";");
        }
        for (String wildcard : imports.wildcards()) {
            out.line("import " + wildcard + ".*;");
        }
        if (!imports.imports().isEmpty() || !imports.wildcards().isEmpty()) {
            out.blank();
        }

        emitJavadoc(out, entity, columns, idType, columnMeta, genVisitor);
        out.line("public class " + meta + " extends "
                + (genMongo ? "MongoEntityMeta" : "EntityMeta") + "<" + entity.entityType()
                + ", " + idType + ", " + columnMeta + ", "
                + (genVisitor ? entity.visitorName() : "Object") + ">"
                + (genJson ? " implements WithMapper" : "") + " {");
        out.indent();

        out.line("public static final Class<" + entity.entityType() + "> ENTITY_CLASS = "
                + entity.entityType() + ".class;");
        out.line("public static final String ENTITY_NAME = \"" + entity.simpleName() + "\";");
        out.line("public static final int COLUMN_COUNT = " + columns.size() + ";");
        out.blank();

        List<PropertyModel> byColumnName = new ArrayList<>(columns);
        byColumnName.sort(Comparator.comparing(PropertyModel::columnName));
        out.line("private static final String[] COLUMN_ARRAY_SORTED_STR = {"
                + quotedColumnNames(byColumnName) + "};");
        List<PropertyModel> byFieldName = new ArrayList<>(columns);
        byFieldName.sort(Comparator.comparing(PropertyModel::name));
        out.line("private static final String[] FIELD_ARRAY_SORTED_STR = {"
                + quotedNames(byFieldName) + "};");
        out.blank();

        if (genJson) {
            out.line("private ObjectMapper mapper;");
            out.blank();
        }

        for (PropertyModel property : columns) {
            out.line("public final " + columnMeta + "<" + columnType(property.typeText()) + "> "
                    + property.name() + ";");
        }
        out.blank();

        out.line("private final int _ordinal;");
        out.blank();

        out.line("public " + meta + "(HipsterSql hipster, int _ordinal) {");
        out.indent();
        out.line("super(_ordinal, \"" + entity.tableName() + "\", ENTITY_CLASS, hipster);");
        out.line("this._ordinal = _ordinal;");
        if (genMongo) {
            out.line("_codecs = new Codec<?>[COLUMN_COUNT];");
        }
        out.blank();
        if (genSql) {
            out.line("_typeHandler = new ICustomType<?>[COLUMN_COUNT];");
            out.line("if (hipster != null) {");
            out.indent();
            out.line("TypeSource _typeSource = hipster.getTypeSource();");
            for (int i = 0; i < columns.size(); i++) {
                PropertyModel property = columns.get(i);
                if (property.keepRest()) {
                    continue;
                }
                String cast = "(ICustomType<" + TypeTexts.boxed(property.typeText()) + ">) ";
                if (!property.customTypeKey().isEmpty()) {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getNamedRequired(" + quote(property.customTypeKey()) + ");");
                } else if (!property.customType().isEmpty()) {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getInstanceRequired("
                            + simpleType(property.customType()) + ".class);");
                } else {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getForRequired(" + columnType(property.typeText()) + ".class"
                            + typeParameters(property.typeText()) + ");");
                }
            }
            out.unindent();
            out.line("}");
        }
        for (int i = 0; i < columns.size(); i++) {
            PropertyModel property = columns.get(i);
            out.line(property.name() + " = new " + columnMeta + "<" + columnType(property.typeText())
                    + ">(" + i + ", \"" + property.name() + "\", \""
                    + property.columnName() + "\", \"" + property.getterName() + "\", "
                    + property.required() + ", this, "
                    + TypeTexts.classLiteral(property.typeText()) + ", "
                    + (TypeTexts.isPrimitive(property.typeText())
                        ? TypeTexts.classLiteral(property.typeText()) : "null")
                    + ", " + quote(property.sql()) + ", "
                    + (genSql ? "_typeHandler[" + i + "]" : "null")
                    + typeParameters(property.typeText()) + ")"
                    + annotationsSuffix(entity, property, genAnnotations) + ";");
        }
        out.blank();
        PropertyModel keepRest = columns.stream()
                .filter(PropertyModel::keepRest).findFirst().orElse(null);
        if (keepRest != null) {
            out.line("_keepRestColumn = " + keepRest.name() + ";");
        }
        out.line("_columnArray = new " + columnMeta + "[]{" + names(columns) + "};");
        out.line("_columns = ImmutableList.safe((" + columnMeta + "[])_columnArray);");
        List<PropertyModel> sortedByColumn = new ArrayList<>(columns);
        sortedByColumn.sort(Comparator.comparing(PropertyModel::columnName));
        out.line("_columnArraySorted = new " + columnMeta + "[]{" + names(sortedByColumn) + "};");
        out.line("_columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;");
        out.line("this._columnCount = COLUMN_COUNT;");
        List<PropertyModel> sortedByField = new ArrayList<>(columns);
        sortedByField.sort(Comparator.comparing(PropertyModel::name));
        out.line("_fieldArraySorted = new " + columnMeta + "[]{" + names(sortedByField) + "};");
        out.line("_fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;");
        out.unindent();
        out.line("}");
        out.blank();

        if (genJson) {
            out.line("@Override");
            out.line("public final ObjectMapper getMapper() {");
            out.indent();
            out.line("return mapper;");
            out.unindent();
            out.line("}");
            out.blank();

            out.line("@Override");
            out.line("public final void setMapper(ObjectMapper v) {");
            out.indent();
            out.line("this.mapper = v;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        if (genMongo) {
            out.line("@Override");
            out.line("public final void setCodecRegistry(CodecRegistry registry) {");
            out.indent();
            out.line("super.setCodecRegistry(registry);");
            for (PropertyModel property : columns) {
                if (TypeTexts.isPrimitive(property.typeText())) {
                    continue;
                }
                out.line("_codecs[" + property.ordinal() + "] = registry.get("
                        + codecType(property.typeText()) + ".class);");
            }
            out.unindent();
            out.line("}");
            out.blank();

            out.line("@Override");
            out.line("public final Class<" + entity.entityType() + "> getEncoderClass() {");
            out.indent();
            out.line("return " + entity.entityType() + ".class;");
            out.unindent();
            out.line("}");
            out.blank();

            emitMongoDecode(out, entity, options);
            emitMongoEncode(out, entity, options);
        }

        if (genSql) {
            out.line("@Override");
            out.line("public final " + entity.entityType() + " fromResultSet(ResultSet rs) throws SQLException {");
            out.indent();
            out.line("String __col = \"\";");
            for (int i = 0; i < columns.size(); i++) {
                PropertyModel property = columns.get(i);
                String getter = resultSetGetter(property.typeText());
                if (getter != null) {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = rs." + getter + "(" + (i + 1) + ");");
                } else {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = (" + property.typeText() + ") _typeHandler["
                            + i + "].get(rs, " + (i + 1) + ");");
                }
            }
            out.line(entity.simpleName() + "Immutable out = new " + entity.simpleName() + "Immutable("
                    + names(columns) + ");");
            out.line("this.init(out);");
            out.line("return out;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        if (genSql && genVisitor) {
            out.line("@Override");
            out.line("public final void visitResult(ResultSet rs, " + entity.visitorName()
                    + " visitor) throws SQLException {");
            out.indent();
            out.line("String __col = \"\";");
            List<PropertyModel> visited = new ArrayList<>();
            int visitIndex = 0;
            for (PropertyModel property : columns) {
                if (property.keepRest()) {
                    continue;
                }
                visited.add(property);
                String getter = resultSetGetter(property.typeText());
                if (getter != null) {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = rs." + getter + "(" + (visitIndex + 1) + ");");
                } else {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = (" + property.typeText() + ") _typeHandler["
                            + visitIndex + "].get(rs, " + (visitIndex + 1) + ");");
                }
                visitIndex++;
            }
            out.line("visitor.visit(" + names(visited) + ");");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final Class[] getImplClasses() {");
        out.indent();
        out.line(genUpdate
                ? "return new Class[]{" + entity.simpleName() + "Update.class, "
                        + entity.simpleName() + "Immutable.class};"
                : "return new Class[]{" + entity.simpleName() + "Immutable.class};");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final Class getImmutableClass() {");
        out.indent();
        out.line("return " + entity.simpleName() + "Immutable.class;");
        out.unindent();
        out.line("}");
        out.blank();

        if (genUpdate) {
            out.line("@Override");
            out.line("public final Class getUpdateClass() {");
            out.indent();
            out.line("return " + entity.simpleName() + "Update.class;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final String getEntityName() {");
        out.indent();
        out.line("return \"" + entity.simpleName() + "\";");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final " + columnMeta + " getPrimaryColumn() {");
        out.indent();
        out.line(primary == null ? "return null;" : "return " + primary.name() + ";");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final " + idType + " entityGetPrimary(" + entity.entityType() + " instance) {");
        out.indent();
        out.line(primary == null ? "return null;"
                : "return instance." + primary.getterName() + "();");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean containsColumn(String columnName) {");
        out.indent();
        out.line("return Arrays.binarySearch(COLUMN_ARRAY_SORTED_STR, columnName) > -1;");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean containsField(String columnName) {");
        out.indent();
        out.line("return Arrays.binarySearch(FIELD_ARRAY_SORTED_STR, columnName) > -1;");
        out.unindent();
        out.line("}");
        out.blank();

        if (genUpdate) {
            out.line("@Override");
            out.line("public final " + entity.simpleName() + "Update mutableCopy(" + entity.entityType()
                    + " v) {");
            out.indent();
            out.line("return new " + entity.simpleName() + "Update(v);");
            out.unindent();
            out.line("}");
            out.blank();
        } else {
            out.line("@Override");
            out.line("public final IUpdatable mutableCopy(" + entity.entityType() + " v) {");
            out.indent();
            out.line("throw new RuntimeException(\"can not be implemented without updater\");");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final " + entity.simpleName() + "Immutable immutableCopy("
                + entity.entityType() + " v) {");
        out.indent();
        out.line("if(v instanceof " + entity.simpleName() + "Immutable) return ("
                + entity.simpleName() + "Immutable)v;");
        out.line(entity.simpleName() + "Immutable out = new " + entity.simpleName()
                + "Immutable((" + entity.entityType() + ")v);");
        out.line("this.init(out);");
        out.line("return out;");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean isImmutableVariant(" + entity.entityType() + " v) {");
        out.indent();
        out.line("return v instanceof " + entity.simpleName() + "Immutable;");
        out.unindent();
        out.line("}");

        out.unindent();
        out.line("}");
        return out.finish();
    }

    /** The legacy Meta Javadoc: copy-paste examples for EntitySource, Dao, Cache and Listener. */
    private static void emitJavadoc(JavaSourceWriter out, EntityModel entity,
                                    List<PropertyModel> columns, String idType,
                                    String columnMeta, boolean genVisitor) {
        String type = entity.entityType();
        String meta = entity.simpleName() + "Meta";
        String dao = entity.simpleName() + "Dao";
        String cache = entity.simpleName() + "Cache";
        String pkg = entity.sourcePackage();

        out.line("/**");
        out.line(" * Example meta from EntitySource:");
        out.line(" * <pre>");
        out.line(" * " + meta + " meta = (" + meta + ") hip.getEntitySource().getFor("
                + type + ".class);</pre>");
        out.line(" *");
        out.line(" * Example dao class with proper generic arguments:");
        out.line(" * <pre>");
        out.line(" * import hr.hrg.hipster.entity.*;");
        out.line(" * import hr.hrg.hipster.sql.*;");
        if (!pkg.isEmpty()) {
            out.line(" * import " + pkg + ".*;");
        }
        out.line(" *");
        out.line(" * public class " + dao + " extends EntityDao&lt;" + type + ", " + idType
                + ", " + columnMeta + ", " + meta + "&gt;{");
        out.line(" *");
        out.line(" *     public " + dao + "(IHipsterConnection conn) {");
        out.line(" *");
        out.line(" *         super(" + type + ".class, conn);");
        out.line(" *     }");
        out.line(" * }");
        out.line(" * </pre>");
        out.line(" *");
        out.line(" * Example cache class with proper generic arguments:");
        out.line(" * <pre>");
        out.line(" * import hr.hrg.hipster.entity.*;");
        out.line(" * import hr.hrg.hipster.sql.*;");
        if (!pkg.isEmpty()) {
            out.line(" * import " + pkg + ".*;");
        }
        out.line(" *");
        out.line(" * public class " + cache + " extends SimpleEntityCache&lt;" + type + ", "
                + idType + ", " + meta + "&gt;{");
        out.line(" *");
        out.line(" *     public " + cache + "(HipsterSql hipster) {");
        out.line(" *");
        out.line(" *         super(hipster.getEventHub(), (" + meta
                + ")hipster.getEntitySource().getFor(" + type + ".class));");
        out.line(" *     }");
        out.line(" * }");
        out.line(" * </pre>");
        out.line(" *");
        out.line(" * Example listener:");
        out.line(" * <pre>");
        out.line(" * hip.getEventHub().addListener(" + type
                + ".class,(IEntityEventListener&lt;" + type + ", " + idType + ", " + meta + "&gt;)");
        out.line(" *         (type, id, old, updated, delta, meta, batchId) -> {");
        out.line(" *     // your code here");
        out.line(" * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);"
                + "// if no types are provided here, then it is subscription for all types");
        out.line(" * </pre>");
        out.line(" *");

        if (genVisitor) {
            String parameters = columns.stream()
                    .filter(property -> !property.keepRest())
                    .map(PropertyModel::name)
                    .collect(java.util.stream.Collectors.joining(", "));
            out.line(" * Example visitor lambda:");
            out.line(" * <pre>");
            out.line(" * meta.visitResults(hc, query, (" + parameters + ") -> {");
            out.line(" *     // your code here");
            out.line(" * });");
            out.line(" * </pre>");
            out.line(" *");
        }
        out.line(" */");
    }

    /** The {@code ResultSet} getter for a scalar JDBC type, or {@code null} for a handler type. */
    private static String resultSetGetter(String type) {
        return switch (type) {
            case "int", "Integer", "java.lang.Integer" -> "getInt";
            case "long", "Long", "java.lang.Long" -> "getLong";
            case "short", "Short", "java.lang.Short" -> "getShort";
            case "byte", "Byte", "java.lang.Byte" -> "getByte";
            case "float", "Float", "java.lang.Float" -> "getFloat";
            case "double", "Double", "java.lang.Double" -> "getDouble";
            case "boolean", "Boolean", "java.lang.Boolean" -> "getBoolean";
            case "String", "java.lang.String" -> "getString";
            default -> null;
        };
    }

    private static void emitMongoDecode(JavaSourceWriter out, EntityModel entity,
                                        GenerationOptions options) {
        List<PropertyModel> columns = nonTransient(entity);
        String lookup = options.mongoUseFieldName() ? "getField" : "getColumn";
        PropertyModel primary = entity.primary();
        PropertyModel debugProp = primary != null && !primary.transient_() ? primary : columns.get(0);
        out.line("@Override");
        out.line("public final " + entity.entityType()
                + " decode(BsonReader reader, DecoderContext decoderContext) {");
        out.indent();
        out.line("if(reader.getCurrentBsonType() == BsonType.NULL){ reader.readNull(); return null;}");
        out.blank();
        for (PropertyModel property : columns) {
            out.line(localDeclaration(property));
        }
        out.blank();
        out.line("reader.readStartDocument();");
        out.line("String fieldName = null;");
        out.line("try {");
        out.indent();
        out.line("while (reader.readBsonType() != BsonType.END_OF_DOCUMENT) {");
        out.indent();
        out.line("fieldName = reader.readName();");
        out.line("ColumnMeta<?> column = " + lookup
                + "(fieldName);// we consider mongo database, so field name is used");
        out.line("if(column == null && \"_id\".equals(fieldName)) column = " + lookup
                + "(\"id\");// check _id");
        out.blank();
        out.line("if(column != null) {");
        out.indent();
        out.line("switch (column.ordinal()) {");
        out.indent();
        for (PropertyModel property : columns) {
            out.line("case " + property.ordinal() + ": " + decodeAssign(entity, property, options)
                    + "break;");
        }
        out.blank();
        out.line("default: reader.skipValue();");
        out.unindent();
        out.line("}");
        out.unindent();
        out.line("}else{");
        out.indent();
        out.line("reader.skipValue();");
        out.unindent();
        out.line("}");
        out.blank();
        out.line("}");
        out.line("reader.readEndDocument();");
        out.unindent();
        out.line("}catch(Exception e){");
        out.indent();
        out.line("throw new RuntimeException(\"Error reading column \"+fieldName+\" \"+ENTITY_CLASS"
                + "+\"#\"+" + debugProp.name() + ",e);");
        out.unindent();
        out.line("}");
        out.blank();
        out.line("try{");
        out.indent();
        out.line(entity.simpleName() + "Immutable out = new " + entity.simpleName() + "Immutable("
                + localNames(columns) + ");");
        out.line("this.init(out);");
        out.line("return out;");
        out.unindent();
        out.line("}catch(Exception e){");
        out.indent();
        out.line("throw new RuntimeException(\"Error initializing \"+ENTITY_CLASS+\"#\"+"
                + debugProp.name() + ",e);");
        out.unindent();
        out.line("}");
        out.unindent();
        out.line("}");
        out.blank();
    }

    /** One {@code case} body of the decode switch: the assignment for a single property. */
    private static String decodeAssign(EntityModel entity, PropertyModel property,
                                       GenerationOptions options) {
        String name = property.name();
        String fqn = resolveFqn(property.typeText(), entity.imports());
        String simple = getterNameMongo(fqn);
        if (simple != null) {
            return name + " = MongoDecode." + simple + "(reader);";
        }
        String comp = componentType(property.typeText());
        if (comp != null && (isArrayType(property.typeText()) || isListType(property.typeText()))) {
            String unboxed = unbox(comp);
            String decodeMethod = switch (unboxed) {
                case "int" -> "Integer";
                case "long" -> "Long";
                case "float" -> "Float";
                case "double" -> "Double";
                case "short" -> "Short";
                case "boolean" -> "Boolean";
                default -> comp.equals("String") || comp.equals("java.lang.String")
                        ? "String" : "";
            };
            boolean withCodec = decodeMethod.isEmpty();
            boolean array = isArrayType(property.typeText());
            boolean immutableList = isImmutableListType(property.typeText());
            if (withCodec) {
                if (immutableList) {
                    return name + " = MongoDecode.decodeListImmutable((Codec<" + comp
                            + ">)_codecs[" + property.ordinal() + "], reader, decoderContext);";
                }
                String method = (array ? "decodeArray" : "decodeList");
                return name + " = MongoDecode." + method + "((Codec<" + comp + ">)_codecs["
                        + property.ordinal() + "], reader, decoderContext);/* " + fqn + " */";
            }
            String method = (array ? "decodeArray" : "decodeList") + decodeMethod;
            if (TypeTexts.isPrimitive(comp)) {
                method = method + "Primitive";
            }
            return name + " = MongoDecode." + method + "(reader, decoderContext);";
        }
        return name + " = ((Codec<" + TypeTexts.boxed(property.typeText()) + ">)_codecs[" + property.ordinal()
                + "]).decode(reader, decoderContext);";
    }

    private static void emitMongoEncode(JavaSourceWriter out, EntityModel entity,
                                        GenerationOptions options) {
        // Legacy iterates every property, transient ones included; only @JsonIgnore is skipped.
        List<PropertyModel> props = entity.properties();
        out.line("@Override");
        out.line("public void encode(BsonWriter writer, " + entity.entityType()
                + " value, EncoderContext encoderContext) {");
        out.indent();
        out.line("if(value == null) {");
        out.indent();
        out.line("writer.writeNull();");
        out.line("return;");
        out.unindent();
        out.line("}");
        out.blank();
        out.line("writer.writeStartDocument();");
        out.blank();
        if (entity.jsonTypeInfo()) {
            out.line("writer.writeString(\"_t\", \"" + entity.simpleName() + "\");");
        }
        for (PropertyModel property : props) {
            if (property.jsonIgnore()) {
                continue;
            }
            String fieldName = options.mongoUseFieldName() ? property.name() : property.columnName();
            String fqn = resolveFqn(property.typeText(), entity.imports());
            boolean primitive = TypeTexts.isPrimitive(property.typeText());
            out.line("// type: " + fqn);
            if (isArrayType(property.typeText())) {
                emitWriteArray(out, property, options, fieldName);
            } else if (fieldName.equals("id") && fqn.equals("org.bson.types.ObjectId")) {
                emitWriteMongo(out, property, options, "writeObjectId", !primitive, "_id");
            } else if (isListType(property.typeText())) {
                out.line("// " + property.name() + " " + listComment(property));
                emitWriteList(out, property, options, fieldName);
            } else if (primitive || isBoxedPrimitive(property.typeText())) {
                String unboxed = unbox(property.typeText());
                String method = switch (unboxed) {
                    case "int", "short", "byte" -> "writeInt32";
                    case "long" -> "writeInt64";
                    case "double", "float" -> "writeDouble";
                    case "boolean" -> "writeBoolean";
                    default -> null;
                };
                if (method == null) {
                    emitWriteChar(out, property, primitive);
                } else {
                    emitWriteMongo(out, property, options, method, !primitive, fieldName);
                }
            } else if (fqn.equals("java.lang.String")) {
                emitWriteMongo(out, property, options, "writeString", true, fieldName);
            } else {
                emitWriteMongo(out, property, options, null, true, fieldName);
            }
            out.blank();
        }
        out.line("writer.writeEndDocument();");
        out.unindent();
        out.line("}");
        out.blank();
    }

    /** The legacy {@code addWriteMongo}: one column write with the null-handling shape it implies. */
    private static void emitWriteMongo(JavaSourceWriter out, PropertyModel property,
                                       GenerationOptions options, String jgenMethod,
                                       boolean nullCheck, String writeName) {
        boolean separateName = nullCheck || jgenMethod == null;
        String getter = property.getterName();
        if (nullCheck) {
            if (options.mongoSkipNull()) {
                out.line("if (value." + getter + "() != null){");
                out.indent();
                if (separateName) {
                    out.line("writer.writeName(\"" + writeName + "\");");
                }
                emitWriteBody(out, property, jgenMethod, getter);
                out.unindent();
                out.line("}");
            } else {
                if (separateName) {
                    out.line("writer.writeName(\"" + writeName + "\");");
                }
                out.line("if (value." + getter + "() == null)");
                out.indent();
                out.line("writer.writeNull();");
                out.unindent();
                out.line("else{");
                out.indent();
                emitWriteBody(out, property, jgenMethod, getter);
                out.unindent();
                out.line("}");
            }
        } else {
            out.line("writer." + jgenMethod + "(\"" + writeName + "\", value." + getter + "());");
        }
    }

    private static void emitWriteBody(JavaSourceWriter out, PropertyModel property,
                                      String jgenMethod, String getter) {
        if (jgenMethod == null) {
            out.line("((Codec<" + property.typeText() + ">)_codecs[" + property.ordinal()
                    + "]).encode(writer, value." + getter + "(),encoderContext);");
        } else {
            out.line("writer." + jgenMethod + "(value." + getter + "());");
        }
    }

    private static void emitWriteChar(JavaSourceWriter out, PropertyModel property,
                                      boolean primitive) {
        if (!primitive) {
            out.line("if (value." + property.getterName() + "() == null)");
            out.indent();
            out.line("writer.writeNull();");
            out.unindent();
            out.line("else");
        }
        out.line("writer.writeString(new char[]{value." + property.getterName() + "()},0,1);");
    }

    private static void emitWriteArray(JavaSourceWriter out, PropertyModel property,
                                       GenerationOptions options, String fieldName) {
        String comp = componentType(property.typeText());
        String unboxed = unbox(comp);
        String getter = property.getterName();
        if (options.mongoSkipNull()) {
            out.line("if(value." + getter + "() != null){");
            out.indent();
        }
        out.line("writer.writeName(\"" + fieldName + "\");");
        boolean simple = switch (unboxed) {
            case "int", "short", "long", "double", "float", "boolean" -> true;
            default -> false;
        };
        if (simple) {
            out.line("MongoEncode.encodeArray(writer,value." + getter + "());");
        } else {
            out.line("MongoEncode.encodeArray((Codec<" + comp + ">)_codecs[" + property.ordinal()
                    + "],writer,value." + getter + "(), encoderContext);");
        }
        if (options.mongoSkipNull()) {
            out.unindent();
            out.line("}");
        }
    }

    private static void emitWriteList(JavaSourceWriter out, PropertyModel property,
                                      GenerationOptions options, String fieldName) {
        String comp = componentType(property.typeText());
        String unboxed = unbox(comp);
        String getter = property.getterName();
        if (options.mongoSkipNull()) {
            out.line("if(value." + getter + "() != null){");
            out.indent();
        }
        out.line("writer.writeName(\"" + fieldName + "\");");
        String encodeMethod = switch (unboxed) {
            case "int" -> "encodeListInteger";
            case "long" -> "encodeListLong";
            case "float" -> "encodeListFloat";
            case "double" -> "encodeListDouble";
            case "short" -> "encodeListShort";
            case "boolean" -> "encodeListBoolean";
            default -> null;
        };
        if (encodeMethod == null) {
            out.line("MongoEncode.encodeList((Codec<" + comp + ">)_codecs[" + property.ordinal()
                    + "],writer,value." + getter + "(), encoderContext);");
        } else {
            out.line("MongoEncode." + encodeMethod + "(writer,value." + getter
                    + "(), encoderContext);");
        }
        if (options.mongoSkipNull()) {
            out.unindent();
            out.line("}");
        }
    }

    /** The legacy list comment: {@code // <fieldName> <Raw<arg1,arg2,>>}. */
    private static String listComment(PropertyModel property) {
        String raw = TypeTexts.rawType(property.typeText());
        StringBuilder args = new StringBuilder();
        for (String argument : TypeTexts.typeArguments(property.typeText())) {
            args.append(argument).append(',');
        }
        return raw + "<" + args + ">";
    }

    /** The non-transient properties: the decode locals and the ColumnMeta columns. */
    private static List<PropertyModel> nonTransient(EntityModel entity) {
        return entity.properties().stream().filter(property -> !property.transient_()).toList();
    }

    /** The Mongo decode method for a simple-typed property, or null when a codec is needed. */
    private static String getterNameMongo(String fqn) {
        return switch (fqn) {
            case "int" -> "decodeInt";
            case "java.lang.Integer" -> "decodeIntObject";
            case "boolean" -> "decodeBoolean";
            case "java.lang.Boolean" -> "decodeBooleanObject";
            case "long" -> "decodeLong";
            case "java.lang.Long" -> "decodeLongObject";
            case "float" -> "decodeFloat";
            case "java.lang.Float" -> "decodeFloatObject";
            case "double" -> "decodeDouble";
            case "java.lang.Double" -> "decodeDoubleObject";
            case "short" -> "decodeShort";
            case "java.lang.Short" -> "decodeShortObject";
            case "java.lang.String" -> "decodeString";
            default -> null;
        };
    }

    private static boolean isListType(String type) {
        String raw = TypeTexts.rawType(type);
        return raw.equals("java.util.List") || raw.equals("List")
                || raw.equals("hr.hrg.hipster.sql.ImmutableList") || raw.equals("ImmutableList");
    }

    private static boolean isImmutableListType(String type) {
        String raw = TypeTexts.rawType(type);
        return raw.equals("hr.hrg.hipster.sql.ImmutableList") || raw.equals("ImmutableList");
    }

    private static boolean isArrayType(String type) {
        return TypeTexts.rawType(type).endsWith("[]");
    }

    private static boolean isCollection(String type) {
        return isArrayType(type) || isListType(type);
    }

    /** The element type of an array or List, or null for a non-collection type. */
    private static String componentType(String type) {
        if (isArrayType(type)) {
            String raw = TypeTexts.rawType(type);
            return raw.substring(0, raw.length() - 2).trim();
        }
        if (isListType(type)) {
            List<String> args = TypeTexts.typeArguments(type);
            return args.isEmpty() ? null : args.get(0);
        }
        return null;
    }

    /** The mongo codec registration type for a column: a list contributes its component. */
    private static String codecType(String type) {
        String base = isListType(type) ? componentType(type) : type;
        return TypeTexts.rawType(base == null ? type : base);
    }

    private static String unbox(String type) {
        return switch (type) {
            case "Boolean" -> "boolean";
            case "Byte" -> "byte";
            case "Character" -> "char";
            case "Short" -> "short";
            case "Integer" -> "int";
            case "Long" -> "long";
            case "Float" -> "float";
            case "Double" -> "double";
            default -> type;
        };
    }

    private static boolean isBoxedPrimitive(String type) {
        return switch (type) {
            case "Boolean", "Byte", "Character", "Short", "Integer", "Long", "Float", "Double" -> true;
            default -> false;
        };
    }

    /** The fully-qualified spelling of a source-written type, for comments and the Mongo mapping. */
    private static String resolveFqn(String type, Map<String, String> imports) {
        int open = type.indexOf('<');
        if (open < 0) {
            return simpleToFqn(type.trim(), imports);
        }
        String raw = type.substring(0, open).trim();
        String args = type.substring(open + 1, type.lastIndexOf('>')).trim();
        List<String> resolved = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                resolved.add(simpleToFqn(args.substring(start, i).trim(), imports));
                start = i + 1;
            }
        }
        resolved.add(simpleToFqn(args.substring(start).trim(), imports));
        return simpleToFqn(raw, imports) + "<" + String.join(",", resolved) + ">";
    }

    private static String simpleToFqn(String name, Map<String, String> imports) {
        if (name.contains(".")) {
            return name;
        }
        if (TypeTexts.isPrimitive(name)) {
            return name;
        }
        String fqn = imports.get(name);
        return fqn != null ? fqn : "java.lang." + name;
    }

    private static String localName(PropertyModel property) {
        return property.name();
    }

    private static String localDeclaration(PropertyModel property) {
        String type = property.typeText();
        String suffix;
        if (!property.initial().isEmpty()) {
            suffix = TypeTexts.initialValue(type, property.initial());
        } else if (TypeTexts.isPrimitive(type)) {
            suffix = "boolean".equals(type) ? " = false" : " = 0";
        } else {
            suffix = " = null";
        }
        return type + " " + localName(property) + suffix + ";";
    }

    private static String localNames(List<PropertyModel> properties) {
        return properties.stream().map(MetaEmitter::localName)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String quotedColumnNames(List<PropertyModel> properties) {
        return properties.stream().map(property -> "\"" + property.columnName() + "\"")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /** The raw Java type used for {@code ColumnMeta<T>}; generics are erased to their raw type. */
    private static String columnType(String type) {
        return TypeTexts.rawType(TypeTexts.boxed(type));
    }

    private static void collectAnnotationImports(ImportCollector imports, EntityModel entity) {
        for (PropertyModel property : entity.properties()) {
            if (property.transient_()) {
                continue;
            }
            for (AnnotationModel annotation : property.annotations()) {
                if (annotation.name().contains(".")) {
                    continue;
                }
                String fqn = entity.imports().get(annotation.name());
                if (fqn != null) {
                    imports.add(fqn);
                }
                for (String argument : annotation.arguments()) {
                    imports.collect(argument, entity.imports());
                }
            }
        }
    }

    /** The {@code .withAnnotations(...)} suffix for a column, when annotations were requested. */
    private static String annotationsSuffix(EntityModel entity, PropertyModel property,
                                            boolean genAnnotations) {
        // Legacy counts annotationsWithDefaults (every annotation except hr.hrg.hipster.sql.*) and
        // forces an empty .withAnnotations() when that set is empty, even with generation off.
        List<AnnotationModel> annotations = property.annotations().stream()
                .filter(annotation -> !isHipsterSqlAnnotation(entity, annotation))
                .toList();
        if (annotations.isEmpty()) {
            return ".withAnnotations()";
        }
        if (!genAnnotations) {
            return "";
        }
        List<String> expressions = new ArrayList<>();
        for (AnnotationModel annotation : annotations) {
            List<String> values = new ArrayList<>();
            boolean supported = true;
            for (String argument : annotation.arguments()) {
                int equals = argument.indexOf('=');
                if (equals < 0 || argument.substring(equals + 1).trim().startsWith("{")) {
                    supported = false;
                    break;
                }
                String name = argument.substring(0, equals).trim();
                String value = argument.substring(equals + 1).trim();
                values.add("\"" + name + "\"");
                values.add(value);
            }
            if (!supported) {
                continue;
            }
            StringBuilder expression = new StringBuilder("HipsterSqlUtil.annotation(")
                    .append(annotationClass(entity, annotation.name()));
            for (String value : values) {
                expression.append(", ").append(value);
            }
            expressions.add(expression.append(")").toString());
        }
        if (expressions.isEmpty()) {
            return "";
        }
        return ".withAnnotations(" + String.join(", ", expressions) + ")";
    }

    private static String annotationClass(EntityModel entity, String name) {
        if (name.contains(".")) {
            return name + ".class";
        }
        String imported = entity.imports().get(name);
        return (imported == null ? name : imported) + ".class";
    }

    /** True when the annotation resolves into the {@code hr.hrg.hipster.sql} package. */
    private static boolean isHipsterSqlAnnotation(EntityModel entity, AnnotationModel annotation) {
        String name = annotation.name();
        String fqn = name.contains(".") ? name : entity.imports().get(name);
        return fqn != null && fqn.startsWith("hr.hrg.hipster.sql.");
    }

    private static String typeParameters(String type) {
        List<String> arguments = TypeTexts.typeArguments(type);
        if (arguments.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String argument : arguments) {
            out.append(", ").append(TypeTexts.classLiteral(argument));
        }
        return out.toString();
    }

    private static String names(List<PropertyModel> properties) {
        return properties.stream().map(PropertyModel::name)
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String quotedNames(List<PropertyModel> properties) {
        return properties.stream().map(property -> "\"" + property.name() + "\"")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /** The simple name of a fully qualified type, for generated text with a collected import. */
    private static String simpleType(String type) {
        int dot = type.lastIndexOf('.');
        return dot < 0 ? type : type.substring(dot + 1);
    }

    /** A Java string literal, with the two characters SQL and keys actually contain escaped. */
    private static String quote(String text) {
        return "\"" + (text == null ? "" : text)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r") + "\"";
    }
}
