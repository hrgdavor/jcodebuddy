package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The two pieces of one-time project setup the tool window offers once the build is enabled.
 *
 * <p>Both are <b>offers</b>, never silent writes: the caller shows what would change and does nothing unless the user
 * agrees. The plugin treats a project's {@code .gitignore} as the project's file, and the daemon's root list as the
 * daemon's state; it does not edit either behind the user's back.</p>
 */
final class ProjectSetupActions {

    /** The generated state and the live tool endpoint; both are local to a checkout and never committed. */
    static final List<String> GITIGNORE_ENTRIES = List.of(".jcodebuddy/cache/", ".jcodebuddy/ipc/");

    private static final String SECTION_HEADER = "# JCodeBuddy: generated cache and the local tool socket";

    private ProjectSetupActions() {
    }

    /** The entries the project's {@code .gitignore} does not cover yet. */
    static List<String> missingGitignoreEntries(Path projectRoot) {
        Path gitignore = projectRoot.resolve(".gitignore");
        List<String> lines = new ArrayList<>();
        if (Files.isRegularFile(gitignore)) {
            try {
                lines.addAll(Files.readAllLines(gitignore, StandardCharsets.UTF_8));
            } catch (IOException unreadable) {
                return List.copyOf(GITIGNORE_ENTRIES);
            }
        }
        List<String> missing = new ArrayList<>();
        for (String entry : GITIGNORE_ENTRIES) {
            if (!ignored(lines, entry)) {
                missing.add(entry);
            }
        }
        return missing;
    }

    /**
     * Whether a line already covers {@code entry}. The trailing slash and the two spellings a person writes by hand
     * (with and without the slash, or with a leading slash) are treated as the same entry; a broader rule such as
     * {@code .jcodebuddy/} also counts, because it ignores what we were about to add.
     */
    private static boolean ignored(List<String> lines, String entry) {
        String bare = entry.endsWith("/") ? entry.substring(0, entry.length() - 1) : entry;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("/")) {
                line = line.substring(1);
            }
            if (line.startsWith("**/")) {
                line = line.substring(3);
            }
            if (line.endsWith("/")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.equals(bare) || bare.startsWith(line + "/") || line.equals(".jcodebuddy")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Appends the missing entries to {@code .gitignore}, keeping the file's own line ending.
     *
     * @return the entries written, empty when nothing was missing
     */
    static List<String> appendGitignore(Path projectRoot, List<String> entries) throws IOException {
        if (entries.isEmpty()) {
            return List.of();
        }
        Path gitignore = projectRoot.resolve(".gitignore");
        String existing = Files.isRegularFile(gitignore)
                ? Files.readString(gitignore, StandardCharsets.UTF_8)
                : "";
        String eol = existing.contains("\r\n") ? "\r\n" : "\n";
        StringBuilder text = new StringBuilder(existing);
        if (!existing.isEmpty() && !existing.endsWith("\n")) {
            text.append(eol);
        }
        if (!existing.isEmpty()) {
            text.append(eol);
        }
        text.append(SECTION_HEADER).append(eol);
        for (String entry : entries) {
            text.append(entry).append(eol);
        }
        Files.writeString(gitignore, text.toString(), StandardCharsets.UTF_8);
        return List.copyOf(entries);
    }

    /** Whether a running daemon already serves the project root (or an ancestor of it). */
    static boolean daemonServes(Path projectRoot) {
        try {
            FsMetaDaemonDiscovery.Attach attach = FsMetaDaemonDiscovery.discoverAncestor(projectRoot);
            return attach != null && attach.attached();
        } catch (RuntimeException failed) {
            return false;
        }
    }

    /**
     * Adds the project root to the fs-meta daemon with {@code fsmeta root add}.
     *
     * <p>The binary is resolved the way this repository documents it — {@code FSMETA_BIN}, then
     * {@code ../fs-meta/zig-out/bin/fsmeta}, then {@code fsmeta} on {@code PATH} — and never as a machine-specific
     * default. The command is run as a process because adding a root is the CLI's own operation; the plugin does not
     * edit the daemon's {@code roots.json}.</p>
     *
     * @return the command's combined output, or {@code null} when no binary could be found
     */
    static String addRootToDaemon(Path projectRoot, Consumer<String> log) {
        String binary = findFsmetaBinary();
        if (binary == null) {
            return null;
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(binary, "root", "add", projectRoot.toString());
            builder.redirectErrorStream(true);
            Process process = builder.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            int code = process.waitFor();
            log.accept("fsmeta root add exited " + code + (output.isEmpty() ? "" : ": " + output));
            return output.isEmpty() ? "exit code " + code : output;
        } catch (IOException failed) {
            return "cannot run " + binary + ": " + failed.getMessage();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "interrupted while running fsmeta root add";
        }
    }

    /** {@code FSMETA_BIN}, then the sibling checkout's build, then {@code PATH}. */
    static String findFsmetaBinary() {
        String configured = System.getenv("FSMETA_BIN");
        if (configured != null && !configured.isBlank() && Files.isExecutable(Path.of(configured))) {
            return configured;
        }
        Path sibling = Path.of("..", "fs-meta", "zig-out", "bin",
                isWindows() ? "fsmeta.exe" : "fsmeta").toAbsolutePath().normalize();
        if (Files.isExecutable(sibling)) {
            return sibling.toString();
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String directory : path.split(java.io.File.pathSeparator)) {
                if (directory.isBlank()) {
                    continue;
                }
                Path candidate = Path.of(directory, isWindows() ? "fsmeta.exe" : "fsmeta");
                if (Files.isExecutable(candidate)) {
                    return candidate.toString();
                }
            }
        }
        return null;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    /** The notification group this plugin already uses for setup messages. */
    static void notify(Project project, String message, NotificationType type) {
        NotificationGroupManager.getInstance()
                .getNotificationGroup("JCodeBuddy Incremental Build")
                .createNotification(message, type)
                .notify(project);
    }
}
