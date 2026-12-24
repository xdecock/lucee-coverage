package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AgentTest {

    private static final String KEY = "org.osgi.framework.bootdelegation";
    private String saved;

    @BeforeEach
    void save() {
        saved = System.getProperty(KEY);
        System.clearProperty(KEY);
    }

    @AfterEach
    void restore() {
        if (saved == null) {
            System.clearProperty(KEY);
        } else {
            System.setProperty(KEY, saved);
        }
    }

    @Test
    void setsThePackageWhenNothingIsConfigured() {
        Agent.delegate("a.b");
        assertEquals("a.b", System.getProperty(KEY));
    }

    @Test
    void keepsWhatTheUserConfigured() {
        System.setProperty(KEY, "x.y.*, z");
        Agent.delegate("a.b");
        assertEquals("x.y.*, z,a.b", System.getProperty(KEY));
    }

    @Test
    void doesNotRepeatAPackage() {
        Agent.delegate("a.b");
        Agent.delegate("a.b");
        Agent.delegate("c");
        Agent.delegate("a.b");
        assertEquals("a.b,c", System.getProperty(KEY));
    }

    @Test
    void anEmptyValueIsReplaced() {
        System.setProperty(KEY, " ");
        Agent.delegate("a.b");
        assertEquals("a.b", System.getProperty(KEY));
    }
}
