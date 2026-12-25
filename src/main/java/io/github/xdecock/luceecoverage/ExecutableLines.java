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
     * the load of the page context, the ldc of the text and {@code invokevirtual PageContext.write(String)} (Lucee 5.3 to 8.0 compile it so), with
     * nothing else in between, with two exceptions for a very long text or an externalized one:
     * <ul>
     * <li>a literal of 32767 characters or more, or of over 65535 bytes in UTF-8, is several ldc joined by {@code String.concat}: they are
     * joined here the same way;</li>
     * <li>with Lucee's externalize-strings setting on, a text of at least {@code externalizeStringGte} characters is read back with a call to
     * {@code str(pc, from, length)}: the class does not hold it, so it is not in the texts and is reported like any other statement.</li>
     * </ul>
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
                    /*
                     * A text statement is exeLogStart, the load of the page context, the ldc of the text and the write, with no other instruction
                     * in between (a very long text is several ldc joined by String.concat): how far the code is in that sequence (0: not in it),
                     * and for which offset.
                     */
                    private int step;
                    private int pending;
                    private final java.util.Deque<String> pieces = new java.util.ArrayDeque<>(); // the constants of the text, joined as they are concatenated

                    /** An instruction that is not part of the sequence. */
                    private void other() {
                        step = 0;
                        lastInt = null;
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        step = 0;
                        lastInt = opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5 ? opcode - Opcodes.ICONST_0 : null;
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        step = 0;
                        lastInt = opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH ? operand : null;
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        // The id string follows the offset, so a String must not clear it.
                        if (value instanceof Integer) {
                            lastInt = (Integer) value;
                            step = 0;
                        } else if (value instanceof String && (step == 2 || step == 3)) {
                            if (step == 2) {
                                pieces.clear();
                            }
                            pieces.push((String) value);
                            step = 3;
                        } else {
                            step = 0;
                        }
                    }

                    @Override
                    public void visitVarInsn(int opcode, int var) {
                        step = step == 1 && opcode == Opcodes.ALOAD ? 2 : 0;
                        lastInt = null;
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                        other();
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        other();
                    }

                    @Override
                    public void visitJumpInsn(int opcode, org.objectweb.asm.Label label) {
                        other();
                    }

                    @Override
                    public void visitIincInsn(int var, int increment) {
                        other();
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String name, String desc, org.objectweb.asm.Handle handle, Object... arguments) {
                        other();
                    }

                    @Override
                    public void visitTableSwitchInsn(int min, int max, org.objectweb.asm.Label dflt, org.objectweb.asm.Label... labels) {
                        other();
                    }

                    @Override
                    public void visitLookupSwitchInsn(org.objectweb.asm.Label dflt, int[] keys, org.objectweb.asm.Label[] labels) {
                        other();
                    }

                    @Override
                    public void visitMultiANewArrayInsn(String desc, int dimensions) {
                        other();
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                        if (lastInt != null && "exeLogStart".equals(name) && "(ILjava/lang/String;)V".equals(desc)) {
                            offsets.add(lastInt);
                            pending = lastInt;
                            step = 1;
                        } else if (step == 3 && "java/lang/String".equals(owner) && "concat".equals(name) && pieces.size() > 1) {
                            String last = pieces.pop();
                            pieces.push(pieces.pop() + last);
                        } else {
                            if (step == 3 && pieces.size() == 1 && opcode == Opcodes.INVOKEVIRTUAL && "lucee/runtime/PageContext".equals(owner)
                                && "write".equals(name) && "(Ljava/lang/String;)V".equals(desc)) {
                                texts.put(pending, pieces.peek());
                            }
                            step = 0;
                        }
                        lastInt = null;
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        // the probes of the argument defaults that are expressions (see agent.DefaultProbe): statements Lucee does not log, and this agent does
        for (int offset : defaultProbes(pageClass)) {
            offsets.add(offset);
        }
        return new Statements(offsets, texts);
    }

    private static int[] defaultProbes(Class<?> pageClass) {
        try {
            return io.github.xdecock.luceecoverage.agent.DefaultProbe.offsetsOf(pageClass);
        } catch (NoClassDefFoundError e) {
            return new int[0]; // the bundle mode has no agent
        }
    }

    private static byte[] read(Class<?> pageClass, String className) throws IOException {
        try (InputStream in = pageClass.getClassLoader().getResourceAsStream(className.replace('.', '/') + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }
}
