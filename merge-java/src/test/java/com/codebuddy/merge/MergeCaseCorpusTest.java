package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The documented cases, end to end: every folder under {@code merge-java/cases} runs through the
 * same pipeline the served page's review runs — {@link MergeCaseTool}, which builds a throwaway
 * repository from the fixture, runs {@link MergeReviewTool} on it and checks the report it leaves
 * against the facts the case states — and the report it leaves is the artifact beside it, the one
 * the review page renders and the documentation will show.
 *
 * <p>The case that started this: a both-sides-inserted block no text resolver can decide
 * ({@code callmanager-override-vs-wrapup-method}) — pure-text resolution fails, the tool says so,
 * the union stays offered but unproven, and the sides travel verbatim so the next reader of the
 * case sees what each branch did rather than a verdict name.
 */
class MergeCaseCorpusTest {

    @Test
    @DisplayName("every documented case matches the facts it states, and leaves its report")
    void everyDocumentedCaseMatchesItsStatedFacts() throws Exception {
        Path cases = Path.of("cases");
        assertTrue(Files.isDirectory(cases), "the case corpus lives at merge-java/cases");
        List<MergeCaseTool.CaseResult> results =
            MergeCaseTool.run(cases, Path.of("review", "build", "cases"));
        assertFalse(results.isEmpty(), "an empty corpus documents nothing");
        for (MergeCaseTool.CaseResult result : results) {
            assertEquals(List.of(), result.violations(),
                "case " + result.slug() + " drifted from the facts it states");
            assertTrue(Files.isRegularFile(result.reportPath()),
                "case " + result.slug() + " left no report at " + result.reportPath());
        }
    }
}