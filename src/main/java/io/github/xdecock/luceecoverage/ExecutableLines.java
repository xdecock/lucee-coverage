package io.github.xdecock.luceecoverage;

import java.io.InputStream;
import java.util.Set;
import java.util.TreeSet;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Finds every source offset Lucee can report for a compiled page: with the execution log on, the page's
 * bytecode calls PageContext.exeLogStart(int offset, String id) once per statement, with the offset as a
 * constant. That set is the "executable" universe, by construction the one LineRecorder reports against.
 */
final class ExecutableLines {

    private ExecutableLines() {
    }

    static Set<Integer> offsets(Class<?> pageClass) throws Exception {
        String resource = pageClass.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = pageClass.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("no class bytes for " + pageClass.getName());
            }
            bytes = in.readAllBytes();
        }
        Set<Integer> offsets = new TreeSet<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private Integer lastInt;

                    @Override
                    public void visitInsn(int opcode) {
                        lastInt = opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5 ? opcode - Opcodes.ICONST_0 : null;
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        lastInt = opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH ? operand : null;
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        // The id string follows the offset, so a String must not clear it.
                        if (value instanceof Integer) {
                            lastInt = (Integer) value;
                        }
                    }

                    @Override
                    public void visitVarInsn(int opcode, int var) {
                        lastInt = null;
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                        if (lastInt != null && "exeLogStart".equals(name) && "(ILjava/lang/String;)V".equals(desc)) {
                            offsets.add(lastInt);
                        }
                        lastInt = null;
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        return offsets;
    }
}
