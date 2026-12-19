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

    @Test
    void theLogIsAProxyOfLuceesInterface() {
        Object log = Hook.log(new PageContext(null), loader);

        assertTrue(log instanceof ExecutionLog);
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

    @Test
    void aRepeatedStatementIsCountedEveryTimeWithoutLookingItUpAgain() {
        Recorder.active = true;
        ExecutionLog log = logFor(new PageSource(path("loop.cfm"), null));

        for (int i = 0; i < 1000; i++) {
            log.start(10, "1");
            log.start(20, "2");
        }

        assertEquals(1000, hits(path("loop.cfm"), 10));
        assertEquals(1000, hits(path("loop.cfm"), 20));
    }

    @Test
    void theHitsOfARequestGoToTheCaptureInForceNotToTheOneItRememberedStatementsOf() {
        Recorder.active = true;
        ExecutionLog log = logFor(new PageSource(path("capture.cfm"), null));
        log.start(10, "1");
        log.start(10, "1");
        assertEquals(2, hits(path("capture.cfm"), 10));

        Coverage.start(); // a new capture, while the request goes on
        log.start(10, "1");

        assertEquals(1, hits(path("capture.cfm"), 10));
    }

    @Test
    void sameIdAndPositionInTwoFilesAreTwoStatements() {
        Recorder.active = true;
        PageContext context = new PageContext(new PageSource(path("one.cfm"), null));
        ExecutionLog log = (ExecutionLog) Hook.log(context, loader);
        log.start(10, "1");
        context.setSource(new PageSource(path("two.cfm"), null));
        log.start(10, "1");
        log.start(10, "1");

        assertEquals(1, hits(path("one.cfm"), 10));
        assertEquals(2, hits(path("two.cfm"), 10));
    }
}
