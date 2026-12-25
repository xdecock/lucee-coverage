package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/** The class generated in place of the Proxy: what it is, that it fits the interface of an engine that differs a little, and the fallback to the Proxy. */
class GeneratedLogTest {

    private final PrintStream err = System.err;
    private ByteArrayOutputStream captured;

    @BeforeEach
    void setUp() {
        Hook.generated = true;
        GeneratedLog.clearForTests();
        captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true));
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
        Coverage.start();
        Recorder.active = false;
    }

    @AfterEach
    void tearDown() {
        System.setErr(err);
        Recorder.active = false;
        GeneratedLog.clearForTests();
    }

    /** A page context that counts the questions asked of it. */
    static final class CountingContext extends PageContext {
        final AtomicInteger asked = new AtomicInteger();
        boolean failing;

        CountingContext(PageSource source) {
            super(source);
        }

        @Override
        public PageSource getCurrentTemplatePageSource() {
            asked.incrementAndGet();
            if (failing) {
                throw new IllegalStateException("no current template");
            }
            return super.getCurrentTemplatePageSource();
        }
    }

    @Test
    void itIsAClassOfTheInterfacesPackageAndLoaderNotAProxyAndRecords() {
        Recorder.active = true;
        ClassLoader loader = GeneratedLogTest.class.getClassLoader();
        PageSource source = new PageSource("/app/g.cfm", null);
        PageContext pc = new PageContext(source);

        Object log = Hook.log(pc, loader);

        assertFalse(Proxy.isProxyClass(log.getClass()));
        assertEquals("lucee.runtime.engine", log.getClass().getPackage().getName());
        assertSame(ExecutionLog.class.getClassLoader(), log.getClass().getClassLoader());
        assertTrue(log instanceof Requests.Holder);
        assertEquals("lucee-coverage agent execution log", log.toString());
        ((ExecutionLog) log).start(5, "a");
        ((ExecutionLog) log).start(5, "a");
        ((ExecutionLog) log).end(5, "a");
        assertEquals(2, Recorder.state().counter(Recorder.canonical("/app/g.cfm"), 5).sum());
        assertEquals("", captured.toString());
        assertSame(log.getClass(), Hook.log(pc, loader).getClass(), "one class per loader");
    }

    @Test
    void anIdleRecorderDoesNotEvenAskThePageContext() {
        CountingContext pc = new CountingContext(new PageSource("/app/g.cfm", null));
        ExecutionLog log = (ExecutionLog) Hook.log(pc, GeneratedLogTest.class.getClassLoader());

        log.start(5, "a");

        assertEquals(0, pc.asked.get());
        Recorder.active = true;
        log.start(5, "a");
        assertEquals(1, pc.asked.get());
    }

    @Test
    void aPageContextThatFailsCostsTheHitNotTheRequest() {
        Recorder.active = true;
        CountingContext pc = new CountingContext(new PageSource("/app/g.cfm", null));
        pc.failing = true;
        ExecutionLog log = (ExecutionLog) Hook.log(pc, GeneratedLogTest.class.getClassLoader());

        log.start(5, "a");
        log.release();

        assertEquals(1, pc.asked.get());
    }

    /** A method of Holder left to its default would answer for the wrapper, not for the log inside. */
    @Test
    void everyMethodOfAHolderIsForwardedToTheLog() throws Exception {
        Class<?> generated = Hook.log(new PageContext(new PageSource("/app/g.cfm", null)), GeneratedLogTest.class.getClassLoader()).getClass();
        for (Method m : Requests.Holder.class.getDeclaredMethods()) {
            if (!m.isSynthetic() && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                assertEquals(generated, generated.getMethod(m.getName(), m.getParameterTypes()).getDeclaringClass(), m.getName());
            }
        }
    }

    @Test
    void releaseEndsTheRequestsOfTheLog() {
        Recorder.active = true;
        Coverage.perRequestAuto(true);
        try {
            PageContext pc = new PageContext(new PageSource("/app/g.cfm", null));
            ExecutionLog log = (ExecutionLog) Hook.log(pc, GeneratedLogTest.class.getClassLoader());
            pc.setExecutionLog(log);
            log.start(5, "a");
            Requests.Holder holder = Requests.holderOf(pc);
            assertTrue(holder.requestPart() != null);

            log.release();

            assertNull(holder.requestPart());
            assertTrue(holder.isReleased(), "no task is given a part on it any more");
            assertEquals(1, Recorder.state().counter(Recorder.canonical("/app/g.cfm"), 5).sum(), "folded into the capture");
        } finally {
            Coverage.perRequestAuto(false);
        }
    }

    // ---- an engine whose interface is not the stand-in's ---------------------------------------------------------------------------

    /** A loader with its own ExecutionLog interface (the methods given), everything else from the parent. */
    private static final class Engine extends ClassLoader {
        private final byte[] iface;
        private Class<?> defined;
        private final boolean hideAgent;

        Engine(String[][] methods, boolean hideAgent) {
            super(GeneratedLogTest.class.getClassLoader());
            this.hideAgent = hideAgent;
            ClassWriter cw = new ClassWriter(0);
            cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, "lucee/runtime/engine/ExecutionLog", null, "java/lang/Object", null);
            for (String[] m : methods) {
                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, m[0], m[1], null, null);
                mv.visitEnd();
            }
            cw.visitEnd();
            iface = cw.toByteArray();
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals("lucee.runtime.engine.ExecutionLog")) {
                if (defined == null) {
                    defined = defineClass(name, iface, 0, iface.length);
                }
                return defined;
            }
            if (hideAgent && name.equals("io.github.xdecock.luceecoverage.StatementLog")) {
                throw new ClassNotFoundException(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final String[][] FULL = {
        {"init", "(Llucee/runtime/PageContext;Ljava/util/Map;)V"}, {"start", "(ILjava/lang/String;)V"}, {"end", "(ILjava/lang/String;)V"}, {"release", "()V"}};

    @Test
    void anInterfaceWithMoreMethodsGetsAClassThatDoesNothingForTheOthers() throws Exception {
        Recorder.active = true;
        Engine engine = new Engine(new String[][] {FULL[0], FULL[1], FULL[2], FULL[3],
            {"extra", "(I)J"}, {"name", "()Ljava/lang/String;"}, {"flag", "()Z"}, {"many", "()[Ljava/lang/Object;"}, {"ratio", "(D)D"}}, false);
        Class<?> iface = engine.loadClass("lucee.runtime.engine.ExecutionLog");
        PageContext pc = new PageContext(new PageSource("/app/h.cfm", null));

        Object log = Hook.log(pc, engine);

        assertTrue(iface.isInstance(log));
        assertFalse(Proxy.isProxyClass(log.getClass()), "generated for this interface");
        assertSame(engine, log.getClass().getClassLoader());
        iface.getMethod("start", int.class, String.class).invoke(log, 3, "q");
        assertEquals(0L, iface.getMethod("extra", int.class).invoke(log, 1));
        assertNull(iface.getMethod("name").invoke(log));
        assertEquals(false, iface.getMethod("flag").invoke(log));
        assertNull(iface.getMethod("many").invoke(log));
        assertEquals(0.0, iface.getMethod("ratio", double.class).invoke(log, 2.0));
        iface.getMethod("end", int.class, String.class).invoke(log, 3, "q");
        assertEquals(1, Recorder.state().counter(Recorder.canonical("/app/h.cfm"), 3).sum());
        assertEquals("", captured.toString());
    }

    @Test
    void anInterfaceWithoutStartFallsBackToTheProxyAndSaysSoOnce() throws Exception {
        Recorder.active = true;
        Engine engine = new Engine(new String[][] {FULL[0], FULL[3]}, false);
        Class<?> iface = engine.loadClass("lucee.runtime.engine.ExecutionLog");

        Object first = Hook.log(new PageContext(null), engine);
        Object second = Hook.log(new PageContext(null), engine);

        assertTrue(Proxy.isProxyClass(first.getClass()));
        assertTrue(Proxy.isProxyClass(second.getClass()));
        assertTrue(iface.isInstance(first));
        assertTrue(first instanceof Requests.Holder || Proxy.getInvocationHandler(first) instanceof Requests.Holder);
        iface.getMethod("release").invoke(first); // the Proxy path works
        String said = captured.toString();
        assertTrue(said.contains("lucee-coverage agent: cannot generate its execution log"), said);
        assertEquals(1, said.split("\n").length, "once: " + said);
    }

    @Test
    void aLoaderThatDoesNotSeeTheAgentsClassesFallsBackToTheProxy() throws Exception {
        Recorder.active = true;
        Engine engine = new Engine(FULL, true);

        Object log = Hook.log(new PageContext(new PageSource("/app/i.cfm", null)), engine);

        assertTrue(Proxy.isProxyClass(log.getClass()));
        engine.loadClass("lucee.runtime.engine.ExecutionLog").getMethod("start", int.class, String.class).invoke(log, 4, "z");
        assertEquals(1, Recorder.state().counter(Recorder.canonical("/app/i.cfm"), 4).sum(), "the fallback records");
        assertTrue(captured.toString().contains("cannot generate its execution log"), captured.toString());
    }

    @Test
    void anObjectThatIsNotAPageContextGetsTheProxy() {
        Object log = Hook.log(new Object(), GeneratedLogTest.class.getClassLoader());

        assertTrue(Proxy.isProxyClass(log.getClass()));
        assertTrue(captured.toString().contains("cannot generate"));
    }

    @Test
    void switchedOffTheProxyIsUsedWithoutAMessage() {
        Hook.generated = false;
        try {
            Object log = Hook.log(new PageContext(null), GeneratedLogTest.class.getClassLoader());

            assertTrue(Proxy.isProxyClass(log.getClass()));
            assertEquals("", captured.toString());
        } finally {
            Hook.generated = true;
        }
    }

    @Test
    void theBytesVerifyAsAClass() throws Exception {
        Method current = PageContext.class.getMethod("getCurrentTemplatePageSource");
        byte[] bytes = GeneratedLog.bytes("lucee/runtime/engine/Verified", ExecutionLog.class, PageContext.class, current);

        org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(bytes);
        java.io.StringWriter out = new java.io.StringWriter();
        org.objectweb.asm.util.CheckClassAdapter.verify(reader, GeneratedLogTest.class.getClassLoader(), false, new java.io.PrintWriter(out));
        assertEquals("", out.toString());
    }
}
