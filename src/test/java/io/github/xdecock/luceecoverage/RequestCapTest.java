package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import io.github.xdecock.luceecoverage.RequestTasksTest.Box;
import io.github.xdecock.luceecoverage.RequestTasksTest.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The budget of a request's report when its tasks together run more statements than it keeps. */
class RequestCapTest {

    private static final String A = "/app/a.cfm";
    private static final String B = "/app/b.cfm";

    @BeforeEach
    void budgetOfTwo() {
        System.setProperty("lucee.coverage.maxRequestEntries", "2");
        clean();
    }

    @AfterEach
    void unset() {
        System.clearProperty("lucee.coverage.maxRequestEntries");
        clean();
    }

    private static void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    /** Two tasks of one request, each within its budget, ended in the given order; what the report then says. */
    private static String report(boolean firstEndsFirst) {
        clean();
        Page parent = new Page();
        Requests.begin("r", parent);
        Box one = new Box((Box) parent.getExecutionLog());
        Box two = new Box((Box) parent.getExecutionLog());
        Requests.Part p1 = Requests.attach(one);
        Requests.Part p2 = Requests.attach(two);
        p1.cell(B, 1).inc();
        p1.cell(B, 2).inc();
        p2.cell(A, 1).inc();
        p2.cell(B, 2).inc();
        for (Box task : firstEndsFirst ? List.of(one, two) : List.of(two, one)) {
            Requests.released(task);
        }
        Requests.end("r");
        Requests.View view = Requests.view("r");
        Map<String, Map<Integer, Long>> out = new TreeMap<>();
        out.put(A, view.byPath(A));
        out.put(B, view.byPath(B));
        return out + " dropped " + view.dropped() + " entries " + view.entries();
    }

    @Test
    void theReportDoesNotDependOnWhichTaskEndsFirst() {
        assertEquals(report(true), report(false));
    }

    @Test
    void theReportKeepsTheSmallestStatementsAndCountsTheRestAsDropped() {
        String expected = "{/app/a.cfm={1=1}, /app/b.cfm={1=1}} dropped 2 entries 2";
        assertEquals(expected, report(true));
        assertEquals(expected, report(false));
    }

    @Test
    void anyOrderOfTheTasksGivesOneReport() {
        System.setProperty("lucee.coverage.maxRequestEntries", "5");
        Random random = new Random(1);
        List<Integer> order = new ArrayList<>(List.of(0, 1, 2, 3, 4, 5));
        String first = null;
        for (int run = 0; run < 50; run++) {
            clean();
            Page parent = new Page();
            Requests.begin("r", parent);
            List<Box> tasks = new ArrayList<>();
            for (int t = 0; t < 6; t++) {
                Box task = new Box((Box) parent.getExecutionLog());
                Requests.Part part = Requests.attach(task);
                // overlapping, each within the budget
                for (int s = 0; s < 4; s++) {
                    part.cell((t + s) % 3 == 0 ? A : B, (t * 3 + s * 2) % 11).inc();
                }
                tasks.add(task);
            }
            Collections.shuffle(order, random);
            order.forEach(t -> Requests.released(tasks.get(t)));
            Requests.end("r");
            Requests.View view = Requests.view("r");
            long kept = view.byPath(A).values().stream().mapToLong(Long::longValue).sum()
                + view.byPath(B).values().stream().mapToLong(Long::longValue).sum();
            assertEquals(24, kept + view.dropped(), "every hit is kept or counted as dropped");
            assertEquals(5, view.entries());
            String report = view.byPath(A) + " " + view.byPath(B) + " " + view.dropped();
            if (first == null) {
                first = report;
            }
            assertEquals(first, report, "order " + order);
        }
    }

    @Test
    void aRecompiledFileLeavesNothingToEvict() {
        Page parent = new Page();
        Requests.begin("r", parent);
        Box one = new Box((Box) parent.getExecutionLog());
        Box two = new Box((Box) parent.getExecutionLog());
        Box three = new Box((Box) parent.getExecutionLog());
        Requests.attach(one).cell(A, 1).inc();
        Requests.current().cell(A, 2).inc();
        Requests.attach(two).cell(A, 3).inc();
        Requests.released(one);
        Requests.released(two); // the report is full and has turned one away
        Recorder.state().forget(A, List.of());
        Requests.Part late = Requests.attach(three);
        late.cell(B, 1).inc();
        late.cell(B, 2).inc();
        Requests.released(three);
        Requests.end("r");
        assertEquals("{1=1, 2=1}", Requests.view("r").byPath(B).toString());
        assertEquals(2, Requests.view("r").entries());
    }

    @Test
    void theGlobalCountersKeepEveryHitOfTheTasks() {
        report(true);
        assertEquals(2, Recorder.state().counter(B, 2).sum());
        assertEquals(0, Recorder.state().dropped());
    }
}
