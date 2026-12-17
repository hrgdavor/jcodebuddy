package hr.hrg.daggerport.tooling.emit;

import java.util.List;

/**
 * The pieces every generated file shares: the package/import header, the Dagger annotation block
 * and the suppression list, and the name shaping the oracle uses for fields, factories and
 * parameters.
 *
 * <p>The annotation block is reproduced as the Dagger 2.55 oracle writes it —
 * {@code @ScopeMetadata} (with the scope FQN when scoped), {@code @QualifierMetadata} (with the
 * qualifier FQNs when a parameter is qualified), {@code @DaggerGenerated}, the {@code @Generated}
 * processor stamp and the {@code @SuppressWarnings} list — so a structural diff against the
 * oracle sees the same public surface. Formatting around it is this generator's own.</p>
 */
final class EmitterSupport {

    static final String GENERATOR_STAMP = "dagger.internal.codegen.ComponentProcessor";
    static final String GENERATOR_URL = "https://dagger.dev";

    private static final List<String> SUPPRESSIONS = List.of(
            "unchecked", "rawtypes", "KotlinInternal", "KotlinInternalInJava",
            "cast", "deprecation", "nullness:initialization.field.uninitialized");

    private EmitterSupport() {
    }

    static JavaSourceWriter writer() {
        return new JavaSourceWriter("  ", JavaSourceWriter.Eol.LF);
    }

    /** {@code package ...;} then the sorted imports, each followed by a blank line. */
    static void writeHeader(JavaSourceWriter w, String packageName, List<String> imports) {
        w.line("package " + packageName + ";");
        w.blank();
        for (String importFqn : imports) {
            w.line("import " + importFqn + ";");
        }
        w.blank();
    }

    /** The factory annotation block: scope, qualifiers, generated stamps, suppressions. */
    static void writeFactoryAnnotations(JavaSourceWriter w, String scope, List<String> qualifiers) {
        if (scope == null) {
            w.line("@ScopeMetadata");
        } else {
            w.line("@ScopeMetadata(\"" + scope + "\")");
        }
        if (qualifiers.isEmpty()) {
            w.line("@QualifierMetadata");
        } else {
            w.line("@QualifierMetadata(" + quoted(qualifiers) + ")");
        }
        writeGeneratedStamps(w);
    }

    /** The component annotation block: the same stamps without the metadata pair. */
    static void writeComponentAnnotations(JavaSourceWriter w) {
        writeGeneratedStamps(w);
    }

    private static void writeGeneratedStamps(JavaSourceWriter w) {
        w.line("@DaggerGenerated");
        w.line("@Generated(");
        w.indent();
        w.line("value = \"" + GENERATOR_STAMP + "\",");
        w.line("comments = \"" + GENERATOR_URL + "\"");
        w.unindent();
        w.line(")");
        w.line("@SuppressWarnings({");
        w.indent();
        for (int i = 0; i < SUPPRESSIONS.size(); i++) {
            String last = i == SUPPRESSIONS.size() - 1 ? "" : ",";
            w.line("\"" + SUPPRESSIONS.get(i) + "\"" + last);
        }
        w.unindent();
        w.line("})");
    }

    /** The first letter lowercased: {@code SAMLHandler} to {@code sAMLHandler}, as the oracle does. */
    static String decapitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /** Allocates a field name, appending {@code 2}, {@code 3}, ... on collision, as the oracle does. */
    static final class NameAllocator {
        private final java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();

        String allocate(String desired) {
            Integer seen = counts.get(desired);
            if (seen == null) {
                counts.put(desired, 1);
                return desired;
            }
            counts.put(desired, seen + 1);
            return desired + (seen + 1);
        }
    }

    private static String quoted(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append('"').append(values.get(i)).append('"');
        }
        return out.toString();
    }
}