package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The engine-facing side of fileHits() and recompile(): the lookup of page sources (against stand-ins of the engine's classes), the shape, the errors, and what a recompile makes the recorder forget. */
class PageFilesTest {

    // Stand-ins for the engine's classes: only the public methods PageFiles calls.
    public static class FakePhysical {
        private final String path;

        FakePhysical(String path) {
            this.path = path;
        }

        public String getAbsolutePath() {
            return path;
        }
    }

    public static class FakeSource {
        final String virtualPath;
        boolean flushed;

        FakeSource(String virtualPath) {
            this.virtualPath = virtualPath;
        }

        public boolean isLoad() {
            return false;
        }

        public void flush() {
            flushed = true;
        }
    }

    public static class FakeMapping {
        private final String virtual;
        private final String dir;
        final List<FakeSource> asked = new ArrayList<>();

        FakeMapping(String virtual, String dir) {
            this.virtual = virtual;
            this.dir = dir;
        }

        public boolean hasPhysical() {
            return dir != null;
        }

        public FakePhysical getPhysical() {
            return new FakePhysical(dir);
        }

        public String getVirtual() {
            return virtual;
        }

        public FakeSource getPageSource(String path) {
            FakeSource source = new FakeSource(virtual + path);
            asked.add(source);
            return source;
        }
    }

    public static class FakeApplication {
        private final FakeMapping[] mappings;

        FakeApplication(FakeMapping... mappings) {
            this.mappings = mappings;
        }

        public FakeMapping[] getMappings() {
            return mappings;
        }
    }

    public static class FakeConfig {
        private final FakeMapping[] mappings;

        FakeConfig(FakeMapping... mappings) {
            this.mappings = mappings;
        }

        public FakeMapping[] getMappings() {
            return mappings;
        }
    }

    public static class FakePageContext {
        private final FakeApplication application;
        private final FakeConfig config;

        FakePageContext(FakeApplication application, FakeConfig config) {
            this.application = application;
            this.config = config;
        }

        public FakeApplication getApplicationContext() {
            return application;
        }

        public FakeConfig getConfig() {
            return config;
        }
    }

    @Test
    void findsOnePageSourcePerMappingThatReachesTheFile(@TempDir Path dir) throws Exception {
        Path src = Files.createDirectories(dir.resolve("src"));
        Path other = Files.createDirectories(dir.resolve("other"));
        Path file = Files.createFile(src.resolve("A.cfc"));
        FakeMapping viaA = new FakeMapping("/viaA", src.toString());
        FakeMapping viaB = new FakeMapping("/viaB", src + "/../src"); // a folder spelled another way is the same folder
        FakeMapping elsewhere = new FakeMapping("/other", other.toString());
        FakeMapping archive = new FakeMapping("/jar", null);
        FakeMapping webroot = new FakeMapping("/", dir.toString());
        FakePageContext pc = new FakePageContext(new FakeApplication(viaA, viaB, archive), new FakeConfig(elsewhere, webroot, viaA));

        List<Object> sources = PageFiles.pageSources(pc, file.toRealPath().toString());

        List<String> virtuals = new ArrayList<>();
        for (Object s : sources) {
            virtuals.add(((FakeSource) s).virtualPath);
        }
        assertEquals(Arrays.asList("/viaA/A.cfc", "/viaB/A.cfc", "//src/A.cfc"), virtuals);
        assertTrue(elsewhere.asked.isEmpty(), "a mapping whose folder does not contain the file is not asked");
        assertTrue(archive.asked.isEmpty());
    }

    @Test
    void aFileUnderNoMappingHasNoPageSource(@TempDir Path dir) throws Exception {
        FakePageContext pc = new FakePageContext(new FakeApplication(new FakeMapping("/a", dir.resolve("a").toString())), new FakeConfig());

        assertTrue(PageFiles.pageSources(pc, dir.resolve("b/C.cfc").toString()).isEmpty());
    }

    private static String refusal(FakePageContext pc, Path file) {
        PageFiles.PageError error = assertThrows(PageFiles.PageError.class, () -> PageFiles.checkSource(pc, file.toString(), Recorder.canonical(file.toString()), false));
        return error.getMessage();
    }

    @Test
    void aPathMustBeARegularCfmlFileUnderAMapping(@TempDir Path dir) throws Exception {
        Path web = Files.createDirectories(dir.resolve("web"));
        Path outside = Files.createDirectories(dir.resolve("outside"));
        FakePageContext pc = new FakePageContext(new FakeApplication(new FakeMapping("/", web.toString())), new FakeConfig());
        Path page = Files.write(web.resolve("A.cfc"), "component {}".getBytes());
        Path secret = Files.write(outside.resolve("secret.cfm"), "secret".getBytes());

        PageFiles.checkSource(pc, "asked", Recorder.canonical(page.toString()), false); // the normal case
        PageFiles.checkSource(pc, "asked", Recorder.canonical(web + "/./sub/../A.cfc"), false); // spelled another way
        PageFiles.checkSource(pc, "asked", Recorder.canonical(web.resolve("Gone.cfm").toString()), false); // a file that is not there (recompile of a deleted page)

        Path text = Files.write(web.resolve("notes.txt"), "secret".getBytes());
        assertTrue(refusal(pc, text).contains("not a CFML file"), "a .txt file under a mapping");
        assertTrue(refusal(pc, Files.write(web.resolve("noext"), "x".getBytes())).contains("not a CFML file"));
        assertTrue(refusal(pc, secret).contains("not under a mapping"), "a CFML file outside every mapping");
        Path folder = Files.createDirectories(web.resolve("folder.cfm"));
        assertTrue(refusal(pc, folder).contains("not a regular file"), "a directory");
        assertTrue(refusal(pc, outside.resolve("Missing.cfm")).contains("not under a mapping"), "a missing file outside the mappings");
        assertFalse(refusal(pc, text).contains("secret"), "the message does not carry the content");
    }

    @Test
    void aSymlinkInAMappingThatLeadsOutOfItIsRefused(@TempDir Path dir) throws Exception {
        Path web = Files.createDirectories(dir.resolve("web"));
        Path outside = Files.write(Files.createDirectories(dir.resolve("outside")).resolve("secret.cfm"), "secret".getBytes());
        Path link;
        try {
            link = Files.createSymbolicLink(web.resolve("link.cfm"), outside);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            return; // no symbolic links here
        }
        FakePageContext pc = new FakePageContext(new FakeApplication(new FakeMapping("/", web.toString())), new FakeConfig());

        assertTrue(refusal(pc, link).contains("not under a mapping"));
    }

    @Test
    void theExtensionsAreTheEnginesWhenItHasThemAndAFixedListOtherwise() {
        assertEquals(Arrays.asList("cfm", "cfml", "cfc", "cfs"), Arrays.asList(PageFiles.cfmlExtensions(null)));
        assertEquals(Arrays.asList("cfm", "cfml", "cfc", "cfs"), Arrays.asList(PageFiles.cfmlExtensions(new Object())));
    }

    @Test
    void methodsAreFoundByNameAndByTheArgumentsTheyTake() throws Exception {
        class Loader {
            public String loadPage(Integer config, boolean force) {
                return "config";
            }

            public String loadPage(String pc, boolean force) {
                return "pc" + force;
            }
        }
        Object loader = new Loader() {
        };
        // an anonymous subclass of a local class: its methods are on the superclass
        assertEquals("pcfalse", PageFiles.call(loader, "loadPage", "context", Boolean.FALSE));
        assertEquals("config", PageFiles.call(loader, "loadPage", Integer.valueOf(1), Boolean.TRUE));
        assertNull(PageFiles.method(loader, "loadPage", "context"), "the number of arguments counts");
        assertNull(PageFiles.method(loader, "missing", "x"));
    }

    @Test
    void outsideALuceeRequestTheCallsSayWhy() {
        assertNull(PageFiles.pageContext());
        PageFiles.PageError read = assertThrows(PageFiles.PageError.class, () -> Coverage.fileHits("/app/A.cfc"));
        assertTrue(read.getMessage().contains("/app/A.cfc") && read.getMessage().contains("Lucee request"), read.getMessage());
        PageFiles.PageError write = assertThrows(PageFiles.PageError.class, () -> Coverage.recompile("/app/A.cfc"));
        assertTrue(write.getMessage().contains("/app/A.cfc"), write.getMessage());
        assertThrows(PageFiles.PageError.class, () -> Coverage.recompile(Collections.singletonList("/app/A.cfc")));
        assertTrue(Coverage.supportsFileHits());
        assertFalse(Coverage.supportsRecompile(), "no request, no page source to ask");
        assertEquals(0, PageFiles.scriptShift(), "an engine whose version is not known is taken as a recent one");
    }

    @Test
    void theErrorOfALookupKeepsItsCauseAndNamesThePath() {
        Throwable cause = new IllegalStateException("boom");
        RuntimeException error = PageFiles.error(null, "The page of /app/A.cfc cannot be loaded", cause);

        assertTrue(error instanceof PageFiles.PageError);
        assertSame(cause, error.getCause());
        assertTrue(PageFiles.isOurs(error));
        assertFalse(PageFiles.isOurs(new IllegalStateException()));
    }

    @Test
    void theAnswerHasOffsetsCrc32AndInstrumentedInSourceOrder() {
        TreeMap<Integer, Long> offsets = new TreeMap<>();
        offsets.put(120, 0L);
        offsets.put(7, 3L);
        offsets.put(44, 1L);
        TreeMap<Integer, Long> lines = new TreeMap<>();
        lines.put(10, 1L);
        lines.put(2, 3L);
        Coverage.PageHits hits = new Coverage.PageHits(offsets, lines, "0000abcd", true, java.util.Collections.emptyList());

        Map<String, Object> shaped = PageFiles.shape(hits);

        assertEquals(Arrays.asList("offsets", "lines", "crc32", "instrumented"), new ArrayList<>(shaped.keySet()));
        @SuppressWarnings("unchecked")
        Map<String, Object> shapedLines = (Map<String, Object>) shaped.get("lines");
        assertEquals(Arrays.asList("2", "10"), new ArrayList<>(shapedLines.keySet()));
        assertEquals(3L, shapedLines.get("2"));
        @SuppressWarnings("unchecked")
        Map<String, Object> shapedOffsets = (Map<String, Object>) shaped.get("offsets");
        assertEquals(Arrays.asList("7", "44", "120"), new ArrayList<>(shapedOffsets.keySet()));
        assertEquals(3L, shapedOffsets.get("7"));
        assertEquals(0L, shapedOffsets.get("120"));
        assertEquals("0000abcd", shaped.get("crc32"));
        assertEquals(Boolean.TRUE, shaped.get("instrumented"));
    }

    @Test
    void theDefaultsThatAreNotLoggedAreSaidOnlyWhenThereAreSome() {
        Map<String, Object> shaped = PageFiles.shape(new Coverage.PageHits(new TreeMap<>(), new TreeMap<>(), "701c2645", true, Arrays.asList(4, 7)));

        assertEquals(Arrays.asList(4, 7), shaped.get("defaultsNotLogged"));
    }

    @Test
    void aFileWithNothingToLogIsNotInstrumentedWithNoOffsets() {
        Map<String, Object> shaped = PageFiles.shape(new Coverage.PageHits(new TreeMap<>(), new TreeMap<>(), "701c2645", false, java.util.Collections.emptyList()));

        assertEquals(Boolean.FALSE, shaped.get("instrumented"));
        assertTrue(((Map<?, ?>) shaped.get("offsets")).isEmpty());
    }

    @Test
    void forgetDropsTheHitsOfAFileAndOfItsOldClassesOnly() {
        Recorder.State state = new Recorder.State();
        Class<?> oldPage = PageClasses.page("PageFilesTest$Old", 3, 9);
        Class<?> otherPage = PageClasses.page("PageFilesTest$Other", 3);
        state.counter("/app/A.cfc", 3).add(5);
        state.counter("/app/A.cfc", 9).add(1);
        state.counter("/app/B.cfc", 3).add(2);
        state.counter(oldPage, 3).add(4);
        state.counter(otherPage, 3).add(6);
        Object template = new Object();
        state.cache(template, "1", 3, state.counter("/app/A.cfc", 3));
        assertEquals(5, state.entries());

        state.forget("/app/A.cfc", Collections.<Class<?>>singletonList(oldPage));

        assertNull(state.hits.get("/app/A.cfc"));
        assertNull(state.hitsByPage.get(oldPage));
        assertEquals(2L, state.hits.get("/app/B.cfc").get(3).sum());
        assertEquals(6L, state.hitsByPage.get(otherPage).get(3).sum());
        assertEquals(2, state.entries(), "the budget gets the counters back");
        assertNull(state.site(template, "1", 3), "a remembered counter that was dropped is not reused: the next hit finds its place again");
    }

    @Test
    void whatIsRecordedAfterForgetStartsFromZeroAndIsKept() {
        Recorder.State state = new Recorder.State();
        state.counter("/app/A.cfc", 3).add(5);
        state.forget("/app/A.cfc", Collections.<Class<?>>emptyList());

        LongAdder again = state.counter("/app/A.cfc", 3);
        again.increment();

        assertEquals(1L, state.hits.get("/app/A.cfc").get(3).sum());
        assertNotNull(state.counter("/app/A.cfc", 3));
    }

    @Test
    void outsideTheMappingsTheAnswerDoesNotTellWhetherThereIsSomething(@TempDir Path dir) throws Exception {
        Path web = Files.createDirectories(dir.resolve("web"));
        Path outside = Files.createDirectories(dir.resolve("outside"));
        FakePageContext pc = new FakePageContext(new FakeApplication(new FakeMapping("/", web.toString())), new FakeConfig());
        Path file = Files.write(outside.resolve("there.cfm"), "x".getBytes());
        Path folder = Files.createDirectories(outside.resolve("folder.cfm"));
        Path plain = Files.write(outside.resolve("there.txt"), "x".getBytes());
        Path link = Files.createSymbolicLink(web.resolve("link.cfm"), file);
        for (Path asked : new Path[] {file, folder, plain, link, outside.resolve("missing.cfm"), outside.resolve("missing.txt")}) {
            PageFiles.PageError error = assertThrows(PageFiles.PageError.class,
                () -> PageFiles.checkSource(pc, asked.toString(), Recorder.canonical(asked.toString()), true), asked.toString());
            assertEquals("The file " + asked + " is not under a mapping of this request (the application's or the server's): Lucee cannot load it as a page",
                error.getMessage());
        }
    }
}
