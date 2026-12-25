package io.github.xdecock.luceecoverage.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** The per-request tests again over the Proxy fallback. */
class HookRequestsProxyTest extends HookRequestsTest {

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
}
