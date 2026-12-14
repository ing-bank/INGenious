package com.ing.engine.aicli.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.testng.annotations.Test;

public class ToolActivitySectionTest {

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
}
