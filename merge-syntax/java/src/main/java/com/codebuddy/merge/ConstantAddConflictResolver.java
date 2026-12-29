// {@link com.codebuddy.merge.ConstantAddConflictResolver} Resolves constant addition conflicts.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves conflicts where both branches add constants, enum members or other
 * static declarations.
 *
 * Adding a constant is additive exactly like adding an import, so the union is
 * correct - unless both branches introduced the same name with different values,
 * which is a real disagreement and is escalated for review.
 */
public final class ConstantAddConflictResolver extends AbstractConflictResolver {

    /**
     * Matches a static final field or an enum constant, capturing the name.
     */
    private static final Pattern CONSTANT_DECLARATION = Pattern.compile(
        "^\\s*(?:(?:public|protected|private)\\s+)?(?:static\\s+final|final\\s+static)\\s+"
            + "[A-Za-z_$][\\w$.<>\\[\\],\\s?]*\\s+([A-Z_$][A-Z0-9_$]*)\\s*(?:=|;)");

    /**
     * Matches an enum member, which by convention is SCREAMING_CASE on its own line.
     */
    private static final Pattern ENUM_MEMBER = Pattern.compile(
        "^\\s*([A-Z][A-Z0-9_]*)\\s*(?:\\(|,|;|$)");

    /**
     * Matches one half of a numbered role constant: the {@code staticRole(N, "name")} enum
     * declaration. The name is group 1, the ordinal {@code N} is group 2.
     */
    private static final Pattern ROLE_ENUM_DECLARATION = Pattern.compile(
        "^\\s*(?:(?:public|protected|private)\\s+)?static\\s+final\\s+"
            + "[A-Za-z_$][\\w$.<>\\[\\],\\s?]*\\s+([A-Z_$][A-Z0-9_$]*)\\s*=\\s*staticRole\\(\\s*(\\d+)\\s*,");

    /**
     * Matches the other half: the {@code NAME_ORDINAL = N} pair of a role. Group 1 is the role
     * name without the {@code _ORDINAL} suffix, group 2 the ordinal value.
     */
    private static final Pattern ROLE_ORDINAL_DECLARATION = Pattern.compile(
        "^\\s*(?:(?:public|protected|private)\\s+)?static\\s+final\\s+int\\s+"
            + "([A-Z_$][A-Z0-9_$]*)_ORDINAL\\s*=\\s*(\\d+)\\s*;");

    /**
     * The value half of a count constant's declaration ({@code = N ;}): group 2 is the current
     * value, the group the replacement keeps around it.
     */
    private static final Pattern COUNT_VALUE = Pattern.compile("(=\\s*)(\\d+)(\\s*;)");

    /**
     * One numbered role constant: the {@code staticRole(N, name)} enum and its {@code NAME_ORDINAL}
     * pair, with both source lines kept so an ordinal that does not change is re-emitted verbatim.
     */
    record RoleConstant(String name, int ordinal, String enumLine, String ordinalLine) {
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.CONSTANT_ADD;
    }

