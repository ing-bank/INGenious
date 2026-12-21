package com.ing.ide.main.mainui.components.testdesign.testcase.validation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import com.ing.datalib.component.Project;
import com.ing.datalib.component.Scenario;
import com.ing.datalib.component.TestCase;
import com.ing.datalib.component.TestStep;
import com.ing.datalib.or.ObjectRepository;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/**
 * Tests that the cached validation state used by the Test Plan tree always follows edits of a
 * loaded test case, without any explicit cache invalidation.
 */
public class TestCaseValidationTest {
    private TestCase testCase;
    private TestStep step;
    private Project project;

    @BeforeMethod
    public void setUp() {
        TestCaseValidation.clearCache();
        Scenario scenario = mock(Scenario.class);
        project = mock(Project.class);
        when(project.getObjectRepository()).thenReturn(mock(ObjectRepository.class));
        when(scenario.getProject()).thenReturn(project);
        testCase = new TestCase(scenario, "tc");
        step = testCase.addNewStep();
    }

    @Test
    public void pristineStepHasNoError() {
        assertFalse(TestCaseValidation.hasError(testCase));
    }

    @Test
    public void editedStepIsRevalidated() {
        assertFalse(TestCaseValidation.hasError(testCase));

        // An action without an object is a validation error.
        step.setAction("someAction");
        assertTrue(TestCaseValidation.hasError(testCase));
        assertTrue(TestCaseValidation.hasError(testCase));

        step.setAction("");
        assertFalse(TestCaseValidation.hasError(testCase));
    }

    @Test
    public void addedStepIsRevalidated() {
        assertFalse(TestCaseValidation.hasError(testCase));

        testCase.addNewStep().setAction("someAction");

        assertTrue(TestCaseValidation.hasError(testCase));
    }

    @Test
    public void callerFollowsCreationDeletionAndRenameOfReusable() {
        step.setObject("Execute");
        step.setAction("Login:Valid");
        step.setReference("[Project]");

        // Reusable does not exist yet -> caller is flagged.
        assertTrue(TestCaseValidation.hasError(testCase));

        // Reusable gets created; the caller's steps are untouched.
        Scenario login = mock(Scenario.class);
        when(login.getProject()).thenReturn(project);
        TestCase valid = new TestCase(login, "Valid");
        valid.addNewStep();
        when(login.getTestCaseByName("Valid")).thenReturn(valid);
        when(project.getReusableScenarioByName("Login")).thenReturn(login);
        assertFalse(TestCaseValidation.hasError(testCase));

        // Reusable gets renamed/deleted -> caller is flagged again.
        when(project.getReusableScenarioByName("Login")).thenReturn(null);
        assertTrue(TestCaseValidation.hasError(testCase));
    }
}
