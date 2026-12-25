package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Lucee has several classes for one file when it compiles it again, or twice at once, and the one that runs need not be the one the engine
 * holds for the page source. Those statements are the file's, not those of a closure of another file.
 */
class PageCompiledAgainTest {

    private static final String PATH = "/app/user.cfm";
    private static final String NAME = "irtest.user_cfm$cf";

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    /** Like Lucee's PhysicalClassLoader: one a compilation, all of a mapping on the same class directory. */
    public static final class Loader extends ClassLoader {
        private final String directory;

        Loader(String directory) {
            super(PageCompiledAgainTest.class.getClassLoader());
            this.directory = directory;
        }

        public String getDirectory() {
            return directory;
        }

        /** A page whose static run(log, source) reports one statement, so that it is the page on the stack. */
        Class<?> page() {
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, NAME.replace('.', '/'), null, "lucee/runtime/Page", null);
            String log = StatementLog.class.getName().replace('.', '/');
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(L" + log + ";Ljava/lang/Object;)V", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitInsn(Opcodes.ICONST_5);
            mv.visitLdcInsn("a");
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, log, "hit", "(Ljava/lang/Object;ILjava/lang/String;)V", false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            cw.visitEnd();
            byte[] bytes = cw.toByteArray();
            return defineClass(NAME, bytes, 0, bytes.length);
        }
    }

    private static long byPath(Class<?> running, Class<?> held) throws Exception {
        StatementLogTest.Source source = new StatementLogTest.Source(PATH);
        StatementLogTest.Log log = new StatementLogTest.Log(source) {
            @Override
            protected Class<?> loadedClass(Object s) {
                return held;
            }
        };
        running.getMethod("run", StatementLog.class, Object.class).invoke(null, log, source);
        return Recorder.state().counter(PATH, 5).sum();
    }

    @Test
    void anotherCompilationOfTheFileIsRecordedByPath() throws Exception {
        assertEquals(1, byPath(new Loader("/classes/app").page(), new Loader("/classes/app").page()));
    }

    @Test
    void theSameRelativeNameInAnotherMappingIsAnotherFile() throws Exception {
        Class<?> running = new Loader("/classes/lib").page();
        assertEquals(0, byPath(running, new Loader("/classes/app").page()));
        assertEquals(1, Recorder.state().counter(running, 5).sum());
    }
}
