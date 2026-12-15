package com.ing.engine.aicli.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.testng.annotations.Test;

public class ToolCallPrinterTest {

    @Test
    public void rendersMcpCallLikeCopilotCli() {
        ToolCallPrinter printer = new ToolCallPrinter(new Theme(false));
        printer.start("1", "{\"project\":\"Demo\",\"limit\":5}");
        assertThat(printer.hasRunning()).isTrue();
        assertThat(
                printer.lines(
                    "1",
                    "ingenious-ingenious_project_info",
                    true,
                    "Project Demo\n\nmore\n"
                )
            )
            .containsExactly(
                "\u25cf project_info (MCP: ingenious) \u00b7 project: \"Demo\", limit: 5",
                "  \u2514 Project Demo (+1 more lines)"
            );
        assertThat(printer.hasRunning()).isFalse();
    }

    @Test
    public void matchesOutOfOrderResultsByIdAndMarksFailures() {
        ToolCallPrinter printer = new ToolCallPrinter(new Theme(false));
        printer.start("a", "{\"query\":\"click\"}");
        printer.start("b", "scenario=Login");
        assertThat(printer.lines("b", "testcase_create", false, "Scenario not found"))
            .containsExactly(
                "\u2717 testcase_create \u00b7 scenario=Login",
                "  \u2514 Scenario not found"
            );
        assertThat(printer.lines("a", "view", true, ""))
            .containsExactly("\u25cf view \u00b7 query: \"click\"", "  \u2514 Done");
    }
}
