// {@link com.codebuddy.merge.ResolutionEffect} A resolution's side effect on another block of the same file.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * What a resolution's answer also touches <b>outside its own block</b>, recorded so the review sees the
 * whole blast radius of a decision and the merge tooling can carry the decision across blocks.
 *
 * <h2>Why a resolution needs to reach past its own block</h2>
 *
 * <p>Some answers are not block-local facts. A numbered role sequence merged by
 * {@link ConstantAddConflictResolver} renumbers ordinals and implies a new value for the sibling
 * {@code COUNT} constant — and {@code COUNT} lives in its own conflict block, which the per-block
 * resolution loop answers independently. Without a way to say "this answer also changes that", the
 * file is internally consistent only if a reviewer notices and fixes the second block by hand.
 *
 * <h2>The two roles an effect serves</h2>
 *
 * <ol>
 *   <li><b>Review awareness</b> — every effect is serialized onto its resolution in the report, so a
 *       reviewer sees that the constants resolution changed {@code COUNT} and which ordinals moved,
 *       without reading the diff. This role needs only {@link #target()} and {@link #description()}.</li>
 *   <li><b>Cross-block application</b> — an effect that carries {@link #newCode()} and a known
 *       {@link #targetRegion()} (stamped by the enrichment pass, which can see the file's other
 *       blocks) is additionally applied by {@link MergeFileTool} to that block alongside the
 *       resolution's own {@code resolvedCode}. The region is what makes the application targeted:
 *       a name alone is a guess, a stamped region is the block.</li>
 * </ol>
 *
 * <p>An effect is information produced with the resolution, not a second resolution: it has no kind,
 * no strategy, and never applies itself. Whether the carrying resolution is applied — and whether its
 * targeted effects travel with it — stays the decision the resolution's kind already encodes
 * (a {@link ConflictResolution.ResolutionKind#SUGGESTION} applies on a nod, an {@code AUTO} on its own).
 *
 * @param target       the name of what is touched — the sibling constant ({@code COUNT}), or the role
 *                     whose ordinal moved; never blank
 * @param description  what changed and why, in the reviewer's language: {@code "role count 68 -> 77"},
 *                     {@code "RIGHT_PONG 67 -> 76"}; never blank
 * @param newCode      the code to place in the target block when the effect is applied, or {@code null}
 *                     for a describe-only effect that review reads but no block receives
 * @param targetRegion the target block's region, stamped by enrichment when it is known; {@code null}
 *                     when the effect is describe-only or the target could not be located
 */
public record ResolutionEffect(String target,
                               String description,
                               String newCode,
                               Region targetRegion) {

    public ResolutionEffect {
        target = target == null ? "" : target;
        description = description == null ? "" : description;
    }

    /**
     * A describe-only effect: review reads what it says, no block receives code from it.
     *
     * @param target      what is touched, by name
     * @param description what changed, for the reviewer
     */
    public static ResolutionEffect describes(String target, String description) {
        return new ResolutionEffect(target, description, null, null);
    }

    /**
     * A targeted effect: the code travels with it when the target region is known and the carrying
     * resolution is applied.
     *
     * @param target       what is touched, by name
     * @param description  what changed, for the reviewer
     * @param newCode      the code to place in the target block
     * @param targetRegion the target block's region, or {@code null} when enrichment could not locate it
     */
    public static ResolutionEffect replaces(String target, String description, String newCode,
                                            Region targetRegion) {
        return new ResolutionEffect(target, description, newCode, targetRegion);
    }

    /** True when this effect carries code for its target block, as opposed to describing only. */
    public boolean carriesCode() {
        return newCode != null && !newCode.isBlank();
    }

    /** True when the target block is located, so the effect is applicable rather than describe-only. */
    public boolean isTargeted() {
        return targetRegion != null && targetRegion.isKnown();
    }
}