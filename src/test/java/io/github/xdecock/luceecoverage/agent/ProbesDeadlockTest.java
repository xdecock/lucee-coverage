package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Coverage;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * A reader of a request's jumps and the end of that request's part take the request's lock and the lock of {@link Probes}: in one order only.
 * A class of its own with no {@code @AfterEach}: after a deadlock any call that takes the lock would hang the run instead of failing it.
 */
class ProbesDeadlockTest {

    @Test
    void readingARequestsJumpsWhileItEndsDoesNotDeadlock() throws Exception {
        String name = ProbesDeadlockTest.class.getName();
        ClassLoader loader = ProbesDeadlockTest.class.getClassLoader();
        Probes.begin(loader, name);
        for (int i = 0; i < 2000; i++) {
            Probes.add(loader, name, "m", i, 153);
        }
        Coverage.start();
        Coverage.perRequestAuto(true);
        AtomicReference<String> current = new AtomicReference<>("");
        AtomicBoolean done = new AtomicBoolean();
        Thread reader = new Thread(() -> {
            while (!done.get()) {
                Coverage.jumps(ProbesDeadlockTest.class, current.get());
            }
        });
        Thread writer = new Thread(() -> {
            try {
                for (int i = 0; i < 3000 && !done.get(); i++) {
                    PageContext pc = new PageContext(new PageSource(new File("/x/a.cfm").getPath(), new Page() {
                    }));
                    ExecutionLog log = (ExecutionLog) Hook.log(pc, ProbesDeadlockTest.class.getClassLoader());
                    log.start(1, "s");
                    String id = Coverage.currentRequest();
                    current.set(id);
                    Thread.yield();
                    log.release();
                    Coverage.releaseRequest(id);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                done.set(true);
            }
        });
        reader.setDaemon(true); // a deadlocked pair cannot be stopped: the JVM must still be able to leave
        writer.setDaemon(true);
        reader.start();
        writer.start();
        long end = System.nanoTime() + 60_000_000_000L;
        while (writer.isAlive() && System.nanoTime() < end) {
            assertNull(ManagementFactory.getThreadMXBean().findDeadlockedThreads(), "deadlock between the reader and the end of a request");
            writer.join(100);
        }
        boolean stuck = writer.isAlive();
        done.set(true);
        assertFalse(stuck, "the writer did not finish");
        reader.join(10_000);
        Coverage.perRequestAuto(false);
        Coverage.stop();
        Coverage.start();
        Coverage.stop();
    }
}
