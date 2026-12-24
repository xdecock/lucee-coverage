package lucee.runtime.functions.dateTime;

import lucee.runtime.PageContext;

/** A stand-in for Lucee's now(): what the compiler calls for the expression default {@code x = now()}. */
public final class Now {
    private Now() {
    }

    public static Object call(PageContext pc) {
        return "now";
    }
}
