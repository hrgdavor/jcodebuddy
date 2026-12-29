package hr.hrg.jetbrains.jcodebuddy.incremental;

import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One compile pass as the build log reports it: the source files it covered and what happened to the
 * class files ECJ produced for them.
 *
 * <p>{@code changedOutputs} are class files that are new or whose bytes differ; {@code unchangedOutputs}
 * were produced byte-identical to the file on disk. An incremental pass writes only the changed ones, a
 * rebuild rewrites all of them and still reports the split — which is what makes "the source changed" and
 * "the output changed" two different numbers a reader can compare.</p>
 *
 * <p>The paths behind those numbers are remembered here, not logged: a dump of a 3,000-file rebuild is
 * not a report to print on every compile, it is something a reader asks for. Counts stay exact; the lists
 * stop at {@link #MAX_REMEMBERED}, so a very large project cannot grow the heap through this.</p>
 *
 * <p>Extracted from {@link IncrementalBuildService}; a pass turns into an immutable {@link PassReport}
 * through {@link PassReport#of(String, Tally)} when it is remembered for <b>Dump Changed</b>.</p>
 */
final class Tally {
    static final int MAX_REMEMBERED = 20_000;

    boolean ok = true;
    int changedFiles;
    int deletedFiles;
    int classes;
    int changedOutputs;
    int unchangedOutputs;
    boolean truncated;
    final List<String> changedFilePaths = new ArrayList<>();
    final List<String> deletedFilePaths = new ArrayList<>();
    final List<String> changedOutputPaths = new ArrayList<>();
    final List<String> unchangedOutputPaths = new ArrayList<>();

    void add(EcjIncrementalCompiler.WriteStats stats) {
        classes += stats.classes();
        changedOutputs += stats.changed();
        unchangedOutputs += stats.unchanged();
        for (String path : stats.changedFiles()) {
            if (changedOutputPaths.size() < MAX_REMEMBERED) {
                changedOutputPaths.add(path);
            } else {
                truncated = true;
            }
        }
        for (String path : stats.unchangedFiles()) {
            if (unchangedOutputPaths.size() < MAX_REMEMBERED) {
                unchangedOutputPaths.add(path);
            } else {
                truncated = true;
            }
        }
    }

    void addChangedFile(Path file) {
        if (changedFilePaths.size() < MAX_REMEMBERED) {
            changedFilePaths.add(file.toString());
        } else {
            truncated = true;
        }
    }

    void addDeletedFile(Path file) {
        if (deletedFilePaths.size() < MAX_REMEMBERED) {
            deletedFilePaths.add(file.toString());
        } else {
            truncated = true;
        }
    }

    boolean hasWork() {
        return changedFiles + deletedFiles + classes > 0;
    }

    String outputs() {
        return changedOutputs + " changed output(s), " + unchangedOutputs + " unchanged";
    }

    String summary() {
        return changedFiles + " changed file(s), " + deletedFiles + " deleted -> " + outputs()
                + " (" + classes + " class file(s))";
    }
}