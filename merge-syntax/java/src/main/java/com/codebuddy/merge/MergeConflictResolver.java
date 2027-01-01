// {@link com.codebuddy.merge.MergeConflictResolver} Orchestrates detection and resolution of merge conflicts.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.merge.MergeResolve;
import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Orchestrates conflict detection and resolution for a merge.
 *
 * <p>For each detected conflict the orchestrator:
 * <ol>
 *   <li>replays a recorded sticky decision when one matches the conflict
 *       signature (this is what makes repeated base-branch updates cheap);</li>
 *   <li>otherwise asks the {@linkplain ConflictResolvers registry} for the
 *       resolver that owns the conflict type and runs it;</li>
 *   <li>otherwise records the conflict as requiring a human, with fix paths.</li>
 * </ol>
 *
 * <p>Resolvers are looked up in one place, so adding a resolver never requires
 * touching this class.
 */
public class MergeConflictResolver {

    private final String branchName;
    private final Path historyPath;
    private final List<ConflictResolver> resolvers;
    private final Map<ConflictType, ConflictResolver> resolversByType;
    private final BranchConflictStore historyStore;
    private final ConflictDetectionService detector;
    private final ResolutionVerifier verifier;
    private final TypeContext typeContext;
    /**
     * Optional advisor for conflicts this resolver refuses to decide (plan step 4.4). Its answer becomes a fix
     * path and nothing else, so it cannot bypass the verification gate or the human decision.
     */
    private final ConflictProposer proposer;

    /**
     * The comparison policy this run resolves under, so an offered answer is composed under the SAME policy the
     * detection and the report describe (plan step 4.10).
     *
     * <p>It is a field rather than a constant because the two would otherwise disagree in a way nobody would see: the
     * tool detects under its own policy, and the ported pass composing an offer under a hardcoded `DEFAULT` would put
     * an answer on the channel, and a policy in the report, that describe two different comparisons of the same three
     * sides. Measured before this existed: a run under `IGNORE_WHITESPACES` reported `TRIM_WHITESPACES`, because
     * nothing carried the caller's choice this far.
     *
     * <p>The default is {@code TRIM_WHITESPACES}, not {@code DEFAULT} (quality plan Phase 4, decision D2): a
     * re-indent is not a change, and the library entry points now read that the way the tool and the detection
     * already did. A caller who wants whitespace to be content sets {@code DEFAULT} explicitly.
     */
    private final ComparisonPolicy whitespacePolicy;

    /**
     * Builder for {@link MergeConflictResolver}.
     */
    public static class Builder {
        private String branchName = "unknown";
        private Path historyPath;
        private ConflictProposer proposer;
        private List<ConflictResolver> resolvers;
        private ConflictDetectionService detector;
        private boolean inMemoryOnly;
        private ResolutionVerifier verifier;
        private TypeContext typeContext;
        private ComparisonPolicy whitespacePolicy = ComparisonPolicy.TRIM_WHITESPACES;

        /**
         * Name of the branch whose history is being resolved, used as the
         * per-branch history directory name.
         */
        public Builder setBranchName(String branchName) {
            this.branchName = branchName;
            return this;
        }

        /**
         * Root directory for conflict history. Defaults to
         * {@code .jcodebuddy/merge-history/<branch>}.
         */
        public Builder setHistoryPath(Path historyPath) {
            this.historyPath = historyPath;
            return this;
        }

        public Builder setHistoryPath(String historyPath) {
            this.historyPath = Paths.get(historyPath);
            return this;
        }

        /**
         * Replace the resolver set. Defaults to
         * {@link ConflictResolvers#defaultResolvers()}, so new resolvers are
         * picked up without changing this builder.
         */
        public Builder setResolvers(List<ConflictResolver> resolvers) {
            this.resolvers = List.copyOf(resolvers);
            return this;
        }

        /**
         * Register a resolver, giving it ownership of its conflict type.
         *
         * <p>If a resolver for the same type is already present it is replaced,
         * because exactly one resolver may own a type. This lets a caller
         * override a built-in resolution without having to reconstruct the whole
         * list.
         */
        public Builder addResolver(ConflictResolver resolver) {
            Objects.requireNonNull(resolver, "resolver");
            List<ConflictResolver> current = resolvers == null
                ? new ArrayList<>(ConflictResolvers.defaultResolvers())
                : new ArrayList<>(resolvers);
            current.removeIf(existing -> existing.supportedType() == resolver.supportedType());
            current.add(resolver);
            this.resolvers = List.copyOf(current);
            return this;
        }

        public Builder setDetector(ConflictDetectionService detector) {
            this.detector = detector;
            return this;
        }

        /**
         * Set the verification gate. Defaults to
         * {@link ResolutionVerifier#structural()}, which checks that an automatic
         * resolution is still well formed and downgrades it to review if not.
         */
        /**
     * Offer a proposer for the conflicts this resolver escalates (plan step 4.4).
     *
     * <p>Optional: without one, behaviour is exactly as before. With one, its answer appears as an extra fix
     * path on an escalated resolution, carrying the verification verdict - never as the resolution itself, so a
     * proposal cannot reach a file except through a reviewer's decision.</p>
     */
    public Builder setProposer(ConflictProposer proposer) {
        this.proposer = proposer;
        return this;
    }

    /**
     * The comparison policy this run resolves under (plan step 4.10), so an offered answer is composed under the
     * same policy the caller detected and will report under.
     *
     * <p>Default {@link ComparisonPolicy#TRIM_WHITESPACES} since quality plan Phase 4 (decision D2): a re-indent
     * is not a change, and the library entry points now read that the way {@code MergeFileTool} and the
     * detection service always did. A caller that wants whitespace to be content says so once, here, with
     * {@link ComparisonPolicy#DEFAULT}; {@link ComparisonPolicy#IGNORE_WHITESPACES} stays opt-in for the same
     * reason the policy's javadoc gives — ignoring interior whitespace joins two different expressions.
     */
    public Builder setWhitespacePolicy(ComparisonPolicy whitespacePolicy) {
        this.whitespacePolicy = whitespacePolicy == null
            ? ComparisonPolicy.TRIM_WHITESPACES
            : whitespacePolicy;
        return this;
    }

    public Builder setVerifier(ResolutionVerifier verifier) {
            this.verifier = verifier;
            return this;
        }

        /**
         * Supply the context needed to resolve types.
         *
         * <p>Required when a registered resolver declares
         * {@link ConflictResolver#requiresTypeContext()} — that declaration means "I cannot
         * degrade", so a configuration containing one is rejected by {@link #build} rather
         * than answering from a weaker rule. A resolver that declares {@code false} because
         * it <em>can</em> degrade does not need this, and says so per resolution instead:
         * it attaches a warning when it had to answer without a context.
         *
         * <p>The context is also what decides how much of a decision is evidence rather
         * than a table. A classpath covering only the JDK leaves the project's own types
         * unresolvable, which escalates them with a warning — safe, and visible.
         */
        public Builder setTypeContext(TypeContext typeContext) {
            this.typeContext = typeContext;
            return this;
        }

