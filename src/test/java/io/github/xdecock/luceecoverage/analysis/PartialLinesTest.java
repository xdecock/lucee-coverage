package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class PartialLinesTest {

    // line 1: "var f = function() { return 1; };"   line 2: "g();"   line 3: "if (a) { b(); } else { c(); }"
    private static final String SOURCE = "var f = function() { return 1; };\ng();\nif (a) { b(); } else { c(); }\n";

    private static Map<Object, Object> offsets(Object... pairs) {
        Map<Object, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    void aByteOrderMarkIsNotCountedByTheOffsets() {
        // offset 14 is the start of line 2 in the text without the mark
        assertEquals(1, PartialLines.find(offsets(14, 0L, 15, 1L), "\uFEFF<cfset a = 1>\n<cfset b = 2>\n").size());
        assertEquals(2, PartialLines.find(offsets(14, 0L, 15, 1L), "\uFEFF<cfset a = 1>\n<cfset b = 2>\n").get(0).get("line"));
    }

    @Test
    void aCarriageReturnAloneEndsALine() {
        assertEquals(2, PartialLines.find(offsets(7, 0L, 11, 1L), "a = 1;\r\nb();c();\r".replace("\r\n", "\r")).get(0).get("line"));
    }

    @Test
    void aStatementThatDidNotRunNextToOneThatDidIsAPartialLine() {
        // the assignment ran, the body of the function did not
        List<Map<String, Object>> found = PartialLines.find(offsets(0, 1L, 21, 0L, 34, 2L), SOURCE);
        assertEquals(1, found.size());
        Map<String, Object> partial = found.get(0);
        assertEquals(1, partial.get("line"));
        assertEquals("statements-not-run", partial.get("reason"));
        assertEquals(2, partial.get("statements"));
        assertEquals(1, partial.get("notRun"));
    }

    @Test
    void theKeysOfACfmlStructAreStrings() {
        List<Map<String, Object>> found = PartialLines.find(offsets("0", 1, "21", 0), SOURCE);
        assertEquals(1, found.size());
    }

    @Test
    void statementsThatAllRanOrAllDidNotAreNotPartial() {
        assertTrue(PartialLines.find(offsets(0, 1L, 21, 5L), SOURCE).isEmpty(), "run as often or not: both ran");
        assertTrue(PartialLines.find(offsets(0, 0L, 21, 0L), SOURCE).isEmpty(), "none ran: the line is 0, not partial");
    }

    @Test
    void aLineWithOneStatementIsNeverPartial() {
        assertTrue(PartialLines.find(offsets(0, 0L, 34, 1L, 39, 3L), SOURCE).isEmpty());
    }

    @Test
    void theLinesAreInOrderAndCountEachStatementOnTheLineItStartsOn() {
        // line 3 starts at offset 39: three statements (if, then, else), the else did not run; line 1 has two, one did not run
        List<Map<String, Object>> found = PartialLines.find(offsets(39, 1L, 48, 1L, 62, 0L, 21, 0L, 0, 1L), SOURCE);
        assertEquals(2, found.size());
        assertEquals(1, found.get(0).get("line"));
        assertEquals(3, found.get(1).get("line"));
        assertEquals(3, found.get(1).get("statements"));
        assertEquals(1, found.get(1).get("notRun"));
    }

    @Test
    void aCrlfFileHasTheSameLines() {
        String crlf = SOURCE.replace("\n", "\r\n");
        List<Map<String, Object>> found = PartialLines.find(offsets(0, 1L, 21, 0L, 41, 1L), crlf);
        assertEquals(1, found.size());
        assertEquals(1, found.get(0).get("line"));
    }
}
