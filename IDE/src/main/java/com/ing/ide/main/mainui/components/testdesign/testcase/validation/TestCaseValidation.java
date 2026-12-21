package com.ing.ide.main.mainui.components.testdesign.testcase.validation;

import com.ing.datalib.component.Project;
import com.ing.datalib.component.ReusableRef;
import com.ing.datalib.component.Scenario;
import com.ing.datalib.component.TestCase;
import com.ing.datalib.component.TestStep;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;

/**
 * Central, view-agnostic validation helper that reuses the per-column cell
 * renderers to determine whether a {@link TestStep}, {@link TestCase} or
 * {@link Scenario} contains an IDE-level validation error (red marker).
 *
 * <p>This lets non-table consumers (e.g. the project/reusable trees) flag a
 * test case or scenario in red whenever any of its steps would be marked in
 * red in the test-case editor. It also propagates errors through reusable
 * references: a test case that invokes a reusable which itself has validation
 * errors is reported as having an error, and the invoking {@code Execute} step
 * is marked in red by {@link ObjectRenderer}/{@link ActionRenderer}.</p>
 *
 * <p>Test-case steps are loaded lazily (only when a test case is opened), so a
 * freshly imported project has no in-memory steps for the bulk of its test
 * cases. {@link #validateAllAsync(Project, Runnable)} performs a one-time
 * background pass that force-loads every test case, computes its validation
 * state and caches it, so the trees can be coloured immediately after a project
 * is opened without the user having to open each test case manually.</p>
 *
 * <p>The renderer instances are held per-thread so the background pass and the
 * Event Dispatch Thread never share the mutable renderer state.</p>
 */
public final class TestCaseValidation {
    private static final ThreadLocal<ObjectRenderer> OBJECT_RENDERER = ThreadLocal.withInitial(
        ObjectRenderer::new
    );
    private static final ThreadLocal<ActionRenderer> ACTION_RENDERER = ThreadLocal.withInitial(
        ActionRenderer::new
    );
    private static final ThreadLocal<InputRenderer> INPUT_RENDERER = ThreadLocal.withInitial(
        InputRenderer::new
    );
    private static final ThreadLocal<ReferenceRenderer> REFERENCE_RENDERER = ThreadLocal.withInitial(
        ReferenceRenderer::new
    );
    private static final ThreadLocal<ConditionRenderer> CONDITION_RENDERER = ThreadLocal.withInitial(
        ConditionRenderer::new
    );

    /**
     * Cached validation state per test case. Populated by the background pass
     * ({@link #validateAllAsync}) and refreshed lazily whenever a loaded test
     * case is re-evaluated. Used to colour test cases that have not been opened
     * (and therefore have no in-memory steps to validate on demand), and to keep
     * tree repaints cheap for loaded ones: an entry is reused while the test
     * case's step content and the error state of the reusables it invokes are
     * unchanged.
     */
    private static final Map<TestCase, Entry> CACHE = new ConcurrentHashMap<>();

    /**
     * How long a cached result of a loaded test case is trusted. Edits to the test case itself and
     * to the reusables it calls are detected immediately; this bounds how long changes that are
     * not part of the cache key (Object Repository, Test Data, content of a called reusable) can
     * go unnoticed by the tree colouring.
     */
    private static final long MAX_AGE_NANOS = TimeUnit.SECONDS.toNanos(10);

    /**
     * Guards against infinite recursion when reusable references form a cycle.
     * Holds the set of test cases currently being evaluated on this thread.
     */
    private static final ThreadLocal<Set<TestCase>> VISITING = ThreadLocal.withInitial(
        HashSet::new
    );

    /**
     * Immutable validation result of a test case together with what it was
     * computed from, so it can be reused without re-validating every step.
     */
    private static final class Entry {
        private final long computedAt = System.nanoTime();
        private final long fingerprint;
        private final boolean error;
        private final List<TestCase> reusableTargets;
        private final List<TestCase> dependencies;
        private final List<Boolean> dependencyErrors;

