package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.list;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/**
 * A generated source that is one long line: a chain of {@code &&} holds in each node the ones before it, and reading the line again for each of
 * them (its comments, its extent, its brackets) makes the analysis quadratic. The limit is far above what it takes and far below that.
 */
class LargeSourceTest {

    private static final int OPERANDS = 1200;

    private static Map<String, Object> ranged(Map<String, Object> node, int from, int to) {
        return at(node, 1, from, from, 1, to, to);
    }

    @Test
    void aLongChainOnOneLineIsAnalysedInLinearTime() throws InterruptedException {
        StringBuilder source = new StringBuilder("if (");
        Map<String, Object> chain = null;
        int start = source.length();
        for (int i = 0; i < OPERANDS; i++) {
            if (i > 0) {
                source.append(" && ");
            }
            String name = "operand" + i + "x".repeat(800);
            int from = source.length();
            source.append(name);
            Map<String, Object> operand = ranged(node("Identifier", "name", name), from, source.length());
            chain = chain == null ? operand : ranged(node("BinaryExpression", "operator", "AND", "left", chain, "right", operand), start, source.length());
        }
        source.append(") { x = 1; } // end");
        Map<String, Object> ast = program(ranged(node("IfStatement", "test", chain, "consequent", node("BlockStatement", "body", list())), 0, source.length()));
        String text = source.toString();
        // the walk goes down the chain by recursion: a thread with room for that, abandoned (daemon) when it is too slow
        AtomicReference<Object> result = new AtomicReference<>();
        Thread walk = new Thread(null, () -> {
            try {
                Expressions.find(ast, null, text);
                result.set(Decisions.find(ast, java.util.Set.of(), null, text, true).size());
            } catch (Throwable t) {
                result.set(t);
            }
        }, "large-source", 256L << 20);
        walk.setDaemon(true);
        walk.start();
        walk.join(20_000);
        assertFalse(walk.isAlive(), "not done in 20 s");
        assertEquals(1, result.get());
    }
}
