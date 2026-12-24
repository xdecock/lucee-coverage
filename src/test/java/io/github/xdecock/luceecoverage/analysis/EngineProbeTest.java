package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.list;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

class EngineProbeTest {

    // component { function f(b) { return b ? 1 : 2; } }  as the tree of an engine: the consequent at 39 and the alternate at 39 or 43
    private static Map<String, Object> tree(int alternateOffset, boolean root, boolean wrapper) {
        Map<String, Object> ternary = at(node("ConditionalExpression", "test", Nodes.id("b", 1, 35, 1), "consequent", at(node("NumericLiteral"), 1, 39),
            "alternate", at(node("NumericLiteral"), 1, alternateOffset)), 1, 35, 35, 1, 44, 44);
        Map<String, Object> component = at(node("CFMLTag", "name", "component", "body", Nodes.block(ternary)), 1, 10, 10, 1, 59, 59);
        Map<String, Object> program = node("Program", "body", wrapper
            ? list(at(node("CFMLTag", "name", "script", "body", Nodes.block()), 1, 0, 0, 2, 12, 71), component) : list(component));
        return root ? at(program, 1, 0, 0, 1, 59, 59) : program;
    }

    @Test
    void anAlternateAtItsOwnPlaceIsNotDuplicated() {
        Map<String, Object> found = EngineProbe.inspect(tree(43, true, false));
        assertEquals(true, found.get("positions"));
        assertEquals(false, found.get("ternaryDuplicated"));
    }

    @Test
    void anAlternateAtTheStartOfTheConsequentIsDuplicated() {
        Map<String, Object> found = EngineProbe.inspect(tree(39, true, false));
        assertEquals(true, found.get("positions"));
        assertEquals(true, found.get("ternaryDuplicated"));
    }

    @Test
    void aRootWithoutAPositionHasNoUsablePositions() {
        // Lucee 7.0.0.296: a BlockStatement as the root
        assertEquals(false, EngineProbe.inspect(tree(43, false, false)).get("positions"));
    }

    @Test
    void aCfscriptTagInFrontOfTheComponentHidesThePositions() {
        // Lucee 7.0.0.395
        assertEquals(false, EngineProbe.inspect(tree(39, true, true)).get("positions"));
    }

    @Test
    void aTreeWithoutATernaryHasNoPositions() {
        Map<String, Object> found = EngineProbe.inspect(Nodes.program());
        assertEquals(false, found.get("positions"));
        assertEquals(false, found.get("ternaryDuplicated"));
    }
}
