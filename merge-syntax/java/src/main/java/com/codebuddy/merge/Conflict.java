// {@link com.codebuddy.merge.Conflict} Represents a detected merge conflict.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.Objects;

/**
 * Represents a detected merge conflict between code versions.
 *
 * A conflict is anchored to the file it was detected in, so that a resolution
 * can be persisted per file in the branch history store, and to the
 * {@link Region} of the base version it covers, so that an orchestrator can tell
 * whether two conflicts can be applied independently.
 */
public final class Conflict {

    private final ConflictType type;
    private final String filePath;
    private final String description;
    private final String baseCode;
    private final String branch1Code;
    private final String branch2Code;
    private final Region region;
    private final TypeContext typeContext;

    /**
     * The PARAM_ADD review facts: the enclosing method's name (as found by
     * {@link ParamAddCallSites} without a classpath), what each side added, and the call sites with
     * their merged arguments. Null and empty for every conflict type but {@link ConflictType#PARAM_ADD},
     * which is filled by the review tool's enrichment pass, not by detection.
     *
     * <p>Deliberately outside {@link #equals} and {@link #hashCode}: these are facts discovered
     * <em>about</em> a conflict by a scan that may run or not (a repository without a merge head, a
     * method that cannot be named), and two reviews of one conflict must compare equal whether the
     * scan ran or what it found.
     */
    private final String methodName;
    private final ParamAddInfo paramAddInfo;
    private final java.util.List<CallSite> callSites;

    /**
     * The lines of the file's <b>base version</b> — the whole file, not the block: the diff3 base
     * section when the merge style carried one, or mid-merge the git index's stage-1 entry (the
     * merge-base version of the file). {@code null} when no base was available, which is a fact
     * about the evidence, not a claim that nothing was there.
     *
     * <p>It is evidence a resolver can check against <b>without a compiler</b>: git and the merge
     * style's own base section both answer "did this line already exist", which is what separates
     * "both branches added a new statement" from "a deletion wearing an addition's clothes" or a
     * resurrection. {@link StatementAddConflictResolver} is the first reader.
     *
     * <p>Deliberately outside {@link #equals} and {@link #hashCode}, like the PARAM_ADD facts: two
     * reviews of one conflict must compare equal whether the probe ran or what it found.
     */
    private final java.util.List<String> baseFileLines;

    /**
     * The count-like sibling constant a merged numbered-role sequence implies a new value for, or
     * {@code null} when no such sibling was found. Filled by the enrichment pass in
     * {@link MergeFileTool} — after detection, before resolution — in the same posture as the
     * PARAM_ADD facts and the base-file evidence: detection never has to know it exists.
     *
     * <p>Deliberately outside {@link #equals} and {@link #hashCode}, like those facts: two reviews of
     * one conflict must compare equal whether the enrichment ran or what it found.
     */
    private final CountConstant countConstant;

    /**
     * The prepared move this block belongs to, or {@code null} when no move map entry covers it.
     * Filled by {@link MergeFileTool} at kickoff from {@code .jcodebuddy/merge-prep.json}, the
     * manifest {@link MovePreparer} wrote before the merge: the same posture as the base-file
     * evidence and the count constant - a fact discovered about a conflict by a pass that may or
     * may not run, and {@link DeleteVsKeepConflictResolver} reads it to offer the prepared
     * resolution instead of leaving the block to a human with no evidence.
     *
     * <p>Deliberately outside {@link #equals} and {@link #hashCode}, like those facts: two reviews
     * of one conflict must compare equal whether the preparation ran or what it found.
     */
    private final MovePreparation movePreparation;

    /**
     * The block-level summary of what the move map declared about this file's content: how many
     * members left, how many the preparation placed, and which the other side changed but
     * preparation left behind. Filled by {@link MergeFileTool} at kickoff beside the single
     * {@link #movePreparation} stamp: the block is the unit the reviewer decides on, and one entry
     * neither names the move's scope nor warns about the change that stays behind. The same
     * posture as the stamps beside it, and deliberately outside {@link #equals} and
     * {@link #hashCode}.
     */
    private final MoveBlockSummary moveBlockSummary;

