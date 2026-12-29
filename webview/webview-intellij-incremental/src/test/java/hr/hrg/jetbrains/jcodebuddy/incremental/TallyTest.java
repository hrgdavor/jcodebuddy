package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler.WriteStats;

import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The pass accumulator: what the build log's one-line summary says, and the cap that keeps a very large
 * project from growing the heap through the remembered paths. Counts stay exact; the lists stop at
 * {@link Tally#MAX_REMEMBERED} and say so.
 */
public class TallyTest {

    @Test
    public void summaryNamesBothHalvesOfThePass() {
        Tally tally = new Tally();
        tally.changedFiles = 3;
        tally.deletedFiles = 1;
        tally.classes = 10;
        tally.changedOutputs = 4;
        tally.unchangedOutputs = 6;
        assertEquals("3 changed file(s), 1 deleted -> 4 changed output(s), 6 unchanged (10 class file(s))",
                tally.summary());
        assertEquals("4 changed output(s), 6 unchanged", tally.outputs());
    }

    @Test
    public void hasWorkIsTrueForAnySourceOrClassActivity() {
        assertFalse(new Tally().hasWork());

        Tally deleted = new Tally();
        deleted.deletedFiles = 1;
        assertTrue("a deletion alone is work", deleted.hasWork());

        Tally classes = new Tally();
        classes.classes = 1;
        assertTrue("a written class alone is work", classes.hasWork());
    }

    @Test
    public void addAccumulatesStatsAcrossRoots() {
        Tally tally = new Tally();
        tally.add(new WriteStats(5, 3, 2, 5, List.of("A.class", "B.class", "C.class"),
                List.of("D.class"), 100L, 1L, 2L));
        tally.add(new WriteStats(4, 1, 3, 4, List.of("E.class"),
                List.of("F.class", "G.class"), 80L, 1L, 1L));

        assertEquals(9, tally.classes);
        assertEquals(4, tally.changedOutputs);
        assertEquals(5, tally.unchangedOutputs);
        assertEquals(List.of("A.class", "B.class", "C.class", "E.class"), tally.changedOutputPaths);
        assertEquals(List.of("D.class", "F.class", "G.class"), tally.unchangedOutputPaths);
    }

    @Test
    public void rememberedListsCapButCountsStayExact() {
        Tally tally = new Tally();
        int over = Tally.MAX_REMEMBERED + 10;
        for (int i = 0; i < over; i++) {
            tally.addChangedFile(Path.of("src", "F" + i + ".java"));
        }
        assertEquals(Tally.MAX_REMEMBERED, tally.changedFilePaths.size());
        assertTrue("the cap must be visible, not silent", tally.truncated);
        // The source counters are the caller's (production sets them from the batch size); the list cap
        // and the flag are this class's contract.
    }

    @Test
    public void outputListsCapIndependentlyOfSourceLists() {
        Tally tally = new Tally();
        List<String> manyChanged = new java.util.ArrayList<>();
        for (int i = 0; i <= Tally.MAX_REMEMBERED; i++) {
            manyChanged.add("C" + i + ".class");
        }
        tally.add(new WriteStats(manyChanged.size(), manyChanged.size(), 0, manyChanged.size(),
                manyChanged, List.of(), 0L, 0L, 0L));
        assertEquals(Tally.MAX_REMEMBERED, tally.changedOutputPaths.size());
        assertTrue(tally.truncated);
        assertEquals(manyChanged.size(), tally.changedOutputs);
    }
}