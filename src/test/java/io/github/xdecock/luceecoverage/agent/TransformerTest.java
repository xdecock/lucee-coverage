package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The rewriting of Lucee's classes, on classes that have the same method names and descriptors as the ones Lucee has. */
class TransformerTest {

    private static final String CONFIG = "lucee/runtime/config/ConfigImpl";
    private static final String FACTORY = "lucee/runtime/engine/ExecutionLogFactory";
    private static final String CFML_TRANSFORMER = "lucee/transformer/cfml/tag/CFMLTransformer";

    private final Transformer transformer = new Transformer();

    private static byte[] config(String name, boolean abstractMethod) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | (abstractMethod ? Opcodes.ACC_ABSTRACT : 0), name, null, "java/lang/Object", null);
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | (abstractMethod ? Opcodes.ACC_ABSTRACT : 0), "getExecutionLogEnabled", "()Z", null, null);
        if (!abstractMethod) {
            mv.visitCode();
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitInsn(Opcodes.IRETURN);
            mv.visitMaxs(0, 0);
        }
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] unrelated(String name) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "other", "()Z", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static Class<?> define(String name, byte[] bytes) {
        class Definer extends ClassLoader {
            Definer() {
                super(TransformerTest.class.getClassLoader());
            }

            Class<?> define() {
                return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
            }
        }
        return new Definer().define();
    }

    private byte[] transform(String name, byte[] bytes) {
        return transformer.transform(TransformerTest.class.getClassLoader(), name, null, null, bytes);
    }

    @Test
    void theConfigAnswersThatTheExecutionLogIsEnabled() throws Exception {
        byte[] original = config(CONFIG, false);
        Object before = define(CONFIG, original).getDeclaredConstructor().newInstance();
        Method m = before.getClass().getMethod("getExecutionLogEnabled");
        assertEquals(false, m.invoke(before));

        byte[] changed = transform(CONFIG, original);

        assertNotNull(changed);
        Object after = define(CONFIG, changed).getDeclaredConstructor().newInstance();
        assertEquals(true, after.getClass().getMethod("getExecutionLogEnabled").invoke(after));
    }

    @Test
    void theConfigClassesOfAnyNameUnderThePackageAreRewritten() {
        assertNotNull(transform("lucee/runtime/config/ConfigServerImpl", config("lucee/runtime/config/ConfigServerImpl", false)));
    }

    @Test
    void anAbstractMethodIsLeftAlone() {
        assertNull(transform(CONFIG, config(CONFIG, true)));
    }

    @Test
    void aClassOfLuceeWithoutTheMethodsIsNotTouched() {
        assertNull(transform(CONFIG, unrelated(CONFIG)));
        assertNull(transform(FACTORY, unrelated(FACTORY)));
        assertNull(transform(CFML_TRANSFORMER, unrelated(CFML_TRANSFORMER)));
    }

    @Test
    void aClassOutsideLuceesConfigIsNotTouched() {
        assertNull(transform("java/lang/String", config("java/lang/String", false)));
        assertNull(transform("lucee/runtime/Other", config("lucee/runtime/Other", false)));
        assertNull(transform(null, config(CONFIG, false)));
    }

    @Test
    void anInterfaceIsNotTouched() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, "lucee/runtime/config/Config", null, "java/lang/Object", null);
        cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getExecutionLogEnabled", "()Z", null, null).visitEnd();
        cw.visitEnd();

        assertNull(transform("lucee/runtime/config/Config", cw.toByteArray()));
    }

    @Test
    void theFactoryAndTheLogAreReplacedByCallsOfTheHook() {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, CONFIG, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "getExecutionLogFactory", "()L" + FACTORY + ";", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        ClassWriter factory = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        factory.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, FACTORY, null, "java/lang/Object", null);
        MethodVisitor getInstance = factory.visitMethod(Opcodes.ACC_PUBLIC, "getInstance", "(Llucee/runtime/PageContext;)Llucee/runtime/engine/ExecutionLog;", null, null);
        getInstance.visitCode();
        getInstance.visitInsn(Opcodes.ACONST_NULL);
        getInstance.visitInsn(Opcodes.ARETURN);
        getInstance.visitMaxs(0, 0);
        getInstance.visitEnd();
        factory.visitEnd();

        assertEquals(List.of("factory"), hookCalls(transform(CONFIG, cw.toByteArray())));
        assertEquals(List.of("log"), hookCalls(transform(FACTORY, factory.toByteArray())));
    }

    @Test
    void thePageBeingCompiledIsAskedToTheHook() {
        // a method of the CFML transformer that has the page source and asks the config whether the log is on
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, CFML_TRANSFORMER, null, "java/lang/Object", null);
        MethodVisitor withPage = cw.visitMethod(Opcodes.ACC_PUBLIC, "transform", "(Ljava/lang/Object;Llucee/runtime/PageSource;)Z", null, null);
        withPage.visitCode();
        withPage.visitVarInsn(Opcodes.ALOAD, 1);
        withPage.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CONFIG, "getExecutionLogEnabled", "()Z", false);
        withPage.visitInsn(Opcodes.IRETURN);
        withPage.visitMaxs(0, 0);
        withPage.visitEnd();
        MethodVisitor withoutPage = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "evaluate", "(Ljava/lang/Object;)Z", null, null);
        withoutPage.visitCode();
        withoutPage.visitVarInsn(Opcodes.ALOAD, 0);
        withoutPage.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CONFIG, "getExecutionLogEnabled", "()Z", false);
        withoutPage.visitInsn(Opcodes.IRETURN);
        withoutPage.visitMaxs(0, 0);
        withoutPage.visitEnd();
        MethodVisitor abstractMethod = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "later", "(Llucee/runtime/PageSource;)V", null, null);
        abstractMethod.visitEnd();
        cw.visitEnd();
        // the class is abstract because of the abstract method
        byte[] bytes = cw.toByteArray();
        bytes = withAbstractFlag(bytes);

        byte[] changed = transform(CFML_TRANSFORMER, bytes);

        assertNotNull(changed);
        // one call of the hook, in the method that has a page source; the one without keeps the global answer
        assertEquals(List.of("accept"), hookCalls(changed));
    }

    private static byte[] withAbstractFlag(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                super.visit(version, access | Opcodes.ACC_ABSTRACT, name, signature, superName, interfaces);
            }
        }, 0);
        return writer.toByteArray();
    }

    // a page class with one method of this many "if"s: 4 bytes each as compiled, about 13 with a probe
    private static byte[] pageWithJumps(String name, int jumps) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call", "(I)V", null, null);
        mv.visitCode();
        for (int i = 0; i < jumps; i++) {
            org.objectweb.asm.Label next = new org.objectweb.asm.Label();
            mv.visitLabel(next);
            org.objectweb.asm.Label over = new org.objectweb.asm.Label();
            mv.visitVarInsn(Opcodes.ILOAD, 0);
            mv.visitJumpInsn(Opcodes.IFEQ, over);
            mv.visitLabel(over);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class Defining extends ClassLoader {
        Class<?> define(String name, byte[] bytes) {
            return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
        }
    }

    @Test
    void aPageTooLargeWithTheProbesIsRememberedAsNotProbed() {
        String name = "pages/large_cfc$cf";
        Transformer counting = new Transformer(true);
        byte[] large = pageWithJumps(name, 10_000);
        Defining loader = new Defining();
        PrintStream err = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said));
        try {
            assertNull(counting.transform(loader, name, null, null, large));
        } finally {
            System.setErr(err);
        }
        Class<?> page = loader.define(name, large);
        assertTrue(said.toString().contains("not-probed"), said.toString());
        assertTrue(Probes.notProbed(page));
        assertTrue(Probes.jumps(page).isEmpty());

        // compiled again from a smaller source, and the same in another loader
        byte[] small = pageWithJumps(name, 3);
        Defining next = new Defining();
        Class<?> probed = next.define(name, counting.transform(next, name, null, null, small));
        assertFalse(Probes.notProbed(probed));
        assertEquals(3, Probes.jumps(probed).size());
        assertTrue(Probes.notProbed(page), "the old class still has none");
    }

    @Test
    void bytesThatAreNotAClassAreLeftAloneAndReported() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream before = System.err;
        System.setErr(new PrintStream(err));
        byte[] result;
        try {
            result = transform(CONFIG, new byte[] {1, 2, 3});
        } finally {
            System.setErr(before);
        }

        assertNull(result);
        assertTrue(err.toString().contains("cannot transform " + CONFIG), err.toString());
    }

    /** The methods of the hook that the bytecode of a class calls by name (each is a constant that the call passes to getMethod). */
    private static List<String> hookCalls(byte[] bytes) {
        List<String> calls = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private boolean afterHookClass;

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (afterHookClass && value instanceof String) {
                            calls.add((String) value);
                            afterHookClass = false;
                        } else {
                            afterHookClass = "io.github.xdecock.luceecoverage.agent.Hook".equals(value);
                        }
                    }
                };
            }
        }, 0);
        return calls;
    }
}