    /**
     * {@link AnalysisLevel#TEXT_FILE}: the constant block is read with per-line patterns across the
     * code it was given, so the answer is about a declaration block of the file rather than about the
     * conflicting lines alone. No type is resolved, so it is not a type level.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.TEXT_FILE;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Map<String, String> branch1Constants = constantsIn(conflict.getBranch1Code());
        Map<String, String> branch2Constants = constantsIn(conflict.getBranch2Code());

        if (branch1Constants.isEmpty() && branch2Constants.isEmpty()) {
            return null;
        }

        Set<String> sharedNames = new LinkedHashSet<>(branch1Constants.keySet());
        sharedNames.retainAll(branch2Constants.keySet());

        List<String> colliding = new ArrayList<>();
        for (String name : sharedNames) {
            if (!branch1Constants.get(name).equals(branch2Constants.get(name))) {
                colliding.add(name);
            }
        }

        if (!colliding.isEmpty()) {
            // A numbered role sequence - a `staticRole(N, name)` enum plus its `NAME_ORDINAL = N`
            // pair - is not a set of free choices. The same role name renumbered on the two
            // branches is one sequence both branches edited differently, and picking one side
            // wholesale (what the fallback below does for ordinary constants) silently drops the
            // other side's roles that this side does not declare. So when both sides use the role
            // convention, merge it as a sequence instead: the union of both sides' roles, branch 1
            // keeping its relative order and branch 2's undeclared roles appended, renumbered
            // contiguously so every pair keeps `staticRole index == _ORDINAL value` and no two
            // roles share an ordinal. The result is a SUGGESTION, never AUTO: an ordinal is
            // identity that callers and stored data observe, so the renumbering is the reviewer's
            // to confirm - and the role count the merge implies is stated, because the constant
            // that carries it is a sibling block this resolver cannot rewrite from here. What the
            // answer touches outside its own block is recorded as {@link ResolutionEffect}s: one
            // per renumbered ordinal, and the count constant's re-value when the enrichment pass
            // located it as a sibling ({@link Conflict#getCountConstant()}).
            ConflictResolution roleMerge = mergeNumberedRoleConstants(conflict, colliding);
            if (roleMerge != null) {
                return roleMerge;
            }
            return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MERGE_SAFE)
                .resolvedCode(conflict.getBranch1Code())
                .explanation("Both branches defined " + colliding
                    + " with different values, so one definition must win.")
                .alternativePaths(describeOptions(conflict))
                .build();
        }

        Set<String> unionNames = new LinkedHashSet<>(branch1Constants.keySet());
        unionNames.addAll(branch2Constants.keySet());

        // The union, built the verified way. Adjacent finding 2 of the quality plan: this path
        // used to concatenate the two sides, and both carry the context around the change — the
        // base constant every side already declares — so the shared lines were emitted twice and
        // the result did not compile. SideUnion takes the common prefix once, appends each
        // side's remainder, and refuses the union when a member would repeat; a refused union is
        // a human's decision, never code that silently does not compile.
        String merged = SideUnion.of(conflict.getBranch1Code(), conflict.getBranch2Code());
        if (merged == null) {
            return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MANUAL)
                .kind(ConflictResolution.ResolutionKind.MANUAL)
                .resolvedCode(ConflictResolution.MANUAL_MARKER)
                .explanation("Keeping both constant additions cannot be shown to compile: the "
                    + "two sides share a declaration past their common prefix, so the union "
                    + "would repeat it.")
                .alternativePaths(describeOptions(conflict))
                .build();
        }

        // Identical name and value on both sides is a duplicate, not a conflict.
        return autoResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            .resolvedCode(merged)
            .explanation("Merged " + unionNames.size() + " constant(s) from both branches"
                + (sharedNames.isEmpty() ? ""
                    : " (" + sharedNames.size() + " defined identically on both sides)")
                + ". Additive with no name/value disagreement.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    /**
     * The numbered role constants of a block, each {@code staticRole(N, name)} enum paired with its
     * {@code NAME_ORDINAL}. Empty when the block does not use the convention, which is how a caller
     * tells a role sequence from a set of free constants - a bare {@code MAX_RETRIES} has no
     * {@code _ORDINAL} pair and never reaches the sequence merge.
     */
    static List<RoleConstant> roleConstantsIn(String code) {
        List<RoleConstant> roles = new ArrayList<>();
        if (code == null) {
            return roles;
        }
        Map<String, String> ordinalLines = new LinkedHashMap<>();
        List<String[]> enumDeclarations = new ArrayList<>();
        for (String rawLine : code.split("\n")) {
            String line = rawLine.stripTrailing();
            Matcher ordinal = ROLE_ORDINAL_DECLARATION.matcher(line);
            if (ordinal.find()) {
                ordinalLines.put(ordinal.group(1), line);
                continue;
            }
            Matcher enumDeclaration = ROLE_ENUM_DECLARATION.matcher(line);
            if (enumDeclaration.find()) {
                enumDeclarations.add(new String[] { enumDeclaration.group(1), enumDeclaration.group(2), line });
            }
        }
        for (String[] declaration : enumDeclarations) {
            String ordinalLine = ordinalLines.get(declaration[0]);
            if (ordinalLine == null) {
                continue;  // an enum with no _ORDINAL pair is not this convention
            }
            roles.add(new RoleConstant(declaration[0], Integer.parseInt(declaration[1]),
                declaration[2], ordinalLine));
        }
        return roles;
    }

