package io.github.xdecock.luceecoverage.agent;

import java.util.HashSet;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Lucee's CFML transformer hands a {@code </} that closes no CFML tag (the start of {@code </td>}) to the body with no position, at three
 * places of {@code CFMLTransformer} (the same on Lucee 5.3 to 8.0): {@code addPrintOut(factory, "</", null, null)}. When that {@code </}
 * starts a text (right after a tag, an {@code #expr#}, or at the start of a file or body) the whole text keeps the null position, so no
 * {@code exeLogStart} is compiled for it. This puts the two positions of the {@code </} in place of the two nulls; the source is at the
 * character after it at those three places. The text itself is not touched.
 */
final class ClosingText {

    /** The calls of {@code addPrintOut} with the two nulls Lucee has; any other number means an engine this does not know. */
    static final int SITES = 3;

    private static final String DATA = "lucee/transformer/cfml/Data";
    private static final String SOURCE = "lucee/transformer/util/SourceCode";
    private static final String POSITION = "Llucee/transformer/Position;";
    private static final String ADD = "(Llucee/transformer/Factory;Ljava/lang/String;" + POSITION + POSITION + ")V";

    /** What the added instructions use. The class itself must use each of them, so that none can be missing when a page is compiled. */
    private static final String SRC_CODE = DATA + ".srcCode L" + SOURCE + ";";
    private static final String GET_POS = SOURCE + ".getPos ()I";
    private static final String GET_POSITION = SOURCE + ".getPosition ()" + POSITION;
    private static final String GET_POSITION_AT = SOURCE + ".getPosition (I)" + POSITION;

    private ClosingText() {
    }

    /** The rewritten class, or null (and why) when it is not as expected: then nothing is changed. */
    static byte[] rewrite(byte[] bytes, String[] why) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = {0};
        Set<String> used = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor next = super.visitMethod(access, name, desc, sig, ex);
                // the three sites are in instance methods whose first argument is the Data: local 1
                boolean candidate = (access & Opcodes.ACC_STATIC) == 0 && desc.startsWith("(L" + DATA + ";");
                return new Positions(next, candidate, sites, used);
            }
        }, 0);
        if (sites[0] != SITES) {
            why[0] = sites[0] + " places give a </ no position, " + SITES + " expected";
            return null;
        }
        for (String member : new String[] {SRC_CODE, GET_POS, GET_POSITION, GET_POSITION_AT}) {
            if (!used.contains(member)) {
                why[0] = "it does not use " + member;
                return null;
            }
        }
        return writer.toByteArray();
    }

    /**
     * Holds back the two {@code aconst_null} that follow the {@code ldc "</"} until it is known whether an {@code addPrintOut} comes next.
     * Every other instruction, and whatever marks a place between two (a label, a frame, a line number), lets them go first.
     */
    private static final class Positions extends MethodVisitor {

        private final boolean candidate;
        private final int[] sites;
        private final Set<String> used;
        /** 0: nothing held; 1: the ldc of "</" was passed on; 2 and 3: one and two aconst_null are held back. */
        private int step;

        Positions(MethodVisitor next, boolean candidate, int[] sites, Set<String> used) {
            super(Opcodes.ASM9, next);
            this.candidate = candidate;
            this.sites = sites;
            this.used = used;
        }

        private void release() {
            for (int i = 1; i < step; i++) {
                super.visitInsn(Opcodes.ACONST_NULL);
            }
            step = 0;
        }

        @Override
        public void visitLdcInsn(Object value) {
            release();
            super.visitLdcInsn(value);
            step = candidate && "</".equals(value) ? 1 : 0;
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.ACONST_NULL && (step == 1 || step == 2)) {
                step++;
            } else {
                release();
                super.visitInsn(opcode);
            }
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
            used.add(owner + "." + method + " " + descriptor);
            if (step == 3 && method.equals("addPrintOut") && descriptor.equals(ADD)) {
                step = 0;
                source();
                super.visitInsn(Opcodes.DUP);
                super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPos", "()I", false);
                super.visitInsn(Opcodes.ICONST_2);
                super.visitInsn(Opcodes.ISUB);
                super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPosition", "(I)" + POSITION, false);
                source();
                super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SOURCE, "getPosition", "()" + POSITION, false);
                sites[0]++;
            } else {
                release();
            }
            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
        }

        private void source() {
            super.visitVarInsn(Opcodes.ALOAD, 1);
            super.visitFieldInsn(Opcodes.GETFIELD, DATA, "srcCode", "L" + SOURCE + ";");
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String field, String descriptor) {
            used.add(owner + "." + field + " " + descriptor);
            release();
            super.visitFieldInsn(opcode, owner, field, descriptor);
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            release();
            super.visitIntInsn(opcode, operand);
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            release();
            super.visitVarInsn(opcode, var);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            release();
            super.visitTypeInsn(opcode, type);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            release();
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitIincInsn(int var, int increment) {
            release();
            super.visitIincInsn(var, increment);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle handle, Object... arguments) {
            release();
            super.visitInvokeDynamicInsn(name, descriptor, handle, arguments);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            release();
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            release();
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
            release();
            super.visitMultiANewArrayInsn(descriptor, dimensions);
        }

        @Override
        public void visitLabel(Label label) {
            release();
            super.visitLabel(label);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            release();
            super.visitFrame(type, numLocal, local, numStack, stack);
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            release();
            super.visitLineNumber(line, start);
        }
    }
}
