// {@link com.codebuddy.merge.StructuralChangeConflictResolver} Handles structural changes requiring manual review.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Handles conflicts where whole members were added or removed in ways that do
 * not compose: a method deleted on one branch and modified on the other, or two
 * branches each reworking the same member differently.
 *
 * <h2>The one shape that is provable</h2>
 * <p>Most of these have no safe automatic answer, because any choice silently discards
 * someone's work — so the resolver refuses clearly and hands the reviewer a precise
 * description of what is at stake rather than a bare {@code <<<<<<<} block. One shape
 * is different, and it is auto-applied because it discards nothing: one side changes
 * <em>only the annotations</em> above the declaration that follows the block (added,
 * removed or replaced — the declaration set is untouched either way), while the other
 * side keeps every base line and <em>inserts member declarations</em>. The two changes
 * touch different lines, so both can be kept, and the ordering is not a guess: the
 * inserted member goes first and the annotation last, directly above the declaration it
 * annotates — a branch-order union would detach the annotation and attach it to the
 * wrong member, compile, and be wrong. Observed 2026-12-24 on a real merge: one branch
 * added {@code @Override} above {@code checkMissed} while the other added
 * {@code reloadWrapupSettings} at the same point.
 *
 * <p>Auto-applied does not mean unreviewable: the answer travels as a resolution the
 * reviewer can read, edit or refuse on the page, and every other shape still refuses.
 */
public final class StructuralChangeConflictResolver extends AbstractConflictResolver {

    @Override
    public ConflictType supportedType() {
        return ConflictType.STRUCTURAL_CHANGE;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: what this resolver decides and what it objects from both rest
     * on {@link DeclarationScanner}'s view of the members — the provable shape is recognised by the
     * declaration sets each side holds, and the refusal's objection compares the same sets. The
     * level therefore describes both halves of the work, which is why the declaration is not raised
     * above this.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        // Provable shape only: annotation-only change on one side, member insertion on the other.
        // Everything else returns null and routes to the manual fallback, enriched below with a
        // structural diff summary.
        InsertionShape shape = insertionShape(conflict);
        if (shape == null) {
            return null;
        }
        return autoResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            .resolvedCode(shape.union())
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .explanation(shape.explanation())
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Set<String> onlyInBranch1 = linesOnlyIn(conflict.getBranch1Code(), conflict.getBranch2Code());
        Set<String> onlyInBranch2 = linesOnlyIn(conflict.getBranch2Code(), conflict.getBranch1Code());
        Set<String> onlyInBase = linesOnlyIn(conflict.getBaseCode(), conflict.getBranch1Code());
        InsertionShape shape = insertionShape(conflict);

        // The option sets are split by what choosing one does, so a label never offers a choice the
        // fix path does not carry: taking a side and combining both were one path's four options
        // before, which told the reviewer nothing about what "Combine both" would produce.
        FixPath.Builder takeASide = newFixPath(conflict)
            .description("Take one side's structure as-is")
            .options("Apply branch 1", "Apply branch 2")
            .justification("Branch 1 removes or rewrites " + onlyInBase.size()
                + " base line(s) and adds " + onlyInBranch1.size()
                + " line(s) not present in branch 2.")
            .impact("Discards branch 2's structural work: "
                + onlyInBranch2.size() + " line(s) unique to branch 2.")
            // The code each option applies is the side's own text — derivable, so the editor
            // prefills with it instead of asking the reviewer to copy a side out of a <pre> block.
            .optionCode("Apply branch 1", conflict.getBranch1Code())
            .optionCode("Apply branch 2", conflict.getBranch2Code());

        FixPath.Builder combine = newFixPath(conflict)
            .description("Combine both structures")
            .options("Merge member by member", "Keep the union of members")
            .optionCode("Keep the union of members",
                shape != null ? shape.union()
                    : unionOfMembers(conflict.getBranch1Code(), conflict.getBranch2Code()))
            .justification("Both branches may have added independent members that can "
                + "coexist; only the overlapping members truly conflict.")
            .impact("Requires a reviewer to confirm no member is duplicated or lost.");

        // The union is recommended only when it is actually safe to: the base is known and NEITHER
        // side removed base lines, so the deduplicated union preserves everything both sides kept
        // and discards nothing. Without a base (git's default merge style) "union" is a guess about
        // who added what — the recommendation stays silent rather than pretending (2026-12-24, real
        // merge: one side re-added an entry the other already had, and a union would have duplicated
        // it). The provable shape is the other safe case: its union discards nothing by construction.
        boolean baseKnown = conflict.getBaseCode() != null && !conflict.getBaseCode().isBlank();
        boolean neitherSideDroppedBase = baseKnown
            && linesOnlyIn(conflict.getBaseCode(), conflict.getBranch1Code()).isEmpty()
            && linesOnlyIn(conflict.getBaseCode(), conflict.getBranch2Code()).isEmpty();
        if (neitherSideDroppedBase || shape != null) {
            combine.recommended("Keep the union of members");
        }

        return List.of(takeASide.build(), combine.build(), manualFixPath(conflict));
    }

