// {@link com.codebuddy.merge.MoveMap} The human-authored move map: what moved, from which path to which.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The move map a human authors in the repository whose moves it describes, and the one place the
 * merge module learns that a removal was a move.
 *
 * <h2>The file</h2>
 *
 * <p>{@code .jcodebuddy/merge-moves.json} at the target repository's root, read by
 * {@link MovePreparer} before a merge is kicked off. A repository without the file has no moves
 * declared, and preparation is a no-op: the map is evidence a human supplies, never something the
 * module invents.
 *
 * <h2>The schema</h2>
 *
 * <pre>
 * {
 *   "moves": [
 *     { "kind": "member", "name": "callNext",
 *       "from": "src/main/java/example/Service.java",
 *       "to":   "modules/campaign/src/main/java/example/CampaignManagerImpl.java" },
 *     { "kind": "member", "name": "campaignCallMeta",
 *       "from": "src/main/java/example/Service.java",
 *       "to":   "src/main/java/example/Service.java" },
 *     { "kind": "file",   "from": "src/main/java/example/Old.java",
 *       "to":   "src/main/java/example/New.java" }
 *   ]
 * }
 * </pre>
 *
 * <ul>
 *   <li>{@code kind} is {@code member} or {@code file};</li>
 *   <li>{@code name} identifies a member by its <b>unique name</b>: preparation parses both ends
 *       and fails with the candidate counts when the name is not unique, because a move entry that
 *       matches two members would prepare the wrong one;</li>
 *   <li>{@code from} is the path the member or the file left; {@code to} is where it landed, the
 *       same path for a member that only changed position inside its own file;</li>
 *   <li>unknown fields are ignored, so the file can grow beside the module's own keys.</li>
 * </ul>
 *
 * <p>A member entry covers methods and fields alike: preparation reads a field as its declaration
 * line and a method as its whole body, and the 3-way is the same either way. A file entry is the
 * simpler case - the whole old path's diff against the other side, applied to the new path - and
 * both kinds are produced in one pass.
 */
public record MoveMap(List<Move> moves) {

    /** The path of the move map, relative to the target repository's root. */
    public static final String RELATIVE_PATH = ".jcodebuddy/merge-moves.json";

    /** One entry of the map: a member or a whole file, from one path to another. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Move(String kind, String name, String from, String to) {

        public boolean isFile() {
            return "file".equals(kind);
        }

        public boolean isMember() {
            return "member".equals(kind);
        }

        /**
         * The entry's own contract: a kind the module understands, and the paths and name its kind
         * needs. Fails with the entry itself named, because a map read at kickoff is too late to
         * guess which entry was meant.
         */
        void validate() {
            if (kind == null || (!isFile() && !isMember())) {
                throw new IllegalStateException("move map entry has an unknown kind: " + kind
                    + " (expected member or file) in " + from + " -> " + to);
            }
            if (from == null || from.isBlank() || to == null || to.isBlank()) {
                throw new IllegalStateException("move map entry is missing a path: "
                    + kind + " " + name + " " + from + " -> " + to);
            }
            if (isMember() && (name == null || name.isBlank())) {
                throw new IllegalStateException("member move entry is missing a name: "
                    + from + " -> " + to);
            }
            if (isFile() && name != null && !name.isBlank()) {
                throw new IllegalStateException("file move entry carries a name it does not use: "
                    + from + " -> " + to);
            }
        }
    }

    public MoveMap {
        moves = moves == null ? List.of() : List.copyOf(moves);
    }

    /**
     * The map at {@code repoRoot}, or an empty one when the repository declares no moves. A map
     * that exists but cannot be read fails loudly: a half-read move map at kickoff would resolve a
     * move-caused conflict with the wrong knowledge, which is worse than none.
     */
    public static MoveMap load(Path repoRoot) throws IOException {
        Path file = repoRoot.resolve(RELATIVE_PATH);
        if (!Files.isRegularFile(file)) {
            return new MoveMap(List.of());
        }
        ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        MoveMap map = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), MoveMap.class);
        map.moves().forEach(Move::validate);
        return map;
    }
}