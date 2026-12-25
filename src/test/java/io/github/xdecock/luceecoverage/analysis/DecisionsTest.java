package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.block;
import static io.github.xdecock.luceecoverage.analysis.Nodes.list;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static io.github.xdecock.luceecoverage.analysis.Nodes.statement;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class DecisionsTest {

    private static Set<Integer> logged(Integer... offsets) {
        return new HashSet<>(java.util.Arrays.asList(offsets));
    }

    @Test
    void anIfWithElseIfAndElseIsOneDecisionPerCondition() {
        // if (a) {s10} else if (b) {s20} else {s30}: the else if has no position of its own, its test has one
        Map<String, Object> elseIf = node("IfStatement", "test", at(node("Identifier", "name", "b"), 3, 40),
            "consequent", block(statement(4, 20)), "alternate", block(statement(6, 30)));
        Map<String, Object> top = at(node("IfStatement", "test", at(node("Identifier", "name", "a"), 1, 5), "consequent", block(statement(2, 10)), "alternate", elseIf), 1, 1);
        List<Decisions.Decision> found = Decisions.find(program(top), logged(1, 10, 20, 30));
        assertEquals(2, found.size());
        Decisions.Decision first = found.get(0);
        assertEquals("if", first.kind);
        assertEquals(1, first.line);
        assertEquals(Integer.valueOf(1), first.offset);
        assertEquals(0, first.parent);
        assertEquals(Integer.valueOf(10), first.arms.get(0).offset);
        assertTrue(first.arms.get(1).implicit, "the else of the first is the else if: nothing to find");
        Decisions.Decision second = found.get(1);
        assertEquals(3, second.line);
        assertNull(second.offset, "an else if is not logged");
        assertEquals(1, second.parent);
        assertEquals(Integer.valueOf(30), second.arms.get(1).offset);
        assertFalse(second.arms.get(1).implicit);
    }

    @Test
    void anIfWithoutElseHasAnImplicitElse() {
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", statement(2, 10)), 1, 1);
        Decisions.Decision d = Decisions.find(program(top), logged(1, 10)).get(0);
        assertTrue(d.arms.get(1).implicit);
        assertNull(d.arms.get(1).offset);
        assertEquals(Integer.valueOf(10), d.arms.get(0).offset, "a braceless arm is its statement");
    }

    @Test
    void anArmStartsAtTheFirstStatementLuceeLogs() {
        // the first statement is a declaration Lucee does not log: the arm starts at the next one
        Map<String, Object> declaration = at(node("VariableDeclaration"), 2, 8);
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(declaration, statement(3, 12))), 1, 1);
        Decisions.Decision d = Decisions.find(program(top), logged(1, 12)).get(0);
        assertEquals(Integer.valueOf(12), d.arms.get(0).offset);
        assertTrue(d.arms.get(0).exact);
    }

    @Test
    void anArmFoundInsideALoopIsNotExact() {
        Map<String, Object> inner = at(node("WhileStatement", "test", node("Identifier", "name", "c"), "body", block(statement(3, 20))), 2, 8);
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(inner)), 1, 1);
        // the while is not logged at 8: its body's first statement stands for it, and that one can run many times
        Decisions.Decision d = Decisions.find(program(top), logged(1, 20)).get(0);
        assertEquals(Integer.valueOf(20), d.arms.get(0).offset);
        assertFalse(d.arms.get(0).exact);
    }

    @Test
    void aSwitchHasOneArmPerCaseAndTheDefault() {
        Map<String, Object> one = node("SwitchCase", "test", node("NumericLiteral"), "consequent", block(statement(3, 30)));
        Map<String, Object> other = node("SwitchCase", "consequent", block(statement(5, 50)));
        Map<String, Object> sw = at(node("SwitchStatement", "cases", list(one, other)), 2, 20);
        Decisions.Decision d = Decisions.find(program(sw), logged(20, 30, 50)).get(0);
        assertEquals("switch", d.kind);
        assertEquals("case", d.arms.get(0).label);
        assertEquals("default", d.arms.get(1).label);
        assertEquals(Integer.valueOf(50), d.arms.get(1).offset);
    }

    @Test
    void aDoWhileHasNoOffsetAndIsOnTheLineOfItsFirstStatement() {
        Map<String, Object> loop = node("DoWhileStatement", "test", at(node("Identifier", "name", "c"), 9, 90), "body", block(statement(4, 40)));
        Decisions.Decision d = Decisions.find(program(loop), logged(40)).get(0);
        assertEquals("loop", d.kind);
        assertEquals(4, d.line);
        assertNull(d.offset);
        assertEquals(Integer.valueOf(40), d.arms.get(0).offset);
    }

    @Test
    void aTryHasOneArmPerCatchAndNoneWithoutCatch() {
        Map<String, Object> handler = node("CatchClause", "body", block(statement(5, 50)));
        Map<String, Object> withCatch = at(node("TryStatement", "body", block(statement(2, 20)), "handlers", list(handler)), 1, 1);
        Map<String, Object> onlyFinally = at(node("TryStatement", "body", block(statement(8, 80)), "handlers", list()), 7, 70);
        List<Decisions.Decision> found = Decisions.find(program(withCatch, onlyFinally), logged(50, 80));
        assertEquals(1, found.size());
        assertEquals("catch", found.get(0).kind);
    }

    @Test
    void theTagFormOfIfSeparatesItsArmsByTheElseTags() {
        Map<String, Object> elseTag = at(tag("else"), 4, 40);
        Map<String, Object> elseIfTag = at(tag("elseif"), 3, 30);
        Map<String, Object> ifTag = at(tag("if", "body", block(statement(2, 20), elseIfTag, statement(3, 35), elseTag, statement(5, 50))), 1, 1);
        List<Decisions.Decision> found = Decisions.find(program(ifTag), logged(1, 20, 35, 50));
        assertEquals(2, found.size());
        assertEquals(Integer.valueOf(1), found.get(0).offset);
        assertEquals(Integer.valueOf(20), found.get(0).arms.get(0).offset);
        assertNull(found.get(1).offset);
        assertEquals(3, found.get(1).line);
        assertEquals(Integer.valueOf(50), found.get(1).arms.get(1).offset);
    }

    private static Map<String, Object> tag(String name, Object... more) {
        Map<String, Object> tag = node("CFMLTag", "isBuiltIn", Boolean.TRUE, "name", name);
        for (int i = 0; i < more.length; i += 2) {
            tag.put((String) more[i], more[i + 1]);
        }
        return tag;
    }

    @Test
    void aTagThatIsNotBuiltInIsNotADecision() {
        Map<String, Object> custom = at(node("CFMLTag", "isBuiltIn", Boolean.FALSE, "name", "if", "body", block(statement(2, 20))), 1, 1);
        assertTrue(Decisions.find(program(custom), logged(1, 20)).isEmpty());
    }

    @Test
    void theCountsFollowTheHitsOfTheArms() {
        Map<String, Object> elseIf = node("IfStatement", "test", at(node("Identifier", "name", "b"), 3, 40),
            "consequent", block(statement(4, 20)), "alternate", block(statement(6, 30)));
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(statement(2, 10)), "alternate", elseIf), 1, 1);
        List<Decisions.Decision> found = Decisions.find(program(top), logged(1, 10, 20, 30));
        Map<Integer, Long> hits = new HashMap<>();
        hits.put(1, 10L);
        hits.put(10, 4L);
        hits.put(20, 5L);
        hits.put(30, 0L);
        List<Branches.Counted> counted = Branches.count(found, hits);
        assertEquals(10, counted.get(0).reached);
        assertEquals(6, counted.get(1).reached, "an else if is reached when the parent was and its first arm did not run");
        assertEquals(1, counted.get(1).covered);
        assertEquals(2, counted.get(1).total);
    }

    @Test
    void aDecisionWhoseOffsetIsNotLoggedHasAnUnknownReachCount() {
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(statement(2, 10))), 1, 999);
        List<Decisions.Decision> found = Decisions.find(program(top), logged(10));
        Map<Integer, Long> hits = new HashMap<>();
        hits.put(10, 2L);
        Branches.Counted c = Branches.count(found, hits).get(0);
        assertEquals(-1, c.reached);
        assertEquals(2, c.arms.get(0).hits);
        assertFalse(c.arms.get(1).measurable, "the implicit else needs the reach count");
        assertEquals(1, c.total);
    }

    @Test
    void aDecisionOfARegionLuceeNeverLogsIsLeftOutAndItsLineIsListed() {
        // if (a) {s10} else if (b) {s20} at offsets that are not logged (the pseudo-constructor), then a second if that has a logged statement
        Map<String, Object> elseIf = node("IfStatement", "test", at(node("Identifier", "name", "b"), 3, 40), "consequent", block(statement(4, 20)));
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(statement(2, 10)), "alternate", elseIf), 1, 1);
        Map<String, Object> inFunction = at(node("IfStatement", "test", node("Identifier", "name", "c"), "consequent", block(statement(8, 70))), 7, 60);
        List<Decisions.Decision> found = Decisions.find(program(top, inFunction), logged(70));
        List<Branches.Counted> counted = Branches.count(found, new HashMap<>(Map.of(70, 3L)));
        assertEquals(3, counted.size());
        assertTrue(counted.get(0).unlogged);
        assertTrue(counted.get(1).unlogged, "an else if is in the region of its parent");
        assertFalse(counted.get(2).unlogged, "the decision of a statement Lucee logs is a decision, whatever its reach count");
        assertEquals(1, Branches.measurable(counted).size());
        assertEquals(java.util.Arrays.asList(1, 3), Branches.unloggedLines(counted));
    }

    // ---- the tested expression ----

    private static String sliced(String source, Spans.Span span) {
        return span == null ? null : source.substring(span.from.offset, span.to.offset);
    }

    @Test
    void theConditionOfAnIfAndOfItsElseIfLeaveTheBracketsOfTheStatementsOut() {
        String source = "if (a && b) { x; } else if ( c ) { y; }";
        Map<String, Object> elseIf = node("IfStatement", "test", at(node("Identifier", "name", "c"), 1, 29), "consequent", block(statement(1, 34)));
        Map<String, Object> test = at(node("BinaryExpression", "operator", "AND", "left", at(node("Identifier", "name", "a"), 1, 4), "right", at(node("Identifier", "name", "b"), 1, 9)), 1, 4, 4, 1, 10, 10);
        Map<String, Object> top = at(node("IfStatement", "test", test, "consequent", block(statement(1, 14)), "alternate", elseIf), 1, 3);
        List<Decisions.Decision> found = Decisions.find(program(top), logged(3, 14, 34), null, source);
        assertEquals("a && b", sliced(source, found.get(0).condition));
        assertEquals("c", sliced(source, found.get(1).condition));
    }

    @Test
    void aDecisionWithoutATestHasNoCondition() {
        String source = "for (x in y) { z; }";
        Map<String, Object> loop = at(node("ForInStatement", "left", at(node("Identifier", "name", "x"), 1, 5), "right", at(node("Identifier", "name", "y"), 1, 10), "body", block(statement(1, 14))), 1, 5);
        assertNull(Decisions.find(program(loop), logged(5, 14), null, source).get(0).condition);
        Map<String, Object> thrown = at(node("TryStatement", "handlers", list(node("CatchClause", "body", block(statement(1, 14))))), 1, 1);
        assertNull(Decisions.find(program(thrown), logged(1, 14), null, source).get(0).condition, "a catch has none");
    }

    @Test
    void withoutASourceOrWhenToldNotToThereIsNoCondition() {
        Map<String, Object> top = at(node("IfStatement", "test", at(node("Identifier", "name", "a"), 1, 4), "consequent", block(statement(1, 14))), 1, 3);
        assertNull(Decisions.find(program(top), logged(3, 14)).get(0).condition, "nothing to read the range from");
        assertNull(Decisions.find(program(top), logged(3, 14), null, "if (a) { x; }", false).get(0).condition, "an engine whose tree has no usable offsets");
    }

    @Test
    void theConditionOfASwitchIsItsDiscriminantAndTheOneOfATagIsItsAttribute() {
        String source = "switch (a.b) { case 1: x; }";
        Map<String, Object> kase = node("SwitchCase", "test", at(node("NumericLiteral"), 1, 20), "consequent", list(statement(1, 23)));
        Map<String, Object> top = at(node("SwitchStatement", "discriminant", at(node("Identifier", "name", "a"), 1, 8), "cases", list(kase)), 1, 7);
        assertEquals("a.b", sliced(source, Decisions.find(program(top), logged(7, 23), null, source).get(0).condition));
        String tags = "<cfloop condition=\"x lt 3\">a</cfloop>";
        Map<String, Object> attribute = node("Attribute", "name", "condition", "value", at(node("StringLiteral", "value", "x lt 3"), 1, 18, 18, 1, 26, 26));
        Map<String, Object> loop = at(node("CFMLTag", "name", "loop", "isBuiltIn", true, "attributes", list(attribute), "body", node("BlockStatement", "body", list())), 1, 1, 0, 1, 38, 37);
        assertEquals("x lt 3", sliced(tags, Decisions.find(program(loop), logged(), null, tags).get(0).condition));
        Map<String, Object> other = at(node("CFMLTag", "name", "loop", "isBuiltIn", true, "attributes", list(node("Attribute", "name", "array", "value", at(node("Identifier", "name", "a"), 1, 18))),
            "body", node("BlockStatement", "body", list())), 1, 1, 0, 1, 38, 37);
        assertNull(Decisions.find(program(other), logged(), null, "<cfloop array=\"#a#\">a</cfloop>").get(0).condition, "a loop over a collection tests nothing");
    }

    @Test
    void anArmThatHoldsOnlyHtmlStartsWhereTheTextIsListed() {
        // Lucee's parser puts the text where it starts (8, the newline after <cfif x>); the statement is listed at its first visible character (22)
        String source = "<cfif x>\n<!--- c --->\n<p>a</p>\n</cfif>\n";
        Map<String, Object> text = at(node("ExpressionStatement", "expression", node("StringLiteral", "value", "\n\n<p>a</p>\n")), 1, 8);
        Map<String, Object> ifTag = at(tag("if", "body", block(text)), 1, 0);

        List<Decisions.Decision> found = Decisions.find(program(ifTag), logged(0, 22), null, source);

        assertEquals(Integer.valueOf(22), found.get(0).arms.get(0).offset);
    }

    @Test
    void theConditionOfCfifIsItsExpressionWithItsOwnBrackets() {
        String source = "<cfif (a) && b>x</cfif>";
        Map<String, Object> value = at(node("BinaryExpression", "operator", "AND", "left", at(node("Identifier", "name", "a"), 1, 7), "right", at(node("Identifier", "name", "b"), 1, 13)), 1, 7, 7, 1, 14, 14);
        Map<String, Object> attribute = node("Attribute", "name", "condition", "value", value);
        Map<String, Object> tag = at(node("CFMLTag", "name", "if", "isBuiltIn", true, "attributes", list(attribute), "body", node("BlockStatement", "body", list(statement(1, 15)))), 1, 1, 0, 1, 24, 23);
        assertEquals("(a) && b", sliced(source, Decisions.find(program(tag), logged(0, 15), null, source).get(0).condition));
    }
}
