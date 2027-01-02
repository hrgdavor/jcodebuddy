// {@link com.codebuddy.merge.MergeReportWriterTest} Tests for the JSON metadata and the Bun-rendered report.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;
import org.junit.jupiter.api.DisplayName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The report follows this repository's split: Java writes the facts, a Bun script
 * renders one self-contained HTML file. These tests hold both halves to their
 * contract, and skip the renderer half when Bun is not installed rather than
 * failing on a machine that cannot run it.
 */
class MergeReportWriterTest {

    @TempDir
    Path tempDir;

    private static final String BASE =
        "import java.util.List;\n"
            + "import java.util.Map;\n"
            + "class Payment {\n"
            + "    void a() {\n"
            + "        audit();\n"
            + "    }\n"
            + "    void b() {\n"
            + "    }\n"
            + "}\n";

    private static final String BRANCH1 =
        "import java.util.List;\n"
            + "import java.util.Map;\n"
            + "import java.math.BigDecimal;\n"
            + "class Payment {\n"
            + "    void a() {\n"
            + "        audit();\n"
            + "    }\n"
            + "    void b() {\n"
            + "    }\n"
            + "}\n";

    private static final String BRANCH2 =
        "import java.util.List;\n"
            + "import java.util.Map;\n"
            + "import java.time.Instant;\n"
            + "class Payment {\n"
            + "    void a() {\n"
            + "        audit();\n"
            + "    }\n"
            + "}\n";

    private MergeBatch batch() {
        MergeConflictResolver resolver = new MergeConflictResolver.Builder()
            .setBranchName("feature")
            .setHistoryPath(tempDir.resolve("history").resolve("feature"))
            .setTypeContext(TestTypeContexts.jdk())
            .build();
        return MergeBatch.using(resolver)
            .add("Payment.java", BASE, BRANCH1, BRANCH2);
    }

    // ------------------------------------------------------------ JSON writer

