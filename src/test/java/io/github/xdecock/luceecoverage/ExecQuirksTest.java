package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/** The rule of the execution probe over made-up records of the real subject (cfml/ExecProbeSubject.cfc): the words, the controls, the unknowns. */
class ExecQuirksTest {

    private static final String SOURCE = subject();

    private static String subject() {
        try {
            Path p = Paths.get("cfml/ExecProbeSubject.cfc");
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int offsetOfLine(int line) {
        int offset = 0;
        for (int i = 1; i < line; i++) {
            offset = SOURCE.indexOf('\n', offset) + 1;
        }
        return offset;
    }

    /** What a log records: one statement per named mark, hit once, plus the listed lines. */
    private static Map<Integer, Long> recorded(String... marks) {
        Map<String, Integer> mark = ExecQuirks.marks(SOURCE);
        Map<Integer, Long> out = new TreeMap<>();
        for (String m : marks) {
            out.put(offsetOfLine(mark.get(m)) + 8, 1L);
        }
        return out;
    }

    @Test
    void theSubjectHasEveryMark() {
        Map<String, Integer> mark = ExecQuirks.marks(SOURCE);
        for (String m : new String[] {"static", "do-pre", "do-open", "do-body", "do-after", "default", "default-body", "tf-pre", "tf-return", "tf-finally"}) {
            assertEquals(true, mark.containsKey(m), m);
        }
    }

    @Test
    void anEngineThatLogsTheDoLineAndNothingElseOfTheFour() {
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, recorded("do-open", "do-body", "default-body", "tf-return"), true, Arrays.asList(mark("tf-return")));
        assertEquals("true", r.get("do-statement-logged"));
        assertEquals("true", r.get("default-arguments-unlogged"));
        assertEquals("true", r.get("static-blocks-unlogged"));
        assertEquals("false", r.get("try-finally-return"));
    }

    @Test
    void anEngineThatLogsNoneOfThem() {
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, recorded("do-body", "default-body", "tf-return"), true,
            Arrays.asList(mark("tf-return"), mark("tf-return")));
        assertEquals("false", r.get("do-statement-logged"));
        assertEquals("true", r.get("try-finally-return"), "two jumps on the return of the try");
    }

    @Test
    void anEngineThatLogsTheDefaultAndTheStaticStatements() {
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, recorded("static", "do-body", "default", "default-body", "tf-return"), true, null);
        assertEquals("false", r.get("default-arguments-unlogged"));
        assertEquals("false", r.get("static-blocks-unlogged"));
        assertEquals("unknown", r.get("try-finally-return"), "no jump counts here");
    }

    @Test
    void aProbeThatDidNotRunKnowsNothing() {
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, Collections.emptyMap(), true, Collections.emptyList());
        for (String word : ExecQuirks.WORDS) {
            assertEquals("unknown", r.get(word), word);
        }
    }

    @Test
    void twoConstantsWithOneStatementAreMergedAndWithTwoAreNot() throws java.io.IOException {
        String template = new String(Files.readAllBytes(Paths.get("cfml/ExecProbeTemplate.cfm")), StandardCharsets.UTF_8);
        int first = template.indexOf("#\"fold-first\"#");
        int next = template.indexOf("#\"fold-next\"#");
        int control = template.indexOf("#probeControl#");
        Map<String, Object> merged = ExecQuirks.interpret(SOURCE, recorded("do-body"), true, null, template, Map.of(first, 1L, control, 1L));
        assertEquals("true", merged.get("constant-output-merged"));
        Map<String, Object> apart = ExecQuirks.interpret(SOURCE, recorded("do-body"), true, null, template, Map.of(first, 1L, next, 1L, control, 1L));
        assertEquals("false", apart.get("constant-output-merged"));
        Map<String, Object> notRun = ExecQuirks.interpret(SOURCE, recorded("do-body"), true, null, template, Map.of(first, 1L, control, 0L));
        assertEquals("unknown", notRun.get("constant-output-merged"));
    }

    @Test
    void aKeyThatDidNotRunIsNotAControl() {
        Map<Integer, Long> offsets = recorded("do-body", "default-body", "tf-return");
        offsets.replaceAll((k, v) -> 0L); // reported, never ran
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, offsets, true, null);
        assertEquals("unknown", r.get("do-statement-logged"));
    }

    @Test
    void aStaticBlockThatDidNotRunInsideTheProbeIsUnknown() {
        Map<String, Object> r = ExecQuirks.interpret(SOURCE, recorded("do-body", "default-body", "tf-return"), false, null);
        assertEquals("unknown", r.get("static-blocks-unlogged"));
        assertEquals("true", r.get("default-arguments-unlogged"));
    }

    @Test
    void noRecorderIsAllUnknownWithAReason() {
        Map<String, Object> r = ExecQuirks.unknown("no recorder");
        assertEquals("no recorder", r.get("reason"));
        List<String> words = Arrays.asList(ExecQuirks.WORDS);
        words.forEach(w -> assertEquals("unknown", r.get(w)));
    }

    private static int mark(String name) {
        return ExecQuirks.marks(SOURCE).get(name);
    }
}
