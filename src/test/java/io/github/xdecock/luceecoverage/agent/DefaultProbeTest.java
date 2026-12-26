package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

import lucee.runtime.PageContext;

/**
 * The probes of the argument defaults, on pages built like the ones of Lucee: {@code udfDefaultValue(PageContext, int function, int argument, Object)}
 * with an arm {@code if (argument == n) return <default>;} for each argument that has a default.
 */
class DefaultProbeTest {

    private static final String PC = "lucee/runtime/PageContext";
    private static final String DESC = "(L" + PC + ";IILjava/lang/Object;)Ljava/lang/Object;";

    @AfterEach
    void restore() {
        DefaultProbe.enabled(true);
        DefaultProbe.literals(false);
        DefaultProbe.resetGate();
    }

    /** the default of an arm: what Lucee's compiler writes for it */
    private enum Body { STRING, NUMBER, BOOLEAN, NONE, NULL, EXPRESSION, TWO_LINES, NEW_WITH_BRANCH }

    /** function, argument, line (of the first instruction; the second line of TWO_LINES is that one plus one, 0 for no line number), body */
    private static Object[] arm(int function, int argument, int line, Body body) {
        return new Object[] {function, argument, line, body};
    }

    private static void guard(MethodVisitor mv, int local, int value, Label next) {
        Label equal = new Label();
        Label joined = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, local);
        if (value <= 5) {
            mv.visitInsn(Opcodes.ICONST_0 + value);
        } else {
            mv.visitIntInsn(Opcodes.BIPUSH, value);
        }
        mv.visitJumpInsn(Opcodes.IF_ICMPEQ, equal);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitJumpInsn(Opcodes.GOTO, joined);
        mv.visitLabel(equal);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitLabel(joined);
        mv.visitJumpInsn(Opcodes.IFEQ, next);
    }

    private static void body(MethodVisitor mv, Body body, int line) {
        switch (body) {
            case STRING:
                mv.visitLdcInsn("s");
                break;
            case NUMBER:
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/type/LiteralValue", "l1", "(L" + PC + ";)Ljava/lang/Number;", false);
                break;
            case BOOLEAN:
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/Boolean", "TRUE", "Ljava/lang/Boolean;");
                break;
            case NONE:
                mv.visitVarInsn(Opcodes.ALOAD, 4);
                break;
            case NULL: {
                // null: asks whether the engine has full null support, else for the key "null" of the undefined scope
                Label full = new Label();
                Label end = new Label();
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/config/NullSupportHelper", "full", "(L" + PC + ";)Z", false);
                mv.visitJumpInsn(Opcodes.IFNE, full);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, PC, "us", "()Llucee/runtime/type/scope/Undefined;", false);
                mv.visitFieldInsn(Opcodes.GETSTATIC, "lucee/runtime/type/util/KeyConstants", "_NULL", "Ljava/lang/Object;");
                mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "lucee/runtime/type/scope/Undefined", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", true);
                mv.visitJumpInsn(Opcodes.GOTO, end);
                mv.visitLabel(full);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitLabel(end);
                break;
            }
            case TWO_LINES: {
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                Label second = new Label();
                mv.visitLabel(second);
                mv.visitLineNumber(line + 1, second);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/functions/dateTime/Now", "call", "(L" + PC + ";)Ljava/lang/Object;", false);
                break;
            }
            case NEW_WITH_BRANCH: {
                // new StringBuilder(argument == 0 ? "b" : "a"): the arm starts with the NEW, and the frames in the ternary name the object not yet built
                Label other = new Label();
                Label joined = new Label();
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder");
                mv.visitInsn(Opcodes.DUP);
                mv.visitVarInsn(Opcodes.ILOAD, 3);
                mv.visitJumpInsn(Opcodes.IFEQ, other);
                mv.visitLdcInsn("a");
                mv.visitJumpInsn(Opcodes.GOTO, joined);
                mv.visitLabel(other);
                mv.visitLdcInsn("b");
                mv.visitLabel(joined);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "(Ljava/lang/String;)V", false);
                break;
            }
            default:
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/functions/dateTime/Now", "call", "(L" + PC + ";)Ljava/lang/Object;", false);
        }
    }

    /** how many instructions that do nothing the method of the next pages starts with */
    private static int padding;
    /** the length and date of the source the next pages state, as a page class of Lucee does; null: they state none */
    private static long[] stamp;

    /** a page class with the method Lucee writes, for the arms (grouped by function, in the order given), with frames */
    private static byte[] page(String name, Object[]... arms) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        for (int i = 0; stamp != null && i < 2; i++) {
            MethodVisitor get = cw.visitMethod(Opcodes.ACC_PUBLIC, i == 0 ? "getSourceLength" : "getSourceLastModified", "()J", null, null);
            get.visitCode();
            get.visitLdcInsn(stamp[i]);
            get.visitInsn(Opcodes.LRETURN);
            get.visitMaxs(0, 0);
            get.visitEnd();
        }
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "udfDefaultValue", DESC, null, null);
        mv.visitCode();
        for (int i = 0; i < padding; i++) {
            mv.visitInsn(Opcodes.NOP);
        }
        Label end = new Label();
        List<Integer> functions = new ArrayList<>();
        for (Object[] a : arms) {
            if (!functions.contains((Integer) a[0])) {
                functions.add((Integer) a[0]);
            }
        }
        for (int function : functions) {
            Label nextFunction = new Label();
            guard(mv, 2, function, nextFunction);
            for (Object[] a : arms) {
                if ((Integer) a[0] != function) {
                    continue;
                }
                Label nextArm = new Label();
                guard(mv, 3, (Integer) a[1], nextArm);
                int line = (Integer) a[2];
                if (line > 0) {
                    Label here = new Label();
                    mv.visitLabel(here);
                    mv.visitLineNumber(line, here);
                }
                body(mv, (Body) a[3], line);
                mv.visitInsn(Opcodes.ARETURN);
                mv.visitJumpInsn(Opcodes.GOTO, end); // dead, as Lucee writes it (ASM turns it into nop, nop, athrow)
                mv.visitLabel(nextArm);
            }
            mv.visitJumpInsn(Opcodes.GOTO, end);
            mv.visitLabel(nextFunction);
        }
        mv.visitLabel(end);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class Loader extends ClassLoader {
        private final byte[] original;

        Loader(byte[] original) {
            super(DefaultProbeTest.class.getClassLoader());
            this.original = original;
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public java.io.InputStream getResourceAsStream(String resource) {
            return new java.io.ByteArrayInputStream(original);
        }
    }

    /** ten lines of source of 10 characters each ("line N...") */
    private static byte[] source(int lines) {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= lines; i++) {
            text.append("  l").append(i).append(i < 10 ? " " : "").append(" xx \n");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static int offsetOfLine(int line) {
        return DefaultProbe.lineOffsets(source(20), StandardCharsets.UTF_8, 0)[line];
    }

    /** a call that is not a real one (a metadata walk, a dump): the default that is passed in is "passed" */
    private static Object call(Object page, PageContext pc, int function, int argument) throws Exception {
        Method m = page.getClass().getMethod("udfDefaultValue", PageContext.class, int.class, int.class, Object.class);
        return m.invoke(page, pc, function, argument, "passed");
    }

    /** a real call of a function: UDFImpl passes the marker (see DefaultGate) */
    private static Object real(Object page, PageContext pc, int function, int argument) throws Exception {
        Method m = page.getClass().getMethod("udfDefaultValue", PageContext.class, int.class, int.class, Object.class);
        return m.invoke(page, pc, function, argument, lucee.runtime.op.Constants.EMPTY_OBJECT_ARRAY);
    }

    private static void verify(byte[] bytes) {
        StringWriter out = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(bytes), DefaultProbeTest.class.getClassLoader(), false, new PrintWriter(out));
        assertEquals("", out.toString());
    }

    @Test
    void aDefaultLiteralOrNotLogsItsLineForARealCallAndForNothingElse() throws Exception {
        DefaultProbe.literals(true);
        String name = "pages.Probed$cf";
        Object[][] arms = {arm(0, 0, 2, Body.STRING), arm(0, 1, 3, Body.EXPRESSION), arm(1, 0, 5, Body.NUMBER), arm(1, 1, 6, Body.NONE),
            arm(1, 2, 7, Body.EXPRESSION), arm(2, 0, 9, Body.NULL), arm(2, 1, 10, Body.BOOLEAN), arm(2, 2, 11, Body.EXPRESSION)};
        byte[] original = page(name, arms);
        Loader loader = new Loader(original);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);

        assertNotNull(probed);
        verify(probed);
        Object page = loader.define(name, probed).getDeclaredConstructor().newInstance();
        PageContext pc = new PageContext(null);
        // a metadata walk and a dump pass null or Lucee's null: every default is evaluated, none is logged
        assertEquals("s", call(page, pc, 0, 0));
        assertEquals("now", call(page, pc, 0, 1));
        assertEquals("passed", call(page, pc, 1, 1));
        assertEquals("now", call(page, pc, 2, 2));
        assertTrue(pc.logged.isEmpty(), "only a real call logs");
        // a real call: the literal and the expression, not the argument that has no default
        assertEquals("s", real(page, pc, 0, 0));
        assertEquals(lucee.runtime.op.Constants.EMPTY_OBJECT_ARRAY, real(page, pc, 1, 1)); // no default: what was passed in comes back
        assertEquals(1, pc.logged.size());
        assertEquals("now", real(page, pc, 0, 1));
        assertEquals("now", real(page, pc, 1, 2));
        assertEquals("now", real(page, pc, 2, 2));
        assertEquals("now", real(page, pc, 0, 1));
        assertEquals(5, pc.logged.size());
        assertEquals(offsetOfLine(2), pc.logged.get(0)[0]);
        assertEquals(offsetOfLine(3), pc.logged.get(1)[0]);
        assertEquals(offsetOfLine(7), pc.logged.get(2)[0]);
        assertEquals(offsetOfLine(11), pc.logged.get(3)[0]);
        assertEquals(pc.logged.get(1)[1], pc.logged.get(4)[1], "the id is the one of the site");
        assertTrue(pc.logged.get(0)[1] != pc.logged.get(1)[1], "each site has an id of its own");
        assertArrayEquals(new int[] {offsetOfLine(2), offsetOfLine(3), offsetOfLine(5), offsetOfLine(7), offsetOfLine(9), offsetOfLine(10), offsetOfLine(11)},
            DefaultProbe.offsetsOf(page.getClass()));
    }

    @Test
    void whenUdfImplCouldNotBePatchedNothingIsWrittenAndNothingIsExecutable() throws Exception {
        String name = "pages.Ungated$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        DefaultProbe.gate(false);

        Loader loader = new Loader(original);
        assertNull(DefaultProbe.rewrite(loader, name.replace('.', '/'), original));
        assertEquals(0, DefaultProbe.offsetsOf(Object.class).length);
        assertArrayEquals(new int[] {2}, DefaultProbe.missedLines(loader.define(name, original)), "the default is listed as not logged");
    }

    @Test
    void aDefaultOverSeveralLinesIsOnTheLineItStartsOn() throws Exception {
        String name = "pages.Multi$cf";
        byte[] original = page(name, arm(0, 0, 4, Body.TWO_LINES));
        Loader loader = new Loader(original);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);

        assertNotNull(probed);
        verify(probed);
        Class<?> c = loader.define(name, probed);
        assertArrayEquals(new int[] {offsetOfLine(4)}, DefaultProbe.offsetsOf(c));
    }

    @Test
    void aClassDefinedAgainFromTheSameBytesHasTheProbesOfTheFirstDefinition() throws Exception {
        // Lucee 6.1 defines the class of a compiled page again in every class loader it makes, without compiling it again: the agent is told
        // where the source is once. Left without probes, the classes of one page would not list the same statements.
        String name = "pages.Again$cf";
        byte[] original = page(name, arm(0, 0, 4, Body.EXPRESSION));
        Loader first = new Loader(original);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        byte[] probed = DefaultProbe.rewrite(first, name.replace('.', '/'), original);
        assertNotNull(probed);

        Loader second = new Loader(original);
        byte[] again = DefaultProbe.rewrite(second, name.replace('.', '/'), original); // no prepare: not compiled now

        assertArrayEquals(probed, again);
        verify(again);
        assertArrayEquals(new int[] {offsetOfLine(4)}, DefaultProbe.offsetsOf(second.define(name, again)));
        assertArrayEquals(new int[] {offsetOfLine(4)}, DefaultProbe.offsetsOf(first.define(name, probed)));
        // other bytes under that name (the page changed) are not given those probes
        byte[] changed = page(name, arm(0, 0, 4, Body.EXPRESSION), arm(0, 1, 5, Body.EXPRESSION));
        assertNull(DefaultProbe.rewrite(new Loader(changed), name.replace('.', '/'), changed));
    }

    @Test
    void aFewLargeRewrittenClassesClearTheMemoryOfRewrites() {
        DefaultProbe.forgetWritten();
        long each = DefaultProbe.MAX_WRITTEN_BYTES / 4 + 1;
        for (int i = 0; i < 3; i++) {
            DefaultProbe.remember("k" + i, new DefaultProbe.Written(new byte[(int) each], new int[0]));
        }
        assertEquals(3, DefaultProbe.writtenAgainSize());
        DefaultProbe.remember("k3", new DefaultProbe.Written(new byte[(int) each], new int[0]));
        assertEquals(1, DefaultProbe.writtenAgainSize()); // the fourth one went over the budget: cleared, then kept
        DefaultProbe.forgetWritten();
    }

    @Test
    void anArmWithoutALineNumberIsLeftAlone() throws Exception {
        String name = "pages.NoLine$cf";
        byte[] original = page(name, arm(0, 0, 0, Body.EXPRESSION));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
    }

    @Test
    void aPageWithoutItsSourceIsLeftAlone() {
        String name = "pages.NoSource$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION));

        assertNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
    }

    @Test
    void aLineBeyondTheSourceLeavesTheWholePageAlone() {
        String name = "pages.Beyond$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION), arm(0, 1, 99, Body.EXPRESSION));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
    }

    @Test
    void theArmsAfterTheFirstOneOfALineHaveTheLineInForceNotTheOneOfTheirReturn() throws Exception {
        // Lucee writes a line number entry when the line changes: three defaults on line 2 have one entry, and the return of the third one has the next line
        String name = "pages.SameLine$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION), arm(0, 1, 0, Body.EXPRESSION), arm(0, 2, 0, Body.EXPRESSION), arm(1, 0, 6, Body.EXPRESSION));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        Loader loader = new Loader(original);

        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);

        assertNotNull(probed);
        verify(probed);
        Object page = loader.define(name, probed).getDeclaredConstructor().newInstance();
        PageContext pc = new PageContext(null);
        real(page, pc, 0, 0);
        real(page, pc, 0, 1);
        real(page, pc, 0, 2);
        assertEquals(3, pc.logged.size());
        assertEquals(offsetOfLine(2), pc.logged.get(1)[0]);
        assertEquals(offsetOfLine(2), pc.logged.get(2)[0]);
        assertArrayEquals(new int[] {offsetOfLine(2), offsetOfLine(6)}, DefaultProbe.offsetsOf(page.getClass()));
    }

    @Test
    void aPageWithOnlyLiteralsHasNothingToProbeByDefaultAndIsProbedWithDefaultsAll() {
        String name = "pages.Literals$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.STRING), arm(0, 1, 3, Body.NUMBER), arm(0, 2, 4, Body.BOOLEAN), arm(0, 3, 5, Body.NULL), arm(0, 4, 6, Body.NONE));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));

        DefaultProbe.literals(true);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        assertNotNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
    }

    @Test
    void aMethodThatIsNotShapedLikeLuceesIsLeftAlone() {
        // the arms test another variable: not the argument index
        String name = "pages.Shape$cf";
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "udfDefaultValue", DESC, null, null);
        mv.visitCode();
        Label next = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 3);
        mv.visitJumpInsn(Opcodes.IFNE, next);
        Label here = new Label();
        mv.visitLabel(here);
        mv.visitLineNumber(2, here);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "lucee/runtime/functions/dateTime/Now", "call", "(L" + PC + ";)Ljava/lang/Object;", false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(next);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        byte[] original = cw.toByteArray();
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
    }

    @Test
    void aPageCompiledAgainWhileTheOldClassIsLoadedHasItsProbesToo() {
        // Lucee 7 defines it under a numbered name; what was kept at the compilation is under the name of the page
        String name = "pages.Again$cf$1";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION));
        DefaultProbe.prepare("pages.Again$cf", "T.cfm", source(20), 0);
        Loader loader = new Loader(original);

        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);

        assertNotNull(probed);
        assertArrayEquals(new int[] {offsetOfLine(2)}, DefaultProbe.offsetsOf(loader.define(name, probed)));
    }

    @Test
    void twoPagesOfOneClassNameWaitingAtOnceAreNotProbedOnEachOthersLines() throws Exception {
        // two mappings, one relative path: both pages are compiled before either class is defined, and nothing says which source is whose
        String name = "pages.Shared$cf";
        byte[] one = page(name, arm(0, 0, 2, Body.EXPRESSION));
        byte[] other = page(name, arm(0, 0, 4, Body.EXPRESSION));
        DefaultProbe.prepare(name, "a/T.cfm", source(20), 0);
        DefaultProbe.prepare(name, "b/T.cfm", source(20), 0);
        Loader first = new Loader(one);
        Loader second = new Loader(other);

        assertNull(DefaultProbe.rewrite(first, name.replace('.', '/'), one));
        assertNull(DefaultProbe.rewrite(second, name.replace('.', '/'), other));

        assertArrayEquals(new int[] {2}, DefaultProbe.missedLines(first.define(name, one)));
        assertArrayEquals(new int[] {4}, DefaultProbe.missedLines(second.define(name, other)));
        // one file compiled twice before a definition is not ambiguous, and neither is the name once the two are gone
        DefaultProbe.prepare(name, "a/T.cfm", source(20), 0);
        DefaultProbe.prepare(name, "a/T.cfm", source(20), 0);
        assertNotNull(DefaultProbe.rewrite(new Loader(one), name.replace('.', '/'), one));
    }

    private static byte[] stamped(String name, java.io.File file, int line) {
        stamp = new long[] {file.length(), file.lastModified()};
        try {
            return page(name, arm(0, 0, line, Body.EXPRESSION));
        } finally {
            stamp = null;
        }
    }

    private static java.io.File written(java.io.File folder, String name, byte[] text, long modified) throws Exception {
        java.io.File file = new java.io.File(folder, name);
        java.nio.file.Files.write(file.toPath(), text);
        assertTrue(file.setLastModified(modified));
        return file;
    }

    @Test
    void aClassIsProbedOnTheSourceItStatesWhateverElseOfItsNameIsWaiting(@org.junit.jupiter.api.io.TempDir java.io.File folder) throws Exception {
        // two mappings, one relative path: both pages are compiled before either class is defined, and each class states its source
        String name = "pages.Stated$cf";
        java.io.File a = written(folder, "a.cfm", source(20), 1_000_000_000_000L);
        java.io.File b = written(folder, "b.cfm", ("x\n" + new String(source(20), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8), 1_000_000_000_000L);
        byte[] ofA = stamped(name, a, 3);
        byte[] ofB = stamped(name, b, 3);
        DefaultProbe.prepare(name, a.getPath(), null, 0);
        DefaultProbe.prepare(name, b.getPath(), null, 0);
        Loader second = new Loader(ofB);
        Loader first = new Loader(ofA);

        byte[] probedB = DefaultProbe.rewrite(second, name.replace('.', '/'), ofB);
        byte[] probedA = DefaultProbe.rewrite(first, name.replace('.', '/'), ofA);

        assertArrayEquals(new int[] {DefaultProbe.lineOffsets(source(20), StandardCharsets.UTF_8, 0)[3]}, DefaultProbe.offsetsOf(first.define(name, probedA)));
        assertArrayEquals(new int[] {DefaultProbe.lineOffsets(java.nio.file.Files.readAllBytes(b.toPath()), StandardCharsets.UTF_8, 0)[3]},
            DefaultProbe.offsetsOf(second.define(name, probedB)));
    }

    @Test
    void copiesOfOneFileAreProbedAndFilesThatCannotBeToldApartAreNot(@org.junit.jupiter.api.io.TempDir java.io.File folder) throws Exception {
        String name = "pages.Copies$cf";
        java.io.File a = written(folder, "a.cfm", source(20), 1_000_000_000_000L);
        java.io.File copy = written(folder, "copy.cfm", source(20), 1_000_000_000_000L);
        byte[] original = stamped(name, a, 3);
        DefaultProbe.prepare(name, a.getPath(), null, 0);
        DefaultProbe.prepare(name, copy.getPath(), null, 0);
        assertNotNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));
        assertNotNull(DefaultProbe.rewrite(new Loader(original), name.replace('.', '/'), original));

        // the same length and date, other lines: nothing says which is whose
        byte[] moved = source(20);
        moved[0] = '\n';
        java.io.File other = written(folder, "other.cfm", moved, 1_000_000_000_000L);
        DefaultProbe.forgetWritten();
        DefaultProbe.prepare(name, a.getPath(), null, 0);
        DefaultProbe.prepare(name, other.getPath(), null, 0);
        Loader loader = new Loader(original);
        assertNull(DefaultProbe.rewrite(loader, name.replace('.', '/'), original));
        assertArrayEquals(new int[] {3}, DefaultProbe.missedLines(loader.define(name, original)));
    }

    @Test
    void aClassThatIsNotAPageClassIsLeftAlone() {
        byte[] original = new byte[] {1, 2, 3};
        DefaultProbe.prepare("pages.Garbage$cf", "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(new Loader(original), "pages/Garbage$cf", original)); // reported on stderr, never thrown
    }

    @Test
    void theTransformerWritesThemUnlessTheOptionSaysNo() {
        String name = "pages/ByTransformer$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.EXPRESSION));
        Transformer transformer = new Transformer();

        DefaultProbe.prepare(name.replace('/', '.'), "T.cfm", source(20), 0);
        assertNotNull(transformer.transform(new Loader(original), name, null, null, original));

        DefaultProbe.enabled(false);
        DefaultProbe.prepare(name.replace('/', '.'), "T.cfm", source(20), 0);
        assertNull(transformer.transform(new Loader(original), name, null, null, original));
    }

    /** the offsets the probes of a page with one expression default on line 3 log, for a source file of this path and content */
    private static int[] offsetsFor(String name, String path, byte[] text, int shift) {
        byte[] original = page(name, arm(0, 0, 3, Body.EXPRESSION));
        Loader loader = new Loader(original);
        DefaultProbe.prepare(name, path, text, shift);
        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);
        assertNotNull(probed);
        return DefaultProbe.offsetsOf(loader.define(name, probed));
    }

    @Test
    void theLinesOfADefaultEndAtACarriageReturnToo() {
        assertArrayEquals(new int[] {0, 0, 3, 6, 9}, DefaultProbe.lineOffsets("a\rbc\r\nd \r".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8, 0));
    }

    @Test
    void aScriptComponentIsShiftedAsTheEngineShiftsItsOffsets() {
        // a script component: its first significant character is not a "<"
        assertArrayEquals(new int[] {DefaultProbe.lineOffsets(source(20), StandardCharsets.UTF_8, 10)[3]}, offsetsFor("pages.Script$cf", "S.cfc", source(20), 10));

        // a tag component and a template are exact, whatever the engine
        byte[] tags = ("<cfcomponent>\n" + new String(source(20), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(new int[] {DefaultProbe.lineOffsets(tags, StandardCharsets.UTF_8, 0)[3]}, offsetsFor("pages.Tags$cf", "S.cfc", tags, 10));
        assertArrayEquals(new int[] {DefaultProbe.lineOffsets(source(20), StandardCharsets.UTF_8, 0)[3]}, offsetsFor("pages.Template$cf", "S.cfm", source(20), 10));
    }

    @Test
    void theLiteralDefaultsAreProbedOnlyWhenAskedFor() {
        String name = "pages.Everything$cf";
        byte[] original = page(name, arm(0, 0, 2, Body.STRING), arm(0, 1, 3, Body.EXPRESSION));
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        Loader loader = new Loader(original);
        assertArrayEquals(new int[] {offsetOfLine(3)}, DefaultProbe.offsetsOf(loader.define(name, DefaultProbe.rewrite(loader, name.replace('.', '/'), original))));

        DefaultProbe.literals(true);
        String all = "pages.All$cf";
        byte[] allOriginal = page(all, arm(0, 0, 2, Body.STRING), arm(0, 1, 3, Body.EXPRESSION));
        DefaultProbe.prepare(all, "T.cfm", source(20), 0);
        Loader allLoader = new Loader(allOriginal);
        assertArrayEquals(new int[] {offsetOfLine(2), offsetOfLine(3)},
            DefaultProbe.offsetsOf(allLoader.define(all, DefaultProbe.rewrite(allLoader, all.replace('.', '/'), allOriginal))));
    }

    @Test
    void theOffsetIsTheLastCharacterThatIsNotWhiteSpace() {
        byte[] text = "ab  \r\n\tcd \t\n\n  e".getBytes(StandardCharsets.UTF_8);

        // lines: "ab  \r" (1), "\tcd \t" (2), "" (3), "  e" (4, no line break at the end)
        assertArrayEquals(new int[] {0, 1, 8, 12, 15}, DefaultProbe.lineOffsets(text, StandardCharsets.UTF_8, 0));
        assertArrayEquals(new int[] {0, 11, 18, 22, 25}, DefaultProbe.lineOffsets(text, StandardCharsets.UTF_8, 10), "a script component: the engine counts 10 characters too far");
    }

    @Test
    void aByteOrderMarkIsNotCountedAndCharactersAreUtf16Units() {
        byte[] text = "\uFEFFé = 1;\n\uD83D\uDE00 = 2;\n".getBytes(StandardCharsets.UTF_8);

        assertArrayEquals(new int[] {0, 5, 13, 15}, DefaultProbe.lineOffsets(text, StandardCharsets.UTF_8, 0)); // the emoji is two units; the last line is empty
    }

    @Test
    void theAnalysisCountsTheProbesAsStatementsOfThePage() throws Exception {
        String name = "pages.Counted$cf";
        byte[] original = page(name, arm(0, 0, 3, Body.EXPRESSION));
        Loader loader = new Loader(original); // what ExecutableLines reads: the page as Lucee compiled it, without our calls
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);
        Class<?> c = loader.define(name, probed);

        assertEquals(java.util.Set.of(offsetOfLine(3)), io.github.xdecock.luceecoverage.ExecutableLinesProbe.offsets(c));
    }

    @Test
    void anArmThatStartsWithANewStillVerifies() throws Exception {
        String name = "pages.New$cf";
        byte[] original = page(name, arm(0, 0, 4, Body.NEW_WITH_BRANCH));
        verify(original);
        Loader loader = new Loader(original);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        byte[] probed = DefaultProbe.rewrite(loader, name.replace('.', '/'), original);

        assertNotNull(probed);
        verify(probed);
        Object page = loader.define(name, probed).getDeclaredConstructor().newInstance(); // the JVM verifies it too, when it is linked
        PageContext pc = new PageContext(null);
        assertEquals("b", real(page, pc, 0, 0).toString());
        assertEquals(1, pc.logged.size());
    }

    @Test
    void aMethodTooLargeWithTheProbesLeavesNoOffsetsForThem() throws Exception {
        String name = "pages.Huge$cf";
        byte[] original = null;
        for (int most = 65535; original == null; most--) {
            padding = most;
            try {
                original = page(name, arm(0, 0, 4, Body.EXPRESSION)); // the largest that fits: there is no room left for a probe
            } catch (org.objectweb.asm.MethodTooLargeException e) {
                // one instruction less
            } finally {
                padding = 0;
            }
        }
        Loader loader = new Loader(original);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);

        assertNull(DefaultProbe.rewrite(loader, name.replace('.', '/'), original));
        Class<?> left = loader.define(name, original);
        assertArrayEquals(new int[0], DefaultProbe.offsetsOf(left));
        assertArrayEquals(new int[] {4}, DefaultProbe.missedLines(left), "the line of the default that is not logged is known");

        // compiled again from a smaller source: nothing is missing any more
        byte[] smaller = page(name, arm(0, 0, 4, Body.EXPRESSION));
        Loader next = new Loader(smaller);
        DefaultProbe.prepare(name, "T.cfm", source(20), 0);
        assertArrayEquals(new int[0], DefaultProbe.missedLines(next.define(name, DefaultProbe.rewrite(next, name.replace('.', '/'), smaller))));
    }

    @Test
    void aPageCompiledWithoutTheAgentBeingToldListsTheDefaultsItCannotLog() throws Exception {
        String name = "pages.Unseen$cf";
        byte[] original = page(name, arm(0, 0, 4, Body.EXPRESSION), arm(1, 0, 7, Body.EXPRESSION));
        Loader loader = new Loader(original);

        assertNull(DefaultProbe.rewrite(loader, name.replace('.', '/'), original)); // no prepare(): the engine read the class from its cache
        assertArrayEquals(new int[] {4, 7}, DefaultProbe.missedLines(loader.define(name, original)));
    }
}
