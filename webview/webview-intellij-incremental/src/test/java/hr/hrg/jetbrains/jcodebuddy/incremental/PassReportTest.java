package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler.WriteStats;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The remembered pass: an immutable snapshot of one {@link Tally}, how its header reads, and what
 * <b>Dump Changed</b> writes to {@code last-pass.txt} versus what it logs. Counts past the cap are
 * reported as "not remembered", never dropped silently.
 */
public class PassReportTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private static Tally sample() {
        Tally tally = new Tally();
        tally.changedFiles = 3;
        tally.changedOutputs = 3;
        tally.unchangedOutputs = 2;
        tally.classes = 5;
        tally.addChangedFile(Path.of("A.java"));
        tally.addChangedFile(Path.of("B.java"));
        tally.addChangedFile(Path.of("C.java"));
        return tally;
    }

    @Test
    public void ofSnapshotsTheCountsAndTheRememberedLists() {
        Tally tally = sample();
        PassReport report = PassReport.of("hash-driven compile", tally);
        assertEquals("hash-driven compile", report.label());
        assertEquals(3, report.changedFiles());
        assertEquals(List.of("A.java", "B.java", "C.java"), report.changedFilePaths());

        // The snapshot is immutable: what the tally does afterwards cannot reach it.
        tally.addChangedFile(Path.of("D.java"));
        assertEquals(3, report.changedFilePaths().size());
        assertEquals(3, report.changedFiles());
    }

    @Test
    public void headerNamesTheLabelCountsAndTheCap() {
        PassReport report = PassReport.of("clean rebuild", sample());
        String header = report.header();
        assertTrue("the header opens with the label and a time: " + header,
                header.startsWith("clean rebuild at "));
        assertTrue(header.contains("3 changed file(s), 0 deleted -> 3 changed output(s), 2 unchanged "
                + "(5 class file(s))"));
        assertFalse(header.contains("(lists capped)"));

        Tally capped = new Tally();
        capped.truncated = true;
        assertTrue(PassReport.of("x", capped).header().endsWith("(lists capped)"));
    }

    @Test
    public void writeDumpWritesEveryBucketAndLogsTheHead() throws Exception {
        Tally tally = sample();
        tally.changedFiles = 5; // two of the five are past the remembered list
        PassReport report = PassReport.of("hash-driven compile", tally);
        Path dump = temporary.getRoot().toPath().resolve("cache").resolve("last-pass.txt");
        List<String> log = new ArrayList<>();
        report.writeDump(dump, log::add);

        String text = Files.readString(dump);
        assertTrue(text.startsWith("# hash-driven compile at "));
        assertTrue("the file says how many the cap left out: " + text,
                text.contains("## changed files (5)\nA.java\nB.java\nC.java\n"
                        + "... 2 more not remembered (list capped)"));
        assertTrue(text.contains("## deleted files (0)\n(none)"));
        assertTrue(text.contains("## changed outputs (3)"));
        assertTrue(text.contains("## unchanged outputs (2)"));

        assertEquals("Dump changed: " + report.header(), log.get(0));
        assertEquals("Dump changed: full list -> " + dump, log.get(1));
        // The log line carries the count (5), the list the remembered head (3) plus the cap remainder.
        assertTrue(log.contains("Dump changed: 5 changed files"));
        assertTrue(log.contains("  A.java"));
        assertTrue(log.contains("  ... 2 more not remembered (list capped)"));
        // No bucket here is long enough to need the file pointer.
        assertFalse(log.stream().anyMatch(line -> line.contains("more in the file")));
    }

    @Test
    public void writeDumpCapsTheLoggedHeadAndPointsToTheFile() throws Exception {
        Tally tally = new Tally();
        int count = 300;
        List<String> paths = IntStream.range(0, count).mapToObj(i -> "C" + i + ".class").toList();
        // add() accumulates the counts and the remembered list together: 300 outputs, 300 remembered.
        tally.add(new WriteStats(count, count, 0, count, paths, List.of(), 0L, 0L, 0L));

        Path dump = temporary.getRoot().toPath().resolve("last-pass.txt");
        List<String> log = new ArrayList<>();
        PassReport.of("full compile", tally).writeDump(dump, log::add);

        String text = Files.readString(dump);
        assertFalse("the file gets every remembered path", text.contains("not remembered"));
        long loggedPaths = log.stream().filter(line -> line.startsWith("  C")).count();
        assertEquals("the log gets the head only", 200, loggedPaths);
        assertTrue(log.contains("  ... 100 more in the file"));
    }

    @Test
    public void writeDumpReportsAnUnwritableFile() throws Exception {
        Path blocker = temporary.newFile("blocker").toPath();
        List<String> log = new ArrayList<>();
        PassReport.of("x", sample()).writeDump(blocker.resolve("last-pass.txt"), log::add);
        assertTrue("a dump failure is a log line, not an exception: " + log,
                log.stream().anyMatch(line -> line.startsWith("Dump changed: cannot write ")));
    }
}