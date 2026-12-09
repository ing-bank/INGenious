package com.ing.engine.aicli.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ing.engine.aicli.ai.ToolActivitySection;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jline.terminal.Terminal;
import org.testng.annotations.Test;

public class ToolActivityViewTest {

    @Test
    public void groupsRepeatedNamesAndKeepsStatusVisibleWhenCollapsed() {
        ToolActivityView view = new ToolActivityView(new Theme(false), null);
        view.start("1", "action_search", "{\"query\":\"click\"}");
        view.start("2", "action_search", "{\"query\":\"fill\"}");
        view.complete("2", "action_search", false, "Failed lookup");
        assertThat(view.lines()).hasSize(1);
        assertThat(view.lines().get(0))
            .contains("Tool Activity (2 tools)", "1 running", "1 failed");

        view.complete("1", "action_search", true, "Found click");
        assertThat(view.lines().get(0)).contains("1 failed");
        view.toggle();
        assertThat(view.lines())
            .containsExactly(view.lines().get(0), "  > Actions (2 tools) \u2717 1 failed");
        view.toggle();
        assertThat(String.join("\n", view.lines()))
            .doesNotContain("Found click", "Failed lookup", "{\"query\":\"fill\"}");
        assertThat(inspectDetails(view))
            .contains("Found click", "Failed lookup", "{\"query\":\"fill\"}");
        assertThat(view.lines().stream().filter(line -> line.contains("action_search")).count())
            .isEqualTo(2);
        view.toggle();
        assertThat(view.lines()).hasSize(1);
    }

    @Test
    public void redrawsLiveSummaryAndMarksUnfinishedCallsOnClose() {
        Terminal terminal = mock(Terminal.class);
        StringWriter output = new StringWriter();
        when(terminal.getType()).thenReturn("xterm");
        when(terminal.getHeight()).thenReturn(24);
        when(terminal.getWidth()).thenReturn(100);
        when(terminal.writer()).thenReturn(new PrintWriter(output));
        ToolActivityView view = new ToolActivityView(new Theme(false), terminal);
        view.start("1", "testcase_create", "scenario=Login");
        view.resume();
        view.close();
        verify(terminal, never()).enterRawMode();
        assertThat(output.toString()).contains("\u001b[", "/expand-tool-activity");
        assertThat(view.lines().get(0)).contains("1 failed");
        view.complete("1", "testcase_create", true, "Late result");
        view.start("2", "late_tool", "");
        assertThat(inspectDetails(view))
            .contains("Interrupted")
            .doesNotContain("Late result", "late_tool");
    }

    @Test
    public void preservesInvocationOrderWithOutOfOrderResults() {
        ToolActivityView view = new ToolActivityView(new Theme(false), null);
        view.start("1", "project_info", "");
        view.start("2", "object_list", "");
        view.complete("2", "object_list", true, "Objects");
        view.complete("1", "project_info", true, "Project");
        view.toggle();
        view.toggle();
        List<String> lines = view.lines();
        assertThat(lines.get(0))
            .contains("Tool Activity (2 tools)", Theme.CHECK)
            .doesNotContain("running");
        assertThat(lines.subList(1, lines.size()))
            .containsExactly(
                "  v Project (1 tool) \u2713",
                "    \u2514\u2500\u2500 project_info \u2713",
                "  v Object Repository (1 tool) \u2713",
                "    \u2514\u2500\u2500 object_list \u2713"
            );
    }

    @Test
    public void rendersTheExpectedFiveToolTreeAndCollapsesToOneSummary() {
        ToolActivityView view = new ToolActivityView(new Theme(false), null);
        List<String> names = List.of(
            "project_info",
            "object_list",
            "testcase_list",
            "action_search",
            "testcase_create"
        );
        for (String name : names) {
            view.start(name, name, "Arguments");
            view.complete(name, name, true, "Detailed result");
        }
        assertThat(view.lines()).hasSize(1);
        view.toggle();
        assertThat(view.lines().get(0)).contains("Tool Activity (5 tools) \u2713");
        assertThat(view.lines().subList(1, view.lines().size()))
            .containsExactly(
                "  > Project (1 tool) \u2713",
                "  > Object Repository (1 tool) \u2713",
                "  > Test Design (2 tools) \u2713",
                "  > Actions (1 tool) \u2713"
            );
        assertThat(view.toggleSection("test design")).isTrue();
        assertThat(view.toggleSection("unknown")).isFalse();
        assertThat(view.lines().subList(1, view.lines().size()))
            .containsExactly(
                "  > Project (1 tool) \u2713",
                "  > Object Repository (1 tool) \u2713",
                "  v Test Design (2 tools) \u2713",
                "    \u251c\u2500\u2500 testcase_list \u2713",
                "    \u2514\u2500\u2500 testcase_create \u2713",
                "  > Actions (1 tool) \u2713"
            );
        view.toggle();
        assertThat(view.lines()).hasSize(10);
        view.toggle();
        assertThat(view.lines()).hasSize(1);
    }

    @Test
    public void groupsQualifiedToolNamesIntoWorkflowSections() {
        assertThat(ToolActivitySection.of("ingenious_browser_session_snapshot"))
            .isEqualTo(ToolActivitySection.BROWSER_DISCOVERY);
        assertThat(ToolActivitySection.of("ingenious-ingenious_object_import_page"))
            .isEqualTo(ToolActivitySection.BROWSER_DISCOVERY);
        assertThat(ToolActivitySection.of("ingenious_action_list"))
            .isEqualTo(ToolActivitySection.ACTIONS);
        assertThat(ToolActivitySection.of("testcase_create"))
            .isEqualTo(ToolActivitySection.TEST_DESIGN);
        assertThat(ToolActivitySection.of("ingenious_run_async"))
            .isEqualTo(ToolActivitySection.EXECUTION);
        assertThat(ToolActivitySection.of("view")).isEqualTo(ToolActivitySection.OTHER);
    }

    private static String inspectDetails(ToolActivityView view) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try (PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            view.inspectDetails();
        } finally {
            System.setOut(original);
        }
        return output.toString(StandardCharsets.UTF_8);
    }
}
