package com.codebuddy.merge;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Records the decisions a reviewer accepted in the review page, so the next merge replays them as ordinary sticky
 * choices (plan step 4.3).
 *
 * <h3>Why a file and a command, rather than a button that saves</h3>
 * <p>The review page is one self-contained HTML file opened from {@code file://}, which cannot write anywhere. The
 * maintainer's answer on 2026-10-03 was to keep that separation: the page <em>exports</em> what was accepted, and
 * this command records it. It is also the smaller boundary — the page needs no host and no dependency, and the
 * exporter could be driven by one later without changing the format.</p>
 *
 * <h3>The format is the page's, and it is checked rather than trusted</h3>
 * <p>Each decision carries the conflict it answers (type, path, description and the three sides) plus what the
 * reviewer chose ({@code resolvedCode} and an {@code explanation}), and the {@code signature} the page displayed.
 * The signature is <strong>verified</strong> against the signature this side computes from the same sides: a
 * payload naming a key that does not match the conflict is refused with a problem rather than recorded against the
 * wrong conflict — the one failure that would make a recorded decision silently wrong.</p>
 *
 * <p>A recorded decision is always a sticky replay ({@link ConflictResolution.ResolutionStrategy#STICKY_REPLAY},
 * kind {@code DEFERRED}, {@code sticky(true)}): that is what "remember this choice" means in this module, and the
 * resolver's own replay path then answers the same conflict with it on the next update.</p>
 */
public final class DecisionRecorder {

    /** The exported format's version, so a future change can be refused rather than misread. */
    public static final int SCHEMA_VERSION = 1;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DecisionRecorder() {
    }

    /**
     * What a recording run did.
     *
     * @param recorded how many decisions reached the store
     * @param problems what could not be recorded, each naming the reason (never silently dropped)
     */
    public record Result(int recorded, int rejected, List<String> problems) {

        public Result {
            problems = List.copyOf(problems);
        }

        public boolean isEmpty() {
            return recorded == 0 && rejected == 0;
        }

        public String describe() {
            return recorded + " decision(s) recorded"
                + (problems.isEmpty() ? "" : ", " + problems.size() + " refused: " + String.join("; ", problems));
        }
    }

    /**
     * Record every decision in an exported file, into the store for {@code branchName}.
     *
     * <p><strong>{@code historyRoot} is the BRANCH's directory</strong>, not the root above it: decisions land in
     * {@code <historyRoot>/decisions/}, and the same path is what {@link MergeConflictResolver.Builder#setHistoryPath}
     * is given, so a decision recorded here is found by the next resolve. Passing the parent by mistake is silent —
     * the write succeeds and the replay never finds it — which is why the CLI prints the absolute path it used.</p>
     *
     * @throws IOException if the decisions file cannot be read, or is not the expected JSON
     */
    public static Result record(Path decisionsFile, Path historyRoot, String branchName) throws IOException {
        return record(decisionsFile, historyRoot, branchName, null);
    }

    /**
     * The same, with the repository root the exported document names (plan step 4.13, deliverable 2).
     *
     * <p>Every {@code filePath} in a decisions document is relative to the repository the report was produced in,
     * and today nothing in the file says which repository that is — so the recorder had to be run from that
     * directory. The page now writes {@code repoPath} (an absolute path, see {@code review/src/decisions.js}), and
     * this is where it is honoured: the important half is the <strong>check</strong>. A document whose
     * {@code repoPath} no longer exists would otherwise be applied against whatever directory the caller happened
     * to be in, recording decisions keyed on paths that name nothing — a silent wrong answer rather than a
     * failure, which is the one outcome this class exists to refuse.</p>
     *
     * <p>{@code repoOverride} is the explicit escape for a moved or copied checkout; when given it wins over the
     * document, and the document's value is only used when there is no override. A document with neither (one
     * written before this field existed) keeps the old behaviour: the caller's working directory.</p>
     *
     * @param repoOverride the repository root to use instead of the document's, or {@code null}
     * @throws IOException when a {@code repoPath} is present (or overridden) and is not an existing directory
     */
    public static Result record(Path decisionsFile, Path historyRoot, String branchName, Path repoOverride)
            throws IOException {
        Objects.requireNonNull(decisionsFile, "decisionsFile");
        Objects.requireNonNull(historyRoot, "historyRoot");
        Objects.requireNonNull(branchName, "branchName");

        JsonNode document = MAPPER.readTree(Files.readString(decisionsFile, StandardCharsets.UTF_8));
        int schemaVersion = document.path("schemaVersion").asInt(0);
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IOException("unsupported decisions schemaVersion " + schemaVersion
                + " (this build understands " + SCHEMA_VERSION + ")");
        }
        List<String> problems = new ArrayList<>();
        String declaredRepo = document.path("repoPath").asString("");
        Path repo = repoOverride != null ? repoOverride
            : declaredRepo.isEmpty() ? null : Path.of(declaredRepo);
        if (repo != null && !Files.isDirectory(repo)) {
            throw new IOException("the decisions file names the repository " + repo.toAbsolutePath()
                + ", which is not a directory"
                + (repoOverride != null ? " (--repo)" : " (from its repoPath)")
                + "; pass --repo with the checkout the decisions belong to");
        }
        // The file's own branch is a cross-check, not the authority: the caller names the branch to record into,
        // because a reviewer may export from one checkout and record into another.
        String declaredBranch = document.path("branchName").asString("");
        if (!declaredBranch.isEmpty() && !declaredBranch.equals(branchName)) {
            problems.add("the file was exported for branch '" + declaredBranch + "' but recording into '"
                + branchName + "'");
        }

        BranchConflictStore store = new BranchConflictStore(branchName, historyRoot);
        int recorded = 0;
        for (JsonNode decision : document.path("decisions")) {
            String problem = recordOne(store, decision);
            if (problem == null) {
                recorded++;
            } else {
                problems.add(problem);
            }
        }
        int refused = 0;
        for (JsonNode rejection : document.path("rejected")) {
            String problem = recordRejection(store, rejection);
            if (problem == null) {
                refused++;
            } else {
                problems.add(problem);
            }
        }
        return new Result(recorded, refused, problems);
    }

    /**
     * Record one refusal, so the next run does not offer that answer again (plan step 4.17).
     *
     * <p>The provenance is part of the key and must be matchable, which is why an empty one is refused rather
     * than stored: a refusal that cannot say <em>which</em> answer was refused would suppress the next producer's
     * answer for the same conflict, which is the nagging problem inverted.
     */
    private static String recordRejection(BranchConflictStore store, JsonNode rejection) {
        String signature = rejection.path("signature").asString("");
        String filePath = rejection.path("filePath").asString("<unknown>");
        String provenance = rejection.path("provenance").asString("");
        if (signature.isBlank()) {
            return "a refusal with no signature cannot say which conflict it is about" + at(filePath);
        }
        if (provenance.isBlank()) {
            return "a refusal with no provenance cannot say which answer was refused" + at(filePath);
        }
        // Keyed by the signature the page showed, and the sides are not needed: a refusal is about an answer
        // rather than about reproducing a conflict, so rebuilding the key from sides the entry does not carry
        // would file it under a name the resolver never computes.
        store.recordRejection(signature, provenance);
        return null;
    }

    /** @return a problem description, or {@code null} when the decision was recorded */
    private static String recordOne(BranchConflictStore store, JsonNode decision) {
        String signature = decision.path("signature").asString("");
        String typeText = decision.path("type").asString("");
        ConflictType type;
        try {
            type = ConflictType.valueOf(typeText);
        } catch (IllegalArgumentException unknown) {
            return "unknown conflict type '" + typeText + "'" + at(signature);
        }
        String filePath = decision.path("filePath").asString("<unknown>");
        String base = decision.path("base").asString("");
        String branch1 = decision.path("branch1").asString("");
        String branch2 = decision.path("branch2").asString("");
        String resolvedCode = decision.path("resolvedCode").asString("");

        Conflict conflict = new Conflict(type, filePath, decision.path("description").asString(""),
            base, branch1, branch2);
        String ownSignature = ConflictSignature.of(conflict).toFileName();
        if (!signature.isEmpty() && !signature.equals(ownSignature)) {
            return "the key the page showed (" + signature + ") is not this conflict's key (" + ownSignature
                + ") for " + filePath;
        }
        ConflictResolution recorded = ConflictResolution.builder()
            .filePath(filePath)
            .type(type)
            .baseCode(base)
            .branch1Code(branch1)
            .branch2Code(branch2)
            .resolvedCode(resolvedCode)
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.STICKY_REPLAY)
            .kind(ConflictResolution.ResolutionKind.DEFERRED)
            .sticky(true)
            .explanation(decision.path("explanation").asString("accepted in the review page"))
            // A decision recorded from the page is a human's, unless the document says otherwise:
            // the credit is read, not assumed, so a replay keeps answering to whoever earned it.
            // An empty value reads as absent — an older export carries no credit at all.
            .resolvedBy(creditOf(decision))
            .branchName(store.getBranchName())
            .effects(effectsOf(decision))
            .build();
        store.record(conflict, recorded);
        return null;
    }

    /**
     * The credit a decision carries: what the document says, or the reviewer when it says nothing —
     * a decision accepted on the page is a human's, and an older export has no credit to read.
     */
    private static String creditOf(JsonNode decision) {
        String credit = decision.path("resolvedBy").asString("");
        return credit.isBlank() ? ConflictResolution.CREDIT_REVIEWER : credit;
    }

    /**
     * The cross-block effects the decision carries, or an empty list when the export has none.
     * An effect travels with the answer it was computed from: an accepted role-sequence merge
     * re-values the sibling count block when the decision is replayed, because the effect - its
     * code and the target's region - is part of what the reviewer accepted. An entry that cannot
     * be read is skipped rather than failing the decision: the code still applies, and the effect
     * is the part a reviewer may have edited away (the page drops effects when the accepted code
     * is no longer the offered answer, since the effect's premise died with the edit).
     */
    private static List<ResolutionEffect> effectsOf(JsonNode decision) {
        List<ResolutionEffect> effects = new ArrayList<>();
        for (JsonNode effect : decision.path("effects")) {
            String target = effect.path("target").asString("");
            String description = effect.path("description").asString("");
            String newCode = effect.has("newCode") && !effect.get("newCode").isNull()
                ? effect.get("newCode").asString("")
                : null;
            Region targetRegion = null;
            JsonNode region = effect.path("targetRegion");
            if (!region.isMissingNode() && !region.isNull()
                && region.has("startLine") && region.has("endLine")) {
                targetRegion = new Region(region.get("startLine").asInt(), region.get("endLine").asInt());
            }
            if (!target.isBlank() || newCode != null) {
                effects.add(new ResolutionEffect(target, description, newCode, targetRegion));
            }
        }
        return effects;
    }

    private static String at(String signature) {
        return signature.isEmpty() ? "" : " (" + signature + ")";
    }

    /**
     * The command line, for the flow the review page documents.
     *
     * <pre>
     *   --decisions &lt;file.json&gt;   what the page exported (required)
     *   --history &lt;dir&gt;           the branch's history root, holding its decisions (required)
     *   --branch &lt;name&gt;           the branch to record into (required)
     *   --repo &lt;dir&gt;              the checkout the decisions belong to, overriding the file's own repoPath
     * </pre>
     */
    public static void main(String[] args) throws Exception {
        Path decisions = null;
        Path history = null;
        String branch = null;
        Path repo = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--decisions" -> decisions = i + 1 < args.length ? Path.of(args[++i]) : null;
                case "--history" -> history = i + 1 < args.length ? Path.of(args[++i]) : null;
                case "--branch" -> branch = i + 1 < args.length ? args[++i] : null;
                case "--repo" -> repo = i + 1 < args.length ? Path.of(args[++i]) : null;
                default -> System.err.println("[record-decisions] unknown argument: " + args[i]);
            }
        }
        if (decisions == null || history == null || branch == null) {
            System.err.println("Usage: record-decisions --decisions <file.json> --history <branchDir> "
                + "--branch <name> [--repo <dir>]");
            System.exit(2);
            return;
        }
        try {
            Result result = record(decisions, history, branch, repo);
            // The absolute path is printed because the branch directory is the part a caller can get wrong
            // silently: recording one level up writes fine and is never replayed.
            System.out.println("[record-decisions] " + result.describe()
                + " into " + history.toAbsolutePath() + "/" + BranchConflictStore.DECISIONS_DIR
                + (repo == null ? "" : " (repository overridden with " + repo.toAbsolutePath() + ")"));
            result.problems().forEach(problem -> System.out.println("  refused: " + problem));
            System.exit(result.isEmpty() ? 1 : 0);
        } catch (IOException | RuntimeException failure) {
            System.err.println("[record-decisions] " + failure.getMessage());
            System.exit(1);
        }
    }

    /** Read a decisions file without recording it, for a caller that wants to validate a page's export first. */
    public static JsonNode read(Path decisionsFile) {
        try {
            return MAPPER.readTree(Files.readString(decisionsFile, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + decisionsFile, e);
        }
    }
}
