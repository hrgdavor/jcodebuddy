// {@link com.codebuddy.merge.MovePrepTool} The command line of the preparation pass: read the repository's move map, place the other side's change, write the manifest.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.nio.file.Path;

/**
 * The invocation seam of the preparation pass, run <b>before</b> a merge is kicked off:
 *
 * <pre>
 * java com.codebuddy.merge.MovePrepTool &lt;repoRoot&gt; &lt;oursRef&gt; &lt;theirsRef&gt;
 * </pre>
 *
 * It reads the human-authored move map ({@code .jcodebuddy/merge-moves.json}) from
 * {@code repoRoot}, runs {@link MovePreparer} against the two refs the merge will use, writes the
 * manifest ({@code .jcodebuddy/merge-prep.json}) beside it, and prints one line per entry: the
 * status, and the reason when the entry could not be prepared.
 *
 * <p>Exit code 0 even when some entries could not be prepared: a map entry the trees contradict is
 * data - the reviewer sees it in the manifest and, through the kickoff stamp, on the block itself -
 * while only usage errors and repository failures exit non-zero. A repository without the map
 * prepares nothing and says so, because the map is the human's declaration and its absence is a
 * fact, not a failure.
 */
public final class MovePrepTool {

    public static void main(String[] args) {
        if (args.length != 3) {
            System.err.println("usage: MovePrepTool <repoRoot> <oursRef> <theirsRef>");
            System.exit(2);
        }
        Path repoRoot = Path.of(args[0]);
        try {
            MoveMap map = MoveMap.load(repoRoot);
            if (map.moves().isEmpty()) {
                System.out.println("no moves declared in "
                    + repoRoot.resolve(MoveMap.RELATIVE_PATH) + "; nothing to prepare");
                return;
            }
            MovePreparer.Result result = MovePreparer.run(repoRoot, args[1], args[2], map);
            MovePreparer.writeManifest(repoRoot, result);
            System.out.println("prepared " + result.preparations().size() + " move(s) from "
                + MoveMap.RELATIVE_PATH + " against base " + result.baseRef()
                + ", ours " + result.oursRef() + ", theirs " + result.theirsRef());
            for (MovePreparation preparation : result.preparations()) {
                System.out.println("  " + preparation.status() + " " + preparation.kind()
                    + (preparation.name() == null ? "" : " " + preparation.name())
                    + " " + preparation.from() + " -> " + preparation.to()
                    + (preparation.reason() == null ? "" : ": " + preparation.reason()));
            }
            System.out.println("manifest: "
                + repoRoot.resolve(MovePreparer.MANIFEST_RELATIVE_PATH));
        } catch (java.io.IOException failure) {
            System.err.println("preparation failed: " + failure.getMessage());
            System.exit(1);
        }
    }

    private MovePrepTool() {
    }
}