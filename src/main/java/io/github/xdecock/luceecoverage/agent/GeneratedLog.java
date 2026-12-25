package io.github.xdecock.luceecoverage.agent;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;
import io.github.xdecock.luceecoverage.StatementLog;

/**
 * An implementation of Lucee's {@code ExecutionLog} written as a class (with ASM) in place of a {@link java.lang.reflect.Proxy}: Lucee calls
 * {@code start(int, String)} for every statement, and through a Proxy that is a dispatch on the method's name, a boxed int, an argument array and a
 * {@code Method.invoke} for the current page source, about 60 bytes of garbage and 50 ns an event. The class asks the page context for its current page source
 * itself and hands it to {@link StatementLog#hit}, the same code the Proxy ends in.
 *
 * <p>The class is defined in the package and class loader of the interface (the interface's own loader is the only one that sees it) and
 * refers, besides Lucee's types, to {@link Recorder}, {@link Requests.Holder}, {@link Requests.Part}, {@link Requests.Origin} and {@link StatementLog} only: the classes of the
 * package that the agent makes visible to Lucee's loaders (see {@code Agent#delegate}). It implements {@link Requests.Holder} (what
 * {@code Requests.holderOf} needs to find the request of a page context) by calling the log it was built around.
 *
 * <p>Whatever the shape of the interface the class is built from its methods: {@code start} and {@code release} do the work, any other (the engines differ a
 * little: {@code init}, {@code end}) does nothing. Where the class cannot be built, defined, or does not see our classes, {@link #create} says so once on
 * stderr and answers null: the caller uses the Proxy. A request never fails because of it.
 */
final class GeneratedLog {

    private static final Object FAILED = new Object();
    /** class loader -> the constructor of its generated class, or {@link #FAILED} */
    private static final LoaderCache<Object> CONSTRUCTORS = new LoaderCache<>(
        known -> known instanceof Constructor ? ((Constructor<?>) known).getDeclaringClass() : null); // FAILED is a constant
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private static final String HOLDER = Type.getInternalName(Requests.Holder.class);
    private static final String PART = Type.getInternalName(Requests.Part.class);
    private static final String LOG = Type.getInternalName(StatementLog.class);
    private static final String ORIGIN = Type.getInternalName(Requests.Origin.class);
    private static final String RECORDER = Type.getInternalName(Recorder.class);

    private GeneratedLog() {
    }

    /**
     * The generated log for a page context, or null when this engine's loader cannot have one (the reason is on stderr, once).
     *
     * @param pageContext what Lucee's own PageContext class is checked against: any other object gets no generated log
     */
    static Object create(ClassLoader loader, Class<?> executionLog, Class<?> pageContextClass, Method currentPageSource, Object pageContext, StatementLog log) {
        try {
            Object known = CONSTRUCTORS.get(loader);
            if (known == FAILED) {
                return null;
            }
            if (known == null) {
                known = define(loader, executionLog, pageContextClass, currentPageSource, pageContext, log);
            }
            return ((Constructor<?>) known).newInstance(pageContext, log);
        } catch (IllegalArgumentException e) {
            // not a page context of this engine: this one gets the Proxy
            report("the page context is not one of this engine's (" + e + ")");
            return null;
        } catch (Throwable t) {
            CONSTRUCTORS.put(loader, FAILED);
            report(String.valueOf(t));
            return null;
        }
    }

    /** For the tests: the classes already built, and the message already said. */
    static void clearForTests() {
        CONSTRUCTORS.clear();
        REPORTED.set(false);
    }

    private static void report(String why) {
        if (!REPORTED.getAndSet(true)) {
            System.err.println("lucee-coverage agent: cannot generate its execution log, the slower reflection-based one is used: " + why);
        }
    }

