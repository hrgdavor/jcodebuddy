package hr.hrg.hipster.sql.tooling.emit;

import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Emits {@code <Entity>Builder}: the fluent layer over {@code Update} that builds an
 * {@code Immutable}.
 *
 * <p>It changes no state layout of its own; every setter delegates to the {@code Update} method, so
 * the change-set bits and ordinals have one owner. When {@code genJson} is on, the Builder carries
 * the legacy class-level direct-serializer annotation and marker; the method itself is inherited from
 * {@code Update}.</p>
 */
public final class BuilderEmitter {

    public static final String GENERATOR = "hr.hrg.hipster.sql.tooling.HipsterSqlGenerator";

    private BuilderEmitter() {
    }

    /** The no-JSON compatibility entry point. */
    public static String render(EntityModel entity) {
        return render(entity, GenerationOptions.DEFAULTS);
    }

    public static String render(EntityModel entity, GenerationOptions options) {
        boolean genJson = options.genJson();
        String builder = entity.simpleName() + "Builder";
        JavaSourceWriter out = JavaSourceWriter.defaultWriter();
        out.line("// @generated file " + GENERATOR + " \u2014 Builder for the "
                + entity.simpleName() + " entity.");
        out.line("// {enabled:true, blockMarker: \"implicit\"}");
        if (!entity.packageName().isEmpty()) {
            out.line("package " + entity.packageName() + ";");
            out.blank();
        }
        ImportCollector imports = new ImportCollector(entity.packageName());
        for (PropertyModel property : entity.properties()) {
            imports.collect(property.typeText(), entity.imports());
        }
        imports.add(entity.entityImportFqn());
        if (genJson) {
            imports.add("com.fasterxml.jackson.databind.annotation.JsonSerialize");
            imports.add("hr.hrg.hipster.jackson.DirectSerializer");
            imports.add("hr.hrg.hipster.jackson.IDirectSerializerReady");
        }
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

        out.line("/** Fluent builder for {@link " + entity.entityType() + "}. */");
        if (genJson) {
            out.line("@JsonSerialize(using = DirectSerializer.class)");
        }
        out.line("public class " + builder + " extends " + entity.simpleName() + "Update implements "
                + entity.entityType() + (genJson ? ", IDirectSerializerReady" : "") + " {");
        out.indent();

        out.line("public " + builder + "() {");
        out.indent();
        out.line("super();");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("public " + builder + "(" + entity.entityType() + " v) {");
        out.indent();
        out.line("super(v);");
        out.unindent();
        out.line("}");
        out.blank();

        List<PropertyModel> persisted = entity.properties().stream()
                .filter(property -> !property.transient_()).toList();
        out.line("public " + builder + "(" + parameters(entity.properties()) + ") {");
        out.indent();
        out.line("super(" + arguments(persisted) + ");");
        for (PropertyModel property : entity.properties()) {
            if (property.transient_()) {
                out.line("this." + property.name() + " = " + property.name() + ";");
            }
        }
        out.unindent();
        out.line("}");
        out.blank();

        out.line("public " + entity.simpleName() + "Immutable build() {");
        out.indent();
        out.line("return new " + entity.simpleName() + "Immutable(this);");
        out.unindent();
        out.line("}");
        out.blank();

        for (int i = 0; i < entity.properties().size(); i++) {
            PropertyModel property = entity.properties().get(i);
            out.line("public " + builder + " " + property.name() + "(" + property.typeText()
                    + " v) {");
            out.indent();
            out.line(property.setterName() + "(v); return this;");
            out.unindent();
            out.line("}");
            if (i < entity.properties().size() - 1) {
                out.blank();
            }
        }

        out.unindent();
        out.line("}");
        return out.finish();
    }

    private static String parameters(List<PropertyModel> properties) {
        return properties.stream()
                .map(property -> property.typeText() + " " + property.name())
                .collect(Collectors.joining(", "));
    }

    private static String arguments(List<PropertyModel> properties) {
        return properties.stream().map(PropertyModel::name).collect(Collectors.joining(", "));
    }
}
