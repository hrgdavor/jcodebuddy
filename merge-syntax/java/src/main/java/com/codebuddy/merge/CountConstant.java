// {@link com.codebuddy.merge.CountConstant} A count-like sibling constant a merged role sequence re-values.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * The count-like constant a numbered-role merge implies a new value for — the file's {@code COUNT}
 * beside its role sequence — stamped on the role conflict so the resolver can name its target.
 *
 * <h2>Who fills it, and when</h2>
 *
 * <p>The enrichment pass in {@link MergeFileTool}, after detection and before resolution, in the same
 * posture as the PARAM_ADD review facts and the base-file evidence: detection never knows it exists.
 * A role-sequence {@link ConflictType#CONSTANT_ADD} conflict is stamped when <b>exactly one</b>
 * sibling {@code CONSTANT_ADD} conflict in the same file declares a count-like constant
 * ({@code COUNT}, {@code SIZE}, {@code NUM_*}, {@code *_COUNT}, {@code TOTAL}); with no sibling or
 * with an ambiguous one, the conflict stays unstamped and the role resolution describes the implied
 * count in its explanation instead of targeting a block.
 *
 * <h2>What each component is</h2>
 *
 * <ul>
 *   <li>{@link #name()} — the count constant's name, the {@link ResolutionEffect#target()} of the
 *       effect that re-values it;</li>
 *   <li>{@link #region()} — the sibling block's marker region, so the effect is targeted at the
 *       block rather than guessed from a name;</li>
 *   <li>{@link #declaration()} — branch 1's current declaration line: branch 1 is the backbone of
 *       the role merge (its order and style are kept), so the effect's replacement code is that
 *       line with its value replaced, and the file's own formatting survives the merge.</li>
 * </ul>
 *
 * @param name        the count constant's name, e.g. {@code COUNT}
 * @param region      the sibling block's region in the file
 * @param declaration branch 1's current declaration line of the count constant
 */
public record CountConstant(String name, Region region, String declaration) {

    public CountConstant {
        name = name == null ? "" : name;
        declaration = declaration == null ? "" : declaration;
    }
}