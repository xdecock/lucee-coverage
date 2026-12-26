package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoverageTest {

    // line 1: "<cfscript>", 2: "a = 1;" (offset 11), 3: "b = 2;" (offset 18), 4: "if (a) {" (offset 25), 5: "  c = 3;" (offset 36)
    private static final String SOURCE = "<cfscript>\na = 1;\nb = 2;\nif (a) {\n  c = 3;\n}\n</cfscript>\n";

    @TempDir
    File dir;

    @BeforeEach
    @AfterEach
    void clean() {
        Coverage.stop();
        Recorder.reset();
    }

    private String source(String name, String text) throws Exception {
        File file = new File(dir, name);
        Files.writeString(file.toPath(), text);
        return file.getPath();
    }

    @Test
    void startClearsWhatWasRecordedAndTurnsRecordingOn() {
        Recorder.record("/p", 1);

        Coverage.start();

        assertTrue(Recorder.active);
        assertEquals(null, Recorder.hitsOf("/p"));
    }

    @Test
    void stopTurnsRecordingOffAndKeepsWhatWasRecorded() {
        Coverage.start();
        Recorder.record("/p", 1);

        Coverage.stop();

        assertFalse(Recorder.active);
        assertEquals(1, Recorder.hitsOf("/p").get(1).sum());
    }

    @Test
    void everyStatementOfThePageIsListedAndTheOnesThatDidNotRunHaveNoHits() throws Exception {
        String path = source("a.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.Listed", 11, 18, 25);
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 11);
        Recorder.record(Recorder.canonical(path), 11);

        Map<Integer, Long> offsets = Coverage.offsetHits(page, path, 0);

        assertEquals(Map.of(11, 2L, 18, 0L, 25, 0L), offsets);
    }

    @Test
    void hitsRecordedByPageClassAreAddedToThoseRecordedByPath() throws Exception {
        String path = source("a.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.Both", 11);
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 11);
        Recorder.record(page, 11);
        Recorder.record(page, 11);

        assertEquals(Map.of(11, 3L), Coverage.offsetHits(page, path, 0));
    }

    @Test
    void theCrcIsTheOneNotedWhenTheFileWasRecordedNotTheDisksAtReportTime() throws Exception {
        String path = source("r.cfm", SOURCE);
        String canonical = Recorder.canonical(path);
        Class<?> page = PageClasses.page("pages.Crc", 11);
        Coverage.start();
        String asRecorded = Coverage.pageHitsOf(java.util.List.of(page), path, 0).getCrc32(); // nothing recorded: the disk's
        Recorder.state().noteSource(canonical);
        source("r.cfm", SOURCE + " ");

        assertEquals(asRecorded, Coverage.pageHitsOf(java.util.List.of(page), path, 0).getCrc32());

        Coverage.start();
        assertFalse(asRecorded.equals(Coverage.pageHitsOf(java.util.List.of(page), path, 0).getCrc32()));
    }

    @Test
    void aHitOfAnotherPageIsNotCounted() throws Exception {
        String path = source("a.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.Mine", 11);
        Class<?> other = PageClasses.page("pages.Theirs", 11);
        Coverage.start();
        Recorder.record(other, 11);

        assertEquals(Map.of(11, 0L), Coverage.offsetHits(page, path, 0));
    }

    @Test
    void lineHitsAddUpTheStatementsOfALine() throws Exception {
        // two statements on line 2
        String path = source("b.cfm", "<cfscript>\na = 1; b = 2;\nc = 3;\n</cfscript>\n");
        Class<?> page = PageClasses.page("pages.Lines", 11, 18, 25);
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 11);
        Recorder.record(Recorder.canonical(path), 18);
        Recorder.record(Recorder.canonical(path), 18);

        assertEquals(Map.of(2, 3L, 3, 0L), Coverage.lineHits(page, path));
    }

    @Test
    void theWhitespaceBetweenTwoTagsIsNotAStatementOfThePage() throws Exception {
        // <cfset a = 1> (0), the newline after it (13), <cfset b = 2> (14), the newline after it (27)
        String path = source("t.cfm", "<cfset a = 1>\n<cfset b = 2>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.Blank", 0, null, 13, "\n", 14, null, 27, "\n");
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 0);
        Recorder.record(Recorder.canonical(path), 13);
        Recorder.record(Recorder.canonical(path), 14);
        Recorder.record(Recorder.canonical(path), 27);

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);

        assertEquals(Map.of(0, 1L, 14, 1L), hits.getOffsets());
        // one hit a line, not two: the newline that follows a tag is not counted with it
        assertEquals(Map.of(1, 1L, 2, 1L), hits.getLines());
    }

    @Test
    void aBlankConstantWrittenBetweenHashesIsAStatementOfThePage() throws Exception {
        // Lucee logs a constant after its #: #" "# at its quote, # " " # at the blank before it, #("")# at the parenthesis; the last text is layout
        String path = source("k.cfm", "<cfif x>#\" \"#\n</cfif><cfif x># ' ' #</cfif>\n<cfif x>#(\"\")#</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.Constant", 0, null, 9, " ", 13, "\n", 30, " ", 53, "", 65, "\n");
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 0);

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);

        assertEquals(Map.of(0, 1L, 9, 0L, 30, 0L, 53, 0L), hits.getOffsets());
    }

    @Test
    void aLineOfHtmlIsCountedOnTheLineOfItsFirstVisibleCharacter() throws Exception {
        // <cfif x> (0), the text after it (8): a newline, <p>a</p>, a newline; </cfif> (the text after it is only a newline: 27)
        String path = source("h.cfm", "<cfif x>\n<p>a</p>\n</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.Html", 0, null, 8, "\n<p>a</p>\n", 27, "\n");
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 0);

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);

        // the skipped HTML is line 2, not covered; before, its 0 was added to the line of the <cfif>
        assertEquals(Map.of(1, 1L, 2, 0L), hits.getLines());
        assertEquals(Map.of(0, 1L, 9, 0L), hits.getOffsets());
    }

    @Test
    void htmlAfterACfmlCommentIsCountedOnItsOwnLine() throws Exception {
        // Lucee merges the text around a comment into one literal: "\n\n<p>a</p>\n" for a source that has the comment between the two newlines
        String path = source("h.cfm", "<cfif x>\n<!--- c <!--- nested\n ---> --->\n<p>a</p>\n</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.AfterComment", 0, null, 8, "\n\n<p>a</p>\n");
        Coverage.start();

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);

        assertEquals(Map.of(1, 0L, 4, 0L), hits.getLines());
        assertEquals(Map.of(0, 0L, 41, 0L), hits.getOffsets());
    }

    @Test
    void htmlThatFollowsACommentOnItsLineIsNotReportedOnTheCommentsOpening() throws Exception {
        String path = source("h.cfm", "<cfif x>\n<!--- c\n --->\t<p>a</p>\n</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.CommentEnd", 0, null, 8, "\n\t<p>a</p>\n");
        Coverage.start();

        assertEquals(Map.of(1, 0L, 3, 0L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
    }

    @Test
    void aTextLoggedOneCharacterLateIsStillCountedOnItsFirstVisibleLine() throws Exception {
        // a literal that runs into a # is logged one late: at 11 for the text that starts at 10 (CRLF line ends)
        String path = source("o.cfm", "<cfoutput>\r\n    Total: #t#\r\n</cfoutput>\r\n");
        Class<?> page = PageClasses.pageWithTexts("pages.Late", 0, null, 11, "\r\n    Total: ", 23, null);
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 0);
        Recorder.record(Recorder.canonical(path), 11);
        Recorder.record(Recorder.canonical(path), 11);

        assertEquals(Map.of(1, 1L, 2, 2L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
    }

    @Test
    void aTextOfAScriptComponentIsFoundAtItsShiftedOffset() throws Exception {
        // a tag island in a script component, on Lucee 6.1: the text "\n<p>a</p>\n" starts at 11 in the file, 10 characters later for the engine
        String path = source("I.cfc", "component {\n<p>a</p>\n}\n");
        Class<?> page = PageClasses.pageWithTexts("pages.ShiftedText", 21, "\n<p>a</p>\n");
        Coverage.start();

        // reported at its first visible character (12), not at the whitespace before it (11)
        assertEquals(Map.of(12, 0L), Coverage.offsetHits(page, path, 10));
    }

    @Test
    void theTextOfALaterTagIslandIsOnItsOwnLine() throws Exception {
        // Lucee 6: two islands with no statement between them are one text, which starts after the last tag of the first one
        String source = "component {\nfunction f() {\n```\n<cfset y = 2>\n```\n// gap ```\n/* ``` */\n\n```\n<p>b</p>\n```\n}\n}\n";
        String path = source("Two.cfc", source);
        int at = source.indexOf("2>") + 2;
        Class<?> page = PageClasses.pageWithTexts("pages.TwoIslands", at, "\n\n<p>b</p>\n");
        Coverage.start();

        assertEquals(Map.of(source.indexOf("<p>"), 0L), Coverage.offsetHits(page, path, 0));
    }

    @Test
    void backticksThatAreTextAreWhereTheTextStarts() throws Exception {
        String source = "<cfset a = 1>\n```\n<p>in markdown</p>\n```\n";
        String path = source("md.cfm", source);
        Class<?> page = PageClasses.pageWithTexts("pages.Backticks", 13, "\n```\n<p>in markdown</p>\n```\n");
        Coverage.start();

        assertEquals(Map.of(14, 0L), Coverage.offsetHits(page, path, 0));
    }

    @Test
    void aScriptComponentIsShiftedBackButATagComponentIsNot() throws Exception {
        // Lucee 6.0 and 6.1 count a script component's offsets from an internal wrapper, 10 characters early
        String script = source("S.cfc", "component {\n  function f() {\n    return 1;\n  }\n}\n");
        String tag = source("T.cfc", "<cfcomponent>\n<cffunction name=\"f\">\n<cfreturn 1>\n</cffunction>\n</cfcomponent>\n");
        Class<?> scriptPage = PageClasses.page("pages.Script", 38);
        Class<?> tagPage = PageClasses.page("pages.Tag", 38);
        Coverage.start();

        assertEquals(Map.of(28, 0L), Coverage.offsetHits(scriptPage, script, 10));
        assertEquals(Map.of(38, 0L), Coverage.offsetHits(tagPage, tag, 10));
    }

    @Test
    void aCfsFileIsShiftedLikeAScriptComponentAndTheWrapperIsNotAStatement() throws Exception {
        String path = source("s.cfs", "a = 1;\nb = 2;\n");
        Coverage.start();

        // Lucee 6.1 counts from 10 characters before the file, where it also logs the wrapper itself
        assertEquals(Map.of(0, 0L, 7, 0L), Coverage.offsetHits(PageClasses.page("pages.Cfs61", 0, 10, 17), path, 10));
        // 6.2 and later count from the file and log the wrapper 10 characters before it
        Class<?> page = PageClasses.page("pages.Cfs71", -10, 0, 7);
        Recorder.record(page, -10);
        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);
        assertEquals(Map.of(0, 0L, 7, 0L), hits.getOffsets());
        assertEquals(Map.of(1, 0L, 2, 0L), hits.getLines());
    }

    @Test
    void theOffsetsOfAFileWithAByteOrderMarkDoNotCountIt() throws Exception {
        String path = source("bom.cfm", "\uFEFF<cfset a = 1>\n<cfset b = 2>\n");
        Class<?> page = PageClasses.page("pages.Bom", 0, 14);
        Coverage.start();

        assertEquals(Map.of(1, 0L, 2, 0L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
        assertEquals(Map.of(0, 0L, 14, 0L), Coverage.offsetHits(page, path, 0));
    }

    @Test
    void htmlIsMovedToItsLineInAFileWithAByteOrderMark() throws Exception {
        String path = source("bomh.cfm", "\uFEFF<cfif x>\n<p>a</p>\n</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.BomHtml", 0, null, 8, "\n<p>a</p>\n");
        Coverage.start();

        assertEquals(Map.of(1, 0L, 2, 0L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
    }

    @Test
    void aCarriageReturnAloneEndsALine() throws Exception {
        // old Mac line ends, then CRLF, which is one line end
        String path = source("cr.cfm", "<cfif x>\r<p>a</p>\r</cfif>\r\n<cfset b = 2>\r");
        Class<?> page = PageClasses.pageWithTexts("pages.Cr", 0, null, 8, "\r<p>a</p>\r", 27, null);
        Coverage.start();

        assertEquals(Map.of(1, 0L, 2, 0L, 4, 0L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
    }

    @Test
    void aUtf16FileWithAByteOrderMarkIsReadAsTheEngineReadsIt() throws Exception {
        for (String charset : new String[] {"UTF-16LE", "UTF-16BE"}) {
            File file = new File(dir, "u16.cfm");
            Files.write(file.toPath(), "\uFEFF<cfset a = 1>\n<cfset b = 2>\n".getBytes(charset));
            Class<?> page = PageClasses.page("pages.Utf16", 0, 14);
            Coverage.start();

            assertEquals(Map.of(1, 0L, 2, 0L), Coverage.pageHitsOf(java.util.List.of(page), file.getPath(), 0).getLines(), charset);
        }
    }

    @Test
    void aTextCompiledInConcatenatedPiecesIsStillText() throws Exception {
        String path = source("long.cfm", "<cfif x>\n<p>a</p>\n</cfif>\n");
        Class<?> page = PageClasses.pageWithTexts("pages.Concat", 0, null, 8, new String[] {"\n<p", ">a", "</p", ">\n"}, 27, new String[] {" ", "\n"});
        Coverage.start();

        assertEquals(Map.of(1, 0L, 2, 0L), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getLines());
    }

    @Test
    void theShiftDoesNotApplyToTemplates() throws Exception {
        String path = source("c.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.Template", 11);
        Coverage.start();

        assertEquals(Map.of(11, 0L), Coverage.offsetHits(page, path, 10));
    }

    @Test
    void pageHitsOfGiveTheOffsetsAndTheLinesFromOneRead() throws Exception {
        String path = source("a.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.PageHits", 11, 36);
        Coverage.start();
        Recorder.record(Recorder.canonical(path), 36);

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(page), path, 0);

        assertEquals(Map.of(11, 0L, 36, 1L), hits.getOffsets());
        assertEquals(Map.of(2, 0L, 5, 1L), hits.getLines());
    }

    @Test
    void theHitsOfEveryClassOfOneFileAreAdded() throws Exception {
        // one folder reached through two mappings: two classes of one source, each with the hits of the code that ran through it
        String path = source("m.cfm", SOURCE);
        Class<?> viaA = PageClasses.page("pages.ViaA", 11, 36);
        Class<?> viaB = PageClasses.page("pages.ViaB", 11, 36);
        Coverage.start();
        Recorder.record(viaA, 11);
        Recorder.record(viaA, 11);
        Recorder.record(viaB, 11);
        Recorder.record(viaB, 36);
        Recorder.record(Recorder.canonical(path), 36); // recorded by path: counted once, not once per class

        assertEquals(Map.of(11, 2L, 36, 1L), Coverage.pageHitsOf(java.util.List.of(viaA), path, 0).getOffsets()); // the path-keyed hit is in every read
        Coverage.PageHits both = Coverage.pageHitsOf(java.util.List.of(viaA, viaB), path, 0);

        assertEquals(Map.of(11, 3L, 36, 2L), both.getOffsets());
        assertEquals(Map.of(2, 3L, 5, 2L), both.getLines());
        assertTrue(both.isInstrumented());
    }

    @Test
    void oneClassGivesWhatPageHitsGives() throws Exception {
        String path = source("o.cfm", SOURCE);
        Class<?> page = PageClasses.page("pages.One", 11, 36);
        Coverage.start();
        Recorder.record(page, 36);

        assertEquals(Coverage.pageHitsOf(java.util.List.of(page), path, 0).getOffsets(), Coverage.pageHitsOf(java.util.List.of(page), path, 0).getOffsets());
    }

    @Test
    void aClassThatLogsNothingDoesNotStopTheOthers() throws Exception {
        String path = source("n.cfm", SOURCE);
        Class<?> logged = PageClasses.page("pages.Logs", 11, 36);
        Class<?> plain = PageClasses.page("pages.LogsNothing");
        Coverage.start();
        Recorder.record(logged, 11);

        Coverage.PageHits hits = Coverage.pageHitsOf(java.util.List.of(plain, logged), path, 0);

        assertEquals(Map.of(11, 1L, 36, 0L), hits.getOffsets());
        assertTrue(hits.isInstrumented());
    }

    @Test
    void classesThatListOtherStatementsAreNotOneSourceAndNothingIsGuessed() throws Exception {
        String path = source("d.cfm", SOURCE);
        Class<?> first = PageClasses.page("pages.First", 11, 36);
        Class<?> edited = PageClasses.page("pages.Edited", 11, 18, 36);
        Coverage.start();
        Recorder.record(first, 11);

        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> Coverage.pageHitsOf(java.util.List.of(first, edited), path, 0));

        assertTrue(e.getMessage().contains("do not list the same statements"), e.getMessage());
    }

    @Test
    void aPageWithExecutionLogCallsIsInstrumentedAndOneWithoutIsNot() throws Exception {
        String path = source("i.cfm", SOURCE);
        Coverage.start();

        // compiled while the log was on: it calls exeLogStart (even for a statement that never ran)
        assertTrue(Coverage.pageHitsOf(java.util.List.of(PageClasses.page("pages.Logged", 11, 36)), path, 0).isInstrumented());
        // compiled before the agent, or taken from Lucee's class cache: no call, so no executable line, and not "0 of 0"
        Coverage.PageHits plain = Coverage.pageHitsOf(java.util.List.of(PageClasses.page("pages.Plain")), path, 0);
        assertFalse(plain.isInstrumented());
        assertEquals(Map.of(), plain.getLines());
    }

    @Test
    void eachStartIsANewCapture() {
        long before = Coverage.captureId();
        Coverage.start();
        long first = Coverage.captureId();
        Coverage.stop();
        long afterStop = Coverage.captureId();
        Coverage.start();

        org.junit.jupiter.api.Assertions.assertNotEquals(before, first);
        assertEquals(first, afterStop);
        org.junit.jupiter.api.Assertions.assertNotEquals(first, Coverage.captureId());
    }

    @Test
    void aMissingSourceFileIsAnError() {
        Class<?> page = PageClasses.page("pages.Missing", 1);

        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> Coverage.lineHits(page, new File(dir, "none.cfm").getPath()));
    }

    @Test
    void aScriptComponentThatMentionsATagComponentIsStillAScriptComponent() throws Exception {
        String mentions = source("M.cfc", "/** Turns <cfcomponent> files into script. */\ncomponent {\n  // was <cfcomponent> once\n  function f() { return \"<cfcomponent>\"; }\n}\n");
        Class<?> page = PageClasses.page("pages.Mentions", 60);

        assertEquals(Map.of(50, 0L), Coverage.offsetHits(page, mentions, 10));
    }

    @Test
    void commentsAndWhitespaceBeforeTheFirstTagDoNotMakeATagComponentAScriptOne() throws Exception {
        String tag = source("C.cfc", "\uFEFF\n  <!--- a <!--- nested ---> comment --->\n<cfsetting enablecfoutputonly=\"true\">\n<cfcomponent>\n</cfcomponent>\n");
        Class<?> page = PageClasses.page("pages.TagWithComments", 60);

        assertEquals(Map.of(60, 0L), Coverage.offsetHits(page, tag, 10));
    }

    @Test
    void anUnclosedCommentLeavesNothingToLookAt() {
        assertTrue(Coverage.isScriptComponent("A.cfc", "/* never closed <cfcomponent>"));
        assertTrue(Coverage.isScriptComponent("A.cfc", "// only a comment"));
        assertTrue(Coverage.isScriptComponent("A.cfc", "<!--- never closed <cfcomponent>"));
        assertTrue(Coverage.isScriptComponent("A.cfc", ""));
        // a line comment ends at any kind of line end, so a tag component after it is still seen
        assertFalse(Coverage.isScriptComponent("A.cfc", "// note\r<cfcomponent>"));
        assertFalse(Coverage.isScriptComponent("A.cfc", "// note\r\n<cfcomponent>"));
        assertFalse(Coverage.isScriptComponent("A.cfc", "// note\n<cfcomponent>"));
        assertFalse(Coverage.isScriptComponent("A.cfm", "component {}"));
        assertFalse(Coverage.isScriptComponent("A.cfc", "<cfinterface>"));
    }
}
