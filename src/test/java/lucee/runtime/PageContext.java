package lucee.runtime;

/** A stand-in for Lucee's PageContext: the template that is current, as the execution log asks for it. */
public class PageContext {
    private PageSource current;

    public PageContext(PageSource current) {
        this.current = current;
    }

    public PageSource getCurrentTemplatePageSource() {
        return current;
    }
}
