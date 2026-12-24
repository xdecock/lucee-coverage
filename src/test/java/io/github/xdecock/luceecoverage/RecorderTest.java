package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecorderTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Recorder.active = false;
        Recorder.reset();
    }

    @Test
    void countsHitsPerPathAndOffset() {
        Recorder.record("/app/A.cfc", 10);
        Recorder.record("/app/A.cfc", 10);
        Recorder.record("/app/A.cfc", 20);
        Recorder.record("/app/B.cfc", 10);

        assertEquals(2, Recorder.hitsOf("/app/A.cfc").get(10).sum());
        assertEquals(1, Recorder.hitsOf("/app/A.cfc").get(20).sum());
        assertEquals(1, Recorder.hitsOf("/app/B.cfc").get(10).sum());
        assertNull(Recorder.hitsOf("/app/C.cfc"));
    }

    @Test
    void countsHitsPerPageClassAndOffset() {
        Recorder.record(String.class, 7);
        Recorder.record(String.class, 7);
        Recorder.record(Integer.class, 7);

        assertEquals(2, Recorder.hitsOf(String.class).get(7).sum());
        assertEquals(1, Recorder.hitsOf(Integer.class).get(7).sum());
        assertNull(Recorder.hitsOf(Long.class));
    }

    @Test
    void thePathAndThePageClassAreRecordedApart() {
        Recorder.record("/app/A.cfc", 1);
        Recorder.record(String.class, 1);

        assertEquals(1, Recorder.hitsOf("/app/A.cfc").get(1).sum());
        assertEquals(1, Recorder.hitsOf(String.class).get(1).sum());
    }

    @Test
    void aStateGivesTheSameCounterForTheSameSite() {
        Recorder.State state = Recorder.state();

        assertSame(state.counter("/p", 1), state.counter("/p", 1));
        assertSame(state.counter(String.class, 1), state.counter(String.class, 1));
        assertNotSame(state.counter("/p", 1), state.counter("/p", 2));
    }

    @Test
    void aResetDropsEverythingAndLeavesTheOldStateToItsHolders() {
        Recorder.State before = Recorder.state();
        Recorder.record("/app/A.cfc", 10);
        before.cache("template", "id", 10, before.counter("/app/A.cfc", 10));

        Recorder.reset();

        assertNotSame(before, Recorder.state());
        assertNull(Recorder.hitsOf("/app/A.cfc"));
        assertNull(Recorder.state().site("template", "id", 10));
        // a hit that began before the reset only reaches the state it read
        before.counter("/app/A.cfc", 10).increment();
        assertNull(Recorder.hitsOf("/app/A.cfc"));
        assertEquals(2, before.counter("/app/A.cfc", 10).sum());
    }

    @Test
    void canonicalResolvesTheRelativePartsOfAPath(@TempDir File dir) throws Exception {
        File file = new File(dir, "a.cfc");
        Files.writeString(file.toPath(), "x");

        assertEquals(file.getCanonicalPath(), Recorder.canonical(dir.getPath() + "/sub/../a.cfc"));
    }

    @Test
    void canonicalFollowsASymbolicLink(@TempDir File dir) throws Exception {
        File real = new File(dir, "real");
        real.mkdir();
        File link = new File(dir, "link");
        Files.createSymbolicLink(link.toPath(), real.toPath());

        assertEquals(real.getCanonicalPath(), Recorder.canonical(link.getPath()));
    }

    @Test
    void canonicalRefusesAPathItCannotResolve() {
        assertThrows(java.io.UncheckedIOException.class, () -> Recorder.canonical("bad\0path"));
    }

    @Test
    void recordingIsOffUntilACaptureBegins() {
        assertEquals(false, Recorder.active);
    }

    @Test
    void noHitIsLostWhenManyThreadsRecordTheSameStatement() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int t = 0; t < 8; t++) {
            pool.submit(() -> {
                for (int i = 0; i < 10_000; i++) {
                    Recorder.record("/app/A.cfc", 10);
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);

        assertEquals(80_000, Recorder.hitsOf("/app/A.cfc").get(10).sum());
    }
}
