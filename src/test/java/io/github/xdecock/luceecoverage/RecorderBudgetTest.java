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
    void aDroppedStatementIsNeverCachedAsIfItHadACounter() {
        Recorder.setMaxEntries(1);
        Recorder.State state = Recorder.state();
        LongAdder first = state.counter("/a", 1);
        LongAdder dropped = state.counter("/a", 2);
        Object template = new Object();
        state.cache(template, "1", 1, first);
        state.cache(template, "2", 2, dropped);

        assertSame(first, state.site(template, "1", 1));
        assertNull(state.site(template, "2", 2));
        assertNotSame(first, dropped);

        // Room again: the statement gets its own counter, not the one that swallowed its hits.
        Recorder.setMaxEntries(2);
        LongAdder own = state.counter("/a", 2);
        assertNotSame(dropped, own);
        assertEquals(2, state.entries());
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
