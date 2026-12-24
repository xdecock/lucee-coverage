package io.github.xdecock.luceecoverage.analysis;

import static lucee.transformer.bytecode.Fakes.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import lucee.transformer.bytecode.Body;
import lucee.transformer.bytecode.Fakes;
import lucee.transformer.bytecode.Fakes.BodyImpl;
import lucee.transformer.bytecode.Fakes.Condition;
import lucee.transformer.bytecode.Fakes.OpBool;
import lucee.transformer.bytecode.Fakes.Pair;
import lucee.transformer.bytecode.Fakes.Return;
import lucee.transformer.bytecode.Statement;

/**
 * The conversion of the parse tree of Lucee 5.3 to 7.0.0.295 into the tree of astFromPath, on a tree built by hand (see Fakes: the classes have the
 * names and the fields of the engine's, which is all the conversion reads), checked through {@link Decisions}, which is what reads the result.
 * What the engines really give is checked in Docker (test/branches/statements.sh).
 */
class LegacyTreeTest {

    private static Set<Integer> logged(Integer... offsets) {
        return new HashSet<>(Arrays.asList(offsets));
    }

    private static Body body(Statement... statements) {
        return new BodyImpl(statements);
    }

    private static List<Decisions.Decision> decisions(Fakes.Page page, int sourceLength, Integer... offsets) {
        return Decisions.find(LegacyTree.convert(page, sourceLength), logged(offsets));
    }

    @SuppressWarnings("unchecked")
    private static Object node(Object tree, Object... path) {
        Object node = tree;
        for (Object step : path) {
            node = step instanceof Integer ? ((List<Object>) node).get((Integer) step) : ((Map<String, Object>) node).get(step);
        }
        return node;
    }

    private static List<String> labels(Decisions.Decision decision) {
        List<String> labels = new ArrayList<>();
        for (Decisions.Arm arm : decision.arms) {
            labels.add(arm.label + "@" + arm.offset);
        }
        return labels;
    }

    @Test
    void anIfWithAnElseIfAndAnElseIsAChainOfIfStatements() {
        Fakes.Page page = new Fakes.Page(false,
            new Condition(at(3, 100), body(new Return(at(7, 260))),
                new Pair(new OpBool(at(3, 104)), body(new Return(at(4, 120)))),
                new Pair(new OpBool(at(5, 190)), body(new Return(at(6, 210))))));
        List<Decisions.Decision> found = decisions(page, 400, 100, 120, 210, 260);
        assertEquals(2, found.size());
        assertEquals("if", found.get(0).kind);
        assertEquals(3, found.get(0).line);
        assertEquals(Integer.valueOf(100), found.get(0).offset);
        assertEquals(Arrays.asList("then@120", "else@null"), labels(found.get(0)));
        // the else if has no offset of its own (Lucee does not log it) and is the child of the first
        assertEquals(5, found.get(1).line);
        assertNull(found.get(1).offset);
        assertEquals(1, found.get(1).parent);
        assertEquals(Arrays.asList("then@210", "else@260"), labels(found.get(1)));
    }

    @Test
    void theWrapperOfAScriptComponentIsDroppedAndItsOffsetsAreCounted() {
        // Lucee parses "<cfscript>" + source + "</cfscript>": the wrapper ends after the source, and every offset is 10 too far
        Fakes.Page page = new Fakes.Page(true,
            new Fakes.TagScript(at(1, 0), at(1, 131), body(
                new Fakes.TagComponent(at(1, 10), body(
                    new Condition(at(3, 110), null, new Pair(new OpBool(at(3, 114)), body(new Return(at(4, 130))))))))));
        Object tree = LegacyTree.convert(page, 100);
        assertEquals("CFMLTag", node(tree, "body", 0, "type"));
        assertEquals("component", node(tree, "body", 0, "name"));
        List<Decisions.Decision> found = Decisions.find(tree, logged(120));
        assertEquals(Integer.valueOf(100), found.get(0).offset);
        assertEquals(Arrays.asList("then@120", "else@null"), labels(found.get(0)));
    }

    @Test
    void aCfscriptTagOfTheSourceKeepsItsOffsets() {
        // it ends inside the source: it is not the wrapper
        Fakes.Page page = new Fakes.Page(true,
            new Fakes.TagScript(at(1, 0), at(1, 90), body(
                new Condition(at(2, 30), null, new Pair(new OpBool(at(2, 34)), body(new Return(at(3, 50))))))));
        Object tree = LegacyTree.convert(page, 100);
        assertEquals("script", node(tree, "body", 0, "name"));
        assertEquals(Integer.valueOf(30), Decisions.find(tree, logged(50)).get(0).offset);
    }

