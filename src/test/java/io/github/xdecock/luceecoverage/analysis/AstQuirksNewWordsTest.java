package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** The rules of q11 (else-if spans the chain), q12 (unary plus without a node) and q13 (a lowered tag shares the extent) q14 (a bracket is not in the extent) and q15 (an index is a StringLiteral), on trees made by hand over the probe's source. */
class AstQuirksNewWordsTest {

    private static final String SRC = AstQuirks.SOURCE;
    private static final String ELSE_IF = "else if ( q11b";
    private static final String TAG = "lock name=\"q13n\" { q13x = 1; }";

    private static int at(String text) {
        int i = SRC.indexOf(text);
        if (i < 0) {
            throw new IllegalStateException(text);
        }
        return i;
    }

    private static Map<String, Object> point(int offset) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("offset", offset);
        p.put("line", 1);
        p.put("column", 0);
        return p;
    }

    /** a node; start or end below 0 leaves that side out */
    private static Map<String, Object> node(String type, int start, int end, Object... keyValues) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("type", type);
        if (start >= 0) {
            n.put("start", point(start));
        }
        if (end >= 0) {
            n.put("end", point(end));
        }
        for (int i = 0; i < keyValues.length; i += 2) {
            n.put((String) keyValues[i], keyValues[i + 1]);
        }
        return n;
    }

    private static Map<String, Object> ident(String name) {
        int s = at(name);
        return node("Identifier", s, s + name.length(), "name", name);
    }

    private static Map<String, Object> probe(Object... statements) {
        List<Object> body = new ArrayList<>(List.of(statements));
        return AstQuirks.inspect(node("Program", 0, SRC.length(), "body", body), SRC, "");
    }

    // ---- q11

    private static Map<String, Object> chain(Object alternate, int outerStart, int outerEnd) {
        return node("IfStatement", outerStart, outerEnd, "test", ident("q11a"), "alternate", alternate);
    }

    private static final int CHAIN_END = at("else { q11z = 1; }") + "else { q11z = 1; }".length();

    @Test
    void q11IsTrueWhenTheArmStartsAtItsElseAndEndsWhereTheChainEnds() {
        Map<String, Object> arm = node("IfStatement", at(ELSE_IF), CHAIN_END, "test", ident("q11b"));
        Map<String, Object> found = probe(chain(arm, at("q11a"), CHAIN_END));
        assertEquals("true", found.get("q11"));
        assertEquals(List.of("ast-else-if-spans-chain"), AstQuirks.labels(found));
        assertEquals("else", ((Map<?, ?>) found.get("parts")).get("q11Start"));
        assertEquals("chain", ((Map<?, ?>) found.get("parts")).get("q11End"));
    }

    @Test
    void q11IsFalseWhenTheArmHasNoPositionAtAllLikeLucee() {
        Map<String, Object> arm = node("IfStatement", -1, -1, "test", ident("q11b"));
        Map<String, Object> found = probe(chain(arm, at("q11a"), CHAIN_END));
        assertEquals("false", found.get("q11"));
        assertEquals("none", ((Map<?, ?>) found.get("parts")).get("q11Start"));
    }

    @Test
    void q11IsFalseWhenTheArmStartsAtItsIfOrEndsAtItsOwnEnd() {
        int own = at("{ q11y = 1; }") + "{ q11y = 1; }".length();
        Map<String, Object> atIf = node("IfStatement", at("if ( q11b"), CHAIN_END, "test", ident("q11b"));
        assertEquals("false", probe(chain(atIf, at("q11a"), CHAIN_END)).get("q11"));
        Map<String, Object> ownEnd = node("IfStatement", at(ELSE_IF), own, "test", ident("q11b"));
        Map<String, Object> found = probe(chain(ownEnd, at("q11a"), CHAIN_END));
        assertEquals("false", found.get("q11"));
        assertEquals("own", ((Map<?, ?>) found.get("parts")).get("q11End"));
    }

    @Test
    void q11IsFalseWhenTheArmEndsAfterTheChain() {
        Map<String, Object> arm = node("IfStatement", at(ELSE_IF), CHAIN_END + 1, "test", ident("q11b"));
        assertEquals("false", probe(chain(arm, at("q11a"), CHAIN_END)).get("q11"));
    }

    @Test
    void q11IsUnknownWithoutAStatementWithAnIfArmOrAChainEnd() {
        assertEquals("unknown", probe().get("q11"));
        // the else is a block, not an if
        assertEquals("unknown", probe(chain(node("BlockStatement", -1, -1), at("q11a"), CHAIN_END)).get("q11"));
        // no alternate at all
        assertEquals("unknown", probe(node("IfStatement", at("q11a"), CHAIN_END, "test", ident("q11a"))).get("q11"));
        // a positioned arm but an outer statement with no end: nothing to compare with
        Map<String, Object> arm = node("IfStatement", at(ELSE_IF), CHAIN_END, "test", ident("q11b"));
        assertEquals("unknown", probe(chain(arm, at("q11a"), -1)).get("q11"));
    }

    @Test
    void q11IsUnknownWhenThereIsNoTree() {
        assertEquals("unknown", AstQuirks.inspect(null, SRC, "no astFromPath").get("q11"));
    }

    // ---- q12

    private static Map<String, Object> plus(Object right, int start) {
        return node("AssignmentExpression", start, at("q12y") + 4, "left", ident("q12a"), "right", right);
    }

    @Test
    void q12IsTrueWhenTheOperandIsTheOnlyNodeAndStartsAfterThePlus() {
        int y = at("q12y");
        Map<String, Object> found = probe(plus(node("CastExpression", y, y + 4, "argument", ident("q12y")), at("q12a")));
        assertEquals("true", found.get("q12"));
        // an operand that carries the semicolon is not the operand's text: the probe cannot tell
        assertEquals("unknown", probe(plus(node("Identifier", y, y + 5, "name", "q12y"), at("q12a"))).get("q12"));
    }

    @Test
    void q12IsFalseWhenANodeStartsAtThePlusLikeLucee() {
        int y = at("q12y");
        Map<String, Object> unary = node("UnaryExpression", y - 1, y + 4, "argument", node("CastExpression", y, y + 4, "argument", ident("q12y")));
        Map<String, Object> found = probe(plus(unary, at("q12a")));
        assertEquals("false", found.get("q12"));
    }

    @Test
    void q12IsUnknownWhenTheOperandCannotBeRead() {
        int y = at("q12y");
        // no position
        assertEquals("unknown", probe(plus(node("CastExpression", -1, -1), at("q12a"))).get("q12"));
        // starts after the plus but is not the operand's text
        assertEquals("unknown", probe(plus(node("CastExpression", y, y + 3), at("q12a"))).get("q12"));
        // starts before the plus (the blank): the probe cannot tell
        assertEquals("unknown", probe(plus(node("CastExpression", y - 2, y + 4), at("q12a"))).get("q12"));
        // the assignment starts at the plus or after: the enclosing node does not start before it
        assertEquals("unknown", probe(plus(node("CastExpression", y, y + 4), y - 1)).get("q12"));
        // no assignment
        assertEquals("unknown", probe().get("q12"));
    }

    // ---- q13

    private static Map<String, Object> body() {
        int x = at("q13x = 1");
        return node("AssignmentExpression", x, x + 8, "left", ident("q13x"), "right", node("NumberLiteral", x + 7, x + 8));
    }

    @Test
    void q13IsFalseWhenATagNodeCoversTheTagAndItsChildrenAreInside() {
        int t = at(TAG);
        Map<String, Object> tag = node("CFMLTag", t, t + TAG.length(), "attributes", node("Attribute", -1, -1, "value", node("StringLiteral", t + 10, t + 16)), "body", node("BlockStatement", -1, -1, "body", body()));
        Map<String, Object> found = probe(tag);
        assertEquals("false", found.get("q13"));
        assertEquals("1", ((Map<?, ?>) found.get("parts")).get("q13Sharing"));
    }

    @Test
    void q13IsTrueWhenNestedNodesOfDifferentTypesAllReadTheWholeTag() {
        int t = at(TAG);
        int e = t + TAG.length();
        Map<String, Object> call = node("CallExpression", t, e, "callee", node("Identifier", t, e, "name", "lock"), "arguments", List.of(node("StringLiteral", t, e)));
        Map<String, Object> lowered = node("TryStatement", t, e, "block", node("BlockStatement", t, e, "body", List.of(call, body())));
        Map<String, Object> found = probe(lowered);
        assertEquals("true", found.get("q13"));
        assertEquals(List.of("ast-lowered-tag-shares-extent"), AstQuirks.labels(found));
    }

    @Test
    void q13IgnoresTheBlanksAfterTheNodesAndIsTrueForAnIfThatWrapsACall() {
        int t = at(TAG);
        int e = t + TAG.length() + 1; // the blank after the tag
        Map<String, Object> call = node("CallExpression", t, e, "callee", node("Identifier", t, e, "name", "lock"));
        assertEquals("true", probe(node("IfStatement", t, e, "consequent", List.of(call, body()))).get("q13"));
    }

    @Test
    void q13IsFalseWhenTwoNodesOfTheSameTypeShareTheExtent() {
        int t = at(TAG);
        int e = t + TAG.length();
        Map<String, Object> inner = node("CFMLTag", t, e, "body", body());
        assertEquals("false", probe(node("CFMLTag", t, e, "body", inner)).get("q13"));
    }

    @Test
    void q13IsFalseWhenTwoUnrelatedNodesShareTheExtentWithoutBeingNested() {
        int t = at(TAG);
        int e = t + TAG.length();
        assertEquals("false", probe(node("CFMLTag", t, e, "body", body()), node("Other", t, e)).get("q13"));
    }

    @Test
    void q13IsUnknownWhenNoNodeCoversTheTagOrTheBodyIsMissing() {
        int t = at(TAG);
        int e = t + TAG.length();
        assertEquals("unknown", probe().get("q13"));
        // the body's statement alone: no node of the tag
        assertEquals("unknown", probe(body()).get("q13"));
        // the tag without a body statement
        assertEquals("unknown", probe(node("CFMLTag", t, e)).get("q13"));
        // a body statement that is not positioned
        assertEquals("unknown", probe(node("CFMLTag", t, e, "body", node("AssignmentExpression", -1, -1, "left", ident("q13x"), "right", node("NumberLiteral", -1, -1)))).get("q13"));
    }

    @Test
    void q13IsFalseWhenNoNodeReadsTheWholeTagButTheChildrenAreIndividuallyPositioned() {
        int t = at(TAG);
        int e = t + TAG.length();
        // Lucee 5.3: the tag node starts after the keyword
        assertEquals("false", probe(node("CFMLTag", t + 4, e, "body", body())).get("q13"));
        // a tag that stops before its closing brace
        assertEquals("false", probe(node("CFMLTag", t, e - 1, "body", body())).get("q13"));
    }

    @Test
    void q13IsUnknownWhenTheBodyStartsWhereTheTagStarts() {
        int t = at(TAG);
        int e = t + TAG.length();
        Map<String, Object> atStart = node("AssignmentExpression", t, t + 8, "left", ident("q13x"), "right", node("NumberLiteral", t + 7, t + 8));
        assertEquals("unknown", probe(node("CFMLTag", t, e, "body", atStart)).get("q13"));
    }

    // ---- the old words do not move

    @Test
    void anEmptyTreeLeavesTheThirteenUnknownAndNoLabel() {
        Map<String, Object> found = probe();
        for (String q : AstQuirks.LABELS.keySet()) {
            assertEquals("unknown", found.get(q), q);
        }
        assertEquals(List.of(), AstQuirks.labels(found));
    }

    // ---- q14

    private static Map<String, Object> assign(String marker, Map<String, Object> right) {
        int s = at(marker);
        return node("AssignmentExpression", s, s + 30, "left", ident(marker), "right", right);
    }

    private static Map<String, Object> shapeLast(int end) {
        int s = at("q14x");
        return assign("q14a", node("BinaryExpression", s, end));
    }

    private static Map<String, Object> shapeFirst(int start) {
        int e = at("( q14y * q14z ) + 1") + "( q14y * q14z ) + 1".length();
        return assign("q14b", node("BinaryExpression", start, e));
    }

    private static final int CLOSE = at("q14z );") + "q14z ".length();
    private static final int OPEN = at("( q14y * q14z ) + 1");

    @Test
    void q14IsTrueWhenTheBinaryDropsTheBrackets() {
        Map<String, Object> found = probe(shapeLast(CLOSE), shapeFirst(OPEN + 2));
        assertEquals("true", found.get("q14"));
        assertEquals(List.of("ast-parenthesis-not-in-extent"), AstQuirks.labels(found));
        assertEquals("true", ((Map<?, ?>) found.get("parts")).get("q14Last"));
        assertEquals("true", ((Map<?, ?>) found.get("parts")).get("q14First"));
    }

    @Test
    void q14IsTrueWhenOnlyOneShapeDropsItsBracket() {
        assertEquals("true", probe(shapeLast(CLOSE + 1), shapeFirst(OPEN + 2)).get("q14"));
        assertEquals("true", probe(shapeLast(CLOSE), shapeFirst(OPEN)).get("q14"));
    }

    @Test
    void q14IsFalseWhenBothBracketsAreInside() {
        assertEquals("false", probe(shapeLast(CLOSE + 1), shapeFirst(OPEN)).get("q14"));
    }

    @Test
    void q14IsUnknownWithoutTheNodesOrTheirPosition() {
        assertEquals("unknown", probe().get("q14"));
        Map<String, Object> bare = shapeLast(CLOSE);
        @SuppressWarnings("unchecked")
        Map<String, Object> right = (Map<String, Object>) bare.get("right");
        right.remove("end");
        assertEquals("unknown", probe(bare).get("q14"));
    }

    // ---- q15

    /** x[ 1 ] = n; and y = x[ 2 ]: the index node is the given one (type, and the text of the source it spans) */
    private static Map<String, Object> q15Probe(String indexType) {
        int one = at("q15a[ 1 ]");
        int two = at("q15b = q15a[ 2 ]");
        Map<String, Object> left = node("MemberExpression", one, one + 4, "object", ident("q15a"), "property", node(indexType, one + 6, one + 8));
        Map<String, Object> assignLeft = node("AssignmentExpression", one, one + 16, "left", left, "right", ident("q15n"));
        int right = two + 6;
        Map<String, Object> member = node("MemberExpression", right, right + 4, "object", ident("q15a"), "property", node(indexType, right + 6, right + 8));
        Map<String, Object> assignRight = node("AssignmentExpression", two, two + 16, "left", ident("q15b"), "right", member);
        return probe(assignLeft, assignRight);
    }

    @Test
    void q15IsTrueWhenTheNumberIsAStringLiteral() {
        Map<String, Object> found = q15Probe("StringLiteral");
        assertEquals("true", found.get("q15"));
        assertEquals(List.of("ast-index-literal-as-string"), AstQuirks.labels(found));
    }

    @Test
    void q15IsFalseWhenTheNumberIsANumericLiteral() {
        assertEquals("false", q15Probe("NumberLiteral").get("q15"));
    }

    @Test
    void q15IsUnknownForAnIdentifierOrAMissingIndex() {
        assertEquals("unknown", q15Probe("Identifier").get("q15"));
        assertEquals("unknown", probe().get("q15"));
    }
}
