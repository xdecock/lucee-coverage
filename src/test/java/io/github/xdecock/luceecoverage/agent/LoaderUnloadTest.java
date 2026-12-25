package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.StatementLog;
import lucee.runtime.Page;

/**
 * An engine restart: a class loader with its own copy of Lucee's classes is used by the hook, then dropped. Everything the agent kept for it
 * must let it go at an ordinary garbage collection (nothing here fills the heap, so a soft reference would stay).
 */
class LoaderUnloadTest {

    /** The compiled page, defined by the engine's loader like Lucee's page classes. */
    public static final class EnginePage extends Page {
    }

    /** Defines Lucee's stand-ins and the page itself; the rest (the agent's classes, the JDK) is the parent's. */
    private static final class EngineLoader extends ClassLoader {
        EngineLoader() {
            super(LoaderUnloadTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("lucee.") && !name.equals(EnginePage.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> found = findLoadedClass(name);
                if (found != null) {
                    return found;
                }
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (in == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }

    @BeforeEach
    @AfterEach
    void clean() {
        Hook.generated = true;
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
    }

    @Test
    void theHarnessCanUnloadALoader() throws Exception {
        assertCollected(loadOnly());
    }

    @Test
    void theFactoryLetsItsLoaderGo() throws Exception {
        assertCollected(makeFactory());
    }

    /** The Proxy log: only the reflection on the engine is kept. */
    @Test
    void theReflectionLetsItsLoaderGo() throws Exception {
        Hook.generated = false;
        assertCollected(record(true));
    }

    @Test
    void theGeneratedLogsConstructorLetsItsLoaderGo() throws Exception {
        assertCollected(generate());
    }

    @Test
    void aWholeRequestLetsItsLoaderGo() throws Exception {
        assertCollected(record(false));
    }

    /** The cache holds its values weakly: they must still be there, the same ones, for as long as the loader is. */
    @Test
    void whatIsKeptForALiveLoaderSurvivesACollection() throws Exception {
        ClassLoader loader = new EngineLoader();
        WeakReference<Object> factory = new WeakReference<>(Hook.factory(loader));
        WeakReference<Class<?>> log = new WeakReference<>(newLog(loader, "/app/live.cfm").getClass());

        collect();

        assertSame(factory.get(), Hook.factory(loader));
        assertSame(log.get(), newLog(loader, "/app/live.cfm").getClass());
    }

    private static WeakReference<ClassLoader> loadOnly() throws Exception {
        ClassLoader loader = new EngineLoader();
        loader.loadClass(EnginePage.class.getName()).getConstructor().newInstance();
        return new WeakReference<>(loader);
    }

    private static WeakReference<ClassLoader> makeFactory() {
        ClassLoader loader = new EngineLoader();
        assertSame(loader, Hook.factory(loader).getClass().getClassLoader());
        return new WeakReference<>(loader);
    }

    /** {@link GeneratedLog} alone, so that nothing but its own cache has seen the loader. */
    private static WeakReference<ClassLoader> generate() throws Exception {
        ClassLoader loader = new EngineLoader();
        Class<?> contextType = loader.loadClass("lucee.runtime.PageContext");
        Object pc = contextType.getConstructor(loader.loadClass("lucee.runtime.PageSource")).newInstance((Object) null);
        StatementLog log = new StatementLog() {
            @Override
            protected Object pageContext() {
                return pc;
            }

            @Override
            protected Class<?> pageBase() {
                return Object.class;
            }

            @Override
            protected Class<?> loadedClass(Object source) {
                return null;
            }

            @Override
            protected boolean lookupsGivenUp(Object source) {
                return true;
            }

            @Override
            protected String pathOf(Object source) {
                return "";
            }

            @Override
            protected Object runningSource() {
                return null;
            }

            @Override
            protected String virtualPathOf(Object source) {
                return null;
            }
        };
        Object generated = GeneratedLog.create(loader, loader.loadClass("lucee.runtime.engine.ExecutionLog"), contextType,
            contextType.getMethod("getCurrentTemplatePageSource"), pc, log);
        assertSame(loader, generated.getClass().getClassLoader());
        return new WeakReference<>(loader);
    }

    /**
     * What a request does: the log, a recorded statement, the release; then a new capture, since a capture keeps the page sources it recorded.
     * Nothing of the engine is kept by the caller.
     */
    private static WeakReference<ClassLoader> record(boolean proxy) throws Exception {
        ClassLoader loader = new EngineLoader();
        Recorder.active = true;
        Object log = newLog(loader, "/app/engine.cfm");
        assertEquals(proxy, Proxy.isProxyClass(log.getClass()));
        Class<?> executionLog = loader.loadClass("lucee.runtime.engine.ExecutionLog");
        executionLog.getMethod("start", int.class, String.class).invoke(log, 7, "a");
        executionLog.getMethod("release").invoke(log);
        assertEquals(1, Recorder.state().counter(Recorder.canonical("/app/engine.cfm"), 7).sum());
        Coverage.start();
        Coverage.stop();
        return new WeakReference<>(loader);
    }

    private static Object newLog(ClassLoader loader, String path) throws Exception {
        Class<?> page = loader.loadClass(EnginePage.class.getName());
        Class<?> sourceType = loader.loadClass("lucee.runtime.PageSource");
        Object source = sourceType.getConstructor(String.class, loader.loadClass("lucee.runtime.Page"))
            .newInstance(path, page.getConstructor().newInstance());
        Object pc = loader.loadClass("lucee.runtime.PageContext").getConstructor(sourceType).newInstance(source);
        return Hook.log(pc, loader);
    }

    private static void assertCollected(WeakReference<?> reference) throws InterruptedException {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            collect();
        }
        assertTrue(reference.get() == null, "the class loader is still reachable");
    }

    private static void collect() throws InterruptedException {
        System.gc();
        Thread.sleep(20);
    }
}
