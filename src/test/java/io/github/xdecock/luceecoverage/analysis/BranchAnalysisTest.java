package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.block;
import static io.github.xdecock.luceecoverage.analysis.Nodes.list;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static io.github.xdecock.luceecoverage.analysis.Nodes.statement;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.BranchAnalysis;

class BranchAnalysisTest {

    private static Map<String, Object> ifAt(int line, int offset, Object consequentStatement) {
        return at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(consequentStatement)), line, offset);
    }

    @Test
    void convertCopiesAStructWithoutItsNullsAndKeepsTheOrder() {
        Map<Object, Object> source = new LinkedHashMap<>();
        source.put("type", "X");
        source.put("gone", null);
        source.put("n", Integer.valueOf(3));
        List<Object> items = new ArrayList<>();
        items.add(new HashMap<>(java.util.Collections.singletonMap("k", "v")));
        source.put("list", items);
        @SuppressWarnings("unchecked") Map<String, Object> copy = (Map<String, Object>) Ast.convert(source);
        assertEquals(java.util.Arrays.asList("type", "n", "list"), new ArrayList<>(copy.keySet()));
        assertTrue(copy.get("list") instanceof ArrayList);
    }

    @Test
    void theBranchesOfAFileAreCountedSortedAndTheLinesOfTheElseIfAreCandidates() {
        Map<String, Object> elseIf = node("IfStatement", "test", at(node("Identifier", "name", "b"), 4, 40), "consequent", block(statement(5, 50)));
        Map<String, Object> top = at(node("IfStatement", "test", node("Identifier", "name", "a"), "consequent", block(statement(2, 20)), "alternate", elseIf), 1, 10);
        Map<String, Object> ast = program(top);
        Map<String, Long> offsets = new LinkedHashMap<>();
        offsets.put("10", 6L);
        offsets.put("20", 4L);
        offsets.put("50", 1L);
        BranchAnalysis.Prepared prepared = BranchAnalysis.prepare(ast, "unused", null, offsets, false);
        Map<String, Object> result = BranchAnalysis.count(prepared, offsets, null, false);
        List<?> branches = (List<?>) result.get("branches");
        assertEquals(2, branches.size());
        assertEquals(1, ((Map<?, ?>) branches.get(0)).get("line"));
        assertEquals(4, ((Map<?, ?>) branches.get(1)).get("line"));
        assertEquals(4L, result.get("branchCovered") instanceof Long ? ((Long) result.get("branchCovered")) + 0 : -1L, "all but the else of the else if ran: 2 + 1 + 1");
        assertEquals(4L, result.get("branchTotal"));
        List<?> candidates = (List<?>) result.get("lineCandidates");
        assertEquals(2, candidates.size());
        assertFalse(result.containsKey("expressionUnmeasured"), "no jumps: no expression analysis");
    }

    @Test
    void aFileThatCannotBeWalkedGivesTheReasonAndNothingElse() {
        // an if with neither a position nor a test: the walk fails
        Map<String, Object> broken = node("IfStatement", "consequent", block());
        BranchAnalysis.Prepared prepared = BranchAnalysis.prepare(program(broken), "unused", null, new HashMap<>(), false);
        assertTrue(prepared.error() != null);
        Map<String, Object> result = BranchAnalysis.count(prepared, new HashMap<>(), null, false);
        assertEquals(1, result.size());
        assertTrue(result.containsKey("error"));
    }

    @Test
    void aStringExpressionIsListedAsNotMeasuredWhenTheAgentCountsJumps() {
        Map<String, Object> condition = node("Attribute", "name", "condition", "value", at(node("StringLiteral", "value", "a and b"), 3, 7));
        Map<String, Object> loop = at(node("CFMLTag", "isBuiltIn", Boolean.TRUE, "name", "loop", "attributes", list(condition), "body", block()), 3, 1);
        Map<String, Object> ast = program(loop);
        BranchAnalysis.Prepared prepared = BranchAnalysis.prepare(ast, "unused", "<cfloop condition=\"a and b\"></cfloop>\n", new HashMap<>(), true);
        Map<String, Object> result = BranchAnalysis.count(prepared, new HashMap<>(), null, true);
        List<?> unmeasured = (List<?>) result.get("expressionUnmeasured");
        assertEquals(1, unmeasured.size());
        assertEquals("string-expression", ((Map<?, ?>) unmeasured.get(0)).get("reason"));
        assertEquals(3, ((Map<?, ?>) unmeasured.get(0)).get("line"));
        assertEquals(1, result.get("expressionLinesNotMeasured"));
        assertEquals(java.util.Collections.singletonList(3), StringExpressions.lines(ast));
    }

    @Test
    void aStringExpressionWithoutAPositionIsListedOnTheLineOfItsTag() {
        Map<String, Object> condition = node("Attribute", "name", "condition", "value", node("StringLiteral", "value", "a and b"));
        Map<String, Object> loop = at(node("CFMLTag", "isBuiltIn", Boolean.TRUE, "name", "loop", "attributes", list(condition), "body", block()), 5, 1);
        assertEquals(java.util.Collections.singletonList(5), StringExpressions.lines(program(loop)));
    }

    @Test
    void aStringExpressionWithoutALogicalOperatorIsNotListed() {
        assertFalse(StringExpressions.branches("a eq b"));
        assertFalse(StringExpressions.branches("x ?.y"));
        assertFalse(StringExpressions.branches("'a and b'"));
        assertTrue(StringExpressions.branches("a OR b"));
        assertTrue(StringExpressions.branches("a ? 1 : 2"));
        assertTrue(StringExpressions.branches("a && b"));
    }

    @Test
    void aPageHasLoggedStatementsWhenAFunctionHasOneOrATemplateHasContent() {
        Map<String, Object> function = node("FunctionDeclaration", "body", block(statement(2, 20)));
        Map<String, Object> component = node("CFMLTag", "name", "component", "isBuiltIn", Boolean.TRUE, "body", block(function));
        assertTrue(LoggedStatements.has(program(component)));
        Map<String, Object> emptyFunction = node("FunctionDeclaration", "body", block());
        Map<String, Object> hollow = node("CFMLTag", "name", "component", "isBuiltIn", Boolean.TRUE, "body", block(emptyFunction));
        assertFalse(LoggedStatements.has(program(hollow)));
        Map<String, Object> blank = node("ExpressionStatement", "expression", node("StringLiteral", "value", " \n "));
        Map<String, Object> text = node("ExpressionStatement", "expression", node("StringLiteral", "value", "hello"));
        assertFalse(LoggedStatements.has(program(blank)));
        assertTrue(LoggedStatements.has(program(blank, text)));
    }

    private static Map<String, Object> componentOf(Object... statements) {
        return node("CFMLTag", "name", "component", "isBuiltIn", Boolean.TRUE, "body", block(statements));
    }

    @Test
    void aStatementOutsideTheFunctionsIsLoggedOnlyByAnAgentThatRewritesLuceesCompiler() {
        Map<String, Object> assignment = node("AssignmentExpression", "operator", "=");
        Map<String, Object> hollowFunction = node("FunctionDeclaration", "body", block());
        Map<String, Object> pseudo = componentOf(assignment, hollowFunction);
        assertFalse(LoggedStatements.has(program(pseudo)), "the bundle: never logged, so a page that logged nothing is not at fault");
        assertFalse(LoggedStatements.has(program(pseudo), false));
        assertTrue(LoggedStatements.has(program(pseudo), true), "the agent: a page compiled before it has statements it should have logged");
        for (Object statement : new Object[] {
                node("IfStatement"), node("ForStatement"), node("SwitchStatement"), node("TryStatement"),
                node("CFMLTag", "name", "set"), node("CFMLTag", "name", "if"), node("CFMLTag", "name", "property")}) {
            assertTrue(LoggedStatements.has(program(componentOf(statement)), true), statement.toString());
        }
        // what stays unlogged: functions, the whitespace between tags, import, an empty static { }
        Map<String, Object> blank = node("ExpressionStatement", "expression", node("StringLiteral", "value", "\n\t"));
        Map<String, Object> emptyStatic = block(blank);
        Map<String, Object> tagFunction = node("CFMLTag", "name", "function", "body", block());
        Map<String, Object> importTag = node("CFMLTag", "name", "import");
        assertFalse(LoggedStatements.has(program(componentOf(blank, hollowFunction, tagFunction, importTag, emptyStatic, blank)), true));
        // a static { } block with a statement is logged by the agent (once per class initialisation), not by the bundle
        Map<String, Object> staticBlock = block(node("AssignmentExpression"));
        assertTrue(LoggedStatements.has(program(componentOf(importTag, staticBlock, hollowFunction)), true));
        assertFalse(LoggedStatements.has(program(componentOf(importTag, staticBlock, hollowFunction)), false));
        // text in a component is a statement of its pseudo-constructor
        Map<String, Object> text = node("ExpressionStatement", "expression", node("StringLiteral", "value", "hello"));
        assertTrue(LoggedStatements.has(program(componentOf(text)), true));
        // an interface has no pseudo-constructor
        Map<String, Object> iface = node("CFMLTag", "name", "interface", "isBuiltIn", Boolean.TRUE, "body", block(assignment));
        assertFalse(LoggedStatements.has(program(iface), true));
        // a function with a statement counts as before, with or without the rewrite
        Map<String, Object> function = node("FunctionDeclaration", "body", block(statement(2, 20)));
        assertTrue(LoggedStatements.has(program(componentOf(function)), false));
        assertTrue(LoggedStatements.has(program(componentOf(function)), true));
    }

    @Test
    void theEngineCannotBeAskedWithoutLucee() {
        assertFalse(BranchAnalysis.available(String.class), "no lucee.runtime.util.AstUtil on the class path of the tests");
    }

    @Test
    void anEngineThatCannotParseGivesAReasonNotAnException() {
        // neither astFromPath nor the compiler of the engines before it can be reached from String: the file is not analysed, and says why
        assertFalse(BranchAnalysis.compilerParse(String.class));
        BranchAnalysis.Prepared prepared = BranchAnalysis.prepare(String.class, "/no/such/File.cfc", new HashMap<String, Object>(), true);
        assertTrue(prepared.error() != null && !prepared.error().isEmpty());
        assertTrue(BranchAnalysis.hasLoggedStatements(String.class, "/no/such/File.cfc"), "nothing proves that the page is empty");
    }

    @Test
    void theCompilerParsesWhereAstFromPathIsMissingOrHasNoPositions() {
        // no astFromPath (Lucee 5.3 to 7.0.0.294): the compiler
        assertTrue(BranchAnalysis.compilerParse(false, false, true));
        // astFromPath without usable positions (Lucee 7.0.0.296 to 7.0.1.50): the compiler as well
        assertTrue(BranchAnalysis.compilerParse(true, false, true));
        // astFromPath with positions (Lucee 7.0.1.100 and later): its own tree
        assertFalse(BranchAnalysis.compilerParse(true, true, true));
        assertFalse(BranchAnalysis.compilerParse(true, true, false));
        // the compiler cannot be reached: nothing to parse with
        assertFalse(BranchAnalysis.compilerParse(false, false, false));
        assertFalse(BranchAnalysis.compilerParse(true, false, false));
    }
}
