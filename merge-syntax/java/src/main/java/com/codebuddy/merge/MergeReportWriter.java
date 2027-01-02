// {@link com.codebuddy.merge.MergeReportWriter} Writes resolution metadata as JSON for a renderer.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Serialises resolution metadata to JSON so a renderer can present it.
 *
 * <p>Follows this repository's reporting split (DEC-027/029): Java owns the model
 * and writes the facts, a Bun script owns presentation and renders one
 * self-contained HTML file from this JSON. The Java side therefore emits data
 * only - never markup - so adding a fact to the report means adding it here, and
 * the renderer never has to parse Java.
 *
 * <p>Source text is included because a reviewer needs to see the conflicting code;
 * everything else is metadata.
 */
public final class MergeReportWriter {

    private MergeReportWriter() {
    }

    /**
     * Write the metadata for a batch and return the path written.
     */
    public static Path write(Path target, MergeBatch batch) {
        return write(target, batch.getReports(), batch.summarize());
    }

    /**
     * Write the metadata for a set of file reports.
     */
    public static Path write(Path target, List<MergeConflictResolver.MergeReport> reports,
                             MergeBatch.Summary summary) {
        return write(target, reports, summary, java.util.Set.of());
    }

    /**
     * Write the metadata for a set of file reports, marking which files are GENERATED
     * ({@code MergeReviewTool.isGenerated}'s prefixes): their rows carry {@code "generated": true}
     * and the summary counts them. Generated output is rebuilt after the merge rather than merged
     * (the ask of 2026-12-28) — the marker in it is noise the generator overwrites — so the flag
     * lets a renderer keep those files out of the human-decision work and list them for rebuild.
     */
    public static Path write(Path target, List<MergeConflictResolver.MergeReport> reports,
                             MergeBatch.Summary summary, java.util.Set<String> generatedPaths) {
        return write(target, reports, summary, generatedPaths, java.util.Set.of());
    }

    /**
     * Write the metadata for a set of file reports with BOTH declared handlings marked: generated
     * files (rebuild after the merge) and compare-only files (visible for review, never merged or
     * applied — the {@code compare-only} handling of {@link MergeConfig}'s folder sets). Each row
     * carries {@code "generated"} and {@code "compareOnly"}, and the summary counts both.
     */
    public static Path write(Path target, List<MergeConflictResolver.MergeReport> reports,
                             MergeBatch.Summary summary, java.util.Set<String> generatedPaths,
                             java.util.Set<String> compareOnlyPaths) {
        return write(target, reports, summary, generatedPaths, compareOnlyPaths, null);
    }

