package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Separates a failed pass's diagnostics into the few that are <b>causes</b> and the many that are a cascade.
 *
 * <p>A compile that cannot see a class reports every use of it: after a clean rebuild deleted the outputs, 443
 * diagnostics in one module all traced back to generated {@code *Meta} types whose sources were sitting in the same
 * tree. Printing them in order makes the first one look like the cause even when it is only the first casualty, and it
 * makes a real mistake invisible among the fallout. This class answers the question a person actually asks — "what is
 * broken, and what is just a consequence" — so a report can name three files instead of four hundred.</p>
 *
 * <p>A diagnostic is a <b>cascade</b> when the symbol it cannot resolve is a type this project itself declares. Such a
 * type exists in source, so the compiler failing to see it means its class was not available: the declaring file
 * either failed in the same pass (its first real error is the cause) or was not compiled/never written (the output is
 * incomplete). Neither is a mistake in the referencing file.</p>
 */
final class DiagnosticTriage {

    private static final Pattern UNRESOLVED =
            Pattern.compile("(?:The import )?([A-Za-z_][\\w.]*) cannot be resolved(?: to a type)?");
    private static final Pattern SIMPLE_TYPE = Pattern.compile("([A-Z][\\w$]*) cannot be resolved");
    /**
     * The other face of an unresolved type: ECJ names the type from a member signature instead of the import. A class
     * whose method returns a missing type produces this in every file that touches the class, which is the same
     * cascade as "cannot be resolved" and has to be recognised as one.
     */
    private static final Pattern MISSING_TYPE = Pattern.compile("refers to the missing type ([A-Z][\\w$]*)");

    /** One diagnostic, split into causes and consequence. */
    record Result(List<Diagnostic> causes, int cascadeCount, Map<Path, String> firstCauseByFile,
                  List<String> summary) {

        boolean hasCascade() {
            return cascadeCount > 0;
        }
    }

    private DiagnosticTriage() {
    }

    /**
     * @param diagnostics    every diagnostic of the failed pass
     * @param projectTypes   simple type name to the source file that declares it
     * @param compiledFiles  the files the failed pass actually compiled (so "not compiled" is a fact, not a guess)
     */
    static Result analyse(List<Diagnostic> diagnostics, Map<String, Path> projectTypes, Set<Path> compiledFiles) {
        List<Diagnostic> causes = new ArrayList<>();
        int cascade = 0;
        Map<Path, String> firstCauseByFile = new LinkedHashMap<>();
        Set<Path> cascadeFiles = new LinkedHashSet<>();
        for (Diagnostic diagnostic : diagnostics) {
            String type = unresolvedType(diagnostic.message());
            Path declaredIn = type == null ? null : projectTypes.get(simpleName(type));
            boolean isCascade = declaredIn != null;
            if (isCascade) {
                cascade++;
                cascadeFiles.add(diagnostic.file());
                continue;
            }
            causes.add(diagnostic);
            firstCauseByFile.putIfAbsent(diagnostic.file(), diagnostic.message());
        }
        List<String> summary = new ArrayList<>();
        if (cascade > 0) {
            summary.add("cascade: " + cascade + " of " + diagnostics.size() + " diagnostic(s) name a type this project "
                    + "declares, in " + cascadeFiles.size() + " file(s); those are consequences, not mistakes");
            summary.add("causes: " + causes.size() + " diagnostic(s) in " + firstCauseByFile.size()
                    + " file(s) name something the project does not declare");
            // A declared type is resolvable through its class file; if its source was not in the pass, the output is
            // what is missing. Say which, because the fix differs: wait for a full pass, or find the failing file.
            Set<Path> uncompiled = new LinkedHashSet<>();
            for (Diagnostic diagnostic : diagnostics) {
                String type = unresolvedType(diagnostic.message());
                Path declaredIn = type == null ? null : projectTypes.get(simpleName(type));
                if (declaredIn != null && !compiledFiles.contains(declaredIn)) {
                    uncompiled.add(declaredIn);
                    if (uncompiled.size() >= 5) {
                        break;
                    }
                }
            }
            if (!uncompiled.isEmpty()) {
                summary.add("because: these declaring files were not compiled in this pass, so their class files were "
                        + "the missing input " + uncompiled);
            }
        }
        return new Result(List.copyOf(causes), cascade, Map.copyOf(firstCauseByFile), List.copyOf(summary));
    }

    /** One line for the log: the verdict plus the first genuine mistakes. */
    static String line(Result result) {
        StringBuilder text = new StringBuilder();
        text.append("Causes ").append(result.causes().size()).append(", cascade ").append(result.cascadeCount());
        int shown = 0;
        for (Map.Entry<Path, String> cause : result.firstCauseByFile().entrySet()) {
            if (shown++ >= 3) {
                text.append(" | …");
                break;
            }
            text.append(" | ").append(cause.getKey().getFileName()).append(": ").append(cause.getValue());
        }
        return text.toString();
    }

    /** The type name a "cannot be resolved" message names, or null when the message is not that kind. */
    static String unresolvedType(String message) {
        if (message == null) {
            return null;
        }
        Matcher missing = MISSING_TYPE.matcher(message);
        if (missing.find()) {
            return missing.group(1);
        }
        Matcher qualified = UNRESOLVED.matcher(message);
        if (qualified.find()) {
            return qualified.group(1);
        }
        Matcher simple = SIMPLE_TYPE.matcher(message);
        return simple.find() ? simple.group(1) : null;
    }

    private static String simpleName(String type) {
        int dot = type.lastIndexOf('.');
        String tail = dot < 0 ? type : type.substring(dot + 1);
        int dollar = tail.lastIndexOf('$');
        return dollar < 0 ? tail : tail.substring(dollar + 1);
    }

    /**
     * The project source file that declares the type a message cannot see, or {@code null} when the message is not
     * about a type or the type is not one of this project's sources.
     */
    static Path declaringFile(String message, Map<String, Path> projectTypes) {
        String type = unresolvedType(message);
        return type == null ? null : projectTypes.get(simpleName(type));
    }
}
