package com.ing.engine.aicli.ui;

import com.ing.engine.aicli.ai.ToolActivitySection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jline.terminal.Terminal;

/**
 * A turn's tool activity, collapsed by default and grouped into collapsible workflow
 * sections. While running, a compact live summary is shown; after the turn,
 * {@code /expand-tool-activity} cycles collapsed, sections, and all tools.
 */
public final class ToolActivityView implements AutoCloseable {
    private static final String SECTION_INDENT = "  ";
    private static final String CALL_INDENT = "    ";

    private static final class Call {
        final String name;
        final String args;
        final ToolActivitySection section;
        String result;
        Boolean success;

        Call(String name, String args) {
            this.name = name;
            this.args = args;
            this.section = ToolActivitySection.of(name);
        }
    }

    private final Theme theme;
    private final Terminal terminal;
    private final Map<String, Call> calls = new LinkedHashMap<>();
    private final Set<ToolActivitySection> openSections = EnumSet.noneOf(ToolActivitySection.class);
    private final boolean interactive;
    private boolean expanded;
    private boolean visible;
    private boolean closed;
    private boolean plainStarted;
    private int renderedLines;

    /**
     * Creates an activity view using existing terminal colours.
     *
     * @param theme terminal styling
     * @param terminal terminal used for live redraws, or null for plain output
     */
    public ToolActivityView(Theme theme, Terminal terminal) {
        this.theme = theme;
        this.terminal = terminal;
        this.interactive = terminal != null && !terminal.getType().startsWith("dumb");
    }

    /**
     * Records a running call, keyed by invocation id rather than tool name.
     *
     * @param id invocation id
     * @param name tool name
     * @param args execution arguments
     */
    public synchronized void start(String id, String name, String args) {
        if (closed) {
            return;
        }
        calls.put(id, new Call(name, args));
        redraw();
    }

    /**
     * Resolves a call, retaining its result for expanded inspection.
     *
     * @param id invocation id
     * @param name tool name
     * @param success whether execution succeeded
     * @param result execution details
     */
    public synchronized void complete(String id, String name, boolean success, String result) {
        if (closed) {
            return;
        }
        Call call = calls.computeIfAbsent(id, key -> new Call(name, ""));
        call.success = success;
        call.result = result;
        redraw();
    }

    /**
     * Returns whether this turn contains any tool calls.
     *
     * @return true when there are recorded calls
     */
    public synchronized boolean hasCalls() {
        return !calls.isEmpty();
    }

    /**
     * Cycles the view without discarding invocation details: collapsed, then the
     * section summaries, then every section opened, then collapsed again.
     */
    public synchronized void toggle() {
        Set<ToolActivitySection> present = sections().keySet();
        if (!expanded) {
            expanded = true;
            openSections.clear();
        } else if (!openSections.containsAll(present)) {
            openSections.addAll(present);
        } else {
            expanded = false;
            openSections.clear();
        }
        redraw();
    }