    @Test
    @DisplayName("writes well-formed metadata containing the summary and every file")
    void writesMetadata() throws IOException {
        Path target = MergeReportWriter.defaultTarget(tempDir);

        MergeReportWriter.write(target, batch());

        assertTrue(Files.isRegularFile(target), "the report must be written");
        String json = Files.readString(target, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"schemaVersion\": 2"), json);
        assertTrue(json.contains("\"summary\""), json);
        assertTrue(json.contains("\"Payment.java\""), json);
        assertTrue(json.contains("\"IMPORT_ADD\""), json);
        assertTrue(json.contains("\"fixPaths\""), json);
    }

    @Test
    @DisplayName("the generated marking writes a per-file key and a summary count, always present")
    void generatedMarkingIsWrittenPerFileAndCounted() throws IOException {
        MergeConflictResolver.MergeReport gen = new MergeConflictResolver.MergeReport(
            "src/generated/Gen.java", List.of(), List.of(), "feature");
        MergeConflictResolver.MergeReport hand = new MergeConflictResolver.MergeReport(
            "src/main/Hand.java", List.of(), List.of(), "feature");
        MergeBatch.Summary summary = MergeBatch.of(List.of(gen, hand), true).summarize();

        String json = MergeReportWriter.toJson(List.of(gen, hand), summary,
            java.util.Set.of("src/generated/Gen.java"));
        JsonNode parsed = new ObjectMapper().readTree(json);
        assertTrue(parsed.path("files").get(0).path("generated").asBoolean(false),
            "the named prefix's file is generated: " + json);
        assertFalse(parsed.path("files").get(1).path("generated").asBoolean(true),
            "the key is written for every file, false included: " + json);
        assertEquals(1, parsed.path("summary").path("generatedFiles").asInt(-1), json);

        // The overload without prefixes still works and marks nothing: a caller that never names a
        // prefix gets the old report shape plus the always-present zero.
        String plain = MergeReportWriter.toJson(List.of(gen, hand), summary);
        JsonNode plainParsed = new ObjectMapper().readTree(plain);
        assertFalse(plainParsed.path("files").get(0).path("generated").asBoolean(true), plain);
        assertEquals(0, plainParsed.path("summary").path("generatedFiles").asInt(-1), plain);
    }

    @Test
    @DisplayName("carries the three sides beside the resolved code, so a reviewer can compare them (4.2)")
    void carriesTheThreeSides() throws IOException {
        Path target = MergeReportWriter.defaultTarget(tempDir);

        MergeReportWriter.write(target, batch());

        String json = Files.readString(target, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"sides\""), json);
        // The two branches' additions are what a reviewer compares, and they exist nowhere else in the
        // report: without them the page can only show the answer, never the question.
        assertTrue(json.contains("import java.math.BigDecimal;"), "branch 1's side: " + json);
        assertTrue(json.contains("import java.time.Instant;"), "branch 2's side: " + json);
        assertTrue(json.contains("\"base\""), json);
        assertTrue(json.contains("\"branch1\""), json);
        assertTrue(json.contains("\"branch2\""), json);
    }

    @Test
    @DisplayName("writes the whole-file sources key, nulls when the caller carries none")
    void carriesWholeSources() throws IOException {
        Path target = MergeReportWriter.defaultTarget(tempDir);

        MergeReportWriter.write(target, batch());

        String json = Files.readString(target, StandardCharsets.UTF_8);
        JsonNode file = new ObjectMapper().readTree(json).get("files").get(0);
        // The batch starts from three versions rather than a marker-carrying file, so no parser
        // reconstructed whole sides: the key exists with nulls rather than being missing — the page
        // distinguishes "no sources" from a key it does not know about, the same rule as leftovers.
        assertTrue(file.get("sources") != null, json);
        assertTrue(file.get("sources").get("ours").isNull(), file.toString());
        assertTrue(file.get("sources").get("theirs").isNull(), file.toString());
        assertTrue(file.get("sources").get("base").isNull(), file.toString());

        // A report carrying them writes the texts verbatim, and a merge without a stage-1 entry keeps
        // its base null instead of inventing one.
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport("A.java",
            List.of(), List.of(), "feature", List.of(), ComparisonPolicy.DEFAULT, List.of(),
            new MergeConflictResolver.MergeReport.WholeSources("ours text\n", "theirs text\n", null));
        String writtenJson = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());
        JsonNode written = new ObjectMapper().readTree(writtenJson).get("files").get(0);
        assertEquals("ours text\n", written.get("sources").get("ours").asText(), written.toString());
        assertEquals("theirs text\n", written.get("sources").get("theirs").asText(), written.toString());
        assertTrue(written.get("sources").get("base").isNull(), written.toString());
    }

    @Test
    @DisplayName("changes relative to HEAD travel with the file, empty list when there are none")
    void carriesChanges() throws IOException {
        Path target = MergeReportWriter.defaultTarget(tempDir);

        MergeReportWriter.write(target, batch());

        JsonNode file = new ObjectMapper().readTree(Files.readString(target, StandardCharsets.UTF_8))
            .get("files").get(0);
        // Written even when empty: the page distinguishes "no changes" from a key it does not know.
        assertTrue(file.get("changes").isArray() && file.get("changes").isEmpty(), file.toString());

        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport("A.java",
            List.of(), List.of(), "feature", List.of(), ComparisonPolicy.DEFAULT, List.of(),
            MergeConflictResolver.MergeReport.WholeSources.EMPTY)
            .withChanges(List.of(new MergeConflictResolver.MergeReport.Change(0, 0, 0, 3, "INSERTION",
                List.of(), List.of("a", "b", "c"))));
        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());
        JsonNode change = new ObjectMapper().readTree(json).get("files").get(0)
            .get("changes").get(0);
        assertEquals(0, change.get("oursStart").asInt(), change.toString());
        assertEquals(0, change.get("oursEnd").asInt(), change.toString());
        assertEquals("INSERTION", change.get("kind").asText(), change.toString());
        assertEquals(3, change.get("theirsLines").size(), change.toString());
        assertEquals("c", change.get("theirsLines").get(2).asText(), change.toString());
        assertEquals(0, change.get("oursLines").size(), change.toString());
    }

    @Test
    @DisplayName("a prepared move rides on its conflict, so the page can say what moved")
    void carriesMovePreparation() {
        MovePreparation preparation = new MovePreparation("member", "rotateNumber",
            "old/Service.java", "new/CampaignManager.java", MovePreparation.Status.PREPARED,
            null, 2, false, "moved text\n",
            "--- a/new/CampaignManager.java\n+++ b/new/CampaignManager.java\n@@ -1 +1 @@\n-old\n+new\n");
        Conflict conflict = new Conflict(ConflictType.DELETE_VS_KEEP, "old/Service.java",
                "removed here while the other side kept it", "kept line\n", "kept line\n", "")
            .withMovePreparation(preparation)
            .withMoveBlockSummary(new MoveBlockSummary("old/Service.java",
                "new/CampaignManager.java", 3, 2, 1,
                List.of(new MoveBlockSummary.Unprepared("getNext", "UNRESOLVABLE",
                    "the change does not locate in the moved copy", 1))));
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "old/Service.java", List.of(conflict), List.of(), "feature", List.of(),
            ComparisonPolicy.DEFAULT, List.of());

        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());
        JsonNode written = new ObjectMapper().readTree(json).get("files").get(0);
        JsonNode prep = written.get("conflicts").get(0).get("movePreparation");
        assertTrue(prep != null && !prep.isNull(),
            "the conflict carries its preparation, or the page cannot say what moved: " + json);
        assertEquals("member", prep.get("kind").asText());
        assertEquals("rotateNumber", prep.get("name").asText());
        assertEquals("old/Service.java", prep.get("from").asText());
        assertEquals("new/CampaignManager.java", prep.get("to").asText());
        assertEquals("PREPARED", prep.get("status").asText());
        assertTrue(prep.get("reason").isNull());
        assertEquals(2, prep.get("theirChangeRanges").asInt());
        assertTrue(prep.get("hasDestinationEdit").asBoolean());
        assertTrue(prep.get("patch").asText().contains("CampaignManager.java"));

        // The block-level tally beside the entry: the page's actionable card reads the move's
        // scope and the changes preparation left behind off it.
        JsonNode block = written.get("conflicts").get(0).get("moveBlockSummary");
        assertTrue(block != null && !block.isNull(),
            "the conflict carries its block-level tally: " + json);
        assertEquals("old/Service.java", block.get("from").asText());
        assertEquals("new/CampaignManager.java", block.get("to").asText());
        assertEquals(3, block.get("declared").asInt());
        assertEquals(2, block.get("prepared").asInt());
        assertEquals(1, block.get("withPatch").asInt());
        assertEquals(1, block.get("unprepared").size());
        assertEquals("getNext", block.get("unprepared").get(0).get("name").asText());
        assertEquals("UNRESOLVABLE", block.get("unprepared").get(0).get("status").asText());
        assertEquals(1, block.get("unprepared").get(0).get("theirChangeRanges").asInt());

        // The same report shape without a preparation: the key is absent, not null. "No preparation
        // explains this block" is the honest state, and the page hides its panel on the absent key.
        Conflict plain = new Conflict(ConflictType.DELETE_VS_KEEP, "old/Service.java",
            "removed here", "kept line\n", "kept line\n", "");
        String plainJson = MergeReportWriter.toJson(List.of(new MergeConflictResolver.MergeReport(
            "old/Service.java", List.of(plain), List.of(), "feature", List.of(),
            ComparisonPolicy.DEFAULT, List.of())),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());
        assertTrue(new ObjectMapper().readTree(plainJson).get("files").get(0)
            .get("conflicts").get(0).path("movePreparation").isMissingNode(), plainJson);
    }

    @Test
    @DisplayName("the report carries the preparation manifest for the moves view, and absence is absence")
    void carriesMovePrepManifest() {
        MovePreparation prepared = new MovePreparation("member", "canPong", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.PREPARED, null,
            1, false, "the whole prepared file\n",
            "@@ -1,2 +1,2 @@\n-old\n+new\n", 3, 4, 5, 6, "the base member\n");
        MovePreparation unplaced = new MovePreparation("member", "getNext", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.UNRESOLVABLE,
            "the change does not locate in the moved copy", 2, false, null, null);
        MovePreparer.Manifest manifest = new MovePreparer.Manifest("base", "ours", "theirs",
            List.of(prepared, unplaced), java.util.Map.of("modules/example/PingManagerImpl.java",
                "ours at the destination\n"),
            java.util.Map.of("Widget.java", "theirs at the old home\n"));
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "Widget.java", List.of(), List.of(), "feature", List.of(),
            ComparisonPolicy.DEFAULT, List.of());

        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize(),
            java.util.Set.of(), java.util.Set.of(), manifest);
        JsonNode written = new ObjectMapper().readTree(json);
        JsonNode mergePrep = written.get("mergePrep");
        assertTrue(mergePrep != null && !mergePrep.isNull(),
            "the report carries the manifest, or the moves view has nothing to triage: " + json);
        assertEquals("base", mergePrep.get("baseRef").asText());
        assertEquals("ours", mergePrep.get("oursRef").asText());
        assertEquals("theirs", mergePrep.get("theirsRef").asText());
        JsonNode entries = mergePrep.get("preparations");
        assertTrue(entries.isArray() && entries.size() == 2, entries.toString());
        assertEquals("canPong", entries.get(0).get("name").asText());
        assertEquals("PREPARED", entries.get(0).get("status").asText());
        assertEquals(1, entries.get(0).get("theirChangeRanges").asInt());
        assertTrue(entries.get(0).get("patch").asText().contains("@@"));
        assertEquals("UNRESOLVABLE", entries.get(1).get("status").asText());
        assertEquals(2, entries.get(1).get("theirChangeRanges").asInt());
        assertTrue(entries.get(1).get("patch").isNull());
        // The panes' facts ride the row: the prepared member text, and the member's window in
        // each file it is read in (null when the entry was never placed).
        assertEquals("the whole prepared file\n", entries.get(0).get("preparedDest").asText());
        assertEquals(3, entries.get(0).get("destLine").asInt());
        assertEquals(4, entries.get(0).get("destLines").asInt());
        assertEquals(5, entries.get(0).get("srcLine").asInt());
        assertEquals(6, entries.get(0).get("srcLines").asInt());
        assertTrue(entries.get(1).get("destLine").isNull());
        // The base's own copy of the member rides the row for the page's diffs; an entry that
        // was never placed carries none.
        assertEquals("the base member\n", entries.get(0).get("baseMember").asText());
        assertTrue(entries.get(1).get("baseMember").isNull());
        assertEquals("ours at the destination\n", written.get("mergePrep")
            .get("oursSources").get("modules/example/PingManagerImpl.java").asText());
        assertEquals("theirs at the old home\n", written.get("mergePrep")
            .get("theirsSources").get("Widget.java").asText());

        // No manifest at all - no preparation run for this repository - is the honest absence:
        // the key is missing, not null and not an empty list.
        String plainJson = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());
        assertTrue(new ObjectMapper().readTree(plainJson).path("mergePrep").isMissingNode(), plainJson);
        // A manifest that prepared nothing is the same absence: an empty list is not a triage page.
        String emptyJson = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize(),
            java.util.Set.of(), java.util.Set.of(),
            new MovePreparer.Manifest(null, null, null, List.of()));
        assertTrue(new ObjectMapper().readTree(emptyJson).path("mergePrep").isMissingNode(), emptyJson);
    }

    @Test
    @DisplayName("every conflict carries its per-line composition (quality plan Phase 5, note 3)")
    void compositionPerConflict() throws IOException {
        Path target = MergeReportWriter.defaultTarget(tempDir);

        MergeReportWriter.write(target, batch());

        JsonNode root = new ObjectMapper()
            .readTree(Files.readString(target, StandardCharsets.UTF_8));
        JsonNode conflicts = root.get("files").get(0).get("conflicts");
        assertTrue(conflicts.isArray() && !conflicts.isEmpty(), "the batch has a conflict: " + root);
        for (JsonNode conflict : conflicts) {
            JsonNode composition = conflict.get("composition");
            assertTrue(composition != null,
                "every conflict carries its composition, or the page cannot say why: " + root);
            assertTrue(composition.get("composable").asBoolean(),
                "the batch's conflicts have a base side: " + root);
            JsonNode segments = composition.get("segments");
            assertTrue(segments.isArray() && !segments.isEmpty(), root.toString());
            for (JsonNode segment : segments) {
                // The six coordinates and the kind are the whole payload the page reads —
                // positions computed by the ported range builder are the fact the page cannot
                // have itself (DEC-027).
                assertTrue(segment.has("kind")
                        && segment.has("baseStart") && segment.has("baseEnd")
                        && segment.has("leftStart") && segment.has("leftEnd")
                        && segment.has("rightStart") && segment.has("rightEnd"),
                    segment.toString());
            }
        }
    }

    @Test
    @DisplayName("a conflict with no base side is not composable, and says so")
    void noBaseIsNotComposable() throws IOException {
        // The two-sided case: the ranges are built against a base, so a block git produced
        // without one has no coordinates to place an answer between. The report must say
        // `composable: false` rather than emit segments it cannot place.
        Path target = MergeReportWriter.defaultTarget(tempDir);
        MergeConflictResolver resolver = new MergeConflictResolver.Builder()
            .setBranchName("feature")
            .setHistoryPath(tempDir.resolve("history-no-base").resolve("feature"))
            .setTypeContext(TestTypeContexts.jdk())
            .build();

        MergeReportWriter.write(target, MergeBatch.using(resolver)
            .add("X.java", "", "import a.A;", "import b.B;"));

        JsonNode root = new ObjectMapper()
            .readTree(Files.readString(target, StandardCharsets.UTF_8));
        JsonNode files = root.get("files");
        JsonNode conflicts = null;
        for (JsonNode file : files) {
            if ("X.java".equals(file.get("filePath").asText())) {
                conflicts = file.get("conflicts");
            }
        }
        assertTrue(conflicts != null && !conflicts.isEmpty(),
            "the two-sided insert must still be recognised: " + root);
        for (JsonNode conflict : conflicts) {
            JsonNode composition = conflict.get("composition");
            assertEquals(false, composition.get("composable").asBoolean(),
                "no base means no coordinates: " + root);
            assertEquals(0, composition.get("segments").size(), root.toString());
        }
    }

    @Test
    @DisplayName("escapes quotes, newlines and tabs so the JSON stays parseable")
    void escapesStrings() {
        assertEquals("\"a\\\"b\"", MergeReportWriter.quote("a\"b"));
        assertEquals("\"a\\nb\"", MergeReportWriter.quote("a\nb"));
        assertEquals("\"a\\tb\"", MergeReportWriter.quote("a\tb"));
        assertEquals("\"a\\\\b\"", MergeReportWriter.quote("a\\b"));
        assertEquals("null", MergeReportWriter.quote(null));
        assertEquals("\"\\u0007\"", MergeReportWriter.quote("\u0007"));
    }

    @Test
    @DisplayName("records each resolution's kind, region and applicability")
    void recordsResolutionDetail() {
        String json = MergeReportWriter.toJson(batch().getReports(), batch().summarize());

        assertTrue(json.contains("\"kind\": \"AUTO\""), json);
        assertTrue(json.contains("\"verification\": "), json);
        assertTrue(json.contains("\"independentlyApplicable\": true"),
            "the import merge is disjoint from the structural conflict: " + json);
        assertTrue(json.contains("\"startLine\""), "a known region must be reported: " + json);
    }

    @Test
    @DisplayName("reports an unknown region as JSON null rather than a fake line")
    void reportsUnknownRegionAsNull() {
        ConflictResolution unanchored = ConflictResolution.builder()
            .filePath("A.java")
            .type(ConflictType.STRUCTURAL_CHANGE)
            .resolvedCode(ConflictResolution.MANUAL_MARKER)
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.MANUAL)
            .kind(ConflictResolution.ResolutionKind.MANUAL)
            .build();
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "A.java", List.of(), List.of(unanchored), "feature");

        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());

        assertTrue(json.contains("\"region\": null"), json);
    }

    @Test
    @DisplayName("a suggestion reaches the page with the basis it must be judged on")
    void writesTheSuggestionWithItsBasis() throws IOException {
        // Step 4.16: the page renders a suggestion as the proposed result, so the report has to carry it — and
        // carry more than the code. "The word-level comparison produced this" and "a model proposed this" deserve
        // different amounts of trust, and a suggestion whose basis is invisible invites blind acceptance.
        Suggestion suggestion = new Suggestion("void run() {\n    audit();\n}\n",
            "The two edits do not interact.", "MethodBodyChange", AnalysisLevel.TEXT_LOCAL,
            List.of("the body was not parsed"), ConflictResolution.Verification.FAILED,
            "dangling parenthesis", Suggestion.Confidence.PLAUSIBLE);
        ConflictResolution offered = ConflictResolution.builder()
            .filePath("A.java")
            .type(ConflictType.METHOD_BODY_CHANGE)
            .kind(ConflictResolution.ResolutionKind.SUGGESTION)
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.MERGE_SAFE)
            .suggestion(suggestion)
            .explanation("An answer is offered.")
            .build();
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "A.java", List.of(), List.of(offered), "feature");

        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());

        assertTrue(json.contains("\"suggestion\": {"), json);
        assertTrue(json.contains("\"provenance\": \"MethodBodyChange\""), json);
        assertTrue(json.contains("\"confidence\": \"PLAUSIBLE\""), json);
        assertTrue(json.contains("\"verification\": \"FAILED\""), json);
        assertTrue(json.contains("\"verificationDetail\": \"dangling parenthesis\""), json);
        assertTrue(json.contains("\"warnings\": [\"the body was not parsed\"]"), json);
    }

    @Test
    @DisplayName("a resolution with no suggestion says so rather than inventing an empty one")
    void writesNoSuggestionAsNull() {
        ConflictResolution plain = ConflictResolution.builder()
            .filePath("A.java")
            .type(ConflictType.IMPORT_ADD)
            .kind(ConflictResolution.ResolutionKind.AUTO)
            .resolvedCode("import a;")
            .build();
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "A.java", List.of(), List.of(plain), "feature");

        String json = MergeReportWriter.toJson(List.of(report),
            MergeBatch.using(MergeConflictResolver.create(TestTypeContexts.jdk())).summarize());

        assertTrue(json.contains("\"suggestion\": null"), json);
    }

    // -------------------------------------------------------------- renderer

    private static boolean bunAvailable() {
        try {
            Process process = new ProcessBuilder("bun", "--version")
                .redirectErrorStream(true)
                .start();
            return process.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /**
     * The review display is a jsx6 page (rule § 2 and DEC-027's 2026-10-01 amendment: a per-item
     * review workflow is an interactive page, never a vanilla one), and these two tests are its
     * contract: it produces ONE self-contained file, and it refuses a report it cannot read.
     *
     * <p>They drive the page's own build rather than a renderer script beside it, because the vanilla
     * `scripts/merge-report/render.js` this used to test is gone — the page replaced it. The build is
     * skipped, not failed, when the machine has not set the page up (`bun install` in `review/`, and a
     * jsx6 checkout): a missing local toolchain is not a defect in this module.</p>
     */
    @Test
    @DisplayName("the jsx6 review page builds one self-contained HTML file")
    void rendersSelfContainedHtml() throws Exception {
        assumeTrue(bunAvailable(), "bun is not installed; the review page is not exercised");
        Path review = Path.of("review").toAbsolutePath();
        assumeTrue(Files.isDirectory(review.resolve("node_modules").resolve("esbuild")),
            "the review package has no local esbuild; run `bun install` in " + review);
        assumeTrue(Files.isDirectory(Path.of("..", ".jsx6", "libs").toAbsolutePath().normalize()),
            "no jsx6 checkout at ../.jsx6; see root AGENTS.md § 2 (JCODEBUDDY_JSX6_DIR overrides)");

        Path jsonPath = tempDir.resolve("report.json");
        // The page is built into `target/`, NOT into the @TempDir: measured in this environment, esbuild
        // cannot write its output under %TEMP% at all ("Failed to write to output file … Access is denied",
        // with the directory created successfully first), while the module's own build directory works and
        // is gitignored and cleaned by `mvn clean`. The report itself stays in the @TempDir on purpose, so
        // the test also proves the build reads a report from wherever it is given one.
        Path outDir = Path.of("target", "review-page-test").toAbsolutePath();
        Files.createDirectories(outDir);
        MergeReportWriter.write(jsonPath, batch());

        Process process = new ProcessBuilder("bun", "run", "src_build/build.js",
                "--report", jsonPath.toString(), "--out", outDir.toString())
            .directory(review.toFile())
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "the page build failed: " + output);

        String html = Files.readString(outDir.resolve("index.html"), StandardCharsets.UTF_8);

        // Self-contained means nothing is FETCHED. The check is therefore on attributes rather than on
        // the words: the jsx6 runtime legitimately contains the SVG namespace
        // `http://www.w3.org/2000/svg` to call createElementNS, which a blanket "no http://" assertion
        // would fail on while proving nothing about the page's self-containment.
        assertFalse(html.contains("<script src="), "no external script may be referenced");
        assertFalse(html.contains("<link "), "no external stylesheet may be referenced");
        assertFalse(html.matches("(?s).*\\s(src|href)\\s*=\\s*\"https?://.*"),
            "nothing may be fetched over the network");
        assertFalse(html.contains("sourceMappingURL"),
            "the inlined page must not point at the bundle's map file");

        // It presents the facts the reviewer needs.
        assertTrue(html.contains("Payment.java"), "the conflicting file must be named");
        assertTrue(html.contains("IMPORT_ADD"), "the conflict type must be shown");
        assertTrue(html.contains("AUTO"), "the outcome must be shown");
        assertTrue(html.contains("recommended"), "the recommendation must be shown");
        // And the three sides step 4.2 exists for, not just the answer.
        assertTrue(html.contains("branch 1"), "the branches' own code must be shown beside the result");
        // A fix path says what code it would apply (empty for the ones that only describe a direction), which is
        // how a proposal reaches the page: the reviewer accepts it instead of transcribing it (plan step 4.4).
        assertTrue(html.contains("\"suggestedCode\""),
            "the report must say what code a fix path would apply");
    }

    @Test
    @DisplayName("the page build refuses a report it cannot read, with a usage status")
    void buildRefusesAReportItCannotRead() throws Exception {
        assumeTrue(bunAvailable(), "bun is not installed");
        Path review = Path.of("review").toAbsolutePath();
        assumeTrue(Files.isDirectory(review.resolve("node_modules").resolve("esbuild")),
            "the review package has no local esbuild; run `bun install` in " + review);

        // No jsx6 checkout is needed for this path: a report that cannot be read fails before the build
        // reaches esbuild, and it must never fall back to the sample — that would render different data
        // than the caller asked for, which is the one failure a review display must not have.
        Process process = new ProcessBuilder("bun", "run", "src_build/build.js",
                "--report", tempDir.resolve("absent.json").toString())
            .directory(review.toFile())
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertEquals(2, process.waitFor(), "misuse must fail with a usage status: " + output);
        assertTrue(output.contains("usage"), output);
    }
    @Test
    @DisplayName("names each conflict's own key and its explicitly bound resolution")
    void namesTheConflictBesideItsResolution() throws Exception {
        Path reportPath = tempDir.resolve("report.json");
        MergeReportWriter.write(reportPath, batch());

        JsonNode file = new ObjectMapper().readTree(Files.readString(reportPath, StandardCharsets.UTF_8))
            .path("files").get(0);
        JsonNode conflict = file.path("conflicts").get(0);

        // The review page keys a decision on the CONFLICT's facts, because a resolution that replayed a recorded
        // decision holds that decision's sides and signature instead of the conflict's own.
        assertFalse(conflict.path("signature").asString("").isEmpty(),
            "a conflict must carry its own key: " + conflict);
        assertFalse(conflict.path("sides").path("branch1").asString("").isEmpty(),
            "and its own sides: " + conflict);

        // An ordinary non-tiered report has one binding per conflict, but position is not the
        // contract: the explicit fields are what the page uses.
        assertEquals(file.path("conflicts").size(), file.path("resolutions").size(),
            "one resolution per conflict, in the same order");
        assertEquals(0, file.path("resolutions").get(0).path("conflictIndex").asInt());
        assertEquals(conflict.path("signature").asString(""),
            file.path("resolutions").get(0).path("conflictSignature").asString(""),
            "the resolution names the conflict's key explicitly");
        assertEquals(conflict.path("signature").asString(""),
            file.path("resolutions").get(0).path("signature").asString(""),
            "with nothing replayed, the conflict's key and its resolution's agree");
    }

    @Test
    @DisplayName("the checked-in sparse-tier report is produced in the v2 binding shape")
    void sparseTierFixtureStaysBound() throws Exception {
        JsonNode file = new ObjectMapper().readTree(Files.readString(
                Path.of("review", "src_build", "fixtures", "sparse-tier-report.json"),
                StandardCharsets.UTF_8))
            .path("files").get(0);

        assertEquals(2, file.path("conflicts").size(), file.toString());
        assertEquals(1, file.path("resolutions").size(), file.toString());
        JsonNode resolution = file.path("resolutions").get(0);
        assertEquals(1, resolution.path("conflictIndex").asInt(), file.toString());
        assertEquals(file.path("conflicts").get(1).path("signature").asString(""),
            resolution.path("conflictSignature").asString(""), file.toString());
    }

}
