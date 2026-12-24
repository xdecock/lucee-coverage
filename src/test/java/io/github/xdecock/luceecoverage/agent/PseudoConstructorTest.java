package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * The rewrite of Lucee's ExpressionUtil (which makes the statements of a component outside its functions logged), on classes built like
 * the ones of Lucee: {@code doLog} and {@code call_Log} test {@code indexOfIgnoreCase[NoCheck](methodName, "call") != -1}.
 */
class PseudoConstructorTest {

    private static final String UTIL = "lucee/transformer/bytecode/util/ExpressionUtil";
    private static final String STRING_UTIL = "lucee/commons/lang/StringUtil";
    private static final String DESC = "(Ljava/lang/String;Ljava/lang/String;)I";

    @AfterEach
    void restore() {
        new Transformer(); // the state of the last agent is static: back to the default
    }

    /** what a method of the fake does with the name of a generated method: ldc "call", then the call to the index function */
    private interface Body {
        void write(MethodVisitor mv, String indexMethod);
    }

    private static void test(MethodVisitor mv, String indexMethod, String needle, String desc) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitLdcInsn(needle);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, STRING_UTIL, indexMethod, desc, false);
    }

    /** {@code static boolean name(String methodName) { return indexOf(methodName, "call") != -1; }}, with the jumps Lucee's javac writes */
    private static final Body LOG = (mv, index) -> {
        Label no = new Label();
        Label end = new Label();
        test(mv, index, "call", DESC);
        mv.visitInsn(Opcodes.ICONST_M1);
        mv.visitJumpInsn(Opcodes.IF_ICMPEQ, no);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, end);
        mv.visitLabel(no);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitLabel(end);
        mv.visitInsn(Opcodes.IRETURN);
    };

    /** the shape of call_Log: a guard that returns early, which a statement nobody logs falls into */
    private static final Body GUARD = (mv, index) -> {
        Label go = new Label();
        test(mv, index, "call", DESC);
        mv.visitInsn(Opcodes.ICONST_M1);
        mv.visitJumpInsn(Opcodes.IF_ICMPNE, go);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitLabel(go);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IRETURN);
    };

    private static final Body OTHER_NEEDLE = (mv, index) -> {
        test(mv, index, "other", DESC);
        mv.visitInsn(Opcodes.IRETURN);
    };

    private static final Body OTHER_DESCRIPTOR = (mv, index) -> {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitLdcInsn("call");
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, STRING_UTIL, index, "(Ljava/lang/String;Ljava/lang/String;I)I", false);
        mv.visitInsn(Opcodes.IRETURN);
    };

    private static final Body WITH_A_STEP_BETWEEN = (mv, index) -> {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitLdcInsn("call");
        mv.visitInsn(Opcodes.DUP);
        mv.visitInsn(Opcodes.POP);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, STRING_UTIL, index, DESC, false);
        mv.visitInsn(Opcodes.IRETURN);
    };

    private static final Body TWICE = (mv, index) -> {
        test(mv, index, "call", DESC);
        mv.visitInsn(Opcodes.POP);
        test(mv, index, "call", DESC);
        mv.visitInsn(Opcodes.IRETURN);
    };

    private static final Body NO_CALL_AT_ALL = (mv, index) -> {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false);
        mv.visitInsn(Opcodes.IRETURN);
    };

    /** The fake class, its two methods written by the given bodies (the first returns 1 when "call" is found...: see LOG and GUARD). */
    private static byte[] util(Body doLog, String doLogIndex, Body callLog, String callLogIndex) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
            @Override
            protected String getCommonSuperClass(String a, String b) {
                return "java/lang/Object";
            }
        };
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, UTIL, null, "java/lang/Object", null);
        if (doLog != null) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "doLog", "(Ljava/lang/String;)Z", null, null);
            mv.visitCode();
            doLog.write(mv, doLogIndex);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        if (callLog != null) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, "call_Log", "(Ljava/lang/String;)Z", null, null);
            mv.visitCode();
            callLog.write(mv, callLogIndex);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] shape(String index) {
        return util(LOG, index, GUARD, index);
    }

    private static byte[] transform(byte[] bytes) {
        return new Transformer().transform(PseudoConstructorTest.class.getClassLoader(), UTIL, null, null, bytes);
    }

    private static Class<?> define(byte[] bytes) {
        class Definer extends ClassLoader {
            Definer() {
                super(PseudoConstructorTest.class.getClassLoader());
            }

            Class<?> define() {
                return defineClass(UTIL.replace('/', '.'), bytes, 0, bytes.length);
            }
        }
        return new Definer().define();
    }

    private static boolean logs(Class<?> util, String method, String name) throws Exception {
        Method m = util.getDeclaredMethod(method, String.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, name);
    }

    private static void verifies(byte[] bytes) {
        StringWriter out = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(bytes), PseudoConstructorTest.class.getClassLoader(), false, new PrintWriter(out));
        assertEquals("", out.toString(), "the class must pass ASM's verifier");
    }

    private static String stderrOf(Runnable action) {
        PrintStream real = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            action.run();
        } finally {
            System.setErr(real);
        }
        return captured.toString();
    }

    private void bothShapesAreRewritten(String index) throws Exception {
        byte[] original = shape(index);
        Class<?> before = define(original);
        assertFalse(logs(before, "doLog", "initComponent"), "Lucee does not log the pseudo-constructor");
        assertFalse(logs(before, "doLog", "staticConstructor"), "nor the body of a static block");
        byte[] changed = transform(original);
        assertNotNull(changed);
        verifies(changed);
        Class<?> after = define(changed);
        for (String method : new String[] {"doLog", "call_Log"}) {
            assertTrue(logs(after, method, "initComponent"), method + ": the pseudo-constructor is logged");
            assertTrue(logs(after, method, "staticConstructor"), method + ": the body of a static block is logged");
            assertFalse(logs(after, method, "staticconstructor"), method + ": the name is compared exactly (case too)");
            assertFalse(logs(after, method, "staticConstructorX"), method + ": and whole");
            assertFalse(logs(after, method, "udfDefaultValue0"), method + ": the default values of the arguments are not added");
            assertFalse(logs(after, method, "static"), method + ": nor a prefix");
            assertTrue(logs(after, method, "call"), method + ": a method called call keeps being logged");
            assertTrue(logs(after, method, "_call_Component_x"), method + ": and one that contains it");
            assertTrue(logs(after, method, "CALLX"), method + ": whatever the case");
            assertFalse(logs(after, method, "udfXyz1"), method + ": a method with no \"call\" is still not logged");
            assertFalse(logs(after, method, "initComponentX"), method + ": only the exact name of the pseudo-constructor is added");
            assertFalse(logs(after, method, "init"), method + ": init is not initComponent");
            assertFalse(logs(after, method, ""), method + ": nor an empty name");
        }
        assertTrue(Transformer.pseudoConstructorLogged());
    }

    @Test
    void theNoCheckShapeOfLucee71AndLaterIsRewritten() throws Exception {
        bothShapesAreRewritten("indexOfIgnoreCaseNoCheck");
    }

    @Test
    void theShapeOfLucee62AndEarlierIsRewritten() throws Exception {
        bothShapesAreRewritten("indexOfIgnoreCase");
    }

    @Test
    void aMixOfBothNamesInTheTwoMethodsIsRewrittenToo() throws Exception {
        byte[] changed = transform(util(LOG, "indexOfIgnoreCase", GUARD, "indexOfIgnoreCaseNoCheck"));
        assertNotNull(changed);
        verifies(changed);
        assertTrue(logs(define(changed), "call_Log", "initComponent"));
        assertTrue(logs(define(changed), "call_Log", "staticConstructor"));
    }

    private void leftAlone(byte[] bytes, String reason) {
        byte[][] result = new byte[1][];
        String err = stderrOf(() -> result[0] = transform(bytes));
        assertNull(result[0], "nothing is changed: " + reason);
        assertTrue(err.contains("will not be logged") && err.contains(UTIL), "the agent says why: " + err);
        assertFalse(Transformer.pseudoConstructorLogged(), "and reports it");
    }

    @Test
    void aClassWithoutCallLogIsLeftAloneAndNotHalfRewritten() {
        leftAlone(util(LOG, "indexOfIgnoreCaseNoCheck", null, null), "call_Log is missing: patching doLog alone is what broke Lucee 6.2");
    }

    @Test
    void aClassWithoutDoLogIsLeftAlone() {
        leftAlone(util(null, null, GUARD, "indexOfIgnoreCase"), "doLog is missing");
    }

    @Test
    void oneSiteOfTheTwoWithAnotherNeedleIsLeftAlone() {
        leftAlone(util(LOG, "indexOfIgnoreCase", OTHER_NEEDLE, "indexOfIgnoreCase"), "call_Log does not test for \"call\"");
    }

    @Test
    void anotherDescriptorIsLeftAlone() {
        leftAlone(util(LOG, "indexOfIgnoreCase", OTHER_DESCRIPTOR, "indexOfIgnoreCase"), "the index function does not take two strings");
    }

    @Test
    void aStepBetweenTheConstantAndTheCallIsLeftAlone() {
        leftAlone(util(LOG, "indexOfIgnoreCase", WITH_A_STEP_BETWEEN, "indexOfIgnoreCase"), "not the sequence that is known");
    }

    @Test
    void twoSitesInOneMethodAreLeftAlone() {
        leftAlone(util(TWICE, "indexOfIgnoreCase", GUARD, "indexOfIgnoreCase"), "ambiguous");
    }

    @Test
    void aMethodWithNoSiteAtAllIsLeftAlone() {
        leftAlone(util(LOG, "indexOfIgnoreCase", NO_CALL_AT_ALL, null), "no site in call_Log");
    }

    @Test
    void aClassThatIsNotAClassFileIsLeftAloneToo() {
        String err = stderrOf(() -> assertNull(transform(new byte[] {1, 2, 3})));
        assertTrue(err.contains("will not be logged"), err);
        assertFalse(Transformer.pseudoConstructorLogged());
    }

    @Test
    void aSpecificMessageNamesTheStaticBlocksToo() {
        String err = stderrOf(() -> assertNull(transform(util(LOG, "indexOfIgnoreCase", null, null))));
        assertTrue(err.contains(UTIL) && err.contains("matching site"), "the agent says why: " + err);
    }

    @Test
    void theOptionOffLeavesTheClassAloneAndSaysSo() {
        Transformer off = new Transformer(false, false);
        assertNull(off.transform(PseudoConstructorTest.class.getClassLoader(), UTIL, null, null, shape("indexOfIgnoreCase")));
        assertFalse(Transformer.pseudoConstructorLogged());
    }

    @Test
    void otherClassesAreNotTouched() {
        assertNull(new Transformer().transform(PseudoConstructorTest.class.getClassLoader(), "lucee/transformer/bytecode/util/Other", null, null, shape("indexOfIgnoreCase")));
        assertTrue(Transformer.pseudoConstructorLogged());
    }
}
