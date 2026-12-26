package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A request ended by another thread while its own is still counting jumps. */
class EndedElsewhereTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    @Test
    void everyJumpThePartAcceptedIsInItsReport() throws InterruptedException {
        AtomicLong accepted = new AtomicLong();
        Requests.Part[] part = new Requests.Part[1];
        java.util.concurrent.CountDownLatch counting = new java.util.concurrent.CountDownLatch(1);
        Thread writer = new Thread(() -> {
            Requests.begin("r", new RequestTasksTest.Page());
            Requests.Part p = Requests.current();
            for (int i = 0; i < 50_000; i++) { // the merge of these takes a while
                p.cell("/app/user.cfm", i).inc();
            }
            part[0] = p;
            long n = 0;
            while (p.jump(5, true)) {
                if (++n == 1_000_000) {
                    counting.countDown();
                }
            }
            accepted.set(n);
        });
        writer.start();
        counting.await();
        Requests.end("r");
        writer.join();
        long lost = accepted.get() - part[0].request.report.jumpCount(5, true);
        assertTrue(lost <= 1, "only the jump in progress may be missed, lost " + lost);
    }

    /** As the log does for a statement: ask whether the part is over, then count in it. */
    @Test
    void everyStatementThePartAcceptedIsInItsReport() throws InterruptedException {
        AtomicLong accepted = new AtomicLong();
        Requests.Part[] part = new Requests.Part[1];
        java.util.concurrent.CountDownLatch counting = new java.util.concurrent.CountDownLatch(1);
        Thread writer = new Thread(() -> {
            Requests.begin("r", new RequestTasksTest.Page());
            Requests.Part p = Requests.current();
            for (int i = 1; i <= 50_000; i++) { // the merge of these takes a while
                p.cell("/app/user.cfm", i).inc();
            }
            Requests.Cell cell = p.cell("/app/user.cfm", 0);
            part[0] = p;
            long n = 0;
            while (!p.isEnded()) {
                cell.inc();
                if (++n == 1_000_000) {
                    counting.countDown();
                }
            }
            accepted.set(n);
        });
        writer.start();
        counting.await();
        Requests.end("r");
        writer.join();
        long lost = accepted.get() - part[0].request.report.byPath.get("/app/user.cfm").get(0).get();
        assertTrue(lost <= 1, "only the statement in progress may be missed, lost " + lost);
    }
}
