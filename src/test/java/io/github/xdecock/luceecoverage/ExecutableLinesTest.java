package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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
    void aStatementThatWritesALiteralKeepsItsText() throws Exception {
        Class<?> page = PageClasses.pageWithTexts("pages.Texts", 0, null, 13, "\n", 14, null, 27, "\n<p>a</p>\n");

        ExecutableLines.Statements statements = ExecutableLines.statements(page);

        assertEquals(Set.of(0, 13, 14, 27), statements.offsets());
        assertEquals(java.util.Map.of(13, "\n", 27, "\n<p>a</p>\n"), statements.texts());
    }

    @Test
    void aWriteOfSomethingComputedIsNotAText() throws Exception {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "pages/Computed", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, 20);
        mv.visitLdcInsn("id");
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
        // <cfoutput>#x#</cfoutput>: the value is computed, then written
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/type/LiteralValue", "l1", "(Llucee/runtime/PageContext;)Ljava/lang/Number;", false);
        mv.visitLdcInsn("1");
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "write", "(Ljava/lang/String;)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();

        ExecutableLines.Statements statements = ExecutableLines.statements(new PageClasses.Loader("pages.Computed", cw.toByteArray()).define());

        assertEquals(Set.of(20), statements.offsets());
        assertTrue(statements.texts().isEmpty());
    }

    @Test
    void aWriteOfAnotherClassOrKindIsNotAText() throws Exception {
        for (Object[] call : new Object[][] {
            {Opcodes.INVOKEVIRTUAL, "some/other/Writer"},
            {Opcodes.INVOKESTATIC, "lucee/runtime/PageContext"}}) {
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "pages/Foreign", null, "java/lang/Object", null);
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitIntInsn(Opcodes.BIPUSH, 30);
            mv.visitLdcInsn("id");
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitLdcInsn("\n");
            mv.visitMethodInsn((Integer) call[0], (String) call[1], "write", "(Ljava/lang/String;)V", false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            cw.visitEnd();

            ExecutableLines.Statements statements = ExecutableLines.statements(new PageClasses.Loader("pages.Foreign", cw.toByteArray()).define());

            assertEquals(Set.of(30), statements.offsets());
            assertTrue(statements.texts().isEmpty(), call[1] + " " + call[0]);
        }
    }

    @Test
    void anyOtherInstructionBeforeTheWriteMakesItNoText() throws Exception {
        List<java.util.function.Consumer<MethodVisitor>> between = java.util.Arrays.asList(
            mv -> mv.visitIincInsn(1, 1),
            mv -> mv.visitVarInsn(Opcodes.ASTORE, 2),
            mv -> mv.visitVarInsn(Opcodes.ALOAD, 0),
            mv -> mv.visitMultiANewArrayInsn("[[I", 1),
            mv -> mv.visitInvokeDynamicInsn("x", "()V", new org.objectweb.asm.Handle(Opcodes.H_INVOKESTATIC, "a/B", "m",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false)),
            mv -> {
                org.objectweb.asm.Label next = new org.objectweb.asm.Label();
                mv.visitTableSwitchInsn(0, 0, next, next);
                mv.visitLabel(next);
            },
            mv -> {
                org.objectweb.asm.Label next = new org.objectweb.asm.Label();
                mv.visitLookupSwitchInsn(next, new int[0], new org.objectweb.asm.Label[0]);
                mv.visitLabel(next);
            },
            mv -> mv.visitLdcInsn("another string"));
        for (int i = 0; i < between.size(); i++) {
            for (boolean beforeTheString : new boolean[] {true, false}) {
                // the class is only read, never linked: the frames and stacks do not matter
                ClassWriter cw = new ClassWriter(0);
                cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "pages/Between", null, "java/lang/Object", null);
                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitIntInsn(Opcodes.BIPUSH, 40);
                mv.visitLdcInsn("id");
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                if (beforeTheString) {
                    between.get(i).accept(mv);
                }
                mv.visitLdcInsn("\n");
                if (!beforeTheString) {
                    between.get(i).accept(mv);
                }
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "write", "(Ljava/lang/String;)V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(3, 3);
                mv.visitEnd();
                cw.visitEnd();

                ExecutableLines.Statements statements = ExecutableLines.statements(new PageClasses.Loader("pages.Between", cw.toByteArray()).define());

                assertEquals(Set.of(40), statements.offsets());
                assertTrue(statements.texts().isEmpty(), "case " + i + (beforeTheString ? " before" : " after") + " the string");
            }
        }
    }

    @Test
    void anExternalizedTextIsReadFromTheFileBesideTheClass() throws Exception {
        // small and large ints for from and length; the file is UTF-8 and the offsets count chars
        byte[] txt = ("é\n<p>a</p>" + " ".repeat(300) + "<b/>").getBytes(java.nio.charset.StandardCharsets.UTF_8);

        ExecutableLines.Statements statements = ExecutableLines.statements(externalized(txt, 13, 1, 9, 27, 10, 300, 40, 310, 4));

        assertEquals(Set.of(13, 27, 40), statements.offsets());
        assertEquals(java.util.Map.of(13, "\n<p>a</p>", 27, " ".repeat(300), 40, "<b/>"), statements.texts());
    }

    @Test
    void externalizedTextsThatCannotBeReadAreAnError() {
        for (byte[] txt : new byte[][] {null, {'a'}}) {
            Class<?> page = externalized(txt, 13, 0, 20);

            IllegalStateException e = assertThrows(IllegalStateException.class, () -> ExecutableLines.statements(page));
            assertTrue(e.getMessage().contains("externalizeStringGte"), e.getMessage());
        }
    }

    /** A page whose texts are externalized, as {offset, from, length} triples; {@code txt} is served beside the class unless null. */
    private static Class<?> externalized(byte[] txt, int... triples) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "pages/Ext", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "call", "(Llucee/runtime/PageContext;)V", null, null);
        mv.visitCode();
        for (int i = 0; i < triples.length; i += 3) {
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitIntInsn(Opcodes.SIPUSH, triples[i]);
            mv.visitLdcInsn("id");
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitIntInsn(Opcodes.SIPUSH, triples[i + 1]);
            mv.visitIntInsn(Opcodes.SIPUSH, triples[i + 2]);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "pages/Ext", "str", "(Llucee/runtime/PageContext;II)Ljava/lang/String;", false);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "write", "(Ljava/lang/String;)V", false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        byte[] bytes = cw.toByteArray();
        return new PageClasses.Loader("pages.Ext", bytes) {
            @Override
            public java.io.InputStream getResourceAsStream(String resource) {
                if (resource.equals("pages/Ext.txt")) {
                    return txt == null ? null : new java.io.ByteArrayInputStream(txt);
                }
                return super.getResourceAsStream(resource);
            }
        }.define();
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

    @Test
    void aRenamedPageIsReadFromTheFileOfItsOriginalName() throws Exception {
        // Lucee 7 defines a_cfc$cf$1 from bytes that are not on disk; the compiler's a_cfc$cf.class is.
        byte[] renamed = PageClasses.bytes("pages.Renamed$cf$1", 1);
        byte[] original = PageClasses.bytes("pages.Renamed$cf", 7, 8);

        assertEquals(Set.of(7, 8), ExecutableLines.offsets(new RenamedLoader("pages.Renamed$cf$1", renamed, "pages/Renamed$cf.class", original).define()));
    }

    @Test
    void aRenamedPageWithoutTheOriginalFileIsAnError() {
        Class<?> page = new RenamedLoader("pages.Gone$cf$1a", PageClasses.bytes("pages.Gone$cf$1a", 1), "pages/Other$cf.class", new byte[0]).define();

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ExecutableLines.offsets(page));
        assertTrue(e.getMessage().contains("no class bytes for pages.Gone$cf$1a"));
    }

    @Test
    void aNameThatIsNotARenamedPageHasNoFallback() {
        // only a page's $cf$<counter> is Lucee's rename: an inner class of a plain class does not borrow its outer class's file
        Class<?> page = new RenamedLoader("pages.Plain$1", PageClasses.bytes("pages.Plain$1", 1), "pages/Plain.class", PageClasses.bytes("pages.Plain", 5)).define();

        assertThrows(IllegalStateException.class, () -> ExecutableLines.offsets(page));
    }

    /** A page defined from bytes the loader does not serve; it serves one other file. */
    private static final class RenamedLoader extends ClassLoader {
        private final String name;
        private final byte[] bytes;
        private final String served;
        private final byte[] servedBytes;

        RenamedLoader(String name, byte[] bytes, String served, byte[] servedBytes) {
            super(PageClasses.class.getClassLoader());
            this.name = name;
            this.bytes = bytes;
            this.served = served;
            this.servedBytes = servedBytes;
        }

        Class<?> define() {
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public java.io.InputStream getResourceAsStream(String resource) {
            return resource.equals(served) ? new java.io.ByteArrayInputStream(servedBytes) : null;
        }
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