    @Test
    void aDefaultInTheMiddleStaysWhereItIsWritten() {
        Fakes.Page page = new Fakes.Page(false,
            new Fakes.Switch(at(2, 50), body(new Return(at(5, 120))),
                new Fakes.Case(new Fakes.LitStringImpl("a", at(3, 60)), body(new Return(at(3, 70))), at(3, 60)),
                new Fakes.Case(new Fakes.LitStringImpl("b", at(8, 180)), body(new Return(at(8, 200))), at(8, 180))));
        List<Decisions.Decision> found = decisions(page, 400, 50, 70, 120, 200);
        assertEquals("switch", found.get(0).kind);
        assertEquals(Arrays.asList("case@70", "default@120", "case@200"), labels(found.get(0)));
    }

    @Test
    void aCatchHasItsArmAndTheNameOfItsParameterThePositionOfTheCatch() {
        Fakes.Page page = new Fakes.Page(false,
            new Fakes.TryCatchFinally(at(2, 10), body(), body(), new Fakes.Catch("any", body(new Return(at(4, 60))), at(3, 40))));
        Object tree = LegacyTree.convert(page, 400);
        assertEquals(40, node(tree, "body", 0, "handlers", 0, "param", "name", "start", "offset"));
        assertEquals(Arrays.asList("catch@60"), labels(Decisions.find(tree, logged(60)).get(0)));
    }

    @Test
    void aLoopTagKeepsItsConditionAsAStringAndAThreadItsRealBody() {
        Fakes.Page page = new Fakes.Page(false,
            Fakes.tag(at(2, 10), "loop", body(new Return(at(3, 50))), "condition", new Fakes.LitStringImpl("a and b", at(2, 20))),
            new Fakes.TagThread(at(6, 200), body(
                new Condition(at(7, 220), null, new Pair(new OpBool(at(7, 224)), body(new Return(at(8, 240))))))));
        Object tree = LegacyTree.convert(page, 400);
        assertEquals("StringLiteral", node(tree, "body", 0, "attributes", 0, "value", "type"));
        List<Decisions.Decision> found = Decisions.find(tree, logged(50, 240));
        assertEquals(2, found.size());
        assertEquals("loop", found.get(0).kind);
        assertEquals(Arrays.asList("body@50"), labels(found.get(0)));
        assertEquals(Integer.valueOf(220), found.get(1).offset); // found in the body of the thread, not in its (empty) body
    }

    @Test
    void aDoWhileHasNoStartAndItsArmIsFoundInItsBody() {
        Fakes.Page page = new Fakes.Page(false,
            new Condition(at(1, 0), null, new Pair(new OpBool(at(1, 4)), body(
                new Fakes.DoWhile(new OpBool(at(5, 90)), body(new Fakes.ExpressionAsStatement(at(3, 40), new OpBool(at(3, 40)))))))));
        List<Decisions.Decision> found = decisions(page, 400, 40);
        assertEquals(2, found.size());
        assertEquals("loop", found.get(1).kind);
        assertEquals(3, found.get(1).line); // the line of the first statement of the body
        assertNull(found.get(1).offset);
        assertEquals(Arrays.asList("then@40", "else@null"), labels(found.get(0)));
    }

    /** a statement of a class the engine has and this code does not know, or a field it does not have: nothing is guessed at */
    @Test
    void aTreeOfAnotherShapeFailsInsteadOfGuessing() {
        class Switch implements Statement {
            @Override
            public Fakes.Position getStart() {
                return at(1, 1);
            }

            @Override
            public Fakes.Position getEnd() {
                return at(1, 2);
            }
        }
        IllegalStateException noCases = assertThrows(IllegalStateException.class, () -> LegacyTree.convert(new Fakes.Page(false, new Switch()), 10));
        assertTrue(noCases.getMessage().contains("not of a known shape"));
        class BrokenPage {
            public String getStatements() {
                return "none";
            }
        }
        assertThrows(IllegalStateException.class, () -> LegacyTree.convert(new BrokenPage(), 10));
    }

    @Test
    void aCycleIsNotFollowedForEver() {
        // a statement that holds itself: the page holds a component both as a statement and as a field, so a statement seen twice is left out
        Fakes.TagImpl loop = Fakes.tag(at(1, 1), "loop", null);
        Fakes.Page page = new Fakes.Page(false, loop, loop);
        assertEquals(1, ((List<?>) LegacyTree.convert(page, 10).get("body")).size());
    }
}
