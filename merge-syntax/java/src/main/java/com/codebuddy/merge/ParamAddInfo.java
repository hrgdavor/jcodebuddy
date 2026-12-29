// {@link com.codebuddy.merge.ParamAddInfo} What a PARAM_ADD conflict's two sides added, for the report.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.List;

/**
 * The facts of a {@link ConflictType#PARAM_ADD} conflict that a reviewer needs beside the union
 * suggestion: which parameter each side added, and whether the base parameter list was known or
 * inferred from the lines both sides kept.
 *
 * <p>The union text itself travels in the resolution's suggestion (the module's one place an answer
 * lives); what is recorded here is the question's shape — the two additions as declared text, in
 * source order — so the review page can show "ours added this, theirs added that" without
 * re-deriving it from the fragment.
 *
 * @param baseInferred true when the block carried no base section (a default-style merge) and the
 *                     base parameter list was the lines both sides kept
 * @param oursAdded    branch 1's inserted parameters, declared text, in source order
 * @param theirsAdded  branch 2's inserted parameters, declared text, in source order
 */
public record ParamAddInfo(boolean baseInferred, List<String> oursAdded, List<String> theirsAdded) {

    public ParamAddInfo {
        oursAdded = List.copyOf(oursAdded);
        theirsAdded = List.copyOf(theirsAdded);
    }
}