package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

/** The probes run once per JVM: a second call hands back what the first kept, concurrent first calls share one run. */
class ProbeOnceTest {

    @Test
    void aForcedRunDoesNotReplaceTheAnswerOfTheFirst() {
        ExecQuirks.forget();
        try {
            Map<String, Object> first = ExecQuirks.unknown("first");
            ExecQuirks.remember(first, true);
            ExecQuirks.remember(ExecQuirks.unknown("forced"), false);
            assertSame(first, ExecQuirks.cached());
        } finally {
            ExecQuirks.forget();
        }
    }

    @Test
    void astQuirksIsComputedOnceWhateverTheCallers() throws Exception {
        // the key is the class loader of the hint: a class of this project has one (the answer, "no parser" here, is kept like any other)
        Class<?> hint = ProbeOnceTest.class;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Map<String, Object>>> answers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Callable<Map<String, Object>> call = () -> BranchAnalysis.astQuirks(hint);
                answers.add(pool.submit(call));
            }
            Map<String, Object> first = answers.get(0).get();
            assertNotNull(first);
            for (Future<Map<String, Object>> answer : answers) {
                assertSame(first, answer.get(), "concurrent first calls share one answer");
            }
            assertSame(first, BranchAnalysis.astQuirks(hint), "a later call repeats nothing");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theProbeLockIsOneAtATime() throws Exception {
        assertTrue(ExecQuirks.lock(1000));
        AtomicBoolean other = new AtomicBoolean(true);
        Thread t = new Thread(() -> other.set(ExecQuirks.lock(50)));
        t.start();
        t.join();
        assertFalse(other.get(), "a second thread must wait, and give up after its time");
        ExecQuirks.unlock();
        Thread u = new Thread(() -> {
            other.set(ExecQuirks.lock(1000));
            ExecQuirks.unlock();
        });
        u.start();
        u.join();
        assertTrue(other.get(), "once released, another thread gets it");
        ExecQuirks.unlock(); // not held: no error
    }
}
