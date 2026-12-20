package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler.IoStats;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler.PhaseTimings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The per-stage breakdown of one changed-only pass: stages accumulate, the ECJ split prints inline, and
 * every nanosecond of {@code passMs} is either attributed to a stage or reported as {@code other} — the
 * stages tile the pass instead of dropping the remainder.
 */
public class PassBreakdownTest {

    @Test
    public void stagesAccumulateAndPrintInMilliseconds() {
        PassBreakdown timing = PassBreakdown.start("fs-meta batch");
        timing.add(PassBreakdown.CHANGE_SET, 2_000_000L);
        timing.add(PassBreakdown.LOG, 300_000L);
        timing.add(PassBreakdown.LOG, 200_000L);

        String line = timing.line(10_000_000L);
        assertTrue("the line opens with the label, the compile count and passMs: " + line,
                line.startsWith("Pass breakdown (fs-meta batch, 0 ECJ compile(s)): passMs=10.00"));
        assertTrue("changeSet prints its accumulated nanos as milliseconds: " + line,
                line.contains("changeSet=2.00"));
        assertTrue("repeated stages sum: " + line, line.contains("log=0.50"));
    }

    @Test
    public void theEcjSplitPrintsInlineWithTheWallsplit() {
        PassBreakdown timing = PassBreakdown.start("hash-driven startup");
        timing.recordCompile(3_500_000L, new PhaseTimings(1, 2, 3, 4, 10),
                new IoStats(0L, 0L, 0L, 0L, 0L, 1_200_000L));

        String line = timing.line(5_000_000L);
        assertTrue("ECJ prints its wall split and the compiler's own phase numbers: " + line,
                line.contains("ecj=3.50(parse=1,resolve=2,analyse=3,gen=4,write=1.20)"));
        assertTrue("the compile count names the pass: " + line,
                line.startsWith("Pass breakdown (hash-driven startup, 1 ECJ compile(s))"));
    }

    @Test
    public void everyUnattributedNanosecondIsOther() {
        PassBreakdown timing = PassBreakdown.start("hash-driven startup");
        timing.add(PassBreakdown.CHANGE_SET, 2_000_000L);
        timing.recordCompile(3_500_000L, PhaseTimings.NONE, IoStats.NONE);
        // 10ms of pass, 2ms changeSet, 3.5ms ECJ: the remaining 4.5ms must surface as other, never vanish.
        assertEquals(5_500_000L, timing.attributedNanos());
        assertTrue("the remainder prints as other: " + timing.line(10_000_000L),
                timing.line(10_000_000L).contains("other=4.50"));
    }

    @Test
    public void aStageThatNeverRanPrintsAsZero() {
        PassBreakdown timing = PassBreakdown.start("fs-meta batch");
        String line = timing.line(1_000_000L);
        // A zero is a finding — the per-pass tree walk did not run — so every named stage prints, zero included.
        for (String stage : new String[] {PassBreakdown.CHANGE_SET, PassBreakdown.OUTPUT_INCOMPLETE,
                PassBreakdown.COMPILER_LOOKUP, PassBreakdown.PUBLISH, PassBreakdown.SAVE_HASHES,
                PassBreakdown.REMEMBER_STAMPS, PassBreakdown.REPORT_PROBLEMS,
                PassBreakdown.REFRESH_HIGHLIGHTING, PassBreakdown.LOG}) {
            assertTrue("stage " + stage + " prints even when it never ran: " + line,
                    line.contains(stage + "=0.00"));
        }
        assertTrue("the whole millisecond lands in other: " + line, line.contains("other=1.00"));
    }
}