        /**
         * Keep every decision in memory: nothing is read from or written to the
         * branch history. Use this for pure, single-shot resolution where the
         * result must not depend on - or pollute - recorded state.
         */
        public Builder setInMemoryOnly(boolean inMemoryOnly) {
            this.inMemoryOnly = inMemoryOnly;
            return this;
        }

        public MergeConflictResolver build() {
            List<ConflictResolver> chosen = resolvers == null
                ? ConflictResolvers.defaultResolvers()
                : resolvers;
            requireTypeContextIfNeeded(chosen);
            Path history = historyPath != null
                ? historyPath
                : Paths.get(".jcodebuddy", "merge-history", branchName);
            return new MergeConflictResolver(
                branchName,
                history,
                chosen,
                detector == null ? new ConflictDetectionService() : detector,
                inMemoryOnly,
                verifier == null ? ResolutionVerifier.structural() : verifier,
                typeContext,
                proposer,
                whitespacePolicy
            );
        }

        /**
         * Refuse a configuration whose resolvers need types but cannot get them.
         *
         * <p>Checked at construction rather than at resolution: a caller can fix a
         * missing classpath immediately, whereas discovering it conflict by
         * conflict would look like the tool failing on ordinary input. Naming the
         * resolver makes the fix obvious.
         */
        private void requireTypeContextIfNeeded(List<ConflictResolver> resolvers) {
            if (typeContext != null) {
                return;
            }
            List<String> requiring = resolvers.stream()
                .filter(ConflictResolver::requiresTypeContext)
                // Both names, because this message is the instruction a caller follows to
                // fix the problem: the short name is what diagnostics use, and the class
                // name is what they have to remove from their set.
                .map(resolver -> resolver.name() + " (" + resolver.getClass().getSimpleName() + ")")
                .sorted()
                .toList();
            if (!requiring.isEmpty()) {
                throw new IllegalStateException(
                    "these resolvers need a type context but none was supplied: " + requiring
                        + ". A resolver that declares this cannot degrade, so a set containing "
                        + "it cannot be built without a classpath. Build with "
                        + "setTypeContext(TypeContext.of(sourceRoot, classpath)), or remove "
                        + "them from the resolver set by hand.");
            }
        }
    }

    MergeConflictResolver(String branchName, Path historyPath,
                          List<ConflictResolver> resolvers,
                          ConflictDetectionService detector) {
        this(branchName, historyPath, resolvers, detector, false,
            ResolutionVerifier.structural(), null);
    }

    MergeConflictResolver(String branchName, Path historyPath,
                          List<ConflictResolver> resolvers,
                          ConflictDetectionService detector,
                          boolean inMemoryOnly) {
        this(branchName, historyPath, resolvers, detector, inMemoryOnly,
            ResolutionVerifier.structural(), null);
    }

    MergeConflictResolver(String branchName, Path historyPath,
                          List<ConflictResolver> resolvers,
                          ConflictDetectionService detector,
                          boolean inMemoryOnly,
                          ResolutionVerifier verifier) {
        this(branchName, historyPath, resolvers, detector, inMemoryOnly, verifier, null);
    }

    MergeConflictResolver(String branchName, Path historyPath,
                          List<ConflictResolver> resolvers,
                          ConflictDetectionService detector,
                          boolean inMemoryOnly,
                          ResolutionVerifier verifier,
                          TypeContext typeContext) {
        this(branchName, historyPath, resolvers, detector, inMemoryOnly, verifier, typeContext, null,
            ComparisonPolicy.DEFAULT);
    }

    MergeConflictResolver(String branchName, Path historyPath,
                          List<ConflictResolver> resolvers,
                          ConflictDetectionService detector,
                          boolean inMemoryOnly,
                          ResolutionVerifier verifier,
                          TypeContext typeContext,
                          ConflictProposer proposer,
                          ComparisonPolicy whitespacePolicy) {
        this.branchName = branchName == null ? "unknown" : branchName;
        this.historyPath = historyPath;
        this.resolvers = ConflictResolvers.sortByPriority(resolvers);
        this.resolversByType = ConflictResolvers.index(this.resolvers);
        this.historyStore = inMemoryOnly
            ? BranchConflictStore.instanceScoped()
            : new BranchConflictStore(this.branchName, historyPath);
        this.detector = detector;
        this.verifier = verifier;
        this.typeContext = typeContext;
        this.proposer = proposer;
        // A null policy means "never set", so it takes the module-wide default (D2), not the
        // strict one: the test-only convenience constructors above pass DEFAULT explicitly when
        // they want it.
        this.whitespacePolicy = whitespacePolicy == null
            ? ComparisonPolicy.TRIM_WHITESPACES
            : whitespacePolicy;
    }

    /**
     * Create a resolver with the built-in configuration.
     *
     * <p>Deliberately in-memory: no branch was named, so there is no branch whose
     * history this resolver could legitimately read or write. It still records
     * decisions within its own lifetime, which keeps a single run self-consistent,
     * but it leaves nothing behind and cannot be influenced by an earlier run.
     * Use {@link Builder#setBranchName(String)} and
     * {@link Builder#setHistoryPath(Path)} when decisions should persist.
     *
     * @param typeContext context for the resolvers that need to resolve types;
     *                    required because the default set includes one
     */
    public static MergeConflictResolver create(TypeContext typeContext) {
        return new Builder()
            .setBranchName(BranchConflictStore.UNKNOWN_BRANCH)
            .setInMemoryOnly(true)
            .setTypeContext(typeContext)
            .build();
    }

