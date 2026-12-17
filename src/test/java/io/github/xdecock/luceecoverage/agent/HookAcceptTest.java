package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lucee.runtime.PageSource;

/**
 * {@link Hook#accept}. The filter is read once, when the class is initialised, from the system property the agent sets: a class
 * loader of its own gives each test a Hook that reads the property it wants.
 */
class HookAcceptTest {

    private static final String PROPERTY = "io.github.xdecock.luceecoverage.agent.args";

    /** Defines the agent's classes itself (the rest comes from the test's loader), so each instance has its own static state. */
    private static final class Isolated extends ClassLoader {
        Isolated() {
            super(HookAcceptTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("io.github.xdecock.luceecoverage.") || name.contains("Test")) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        byte[] bytes = in.readAllBytes();
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    } catch (java.io.IOException | NullPointerException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                return loaded;
            }
        }
    }

    private static Object accept(String args, Object pageSource) throws Exception {
        String before = System.getProperty(PROPERTY);
        try {
            if (args == null) {
                System.clearProperty(PROPERTY);
            } else {
                System.setProperty(PROPERTY, args);
            }
            Class<?> hook = new Isolated().loadClass("io.github.xdecock.luceecoverage.agent.Hook");
            Method accept = hook.getMethod("accept", Object.class, Object.class);
            return accept.invoke(null, pageSource, HookAcceptTest.class.getClassLoader());
        } finally {
            if (before == null) {
                System.clearProperty(PROPERTY);
            } else {
                System.setProperty(PROPERTY, before);
            }
        }
    }

    @Test
    void withoutOptionsEveryPageIsAccepted() throws Exception {
        assertEquals(Boolean.TRUE, accept(null, new PageSource("/any/a.cfm", null)));
    }

    @Test
    void aPageUnderAnIncludedFolderIsAcceptedAndAnotherIsNot(@TempDir File dir) throws Exception {
        String args = "include=" + dir.getPath();

        assertEquals(Boolean.TRUE, accept(args, new PageSource(dir.getPath() + "/a.cfm", null)));
        assertEquals(Boolean.FALSE, accept(args, new PageSource("/elsewhere/a.cfm", null)));
    }

    @Test
    void anExcludedPageIsRefused(@TempDir File dir) throws Exception {
        String args = "exclude=" + dir.getPath() + "/vendor";

        assertEquals(Boolean.FALSE, accept(args, new PageSource(dir.getPath() + "/vendor/lib.cfc", null)));
        assertEquals(Boolean.TRUE, accept(args, new PageSource(dir.getPath() + "/a.cfc", null)));
    }

    @Test
    void aFilterThatFailsAcceptsThePageAndSaysSo() throws Exception {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream before = System.err;
        System.setErr(new PrintStream(err));
        try {
            // not a page source: the display path cannot be read from it
            assertEquals(Boolean.TRUE, accept("include=/app", new Object()));
        } finally {
            System.setErr(before);
        }

        assertTrue(err.toString().contains("every page is instrumented"), err.toString());
    }
}
