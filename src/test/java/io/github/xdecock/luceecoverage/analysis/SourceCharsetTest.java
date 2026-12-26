package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** The decoding of a source in a charset other than UTF-8; asking the engine for it is checked on real engines. */
class SourceCharsetTest {

    @Test
    void theCharsetCountsTheCharactersOfTheFile() {
        byte[] bytes = "é\nx".getBytes(StandardCharsets.UTF_8);
        assertEquals("é\nx", SourceText.decode(bytes));
        assertEquals("\u00c3\u00a9\nx", SourceText.decode(bytes, StandardCharsets.ISO_8859_1));
    }

    @Test
    void aByteOrderMarkWinsOverTheCharset() {
        byte[] bytes = "\uFEFFé".getBytes(StandardCharsets.UTF_8);
        assertEquals("é", SourceText.decode(bytes, StandardCharsets.ISO_8859_1));
        assertFalse(EngineCharset.matters(bytes));
    }

    @Test
    void theCharsetMattersOnlyAboveAsciiOrForUtf16() {
        assertFalse(EngineCharset.matters("<cfset a = 1>".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(EngineCharset.matters("é".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(EngineCharset.matters("<cfset a = 1>".getBytes(StandardCharsets.UTF_16LE)));
    }

    @Test
    void withoutAnEngineTheCharsetIsSaidToBeAssumed() {
        byte[] bytes = "é".getBytes(StandardCharsets.UTF_8);
        EngineCharset.Reading reading = EngineCharset.of(null, "/nowhere.cfm", bytes);
        assertEquals(StandardCharsets.UTF_8, reading.charset);
        assertTrue(reading.assumed, "nothing was asked: it must say so");
        assertFalse(EngineCharset.of(null, "/nowhere.cfm", "a".getBytes(StandardCharsets.US_ASCII)).assumed, "ASCII: nothing to ask");
    }
}
