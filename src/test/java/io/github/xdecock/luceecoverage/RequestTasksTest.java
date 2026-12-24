package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The tasks a request starts (cfthread, a parallel loop): logs of their own that join its request. */
class RequestTasksTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    @Test
    void twoTasksAttachingAtOnceThroughAParentWithoutAPartShareOneRequest() throws Exception {
        Coverage.perRequestAuto(true);
        CountDownLatch both = new CountDownLatch(2);
        Box parent = new Box(null) {
            @Override
            public Requests.Part requestPart() {
                Requests.Part p = super.requestPart();
                if (p == null) { // hold both tasks between the read and the write, when the code lets them both in
                    both.countDown();
                    try {
                        both.await(500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return p;
            }
        };
        Box one = new Box(parent);
        Box two = new Box(parent);
        Thread a = new Thread(() -> Requests.attach(one));
        Thread b = new Thread(() -> Requests.attach(two));
        a.start();
        b.start();
        a.join();
        b.join();
        assertEquals(1, Requests.ids().size(), "requests: " + Requests.ids());
        Requests.released(one);
        Requests.released(two);
        Requests.released(parent);
        assertEquals(0, Requests.running(), "no part is left orphaned");
    }

    /** A log: where its part is kept, and its parent's log. */
    static class Box implements Requests.Holder {
        private final Requests.Holder parent;
        private volatile Requests.Part part;

        Box(Requests.Holder parent) {
            this.parent = parent;
        }

        @Override
        public Requests.Part requestPart() {
            return part;
        }

        @Override
        public void requestPart(Requests.Part p) {
            part = p;
        }

        @Override
        public Requests.Holder parentHolder() {
            return parent;
        }
    }
}