    /**
     * Resolve a single, already-detected conflict.
     *
     * <p>Sticky replay happens first: if this branch previously recorded a
     * decision for the same conflict signature, that decision is applied without
     * asking again.
     */
    public ConflictResolution resolve(Conflict conflict) {
        Objects.requireNonNull(conflict, "conflict");

        Optional<ConflictResolution> replayed = replaySticky(conflict);
        if (replayed.isPresent()) {
            return replayed.get();
        }

        ConflictResolver resolver = resolversByType.get(conflict.getType());
        ConflictResolution resolution = resolver == null
            ? null
            : resolver.resolve(conflict);

        if (resolution == null) {
            List<FixPath> options = new ArrayList<>(manualOptions(conflict, resolver));
            resolution = ConflictResolution.manual(conflict)
                .branchName(branchName)
                .explanation(resolver == null
                    ? "No resolver is registered for " + conflict.getType() + "."
                    : resolver.name() + " could not resolve this automatically.")
                .alternativePaths(manualOptions(conflict, resolver))
                .build();
        }


        // Plan step 4.4: an escalated conflict can also be handed to a proposer. Both escalation paths are covered -
        // a conflict no resolver claimed, and one a resolver escalated (STRUCTURAL_CHANGE and API_INCOMPATIBILITY
        // always escalate) - and only those two, so an automatic or already-replayed resolution is never
        // second-guessed by an advisor.
        //
        // Plan step 4.17: the proposal is now TWO things from ONE call - the fix path it always was, and a
        // suggestion on the channel (SUGGESTIONS.md § 7: the proposer becomes one provenance of the channel). The
        // suggestion is attached *after* the tool's own offers below, so the tool's answer stays primary and the
        // model's is the alternative; and the proposer is called once, because calling an advisor twice to describe
        // one proposal would be a worse promise than any it makes about its answers.
        Suggestion proposedAnswer = null;
        if (resolution.getKind() == ConflictResolution.ResolutionKind.MANUAL
            || resolution.getKind() == ConflictResolution.ResolutionKind.REVIEW) {
            Optional<ProposerOutcome> outcome = proposalFor(conflict);
            if (outcome.isPresent()) {
                List<FixPath> options = new ArrayList<>(resolution.getAlternativePaths());
                options.add(outcome.get().path());
                resolution = ConflictResolution.copyOf(resolution).alternativePaths(options).build();
                proposedAnswer = outcome.get().suggestion();
            }
        }

        // Carry the conflict's region so a report can tell whether this
        // resolution may be applied independently of the others.
        resolution = resolution.withRegion(conflict.getRegion());

        // Plan step 4.15: work the tool has already done must not be hidden behind a refusal. A REVIEW that
        // carries code is an answer being offered, not an objection, so it travels as a suggestion - and it
        // travels *after* the proposer above so that a proposer's option stays among its alternatives.
        resolution = asSuggestion(conflict, resolution, resolver);

        // Plan step 4.17: where nothing decided at all, the ported greedy pass may still have an answer worth
        // offering. It runs only on a MANUAL resolution - an answer nobody produced - so it never second-guesses a
        // resolver that decided something, and it produces a suggestion rather than an application because its
        // deletion handling is a trade rather than a proof (JETBRAINS_PORT.md section 5.2).
        resolution = greedyOffer(conflict, resolution, resolver);

        // Plan step 4.17, the other half of the proposer: its answer joins the channel as a SECOND suggestion when
        // the tool has one of its own, and as the primary when it has none. Attaching here rather than above is what
        // makes the order meaningful — the tool's own composed answer is the first thing a reviewer reads, and a
        // model's proposal sits beside it as the alternative, labelled with its own provenance and its own
        // verification verdict. Before the channel held a list, this answer had nowhere to go but the fix paths,
        // which are objections rather than answers (SUGGESTIONS.md § 7).
        if (proposedAnswer != null) {
            resolution = ConflictResolution.copyOf(resolution).addSuggestion(proposedAnswer).build();
        }

        // WS3: nothing is applied without passing the verification gate.
        resolution = verifier.apply(conflict, resolution);

        if (isWorthRemembering(resolution)) {
            historyStore.record(conflict, resolution);
        }
        return resolution;
    }

    /**
     * Offer what the ported greedy pass can compose, when nothing else decided the conflict (plan step 4.17).
     *
     * <h2>Why only on a MANUAL resolution, and why it is never applied</h2>
     *
     * <p>A {@code MANUAL} resolution means no resolver produced an answer — the conflict was declined,
     * escalated, or belongs to a type nothing recognises. That is precisely the space the ported pass fills: it
     * composes text from the two sides without needing to understand the language, and its result is worth a
     * reviewer's attention even though it is not provable. Running it on anything else would second-guess a
     * resolver that already answered.
     *
     * <p>It is a suggestion and never an application, for the reason {@link GreedyMergeSuggestion} records in its
     * own javadoc: the pass applies deletions unconditionally, upstream states that as a trade, and applying a
     * trade with nobody watching is the invisible regression {@code DESIGN_NEVER_AUTO_RESOLVED.md} § 5.3 exists to
     * prevent.
     *
     * <p>The policy is {@link ComparisonPolicy#DEFAULT} with the {@code IGNORE_WHITESPACES} retry, which is
     * upstream's own order — and the retry produces a suggestion whose provenance names the lenient policy, so a
     * reviewer can refuse one without refusing the other.
     */
    private ConflictResolution greedyOffer(Conflict conflict, ConflictResolution resolution,
                                            ConflictResolver resolver) {
        if (resolution.getKind() != ConflictResolution.ResolutionKind.MANUAL) {
            return resolution;
        }
        if (conflict.getType() == ConflictType.DELETE_VS_KEEP) {
            // Both readings lose a branch's work, and the ported pass would pick the kept side (an
            // empty side composes to nothing) and stamp it PASSED, presenting a resurrection as a
            // composed merge. This type states its evidence and leaves the choice to a human, so no
            // tier offers an answer for it.
            return resolution;
        }
        String base = conflict.getBaseCode();
        String ours = conflict.getBranch1Code();
        String theirs = conflict.getBranch2Code();

        // The ported tier's own answer first, because it is the one the benchmark's vectors measure and it refuses
        // rather than trading: R1/R6 semantics, no unconditional deletion. Its result also REPORTS which reading
        // produced it, and that report is what lets the offer carry the evidence level it earned rather than the
        // level the pass is merely capable of — `TEXT_INTRALINE` when the answer needed composition inside a line,
        // `TEXT_LOCAL` when the line comparison alone reached it (plan step 4.11's declaration half, in the
        // producer form: the level is recorded per answer, not declared per resolver).
        MergeResolve.Result tier = MergeResolve.resolve(ours, base, theirs, whitespacePolicy);
        if (tier.resolved()) {
            return offer(conflict, resolution, resolver, tier.mergedText(),
                tier.wordLevel() ? AnalysisLevel.TEXT_INTRALINE : AnalysisLevel.TEXT_LOCAL,
                tier.wordLevel()
                    ? "The ported resolve pass composed it word by word inside the changed line."
                    : "The ported resolve pass composed it from the changed lines.",
                List.of());
        }

        // Then the greedy pass, which is willing to trade: it applies both sides' deletions unconditionally, so its
        // answer is PLAUSIBLE rather than a proof, and it is offered with that trade in its warnings.
        Optional<Suggestion> offered = GreedyMergeSuggestion.withWhitespaceRetry(
            base, ours, theirs, whitespacePolicy);
        if (offered.isEmpty()) {
            return resolution;
        }
        return ConflictResolution.copyOf(resolution)
            .kind(ConflictResolution.ResolutionKind.SUGGESTION)
            .suggestion(offered.get())
            // The text lives in the suggestion alone, so no field holds code the tool may not apply.
            .resolvedCode("")
            .explanation((resolver == null
                    ? "No resolver is registered for " + conflict.getType() + "."
                    : resolver.name() + " could not resolve this.")
                + " The ported greedy pass composed an answer, offered for review.")
            .build();
    }

    /** Wrap an offered answer as a suggestion carrying its own evidence level. */
    private static ConflictResolution offer(Conflict conflict, ConflictResolution resolution,
                                            ConflictResolver resolver, String code,
                                            AnalysisLevel level, String basis, List<String> warnings) {
        Suggestion suggestion = new Suggestion(code,
            (resolver == null
                ? "No resolver is registered for " + conflict.getType() + "."
                : resolver.name() + " could not resolve this.")
                + " " + basis,
            GreedyMergeSuggestion.PASS + " (ported tier)",
            level,
            warnings,
            ConflictResolution.Verification.NOT_RUN,
            "",
            Suggestion.Confidence.PLAUSIBLE);
        return ConflictResolution.copyOf(resolution)
            .kind(ConflictResolution.ResolutionKind.SUGGESTION)
            .suggestion(suggestion)
            .resolvedCode("")
            .build();
    }