    /**
     * The numbered-role merge, or {@code null} when the block is not a role sequence on both sides.
     *
     * <p>Branch 1's order is the backbone - it is the branch the merge lands in, so its numbering
     * is the one kept where the two agree - and branch 2's roles that branch 1 does not declare are
     * appended in branch 2's order. The union is then renumbered contiguously from branch 1's
     * lowest ordinal, so the sequence stays aligned with the roles the block does not contain and
     * no two roles share an ordinal. An ordinal that does not change keeps its source line
     * verbatim; one that does is replaced in place, every other character (indentation, type,
     * name, string literal, alignment) preserved.
     *
     * <p>The answer's reach outside this block is recorded as effects: one describe-only effect per
     * role whose ordinal moved (old -> new), and — when the enrichment pass stamped the coupled
     * count constant ({@link Conflict#getCountConstant()}) — a targeted effect that re-values the
     * sibling's declaration line, branch 1's style kept, so {@link MergeFileTool} can place it in
     * that block when this resolution is applied.
     */
    private ConflictResolution mergeNumberedRoleConstants(Conflict conflict, List<String> colliding) {
        List<RoleConstant> branch1 = roleConstantsIn(conflict.getBranch1Code());
        List<RoleConstant> branch2 = roleConstantsIn(conflict.getBranch2Code());
        if (branch1.isEmpty() || branch2.isEmpty()) {
            return null;
        }

        Set<String> declared = new LinkedHashSet<>();
        for (RoleConstant role : branch1) {
            declared.add(role.name());
        }
        List<RoleConstant> union = new ArrayList<>(branch1);
        for (RoleConstant role : branch2) {
            if (!declared.contains(role.name())) {
                union.add(role);
            }
        }

        int ordinal = branch1.stream().mapToInt(RoleConstant::ordinal).min().orElse(0);
        List<String> pairs = new ArrayList<>();
        List<ResolutionEffect> effects = new ArrayList<>();
        for (RoleConstant role : union) {
            pairs.add(reordinal(role.enumLine(), role.ordinal(), ordinal) + "\n"
                + reordinal(role.ordinalLine(), role.ordinal(), ordinal));
            if (role.ordinal() != ordinal) {
                effects.add(ResolutionEffect.describes(role.name(),
                    role.name() + " ordinal " + role.ordinal() + " -> " + ordinal));
            }
            ordinal++;
        }
        String merged = String.join("\n\n", pairs);
        int roleCount = ordinal;  // the highest ordinal plus one: the role count the merge implies

        CountConstant count = conflict.getCountConstant();
        if (count != null && !count.name().isBlank()) {
            Matcher value = COUNT_VALUE.matcher(count.declaration());
            if (value.find()) {
                String newDeclaration = count.declaration()
                    .replaceFirst("(=\\s*)\\d+(\\s*;)", "$1" + roleCount + "$2");
                effects.add(ResolutionEffect.replaces(count.name(),
                    count.name() + " " + value.group(2) + " -> " + roleCount,
                    newDeclaration, count.region()));
            } else {
                // The sibling was located but its line does not parse as `= N ;`: describe the
                // implied value rather than emit code that cannot be derived from the declaration.
                effects.add(ResolutionEffect.describes(count.name(),
                    count.name() + " must become " + roleCount + " for the merged sequence"));
            }
        }

        String explanation = "Both branches declare one numbered role sequence and the same role "
            + "name(s) carry different ordinals (" + colliding + "), so the union is renumbered "
            + "contiguously: branch 1 keeps its relative order, branch 2's roles that branch 1 does "
            + "not declare are appended, and every pair keeps staticRole index == _ORDINAL value. "
            + "The merged sequence holds " + union.size() + " role(s); the role-count constant must "
            + "be " + roleCount + ".";
        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MERGE_SAFE)
            .resolvedCode(merged)
            .explanation(explanation)
            .effects(effects)
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    /**
     * The source line with its role ordinal replaced by {@code to}, every other character kept
     * verbatim. Both halves are scoped to their own shape - {@code staticRole( N ,} for the enum,
     * {@code = N ;} for the pair - so a digit elsewhere in the line cannot be mistaken for the
     * ordinal. An unchanged ordinal returns the line untouched.
     */
    private static String reordinal(String line, int from, int to) {
        if (from == to) {
            return line;
        }
        return line.replaceFirst("(staticRole\\(\\s*)" + from + "(\\s*,)", "$1" + to + "$2")
            .replaceFirst("(=\\s*)" + from + "(\\s*;)", "$1" + to + "$2");
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Map<String, String> branch1Constants = constantsIn(conflict.getBranch1Code());
        Map<String, String> branch2Constants = constantsIn(conflict.getBranch2Code());

        Set<String> names = new LinkedHashSet<>(branch1Constants.keySet());
        names.addAll(branch2Constants.keySet());

        Map<String, String> disagreements = new LinkedHashMap<>();
        for (String name : names) {
            String from1 = branch1Constants.get(name);
            String from2 = branch2Constants.get(name);
            if (from1 != null && from2 != null && !from1.equals(from2)) {
                disagreements.put(name, "branch 1: " + from1 + " | branch 2: " + from2);
            }
        }

        FixPath.Builder primary = newFixPath(conflict)
            .description(disagreements.isEmpty()
                ? "Keep the constants added by both branches"
                : "Resolve constants defined differently on each branch")
            .options("Keep both", "Keep branch 1's values", "Keep branch 2's values")
            .recommended(disagreements.isEmpty() ? "Keep both" : null)
            .justification(disagreements.isEmpty()
                ? "Constant additions are additive and the names do not collide."
                : "These names collide with different values: " + disagreements)
            .impact(disagreements.isEmpty()
                ? "None - both constants remain available."
                : "Callers observing the wrong value may misbehave; the value change is "
                    + "observable at runtime, not just at compile time.");

        return List.of(
            primary.build(),
            newFixPath(conflict)
                .description("Rename the colliding constant on one side")
                .options("Rename branch 1's constant", "Rename branch 2's constant")
                .justification("Keeps both values available when both are genuinely needed.")
                .impact("Renaming a public constant breaks callers that reference the old name.")
                .build()
        );
    }

    /**
     * Constants declared in a hunk, mapped from name to its declaration line.
     */
    static Map<String, String> constantsIn(String code) {
        Map<String, String> constants = new LinkedHashMap<>();
        if (code == null) {
            return constants;
        }
        for (String rawLine : code.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            Matcher constant = CONSTANT_DECLARATION.matcher(line);
            if (constant.find()) {
                constants.put(constant.group(1), line);
                continue;
            }
            Matcher enumMember = ENUM_MEMBER.matcher(line);
            if (enumMember.find() && !isModifierLike(enumMember.group(1))) {
                constants.putIfAbsent(enumMember.group(1), line);
            }
        }
        return constants;
    }

    private static boolean isModifierLike(String name) {
        return switch (name) {
            case "PUBLIC", "PRIVATE", "PROTECTED", "STATIC", "FINAL", "CLASS", "INTERFACE" -> true;
            default -> false;
        };
    }

    /**
     * The first constant name declared in a hunk, if any.
     */
    static Optional<String> firstName(String code) {
        return constantsIn(code).keySet().stream().findFirst();
    }
}