    /**
     * The code "Keep the union of members" applies: branch 1's text verbatim, followed by branch 2's
     * lines that branch 1 does not already carry (compared trimmed, so a line both sides have is not
     * emitted twice — the duplication a raw concatenation would produce on a registry-list block).
     */
    private static String unionOfMembers(String branch1Code, String branch2Code) {
        if (branch1Code == null || branch1Code.isBlank()) {
            return branch2Code == null ? "" : branch2Code;
        }
        Set<String> branch1Trims = new HashSet<>();
        for (String line : branch1Code.split("\n")) {
            branch1Trims.add(line.trim());
        }
        StringBuilder union = new StringBuilder(branch1Code);
        if (branch2Code != null) {
            for (String line : branch2Code.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !branch1Trims.contains(trimmed)) {
                    union.append('\n').append(line);
                }
            }
        }
        return union.toString();
    }

    /**
     * The provable shape: one side changes only annotations, the other inserts members, and the two
     * changes touch different lines. {@code null} for every shape that is not provable, which is
     * most of them — refusing is what keeps this resolver safe.
     */
    private static InsertionShape insertionShape(Conflict conflict) {
        String base = conflict.getBaseCode() == null ? "" : conflict.getBaseCode();
        String branch1 = conflict.getBranch1Code();
        String branch2 = conflict.getBranch2Code();
        if (isBlank(branch1) || isBlank(branch2)) {
            return null;
        }
        if (base.isBlank()) {
            // Both sides are pure insertions: exactly one may carry annotations only, and the other
            // must declare at least one member — an annotation with no member beside it inside the
            // block is not this shape.
            boolean branch1Annotations = annotationOnly(branch1);
            boolean branch2Annotations = annotationOnly(branch2);
            if (branch1Annotations == branch2Annotations) {
                return null;
            }
            String annotationSide = branch1Annotations ? branch1 : branch2;
            String memberSide = branch1Annotations ? branch2 : branch1;
            List<String> members = declaredNames(memberSide);
            if (members.isEmpty() || !DeclarationScanner.declarationsIn(annotationSide).isEmpty()) {
                return null;
            }
            return new InsertionShape(true, branch1Annotations ? 1 : 2, List.of(), List.of(),
                members, annotationLines(annotationSide), memberSide, annotationSide);
        }
        // The base is known: one side may change only annotation lines (its declaration set must be
        // the base's), and the other side must keep every base line and declare at least one member
        // the base does not.
        for (int annotationIsBranch1 = 1; annotationIsBranch1 <= 2; annotationIsBranch1++) {
            String annotationSide = annotationIsBranch1 == 1 ? branch1 : branch2;
            String memberSide = annotationIsBranch1 == 1 ? branch2 : branch1;
            if (!DeclarationScanner.declarationsIn(annotationSide)
                    .equals(DeclarationScanner.declarationsIn(base))) {
                continue;
            }
            List<String> baseLines = sideLines(base);
            List<String> annotationLines = sideLines(annotationSide);
            List<String> removed = baseLines.stream()
                .filter(line -> !annotationLines.contains(line))
                .toList();
            List<String> added = annotationLines.stream()
                .filter(line -> !baseLines.contains(line))
                .toList();
            if (removed.isEmpty() && added.isEmpty()) {
                continue;
            }
            boolean onlyAnnotations = Stream.concat(removed.stream(), added.stream())
                .allMatch(line -> line.trim().startsWith("@"));
            if (!onlyAnnotations || !linesOnlyIn(base, memberSide).isEmpty()) {
                continue;
            }
            Set<String> baseSignatures = DeclarationScanner.memberSignatures(base);
            List<String> members = DeclarationScanner.declarationsIn(memberSide).stream()
                .map(DeclarationScanner.MethodDeclaration::signature)
                .filter(signature -> !baseSignatures.contains(signature))
                .map(StructuralChangeConflictResolver::nameOf)
                .toList();
            if (members.isEmpty()) {
                continue;
            }
            return new InsertionShape(false, annotationIsBranch1, removed, added, members,
                annotationLines(annotationSide), memberSide, annotationSide);
        }
        return null;
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static boolean annotationOnly(String code) {
        List<String> lines = sideLines(code).stream().filter(line -> !line.isBlank()).toList();
        return !lines.isEmpty()
            && lines.stream().allMatch(line -> line.trim().startsWith("@"));
    }

    private static List<String> annotationLines(String code) {
        return sideLines(code).stream()
            .filter(line -> !line.isBlank() && line.trim().startsWith("@"))
            .toList();
    }

    private static List<String> sideLines(String code) {
        return code == null ? List.of() : List.of(code.split("\n"));
    }

    private static List<String> declaredNames(String code) {
        return DeclarationScanner.declarationsIn(code).stream()
            .map(DeclarationScanner.MethodDeclaration::name)
            .toList();
    }

    private static String nameOf(String signature) {
        int paren = signature.indexOf('(');
        return paren < 0 ? signature : signature.substring(0, paren);
    }

    private static String stripTrailingBlankLines(String text) {
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
            lines.remove(lines.size() - 1);
        }
        return String.join("\n", lines);
    }

    /**
     * The provable shape, as the union applies it: the member side first and the annotation side
     * last, so the annotation stays directly above the declaration that follows the block. With a
     * blank base both sides are insertions and the union is the two texts in that order; with a base
     * the annotation side's delta (removed or replaced annotation lines) is applied to the member
     * side in place, so the member insertion and the annotation change both survive.
     */
    private record InsertionShape(boolean baseBlank, int annotationIsBranch1,
                                  List<String> removedAnnotations, List<String> addedAnnotations,
                                  List<String> members, List<String> annotations,
                                  String memberSide, String annotationSide) {

        String union() {
            if (baseBlank) {
                return stripTrailingBlankLines(memberSide) + "\n\n"
                    + stripTrailingBlankLines(annotationSide);
            }
            List<String> lines = new ArrayList<>(List.of(memberSide.split("\n")));
            for (int index = 0; index < removedAnnotations.size(); index++) {
                String removed = removedAnnotations.get(index).trim();
                for (int position = 0; position < lines.size(); position++) {
                    if (lines.get(position).trim().equals(removed)) {
                        if (index < addedAnnotations.size()) {
                            lines.set(position, addedAnnotations.get(index));
                        } else {
                            lines.remove(position);
                        }
                        break;
                    }
                }
            }
            return String.join("\n", lines);
        }

        String explanation() {
            String ours = annotationIsBranch1 == 1 ? "branch 1" : "branch 2";
            String theirs = annotationIsBranch1 == 1 ? "branch 2" : "branch 1";
            StringBuilder text = new StringBuilder("Same spot, disjoint changes: ");
            if (baseBlank) {
                text.append(trimmedJoin(annotations)).append(" (").append(ours).append(") and ")
                    .append(String.join(", ", members)).append("() (").append(theirs).append(").");
            } else {
                text.append(trimmedJoin(removedAnnotations.isEmpty() ? addedAnnotations : removedAnnotations))
                    .append(" (").append(ours).append(") and ")
                    .append(String.join(", ", members)).append("() added (").append(theirs).append(").");
            }
            text.append(" Union keeps both, annotation last so it stays above its declaration.");
            return text.toString();
        }

        private static String trimmedJoin(List<String> lines) {
            return String.join(" ", lines.stream().map(String::trim).toList());
        }
    }

    private static Set<String> linesOnlyIn(String code, String other) {
        Set<String> result = new TreeSet<>();
        if (code == null) {
            return result;
        }
        Set<String> otherLines = new TreeSet<>();
        if (other != null) {
            for (String line : other.split("\n")) {
                otherLines.add(line.trim());
            }
        }
        for (String line : code.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !otherLines.contains(trimmed)) {
                result.add(trimmed);
            }
        }
        return result;
    }
}
