package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.agent.Hook;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/** A request that starts a new capture while it runs (Coverage.start()): what it runs afterwards belongs to the new capture. */
class RestartTest {

    @AfterEach
    void reset() {
        Coverage.perRequestAuto(false);
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
    }

    private static long count(String path, int position) {
        Map<Integer, LongAdder> hits = Recorder.hitsOf(Recorder.canonical(path));
        return hits == null || !hits.containsKey(position) ? 0 : hits.get(position).sum();
    }

    @Test
    void theStatementsOfTheRequestThatStartsACaptureGoToIt() {
        String path = new File("/x/restart.cfm").getPath();
        PageContext pc = new PageContext(new PageSource(path, new Page() {
        }));
        ExecutionLog log = (ExecutionLog) Hook.log(pc, RestartTest.class.getClassLoader());
        Coverage.start();
        Coverage.perRequestAuto(true);
        log.start(1, "a"); // binds the request to this thread
        Coverage.start();
        log.start(2, "b");

        assertEquals("", Coverage.currentRequest());
        Coverage.stop();
        assertEquals(1, count(path, 2), "what ran after start() is in the capture it started");
        assertEquals(0, count(path, 1));
        log.release();
    }
}
