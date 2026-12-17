package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ExecutableLinesTest {

    @Test
    void findsEveryOffsetWhateverTheInstructionThatPushesIt() throws Exception {
        // iconst_0, iconst_5, bipush, sipush and a constant-pool int: all the ways a compiler pushes an int
        Class<?> page = PageClasses.page("pages.AllForms", 0, 5, 65, 300, 70000, -1);

        assertEquals(Set.of(0, 5, 65, 300, 70000, -1), ExecutableLines.offsets(page));
    }

    @Test
    void aPageWithoutStatementsHasNoOffsets() throws Exception {
        assertTrue(ExecutableLines.offsets(PageClasses.page("pages.Empty")).isEmpty());
    }

    @Test
    void theSameOffsetLoggedTwiceCountsOnce() throws Exception {
        assertEquals(Set.of(10, 20), ExecutableLines.offsets(PageClasses.page("pages.Twice", 10, 20, 10)));
    }

    @Test
    void onlyExeLogStartCallsCount() throws Exception {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "pages/Other", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
        mv.visitCode();
        // another method, with the same arguments
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, 11);
        mv.visitLdcInsn("x");
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "somethingElse", "(ILjava/lang/String;)V", false);
        // exeLogStart with another signature
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, 12);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(I)V", false);
        // the real one, after an offset that a variable load must not carry over
        mv.visitIntInsn(Opcodes.BIPUSH, 13);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitLdcInsn("y");
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        Class<?> page = new PageClasses.Loader("pages.Other", cw.toByteArray()).define();

        assertTrue(ExecutableLines.offsets(page).isEmpty());
    }

    @Test
    void aClassWhoseBytesCannotBeFoundIsAnError() {
        Class<?> page = new ResourcelessLoader().define();

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ExecutableLines.offsets(page));
        assertTrue(e.getMessage().contains("no class bytes"));
    }

    /** Defines a page in a loader that serves no resources. */
    private static final class ResourcelessLoader extends ClassLoader {
        Class<?> define() {
            byte[] bytes = PageClasses.bytes("pages.Lost", 1);
            return defineClass("pages.Lost", bytes, 0, bytes.length);
        }

        @Override
        public java.io.InputStream getResourceAsStream(String name) {
            return null;
        }
    }
}
