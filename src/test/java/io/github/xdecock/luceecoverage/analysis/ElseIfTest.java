package io.github.xdecock.luceecoverage.analysis;

import static io.github.xdecock.luceecoverage.analysis.Nodes.at;
import static io.github.xdecock.luceecoverage.analysis.Nodes.block;
import static io.github.xdecock.luceecoverage.analysis.Nodes.node;
import static io.github.xdecock.luceecoverage.analysis.Nodes.program;
import static io.github.xdecock.luceecoverage.analysis.Nodes.statement;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ElseIfTest {

    /** The line of the if of an else if whose condition starts at the first Q of the text, on line {@code line}. */
    private static int lineOf(String text, int line) {
        return new ElseIf(null, text).line(text.indexOf('Q'), line);
    }

    @Test
    void theConditionOnTheLineOfTheIfStaysThere() {
        assertEquals(3, lineOf("a\nb\n} else if (Q == 2) {", 3));
    }

    @Test
    void aConditionOnTheNextLineGivesTheLineOfTheIf() {
        assertEquals(2, lineOf("a\n} else if (\n  Q == 2\n) {", 3));
    }

    @Test
    void anElseAndAnIfOnSeparateLinesGiveTheLineOfTheIf() {
        assertEquals(2, lineOf("} else\nif (Q == 2) {", 2));
        assertEquals(4, lineOf("} else\n\n\nif (\n\n Q == 2) {", 6));
    }

    @Test
    void commentsBetweenTheKeywordAndTheConditionAreSkipped() {
        assertEquals(1, lineOf("} else if ( // not the condition\n  Q == 2) {", 2));
        assertEquals(1, lineOf("} else if (/* a\n b */\n  Q == 2) {", 3));
        assertEquals(1, lineOf("} else if /* c */ ( Q == 2) {", 1));
        assertEquals(1, lineOf("} else if (\n // a \"quote\n  Q == 2) {", 3));
    }

    @Test
    void aCommentThatHoldsQuotesOrBlockMarkersIsStillAComment() {
        assertEquals(1, lineOf("} else if ( // a \"b//c\" /* d\n  Q == 2) {", 2));
        assertEquals(1, lineOf("} else if ( /* a // b */ // c */\n  Q == 2) {", 2));
    }

    @Test
    void aSourceThatCannotBeReadKeepsTheLineOfTheCondition() {
        assertEquals(7, new ElseIf("/no/such/file.cfc", null).line(12, 7));
    }

    @Test
    void whenItIsNotAnIfTheLineOfTheConditionIsKept() {
        assertEquals(2, lineOf("} else if (!\n Q) {", 2));
        assertEquals(5, lineOf("elif (Q", 5));
        assertEquals(5, lineOf("ifx (Q", 5));
        assertEquals(1, new ElseIf(null, "Q").line(0, 1));
    }

    @Test
    void aByteOrderMarkIsNotPartOfTheText() {
        assertEquals(1, new ElseIf(null, "\uFEFF} else if (\n Q) {").line(12, 2));
    }

    @Test
    void aUtf16FileIsReadByItsByteOrderMark(@org.junit.jupiter.api.io.TempDir java.io.File dir) throws Exception {
        java.io.File file = new java.io.File(dir, "u.cfc");
        String text = "} else if (\n Q) {";
        java.nio.file.Files.write(file.toPath(), ("\uFEFF" + text).getBytes("UTF-16LE"));
        assertEquals(text, new ElseIf(file.getPath(), null).text());
    }

    @Test
    void anElseIfDecisionIsOnTheLineOfItsIf() {
        // if (a) {} else if (\n b) {}: the else if has no position, its test starts on line 2
        String text = "if (a) {\n} else if (\n b) {\n}";
        Map<String, Object> test = at(node("Identifier", "name", "b"), 3, 1, text.indexOf('b'), 3, 2, text.indexOf('b') + 1);
        Map<String, Object> elseIf = node("IfStatement", "test", test, "consequent", block(statement(3, 25)));
        Map<String, Object> top = at(node("IfStatement", "test", at(node("Identifier", "name", "a"), 1, 4), "consequent", block(statement(1, 8)), "alternate", elseIf), 1, 0);
        List<Decisions.Decision> found = Decisions.find(program(top), new HashSet<>(), null, text);
        assertEquals(1, found.get(0).line);
        assertEquals(2, found.get(1).line);
        // without the text the line of the test is kept
        assertEquals(3, Decisions.find(program(top), new HashSet<>()).get(1).line);
    }

    @Test
    void aCarriageReturnAloneEndsALine() {
        assertEquals(2, lineOf("a\r} else if (\r  Q == 2\r) {", 3));
        assertEquals(4, lineOf("} else\r\r\rif (\r\r Q == 2) {", 6));
        assertEquals(1, lineOf("} else if ( // not the condition\r  Q == 2) {", 2));
        assertEquals(2, lineOf("a\r\n} else if (\r\n  Q == 2\r\n) {", 3), "a CRLF is one line end");
    }
}
