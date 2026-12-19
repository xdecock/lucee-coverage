package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;

import org.junit.jupiter.api.Test;

class ExpressionLinesTest {

    private static String lines(String source) {
        BitSet set = ExpressionLines.scan(source);
        StringBuilder out = new StringBuilder();
        for (int i = set.nextSetBit(0); i >= 0; i = set.nextSetBit(i + 1)) {
            out.append(out.length() == 0 ? "" : ",").append(i);
        }
        return out.toString();
    }

    @Test
    void theOperatorsOfAnExpressionWithABranch() {
        assertEquals("1,2,3,4,5", lines("a = b ? c : d;\ne = f ?: g;\nh = i && j;\nk = l || m;\nif ( n and o ) {"));
        assertEquals("1", lines("if ( a OR b ) {\n"));
    }

    @Test
    void nothingForCodeWithoutOne() {
        assertEquals("", lines("x = 1;\nif ( a == b ) {\n  y = android + color + oracle + 'sand';\n}\nreturn x;\n"));
    }

    @Test
    void aStatementOnSeveralLinesIsTakenWhole() {
        assertEquals("2,3,4", lines("x = 1;\ny = foo(a,\n  b ? 1 : 2,\n  c);\nz = 3;"));
    }

    @Test
    void windowsAndOldMacLineBreaksCountLikeUnixOnes() {
        assertEquals("3", lines("a = 1;\r\nb = 2;\r\nc = d ? 1 : 2;\r\ne = 3;"));
        assertEquals("3", lines("a = 1;\rb = 2;\rc = d ? 1 : 2;\re = 3;"));
    }

    @Test
    void aTagConditionIsFound() {
        assertEquals("2", lines("<cfset x = 1>\n<cfif a and b>\n</cfif>"));
    }

    @Test
    void aLastLineWithoutABreakIsLooked() {
        assertEquals("2", lines("a = 1;\nb = c ? 1 : 2;"));
    }
}
