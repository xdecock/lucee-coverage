package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/** The jump counters of the {@code =expressions} mode, per request: exact (one writer), and folded into the global ones. */
class ProbesRequestsTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Coverage.perRequestAuto(false);
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
        Coverage.start();
    }

    @Test
    void theJumpsOfConcurrentRequestsAreCountedExactlyEachInItsOwnRequest() throws Exception {
        ClassLoader loader = new URLClassLoader(new URL[0], null);
        Probes.begin(loader, "jumps$cf");
        int id = Probes.add(loader, "jumps$cf", "m", 1, 153);
        Coverage.start();
        Coverage.perRequestAuto(true);
        int threads = 12;
        int rounds = 300_000;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> all = new ArrayList<>();
        List<String> ids = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int t = 0; t < threads; t++) {
            int n = rounds + t * 100;
            Thread th = new Thread(() -> {
                try {
                    PageContext pc = new PageContext(new PageSource(new File("/x/a.cfm").getPath(), new Page() {
                    }));
                    ExecutionLog log = (ExecutionLog) Hook.log(pc, ProbesRequestsTest.class.getClassLoader());
                    log.start(1, "s"); // the first statement of the request binds it to this thread
                    go.await();
                    for (int i = 0; i < n; i++) {
                        Probes.i1(i & 1, id, 153); // IFEQ: taken when 0
                    }
                    ids.add(Coverage.currentRequest());
                    log.release();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            all.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : all) {
            th.join();
        }
        long total = 0;
        for (int t = 0; t < threads; t++) {
            total += rounds + t * 100L;
        }
        long fall = 0;
        long taken = 0;
        List<Long> per = new ArrayList<>();
        for (String r : ids) {
            long f = Requests.view(r).jump(id, false);
            long k = Requests.view(r).jump(id, true);
            per.add(f + k);
            fall += f;
            taken += k;
        }
        per.sort(null);
        for (int t = 0; t < threads; t++) {
            assertEquals(rounds + t * 100L, per.get(t)); // exact, each in its own request
        }
        assertEquals(total, fall + taken);
        // folded into the global counters when the requests ended
        assertEquals(total, Probes.hits(id, false) + Probes.hits(id, true));
    }

    @Test
    void aCountThatWritesItsCellBackAfterARequestWasAddedDoesNotEraseIt() {
        ClassLoader loader = new URLClassLoader(new URL[0], null);
        Probes.begin(loader, "late$cf");
        int id = Probes.add(loader, "late$cf", "m", 1, 153);
        Coverage.start();
        Coverage.perRequestAuto(true);
        ExecutionLog log = (ExecutionLog) Hook.log(new PageContext(new PageSource(new File("/x/a.cfm").getPath(), new Page() {
        })), ProbesRequestsTest.class.getClassLoader());
        log.start(1, "s");
        for (int i = 0; i < 5; i++) {
            Probes.i1(0, id, 153);
        }
        long read = Probes.liveCell(id, true); // another thread is in count(): it has read the cell
        log.release(); // the request ends and its five jumps are added
        Probes.liveCell(id, true, read + 1); // that thread writes back
        assertEquals(6, Probes.hits(id, true));
        Coverage.start();
        assertEquals(0, Probes.hits(id, true));
    }
}
