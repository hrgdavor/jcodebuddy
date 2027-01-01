// {@link com.codebuddy.merge.MovePreparation} One prepared move: what the other side changed in the moved content, and where that change belongs.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * What {@link MovePreparer} concluded about one entry of the move map: the other side's change to
 * the moved content, and the prepared destination it belongs in.
 *
 * <p>The record is data, not an answer: it travels from the preparation pass (run before a merge
 * is kicked off) to the kickoff, where a conflict caused by the move carries it and a human
 * accepts the prepared resolution on the review page. Nothing is applied silently at any step.
 *
 * @param kind              {@code member} or {@code file}, as the map entry declared
 * @param name              the member's name, or {@code null} for a file entry
 * @param from              the path the content left
 * @param to                the path it landed on
 * @param status            {@link Status#PREPARED} when the other side's change was placed, or
 *                          {@link Status#AMBIGUOUS} / {@link Status#UNRESOLVABLE} with the reason
 * @param reason            why the entry is not prepared, or {@code null} when it is
 * @param theirChangeRanges how many line changes the other side made to the moved content
 * @param destDiffersFromBase whether the moved copy already differs from the base content (the
 *                          move refactor touched it), so the change is applied onto edited text
 * @param preparedDest      the moved content with the other side's change applied - the member's
 *                          new text, or for a file entry the new path's prepared content - or
 *                          {@code null} when the other side changed nothing here
 * @param patch             a unified diff of the destination as it stands to {@code preparedDest},
 *                          for a human to review and apply; {@code null} when there is nothing to
 *                          apply
 */
public record MovePreparation(String kind, String name, String from, String to, Status status,
                              String reason, int theirChangeRanges, boolean destDiffersFromBase,
                              String preparedDest, String patch) {

    /** What preparation concluded about one map entry. */
    public enum Status {
        /** The other side's change was placed in the moved content. */
        PREPARED,
        /** The name matches more than one declaration; a human must say which member moved. */
        AMBIGUOUS,
        /** The entry could not be prepared: content missing, change not placeable, or unreadable. */
        UNRESOLVABLE
    }

    /** True when preparation placed the other side's change and the kickoff may offer it. */
    public boolean isPrepared() {
        return status == Status.PREPARED;
    }

    /** True when there is a destination edit a human has to apply or accept. */
    public boolean hasDestinationEdit() {
        return patch != null && !patch.isBlank();
    }
}