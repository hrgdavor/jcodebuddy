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
                PassBreakdown.COMPILER_LOOKUP, PassBreakdown.POST_COMPILE, PassBreakdown.PUBLISH,
                PassBreakdown.SAVE_HASHES, PassBreakdown.REMEMBER_STAMPS, PassBreakdown.REPORT_PROBLEMS,
                PassBreakdown.MEMORY_REPORT, PassBreakdown.REFRESH_HIGHLIGHTING, PassBreakdown.REMEMBER_PASS,
                PassBreakdown.LOG}) {
            assertTrue("stage " + stage + " prints even when it never ran: " + line,
                    line.contains(stage + "=0.00"));
        }
        assertTrue("the whole millisecond lands in other: " + line, line.contains("other=1.00"));
    }

    /**
     * A stage that wraps a logging call must not count the same nanos twice: {@code log()} self-charges
     * through the pass ThreadLocal, and {@link PassBreakdown#measure} nets that charge out of the stage —
     * the LOG stage keeps it, the stage keeps the work's wall minus it. (Latency round 2, thread A: the
     * memoryReport stage wraps logCompilerMemory, which logs two lines per pass.)
     *
     * <p>The assertion is relative to the wall measured around {@code measure} itself, so it holds on
     * any machine: a netted stage sits BELOW that wall by (at least) the LOG charge, where a double
     * count would sit ABOVE it and a dropped charge would sit AT it. Sleep granularity cancels out —
     * it is inside both measurements.</p>
     */
    @Test
    public void measureNetsTheLogSelfChargeOutOfTheStage() throws InterruptedException {
        PassBreakdown timing = PassBreakdown.start("fs-meta batch");
        long outerStart = System.nanoTime();
        timing.measure(PassBreakdown.MEMORY_REPORT, () -> {
            // The log() self-charge, simulated: the same nanos log() would add to LOG mid-work.
            timing.add(PassBreakdown.LOG, 1_000_000L);
            try {
                Thread.sleep(20);
            } catch (InterruptedException unexpected) {
                throw new AssertionError(unexpected);
            }
        });
        double outerMs = (System.nanoTime() - outerStart) / 1_000_000.0;
        String line = timing.line(100_000_000L);
        assertEquals("the simulated self-charge lands in LOG alone: " + line, 1.00, stageMs(line,
                PassBreakdown.LOG), 0.001);
        double memoryReport = stageMs(line, PassBreakdown.MEMORY_REPORT);
        // The inner wall is the outer wall minus measure()'s own bookkeeping — microseconds. Netted,
        // the stage is the inner wall minus the 1 ms charge: within a millisecond and a half of the
        // outer wall minus one. A double count lands ~2 ms above that; a dropped charge ~1 ms above.
        assertTrue("the netted stage sits below the work's wall by the LOG charge: " + line,
                memoryReport <= outerMs - 0.5);
        assertTrue("the charge was netted, not dropped: " + line,
                memoryReport >= outerMs - 2.5);
    }

    /** A stage's milliseconds as the breakdown line prints them. */
    private static double stageMs(String line, String stage) {
        java.util.regex.Matcher matched = java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(stage) + "=(\\d+\\.\\d\\d)").matcher(line);
        assertTrue("the line carries " + stage + ": " + line, matched.find());
        return Double.parseDouble(matched.group(1));
    }
}
