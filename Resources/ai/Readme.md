# INGenious AI assets

These files ship with the INGenious distributable so that **any** AI assistant
working against an INGenious project follows the same authoring conventions the
engine enforces.

You normally do **not** need them:

* The **INGenious IDE AI assistant** and the **`ingenious ai` REPL** embed the
  conventions automatically.
* Any **MCP client** (VS Code, Claude Desktop, Cursor, ...) connected to
  `ingenious server mcp` receives the conventions automatically through the
  MCP `initialize.instructions` handshake, and can read the full reference at
  the `ingenious://docs/conventions` resource.

Use these copies only for AI tooling that is **not** connected to the MCP
server:

| File | Use it for |
|---|---|
| `INGenious.skill.md` | Drop into a skills folder (e.g. `.github/skills/ingenious-authoring/SKILL.md`) for skill-capable agents. |
| `copilot-instructions.md` | Append to your repository's `.github/copilot-instructions.md` (or equivalent custom-instructions file). |
| `skills/` | Task-specific, **tool-first** skills (browser tests, API tests, UI migration, plugin creation, customization detection) that orchestrate the `ingenious_*` MCP tools. See `skills/README.md`. |

> These files mirror `com.ing.engine.mcp.ConventionCatalog` — the single source
> of truth also used by the write tools and `ingenious_testcase_validate`.
> If you change conventions, change the catalog first.

## Inspecting AI tool activity

INGenie and the `ingenious ai` CLI group each AI turn's tool calls under
**Tool Activity**, collapsed by default. The header shows the tool count and
running, completed, or failed status. The final AI answer remains separate.

Inside it, tool calls are grouped into collapsible workflow sections: Project,
Browser Discovery, Object Repository, Actions, Test Design, Test Data,
Execution, Reports, and Other. Sections appear in order of first use and are
collapsed by default (`>`; `v` when expanded). Each section has its own tool
count and status. Expanding a section shows one compact row per invocation, with
its status at the end:

```text
Tool Activity (5 tools) ✓
  > Project (1 tool) ✓
  > Object Repository (1 tool) ✓
  v Test Design (2 tools) ✓
    ├── testcase_list ✓
    └── testcase_create ✓
  > Actions (1 tool) ✓
```

* **INGenie:** click the Tool Activity header or a section header (or focus it and
  press Enter/Space) to expand or collapse it. Select a tool row to inspect its
  execution details.
* **CLI:** while tools execute, a compact live summary shows the tool count and
  status. After the response, **`/expand-tool-activity`** cycles the latest turn:
  collapsed → sections → all tools.
  **`/expand-tool-activity <section>`** (e.g. `/expand-tool-activity browser`,
  `/expand-tool-activity test data`) expands or collapses one section, and
  **`/expand-tool-activity details`** shows arguments and results.
  **`/tools [category]`** lists the available tool catalog;
  `/tools run <tool> [json]` invokes a tool directly.

Approval and attended-checkpoint prompts stay outside the collapsed section.
Terminals without cursor support show plain progress and a final compact summary;
the latest tool details remain available through `/expand-tool-activity`.
