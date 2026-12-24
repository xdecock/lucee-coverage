package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.list;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ExpressionsTest {

    private static Map<String, Object> jump(int line, int opcode, long fall, long taken) {
        Map<String, Object> jump = new HashMap<>();
        jump.put("line", line);
        jump.put("opcode", opcode);
        jump.put("fall", fall);
        jump.put("taken", taken);
        return jump;
    }

    // line 1: x = a ? 1 : 2;   (one statement, one ternary)
    private static Map<String, Object> ternaryProgram() {
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("a", 1, 4, 1),
            "consequent", Nodes.id("b", 1, 8, 1), "alternate", Nodes.id("c", 1, 12, 1)), 1, 4, 4, 1, 13, 13);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", ternary), 1, 0, 0, 1, 13, 13);
        return program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 14, 14));
    }

    @Test
    void aTernaryIsOneDecisionOfTheJumpOnItsLine() {
        Expressions.Expected expected = Expressions.find(ternaryProgram(), null, "x = a ? b : c;\n");
        // IFEQ (153) jumps when the test is false: 3 times it fell through (true), 1 it was taken (false)
        Expressions.Counted counted = Expressions.count(expected, list(jump(1, 153, 3L, 1L)).stream().map(o -> {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
            return m;
        }).collect(java.util.stream.Collectors.toList()));
        assertEquals(1, counted.decisions.size());
        Map<String, Object> d = counted.decisions.get(0);
        assertEquals("ternary", d.get("kind"));
        assertEquals(4L, d.get("reached"));
        List<?> arms = (List<?>) d.get("arms");
        assertEquals("then", ((Map<?, ?>) arms.get(0)).get("label"));
        assertEquals(3L, ((Map<?, ?>) arms.get(0)).get("hits"));
        assertEquals(1L, ((Map<?, ?>) arms.get(1)).get("hits"));
        assertEquals(2, ((List<?>) d.get("spans")).size(), "the then and else parts are in the source");
        assertTrue(counted.unmeasured.isEmpty());
    }

    private static Map<String, Object> asMap(Object o) {
        @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
        return m;
    }

    @Test
    void theSpansOfATernaryNameTheArmTheyAreEvaluatedFor() {
        Expressions.Expected expected = Expressions.find(ternaryProgram(), null, "x = a ? b : c;\n");
        Expressions.Counted counted = Expressions.count(expected, Collections.singletonList(jump(1, 153, 3L, 1L)));
        List<?> spans = (List<?>) counted.decisions.get(0).get("spans");
        assertEquals("then", asMap(spans.get(0)).get("arm"));
        assertEquals(3L, asMap(spans.get(0)).get("hits"), "as often as the arm");
        assertEquals("else", asMap(spans.get(1)).get("arm"));
        assertEquals(1L, asMap(spans.get(1)).get("hits"));
    }

    @Test
    void theTestedOperandOfAndHasNoArm() {
        // x = a && b;  the span is the operand tested: it is evaluated whatever the outcome
        Map<String, Object> and = at(node("BinaryExpression", "operator", "AND", "left", Nodes.id("a", 1, 4, 1), "right", Nodes.id("b", 1, 9, 1)), 1, 4, 4, 1, 10, 10);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", and), 1, 0, 0, 1, 10, 10);
        Map<String, Object> program = program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 11, 11));
        Expressions.Expected expected = Expressions.find(program, null, "x = a && b;\n");
        Expressions.Counted counted = Expressions.count(expected, Arrays.asList(jump(1, 153, 2L, 1L), jump(1, 153, 1L, 1L)));
        assertEquals(2, counted.decisions.size());
        for (Map<String, Object> decision : counted.decisions) {
            List<?> spans = (List<?>) decision.get("spans");
            assertEquals(1, spans.size());
            assertFalse(asMap(spans.get(0)).containsKey("arm"));
        }
    }

    @Test
    void onlyTheRightSideOfElvisIsAnArm() {
        Map<String, Object> elvis = at(node("BinaryExpression", "operator", "ELVIS", "left", Nodes.id("a", 1, 4, 1), "right", Nodes.id("b", 1, 9, 1)), 1, 4, 4, 1, 10, 10);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", elvis), 1, 0, 0, 1, 10, 10);
        Map<String, Object> program = program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 11, 11));
        Expressions.Expected expected = Expressions.find(program, null, "x = a ?: b;\n");
        // IFNULL (198) jumps when the left side is null: 3 times it was there, 2 times it was not
        Expressions.Counted counted = Expressions.count(expected, Collections.singletonList(jump(1, 198, 3L, 2L)));
        List<?> spans = (List<?>) counted.decisions.get(0).get("spans");
        assertEquals(2, spans.size());
        assertFalse(asMap(spans.get(0)).containsKey("arm"), "the left side is tested whatever the outcome");
        assertEquals(5L, asMap(spans.get(0)).get("hits"));
        assertEquals("right", asMap(spans.get(1)).get("arm"));
        assertEquals(2L, asMap(spans.get(1)).get("hits"));
    }

    @Test
    void aLineWithAnotherNumberOfJumpsIsNotMeasured() {
        Expressions.Expected expected = Expressions.find(ternaryProgram(), null, "x = a ? b : c;\n");
        List<Map<String, Object>> two = new ArrayList<>();
        two.add(jump(1, 153, 1L, 1L));
        two.add(jump(1, 153, 1L, 1L));
        Expressions.Counted counted = Expressions.count(expected, two);
        assertTrue(counted.decisions.isEmpty());
        assertEquals(1, counted.unmeasured.size());
        assertEquals(1, counted.unmeasured.get(0).get("expected"));
        assertEquals(2, counted.unmeasured.get(0).get("actual"));
    }

    @Test
    void anOpcodeThatIsNotAJumpOnABooleanIsNotMeasured() {
        Expressions.Expected expected = Expressions.find(ternaryProgram(), null, "x = a ? b : c;\n");
        List<Map<String, Object>> one = new ArrayList<>();
        one.add(jump(1, 198, 1L, 1L));
        Expressions.Counted counted = Expressions.count(expected, one);
        assertTrue(counted.decisions.isEmpty());
        assertEquals(1, counted.unmeasured.size());
    }

    @Test
    void anOperandOfAndIsADecisionAndACompareIsNot() {
        // x = a && b > 1;  jumps in code order: a (test), the compare b > 1 (value), then the test of b > 1
        Map<String, Object> compare = at(node("BinaryExpression", "operator", "GT", "left", Nodes.id("b", 1, 9, 1), "right", at(node("NumericLiteral"), 1, 13)), 1, 9, 9, 1, 14, 14);
        Map<String, Object> and = at(node("BinaryExpression", "operator", "AND", "left", Nodes.id("a", 1, 4, 1), "right", compare), 1, 4, 4, 1, 14, 14);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", and), 1, 0, 0, 1, 14, 14);
        Map<String, Object> program = program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 15, 15));
        Expressions.Expected expected = Expressions.find(program, null, "x = a && b > 1;\n");
        List<Map<String, Object>> jumps = new ArrayList<>();
        jumps.add(jump(1, 153, 2L, 1L)); // a
        jumps.add(jump(1, 153, 1L, 1L)); // the compare's own jump (not a decision)
        jumps.add(jump(1, 153, 1L, 0L)); // the test of the right operand
        Expressions.Counted counted = Expressions.count(expected, jumps);
        assertEquals(2, counted.decisions.size());
        assertEquals("and", counted.decisions.get(0).get("kind"));
        assertEquals("left true", ((Map<?, ?>) ((List<?>) counted.decisions.get(0).get("arms")).get(0)).get("label"));
        assertEquals("right false", ((Map<?, ?>) ((List<?>) counted.decisions.get(1).get("arms")).get(1)).get("label"));
    }

    @Test
    void aStatementOutsideAnyLineHasNoOwner() {
        // a jump on a line that no statement holds is left out, never matched with another statement
        Expressions.Expected expected = Expressions.find(ternaryProgram(), null, "x = a ? b : c;\n");
        List<Map<String, Object>> far = new ArrayList<>();
        far.add(jump(9, 153, 1L, 1L));
        Expressions.Counted counted = Expressions.count(expected, far);
        assertEquals(1, counted.unmeasured.size());
        assertEquals(0, counted.unmeasured.get(0).get("actual"));
    }


    // x = [f() ?: d, p ? q : r];   the left of the ?: is a call, not a variable
    private static Expressions.Expected elvisOfACallThenATernary() {
        Map<String, Object> call = at(node("CallExpression", "callee", Nodes.id("f", 1, 5, 1), "arguments", list()), 1, 5, 5, 1, 8, 8);
        Map<String, Object> elvis = at(node("BinaryExpression", "operator", "ELVIS", "left", call, "right", Nodes.id("d", 1, 12, 1)), 1, 5, 5, 1, 13, 13);
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("p", 1, 15, 1),
            "consequent", Nodes.id("q", 1, 19, 1), "alternate", Nodes.id("r", 1, 23, 1)), 1, 15, 15, 1, 24, 24);
        Map<String, Object> array = at(node("ArrayExpression", "elements", list(elvis, ternary)), 1, 4, 4, 1, 25, 25);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", array), 1, 0, 0, 1, 25, 25);
        return Expressions.find(program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 26, 26)), null, "x = [f() ?: d, p ? q : r];\n");
    }

    private static Map<String, Object> jump(String method, int opcode, long fall, long taken) {
        Map<String, Object> jump = jump(1, opcode, fall, taken);
        jump.put("method", method);
        return jump;
    }

    private static Object reached(Expressions.Counted counted, String kind) {
        return counted.decisions.stream().filter(d -> d.get("kind").equals(kind)).findFirst().get().get("reached");
    }

    @Test
    void theElvisOfACallIsListedAfterTheStatementByTheEnginesThatGiveItAMethod() {
        List<Map<String, Object>> jumps = new ArrayList<>();
        jumps.add(jump("udfCall", 153, 1L, 1L));
        jumps.add(jump("el1", 198, 3L, 2L));
        Expressions.Counted counted = Expressions.count(elvisOfACallThenATernary(), jumps);
        assertEquals(2L, reached(counted, "ternary"));
        assertEquals(5L, reached(counted, "elvis"));
    }

    @Test
    void withoutSuchAMethodTheJumpsAreInTheOrderOfTheCode() {
        List<Map<String, Object>> jumps = new ArrayList<>();
        jumps.add(jump("udfCall", 198, 3L, 2L));
        jumps.add(jump("udfCall", 153, 1L, 1L));
        Expressions.Counted counted = Expressions.count(elvisOfACallThenATernary(), jumps);
        assertEquals(5L, reached(counted, "elvis"));
        assertEquals(2L, reached(counted, "ternary"));
    }

    // line 1: x = c ? (a && b) : (d && e);   the alternate of the ternary starts at 'alternateOffset'
    private static Map<String, Object> twoAndsInATernary(int alternateOffset) {
        Map<String, Object> consequent = at(node("BinaryExpression", "operator", "AND", "left", Nodes.id("a", 1, 9, 1), "right", Nodes.id("b", 1, 14, 1)), 1, 9, 9, 1, 15, 15);
        Map<String, Object> alternate = at(node("BinaryExpression", "operator", "AND", "left", Nodes.id("d", 1, 21, 1), "right", Nodes.id("e", 1, 26, 1)), 1, alternateOffset, alternateOffset, 1, 27, 27);
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("c", 1, 4, 1), "consequent", consequent, "alternate", alternate), 1, 4, 4, 1, 28, 28);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", ternary), 1, 0, 0, 1, 28, 28);
        return program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 29, 29));
    }

    private static List<Map<String, Object>> jumps(int n) {
        List<Map<String, Object>> jumps = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            jumps.add(jump(1, 153, 2L, 1L));
        }
        return jumps;
    }

    @Test
    void aTernaryWhoseAlternateIsItsConsequentLeavesTheStatementOut() {
        // Lucee before 7.1.2.130 (LDEV-5977): the alternate starts where the consequent does, so its && would be matched with the wrong source
        Expressions.Expected expected = Expressions.find(twoAndsInATernary(9), null, "x = c ? (a && b) : (d && e);\n");
        for (int n = 1; n <= 6; n++) {
            Expressions.Counted counted = Expressions.count(expected, jumps(n));
            assertTrue(counted.decisions.isEmpty(), n + " jumps: no decision is attributed");
            assertEquals(1, counted.unmeasured.size(), n + " jumps: the line is reported");
        }
    }

    @Test
    void aTernaryWithItsOwnAlternateIsMeasured() {
        Expressions.Expected expected = Expressions.find(twoAndsInATernary(20), null, "x = c ? (a && b) : (d && e);\n");
        boolean measured = false;
        for (int n = 1; n <= 6; n++) {
            measured = measured || !Expressions.count(expected, jumps(n)).decisions.isEmpty();
        }
        assertTrue(measured, "with the real alternate, the number of jumps that matches gives decisions");
    }

    @Test
    void aTernaryWithADuplicatedAlternateAndNoJumpInItsConsequentKeepsItsTest() {
        // x = c ? 1 : 2 on an engine that duplicates: the test of the ternary is right (and has no spans to be wrong)
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("c", 1, 4, 1), "consequent", at(node("NumericLiteral"), 1, 8),
            "alternate", at(node("NumericLiteral"), 1, 8)), 1, 4, 4, 1, 13, 13);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", ternary), 1, 0, 0, 1, 13, 13);
        Map<String, Object> program = program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 14, 14));
        Expressions.Counted counted = Expressions.count(Expressions.find(program, null, "x = c ? 1 : 2;\n"), jumps(1));
        assertEquals(1, counted.decisions.size());
        assertEquals("ternary", counted.decisions.get(0).get("kind"));
        assertTrue(((List<?>) counted.decisions.get(0).get("spans")).isEmpty(), "no span: the alternate is not known");
    }

    // 1: try {
    // 2:     if (c) {
    // 3:         x = a ? b : c;
    // 4:     }
    // 5: } catch (any e) {
    // 6:     y = 1;
    // 7: }
    private static Map<String, Object> tryProgram(boolean compiler) {
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("a", 3, 30, 1),
            "consequent", Nodes.id("b", 3, 34, 1), "alternate", Nodes.id("c", 3, 38, 1)), 3, 30, 30, 3, 39, 39);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 3, 26, 1), "right", ternary), 3, 26, 26, 3, 39, 39);
        Map<String, Object> inner = at(node("ExpressionStatement", "expression", assign), 3, 26, 26, 3, 40, 40);
        // the compiler of Lucee 5.3 to 7.0.0.295 ends an if at the next token after its closing brace (line 5), astFromPath at the brace (line 4)
        Map<String, Object> branch = at(node("IfStatement", "test", Nodes.id("c", 2, 14, 1), "consequent", Nodes.block(inner)), 2, 10, 10, compiler ? 5 : 4, 1, 50);
        Map<String, Object> handler = node("CatchClause", "param", node("any", "name", at(node("Identifier", "name", "e"), 5, 19)),
            "body", Nodes.block(at(node("ExpressionStatement", "expression", node("Identifier", "name", "y")), 6, 60, 60, 6, 66, 66)));
        Map<String, Object> program = program(at(node("TryStatement", "body", Nodes.block(branch), "handlers", list(handler)), 1, 0, 0, 7, 1, 70));
        if (compiler) {
            program.put("compilerTree", true);
        }
        return program;
    }

    /** the lines of the jumps that Lucee adds around a try, in the order the analysis expects them */
    private static List<Integer> tryJumpLines(Expressions.Expected expected) {
        List<Integer> lines = new ArrayList<>();
        for (List<Expressions.Event> events : expected.events.values()) {
            for (Expressions.Event event : events) {
                if ("try".equals(event.kind)) {
                    lines.add(event.line);
                }
            }
        }
        java.util.Collections.sort(lines);
        return lines;
    }

    @Test
    void theJumpAfterATryBodyThatEndsWithAnIfIsOnTheLineOfTheLastStatementInsideIt() {
        Expressions.Expected expected = Expressions.find(tryProgram(false), null, "try {\n if (c) {\n  x = a ? b : c;\n }\n} catch (any e) {\n y = 1;\n}\n");
        assertEquals(list(3, 6, 6), tryJumpLines(expected), "after the body: the line of the statement inside the if; after the handler, two: the line of its last statement");
    }

    @Test
    void theJumpAfterATryBodyThatEndsWithAnIfIsOnTheLineTheCompilerEndsTheIfAtOnTheEnginesBefore7() {
        Expressions.Expected expected = Expressions.find(tryProgram(true), null, "try {\n if (c) {\n  x = a ? b : c;\n }\n} catch (any e) {\n y = 1;\n}\n");
        assertEquals(list(5, 6, 6), tryJumpLines(expected), "after the body: the line the compiler ends the if at, the next token after its brace");
    }

    private static Map<?, ?> condition(Expressions.Counted counted, int decision) {
        return (Map<?, ?>) counted.decisions.get(decision).get("condition");
    }

    private static String slice(String source, Map<?, ?> range) {
        return source.substring(((Number) ((Map<?, ?>) range.get("from")).get("offset")).intValue(), ((Number) ((Map<?, ?>) range.get("to")).get("offset")).intValue());
    }

    @Test
    void theConditionOfAnAndIsTheWholeExpressionOnBothOfItsDecisions() {
        String source = "x = (a) && b;\n";
        Map<String, Object> and = at(node("BinaryExpression", "operator", "AND", "left", Nodes.id("a", 1, 5, 1), "right", Nodes.id("b", 1, 11, 1)), 1, 5, 5, 1, 12, 12);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", and), 1, 0, 0, 1, 12, 12);
        Expressions.Counted counted = Expressions.count(Expressions.find(program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 13, 13)), null, source),
            Arrays.asList(jump(1, 153, 2L, 1L), jump(1, 153, 1L, 1L)));
        assertEquals(2, counted.decisions.size());
        assertEquals("(a) && b", slice(source, condition(counted, 0)), "the brackets of an operand are the operand's");
        assertEquals(condition(counted, 0), condition(counted, 1));
    }

    @Test
    void theConditionOfATernaryAndOfAnElvisIsTheWholeExpression() {
        String ternary = "x = a ? b : c;\n";
        Expressions.Counted counted = Expressions.count(Expressions.find(ternaryProgram(), null, ternary), Collections.singletonList(jump(1, 153, 3L, 1L)));
        assertEquals("a ? b : c", slice(ternary, condition(counted, 0)));
        String source = "x = a ?: b;\n";
        Map<String, Object> elvis = at(node("BinaryExpression", "operator", "ELVIS", "left", Nodes.id("a", 1, 4, 1), "right", Nodes.id("b", 1, 9, 1)), 1, 4, 4, 1, 10, 10);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", elvis), 1, 0, 0, 1, 10, 10);
        Expressions.Counted viaElvis = Expressions.count(Expressions.find(program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 11, 11)), null, source), Collections.singletonList(jump(1, 198, 3L, 2L)));
        assertEquals("a ?: b", slice(source, condition(viaElvis, 0)));
    }

    @Test
    void aTernaryWithNoSpansHasNoCondition() {
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("c", 1, 4, 1), "consequent", at(node("NumericLiteral"), 1, 8),
            "alternate", at(node("NumericLiteral"), 1, 8)), 1, 4, 4, 1, 13, 13);
        Map<String, Object> assign = at(node("AssignmentExpression", "operator", "ASSIGN", "left", Nodes.id("x", 1, 0, 1), "right", ternary), 1, 0, 0, 1, 13, 13);
        Map<String, Object> program = program(at(node("ExpressionStatement", "expression", assign), 1, 0, 0, 1, 14, 14));
        Expressions.Counted counted = Expressions.count(Expressions.find(program, null, "x = c ? 1 : 2;\n"), jumps(1));
        assertFalse(counted.decisions.get(0).containsKey("condition"));
    }
}