    /**
     * What kind of change this conflict is, beside what it is about (plan step 4.12).
     *
     * <p>{@link ConflictType#UNKNOWN_UNSET} is not a shape: the default is {@link ConflictShape#UNKNOWN}, which
     * says the shape could not be computed — a merge-style block with no base — rather than that nobody asked.
     */
    private final ConflictShape shape;

    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, Region.unknown(),
            null);
    }

    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, null);
    }

    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            ConflictShape.UNKNOWN);
    }

    /**
     * The full constructor, carrying the {@link ConflictShape} as well.
     *
     * <p>The shape is a separate component rather than something derived here because deriving it needs the
     * comparison policy and whether the block has a base at all — facts the detection run has and a single conflict
     * does not.
     *
     * <p><b>A copy helper that dropped it would be a silent loss</b>: {@link MergeFileTool} re-stamps every
     * detected conflict with the block's file region, so a shape set during detection would be erased by the very
     * next step if {@link #withRegion} did not carry it forward.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            shape, null, null, java.util.List.of());
    }

    /**
     * The full constructor, also carrying the PARAM_ADD review facts ({@link #methodName},
     * {@link #paramAddInfo}, {@link #callSites}); every other constructor leaves them null and empty.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape,
                    String methodName, ParamAddInfo paramAddInfo, java.util.List<CallSite> callSites) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            shape, methodName, paramAddInfo, callSites, null);
    }

    /**
     * The full constructor, also carrying the base file's lines ({@link #baseFileLines}) as
     * evidence; every constructor but the one below leaves the count-constant stamp null.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape,
                    String methodName, ParamAddInfo paramAddInfo, java.util.List<CallSite> callSites,
                    java.util.List<String> baseFileLines) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            shape, methodName, paramAddInfo, callSites, baseFileLines, null);
    }

    /**
     * The full constructor, also carrying the coupled count constant ({@link #countConstant}) the
     * enrichment pass stamped; every constructor but this one leaves it null.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape,
                    String methodName, ParamAddInfo paramAddInfo, java.util.List<CallSite> callSites,
                    java.util.List<String> baseFileLines, CountConstant countConstant) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            shape, methodName, paramAddInfo, callSites, baseFileLines, countConstant, null);
    }

    /**
     * The full constructor, also carrying the prepared move ({@link #movePreparation}) the kickoff
     * stamped; every constructor but this one leaves it null.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape,
                    String methodName, ParamAddInfo paramAddInfo, java.util.List<CallSite> callSites,
                    java.util.List<String> baseFileLines, CountConstant countConstant,
                    MovePreparation movePreparation) {
        this(type, filePath, description, baseCode, branch1Code, branch2Code, region, typeContext,
            shape, methodName, paramAddInfo, callSites, baseFileLines, countConstant,
            movePreparation, null);
    }

    /**
     * The full constructor, also carrying the block-level move summary ({@link #moveBlockSummary})
     * the kickoff stamped beside the single entry; every constructor but this one leaves it null.
     */
    public Conflict(ConflictType type, String filePath, String description,
                    String baseCode, String branch1Code, String branch2Code, Region region,
                    TypeContext typeContext, ConflictShape shape,
                    String methodName, ParamAddInfo paramAddInfo, java.util.List<CallSite> callSites,
                    java.util.List<String> baseFileLines, CountConstant countConstant,
                    MovePreparation movePreparation, MoveBlockSummary moveBlockSummary) {
        this.type = Objects.requireNonNull(type, "type");
        this.filePath = filePath == null ? "<unknown>" : filePath;
        this.description = description == null ? "" : description;
        this.baseCode = baseCode == null ? "" : baseCode;
        this.branch1Code = branch1Code == null ? "" : branch1Code;
        this.branch2Code = branch2Code == null ? "" : branch2Code;
        this.region = region == null ? Region.unknown() : region;
        this.typeContext = typeContext;
        this.shape = shape == null ? ConflictShape.UNKNOWN : shape;
        this.methodName = methodName;
        this.paramAddInfo = paramAddInfo;
        this.callSites = callSites == null ? java.util.List.of() : java.util.List.copyOf(callSites);
        this.baseFileLines = baseFileLines == null ? null : java.util.List.copyOf(baseFileLines);
        this.countConstant = countConstant;
        this.movePreparation = movePreparation;
        this.moveBlockSummary = moveBlockSummary;
    }

    /**
     * Convenience constructor for a conflict with a description but unknown file.
     * The file path can be supplied later via {@link #withFilePath(String)}.
     */
    public Conflict(ConflictType type, String description, String baseCode,
                    String branch1Code, String branch2Code) {
        this(type, "<unknown>", description, baseCode, branch1Code, branch2Code);
    }

    public ConflictType getType() {
        return type;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getDescription() {
        return description;
    }

    public String getBaseCode() {
        return baseCode;
    }

    public String getBranch1Code() {
        return branch1Code;
    }

    public String getBranch2Code() {
        return branch2Code;
    }

    /**
     * The lines of the base version this conflict covers, or
     * {@link Region#unknown()} when it could not be attributed.
     */
    public Region getRegion() {
        return region;
    }

    /**
     * The context a resolver needs to resolve types, or {@code null} when the
     * conflict does not need one.
     *
     * <p>Carried on the conflict rather than passed separately so that
     * {@link ConflictResolver#resolve(Conflict)} keeps its shape: a resolver that
     * needs types simply reads the context, and one that does not never sees it.
     */
    public TypeContext getTypeContext() {
        return typeContext;
    }

    /**
     * What kind of change this conflict is; never {@code null}.
     *
     * <p>Orthogonal to {@link #getType()}: that says what the conflict is <em>about</em> — an import addition, an
     * overload clash — and this says what <em>shape</em> the change has: both sides inserted, one side changed it,
     * both changed it differently. A domain type cannot say the second, and a shape cannot say the first.
     *
     * <p>{@link ConflictShape#UNKNOWN} means it could not be computed — a block with no base to compare against —
     * or that the conflict was built by hand rather than by detection. Both are "not known", and neither is a
     * claim about the change.
     */
    public ConflictShape getShape() {
        return shape;
    }

    /** Return a copy of this conflict carrying a computed shape. */
    public Conflict withShape(ConflictShape newShape) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, newShape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict bound to a concrete file path.
     */
    public Conflict withFilePath(String newFilePath) {
        return new Conflict(type, newFilePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict bound to a region.
     *
     * <p>Carries the shape forward, which is not incidental: {@link MergeFileTool} re-stamps every detected conflict
     * with its block's file region, so a shape computed during detection would be erased here if this copy dropped
     * it — and the report would say "unknown" for every conflict in a diff3 file.
     */
    public Conflict withRegion(Region newRegion) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            newRegion, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict bound to a type context.
     */
    public Conflict withTypeContext(TypeContext newTypeContext) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, newTypeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying the PARAM_ADD review facts: the enclosing method's
     * name, what each side added, and the call sites found by {@link ParamAddCallSites}. Filled by
     * the review tool's enrichment pass after detection, so detection never has to know these exist.
     */
    public Conflict withCallSites(String newMethodName, ParamAddInfo newParamAddInfo,
                                  java.util.List<CallSite> newCallSites) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, newMethodName, newParamAddInfo, newCallSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying the base file's lines as evidence. Filled by the run
     * that probes the repository (the diff3 base or the git index's stage-1 entry), after detection,
     * so detection never has to know it exists — the same posture as {@link #withCallSites}.
     */
    public Conflict withBaseEvidence(java.util.List<String> newBaseFileLines) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, newBaseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying the coupled count constant the enrichment pass found.
     * Filled after detection, before resolution, so the resolvers never have to know how it was
     * located — the same posture as {@link #withBaseEvidence}.
     */
    public Conflict withCountConstant(CountConstant newCountConstant) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            newCountConstant, movePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying the prepared move the kickoff stamped from
     * {@code .jcodebuddy/merge-prep.json}. Filled by {@link MergeFileTool} after detection and the
     * reclassification, before resolution - the same posture as {@link #withBaseEvidence} - so the
     * resolvers never have to know how the manifest was located.
     */
    public Conflict withMovePreparation(MovePreparation newMovePreparation) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, newMovePreparation, moveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying the block-level move summary the kickoff stamped
     * beside the single entry: the tally of what the move map declared about this file's content.
     */
    public Conflict withMoveBlockSummary(MoveBlockSummary newMoveBlockSummary) {
        return new Conflict(type, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, newMoveBlockSummary);
    }

    /**
     * Return a copy of this conflict carrying a different type. Used by the run's reclassification
     * pass (see {@code MergeFileTool#reclassifyRemovals}), which retypes a block once the base
     * evidence proves a reading the detection-time type could not see: detection never holds the
     * base file, so a removal it cannot distinguish from an insertion is named the block-local
     * way and retyped here, where both readings are available.
     */
    public Conflict withType(ConflictType newType) {
        return new Conflict(newType, filePath, description, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /** Return a copy of this conflict carrying a different description. */
    public Conflict withDescription(String newDescription) {
        return new Conflict(type, filePath, newDescription, baseCode, branch1Code, branch2Code,
            region, typeContext, shape, methodName, paramAddInfo, callSites, baseFileLines,
            countConstant, movePreparation, moveBlockSummary);
    }

    /** The enclosing method's name for a PARAM_ADD conflict, or {@code null} when it could not be named. */
    public String getMethodName() {
        return methodName;
    }

    /** What each side added to the parameter list, or {@code null} for every type but PARAM_ADD. */
    public ParamAddInfo getParamAddInfo() {
        return paramAddInfo;
    }

    /** The call sites with their merged arguments; empty unless the enrichment pass found some. */
    public java.util.List<CallSite> getCallSites() {
        return callSites;
    }

    /**
     * The base file's lines, or {@code null} when no base was available (no diff3 section and no
     * stage-1 index entry). Null says the evidence was not there; it is not a claim about content.
     */
    public java.util.List<String> getBaseFileLines() {
        return baseFileLines;
    }

    /**
     * The count-like sibling constant a numbered-role merge should re-value, or {@code null} when
     * the enrichment pass found none — no count-like sibling conflict, or more than one candidate.
     * Null says the coupling was not located; it is not a claim that no count constant exists.
     */
    public CountConstant getCountConstant() {
        return countConstant;
    }

    /**
     * The prepared move this block belongs to, or {@code null} when no manifest entry covers it:
     * the preparation did not run, or its map did not name this content.
     */
    public MovePreparation getMovePreparation() {
        return movePreparation;
    }

    /**
     * The block-level summary of the move map's declaration about this file's content, or
     * {@code null} when no manifest entry covers it: the preparation did not run, or its map did
     * not name this content. Filled by {@link MergeFileTool} at kickoff beside
     * {@link #getMovePreparation()}, so the resolver and the page read the move's scope and the
     * changes preparation left behind off one fact.
     */
    public MoveBlockSummary getMoveBlockSummary() {
        return moveBlockSummary;
    }

    /**
     * True when this conflict and the other cover overlapping lines, or when
     * either region is unknown. Treating an unknown region as overlapping is the
     * conservative choice: it prevents two conflicts from being applied
     * independently when their relationship is not actually known.
     */
    public boolean conflictsWith(Conflict other) {
        if (other == null) {
            return false;
        }
        if (!region.isKnown() || !other.region.isKnown()) {
            return true;
        }
        return region.overlaps(other.region);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Conflict other)) {
            return false;
        }
        return type == other.type
            && filePath.equals(other.filePath)
            && description.equals(other.description)
            && baseCode.equals(other.baseCode)
            && branch1Code.equals(other.branch1Code)
            && branch2Code.equals(other.branch2Code)
            && region.equals(other.region);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, filePath, description, baseCode, branch1Code, branch2Code, region);
    }
    @Override
    public String toString() {
        return "Conflict{" + type + " @ " + filePath + " " + region + ": " + description + '}';
    }
}
