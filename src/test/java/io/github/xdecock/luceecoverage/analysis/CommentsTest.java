package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CommentsTest {

    @Test
    void readingBackSkipsBlanksAndBothKindsOfComment() {
        String t = "a ( // line\n  /* block\n */ \n b";
        assertEquals(3, Comments.skipBack(t, t.lastIndexOf('b')), "after the (");
        assertEquals(1, Comments.skipBack("a   ", 4));
        assertEquals(0, Comments.skipBack("  ", 2));
    }

    @Test
    void aSlashSlashInAStringOrAnUnopenedCloserIsNotACommentOnTheWayBack() {
        assertEquals(10, Comments.skipBack("x = \"a//b\" \n", 12));
        assertEquals(8, Comments.skipBack("x \n a */ ", 9), "a closer with no opener stops the reading");
    }

    @Test
    void readingOnSkipsBlanksAndBothKindsOfComment() {
        String t = "a  // line\n /* block */ )";
        assertEquals(t.indexOf(')'), Comments.skipForward(t, 1));
        assertEquals(3, Comments.skipForward("a  b", 1));
        assertEquals(2, Comments.skipForward("a /*", 1), "an open comment is not skipped");
        assertEquals(6, Comments.skipForward("a // c", 1), "a comment at the end of the text");
    }
}
