package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EngineTraitsTest {

    private static List<String> words(String csv) {
        return csv == null || csv.isBlank() ? List.of() : List.of(csv.split(" "));
    }

    // version, parser can parse, ternary duplicated (the probe), expected limits (space separated)
    @ParameterizedTest(name = "{0} canParse={1} ternaryDuplicated={2} -> [{3}]")
    @CsvSource(delimiter = '|', value = {
        "5.3.12.1       | true  | false | try-finally-return",
        "5.4.8.2        | true  | false | try-finally-return",
        "6.2.9.4        | true  | false | try-finally-return",
        "7.0.0.294-SNAPSHOT | true | false | try-finally-return",
        "7.0.0.296      | true  | false | try-finally-return",
        "7.0.1.50       | true  | false | try-finally-return",
        "7.0.1.100      | true  | true  | ternary-spans try-finally-return",
        "7.0.6.10       | true  | true  | ternary-spans try-finally-return",
        "7.1.2.80       | true  | true  | ternary-spans try-finally-return",
        "7.1.2.81       | true  | true  | ternary-spans",
        "7.1.2.129      | true  | true  | ternary-spans",
        "7.1.2.130      | true  | false | ''",
        "7.1.2.195      | true  | false | ''",
        "8.0.0.310      | true  | false | ''",
        "5.3.12.1       | false | false | ''",
        "7.0.0.395      | false | false | ''",
        "unknown        | true  | false | ''",
    })
    void limitsByEngine(String version, boolean canParse, boolean ternaryDuplicated, String expected) {
        String want = "''".equals(expected) ? "" : expected;
        assertEquals(words(want), EngineTraits.limits(version, canParse, ternaryDuplicated));
    }

    @ParameterizedTest(name = "{0} -> [{1}]")
    @CsvSource(delimiter = '|', value = {
        "5.3.12.1       | constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged",
        "6.0.4.10       | constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged",
        "6.1.0.0        | constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged",
        "6.1.2.47       | constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged",
        "7.0.0.294-SNAPSHOT | constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged",
        "7.0.6.10       | constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged",
        "7.1.2.80       | constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged",
        "7.1.2.81-SNAPSHOT | constant-output-merged default-arguments-unlogged static-blocks-unlogged",
        "7.1.2.195      | constant-output-merged default-arguments-unlogged static-blocks-unlogged",
        "8.0.0.310      | constant-output-merged default-arguments-unlogged static-blocks-unlogged",
        "unknown        | ''",
        "''             | ''",
    })
    void quirksByEngine(String version, String expected) {
        String want = "''".equals(expected) ? "" : expected;
        assertEquals(words(want), EngineTraits.quirks("''".equals(version) ? "" : version));
    }

    @Test
    void theCutoffsAreComparedNumericallyInFieldOrder() {
        assertTrue(EngineTraits.before("7.1.2.9", new int[] {7, 1, 2, 81}));      // 9 < 81, not "9" > "81"
        assertTrue(EngineTraits.before("7.0.9.999", new int[] {7, 1, 0, 0}));
        assertTrue(EngineTraits.before("6.2.9.4", new int[] {7, 0, 0, 0}));
        assertFalse(EngineTraits.before("7.1.2.81", new int[] {7, 1, 2, 81}));    // the cutoff itself is the first fixed build
        assertFalse(EngineTraits.before("7.1.10.0", new int[] {7, 1, 2, 81}));
        assertFalse(EngineTraits.before("not a version", new int[] {7, 1, 2, 81}));
        assertFalse(EngineTraits.before(null, new int[] {7, 1, 2, 81}));
    }

    @Test
    void aVersionIsFourNumbersAndAnIgnoredSuffix() {
        assertArrayEquals(new int[] {7, 1, 2, 80}, EngineTraits.parse("7.1.2.80-SNAPSHOT"));
        assertArrayEquals(new int[] {7, 1, 0, 0}, EngineTraits.parse("7.1"));
        assertArrayEquals(new int[] {8, 0, 0, 310}, EngineTraits.parse(" 8.0.0.310 "));
        assertNull(EngineTraits.parse("7"));
        assertNull(EngineTraits.parse("x.y"));
        assertNull(EngineTraits.parse(null));
    }

    @Test
    void theWordsAreSortedAndFixed() {
        for (String v : List.of("5.3.12.1", "7.0.6.10", "7.1.2.80", "8.0.0.310")) {
            List<String> q = EngineTraits.quirks(v);
            assertEquals(q.stream().sorted().collect(java.util.stream.Collectors.toList()), q, v);
            List<String> l = EngineTraits.limits(v, true, true);
            assertEquals(l.stream().sorted().collect(java.util.stream.Collectors.toList()), l, v);
        }
    }

    @Test
    void theStaticWordFollowsTheProbeWhenItAnswers() {
        String v = "7.1.2.195";
        assertEquals(words("constant-output-merged default-arguments-unlogged"), EngineTraits.quirks(v, Map.of("static-blocks-unlogged", "false")), "the static block is logged: no word");
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("static-blocks-unlogged", "true")));
        // not known: what it always said
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("static-blocks-unlogged", "unknown")));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of()));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, null));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("static-blocks-unlogged", "garbage")));
    }

    @Test
    void theConstantOutputWordFollowsTheProbeWhenItAnswers() {
        String v = "8.0.0.310";
        assertEquals(words("default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("constant-output-merged", "false")));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("constant-output-merged", "unknown")));
    }

    @Test
    void theProbeAnswersOfTheOtherWordsChangeNothingYetAndATrueDefaultWordChangesNothing() {
        Map<String, String> all = Map.of("do-statement-logged", "true", "default-arguments-unlogged", "true", "try-finally-return", "true", "static-blocks-unlogged", "false");
        assertEquals(words("constant-output-merged default-arguments-unlogged"), EngineTraits.quirks("7.1.2.195", all));
        assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure"), EngineTraits.quirks("5.3.12.1", all));
    }

    @Test
    void theDefaultWordFollowsTheProbeWhenItAnswers() {
        String v = "7.1.2.195";
        // the agent started with defaults=all logs the literal default of the control: no word
        assertEquals(words("constant-output-merged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("default-arguments-unlogged", "false")));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("default-arguments-unlogged", "true")));
        // not known: what it always said
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("default-arguments-unlogged", "unknown")));
        assertEquals(words("constant-output-merged default-arguments-unlogged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("default-arguments-unlogged", "garbage")));
        assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure"), EngineTraits.quirks("5.3.12.1", Map.of("static-blocks-unlogged", "false")));
        assertEquals(words("constant-output-merged do-statement-logged log-compile-failure"), EngineTraits.quirks("5.3.12.1", Map.of("static-blocks-unlogged", "false", "default-arguments-unlogged", "false")));
    }

    @Test
    void theLogCompileWordFollowsTheAgentsFreshLabelsWhereTheTableHasIt() {
        for (String v : List.of("5.3.12.1", "5.4.8.2", "6.0.4.10")) {
            // the agent says "false" while its rewrite is in effect: no word, the others unchanged
            assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged static-blocks-unlogged"), EngineTraits.quirks(v, Map.of("log-compile-failure", "false")), v);
            // not in effect ("true"), not known, garbage, no answer: the bundle's truth, what the table says
            for (Object answer : new Object[] {"true", "unknown", "garbage"}) {
                assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged"),
                    EngineTraits.quirks(v, Map.of("log-compile-failure", answer)), v + " " + answer);
            }
            assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged"), EngineTraits.quirks(v, Map.of()), v);
            assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged"), EngineTraits.quirks(v, null), v);
            assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged log-compile-failure static-blocks-unlogged"), EngineTraits.quirks(v), v);
        }
    }

    @Test
    void theLogCompileWordIsNeverThereOutsideTheRangeWhateverTheAnswer() {
        for (String v : List.of("6.1.0.0", "6.2.9.4", "7.1.2.195", "8.0.0.310")) {
            for (Object answer : new Object[] {"true", "false", "unknown"}) {
                assertFalse(EngineTraits.quirks(v, Map.of("log-compile-failure", answer)).contains("log-compile-failure"), v + " " + answer);
            }
        }
        assertEquals(words(""), EngineTraits.quirks("unknown", Map.of("log-compile-failure", "true")));
    }

    @Test
    void theProbeKeepsAllTheVersionBoundWordsAndAddsNothingToAnUnreadableVersion() {
        assertEquals(words("constant-output-merged default-arguments-unlogged do-statement-logged"), EngineTraits.quirks("7.1.2.80", Map.of("static-blocks-unlogged", "false")));
        assertEquals(words(""), EngineTraits.quirks("unknown", Map.of("static-blocks-unlogged", "true")));
    }

    @Test
    void probedIsTheReusableRule() {
        assertTrue(EngineTraits.probed("w", false, Map.of("w", "true")));
        assertFalse(EngineTraits.probed("w", true, Map.of("w", "false")));
        assertTrue(EngineTraits.probed("w", true, Map.of("w", "unknown")));
        assertFalse(EngineTraits.probed("w", false, null));
        assertTrue(EngineTraits.probed("w", true, Map.of("other", "false")));
    }
}
