// {@link com.codebuddy.merge.MergeFileTool} Fixes what it can in a conflict-marked file and extracts the rest as resolver fixtures.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;
import com.codebuddy.merge.jetbrains.text.TextCompare;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tool for a single file that carries git conflict markers: fix whatever
 * the existing resolvers can fix, and prepare everything they cannot as a
 * fixture for a new resolver.
 *
 * <h2>What a run does</h2>
 *
 * <ol>
 *   <li><b>Parse</b> the marked file into conflict blocks
 *       ({@link ConflictMarkerParser}), reconstructing the whole ours/theirs
 *       versions - and the base when the file uses the diff3 style or the
 *       repository's index still holds stage 1 ({@link RepositoryProbe}).</li>
 *   <li><b>Resolve</b> each block through the ordinary pipeline -
 *       {@link ConflictDetectionService} classifies it, the
 *       {@linkplain ConflictResolvers registry} resolves it, sticky decisions
 *       replay, and the {@link ResolutionVerifier} gate applies - exactly as
 *       {@link MergeConflictResolver} does for whole files.</li>
 *   <li><b>Apply</b> a block's replacement only when exactly one resolution
 *       covers it, it is {@code AUTO}, it passed the gate, and its code accounts
 *       for the whole block ({@link #coversBlock}) - a resolution that answers
 *       only part of a mixed block would silently drop the rest, so the block
 *       stays. A residual {@code STRUCTURAL_CHANGE} that another conflict on the
 *       same block subsumes is not counted here: it is still emitted and still
 *       reported, it just stops deciding ({@link #residualSubsumed}). Blocks are
 *       disjoint by construction, so the safe subset is per block. Nothing is
 *       written unless {@link Builder#applyFixes(boolean)} asked for it.</li>
 *   <li><b>Extract</b> every conflict that remains into a temporary fixture
 *       workspace ({@link ConflictFixtureWriter}): the three-way sources, the
 *       exact block, what each resolver said, and a copy of
 *       {@value FixtureAgentInstructions#FILE_NAME} - the instructions that
 *       bind an agent to anonymize the case before any of it may enter this
 *       codebase, and to re-verify the finished resolver on the original
 *       through {@link #reverify}.</li>
 * </ol>
 *
 * <h2>Privacy</h2>
 *
 * <p>The file belongs to a user, and its content is proprietary. The workspace
 * is therefore written to a temporary directory by default, carries a
 * {@code .gitignore} with {@code *} in it, and is the <em>only</em> place the
 * original conflict is copied to. Nothing from it ever enters this module's
 * sources, tests or fixtures except through the anonymization the workspace's
 * {@code AGENTS.md} prescribes.
 *
 * <h2>Use</h2>
 *
 * <pre>{@code
 * MergeFileTool.Result result = MergeFileTool.forFile(Path.of("src/main/java/com/example/Payment.java"))
 *     .applyFixes(true)
 *     .run();
 *
 * System.out.println(result.describe());
 * System.exit(result.exitCode());
 * }</pre>
 *
 * <p>A {@link #main} is provided for one-off runs; the class remains an
 * ordinary library type first, consistent with {@link MergeUtil}.
 */
public final class MergeFileTool {

    /** Default workspace root: a temporary directory, outside any repository. */
    public static final Path DEFAULT_FIXTURE_ROOT =
        Path.of(System.getProperty("java.io.tmpdir"), "merge-java-fixtures");

    private MergeFileTool() {
    }

    /**
     * What happened to one conflict block.
     */
    public enum Outcome {
        /** A single verified automatic resolution replaced the block. */
        APPLIED_AUTO,
        /** Both sides were identical, so either one replaced the block. */
        APPLIED_IDENTICAL_SIDES,
        /** <b>Applied by the indent rule</b> (quality plan Phase 4, decision D1): the two sides differ only in
         *  indentation — the same code under the run's comparison policy — so the block is replaced by the
         *  text of the side that re-indented, preserving the formatting change instead of flattening it back.
         *
         *  <p>Distinct from {@link #APPLIED_IDENTICAL_SIDES} because the sides are not byte-identical: the
         *  comparison that decided there was nothing to decide is a lenient one here, and the explanation
         *  says which side's text stands and why (including the tie-break when both sides re-indented
         *  differently, or the base is unknown and the re-indenting side cannot be told). */
        APPLIED_REINDENTED_SIDE,
        /** A decision recorded on an earlier run replaced the block (opt-in). */
        APPLIED_RECORDED_DECISION,
        /** Markers kept: a resolver produced an answer a human must confirm. */
        LEFT_REVIEW,
        /** Markers kept: no resolver could decide; fix paths describe the choices. */
        LEFT_MANUAL,
        /** Markers kept: the tool worked out an answer and offers it as a suggestion, which it never applies
         *  on its own (plan step 4.14). The markers stay until a person accepts it. */
        LEFT_SUGGESTION,
        /** <b>Applied from an accepted suggestion</b>: the answer came from the suggestion channel and a
         *  person accepted it, so the tool did not decide it.
         *
         *  <p>Distinct from {@link #APPLIED_AUTO} on purpose. A run's report must be able to say "three blocks
         *  were decided by the tool, two were applied from your accepted suggestions" — one merged "applied"
         *  count would claim credit the tool has not earned, and the difference is exactly what a reader needs
         *  in order to know how much of this merge they have already looked at. */
        APPLIED_SUGGESTION,
        /** Markers kept: this branch already recorded a decision; re-run with
         *  {@link Builder#applyRecordedDecisions(boolean)} to write it. */
        LEFT_DEFERRED,
        /** Markers kept: several automatic resolutions claimed the block and
         *  cannot be composed safely. */
        LEFT_MULTIPLE_AUTOMATIC,
        /** Markers kept: the one automatic resolution rewrites only part of the
         *  block - applying it would silently drop the rest. */
        LEFT_PARTIAL_RESOLUTION,
        /** <b>Applied in part</b>: the stretches a resolution settled were written into the file, and only the
         *  genuinely contested stretches keep their markers (plan step 4.22).
         *
         *  <p>A result shape the tool could not previously express, and it is deliberately <em>not</em> one of
         *  the {@code APPLIED_*} outcomes that count as applied: the file still carries conflict markers, so
         *  {@link Result#exitCode()} is non-zero and the block is still prepared as a fixture. What changed is
         *  that the answer the tool does have is no longer thrown away with the part it does not. */
        APPLIED_PARTIAL,
        /** Markers kept: the sides differ but detection recognised no type. */
        LEFT_UNCLASSIFIED
    }

    /**
     * The per-block result of a run.
     *
     * @param fixtureCase the case directory inside the workspace, or {@code null}
     *                    when no fixture was prepared for this block
     */
    public record BlockOutcome(int blockNumber, Region markerRegion, Outcome outcome,
                               ConflictType type, String explanation, Path fixtureCase) {

        boolean applied() {
            return outcome == Outcome.APPLIED_AUTO
                || outcome == Outcome.APPLIED_IDENTICAL_SIDES
                || outcome == Outcome.APPLIED_REINDENTED_SIDE
                || outcome == Outcome.APPLIED_RECORDED_DECISION;
        }

        /**
         * True when this block is done, whoever decided it.
         *
         * <p>Wider than {@link #applied()} by exactly the case that distinction exists for: a block applied
         * from an accepted suggestion is finished, and the tool still did not decide it. The exit status must
         * follow the first question, the report's tally the second.
         */
        boolean settled() {
            return applied() || outcome == Outcome.APPLIED_SUGGESTION;
        }

        @Override
        public String toString() {
            return "block " + blockNumber + " (" + markerRegion + "): " + outcome
                + (type == null ? "" : " " + type);
        }
    }

    /**
     * What a run did with one file.
     *
     * @param fixtureRunDir the workspace directory, or {@code null} when no
     *                      fixture was prepared (nothing left, or
     *                      {@link Builder#prepareFixtures(boolean)} off)
     * @param report        the file's {@link MergeConflictResolver.MergeReport}, or {@code null} when the
     *                      working tree carried no markers at all. Carried on the result so a folder-level
     *                      reviewer ({@link MergeReviewTool}) can aggregate per-file reports without writing
     *                      one report per file and reading them back.
     */
    public record Result(Path file, String reportedPath, String branchName, String baseSource,
                         boolean hadConflicts, boolean dryRun, boolean fileWritten,
                         List<BlockOutcome> outcomes, Path fixtureRunDir,
                         MergeConflictResolver.MergeReport report) {

        public Result {
            outcomes = List.copyOf(outcomes);
        }

        public int totalBlocks() {
            return outcomes.size();
        }

        public long appliedCount() {
            return outcomes.stream().filter(BlockOutcome::applied).count();
        }

        public long leftCount() {
            return totalBlocks() - appliedCount();
        }

        /**
         * True when no conflict block remains unapplied.
         */
        public boolean fullyResolved() {
            return outcomes.stream().allMatch(BlockOutcome::settled);
        }

        /**
         * The exit status a caller should use: non-zero while the file still
         * carries conflicts.
         */
        public int exitCode() {
            return fullyResolved() ? 0 : 1;
        }

        /**
         * A multi-line report of every block's fate, suitable for a console.
         */
        public String describe() {
            StringBuilder text = new StringBuilder();
            if (!hadConflicts) {
                return file + ": no conflict markers found; nothing to do.";
            }
            text.append(file).append(": ").append(totalBlocks()).append(" conflict block(s) - ")
                .append(appliedCount()).append(" applied, ").append(leftCount()).append(" left");
            if (dryRun && appliedCount() > 0) {
                text.append(" [dry run, file not written]");
            }
            text.append(".\n");
            for (BlockOutcome outcome : outcomes) {
                text.append("  ").append(outcome).append(" - ").append(outcome.explanation());
                if (outcome.fixtureCase() != null) {
                    text.append("\n      fixture: ").append(outcome.fixtureCase());
                }
                text.append('\n');
            }
            if (fixtureRunDir != null) {
                text.append("  fixture workspace: ").append(fixtureRunDir).append('\n')
                    .append("      read ")
                    .append(fixtureRunDir.resolve(FixtureAgentInstructions.FILE_NAME))
                    .append(" before working with it: the contents are proprietary,\n")
                    .append("      and only the anonymized fixture it prescribes may enter a repository.\n");
            }
            boolean deferred = outcomes.stream()
                .anyMatch(outcome -> outcome.outcome() == Outcome.LEFT_DEFERRED);
            if (deferred) {
                text.append("  a decision recorded on an earlier run applies to at least one")
                    .append(" block; re-run with applyRecordedDecisions(true) to write it.\n");
            }
            if (dryRun && appliedCount() > 0) {
                text.append("  re-run with applyFixes(true) to write the file.\n");
            } else if (fileWritten) {
                text.append("  file written.\n");
            }
            return text.toString();
        }
    }

    /**
     * The verdict of re-running a candidate resolver against an original
     * fixture case - the last step of the loop the workspace's
     * {@code AGENTS.md} prescribes.
     *
     * @param viable true when the resolver produced applicable code: kind
     *               {@code AUTO} (applies without asking) or {@code REVIEW}
     *               (applies once a human confirms)
     */
    public record Reverification(ConflictType conflictType,
                                 ConflictResolution.ResolutionKind kind,
                                 boolean viable, String resolvedCode, String explanation) {
    }

    /**
     * Start configuring a run for one conflict-marked file.
     */
    public static Builder forFile(Path file) {
        return new Builder(file);
    }

    /**
     * Builder for {@link MergeFileTool} runs.
     *
     * <p>Dry by default, like {@link MergeWorkflow}: a run analyses and prepares
     * fixtures, and writes to the source file only when
     * {@link #applyFixes(boolean)} says so.
     */
    public static final class Builder {

        private final Path file;
        private boolean applyFixes;
        private boolean applyRecordedDecisions;
        private boolean prepareFixtures = true;
        private Path fixtureRoot = DEFAULT_FIXTURE_ROOT;
        private String branchName;
        private Path historyPath;

    /**
     * Where to write the report the review page renders ({@code --report}). The page is the reason this
     * exists: a conflict file is the one case where a reviewer needs the three sides of each block, and
     * without this the page had no way to be pointed at a single file.
     */
    private Path reportPath;

    /**
     * The decisions a reviewer exported from the review page ({@code --decisions}), recorded into this
     * branch's store before the file is analysed, so the very run that records them also applies them.
     */
    private Path decisionsFile;
        private Boolean inMemoryOnly;
        private TypeContext typeContext;
        private List<Path> classpath = List.of();
        private MergeConflictResolver resolver;
        private ConflictDetectionService detector;
        /**
         * The proposer escalated conflicts may be handed to — the review sets it from the repository's
         * {@code merge-config.json} structure scripts ({@link ScriptProposer}); null leaves the run exactly
         * as it was before scripts existed.
         */
        private ConflictProposer proposer;
    private ComparisonPolicy whitespacePolicy = ComparisonPolicy.TRIM_WHITESPACES;

        private Builder(Path file) {
            this.file = Objects.requireNonNull(file, "file");
        }

        /**
         * Write the resolved blocks back to the file. Off by default: a dry run
         * reports what would change and still prepares the fixture workspace.
         */
        public Builder applyFixes(boolean applyFixes) {
            this.applyFixes = applyFixes;
            return this;
        }

        /**
         * Also write blocks whose resolution was replayed from this branch's
         * recorded decisions. Off by default, matching {@link MergeWorkflow}:
         * a replayed preference decision is surfaced, not silently applied.
         */
        public Builder applyRecordedDecisions(boolean applyRecordedDecisions) {
            this.applyRecordedDecisions = applyRecordedDecisions;
            return this;
        }

        /**
         * Prepare the fixture workspace for the conflicts that remain. On by
         * default; switch off for a pure report.
         */
        public Builder prepareFixtures(boolean prepareFixtures) {
            this.prepareFixtures = prepareFixtures;
            return this;
        }

        /**
         * Where fixture workspaces are created. Defaults to a temporary
         * directory ({@link #DEFAULT_FIXTURE_ROOT}), deliberately outside any
         * repository; every workspace additionally carries a {@code .gitignore}
         * with {@code *} in it.
         */
        public Builder fixtureRoot(Path fixtureRoot) {
            this.fixtureRoot = Objects.requireNonNull(fixtureRoot, "fixtureRoot");
            return this;
        }

        /**
         * The branch whose history is consulted. Defaults to the repository's
         * current branch when the file is inside one, else {@code "unknown"}.
         */
        /** Write the review page's input for this file to {@code target}. */
    public Builder reportPath(Path target) {
        this.reportPath = target;
        return this;
    }

    /**
     * Record the decisions a reviewer exported from the review page, then apply them.
     *
     * <p>Recording happens before the analysis, because the store is read while resolving: a decision that
     * arrives with this run must be visible to it. Choosing a decisions file therefore implies
     * {@link #applyRecordedDecisions(boolean)} — a reviewer who picked an answer wants it used.</p>
     */
    public Builder decisionsFile(Path decisions) {
        this.decisionsFile = decisions;
        this.applyRecordedDecisions = true;
        return this;
    }

    public Builder branchName(String branchName) {
            this.branchName = branchName;
            return this;
        }

        /**
         * Where decisions are recorded and replayed from. Defaults, for a file
         * inside a repository, to
         * {@code <repoRoot>/.jcodebuddy/merge-history/<branch>} - the same
         * history {@link MergeWorkflow} uses, so both tools share one memory.
         */
        public Builder historyPath(Path historyPath) {
            this.historyPath = historyPath;
            return this;
        }

        /**
         * Keep every decision in memory. Defaults to in-memory for a file
         * outside any repository (there is no branch whose history could
         * legitimately be written), and to persistent history inside one.
         */
        public Builder inMemoryOnly(boolean inMemoryOnly) {
            this.inMemoryOnly = inMemoryOnly;
            return this;
        }

        /**
         * Supply the context resolvers need to resolve types. Defaults to the
         * runtime classpath rooted at the file's source root, which resolves
         * JDK types - the same default {@link MergeWorkflow} uses.
         *
         * <p>That default cannot resolve the merged project's <em>own</em> types, so a
         * conflict whose declarations are project types escalates with
         * {@link TypeChangeConflictResolver#UNRESOLVED_WARNING} rather than being decided:
         * nothing is guessed from a name, and the resolution says why. Pass a classpath
         * covering those types to have such pairs decided.
         */
        public Builder typeContext(TypeContext typeContext) {
            this.typeContext = typeContext;
            return this;
        }

        /**
         * The compile classpath of the project the file belongs to, which is what lets a
         * conflict about the project's own types be decided instead of escalated.
         *
         * <p><strong>Added to</strong> the JVM's own classpath rather than replacing it
         * ({@link TypeContext#withRuntimeClasspathAnd}), because the platform lives there:
         * a parser given only these entries resolves {@code java.util} no better than it
         * resolves the project, so a replacing flag would make "resolve my types" mean
         * "stop resolving everything else".
         *
         * <p>The single-file path always resolves with a classpath — this one, or the
         * runtime default. It never uses {@code TypeChangeConflictResolver}'s degraded,
         * no-context mode: that exists for a library caller who has no classpath to give,
         * and it is not a state a tool that can be told the classpath should be in.
         *
         * <p>Ignored when an explicit {@link #typeContext(TypeContext)} is set, since that
         * carries its own.
         *
         * @param entries classpath entries — directories of compiled classes or jars
         */
        public Builder classpath(List<Path> entries) {
            this.classpath = entries == null ? List.of() : List.copyOf(entries);
            return this;
        }

        /**
         * Replace the orchestrator wholesale, for callers that need custom
         * resolvers. When set, {@link #branchName}, {@link #historyPath},
         * {@link #inMemoryOnly} and {@link #typeContext} no longer affect
         * resolution (they still label the report and fixtures).
         */
        public Builder resolver(MergeConflictResolver resolver) {
            this.resolver = resolver;
            return this;
        }

        /**
         * Replace the detection service, for callers extending detection.
         */
        public Builder detector(ConflictDetectionService detector) {
            this.detector = detector;
            return this;
        }

        /**
         * The proposer escalated conflicts are offered to (plan step 4.4's seam): a proposal arrives as one
         * more fix path and one suggestion, verified as if automatic, never as an automatic resolution.
         */
        public Builder proposer(ConflictProposer proposer) {
            this.proposer = proposer;
            return this;
        }

        /**
         * Compare the sides under a whitespace policy (unified plan step 4.10).
         *
         * <p>The choice is what decides whether a re-indented region is a conflict. Under
         * {@link ComparisonPolicy#DEFAULT} it is — the indentation is content — and under
         * {@link ComparisonPolicy#IGNORE_WHITESPACES} it is not. {@code TRIM_WHITESPACES} sits between
         * them: a line's edges are ignored, its interior is not.
         *
         * <p>Defaults to {@link ComparisonPolicy#TRIM_WHITESPACES}, the behaviour this tool had before the
         * policy was a choice, so a caller that does not ask gets what it used to.
         */
        public Builder whitespacePolicy(ComparisonPolicy whitespacePolicy) {
            this.whitespacePolicy = whitespacePolicy;
            return this;
        }

        /** The policy this run compares under; never {@code null}. */
        public ComparisonPolicy whitespacePolicy() {
            return whitespacePolicy == null ? ComparisonPolicy.TRIM_WHITESPACES : whitespacePolicy;
        }

        public MergeFileTool.Result run() {
            return execute(this);
        }
    }

    // --------------------------------------------------------------------- run

    /**
     * Stamp the base file's lines onto every detected conflict, when a base was available at all.
     * The base file — the diff3 base section, or mid-merge the git index's stage-1 entry — is
     * compiler-free evidence: it answers "did this line already exist" for a resolver that must not
     * guess (see {@link Conflict#withBaseEvidence}). Detection itself never sees it; the stamping
     * happens here because this is the one run that probes the repository.
     */
    private static List<Conflict> withBaseEvidence(List<Conflict> detected,
                                                   java.util.List<String> baseFileLines) {
        if (baseFileLines == null) {
            return detected;
        }
        List<Conflict> stamped = new ArrayList<>(detected.size());
        for (Conflict conflict : detected) {
            stamped.add(conflict.withBaseEvidence(baseFileLines));
        }
        return stamped;
    }

    /**
     * Retype the blocks whose base evidence proves a removal. A {@link ConflictType#ONE_SIDE_ADD}
     * block whose inserted lines' identity the base file already carried is not an insertion the
     * removing branch never saw: it is content the removing branch removed here (possibly moving it
     * to another file) while the other kept it. Detection names it the block-local way because
     * detection never sees the base file; this pass, after the stamp and before resolution, is the
     * one place both readings are available, so the report stops telling an addition story about a
     * removal.
     */
    static List<Conflict> reclassifyRemovals(List<Conflict> detected) {
        List<Conflict> reclassified = new ArrayList<>(detected.size());
        boolean changed = false;
        for (Conflict conflict : detected) {
            Conflict next = reclassifyRemoval(conflict);
            changed = changed || next != conflict;
            reclassified.add(next);
        }
        return changed ? reclassified : detected;
    }

    /**
     * The reclassification of one block: retyped when the base evidence proves the removal, left
     * exactly as detected otherwise. The evidence is the insertion's <em>identity</em> - its first
     * significant line, a member's declaration or a statement's head - being carried by the base
     * file. A coincidental body line elsewhere in the file is not that evidence, which is why the
     * identity rule, not the one-sided resolver's any-line guard, drives the retype.
     */
    static Conflict reclassifyRemoval(Conflict conflict) {
        if (conflict.getType() != ConflictType.ONE_SIDE_ADD || conflict.getBaseFileLines() == null) {
            return conflict;
        }
        Optional<OneSideAddConflictResolver.OneSideAdd> shape = OneSideAddConflictResolver.of(
            conflict.getBaseCode(), conflict.getBranch1Code(), conflict.getBranch2Code());
        if (shape.isEmpty()) {
            return conflict;
        }
        List<String> inserted = shape.get().inserted();
        if (!DeleteVsKeepConflictResolver.identityCarried(conflict.getBaseFileLines(), inserted)) {
            return conflict;
        }
        return conflict
            .withType(ConflictType.DELETE_VS_KEEP)
            .withDescription(DeleteVsKeepConflictResolver.describeEvidence(
                conflict.getBaseFileLines(), inserted));
    }

    /**
     * Stamp the prepared moves onto this file's detected conflicts. The manifest
     * ({@code .jcodebuddy/merge-prep.json}) was written by {@link MovePreparer} before the merge
     * was kicked off, from the human-authored move map; this pass is the one place a prepared
     * entry is tied back to the block it explains, so resolvers never have to know how the
     * manifest was located. Same posture as {@link #withBaseEvidence}: a missing or unreadable
     * manifest means preparation did not run, never a failed run.
     */
    static List<Conflict> withMovePreparation(List<Conflict> detected,
                                              MovePreparer.Manifest manifest) {
        if (manifest == null || manifest.preparations() == null
            || manifest.preparations().isEmpty()) {
            return detected;
        }
        List<Conflict> stamped = new ArrayList<>(detected.size());
        boolean changed = false;
        for (Conflict conflict : detected) {
            MovePreparation preparation = matchPreparation(manifest, conflict);
            changed = changed || preparation != null;
            Conflict withEntry = preparation == null ? conflict
                : conflict.withMovePreparation(preparation);
            // The block is the unit the reviewer decides on: one removal-vs-keep block can cover
            // dozens of moved members, so beside the single entry the block carries the whole
            // declaration's tally and the changes preparation left behind. Null when no entry
            // covers this file: the honest "the map says nothing here".
            if (withEntry.getType() == ConflictType.DELETE_VS_KEEP) {
                MoveBlockSummary summary = blockSummary(manifest, withEntry);
                if (summary != null) {
                    withEntry = withEntry.withMoveBlockSummary(summary);
                    changed = true;
                }
            }
            stamped.add(withEntry);
        }
        return changed ? stamped : detected;
    }

    /**
     * The block-level tally of every manifest entry declaring this conflict's file: how many left,
     * how many the preparation placed, how many of those carry a destination patch, and the
     * entries it could not place with the changes the other side made inside them. Null when no
     * entry covers the file.
     */
    static MoveBlockSummary blockSummary(MovePreparer.Manifest manifest, Conflict conflict) {
        int declared = 0;
        int prepared = 0;
        int withPatch = 0;
        String from = null;
        String to = null;
        List<MoveBlockSummary.Unprepared> unprepared = new ArrayList<>();
        for (MovePreparation entry : manifest.preparations()) {
            if (!conflict.getFilePath().equals(entry.from())) {
                continue;
            }
            declared++;
            from = entry.from();
            to = entry.to();
            if (entry.isPrepared()) {
                prepared++;
                if (entry.hasDestinationEdit()) {
                    withPatch++;
                }
            } else {
                unprepared.add(new MoveBlockSummary.Unprepared(entry.name(), entry.status().name(),
                    entry.reason(), entry.theirChangeRanges()));
            }
        }
        return declared == 0 ? null
            : new MoveBlockSummary(from, to, declared, prepared, withPatch, List.copyOf(unprepared));
    }

    /**
     * The prepared entry this conflict belongs to, or {@code null}: an entry whose source path is
     * this conflict's file and whose member name one of the block's sides carries - or, for a
     * retyped removal-vs-keep block, the entry for that path, because the block itself is the
     * shape the preparation explains. File entries have no block of their own and never match
     * here; they travel in the manifest for the reviewer to apply at the destination.
     */
    static MovePreparation matchPreparation(MovePreparer.Manifest manifest, Conflict conflict) {
        for (MovePreparation entry : manifest.preparations()) {
            if (!entry.isPrepared() || "file".equals(entry.kind())) {
                continue;
            }
            if (!entry.from().equals(conflict.getFilePath())) {
                continue;
            }
            if (conflict.getType() == ConflictType.DELETE_VS_KEEP) {
                return entry;
            }
            String name = entry.name();
            if (name != null && (mentions(conflict.getBranch1Code(), name)
                || mentions(conflict.getBranch2Code(), name)
                || mentions(conflict.getBaseCode(), name))) {
                return entry;
            }
        }
        return null;
    }

    /** True when one of the side's lines carries the member name. */
    private static boolean mentions(String side, String name) {
        if (side == null || side.isBlank()) {
            return false;
        }
        for (String line : side.split("\n", -1)) {
            if (line.contains(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The manifest this file's run may stamp, loaded best-effort from the repository root: no
     * repository, no manifest, or an unreadable one all mean "no preparation ran", never a
     * failed run - the same posture as {@link RepositoryProbe}.
     */
    private static MovePreparer.Manifest moveManifest(RepositoryProbe.Findings findings) {
        MovePreparer.Manifest empty = new MovePreparer.Manifest(null, null, null, List.of());
        if (findings == null || !findings.repositoryFound() || findings.repositoryRoot() == null) {
            return empty;
        }
        try {
            return MovePreparer.loadManifest(findings.repositoryRoot());
        } catch (java.io.IOException e) {
            System.err.println("could not read the move manifest "
                + findings.repositoryRoot().resolve(MovePreparer.MANIFEST_RELATIVE_PATH)
                + ": " + e.getMessage());
            return empty;
        }
    }

    /**
     * A count-like constant declaration: group 1 is the name, and only count-like names match -
     * {@code COUNT}, {@code SIZE}, {@code TOTAL}, {@code NUM_*}, {@code *_COUNT}. The value must
     * be a bare integer terminated by a semicolon, so a block that merely mentions a count-like
     * name in a comment or an expression does not match.
     */
    private static final Pattern COUNT_LIKE_DECLARATION = Pattern.compile(
        "^\\s*(?:(?:public|protected|private)\\s+)?(?:static\\s+final|final\\s+static)\\s+"
            + "[A-Za-z_$][\\w$.<>\\[\\],\\s?]*\\s+(COUNT|SIZE|TOTAL|NUM_[A-Z0-9_]+|[A-Z0-9_]+_COUNT)\\s*=\\s*\\d+\\s*;");

    /**
     * The count-constant coupling of a file's blocks, keyed by the role block's number: which
     * numbered-role-sequence block has exactly one count-like sibling block, and what that sibling
     * declares. This is the enrichment seam for cross-block constant merges - the same posture as
     * {@link Conflict#withBaseEvidence} and the PARAM_ADD facts: detection never sees it.
     *
     * <p>The scan runs over the blocks' own slices before the per-block loop, because detection -
     * and with it resolution - runs per block: a block cannot see its siblings, and the resolver
     * inside one cannot name the constant another block carries. A role block is stamped only when
     * <b>exactly one</b> other block declares a count-like constant with the same name on both
     * sides; no sibling, or two candidates, leaves the conflict unstamped, and the role resolution
     * describes the implied count in its explanation instead of targeting a block.
     */
    static Map<Integer, CountConstant> countConstantCoupling(
            List<ConflictMarkerParser.Block> blocks) {
        Map<Integer, CountConstant> coupling = new LinkedHashMap<>();
        for (ConflictMarkerParser.Block role : blocks) {
            if (ConstantAddConflictResolver.roleConstantsIn(role.ours()).isEmpty()
                || ConstantAddConflictResolver.roleConstantsIn(role.theirs()).isEmpty()) {
                continue;  // not one numbered role sequence on both sides
            }
            CountConstant sibling = countSiblingOf(blocks, role);
            if (sibling != null) {
                coupling.put(role.number(), sibling);
            }
        }
        return coupling;
    }

    /**
     * The one count-like sibling of a role block, or {@code null} when there is none or more than
     * one candidate - an ambiguous sibling is described, never guessed. The declaration stamped is
     * branch 1's raw line: branch 1 is the backbone of the role merge, so the sibling's own style
     * survives the re-valuing.
     */
    private static CountConstant countSiblingOf(List<ConflictMarkerParser.Block> blocks,
                                                ConflictMarkerParser.Block role) {
        CountConstant found = null;
        for (ConflictMarkerParser.Block candidate : blocks) {
            if (candidate.number() == role.number()) {
                continue;
            }
            String name = singleCountLikeName(candidate.ours(), candidate.theirs());
            if (name == null) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = new CountConstant(name, candidate.markerRegion(),
                countDeclarationLine(candidate.ours(), name));
        }
        return found;
    }

    /**
     * The one count-like name both sides of the block declare, or {@code null} when the sides
     * disagree on the name or declare more than one.
     */
    private static String singleCountLikeName(String ours, String theirs) {
        Set<String> ourNames = countLikeNames(ours);
        return ourNames.size() == 1 && ourNames.equals(countLikeNames(theirs))
            ? ourNames.iterator().next()
            : null;
    }

    private static Set<String> countLikeNames(String slice) {
        Set<String> names = new LinkedHashSet<>();
        for (String rawLine : slice.split("\n")) {
            Matcher declaration = COUNT_LIKE_DECLARATION.matcher(rawLine);
            if (declaration.find()) {
                names.add(declaration.group(1));
            }
        }
        return names;
    }

    /** Branch 1's raw declaration line of the count constant, or {@code ""} when none can be found. */
    private static String countDeclarationLine(String ours, String name) {
        for (String rawLine : ours.split("\n")) {
            Matcher declaration = COUNT_LIKE_DECLARATION.matcher(rawLine);
            if (declaration.find() && declaration.group(1).equals(name)) {
                return rawLine;
            }
        }
        return "";
    }

    /**
     * Stamp the file-level count-constant coupling onto the block's CONSTANT_ADD conflicts, so
     * their resolver can target the sibling count block. Non-CONSTANT_ADD conflicts travel
     * unchanged, and the stamped list is the single assignment of {@code detected}: the
     * resolution lambda below captures it, so it must stay effectively final.
     */
    private static List<Conflict> withCountCoupling(List<Conflict> detected, CountConstant coupledCount) {
        if (coupledCount == null) {
            return detected;
        }
        List<Conflict> stamped = new ArrayList<>(detected.size());
        for (Conflict conflict : detected) {
            stamped.add(conflict.getType() == ConflictType.CONSTANT_ADD
                ? conflict.withCountConstant(coupledCount)
                : conflict);
         }
         return stamped;
     }

    /**
     * Collect the targeted effects of the resolutions this block's applied decision carries. The
     * carrying block produced a replacement, so its answer is being applied in this run, and a
     * targeted effect travels with it: the effect's code and the target's region are what the
     * sibling block receives.
     *
     * <p>The premise guard: an effect was computed from the answer the resolver computed, so an
     * accepted-but-edited decision - the offered code and the applied code differ - leaves the
     * effect descriptive and the reviewer owns the sibling block. A replayed recorded decision
     * carries no suggestion of its own: the recorded answer IS what the reviewer accepted, and
     * the page drops effects from the export when the accepted code is no longer the offered
     * answer, so the guard holds across the round trip too.
     */
    private static void collectAppliedEffects(BlockDecision decision, int blockNumber,
                                              Map<Region, Integer> blockNumberByRegion,
                                              Map<Integer, ResolutionEffect> incomingEffects) {
        for (ConflictResolution resolution : decision.resolutions()) {
            if (!appliedAnswerIsTheComputedOne(resolution)) {
                continue;
            }
            for (ResolutionEffect effect : resolution.getEffects()) {
                if (!effect.isTargeted() || !effect.carriesCode()) {
                    continue;
                }
                Integer target = blockNumberByRegion.get(effect.targetRegion());
                if (target != null && target != blockNumber) {
                    incomingEffects.put(target, effect);
                }
            }
        }
    }

    /**
     * True when the resolution's own computed answer is what got applied: a suggestion accepted
     * as offered (the offered code and the applied code are the same text), or a resolution
     * carrying no suggestion at all - the recorded-decision replay's shape, where the recorded
     * answer is the person's accepted one.
     */
    private static boolean appliedAnswerIsTheComputedOne(ConflictResolution resolution) {
        if (!resolution.hasSuggestion()) {
            return true;
        }
        String offered = resolution.getSuggestion().code();
        return offered != null && !offered.isBlank()
            && offered.equals(resolution.getResolvedCode());
    }

    /**
     * The target block's own resolution, reconciled with the effect that resolved it: the value
     * the file now carries becomes the resolution's answer, in the shape the module already uses
     * for a block a person's decision applied (an answer carrying the provenance of what proved
     * it), with the supersession stated. The suggestion itself stays - its provenance and its
     * own offered answer are the record of what this block's resolver computed before the effect
     * superseded it.
     */
    private static ConflictResolution reconciledWithEffect(ConflictResolution held,
                                                           ResolutionEffect effect) {
        return ConflictResolution.copyOf(held)
            .kind(ConflictResolution.ResolutionKind.AUTO)
            .resolvedCode(effect.newCode())
            .explanation(held.getExplanation()
                + " [resolved by a cross-block effect of an applied decision: "
                + effect.description() + "]")
            .build();
    }

    private static Result execute(Builder builder) {
        Path file = builder.file;
        String text = read(file);
        ConflictMarkerParser.ParsedFile parsed = ConflictMarkerParser.parse(text);
        if (!parsed.hasConflicts()) {
            return new Result(file, reportPathOf(file, null), "unknown", "none",
                false, !builder.applyFixes, false, List.of(), null, null);
        }

        RepositoryProbe.Findings findings = RepositoryProbe.probe(file);
        String reportedPath = reportPathOf(file, findings);
        String branchName = builder.branchName != null
            ? builder.branchName
            : findings.branchName() != null ? findings.branchName() : "unknown";
        Optional<String> diff3Base = parsed.baseVersion();
        String baseText = diff3Base.orElse(findings.stagedBase());
        String baseSource = diff3Base.isPresent()
            ? "diff3"
            : findings.hasStagedBase() ? "git-index-stage-1" : "none";
        // The base FILE's lines (not the block's slice): evidence a resolver can check an
        // "addition" against without a compiler — git's index knows what the merge base carried.
        java.util.List<String> baseFileLines = baseText == null
            ? null
            : List.of(baseText.split("\n", -1));

        TypeContext typeContext = builder.typeContext != null
            ? builder.typeContext
            : builder.classpath.isEmpty()
                ? TypeContext.withRuntimeClasspath(guessSourceRoot(file))
                : TypeContext.withRuntimeClasspathAnd(guessSourceRoot(file), builder.classpath);
        ComparisonPolicy whitespace = builder.whitespacePolicy();
        ConflictDetectionService detector = builder.detector != null
            ? builder.detector
            : new ConflictDetectionService();
          // Before the resolver exists: the store is read while resolving, so a decision exported from the
          // review page has to be recorded first for this run to apply it.
          if (builder.decisionsFile != null) {
              Path history = historyPathFor(builder, findings, branchName);
              try {
                  DecisionRecorder.Result recorded =
                      DecisionRecorder.record(builder.decisionsFile, history, branchName);
                  if (recorded.recorded() == 0) {
                      System.err.println("no decisions were recorded from " + builder.decisionsFile
                          + ": " + String.join("; ", recorded.problems()));
                  throw new IllegalStateException("no decisions were recorded from "
                      + builder.decisionsFile + ": "
                      + String.join("; ", recorded.problems()));
                  }
                  System.out.println(recorded.describe());
                  recorded.problems().forEach(problem ->
                      System.out.println("  refused: " + problem));
              } catch (java.io.IOException | RuntimeException failure) {
                  System.err.println("could not read the decisions file " + builder.decisionsFile
                      + ": " + failure.getMessage());
                  throw new IllegalStateException("could not read the decisions file "
                      + builder.decisionsFile + ": " + failure.getMessage(), failure);
              }
          }

          MergeConflictResolver resolver = builder.resolver != null
              ? builder.resolver
              : defaultResolver(builder, findings, branchName, typeContext);

        List<BlockOutcome> outcomes = new ArrayList<>();


        // Everything this file produced, in block order: the report the review page renders is built from


        // these, as one MergeReport for the file.


        List<Conflict> reportedConflicts = new ArrayList<>();

        // Blocks the run left marked that detection could not classify: no conflict entry exists for
        // them, so without this list the report would call the file clean while its markers were still
        // on disk (observed 2026-12-24 on a real merge, sample-repo: two LEFT_UNCLASSIFIED blocks,
        // report saying "no conflicts detected").
        List<MergeConflictResolver.MergeReport.LeftoverBlock> leftoverBlocks = new ArrayList<>();

        List<ConflictResolution> reportedResolutions = new ArrayList<>();
        List<MergeConflictResolver.MergeReport.ResolutionBinding> reportedBindings = new ArrayList<>();
        List<ConflictState> reportedStates = new ArrayList<>();
        List<ConflictFixtureWriter.FixtureCase> cases = new ArrayList<>();
        List<Integer> fixtureBlocks = new ArrayList<>();
        Map<Integer, List<String>> replacements = new LinkedHashMap<>();

        // The count-constant coupling of this file, computed before the loop because detection and
        // resolution run per block: only this file-level view can see that the role block's count
        // sibling lives in another block (see countConstantCoupling).
        Map<Integer, CountConstant> countCoupling = countConstantCoupling(parsed.blocks());

        // The prepared moves this file's blocks may belong to, loaded once from the repository
        // root before the loop: the manifest MovePreparer wrote before the merge was kicked off,
        // from the human-authored move map. Read best-effort, like the repository probe: a missing
        // manifest means no preparation ran, and the run continues exactly as it would have.
        MovePreparer.Manifest moveManifest = moveManifest(findings);

        // The lookups a cross-block effect applied in one block needs: the block number a target
        // region names, where each block's reported resolutions live (for reconciling a target's
        // own answer), and the effects collected from applied blocks as the loop goes.
        Map<Region, Integer> blockNumberByRegion = new LinkedHashMap<>();
        for (ConflictMarkerParser.Block block : parsed.blocks()) {
            blockNumberByRegion.put(block.markerRegion(), block.number());
        }
        Map<Integer, List<Integer>> resolutionsByBlock = new LinkedHashMap<>();
        Map<Integer, ResolutionEffect> incomingEffects = new LinkedHashMap<>();

        for (ConflictMarkerParser.Block block : parsed.blocks()) {
            String baseSlice = block.hasBase() ? block.base() : "";
            // The count-constant coupling the file-level scan found is stamped onto the block's
            // CONSTANT_ADD conflicts here, beside the base-evidence stamp: the resolver reads it
            // when it merges a role sequence and needs to target the sibling count block.
            List<Conflict> detected = withMovePreparation(
                reclassifyRemovals(withCountCoupling(
                    withBaseEvidence(detector.detect(
                        reportedPath, baseSlice, block.ours(), block.theirs(), typeContext,
                        block.hasBase(), whitespace), baseFileLines),
                    countCoupling.get(block.number()))),
                moveManifest);
            // reclassifyRemovals sits above the stamps because it reads exactly those two pieces of
            // evidence (the base file, the count coupling is irrelevant to it) and its output - a
            // retyped block - is what resolution and the report must see. withMovePreparation sits
            // above it because the stamp matches the RETYPED shape: the manifest explains the
            // removal the reclassification proved, and the resolver reads the preparation off the
            // same list resolution does, so the indices stay aligned.
            // The detector works on this block's slices, so a conflict's region is relative to the BLOCK. A reader
            // of the report is looking at the FILE, so the block's own region is stamped instead. That is also the
            // only thing that groups the conflicts sharing a block - and the page reads per block, because this
            // tool will not compose several conflicts of one block into a single answer.
            List<Conflict> conflicts = new ArrayList<>(detected.size());
            for (Conflict conflict : detected) {
                conflicts.add(conflict.withRegion(block.markerRegion()));
            }
            // Resolve in tier order over a working set, so a conflict a stronger claim settles reliably is
            // never handed to a weaker resolver at all (plan step 4.19). The pass is built from `detected`,
            // whose regions are the detector's own: `conflicts` above carries the block's region so the
            // report can name it, and that stamp would make every conflict appear to cover every other.
            TieredResolution.Result tiered = TieredResolution.resolve(
                detected, block.markerRegion(), resolver.getResolvers(),
                (index, conflict) -> reattached(resolver.resolve(detected.get(index)),
                    conflicts.get(index), whitespace));
            List<ConflictResolution> resolutions = tiered.claims();
            // A conflict another claim settled has no claim of its own - nothing was asked about it - so it
            // is absent from everything a reader or a fixture sees.
            List<ConflictResolution> present = resolutions.stream()
                .filter(resolution -> resolution != null)
                .toList();
            // The claims are sparse by design: a conflict settled by another claim was never
            // asked about and has no claim of its own. Preserve each surviving claim's original
            // index in the report's conflict list before the nulls disappear.
            int conflictBase = reportedConflicts.size();
            for (int index = 0; index < resolutions.size(); index++) {
                ConflictResolution resolution = resolutions.get(index);
                if (resolution != null) {
                    reportedBindings.add(new MergeConflictResolver.MergeReport.ResolutionBinding(
                        conflictBase + index, resolution));
                }
            }

            // A residual with nothing of its own to say must not veto a block that
            // another conflict already resolves. Read from `detected`, not from
            // `conflicts`: stamping the block's file region onto every conflict above is
            // what a report needs, and is exactly what erases the evidence this reads.
            boolean residualSubsumed = residualSubsumed(detected, resolutions, block);

            reportedConflicts.addAll(conflicts);

            // What became of each of them, in the same order. A settled conflict has no claim of its own, so
            // this is the only place in the report where it appears (plan step 4.20, DEC-046 clause 7).
            for (ResolutionPass.LiveConflict live : tiered.pass().all()) {
                reportedStates.add(live.state());
            }


            int resolutionBase = reportedResolutions.size();
            reportedResolutions.addAll(present);
            List<Integer> resolutionIndexes = new ArrayList<>(present.size());
            for (int offset = 0; offset < present.size(); offset++) {
                resolutionIndexes.add(resolutionBase + offset);
            }
            resolutionsByBlock.put(block.number(), resolutionIndexes);



            BlockDecision decision = decide(block, conflicts, detected, resolutions,
                builder.applyRecordedDecisions, residualSubsumed, whitespace);
            if (decision.replacement() != null && containsMarker(decision.replacement())) {
                // A replacement still carrying markers would re-open a conflict
                // while claiming to fix it: leave the block and say why.
                decision = new BlockDecision(Outcome.LEFT_MANUAL, decision.type(),
                    "The proposed resolution still contains conflict markers, so the block "
                        + "was left for a human.", null, false, present);
            }
            if (!tiered.removals().isEmpty()) {
                // A removed conflict leaves no other trace in the report, and "this tier had nothing to
                // say" must not read like "this tier was never asked" (DEC-046 clause 7).
                decision = new BlockDecision(decision.outcome(), decision.type(),
                    decision.explanation() + " " + removalNote(tiered.removals()),
                    decision.replacement(), decision.fixtureCase(), decision.resolutions());
            }
            if (decision.replacement() == null && decision.outcome() != Outcome.APPLIED_PARTIAL
                && decision.outcome() != Outcome.LEFT_REVIEW) {
                // The block stays, and part of it may still be known. Composing the settled stretches into it
                // is what turns "leave the whole block" into "apply what is known and mark what is not"
                // (plan step 4.22). The triggers are the outcomes that keep the block: a partly answering
                // resolution, a manual block, and one detection could not classify. A refusal leaves the
                // decision exactly as it was.
                decision = composePartial(decision, block, detected, tiered, whitespace);
            }
            if (decision.replacement() != null) {
                replacements.put(block.number(), splitReplacement(decision.replacement()));
                collectAppliedEffects(decision, block.number(), blockNumberByRegion, incomingEffects);
            }

            if (builder.prepareFixtures && decision.fixtureCase()) {
                cases.add(new ConflictFixtureWriter.FixtureCase(
                    caseName(block, conflicts), reportedPath, decision.type(),
                    decision.description(conflicts),
                    block.startLine(), block.endLine(), decision.outcome().name(),
                    signatureText(block, conflicts), present,
                    block.raw(), block.base(), block.ours(), block.theirs()));
                fixtureBlocks.add(block.number());
            }

            outcomes.add(new BlockOutcome(block.number(), block.markerRegion(),
                decision.outcome(), decision.type(), decision.explanation(), null));

            // A block detection recognised nothing about still keeps its markers, and the flat conflict
            // list has no entry to carry that. It goes into the report's own leftover list instead, so
            // the page and the summary can say the file is not clean. The sides travel with it: a leftover
            // is what a reviewer resolves by hand, and the page shows what each branch carries there.
            if (conflicts.isEmpty() && decision.replacement() == null) {
                leftoverBlocks.add(new MergeConflictResolver.MergeReport.LeftoverBlock(
                    block.startLine(), block.endLine(),
                    decision.outcome().name(), decision.explanation(),
                    block.base(), block.ours(), block.theirs()));
            }
        }

        // Cross-block effects applied: the carrying decision was applied in this run, so the
        // target block receives the effect's code, its outcome becomes applied-from-an-accepted
        // decision, and its own reported resolution is reconciled to the value the file now
        // carries - the report must not offer an answer the file contradicts. This is the "affect
        // more than one change" half of the effect: a renumbered role sequence sets its sibling
        // COUNT in the same run, and the reviewer sees both halves of the decision in the report.
        for (Map.Entry<Integer, ResolutionEffect> entry : incomingEffects.entrySet()) {
            int targetBlock = entry.getKey();
            ResolutionEffect effect = entry.getValue();
            replacements.put(targetBlock, splitReplacement(effect.newCode()));
            List<Integer> targetResolutions = resolutionsByBlock.get(targetBlock);
            if (targetResolutions != null) {
                for (int index : targetResolutions) {
                    ConflictResolution held = reportedResolutions.get(index);
                    ConflictResolution reconciled = reconciledWithEffect(held, effect);
                    reportedResolutions.set(index, reconciled);
                    for (int binding = 0; binding < reportedBindings.size(); binding++) {
                        if (reportedBindings.get(binding).resolution() == held) {
                            reportedBindings.set(binding,
                                new MergeConflictResolver.MergeReport.ResolutionBinding(
                                    reportedBindings.get(binding).conflictIndex(), reconciled));
                        }
                    }
                }
            }
            for (int index = 0; index < outcomes.size(); index++) {
                BlockOutcome held = outcomes.get(index);
                if (held.blockNumber() == targetBlock) {
                    outcomes.set(index, new BlockOutcome(targetBlock, held.markerRegion(),
                        Outcome.APPLIED_SUGGESTION, held.type(),
                        held.explanation() + " [resolved by a cross-block effect of an applied "
                            + "decision: " + effect.description() + "]", null));
                    break;
                }
            }
        }

        // The guard against our tooling changing how the UNCONFLICTED parts merge: the marked file's
        // lines outside the conflict spans are git's own auto-merge, and the sides' whole-file sources
        // and the resolved text must carry them verbatim. Computed for every run — a refusal to write
        // is only possible when a write is on the table, but the verdict travels in the report either
        // way, and a dry run still tells the reviewer whether git's work survived intact.
        String resolvedText = replacements.isEmpty() ? null : rebuild(parsed, replacements);
        AutoMergeGuard.Result guard = AutoMergeGuard.check(
            parsed.conflictedText(), parsed.blocks(),
            parsed.oursVersion(), parsed.theirsVersion(), resolvedText, replacements);

        boolean fileWritten = false;
        if (builder.applyFixes && !replacements.isEmpty()) {
            if (!guard.clean()) {
                // Refuse rather than corrupt: the parts git merged on its own must not be rewritten
                // by our tooling, and a violation says one of them was. The file stays marked and
                // the report carries the verdict, so nothing silent reaches the worktree.
                throw new IllegalStateException(
                    "auto-merge guard refused to write " + reportedPath + " - the tooling changed "
                        + "lines git merged on its own:\n"
                        + guard.violations().stream().limit(10)
                            .map(v -> "  " + v).collect(java.util.stream.Collectors.joining("\n")));
            }
            write(file, resolvedText);
            fileWritten = true;
        }

        // Built whether or not a path was asked for: a folder-level reviewer aggregates the reports of
        // many files from one run each, and the report is the data those runs hand over.
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(reportedPath,
            reportedConflicts, reportedResolutions, branchName, reportedStates,
            builder.whitespacePolicy(), leftoverBlocks,
            new MergeConflictResolver.MergeReport.WholeSources(
                parsed.oursVersion(), parsed.theirsVersion(),
                parsed.baseVersion().orElse(null)),
            reportedBindings, outcomes)
            .withAutoMergeGuard(guard);
        if (builder.reportPath != null) {
            MergeReportWriter.write(builder.reportPath, List.of(report), summaryFor(builder, report, outcomes));
            System.out.println("report written to " + builder.reportPath
                + " - render it with merge-syntax/java/review");
        }



        Path runDir = null;
        if (builder.prepareFixtures && !cases.isEmpty()) {
            ConflictFixtureWriter.RunManifest manifest =
                new ConflictFixtureWriter.RunManifest(
                    file.toAbsolutePath(), reportedPath, branchName, baseSource,
                    findings.repositoryFound(), findings.repositoryRoot(),
                    !builder.applyFixes, fileWritten,
                    parsed.blocks().size(), replacements.size(),
                    parsed.blocks().size() - replacements.size(),
                    parsed.conflictedText(), parsed.oursVersion(), parsed.theirsVersion(),
                    baseText, Instant.now());
            runDir = ConflictFixtureWriter.writeRun(builder.fixtureRoot, manifest, cases);

            // Now that the workspace exists, point each fixture-carrying outcome
            // at its case directory.
            for (int i = 0; i < outcomes.size(); i++) {
                BlockOutcome outcome = outcomes.get(i);
                if (fixtureBlocks.contains(outcome.blockNumber())) {
                    String caseName = caseFor(outcome, cases);
                    outcomes.set(i, new BlockOutcome(outcome.blockNumber(), outcome.markerRegion(),
                        outcome.outcome(), outcome.type(), outcome.explanation(),
                        runDir.resolve("cases").resolve(caseName)));
                }
            }
        }

        return new Result(file, reportedPath, branchName, baseSource, true,
            !builder.applyFixes, fileWritten, outcomes, runDir, report);
    }

    /**
     * The decision for one block, derived from the resolutions covering it.
     *
     * <p>The application rule is deliberately narrow: a block is replaced only
     * when <em>exactly one</em> resolution covers it and that resolution is
     * automatic (or a recorded decision the caller opted into). Several
     * automatic answers for one block each describe a partial rewrite of the
     * same text and cannot be composed safely, so the block stays and becomes a
     * fixture - the honest report is "one thing no resolver understands yet",
     * which is exactly what the fixture loop is for.
     */
    private record BlockDecision(Outcome outcome, ConflictType type, String explanation,
                                 String replacement, boolean fixtureCase,
                                 List<ConflictResolution> resolutions) {

        String description(List<Conflict> conflicts) {
            if (!conflicts.isEmpty()) {
                StringBuilder text = new StringBuilder(conflicts.get(0).getDescription());
                for (int i = 1; i < conflicts.size(); i++) {
                    text.append(" | ").append(conflicts.get(i).getDescription());
                }
                return text.toString();
            }
            return "Detection recognised no conflict type for this block, but its sides differ.";
        }
    }

    private static BlockDecision decide(ConflictMarkerParser.Block block,
                                        List<Conflict> conflicts,
                                        List<Conflict> detected,
                                        List<ConflictResolution> resolutions,
                                        boolean applyRecordedDecisions,
                                        boolean residualSubsumed,
                                        ComparisonPolicy policy) {
        ConflictType type = conflicts.isEmpty() ? null : conflicts.get(0).getType();

        // A conflict another claim settled has no claim of its own — nothing was asked about it — so it
        // does not decide the block either. The absence is the record of a removal, not a gap in the list
        // (plan step 4.19, DEC-046 clause 9), and everything below works on what is present.
        resolutions = resolutions.stream()
            .filter(resolution -> resolution != null)
            .toList();

        // A subsumed residual is dropped from the decision - it is still emitted and
        // still reported (it reaches reportedConflicts and reportedResolutions), it just
        // stops vetoing. Whatever remains is what decides the block.
        List<ConflictResolution> deciding = residualSubsumed
            ? resolutions.stream()
                .filter(resolution -> resolution.getType() != ConflictType.STRUCTURAL_CHANGE)
                .toList()
            : resolutions;

        if (deciding.size() == 1) {
            ConflictResolution resolution = deciding.get(0);
            return switch (resolution.getKind()) {
                case AUTO -> !coversBlock(resolution, block)
                    ? partial(type, resolution, resolutions, block, policy)
                    // An automatic resolution that carries a suggestion is one a person accepted: the code is
                    // the decision, and the tool must not report it as its own (plan step 4.14).
                    : new BlockDecision(
                        resolution.hasSuggestion() ? Outcome.APPLIED_SUGGESTION : Outcome.APPLIED_AUTO,
                        type, resolution.getExplanation(), resolution.getResolvedCode(), false,
                        resolutions);
                case DEFERRED -> applyRecordedDecisions
                    // A recorded decision is the human answer to exactly this
                    // disagreement (the signature matched), so the coverage
                    // rule does not second-guess it.
                    ? new BlockDecision(Outcome.APPLIED_RECORDED_DECISION, type,
                        resolution.getExplanation(), resolution.getResolvedCode(), false,
                        resolutions)
                    : new BlockDecision(Outcome.LEFT_DEFERRED, type,
                        resolution.getExplanation(), null, false, resolutions);
                case REVIEW -> new BlockDecision(Outcome.LEFT_REVIEW, type,
                    resolution.getExplanation(), null, true, resolutions);
                case MANUAL -> new BlockDecision(Outcome.LEFT_MANUAL, type,
                    resolution.getExplanation(), null, true, resolutions);
                // A suggestion is never applied here, and there is no flag that makes it be: the markers stay
                // and the answer is shown. The block *is* fixtured like every other left block, which corrects
                // an earlier reading of this: the suggestion is the answer, but the fixture is the case a
                // person or an agent picks the block up from, and offering one without the other would remove
                // the workflow that consumes unresolved blocks.
                case SUGGESTION -> new BlockDecision(Outcome.LEFT_SUGGESTION, type,
                    resolution.getExplanation(), null, true, resolutions);
            };
        }

        if (deciding.isEmpty()) {
            if (block.ours().equals(block.theirs())) {
                return new BlockDecision(Outcome.APPLIED_IDENTICAL_SIDES, null,
                    "Both sides of the block are identical, so either one is the answer.",
                    block.ours(), false, resolutions);
            }
            if (sidesAgreeUnderPolicy(block.ours(), block.theirs(), policy)) {
                // The indent rule (quality plan Phase 4, decision D1): the comparison that decided
                // there was nothing to decide is a lenient one, and the merged text is still one
                // side's text — the rule makes the side that re-indented the side whose text
                // stands, so the formatting change is preserved rather than flattened back. Under
                // DEFAULT the two sides cannot agree while differing, so this branch is exactly
                // the lenient-policy case.
                String text;
                String who;
                if (block.hasBase() && block.ours().equals(block.base())) {
                    text = block.theirs();
                    who = "branch 2 re-indented";
                } else if (block.hasBase() && block.theirs().equals(block.base())) {
                    text = block.ours();
                    who = "branch 1 re-indented";
                } else {
                    text = block.ours();
                    who = block.hasBase()
                        ? "both sides re-indented differently, so branch 1's text stands (the tie-break)"
                        : "the base is unknown, so the side that re-indented cannot be told; "
                            + "branch 1's text stands (the tie-break)";
                }
                return new BlockDecision(Outcome.APPLIED_REINDENTED_SIDE, null,
                    "The sides differ only in indentation, which " + policy + " ignores; " + who
                        + ", so its text is the answer.",
                    text, false, resolutions);
            }
            return new BlockDecision(Outcome.LEFT_UNCLASSIFIED, ConflictType.UNCLASSIFIED_TEXT,
                "The sides differ but detection recognised no conflict type; the block needs "
                    + "a resolver that understands this shape.",
                null, true, resolutions);
        }

        // Claims that disagree are not all equal: an answer reached by parsing the project's types
        // outranks one reached by comparing lines of text, and a weaker claim must not veto an answer
        // that already accounts for whatever the weaker claim was protecting. See outranking(...).
        ConflictResolution outranking = outranking(deciding, resolutions, detected, block);
        if (outranking != null) {
            return new BlockDecision(Outcome.APPLIED_AUTO, outranking.getType(),
                outranking.getExplanation() + " " + outranked(deciding, outranking),
                outranking.getResolvedCode(), false, resolutions);
        }

        // A recorded decision IS a human's answer for its conflict's signature, and this block's
        // region is ONE marked span that cannot be written in halves (2026-12-28, SampleService: the
        // payload carried the reviewer's accepted proposal for one claim while a sibling MANUAL
        // claim vetoed the whole block — every marker stayed in the file and the accepted answer
        // never reached it, so "apply" reported success over a file the reviewer had just decided).
        // When a replayed recorded decision claims part of the block and recorded decisions are
        // asked to be written, the decision answers the span: the claims it supersedes are named
        // in the outcome instead of vetoing it. A DEFERRED WITHOUT a replay is the engine's own
        // deferment with no human behind it — it still vetoes, as it always has.
        if (applyRecordedDecisions) {
            ConflictResolution recorded = deciding.stream()
                .filter(r -> r.getKind() == ConflictResolution.ResolutionKind.DEFERRED
                    && r.getResolutionStrategy() == ConflictResolution.ResolutionStrategy.STICKY_REPLAY
                    && r.getResolvedCode() != null)
                .findFirst()
                .orElse(null);
            if (recorded != null) {
                return new BlockDecision(Outcome.APPLIED_RECORDED_DECISION, type,
                    recorded.getExplanation() + " Your recorded decision answers this block's span; "
                        + "the claims it supersedes: " + joined(deciding),
                    recorded.getResolvedCode(), false, resolutions);
            }
        }

        boolean anyManual = deciding.stream()
            .anyMatch(r -> r.getKind() == ConflictResolution.ResolutionKind.MANUAL);
        if (anyManual) {
            return new BlockDecision(Outcome.LEFT_MANUAL, type,
                joined(deciding) + " Multiple conflicts claim this block and at least one is "
                    + "manual.",
                null, true, resolutions);
        }
        boolean anyReview = deciding.stream()
            .anyMatch(r -> r.getKind() == ConflictResolution.ResolutionKind.REVIEW);
        if (anyReview) {
            return new BlockDecision(Outcome.LEFT_REVIEW, type,
                joined(deciding) + " Multiple conflicts claim this block and at least one "
                    + "needs review.",
                null, true, resolutions);
        }
        boolean anyDeferred = deciding.stream()
            .anyMatch(r -> r.getKind() == ConflictResolution.ResolutionKind.DEFERRED);
        if (anyDeferred) {
            return new BlockDecision(Outcome.LEFT_DEFERRED, type,
                joined(deciding) + " Recorded decisions claim part of this block; re-run with "
                    + "applyRecordedDecisions(true) only after confirming they still compose.",
                null, false, resolutions);
        }
        boolean anySuggestion = deciding.stream()
            .anyMatch(r -> r.getKind() == ConflictResolution.ResolutionKind.SUGGESTION);
        if (anySuggestion) {
            // An offer is not an answer, and this must be said before "several automatic answers cannot compose":
            // a block whose only content is an offered answer would otherwise be reported as automatic answers
            // that clash, which tells a reviewer the opposite of what happened.
            return new BlockDecision(Outcome.LEFT_SUGGESTION, type,
                joined(deciding) + " The ported merge pass or a resolver offered an answer for part of this"
                    + " block; it is yours to accept or refuse.",
                null, true, resolutions);
        }
        return new BlockDecision(Outcome.LEFT_MULTIPLE_AUTOMATIC, type,
            joined(deciding) + " Several automatic resolutions claim this block; they cannot "
                + "be composed safely, so it is left for a resolver that understands the whole "
                + "shape.",
            null, true, resolutions);
    }

    /**
     * True when the block's structural residual has nothing of its own to say, so it
     * must not veto a decision another conflict already makes (unified plan step 4.5).
     *
     * <p>A residual is emitted <b>alongside</b> the recognised conflicts deliberately - a
     * residual that <em>replaced</em> them once lost a mechanical import addition - but
     * the application rule needs <em>exactly one</em> resolution to claim a block, so an
     * alongside-emitted residual carrying no evidence of its own turned every decided
     * block into {@code LEFT_MANUAL}. The residual is still reported; it stops vetoing.
     *
     * <p>Two shapes are subsumed, each decided by the strongest evidence available:
     *
     * <ul>
     *   <li><b>a base side is present</b> - the residual's region is the span of base
     *       lines that neither branch kept, so it has nothing of its own exactly when
     *       another conflict's region <em>covers</em> that span. A residual that reaches a
     *       line no other conflict places keeps its veto, which is the case the
     *       alongside-emission exists for.</li>
     *   <li><b>no base side</b> - git's default <em>merge</em> conflict style carries no
     *       base (only {@code diff3}/{@code zdiff3} do), so every claim the residual makes
     *       is relative to a base this run does not have and it can place no line at all.
     *       It is then subsumed only by one <em>complete automatic</em> answer: a single
     *       other conflict that is {@code AUTO} and whose code accounts for the whole
     *       block. Anything less - a review, a partial answer, or several automatic
     *       answers that cannot compose - leaves the veto in place.</li>
     * </ul>
     */
    static boolean residualSubsumed(List<Conflict> detected,
                                    List<ConflictResolution> resolutions,
                                    ConflictMarkerParser.Block block) {
        int residual = -1;
        for (int index = 0; index < detected.size(); index++) {
            if (detected.get(index).getType() == ConflictType.STRUCTURAL_CHANGE) {
                residual = index;
                break;
            }
        }
        if (residual < 0) {
            return false;
        }

        List<Integer> others = new ArrayList<>(detected.size());
        for (int index = 0; index < detected.size(); index++) {
            if (index != residual) {
                others.add(index);
            }
        }
        if (others.isEmpty()) {
            // Nothing else claims the block, so the residual is the only thing that knows
            // it is unresolved: it keeps its veto.
            return false;
        }

        Region residualRegion = detected.get(residual).getRegion();
        if (residualRegion.isKnown()) {
            return others.stream().anyMatch(
                index -> coversRegion(detected.get(index).getRegion(), residualRegion));
        }

        if (others.size() != 1) {
            return false;
        }
        ConflictResolution only = resolutions.get(others.get(0));
        // A null claim here is a conflict a stronger tier settled: it was never asked, so it is not an
        // automatic answer that can subsume the residual's veto.
        return only != null
            && only.getKind() == ConflictResolution.ResolutionKind.AUTO
            && coversBlock(only, block);
    }

    /**
     * A resolution whose region is restated in the file's coordinates, for the report.
     *
     * <p>The resolver is handed the <b>detector's</b> conflict, whose region is block-relative and therefore
     * the region it actually recognised — that is the region an explained span has to be, and handing it the
     * stamped conflict instead made every resolver that declares a span appear to explain its whole block.
     * Measured: with the stamp, {@code ImportConflictResolver} settled an unrelated {@code COMMENT_ADD}
     * conflict in the same block, which is the stamped-region trap {@code outranking}'s own note describes.
     *
     * <p>The report, though, is read against the file, and a block-relative line number would be wrong
     * there. So the region is restated from the conflict that carries the block's own file region — the same
     * fact the stamp exists for, applied at the boundary where it belongs rather than before resolution.
     */
    private static ConflictResolution reattached(ConflictResolution resolution, Conflict placed,
                                                 ComparisonPolicy policy) {
        if (resolution == null) {
            return null;
        }
        return resolution.withRegion(placed.getRegion())
            // And the run's comparison policy, beside the region, for the same reason: an answer reached under
            // `IGNORE_WHITESPACES` is a DIFFERENT answer from the one a strict comparison would have produced, and
            // the report is where a reviewer learns which was read (plan step 4.10). Stamped here rather than inside
            // the resolver because the policy is a property of the RUN - the same resolver called by a different
            // caller compares strictly - so it belongs with the boundary facts, not with the answer's content.
            .withWhitespacePolicy(policy == null ? ComparisonPolicy.TRIM_WHITESPACES : policy);
    }

    /**
     * Try to turn a partly answered block into an applied-in-part one (plan step 4.22).
     *
     * <p>The answer was thrown away before this existed, and the reason was sound: replacing the block with it
     * would drop the stretches it does not mention. What that reading missed is that most of those stretches
     * are not contested at all — both branches carry them — so keeping them is not a decision, it is not losing
     * them. {@link BlockSplice} does that, and {@link BlockComposition} says where every line is.
     *
     * <p>A refusal ({@link BlockSplice} returning empty: no base, a partly covered stretch, two answers for
     * one) leaves the decision untouched, so the fallback is exactly today's behaviour rather than a guess.
     */
    private static BlockDecision composePartial(BlockDecision decision,
                                                ConflictMarkerParser.Block block,
                                                List<Conflict> detected,
                                                TieredResolution.Result tiered,
                                                ComparisonPolicy policy) {
        if (!block.hasBase()) {
            // No base, no coordinates: the ranges are built against a base, so a two-sided block cannot be
            // composed and this stays a fixture.
            return decision;
        }
        List<BlockSplice.Settled> settled = new ArrayList<>();
        for (int index = 0; index < detected.size() && index < tiered.pass().all().size(); index++) {
            ResolutionPass.LiveConflict live = tiered.pass().all().get(index);
            Region span = detected.get(index).getRegion();
            if (live.state() == ConflictState.RESOLVED && live.resolution() != null && span.isKnown()) {
                settled.add(new BlockSplice.Settled(span, live.resolution().getResolvedCode()));
            }
        }
        if (settled.isEmpty()) {
            return decision;
        }
        return BlockSplice.compose(block.base(), block.ours(), block.theirs(),
                block.oursLabel(), block.theirsLabel(), block.baseLabel(), settled, policy)
            .map(result -> new BlockDecision(
                result.isComplete() ? Outcome.APPLIED_AUTO : Outcome.APPLIED_PARTIAL,
                decision.type(),
                decision.explanation() + " " + (result.isComplete()
                    ? "Composed from the settlement and the lines neither branch touched, so the block is"
                        + " complete."
                    : "Applied the settled stretches and left " + result.openSpans().size()
                        + " contested stretch(es) marked."),
                result.text(),
                // Markers in the result mean the file still carries a conflict, so it is still left - and
                // still worth a fixture - however much of it was applied.
                !result.isComplete(),
                decision.resolutions()))
            .orElse(decision);
    }

    /**
     * The sentence naming what was settled without the weaker tiers being asked, so a reviewer can see that
     * a tier was skipped rather than that it had nothing to say (DEC-046 clause 7).
     *
     * <p>This is the only trace a removed conflict leaves: it has no claim of its own, so nothing else in
     * the report mentions it, and a block that came out applied would otherwise read as if the text tier had
     * simply found nothing.
     */
    private static String removalNote(List<TieredResolution.Removal> removals) {
        StringBuilder text = new StringBuilder(
            "Settled by stronger evidence, so the weaker tiers were never asked:");
        for (TieredResolution.Removal removal : removals) {
            text.append(" [").append(removal.type()).append(" at ").append(removal.region())
                .append(" resolved by ").append(removal.by().getType())
                .append(" at ").append(removal.tier()).append("]");
        }
        return text.toString();
    }

    /**
     * True when {@code outer} spans every line of {@code inner}.
     *
     * <p>Both must be known: an unknown region covers nothing, so a conflict that cannot
     * be located keeps the residual's veto rather than dropping it on missing
     * information.
     *
     * <p>Delegates to {@link Region#covers(Region)}, which is the one definition of the question. This
     * method remains because it reads as the rule rather than as a property of a value, and because
     * {@link #residualSubsumed} and {@link #accountsFor} are written in those terms.
     */
    static boolean coversRegion(Region outer, Region inner) {
        return outer != null && outer.covers(inner);
    }

    /**
     * The one resolution that outranks every other claim on this block, or {@code null} when no
     * single one does.
     *
     * <h2>Why claims are not all equal</h2>
     *
     * <p>Several conflicts can claim one block, and the rule above treats them alike: any manual
     * objection leaves the block, and several automatic answers that cannot be composed leave it too.
     * Treating them alike is wrong in one direction, because the claims are not equally well founded.
     * Comparing the first public method line of each side as text cannot tell "both branches added a
     * <em>different</em> member" from "both branches changed the one member", while recognising the
     * two declarations can — and the weaker claim used to veto the stronger answer. That is the same
     * defect {@link #residualSubsumed} fixes for the structural residual, generalised from "a claim
     * with no evidence of its own" to "a claim with weaker evidence than a decision that exists".
     *
     * <h2>The rule</h2>
     *
     * <p>A claim outranks the others when all of these hold:
     *
     * <ul>
     *   <li>it is {@code AUTO}, so it may be applied at all — the level never promotes a review or a
     *       manual answer, and a block whose best claim needs a human still gets one;</li>
     *   <li>its code accounts for the whole block ({@link #coversBlock()}), so applying it cannot
     *       drop part of a mixed block;</li>
     *   <li>its {@link AnalysisLevel} is <em>strictly</em> stronger than every other claim's — equal
     *       evidence decides nothing, because two analyses of the same strength disagreeing is
     *       exactly what a human has to settle;</li>
     *   <li>it {@link #accountsFor accounts for} every claim it outranks, so nothing a weaker claim
     *       was protecting is silently dropped. This is what keeps the level from becoming a licence:
     *       a widening that adopts one side outranks a residual only where its region already covered
     *       what the residual described, and a residual reaching a line no other conflict places
     *       still keeps its veto;</li>
     *   <li>no other claim is {@code DEFERRED}: a recorded human decision is a decision rather than
     *       weaker evidence, so it is never outranked.</li>
     * </ul>
     *
     * <p>Two claims can each outrank the rest only by both being strictly stronger than each other,
     * which cannot happen — so either exactly one winner exists or none does.
     */
    static ConflictResolution outranking(List<ConflictResolution> claims,
                                        List<ConflictResolution> all,
                                        List<Conflict> detected,
                                        ConflictMarkerParser.Block block) {
        ConflictResolution winner = null;
        for (ConflictResolution candidate : claims) {
            if (!outranks(candidate, claims, all, detected, block)) {
                continue;
            }
            if (winner != null) {
                return null;
            }
            winner = candidate;
        }
        return winner;
    }

    /** True when {@code candidate} outranks every other claim; see {@link #outranking}. */
    private static boolean outranks(ConflictResolution candidate,
                                    List<ConflictResolution> claims,
                                    List<ConflictResolution> all,
                                    List<Conflict> detected,
                                    ConflictMarkerParser.Block block) {
        if (candidate.getKind() != ConflictResolution.ResolutionKind.AUTO) {
            return false;
        }
        if (!coversBlock(candidate, block)) {
            return false;
        }
        Region candidateRegion = detectorRegionOf(candidate, all, detected);
        for (ConflictResolution other : claims) {
            if (other == candidate) {
                continue;
            }
            if (other.getKind() == ConflictResolution.ResolutionKind.DEFERRED) {
                return false;
            }
            if (!candidate.hasStrongerAnalysisThan(other)) {
                return false;
            }
            if (!accountsFor(candidate, candidateRegion, other,
                    detectorRegionOf(other, all, detected))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The region the detector gave the conflict this resolution answers, <em>before</em> the report
     * stamped every conflict of a block with the block's own region.
     *
     * <p>Read from {@code detected} rather than from the resolution, because the stamp makes every
     * claim's region identical — which would make "the winner's region covers the claim's" true for
     * every pair and turn the one protection this rule has into a formality. The very first version of
     * {@link #outranking} read the stamped region and applied a block the residual was guarding.
     *
     * <p>Identity is the lookup key: {@code claims} holds references into {@code all}, and
     * {@code all} is index-aligned with {@code detected} (both built in one loop over the block).
     */
    private static Region detectorRegionOf(ConflictResolution resolution,
                                           List<ConflictResolution> all,
                                           List<Conflict> detected) {
        for (int index = 0; index < all.size() && index < detected.size(); index++) {
            if (all.get(index) == resolution) {
                return detected.get(index).getRegion();
            }
        }
        return Region.unknown();
    }

    /**
     * True when applying {@code winner} leaves nothing that {@code claim} was guarding behind.
     *
     * <p>Two independent ways to be accounted for, and either is enough:
     *
     * <ul>
     *   <li><b>the winner's region covers the claim's</b> — the winner is about everything the claim
     *       is about, which is the test {@link #residualSubsumed} already applies to the structural
     *       residual. This is what carries a decided widening over a residual that describes the same
     *       declaration, and equally what <em>stops</em> it when the residual reaches a line the
     *       widening's region does not;</li>
     *   <li><b>the winner's code keeps every line of both of the claim's sides</b> — a
     *       {@code KEEP_BOTH}/{@code MERGE_SAFE} answer that includes both branches entirely cannot be
     *       dropping what the claim was about. A {@code PREFER_BRANCH1/2} answer does not pass this
     *       test by construction, because it drops the other side on purpose, which is why the region
     *       test above is the one that has to carry those.</li>
     * </ul>
     */
    private static boolean accountsFor(ConflictResolution winner, Region winnerRegion,
                                       ConflictResolution claim, Region claimRegion) {
        if (coversRegion(winnerRegion, claimRegion)) {
            return true;
        }
        Set<String> winnerLines = Reliability.normalisedLines(winner.getResolvedCode());
        return Reliability.keepsEveryLine(winnerLines, claim.getBranch1Code())
            && Reliability.keepsEveryLine(winnerLines, claim.getBranch2Code());
    }

    /**
     * The sentence naming what was outranked and why, so a reviewer can see that an objection lost
     * rather than that it was never raised — and can judge the comparison for themselves.
     */
    private static String outranked(List<ConflictResolution> claims, ConflictResolution winner) {
        StringBuilder text = new StringBuilder("Outranked on this block by stronger evidence (")
            .append(winner.getAnalysisLevel()).append("):");
        for (ConflictResolution other : claims) {
            if (other == winner) {
                continue;
            }
            text.append(" [").append(other.getType()).append('/').append(other.getKind())
                .append(" at ").append(other.getAnalysisLevel()).append("] ")
                .append(other.getExplanation());
        }
        return text.toString();
    }

    /**
     * The verdict for an automatic resolution that does not cover the whole
     * block: leave the markers and prepare a fixture, because a resolver for
     * the complete shape does not exist yet.
     *
     * <p>The block is also described in the terms the composition will use
     * ({@link BlockComposition}): how many stretches are contested at all, and how many neither branch
     * touched. That distinction is the whole reason this outcome is not the end of the story — an answer
     * that rewrites the contested stretches and leaves the untouched ones exactly as they are loses
     * nothing, and saying so is what a reviewer needs in order to judge the dead end rather than take it
     * on trust.
     */
    private static BlockDecision partial(ConflictType type, ConflictResolution resolution,
                                         List<ConflictResolution> resolutions,
                                         ConflictMarkerParser.Block block,
                                         ComparisonPolicy policy) {
        return new BlockDecision(Outcome.LEFT_PARTIAL_RESOLUTION, type,
            "[" + resolution.getType() + "/" + resolution.getKind() + "] "
                + resolution.getExplanation()
                + " The resolution rewrites only part of the block, so applying it would drop"
                + " the rest; the block is left and prepared as a fixture."
                + describeBlockShape(block, policy),
            null, true, resolutions);
    }

    /**
     * The block's contested and untouched stretches, as a sentence.
     *
     * <p>Empty when the block cannot be placed — with no sides to compare there is nothing to count, and a
     * number that came from nowhere would be worse than no number. The policy is the run's own, because
     * "contested" is a statement about which lines differ, and that is exactly what the policy decides.
     */
    private static String describeBlockShape(ConflictMarkerParser.Block block, ComparisonPolicy policy) {
        List<BlockComposition.Segment> segments = BlockComposition.segments(
            block.hasBase() ? block.base() : "", block.ours(), block.theirs(), policy);
        if (segments.isEmpty()) {
            return "";
        }
        long contested = segments.stream().filter(BlockComposition.Segment::isContested).count();
        long untouched = segments.stream()
            .filter(segment -> segment.kind() == BlockComposition.Kind.UNCHANGED)
            .count();
        return " The block is " + contested + " contested stretch(es) plus " + untouched
            + " that neither branch touched.";
    }

    /**
     * True when a resolution's code accounts for the entire block, so replacing
     * the block with it loses nothing.
     *
     * <p>Three shapes pass:
     *
     * <ul>
     *   <li>a resolution that <em>prefers one side</em> ({@code PREFER_BRANCH1/2}
     *       - a widening type change, a one-sided package move) whose code is
     *       that side line for line: dropping the other side is then the
     *       decision itself, not an accident;</li>
     *   <li>a resolution that <em>covers both sides</em>: every non-blank line
     *       of each side appears in the resolved code, normalised because
     *       resolvers re-render what they merge (the import union is sorted,
     *       not concatenated);</li>
     *   <li>lines the resolver <em>owns</em> may be missing: an import union
     *       legitimately drops an import the other side removed, and a comment
     *       union rewrites comment lines. What must never silently disappear is
     *       a line outside the resolution's own domain - the method edit that
     *       happened to share a block with an import conflict.</li>
     * </ul>
     *
     * <p>A resolution that fails the check leaves the block marked, and the
     * block becomes a fixture: the honest report is that no resolver understands
     * the complete shape yet.
     */
    static boolean coversBlock(ConflictResolution resolution, ConflictMarkerParser.Block block) {
        String resolved = resolution.getResolvedCode();
        if (resolved == null || resolved.isBlank()) {
            return false;
        }
        ConflictResolution.ResolutionStrategy strategy = resolution.getResolutionStrategy();
        if (strategy == ConflictResolution.ResolutionStrategy.PREFER_BRANCH1
            && sameLineSet(resolved, block.ours())) {
            return true;
        }
        if (strategy == ConflictResolution.ResolutionStrategy.PREFER_BRANCH2
            && sameLineSet(resolved, block.theirs())) {
            return true;
        }
        Set<String> resolvedLines = Reliability.normalisedLines(resolved);
        return coversSide(resolvedLines, block.ours(), resolution.getType())
            && coversSide(resolvedLines, block.theirs(), resolution.getType());
    }

    /**
     * True when the two sides are the same code under the run's comparison policy — the
     * precondition of the indent rule (decision D1). Under {@link ComparisonPolicy#DEFAULT}
     * this is byte equality, which the caller above already handled, so the rule only ever
     * fires for a lenient policy: the sides differ raw and agree normalized.
     */
    private static boolean sidesAgreeUnderPolicy(String ours, String theirs,
                                                 ComparisonPolicy policy) {
        return TextCompare.compareLines(ours, theirs, policy).isEmpty();
    }

    private static boolean coversSide(Set<String> resolvedLines, String side, ConflictType type) {
        for (String line : Reliability.normalisedLines(side)) {
            if (resolvedLines.contains(line) || inResolverDomain(line, type)) {
                continue;
            }
            return false;
        }
        return true;
    }

    /**
     * True for lines the resolver of this type rewrites as part of its answer,
     * so their absence from the resolved code is a decision rather than a loss.
     */
    private static boolean inResolverDomain(String normalisedLine, ConflictType type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case IMPORT_ADD -> normalisedLine.startsWith("import ")
                && normalisedLine.endsWith(";");
            case COMMENT_ADD -> normalisedLine.startsWith("//")
                || normalisedLine.startsWith("/*")
                || normalisedLine.startsWith("*")
                || normalisedLine.endsWith("*/");
            default -> false;
        };
    }

    private static boolean sameLineSet(String left, String right) {
        return Reliability.normalisedLines(left).equals(Reliability.normalisedLines(right));
    }

    private static String joined(List<ConflictResolution> resolutions) {
        StringBuilder text = new StringBuilder();
        for (ConflictResolution resolution : resolutions) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append('[').append(resolution.getType()).append("/")
                .append(resolution.getKind()).append("] ")
                .append(resolution.getExplanation());
        }
        return text.toString();
    }

    /**
     * True when a replacement text still carries conflict markers at the start
     * of a line - applying it would claim to fix a block while re-opening one.
     */
    private static boolean containsMarker(String replacement) {
        for (String line : replacement.split("\n")) {
            String stripped = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (stripped.startsWith("<<<<<<<") || stripped.startsWith(">>>>>>>")) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitReplacement(String replacement) {
        String normalised = replacement.replace("\r\n", "\n");
        String[] parts = normalised.split("\n", -1);
        List<String> lines = new ArrayList<>(List.of(parts));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    /**
     * The file text with every applied block replaced by its resolution,
     * keeping the file's line endings and trailing newline.
     */
    private static String rebuild(ConflictMarkerParser.ParsedFile parsed,
                                  Map<Integer, List<String>> replacements) {
        List<String> lines = new ArrayList<>(parsed.lines().size());
        int index = 0;
        int blockAt = 0;
        List<ConflictMarkerParser.Block> blocks = parsed.blocks();
        while (index < parsed.lines().size()) {
            if (blockAt < blocks.size() && index == blocks.get(blockAt).startLine() - 1) {
                ConflictMarkerParser.Block block = blocks.get(blockAt);
                List<String> replacement = replacements.get(block.number());
                if (replacement != null) {
                    lines.addAll(replacement);
                } else {
                    lines.addAll(parsed.lines().subList(index, block.endLine()));
                }
                index = block.endLine();
                blockAt++;
                continue;
            }
            lines.add(parsed.lines().get(index));
            index++;
        }
        StringBuilder text = new StringBuilder(String.join(parsed.eol(), lines));
        if (parsed.endsWithNewline()) {
            text.append(parsed.eol());
        }
        return text.toString();
    }

    // ----------------------------------------------------------------- defaults

    private static MergeConflictResolver defaultResolver(Builder builder,
                                                         RepositoryProbe.Findings findings,
                                                         String branchName,
                                                         TypeContext typeContext) {
        boolean inMemory = builder.inMemoryOnly != null
            ? builder.inMemoryOnly
            : !findings.repositoryFound() && builder.historyPath == null;
        Path history = historyPathFor(builder, findings, branchName);
        return new MergeConflictResolver.Builder()
            .setBranchName(branchName)
            .setHistoryPath(history)
            .setInMemoryOnly(inMemory)
            .setTypeContext(typeContext)
            // The repository's structure scripts answer escalated conflicts as proposals through the
            // resolver's own proposer seam — the gate, the fix path and the channel treat it exactly as
            // they treat a model's proposal, because that is what it is: an advisor, never a decider.
            .setProposer(builder.proposer)
            // The run's own policy reaches the resolver, so an answer it OFFERS is composed under the same
            // comparison the detection and the report describe (plan step 4.10). Before this, a run under
            // IGNORE_WHITESPACES composed its offers under DEFAULT - two comparisons of the same three sides,
            // one in the answer and one in the report, and nothing said which was which.
            .setWhitespacePolicy(builder.whitespacePolicy())
            .build();
    }

    /**
     * The branch's history directory: where its decisions live, and what the resolver is given.
     *
     * <p>One method because two callers must agree on it exactly. A recording that lands one level above
     * this directory writes successfully and is never replayed — the failure mode the review flow already
     * hit once, silently, so the path is computed in one place from now on.</p>
     */
    private static Path historyPathFor(Builder builder, RepositoryProbe.Findings findings,
                                      String branchName) {
        if (builder.historyPath != null) {
            return builder.historyPath;
        }
        return findings.repositoryFound()
            ? findings.repositoryRoot().resolve(".jcodebuddy").resolve("merge-history")
                .resolve(branchName)
            : Path.of(".jcodebuddy", "merge-history", branchName);
    }

    /**
     * The counts the report carries, derived the same way the batch path derives them, so the page sees one
     * vocabulary whether the report came from a whole merge or from a single conflict file.
     */
    private static MergeBatch.Summary summaryFor(Builder builder,
                                                MergeConflictResolver.MergeReport report,
                                                List<BlockOutcome> outcomes) {
        List<Conflict> conflicts = report.getConflicts();
        List<ConflictResolution> resolutions = report.getResolutions();
        int auto = 0;
        // The rule for "independently applicable" belongs to the report, so it is asked rather than
        // re-derived here: two copies of it would drift.
        int applicable = report.getIndependentlyApplicable().size();
        int review = 0;
        int manual = 0;
        int suggestions = 0;
        int replayed = 0;
        for (ConflictResolution resolution : resolutions) {
            switch (resolution.getKind()) {
                case AUTO -> auto++;
                case REVIEW -> review++;
                case MANUAL -> manual++;
                case SUGGESTION -> suggestions++;
                case DEFERRED -> {
                    /* deferred: counted by the replay below */
                }
            }
            if (resolution.getResolutionStrategy()
                    == ConflictResolution.ResolutionStrategy.STICKY_REPLAY) {
                replayed++;
            }
        }
        long applied = outcomes.stream().filter(BlockOutcome::applied).count();
        // Leftover has one narrow meaning: blocks detection could not classify. The completion
        // question is the report's attention predicate, which reads the actual block outcomes;
        // review, suggestion and deferred outcomes are not leftovers.
        int leftover = report.getLeftoverBlocks().size();
        return new MergeBatch.Summary(1, report.isClean() ? 1 : 0, conflicts.size(), auto,
            applicable, review, manual, replayed, suggestions, report.getUnappliedReplayCount(),
            !builder.applyFixes && applied == 0, leftover,
            report.getAutoMergeGuard().violationCount(), report.needsAttention() ? 1 : 0);
    }

    private static String reportPathOf(Path file, RepositoryProbe.Findings findings) {
        if (findings != null && findings.relativePath() != null) {
            return findings.relativePath();
        }
        return file.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    /**
     * The source root to anchor type resolution at: the nearest
     * {@code src/main/java} or {@code src/test/java} ancestor when there is one,
     * else the file's own directory.
     */
    static Path guessSourceRoot(Path file) {
        Path directory = file.toAbsolutePath().normalize().getParent();
        for (Path candidate = directory; candidate != null; candidate = candidate.getParent()) {
            if (candidate.getFileName() == null
                || !"java".equals(candidate.getFileName().toString())) {
                continue;
            }
            Path parent = candidate.getParent();
            if (parent == null || parent.getFileName() == null) {
                continue;
            }
            String parentName = parent.getFileName().toString();
            Path grand = parent.getParent();
            if (("main".equals(parentName) || "test".equals(parentName))
                && grand != null && grand.getFileName() != null
                && "src".equals(grand.getFileName().toString())) {
                return candidate;
            }
        }
        return directory == null ? Path.of(".") : directory;
    }

    // ------------------------------------------------------------ fixture cases

    /**
     * The directory name for a block's fixture case: numbered, then the
     * conflict signature (stable across reformats, per {@link ConflictSignature})
     * or an {@code unclassified} hash when detection produced nothing.
     */
    static String caseName(ConflictMarkerParser.Block block, List<Conflict> conflicts) {
        return "case-" + block.number() + "-" + signaturePart(block, conflicts);
    }

    private static String signatureText(ConflictMarkerParser.Block block,
                                        List<Conflict> conflicts) {
        return conflicts.isEmpty()
            ? signaturePart(block, conflicts)
            : ConflictSignature.of(conflicts.get(0)).toString();
    }

    private static String signaturePart(ConflictMarkerParser.Block block,
                                        List<Conflict> conflicts) {
        if (!conflicts.isEmpty()) {
            return ConflictSignature.of(conflicts.get(0)).toFileName();
        }
        String identity = ConflictSignature.normalise(block.ours()) + "\u0000"
            + ConflictSignature.normalise(block.theirs());
        return "unclassified-" + ContentIdentity.hash(identity);
    }

    private static String caseFor(BlockOutcome outcome,
                                  List<ConflictFixtureWriter.FixtureCase> cases) {
        for (ConflictFixtureWriter.FixtureCase fixtureCase : cases) {
            if (fixtureCase.startLine() == outcome.markerRegion().startLine()
                && fixtureCase.endLine() == outcome.markerRegion().endLine()) {
                return fixtureCase.caseName();
            }
        }
        throw new IllegalStateException("no fixture case recorded for " + outcome);
    }

    // -------------------------------------------------------------- reverify

    /**
     * Re-verify a candidate resolver - typically one written from the
     * anonymized fixture - against an <b>original</b> fixture case directory.
     *
     * <p>This is the closing step of the loop the workspace's
     * {@code AGENTS.md} prescribes: the anonymized fixture is what the
     * repository keeps, and the original case - which never leaves the
     * temporary workspace - is what proves the resolver handles the real shape.
     * Nothing is written; the original is only read.
     *
     * @param caseDir   a {@code cases/<case>} directory written by
     *                  {@link ConflictFixtureWriter}
     * @param candidate the resolver under construction
     * @throws IllegalStateException when the case directory is incomplete
     */
    public static Reverification reverify(Path caseDir, ConflictResolver candidate) {
        Objects.requireNonNull(caseDir, "caseDir");
        Objects.requireNonNull(candidate, "candidate");

        String manifest = read(caseDir.resolve("conflict.json"));
        String typeName = readStringField(manifest, "conflictType");
        if (typeName == null || typeName.isBlank() || "UNCLASSIFIED".equals(typeName)) {
            throw new IllegalStateException(caseDir + " does not record a usable conflict type;"
                + " re-verification needs the type the case was prepared with");
        }
        ConflictType type = ConflictType.valueOf(typeName);
        if (!ConflictResolvers.resolvableTypes().contains(type)) {
            // The same notion the resolver registry uses, so the two cannot drift: a type NO RESOLVER CAN OWN cannot be
            // re-verified against a candidate resolver. Before plan step 4.19's decision (2026-10-09) this guard tested
            // for a null type and for the string "UNCLASSIFIED"; the type is recorded under its own name now, and the
            // first version of this check refused EVERY type a human must confirm — which broke re-verification for
            // structural conflicts, a case where a resolver does produce an answer a person confirms. The blank/legacy
            // check above stays for manifests written before the change.
            throw new IllegalStateException(caseDir + " does not record a usable conflict type;"
                + " re-verification needs the type the case was prepared with");
        }
        String filePath = Optional.ofNullable(readStringField(manifest, "filePath"))
            .orElse("Conflicted.java");

        Path whole = caseDir.resolve("whole");
        String base = readWholeSide(whole.resolve("base"), true);
        String ours = readWholeSide(whole.resolve("ours"), false);
        String theirs = readWholeSide(whole.resolve("theirs"), false);

        Conflict conflict = new Conflict(type, filePath,
            "re-verification against the original fixture", base, ours, theirs,
            Region.unknown(), TypeContext.withRuntimeClasspath(whole));

        ConflictResolution gated =
            ResolutionVerifier.structural().apply(conflict, candidate.resolve(conflict));
        // The gate downgrades a failed AUTO to REVIEW; a downgraded answer is
        // not viable, so the FAILED verification is what decides, not the kind.
        boolean viable = (gated.getKind() == ConflictResolution.ResolutionKind.AUTO
            || gated.getKind() == ConflictResolution.ResolutionKind.REVIEW)
            && gated.getVerification() != ConflictResolution.Verification.FAILED
            && gated.getResolvedCode() != null
            && !gated.getResolvedCode().isBlank();
        return new Reverification(type, gated.getKind(), viable,
            gated.getResolvedCode(), gated.getExplanation());
    }

    private static String readWholeSide(Path sideDirectory, boolean optional) {
        if (!Files.isDirectory(sideDirectory)) {
            if (optional) {
                return "";
            }
            throw new IllegalStateException("the fixture case is incomplete: missing "
                + sideDirectory);
        }
        try (var stream = Files.list(sideDirectory)) {
            Optional<Path> file = stream
                .filter(path -> path.getFileName().toString().endsWith(".txt"))
                .sorted()
                .findFirst();
            if (file.isEmpty()) {
                if (optional) {
                    return "";
                }
                throw new IllegalStateException("the fixture case is incomplete: no source in "
                    + sideDirectory);
            }
            return Files.readString(file.get(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + sideDirectory, e);
        }
    }

    /**
     * Read one top-level string field from a small manifest this module wrote.
     * The format is fixed and owned here, so a targeted read is enough - no
     * JSON library is added to the build for it.
     */
    static String readStringField(String json, String field) {
        Matcher matcher = Pattern
            .compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            .matcher(json);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1)
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t");
    }

    // --------------------------------------------------------------------- I/O

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + file, e);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("could not write " + file, e);
        }
    }

    // --------------------------------------------------------------------- CLI

    /**
     * Run the tool from a console.
     *
     * <pre>
     * java -cp … com.codebuddy.merge.MergeFileTool &lt;file&gt; [--apply] [--apply-recorded]
     *      [--no-fixtures] [--fixtures &lt;dir&gt;] [--branch &lt;name&gt;]
     * </pre>
     */
    public static void main(String[] args) {
        System.exit(runMain(args));
    }

    /**
     * The body of {@link #main}, returning the exit code instead of forcing one
     * - directly testable, and usable from another entry point. Options may be
     * given before or after the file argument.
     */
    public static int runMain(String[] args) {
        Path file = null;
        List<String[]> options = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    printUsage(System.out);
                    return 0;
                }
                case "--apply", "--apply-recorded", "--no-fixtures" ->
                    options.add(new String[] {arg});
                case "--fixtures", "--branch", "--classpath", "--report", "--decisions", "--whitespace" -> {
                    if (i + 1 >= args.length) {
                        System.err.println(arg + " needs a value argument");
                        return 2;
                    }
                    options.add(new String[] {arg, args[++i]});
                }
                default -> {
                    if (arg.startsWith("-")) {
                        System.err.println("unknown option: " + arg);
                        printUsage(System.err);
                        return 2;
                    }
                    if (file != null) {
                        System.err.println("only one file argument is supported, got "
                            + file + " and " + arg);
                        return 2;
                    }
                    file = Path.of(arg);
                }
            }
        }
        if (file == null) {
            System.err.println("no file given");
            printUsage(System.err);
            return 2;
        }

        Builder builder = forFile(file);
        List<Path> classpath = new ArrayList<>();
        for (String[] option : options) {
            switch (option[0]) {
                case "--apply" -> builder.applyFixes(true);
                case "--apply-recorded" -> builder.applyRecordedDecisions(true);
                case "--no-fixtures" -> builder.prepareFixtures(false);
                case "--fixtures" -> builder.fixtureRoot(Path.of(option[1]));
                case "--branch" -> builder.branchName(option[1]);

                case "--report" -> builder.reportPath(Path.of(option[1]));

                case "--decisions" -> builder.decisionsFile(Path.of(option[1]));
                case "--whitespace" -> {
                    ComparisonPolicy policy = whitespacePolicyOf(option[1]);
                    if (policy == null) {
                        System.err.println("--whitespace must be default, trim or ignore, was: "
                            + option[1]);
                        return 2;
                    }
                    builder.whitespacePolicy(policy);
                }
                case "--classpath" -> {
                    // Checked here rather than left to the resolver: a misspelled entry
                    // contributes nothing to attribution, so the conflict would escalate
                    // with "could not be resolved" and look like a limitation of the tool
                    // instead of a typo. A classpath the caller asked for is a classpath
                    // that must exist.
                    for (String entry : option[1].split(java.util.regex.Pattern.quote(
                        java.io.File.pathSeparator))) {
                        if (entry.isBlank()) {
                            continue;
                        }
                        Path path = Path.of(entry.trim());
                        if (!Files.exists(path)) {
                            System.err.println("classpath entry does not exist: " + path);
                            return 2;
                        }
                        classpath.add(path);
                    }
                }
                default -> throw new IllegalStateException("unhandled option " + option[0]);
            }
        }
        builder.classpath(classpath);

        try {
            Result result = builder.run();
            System.out.println(result.describe());
            return result.exitCode();
        } catch (RuntimeException e) {
            System.err.println(e.getMessage() == null
                ? e.getClass().getSimpleName()
                : e.getMessage());
            return 2;
        }
    }

    /**
     * The policy a {@code --whitespace} value names, or {@code null} when it names none.
     *
     * <p>Accepting the three names rather than a number or an enum ordinal: a command line is read by
     * people, and {@code --whitespace=2} would make the caller look up which policy that is. The names are
     * the constants lowercased, and the two the codebase actually distinguishes are spelled the way the
     * text tier spells them.
     */
    static ComparisonPolicy whitespacePolicyOf(String name) {
        if (name == null) {
            return null;
        }
        return switch (name.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "default" -> ComparisonPolicy.DEFAULT;
            case "trim", "trim_whitespaces" -> ComparisonPolicy.TRIM_WHITESPACES;
            case "ignore", "ignore_whitespaces" -> ComparisonPolicy.IGNORE_WHITESPACES;
            default -> null;
        };
    }

    private static void printUsage(java.io.PrintStream out) {
        out.println("""
            usage: MergeFileTool <file> [--apply] [--apply-recorded] [--no-fixtures]
                                 [--fixtures <dir>] [--branch <name>]
                                 [--classpath <entries>] [--report <path>] [--decisions <file.json>]

              <file>              a file carrying git conflict markers
              --apply             write the automatically resolved blocks back to the file
                                  (default: dry run, report only)
              --apply-recorded    also write blocks whose resolution was replayed from
                                  this branch's recorded decisions
              --no-fixtures       do not prepare the temporary fixture workspace for
                                  the conflicts that remain
              --fixtures <dir>    where fixture workspaces are created
                                  (default: %s)
              --branch <name>     the branch whose decision history is consulted
                                  (default: the repository's current branch)
              --classpath <entries>
                                  the project's compile classpath, so a conflict about
                                  its own types can be resolved instead of escalated.
                                  Entries are separated by '%s' and may repeat; each must
                                  exist. They are ADDED to the JVM classpath, which is
                                  what carries the platform: without this the resolver
                                  sees only the JVM classpath, which decides JDK types
                                  and escalates the project's own - with a warning
                                  saying so.

                --report <path>     write the report the review page renders for this
                                    file, so a reviewer sees the three sides of every
                                    block instead of a count. Render it with
                                    merge-syntax/java/review (no host, no server needed).
                --decisions <file.json>
                                    the decisions a reviewer exported from that page:
                                    they are recorded into this branch's history and
                                    then applied, because a reviewer who picked an
                                    answer wants it used. Implies --apply-recorded.
                                    The file is the page's own export format.

            exit status: 0 when no conflict block remains, 1 while the file still
            carries conflicts, 2 on a usage or input error.""".formatted(
                DEFAULT_FIXTURE_ROOT, java.io.File.pathSeparator));
    }
}
