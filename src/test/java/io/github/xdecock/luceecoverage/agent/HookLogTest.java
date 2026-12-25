package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.HashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;
import lucee.runtime.engine.ExecutionLogFactory;

/**
 * The execution log the agent hands to Lucee, driven the way Lucee drives it, against stand-ins for Lucee's classes
 * (src/test/java/lucee): the hook only meets Lucee through the class loader it is given.
 */
class HookLogTest {

    /** The compiled page of a file. */
    static final class PageA extends Page {
        void statement(ExecutionLog log, int position, String id) {
            log.start(position, id);
        }
    }

    /** Another file's page, which a closure of the first one's file would run in. */
    static final class PageB extends Page {
        void statement(ExecutionLog log, int position, String id) {
            log.start(position, id);
        }
    }

    @TempDir
    File dir;

    private final ClassLoader loader = HookLogTest.class.getClassLoader();

    @BeforeEach
    @AfterEach
    void clean() {
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
    }

    private ExecutionLog logFor(PageSource source) {
        return (ExecutionLog) Hook.log(new PageContext(source), loader);
    }

    private String path(String name) {
        return Recorder.canonical(new File(dir, name).getPath());
    }

    private static long hits(String path, int position) {
        return Recorder.state().counter(path, position).sum();
    }

    @Test
    void aScratchRequestRecordsThroughTheLogWhileNothingRecordsAndNobodyElseDoes() {
        PageContext probePc = new PageContext(new PageSource(path("probe.cfm"), new PageA()));
        ExecutionLog probe = (ExecutionLog) Hook.log(probePc, loader);
        probePc.setExecutionLog(probe);
        ExecutionLog other = logFor(new PageSource(path("other.cfm"), new PageA()));
        Recorder.active = false;

        io.github.xdecock.luceecoverage.Requests.Scratch scratch = io.github.xdecock.luceecoverage.Requests.scratch(probePc);
        new PageA().statement(probe, 5, "p");
        new PageA().statement(other, 5, "o"); // the gate is open for everybody, the recording is not
        scratch.close();
        new PageA().statement(probe, 6, "p");

        assertEquals(1, scratch.view().byPath(path("probe.cfm")).get(5));
        assertEquals(0, hits(path("probe.cfm"), 5), "nothing of it in the capture");
        assertEquals(0, hits(path("other.cfm"), 5));
        assertEquals(0, hits(path("probe.cfm"), 6), "closed: not recording again");
    }

    @Test
    void theFactoryIsAnExecutionLogFactoryAndIsBuiltOnce() {
        Object factory = Hook.factory(loader);

        assertTrue(factory instanceof ExecutionLogFactory);
        assertSame(factory, Hook.factory(loader));
        assertEquals(ExecutionLog.class, ((ExecutionLogFactory) factory).clazz);
        assertEquals(new HashMap<>(), ((ExecutionLogFactory) factory).arguments);
    }

