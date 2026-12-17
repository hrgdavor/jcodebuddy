package hr.hrg.daggerport.tooling.emit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders the engine's normalised FQN type text ({@code java.util.Set<com.hrg.ucc.dagger.PairSet.Pair<java.lang.String,...>>})
 * as emitted Java: simple names where an import covers them, {@code Outer.Inner} for nested
 * types, {@code ", "} between type arguments, wildcard {@code ?} type arguments, and the
 * {@link ImportCollector} told which imports the file needs. A type in the file's own package
 * is a simple name with no import — nothing covers it — and a type in a subpackage is imported
 * like any other: Java has no relative package names.
 *
 * <p>A nested type is recognised by the naming convention, not by a type index: when the segment
 * before the last starts with an uppercase letter, the second-to-last segment is a class and the
 * last is its nested type — {@code com.hrg.ucc.dagger.PairSet.Pair} imports {@code PairSet} and
 * uses {@code PairSet.Pair}, exactly as the Dagger oracle does. Two different types whose emitted
 * leading name collides in one file cannot both be imported: the first keeps the import, the later
 * one is written fully qualified inline, so the file always compiles.</p>
 */
public final class TypeFormatter {

    private final String packageName;
    private final ImportCollector imports;
    private final Map<String, String> claimedLeadingNames = new LinkedHashMap<>();

    public TypeFormatter(String packageName) {
        this.packageName = packageName == null ? "" : packageName;
        this.imports = new ImportCollector(packageName);
    }

    /** Renders one type expression and registers the imports it needs. */
    public String format(String fqnType) {
        if (fqnType == null || fqnType.isBlank()) {
            return fqnType;
        }
        Parser parser = new Parser(fqnType);
        String rendered = parser.parseType();
        if (rendered == null || !parser.atEnd()) {
            // Not the normalised shape this formatter parses: emit it verbatim rather than guess.
            return fqnType;
        }
        return rendered;
    }

    /**
     * Renders one class type-parameter declaration — the bare name, or the name with its bound —
     * and registers the bound type's imports: {@code C}, {@code E extends IEntityMeta<?, ?>}.
     */
    public String formatTypeParameter(String name, String boundFqn) {
        if (boundFqn == null || boundFqn.isBlank()) {
            return name;
        }
        return name + " extends " + format(boundFqn);
    }

    /** Registers a fixed import (a runtime class the emitter knows it needs). */
    public void add(String fqn) {
        imports.add(fqn);
    }

    /** The imports collected so far, sorted. */
    public List<String> imports() {
        return imports.imports();
    }

    // An inner class, not a static nested one: parseType renders each dotted name through the
    // outer format's renderName, which mutates this formatter's import set and claimed-name map.
    private final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        boolean atEnd() {
            skipSpaces();
            return pos >= text.length();
        }

        /** One type expression, or {@code null} when the text does not parse as one. */
        String parseType() {
            skipSpaces();
            if (pos < text.length() && text.charAt(pos) == '?') {
                // A wildcard type argument: {@code IEntityMeta<?, ?>}. Bounded wildcards
                // ({@code ? extends X}) are not needed by the port's shapes; they stay verbatim.
                pos++;
                return "?";
            }
            List<String> parts = parseDottedName();
            if (parts == null) {
                return null;
            }
            List<String> arguments = null;
            skipSpaces();
            if (pos < text.length() && text.charAt(pos) == '<') {
                pos++;
                arguments = new ArrayList<>();
                while (true) {
                    String argument = parseType();
                    if (argument == null) {
                        return null;
                    }
                    arguments.add(argument);
                    skipSpaces();
                    if (pos < text.length() && text.charAt(pos) == ',') {
                        pos++;
                        continue;
                    }
                    break;
                }
                if (pos >= text.length() || text.charAt(pos) != '>') {
                    return null;
                }
                pos++;
            }
            int arrayDepth = 0;
            while (pos + 1 < text.length() && text.charAt(pos) == '[' && text.charAt(pos + 1) == ']') {
                pos += 2;
                arrayDepth++;
            }
            String name = renderName(parts);
            if (arguments != null) {
                name = name + "<" + String.join(", ", arguments) + ">";
            }
            return name + "[]".repeat(arrayDepth);
        }

        private List<String> parseDottedName() {
            skipSpaces();
            List<String> parts = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (Character.isJavaIdentifierPart(c)) {
                    current.append(c);
                    pos++;
                    continue;
                }
                if (c == '.' && current.length() > 0) {
                    parts.add(current.toString());
                    current.setLength(0);
                    pos++;
                    // A dot only continues the name when another identifier follows.
                    int next = pos;
                    while (next < text.length() && text.charAt(next) == ' ') {
                        next++;
                    }
                    if (next >= text.length() || !Character.isJavaIdentifierStart(text.charAt(next))) {
                        pos = next;
                        break;
                    }
                    continue;
                }
                break;
            }
            if (current.length() == 0) {
                return null;
            }
            parts.add(current.toString());
            return parts;
        }

        private void skipSpaces() {
            while (pos < text.length() && text.charAt(pos) == ' ') {
                pos++;
            }
        }
    }

    /** The emitted name for one dotted FQN: simple, {@code Outer.Inner} or fully qualified. */
    private String renderName(List<String> parts) {
        if (parts.size() == 1) {
            // A primitive, an unresolved fragment, or a top-level name: verbatim.
            return parts.get(0);
        }
        String fqn = String.join(".", parts);
        if (fqn.startsWith("java.lang.") && parts.size() == 2) {
            return parts.get(1);
        }
        String importFqn;
        String usage;
        if (Character.isUpperCase(parts.get(parts.size() - 2).charAt(0))) {
            // Nested type: the segment before the last is the outer class.
            importFqn = String.join(".", parts.subList(0, parts.size() - 1));
            usage = String.join(".", parts.subList(parts.size() - 2, parts.size()));
        } else {
            importFqn = fqn;
            usage = parts.get(parts.size() - 1);
        }
        int dot = usage.indexOf('.');
        String leading = dot < 0 ? usage : usage.substring(0, dot);
        String claimedBy = claimedLeadingNames.get(leading);
        if (claimedBy != null && !claimedBy.equals(importFqn)) {
            // Two types share the emitted leading name: the second cannot be imported.
            return fqn;
        }
        claimedLeadingNames.put(leading, importFqn);
        imports.add(importFqn);
        return usage;
    }
}