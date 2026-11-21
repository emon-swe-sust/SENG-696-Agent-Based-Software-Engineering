package ca.ucalgary.dependencyrepair.bootstrap;

import ca.ucalgary.dependencyrepair.agent.apianalysis.ApiAnalysisAgent;
import ca.ucalgary.dependencyrepair.agent.apianalysis.ApiDiffTool;
import ca.ucalgary.dependencyrepair.agent.apianalysis.RevapiAdapter;
import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.common.HttpLlmClient;
import ca.ucalgary.dependencyrepair.common.LlmClient;
import ca.ucalgary.dependencyrepair.common.MavenCentral;
import ca.ucalgary.dependencyrepair.agent.orchestrator.OrchestratorAgent;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.agent.prediction.BreakingChangePredictionAgent;
import ca.ucalgary.dependencyrepair.agent.repair.DependencyRepairAgent;
import ca.ucalgary.dependencyrepair.agent.usageanalysis.ClientUsageAnalysisAgent;
import ca.ucalgary.dependencyrepair.agent.usageanalysis.PmdAdapter;
import ca.ucalgary.dependencyrepair.agent.usageanalysis.UsageTool;
import ca.ucalgary.dependencyrepair.agent.validation.BuildTool;
import ca.ucalgary.dependencyrepair.agent.validation.BuildValidationAgent;
import ca.ucalgary.dependencyrepair.agent.validation.MavenBuildAdapter;
import ca.ucalgary.dependencyrepair.messages.ExecutionOutcome;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;

import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import jade.wrapper.StaleProxyException;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * Starts the JADE main container and the six agents (one container, one host) and submits requests to the Orchestrator.
 * Revapi, PMD, Maven and the LLM are external tools behind adapters and are not agents.
 */
public final class MasLauncher implements AutoCloseable {
    private final AppContext ctx;
    private AgentContainer container;

    public MasLauncher(AppContext ctx) {
        this.ctx = ctx;
    }

    /** Builds the production context (real Revapi/PMD/Maven/LLM adapters, SQLite storage). */
    public static AppContext productionContext(AppConfig cfg) {
        Path executions = cfg.getPath("executions.dir", "executions");
        WorkspaceManager ws = new WorkspaceManager(executions);
        MavenCentral central = new MavenCentral(cfg.getString("maven.central.url", "https://repo1.maven.org/maven2"),
                cfg.getPath("jars.cacheDir", "executions/library_jars"));
        ApiDiffTool api = new RevapiAdapter(cfg, central);
        UsageTool usage = new PmdAdapter(cfg, central);
        BuildTool build = new MavenBuildAdapter(cfg);
        LlmClient llm = new HttpLlmClient(cfg);
        return new AppContext(cfg, ws, api, usage, build, llm);
    }

    /** Starts the platform and all six agents. */
    public void start() throws StaleProxyException {
        Runtime rt = Runtime.instance();
        rt.setCloseVM(false);
        Profile p = new ProfileImpl();
        p.setParameter(Profile.GUI, "false");
        p.setParameter(Profile.MAIN_HOST, "localhost");
        p.setParameter(Profile.MAIN_PORT, ctx.config.getString("jade.port", "1099"));
        container = rt.createMainContainer(p);

        Object[] args = {ctx};
        start("api-analysis", ApiAnalysisAgent.class, args);
        start("client-usage-analysis", ClientUsageAnalysisAgent.class, args);
        start("breaking-change-prediction", BreakingChangePredictionAgent.class, args);
        start("build-validation", BuildValidationAgent.class, args);
        start("dependency-repair", DependencyRepairAgent.class, args);
        start("orchestrator", OrchestratorAgent.class, args);
    }

    private void start(String name, Class<?> type, Object[] args) throws StaleProxyException {
        AgentController c = container.createNewAgent(name, type.getName(), args);
        c.start();
    }

    /** Submits a developer request to the Orchestrator; the future completes with the execution outcome. */
    public CompletableFuture<ExecutionOutcome> submit(ExecutionRequest request) {
        CompletableFuture<ExecutionOutcome> f = new CompletableFuture<>();
        ctx.submissions.add(new AppContext.Submission(request, f));
        return f;
    }

    @Override
    public void close() {
        try {
            if (container != null) container.kill();
        } catch (StaleProxyException ignored) {
            // already stopped
        }
        Runtime.instance().shutDown();
    }
}
