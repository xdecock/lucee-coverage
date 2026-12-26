package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ClosingTextTest {

    private static final String SOURCE = "lucee/transformer/util/SourceCode";
    private static final String POSITION = "Llucee/transformer/Position;";
    private static final String ADD = "(Llucee/transformer/Factory;Ljava/lang/String;" + POSITION + POSITION + ")V";

    /** The shape of the calls in Lucee's CFMLTransformer: {@code parent.addPrintOut(data.factory, "</", null, null)}. */
    private static byte[] transformer(int sites, boolean usesPositions) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "lucee/transformer/cfml/tag/CFMLTransformer", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "transform", "(Llucee/transformer/cfml/Data;Llucee/transformer/Body;)V", null, null);
        mv.visitCode();
        if (usesPositions) {
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitFieldInsn(Opcodes.GETFIELD, "lucee/transformer/cfml/Data", "srcCode", "L" + SOURCE + ";");
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPos", "()I", false);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPosition", "(I)" + POSITION, false);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPosition", "()" + POSITION, false);
        }
        for (int i = 0; i < sites; i++) {
            mv.visitVarInsn(Opcodes.ALOAD, 2);
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitLdcInsn("</");
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "lucee/transformer/Body", "addPrintOut", ADD, true);
        }
        // not a site: the same start, then other kinds of instruction: they must stay after the two nulls
        mv.visitLdcInsn("</");
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitIntInsn(Opcodes.BIPUSH, 7);
        mv.visitLdcInsn("</");
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInvokeDynamicInsn("x", "()V", new Handle(Opcodes.H_INVOKESTATIC, "a/B", "c", "()V", false));
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** The instructions of the class, in order. */
    private static List<String> instructions(byte[] bytes) {
        List<String> found = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInsn(int opcode) {
                        found.add("insn " + opcode);
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        found.add("int " + operand);
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        found.add("ldc " + value);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String n, String d, Handle handle, Object... arguments) {
                        found.add("indy " + n);
                    }
                };
            }
        }, 0);
        return found;
    }

    @Test
    void positionsTheThreeSitesAndNothingElse() {
        String[] why = {null};
        byte[] before = transformer(ClosingText.SITES, true);
        byte[] changed = ClosingText.rewrite(before, why);
        assertNotNull(changed, why[0]);
        List<String> old = instructions(before);
        List<String> now = instructions(changed);
        int tail = old.size() - 8; // from the first ldc that is not a site
        assertArrayEquals(old.subList(tail, old.size()).toArray(), now.subList(now.size() - 8, now.size()).toArray());
        assertNull(ClosingText.rewrite(changed, why));
    }

    @Test
    void leavesAClassThatIsNotAsExpectedAlone() {
        String[] why = {null};
        assertNull(ClosingText.rewrite(transformer(ClosingText.SITES - 1, true), why));
        assertEquals("2 places give a </ no position, 3 expected", why[0]);
        assertNull(ClosingText.rewrite(transformer(ClosingText.SITES, false), why));
        assertEquals("it does not use lucee/transformer/cfml/Data.srcCode Llucee/transformer/util/SourceCode;", why[0]);
    }
}
