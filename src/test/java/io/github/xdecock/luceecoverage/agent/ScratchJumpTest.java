package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/** A scratch request (a probe of ours) opens the gate of the jumps for its own thread: nobody else's counts while nothing records. */
class ScratchJumpTest {

    @AfterEach
    void reset() {
        Coverage.perRequestAuto(false);
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
    }

    private static ExecutionLog log(String path) {
        PageContext pc = new PageContext(new PageSource(new File(path).getPath(), new Page() {
        }));
        return (ExecutionLog) Hook.log(pc, ScratchJumpTest.class.getClassLoader());
    }

    @Test
    void aRequestStillOpenAfterStopCountsNoJumpWhileAnotherThreadHasAScratchOpen() throws Exception {
        ClassLoader loader = new URLClassLoader(new URL[0], null);
        Probes.begin(loader, "scratchjump$cf");
        int id = Probes.add(loader, "scratchjump$cf", "m", 1, 153);
        Coverage.start();
        Coverage.perRequestAuto(true);
        ExecutionLog request = log("/x/a.cfm");
        request.start(1, "s"); // binds the request to this thread
        String requestId = Coverage.currentRequest();
        Probes.i1(0, id, 153);
        assertEquals(1, Requests.view(requestId).jump(id, false) + Requests.view(requestId).jump(id, true), "the request counts its jumps while recording");
        Coverage.stop();

        PageContext other = new PageContext(new PageSource(new File("/x/probe.cfm").getPath(), new Page() {
        }));
        other.setExecutionLog((ExecutionLog) Hook.log(other, ScratchJumpTest.class.getClassLoader()));
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread probe = new Thread(() -> {
            try (Requests.Scratch scratch = Requests.scratch(other)) {
                opened.countDown();
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        probe.start();
        try {
            assertTrue(opened.await(30, TimeUnit.SECONDS), "the scratch request did not open");
            Probes.i1(0, id, 153);
        } finally {
            done.countDown();
            probe.join(30_000);
        }

        assertEquals(1, Requests.view(requestId).jump(id, false) + Requests.view(requestId).jump(id, true), "a jump was counted after stop()");
        request.release();
    }
}
