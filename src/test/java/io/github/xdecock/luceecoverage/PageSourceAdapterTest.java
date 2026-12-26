package io.github.xdecock.luceecoverage;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for version-agnostic PageSourceAdapter.
 */
class PageSourceAdapterTest {

    @Test
    void testAdapterCreation() {
        // Should not throw - the adapter should auto-detect the current version
        PageSourceAdapter adapter = PageSourceAdapter.create();
        assertNotNull(adapter);
        
        // Should be one of our known implementations
        assertTrue(
            adapter instanceof Lucee5PageSourceAdapter ||
            adapter instanceof Lucee6PageSourceAdapter ||
            adapter instanceof Lucee8PageSourceAdapter,
            "Adapter should be one of the known implementations, got: " + adapter.getClass().getName()
        );
    }

    @Test
    void testAdapterTypeMatchesVersion() {
        PageSourceAdapter adapter = PageSourceAdapter.create();
        
        // Try to determine which Lucee version we're on
        try {
            Class.forName("lucee.runtime.source.PageSource");
            // Lucee 8.0+
            assertTrue(adapter instanceof Lucee8PageSourceAdapter,
                "Should use Lucee8PageSourceAdapter when lucee.runtime.source.PageSource exists");
        } catch (ClassNotFoundException e) {
            // Try older version
            try {
                Class.forName("lucee.runtime.PageSource");
                assertTrue(
                    adapter instanceof Lucee6PageSourceAdapter || adapter instanceof Lucee5PageSourceAdapter,
                    "Should use Lucee6PageSourceAdapter or Lucee5PageSourceAdapter when lucee.runtime.PageSource exists"
                );
            } catch (ClassNotFoundException e2) {
                fail("No PageSource class found in any supported Lucee version");
            }
        }
    }
}
