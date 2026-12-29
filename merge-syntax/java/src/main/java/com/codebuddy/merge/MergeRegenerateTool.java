// {@link com.codebuddy.merge.MergeRegenerateTool} Regenerates the config's rebuild sets, after the other conflicts are resolved.
package com.codebuddy.merge;

import org.eclipse.jgit.lib.Repository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import hr.hrg.wyhash.Wyhash64;

/**
 * Regenerates the folder sets a repository's {@code merge-config.json} declares as
 * {@link MergeConfig#HANDLING_REBUILD rebuild} — the step that comes AFTER the other conflicts are
 * resolved, not part of the merge (the ask of 2026-12-28, second report: "a way to handle
 * separately so regenerate after other conflicts are resolved can be called").
 *
 * <p>The tool is deliberately guarded and deliberately dumb about the generator:</p>
 * <ol>
 *   <li><b>It refuses while hand-written conflicts are unresolved.</b> Regenerating over a merge
 *   that is still open would bake one side's inputs into the output; the repository's own index is
 *   the question, so any conflicted path OUTSIDE every declared folder set stops the run and is
 *   named. Conflicts inside the declared sets do not stop it — they are RESOLVED before the
 *   command runs, to the set's {@link MergeConfig#KEY_CONFLICT_DEFAULT conflictedDefault} side
 *   ({@link MergeConfig#CONFLICT_SIDE_THEIRS theirs} unless the config says otherwise), so the
 *   generator starts from marker-free sources instead of leaving its markers for a rebuild to
 *   paper over (the ask of 2026-12-28: the resolution is the generator's default precondition,
 *   and a setup may make the default keep mine).</li>
 *   <li><b>It runs the set's declared command and nothing else.</b> The config names the command
 *   ({@code "regenerate": "mvnd -f modules_parent/pom.xml compile -Pgenerate-code"}); this tool
 *   starts it through the platform shell in the repository root and waits. It knows no generator,
 *   no build tool, no profile — a set without a command is refused by name, never guessed.</li>
 *   <li><b>It reports what changed.</b> Every file under the set's prefixes is hashed before and
 *   after (the repository's one content hash, WyHash64 over CRLF-normalised bytes — AGENTS.md
 *   § 0.1), and the run names the files added, changed and removed. A command that fails its exit
 *   code is reported as a failure WITH the diff it left, because a half-run generator is exactly
 *   what the reviewer needs to see.</li>
 * </ol>
 *
 * <pre>
 * usage: MergeRegenerateTool --repo &lt;folder&gt; [--config &lt;file&gt;] [--set &lt;name&gt;]
 *
 *   --repo &lt;folder&gt;    the repository folder; its merge-config.json declares the sets.
 *   --config &lt;file&gt;    a config file elsewhere; the folder defaults to its own directory.
 *   --set &lt;name&gt;       regenerate only this rebuild set (default: every rebuild set).
 *
 * exit status: 0 when every set regenerated, 1 when the guard refused or a command failed,
 *              2 for a usage or config error.
 * </pre>
 */
public final class MergeRegenerateTool {

    /**
     * The seam the command runs through: production starts the platform shell, a test substitutes
     * one that records the command or writes a file, so the guard and the diff are testable without
     * a build tool on the machine.
     */
    interface CommandRunner {
        int run(String command, Path cwd) throws IOException, InterruptedException;
    }

    /**
     * One set's regeneration: what ran, what it answered, and the files it left behind.
     *
     * @param setName        the set's name, its top-level key in the config
     * @param command        the command that ran, verbatim from the config
     * @param commandExitCode the command's exit status
     * @param conflictsResolved repository-relative paths whose conflict blocks were resolved to
     *                   the set's declared side BEFORE the command ran; empty when the set carried
     *                   no conflicted files
     * @param changed        repository-relative paths present before and after with a different hash
     * @param added          repository-relative paths the run created
     * @param removed        repository-relative paths the run deleted
     */
    public record Regeneration(String setName, String command, int commandExitCode,
                               List<String> conflictsResolved,
                               List<String> changed, List<String> added, List<String> removed) {
        public Regeneration {
            conflictsResolved = List.copyOf(conflictsResolved);
            changed = List.copyOf(changed);
            added = List.copyOf(added);
            removed = List.copyOf(removed);
        }
    }

    /**
     * What one run decided and did.
     *
     * @param exitCode           0 when every set regenerated, 1 when the guard refused or a command failed
     * @param regenerations     one entry per set that ran, empty when the guard refused
     * @param unresolved        conflicted paths OUTSIDE every declared set when the guard refused, empty otherwise
     */
    public record Result(int exitCode, List<Regeneration> regenerations, List<String> unresolved) {
        public Result {
            regenerations = List.copyOf(regenerations);
            unresolved = List.copyOf(unresolved);
        }
    }

