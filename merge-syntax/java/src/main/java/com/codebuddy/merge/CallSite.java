// {@link com.codebuddy.merge.CallSite} One call site of a changed method, with its merged arguments.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * One call site of a method whose signature a {@link ConflictType#PARAM_ADD} conflict changed, as
 * found by name without a classpath ({@link ParamAddCallSites}) and merged the same way the
 * signature is: each side's own argument additions are correct, so the union takes both.
 *
 * <p>Phase one of the ask (2026-12-28) is a <b>list</b>: the call sites are found and shown with
 * their merged arguments, not patched. The reviewer sees, beside the signature suggestion, every
 * place the changed method is called and what its arguments would become.
 *
 * @param filePath   repository-relative path of the calling file
 * @param line       the 1-based line of the call on the ours side, or {@code null} when the call
 *                   exists only on the theirs side (the line is then theirs')
 * @param oursArgs   the call's argument text on the ours side, comma-joined, or {@code null} when
 *                   the file carries no such call on that side
 * @param theirsArgs the same on the theirs side
 * @param unionArgs  the merged argument text — the common arguments with each side's additions at
 *                   their own positions, ours first where both anchor at the same one — or
 *                   {@code null} when the sides changed the call in ways that are not two additions
 *                   (a differing call is reviewed by hand, never guessed)
 * @param note       what the reviewer should know about this site — which side is missing, which
 *                   parameters still need values, that the alignment was uncertain — or {@code null}
 *                   when the site is a plain two-sided merge
 */
public record CallSite(String filePath, Integer line, String oursArgs, String theirsArgs,
                       String unionArgs, String note) {

    public CallSite {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("a call site is anchored to a file");
        }
    }
}