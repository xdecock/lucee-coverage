package io.github.xdecock.luceecoverage;

import java.io.File;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;

/**
 * What an execution log does with a statement event, written once: the agent's log (a generated class, or a Proxy as the fallback) and the
 * bundle's {@link LineRecorder} both call {@link #hit}, so the two cannot drift. Nothing here refers to Lucee: what depends on the engine's
 * classes (the page class of a page source, its path, the page that is calling) is asked of the subclass.
 *
 * <h2>The cache</h2>
 * A log (one per page context, so one thread at a time) remembers the counters of its last statements in a small direct-mapped table,
 * so that the common event is: one read of the capture, one of its epoch, an index, three identity comparisons and an increment. Before
 * the cache every event asked two maps, keyed by the page source, whose {@code hashCode} builds two strings (the class name) and hashes them.
 *
 * <p>The key is (page source, statement id, offset), compared by <b>identity</b> for the source and the id: Lucee passes the id as a constant
 * of the compiled page (the same String object for every call of that statement) and the page context hands out the same page source object
 * while a page runs. Identity is safe because it can only say "not the same" too often, never "the same" wrongly: an object that is identical
 * is equal, so a hit is always a statement the maps would have found, with the counter the maps hold. A source or id that equals another
 * without being the same object just misses and is looked up as before. A collision (two live statements on one slot, which the offset
 * hash spreads) replaces the older entry: that statement is looked up again at its next event, and the cost is the one the cache removes.
 *
 * <p>What is remembered is a counter of the capture (or of the request's part), and only a real one: never the counter of what has no room, so the
 * budget can change under the cache without it going stale (a statement that was dropped is looked up again, as before, and may get a counter).
 * The table is dropped when what it holds could be stale:
 * <ul>
 * <li>the capture is another one (a reset, {@code start()}) or the log writes to another request's part (a request began or ended, or the log was released):
 * the table remembers which one it is for, by identity;</li>
 * <li>{@link Recorder.State#forget} ran (a recompiled file): the capture's epoch changed;</li>
 * <li>the part ended, possibly from another thread (a timeout): its epoch changed.</li>
 * </ul>
 * The epoch is read before any counter is looked up, and {@code forget} bumps it after the counters are gone, so that a counter looked up in
 * the window of a forget is stored under the old number and dropped at the next event. A hit already past its check when a forget
 * completes adds to a counter that was dropped: it is lost, as it was before the cache (documented for {@code recompile}).
 *
 * <p>No synchronisation: the table is touched by the thread running the page context, like the part ({@code part}) always was.
 */
public abstract class StatementLog implements Requests.Holder {

    /** Slots of the table: a power of two; about 2 KB a log, allocated when the log first remembers a counter. */
    static final int SLOTS = 128;
    private static final int SHIFT = 32 - Integer.numberOfTrailingZeros(SLOTS);

    private static final StackWalker PAGE_WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** The counters of this log's request (per-request coverage), or null: the log records globally. Only the thread running the page context touches it. */
    private volatile Requests.Part part; // volatile: end() replaces it from another thread (the cap on open requests)
    private int attachTried; // the Requests.autoGeneration() of the last attempt, 0 = none
    private volatile boolean released;

    /** The capture (a {@link Recorder.State}) or the {@link Requests.Part} the table is for, and the epoch it was read under. */
    private Object boundTo;
    private int boundEpoch;
    private Object[] sources;
    private String[] ids;
    private int[] positions;
    /** a {@code LongAdder} (global) or a {@code Requests.Cell} (request), as {@link #boundTo} says */
    private Object[] counters;

    // ---- what depends on the engine ----------------------------------------------------------------------------------------------

    /** The page context this log is for (its parent is asked for, to attach a thread's log to the request of the page that started it). */
    protected abstract Object pageContext();

    /** Lucee's {@code Page} class: what the compiled pages extend. */
    protected abstract Class<?> pageBase();

    /**
     * The compiled class of the page behind the source, or null when it cannot be loaded (the lookup is then retried a few times, see
     * {@link #lookupsGivenUp}); it is asked once per page source.
     */
    protected abstract Class<?> loadedClass(Object source);

    /** True when {@link #loadedClass} failed often enough: the statements of that source are recorded by path and remembered. */
    protected abstract boolean lookupsGivenUp(Object source);

    /** The canonical path of the file behind the source. */
    protected abstract String pathOf(Object source) throws Exception;

    /** The page source of the code that is running: a function's own file, whatever template it was called from (null: not told). */
    protected abstract Object runningSource() throws Exception;

