import java.util.HashMap;

import lucee.loader.engine.CFMLEngine;
import lucee.loader.engine.CFMLEngineFactory;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;
import lucee.runtime.exp.PageException;

/**
 * Never run and never shipped: compiled against every Lucee of the matrix (gradle luceeApiCheck). It states, as ordinary calls, what the agent
 * reaches by reflection in Lucee's public API, so that javac fails where a version has another signature. The classes of the engine's core
 * (ExecutionLogFactory, the transformer) are not in the org.lucee:lucee jar: only the tests on real engines cover those. The same goes for
 * methods that are on an implementation class and not on its public interface, on no version: PageSource.isLoad(), getPage() and flush().
 */
final class AgentApi {
    private AgentApi() {
    }

    static void uses(PageContext pc, PageSource source, ExecutionLog log) throws PageException {
        PageSource current = pc.getCurrentTemplatePageSource();
        PageContext parent = pc.getParentPageContext();
        String path = source.getDisplayPath();
        String name = source.getClassName();
        Page page = source.loadPage(pc, false);
        log.init(pc, new HashMap<String, String>());
        log.start(0, "");
        log.end(0, "");
        log.release();
        CFMLEngine engine = CFMLEngineFactory.getInstance();
        Object version = engine.getInfo().getVersion(); // DefaultProbe.readVersion(), PageFiles.engineVersion()
        Object linked = engine.getCreationUtil().createStruct("linked"); // PageFiles.struct()
        Object plain = engine.getCreationUtil().createStruct();
        // PageFiles.mappings()
        lucee.runtime.config.ConfigWeb config = pc.getConfig();
        lucee.runtime.listener.ApplicationContext application = pc.getApplicationContext();
        lucee.runtime.Mapping[] mappings = application.getMappings();
        mappings = config.getMappings();
        mappings = application.getComponentMappings();
        mappings = config.getComponentMappings();
        mappings = application.getCustomTagMappings();
        mappings = config.getCustomTagMappings();
        lucee.runtime.Mapping mapping = mappings[0];
        boolean physical = mapping.hasPhysical();
        String folder = mapping.getPhysical().getAbsolutePath();
        String virtual = mapping.getVirtual();
        PageSource found = mapping.getPageSource("/x.cfm");
    }
}
