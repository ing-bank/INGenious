package com.ing.engine.aicli.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ing.engine.mcp.MCPToolFacade;
import com.microsoft.copilot.CopilotClient;
import com.microsoft.copilot.CopilotSession;
import com.microsoft.copilot.SystemMessageMode;
import com.microsoft.copilot.generated.AssistantMessageEvent;
import com.microsoft.copilot.generated.AssistantUsageEvent;
import com.microsoft.copilot.generated.SessionUsageInfoEvent;
import com.microsoft.copilot.generated.ToolExecutionCompleteEvent;
import com.microsoft.copilot.generated.ToolExecutionStartEvent;
import com.microsoft.copilot.generated.rpc.Model;
import com.microsoft.copilot.rpc.CopilotClientMode;
import com.microsoft.copilot.rpc.CopilotClientOptions;
import com.microsoft.copilot.rpc.CreateSessionOptions;
import com.microsoft.copilot.rpc.MessageOptions;
import com.microsoft.copilot.rpc.PermissionHandler;
import com.microsoft.copilot.rpc.RuntimeConnection;
import com.microsoft.copilot.rpc.SessionPermissionOptions;
import com.microsoft.copilot.rpc.SessionToolOptions;
import com.microsoft.copilot.rpc.SystemMessageConfig;
import com.microsoft.copilot.rpc.ToolDefer;
import com.microsoft.copilot.rpc.ToolDefinition;
import com.microsoft.copilot.rpc.ToolResultObject;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * GitHub Copilot provider that drives the official Copilot CLI through the
 * Microsoft Copilot SDK 2.x ({@code com.microsoft:copilot-sdk}), instead of
 * talking to any HTTP endpoint.
 *
 * <p><strong>Option B ("delegate agency"):</strong> the Copilot CLI runs its own
 * agentic loop. All of INGenious's {@code ingenious_*} tools are registered
 * <em>directly</em> on the Copilot session as SDK tool definitions, backed
 * in-process by {@link MCPToolFacade}. No MCP server is involved, so the tools
 * stay available even where organisational policy blocks third-party MCP
 * servers. This provider is therefore {@linkplain #isSelfAgentic() self-agentic}:
 * the REPL hands it the user's prompt and prints the final answer, rather than
 * running INGenious's own ReAct loop.
 *
 * <p>Prerequisite: the {@code copilot} CLI must be installed, on {@code PATH}
 * (or referenced by {@code COPILOT_CLI_PATH}), and authenticated
 * ({@code copilot auth login}).
 */
public final class CopilotSdkProvider implements AiProvider {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final String requestedModel;
    private final Supplier<String> projectDir;
    private final Usage usage = new Usage();
    private volatile String activeModel;

    private CopilotClient client;
    private CopilotSession session;
    private MCPToolFacade toolFacade;
    private boolean firstTurn = true;
    private volatile int lastContextTokens;
    private volatile CopilotActivity activity;
    private final Map<String, String> toolNamesById = new ConcurrentHashMap<>();

    // Per-turn accounting, accumulated from AssistantUsageEvent (fires on SDK threads).
    private final java.util.concurrent.atomic.DoubleAdder turnCredits = new java.util.concurrent.atomic.DoubleAdder();
    private final java.util.concurrent.atomic.LongAdder turnInputTokens = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder turnOutputTokens = new java.util.concurrent.atomic.LongAdder();
    private volatile String turnModel;
    private volatile TurnStats lastTurnStats;

    // Activity-based turn watchdog: keep a long-but-progressing turn alive and
    // fail only on a genuine stall (no tool/token events while nothing runs).
    private volatile long lastActivityAt;
    private final AtomicInteger activeTools = new AtomicInteger();

    public CopilotSdkProvider(String model, Supplier<String> projectDir) {
        this.requestedModel = model == null || model.isBlank() ? null : model;
        this.activeModel = requestedModel != null ? requestedModel : "Copilot default";
        this.projectDir = projectDir != null ? projectDir : () -> null;
    }

    @Override
    public String id() {
        return "copilot-sdk";
    }

    @Override
    public String model() {
        return activeModel;
    }

    public String configuredModel() {
        return requestedModel == null ? "" : requestedModel;
    }

    @Override
    public String describe() {
        return "GitHub Copilot SDK (drives the Copilot CLI, model " + activeModel + ")";
    }

    @Override
    public Usage usage() {
        return usage.copy();
    }

    @Override
    public boolean isSelfAgentic() {
        return true;
    }

    @Override
    public void setActivity(CopilotActivity activity) {
        this.activity = activity;
    }

    @Override
    public TurnStats lastTurnStats() {
        return lastTurnStats;
    }

    /**
     * Eagerly starts the Copilot CLI client and opens the session, so the caller
     * can validate that the CLI is installed and authenticated before the first
     * prompt. Throws {@link AiException} on failure.
     */
    public void warmUp() throws AiException {
        ensureSession();
    }

    @Override
    public String chat(List<ChatMessage> messages) throws AiException {
        ensureSession();
        String prompt = buildPrompt(messages);
        turnCredits.reset();
        turnInputTokens.reset();
        turnOutputTokens.reset();
        turnModel = null;
        long start = System.nanoTime();
        markActivity();
        try {
            CompletableFuture<AssistantMessageEvent> future = session.sendAndWait(
                new MessageOptions().setPrompt(prompt),
                absoluteCeilingMs()
            );
            AssistantMessageEvent reply = awaitWithHeartbeat(future, inactivityTimeoutMs());
            usage.requests++;
            usage.totalTokens = lastContextTokens;
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
            lastTurnStats =
                new TurnStats(
                    elapsedMillis,
                    turnCredits.sum(),
                    turnModel != null ? turnModel : activeModel,
                    turnInputTokens.sum(),
                    turnOutputTokens.sum()
                );
            if (reply == null || reply.getData() == null) {
                return "";
            }
            String content = reply.getData().content();
            return content == null ? "" : content;
        } catch (AiException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiException("Interrupted while waiting for Copilot.", e);
        } catch (Exception e) {
            throw new AiException("Copilot SDK request failed: " + rootMessage(e), e);
        }
    }

    private void markActivity() {
        lastActivityAt = System.currentTimeMillis();
    }

    /**
     * Wait for the turn to finish, keeping it alive while it makes progress.
     * Aborts only on a genuine stall: no tool/token activity for
     * {@code inactivityMs} while no tool call is in flight. A long-but-active
     * turn (many tool calls, a live test run) is bounded only by the absolute
     * ceiling passed to {@code sendAndWait}.
     */
    private AssistantMessageEvent awaitWithHeartbeat(
        CompletableFuture<AssistantMessageEvent> future,
        long inactivityMs
    )
        throws InterruptedException, java.util.concurrent.ExecutionException, AiException {
        while (true) {
            try {
                return future.get(5, TimeUnit.SECONDS);
            } catch (TimeoutException te) {
                long idle = System.currentTimeMillis() - lastActivityAt;
                if (activeTools.get() == 0 && idle >= inactivityMs) {
                    future.cancel(true);
                    throw new AiException(
                        "Copilot turn stalled: no tool or token activity for " +
                        (idle / 1000) +
                        "s (limit " +
                        (inactivityMs / 1000) +
                        "s) with no tool call in flight - the Copilot CLI likely hung, so the " +
                        "turn was aborted. Tune with -Dingenious.copilot.inactivityTimeoutMs " +
                        "and -Dingenious.copilot.maxTurnMs (or the INGENIOUS_COPILOT_* env vars)."
                    );
                }
                // else: a tool is running, or the model is still within the
                // inactivity window - keep waiting; the turn is progressing.
            }
        }
    }

    /** Inactivity limit (ms) before a stalled turn is aborted. Default 5 min. */
    private static long inactivityTimeoutMs() {
        return longConfig(
            "ingenious.copilot.inactivityTimeoutMs",
            "INGENIOUS_COPILOT_INACTIVITY_MS",
            300_000L
        );
    }

    /** Absolute ceiling (ms) for a single turn regardless of activity. Default 30 min. */
    private static long absoluteCeilingMs() {
        return longConfig(
            "ingenious.copilot.maxTurnMs",
            "INGENIOUS_COPILOT_MAX_TURN_MS",
            1_800_000L
        );
    }

    private static long longConfig(String sysProp, String envVar, long def) {
        String v = System.getProperty(sysProp);
        if (v == null || v.isBlank()) {
            v = System.getenv(envVar);
        }
        if (v != null && !v.isBlank()) {
            try {
                long n = Long.parseLong(v.trim());
                if (n > 0) return n;
            } catch (NumberFormatException ignored) {
                // fall through to default
            }
        }
        return def;
    }

    /**
     * Lists models visible to the authenticated Copilot CLI account.
     *
     * <p>Used by `/model list` so the CLI can offer model selection without
     * requiring any OpenAI-compatible HTTP endpoint.
     */
    public static List<String> listAvailableModels() throws AiException {
        CopilotClient c = null;
        try {
            c = new CopilotClient(clientOptions());
            c.start().get();
            List<String> ids = availableModelIds(c);
            Collections.sort(ids);
            return ids;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiException("Interrupted while listing Copilot models.", e);
        } catch (Exception e) {
            throw new AiException("Could not list Copilot models: " + rootMessage(e), e);
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignored) {
                    // best effort
                }
            }
        }
    }

    /**
     * Client options shared by model listing and sessions. The installed Copilot
     * CLI is spawned as a stdio child process (SDK 2.x otherwise expects a bundled
     * native runtime from a platform classifier JAR) from the INGenious runtime
     * root, so relative plugins/ Configuration/ Projects/ paths resolve.
     */
    private static CopilotClientOptions clientOptions() {
        return new CopilotClientOptions()
            .setMode(CopilotClientMode.CODING_AGENT)
            .setRuntime(
                RuntimeConnection
                    .forSpawnedStdio(copilotCliPath())
                    .setWorkingDirectory(runtimeRoot())
            );
    }

    /** {@code COPILOT_CLI_PATH} if set, otherwise {@code copilot} resolved from {@code PATH}. */
    private static String copilotCliPath() {
        String path = System.getenv("COPILOT_CLI_PATH");
        return path != null && !path.isBlank() ? path.trim() : "copilot";
    }

    /** Lazily starts the CLI client and opens a session with the INGenious tools registered. */
    private synchronized void ensureSession() throws AiException {
        if (session != null) {
            return;
        }
        try {
            client = new CopilotClient(clientOptions());
            client.start().get();
            CreateSessionOptions config = new CreateSessionOptions()
                .setPermissions(
                    new SessionPermissionOptions().setOnRequest(PermissionHandler.APPROVE_ALL)
                )
                .setSystemMessage(
                    new SystemMessageConfig()
                        .setMode(SystemMessageMode.APPEND)
                        .setContent(buildSystemPrompt())
                )
                .setTools(new SessionToolOptions().setDefinitions(ingeniousTools()));
            String sessionModel = selectSessionModel(requestedModel, availableModelIds(client));
            if (sessionModel != null) {
                config.setModel(sessionModel);
                activeModel = sessionModel;
            } else {
                activeModel = "Copilot default";
            }
            String dir = projectDir.get();
            if (dir != null && !dir.isBlank()) {
                config.setWorkingDirectory(dir);
            }
            session = client.createSession(config).get();
            session.on(
                SessionUsageInfoEvent.class,
                ev -> {
                    markActivity();
                    if (ev.getData() != null && ev.getData().currentTokens() != null) {
                        lastContextTokens = ev.getData().currentTokens().intValue();
                    }
                }
            );
            session.on(
                AssistantUsageEvent.class,
                ev -> {
                    markActivity();
                    AssistantUsageEvent.AssistantUsageEventData d = ev.getData();
                    if (d == null) {
                        return;
                    }
                    if (d.model() != null && !d.model().isBlank()) {
                        turnModel = d.model();
                    }
                    if (d.inputTokens() != null) {
                        turnInputTokens.add(d.inputTokens());
                    }
                    if (d.outputTokens() != null) {
                        turnOutputTokens.add(d.outputTokens());
                    }
                    // Credits = AI Units; the CLI reports them as nano-AIU.
                    if (d.copilotUsage() != null && d.copilotUsage().totalNanoAiu() != null) {
                        turnCredits.add(d.copilotUsage().totalNanoAiu() / 1_000_000_000.0);
                    }
                }
            );
            session.on(
                ToolExecutionStartEvent.class,
                ev -> {
                    activeTools.incrementAndGet();
                    markActivity();
                    ToolExecutionStartEvent.ToolExecutionStartEventData d = ev.getData();
                    if (d == null) {
                        return;
                    }
                    String name = d.mcpToolName() != null ? d.mcpToolName() : d.toolName();
                    if (name == null || name.isBlank()) {
                        name = "tool";
                    }
                    toolNamesById.put(d.toolCallId(), name);
                    CopilotActivity a = activity;
                    if (a != null) {
                        a.onToolStart(d.toolCallId(), name, summarizeArgs(d.arguments()));
                    }
                }
            );
            session.on(
                ToolExecutionCompleteEvent.class,
                ev -> {
                    if (activeTools.get() > 0) {
                        activeTools.decrementAndGet();
                    }
                    markActivity();
                    ToolExecutionCompleteEvent.ToolExecutionCompleteEventData d = ev.getData();
                    if (d == null) {
                        return;
                    }
                    String name = toolNamesById.getOrDefault(d.toolCallId(), "tool");
                    boolean ok = Boolean.TRUE.equals(d.success());
                    String summary = ok ? resultText(d) : errorText(d);
                    CopilotActivity a = activity;
                    if (a != null) {
                        a.onToolComplete(d.toolCallId(), name, ok, summary);
                    }
                }
            );
            Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiException("Interrupted while starting Copilot.", e);
        } catch (Exception e) {
            shutdown();
            throw new AiException(
                "Could not start the Copilot CLI via the SDK: " +
                rootMessage(e) +
                ". Ensure the GitHub Copilot CLI is installed, on PATH, and authenticated " +
                "(run 'copilot --version' and 'copilot auth login').",
                e
            );
        }
    }

    private static List<String> availableModelIds(CopilotClient client) throws Exception {
        List<Model> models = client.listModels().get();
        List<String> ids = new ArrayList<>();
        if (models != null) {
            for (Model model : models) {
                if (model != null && model.id() != null && !model.id().isBlank()) {
                    ids.add(model.id());
                }
            }
        }
        return ids;
    }

    static String selectSessionModel(String requested, List<String> available) {
        if (requested == null || requested.isBlank()) {
            return null;
        }
        if (available == null || available.isEmpty()) {
            return requested;
        }
        return available.contains(requested) ? requested : null;
    }

    /**
     * Registers every INGenious tool directly on the Copilot session. Each tool is
     * served in-process by {@link MCPToolFacade} (the same implementation the
     * stdio MCP server uses), avoiding any dependency on MCP server policy.
     */
    private List<ToolDefinition> ingeniousTools() {
        String dir = projectDir.get();
        String defaultProject = dir != null && !dir.isBlank()
            ? new File(dir).getAbsolutePath()
            : null;
        toolFacade = new MCPToolFacade(MAPPER, defaultProject);
        List<ToolDefinition> defs = new ArrayList<>();
        for (JsonNode descriptor : toolFacade.listTools()) {
            String name = descriptor.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            JsonNode schema = descriptor.path("inputSchema");
            Map<String, Object> parameters = schema.isObject()
                ? MAPPER.convertValue(schema, MAP_TYPE)
                : new LinkedHashMap<>(Map.of("type", "object"));
            defs.add(
                ToolDefinition
                    .create(
                        name,
                        descriptor.path("description").asText(""),
                        parameters,
                        invocation ->
                            CompletableFuture.supplyAsync(
                                () -> invokeTool(name, invocation.getArguments()),
                                TOOL_EXECUTOR
                            )
                    )
                    .defer(ToolDefer.NEVER)
            );
        }
        return defs;
    }

    // Tool calls can be long (e.g. a live test run), so they run off the SDK's
    // RPC threads on daemon threads that never block JVM shutdown.
    private static final java.util.concurrent.ExecutorService TOOL_EXECUTOR = java.util.concurrent.Executors.newCachedThreadPool(
        r -> {
            Thread t = new Thread(r, "ingenious-copilot-tool");
            t.setDaemon(true);
            return t;
        }
    );

    private Object invokeTool(String name, Map<String, Object> arguments) {
        try {
            JsonNode args = MAPPER.valueToTree(arguments == null ? Map.of() : arguments);
            JsonNode result = toolFacade.callTool(name, args);
            String text = MAPPER.writeValueAsString(result);
            // MCPToolFacade reports failures as a small {error, code?, data?} object.
            if (result != null && result.has("error") && result.size() <= 3) {
                return ToolResultObject.failure(text, result.path("error").asText("Tool failed"));
            }
            return ToolResultObject.success(text);
        } catch (Exception e) {
            String msg = rootMessage(e);
            return ToolResultObject.failure("Tool " + name + " failed: " + msg, msg);
        }
    }

    /** INGenious runtime root (the launch directory holding lib/, Configuration/, Projects/). */
    private static String runtimeRoot() {
        return System.getProperty("user.dir");
    }

    /**
     * The Copilot CLI keeps its own conversation state across turns, so only the
     * latest user message is sent. INGenious authoring conventions (the system
     * message) are prepended once, on the first turn.
     */
    private String buildPrompt(List<ChatMessage> messages) {
        String user = "";
        for (ChatMessage m : messages) {
            if ("user".equals(m.role())) {
                user = m.content();
            }
        }
        firstTurn = false;
        return user;
    }

    private String buildSystemPrompt() {
        return (
            "You are the INGenious test-automation assistant running inside the INGenious AI CLI. " +
            "INGenious tools (their names start with 'ingenious_') are registered in this session " +
            "for listing, searching, creating, editing, validating, and RUNNING " +
            "INGenious test artifacts (scenarios, test cases, test sets, object repository, data). " +
            "Always use these tools to do the work inside the active INGenious project. " +
            "Never generate standalone code (JavaScript/Jest, pytest, etc.) or look for package.json / " +
            "pom.xml; INGenious test cases are steps created via the tools. To run a test, call the " +
            "ingenious run tool — do NOT claim you lack a runner. Only claim a tool is unavailable if " +
            "an actual tool call fails, and then report the exact tool error."
        );
    }

    private void shutdown() {
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignored) {
            // best effort
        }
        try {
            if (client != null) {
                client.close();
            }
        } catch (Exception ignored) {
            // best effort
        }
    }

    private static String oneLine(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() <= max ? one : one.substring(0, Math.max(0, max - 1)) + "\u2026";
    }

    private static String summarizeArgs(Object args) {
        if (args == null) {
            return "";
        }
        return oneLine(String.valueOf(args), 80);
    }

    // Kept large (not a display width) — the REPL's final tool report parses this
    // as JSON to render a proper breakdown, so the full payload must survive here;
    // only the live "Thinking…" preview line truncates it for display.
    private static final int RESULT_CAP = 20_000;

    private static String resultText(ToolExecutionCompleteEvent.ToolExecutionCompleteEventData d) {
        if (d.result() != null) {
            String content = d.result().content();
            if (content != null && !content.isBlank()) {
                return oneLine(content, RESULT_CAP);
            }
        }
        return "ok";
    }

    private static String errorText(ToolExecutionCompleteEvent.ToolExecutionCompleteEventData d) {
        if (d.error() != null && d.error().message() != null) {
            return oneLine(d.error().message(), RESULT_CAP);
        }
        return "failed";
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg != null ? msg : cur.getClass().getSimpleName();
    }
}