    /** The path of the source under its mapping, as the compiler may have written it into the page class (null: not told). */
    protected abstract String virtualPathOf(Object source) throws Exception;

    // ---- Holder --------------------------------------------------------------------------------------------------------------------

    /** {@link Requests.Origin#here()}, set by the subclass on the thread that makes the page context. */
    protected Requests.Origin origin = Requests.Origin.UNKNOWN;

    @Override
    public final Requests.Origin origin() {
        return origin;
    }

    @Override
    public final boolean isTask() {
        return Requests.parentOf(pageContext()) != null;
    }

    @Override
    public final Requests.Part requestPart() {
        return part;
    }

    @Override
    public final void requestPart(Requests.Part p) {
        part = p;
    }

    @Override
    public final Requests.Holder parentHolder() {
        return Requests.holderOf(Requests.parentOf(pageContext()));
    }

    @Override
    public final boolean isReleased() {
        return released;
    }

    @Override
    public final void markReleased() {
        released = true;
    }

    /** What a log does when Lucee releases it: the request's counters end, and what the log remembered is let go. */
    public final void released() {
        try {
            Requests.released(this);
        } finally {
            boundTo = null;
            sources = null;
            ids = null;
            positions = null;
            counters = null;
        }
    }

    // ---- the event ------------------------------------------------------------------------------------------------------------------

    /**
     * One statement ran in {@code source}, the current template of the page context. Never throws: losing a hit is better than failing the
     * request being measured.
     */
    public final void hit(Object source, int position, String id) {
        try {
            record(source, position, id);
        } catch (Throwable t) {
            // see above
        }
    }

    private void record(Object source, int position, String id) throws Exception {
        if (source == null) {
            return;
        }
        Requests.Part request = part;
        // Not recording: only a scratch part (a probe of ours, see Requests#scratch) takes an event then, never the capture
        if (!Recorder.active && (request == null || !request.isScratch())) {
            return;
        }
        if (request == null && (Requests.on || origin.part != null) && attachTried != Requests.autoGeneration()) {
            attachTried = Requests.autoGeneration();
            request = Requests.attach(this);
        }
        if (request != null && request.isEnded()) {
            // ended under this log (another thread, or a scratch request that handed it back): what it counts now is never folded
            request = Requests.unended(request.prev);
            part = request;
        }
        if (request != null && request.abandoned()) {
            request = null; // this thread started a new capture since: the statement is the new capture's, as its jumps are
        }
        if (request != null) {
            request.touch();
            if (id != null) {
                bind(request, request.epoch());
                int slot = slot(position);
                if (sources != null && sources[slot] == source && ids[slot] == id && positions[slot] == position) {
                    ((Requests.Cell) counters[slot]).inc();
                    return;
                }
            }
            Requests.Cell cell = request.site(source, id, position);
            if (cell != null) {
                if (!request.isOverflow(cell)) {
                    remember(source, id, position, cell);
                }
                cell.inc();
                return;
            }
            resolve(null, request, source, position, id);
            return;
        }
        Recorder.State state = Recorder.state();
        if (id != null) {
            bind(state, state.epoch());
            int slot = slot(position);
            if (sources != null && sources[slot] == source && ids[slot] == id && positions[slot] == position) {
                ((LongAdder) counters[slot]).increment();
                return;
            }
        }
        LongAdder counter = state.site(source, id, position);
        if (counter != null) {
            if (!state.isOverflow(counter)) {
                remember(source, id, position, counter);
            }
            counter.increment();
            return;
        }
        resolve(state, null, source, position, id);
    }

    /** For the tests: between the capture's note of a source and what is published with it. */
    void sourceNoted() {
    }

    /** Notes the source for the capture and, for a request's statement, for the request's own report. */
    private void noteSource(Recorder.State capture, Requests.Part request, String path) {
        Recorder.State.Source source = capture.noteSource(path);
        sourceNoted();
        if (source != null && request != null) {
            request.request.sources.putIfAbsent(path, source);
        }
    }

    /**
     * The source of statements kept by page class. The compiler wrote the file into the class, as a physical path or, when the server allows
     * request timeouts, as the path under its mapping: the running page's source is asked, and taken when it is the one the class names.
     * "" when it cannot be told: the report then takes the file of that class as stale.
     */
    private String pathOfClass(String named) {
        if (named == null) {
            return "";
        }
        try {
            Object running = runningSource();
            if (running != null) {
                String path = pathOf(running);
                if (named.equals(virtualPathOf(running)) || path.equals(Recorder.canonical(named))) {
                    return path;
                }
            }
            return new File(named).isFile() ? Recorder.canonical(named) : "";
        } catch (Exception | LinkageError e) {
            return ""; // the hit is not to be lost for it
        }
    }

