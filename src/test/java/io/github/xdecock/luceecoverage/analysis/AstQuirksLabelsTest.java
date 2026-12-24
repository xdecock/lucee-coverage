package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/** The mapping of the probe's answers (q1 .. q15) to the labels of {@code capabilities().astQuirks}. */
class AstQuirksLabelsTest {

    private static Map<String, Object> answers(String state) {
        Map<String, Object> probe = new HashMap<>();
        for (String quirk : AstQuirks.LABELS.keySet()) {
            probe.put(quirk, state);
        }
        return probe;
    }

    @Test
    void theTableHasFifteenLabelsAndTheOnesOfTheContract() {
        assertEquals(15, AstQuirks.LABELS.size());
        assertEquals("ast-call-extent-before-semicolon", AstQuirks.LABELS.get("q8"));
        assertEquals("ast-do-while-without-start", AstQuirks.LABELS.get("q9"));
        assertEquals("ast-var-children-without-position", AstQuirks.LABELS.get("q10"));
        assertEquals("ast-else-if-spans-chain", AstQuirks.LABELS.get("q11"));
        assertEquals("ast-unary-plus-without-node", AstQuirks.LABELS.get("q12"));
        assertEquals("ast-lowered-tag-shares-extent", AstQuirks.LABELS.get("q13"));
        assertEquals("ast-parenthesis-not-in-extent", AstQuirks.LABELS.get("q14"));
        assertEquals("ast-index-literal-as-string", AstQuirks.LABELS.get("q15"));
        assertEquals("ast-extent-trailing-whitespace", AstQuirks.LABELS.get("q1"));
        assertEquals("ast-statement-starts-after-keyword", AstQuirks.LABELS.get("q2"));
        assertEquals("ast-child-before-parent", AstQuirks.LABELS.get("q3"));
        assertEquals("ast-node-without-position", AstQuirks.LABELS.get("q4"));
        assertEquals(15, new TreeSet<>(AstQuirks.LABELS.values()).size(), "the labels are distinct");
    }

    @Test
    void everyPresentQuirkIsInSorted() {
        List<String> labels = AstQuirks.labels(answers("true"));
        assertEquals(15, labels.size());
        assertEquals(List.copyOf(new TreeSet<>(AstQuirks.LABELS.values())), labels);
    }

    @Test
    void anAbsentOrUnknownQuirkIsOut() {
        assertEquals(List.of(), AstQuirks.labels(answers("false")));
        assertEquals(List.of(), AstQuirks.labels(answers("unknown")));
        Map<String, Object> probe = answers("true");
        probe.put("q6", "false");
        probe.put("q7", "unknown");
        List<String> labels = AstQuirks.labels(probe);
        assertEquals(13, labels.size());
        assertTrue(!labels.contains("ast-member-first-part-only") && !labels.contains("ast-column-base-differs"));
    }

    @Test
    void aMissingKeyIsOut() {
        Map<String, Object> probe = new HashMap<>();
        probe.put("q9", "true");
        probe.put("q1", "true");
        assertEquals(List.of("ast-do-while-without-start", "ast-extent-trailing-whitespace"), AstQuirks.labels(probe));
        assertEquals(List.of(), AstQuirks.labels(new HashMap<>()));
        assertEquals(List.of(), AstQuirks.labels(null));
    }

    @Test
    void theThreeLastWordsComeFromQ11ToQ13() {
        Map<String, Object> probe = new HashMap<>();
        probe.put("q13", "true");
        probe.put("q11", "true");
        probe.put("q12", "true");
        assertEquals(List.of("ast-else-if-spans-chain", "ast-lowered-tag-shares-extent", "ast-unary-plus-without-node"), AstQuirks.labels(probe));
        probe.put("q12", "false");
        probe.put("q13", "unknown");
        assertEquals(List.of("ast-else-if-spans-chain"), AstQuirks.labels(probe));
    }

    @Test
    void garbageAndTheOtherKeysAreOut() {
        Map<String, Object> probe = new HashMap<>();
        probe.put("q1", "TRUE");
        probe.put("q2", Boolean.TRUE);
        probe.put("q3", null);
        probe.put("q4", "yes");
        probe.put("q5", Map.of("q5", "true"));
        probe.put("q16", "true");
        probe.put("parts", Map.of("q6", "true"));
        probe.put("evidence", Map.of("q7", "true"));
        probe.put("parser", "true");
        probe.put("error", "true");
        probe.put("q8", "true");
        assertEquals(List.of("ast-call-extent-before-semicolon"), AstQuirks.labels(probe));
    }
}
