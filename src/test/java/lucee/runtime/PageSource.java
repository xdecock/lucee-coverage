package lucee.runtime;

/** A stand-in for Lucee's PageSource: a path, and the compiled page that holds it. */
public class PageSource {
    private final String displayPath;
    private final Page page;
    public int loads;
    public boolean failing;

    public PageSource(String displayPath, Page page) {
        this.displayPath = displayPath;
        this.page = page;
    }

    public String getDisplayPath() {
        return displayPath;
    }

    public String getRealpathWithVirtual() {
        return displayPath;
    }

    public Page loadPage(PageContext pc, boolean force) {
        loads++;
        if (failing) {
            throw new IllegalStateException("cannot load");
        }
        return page;
    }
}