    @Test
    void aLoaderThatCannotSeeLuceeIsAnError() {
        ClassLoader blind = new ClassLoader(null) {
        };

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> Hook.factory(blind));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> Hook.log(new Object(), blind));
    }

    @Test
    void aLuceeThatTheAgentDoesNotUnderstandGetsALogThatRecordsNothing() {
        Recorder.active = true;
        // Lucee's interface is there, but a class the hook reflects on is not: Reflection cannot be built
        ClassLoader partial = new ClassLoader(loader) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("lucee.runtime.PageSource")) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        };

        Object log = Hook.log(new PageContext(new PageSource(path("a.cfm"), null)), partial);

        assertTrue(log instanceof ExecutionLog);
        ((ExecutionLog) log).start(5, "a");
        ((ExecutionLog) log).end(5, "a");
        assertEquals(0, hits(path("a.cfm"), 5));
        assertEquals("lucee-coverage agent execution log (disabled)", log.toString());
        assertTrue(log.equals(log));
        assertEquals(System.identityHashCode(log), log.hashCode());
    }

    @Test
    void aLinkageErrorWhileReflectingOnLuceeAlsoGetsTheLogThatRecordsNothing() {
        ClassLoader broken = new ClassLoader(loader) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("lucee.runtime.PageSource")) {
                    throw new NoClassDefFoundError(name);
                }
                return super.loadClass(name, resolve);
            }
        };

        Object log = Hook.log(new PageContext(null), broken);

        assertTrue(log instanceof ExecutionLog);
        ((ExecutionLog) log).start(1, "a");
    }

    /** Whether the log under test is the generated class (the default) or the Proxy ({@link HookLogProxyTest}). */
    boolean expectGenerated() {
        return true;
    }

    @Test
    void theLogIsAGeneratedClassOrTheProxyOfLuceesInterfaceAndAlwaysAHolder() {
        Object log = Hook.log(new PageContext(null), loader);

        assertEquals(!expectGenerated(), java.lang.reflect.Proxy.isProxyClass(log.getClass()));
        assertTrue(log instanceof ExecutionLog || java.lang.reflect.Proxy.isProxyClass(log.getClass()));
        assertTrue(log instanceof ExecutionLog);
        PageContext pc = new PageContext(null);
        pc.setExecutionLog((ExecutionLog) Hook.log(pc, loader));
        assertNotNull(io.github.xdecock.luceecoverage.Requests.holderOf(pc), "Requests.holderOf finds the request of the log");
        assertEquals("lucee-coverage agent execution log", log.toString());
        assertEquals(log.hashCode(), System.identityHashCode(log));
        assertTrue(log.equals(log));
        assertEquals(false, log.equals(new Object()));
    }

    @Test
    void otherCallsOfTheLogAreAccepted() {
        ExecutionLog log = logFor(new PageSource(path("a.cfm"), null));

        log.init(null, new HashMap<>());
        log.end(1, "x");
        log.release();
    }

    @Test
    void nothingIsRecordedWhileNoCaptureIsActive() {
        ExecutionLog log = logFor(new PageSource(path("a.cfm"), null));

        log.start(5, "a");

        assertEquals(0, hits(path("a.cfm"), 5));
    }

    @Test
    void aStatementIsRecordedByTheFileOfTheCurrentTemplate() {
        Recorder.active = true;
        PageSource source = new PageSource(path("a.cfm"), null);
        ExecutionLog log = logFor(source);

        log.start(5, "a");
        log.start(5, "a");
        log.start(9, "b");

        assertEquals(2, hits(path("a.cfm"), 5));
        assertEquals(1, hits(path("a.cfm"), 9));
    }

    @Test
    void afterTheFirstHitAStatementTakesTheFastPath() {
        Recorder.active = true;
        PageSource source = new PageSource(path("a.cfm"), new PageA());
        ExecutionLog log = logFor(source);
        new PageA().statement(log, 5, "a");
        assertEquals(1, source.loads);

        new PageA().statement(log, 5, "a");
        new PageA().statement(log, 5, "a");

        assertEquals(1, source.loads, "the page class is looked up once");
        assertNotNull(Recorder.state().site(source, "a", 5));
        assertEquals(3, hits(path("a.cfm"), 5));
    }

    @Test
    void aClosureOfAnotherFileIsRecordedByItsOwnPageClass() {
        Recorder.active = true;
        // the current template is A's, and the statement runs in B's page: a closure defined in B, called from A
        PageSource current = new PageSource(path("a.cfm"), new PageA());
        ExecutionLog log = logFor(current);

        new PageB().statement(log, 7, "x");
        new PageB().statement(log, 7, "x");

        assertEquals(2, Recorder.state().counter(PageB.class, 7).sum());
        assertEquals(0, hits(path("a.cfm"), 7), "not credited to the caller");
        assertEquals(0, Recorder.state().counter(PageA.class, 7).sum());
    }

    @Test
    void aStatementOfTheCurrentPageIsNotMistakenForAClosure() {
        Recorder.active = true;
        PageSource current = new PageSource(path("a.cfm"), new PageA());
        ExecutionLog log = logFor(current);

        new PageA().statement(log, 7, "x");

        assertEquals(1, hits(path("a.cfm"), 7));
        assertEquals(0, Recorder.state().counter(PageA.class, 7).sum());
    }

    @Test
    void theSameIdAtAnotherOffsetIsResolvedAgain() {
        Recorder.active = true;
        PageSource current = new PageSource(path("a.cfm"), new PageA());
        ExecutionLog log = logFor(current);
        new PageA().statement(log, 7, "x");

        // a closure from B uses the id the template already cached, at another offset
        new PageB().statement(log, 99, "x");

        assertEquals(1, hits(path("a.cfm"), 7));
        assertEquals(1, Recorder.state().counter(PageB.class, 99).sum());
        assertEquals(0, hits(path("a.cfm"), 99));
    }

    @Test
    void aPageWhoseClassCannotBeLoadedIsRecordedByPathAndStopsBeingRetried() {
        Recorder.active = true;
        PageSource source = new PageSource(path("a.cfm"), new PageA());
        source.failing = true;
        ExecutionLog log = logFor(source);

        for (int i = 0; i < 10; i++) {
            new PageA().statement(log, 5, "a");
        }

        assertEquals(10, hits(path("a.cfm"), 5));
        assertEquals(3, source.loads, "three attempts, then the path is trusted");
        assertNotNull(Recorder.state().site(source, "a", 5));
    }

    @Test
    void aHitIsLostRatherThanFailingTheRequest() {
        Recorder.active = true;
        // no current template: nothing to credit the hit to
        ExecutionLog log = logFor(null);

        log.start(1, "a");

        // and a log whose page context is not a PageContext at all
        ExecutionLog broken = (ExecutionLog) Hook.log(new Object(), loader);
        broken.start(1, "a");
    }

    @Test
    void aHitAfterAResetGoesToTheNewCapture() {
        Recorder.active = true;
        PageSource source = new PageSource(path("a.cfm"), null);
        ExecutionLog log = logFor(source);
        log.start(5, "a");

        Coverage.start();
        log.start(5, "a");

        assertEquals(1, hits(path("a.cfm"), 5));
    }
}
