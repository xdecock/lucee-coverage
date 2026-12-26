package io.github.xdecock.luceecoverage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class EngineCharsetTest {

    /** Two web contexts of one JVM may read the same file with their own template charset. */
    @Test
    void anAnswerIsNotSharedBetweenTemplateCharsets() {
        byte[] bytes = {'a', (byte) 0xE9};
        Charset latin = StandardCharsets.ISO_8859_1;
        Charset cp1252 = Charset.forName("windows-1252");

        assertEquals(latin, EngineCharset.from("/shared/two-contexts.cfm", bytes, latin, () -> latin).charset);
        assertEquals(cp1252, EngineCharset.from("/shared/two-contexts.cfm", bytes, cp1252, () -> cp1252).charset);
        assertEquals(latin, EngineCharset.from("/shared/two-contexts.cfm", bytes, latin, () -> cp1252).charset, "remembered for its own");
    }
}