    /**
     * Turn a review resolution that carries an answer into a suggestion carrying that same answer.
     *
     * <h2>Why this is one rule here rather than twelve edits in the resolvers</h2>
     *
     * <p>Every review path in the module already computes its answer — a combined method body from two
     * branches' disjoint edits, a union of two import sets, a widened type — stores it in {@code resolvedCode}
     * and then escalates. The answer was therefore <em>thrown away at the surface</em>: {@link MergeFileTool}
     * returned {@code LEFT_REVIEW} with a null replacement, so a reviewer never saw it as the proposed result.
     * The conversion belongs where the outcome is decided, because that is what was wrong; doing it in each
     * resolver would be twelve chances to forget, and would put the presentation decision inside the code that
     * is supposed to be answering a question.
     *
     * <p><b>The decision does not change, and that is the point of the step.</b> These answers are
     * {@code REVIEW} because none of them is provably right — two individually-correct body edits can compose
     * into behaviour nobody intended — and a suggestion is not applied by the tool either. What changes is that
     * a person is shown the answer instead of being told to write one.
     *
     * <p>{@code resolvedCode} is <b>cleared</b> on the way, so the text lives in exactly one place: the
     * suggestion. Keeping a copy in a field that other code reads as "the applicable answer" would leave a
     * trap — the next reader would find code on a resolution that the tool is forbidden to apply.
     */
    private ConflictResolution asSuggestion(Conflict conflict, ConflictResolution resolution,
                                            ConflictResolver resolver) {
        if (resolution.getKind() != ConflictResolution.ResolutionKind.REVIEW
            || resolution.getResolvedCode().isBlank()
            || resolution.hasSuggestion()) {
            // No answer to offer, or one is already attached: the REVIEW kind stays for a resolution whose
            // payload is genuinely fix paths with no answer (SUGGESTIONS.md § 2).
            return resolution;
        }
        String provenance = resolver == null ? "unknown" : resolver.name();
        if (historyStore.isRejected(conflict, provenance)) {
            // A refusal is remembered, or the channel is noise (SUGGESTIONS.md § 5 rule 4). The answer is not
            // offered again, and the code is dropped rather than left in `resolvedCode`: keeping it would put the
            // refused text back in front of the reviewer through the editor, which is the nagging the refusal
            // exists to stop. What remains is the objection and its options, which is what a REVIEW is for.
            return ConflictResolution.copyOf(resolution)
                .resolvedCode("")
                .explanation(resolution.getExplanation()
                    + " [this answer was refused on an earlier run, so it is not offered again]")
                .build();
        }
        Suggestion suggestion = new Suggestion(
            resolution.getResolvedCode(),
            resolution.getExplanation(),
            provenance,
            resolution.getAnalysisLevel(),
            resolution.getWarnings(),
            ConflictResolution.Verification.NOT_RUN,
            "",
            Suggestion.Confidence.PLAUSIBLE);
        return ConflictResolution.copyOf(resolution)
            .kind(ConflictResolution.ResolutionKind.SUGGESTION)
            .suggestion(suggestion)
            .resolvedCode("")
            .build();
    }

    /**
     * Whether a resolution should be recorded in the branch's history.
     *
     * <p>Preference decisions are remembered: a rename or package move is a choice
     * that must stay consistent across updates, and the whole point of the store
     * is that the next update does not re-ask.
     *
     * <p>A plain automatic resolution is <b>not</b> recorded, even though it is
     * deterministic and would replay identically. Replaying it would bypass the
     * verification gate on every run after the first, so a resolution that was
     * checked once would be applied unchecked forever. Not recording it costs
     * nothing - the resolver reproduces it - and keeps the gate on the path of
     * every automatic change.
     */
    private static boolean isWorthRemembering(ConflictResolution resolution) {
        if (!resolution.isReplayable()) {
            return false;
        }
        return switch (resolution.getKind()) {
            case DEFERRED, REVIEW -> true;
            case AUTO, MANUAL -> false;
            // A suggestion must never be recorded: replaying it would apply an answer nobody accepted, which is
            // the one thing the channel exists to prevent. What is recorded is the person's decision, and that
            // arrives as a different resolution (plan step 4.14).
            case SUGGESTION -> false;
        };
    }

    /**
     * Resolve every conflict in the list.
     */
    public List<ConflictResolution> resolveAll(List<Conflict> conflicts) {
        Objects.requireNonNull(conflicts, "conflicts");
        List<ConflictResolution> resolutions = new ArrayList<>(conflicts.size());
        for (Conflict conflict : conflicts) {
            resolutions.add(resolve(conflict));
        }
        return resolutions;
    }

    /**
     * Detect and resolve everything in one call.
     */
    public MergeReport resolve(String filePath, String baseCode,
                               String branch1Code, String branch2Code) {
        List<Conflict> conflicts =
            detector.detect(filePath, baseCode, branch1Code, branch2Code, typeContext);
        // The report states the policy this run resolved under: after D2 that is the builder's
        // default, and a report claiming DEFAULT while the run trimmed would describe two
        // different comparisons of the same three sides.
        return new MergeReport(filePath, conflicts, resolveAll(conflicts), branchName,
            List.of(), whitespacePolicy);
    }

    /**
     * Detect and resolve a file by reading its three versions from disk.
     */
    public MergeReport resolveFiles(Path filePath, Path basePath,
                                    Path branch1Path, Path branch2Path) {
        try {
            return resolve(
                filePath.toString().replace('\\', '/'),
                Files.readString(basePath, StandardCharsets.UTF_8),
                Files.readString(branch1Path, StandardCharsets.UTF_8),
                Files.readString(branch2Path, StandardCharsets.UTF_8)
            );
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the versions of " + filePath, e);
        }
    }

    /**
     * Convenience overload taking string paths.
     */
    public MergeReport resolveFiles(String filePath, String basePath,
                                    String branch1Path, String branch2Path) {
        return resolveFiles(Paths.get(filePath), Paths.get(basePath),
            Paths.get(branch1Path), Paths.get(branch2Path));
    }

    /**
     * The fix paths offered for a conflict type, without resolving anything.
     * Useful for a UI that wants to show the options before applying them.
     */
    public List<FixPath> fixPathsFor(Conflict conflict) {
        Objects.requireNonNull(conflict, "conflict");
        ConflictResolver resolver = resolversByType.get(conflict.getType());
        if (resolver == null) {
            return manualOptions(conflict, null);
        }
        return resolver.getFixPaths(conflict);
    }

    /**
     * The fix paths offered for a conflict type using an empty conflict as the
     * probe, for callers that have no concrete conflict yet.
     */
    public List<FixPath> fixPathsFor(ConflictType type) {
        Conflict probe = new Conflict(type, "<probe>", type + " probe", "", "", "");
        return fixPathsFor(probe);
    }

    /**
     * Record a decision made by a human so it is replayed on later updates.
     */
    public void recordDecision(Conflict conflict, ConflictResolution decision) {
        Objects.requireNonNull(conflict, "conflict");
        Objects.requireNonNull(decision, "decision");
        historyStore.record(conflict, decision);
    }