    private static Constructor<?> define(ClassLoader loader, Class<?> executionLog, Class<?> pageContextClass, Method currentPageSource,
        Object pageContext, StatementLog log) throws Exception {
        synchronized (CONSTRUCTORS) {
            Object known = CONSTRUCTORS.get(loader);
            if (known instanceof Constructor) {
                return (Constructor<?>) known;
            }
            // the generated class resolves these through the loader of Lucee's interface: it must find the very classes this agent runs
            for (Class<?> c : new Class<?>[] {Recorder.class, Requests.Holder.class, Requests.Part.class, Requests.Origin.class,
                    StatementLog.class}) {
                if (loader.loadClass(c.getName()) != c) {
                    throw new IllegalStateException("Lucee's class loader does not see " + c.getName() + " as the agent does");
                }
            }
            String name = executionLog.getName().substring(0, executionLog.getName().lastIndexOf('.') + 1) + "LuceeCoverageLog";
            byte[] bytes = bytes(name.replace('.', '/'), executionLog, pageContextClass, currentPageSource);
            Class<?> generated;
            try {
                generated = MethodHandles.privateLookupIn(executionLog, MethodHandles.lookup()).defineClass(bytes);
            } catch (LinkageError alreadyThere) {
                // defined earlier into this loader (another copy of the agent, or a race): the same bytes
                generated = loader.loadClass(name);
            }
            Constructor<?> c = generated.getConstructor(pageContextClass, StatementLog.class);
            // Linking is lazy: touch what the class calls on the log, now, where a failure still falls back instead of losing every hit
            if (!executionLog.isAssignableFrom(generated) || !Requests.Holder.class.isAssignableFrom(generated)) {
                throw new IllegalStateException("the generated class does not implement what it should");
            }
            CONSTRUCTORS.put(loader, c);
            Object probe = c.newInstance(pageContext, log);
            ((Requests.Holder) probe).requestPart();
            return c;
        }
    }

