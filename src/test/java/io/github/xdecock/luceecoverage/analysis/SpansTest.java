package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SpansTest {

    private static int[] complete(String source, String part) {
        int from = source.indexOf(part);
        return new Spans(source).complete(from, from + part.length());
    }

    @Test
    void aDottedNameShortenedByTheParserIsCompleted() {
        String source = "x = a ? url.name : 2;";
        // the parser reports "url" for url.name
        assertArrayEquals(new int[] {8, 16}, complete(source, "url"));
    }

    @Test
    void aCallWhoseEndStopsAtTheCalleeIsCompletedOverItsArguments() {
        String source = "if (a.f(1, 2) && b) {}";
        assertArrayEquals(new int[] {4, 13}, complete(source, "a.f"));
    }

    // A call whose end the parser gives short, wherever it stops among the tokens of the call: the opening bracket taken after the callee is
    // followed by the rest of its group, so the span is the whole call (or chain), never "a.f(" and never a shorter one.
    @Test
    void aCallIsCompletedFromAnyEndBetweenItsCalleeAndItsLastBracket() {
        String[][] calls = {
            {"a.f", "a.f()"}, {"a.f", "a.f(1)"}, {"a.f", "a.f(1, 2)"}, {"f", "f(a, b, c)"},
            {"a.f", "a.f(g(1, h(2)), 3)"}, {"a.f", "a.f((1 + 2) * (3), [4, [5]], {k: {j: 1}})"},
            {"a.f", "a.f(\")\", \"(\", 'a'')b', \"q\"\"(\")"}, {"a.f", "a.f(\"#g(\")\")#\", 2)"},
            {"a.f", "a.f(1 /* ) ( */, // ) (\n\t\t2)"}, {"a.f", "a.f(1 <!--- ) <!--- ( ---> ) --->, 2)"},
            {"a.b", "a.b(1).c().d(2, 3)"}, {"a.b", "a.b(1)\n\t\t.c(2)"}, {"a.b", "a.b(1)?.c(2)"}, {"a.f", "a.f(1)[2](3, 4)"},
            {"f", "f(function(x) { return x; }, (y) => y)"},
        };
        for (String[] call : calls) {
            String source = "x = " + call[1] + " && z;";
            Spans spans = new Spans(source);
            for (int to = 4 + call[0].length(); to <= 4 + call[1].length(); to++) {
                // a parser ends a node at the end of a token: not inside a name, and not on the dot of a member access
                if (Character.isLetterOrDigit(source.charAt(to - 1)) && Character.isLetterOrDigit(source.charAt(to))
                    || source.charAt(to - 1) == '.') {
                    continue;
                }
                assertArrayEquals(new int[] {4, 4 + call[1].length()}, spans.complete(4, to), call[1] + " from the end " + source.substring(4, to));
            }
        }
    }

    @Test
    void whitespaceAtTheEndsIsTrimmed() {
        assertArrayEquals(new int[] {4, 5}, complete("x = a  ", " a "));
    }

    @Test
    void aRangeThatCannotBeClosedIsNotGiven() {
        assertArrayEquals(new int[] {8, 17}, new Spans("x = a ? b::\n\tname : 2;").complete(8, 13), "7.1: an end after the blanks that follow the ::");
        assertNull(new Spans("f(a, b").complete(0, 6), "unbalanced");
        assertNull(new Spans("a &&").complete(0, 4), "ends with an operator");
        assertNull(new Spans("abc").complete(2, 9), "outside the text");
    }

    @Test
    void theBracketsOfAGroupAroundAPartAreItsOwn() {
        String source = "x = (a || b) && c;";
        assertArrayEquals(new int[] {4, 12}, complete(source, "a || b"));
    }

    @Test
    void positionsAreOneBasedLinesAndUtf16Columns() {
        Spans spans = new Spans("ab\n\ud83d\ude00c d");
        Spans.Position p = spans.position(7); // "d": the astral character counts for two units, so it is column 5
        assertEquals(2, p.line);
        assertEquals(5, p.column);
        assertEquals(1, spans.position(0).line);
        assertEquals(3, spans.position(2).column);
    }

    @Test
    void conformanceTellsTheReason() {
        assertEquals("", Spans.conformance("a && b"));
        assertEquals("blank", Spans.conformance("  "));
        assertEquals("unbalanced", Spans.conformance("f(a"));
        assertEquals("operator", Spans.conformance("a +"));
        assertEquals("operator", Spans.conformance("and b"));
    }

    // The end the parser gives a MemberExpression: the end of the first name on Lucee 7.1 (this.name: column 9), the end of the whole chain on 8.0 (column 14).
    // The completed span must be the same for both, on a chain over several lines.
    @Test
    void aMultiLineMemberChainIsTheSameWhateverEndTheParserGives() {
        String chain = "n.b\n\t\t.c\n\t\t?.d(1,\n\t\t\t2)";
        String source = "x = a\n\t? " + chain + "\n\t: z;";
        int from = source.indexOf("n.b");
        int fullEnd = from + chain.length();
        int shortEnd = from + "n".length(); // 7.1: the end of the first name
        int[] expected = {from, fullEnd};
        assertArrayEquals(expected, new Spans(source).complete(from, fullEnd), "8.0: the full end");
        assertArrayEquals(expected, new Spans(source).complete(from, shortEnd), "7.1: the short end");
        assertEquals(5, new Spans(source).position(fullEnd).line);
        assertEquals(chain, source.substring(expected[0], expected[1]));
    }

    @Test
    void aChainBrokenAfterTheDotIsCompletedToTheNameOnTheNextLine() {
        String chain = "n.z.\n\t\t\tw";
        String source = "x = a || " + chain + ";";
        int from = source.indexOf("n.z");
        int[] expected = {from, from + chain.length()};
        assertArrayEquals(expected, new Spans(source).complete(from, from + "n.z".length()), "7.1: ends before the last dot");
        assertArrayEquals(expected, new Spans(source).complete(from, from + chain.length()), "8.0: the full end");
        assertArrayEquals(new int[] {4, 5}, new Spans("x = a.\n;").complete(4, 5), "a dot with no name after it is not taken");
    }

    // Lucee 7.1 ends the MemberExpression of a static access right after the "::" (8.0: after the name): both give the whole access.
    @Test
    void aStaticAccessEndedByTheParserAfterTheDoubleColonIsCompletedToTheName() {
        String source = "var b = arguments.compiledClass::codeProfilerBlueprint ?: null;";
        int from = source.indexOf("arguments");
        int[] expected = {from, source.indexOf(" ?:")};
        assertArrayEquals(expected, new Spans(source).complete(from, source.indexOf("codeProfilerBlueprint")), "7.1: the end after the ::");
        assertArrayEquals(expected, new Spans(source).complete(from, expected[1]), "8.0: the full end");
        String chain = "x = a::b.c(1) ?: d;";
        assertArrayEquals(new int[] {4, 13}, new Spans(chain).complete(4, 7), "a::b.c(1) from the end after a::");
        assertArrayEquals(new int[] {4, 8}, new Spans("x = a::b ?: d;").complete(4, 7), "a::b from the end after a::");
        assertArrayEquals(new int[] {8, 17}, new Spans("x = a ? b::\n\tname : 2;").complete(8, 11), "a name on the next line");
        assertNull(new Spans("x = a ? b:: : 2;").complete(8, 11), "a :: with no name is not completed");
    }

    // Lucee 8.0 ends the node of a last operand after the comment of its line (BaseSpec.cfc of TestBox: 1140:5-1140:92 for a span that ends at 73).
    @Test
    void aTrailingLineCommentIsNotPartOfTheSpan() {
        String operand = "arguments.runner.canRunSpec( arguments.spec, arguments.testResults )";
        String source = "if (\n\t\ta && // c1\n\t\t" + operand + " // In test results\n\t) {}";
        int from = source.indexOf(operand);
        int[] expected = {from, from + operand.length()};
        assertArrayEquals(expected, new Spans(source).complete(from, from + operand.length()), "7.1: the end of the call");
        int overlong = source.indexOf("\n\t)"); // 8.0: the end of the line comment
        assertArrayEquals(expected, new Spans(source).complete(from, overlong), "8.0: after the comment");
        int next = source.indexOf(")", overlong); // an end at the next token
        assertArrayEquals(expected, new Spans(source).complete(from, next), "an end at the next token");
    }

    @Test
    void aBlockCommentAfterTheOperandIsNotPartOfTheSpan() {
        String source = "x = a || foo(b) /* after */ || c;";
        int from = source.indexOf("foo");
        int[] expected = {from, from + "foo(b)".length()};
        assertArrayEquals(expected, new Spans(source).complete(from, source.indexOf("||", from)), "the end is before the next operator");
        assertArrayEquals(expected, new Spans(source).complete(from, from + "foo(b) /* after */".length()), "the end after the comment");
        String tag = "<cfif a && foo(b) <!--- after ---> && c>";
        int tagFrom = tag.indexOf("foo");
        assertArrayEquals(new int[] {tagFrom, tagFrom + 6}, new Spans(tag).complete(tagFrom, tag.indexOf("&&", tagFrom)), "a tag comment");
    }

    @Test
    void aCommentBeforeTheOperandIsNotPartOfTheSpan() {
        String source = "x = a && // c1\n\t/* c2 */ b;";
        int from = source.indexOf("// c1");
        int[] expected = {source.indexOf("b;"), source.indexOf("b;") + 1};
        assertArrayEquals(expected, new Spans(source).complete(from, source.indexOf(";")), "the start on the comment");
        assertArrayEquals(expected, new Spans(source).complete(source.indexOf("/* c2"), source.indexOf(";")));
    }

    @Test
    void aCommentInsideASpanIsKeptAndItsBracketsAndQuotesMeanNothing() {
        String source = "x = a && foo( // it's ) \" (\n\t\tb /* ] */ ) // end\n\t&& c;";
        int from = source.indexOf("foo");
        int end = source.indexOf(" // end");
        int[] expected = {from, end};
        assertArrayEquals(expected, new Spans(source).complete(from, from + 3), "completed over the comment inside the call");
        assertArrayEquals(expected, new Spans(source).complete(from, source.indexOf("\n\t&&")), "an end after the comment");
        String chain = "x = n.b. /* c */ c // l\n\t\t.d;";
        int cFrom = chain.indexOf("n.b");
        assertArrayEquals(new int[] {cFrom, chain.indexOf(";")}, new Spans(chain).complete(cFrom, cFrom + 3), "a chain with comments inside");
    }

    @Test
    void conformanceRefusesACommentAtAnEndAndAllowsOneInside() {
        assertEquals("comment at an end", Spans.conformance("a // c"));
        assertEquals("comment at an end", Spans.conformance("a /* c */"));
        assertEquals("comment at an end", Spans.conformance("/* c */ a"));
        assertEquals("comment at an end", Spans.conformance("a <!--- c --->"));
        assertEquals("blank", Spans.conformance("// only a comment"));
        assertEquals("", Spans.conformance("a && // it's\n\tb"));
        assertEquals("", Spans.conformance("f(a /* ) */, 'x // y')"));
    }

    @Test
    void theBracketsOfAnOperandAreItsOwnWithBlanksOrCommentsBetween() {
        String plain = "x = a || ( b == 2 );";
        assertArrayEquals(new int[] {9, 19}, complete(plain, "b == 2"));
        String commented = "x = a || (\n  // is b set?\n  b == 2\n  /* ok */ );";
        int from = commented.indexOf('(');
        assertArrayEquals(new int[] {from, commented.indexOf(')') + 1}, complete(commented, "b == 2"));
    }

    @Test
    void aCommentThatHoldsAQuoteDoesNotKeepTheBracketsOut() {
        // the quote in the comment means nothing to the scan, so the brackets still enclose the operand
        String source = "x = a || (\n  // it's b\n  b == 2 );";
        assertArrayEquals(new int[] {source.indexOf('('), source.indexOf(')') + 1}, complete(source, "b == 2"));
    }

    // ---- offsets and conditions ----

    private static String condition(String source, String test) {
        int from = source.indexOf(test);
        Spans spans = new Spans(source);
        Spans.Span span = spans.condition(from, from + test.length());
        return span == null ? null : source.substring(span.from.offset, span.to.offset);
    }

    @Test
    void aPositionCarriesItsOffset() {
        Spans spans = new Spans("ab\n\ud83d\ude00c d");
        Spans.Position p = spans.position(7);
        assertEquals(7, p.offset);
        assertEquals(0, spans.position(0).offset);
    }

    @Test
    void theOffsetsAndTheLinesAndColumnsOfASpanAgree() {
        String source = "if (a) {\r\n\tx = \ud83d\ude00 ? bb : (c || d);\r\n}\r\n";
        Spans spans = new Spans(source);
        int from = source.indexOf("c || d");
        Spans.Span span = spans.close(from, from + 6);
        assertEquals("(c || d)", source.substring(span.from.offset, span.to.offset));
        assertEquals(2, span.from.line);
        assertEquals(source.indexOf('(', from - 2) - (source.indexOf('\n') + 1) + 1, span.from.column);
    }

    @Test
    void theConditionOfAnIfLeavesTheBracketsOfTheStatementOut() {
        assertEquals("a && b", condition("if (a && b) {}", "a && b"));
        assertEquals("a", condition("if ( a ) {}", "a"));
        assertEquals("a", condition("IF (a) {}", "a"));
        assertEquals("a", condition("else if(a){}", "a"));
    }

    @Test
    void theConditionKeepsTheBracketsOfTheExpression() {
        // the parser reports a) && (b for (a) && (b)
        String source = "if ((a) && (b)) {}";
        assertEquals("(a) && (b)", condition(source, "a) && (b"));
        assertEquals("(a && b)", condition("if ((a && b)) {}", "a && b"));
        assertEquals("!(a)", condition("if (!(a)) {}", "!(a)"));
    }

    @Test
    void theCommentsInsideTheBracketsOfTheStatementAreNotInTheCondition() {
        assertEquals("a", condition("if ( /* x */ a /* y */ ) {}", "a"));
        assertEquals("a && // c\n  b", condition("if (\n  a && // c\n  b\n) {}", "a && // c\n  b"), "several lines, a comment inside");
        // a comment inside the expression is part of it
        assertEquals("a && /* c */ b", condition("while (a && /* c */ b) {}", "a && /* c */ b"));
    }

    @Test
    void theConditionOfAWhileASwitchAndADoWhile() {
        assertEquals("a.b(1)", condition("while (a.b(1)) { }", "a"));
        assertEquals("a.b", condition("switch (a.b) { }", "a"));
        assertEquals("x < 3", condition("do { x++; } while (x < 3);", "x < 3"));
    }

    @Test
    void aForTestHasNoBracketsOfTheStatement() {
        assertEquals("i < 3", condition("for (var i = 0; i < 3; i++) {}", "i < 3"));
        assertEquals("(i < 3)", condition("for (var i = 0; (i < 3); i++) {}", "i < 3"));
    }

    @Test
    void aConditionThatCannotBeClosedIsNotGiven() {
        assertNull(new Spans("if (a &&) {}").condition(4, 8));
        assertNull(new Spans("if (a) {}").condition(40, 50));
    }

    private static String attribute(String source, String name) {
        Spans.Span span = new Spans(source).attribute(source.indexOf('<'), name);
        return span == null ? null : source.substring(span.from.offset, span.to.offset);
    }

    @Test
    void theValueOfAQuotedAttributeIsGivenWithoutItsQuotes() {
        assertEquals("x lt 3", attribute("<cfloop condition=\"x lt 3\" index=\"i\">", "condition"));
        assertEquals("x lt 3", attribute("<CFLOOP index='i' CONDITION = ' x lt 3 '>", "condition"));
        assertEquals("#a#", attribute("<cfswitch expression=\"#a#\">", "expression"));
        assertEquals("a is \"\"\"\"x", attribute("<cfloop condition=\"a is \"\"\"\"x\">", "condition"), "a doubled quote is part of the text, as written");
        assertEquals("a > b", attribute("<cfloop index=\"i\" condition=\"a > b\">", "condition"), "a > in the value is not the end of the tag");
        assertEquals("a\nand b", attribute("<cfloop condition=\"a\nand b\">", "condition"));
    }

    @Test
    void anAttributeThatIsNotThereIsNotGiven() {
        assertNull(attribute("<cfloop index=\"i\">", "condition"));
        assertNull(attribute("<cfloop condition=x>", "condition"), "not in quotes");
        assertNull(attribute("<cfloop condition=\"\">", "condition"), "blank");
        assertNull(attribute("<cfloop condition=\"a", "condition"), "not closed");
        assertNull(attribute("<cfloop index=\"condition\">", "condition"), "the text of another attribute is not an attribute");
    }

    @Test
    void theOffsetOfAnAttributeCountsAnAstralCharacterAsTwoUnits() {
        String source = "\ud83d\ude00 <cfloop condition=\"a\">";
        Spans.Span span = new Spans(source).attribute(3, "condition");
        assertEquals(source.indexOf("a\">"), span.from.offset);
        assertEquals(1, span.from.line);
        assertEquals(source.indexOf("a\">") + 1, span.from.column);
    }

    @Test
    void aCarriageReturnAloneEndsALineForPositionsAndComments() {
        String source = "x = 1;\ry = a && // why\r  b;\r";
        Spans spans = new Spans(source);
        Spans.Position b = spans.position(source.indexOf("b;"));
        assertEquals(3, b.line);
        assertEquals(3, b.column);
        // the comment ends with its line: the range ends on b, and starts on a
        int from = source.indexOf("a &&");
        assertArrayEquals(new int[] {from, source.indexOf("b;") + 1}, spans.complete(from, source.indexOf("b;") + 1));
        assertArrayEquals(new int[] {source.indexOf("b;"), source.indexOf("b;") + 1}, spans.complete(source.indexOf("//"), source.indexOf("b;") + 1));
        Spans crlf = new Spans("a\r\nb");
        assertEquals(2, crlf.position(3).line);
        assertEquals(1, crlf.position(3).column);
        assertEquals(1, crlf.position(2).line, "the line feed of a CRLF is the last character of its line");
    }
}