    private static int slot(int position) {
        return (position * 0x9E3779B1) >>> SHIFT;
    }

    /** The table is for {@code target} (a capture or a part) as of {@code epoch}: anything else it holds is dropped. */
    private void bind(Object target, int epoch) {
        if (boundTo != target || boundEpoch != epoch) {
            boundTo = target;
            boundEpoch = epoch;
            if (sources != null) {
                Arrays.fill(sources, null);
                Arrays.fill(counters, null);
            }
        }
    }

    /** Remembers a counter that is the target's own (never the one of what has no room), under the epoch read at the start of this event. */
    private void remember(Object source, String id, int position, Object counter) {
        if (id == null) {
            return;
        }
        if (sources == null) {
            sources = new Object[SLOTS];
            ids = new String[SLOTS];
            positions = new int[SLOTS];
            counters = new Object[SLOTS];
        }
        int slot = slot(position);
        sources[slot] = source;
        ids[slot] = id;
        positions[slot] = position;
        counters[slot] = counter;
    }

    /**
     * Whether two page classes are compilations of one file. Lucee gives a file a new class when it compiles it again, or when two requests compile
     * it at once, and what still runs the earlier class (a component instance does) is that file all the same. A class name is relative to its
     * mapping, so two files can share one: they are told apart by the class directory of their loader, which is per mapping (Lucee's
     * PhysicalClassLoader.getDirectory()). A loader that cannot say leaves the classes different.
     */
    private static boolean sameFile(Class<?> one, Class<?> other) {
        if (!one.getName().equals(other.getName())) {
            return false;
        }
        String directory = classDirectory(one.getClassLoader());
        return directory != null && directory.equals(classDirectory(other.getClassLoader()));
    }

    static String classDirectory(ClassLoader loader) {
        try {
            Object directory = loader.getClass().getMethod("getDirectory").invoke(loader);
            return directory == null ? null : directory.toString();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * The first hit of a statement (per current template): works out where it is recorded, remembers it, and records it.
     * The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
     * current template's page when a closure runs on behalf of another file: only then is the statement recorded by
     * class (the path would be the caller's). Everything else stays recorded by path, as before.
     */
    private void resolve(Recorder.State state, Requests.Part request, Object source, int position, String id) throws Exception {
        StackWalker.StackFrame frame = PAGE_WALKER.walk(frames -> frames
            .filter(f -> pageBase().isAssignableFrom(f.getDeclaringClass())).findFirst()).orElse(null);
        Class<?> page = frame == null ? null : frame.getDeclaringClass();
        // the capture the figures end in (a request's part folds into the one it began in); a scratch part's end nowhere
        Recorder.State capture = request == null ? state : request.isScratch() ? null : request.state;
        boolean known = true;
        boolean byClass = false;
        String path = null;
        if (page != null) {
            Class<?> current = loadedClass(source);
            byClass = current != null && current != page && !sameFile(page, current);
            known = byClass || current != null || lookupsGivenUp(source);
        }
        if (!byClass) {
            path = pathOf(source);
        } else if (capture != null) {
            path = capture.classPath(page);
            if (path == null || path.isEmpty()) {
                path = pathOfClass(frame.getFileName());
            }
        }
        // What the engine is asked is asked above, out of the lock: under it, only the recorder's own.
        Lock publication = capture == null ? null : capture.publication();
        if (publication != null) {
            publication.lock();
        }
        try {
            if (capture != null) {
                if (byClass) {
                    capture.classPath(page, path);
                }
                if (!path.isEmpty()) {
                    noteSource(capture, request, path);
                }
            }
            if (request != null) {
                Requests.Cell cell = byClass ? request.cell(page, position) : request.cell(path, position);
                if (known) {
                    request.cache(source, id, position, cell);
                    if (!request.isOverflow(cell)) {
                        remember(source, id, position, cell);
                    }
                }
                cell.inc();
                return;
            }
            LongAdder counter = byClass ? state.counter(page, position) : state.counter(path, position);
            if (known) {
                state.cache(source, id, position, counter);
                if (!state.isOverflow(counter)) {
                    remember(source, id, position, counter);
                }
            }
            counter.increment();
        } finally {
            if (publication != null) {
                publication.unlock();
            }
        }
    }
}
