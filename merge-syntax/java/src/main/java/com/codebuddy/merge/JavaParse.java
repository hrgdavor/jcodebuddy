// {@link com.codebuddy.merge.JavaParse} Parse-only OpenRewrite access for questions the classpath cannot answer.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.ParseExceptionResult;
import org.openrewrite.SourceFile;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.tree.J;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The module's one <b>parse-only</b> Java access: the same {@link JavaParser} setup
 * {@link ResolvedTypeReader} uses for typed reading, minus the classpath, for the questions a
 * conflict answers without one — a parameter fragment's entries ({@link ParamAddConflictResolver})
 * and the call sites of a changed method found by name ({@link ParamAddCallSites}).
 *
 * <p>One parser instance and one failure path, because two setups would drift about what "could
 * not be parsed" means (the reason {@link ResolvedTypeReader} keeps its own parse path single):
 *
 * <ul>
 *   <li>{@code requirePrintEqualsInput} is off for the same reason {@link ResolvedTypeReader} turns
 *       it off — nothing here is written back, and a conflict <em>fragment</em> never prints back to
 *       itself, so the code-generation guard would reject the very inputs this module handles;</li>
 *   <li>a parse failure is the parser's own message, never an empty result: "no shapes found" and
 *       "could not tell" are different answers, and conflating them turns a conflict into a
 *       non-conflict.</li>
 * </ul>
 */
final class JavaParse {

    /**
     * Built once: constructing a {@link JavaParser} is expensive (the reason {@link ResolvedTypeReader}
     * pools its own), and a parse-only parser carries no classpath, so one instance serves every
     * fragment and every file the module reads without types.
     */
    private static final JavaParser PARSER = JavaParser.fromJavaVersion().build();

    private JavaParse() {
    }

    static ExecutionContext context() {
        InMemoryExecutionContext context = new InMemoryExecutionContext();
        context.putMessage("org.openrewrite.requirePrintEqualsInput", false);
        return context;
    }

    /**
     * Parse {@code code}, handing every compilation unit to {@code onUnit}.
     *
     * @return the parser's failure message when the source could not be parsed, otherwise {@code null}
     */
    static String parse(String code, Consumer<SourceFile> onUnit) {
        List<String> failures = new ArrayList<>();
        try {
            // The parser refuses a second set of sources sharing fully qualified names with the
            // first unless it is reset — and the fragments this module wraps all share one
            // (__frag.__Fragment), so every parse starts clean rather than the second one failing.
            PARSER.reset();
            PARSER.parse(context(), code).forEach(sourceFile -> {
                sourceFile.getMarkers().findAll(ParseExceptionResult.class).forEach(error ->
                    failures.add(error.getExceptionType() + ": " + error.getMessage()));
                if (sourceFile instanceof J.CompilationUnit) {
                    onUnit.accept(sourceFile);
                } else if (failures.isEmpty()) {
                    // A ParseError tree: not a compilation unit and no marker text.
                    failures.add("the source could not be parsed");
                }
            });
        } catch (RuntimeException e) {
            failures.add(e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
        return failures.isEmpty() ? null : String.join("; ", failures);
    }
}