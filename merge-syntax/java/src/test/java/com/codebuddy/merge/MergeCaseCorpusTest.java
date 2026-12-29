package com.codebuddy.merge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The documented cases, end to end: every folder under {@code merge-syntax/java/cases} runs through the
 * same pipeline the served page's review runs — {@link MergeCaseTool}, which builds a throwaway
 * repository from the fixture, runs {@link MergeReviewTool} on it and checks the report it leaves
 * against the facts the case states — and the report it leaves is the artifact beside it, the one
 * the review page renders and the documentation will show.
 *
 * <p>The case that started this: a both-sides-inserted block no text resolver can decide
 * ({@code override-vs-method-insert}) — pure-text resolution fails, the tool says so,
 * the union stays offered but unproven, and the sides travel verbatim so the next reader of the
 * case sees what each branch did rather than a verdict name.
 */
class MergeCaseCorpusTest {

    @Test
    @DisplayName("every documented case matches the facts it states, and leaves its report")
    void everyDocumentedCaseMatchesItsStatedFacts() throws Exception {
        Path cases = Path.of("cases");
        assertTrue(Files.isDirectory(cases), "the case corpus lives at merge-syntax/java/cases");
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

    @Test
    @DisplayName("every case carries the explanation narrative - how git breaks, how we solve, why it is safe")
    void everyCaseCarriesTheExplanationNarrative() throws IOException {
        // The cases exist to be read, not only to be run: each one states - in words a reviewer can
        // quote - how simple git breaks on its shape, how this tooling solves it, and why the answer
        // is safe. The fields are the three the explanation generator will render, so a case that
        // drifts without them is a case that cannot generate its explanation later.
        Path cases = Path.of("cases");
        ObjectMapper mapper = new ObjectMapper();
        List<String> missing = new ArrayList<>();
        try (Stream<Path> stream = Files.list(cases)) {
            for (Path caseDir : stream.sorted(Comparator.comparing(Path::getFileName)).toList()) {
                Path expected = caseDir.resolve("expected.json");
                if (!Files.isRegularFile(expected)) {
                    missing.add(caseDir.getFileName() + ": no expected.json");
                    continue;
                }
                JsonNode narrative = mapper
                    .readTree(Files.readString(expected, java.nio.charset.StandardCharsets.UTF_8))
                    .path("narrative");
                for (String field : List.of("howGitBreaks", "howWeSolve", "whyItIsSafe")) {
                    if (narrative.path(field).asText("").isBlank()) {
                        missing.add(caseDir.getFileName() + ": narrative." + field
                            + " is missing or blank");
                    }
                }
            }
        }
        assertEquals(List.of(), missing,
            "every case must be usable to generate the explanation of how simple git breaks on it "
                + "and how our tooling solves it and why");
    }
}