    /** The class: fields {@code pc} and {@code log}, {@code start} and {@code release} that work, the other methods of the interface that do nothing. */
    static byte[] bytes(String name, Class<?> executionLog, Class<?> pageContextClass, Method currentPageSource) throws NoSuchMethodException {
        String pc = Type.getInternalName(pageContextClass);
        String pcDesc = Type.getDescriptor(pageContextClass);
        String logDesc = "L" + LOG + ";";
        executionLog.getMethod("start", int.class, String.class);
        executionLog.getMethod("release");
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, name, null, "java/lang/Object",
            new String[] {Type.getInternalName(executionLog), HOLDER});
        cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "pc", pcDesc, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "log", logDesc, null, null).visitEnd();

        MethodVisitor m = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(" + pcDesc + logDesc + ")V", null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitFieldInsn(Opcodes.PUTFIELD, name, "pc", pcDesc);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitFieldInsn(Opcodes.PUTFIELD, name, "log", logDesc);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        for (Method method : executionLog.getMethods()) {
            if (!Modifier.isAbstract(method.getModifiers())) {
                continue;
            }
            String desc = Type.getMethodDescriptor(method);
            if (method.getName().equals("start") && desc.equals("(ILjava/lang/String;)V")) {
                start(cw, name, pc, pageContextClass.isInterface(), currentPageSource, pcDesc, logDesc);
            } else if (method.getName().equals("release") && desc.equals("()V")) {
                m = cw.visitMethod(Opcodes.ACC_PUBLIC, "release", "()V", null, null);
                m.visitCode();
                delegate(m, name, logDesc, "released", "()V");
                m.visitInsn(Opcodes.RETURN);
                m.visitMaxs(0, 0);
                m.visitEnd();
            } else {
                m = cw.visitMethod(Opcodes.ACC_PUBLIC, method.getName(), desc, null, null);
                m.visitCode();
                Type ret = Type.getReturnType(desc);
                switch (ret.getSort()) {
                    case Type.VOID:
                        break;
                    case Type.LONG:
                        m.visitInsn(Opcodes.LCONST_0);
                        break;
                    case Type.FLOAT:
                        m.visitInsn(Opcodes.FCONST_0);
                        break;
                    case Type.DOUBLE:
                        m.visitInsn(Opcodes.DCONST_0);
                        break;
                    case Type.OBJECT:
                    case Type.ARRAY:
                        m.visitInsn(Opcodes.ACONST_NULL);
                        break;
                    default:
                        m.visitInsn(Opcodes.ICONST_0);
                }
                m.visitInsn(ret.getOpcode(Opcodes.IRETURN));
                m.visitMaxs(0, 0);
                m.visitEnd();
            }
        }

        m = cw.visitMethod(Opcodes.ACC_PUBLIC, "requestPart", "()L" + PART + ";", null, null);
        m.visitCode();
        delegate(m, name, logDesc, "requestPart", "()L" + PART + ";");
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        m = cw.visitMethod(Opcodes.ACC_PUBLIC, "requestPart", "(L" + PART + ";)V", null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, name, "log", logDesc);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LOG, "requestPart", "(L" + PART + ";)V", false);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        m = cw.visitMethod(Opcodes.ACC_PUBLIC, "parentHolder", "()L" + HOLDER + ";", null, null);
        m.visitCode();
        delegate(m, name, logDesc, "parentHolder", "()L" + HOLDER + ";");
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        m = cw.visitMethod(Opcodes.ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null);
        m.visitCode();
        m.visitLdcInsn("lucee-coverage agent execution log");
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        // every other method of Holder too, the default ones included: their defaults would answer for this wrapper and not for the log
        forward(cw, name, logDesc, "origin", "()L" + ORIGIN + ";", Opcodes.ARETURN);
        forward(cw, name, logDesc, "isTask", "()Z", Opcodes.IRETURN);
        forward(cw, name, logDesc, "isReleased", "()Z", Opcodes.IRETURN);
        forward(cw, name, logDesc, "markReleased", "()V", Opcodes.RETURN);
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void forward(ClassWriter cw, String name, String logDesc, String method, String desc, int returns) {
        MethodVisitor m = cw.visitMethod(Opcodes.ACC_PUBLIC, method, desc, null, null);
        m.visitCode();
        delegate(m, name, logDesc, method, desc);
        m.visitInsn(returns);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    /** {@code this.log.<method>()} with the result (if any) left on the stack. */
    private static void delegate(MethodVisitor m, String name, String logDesc, String method, String desc) {
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, name, "log", logDesc);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LOG, method, desc, false);
    }

    /**
     * <pre>
     * if (!Recorder.active && !Recorder.scratch) return;
     * try { log.hit(pc.getCurrentTemplatePageSource(), position, id); } catch (Throwable t) { }
     * </pre>
     * (the page source is checked for null by {@code hit}).
     */
    private static void start(ClassWriter cw, String name, String pc, boolean pcIsInterface, Method currentPageSource, String pcDesc, String logDesc) {
        MethodVisitor m = cw.visitMethod(Opcodes.ACC_PUBLIC, "start", "(ILjava/lang/String;)V", null, null);
        m.visitCode();
        Label from = new Label();
        Label to = new Label();
        Label handler = new Label();
        Label out = new Label();
        Label go = new Label();
        m.visitFieldInsn(Opcodes.GETSTATIC, RECORDER, "active", "Z");
        m.visitJumpInsn(Opcodes.IFNE, go);
        m.visitFieldInsn(Opcodes.GETSTATIC, RECORDER, "scratch", "Z");
        m.visitJumpInsn(Opcodes.IFEQ, out);
        m.visitLabel(go);
        m.visitTryCatchBlock(from, to, handler, "java/lang/Throwable");
        m.visitLabel(from);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, name, "log", logDesc);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitFieldInsn(Opcodes.GETFIELD, name, "pc", pcDesc);
        m.visitMethodInsn(pcIsInterface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL, pc, currentPageSource.getName(),
            Type.getMethodDescriptor(currentPageSource), pcIsInterface);
        m.visitVarInsn(Opcodes.ILOAD, 1);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LOG, "hit", "(Ljava/lang/Object;ILjava/lang/String;)V", false);
        m.visitLabel(to);
        m.visitLabel(out);
        m.visitInsn(Opcodes.RETURN);
        m.visitLabel(handler);
        m.visitInsn(Opcodes.POP);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }
}