    /**
     * Write the metadata with the move-preparation manifest attached: the top-level
     * {@code mergePrep} key the review page's moves view reads (what the preparation run placed,
     * per map entry, with the destination patch). {@code null} - or a manifest with no entries -
     * leaves the key out, which is the honest "prep did not run": the page shows absence, never a
     * fabricated empty state.
     */
    public static Path write(Path target, List<MergeConflictResolver.MergeReport> reports,
                             MergeBatch.Summary summary, java.util.Set<String> generatedPaths,
                             java.util.Set<String> compareOnlyPaths,
                             MovePreparer.Manifest movePrep) {
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, toJson(reports, summary, generatedPaths, compareOnlyPaths, movePrep),
                StandardCharsets.UTF_8);
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write the report to " + target, e);
        }
    }

    /**
     * Render the metadata as JSON. Exposed so a caller can embed it.
     */
    public static String toJson(List<MergeConflictResolver.MergeReport> reports,
                                MergeBatch.Summary summary) {
        return toJson(reports, summary, java.util.Set.of());
    }

    /**
     * Render the metadata as JSON, with the generated-file marking of {@link #write(Path, List,
     * MergeBatch.Summary, java.util.Set)}.
     */
    public static String toJson(List<MergeConflictResolver.MergeReport> reports,
                                MergeBatch.Summary summary, java.util.Set<String> generatedPaths) {
        return toJson(reports, summary, generatedPaths, java.util.Set.of());
    }

    /**
     * Render the metadata as JSON with both declared handlings marked — see {@link
     * #write(Path, List, MergeBatch.Summary, java.util.Set, java.util.Set)}.
     */
    public static String toJson(List<MergeConflictResolver.MergeReport> reports,
                                MergeBatch.Summary summary, java.util.Set<String> generatedPaths,
                                java.util.Set<String> compareOnlyPaths) {
        return toJson(reports, summary, generatedPaths, compareOnlyPaths, null);
    }

    /**
     * Render the metadata as JSON with the move-preparation manifest attached: see {@link
     * #write(Path, List, MergeBatch.Summary, java.util.Set, java.util.Set, MovePreparer.Manifest)}.
     */
    public static String toJson(List<MergeConflictResolver.MergeReport> reports,
                                MergeBatch.Summary summary, java.util.Set<String> generatedPaths,
                                java.util.Set<String> compareOnlyPaths,
                                MovePreparer.Manifest movePrep) {
        int generatedFiles = 0;
        int compareOnlyFiles = 0;
        for (MergeConflictResolver.MergeReport report : reports) {
            if (generatedPaths.contains(report.getFilePath())) {
                generatedFiles++;
            } else if (compareOnlyPaths.contains(report.getFilePath())) {
                compareOnlyFiles++;
            }
        }
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"schemaVersion\": 2,\n");
        json.append("  \"summary\": ").append(summaryJson(summary, generatedFiles, compareOnlyFiles))
            .append(",\n");
        if (movePrep != null && movePrep.preparations() != null && !movePrep.preparations().isEmpty()) {
            json.append("  \"mergePrep\": ").append(movePrepJson(movePrep)).append(",\n");
        }
        json.append("  \"files\": ").append(filesJson(reports, generatedPaths, compareOnlyPaths)).append('\n');
        json.append("}\n");
        return json.toString();
    }

    /**
     * The preparation manifest as the report's {@code mergePrep} key: the refs the run read and
     * one row per map entry. {@code preparedDest} is deliberately NOT carried: it is the whole
     * prepared file's text and the report would double it - the apply pass reads the manifest
     * itself, and the page needs the patch and the facts, not the payload.
     */
    private static String movePrepJson(MovePreparer.Manifest manifest) {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("    \"baseRef\": ").append(quote(manifest.baseRef())).append(',').append('\n');
        json.append("    \"oursRef\": ").append(quote(manifest.oursRef())).append(',').append('\n');
        json.append("    \"theirsRef\": ").append(quote(manifest.theirsRef())).append(',').append('\n');
        // The two files the map touches per side (ours at each destination, theirs at each old
        // home): the moves view's panes show the selected member undimmed inside the whole file,
        // so the member is read in its context. One copy per path per side however many moved.
        json.append("    \"oursSources\": ").append(sourceMapJson(manifest.oursSources()))
            .append(",\n");
        json.append("    \"theirsSources\": ").append(sourceMapJson(manifest.theirsSources()))
            .append(",\n");
        json.append("    \"preparations\": [\n");
        List<MovePreparation> preparations = manifest.preparations();
        for (int index = 0; index < preparations.size(); index++) {
            MovePreparation preparation = preparations.get(index);
            json.append("      {\"kind\": ").append(quote(preparation.kind()))
                .append(", \"name\": ").append(quote(preparation.name()))
                .append(", \"from\": ").append(quote(preparation.from()))
                .append(", \"to\": ").append(quote(preparation.to()))
                .append(", \"status\": ").append(quote(preparation.status().name()))
                .append(", \"reason\": ").append(quote(preparation.reason()))
                .append(", \"theirChangeRanges\": ").append(preparation.theirChangeRanges())
                .append(", \"destDiffersFromBase\": ").append(preparation.destDiffersFromBase())
                .append(", \"patch\": ").append(quote(preparation.patch()))
                // The prepared member text rides too: the moves view's middle pane is the member
                // with the other side's change applied, and a reviewer reads it in context.
                .append(", \"preparedDest\": ").append(quote(preparation.preparedDest()))
                // The member's window in each file it is read in, for the panes to dim everything
                // outside it. Null when the entry was never placed, or the other side does not
                // carry the old home.
                .append(", \"destLine\": ").append((Object) preparation.destLine())
                .append(", \"destLines\": ").append((Object) preparation.destLines())
                .append(", \"srcLine\": ").append((Object) preparation.srcLine())
                .append(", \"srcLines\": ").append((Object) preparation.srcLines())
                // The base's own copy of the member: the page's diffs read the other side's
                // change against it inside the member, not against a whole file.
                .append(", \"baseMember\": ").append(quote(preparation.baseMember()))
                // The signature the map declared, and the candidates an ambiguous name matched with
                // each side's copy of that declaration: the incoming change stays readable per
                // candidate even when the entry resolves to no single member.
                .append(", \"signature\": ").append(quote(preparation.signature()))
                .append(", \"candidates\": ").append(candidateJson(preparation.candidates()))
                // The commits on their side that changed it, newest first: a change arrived in
                // steps reads as steps, and an empty list is itself the answer to "did they change it?".
                .append(", \"theirsHistory\": ").append(historyJson(preparation.theirsHistory()))
                .append('}');
            if (index < preparations.size() - 1) {
                json.append(',');
            }
            json.append('\n');
        }
        json.append("    ]\n");
        json.append("  }");
        return json.toString();
    }

    /** The candidates list as a JSON array, or null when the entry resolved to one member. */
    private static String candidateJson(List<MovePreparation.Candidate> candidates) {
        if (candidates == null) {
            return "null";
        }
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < candidates.size(); index++) {
            MovePreparation.Candidate candidate = candidates.get(index);
            if (index > 0) {
                json.append(", ");
            }
            json.append("{\"display\": ").append(quote(candidate.display()))
                .append(", \"baseMember\": ").append(quote(candidate.baseMember()))
                .append(", \"theirsMember\": ").append(quote(candidate.theirsMember()))
                .append(", \"theirChangeRanges\": ").append(candidate.theirChangeRanges())
                // Our side's copy at the destination and what the move did to it: the move's
                // product per candidate, and the place a ported change would land.
                .append(", \"destMember\": ").append(quote(candidate.destMember()))
                .append(", \"destChangeRanges\": ").append(candidate.destChangeRanges())
                .append(", \"destLine\": ").append((Object) candidate.destLine())
                .append(", \"destLines\": ").append((Object) candidate.destLines())
                .append('}');
        }
        return json.append(']').toString();
    }

    /** The commit history as JSON: the record serializer writes the same shape the manifest does. */
    private static final ObjectMapper HISTORY_MAPPER = new ObjectMapper();

    private static String historyJson(List<MovePreparation.TheirsCommit> history) {
        try {
            return HISTORY_MAPPER.writeValueAsString(history == null ? List.of() : history);
        } catch (JsonProcessingException e) {
            // The history is evidence riding the report: a serialization failure says nothing,
            // and the entry's own facts stand.
            return "[]";
        }
    }

    /** One side's whole-file sources as a JSON object: path to text, compact enough to embed. */
    private static String sourceMapJson(Map<String, String> sources) {
        StringBuilder json = new StringBuilder();
        json.append("{");
        int index = 0;
        for (Map.Entry<String, String> source : sources.entrySet()) {
            if (index > 0) {
                json.append(", ");
            }
            json.append(quote(source.getKey())).append(": ").append(quote(source.getValue()));
            index++;
        }
        json.append("}");
        return json.toString();
    }

    private static String summaryJson(MergeBatch.Summary summary, int generatedFiles, int compareOnlyFiles) {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("    \"files\": ").append(summary.files()).append(",\n");
        json.append("    \"cleanFiles\": ").append(summary.cleanFiles()).append(",\n");
        // Generated and compare-only files count in `files` and `cleanFiles` as usual; these are
        // the rebuild list's size and the review-only count, written always (zero included) so a
        // renderer distinguishes "none declared" from "the field is missing".
        json.append("    \"generatedFiles\": ").append(generatedFiles).append(",\n");
        json.append("    \"compareOnlyFiles\": ").append(compareOnlyFiles).append(",\n");
        json.append("    \"conflicts\": ").append(summary.conflicts()).append(",\n");
        json.append("    \"autoResolutions\": ").append(summary.autoResolutions()).append(",\n");
        json.append("    \"applicableResolutions\": ")
            .append(summary.applicableResolutions()).append(",\n");
        json.append("    \"reviewResolutions\": ").append(summary.reviewResolutions()).append(",\n");
        json.append("    \"manualResolutions\": ").append(summary.manualResolutions()).append(",\n");
        json.append("    \"replayedDecisions\": ").append(summary.replayedDecisions()).append(",\n");
        json.append("    \"suggestionResolutions\": ")
            .append(summary.suggestionResolutions()).append(",\n");
        json.append("    \"unappliedReplays\": ").append(summary.unappliedReplays()).append(",\n");
        // Blocks left marked with nothing to classify them as. A conflict count of zero is not a clean
        // file when these exist: the markers are still on disk, and the page must be able to say so.
        json.append("    \"leftoverBlocks\": ").append(summary.leftoverBlocks()).append(",\n");
        // The auto-merge guard's batch tally: lines of git's own auto-merge the tooling failed to
        // keep verbatim. Written even at zero so a renderer distinguishes "checked and clean" from
        // "never checked" — the per-file key carries which files ran it.
        json.append("    \"autoMergeGuardViolations\": ")
            .append(summary.autoMergeGuardViolations()).append(",\n");
        json.append("    \"attentionFiles\": ").append(summary.attentionFiles()).append(",\n");
        json.append("    \"dryRun\": ").append(summary.dryRun()).append(",\n");
        json.append("    \"fullyResolved\": ").append(summary.isFullyResolved()).append('\n');
        json.append("  }");
        return json.toString();
    }

    private static String filesJson(List<MergeConflictResolver.MergeReport> reports,
                                    java.util.Set<String> generatedPaths,
                                    java.util.Set<String> compareOnlyPaths) {
        StringBuilder json = new StringBuilder("[\n");
        for (int index = 0; index < reports.size(); index++) {
            json.append(fileJson(reports.get(index), generatedPaths, compareOnlyPaths));
            if (index < reports.size() - 1) {
                json.append(',');
            }
            json.append('\n');
        }
        return json.append("  ]").toString();
    }

    private static String fileJson(MergeConflictResolver.MergeReport report,
                                   java.util.Set<String> generatedPaths,
                                   java.util.Set<String> compareOnlyPaths) {
        StringBuilder json = new StringBuilder();
        json.append("    {\n");
        json.append("      \"filePath\": ").append(quote(report.getFilePath())).append(",\n");
        json.append("      \"branchName\": ").append(quote(report.getBranchName())).append(",\n");
        // Written even when false, the rule the leftover list and the changes follow: a renderer
        // distinguishes "not generated" from "the field is missing" — a report written before this
        // key existed reads as false, which is the truth for it.
        json.append("      \"generated\": ").append(generatedPaths.contains(report.getFilePath())).append(",\n");
        // The compare-only handling of MergeConfig's folder sets: visible for review, never merged
        // or applied, and regenerated by nothing — the key is written even when false, the same rule.
        json.append("      \"compareOnly\": ").append(!generatedPaths.contains(report.getFilePath())
            && compareOnlyPaths.contains(report.getFilePath())).append(",\n");
        json.append("      \"clean\": ").append(report.isClean()).append(",\n");
        // Written even when empty, so a renderer distinguishes "no leftovers" from a key it does not
        // know about — the same rule the resolutions' warnings list follows.
        json.append("      \"leftoverBlocks\": ").append(leftoverBlocksJson(report)).append(",\n");
        // The policy at FILE level as well as per conflict, and the measurement is what asked for it: under
        // `IGNORE_WHITESPACES` the whitespace-only vector has NO conflicts at all — the policy working, not the file
        // being trivially clean — so a report that said only "clean" would make "nothing to decide" and "the
        // comparison ignored what differed" read the same. The per-conflict key cannot carry that case, because the
        // case is precisely the one with no conflicts in it.
        json.append("      \"whitespacePolicy\": ")
            .append(quote(policyOf(report).name())).append(",\n");
        json.append("      \"summary\": ").append(quote(report.summarize())).append(",\n");
        // The whole-file versions of the three sides, written even when empty so a renderer distinguishes
        // "no sources" from a key it does not know about — the same rule the leftover list follows. The
        // review page shows these full sources in its editors and dims everything outside the block; a
        // null member (no stage-1 entry) is a fact about the merge, not a missing key.
        MergeConflictResolver.MergeReport.WholeSources sources = report.getWholeSources();
        json.append("      \"sources\": {\"ours\": ").append(quote(sources.ours()))
            .append(", \"theirs\": ").append(quote(sources.theirs()))
            .append(", \"base\": ").append(quote(sources.base()))
            .append("},\n");
        // The changes relative to HEAD, written even when empty so a renderer distinguishes "no changes"
        // from a key it does not know about: the review page shows them for every file the merge touched,
        // including the ones git resolved alone.
        json.append("      \"changes\": ").append(changesJson(report)).append(",\n");
        // The auto-merge guard's verdict on this file, written even when unchecked (a caller that
        // never ran the guard) so a renderer distinguishes "no verdict" from "no violations" — the
        // same rule the leftover list and the changes follow.
        json.append("      \"autoMergeGuard\": ").append(autoMergeGuardJson(report)).append(",\n");
        // A resolution's conflictIndex is its authoritative binding. Tiered resolution makes the
        // two arrays legitimately different in length: a conflict settled by another claim was
        // never asked and has no resolution. The page must not infer a pairing from position.
        json.append("      \"conflicts\": ").append(conflictsJson(report)).append(",\n");
        json.append("      \"resolutions\": ").append(resolutionsJson(report)).append('\n');
        json.append("    }");
        return json.toString();
    }

    /**
     * The blocks a marker-carrying run left marked that detection could not classify, as the page reads
     * them: where the block is, what left it marked, what the tool saw there, and the three sides the
     * reviewer will compare when they resolve it by hand — the same {@code sides} shape a conflict carries,
     * so the page renders leftover blocks with the same viewer it renders classified conflicts with.
     *
     * <p>These blocks have <b>no conflict entry</b> — that absence is the whole reason they need their own
     * key: the flat conflicts list cannot name a shape no detector recognises, and a report built from it
     * alone called such a file clean while its markers were still on disk (observed 2026-12-24 on a real
     * merge, sample-repo).
     */
    private static String changesJson(MergeConflictResolver.MergeReport report) {
        List<MergeConflictResolver.MergeReport.Change> changes = report.getChanges();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < changes.size(); index++) {
            MergeConflictResolver.MergeReport.Change change = changes.get(index);
            json.append("{\"oursStart\": ").append(change.oursStart())
                .append(", \"oursEnd\": ").append(change.oursEnd())
                .append(", \"theirsStart\": ").append(change.theirsStart())
                .append(", \"theirsEnd\": ").append(change.theirsEnd())
                .append(", \"kind\": ").append(quote(change.kind()))
                .append(", \"oursLines\": ").append(linesJson(change.oursLines()))
                .append(", \"theirsLines\": ").append(linesJson(change.theirsLines()))
                .append('}');
            if (index < changes.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    /**
     * The auto-merge guard's verdict on one file: whether the tooling kept every line git merged on
     * its own verbatim, and the disagreements when it did not — each naming the check that fired,
     * the git segment and line, and both texts. Written even when unchecked, so a renderer can tell
     * "no verdict" from "no violations" — the same rule the leftover list and the changes follow.
     */
    private static String autoMergeGuardJson(MergeConflictResolver.MergeReport report) {
        AutoMergeGuard.Result guard = report.getAutoMergeGuard();
        StringBuilder json = new StringBuilder();
        json.append("{\"checked\": ").append(guard.checked())
            .append(", \"violations\": [");
        List<AutoMergeGuard.Violation> violations = guard.violations();
        for (int index = 0; index < violations.size(); index++) {
            AutoMergeGuard.Violation violation = violations.get(index);
            if (index > 0) {
                json.append(", ");
            }
            json.append("{\"check\": ").append(quote(violation.check()))
                .append(", \"segment\": ").append(violation.segment())
                .append(", \"gitLine\": ").append(violation.gitLine())
                .append(", \"gitText\": ").append(quote(violation.gitText()))
                .append(", \"ourText\": ").append(quote(violation.ourText()))
                .append('}');
        }
        return json.append("]}").toString();
    }

    private static String linesJson(List<String> lines) {
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < lines.size(); index++) {
            json.append(quote(lines.get(index)));
            if (index < lines.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    private static String leftoverBlocksJson(MergeConflictResolver.MergeReport report) {
        List<MergeConflictResolver.MergeReport.LeftoverBlock> blocks = report.getLeftoverBlocks();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < blocks.size(); index++) {
            MergeConflictResolver.MergeReport.LeftoverBlock block = blocks.get(index);
            json.append("{\"startLine\": ").append(block.startLine())
                .append(", \"endLine\": ").append(block.endLine())
                .append(", \"outcome\": ").append(quote(block.outcome()))
                .append(", \"explanation\": ").append(quote(block.explanation()))
                .append(", \"sides\": ").append(sidesJson(block.baseCode(), block.branch1Code(),
                    block.branch2Code()))
                .append('}');
            if (index < blocks.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    private static String conflictsJson(MergeConflictResolver.MergeReport report) {
        List<Conflict> conflicts = report.getConflicts();
        List<ConflictState> states = report.getStates();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < conflicts.size(); index++) {
            Conflict conflict = conflicts.get(index);
            json.append("{\"type\": ").append(quote(conflict.getType().name()))
                .append(", \"description\": ").append(quote(conflict.getDescription()))
                // What KIND of change it is, beside what it is about: "import addition, both sides inserted" is
                // two facts, and the second is what tells a reviewer whether anything needs choosing (plan 4.12).
                .append(", \"shape\": ").append(quote(conflict.getShape().name()))
                .append(", \"region\": ").append(regionJson(conflict.getRegion()))
                .append(", \"signature\": ")
                    .append(quote(ConflictSignature.of(conflict).toFileName()))
                // Per-line composition (quality plan Phase 5, note 3): the segments that tile the
                // block's lines in all three coordinate systems, so the review page can render a
                // line's local / final / incoming view without recomputing positions. The page is a
                // reader of facts (DEC-027), and positions computed by the ported range builder are
                // exactly the facts it cannot have.
                .append(", \"composition\": ").append(compositionJson(report, conflict, index));
            if (index < states.size()) {
                // What became of this conflict. Written per conflict rather than per resolution because a
                // conflict another claim settled has no resolution of its own, and this key is the only
                // place it appears at all (plan step 4.20, DEC-046 clause 7). Omitted when the caller did
                // not track states, rather than inventing one.
                json.append(", \"state\": ").append(quote(states.get(index).name()));
            }
            json.append(", \"sides\": ")
                .append(sidesJson(conflict.getBaseCode(), conflict.getBranch1Code(), conflict.getBranch2Code()))
                .append(", \"handling\": ")
                .append(quote(conflict.getType().handling().name()));
            if (conflict.getType() == ConflictType.PARAM_ADD) {
                // The PARAM_ADD review facts (the ask of 2026-12-28): the enclosing method's name,
                // what each side added, and the call sites with their merged arguments — the list
                // the specialized UI combines with the signature suggestion. Written only for this
                // type, and only as the enrichment pass left them: null method and empty list are
                // honest states ("could not be named", "no callers found"), not omissions.
                json.append(", \"method\": ")
                    .append(conflict.getMethodName() == null ? "null" : quote(conflict.getMethodName()));
                ParamAddInfo paramAdd = conflict.getParamAddInfo();
                if (paramAdd != null) {
                    json.append(", \"paramAdd\": {\"baseInferred\": ").append(paramAdd.baseInferred())
                        .append(", \"oursAdded\": ").append(linesJson(paramAdd.oursAdded()))
                        .append(", \"theirsAdded\": ").append(linesJson(paramAdd.theirsAdded()))
                        .append('}');
                }
                if (!conflict.getCallSites().isEmpty()) {
                    json.append(", \"callSites\": [");
                    for (int site = 0; site < conflict.getCallSites().size(); site++) {
                        CallSite callSite = conflict.getCallSites().get(site);
                        json.append("{\"file\": ").append(quote(callSite.filePath()))
                            .append(", \"line\": ")
                            .append(callSite.line() == null ? "null" : callSite.line().toString())
                            .append(", \"ours\": ")
                            .append(callSite.oursArgs() == null ? "null" : quote(callSite.oursArgs()))
                            .append(", \"theirs\": ")
                            .append(callSite.theirsArgs() == null ? "null" : quote(callSite.theirsArgs()))
                            .append(", \"union\": ")
                            .append(callSite.unionArgs() == null ? "null" : quote(callSite.unionArgs()))
                            .append(", \"note\": ")
                            .append(callSite.note() == null ? "null" : quote(callSite.note()))
                            .append('}');
                        if (site < conflict.getCallSites().size() - 1) {
                            json.append(", ");
                        }
                    }
                    json.append(']');
                }
            }
            MovePreparation preparation = conflict.getMovePreparation();
            if (preparation != null) {
                // What moved, beside the answer: the kickoff stamped the preparation run's facts
                // onto the block they explain (the move map's from/to, the status, the other side's
                // change, and the patch to apply at the destination). The page renders them on the
                // conflict's card - a reviewer accepting the prepared removal reads the move in the
                // same view - and the patch travels so the destination edit needs no manifest
                // open. Absent when no preparation explains this block, which is the honest state.
                json.append(", \"movePreparation\": {\"kind\": ").append(quote(preparation.kind()))
                    .append(", \"name\": ").append(quote(preparation.name()))
                    .append(", \"from\": ").append(quote(preparation.from()))
                    .append(", \"to\": ").append(quote(preparation.to()))
                    .append(", \"status\": ").append(quote(preparation.status().name()))
                    .append(", \"reason\": ").append(quote(preparation.reason()))
                    .append(", \"theirChangeRanges\": ").append(preparation.theirChangeRanges())
                    .append(", \"destDiffersFromBase\": ").append(preparation.destDiffersFromBase())
                    .append(", \"hasDestinationEdit\": ").append(preparation.hasDestinationEdit())
                    .append(", \"patch\": ").append(quote(preparation.patch()))
                    .append('}');
            }
            MoveBlockSummary summary = conflict.getMoveBlockSummary();
            if (summary != null) {
                // The block-level tally beside the single entry: the page's actionable card reads
                // the move's scope and the changes preparation left behind off it, so the card
                // never names one entry as if it were the whole move.
                json.append(", \"moveBlockSummary\": {\"from\": ").append(quote(summary.from()))
                    .append(", \"to\": ").append(quote(summary.to()))
                    .append(", \"declared\": ").append(summary.declared())
                    .append(", \"prepared\": ").append(summary.prepared())
                    .append(", \"withPatch\": ").append(summary.withPatch())
                    .append(", \"unprepared\": [");
                List<MoveBlockSummary.Unprepared> unprepared = summary.unprepared();
                for (int unpreparedIndex = 0; unpreparedIndex < unprepared.size(); unpreparedIndex++) {
                    MoveBlockSummary.Unprepared entry = unprepared.get(unpreparedIndex);
                    json.append("{\"name\": ").append(quote(entry.name()))
                        .append(", \"status\": ").append(quote(entry.status()))
                        .append(", \"reason\": ").append(quote(entry.reason()))
                        .append(", \"theirChangeRanges\": ").append(entry.theirChangeRanges())
                        .append('}');
                    if (unpreparedIndex < unprepared.size() - 1) {
                        json.append(", ");
                    }
                }
                json.append("]}");
            }
            json.append('}');
            if (index < conflicts.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    /**
     * One conflict's per-line composition, as the page reads it (quality plan Phase 5, note 3).
     *
     * <p>The segments come from {@link BlockComposition#segments}, which is the module's one
     * implementation of "which stretch of the block changed on which side" — the page must not
     * carry a second spelling of it. The policy is the paired resolution's, falling back to the
     * report's: the composition has to be computed under the comparison the answer was reached
     * under, or the page would show a different segmentation from the one the decisions were made
     * against.
     *
     * <p>{@code composable: false} with no segments is the no-base case: the ranges are built
     * against a base, so a two-sided block has no coordinates to place an answer between — the
     * same limit {@link BlockSplice} records. The page renders an explicit note for it rather
     * than showing one column and pretending.
     */
    private static String compositionJson(MergeConflictResolver.MergeReport report,
                                          Conflict conflict, int index) {
        String base = conflict.getBaseCode();
        if (base == null || base.isBlank()) {
            return "{\"composable\": false, \"segments\": []}";
        }
        ConflictResolution resolution = resolutionAt(report, index);
        ComparisonPolicy policy = resolution != null
            ? resolution.getWhitespacePolicy()
            : policyOf(report);
        StringBuilder json = new StringBuilder("{\"composable\": true, \"segments\": [");
        List<BlockComposition.Segment> segments = BlockComposition.segments(base,
            conflict.getBranch1Code(), conflict.getBranch2Code(), policy);
        for (int position = 0; position < segments.size(); position++) {
            BlockComposition.Segment segment = segments.get(position);
            if (position > 0) {
                json.append(", ");
            }
            json.append("{\"kind\": ").append(quote(segment.kind().name()))
                .append(", \"baseStart\": ").append(segment.baseStart())
                .append(", \"baseEnd\": ").append(segment.baseEnd())
                .append(", \"leftStart\": ").append(segment.leftStart())
                .append(", \"leftEnd\": ").append(segment.leftEnd())
                .append(", \"rightStart\": ").append(segment.rightStart())
                .append(", \"rightEnd\": ").append(segment.rightEnd())
                .append('}');
        }
        return json.append("]}").toString();
    }

    /** The resolution explicitly bound to a conflict, or null for a conflict another claim settled. */
    private static ConflictResolution resolutionAt(MergeConflictResolver.MergeReport report,
                                                   int conflictIndex) {
        for (MergeConflictResolver.MergeReport.ResolutionBinding binding
                : report.getResolutionBindings()) {
            if (binding.conflictIndex() == conflictIndex) {
                return binding.resolution();
            }
        }
        return null;
    }

    private static String resolutionsJson(MergeConflictResolver.MergeReport report) {
        List<MergeConflictResolver.MergeReport.ResolutionBinding> bindings =
            report.getResolutionBindings();
        List<ConflictResolution> applicable = report.getIndependentlyApplicable();
        List<Conflict> conflicts = report.getConflicts();

        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < bindings.size(); index++) {
            MergeConflictResolver.MergeReport.ResolutionBinding binding = bindings.get(index);
            ConflictResolution resolution = binding.resolution();
            Conflict boundConflict = binding.paired() && binding.conflictIndex() < conflicts.size()
                ? conflicts.get(binding.conflictIndex())
                : null;
            json.append("{\n");
            json.append("          \"conflictIndex\": ")
                .append(binding.paired() ? Integer.toString(binding.conflictIndex()) : "null")
                .append(",\n");
            // The conflict's signature, not the resolution's: a stored replay legitimately carries
            // the sides of the decision it came from, while the page must key the decision on the
            // incoming conflict this binding answers.
            json.append("          \"conflictSignature\": ")
                .append(boundConflict == null ? "null"
                    : quote(ConflictSignature.of(boundConflict).toFileName()))
                .append(",\n");
            json.append("          \"type\": ").append(quote(resolution.getType().name()))
                .append(",\n");
            json.append("          \"kind\": ").append(quote(resolution.getKind().name()))
                .append(",\n");
            json.append("          \"strategy\": ")
                .append(quote(resolution.getResolutionStrategy().name())).append(",\n");
            json.append("          \"verification\": ")
                .append(quote(resolution.getVerification().name())).append(",\n");
            // The evidence the answer rests on, as an ordered name rather than prose: the page
            // owns the wording (DEC-027), and this is what it compares when two resolutions
            // disagree about one block.
            json.append("          \"analysisLevel\": ")
                .append(quote(resolution.getAnalysisLevel().name())).append(",\n");
            json.append("          \"region\": ").append(regionJson(resolution.getRegion()))
                .append(",\n");
            json.append("          \"independentlyApplicable\": ")
                .append(applicable.contains(resolution)).append(",\n");
            json.append("          \"sticky\": ").append(resolution.isSticky()).append(",\n");
            json.append("          \"explanation\": ").append(quote(resolution.getExplanation()))
                .append(",\n");
            // Written even when empty, so a renderer distinguishes "no caveats" from a
            // key it does not know about.
            json.append("          \"warnings\": ").append(stringListJson(resolution.getWarnings()))
                .append(",\n");
            json.append("          \"resolvedCode\": ").append(quote(resolution.getResolvedCode()))
                .append(",\n");
            // Who the answer is credited to. Written always — a missing key would leave a renderer
            // guessing whether "tool" was meant or an older report — and never empty: the default
            // is filled on the resolution.
            json.append("          \"resolvedBy\": ").append(quote(resolution.getResolvedBy()))
                .append(",\n");
            json.append("          \"signature\": ")
                .append(quote(ConflictSignature.of(resolution.getType(), resolution.getFilePath(),
                        resolution.getBranch1Code(), resolution.getBranch2Code()).toFileName()))
                .append(",\n");
            json.append("          \"sides\": ").append(sidesJson(resolution)).append(",\n");
            // The comparison policy the decision was reached under (plan step 4.10's second remainder). A reviewer
            // reading an answer that ignored whitespace, or that trimmed it, is reading a DIFFERENT answer from the
            // one a strict comparison would have produced - and the policy is the only thing that says which. It is
            // written per conflict because the policy is a property of the run that produced that resolution, and a
            // report whose answers were composed under two policies would be lying if it named one.
            json.append("          \"whitespacePolicy\": ")
                .append(quote(resolution.getWhitespacePolicy().name())).append(",\n");
            json.append("          \"suggestion\": ").append(suggestionJson(resolution)).append(",\n");
            // And ALL of them, in the order the producers offered them, because more than one producer can answer
            // one conflict (plan step 4.17): the first element is the same answer `suggestion` carries, so a
            // consumer that predates this key and one that reads it see the same primary, and only the second
            // learns that an alternative exists. Additive on purpose — replacing `suggestion` would break the page
            // and the decisions export for a capability they do not need to know about yet.
            json.append("          \"suggestions\": ")
                .append(suggestionsJson(resolution)).append(",\n");
            // What this answer also touches outside its own block (ResolutionEffect): the review
            // reads the whole blast radius of a decision from here - a renumbered role sequence
            // saying it set the sibling COUNT and which ordinals moved - and the decisions export
            // replays a targeted effect with the accepted answer, so the sibling block receives
            // it when the carrying decision is applied.
            json.append("          \"effects\": ").append(effectsJson(resolution)).append(",\n");
            json.append("          \"fixPaths\": ").append(fixPathsJson(resolution)).append('\n');
            json.append("        }");
            if (index < bindings.size() - 1) {
                json.append(',');
            }
            json.append('\n');
        }
        return json.append("      ]").toString();
    }

    /**
     * The suggestion a resolution carries, or {@code null} (plan step 4.16).
     *
     * <p>Written as an object rather than flattened onto the resolution, because it is a different kind of thing
     * with its own provenance: the page renders it as <em>the proposed result</em> with its basis beside it, and
     * "the word-level comparison produced this" and "a model proposed this" deserve different amounts of trust
     * from the person reading them. A suggestion whose basis is invisible invites blind acceptance, which is why
     * {@code provenance} and {@code confidence} travel with the code rather than only the code.
     *
     * <p>{@code null} when there is none, so a renderer distinguishes "no suggestion" from an empty one.
     */
    /**
     * Every suggestion a resolution carries, as a JSON array; {@code []} when there are none.
     *
     * <p>One renderer for one suggestion, used by both keys, so the two cannot describe the same answer differently:
     * {@code suggestions[0]} and {@code suggestion} are the same object by construction.
     */
    private static String suggestionsJson(ConflictResolution resolution) {
        StringBuilder json = new StringBuilder("[");
        List<Suggestion> all = resolution.getSuggestions();
        for (int index = 0; index < all.size(); index++) {
            if (index > 0) {
                json.append(", ");
            }
            json.append(suggestionJson(all.get(index)));
        }
        return json.append(']').toString();
    }

    /**
     * The cross-block effects a resolution carries, as a JSON array; {@code []} when it has none.
     *
     * <p>Each effect names its target, describes the change in the reviewer's language, and carries
     * the code and the target's region when the effect is applicable rather than describe-only.
     * The region is what lets the decisions export replay the effect with the accepted answer:
     * the sibling block it names receives the code when the carrying decision is applied, and the
     * report's reconciliation says so beside the answer.
     */
    private static String effectsJson(ConflictResolution resolution) {
        StringBuilder json = new StringBuilder("[");
        List<ResolutionEffect> effects = resolution.getEffects();
        for (int index = 0; index < effects.size(); index++) {
            if (index > 0) {
                json.append(", ");
            }
            ResolutionEffect effect = effects.get(index);
            json.append("{ \"target\": ").append(quote(effect.target()))
                .append(", \"description\": ").append(quote(effect.description()))
                .append(", \"newCode\": ")
                .append(effect.newCode() == null ? "null" : quote(effect.newCode()))
                .append(", \"targetRegion\": ")
                .append(effect.targetRegion() == null ? "null" : regionJson(effect.targetRegion()))
                .append(" }");
        }
        return json.append(']').toString();
    }

    /**
     * The policy a report was produced under: the first resolution's, or the default when there are none.
     *
     * <p>A report with no resolutions has no conflict to read a policy from — which is exactly the case the file-level
     * key exists for — so the caller's policy is carried on the report itself rather than inferred from an answer that
     * does not exist.
     */
    private static ComparisonPolicy policyOf(MergeConflictResolver.MergeReport report) {
        for (ConflictResolution resolution : report.getResolutions()) {
            if (resolution != null) {
                return resolution.getWhitespacePolicy();
            }
        }
        return report.getWhitespacePolicy();
    }

    private static String suggestionJson(ConflictResolution resolution) {
        return suggestionJson(resolution.getSuggestion());
    }

    private static String suggestionJson(Suggestion suggestion) {
        if (suggestion == null) {
            return "null";
        }
        return new StringBuilder("{")
            .append("\"code\": ").append(quote(suggestion.code()))
            .append(", \"explanation\": ").append(quote(suggestion.explanation()))
            .append(", \"provenance\": ").append(quote(suggestion.provenance()))
            .append(", \"analysisLevel\": ").append(quote(suggestion.analysisLevel().name()))
            .append(", \"confidence\": ").append(quote(suggestion.confidence().name()))
            .append(", \"warnings\": ").append(stringListJson(suggestion.warnings()))
            // Both the verdict and its detail: a reviewer deciding whether to trust an answer needs to know what
            // the verifier said about it, not only that something was said.
            .append(", \"verification\": ").append(quote(suggestion.verification().name()))
            .append(", \"verificationDetail\": ").append(quote(suggestion.verificationDetail()))
            .append('}')
            .toString();
    }

    /**
     * The three sides a reviewer compares, beside the resolved code (plan step 4.2).
     *
     * <p>A review display that shows only the answer cannot be reviewed: the question is always what the two
     * branches did to the same lines, and which of them the resolution kept. The texts are already here — the
     * resolution carries all three — so this is an omission rather than missing information.</p>
     *
     * <p><strong>Why a report may carry text where the class index may not.</strong> DEC-040 D2 says the model
     * stores pointers, never copies, because a copy can silently disagree with the file it describes. That rule
     * holds for the index, which describes <em>one</em> current file. A report describes <em>three</em> file
     * states that the merge already reconciled and that no single file still holds — there is nothing to point
     * at — and its whole purpose is to be read by a human. The pointer rule's guard is kept anyway: the sides
     * are the resolver's own input, carried verbatim.</p>
     */
    private static String sidesJson(ConflictResolution resolution) {
        return sidesJson(resolution.getBaseCode(), resolution.getBranch1Code(),
            resolution.getBranch2Code());
    }

    /**
     * The same three sides, from a {@link Conflict} - which is where the review page's decision KEY comes
     * from, because a replayed resolution no longer holds the conflict's own sides.
     */
    private static String sidesJson(String base, String branch1, String branch2) {
        return "{\"base\": " + quote(base)
            + ", \"branch1\": " + quote(branch1)
            + ", \"branch2\": " + quote(branch2) + "}";
    }

    private static String fixPathsJson(ConflictResolution resolution) {
        List<FixPath> fixPaths = resolution.getAlternativePaths();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < fixPaths.size(); index++) {
            FixPath fixPath = fixPaths.get(index);
            json.append("{\"description\": ").append(quote(fixPath.getDescription()))
                .append(", \"options\": ").append(stringListJson(fixPath.getOptions()))
                // The code a choice would apply, when the fix path carries one: a proposer's answer does (plan
                // step 4.4), so a page can prefill its editor instead of asking a reviewer to copy the code out
                // of a justification. Empty for the fix paths that only describe a direction.
                .append(", \"suggestedCode\": ").append(quote(fixPath.getSuggested() == null
                    ? ""
                    : fixPath.getSuggested().getResolvedCode()))
                .append(", \"recommended\": ").append(quote(fixPath.getRecommended()))
                // Per-option codes: the code choosing each option would apply, when it is derivable
                // ("Apply branch 1" is branch 1's text). Absent for options whose answer a reviewer
                // writes, and written even when empty so the page can tell "none derivable" from a
                // key it does not know.
                .append(", \"optionCodes\": ").append(optionCodesJson(fixPath))
                .append(", \"justification\": ").append(quote(fixPath.getJustification()))
                .append(", \"impact\": ").append(quote(fixPath.getImpact()))
                .append('}');
            if (index < fixPaths.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    /** One fix path's derivable option codes as a JSON object; empty when none is derivable. */
    private static String optionCodesJson(FixPath fixPath) {
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        for (var entry : fixPath.getOptionCodes().entrySet()) {
            if (!first) {
                json.append(", ");
            }
            first = false;
            json.append(quote(entry.getKey())).append(": ").append(quote(entry.getValue()));
        }
        return json.append('}').toString();
    }

    private static String regionJson(Region region) {
        if (region == null || !region.isKnown()) {
            return "null";
        }
        return "{\"startLine\": " + region.startLine()
            + ", \"endLine\": " + region.endLine() + "}";
    }

    private static String stringListJson(List<String> values) {
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            json.append(quote(values.get(index)));
            if (index < values.size() - 1) {
                json.append(", ");
            }
        }
        return json.append(']').toString();
    }

    /**
     * Quote a string as JSON, escaping the characters that matter and handling
     * {@code null} as a JSON null rather than the text "null".
     */
    static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 2);
        escaped.append('"');
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }

    /**
     * The default report location for a module: derived output under
     * {@code .jcodebuddy/}, which is ignored by default (DEC-026).
     */
    public static Path defaultTarget(Path moduleRoot) {
        return moduleRoot.resolve(".jcodebuddy").resolve("metadata")
            .resolve("merge-report.json");
    }

    /**
     * The metadata path for a set of reports, for callers that want a list.
     */
    public static List<String> describePaths(List<MergeConflictResolver.MergeReport> reports) {
        List<String> paths = new ArrayList<>();
        for (MergeConflictResolver.MergeReport report : reports) {
            paths.add(report.getFilePath());
        }
        return paths;
    }
}
