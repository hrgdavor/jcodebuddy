// {@link com.codebuddy.merge.MoveBlockSummary} The block-level tally of what the move map declared about one file's content.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.List;

/**
 * What the move map declared about one file's content, seen from one conflict block: how many
 * members the map declared left this file, how many the preparation run placed, how many of those
 * carry a patch to apply at the destination, and - the trap a per-entry view hides - the entries
 * the preparation could not place, with the changes the other side made inside them.
 *
 * <p>The block is the unit the reviewer decides on: one removal-vs-keep block can cover dozens of
 * moved members at once, and a card that names a single entry neither says what moved at this
 * scope nor warns about the change that stays behind. The kickoff computes this from the manifest
 * {@link MovePreparer} wrote, beside the single {@link MovePreparation} stamp, and it travels with
 * the conflict so the resolver and the page read the same facts. Data, not an answer.</p>
 *
 * @param from       the path the content left, as the map entries declare
 * @param to         the path it landed on
 * @param declared   how many map entries name this path as their source
 * @param prepared   how many of those the preparation run placed (status {@code PREPARED})
 * @param withPatch  how many of the prepared carry a patch to apply at the destination
 * @param unprepared the entries the preparation could not place, in map order, with their reason
 *                   and the line ranges the other side changed inside them
 */
public record MoveBlockSummary(String from, String to, int declared, int prepared, int withPatch,
                               List<Unprepared> unprepared) {

    /**
     * One map entry the preparation could not place, and why.
     *
     * @param name             the member's name, or {@code null} for a file entry
     * @param status           {@code AMBIGUOUS} or {@code UNRESOLVABLE}, as {@link MovePreparation}
     * @param reason           the preparer's reason, or {@code null}
     * @param theirChangeRanges how many line changes the other side made inside this entry
     */
    public record Unprepared(String name, String status, String reason, int theirChangeRanges) {
    }

    /** True when the other side changed content inside this file that preparation left behind. */
    public boolean leavesChangesBehind() {
        return unprepared.stream().anyMatch(entry -> entry.theirChangeRanges() > 0);
    }
}
