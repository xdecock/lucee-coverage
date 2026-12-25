package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

import lucee.runtime.PageContext;
import lucee.runtime.op.Constants;

/** The patch of UDFImpl, on a class shaped like the one of Lucee: getDefaultValue(pc, i, d), called by defineArguments and by a dump. */
class DefaultGateTest {

    private static final String CLASS = "lucee/runtime/type/UDFImpl";
    private static final String PC = "lucee/runtime/PageContext";
    private static final String GET_DESC = "(L" + PC + ";ILjava/lang/Object;)Ljava/lang/Object;";

    /** getDefaultValue answers the marker when it is passed one and the argument has no default (index 1), else "dflt"; the callers are named like Lucee's */
    private static byte[] udfImpl(String realCaller, boolean callsGet) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, CLASS, null, "java/lang/Object", null);
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        MethodVisitor get = cw.visitMethod(Opcodes.ACC_PUBLIC, "getDefaultValue", GET_DESC, null, null);
        get.visitCode();
        Label none = new Label();
        get.visitVarInsn(Opcodes.ILOAD, 2);
        get.visitInsn(Opcodes.ICONST_1);
        get.visitJumpInsn(Opcodes.IF_ICMPEQ, none);
        get.visitLdcInsn("dflt");
        get.visitInsn(Opcodes.ARETURN);
        get.visitLabel(none);
        get.visitVarInsn(Opcodes.ALOAD, 3);
        get.visitInsn(Opcodes.ARETURN);
        get.visitMaxs(0, 0);
        get.visitEnd();
        // the real caller: what a call of the function does, passing the null of the engine; and a dump, which passes null
        for (String name : new String[] {realCaller, "dump"}) {
            MethodVisitor m = cw.visitMethod(name.equals("dump") ? Opcodes.ACC_PUBLIC : Opcodes.ACC_PRIVATE, name, "(L" + PC + ";I)Ljava/lang/Object;", null, null);
            m.visitCode();
            if (callsGet) {
                m.visitVarInsn(Opcodes.ALOAD, 0);
                m.visitVarInsn(Opcodes.ALOAD, 1);
                m.visitVarInsn(Opcodes.ILOAD, 2);
                m.visitInsn(Opcodes.ACONST_NULL);
                m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CLASS, "getDefaultValue", GET_DESC, false);
            } else {
                m.visitInsn(Opcodes.ACONST_NULL);
            }
            m.visitInsn(Opcodes.ARETURN);
            m.visitMaxs(0, 0);
            m.visitEnd();
        }
        MethodVisitor call = cw.visitMethod(Opcodes.ACC_PUBLIC, "call", "(L" + PC + ";I)Ljava/lang/Object;", null, null);
        call.visitCode();
        call.visitVarInsn(Opcodes.ALOAD, 0);
        call.visitVarInsn(Opcodes.ALOAD, 1);
        call.visitVarInsn(Opcodes.ILOAD, 2);
        call.visitMethodInsn(Opcodes.INVOKESPECIAL, CLASS, realCaller, "(L" + PC + ";I)Ljava/lang/Object;", false);
        call.visitInsn(Opcodes.ARETURN);
        call.visitMaxs(0, 0);
        call.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class Loader extends ClassLoader {
        Loader() {
            super(DefaultGateTest.class.getClassLoader());
        }

        Class<?> define(byte[] bytes) {
            return defineClass(CLASS.replace('/', '.'), bytes, 0, bytes.length);
        }
    }

    private static Object invoke(Object udf, String method, int index) throws Exception {
        Method m = udf.getClass().getMethod(method, PageContext.class, int.class);
        return m.invoke(udf, new PageContext(null), index);
    }

    @Test
    void theCallsOfDefineArgumentsPassTheMarkerAndTheOthersDoNot() throws Exception {
        String[] why = {null};
        byte[] patched = DefaultGate.rewrite(udfImpl("defineArguments", true), why);

        assertNotNull(patched, why[0]);
        StringWriter out = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(patched), DefaultGateTest.class.getClassLoader(), false, new PrintWriter(out));
        assertEquals("", out.toString());
        Object udf = new Loader().define(patched).getDeclaredConstructor().newInstance();
        // a default: evaluated by the call (the marker was passed) as by the dump
        assertEquals("dflt", invoke(udf, "call", 0));
        assertEquals("dflt", invoke(udf, "dump", 0));
        // no default: the caller gets what it passed in, null, not the marker, in both
        assertNull(invoke(udf, "call", 1));
        assertNull(invoke(udf, "dump", 1));
    }

    @Test
    void theMarkerIsPassedOnlyByTheRealCall() throws Exception {
        // a getDefaultValue that answers what it is passed: the dump gets null, the call is given the marker (and hands back its own d)
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        byte[] original = udfImpl("nullOrDefault", true);
        byte[] patched = DefaultGate.rewrite(original, new String[1]);
        assertNotNull(patched);
        Object udf = new Loader().define(patched).getDeclaredConstructor().newInstance();
        assertEquals("dflt", invoke(udf, "call", 0));
        assertSame(null, invoke(udf, "call", 1));
    }

    @Test
    void aClassThatIsNotShapedLikeLuceesIsLeftAlone() {
        String[] why = {null};

        assertNull(DefaultGate.rewrite(udfImpl("somethingElse", true), why));
        assertEquals("no call of getDefaultValue in defineArguments", why[0]);
        assertNull(DefaultGate.rewrite(udfImpl("defineArguments", false), new String[1]));
        assertNotNull(Constants.EMPTY_OBJECT_ARRAY);
    }

    @Test
    void aClassThatHasUdRealAlreadyOrAnotherNameIsLeftAlone() {
        String[] why = {null};
        // a class whose caller is named ud$real is not one of ours: the method the patch adds would clash
        assertNull(DefaultGate.rewrite(udfImpl("ud$real", true), why));
        assertEquals("ud$real is already there", why[0]);
        // not UDFImpl at all
        ClassWriter other = new ClassWriter(0);
        other.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "lucee/runtime/type/Other", null, "java/lang/Object", null);
        other.visitEnd();
        why[0] = null;
        assertNull(DefaultGate.rewrite(other.toByteArray(), why));
        assertEquals("not " + CLASS, why[0]);
    }

    @Test
    void theTransformerPatchesUdfImplAndRecordsItThenSaysSoWhenItCannot() {
        DefaultProbe.resetGate();
        try {
            Transformer transformer = new Transformer();
            ClassLoader loader = DefaultGateTest.class.getClassLoader();

            assertNotNull(transformer.transform(loader, CLASS, null, null, udfImpl("defineArguments", true)));
            assertEquals(1, DefaultProbe.gateState());

            // not as expected: left as it is, and no probe is written afterwards (nothing could hit it)
            java.io.PrintStream before = System.err;
            java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(err));
            try {
                assertNull(transformer.transform(loader, CLASS, null, null, udfImpl("somethingElse", true)));
            } finally {
                System.setErr(before);
            }
            assertEquals(-1, DefaultProbe.gateState());
            org.junit.jupiter.api.Assertions.assertTrue(err.toString().contains("will not be logged"), err.toString());
        } finally {
            DefaultProbe.resetGate();
        }
    }

    @Test
    void withDefaultsOffUdfImplIsNotPatched() {
        DefaultProbe.enabled(false);
        try {
            assertNull(new Transformer().transform(DefaultGateTest.class.getClassLoader(), CLASS, null, null, udfImpl("defineArguments", true)));
            assertEquals(0, DefaultProbe.gateState());
        } finally {
            DefaultProbe.enabled(true);
            DefaultProbe.resetGate();
        }
    }
}
