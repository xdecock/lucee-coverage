package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** An expression with more than {@link ChainLimit#MAX_CHAIN_OPERATORS} nested logical operators is left out and listed; nothing overflows. */
class ChainLimitTest {

    private static final int MAX = ChainLimit.MAX_CHAIN_OPERATORS;

    private static Map<String, Object> id(int line, int offset) {
        return Nodes.id("a", line, offset, 1);
    }

    // an expression on one line with this many operators: "and" nests to the left, the others to the right
    private static Map<String, Object> chain(String shape, int operators, int line, int offset) {
        Map<String, Object> built = id(line, offset + (shape.equals("and") ? 0 : operators * 4));
        for (int i = 1; i <= operators; i++) {
            Map<String, Object> leaf = id(line, offset + (shape.equals("and") ? i : operators - i) * 4);
            Map<String, Object> node;
            if (shape.equals("ternary")) {
                node = node("ConditionalExpression", "test", leaf, "consequent", id(line, offset + (operators - i) * 4 + 1), "alternate", built);
            } else {
                node = node("BinaryExpression", "operator", shape.equals("elvis") ? "ELVIS" : "AND",
                    "left", shape.equals("and") ? built : leaf, "right", shape.equals("and") ? leaf : built);
            }
            int from = offset + (shape.equals("and") ? 0 : (operators - i) * 4);
            int to = offset + (shape.equals("and") ? i : operators) * 4 + 1;
            built = at(node, line, from, from, line, to, to);
        }
        return built;
    }

    private static Map<String, Object> statement(Map<String, Object> expression, int line, int offset, int end) {
        return at(node("ExpressionStatement", "expression", expression), line, offset, offset, line, end, end);
    }

    // line 1: the chain; line 2: a && a
    private static Map<String, Object> source(String shape, int operators) {
        int end = operators * 4 + 2;
        return program(statement(chain(shape, operators, 1, 0), 1, 0, end), statement(chain("and", 1, 2, end + 1), 2, end + 1, end + 8));
    }

    private static Map<String, Object> jump(int line) {
        Map<String, Object> jump = new HashMap<>();
        jump.put("line", line);
        jump.put("opcode", 153);
        jump.put("fall", 1L);
        jump.put("taken", 1L);
        return jump;
    }

    private static Expressions.Counted count(Map<String, Object> program, int jumpsOfLine1, int opcode) {
        List<Map<String, Object>> jumps = new ArrayList<>();
        for (int i = 0; i < jumpsOfLine1; i++) {
            Map<String, Object> jump = jump(1);
            jump.put("opcode", opcode);
            jumps.add(jump);
        }
        jumps.add(jump(2));
        jumps.add(jump(2));
        String text = String.join("", Collections.nCopies(1000, "a && "));
        return Expressions.count(Expressions.find(program, null, text + text), jumps);
    }

    @ParameterizedTest
    @ValueSource(strings = {"and", "ternary", "elvis", "paren"})
    void theLimitIsMeasuredAndOneMoreIsNot(String shape) {
        int each = shape.equals("and") || shape.equals("paren") ? 2 : 1; // jumps and decisions for one operator
        int opcode = shape.equals("elvis") ? 198 : 153;

        Expressions.Counted at = count(source(shape, MAX), MAX * each, opcode);
        assertTrue(at.unmeasured.isEmpty(), at.unmeasured.toString());
        assertEquals(MAX * each + 2, at.decisions.size());

        Expressions.Counted over = count(source(shape, MAX + 1), (MAX + 1) * each, opcode);
        assertEquals(1, over.unmeasured.size());
        assertEquals(1, over.unmeasured.get(0).get("line"));
        assertEquals("expression-too-long", over.unmeasured.get(0).get("reason"));
        assertEquals(2, over.decisions.size(), "the statement next to it is measured");
    }

    @ParameterizedTest
    @ValueSource(strings = {"and", "ternary", "elvis", "paren"})
    void aHugeChainDoesNotOverflow(String shape) throws Exception {
        // as the engine's tree comes in: copied into maps and lists
        Object copy = Ast.convert(source(shape, 100_000));
        Throwable[] failure = {null};
        Thread thread = new Thread(null, () -> {
            assertTrue(Decisions.find(copy, Collections.<Integer>emptySet()).isEmpty());
            assertTrue(StringExpressions.lines(copy).isEmpty());
            assertTrue(LoggedStatements.has(copy, true));
            Expressions.Counted counted = count(Ast.map(copy), 7, 153);
            assertEquals("expression-too-long", counted.unmeasured.get(0).get("reason"));
            assertEquals(2, counted.decisions.size());
        }, "small-stack", 256 * 1024);
        thread.setUncaughtExceptionHandler((t, e) -> failure[0] = e);
        thread.start();
        thread.join(60_000);
        org.junit.jupiter.api.Assertions.assertFalse(thread.isAlive(), "the analysis did not end in 60 s");
        assertEquals(null, failure[0]);
    }

    @Test
    void theTestOfAnIfKeepsItsDecision() {
        Map<String, Object> ifStatement = at(node("IfStatement", "test", chain("and", MAX + 1, 1, 4),
            "consequent", node("BlockStatement", "body", Nodes.list(statement(id(2, 2000), 2, 2000, 2002)))), 1, 0, 0, 3, 1, 2010);
        Map<String, Object> program = program(ifStatement);

        List<Decisions.Decision> decisions = Decisions.find(program, Collections.singleton(2000));

        assertEquals(1, decisions.size());
        assertEquals("if", decisions.get(0).kind);
        assertEquals(Integer.valueOf(2000), decisions.get(0).arms.get(0).offset);
    }

    // x = a && ... && function() { if (a) { a; } };   over the limit: the expression is not measured, the if of the closure is a decision
    @Test
    void aClosureInsideAnExpressionOverTheLimitKeepsItsDecisions() {
        Map<String, Object> ifStatement = at(node("IfStatement", "test", id(1, 9000),
            "consequent", node("BlockStatement", "body", Nodes.list(statement(id(1, 9010), 1, 9010, 9012)))), 1, 8990, 8990, 1, 9020, 9020);
        Map<String, Object> closure = at(node("FunctionExpression", "body", node("BlockStatement", "body", Nodes.list(ifStatement))), 1, 8900, 8900, 1, 9030, 9030);
        Map<String, Object> expression = node("BinaryExpression", "operator", "AND", "left", chain("and", MAX + 1, 1, 0), "right", closure);
        Map<String, Object> program = program(statement(at(expression, 1, 0, 0, 1, 9031, 9031), 1, 0, 9032));

        assertEquals(1, Decisions.find(program, Collections.singleton(9010)).size());
        Map<String, Object> component = program(node("CFMLTag", "name", "component",
            "body", node("BlockStatement", "body", Nodes.list(program.get("body")))));
        assertTrue(LoggedStatements.has(component));
    }
}
