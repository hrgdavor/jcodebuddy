// {@link com.codebuddy.merge.MergeCompletionTest} Completion accounting includes suggestions
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An offered answer is not a completed answer. These cases drive the real resolver pipeline,
 * rather than a synthetic resolution kind, because the failure was at the aggregate boundary.
 */
class MergeCompletionTest {

    @Test
    @DisplayName("a suggestion-only file is not reported fully resolved")
    void suggestionsArePendingWork() {
        MergeConflictResolver resolver = new MergeConflictResolver.Builder()
            .setInMemoryOnly(true)
            .setTypeContext(TestTypeContexts.jdk())
            .build();

        MergeConflictResolver.MergeReport report = resolver.resolve(
            "Total.java",
            "int total = 0;\nreturn total;",
            "try {\n    int total = 0;\n    return total;\n} catch (RuntimeException e) {\n    throw e;\n}",
            "int total = 0;\ntotal += 1;\nreturn total;");

        assertEquals(2, report.getSuggestionResolutions().size(), report.summarize());
        assertTrue(report.getReviewResolutions().isEmpty());
        assertTrue(report.getManualResolutions().isEmpty());
        assertTrue(report.needsAttention(), "offered answers still need a person");
        assertTrue(report.hasUnresolvedConflicts(), "the compatibility predicate must agree");
        assertTrue(report.getIndependentlyApplicable().isEmpty(),
            "a suggestion is never applicable by the tool itself");

        MergeBatch.Summary summary = MergeBatch.of(List.of(report), true).summarize();
        assertEquals(2, summary.suggestionResolutions());
        assertEquals(1, summary.attentionFiles());
        assertFalse(summary.isFullyResolved());
        assertEquals(1, summary.exitCode());
        assertTrue(summary.describe().contains("suggestions to accept:  2"), summary.describe());
    }

    @Test
    @DisplayName("every ResolutionKind has an explicit completion answer")
    void everyKindIsClassified() {
        Map<ConflictResolution.ResolutionKind, Boolean> attention =
            new EnumMap<>(ConflictResolution.ResolutionKind.class);
        attention.put(ConflictResolution.ResolutionKind.AUTO, false);
        attention.put(ConflictResolution.ResolutionKind.REVIEW, true);
        attention.put(ConflictResolution.ResolutionKind.MANUAL, true);
        attention.put(ConflictResolution.ResolutionKind.SUGGESTION, true);
        attention.put(ConflictResolution.ResolutionKind.DEFERRED, true);

        for (ConflictResolution.ResolutionKind kind : ConflictResolution.ResolutionKind.values()) {
            assertTrue(attention.containsKey(kind),
                "a new ResolutionKind must be classified here, not defaulted to complete");
            ConflictResolution resolution = resolution(kind, Region.spanning(1, 2));
            MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
                "A.java", List.of(), List.of(resolution), "feature");
            assertEquals(attention.get(kind), report.needsAttention(), kind.name());
        }
    }

    @Test
    @DisplayName("an automatic claim without a known region still needs attention")
    void inapplicableAutomaticClaimsNeedAttention() {
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "A.java", List.of(), List.of(resolution(ConflictResolution.ResolutionKind.AUTO, Region.unknown())),
            "feature");

        assertTrue(report.needsAttention(), "AUTO does not mean applicable");
        assertFalse(MergeBatch.of(List.of(report), true).summarize().isFullyResolved());
    }

    private static ConflictResolution resolution(ConflictResolution.ResolutionKind kind, Region region) {
        ConflictResolution.ResolutionStrategy strategy = switch (kind) {
            case AUTO -> ConflictResolution.ResolutionStrategy.KEEP_BOTH;
            case REVIEW -> ConflictResolution.ResolutionStrategy.MERGE_SAFE;
            case MANUAL, SUGGESTION -> ConflictResolution.ResolutionStrategy.MANUAL;
            case DEFERRED -> ConflictResolution.ResolutionStrategy.STICKY_REPLAY;
        };
        return ConflictResolution.builder()
            .filePath("A.java")
            .type(ConflictType.IMPORT_ADD)
            .resolvedCode(kind == ConflictResolution.ResolutionKind.SUGGESTION
                || kind == ConflictResolution.ResolutionKind.MANUAL
                ? "" : "import java.util.List;")
            .resolutionStrategy(strategy)
            .kind(kind)
            .sticky(kind == ConflictResolution.ResolutionKind.DEFERRED)
            .region(region)
            .build();
    }
}
