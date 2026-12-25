package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

import lucee.transformer.bytecode.BytecodeContext;

/**
 * The rewrite of Lucee's statements that keep their jump labels in fields (loops, try), on classes built like Lucee's: the labels are created in the
 * constructor and visited in {@code _writeOut}, which Lucee calls once for each copy of a {@code finally} body that holds the statement. The
 * effect is checked on a real ASM {@code MethodWriter} (the one that throws in Lucee): two copies of a statement, each inside the try range the
 * execution log writes around a statement.
 */
class FreshLabelsTest {

    private static final String WHILE = "lucee/transformer/bytecode/statement/While";
    private static final String CONTEXT = "lucee/transformer/bytecode/BytecodeContext";
    private static final String LABEL = "org/objectweb/asm/Label";

    /** {@code class While { private Label begin = new Label(); private Label end = new Label(); private int hits; void _writeOut(BytecodeContext c) { c.visitLabel(begin); c.nop(); c.visitLabel(end); } }} */
    private static byte[] statement(String name, boolean finalLabels, boolean withWriteOut) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        int access = Opcodes.ACC_PRIVATE | (finalLabels ? Opcodes.ACC_FINAL : 0);
        cw.visitField(access, "begin", "L" + LABEL + ";", null, null).visitEnd();
        cw.visitField(access, "end", "L" + LABEL + ";", null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "hits", "I", null, null).visitEnd();
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        for (String f : new String[] {"begin", "end"}) {
            init.visitVarInsn(Opcodes.ALOAD, 0);
            init.visitTypeInsn(Opcodes.NEW, LABEL);
            init.visitInsn(Opcodes.DUP);
            init.visitMethodInsn(Opcodes.INVOKESPECIAL, LABEL, "<init>", "()V", false);
            init.visitFieldInsn(Opcodes.PUTFIELD, name, f, "L" + LABEL + ";");
        }
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        if (withWriteOut) {
            MethodVisitor w = cw.visitMethod(Opcodes.ACC_PUBLIC, "_writeOut", "(L" + CONTEXT + ";)V", null, null);
            w.visitCode();
            for (String f : new String[] {"begin", null, "end"}) {
                w.visitVarInsn(Opcodes.ALOAD, 1);
                if (f == null) {
                    w.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CONTEXT, "nop", "()V", false);
                    continue;
                }
                w.visitVarInsn(Opcodes.ALOAD, 0);
                w.visitFieldInsn(Opcodes.GETFIELD, name, f, "L" + LABEL + ";");
                w.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CONTEXT, "visitLabel", "(L" + LABEL + ";)V", false);
            }
            w.visitInsn(Opcodes.RETURN);
            w.visitMaxs(0, 0);
            w.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] transform(String name, byte[] bytes) {
        return new Transformer().transform(FreshLabelsTest.class.getClassLoader(), name, null, null, bytes);
    }

    private static Class<?> define(String name, byte[] bytes) {
        class Definer extends ClassLoader {
            Definer() {
                super(FreshLabelsTest.class.getClassLoader());
            }

            Class<?> define() {
                return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
            }
        }
        return new Definer().define();
    }

    private static Object label(Object statement, String field) throws Exception {
        Field f = statement.getClass().getDeclaredField(field);
        f.setAccessible(true);
        return f.get(statement);
    }

    /**
     * What Lucee does with the execution log on, for a statement in a {@code finally}: the body is written {@code copies} times, and each time the log
     * wraps the statement in a try range (visitTryCatchBlock last, as TryFinallyVisitor does). visitMaxs is where ASM throws.
     */
    private static void generate(Object statement, int copies) throws Exception {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "Generated", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m", "()V", null, null);
        mv.visitCode();
        BytecodeContext context = new BytecodeContext(mv);
        Method writeOut = statement.getClass().getMethod("_writeOut", BytecodeContext.class);
        for (int copy = 0; copy < copies; copy++) {
            Label before = new Label();
            Label after = new Label();
            Label end = new Label();
            mv.visitLabel(before);
            mv.visitInsn(Opcodes.NOP); // the exeLogStart call
            writeOut.invoke(statement, context);
            mv.visitJumpInsn(Opcodes.GOTO, end);
            mv.visitLabel(after);
            mv.visitInsn(Opcodes.POP); // the exception of the log's finally
            mv.visitLabel(end);
            mv.visitTryCatchBlock(before, after, after, null);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        cw.toByteArray();
    }

    @Test
    void aStatementWrittenTwiceInsideALogRangeBreaksVisitMaxsAsLucee() throws Exception {
        Object statement = define(WHILE, statement(WHILE, false, true)).getDeclaredConstructor().newInstance();
        generate(statement, 1); // written once: fine
        assertThrows(NullPointerException.class, () -> generate(statement, 2), "the same labels visited by two copies: the NPE of visitMaxs");
    }

    @Test
    void withFreshLabelsTheTwoCopiesGenerate() throws Exception {
        byte[] original = statement(WHILE, false, true);
        byte[] changed = transform(WHILE, original);
        assertNotNull(changed);
        StringWriter out = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(changed), FreshLabelsTest.class.getClassLoader(), false, new PrintWriter(out));
        assertEquals("", out.toString(), "the class must pass ASM's verifier");
        Object statement = define(WHILE, changed).getDeclaredConstructor().newInstance();
        generate(statement, 1);
        generate(statement, 2);
        generate(statement, 3);
    }

    @Test
    void everyLabelFieldIsNewAtEveryWriting() throws Exception {
        Object statement = define(WHILE, transform(WHILE, statement(WHILE, false, true))).getDeclaredConstructor().newInstance();
        Object begin = label(statement, "begin");
        Object end = label(statement, "end");
        generate(statement, 1);
        assertNotSame(begin, label(statement, "begin"), "begin is replaced when the statement is written");
        assertNotSame(end, label(statement, "end"), "and so is end");
        assertNotNull(label(statement, "begin"));
        Object second = label(statement, "begin");
        generate(statement, 1);
        assertNotSame(second, label(statement, "begin"));
        Field hits = statement.getClass().getDeclaredField("hits");
        hits.setAccessible(true);
        assertEquals(0, hits.getInt(statement), "a field that is not a label is left alone");
    }

    @Test
    void aClassThatIsNotAsExpectedIsLeftAlone() {
        assertNull(transform(WHILE, statement(WHILE, true, true)), "final label fields cannot be assigned");
        assertNull(transform(WHILE, statement(WHILE, false, false)), "no _writeOut: nothing to rewrite");
        assertNull(transform("lucee/transformer/bytecode/statement/If", statement("lucee/transformer/bytecode/statement/If", false, true)), "not one of the statements that keep labels");
    }

    @Test
    void theOptionTurnsItOff() {
        byte[] original = statement(WHILE, false, true);
        assertNull(new Transformer(false, true, false).transform(FreshLabelsTest.class.getClassLoader(), WHILE, null, null, original));
        assertNotNull(new Transformer(false, true, true).transform(FreshLabelsTest.class.getClassLoader(), WHILE, null, null, original));
    }

    @Test
    void theNamesAreTheStatementsThatKeepLabels() {
        for (String name : FreshLabels.CLASSES) {
            assertTrue(FreshLabels.handles(name));
        }
        assertEquals(8, FreshLabels.CLASSES.length);
        assertFalse(FreshLabels.handles("lucee/transformer/bytecode/statement/NativeSwitch"));
    }

    @Test
    void theFlagIsOnWhileNothingWasRefusedAndOffWithTheOptionOrOnceAClassIsRefused() {
        Transformer on = new Transformer(false, true, true);
        assertTrue(Transformer.freshLabelsActive(), "the intention, before any class is seen");
        assertNotNull(on.transform(FreshLabelsTest.class.getClassLoader(), WHILE, null, null, statement(WHILE, false, true)));
        assertTrue(Transformer.freshLabelsActive(), "a class that was rewritten keeps it on");
        assertNull(on.transform(FreshLabelsTest.class.getClassLoader(), "lucee/transformer/bytecode/statement/For", null, null, statement("lucee/transformer/bytecode/statement/For", true, true)));
        assertFalse(Transformer.freshLabelsActive(), "one refused class: the rewrite is not in effect");
        assertNotNull(on.transform(FreshLabelsTest.class.getClassLoader(), WHILE, null, null, statement(WHILE, false, true)));
        assertFalse(Transformer.freshLabelsActive(), "a later good class does not bring it back");
        new Transformer(false, true, false);
        assertFalse(Transformer.freshLabelsActive(), "freshlabels=off");
        new Transformer(false, true, true);
        assertTrue(Transformer.freshLabelsActive(), "a new transformer starts again");
    }
}
