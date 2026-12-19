package io.github.xdecock.luceecoverage;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /** Lucee 7 gives a page recompiled while the old one is loaded a numbered name: a_cfc$cf becomes a_cfc$cf$1. */
    private static final Pattern RENAMED = Pattern.compile("^(.+\\$cf)\\$[0-9a-z]+$");

    /**
     * What a page logs: every offset, and for the statements that only write a literal text (the text between two tags, a newline, a
     * space, a line of HTML) that text, by offset. Lucee compiles such a statement as exeLogStart(offset, id), then
     * {@code invokevirtual PageContext.write(String)} (Lucee 5.3 to 8.0 compile it so), with nothing in between.
     */
    static final class Statements {
        private final Set<Integer> offsets;
        private final Map<Integer, String> texts;

        Statements(Set<Integer> offsets, Map<Integer, String> texts) {
            this.offsets = offsets;
            this.texts = texts;
        }

        Set<Integer> offsets() {
            return offsets;
        }

        /** Offset -> the literal text the statement writes; the other statements are not in it. */
        Map<Integer, String> texts() {
            return texts;
        }
    }

    static Set<Integer> offsets(Class<?> pageClass) throws Exception {
        return statements(pageClass).offsets();
    }

    static Statements statements(Class<?> pageClass) throws Exception {
        byte[] bytes = read(pageClass, pageClass.getName());
        if (bytes == null) {
            // The renamed class is defined from bytes that are not on disk, but the compiler wrote the same page, under the
            // original name: it has the same statements, so the same offsets (only the class name differs).
            Matcher renamed = RENAMED.matcher(pageClass.getName());
            if (renamed.matches()) {
                bytes = read(pageClass, renamed.group(1));
            }
        }
        if (bytes == null) {
            throw new IllegalStateException("no class bytes for " + pageClass.getName());
        }
        Set<Integer> offsets = new TreeSet<>();
        Map<Integer, String> texts = new TreeMap<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private Integer lastInt;
                    /** The offset of the statement just logged, until something other than a text write follows. */
                    private Integer pending;
                    private String pendingText;

                    @Override
                    public void visitInsn(int opcode) {
                        pending = null;
                        lastInt = opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5 ? opcode - Opcodes.ICONST_0 : null;
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        pending = null;
                        lastInt = opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH ? operand : null;
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        // The id string follows the offset, so a String must not clear it.
                        if (value instanceof Integer) {
                            lastInt = (Integer) value;
                            pending = null;
                        } else if (value instanceof String && pending != null) {
                            pendingText = (String) value;
                        }
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                        pending = null;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        pending = null;
                    }

                    @Override
                    public void visitJumpInsn(int opcode, org.objectweb.asm.Label label) {
                        pending = null;
                    }

                    @Override
                    public void visitVarInsn(int opcode, int var) {
                        lastInt = null;
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                        if (lastInt != null && "exeLogStart".equals(name) && "(ILjava/lang/String;)V".equals(desc)) {
                            offsets.add(lastInt);
                            pending = lastInt;
                            pendingText = null;
                        } else {
                            if (pending != null && pendingText != null && opcode == Opcodes.INVOKEVIRTUAL && "lucee/runtime/PageContext".equals(owner)
                                && "write".equals(name) && "(Ljava/lang/String;)V".equals(desc)) {
                                texts.put(pending, pendingText);
                            }
                            pending = null;
                        }
                        lastInt = null;
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        return new Statements(offsets, texts);
    }

    private static byte[] read(Class<?> pageClass, String className) throws IOException {
        try (InputStream in = pageClass.getClassLoader().getResourceAsStream(className.replace('.', '/') + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }
}
