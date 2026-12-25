package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.xdecock.luceecoverage.Recorder;

class HookFilterTest {

    private static Hook.Filter parse(String args) {
        return Hook.Filter.parse(args);
    }

    private static boolean accepts(Hook.Filter filter, String path) {
        return filter.accepts(path);
    }

    @Test
    void noOptionsMeansEveryPage() {
        assertTrue(parse(null).isEmpty());
        assertTrue(parse("").isEmpty());
        assertTrue(accepts(parse(null), "/anywhere/a.cfm"));
    }

    @Test
    void onlyThePagesUnderAnIncludedFolderAreAccepted() {
        Hook.Filter filter = parse("include=/app/src;/app/lib");

        assertTrue(accepts(filter, "/app/src/a.cfc"));
        assertTrue(accepts(filter, "/app/src/deep/er/b.cfm"));
        assertTrue(accepts(filter, "/app/lib/c.cfc"));
        assertFalse(accepts(filter, "/app/vendor/d.cfc"));
        assertFalse(accepts(filter, "/other/a.cfc"));
    }

    @Test
    void aFolderIsNotAPrefixOfItsNeighbours() {
        Hook.Filter filter = parse("include=/app/src");

        assertFalse(accepts(filter, "/app/src2/a.cfc"));
        assertFalse(accepts(filter, "/app/srcs"));
        assertTrue(accepts(filter, "/app/src"));
    }

    @Test
    void anExcludedFolderIsLeftOutOfTheIncludedOnes() {
        Hook.Filter filter = parse("include=/app/src,exclude=/app/src/vendor");

        assertTrue(accepts(filter, "/app/src/a.cfc"));
        assertFalse(accepts(filter, "/app/src/vendor/lib.cfc"));
        assertFalse(accepts(filter, "/app/src/vendor"));
    }

    @Test
    void withoutIncludeEverythingButTheExcludedFoldersIsAccepted() {
        Hook.Filter filter = parse("exclude=/app/vendor");

        assertFalse(filter.isEmpty());
        assertTrue(accepts(filter, "/app/a.cfc"));
        assertFalse(accepts(filter, "/app/vendor/x.cfc"));
    }

    @Test
    void aTrailingSlashAndWindowsSeparatorsAreUnderstood() {
        Hook.Filter filter = parse("include=/app/src/");

        assertTrue(accepts(filter, "/app/src/a.cfc"));
        assertTrue(accepts(filter, "\\app\\src\\a.cfc"));
    }

    @Test
    void blankFoldersAreSkippedAndSpacesTrimmed() {
        Hook.Filter filter = parse(" include = /app/src ; ; /app/lib ");

        assertTrue(accepts(filter, "/app/src/a.cfc"));
        assertTrue(accepts(filter, "/app/lib/a.cfc"));
        assertFalse(accepts(filter, "/app/other/a.cfc"));
    }

    @Test
    void foldersAreComparedAfterResolvingSymbolicLinks(@TempDir File dir) throws Exception {
        File real = new File(dir, "real");
        real.mkdir();
        File link = new File(dir, "link");
        Files.createSymbolicLink(link.toPath(), real.toPath());

        Hook.Filter filter = parse("include=" + link.getPath());

        assertTrue(accepts(filter, real.getCanonicalPath() + "/a.cfc"));
    }

    @Test
    void anOptionItDoesNotKnowIsReportedAndIgnored() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream before = System.err;
        System.setErr(new PrintStream(err));
        Hook.Filter filter;
        try {
            filter = parse("includes=/app/src,/app/lib,,include=/app/ok");
        } finally {
            System.setErr(before);
        }

        String message = err.toString();
        assertTrue(message.contains("unknown option 'includes'"), message);
        assertTrue(message.contains("without '='"), message);
        // the valid option still applies, the ignored ones add no folder, and a blank option says nothing
        assertTrue(accepts(filter, "/app/ok/a.cfc"));
        assertFalse(accepts(filter, "/app/src/a.cfc"));
        assertEquals(2, message.trim().split("\n").length, message);
    }

    @Test
    void theDefaultsOptionIsKnownAndItsValueIsChecked() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream before = System.err;
        System.setErr(new PrintStream(err));
        try {
            parse("defaults=all,defaults=expressions,defaults=off, defaults = All ");
            assertEquals("", err.toString());
            parse("defaults=everything");
        } finally {
            System.setErr(before);
        }
        String message = err.toString();
        assertTrue(message.contains("unknown value 'everything' of defaults"), message);
        assertFalse(message.contains("unknown option"), message);
    }

    @Test
    void canonicalPathsAreWhatTheRecorderUses() {
        assertEquals(Recorder.canonical("/tmp/../tmp"), Recorder.canonical("/tmp"));
    }

    /** A NUL is a path the file system cannot resolve: nothing is compared, read or instrumented as written. */
    @Test
    void aPathThatCannotBeResolvedIsRefused() {
        assertThrows(UncheckedIOException.class, () -> Recorder.canonical("/app/src/\0/../a.cfc"));
        assertFalse(parse("include=/app/src").acceptsPath("/app/src/\0/a.cfc"));
        Hook.Filter filter = parse("include=/app/src,exclude=/app/\0");
        assertFalse(filter.isEmpty());
        assertFalse(accepts(filter, "/app/src/a.cfc"));
    }
}
