package io.github.xdecock.luceecoverage.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** The whole of {@link HookLogTest} again, with the generated class switched off: the Proxy fallback does the same. */
class HookLogProxyTest extends HookLogTest {

    private boolean was;

    @BeforeEach
    void proxyOnly() {
        was = Hook.generated;
        Hook.generated = false;
    }

    @AfterEach
    void restore() {
        Hook.generated = was;
    }

    @Override
    boolean expectGenerated() {
        return false;
    }
}