    /**
     * Toggles one workflow section, matched case-insensitively by label prefix
     * ({@code browser}, {@code test data}).
     *
     * @param name section name typed by the user
     * @return false when no recorded section matches
     */
    public synchronized boolean toggleSection(String name) {
        String wanted = name.replace(" ", "").toLowerCase(Locale.ROOT);
        for (ToolActivitySection section : sections().keySet()) {
            String label = section.label().replace(" ", "").toLowerCase(Locale.ROOT);
            if (!wanted.isEmpty() && label.startsWith(wanted)) {
                expanded = true;
                if (!openSections.remove(section)) {
                    openSections.add(section);
                }
                redraw();
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the labels of the sections recorded so far, in order of first use.
     *
     * @return section labels
     */
    public synchronized List<String> sectionLabels() {
        return sections().keySet().stream().map(ToolActivitySection::label).toList();
    }

    /** Cycles and prints the latest activity, for {@code /expand-tool-activity}. */
    public synchronized void inspect() {
        toggle();
        print();
    }

    /**
     * Toggles one section and prints the activity, for {@code /expand-tool-activity <section>}.
     *
     * @param name section name typed by the user
     * @return false when no recorded section matches
     */
    public synchronized boolean inspectSection(String name) {
        if (!toggleSection(name)) {
            return false;
        }
        print();
        return true;
    }

    private void print() {
        for (String line : lines()) {
            System.out.println(line);
        }
    }

    /** Prints execution details on demand without expanding them in the live tree. */
    public synchronized void inspectDetails() {
        expanded = true;
        for (String line : lines(true)) {
            System.out.println(line);
        }
    }

    /** Starts or restores live rendering. */
    public synchronized void resume() {
        if (closed) {
            return;
        }
        visible = true;
        redraw();
    }

    /** Removes live rows before other terminal output such as approval prompts. */
    public synchronized void pause() {
        erase();
        visible = false;
    }

    /** Finalizes the section and prints its collapsed summary. */
    @Override
    public void close() {
        synchronized (this) {
            pause();
            if (closed) {
                return;
            }
            closed = true;
            for (Call call : calls.values()) {
                if (call.success == null) {
                    call.success = false;
                    call.result = "Interrupted";
                }
            }
            if (!calls.isEmpty()) {
                for (String line : lines()) {
                    System.out.println(line);
                }
            }
        }
    }

    private void redraw() {
        if (!visible || calls.isEmpty()) {
            return;
        }
        if (!interactive) {
            if (!plainStarted) {
                System.out.println(lines().get(0));
                plainStarted = true;
            }
            return;
        }
        erase();
        List<String> lines = lines();
        int limit = Math.max(1, terminal.getHeight() - 2);
        List<String> display = new ArrayList<>();
        int width = Math.max(20, terminal.getWidth() - 1);
        for (String line : lines) {
            display.addAll(Panels.wrap(line, width));
        }
        if (display.size() > limit) {
            display = new ArrayList<>(display.subList(0, limit));
            if (limit > 1) {
                display.set(limit - 1, theme.dim("  ... /expand-tool-activity for all"));
            }
        }
        for (String line : display) {
            terminal.writer().println(line);
        }
        renderedLines = display.size();
        terminal.flush();
    }

    private void erase() {
        if (renderedLines > 0) {
            terminal.writer().print("\u001b[" + renderedLines + "A\r\u001b[J");
            terminal.flush();
            renderedLines = 0;
        }
    }

    /**
     * Returns the summary and, when expanded, the workflow sections; open sections list
     * their tool names and statuses as a compact tree.
     *
     * @return formatted activity lines
     */
    public synchronized List<String> lines() {
        return lines(false);
    }

    private List<String> lines(boolean includeDetails) {
        List<String> lines = new ArrayList<>();
        lines.add(
            (expanded ? "v " : "> ") +
            theme.bold("Tool Activity") +
            " " +
            countAndStatus(calls.values()) +
            theme.dim("  [/expand-tool-activity]")
        );
        if (!expanded) {
            return lines;
        }
        Map<ToolActivitySection, List<Call>> groups = sections();
        for (Map.Entry<ToolActivitySection, List<Call>> group : groups.entrySet()) {
            boolean open = includeDetails || openSections.contains(group.getKey());
            lines.add(
                SECTION_INDENT +
                (open ? "v " : "> ") +
                theme.bold(group.getKey().label()) +
                " " +
                countAndStatus(group.getValue())
            );
            if (open) {
                addCalls(lines, group.getValue(), CALL_INDENT, includeDetails);
            }
        }
        return lines;
    }

    private void addCalls(
        List<String> lines,
        List<Call> group,
        String indent,
        boolean includeDetails
    ) {
        int index = 0;
        for (Call call : group) {
            boolean last = ++index == group.size();
            lines.add(
                theme.dim(indent + branch(last)) +
                theme.bold(singleLine(call.name)) +
                " " +
                mark(call)
            );
            if (includeDetails) {
                String detailIndent = indent + (last ? "    " : "\u2502   ");
                if (call.args != null && !call.args.isBlank()) {
                    lines.add(theme.dim(detailIndent + singleLine(call.args)));
                }
                if (call.result != null && !call.result.isBlank()) {
                    for (String line : call.result.split("\\R")) {
                        lines.add(theme.dim(detailIndent + singleLine(line)));
                    }
                }
            }
        }
    }

    private Map<ToolActivitySection, List<Call>> sections() {
        Map<ToolActivitySection, List<Call>> groups = new LinkedHashMap<>();
        for (Call call : calls.values()) {
            groups.computeIfAbsent(call.section, key -> new ArrayList<>()).add(call);
        }
        return groups;
    }

    private String countAndStatus(Collection<Call> group) {
        long running = group.stream().filter(call -> call.success == null).count();
        long failed = group.stream().filter(call -> Boolean.FALSE.equals(call.success)).count();
        String status;
        if (running > 0) {
            status =
                theme.purple(Theme.DOT) +
                " " +
                running +
                " running" +
                (failed > 0 ? ", " + theme.red(Theme.CROSS) + " " + failed + " failed" : "");
        } else if (failed > 0) {
            status = theme.red(Theme.CROSS) + " " + failed + " failed";
        } else {
            status = theme.green(Theme.CHECK);
        }
        return "(" + group.size() + (group.size() == 1 ? " tool) " : " tools) ") + status;
    }

    private String mark(Call call) {
        if (call.success == null) {
            return theme.purple(Theme.DOT);
        }
        return call.success ? theme.green(Theme.CHECK) : theme.red(Theme.CROSS);
    }

    private static String branch(boolean last) {
        return last ? "\u2514\u2500\u2500 " : "\u251c\u2500\u2500 ";
    }

    private static String singleLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ");
    }
}
