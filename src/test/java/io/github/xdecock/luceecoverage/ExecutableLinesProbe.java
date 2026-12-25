package io.github.xdecock.luceecoverage;

import java.util.Set;

/** Lets a test of another package ask {@link ExecutableLines} (package-private) what it lists for a page class. */
public final class ExecutableLinesProbe {
    private ExecutableLinesProbe() {
    }

    public static Set<Integer> offsets(Class<?> pageClass) throws Exception {
        return ExecutableLines.offsets(pageClass);
    }
}