        private Entry(
            long fingerprint,
            boolean error,
            List<TestCase> reusableTargets,
            List<TestCase> dependencies,
            List<Boolean> dependencyErrors
        ) {
            this.fingerprint = fingerprint;
            this.error = error;
            this.reusableTargets = reusableTargets;
            this.dependencies = dependencies;
            this.dependencyErrors = dependencyErrors;
        }

        private boolean isFresh() {
            return System.nanoTime() - computedAt < MAX_AGE_NANOS;
        }

        private boolean dependenciesUnchanged() {
            for (int i = 0; i < dependencies.size(); i++) {
                if (evaluate(dependencies.get(i), true) != dependencyErrors.get(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    private TestCaseValidation() {}

    /**
     * @param testCase the test case to inspect (may be {@code null})
     * @return {@code true} if any of its steps shows a validation error, or if
     *         it invokes a reusable that itself has a validation error
     */
    public static boolean hasError(TestCase testCase) {
        return testCase != null && evaluate(testCase, false);
    }

    /**
     * @param scenario the scenario to inspect (may be {@code null})
     * @return {@code true} if any contained test case has a validation error
     */
    public static boolean hasError(Scenario scenario) {
        if (scenario == null) {
            return false;
        }
        for (TestCase testCase : scenario.getTestCases()) {
            if (hasError(testCase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reports whether the reusable test case referenced by the given step has a
     * validation error. Used by the cell renderers to mark the invoking
     * {@code Execute} step in red.
     *
     * @param step the reusable-invoking step
     * @return {@code true} if the referenced reusable has a validation error
     */
    public static boolean reusableHasError(TestStep step) {
        TestCase reusable = resolveReusable(step);
        return reusable != null && evaluate(reusable, true);
    }

    /**
     * Runs a one-time validation pass over every test case (reusable components
     * first, then the test plan) on a background daemon thread, force-loading
     * each test case's steps and caching its validation state. The supplied
     * {@code onDone} callback is invoked on the Event Dispatch Thread once the
     * pass completes, typically to repaint the trees.
     *
     * @param project the project to validate (may be {@code null})
     * @param onDone  callback run on the EDT after validation completes
     */
    public static void validateAllAsync(Project project, Runnable onDone) {
        Thread worker = new Thread(
            () -> {
                try {
                    if (project != null) {
                        // Reusables first so test-plan references hit the cache.
                        for (Scenario scenario : project.getReusableScenarios()) {
                            for (TestCase testCase : scenario.getTestCases()) {
                                evaluate(testCase, true);
                            }
                        }
                        for (Scenario scenario : project.getScenarios()) {
                            for (TestCase testCase : scenario.getTestCases()) {
                                evaluate(testCase, true);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Validation is best-effort; never fail project loading.
                } finally {
                    if (onDone != null) {
                        SwingUtilities.invokeLater(onDone);
                    }
                }
            },
            "tc-validation"
        );
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Clears the cached validation state for all test cases. Call before a full
     * re-validation pass (e.g. when the project is reloaded).
     */
    public static void clearCache() {
        CACHE.clear();
    }

    /**
     * Returns the validation state of a test case, reusing the cached result
     * when neither the test case's steps nor the reusables it invokes changed.
     *
     * @param testCase the test case to evaluate
     * @param force    when {@code true}, the test case's steps are loaded from
     *                 disk if not already in memory (used for test cases the
     *                 user has not opened)
     * @return {@code true} if the test case has a validation error
     */
    private static boolean evaluate(TestCase testCase, boolean force) {
        Set<TestCase> visiting = VISITING.get();
        if (!visiting.add(testCase)) {
            // Already being evaluated higher up the stack -> reusable cycle.
            return false;
        }
        try {
            if (force && testCase.getTestSteps().isEmpty()) {
                // Serialize loading per test case so the background pass and the
                // EDT cannot double-load the same steps.
                synchronized (testCase) {
                    if (testCase.getTestSteps().isEmpty()) {
                        testCase.loadTestCaseTableModel();
                    }
                }
            }
            Entry cached = CACHE.get(testCase);
            if (testCase.getTestSteps().isEmpty()) {
                // Not loaded: only the value from the background pass is available.
                return cached != null && cached.error;
            }
            long fingerprint = fingerprint(testCase);
            if (
                cached != null &&
                cached.isFresh() &&
                cached.fingerprint == fingerprint &&
                cached.reusableTargets.equals(reusableTargets(testCase)) &&
                cached.dependenciesUnchanged()
            ) {
                return cached.error;
            }
            return compute(testCase, fingerprint);
        } finally {
            visiting.remove(testCase);
        }
    }

    private static boolean compute(TestCase testCase, long fingerprint) {
        boolean error = false;
        Set<TestCase> dependencies = new LinkedHashSet<>();
        for (TestStep step : testCase.getTestSteps()) {
            TestCase reusable = resolveReusable(step);
            if (reusable != null) {
                dependencies.add(reusable);
            }
            if (stepHasError(step)) {
                error = true;
                break;
            }
        }
        List<Boolean> dependencyErrors = new ArrayList<>(dependencies.size());
        for (TestCase dependency : dependencies) {
            dependencyErrors.add(evaluate(dependency, true));
        }
        CACHE.put(
            testCase,
            new Entry(
                fingerprint,
                error,
                reusableTargets(testCase),
                new ArrayList<>(dependencies),
                dependencyErrors
            )
        );
        return error;
    }

    /**
     * Resolves, for every reusable (Execute) step of the test case, which project and shared test
     * cases it currently points to ({@code null} when missing). Creating, deleting or renaming a
     * user intent changes this list even though the calling steps themselves are untouched, so it
     * is compared on every cache hit.
     */
    private static List<TestCase> reusableTargets(TestCase testCase) {
        List<TestCase> targets = new ArrayList<>();
        for (TestStep step : testCase.getTestSteps()) {
            if (!step.isReusableStep()) {
                continue;
            }
            ReusableRef ref;
            try {
                ref = step.getEffectiveReusableRef();
            } catch (IllegalArgumentException ex) {
                ref = null;
            }
            if (ref == null) {
                targets.add(null);
                targets.add(null);
                continue;
            }
            Project project = step.getProject();
            boolean unscoped = ref.getScope() == ReusableRef.Scope.UNSCOPED;
            targets.add(
                unscoped || ref.getScope() == ReusableRef.Scope.PROJECT
                    ? findTestCase(project.getReusableScenarioByName(ref.getScenarioName()), ref)
                    : null
            );
            targets.add(
                unscoped || ref.getScope() == ReusableRef.Scope.SHARED
                    ? findTestCase(
                        project.getSharedReusableScenarioByName(ref.getScenarioName()),
                        ref
                    )
                    : null
            );
        }
        return targets;
    }

    private static TestCase findTestCase(Scenario scenario, ReusableRef ref) {
        return scenario == null ? null : scenario.getTestCaseByName(ref.getTestCaseName());
    }

    /**
     * Cheap content hash of a test case's steps (String hash codes are cached),
     * used to detect edits without re-running validation.
     */
    private static long fingerprint(TestCase testCase) {
        long hash = 1125899906845793L;
        List<TestStep> steps = testCase.getTestSteps();
        hash = 31 * hash + steps.size();
        for (TestStep step : steps) {
            for (String value : step.getStepDetails()) {
                hash = 31 * hash + (value == null ? 0 : value.hashCode());
            }
            hash = 31 * hash + (step.isNewlyRecorded() ? 1 : 0);
        }
        return hash;
    }

    private static boolean stepHasError(TestStep step) {
        if (step.isCommented()) {
            return false;
        }
        return (
            OBJECT_RENDERER.get().hasError(step) ||
            ACTION_RENDERER.get().hasError(step) ||
            INPUT_RENDERER.get().hasError(step) ||
            REFERENCE_RENDERER.get().hasError(step) ||
            CONDITION_RENDERER.get().hasError(step)
        );
    }

    private static TestCase resolveReusable(TestStep step) {
        if (step == null || !step.isReusableStep()) {
            return null;
        }
        String[] data = step.getReusableData();
        if (data == null || data.length < 2) {
            return null;
        }
        Scenario scenario = step.getProject().getReusableScenarioByName(data[0]);
        return scenario != null ? scenario.getTestCaseByName(data[1]) : null;
    }
}
