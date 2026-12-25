package lucee.runtime.type;

import lucee.runtime.PageContext;

/** A stand-in for Lucee's LiteralValue: what the compiler calls for the number {@code 1} (a literal). */
public final class LiteralValue {
    private LiteralValue() {
    }

    public static Number l1(PageContext pc) {
        return 1;
    }
}
