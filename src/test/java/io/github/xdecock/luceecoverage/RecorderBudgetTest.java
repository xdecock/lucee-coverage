package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The budget of recorded statements, and what a path outlives: see {@link Recorder#maxEntries()}. */
class RecorderBudgetTest {

    @TempDir
    File dir;

    @BeforeEach
    @AfterEach
    void clean() {
        Recorder.setMaxEntries(0);
        Coverage.stop();
        Recorder.reset();
    }

    @Test
    void keepsCountingWhatIsAlreadyRecordedOnceTheBudgetIsSpent() {
        Recorder.setMaxEntries(2);
        Recorder.record("/a", 1);
        Recorder.record("/a", 2);
        Recorder.record("/a", 3); // no room
        Recorder.record("/a", 1);

        assertEquals(2, Recorder.hitsOf("/a").get(1).sum());
        assertEquals(1, Recorder.hitsOf("/a").get(2).sum());
        assertNull(Recorder.hitsOf("/a").get(3));
        assertEquals(2, Recorder.state().entries());
        assertEquals(1, Recorder.state().dropped());
    }

    @Test
    void theBudgetCoversPathsAndPageClassesTogether() {
        Recorder.setMaxEntries(2);
        Recorder.record("/a", 1);
        Recorder.record(String.class, 1);
        Recorder.record(Integer.class, 1);
        Recorder.record("/b", 1);

        assertEquals(2, Recorder.state().entries());
        assertEquals(2, Recorder.state().dropped());
        assertNull(Recorder.hitsOf(Integer.class));
        assertNull(Recorder.hitsOf("/b"));
    }

    @Test
    void aDroppedStatementIsRememberedAsDroppedNotAsOneWithACounter() {
        Recorder.setMaxEntries(1);
        Recorder.State state = Recorder.state();
        LongAdder first = state.counter("/a", 1);
        LongAdder dropped = state.counter("/a", 2);
        Object template = new Object();
        state.cache(template, "1", 1, first);
        state.cache(template, "2", 2, dropped);

        assertSame(first, state.site(template, "1", 1));
        // Remembered: its hits go straight to the dropped count, without being worked out again.
        assertSame(dropped, state.site(template, "2", 2));
        assertNotSame(first, dropped);
        state.site(template, "2", 2).increment();
        assertEquals(1, state.dropped());
    }

    @Test
    void aStatementRememberedAsDroppedIsWorkedOutAgainWhenTheBudgetHasRoom() {
        Recorder.setMaxEntries(1);
        Recorder.State state = Recorder.state();
        state.counter("/a", 1);
        LongAdder dropped = state.counter("/a", 2);
        Object template = new Object();
        state.cache(template, "2", 2, dropped);
        assertSame(dropped, state.site(template, "2", 2));

        Recorder.setMaxEntries(2);

        assertNull(state.site(template, "2", 2));
        LongAdder own = state.counter("/a", 2);
        assertNotSame(dropped, own);
        state.cache(template, "2", 2, own);
        assertSame(own, state.site(template, "2", 2));
        assertEquals(2, state.entries());
    }

    private static int remembered(Recorder.State state, Object template, int from, int to) {
        int n = 0;
        for (int i = from; i < to; i++) {
            if (state.site(template, "id" + i, i) != null) {
                n++;
            }
        }
        return n;
    }

    /** A state whose budget is spent, and a counter that stands for "dropped". */
    private Recorder.State spent(LongAdder[] dropped) {
        Recorder.setMaxEntries(3);
        Recorder.State state = Recorder.state();
        for (int i = 0; i < 3; i++) {
            state.counter("/a", i);
        }
        dropped[0] = state.counter("/a", 100);
        return state;
    }

    @Test
    void whatIsRememberedAsDroppedIsBoundedAndTheMostRecentIsKept() {
        LongAdder[] dropped = new LongAdder[1];
        Recorder.State state = spent(dropped);
        Object template = new Object();
        int tried = 3 * Recorder.MIN_DROPPED_SITES;
        for (int i = 0; i < tried; i++) {
            state.cache(template, "id" + i, i, dropped[0]);
        }

        // the latest half-limit are all there (the recent generation: looking does not move them), the first ones are gone
        assertEquals(Recorder.MIN_DROPPED_SITES / 2, remembered(state, template, tried - Recorder.MIN_DROPPED_SITES / 2, tried));
        assertEquals(0, remembered(state, template, 0, 1000));
        // and all together never more than the limit (last: finding a statement of the older generation moves it)
        int held = remembered(state, template, 0, tried);
        assertTrue(held <= Recorder.MIN_DROPPED_SITES, "held " + held);
    }

    @Test
    void aStatementStillBeingHitSurvivesEveryRotationAndAnIdleOneDoesNot() {
        LongAdder[] dropped = new LongAdder[1];
        Recorder.State state = spent(dropped);
        Object template = new Object();
        state.cache(template, "hot", -1, dropped[0]);
        state.cache(template, "idle", -2, dropped[0]);
        for (int i = 0; i < 4 * Recorder.MIN_DROPPED_SITES; i++) {
            state.cache(template, "id" + i, i, dropped[0]);
            if (i % 100 == 0) {
                state.site(template, "hot", -1); // the hit path
            }
        }

        assertSame(dropped[0], state.site(template, "hot", -1));
        assertNull(state.site(template, "idle", -2));
    }

    @Test
    void whenTheHotCodeMovesTheCacheFollowsIt() {
        LongAdder[] dropped = new LongAdder[1];
        Recorder.State state = spent(dropped);
        Object template = new Object();
        int half = Recorder.MIN_DROPPED_SITES / 2;
        // the first hot path fills the cache ...
        for (int i = 0; i < Recorder.MIN_DROPPED_SITES; i++) {
            state.cache(template, "id" + i, i, dropped[0]);
        }
        // ... then the code moves on to other statements, which are worked out once each and remembered
        int from = Recorder.MIN_DROPPED_SITES;
        for (int i = from; i < from + 2 * half; i++) {
            state.cache(template, "id" + i, i, dropped[0]);
        }

        // what the code moved to is remembered (the recent generation first: looking at the older one moves what it finds) ...
        assertEquals(half, remembered(state, template, from + half, from + 2 * half));
        // ... and what it left is forgotten
        assertEquals(0, remembered(state, template, 0, Recorder.MIN_DROPPED_SITES));
    }

    @Test
    void rememberingTheSameDroppedStatementAgainDoesNotRotateTheCache() {
        LongAdder[] dropped = new LongAdder[1];
        Recorder.State state = spent(dropped);
        Object template = new Object();
        for (int i = 0; i < 10; i++) {
            state.cache(template, "id" + i, i, dropped[0]);
        }
        // The same statement worked out and remembered again and again (threads racing on its first hit).
        for (int i = 0; i < 3 * Recorder.MIN_DROPPED_SITES; i++) {
            state.cache(template, "id0", 0, dropped[0]);
        }

        assertEquals(10, remembered(state, template, 0, 10));
    }

    @Test
    void threadsRememberingAndFindingDroppedStatementsAtOnceStayWithinTheLimit() throws Exception {
        LongAdder[] dropped = new LongAdder[1];
        Recorder.State state = spent(dropped);
        Object template = new Object();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        java.util.List<java.util.concurrent.Future<?>> work = new java.util.ArrayList<>();
        for (int thread = 0; thread < 8; thread++) {
            final int offset = thread * 1_000_000;
            work.add(pool.submit(() -> {
                for (int i = 0; i < 100_000; i++) {
                    state.cache(template, "id" + (offset + i), offset + i, dropped[0]);
                    state.site(template, "id" + (offset + i / 2), offset + i / 2);
                }
            }));
        }
        for (java.util.concurrent.Future<?> f : work) {
            f.get(60, TimeUnit.SECONDS); // no exception from a rotation racing a lookup
        }
        pool.shutdown();

        // 800 000 statements were offered: what is held never exceeds the limit (writes and rotations share one lock)
        long held = 0;
        for (int thread = 0; thread < 8; thread++) {
            held += remembered(state, template, thread * 1_000_000, thread * 1_000_000 + 100_000);
        }
        assertTrue(held <= Recorder.MIN_DROPPED_SITES, "held " + held);
        assertTrue(held > 0);
    }

    @Test
    void aCaptureThatNeverOverflowsNeverLooksAtTheDroppedGenerations() {
        Recorder.State state = Recorder.state();
        Object template = new Object();
        state.cache(template, "1", 1, state.counter("/a", 1));

        assertSame(state.counter("/a", 1), state.site(template, "1", 1));
        assertNull(state.site(template, "2", 2));
    }

    @Test
    void theLimitFollowsALargerBudget() {
        // a quarter of the budget once that is more than the floor (the budget can be at most the ceiling of this JVM's heap)
        Recorder.setMaxEntries(Recorder.ceiling());
        assertEquals(Math.max(Recorder.ceiling() / 4, Recorder.MIN_DROPPED_SITES), Recorder.droppedSitesLimit());
        Recorder.setMaxEntries(5);
        assertEquals(Recorder.MIN_DROPPED_SITES, Recorder.droppedSitesLimit());
    }

    @Test
    void aNewCaptureStartsWithAFullBudget() {
        Recorder.setMaxEntries(1);
        Coverage.start();
        Recorder.record("/a", 1);
        Recorder.record("/a", 2);
        assertEquals(1, Coverage.droppedHits());

        Coverage.start();

        assertEquals(0, Coverage.entries());
        assertEquals(0, Coverage.droppedHits());
        Recorder.record("/a", 2);
        assertEquals(1, Recorder.hitsOf("/a").get(2).sum());
    }

    @Test
    void threadsMeetingTheSameStatementForTheFirstTimeShareItsCounterAndItsSlot() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 300; round++) {
                Recorder.reset();
                Recorder.setMaxEntries(1); // exactly one slot, and one statement that fits in it
                Recorder.State state = Recorder.state();
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(8);
                java.util.List<java.util.concurrent.Future<?>> work = new java.util.ArrayList<>();
                for (int thread = 0; thread < 8; thread++) {
                    work.add(pool.submit(() -> {
                        start.await();
                        state.counter("/a", 1).increment();
                        return null;
                    }));
                }
                for (java.util.concurrent.Future<?> f : work) {
                    f.get(30, TimeUnit.SECONDS);
                }

                assertEquals(0, state.dropped(), "round " + round);
                assertEquals(8, state.counter("/a", 1).sum(), "round " + round);
                assertEquals(1, state.entries(), "round " + round);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theWarningNamesTheBudgetThatWasSpentNotTheOneInForceNow() {
        Recorder.setMaxEntries(2);
        Coverage.start();
        Recorder.record("/a", 1);
        Recorder.record("/a", 2);
        assertEquals(0, Coverage.budgetSpent());
        Recorder.record("/a", 3); // refused at 2

        Recorder.setMaxEntries(200);

        assertEquals(2, Coverage.budgetSpent());
        assertEquals(200, Coverage.maxEntries());
        Coverage.start();
        assertEquals(0, Coverage.budgetSpent());
    }

    @Test
    void noMapIsLeftBehindForAFileThatHadNoRoom() {
        Recorder.setMaxEntries(1);
        Recorder.record("/a", 1);
        for (int i = 0; i < 100; i++) {
            Recorder.record("/generated" + i, 1);
        }

        assertEquals(1, Recorder.state().hits.size());
    }

    @Test
    void theBudgetHoldsWhenThreadsRecordTheSameStatementsAtOnce() throws Exception {
        Recorder.setMaxEntries(500);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int t = 0; t < 8; t++) {
            pool.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    Recorder.record("/p" + (i % 50), i);
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        long held = Recorder.state().hits.values().stream().mapToLong(Map::size).sum();
        assertEquals(500, held);
        assertEquals(500, Recorder.state().entries());
        assertTrue(Recorder.state().dropped() > 0);
    }

    @Test
    void theAutomaticBudgetIsAShareOfTheHeapBetweenItsLimits() {
        Recorder.setMaxEntries(0);
        int automatic = Recorder.maxEntries();
        assertTrue(automatic >= 250_000 && automatic <= 10_000_000, "automatic budget: " + automatic);

        Recorder.setMaxEntries(42);
        assertEquals(42, Recorder.maxEntries());
        Recorder.setMaxEntries(-5);
        assertEquals(automatic, Recorder.maxEntries());
    }

    @Test
    void hitsOfAnEarlierCompilationOfAFileAreNotStatementsOfThePage() throws Exception {
        File file = new File(dir, "a.cfm");
        Files.writeString(file.toPath(), "<cfscript>\na = 1;\nb = 2;\n</cfscript>\n");
        String path = file.getPath();
        Class<?> page = PageClasses.page("pages.Recompiled", 11, 18);
        Coverage.start();
        // The file was compiled before with its statements elsewhere (an edit, a mutant written over the same path)...
        Recorder.record(Recorder.canonical(path), 3);
        Recorder.record(Recorder.canonical(path), 99);
        // ... and the page now loaded ran its own.
        Recorder.record(Recorder.canonical(path), 11);

        assertEquals(Map.of(11, 1L, 18, 0L), Coverage.offsetHits(page, path, 0));
        // what was left out is not silent
        assertEquals(2, Coverage.staleHits());
    }

    @Test
    void nothingIsLeftOutWhenEveryRecordedOffsetBelongsToThePage() throws Exception {
        File file = new File(dir, "a.cfm");
        Files.writeString(file.toPath(), "<cfscript>\na = 1;\nb = 2;\n</cfscript>\n");
        Class<?> page = PageClasses.page("pages.Whole", 11, 18);
        Coverage.start();
        Recorder.record(Recorder.canonical(file.getPath()), 11);
        Coverage.offsetHits(page, file.getPath(), 0);

        assertEquals(0, Coverage.staleHits());
    }

    @Test
    void theStaleCountIsOfTheLastMeasureNotTheSumOfAllOfThem() throws Exception {
        File file = new File(dir, "a.cfm");
        Files.writeString(file.toPath(), "<cfscript>\na = 1;\n</cfscript>\n");
        Class<?> page = PageClasses.page("pages.Measured", 11);
        Coverage.start();
        Recorder.record(Recorder.canonical(file.getPath()), 99);

        Coverage.offsetHits(page, file.getPath(), 0);
        Coverage.offsetHits(page, file.getPath(), 0);

        assertEquals(1, Coverage.staleHits());
    }

    @Test
    void theCeilingIsAQuarterOfTheHeapAtTheCostOfAStatementWithAFloor() {
        long gigabyte = 1L << 30;
        assertEquals((int) (gigabyte / 4 / Recorder.BYTES_PER_ENTRY), Recorder.ceilingFor(gigabyte));
        assertEquals(250_000, Recorder.ceilingFor(64L << 20)); // a small heap: never below the floor of the automatic budget
        assertEquals(Integer.MAX_VALUE, Recorder.ceilingFor(Long.MAX_VALUE)); // an enormous one: an int is all a budget can be
    }

    @Test
    void theAutomaticBudgetNeverExceedsTheCeiling() {
        for (long heap : new long[] {16L << 20, 64L << 20, 512L << 20, 1L << 30, 8L << 30, 64L << 30, 1L << 40, Long.MAX_VALUE}) {
            assertTrue(Recorder.automaticFor(heap) <= Recorder.ceilingFor(heap), "heap " + heap);
        }
    }

    @Test
    void aBudgetAboveTheCeilingIsTheCeilingAndOneBelowIsLeftAlone() {
        assertEquals(500, Recorder.clamp(500, 1000));
        assertEquals(1000, Recorder.clamp(1000, 1000));
        assertEquals(1000, Recorder.clamp(1001, 1000));
        assertEquals(1000, Recorder.clamp(Integer.MAX_VALUE, 1000));

        Recorder.setMaxEntries(Integer.MAX_VALUE);
        assertEquals(Recorder.ceiling(), Recorder.maxEntries());
        assertEquals(Recorder.ceiling(), Coverage.maxEntries());
        assertEquals(Recorder.ceiling(), Coverage.maxEntriesCeiling());
        Recorder.setMaxEntries(Recorder.ceiling() - 1);
        assertEquals(Recorder.ceiling() - 1, Recorder.maxEntries());
    }

    @Test
    void aClampedBudgetIsTheOneTheWarningNames() {
        Recorder.setMaxEntries(Integer.MAX_VALUE);
        Coverage.start();
        // the budget in force is what a capture is held to, and what it reports having spent
        for (int i = 0; i < 3; i++) {
            Recorder.record("/a", i);
        }
        assertEquals(3, Coverage.entries());
        assertEquals(0, Coverage.budgetSpent());
    }

    @Test
    void aSettingIsAWholeNumberOfZeroOrMoreAndAnythingElseIsTheAutomaticBudget() {
        assertEquals(0, Recorder.parseMax(null));
        assertEquals(0, Recorder.parseMax("  "));
        assertEquals(42, Recorder.parseMax(" 42 "));
        assertEquals(0, Recorder.parseMax("0"));
        assertEquals(Integer.MAX_VALUE, Recorder.parseMax("5000000000"));
        assertEquals(0, Recorder.parseMax("5M"));
        assertEquals(0, Recorder.parseMax("-3"));
        assertEquals(0, Recorder.parseMax("5_000"));
    }

    @Test
    void hitsRecordedByPageClassAreNotFilteredByTheOffsetsOfThePath() throws Exception {
        File file = new File(dir, "a.cfm");
        Files.writeString(file.toPath(), "<cfscript>\na = 1;\n</cfscript>\n");
        Class<?> page = PageClasses.page("pages.ByClass", 11);
        Coverage.start();
        Recorder.record(page, 11);

        assertEquals(Map.of(11, 1L), Coverage.offsetHits(page, file.getPath(), 0));
    }
}
