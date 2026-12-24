package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;

import org.junit.jupiter.api.Test;

/** A page class name is relative to its mapping: two class loaders can each have a page of one name. */
class SameNameTest {

    private static BitSet lines(int... numbers) {
        BitSet set = new BitSet();
        for (int number : numbers) {
            set.set(number);
        }
        return set;
    }

    @Test
    void aPageLeftOutTakesNoProbeFromAWantedPageOfTheSameName() {
        Hook.filtered("samename.first_cfm$cf", false);
        assertTrue(Hook.isLeftOut("samename.first_cfm$cf"));
        Hook.filtered("samename.first_cfm$cf", true);
        assertFalse(Hook.isLeftOut("samename.first_cfm$cf"));

        Hook.filtered("samename.second_cfm$cf", true);
        Hook.filtered("samename.second_cfm$cf", false);
        assertFalse(Hook.isLeftOut("samename.second_cfm$cf"));
    }

    @Test
    void theLinesOfTwoPagesOfOneNameAreBothKept() {
        Probes.candidates("samename.lines_cfm$cf", lines(1));
        Probes.candidates("samename.lines_cfm$cf", lines(5));

        assertEquals(lines(1, 5), Probes.takeCandidates("samename.lines_cfm$cf"));
        assertNull(Probes.takeCandidates("samename.lines_cfm$cf"));
    }

    @Test
    void aPageThatCannotBeReadKeepsAllItsProbesWhateverItsNamesakeSays() {
        Probes.candidates("samename.unread_cfm$cf", null);
        Probes.candidates("samename.unread_cfm$cf", lines(3));

        assertNull(Probes.takeCandidates("samename.unread_cfm$cf"));
    }
}
