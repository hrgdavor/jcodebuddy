// {@link com.codebuddy.merge.MergeConfig} The repository's merge configuration: folder sets and their handling.
package com.codebuddy.merge;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The repository's merge configuration: {@code merge-config.json} at the repository root declares
 * folder sets and how each one is handled during a merge (the ask of 2026-12-28, second report:
 * "a config that declares folder sets like we have for generated that can be handled in different
 * ways").
 *
 * <pre>
 * {
 *   "generated": {
 *     "handling": "rebuild",
 *     "prefixes": ["src/generated"],
 *     "regenerate": "mvnd -f modules_parent/pom.xml compile -Pgenerate-code",
 *     "conflictedDefault": "theirs"
 *   },
 *   "docs": {
 *     "handling": "compare-only",
 *     "prefixes": ["doc/"]
 *   }
 * }
 * </pre>
 *
 * <p>Top-level keys are set NAMES; each names a handling, the prefixes that mark a file into the
 * set, and — for a {@link #HANDLING_REBUILD rebuild} set — the command that regenerates it.
 * {@link #HANDLING_COMPARE_ONLY compare-only} files are never merged or applied and carry no
 * regeneration; they stay visible for review only.</p>
 *
 * <p>A rebuild set may also declare {@code "conflictedDefault"}: the side conflicted files inside
 * the set are resolved to BEFORE its regeneration command runs ({@value #CONFLICT_SIDE_THEIRS} —
 * the default — or {@value #CONFLICT_SIDE_OURS}). The resolution is the generator's precondition:
 * the command starts from marker-free sources instead of overwriting markers it never reads
 * (the ask of 2026-12-28: make accepting one side the default precondition, and allow a setup
 * whose default keeps mine).</p>
 *
 * <p>One top-level key is reserved: {@value #SCRIPTS_KEY}. Its value is an object of
 * <b>structure scripts</b> (the ask of 2026-12-28: a project declares how a file's structure is
 * read, so a conflict in it can be answered from structure rather than text): each entry names a
 * script and the file (or folder prefix) it reads.
 *
 * <pre>
 * {
 *   "scripts": {
 *     "roles": {
 *       "file": "src/main/java/com/example/sample/SampleService.java",
 *       "run": "tools/merge-scripts/role-structure.js"
 *     }
 *   }
 * }
 * </pre>
 *
 * <p>A script is a Bun JavaScript program: the review runs it with the conflict's three sides and
 * the file's text as JSON on stdin, and reads {@code {"resolvedCode", "explanation"}} back from
 * stdout as a PROPOSAL — one more fix path on an escalated conflict ({@link ConflictProposer}),
 * never an automatic resolution. {@code {"skip": true}} (or a blank {@code resolvedCode}) is the
 * script's way of saying it has nothing to say about THIS conflict, and the escalation stands.
 * A script that fails is reported as a failure beside the escalation, never as silence.</p>
 *
 * <p>The file is configuration, not host state (AGENTS.md): it is committed, it means the same to
 * every contributor, and its absence is a valid state — no config, no sets, and the ad-hoc
 * {@code --generated} prefixes still work. A prefix may be claimed by only ONE set: which handling
 * a file gets must never depend on set order.</p>
 */
public final class MergeConfig {

    /** The file's name at the repository root. */
    public static final String FILE_NAME = "merge-config.json";

    /**
     * The reserved top-level key whose value declares structure scripts instead of folder sets.
     * A folder set may not be named {@code scripts}: the key's meaning is fixed.
     */
    public static final String SCRIPTS_KEY = "scripts";

    /** The handling for a set whose files are REGENERATED after the merge, not merged. */
    public static final String HANDLING_REBUILD = "rebuild";

    /** The handling for a set whose files stay visible for review but are never merged or applied. */
    public static final String HANDLING_COMPARE_ONLY = "compare-only";

    /** The side a conflicted generated file is resolved to when the set declares no default. */
    public static final String CONFLICT_SIDE_THEIRS = "theirs";

    /** The side a conflicted generated file is resolved to when a set declares {@value #KEY_CONFLICT_DEFAULT}. */
    public static final String CONFLICT_SIDE_OURS = "ours";

    /** The set field that names which side conflicted generated files resolve to. */
    public static final String KEY_CONFLICT_DEFAULT = "conflictedDefault";

    private static final List<String> HANDLINGS = List.of(HANDLING_REBUILD, HANDLING_COMPARE_ONLY);
    private static final List<String> CONFLICT_SIDES = List.of(CONFLICT_SIDE_THEIRS, CONFLICT_SIDE_OURS);
    private static final List<String> SET_FIELDS =
        List.of("handling", "prefixes", "regenerate", KEY_CONFLICT_DEFAULT);
    private static final List<String> SCRIPT_FIELDS = List.of("file", "run");

    /**
     * One declared folder set.
     *
     * @param name       the set's name — its top-level key in the config file
     * @param handling   {@link #HANDLING_REBUILD} or {@link #HANDLING_COMPARE_ONLY}
     * @param prefixes   repository-relative directories whose files belong to the set; a file is in
     *                   the set when its path starts with one (path-prefix, never a glob dialect)
     * @param regenerate the command that regenerates the set, or {@code null} when the set declares
     *                   none (only consulted for a rebuild set; {@link MergeRegenerateTool} refuses
     *                   by name when it is missing)
     * @param conflictedDefault the side conflicted files inside the set resolve to before the
     *                   regeneration runs: {@value #CONFLICT_SIDE_THEIRS} or {@value #CONFLICT_SIDE_OURS};
     *                   {@link #CONFLICT_SIDE_THEIRS} when the set declares none
     */
    public record FolderSet(String name, String handling, List<String> prefixes, String regenerate,
                            String conflictedDefault) {
        public FolderSet {
            prefixes = List.copyOf(prefixes);
        }

        /** A set that declares no conflict default: theirs, the side a rebuild regenerates over. */
        public FolderSet(String name, String handling, List<String> prefixes, String regenerate) {
            this(name, handling, prefixes, regenerate, CONFLICT_SIDE_THEIRS);
        }

        public boolean isRebuild() {
            return HANDLING_REBUILD.equals(handling);
        }

        public boolean isCompareOnly() {
            return HANDLING_COMPARE_ONLY.equals(handling);
        }
    }

    /**
     * One declared structure script: a Bun JavaScript program that reads one file's (or one
     * folder's) structure during the review, and answers the conflicts inside it as proposals.
     *
     * @param name the script's name — its key in the config's {@value #SCRIPTS_KEY} object
     * @param file the repository-relative path the script reads: an exact file path, or a folder
     *             prefix ending in {@code /} (matching is {@link #matches}, path-prefix, never a
     *             glob dialect — the same rule as a folder set's prefixes)
     * @param run  the repository-relative path of the script, run with Bun from the repository root
     */
    public record ScriptDecl(String name, String file, String run) {

        /**
         * Whether this script reads the given repository-relative path: an exact match after
         * normalization, or — when {@link #file} ends in {@code /} — a path under the folder.
         *
         * @param filePath the report's repository-relative path (backslashes allowed)
         * @return whether the script applies to the path
         */
        public boolean matches(String filePath) {
            if (filePath == null || file == null) {
                return false;
            }
            String path = filePath.replace('\\', '/');
            if (file.endsWith("/")) {
                return path.startsWith(file);
            }
            return path.equals(file);
        }
    }

    private final List<FolderSet> sets;
    private final List<ScriptDecl> scripts;

    private MergeConfig(List<FolderSet> sets, List<ScriptDecl> scripts) {
        this.sets = List.copyOf(sets);
        this.scripts = List.copyOf(scripts);
    }

    /**
     * The config the repository root declares: {@code <repo>/merge-config.json} when it exists, an
     * empty config otherwise — the file is a declaration, not a requirement.
     *
     * @throws IllegalArgumentException when the file exists but is not the shape above
     */
    public static MergeConfig load(Path repoRoot) throws IOException {
        if (repoRoot == null) {
            return empty();
        }
        Path file = repoRoot.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return empty();
        }
        return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
    }

    /** An empty config: no sets, nothing declared. */
    public static MergeConfig empty() {
        return new MergeConfig(List.of(), List.of());
    }

    /**
     * Parse a config document, naming the source in every diagnostic so a reviewer knows which file
     * (or CLI content) refused it.
     */
    public static MergeConfig parse(String json, String sourceLabel) {
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(json);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException(sourceLabel + " is not valid JSON: " + failure.getMessage(),
                failure);
        }
        if (root == null || root.isNull()) {
            throw new IllegalArgumentException(sourceLabel + " is empty: a merge config declares sets, "
                + "or the file should not exist");
        }
        if (!root.isObject()) {
            throw new IllegalArgumentException(sourceLabel + " must be an object whose keys are set names, "
                + "not " + root.getNodeType());
        }
        if (root.size() == 0) {
            // An object that exists and declares nothing is the same nothing as a missing file —
            // but a file that is THERE is a declaration somebody meant to make, so it says so.
            throw new IllegalArgumentException(sourceLabel + " is empty: a merge config declares sets, "
                + "or the file should not exist");
        }
        List<FolderSet> sets = new ArrayList<>();
        List<ScriptDecl> scripts = new ArrayList<>();
        // A prefix claimed by two sets would make a file's handling depend on set order; the config
        // says which handling a file gets, so the claim must be unique.
        Map<String, String> owner = new LinkedHashMap<>();
        root.properties().forEach((java.util.Map.Entry<String, JsonNode> entry) -> {
            String name = entry.getKey();
            JsonNode value = entry.getValue();
            if (SCRIPTS_KEY.equals(name)) {
                // The reserved key: structure scripts, not a folder set. Parsed here so a config
                // may declare both sets and scripts; a set named "scripts" is not a set.
                if (!value.isObject()) {
                    throw new IllegalArgumentException(sourceLabel + ": '" + SCRIPTS_KEY + "' must be an object "
                        + "whose keys are script names");
                }
                value.properties().forEach((java.util.Map.Entry<String, JsonNode> script) -> {
                    String scriptName = script.getKey();
                    JsonNode decl = script.getValue();
                    if (!decl.isObject()) {
                        throw new IllegalArgumentException(sourceLabel + ": script '" + scriptName + "' must be an "
                            + "object with " + String.join(", ", SCRIPT_FIELDS));
                    }
                    decl.properties().forEach((java.util.Map.Entry<String, JsonNode> field) -> {
                        if (!SCRIPT_FIELDS.contains(field.getKey())) {
                            throw new IllegalArgumentException(sourceLabel + ": script '" + scriptName + "' carries an "
                                + "unknown field '" + field.getKey() + "'; known fields are "
                                + String.join(", ", SCRIPT_FIELDS));
                        }
                    });
                    JsonNode fileNode = decl.get("file");
                    JsonNode runNode = decl.get("run");
                    if (fileNode == null || !fileNode.isString() || fileNode.asString().isBlank()) {
                        throw new IllegalArgumentException(sourceLabel + ": script '" + scriptName + "' must declare a "
                            + "non-empty 'file' — the repository-relative path it reads");
                    }
                    if (runNode == null || !runNode.isString() || runNode.asString().isBlank()) {
                        throw new IllegalArgumentException(sourceLabel + ": script '" + scriptName + "' must declare a "
                            + "non-empty 'run' — the repository-relative Bun script it executes");
                    }
                    scripts.add(new ScriptDecl(scriptName,
                        normalizeScriptPath(fileNode.asString()), runNode.asString().strip()));
                });
                return;
            }
            if (!value.isObject()) {
                throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' must be an object "
                    + "with " + String.join(", ", SET_FIELDS));
            }
            value.properties().forEach((java.util.Map.Entry<String, JsonNode> field) -> {
                if (!SET_FIELDS.contains(field.getKey())) {
                    throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' carries an "
                        + "unknown field '" + field.getKey() + "'; known fields are "
                        + String.join(", ", SET_FIELDS));
                }
            });
            JsonNode handling = value.get("handling");
            if (handling == null || !handling.isString() || !HANDLINGS.contains(handling.asString())) {
                throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' must declare a "
                    + "handling, one of " + String.join(", ", HANDLINGS));
            }
            JsonNode prefixes = value.get("prefixes");
            if (prefixes == null || !prefixes.isArray() || prefixes.size() == 0) {
                throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' must declare a "
                    + "non-empty 'prefixes' array");
            }
            List<String> normalized = new ArrayList<>();
            for (JsonNode prefix : prefixes) {
                if (!prefix.isString() || prefix.asString().isBlank()) {
                    throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' carries a "
                        + "prefix that is not a non-empty string");
                }
                String p = normalizePrefix(prefix.asString());
                String previous = owner.putIfAbsent(p, name);
                if (previous != null) {
                    throw new IllegalArgumentException(sourceLabel + ": the prefix '" + p + "' is claimed "
                        + "by both '" + previous + "' and '" + name + "'; one prefix, one set");
                }
                normalized.add(p);
            }
            JsonNode regenerate = value.get("regenerate");
            String command = regenerate == null || regenerate.isNull() ? null : regenerate.asString();
            if (command != null && command.isBlank()) {
                throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' carries a blank "
                    + "'regenerate' command; omit it or name a command");
            }
            JsonNode conflictedDefault = value.get(KEY_CONFLICT_DEFAULT);
            String side = conflictedDefault == null || conflictedDefault.isNull()
                ? CONFLICT_SIDE_THEIRS
                : conflictedDefault.asString();
            if (!CONFLICT_SIDES.contains(side)) {
                throw new IllegalArgumentException(sourceLabel + ": set '" + name + "' carries a "
                    + "'" + KEY_CONFLICT_DEFAULT + "' of '" + side + "'; the sides are "
                    + String.join(", ", CONFLICT_SIDES));
            }
            sets.add(new FolderSet(name, handling.asString(), normalized,
                command == null ? null : command.strip(), side));
        });
        return new MergeConfig(sets, scripts);
    }

    /**
     * A prefix in matching form: backslashes to forward slashes, a leading {@code ./} dropped, a
     * trailing slash present — the same normalization {@link MergeReviewTool#isGenerated} applies,
     * so a config prefix and a CLI prefix mean the same thing.
     */
    static String normalizePrefix(String prefix) {
        String p = prefix.replace('\\', '/').trim();
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (!p.endsWith("/")) {
            p = p + "/";
        }
        return p;
    }

    /**
     * A script's {@code file} in matching form: backslashes to forward slashes, a leading
     * {@code ./} dropped. NO trailing slash is added: a script names an exact file or a folder
     * prefix it writes itself (the trailing slash is the prefix's own), and {@link
     * ScriptDecl#matches} reads the two shapes.
     */
    static String normalizeScriptPath(String file) {
        String p = file.replace('\\', '/').trim();
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        return p;
    }

    /** The declared sets, in config-file order. */
    public List<FolderSet> sets() {
        return sets;
    }

    /** The declared structure scripts, in config-file order. */
    public List<ScriptDecl> scripts() {
        return scripts;
    }

    /**
     * The FIRST script that reads the given repository-relative path, in config-file order — the
     * review asks one script per file, so a file claimed by two scripts is answered by the first
     * and the overlap is the config's to fix, never the review's to compose.
     *
     * @param filePath the report's repository-relative path
     * @return the matching declaration, or {@code null} when no script reads the path
     */
    public ScriptDecl scriptFor(String filePath) {
        for (ScriptDecl script : scripts) {
            if (script.matches(filePath)) {
                return script;
            }
        }
        return null;
    }

    /** The sets whose handling is {@code handling}, in config-file order. */
    public List<FolderSet> withHandling(String handling) {
        List<FolderSet> found = new ArrayList<>();
        for (FolderSet set : sets) {
            if (set.handling().equals(handling)) {
                found.add(set);
            }
        }
        return found;
    }

    /**
     * Every prefix of every set with {@code handling}, deduplicated and in config order — the
     * prefixes the review marks files by.
     */
    public List<String> prefixesFor(String handling) {
        List<String> prefixes = new ArrayList<>();
        for (FolderSet set : withHandling(handling)) {
            for (String prefix : set.prefixes()) {
                if (!prefixes.contains(prefix)) {
                    prefixes.add(prefix);
                }
            }
        }
        return prefixes;
    }

    @Override
    public String toString() {
        return "MergeConfig" + sets;
    }
}
