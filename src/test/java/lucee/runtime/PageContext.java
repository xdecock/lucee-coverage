package lucee.runtime;

import lucee.runtime.engine.ExecutionLog;

/** A stand-in for Lucee's PageContext: the template that is current, as the execution log asks for it; its parent and its log, as Lucee's PageContextImpl has them. */
public class PageContext {
    private PageSource current;
    private PageContext parent;
    private ExecutionLog log;

    public PageContext(PageSource current) {
        this.current = current;
    }

    public PageContext(PageSource current, PageContext parent) {
        this.current = current;
        this.parent = parent;
    }

    public PageSource getCurrentTemplatePageSource() {
        return current;
    }

    /** The file of the code that is running: a function's own, when a call of it is under way (here: what a test sets). */
    private PageSource running;

    public PageSource getCurrentPageSource() {
        return running == null ? current : running;
    }

    public void setRunning(PageSource running) {
        this.running = running;
    }

    public PageContext getParentPageContext() {
        return parent;
    }

    /** Lucee's PageContextImpl keeps the log it got from the factory in a field and gives it back (7.1 and later). */
    public ExecutionLog getExecutionLog() {
        return log;
    }

    public void setExecutionLog(ExecutionLog log) {
        this.log = log;
    }

    /** What the page logged, as {offset, id}: Lucee's PageContextImpl hands it to the execution log. */
    public final java.util.List<Object[]> logged = new java.util.ArrayList<>();

    public void exeLogStart(int position, String id) {
        logged.add(new Object[] {position, id});
    }
}
