package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Requests made while start() runs: none may be listed by the new capture and record into the one it replaced. */
class RequestStartRaceTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    /** A race, so tried many times: it cannot fail by chance, only miss. */
    @Test
    void aRequestMadeWhileStartRunsIsNotListedForTheCaptureBefore() throws Exception {
        Coverage.perRequestAuto(true);
        AtomicBoolean stop = new AtomicBoolean();
        Queue<Requests.Part> made = new ConcurrentLinkedQueue<>();
        Thread automatic = new Thread(() -> {
            while (!stop.get()) {
                if (made.size() < 64) {
                    made.add(Requests.attach(new RequestTasksTest.Box(null)));
                }
            }
        });
        Thread explicit = new Thread(() -> {
            for (int i = 0; !stop.get(); i++) {
                if (made.size() < 64) {
                    Requests.begin("e" + i, new RequestTasksTest.Page());
                    Requests.Part part = Requests.current();
                    if (part != null) { // a start() meanwhile takes it away from its thread
                        made.add(part);
                    }
                }
            }
        });
        automatic.start();
        explicit.start();
        int stale = 0;
        try {
            for (int round = 0; round < 20_000 && stale == 0; round++) {
                made.clear();
                Coverage.start();
                Set<String> listed = new HashSet<>(Requests.ids());
                for (Requests.Part part : made) {
                    if (part != null && part.state != Recorder.state() && listed.contains(part.request.id)) {
                        stale++;
                    }
                }
            }
        } finally {
            stop.set(true);
            automatic.join();
            explicit.join();
        }
        assertEquals(0, stale, "requests listed by a capture they do not record into");
    }
}
