// {@link com.codebuddy.merge.MoveApplyTool} Writes confirmed move decisions' prepared destination content into the working tree.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * The apply pass for the moves view's decisions: {@code MoveApplyTool <repoRoot> <decisionsJson>}
 * reads the decisions document the review page exported (its additive {@code moveDecisions} key)
 * and, for every entry the reviewer confirmed AND chose {@code prepared-patch} for, writes the
 * prepared destination content into the working tree through {@link MovePreparer#applyEntry}.
 *
 * <p>The other two destination decisions write nothing by design: {@code hand} is the reviewer's
 * own porting of the other side's change (the page lists those entries for it), and {@code defer}
 * is the honest "nothing to update" - the other side changed nothing and the destination copy is
 * already current. A refusal (a window that no longer locates, a destination outside the tree, a
 * manifest entry that never existed) is printed with its reason and the pass continues: the
 * decisions are the reviewer's, and one stale entry must not block the rest.</p>
 *
 * <p>Exit codes: 0 when the pass ran (refusals included, they are data), 2 on a usage or IO
 * failure the reviewer must fix before anything could be written.</p>
 */
public final class MoveApplyTool {

    private MoveApplyTool() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: MoveApplyTool <repoRoot> <decisionsJson>");
            System.exit(2);
        }
        Path repoRoot = Path.of(args[0]).toAbsolutePath().normalize();
        Path decisionsFile = Path.of(args[1]);
        MovePreparer.Manifest manifest = MovePreparer.loadManifest(repoRoot);
        JsonNode root = new ObjectMapper().readTree(
            Files.readString(decisionsFile, StandardCharsets.UTF_8));
        JsonNode moves = root.path("moveDecisions");
        if (!moves.isArray() || moves.isEmpty()) {
            System.out.println("no move decisions in " + decisionsFile + "; nothing applied");
            return;
        }
        int applied = 0;
        int refused = 0;
        for (JsonNode decision : moves) {
            if (!decision.path("confirmed").asBoolean(false)
                || !"prepared-patch".equals(decision.path("destination").asText(""))) {
                continue;
            }
            MovePreparation preparation = match(manifest.preparations(), decision);
            if (preparation == null) {
                refused++;
                System.out.println("refused " + describe(decision) + ": the manifest carries no such entry");
                continue;
            }
            String reason = MovePreparer.applyEntry(repoRoot, preparation);
            if (reason == null) {
                applied++;
                System.out.println("applied " + describe(decision) + " at " + preparation.to());
            } else {
                refused++;
                System.out.println("refused " + describe(decision) + ": " + reason);
            }
        }
        System.out.println("moves: " + applied + " applied, " + refused + " refused");
    }

    /** The manifest entry this decision names: kind, name, source and destination must all agree. */
    private static MovePreparation match(List<MovePreparation> preparations, JsonNode decision) {
        String kind = decision.path("kind").asText("");
        String name = decision.path("name").isNull() ? null : decision.path("name").asText(null);
        String from = decision.path("from").asText("");
        String to = decision.path("to").asText("");
        for (MovePreparation preparation : preparations) {
            if (Objects.equals(preparation.kind(), kind)
                && Objects.equals(preparation.name(), name)
                && Objects.equals(preparation.from(), from)
                && Objects.equals(preparation.to(), to)) {
                return preparation;
            }
        }
        return null;
    }

    /** The decision as a human names it, for the line the reviewer reads. */
    private static String describe(JsonNode decision) {
        String name = decision.path("name").asText(null);
        String kind = decision.path("kind").asText("entry");
        return name == null ? kind + " entry" : kind + " " + name;
    }
}