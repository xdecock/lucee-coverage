package io.github.xdecock.luceecoverage.agent;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Writes the class that implements Lucee's {@code ExecutionLog} for the agent, in the class loader that holds Lucee's classes. That loader
 * cannot see the agent's, so the class refers only to Lucee's types and the JDK's:
 * <ul>
 * <li>start(int, String) calls {@link ObjIntConsumer#accept} on the recorder with the id and the offset as they are (a
 * {@link java.lang.reflect.Proxy} allocates an array and boxes the offset for every statement);</li>
 * <li>{@link Supplier#get} returns the template that is current in the page context, by calling Lucee's method: a call, where the
 * agent would have to go through reflection for every statement.</li>
 * </ul>
 * Every other method of the interface does nothing, so a Lucee whose interface has other methods than the ones this agent was written for
 * still gets a class.
 */
final class LogClass {

    private static final String SINK = "sink";
    private static final String CONTEXT = "context";
    private static final String CONSUMER = Type.getInternalName(ObjIntConsumer.class);

    private LogClass() {
    }

    /**
     * The constructor (taking the {@link ObjIntConsumer} and the page context) of the class for an interface, or null when it cannot be
     * defined here.
     *
     * @param executionLog Lucee's ExecutionLog
     * @param currentSource PageContext.getCurrentTemplatePageSource
     */
    static Constructor<?> define(Class<?> executionLog, Method currentSource) {
        try {
            String name = executionLog.getPackage().getName().replace('.', '/') + "/LuceeCoverageExecutionLog";
            Class<?> generated;
            try {
                generated = MethodHandles.privateLookupIn(executionLog, MethodHandles.lookup()).defineClass(bytes(executionLog, currentSource, name));
            } catch (LinkageError alreadyThere) {
                // another view of the same loader (a class loader that delegates to it) got here first: the class is the same
                generated = Class.forName(name.replace('/', '.'), false, executionLog.getClassLoader());
            }
            return generated.getConstructor(ObjIntConsumer.class, Object.class);
        } catch (Throwable t) {
            return null; // a proxy does the same
        }
    }

    static byte[] bytes(Class<?> executionLog, Method currentSource, String name) {
        Class<?> contextClass = currentSource.getDeclaringClass();
        String context = Type.getInternalName(contextClass);
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, name, null, "java/lang/Object",
            new String[] {Type.getInternalName(executionLog), Type.getInternalName(Supplier.class)});
        cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, SINK, "L" + CONSUMER + ";", null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, CONTEXT, "L" + context + ";", null, null).visitEnd();

        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(L" + CONSUMER + ";Ljava/lang/Object;)V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 1);
        init.visitFieldInsn(Opcodes.PUTFIELD, name, SINK, "L" + CONSUMER + ";");
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 2);
        init.visitTypeInsn(Opcodes.CHECKCAST, context);
        init.visitFieldInsn(Opcodes.PUTFIELD, name, CONTEXT, "L" + context + ";");
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();

        MethodVisitor get = cw.visitMethod(Opcodes.ACC_PUBLIC, "get", "()Ljava/lang/Object;", null, null);
        get.visitCode();
        get.visitVarInsn(Opcodes.ALOAD, 0);
        get.visitFieldInsn(Opcodes.GETFIELD, name, CONTEXT, "L" + context + ";");
        get.visitMethodInsn(contextClass.isInterface() ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL, context, currentSource.getName(),
            Type.getMethodDescriptor(currentSource), contextClass.isInterface());
        get.visitInsn(Opcodes.ARETURN);
        get.visitMaxs(0, 0);
        get.visitEnd();

        MethodVisitor toString = cw.visitMethod(Opcodes.ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null);
        toString.visitCode();
        toString.visitLdcInsn("lucee-coverage agent execution log");
        toString.visitInsn(Opcodes.ARETURN);
        toString.visitMaxs(0, 0);
        toString.visitEnd();

        Set<String> done = new HashSet<>();
        for (Method m : executionLog.getMethods()) {
            String desc = Type.getMethodDescriptor(m);
            if (!Modifier.isAbstract(m.getModifiers()) || !done.add(m.getName() + desc)) {
                continue;
            }
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, m.getName(), desc, null, null);
            mv.visitCode();
            if (m.getName().equals("start") && desc.equals("(ILjava/lang/String;)V")) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, name, SINK, "L" + CONSUMER + ";");
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitVarInsn(Opcodes.ILOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, CONSUMER, "accept", "(Ljava/lang/Object;I)V", true);
                mv.visitInsn(Opcodes.RETURN);
            } else {
                switch (Type.getReturnType(desc).getSort()) {
                    case Type.VOID:
                        mv.visitInsn(Opcodes.RETURN);
                        break;
                    case Type.LONG:
                        mv.visitInsn(Opcodes.LCONST_0);
                        mv.visitInsn(Opcodes.LRETURN);
                        break;
                    case Type.FLOAT:
                        mv.visitInsn(Opcodes.FCONST_0);
                        mv.visitInsn(Opcodes.FRETURN);
                        break;
                    case Type.DOUBLE:
                        mv.visitInsn(Opcodes.DCONST_0);
                        mv.visitInsn(Opcodes.DRETURN);
                        break;
                    case Type.OBJECT:
                    case Type.ARRAY:
                        mv.visitInsn(Opcodes.ACONST_NULL);
                        mv.visitInsn(Opcodes.ARETURN);
                        break;
                    default: // boolean, byte, char, short, int
                        mv.visitInsn(Opcodes.ICONST_0);
                        mv.visitInsn(Opcodes.IRETURN);
                }
            }
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }
}
