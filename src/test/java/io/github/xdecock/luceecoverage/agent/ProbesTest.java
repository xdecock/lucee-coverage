package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Recorder;

/** The registry of the jumps of the compiled pages: what is counted, and that what belongs to a replaced class or a gone loader is released. */
class ProbesTest {

    private static ClassLoader loader() {
        return new URLClassLoader(new URL[0], null);
    }

    private static int live() throws Exception {
        Field f = Probes.class.getDeclaredField("sites");
        f.setAccessible(true);
        int n = 0;
        for (Object site : (Object[]) f.get(null)) {
            if (site != null) {
                n++;
            }
        }
        return n;
    }

    @BeforeEach
    void start() {
        Recorder.active = true;
    }

    @AfterEach
    void stop() {
        Recorder.active = false;
    }

    private static int register(ClassLoader loader, String name, int jumps) {
        Probes.begin(loader, name);
        int first = -1;
        for (int i = 0; i < jumps; i++) {
            int id = Probes.add(loader, name, "m", 10 + i, 153);
            first = first < 0 ? id : first;
        }
        return first;
    }

    /** A class defined by {@code loader} is not needed: the jumps are found by the name and the loader of the class. */
    @Test
    void countsWhichWayAJumpGoes() throws Exception {
        ClassLoader loader = loader();
        int id = register(loader, "page$cf", 1);
        Probes.reset();
        Probes.i1(0, id, 153); // IFEQ with 0: taken
        Probes.i1(1, id, 153); // not taken
        Probes.i1(1, id, 153);
        Probes.Site site = Probes.siteOf(id);
        assertEquals(1, site.taken.sum());
        assertEquals(2, site.fall.sum());
    }

    @Test
    void aClassThatIsTransformedAgainReleasesItsOldJumps() throws Exception {
        ClassLoader loader = loader();
        int before = live();
        int old = register(loader, "again$cf", 3);
        assertEquals(before + 3, live());
        register(loader, "again$cf", 2);
        assertEquals(before + 2, live());
        // The class that still runs counts into a jump that is gone: nothing happens, and above all no exception reaches the page.
        assertDoesNotThrow(() -> Probes.i1(0, old, 153));
    }

    @Test
    void aFailedTransformationReleasesItsJumps() throws Exception {
        ClassLoader loader = loader();
        int before = live();
        register(loader, "failed$cf", 4);
        Probes.discard(loader, "failed$cf");
        assertEquals(before, live());
    }

    @Test
    void anUnknownIdIsNotCounted() {
        assertDoesNotThrow(() -> Probes.i1(0, 1_000_000, 153));
    }

    @Test
    void theJumpsOfACollectedLoaderAreReleased() throws Exception {
        // the loaders of the other tests are garbage too: let them go first, so that only this test's jumps change the count
        System.gc();
        Thread.sleep(100);
        Probes.reset();
        int before = live();
        ClassLoader loader = loader();
        WeakReference<ClassLoader> ref = new WeakReference<>(loader);
        register(loader, "gone$cf", 5);
        assertEquals(before + 5, live());
        loader = null;
        for (int i = 0; i < 50 && ref.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertTrue(ref.get() == null, "the loader was not collected: the registry holds on to it");
        Probes.reset(); // purges
        assertEquals(before, live());
    }
}
