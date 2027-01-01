// {@link com.codebuddy.merge.ConflictResolution} Represents a resolved merge conflict with metadata.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The outcome of attempting to resolve one conflicting hunk.
 *
 * A resolution records the three inputs it was derived from, the code it
 * produced, how it was produced, and whether it is safe to replay. The
 * {@link ResolutionKind} is what callers branch on:
 *
 * <ul>
 *   <li>{@link ResolutionKind#AUTO} - applied without asking.</li>
 *   <li>{@link ResolutionKind#REVIEW} - viable, but a human should confirm;
 *       always accompanied by {@link FixPath}s.</li>
 *   <li>{@link ResolutionKind#MANUAL} - no safe automatic answer; the fix
 *       paths describe the options.</li>
 *   <li>{@link ResolutionKind#DEFERRED} - left to a previously recorded
 *       sticky decision for the same conflict signature.</li>
 * </ul>
 *
 * <p>Beside that classification a resolution records <em>how strong its basis was</em>: the
 * {@link AnalysisLevel} it reached, and {@link #getWarnings() warnings} naming what was missing.
 * The kind says what may be done with the answer; the level says how much the answer was checked
 * against, which is what decides between two answers that disagree about one block.
 */
public final class ConflictResolution {

    /**
     * How the resolution was reached.
     */
    public enum ResolutionStrategy {
        /** Keep the changes from both branches. */
        KEEP_BOTH,
        /** Take the base version as-is. */
        PREFER_BASE,
        /** Take branch 1's version. */
        PREFER_BRANCH1,
        /** Take branch 2's version. */
        PREFER_BRANCH2,
        /** Deterministically combine compatible changes from both sides. */
        MERGE_SAFE,
        /** A human must resolve this. */
        MANUAL,
        /** The user rejected the offered resolution. */
        REJECTED,
        /** Resolved by replaying a previously recorded sticky decision. */
        STICKY_REPLAY
    }

    /**
     * The classification callers act on.
     */
    public enum ResolutionKind {
        AUTO,
        REVIEW,
        MANUAL,
        DEFERRED,
        /**
         * The resolution carries a {@link Suggestion}: an answer the tool worked out and offers, which it
         * <b>never applies on its own</b> (plan step 4.14, {@code docs/SUGGESTIONS.md}).
         *
         * <p>A separate kind rather than "a {@code REVIEW} that carries code", because the two need different
         * rules for application, for bulk actions and for reporting — and sharing a kind would force every one
         * of those to become a subtype check. The difference is not cosmetic in either direction:
         * {@code REVIEW} means "the tool is prepared to apply this and wants a nod", while this means "this is
         * yours to accept or refuse", and only one of the two survives a bulk accept.
         */
        SUGGESTION
    }

    private final String filePath;
    private final ConflictType type;
    private final String baseCode;
    private final String branch1Code;
    private final String branch2Code;
    private final String resolvedCode;
    /**
     * Who the answer is credited to ({@link #CREDIT_TOOL} by default). A resolution's credit travels
     * with it: the report prints it, the history store records it, and the review page shows it —
     * so an answer an IDE merge tool composed is never recorded as the tool's own work.
     */
    private final String resolvedBy;
    private final ResolutionStrategy resolutionStrategy;
    private final ResolutionKind kind;
    private final String explanation;
    private final List<FixPath> alternativePaths;
    private final boolean sticky;
    private final Instant resolvedAt;
    private final String conflictId;
    private final String branchName;
    private final Region region;
    private final Verification verification;

    /**
     * Advisory notes about <em>how</em> the decision was reached, as opposed to what
     * was decided.
     *
     * <p>The distinction is what makes them worth carrying separately: the explanation
     * states the decision and its justification, while a warning says something about
     * the resolver's own basis — that it ran without a type context, that a declared
     * type could not be resolved against the supplied classpath, or that it answered
     * from a built-in table rather than from evidence. A reviewer reading only the
     * explanation would see a confident sentence and no hint that the reasoning behind
     * it was weaker than usual, which is exactly the state a warning exists to expose.
     */
    private final List<String> warnings;

    /**
     * The strongest evidence this particular resolution rests on.
     *
     * <p>Distinct from {@link #warnings}, which are prose about what was <em>missing</em>: this is
     * the position on an ordered scale ({@link AnalysisLevel}) that lets two resolutions claiming one
     * block be compared. It records what was actually used, not what the resolver could have used —
     * {@link TypeChangeConflictResolver} is at {@link AnalysisLevel#PLATFORM_TYPES} without a
     * classpath and at {@link AnalysisLevel#PROJECT_TYPES} with one, and it is the weaker run whose
     * answer must not outrank an objection.
     *
     * <p>Defaults to {@link AnalysisLevel#TEXT_LOCAL}: the weakest level is the only honest default,
     * because a resolution that never says which evidence it read has not claimed any.
     */
    private final AnalysisLevel analysisLevel;

    /**
     * The whitespace policy this resolution's comparison ran under (unified plan step 4.10).
     *
     * <p>A resolution whose basis a reviewer cannot see is the failure mode {@link #getWarnings() warnings}
     * and {@link #getAnalysisLevel() the analysis level} already exist to prevent, and this is the third
     * facet of the same thing: <b>the same decision reached under a different policy is a different
     * decision</b>. "Both sides changed this line" is true under {@code DEFAULT} and false under
     * {@code IGNORE_WHITESPACES}, so a recorded decision replayed under another policy would be answering
     * a question nobody asked — which is why this is recorded rather than assumed.
     *
     * <p>Defaults to {@link ComparisonPolicy#TRIM_WHITESPACES}, the policy the module's detection used
     * before the policy became a choice, so a resolution built by a caller that does not set it behaves
     * exactly as it did.
     */
    private final ComparisonPolicy whitespacePolicy;

    /**
     * The part of the conflicting region <b>this answer's own evidence accounts for</b> (unified plan step
     * 4.19, DEC-046 clause 4).
     *
     * <p>This is the fact hierarchical resolution turns on, and it is not the same as "the region the
     * resolver was asked about". A claim may <em>settle</em> a region — so that no lower tier is asked
     * about it and the conflict leaves the working set — only where its own evidence explains every line
     * of it. Three kinds of evidence do that, and a resolver that has one of them says so here:
     *
     * <ul>
     *   <li><b>it recognised the declarations forming the span</b>, so it knows what is in it line by
     *       line — {@link MemberAddConflictResolver} over the members it parsed;</li>
     *   <li><b>its applied text keeps every line of both sides</b> in that span — checked independently
     *       ({@link Reliability}), so a resolver need not declare this case at all;</li>
     *   <li><b>the span is its own domain and it is authoritative there</b> — the import block, for
     *       {@link ImportConflictResolver}.</li>
     * </ul>
     *
     * <p><b>Defaults to {@link Region#unknown()}, which explains nothing.</b> The default is the safe
     * direction and it is load-bearing: a resolver that said nothing would otherwise appear to explain its
     * whole region, and every claim would settle every conflict it was asked about. A resolver that
     * genuinely reads its whole region says so; one that reads a line of text says nothing, is still a
     * claim, and is still arbitrated by evidence strength as before.
     */
    private final Region explainedSpan;

    /**
     * The suggestions this resolution carries, <b>in the order they were produced</b>; empty when it carries none.
     *
     * <p><b>A field of its own, and that is the structural guarantee rather than a style choice.</b> The
     * property that makes the proposer seam safe is that the code attaching a proposal cannot reach the
     * resolution — and it must hold for every producer, not for one implementation. A
     * {@link Suggestion} cannot write {@link #resolvedCode} or {@link #kind}: there is no method on it that
     * does, and this class exposes no setter. A suggestion is information; applying it is a decision somebody
     * else makes, and the only way it becomes an application is a resolution built elsewhere
     * ({@link Builder#suggestion(Suggestion)} on a resolution that is already {@link ResolutionKind#AUTO}).
     *
     * <h2>Why a list, when the channel started with one</h2>
     *
     * <p>There is more than one producer of an offered answer — a resolver that computed one, the ported pass,
     * and a model behind the proposer seam — and with a single slot the second producer's answer had nowhere to
     * go except the fix paths, which are objections rather than answers. The list is the expansion plan step 4.17
     * names, and it is deliberately <b>ordered</b>: {@link #getSuggestion()} is the first, so every consumer that
     * predates the list (the report's `suggestion` key, the page's acceptance path, the verifier) keeps working
     * unchanged, while a consumer that wants all of them asks for all of them.
     */
    private final List<Suggestion> suggestions;

    /**
     * The side effects this resolution has on <b>other</b> blocks of the same file, in the order they
     * were produced; empty when it has none.
     *
     * <p>A resolution answers for its own block; an effect records what the answer also touches
     * elsewhere — a constant whose value the merge implies ({@code COUNT} after a renumbered role
     * sequence), an ordinal that moved. See {@link ResolutionEffect} for the two roles this serves:
     * serialized onto the report so review sees the whole blast radius of a decision, and applied by
     * {@link MergeFileTool} to its target block when the effect carries code and a known region.
     */
    private final List<ResolutionEffect> effects;

    private ConflictResolution(Builder builder) {
        this.filePath = builder.filePath == null ? "<unknown>" : builder.filePath;
        this.type = Objects.requireNonNull(builder.type, "type");
        this.baseCode = nullToEmpty(builder.baseCode);
        this.branch1Code = nullToEmpty(builder.branch1Code);
        this.branch2Code = nullToEmpty(builder.branch2Code);
        this.resolvedCode = nullToEmpty(builder.resolvedCode);
        this.resolvedBy = builder.resolvedBy == null || builder.resolvedBy.isBlank()
            ? CREDIT_TOOL
            : builder.resolvedBy;
        this.resolutionStrategy = Objects.requireNonNull(builder.resolutionStrategy, "resolutionStrategy");
        this.kind = builder.kind == null
            ? defaultKind(builder.resolutionStrategy)
            : builder.kind;
        this.explanation = nullToEmpty(builder.explanation);
        this.alternativePaths = Collections.unmodifiableList(new ArrayList<>(builder.alternativePaths));
        this.sticky = builder.sticky;
        this.resolvedAt = builder.resolvedAt == null ? Instant.now() : builder.resolvedAt;
        this.conflictId = builder.conflictId == null || builder.conflictId.isBlank()
            ? UUID.randomUUID().toString()
            : builder.conflictId;
        this.branchName = builder.branchName == null ? "unknown" : builder.branchName;
        this.region = builder.region == null ? Region.unknown() : builder.region;
        this.verification = builder.verification == null ? Verification.NOT_RUN : builder.verification;
        this.warnings = Collections.unmodifiableList(new ArrayList<>(builder.warnings));
        this.analysisLevel = builder.analysisLevel == null
            ? AnalysisLevel.TEXT_LOCAL
            : builder.analysisLevel;
        this.whitespacePolicy = builder.whitespacePolicy == null
            ? ComparisonPolicy.TRIM_WHITESPACES
            : builder.whitespacePolicy;
        this.explainedSpan = builder.explainedSpan == null
            ? Region.unknown()
            : builder.explainedSpan;
        this.suggestions = List.copyOf(builder.suggestions);
        this.effects = List.copyOf(builder.effects);
    }

    /**
     * The <b>primary</b> suggestion this resolution carries, or {@code null}: the first one produced.
     *
     * <p>Read-only by construction: see the field's own note on why the channel cannot reach the resolution's
     * code or kind.
     *
     * <p>It is a view of {@link #getSuggestions()}'s first element rather than a field of its own, so the two can
     * never disagree — a consumer that predates the list and a consumer that reads all of them see the same answer
     * first.
     */
    public Suggestion getSuggestion() {
        return suggestions.isEmpty() ? null : suggestions.get(0);
    }

    /** Every suggestion this resolution carries, in the order the producers offered them; empty when none. */
    public List<Suggestion> getSuggestions() {
        return suggestions;
    }

    /** True when this resolution offers at least one answer rather than deciding one. */
    public boolean hasSuggestion() {
        return !suggestions.isEmpty();
    }

    /** True when more than one producer offered an answer for this conflict, which the report shows side by side. */
    public boolean hasSeveralSuggestions() {
        return suggestions.size() > 1;
    }

    /** Every effect this resolution has on other blocks of its file, in production order; empty when none. */
    public List<ResolutionEffect> getEffects() {
        return effects;
    }

    /**
     * The part of the conflicting region this answer's own evidence accounts for; never {@code null}.
     *
     * <p>See the field's own note: the default is {@link Region#unknown()}, which explains nothing and
     * therefore settles nothing, and a resolver that genuinely read its whole region says so through
     * {@link Builder#explainedSpan(Region)}.
     */
    public Region getExplainedSpan() {
        return explainedSpan;
    }

    /**
     * The strongest evidence behind this resolution; never {@code null}.
     *
     * <p>See the field's own note: this is the comparable half of {@link #getWarnings()}, and it is
     * what decides which claim survives when several conflicts claim one block.
     */
    public AnalysisLevel getAnalysisLevel() {
        return analysisLevel;
    }

    /**
     * The whitespace policy this resolution's comparison ran under; never {@code null}.
     *
     * <p>See the field's own note: the same decision under a different policy is a different decision.
     */
    public ComparisonPolicy getWhitespacePolicy() {
        return whitespacePolicy;
    }

    /**
     * True when this resolution rests on strictly stronger evidence than {@code other}.
     *
     * <p>Null is never stronger: an absent resolution cannot outrank a present one.
     */
    public boolean hasStrongerAnalysisThan(ConflictResolution other) {
        return other != null && analysisLevel.isStrongerThan(other.analysisLevel);
    }

    /**
     * Advisory notes about how this decision was reached; empty when there are none.
     *
     * <p>Not part of the explanation: these describe the resolver's basis, not the
     * decision — see the class's own note on why the two are kept apart.
     */
    public List<String> getWarnings() {
        return warnings;
    }

    /** Whether this resolution was reached with a caveat worth showing a reviewer. */
    public boolean hasWarnings() {
        return !warnings.isEmpty();
    }

    /**
     * What a {@link ResolutionVerifier} concluded about this resolution.
     */
    public enum Verification {
        /** No verifier was configured. */
        NOT_RUN,
        /** The resolved code verified cleanly. */
        PASSED,
        /** Verification failed and the resolution was downgraded to review. */
        FAILED,
        /** A verifier was configured but could not run for this input. */
        SKIPPED
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * A builder pre-filled with the contents of an existing resolution.
     */
    public static Builder copyOf(ConflictResolution source) {
        return new Builder(source);
    }

    /**
     * A resolution that can be applied without asking.
     */
    public static Builder auto(Conflict conflict, ResolutionStrategy strategy) {
        return builder()
            .filePath(conflict.getFilePath())
            .type(conflict.getType())
            .baseCode(conflict.getBaseCode())
            .branch1Code(conflict.getBranch1Code())
            .branch2Code(conflict.getBranch2Code())
            .region(conflict.getRegion())
            .resolutionStrategy(strategy)
            .kind(ResolutionKind.AUTO);
    }

    /**
     * A resolution that needs a human decision, described by fix paths.
     */
    public static Builder manual(Conflict conflict) {
        return builder()
            .filePath(conflict.getFilePath())
            .type(conflict.getType())
            .baseCode(conflict.getBaseCode())
            .branch1Code(conflict.getBranch1Code())
            .branch2Code(conflict.getBranch2Code())
            .region(conflict.getRegion())
            .resolutionStrategy(ResolutionStrategy.MANUAL)
            .kind(ResolutionKind.MANUAL)
            .resolvedCode(MANUAL_MARKER);
    }

    /**
     * Placeholder emitted when no automatic resolution is possible.
     */
    public static final String MANUAL_MARKER = "<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>";

    /** Credit: the module's own resolver decided the answer. The default, and never printed. */
    public static final String CREDIT_TOOL = "tool";
    /**
     * Credit: an IDE merge tool (IntelliJ and peers) solves this shape when the line merge cannot.
     * Set by the resolvers whose shape is the IDE merge's, so the record says where the answer
     * came from instead of letting the tool claim work it did not do.
     */
    public static final String CREDIT_IDE_MERGE = "ide-merge";
    /** Credit: a reviewer accepted the answer on the review page. */
    public static final String CREDIT_REVIEWER = "reviewer";

    private static ResolutionKind defaultKind(ResolutionStrategy strategy) {
        return switch (strategy) {
            case MANUAL, REJECTED -> ResolutionKind.MANUAL;
            case STICKY_REPLAY -> ResolutionKind.DEFERRED;
            case KEEP_BOTH, PREFER_BASE, MERGE_SAFE, PREFER_BRANCH1, PREFER_BRANCH2 -> ResolutionKind.AUTO;
        };
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public String getFilePath() {
        return filePath;
    }

    public ConflictType getType() {
        return type;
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

    public String getResolvedCode() {
        return resolvedCode;
    }

    /** Who the answer is credited to: {@link #CREDIT_TOOL}, {@link #CREDIT_IDE_MERGE} or {@link #CREDIT_REVIEWER}. */
    public String getResolvedBy() {
        return resolvedBy;
    }

    public ResolutionStrategy getResolutionStrategy() {
        return resolutionStrategy;
    }

    public ResolutionKind getKind() {
        return kind;
    }

    /**
     * A human-readable statement of what was done and why.
     */
    public String getExplanation() {
        return explanation;
    }

    public List<FixPath> getAlternativePaths() {
        return alternativePaths;
    }

    public boolean isSticky() {
        return sticky;
    }

    /**
     * True when this resolution may be recorded and replayed automatically the
     * next time the same conflict signature appears in this branch.
     *
     * <p>{@code MANUAL} is excluded because a one-off hand resolution is not a
     * policy. {@code DEFERRED} is included so that a decision which has already
     * been replayed once stays recorded for the update after that; without it a
     * remembered choice would be forgotten on first reuse.
     */
    public boolean isReplayable() {
        if (!sticky) {
            return false;
        }
        return kind == ResolutionKind.AUTO
            || kind == ResolutionKind.REVIEW
            || kind == ResolutionKind.DEFERRED;
    }

    /**
     * True when this resolution is an answer offered rather than a decision taken.
     *
     * <p>A suggestion is not among the replayable kinds whatever its sticky flag: recording it in the branch
     * history would replay it as though a person had chosen it, which is the one thing the channel must not do.
     * What gets recorded is the person's decision, and that arrives as a different resolution.
     */
    public boolean isSuggestion() {
        return kind == ResolutionKind.SUGGESTION;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public String getConflictId() {
        return conflictId;
    }

    public String getBranchName() {
        return branchName;
    }

    /**
     * The lines of the base version this resolution covers.
     */
    public Region getRegion() {
        return region;
    }

    /**
     * What verification concluded about this resolution.
     */
    public Verification getVerification() {
        return verification;
    }

    /**
     * True when an automatic resolution was independently verified. Only such a
     * resolution may be applied without any further check.
     */
    public boolean isVerifiedAuto() {
        return kind == ResolutionKind.AUTO && verification == Verification.PASSED;
    }

    /**
     * True when the resolver could not decide and a human must act.
     */
    public boolean requiresHumanDecision() {
        return kind == ResolutionKind.MANUAL;
    }

    /**
     * Return a copy of this resolution bound to a different file path.
     */
    public ConflictResolution withFilePath(String newFilePath) {
        return new Builder(this).filePath(newFilePath).build();
    }

    /**
     * Return a copy of this resolution bound to a region.
     */
    /**
     * Return a copy of this resolution carrying the comparison policy the run was made under.
     *
     * <p>Stamped at the boundary rather than set by each resolver, because the policy is a property of the RUN: the
     * same resolver called by a different caller compares strictly, so the answer itself does not know it. The report
     * needs it because an answer reached under a lenient policy is a different answer from the strict one, and the
     * policy is what says which a reviewer is reading (plan step 4.10).
     */
    public ConflictResolution withWhitespacePolicy(ComparisonPolicy newPolicy) {
        return copyOf(this).whitespacePolicy(newPolicy).build();
    }

    public ConflictResolution withRegion(Region newRegion) {
        return new Builder(this).region(newRegion).build();
    }
    @Override
    public String toString() {
        return "ConflictResolution{" + type + " @ " + filePath
            + ", strategy=" + resolutionStrategy
            + ", kind=" + kind
            + ", analysis=" + analysisLevel
            + ", sticky=" + sticky
            + '}';
    }

    /**
     * Builder for {@link ConflictResolution}.
     */
    public static final class Builder {
        private String filePath;
        private ConflictType type;
        private String baseCode = "";
        private String branch1Code = "";
        private String branch2Code = "";
        private String resolvedCode = "";
        private String resolvedBy;
        private ResolutionStrategy resolutionStrategy = ResolutionStrategy.MANUAL;
        private ResolutionKind kind;
        private String explanation = "";
        private final List<FixPath> alternativePaths = new ArrayList<>();
        private boolean sticky;
        private Instant resolvedAt;
        private String conflictId;
        private String branchName;
        private Region region;
        private Verification verification;
        private AnalysisLevel analysisLevel;
        private ComparisonPolicy whitespacePolicy;
        private Region explainedSpan;
        private final List<Suggestion> suggestions = new java.util.ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final List<ResolutionEffect> effects = new ArrayList<>();

        Builder() {
        }

        /**
         * Copy constructor used by {@link ConflictResolution#withFilePath(String)}
         * and by callers that need to derive a variant of an existing resolution.
         */
        public Builder(ConflictResolution source) {
            this.filePath = source.filePath;
            this.type = source.type;
            this.baseCode = source.baseCode;
            this.branch1Code = source.branch1Code;
            this.branch2Code = source.branch2Code;
            this.resolvedCode = source.resolvedCode;
            this.resolvedBy = source.resolvedBy;
            this.resolutionStrategy = source.resolutionStrategy;
            this.kind = source.kind;
            this.explanation = source.explanation;
            this.alternativePaths.addAll(source.alternativePaths);
            this.sticky = source.sticky;
            this.resolvedAt = source.resolvedAt;
            this.conflictId = source.conflictId;
            this.branchName = source.branchName;
            this.region = source.region;
            this.verification = source.verification;
            this.analysisLevel = source.analysisLevel;
            this.whitespacePolicy = source.whitespacePolicy;
            this.explainedSpan = source.explainedSpan;
            this.suggestions.clear();
            this.suggestions.addAll(source.suggestions);
            this.warnings.addAll(source.warnings);
            this.effects.addAll(source.effects);
        }

        public Builder filePath(String filePath) {
            this.filePath = filePath;
            return this;
        }

        public Builder type(ConflictType type) {
            this.type = type;
            return this;
        }

        public Builder baseCode(String baseCode) {
            this.baseCode = baseCode;
            return this;
        }

        public Builder branch1Code(String branch1Code) {
            this.branch1Code = branch1Code;
            return this;
        }

        public Builder branch2Code(String branch2Code) {
            this.branch2Code = branch2Code;
            return this;
        }

        public Builder resolvedCode(String resolvedCode) {
            this.resolvedCode = resolvedCode;
            return this;
        }

        public Builder resolvedBy(String resolvedBy) {
            this.resolvedBy = resolvedBy;
            return this;
        }

        public Builder resolutionStrategy(ResolutionStrategy resolutionStrategy) {
            this.resolutionStrategy = resolutionStrategy;
            return this;
        }

        public Builder kind(ResolutionKind kind) {
            this.kind = kind;
            return this;
        }

        public Builder explanation(String explanation) {
            this.explanation = explanation;
            return this;
        }

        public Builder alternativePaths(List<FixPath> alternativePaths) {
            this.alternativePaths.clear();
            if (alternativePaths != null) {
                this.alternativePaths.addAll(alternativePaths);
            }
            return this;
        }

        public Builder addAlternativePath(FixPath fixPath) {
            if (fixPath != null) {
                this.alternativePaths.add(fixPath);
            }
            return this;
        }

        public Builder addAlternativePaths(List<FixPath> fixPaths) {
            if (fixPaths != null) {
                for (FixPath fixPath : fixPaths) {
                    if (fixPath != null) {
                        this.alternativePaths.add(fixPath);
                    }
                }
            }
            return this;
        }

        public Builder sticky(boolean sticky) {
            this.sticky = sticky;
            return this;
        }

        public Builder resolvedAt(Instant resolvedAt) {
            this.resolvedAt = resolvedAt;
            return this;
        }

        public Builder conflictId(String conflictId) {
            this.conflictId = conflictId;
            return this;
        }

        public Builder branchName(String branchName) {
            this.branchName = branchName;
            return this;
        }

        public Builder region(Region region) {
            this.region = region;
            return this;
        }

        public Builder verification(Verification verification) {
            this.verification = verification;
            return this;
        }

        /**
         * Record the strongest evidence this resolution actually rests on.
         *
         * <p>A resolver normally leaves this unset and inherits
         * {@link ConflictResolver#maxAnalysisLevel()} — the strongest evidence it can bring to bear
         * for the one type it owns — and <em>lowers</em> it on the paths where it had to answer from
         * less, which is the honest direction: a resolution may never claim more than its resolver
         * can reach.
         */
        public Builder analysisLevel(AnalysisLevel analysisLevel) {
            this.analysisLevel = analysisLevel;
            return this;
        }

        /**
         * Record the whitespace policy this resolution's comparison ran under.
         *
         * <p>A resolver that does not set it inherits {@link ComparisonPolicy#TRIM_WHITESPACES}, which is
         * what this module used before the policy was a choice — so this is a widening with no behaviour
         * change for a caller that never asks.
         */
        public Builder whitespacePolicy(ComparisonPolicy whitespacePolicy) {
            this.whitespacePolicy = whitespacePolicy;
            return this;
        }

        /**
         * Declare the part of the conflicting region this answer's own evidence accounts for.
         *
         * <p>Set this only where the answer <em>is</em> the region's content — the declarations the
         * resolver parsed, or the block it is authoritative over — because a claim that explains its
         * region settles it: no lower tier is asked about those lines and the conflict leaves the working
         * set ({@link Reliability}, DEC-046 clause 4). Leave it unset when the answer is a reading of the
         * sides rather than knowledge of what is in them, which is the honest position for every
         * text-level resolver, and which keeps it in the arbitration as before.
         */
        public Builder explainedSpan(Region explainedSpan) {
            this.explainedSpan = explainedSpan;
            return this;
        }

        /**
         * Attach a suggestion: an answer the tool worked out and offers rather than applies.
         *
         * <p>Attaching it does <b>not</b> make it applied, and no call here does. On a
         * {@link ResolutionKind#SUGGESTION} resolution the tool keeps the markers and shows it; on an
         * {@link ResolutionKind#AUTO} resolution it means the suggestion has already been through the
         * acceptance path and its code is the decision — which is why that combination is reported as an
         * applied suggestion rather than as an ordinary automatic result. The two are different states of the
         * same value, and the caller that builds the second one is the one carrying a person's decision,
         * never this channel.
         */
        public Builder suggestion(Suggestion suggestion) {
            this.suggestions.clear();
            if (suggestion != null) {
                this.suggestions.add(suggestion);
            }
            return this;
        }

        /**
         * Attach <b>another</b> suggestion, keeping the ones already there: an answer from a second producer.
         *
         * <p>Order is meaning: {@link ConflictResolution#getSuggestion()} is the first one attached, so a producer
         * that wants to be the primary attaches first, and one that offers an alternative to an existing answer
         * attaches after it. The list is a list rather than a replacement because two producers answering the same
         * conflict is the case plan step 4.17 exists for — a resolver's composed answer and a model's proposal are
         * both answers, and with one slot the second had nowhere to go but the fix paths, which are objections
         * rather than answers.
         */
        public Builder addSuggestion(Suggestion suggestion) {
            if (suggestion != null) {
                this.suggestions.add(suggestion);
            }
            return this;
        }

        /** Attach several at once, in the order given. The first becomes the primary. */
        public Builder suggestions(List<Suggestion> suggestions) {
            this.suggestions.clear();
            if (suggestions != null) {
                this.suggestions.addAll(suggestions);
            }
            return this;
        }

        /**
         * Add an advisory note about how the decision was reached.
         *
         * <p>Additive rather than a setter: a resolution can carry more than one
         * caveat (a degraded comparison <em>and</em> an unresolvable type, for
         * instance), and a setter would silently drop the first.
         */
        public Builder warning(String warning) {
            if (warning != null && !warning.isBlank()) {
                this.warnings.add(warning);
            }
            return this;
        }

        public Builder warnings(List<String> warnings) {
            if (warnings != null) {
                warnings.stream().filter(w -> w != null && !w.isBlank()).forEach(this.warnings::add);
            }
            return this;
        }

        /** Attach one effect on other blocks of the file, keeping the ones already there. */
        public Builder addEffect(ResolutionEffect effect) {
            if (effect != null) {
                this.effects.add(effect);
            }
            return this;
        }

        /** Replace the whole effect list, in the order given; nulls are dropped. */
        public Builder effects(List<ResolutionEffect> effects) {
            this.effects.clear();
            if (effects != null) {
                effects.stream().filter(Objects::nonNull).forEach(this.effects::add);
            }
            return this;
        }

        public ConflictResolution build() {
            return new ConflictResolution(this);
        }
    }
}