    private MergeRegenerateTool() {
    }

    public static void main(String[] args) {
        Path repo = null;
        Path config = null;
        String setFilter = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    repo = Path.of(args[i]);
                }
                case "--config" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    config = Path.of(args[i]);
                }
                case "--set" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    setFilter = args[i];
                }
                default -> {
                    System.err.println("unknown argument: " + args[i]);
                    usage(System.err);
                    System.exit(2);
                }
            }
        }
        // A config file alone names the folder to regenerate, the rule the classpath lock already
        // follows: the file's own directory is the repository it classifies.
        if (repo == null && config != null) {
            repo = config.toAbsolutePath().getParent();
        }
        if (repo == null || !Files.isDirectory(repo)) {
            usage(System.err);
            System.exit(2);
        }
        try {
            Result result = regenerate(loadConfig(repo, config), repo, setFilter, shellRunner());
            print(result, System.out);
            System.exit(result.exitCode());
        } catch (IllegalArgumentException | IOException failure) {
            System.err.println(failure.getMessage());
            System.exit(2);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            System.err.println("interrupted while the regenerate command ran");
            System.exit(1);
        }
    }

    /** The config: the explicit {@code --config} file when given, else the repository's own. */
    static MergeConfig loadConfig(Path repo, Path config) throws IOException {
        if (config != null) {
            if (!Files.isRegularFile(config)) {
                throw new IllegalArgumentException("the config file does not exist: " + config);
            }
            return MergeConfig.parse(Files.readString(config, StandardCharsets.UTF_8), config.toString());
        }
        return MergeConfig.load(repo);
    }

    /**
     * The run itself: the guard, then each rebuild set's command, then the diff. Package-private
     * and seam-injected so the tests drive the guard and the diff without a build tool.
     */
    static Result regenerate(MergeConfig config, Path repo, String setFilter, CommandRunner runner)
            throws IOException, InterruptedException {
        List<MergeConfig.FolderSet> rebuild = config.withHandling(MergeConfig.HANDLING_REBUILD);
        if (setFilter != null) {
            rebuild = rebuild.stream().filter((set) -> set.name().equals(setFilter)).toList();
            if (rebuild.isEmpty()) {
                MergeConfig.FolderSet named = config.sets().stream()
                    .filter((set) -> set.name().equals(setFilter)).findFirst().orElse(null);
                throw new IllegalArgumentException(named == null
                    ? "the config declares no set named '" + setFilter + "'; it declares: " + names(config)
                    : "the set '" + setFilter + "' is " + named.handling() + " - nothing to regenerate;"
                        + " only a rebuild set runs a command");
            }
        }
        if (rebuild.isEmpty()) {
            throw new IllegalArgumentException(config.sets().isEmpty()
                ? "no folder set is declared: " + repo.resolve(MergeConfig.FILE_NAME)
                    + " does not exist or declares nothing, and --set named none"
                : "the config declares no rebuild set; it declares: " + names(config));
        }

        // The guard: regeneration comes AFTER the other conflicts are resolved. The index is the
        // question — conflicted paths inside a declared set are the markers this very run
        // overwrites, conflicted paths outside it are hand-written work still open.
        Path root = repo.toAbsolutePath().normalize();
        List<String> unresolved = new ArrayList<>();
        try (Repository repository = MergeReviewTool.openRepository(repo)) {
            List<String> prefixes = new ArrayList<>(config.prefixesFor(MergeConfig.HANDLING_REBUILD));
            prefixes.addAll(config.prefixesFor(MergeConfig.HANDLING_COMPARE_ONLY));
            for (String conflicted : MergeReviewTool.conflictedPaths(repository)) {
                if (!MergeReviewTool.isGenerated(conflicted, prefixes)) {
                    unresolved.add(conflicted);
                }
            }
        }
        if (!unresolved.isEmpty()) {
            return new Result(1, List.of(), unresolved);
        }

        List<Regeneration> regenerations = new ArrayList<>();
        int exitCode = 0;
        for (MergeConfig.FolderSet set : rebuild) {
            if (set.regenerate() == null) {
                throw new IllegalArgumentException("the set '" + set.name() + "' is a rebuild set but "
                    + "declares no 'regenerate' command; name one in " + MergeConfig.FILE_NAME);
            }
            // The precondition: conflicted files inside the set are resolved to the set's declared
            // side BEFORE the generator runs. The generator writes these files from the models, so
            // the resolved side is a stopgap that clears the markers — but a command that only
            // partially overwrites the set would otherwise leave its markers standing, and a
            // reviewer reading the diff should see the resolution the run was guarded by.
            List<String> resolved = resolveConflicted(root, set.prefixes(), set.conflictedDefault());
            // The set's prefixes are walked together: a set may declare more than one directory,
            // and the diff is over the whole set.
            Map<String, String> before = snapshot(root, set.prefixes());
            int commandExit = runner.run(set.regenerate(), root);
            Map<String, String> after = snapshot(root, set.prefixes());
            List<String> added = new ArrayList<>();
            List<String> changed = new ArrayList<>();
            List<String> removed = new ArrayList<>();
            for (Map.Entry<String, String> entry : after.entrySet()) {
                String previous = before.get(entry.getKey());
                if (previous == null) {
                    added.add(entry.getKey());
                } else if (!previous.equals(entry.getValue())) {
                    changed.add(entry.getKey());
                }
            }
            for (String path : before.keySet()) {
                if (!after.containsKey(path)) {
                    removed.add(path);
                }
            }
            if (commandExit != 0) {
                exitCode = 1;
            }
            regenerations.add(new Regeneration(set.name(), set.regenerate(), commandExit,
                resolved, changed, added, removed));
        }
        return new Result(exitCode, regenerations, List.of());
    }

    /**
     * Resolve every conflicted file under the prefixes to the given side, in place: the half the
     * side does not name and the three marker lines are dropped, the named half stands. Returns
     * the repository-relative paths resolved, in walk order; a file without markers is untouched
     * and unreported. An unterminated block refuses the run by name rather than guessing a side.
     *
     * @param root     the repository root the prefixes are relative to
     * @param prefixes the set's declared folder prefixes, normalized (trailing slash present)
     * @param side     {@link MergeConfig#CONFLICT_SIDE_THEIRS} or {@link MergeConfig#CONFLICT_SIDE_OURS}
     */
    static List<String> resolveConflicted(Path root, List<String> prefixes, String side)
            throws IOException {
        List<String> resolved = new ArrayList<>();
        for (String prefix : prefixes) {
            Path dir = root.resolve(prefix);
            if (!Files.isDirectory(dir)) {
                continue; // a declared prefix with nothing on disk yet: the run may create it
            }
            try (var walk = Files.walk(dir)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    if (!resolveFile(file, side)) {
                        continue;
                    }
                    resolved.add(root.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        return resolved;
    }

    /** The marker grammar: seven glyphs, an optional label after the outer two. */
    private static final java.util.regex.Pattern MARKER_OURS =
        java.util.regex.Pattern.compile("^<{7}([ \\t].*)?$");
    private static final java.util.regex.Pattern MARKER_SPLIT =
        java.util.regex.Pattern.compile("^={7}$");
    private static final java.util.regex.Pattern MARKER_THEIRS =
        java.util.regex.Pattern.compile("^>{7}([ \\t].*)?$");

    /**
     * One file's blocks resolved to `side`, in place; line endings are kept per line (a CRLF file
     * stays CRLF: lines are split on "\n" and rejoined untouched except for the dropped halves).
     *
     * @return whether the file carried at least one conflict block
     */
    static boolean resolveFile(Path file, String side) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        if (!raw.contains("<<<<<<<")) {
            return false;
        }
        List<String> out = new ArrayList<>();
        int mode = 0; // 0 = text, 1 = inside the ours half, 2 = inside the theirs half
        int blocks = 0;
        for (String line : raw.split("\n", -1)) {
            String bare = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (MARKER_OURS.matcher(bare).matches()) {
                mode = 1;
                blocks++;
                continue;
            }
            if (MARKER_SPLIT.matcher(bare).matches()) {
                if (mode != 1) {
                    throw new IllegalArgumentException(file + ": a ======= without an opening <<<<<<<");
                }
                mode = 2;
                continue;
            }
            if (MARKER_THEIRS.matcher(bare).matches()) {
                if (mode != 2) {
                    throw new IllegalArgumentException(file + ": a >>>>>>> without a ======= before it");
                }
                mode = 0;
                continue;
            }
            if (mode == 0
                || (mode == 1 && MergeConfig.CONFLICT_SIDE_OURS.equals(side))
                || (mode == 2 && MergeConfig.CONFLICT_SIDE_THEIRS.equals(side))) {
                out.add(line);
            }
        }
        if (mode != 0) {
            throw new IllegalArgumentException(file + ": an unterminated conflict block");
        }
        if (blocks == 0) {
            return false;
        }
        Files.writeString(file, String.join("\n", out), StandardCharsets.UTF_8);
        return true;
    }

    /** Every regular file under the set's prefixes, repository-relative, hashed CRLF-normalised. */
    static Map<String, String> snapshot(Path root, List<String> prefixes) throws IOException {
        Map<String, String> hashes = new TreeMap<>();
        for (String prefix : prefixes) {
            Path dir = root.resolve(prefix);
            if (!Files.isDirectory(dir)) {
                continue; // a declared prefix with nothing on disk yet: the run may create it
            }
            try (var walk = Files.walk(dir)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    hashes.put(relative, fileHash(file));
                }
            }
        }
        return hashes;
    }

    /**
     * The repository's one content hash over a file: WyHash64, seed 0, over the CRLF-normalised
     * bytes (AGENTS.md § 0.1 — a CRLF checkout and an LF checkout are the same content, and a
     * regeneration that only renormalised endings is not a change).
     */
    static String fileHash(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        ByteArrayOutputStream normalized = new ByteArrayOutputStream(bytes.length);
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '\r') {
                // \r\n and a lone \r both become \n — the normalisation the repository's one
                // content hash carries (AGENTS.md § 0.1).
                normalized.write('\n');
                if (i + 1 < bytes.length && bytes[i + 1] == '\n') {
                    i++;
                }
                continue;
            }
            normalized.write(bytes[i]);
        }
        return String.format(Locale.ROOT, "%016x", Wyhash64.hash(0, normalized.toByteArray()));
    }

    /** The production runner: the command through the platform shell, in the repository root. */
    static CommandRunner shellRunner() {
        return (command, cwd) -> {
            List<String> shell = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                ? List.of("cmd.exe", "/c", command)
                : List.of("/bin/sh", "-c", command);
            Process process = new ProcessBuilder(shell)
                .directory(cwd.toFile())
                .inheritIO()
                .start();
            return process.waitFor();
        };
    }

    private static String names(MergeConfig config) {
        TreeSet<String> declared = new TreeSet<>();
        for (MergeConfig.FolderSet set : config.sets()) {
            declared.add(set.name() + " (" + set.handling() + ")");
        }
        return declared.isEmpty() ? "nothing" : String.join(", ", declared);
    }

    private static void print(Result result, java.io.PrintStream stream) {
        if (!result.unresolved().isEmpty()) {
            stream.println("refused: " + result.unresolved().size()
                + " conflict(s) outside the declared folder sets are still unresolved -");
            stream.println("regenerate AFTER the other conflicts are resolved:");
            for (String path : result.unresolved()) {
                stream.println("  " + path);
            }
            return;
        }
        for (Regeneration regeneration : result.regenerations()) {
            stream.println((regeneration.commandExitCode() == 0 ? "regenerated  " : "FAILED       ")
                + regeneration.setName() + " - " + regeneration.command()
                + " (exit " + regeneration.commandExitCode() + ")");
            if (!regeneration.conflictsResolved().isEmpty()) {
                stream.println("  resolved " + regeneration.conflictsResolved().size()
                    + " conflict(s) before running:");
                for (String path : regeneration.conflictsResolved()) {
                    stream.println("  resolved " + path);
                }
            }
            stream.println("  changed: " + regeneration.changed().size()
                + " · added: " + regeneration.added().size()
                + " · removed: " + regeneration.removed().size());
            for (String path : regeneration.changed()) {
                stream.println("  changed    " + path);
            }
            for (String path : regeneration.added()) {
                stream.println("  added      " + path);
            }
            for (String path : regeneration.removed()) {
                stream.println("  removed    " + path);
            }
        }
    }

    private static void usage(java.io.PrintStream stream) {
        stream.println("usage: MergeRegenerateTool --repo <folder> [--config <file>] [--set <name>]");
        stream.println("  --repo <folder>    the repository folder; its merge-config.json declares the");
        stream.println("                     folder sets and their handling");
        stream.println("  --config <file>    a config file elsewhere; the folder defaults to its own directory");
        stream.println("  --set <name>       regenerate only this rebuild set (default: every rebuild set)");
        stream.println("");
        stream.println("  refuses while hand-written conflicts are unresolved (conflicted paths outside");
        stream.println("  every declared set), runs each rebuild set's 'regenerate' command in the");
        stream.println("  repository root, resolves conflicted files inside each set to the set's");
        stream.println("  'conflictedDefault' side (theirs unless the config says ours) BEFORE the");
        stream.println("  command runs, and reports the files added, changed and removed by hash.");
        stream.println("  exit 0 when every set regenerated, 1 when the guard refused or a command failed,");
        stream.println("  2 for a usage or config error.");
    }
}
