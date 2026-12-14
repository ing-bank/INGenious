package com.ing.engine.aicli.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ing.engine.aicli.ai.ToolReportUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders AI tool calls the way GitHub Copilot CLI shows MCP calls: one block per
 * invocation with a status bullet, the tool name, its MCP server and arguments, and
 * a {@code └} line summarizing the result.
 *
 * <pre>
 * ● project_info (MCP: ingenious) · project: "Demo"
 *   └ Project Demo: 12 test cases
 * </pre>
 */
public final class ToolCallPrinter {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MCP_MARKER = "ingenious_";
    private static final String MCP_SERVER = "ingenious";
    private static final int ARGS_WIDTH = 72;
    private static final int RESULT_WIDTH = 96;

    private final Theme theme;
    private final Map<String, String> pendingArgs = new ConcurrentHashMap<>();

    /**
     * Creates a printer using the CLI theme.
     *
     * @param theme terminal styling
     */
    public ToolCallPrinter(Theme theme) {
        this.theme = theme;
    }

    /**
     * Records a running call so its arguments can be shown once it completes.
     *
     * @param id invocation id
     * @param args raw arguments (JSON object or summary text)
     */
    public void start(String id, String args) {
        pendingArgs.put(key(id), args == null ? "" : args);
    }

    /**
     * Returns whether any recorded call has not completed yet.
     *
     * @return true while calls are running
     */
    public boolean hasRunning() {
        return !pendingArgs.isEmpty();
    }

    /**
     * Returns the short name shown for a tool, without the MCP server prefix.
     *
     * @param toolName tool name as reported by the provider
     * @return display name
     */
    public static String displayName(String toolName) {
        String name = toolName == null ? "" : toolName.trim();
        int marker = name.toLowerCase(Locale.ROOT).lastIndexOf(MCP_MARKER);
        return marker >= 0 ? name.substring(marker + MCP_MARKER.length()) : name;
    }

    /**
     * Prints the completed call block.
     *
     * @param id invocation id
     * @param toolName tool name
     * @param success whether execution succeeded
     * @param result result summary
     */
    public void complete(String id, String toolName, boolean success, String result) {
        for (String line : lines(id, toolName, success, result)) {
            System.out.println(line);
        }
    }

    /**
     * Formats the completed call block and forgets its pending arguments.
     *
     * @param id invocation id
     * @param toolName tool name
     * @param success whether execution succeeded
     * @param result result summary
     * @return the header and result lines
     */
    public List<String> lines(String id, String toolName, boolean success, String result) {
        String args = pendingArgs.remove(key(id));
        String name = displayName(toolName);
        boolean mcp = !name.equals(toolName == null ? "" : toolName.trim());
        String header =
            (success ? theme.green(Theme.DOT) : theme.red(Theme.CROSS)) +
            " " +
            theme.bold(singleLine(name)) +
            (mcp ? theme.dim(" (MCP: " + MCP_SERVER + ")") : "");
        String formattedArgs = formatArgs(args);
        if (!formattedArgs.isEmpty()) {
            header += theme.dim(" \u00b7 " + ToolReportUtil.truncate(formattedArgs, ARGS_WIDTH));
        }
        List<String> lines = new ArrayList<>();
        lines.add(header);
        lines.add("  " + theme.dim("\u2514 ") + resultSummary(success, result));
        return lines;
    }

    private String resultSummary(boolean success, String result) {
        List<String> nonBlank = result == null
            ? List.of()
            : Arrays.stream(result.split("\\R")).filter(line -> !line.isBlank()).toList();
        if (nonBlank.isEmpty()) {
            return theme.dim(success ? "Done" : "Failed");
        }
        String first = ToolReportUtil.truncate(singleLine(nonBlank.get(0).trim()), RESULT_WIDTH);
        String more = nonBlank.size() > 1 ? " (+" + (nonBlank.size() - 1) + " more lines)" : "";
        return success ? theme.dim(first + more) : theme.red(first) + theme.dim(more);
    }

    private static String formatArgs(String args) {
        if (args == null || args.isBlank()) {
            return "";
        }
        try {
            JsonNode node = MAPPER.readTree(args);
            if (node != null && node.isObject()) {
                List<String> parts = new ArrayList<>();
                node
                    .fields()
                    .forEachRemaining(field -> parts.add(field.getKey() + ": " + field.getValue()));
                return singleLine(String.join(", ", parts));
            }
        } catch (Exception notJson) {
            // Providers may already pass a human-readable summary.
        }
        return singleLine(args.trim());
    }

    private static String key(String id) {
        return id == null ? "" : id;
    }

    private static String singleLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ");
    }
}
