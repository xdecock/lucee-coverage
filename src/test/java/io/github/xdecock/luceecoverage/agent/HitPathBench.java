package io.github.xdecock.luceecoverage.agent;

import java.util.Arrays;

import io.github.xdecock.luceecoverage.Coverage;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Not a test: the cost of one hit through the execution log the agent gives Lucee, against the stand-ins of Lucee's classes.
 * {@code gradle testClasses && java -cp build/classes/java/main:build/classes/java/test io.github.xdecock.luceecoverage.agent.HitPathBench}.
 * Compare two builds one after the other (an idle machine, a few runs each): it measures the hook, not Lucee.
 */
public final class HitPathBench {
    public static void main(String[] args) throws Exception {
        PageSource source = new PageSource("/tmp/bench/a.cfc", new lucee.runtime.Page() {});
        ExecutionLog log = (ExecutionLog) Hook.log(new PageContext(source), HitPathBench.class.getClassLoader());
        int[] positions = {10, 20, 30, 40, 50, 60, 70, 80};
        String[] ids = {"1", "2", "3", "4", "5", "6", "7", "8"};
        Coverage.start();
        long[] rounds = new long[15];
        int n = 4_000_000;
        for (int r = 0; r < rounds.length; r++) {
            long t = System.nanoTime();
            for (int i = 0; i < n; i++) {
                int k = i & 7;
                log.start(positions[k], ids[k]);
            }
            rounds[r] = (System.nanoTime() - t) / n;
        }
        Arrays.sort(rounds);
        System.out.println("ns per hit: min " + rounds[0] + ", median " + rounds[rounds.length / 2]);
    }
}
