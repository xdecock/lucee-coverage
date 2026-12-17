package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.Test;

/** The per-statement cache of {@link Recorder.State}: which counter a (template, id, offset) is allowed to reuse. */
class RecorderStateTest {

    private final Recorder.State state = new Recorder.State();
    private final Object template = new Object();

    @Test
    void reusesTheCounterOfTheSameStatement() {
        LongAdder counter = state.counter("/app/A.cfc", 10);
        state.cache(template, "3", 10, counter);

        assertSame(counter, state.site(template, "3", 10));
    }

    @Test
    void doesNotReuseItForTheSameIdAtAnotherOffset() {
        // A closure defined in another file runs for this template and reports an id this template also uses.
        state.cache(template, "3", 10, state.counter("/app/A.cfc", 10));

        assertNull(state.site(template, "3", 42));
    }

    @Test
    void knowsNothingOfAnotherTemplateOrId() {
        state.cache(template, "3", 10, state.counter("/app/A.cfc", 10));

        assertNull(state.site(new Object(), "3", 10));
        assertNull(state.site(template, "4", 10));
    }

    @Test
    void ignoresAStatementWithoutAnId() {
        state.cache(template, null, 10, state.counter("/app/A.cfc", 10));

        assertNull(state.site(template, null, 10));
    }

    @Test
    void aNewStateStartsEmpty() {
        state.cache(template, "3", 10, state.counter("/app/A.cfc", 10));

        assertNull(new Recorder.State().site(template, "3", 10));
    }
}
