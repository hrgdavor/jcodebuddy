package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

/**
 * An immutable snapshot of one pass: the label a dump prints, and the files behind its counts.
 *
 * <p>Extracted from {@link IncrementalBuildService}, which keeps the remembered instance and the
 * <b>Dump Changed</b> entry point; this record owns the snapshot itself and how it is written to
 * {@code last-pass.txt} and the build log.</p>
 */
record PassReport(String label, String at,
                  int changedFiles, int deletedFiles,
                  int changedOutputs, int unchangedOutputs, int classes,
                  boolean truncated,
                  List<String> changedFilePaths, List<String> deletedFilePaths,
                  List<String> changedOutputPaths, List<String> unchangedOutputPaths) {

    private static final DateTimeFormatter PASS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** How many entries of each bucket the dump prints into the log; the file gets all of them. */
    private static final int DUMP_LOG_LINES = 200;

    static PassReport of(String label, Tally tally) {
        return new PassReport(label, PASS_TIME.format(LocalDateTime.now()),
                tally.changedFiles, tally.deletedFiles, tally.changedOutputs, tally.unchangedOutputs,
                tally.classes, tally.truncated,
                List.copyOf(tally.changedFilePaths), List.copyOf(tally.deletedFilePaths),
                List.copyOf(tally.changedOutputPaths), List.copyOf(tally.unchangedOutputPaths));
    }

    String header() {
        return label + " at " + at + " — " + changedFiles + " changed file(s), " + deletedFiles
                + " deleted -> " + changedOutputs + " changed output(s), " + unchangedOutputs
                + " unchanged (" + classes + " class file(s))"
                + (truncated ? " (lists capped)" : "");
    }

    /**
     * Writes this pass's four buckets — changed files, deleted files, changed outputs, unchanged outputs —
     * to {@code file}, and logs the head of each bucket.
     *
     * <p>This is the inspection half of the counts: a full list is not a report to print on every compile.
     * The build log gets the head of each bucket and the path of the file that holds all of it; the file is
     * <code>&lt;project&gt;/.jcodebuddy/cache/incremental-build/last-pass.txt</code>.</p>
     */
    void writeDump(Path file, Consumer<String> log) {
        StringBuilder text = new StringBuilder(64 * 1024);
        text.append("# ").append(header()).append('\n');
        bucket(text, "changed files", changedFiles, changedFilePaths);
        bucket(text, "deleted files", deletedFiles, deletedFilePaths);
        bucket(text, "changed outputs", changedOutputs, changedOutputPaths);
        bucket(text, "unchanged outputs", unchangedOutputs, unchangedOutputPaths);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException failed) {
            log.accept("Dump changed: cannot write " + file + ": " + failed);
            return;
        }
        log.accept("Dump changed: " + header());
        log.accept("Dump changed: full list -> " + file);
        logBucket(log, "changed file", changedFilePaths, changedFiles);
        logBucket(log, "deleted file", deletedFilePaths, deletedFiles);
        logBucket(log, "changed output", changedOutputPaths, changedOutputs);
        logBucket(log, "unchanged output", unchangedOutputPaths, unchangedOutputs);
    }

    /** One section of the dump file: every remembered path, and how many the cap left out. */
    private static void bucket(StringBuilder text, String name, int count, List<String> paths) {
        text.append("\n## ").append(name).append(" (").append(count).append(")\n");
        if (paths.isEmpty() && count == 0) {
            text.append("(none)\n");
        }
        for (String path : paths) {
            text.append(path).append('\n');
        }
        if (paths.size() < count) {
            text.append("... ").append(count - paths.size())
                    .append(" more not remembered (list capped)\n");
        }
    }

    /** One bucket in the log: the first lines, then a pointer to the file for the rest. */
    private static void logBucket(Consumer<String> log, String label, List<String> paths, int count) {
        if (count == 0) {
            return;
        }
        log.accept("Dump changed: " + count + " " + label + (count == 1 ? "" : "s"));
        int limit = Math.min(paths.size(), DUMP_LOG_LINES);
        for (int i = 0; i < limit; i++) {
            log.accept("  " + paths.get(i));
        }
        if (count > paths.size()) {
            log.accept("  ... " + (count - paths.size()) + " more not remembered (list capped)");
        } else if (count > limit) {
            log.accept("  ... " + (count - limit) + " more in the file");
        }
    }
}