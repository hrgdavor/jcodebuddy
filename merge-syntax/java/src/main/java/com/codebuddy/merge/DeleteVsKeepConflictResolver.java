// {@link com.codebuddy.merge.DeleteVsKeepConflictResolver} States the removal-vs-keep collision the base evidence proves and leaves both readings to a human.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Declares a removal-vs-keep collision and leaves the choice to a human.
 *
 * <h2>The shape, and why it arrives retyped</h2>
 *
 * <p>A block whose two sides read as one empty side plus one full side is, block-locally, an
 * insertion: {@link ConflictType#ONE_SIDE_ADD} names it so, because detection - which never sees
 * the base file - cannot tell an insertion from a removal of base content. The base file can. When
 * the run that probes the repository stamps it, and the full side's content - measured by the
 * identity rule below - already exists there, the empty side did not leave the spot alone: it
 * removed base content while the other branch kept it. {@code MergeFileTool} retypes such blocks to
 * {@link ConflictType#DELETE_VS_KEEP} before resolution, and this resolver answers for them.
 *
 * <h2>The identity rule</h2>
 *
 * <p>The evidence is the insertion's <b>identity</b>: its first significant line (a member's
 * declaration, a statement's head), carried by the base file. A coincidental body line elsewhere in
 * the file is not that evidence - a new member's body routinely mirrors an existing member's, and
 * reading those mirrors as removals would rename honest insertions - while a carried identity line
 * is the removed content's own declaration, present where the empty side no longer has it.
 *
 * <h2>Why the answer is never composed</h2>
 *
 * <p>Either reading loses something a branch wrote. Taking the kept side resurrects what the
 * removing branch dropped - and a branch that removes content often <em>moves</em> it to another
 * file, in which case keeping it here duplicates the logic in two places; taking the removal
 * discards the kept side's copy. No composition proves which the branches intended, so the
 * resolution is {@code MANUAL} with both readings as fix paths, the base evidence stated in the
 * explanation, no recommended one-click, and the ported tier never offers a suggestion for this
 * type ({@link MergeConflictResolver} declines to offer one).
 *
 * <h2>When the move map prepared the block</h2>
 *
 * <p>The human-authored move map ({@code .jcodebuddy/merge-moves.json}) and the preparation pass
 * ({@link MovePreparer}, manifest {@code .jcodebuddy/merge-prep.json}) can prove the removal was a
 * move and place the other side's change at the destination. When the kickoff stamps such a
 * preparation onto the block, this resolver answers {@code REVIEW}: the prepared removal - the
 * empty side verbatim - is the offered answer, the destination edit travels with the manifest's
 * patch, and a reviewer accepts or refuses. Nothing is applied silently, and the no-suggestion
 * guarantee for the ported tiers stands: the prepared answer is this resolver's, credited and
 * explained, never a composed merge.
 *
 * <h2>Open improvement, recorded 2027-01-01 and deliberately not implemented</h2>
 *
 * <p>Removed members are likely only moved elsewhere, and usually unique enough to find. Following
 * the move would be a longer script: check the file the member moved to for changes there, and try
 * to apply changes per method, without any old state before the move to compare against. Until that
 * exists this module leaves such blocks as conflicts it does not know how to solve - {@code MANUAL},
 * with the move caution in the explanation and both readings as fix paths. The decision and its
 * reason live in the resolver's docs page.
 */
public final class DeleteVsKeepConflictResolver extends AbstractConflictResolver {

    @Override
    public ConflictType supportedType() {
        return ConflictType.DELETE_VS_KEEP;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: the claim is a reading of lines the run already holds (the
     * block's sides and the base file), with no compiler and no type resolution. Nothing is
     * resolved, which is the point: the resolution states evidence, it does not compose.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        MovePreparation preparation = conflict.getMovePreparation();
        if (preparation != null && preparation.isPrepared()) {
            return preparedResolution(conflict, preparation);
        }
        List<String> baseFileLines = conflict.getBaseFileLines();
        List<String> kept = significantLines(keptSide(conflict));
        String evidence = baseFileLines == null
            ? "no base evidence was stamped for this block, so the removal reading rests on the run "
                + "that reclassified it and cannot be restated here"
            : "the merge base already carried this content ("
                + carriedSignificantCount(baseFileLines, kept) + " of " + kept.size()
                + " significant line(s), first: " + (kept.isEmpty() ? "" : kept.get(0)) + ")";
        String preparationNote = preparation == null
            ? leftBehindNote(conflict.getMoveBlockSummary())
            : " The move map names this content, but preparation could not place the other side's "
                + "change (" + preparation.status() + ": " + preparation.reason()
                + "), so the block stays with a human.";
        ConflictResolution.Builder builder = ConflictResolution.manual(conflict)
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .explanation(evidence
                + ": one branch removed that content here while the other kept it, so the empty side "
                + "did not leave the spot alone. A branch that removes content often moves it to "
                + "another file: if the removing branch relocated these lines, keeping the kept side "
                + "here would duplicate the logic in two places. Either reading loses something a "
                + "branch wrote, so no answer is applied and none is offered: a reviewer chooses "
                + "between the removal and the kept side."
                + preparationNote)
            .alternativePaths(describeOptions(conflict));
        List<String> warnings = leftBehindWarnings(conflict.getMoveBlockSummary());
        if (!warnings.isEmpty()) {
            builder.warnings(warnings);
        }
        return builder.build();
    }

    /**
     * The one sentence a manual card owes when the move map named this content but preparation
     * placed none of it: the scope of what the map declared, in the block's own words.
     */
    private static String leftBehindNote(MoveBlockSummary summary) {
        if (summary == null || summary.unprepared().isEmpty()) {
            return "";
        }
        return " The move map named this content (" + summary.declared() + " member(s), "
            + summary.from() + " to " + summary.to() + "), but preparation placed none of it: "
            + joinNames(summary.unprepared()) + ".";
    }

    /**
     * The warnings a card owes when the other side changed content inside this block that
     * preparation left behind: accepting the removal would lose those changes unless the reviewer
     * applies them at the destination by hand. One warning per entry the other side touched.
     */
    private static List<String> leftBehindWarnings(MoveBlockSummary summary) {
        if (summary == null) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        for (MoveBlockSummary.Unprepared entry : summary.unprepared()) {
            if (entry.theirChangeRanges() <= 0) {
                continue;
            }
            warnings.add(entry.name() + ": the other side changed " + entry.theirChangeRanges()
                + " line range(s) inside it and preparation left it behind (" + entry.status()
                + (entry.reason() == null ? "" : ": " + entry.reason()) + "). Apply it at "
                + summary.to() + " by hand after accepting, or refuse.");
        }
        return warnings;
    }

    /** The entries' names, for a sentence; "a file entry" when one is unnamed. */
    private static String joinNames(List<MoveBlockSummary.Unprepared> entries) {
        List<String> names = new ArrayList<>();
        for (MoveBlockSummary.Unprepared entry : entries) {
            names.add(entry.name() == null ? "a file entry" : entry.name());
        }
        return String.join(", ", names);
    }

    /**
     * The prepared reading: the move map proved this removal was a move, and the preparation run
     * placed the other side's change at the destination. The card says the ONE thing to do (accept:
     * the kept side here duplicates what now lives at the destination) and the ONE trap (whatever
     * the other side changed inside this block that preparation left behind: apply it by hand or
     * refuse). The block-level summary carries both facts; the single entry's patch travels with
     * the manifest and the page's panel, not in this sentence. Kind {@code REVIEW}: the tool is
     * prepared to apply it and wants a nod, never a silent application.
     */
    private ConflictResolution preparedResolution(Conflict conflict, MovePreparation preparation) {
        String first = conflict.getBranch1Code();
        String second = conflict.getBranch2Code();
        boolean firstIsEmpty = first == null || first.isBlank();
        String resolved = firstIsEmpty ? (first == null ? "" : first) : (second == null ? "" : second);
        ConflictResolution.ResolutionStrategy strategy = firstIsEmpty
            ? ConflictResolution.ResolutionStrategy.PREFER_BRANCH1
            : ConflictResolution.ResolutionStrategy.PREFER_BRANCH2;
        MoveBlockSummary summary = conflict.getMoveBlockSummary();
        String destination = summary != null ? summary.to() : preparation.to();
        String scope = summary == null
            ? "the move map declared this content moved to " + destination
            : summary.declared() + " member(s) declared moved from " + summary.from() + " to "
                + destination + ", " + summary.prepared() + " prepared";
        List<MoveBlockSummary.Unprepared> changed = summary == null
            ? List.of()
            : summary.unprepared().stream().filter((entry) -> entry.theirChangeRanges() > 0).toList();
        String trap = changed.isEmpty()
            ? " The other side changed nothing inside this block that preparation left behind."
            : " The other side changed " + joinNames(changed)
                + " inside this block and preparation left it behind: apply it at " + destination
                + " by hand after accepting, or refuse.";
        ConflictResolution.Builder builder = reviewResolution(conflict, strategy)
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .resolvedCode(resolved)
            .explanation("Accept the prepared removal: the kept side here duplicates content the "
                + "move map placed at " + destination + " (" + scope + ")." + trap)
            .alternativePaths(List.of(
                newFixPath(conflict)
                    .description("Accept the prepared removal")
                    .options("Accept the prepared removal", "Keep the kept side", "Decide by hand")
                    .recommended("Accept the prepared removal")
                    .justification("The human-authored move map (" + preparation.from() + " to "
                        + preparation.to() + ") names this content as moved, the merge base proves "
                        + "the removal here, and the preparation run placed the other side's change "
                        + "at the destination. The prepared answer keeps the removal; the "
                        + "destination edit travels with the manifest's patch.")
                    .impact("Accepting writes the removal into this block; the other side's change "
                        + "must then be applied at " + preparation.to() + " from the prepared patch "
                        + "(" + MovePreparer.MANIFEST_RELATIVE_PATH + "). Refusing keeps the kept "
                        + "side here, duplicating logic the removing branch relocated.")
                    .build(),
                manualFixPath(conflict)));
        for (String warning : leftBehindWarnings(summary)) {
            builder.warning(warning);
        }
        return builder.build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        return List.of(
            newFixPath(conflict)
                .description("Choose between the removal and the kept side")
                .options("Keep the removal", "Keep the kept side", "Decide by hand")
                .recommended("Decide by hand")
                .justification("The merge base carried this content and one branch removed it here "
                    + "while the other kept it; if the removing branch moved the content to another "
                    + "file, keeping it here duplicates the logic. No composition proves either "
                    + "reading, so neither is recommended.")
                .impact("Either reading loses something a branch wrote unless the reviewer checks "
                    + "the removing branch's tree for where the content went.")
                .build(),
            manualFixPath(conflict)
        );
    }

    /**
     * True when the base file carries the inserted content's identity: its first significant line.
     * This is the evidence the reclassification pass acts on - see {@code MergeFileTool}'s
     * reclassification - and it is deliberately narrower than the one-sided resolver's any-line
     * guard, because body lines mirroring an existing member's are not proof of a removal.
     */
    static boolean identityCarried(List<String> baseFileLines, List<String> inserted) {
        List<String> significant = significantLines(inserted);
        if (significant.isEmpty()) {
            return false;
        }
        return baseSet(baseFileLines).contains(significant.get(0));
    }

    /** How many of the inserted lines' significant lines the base file carries. */
    static int carriedSignificantCount(List<String> baseFileLines, List<String> inserted) {
        Set<String> base = baseSet(baseFileLines);
        int carried = 0;
        for (String line : significantLines(inserted)) {
            if (base.contains(line)) {
                carried++;
            }
        }
        return carried;
    }

    /** The description the reclassification pass stamps: the evidence, in one sentence. */
    static String describeEvidence(List<String> baseFileLines, List<String> inserted) {
        List<String> significant = significantLines(inserted);
        return "the merge base carried this content (" + carriedSignificantCount(baseFileLines, significant)
            + " of " + significant.size() + " significant line(s), first: "
            + (significant.isEmpty() ? "" : significant.get(0))
            + "): one branch removed it here while the other kept it; if it moved elsewhere, "
            + "keeping it here would duplicate the logic";
    }

    /** The side that kept the content: the non-empty side of the block. */
    private static List<String> keptSide(Conflict conflict) {
        String first = conflict.getBranch1Code();
        String second = conflict.getBranch2Code();
        String kept = first != null && !first.isBlank() ? first : second;
        return lines(kept);
    }

    /** The lines with their indentation stripped, blanks and punctuation-only lines excluded. */
    private static List<String> significantLines(List<String> raw) {
        List<String> significant = new java.util.ArrayList<>(raw.size());
        for (String line : raw) {
            String trimmed = line == null ? "" : line.trim();
            if (!trimmed.isEmpty() && hasWordCharacter(trimmed)) {
                significant.add(trimmed);
            }
        }
        return significant;
    }

    private static Set<String> baseSet(List<String> baseFileLines) {
        Set<String> base = new HashSet<>();
        for (String line : baseFileLines) {
            base.add(line.trim());
        }
        return base;
    }

    private static boolean hasWordCharacter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_') {
                return true;
            }
        }
        return false;
    }

    private static List<String> lines(String code) {
        if (code == null || code.isBlank()) {
            return List.of();
        }
        return List.of(code.split("\n", -1));
    }
}
