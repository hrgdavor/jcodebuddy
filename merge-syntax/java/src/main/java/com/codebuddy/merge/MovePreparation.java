// {@link com.codebuddy.merge.MovePreparation} One prepared move: what the other side changed in the moved content, and where that change belongs.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.List;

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
 * @param destLine          where the member window starts in the destination file, 0-based, or
 *                          {@code null} when unknown (an entry preparation never placed)
 * @param destLines         how many lines the member window carries in the destination file, or
 *                          {@code null} with {@link #destLine}
 * @param srcLine           where the member window starts in the other side's copy of the old
 *                          home, or {@code null} when the other side does not carry it (it
 *                          removed the member) or when unknown
 * @param srcLines          how many lines the member window carries in the other side's copy, or
 *                          {@code null} with {@link #srcLine}
 * @param baseMember        the member's text as the merge base carries it, or {@code null} when
 *                          unknown (an entry preparation never placed, or a file entry with no
 *                          window): the review page's diffs read the other side's change against
 *                          it, so the change is shown inside the member and not as a file's noise
 * @param signature         the move map entry's parameter list that disambiguated the member, or
 *                          {@code null} when the entry declared none (or is a file entry): the
 *                          apply pass re-locates the member with it, so the write lands on the
 *                          declaration the preparation read and not on another overload
 * @param candidates        the declarations an AMBIGUOUS name matched, each carrying the base's
 *                          copy and the other side's copy of THAT declaration, or {@code null} for
 *                          every other entry: the incoming change is still readable per candidate,
 *                          so the reviewer sees what the other side did even when the name could
 *                          not be resolved to one member
 * @param theirsHistory     the commits on the other side, between the merge base and their branch,
 *                          that changed this member (or, for an ambiguous name, any declaration
 *                          the name matches), newest first: each carries the commit, its subject,
 *                          and the per-window line changes it made, so a change arrived in several
 *                          steps reads as several steps and not as one opaque delta. {@code null}
 *                          or empty when no commit on their side touched it - which is itself the
 *                          answer to "did they change it?"
 */
public record MovePreparation(String kind, String name, String from, String to, Status status,
                               String reason, int theirChangeRanges, boolean destDiffersFromBase,
                               String preparedDest, String patch,
                               Integer destLine, Integer destLines,
                               Integer srcLine, Integer srcLines,
                               String baseMember, String signature, List<Candidate> candidates,
                               List<TheirsCommit> theirsHistory) {

    /** One declaration an ambiguous name matched: its display form, the three readings of it -
     *  the base's, the other side's, and our side's at the destination - and what each side
     *  changed inside it (measured, never assumed). The destination copy and its window are what
     *  the reviewer compares against: the move's product, and the place a ported change lands. */
    public record Candidate(String display, String baseMember, String theirsMember,
                            int theirChangeRanges, String destMember, int destChangeRanges,
                            Integer destLine, Integer destLines) {
    }

    /** One commit on the other side that changed the member, newest first. */
    public record TheirsCommit(String commit, String subject, String when,
                               List<MemberChange> changes) {
    }

    /** One commit's change inside one window: the member, or one candidate declaration. */
    public record MemberChange(String display, int added, int removed, List<LineOp> ops) {
    }

    /** One diff line of a commit's window change: same, del (on {@code a}) or add (on {@code b}). */
    public record LineOp(String t, Integer a, Integer b, String text) {
    }

    /** The shape before the candidates existed: the name resolved to one member, or stayed ambiguous. */
    public MovePreparation(String kind, String name, String from, String to, Status status,
                           String reason, int theirChangeRanges, boolean destDiffersFromBase,
                           String preparedDest, String patch,
                            Integer destLine, Integer destLines,
                            Integer srcLine, Integer srcLines,
                            String baseMember, String signature) {
        this(kind, name, from, to, status, reason, theirChangeRanges, destDiffersFromBase,
            preparedDest, patch, destLine, destLines, srcLine, srcLines, baseMember, signature,
            null, null);
    }

    /** The shape before the signature existed: the member was named uniquely, or stays ambiguous. */
    public MovePreparation(String kind, String name, String from, String to, Status status,
                           String reason, int theirChangeRanges, boolean destDiffersFromBase,
                           String preparedDest, String patch,
                           Integer destLine, Integer destLines,
                           Integer srcLine, Integer srcLines,
                           String baseMember) {
        this(kind, name, from, to, status, reason, theirChangeRanges, destDiffersFromBase,
            preparedDest, patch, destLine, destLines, srcLine, srcLines, baseMember, null);
    }

    /** The shape every caller before the panes used: no window facts, they stay unknown. */
    public MovePreparation(String kind, String name, String from, String to, Status status,
                           String reason, int theirChangeRanges, boolean destDiffersFromBase,
                           String preparedDest, String patch) {
        this(kind, name, from, to, status, reason, theirChangeRanges, destDiffersFromBase,
            preparedDest, patch, null, null, null, null);
    }

    /** The shape before the base member rode along: it stays null. */
    public MovePreparation(String kind, String name, String from, String to, Status status,
                           String reason, int theirChangeRanges, boolean destDiffersFromBase,
                           String preparedDest, String patch,
                           Integer destLine, Integer destLines,
                           Integer srcLine, Integer srcLines) {
        this(kind, name, from, to, status, reason, theirChangeRanges, destDiffersFromBase,
            preparedDest, patch, destLine, destLines, srcLine, srcLines, null);
    }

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