    /**
     * The branch this resolver keeps history for.
     */
    public String getBranchName() {
        return branchName;
    }

    /**
     * The history directory this resolver writes to.
     */
    public Path getHistoryPath() {
        return historyPath;
    }

    /**
     * The active resolvers, in priority order.
     */
    public List<ConflictResolver> getResolvers() {
        return resolvers;
    }

    /**
     * The per-branch history store.
     */
    public BranchConflictStore getHistoryStore() {
        return historyStore;
    }

    private Optional<ConflictResolution> replaySticky(Conflict conflict) {
        return historyStore.findDecision(conflict).map(stored -> ConflictResolution.copyOf(stored)
            .filePath(conflict.getFilePath())
            // Re-label the result so the caller can tell "decided just now" from
            // "replayed from this branch's history".
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.STICKY_REPLAY)
            .kind(ConflictResolution.ResolutionKind.DEFERRED)
            .sticky(true)
            .explanation("Reused the decision recorded for this branch on "
                + stored.getResolvedAt() + ": " + stored.getExplanation())
            .build());
    }

    /**
     * A proposer's answer, as one more fix path (plan step 4.4).
     *
     * <p>The gate is applied to a proposal exactly as it is to an automatic answer - that is the only kind of
     * answer this module verifies, because review, manual and replayed resolutions are already in front of a
     * human. The verdict then travels into the fix path, so a reviewer reads what the gate said before deciding,
     * and a refused proposal is labelled as refused rather than quietly dropped.</p>
     */
    /**
     * One proposer call, and its two artefacts: the fix path a proposal has always been, and the
     * {@link Suggestion} it now also becomes (plan step 4.17, {@code SUGGESTIONS.md} § 7).
     *
     * <p>The suggestion's <b>level is `TEXT_LOCAL` and that is deliberate rather than incidental</b>: the tool can
     * vouch for nothing about what a model read, so the recorded level is the weakest reading there is rather than
     * an assumed stronger one. A proposal that recorded `STRUCTURE` because its text looks structural would be
     * claiming a reading nobody verified, and `Reliability` would then be asked a question about authority nobody
     * answered.
     *
     * <p>Its <b>confidence is `PLAUSIBLE`</b> for the same reason a resolver's composed answer is: useful to look at
     * first, and not mechanically forced by the inputs.
     *
     * <p>The verification verdict is carried on the suggestion, which is what {@code SUGGESTIONS.md} § 7 asks for:
     * the gate's answer moves out of a fix path's {@code impact} text beginning "NOT verified" and into the
     * channel's uniform field, so a page renders a refused proposal and a refused pass answer the same way.
     *
     * @param path       the fix path as before (a refusal to change a decision, or the route to accepting one)
     * @param suggestion the same proposal on the channel, or {@code null} when the proposer failed rather than
     *                   answered — a failure is an objection with no answer, and the channel carries answers
     */
    private record ProposerOutcome(FixPath path, Suggestion suggestion) {
    }

    /**
     * Ask the proposer once, and describe what it produced.
     *
     * <p>Empty when there is no proposer or it had nothing to say; a path with a {@code null} suggestion when it
     * <b>failed</b> (an objection, and the fix path says what happened, as it always did).
     */
    private Optional<ProposerOutcome> proposalFor(Conflict conflict) {
        if (proposer == null) {
            return Optional.empty();
        }
        Optional<ConflictProposer.Proposal> proposed;
        try {
            proposed = proposer.propose(conflict);
        } catch (RuntimeException failure) {
            // An advisor's failure must not change a decision: the escalation stands, and the fix path says what
            // happened instead of pretending the proposer had nothing to say.
            return Optional.of(new ProposerOutcome(FixPath.builder()
                .conflictType(conflict.getType())
                .description("A proposal was requested and the proposer failed")
                .options("Decide this conflict yourself, or fix the proposer")
                .justification(String.valueOf(failure.getMessage()))
                .impact("Nothing was applied: a proposer cannot change what this tool decides.")
                .build(), null));
        }
        if (proposed.isEmpty()) {
            return Optional.empty();
        }
        ConflictProposer.Proposal proposal = proposed.get();
        ConflictResolution candidate = ConflictResolution
            .auto(conflict, ConflictResolution.ResolutionStrategy.MERGE_SAFE)
            .resolvedCode(proposal.resolvedCode())
            .explanation(proposal.explanation())
            .branchName(branchName)
            .build();
        ConflictResolution verified = verifier.apply(conflict, candidate);
        boolean passed = verified.getVerification() == ConflictResolution.Verification.PASSED;
        FixPath path = FixPath.builder()
            .conflictType(conflict.getType())
            .description(passed
                ? "Use the proposed answer"
                : "Use the proposed answer (the gate refused it)")
            .options(passed
                ? "Accept the proposed answer"
                : "Read it, then decide - accepting is still yours")
            .suggested(verified)
            .justification(proposal.explanation())
            .impact(passed
                ? "Verified: the gate found no structural fault. Applying it is still your decision."
                : "NOT verified: " + verified.getExplanation())
            .build();
        Suggestion suggestion = new Suggestion(
            proposal.resolvedCode(),
            proposal.explanation(),
            // Who produced it, in the words a reviewer reads: not a resolver, not a pass, but a model.
            "proposer",
            // The weakest reading: see this record's javadoc for why a proposal may not claim more.
            AnalysisLevel.TEXT_LOCAL,
            verified.getWarnings(),
            verified.getVerification(),
            verified.getExplanation(),
            Suggestion.Confidence.PLAUSIBLE);
        return Optional.of(new ProposerOutcome(path, suggestion));
    }

    /** The retired single-purpose form, kept only for the tests that still call it by name. */
    private Optional<FixPath> proposedOption(Conflict conflict) {
        return proposalFor(conflict).map(ProposerOutcome::path);
    }

    private List<FixPath> manualOptions(Conflict conflict, ConflictResolver resolver) {
        if (resolver != null) {
            return resolver.getFixPaths(conflict);
        }
        return List.of(FixPath.builder()
            .conflictType(conflict.getType())
            .description("No resolver handles " + conflict.getType())
            .options("Resolve by hand", "Register a resolver for this type")
            .justification("No resolver is registered for this conflict type.")
            .impact("The conflict is left in place for a reviewer.")
            .build());
    }

    /**
     * The outcome of resolving one file: what was found, what was decided, and
     * how much of it a human still has to look at.
     */
    public static final class MergeReport {

        /**
         * One conflict block that still carries its markers after the run, recorded when detection
         * produced <b>no conflict entry</b> for it — the case a flat conflicts list cannot express.
         *
         * <p>Observed on a real mid-merge repository (2026-12-24, sample-repo): two blocks whose sides
         * differed but whose shape no detector recognised came back {@code LEFT_UNCLASSIFIED} on the
         * console while the report said "no conflicts detected" and the file read as clean on the review
         * page. A false clean is the one answer this module must never give, so a block the tool could
          * not classify is part of the report's data, not only its console output.
          *
          * <p>It also carries the block's three sides, verbatim from the parser: a leftover is the one block a
          * reviewer must resolve by hand in the editor, and the question they ask of it — what did each branch
          * do to these lines — is answered by the sides, not by the outcome name. The report used to say
          * "left marked" and nothing else, which is why the first review page for these blocks carried no
          * useful information (2026-12-24, sample-repo).
          *
          * @param startLine   the block's first line in the file, 1-based
         * @param endLine     the block's last line in the file, 1-based
         * @param outcome     the {@code MergeFileTool.Outcome} name that left the block marked
         * @param explanation what the tool saw, in the console's own words
         * @param baseCode    the diff3 base section's text, {@code null} when the block carries no base
         * @param branch1Code the ours side's text — branch 1 of the marked file
         * @param branch2Code the theirs side's text — branch 2 of the marked file
         */
        public record LeftoverBlock(int startLine, int endLine, String outcome, String explanation,
                                    String baseCode, String branch1Code, String branch2Code) {
        }

        /**
         * One reported resolution together with the conflict it answers. The index is the
         * zero-based position in this report's {@link #getConflicts()} list; {@code -1} means the
         * report carries a resolution without a conflict and must not guess one by position.
         *
         * <p>The binding is deliberately separate from {@link ConflictResolution}: a resolver
         * produces an answer, while only the report knows where that answer belongs.</p>
         */
        public record ResolutionBinding(int conflictIndex, ConflictResolution resolution) {

            public ResolutionBinding {
                Objects.requireNonNull(resolution, "resolution");
                if (conflictIndex < -1) {
                    throw new IllegalArgumentException("conflictIndex must be -1 or >= 0: "
                        + conflictIndex);
                }
            }

            public boolean paired() {
                return conflictIndex >= 0;
            }
        }

        private final String filePath;
        private final List<Conflict> conflicts;
        private final List<ConflictResolution> resolutions;
        private final List<ResolutionBinding> resolutionBindings;
        private final String branchName;
        private final List<ConflictState> states;
        private final ComparisonPolicy whitespacePolicy;
        private final List<LeftoverBlock> leftoverBlocks;
        private final WholeSources wholeSources;
        private final List<MergeFileTool.BlockOutcome> blockOutcomes;
        private List<Change> changes;
        private AutoMergeGuard.Result autoMergeGuard = new AutoMergeGuard.Result(false, List.of());

        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName) {
            this(filePath, conflicts, resolutions, branchName, List.of(), ComparisonPolicy.DEFAULT);
        }

        /**
         * A report that also records what became of each conflict, index-aligned with
         * {@link #getConflicts()}.
         *
         * <p>Needed because a conflict another claim settled has <b>no claim of its own</b> — it was never
         * asked about, so it appears in neither {@link #getResolutions()} nor the block's outcome, and a
         * reviewer would otherwise see it silently disappear. The state is per conflict rather than per
         * resolution for exactly that reason (unified plan step 4.20, DEC-046 clauses 7 and 9).
         *
         * <p>A caller that does not track states passes the four-argument constructor and the report omits
         * the key rather than inventing a state for every conflict.
         */
        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName,
                    List<ConflictState> states) {
            this(filePath, conflicts, resolutions, branchName, states, ComparisonPolicy.DEFAULT);
        }

        /**
         * The full form, carrying the comparison policy the report was produced under.
         *
         * <p>At file level rather than only per conflict, because the case that needs it most is the one with NO
         * conflicts: under a lenient policy a whitespace-only block is not a conflict at all, and "clean" would
         * otherwise read the same whether the file agreed or the comparison ignored what differed (plan step 4.10).
         */
        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName,
                    List<ConflictState> states, ComparisonPolicy whitespacePolicy) {
            this(filePath, conflicts, resolutions, branchName, states, whitespacePolicy, List.of());
        }

        /**
         * The full form, also carrying the blocks the run left marked with nothing to classify them as.
         *
         * <p>The leftover list is what makes {@link #isClean()} honest for a marker-carrying file: a block
         * no detector recognised leaves no conflict entry, so without this the report would call the file
         * clean while its markers were still on disk.
         */
        /**
         * The whole-file versions of the three sides, as the parser reconstructed them: {@code ours} and
         * {@code theirs} are the working-tree file with every conflict block replaced by that side's text,
         * and {@code base} is the stage-1 version when the merge carried one. The review page shows these
         * full sources in its editors and dims everything outside a conflict block; a {@code null} member
         * means that version does not exist.
         */
        public record WholeSources(String ours, String theirs, String base) {
            public static final WholeSources EMPTY = new WholeSources(null, null, null);

            public boolean isEmpty() {
                return ours == null && theirs == null && base == null;
            }
        }

        /**
         * One change of a file relative to HEAD: the lines the first side carried and the lines the
         * second side carries instead, with the half-open line ranges each lives at (0-based, the
         * {@code DiffRange} convention). A range empty on one side is a pure insertion or deletion on
         * the other. The review tool fills these for every file the merge touched — changed or not —
         * so a reviewer sees what git resolved on its own, not only the blocks it could not.
         */
        public record Change(int oursStart, int oursEnd, int theirsStart, int theirsEnd, String kind,
                             List<String> oursLines, List<String> theirsLines) {
            public Change {
                oursLines = List.copyOf(oursLines);
                theirsLines = List.copyOf(theirsLines);
            }
        }

        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName,
                    List<ConflictState> states, ComparisonPolicy whitespacePolicy,
                    List<LeftoverBlock> leftoverBlocks) {
            this(filePath, conflicts, resolutions, branchName, states, whitespacePolicy, leftoverBlocks,
                WholeSources.EMPTY);
        }

        /**
         * The full form, also carrying the whole-file versions of the three sides so a reader can show the
         * file itself — not only the conflict block — with everything outside the block dimmed.
         */
        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName,
                    List<ConflictState> states, ComparisonPolicy whitespacePolicy,
                    List<LeftoverBlock> leftoverBlocks, WholeSources wholeSources) {
            this(filePath, conflicts, resolutions, branchName, states, whitespacePolicy, leftoverBlocks,
                wholeSources, positionalBindings(conflicts, resolutions), List.of());
        }

        /**
         * The full form with an explicit resolution-to-conflict binding and the actual per-block
         * outcomes a marker-file run produced. Existing callers that only have the two lists use
         * the positional form; a file report whose lists can become sparse must use this one.
         */
        MergeReport(String filePath, List<Conflict> conflicts,
                    List<ConflictResolution> resolutions, String branchName,
                    List<ConflictState> states, ComparisonPolicy whitespacePolicy,
                    List<LeftoverBlock> leftoverBlocks, WholeSources wholeSources,
                    List<ResolutionBinding> resolutionBindings,
                    List<MergeFileTool.BlockOutcome> blockOutcomes) {
            this.filePath = filePath;
            this.conflicts = Collections.unmodifiableList(new ArrayList<>(conflicts));
            this.resolutions = Collections.unmodifiableList(new ArrayList<>(resolutions));
            this.resolutionBindings = Collections.unmodifiableList(
                new ArrayList<>(Objects.requireNonNull(resolutionBindings, "resolutionBindings")));
            this.branchName = branchName;
            this.states = Collections.unmodifiableList(new ArrayList<>(states));
            this.whitespacePolicy = whitespacePolicy == null ? ComparisonPolicy.DEFAULT : whitespacePolicy;
            this.leftoverBlocks = Collections.unmodifiableList(new ArrayList<>(leftoverBlocks));
            this.wholeSources = wholeSources == null ? WholeSources.EMPTY : wholeSources;
            this.blockOutcomes = Collections.unmodifiableList(
                new ArrayList<>(blockOutcomes == null ? List.of() : blockOutcomes));
            this.changes = List.of();
        }

        /**
         * The compatibility binding for callers that genuinely have a full positional pair of
         * lists. A resolution past the end of the conflict list is unpaired, never guessed.
         */
        private static List<ResolutionBinding> positionalBindings(List<Conflict> conflicts,
                                                                   List<ConflictResolution> resolutions) {
            List<ResolutionBinding> bindings = new ArrayList<>(resolutions.size());
            for (int index = 0; index < resolutions.size(); index++) {
                bindings.add(new ResolutionBinding(
                    index < conflicts.size() ? index : -1, resolutions.get(index)));
            }
            return bindings;
        }

        /** A copy carrying the changes relative to HEAD; every other constructor leaves them empty. */
        public MergeReport withChanges(List<Change> changes) {
            MergeReport copy = new MergeReport(filePath, conflicts, resolutions, branchName, states,
                whitespacePolicy, leftoverBlocks, wholeSources, resolutionBindings, blockOutcomes);
            copy.changes = Collections.unmodifiableList(new ArrayList<>(changes));
            return copy;
        }

        /**
         * A copy carrying a replaced conflict list — the review tool's PARAM_ADD enrichment uses it
         * to attach the call-site facts to the conflicts it found, after detection has run. The
         * bindings are re-paired positionally only when the lists are the same size; a different
         * size keeps the original bindings, because a replacement that reorders or changes the
         * count of conflicts would invalidate them and must not be guessed at.
         */
        public MergeReport withConflicts(List<Conflict> newConflicts) {
            MergeReport copy = new MergeReport(filePath, newConflicts, resolutions, branchName, states,
                whitespacePolicy, leftoverBlocks, wholeSources, resolutionBindings, blockOutcomes);
            copy.changes = changes;
            copy.autoMergeGuard = autoMergeGuard;
            return copy;
        }

        /**
         * A copy carrying the marker-file runner's actual per-block outcomes. The outcomes are
         * execution facts, not something a report reader may re-derive from a resolution kind.
         */
        public MergeReport withBlockOutcomes(List<MergeFileTool.BlockOutcome> outcomes) {
            MergeReport copy = new MergeReport(filePath, conflicts, resolutions, branchName, states,
                whitespacePolicy, leftoverBlocks, wholeSources, resolutionBindings, outcomes);
            copy.changes = changes;
            copy.autoMergeGuard = autoMergeGuard;
            return copy;
        }

        /** The changes relative to HEAD; empty for callers that did not compute them. */
        public List<Change> getChanges() {
            return changes;
        }

        /**
         * A copy carrying the auto-merge guard's verdict on this file: whether the tooling kept
         * every line git merged on its own verbatim. Callers that did not run the guard leave it
         * unchecked rather than claiming a clean verdict they never earned.
         */
        public MergeReport withAutoMergeGuard(AutoMergeGuard.Result guard) {
            MergeReport copy = new MergeReport(filePath, conflicts, resolutions, branchName, states,
                whitespacePolicy, leftoverBlocks, wholeSources, resolutionBindings, blockOutcomes);
            copy.changes = changes;
            copy.autoMergeGuard = guard == null ? new AutoMergeGuard.Result(false, List.of()) : guard;
            return copy;
        }

        /** The auto-merge guard's verdict; {@code checked == false} for callers that never ran it. */
        public AutoMergeGuard.Result getAutoMergeGuard() {
            return autoMergeGuard;
        }

        /**
         * The blocks this run left marked that detection could not classify; empty for every caller that
         * starts from three versions rather than from a marker-carrying file.
         */
        public List<LeftoverBlock> getLeftoverBlocks() {
            return leftoverBlocks;
        }

        /** The whole-file versions of the three sides; never {@code null}, empty for callers without them. */
        public WholeSources getWholeSources() {
            return wholeSources;
        }

        public String getFilePath() {
            return filePath;
        }

        /** The comparison policy this report was produced under; never {@code null}. */
        public ComparisonPolicy getWhitespacePolicy() {
            return whitespacePolicy;
        }

        public List<Conflict> getConflicts() {
            return conflicts;
        }

        public List<ConflictResolution> getResolutions() {
            return resolutions;
        }

        /**
         * Each reported resolution together with the index of the conflict it answers. This is
         * the report's authoritative pairing; the two flat lists are not index-parallel.
         */
        public List<ResolutionBinding> getResolutionBindings() {
            return resolutionBindings;
        }

        /** The marker-file runner's per-block outcomes; empty when the caller had no execution step. */
        public List<MergeFileTool.BlockOutcome> getBlockOutcomes() {
            return blockOutcomes;
        }

        /**
         * The state each conflict reached, index-aligned with {@link #getConflicts()}; empty when the
         * caller did not track states.
         */
        public List<ConflictState> getStates() {
            return states;
        }

        public String getBranchName() {
            return branchName;
        }

        /**
         * Resolutions that may be applied without asking.
         */
        public List<ConflictResolution> getAutoResolutions() {
            return byKind(ConflictResolution.ResolutionKind.AUTO);
        }

        /**
         * Resolutions that a reviewer should confirm.
         */
        public List<ConflictResolution> getReviewResolutions() {
            return byKind(ConflictResolution.ResolutionKind.REVIEW);
        }

        /**
         * Conflicts left for a human to resolve.
         */
        public List<ConflictResolution> getManualResolutions() {
            return byKind(ConflictResolution.ResolutionKind.MANUAL);
        }

        /**
         * Answers offered to a reviewer, never applied by the tool. A report carrying these still
         * needs a person even though its resolution is not a manual conflict.
         */
        public List<ConflictResolution> getSuggestionResolutions() {
            return byKind(ConflictResolution.ResolutionKind.SUGGESTION);
        }

        /**
         * Recorded decisions that are present in this report but were not applied by the run
         * that produced it. The actual block outcomes are used when present; a report without an
         * execution step conservatively treats every replayed resolution as unapplied.
         */
        public int getUnappliedReplayCount() {
            if (!blockOutcomes.isEmpty()) {
                return (int) blockOutcomes.stream()
                    .filter(outcome -> outcome.outcome() == MergeFileTool.Outcome.LEFT_DEFERRED)
                    .count();
            }
            return getDeferredResolutions().size();
        }

        /**
         * The automatic resolutions that are safe to apply <em>on their own</em>,
         * because their region is known and does not overlap any conflict this
         * report could not resolve.
         *
         * <p>This is what stops a hand-resolvable import addition from being
         * stranded by an unrelated structural conflict elsewhere in the same
         * file: the disjoint automatic part can still be applied, and the rest is
         * left for review.
         *
         * <p>Conservative by construction. A resolution is excluded when its
         * region is unknown, or when it overlaps a review or manual conflict, so
         * the caller can never apply two changes to the same lines through this
         * method.
         */
        public List<ConflictResolution> getIndependentlyApplicable() {
            List<ConflictResolution> blocking = new ArrayList<>(getReviewResolutions());
            blocking.addAll(getManualResolutions());
            blocking.addAll(getDeferredResolutions());

            List<ConflictResolution> applicable = new ArrayList<>();
            for (ConflictResolution candidate : getAutoResolutions()) {
                if (!candidate.getRegion().isKnown()) {
                    // Without a region we cannot prove disjointness.
                    continue;
                }
                boolean clashes = blocking.stream().anyMatch(other ->
                    candidate.getRegion().overlaps(other.getRegion()));
                if (!clashes) {
                    applicable.add(candidate);
                }
            }
            return applicable;
        }

        /**
         * Resolutions replayed from this branch's recorded history.
         */
        public List<ConflictResolution> getDeferredResolutions() {
            return byKind(ConflictResolution.ResolutionKind.DEFERRED);
        }

        /**
         * Automatic resolutions that were <em>not</em> independently applicable,
         * with the reason. Useful for explaining why a file was not fully
         * resolved.
         */
        public List<ConflictResolution> getBlockedAutoResolutions() {
            List<ConflictResolution> applicable = getIndependentlyApplicable();
            List<ConflictResolution> blocked = new ArrayList<>();
            for (ConflictResolution auto : getAutoResolutions()) {
                if (!applicable.contains(auto)) {
                    blocked.add(auto);
                }
            }
            return blocked;
        }

        /**
         * True when this report still needs a decision or an application before it can be called
         * complete. When the marker-file runner supplied its actual outcomes, those are
         * authoritative; otherwise the conservative classification of resolver kinds is used.
         *
         * <p>SUGGESTION is not MANUAL and DEFERRED is not applied just because it was once
         * accepted. The aggregate exit paths use this one predicate instead of re-listing a
         * subset of the kinds.</p>
         */
        public boolean needsAttention() {
            if (!leftoverBlocks.isEmpty()) {
                return true;
            }
            if (!blockOutcomes.isEmpty()) {
                return blockOutcomes.stream().anyMatch(outcome -> !outcome.settled());
            }
            if (!getReviewResolutions().isEmpty()
                || !getManualResolutions().isEmpty()
                || !getSuggestionResolutions().isEmpty()
                || !getDeferredResolutions().isEmpty()) {
                return true;
            }
            return !getBlockedAutoResolutions().isEmpty();
        }

        public boolean hasUnresolvedConflicts() {
            return needsAttention();
        }

        /**
         * True when nothing at all was detected <b>and nothing was left marked without a classification</b>.
         *
         * <p>A block the detectors could not classify leaves no conflict entry, so an empty conflicts list
         * alone would call a marked-up file clean — the false clean this module must never give. The leftover
         * list is the second half of the question.
         */
        public boolean isClean() {
            return conflicts.isEmpty() && leftoverBlocks.isEmpty();
        }

        /**
         * True when there is nothing to report: no conflicts and no resolutions.
         * A report can carry resolutions without conflicts when it is assembled
         * directly, so both are consulted.
         */
        private boolean hasNothingToReport() {
            return conflicts.isEmpty() && resolutions.isEmpty();
        }

        /**
         * True when every detected conflict was resolved automatically and the
         * automatic resolutions are all independently applicable, so the file can
         * be written without any human involvement.
         */
        public boolean isFullyAutomatic() {
            return !isClean()
                && getReviewResolutions().isEmpty()
                && getManualResolutions().isEmpty()
                && getSuggestionResolutions().isEmpty()
                && getDeferredResolutions().isEmpty()
                && getAutoResolutions().size() == getIndependentlyApplicable().size();
        }

        /**
         * A per-conflict view of the outcome, naming the region and what happened
         * there. This is the form a reviewer needs: "lines 12-14 were merged
         * automatically; lines 40-52 need a decision".
         */
        public List<String> describeRegions() {
            List<String> lines = new ArrayList<>();
            for (ConflictResolution resolution : resolutions) {
                lines.add(resolution.getRegion() + " -> " + resolution.getKind()
                    + " (" + resolution.getType() + ")"
                    + (resolution.getVerification() == ConflictResolution.Verification.FAILED
                        ? " [verification failed]" : ""));
            }
            Collections.sort(lines);
            return lines;
        }

        /**
         * A short line summarising the outcome, suitable for a merge log.
         *
         * <p>Distinguishes <em>automatic</em> from <em>independently applicable</em>
         * on purpose: a caller reading the summary must not believe it can apply
         * an automatic resolution that a manual conflict overlaps.
         */
        public String summarize() {
            if (hasNothingToReport()) {
                // "no conflicts detected" would be a lie for a file whose markers are still on disk:
                // the blocks are there, detection simply classified nothing (2026-12-24, real merge).
                return leftoverBlocks.isEmpty()
                    ? filePath + ": no conflicts detected."
                    : filePath + ": no classified conflicts, but " + leftoverBlocks.size()
                        + " block(s) left marked: " + leftoverLineRange()
                        + " - no resolver recognised them.";
            }
            StringBuilder summary = new StringBuilder(filePath)
                .append(": ").append(conflicts.size()).append(" conflict(s) - ")
                .append(getAutoResolutions().size()).append(" auto (")
                .append(getIndependentlyApplicable().size()).append(" applicable), ")
                .append(getReviewResolutions().size()).append(" for review, ")
                .append(getManualResolutions().size()).append(" manual");
            if (!getDeferredResolutions().isEmpty()) {
                summary.append(", ").append(getDeferredResolutions().size()).append(" replayed");
            }
            if (!getSuggestionResolutions().isEmpty()) {
                summary.append(", ").append(getSuggestionResolutions().size()).append(" suggested");
            }
            if (!leftoverBlocks.isEmpty()) {
                summary.append(", ").append(leftoverBlocks.size()).append(" block(s) left marked (")
                    .append(leftoverLineRange()).append(")");
            }
            return summary.append('.').toString();
        }

        /** The leftover blocks' places, as one readable clause: "lines 10-15, line 29". */
        private String leftoverLineRange() {
            StringBuilder ranges = new StringBuilder();
            for (LeftoverBlock block : leftoverBlocks) {
                if (ranges.length() > 0) {
                    ranges.append(", ");
                }
                ranges.append(block.startLine() == block.endLine()
                    ? "line " + block.startLine()
                    : "lines " + block.startLine() + "-" + block.endLine());
            }
            return ranges.toString();
        }

        private List<ConflictResolution> byKind(ConflictResolution.ResolutionKind kind) {
            List<ConflictResolution> matching = new ArrayList<>();
            for (ConflictResolution resolution : resolutions) {
                if (resolution.getKind() == kind) {
                    matching.add(resolution);
                }
            }
            return matching;
        }

        @Override
        public String toString() {
            return summarize();
        }
    }
}
