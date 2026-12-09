package com.ing.engine.aicli.ai;

import java.util.Locale;

/**
 * Workflow sections used to group tool calls inside the Tool Activity view, shared by
 * the AI CLI and INGenie so both surfaces group identically.
 */
public enum ToolActivitySection {
    PROJECT("Project"),
    BROWSER_DISCOVERY("Browser Discovery"),
    OBJECT_REPOSITORY("Object Repository"),
    ACTIONS("Actions"),
    TEST_DESIGN("Test Design"),
    TEST_DATA("Test Data"),
    EXECUTION("Execution"),
    REPORTS("Reports"),
    OTHER("Other");

    private static final String MCP_MARKER = "ingenious_";

    private final String label;

    ToolActivitySection(String label) {
        this.label = label;
    }

    /**
     * Returns the display label of this section.
     *
     * @return the section label
     */
    public String label() {
        return label;
    }

    /**
     * Classifies a tool by name; accepts bare ids ({@code testcase_create}) and
     * qualified MCP names ({@code ingenious_testcase_create}, {@code server-ingenious_…}).
     *
     * @param toolName tool name as reported by the provider
     * @return the section the tool belongs to
     */
    public static ToolActivitySection of(String toolName) {
        if (toolName == null) {
            return OTHER;
        }
        String name = toolName.trim().toLowerCase(Locale.ROOT);
        int marker = name.lastIndexOf(MCP_MARKER);
        if (marker >= 0) {
            name = name.substring(marker + MCP_MARKER.length());
        }
        if (
            name.startsWith("browser_") ||
            name.equals("object_import_page") ||
            name.equals("import_playwright")
        ) {
            return BROWSER_DISCOVERY;
        }
        String head = name.split("_", 2)[0];
        switch (head) {
            case "project":
            case "doctor":
            case "config":
            case "skill":
            case "db":
                return PROJECT;
            case "object":
                return OBJECT_REPOSITORY;
            case "action":
                return ACTIONS;
            case "testcase":
            case "scenario":
            case "testset":
            case "gen":
            case "import":
            case "apicollection":
                return TEST_DESIGN;
            case "data":
            case "env":
                return TEST_DATA;
            case "run":
            case "perf":
                return EXECUTION;
            case "report":
                return REPORTS;
            default:
                return OTHER;
        }
    }
}
