// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import java.nio.file.Path;
import java.util.List;

/**
 * What one compiled source unit proved — handed out by the compiler so a caller can build metadata without a
 * second pass over the sources or the class files.
 *
 * <p>ECJ already knows, per compilation unit, which classes it produced (with their bytes) and what problems it
 * reported. A listener receives exactly that as the compile runs: a planner's per-file ledger, a generator's source
 * map, an editor's "what changed" detail. No class-file scan, no parse.</p>
 *
 * <p>One call per unit, including a unit that failed: {@code classes} may be empty and {@code errors} non-empty,
 * which is the per-file status a tool needs to be useful while the rest of the project is broken.</p>
 */
public interface CompiledUnitListener {

    /** One class the unit produced: its fully qualified name and the bytes ECJ wrote. */
    record CompiledClass(String fqn, byte[] bytes) {
    }

    /**
     * @param source  the unit's file, absolute
     * @param classes the classes it produced (possibly none)
     * @param errors  its error diagnostics, formatted {@code path:line  message}; empty when it compiled cleanly
     */
    void unit(Path source, List<CompiledClass> classes, List<String> errors);

    /**
     * One declaration the unit's AST carries: the source facts a class file cannot give (span, written supertypes,
     * nested structure).
     *
     * @param fqn          the type's fully qualified name
     * @param enclosing    the enclosing type's FQN, or {@code ""} for a top-level type
     * @param kind         {@code class}, {@code interface}, {@code enum}, {@code record} or {@code annotation}
     * @param modifiers    the declared modifiers, in a fixed order
     * @param supertypes   the written supertypes, {@code extends} first then {@code implements}
     * @param sourceStart  the declaration's first character offset (modifiers/annotations included)
     * @param sourceEnd    its last character offset
     * @param startLine    1-based line of {@code sourceStart}
     * @param startColumn  1-based column of {@code sourceStart}
     * @param endLine      1-based line of {@code sourceEnd}
     * @param endColumn    1-based column of {@code sourceEnd}
     */
    record TypeRow(String fqn, String enclosing, String kind, List<String> modifiers, List<String> supertypes,
                   List<String> annotations, List<String> permits, List<MemberRow> members,
                   int sourceStart, int sourceEnd, int startLine, int startColumn, int endLine, int endColumn) {
    }

    /**
     * One member the type declares.
     *
     * @param name            the field/method name, or {@code <init>} for a constructor
     * @param kind            {@code field}, {@code method} or {@code constructor}
     * @param writtenType     the field's type or the method's return type as written, {@code ""} for a constructor
     * @param modifiers       the declared modifiers, in a fixed order
     * @param parameterTypes  the written parameter types, empty for a field
     */
    record MemberRow(String name, String kind, String writtenType, List<String> modifiers,
                     List<String> parameterTypes, int startLine, int startColumn, int endLine, int endColumn) {
    }

    /**
     * The declaration rows the unit's AST holds, called before the compiler releases it.
     *
     * <p>A no-op by default, so a listener that only wants the class facts pays nothing for the AST walk.</p>
     */
    default void typeRows(Path source, List<TypeRow> rows) {
    }
}
