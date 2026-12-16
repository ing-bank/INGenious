---
doc_id: DD-JDK26COMPAT-2026-001
title: "Enable Compatibility on Java 26 or higher"
application_component: "IDE Desktop App — Execution Console & AI Copilot Chat (JavaFX WebView / Swing views)"
status: Draft
change_type: enhancement
dev_branch: null
feature_branch: task/compatability-java26
release_branch: release/feb2027
release_status: in_feature_branch
released_in: null
supersedes: null
superseded_by: null
superseded_date: null
version: "1.0"
author: "Julie Ann Ayap"
reviewers: []
date_created: 2026-12-03
last_updated: 2026-12-03
related_tickets: ""
related_pr: null
related_commits:
  - ad770193 "feat: Implement ConsoleSwingView for pure-Swing execution console"
implemented_in: null
---

# Design & Requirement Document — Enable Compatibility on Java 26 or higher

> **Note on `application_component`, `feature_branch`/`release_branch`, and RTM codes**: this
> repo's `docs/design-docs/` only has two prior docs so far, both for an unrelated component
> (Test Data Management), so there is no existing IDE-area doc to match a component-name
> convention against — the value above is this agent's best read of the RTM Masterlist naming
> style from the changed file paths (`IDE/.../utils`, `IDE/.../aichat`), not a confirmed RTM
> entry. Likewise, `task/compatability-java26` carries a single commit so far with no separate
> dev-branch history and no confirmed feature-accumulator branch; it's recorded here as the
> `feature_branch` (so `release_status: in_feature_branch` is internally consistent) per this
> task's explicit instruction to use a feature-branch-tier `release_status` — but this is a
> judgment call, not a confirmed git-flow position. See Open Questions (§11) for all three.

## 1. Context

The IDE's live execution **Console** (`ConsoleWebView`) and its **AI Copilot chat transcript**
(`ChatWebView`) are both built on an embedded JavaFX `WebView` (hosted in a Swing `JFXPanel`) so
they can render styled HTML — colored status pills, markdown, summary cards, a clickable report
link — consistently on Windows and Mac, which plain Swing look-and-feel text components can't do.
Both push live updates (one log line, one streamed AI token, etc.) into that page by calling
`WebEngine.executeScript(...)` from Java, marshalled onto the JavaFX application thread via
`Platform.runLater`.

Starting with **JDK 26**, that call path crashes the JVM: `WebEngine.executeScript` SIGSEGVs in
`jni_GetStaticFieldID`, inside JavaFX WebKit's Java-to-JavaScript bridge, the first time a script
is executed. Per `WebViewCompat`'s javadoc and the CHANGELOG entry accompanying this change, the
crash was reproduced independent of INGenious's own code, across JavaFX 17.0.14 through 27.0.1 —
i.e. it is a JDK 26 / JavaFX-WebKit interop bug, not something an INGenious-side JavaFX version
bump can route around. Loading a page, letting it run its own JavaScript, and **page-to-Java**
callbacks (the console's "open report" `alert()` handler) are unaffected — only the **Java-to-page
`executeScript` push** direction crashes.

Before this change:
- The Engine module's Maven compiler `<release>` was pinned to `11`, while other parts of the
  build already assumed Java 17 was available (JavaFX 17, etc.) — the stated minimum was
  inconsistent with what the code actually required.
- CI (`.github/workflows/maven.yml`) only built/tested on JDK 17 (the main `build` job) and JDK 11
  (the `security-scan` job); JDK 26 compatibility was completely unverified, and the IDE would
  have crashed as soon as someone launched it on JDK 26.
- `jacoco-maven-plugin` was pinned to `0.8.12`, which cannot instrument JDK 26 class files
  (`Unsupported class file major version 70`) — this silently dropped coverage for the affected
  classes rather than failing the build, so the gap would not have been visible from a red CI run.

This change keeps the WebView-based Console and Chat (same HTML/CSS/behavior) on every supported
JDK, adds a non-`executeScript` delivery path for JDK 26+, and falls back to a pure-Swing view
only if the WebView route genuinely cannot be used. It also raises the stated minimum supported
Java version from 11 to 17 (compiled bytecode target is still 17 — this is a floor-raise, not a
target-raise) and extends CI to verify JDK 17, 21, and 26.

## 2. Scope

**In scope**
- Detecting whether `WebEngine.executeScript` is safe to call, based on the running JDK's feature
  version (`WebViewCompat.isScriptingSafe()`), with a system-property override for either
  direction (`-Dingenious.webview.scripting=true|false`).
- A non-`executeScript` way to push script updates into the same WebView page on JDK 26+
  (`LocalScriptBridge`): an in-process, loopback-only HTTP server under an unguessable token path
  that serves the page and lets it poll for queued scripts and `eval` them itself.
- Wiring that bridge into both `ConsoleWebView` and `ChatWebView` so the served HTML/CSS/JS is
  identical whether loaded via `engine.loadContent(...)` (JDK 17–25, `executeScript` path) or via
  `engine.load(bridge.getUrl())` (JDK 26+, bridge path).
- A pure-Swing fallback (`ConsoleSwingView`, `ChatSwingView`) for when even the WebView/bridge
  construction fails, or when explicitly forced via `-Dingenious.console.swing=true` /
  `-Dingenious.chat.swing=true`.
- New `ConsoleView` / `ChatView` interfaces with a `create()` factory that picks WebView-or-Swing
  at construction time, so callers (`ConsolePanel`, `AICopilotUI`, `AICopilot`, `Main`) no longer
  hard-code `ConsoleWebView`/`ChatWebView`.
- `FXDashBoard`'s history-reload workaround (`executeScript("setTimeout(100);location.reload(true);")`)
  switched to `WebEngine.reload()` when scripting is unsafe.
- Build/CI updates: `jacoco-maven-plugin` → `0.8.16`; `Resources/Engine/pom.xml` compiler
  `<release>` `11` → `17`; `Resources/Readme.md` software requirement updated to "Java 17 or
  above"; `.github/workflows/maven.yml` `build` job matrixed over JDK `17`, `21`, `26`;
  `security-scan` job moved from JDK 11 to JDK 17.

**Out of scope / non-goals**
- Fixing the underlying JDK 26 / JavaFX-WebKit bug upstream, or tracking when it's fixed (the
  `OVERRIDE_PROPERTY` escape hatch exists so operators can re-enable `executeScript` once it is,
  without a code change).
- Upgrading or replacing the embedded JavaFX WebView engine itself — out of scope because the
  CHANGELOG states the crash was confirmed to reproduce across JavaFX 17.0.14 through 27.0.1, so
  no available JavaFX version avoids it.
- Raising the compiled bytecode target above 17 — the minimum supported floor moved from 11 to
  17, but artifacts are still compiled for and run on 17 through 26.
- Pixel-level / screenshot visual regression testing of the bridge-rendered page versus the
  `executeScript`-rendered one (called out as a known gap below — verified "by construction",
  same HTML/CSS/JS, not pixel-by-pixel).
- A full manual, human-driven IDE session on JDK 26 (real test-case run + AI chat + dashboard
  refresh together) — noted as not yet done in the CHANGELOG; the dashboard-refresh change in
  particular is called out there as untested.

## 3. Requirements

| REQ ID | Requirement | Acceptance Criteria |
|---|---|---|
| REQ-001 | The IDE must not crash the JVM on JDK 26+ when the Console or AI Copilot Chat streams live output. | Launching the IDE on JDK 26, running a test case and using AI Copilot, produces live console/chat output with no JVM crash. |
| REQ-002 | The WebView-rendered Console/Chat must look and behave identically whether driven via `executeScript` (JDK 17–25) or via the `LocalScriptBridge` polling page (JDK 26+). | Same `baseHtml()`/CSS/JS is served either way; `WebViewCompatTest`/`LocalScriptBridgeTest` and manual verification confirm identical queued-script delivery and page behavior. |
| REQ-003 | The pure-Swing views are used only when the WebView route cannot be used at all, or is explicitly forced off. | `ConsoleSwingView`/`ChatSwingView` are only constructed when `ConsoleWebView()`/`ChatWebView()` throws a `RuntimeException` (e.g. bridge bind failure) or when `-Dingenious.console.swing=true` / `-Dingenious.chat.swing=true` is set. |
| REQ-004 | CI must validate the build and full test suite across the whole supported JDK range. | `.github/workflows/maven.yml` `build` job's JDK `17`/`21`/`26` matrix is green. |
| REQ-005 | Coverage tooling must correctly instrument JDK-26-compiled/executed test classes. | `jacoco-maven-plugin` `0.8.16` runs with no "Unsupported class file major version" errors; coverage is reported for all classes under a JDK 26 run. |
| REQ-006 | The documented minimum supported Java version is 17 (compiled bytecode target unchanged). | `Resources/Engine/pom.xml` compiler `<release>` is `17`; `Resources/Readme.md` states "Java 17 or above". |
| REQ-007 | The JDK-based scripting-safety decision must be overridable without a rebuild. | `-Dingenious.webview.scripting=true\|false` overrides `WebViewCompat.isScriptingSafe()`'s JDK-feature-version check in either direction. |

## 4. Rationale / Design Decisions

> The alternatives/trade-offs below are drawn from `WebViewCompat`'s own javadoc and the
> CHANGELOG entry committed alongside this change (both written by the implementing developer),
> not from a live interview conducted in this documentation session. Where the code/CHANGELOG is
> explicit about an alternative and why it was rejected, that's stated as a decision below. Where
> it is not explicit (e.g. "why a polling HTTP bridge rather than long-polling/SSE/WebSocket, or
> dropping JavaFX for a different embedded browser engine entirely"), it is left unanswered here
> and listed as an open question in §11 rather than guessed.

**Decision: keep the WebView-based Console/Chat design on every JDK, with a non-`executeScript`
delivery path on JDK 26+, instead of permanently downgrading to the Swing views.**
- *Alternative considered and rejected — always use Swing views*: the CHANGELOG explicitly frames
  the goal as keeping "the same design on every JDK" (styled pills, markdown, summary cards,
  clickable report link), with `ConsoleSwingView`/`ChatSwingView` documented as a fallback "only
  as a fallback if the bridge cannot start, or when forced". The Swing views exist and are
  feature-complete, but are intentionally not the default on JDK 26+, since the WebView look was
  judged worth preserving rather than accepting Swing's simpler styling (its own doc comment notes
  "Styling is deliberately simpler than the WebView version") everywhere as soon as a user is on a
  newer JDK.

**Decision: don't try to fix this by upgrading JavaFX.**
- *Alternative considered and rejected — bump the JavaFX dependency*: per `WebViewCompat`'s
  javadoc, the crash "reproduces with JavaFX 17 through 27, so it cannot be fixed by upgrading
  JavaFX." This was verified (not assumed) before choosing the bridge approach.

**Decision: `LocalScriptBridge` — an in-process, loopback-bound HTTP server under an unguessable
per-instance token path, with the page polling it and `eval`-ing scripts itself, rather than
Java pushing script text via `executeScript`.**
- This sidesteps the crashing call entirely: the direction that crashes is Java-to-page
  (`executeScript`); page-to-Java (`alert` callbacks, e.g. the console's "open report" link) was
  already confirmed unaffected and is left unchanged on every JDK.
- Binding to the loopback interface (`InetAddress.getLoopbackAddress()`) and serving under a
  `UUID`-derived path (`basePath = "/" + UUID.randomUUID()`) keeps the bridge private to the
  local process/machine rather than reachable from the network or guessable by another local
  process — stated directly in the class's javadoc.
- *Not explicitly confirmed (see §11)*: why a 100ms-interval polling page rather than long-polling,
  Server-Sent Events, or a WebSocket; why an in-process `HttpServer` rather than some other local
  IPC mechanism.

**Decision: streaming `updateAssistant(...)` calls are coalesced in the bridge's queue (a newer
pending update replaces the older one) rather than queuing every token individually.**
- Each `updateAssistant(...)` call already carries the full accumulated text so far (not a diff),
  so only the latest pending one needs to reach the page; this keeps the queue bounded during
  fast token streaming instead of growing with every token. (Read directly from
  `LocalScriptBridge.post`'s coalescing logic and its accompanying doc comment — not inferred.)

**Decision: raise the floor to Java 17, not higher.**
- The CHANGELOG states this explicitly: "The minimum supported Java version is unchanged at 17
  and bytecode is still compiled for 17, so the same artifacts run on every JDK in that range."
  The Engine module's compiler `<release>` was out of step at `11` and is corrected to match the
  already-assumed `17` floor used elsewhere in the build (JavaFX 17, etc.) — not a separate new
  decision to standardize on a higher target.

**Decision: both a JDK-based override (`-Dingenious.webview.scripting`) and per-view force flags
(`-Dingenious.console.swing`, `-Dingenious.chat.swing`) exist as separate escape hatches.**
- The JDK-based check can be wrong in either direction (e.g. the upstream bug gets fixed on a
  later JDK 26.x patch, or a future JDK regresses in some *other* way) — the override lets that be
  corrected with a system property instead of a code change/rebuild.
- The force-Swing flags are a separate, coarser escape hatch for support/debugging — forcing the
  simplest possible view regardless of what `WebViewCompat` currently believes about the running
  JDK.

<!-- The two decisions below are open items — see §11 — rather than guessed rationale, per this
     doc's own constraint against inventing "why" from the diff alone:
     - Why the specific CI matrix choice of JDK 17/21/26 (21 is an LTS between the floor and the
       new compatibility target, not itself a reported trouble JDK) rather than, say, 17/26 only,
       or including 25.
     - Why `ConsoleWebView`/`ChatWebView`'s static helpers (`sanitize`, `classify`, `DIVIDER`,
       `SUMMARY_TAG`, `REPORT_PATH_TAG`) were shared via widened (package-private) visibility with
       `ConsoleSwingView` rather than extracted into a separate shared formatting class — this is
       visible in the diff but the trade-off wasn't stated in the CHANGELOG. -->

## 5. Architecture & Data Flow

```mermaid
flowchart TD
    Start["ConsolePanel() / AICopilotUI()\n(IDE startup)"] --> Create["ConsoleView.create() /\nChatView.create()"]

    Create --> ForceCheck{"-Dingenious.console.swing\n/ -Dingenious.chat.swing\n= true ?"}
    ForceCheck -- yes --> Swing["ConsoleSwingView / ChatSwingView\n(pure Swing, JTextPane / JEditorPane)"]
    ForceCheck -- no --> TryWeb["try: new ConsoleWebView() /\nnew ChatWebView()"]

    TryWeb --> SafetyCheck{"WebViewCompat.isScriptingSafe()\n(JDK feature < 26, or\n-Dingenious.webview.scripting override)"}

    SafetyCheck -- "true (JDK 17-25)" --> LoadContent["engine.loadContent(baseHtml)\nruntime script delivery via\nPlatform.runLater + executeScript"]
    SafetyCheck -- "false (JDK 26+)" --> Bridge["new LocalScriptBridge(baseHtml)\nin-process HTTP server,\nloopback + UUID token path"]
    Bridge --> LoadBridge["engine.load(bridge.getUrl())\npage polls /poll every 100ms,\nwindow.eval()'s queued scripts"]

    TryWeb -- "RuntimeException\n(bridge bind failure,\nWebView unavailable)" --> Swing

    LoadContent --> RunScriptA["runScript(script)"]
    LoadBridge --> RunScriptB["runScript(script)"]
    RunScriptA -->|"bridge == null"| ExecuteScript["Platform.runLater ->\nengine.executeScript(script)\n(queued in pendingScript until ready)"]
    RunScriptB -->|"bridge != null"| PostBridge["bridge.post(script)\n(coalesces pending\nupdateAssistant(...) calls)"]

    Alert["page -> Java: window.alert('OPEN_REPORT:'+path)"] -.->|"unaffected by JDK 26 bug,\nunchanged on every JDK"| OnAlert["engine.setOnAlert -> DesktopApi.open(file)"]
```

## 6. Code Flow

**Construction (one `ConsoleWebView`/`ChatWebView` per panel, created once at startup):**
1. `ConsolePanel()` calls `ConsoleView.create()`; `AICopilotUI` calls `ChatView.create()` (stored
   as the `chatView` field, replacing the old hard-coded `new ChatWebView()`).
2. `create()` checks the per-view `FORCE_SWING_PROPERTY` first; if unset, it tries
   `new ConsoleWebView()` / `new ChatWebView()` and falls back to the Swing view on any
   `RuntimeException`, logging a `WARNING`.
3. `ConsoleWebView`/`ChatWebView`'s constructor calls `WebViewCompat.isScriptingSafe()`. If
   `false` (JDK 26+, or overridden), it starts a `LocalScriptBridge(baseHtml(...))` — binding a
   loopback `HttpServer` on an ephemeral port under a `UUID`-derived path — and stores it; if
   `true`, `bridge` stays `null`.
4. On the JavaFX application thread (`Platform.runLater`), `initFx()` builds the `WebView`,
   installs `engine.setOnAlert` (the "open report" callback, unchanged either way), and either
   `engine.load(bridge.getUrl())` (bridge present) or `engine.loadContent(baseHtml(dark))` plus
   the `executeScript`-ready `LoadWorker` listener (bridge absent).

**Runtime script delivery (every console line / chat token):**
1. `appendLine`/`appendErrorLine`/`addMessage`/`updateAssistantMessage`/etc. build a JS snippet
   (`appendRow(...)`, `updateAssistant(...)`, etc.) and call the private `runScript(script)`.
2. `runScript`: if `bridge != null`, calls `bridge.post(script)` and returns immediately (no
   `Platform.runLater`, no `executeScript`). Otherwise, unchanged pre-existing behavior:
   `Platform.runLater` executes the script via `engine.executeScript` if `ready`, else buffers it
   in `pendingScript` until the page's `LoadWorker` reaches `SUCCEEDED`.
3. `LocalScriptBridge.post`: queues the script; if the last queued-but-undelivered entry and the
   new one are both `updateAssistant(...)` calls, the new one replaces it (coalescing, since each
   carries the full text so far).
4. The page (served from `pageHtml`, which has the polling `<script>` spliced in before
   `</body>`) polls `GET .../poll?from=<n>` every 100ms; the handler drops acknowledged entries
   below `from`, returns the next index plus every script from there on, and the page
   `window.eval()`s each one in order.

**Page-to-Java (unaffected by this change, on every JDK):**
1. User clicks a rendered report-path link → page calls `window.alert('OPEN_REPORT:' + path)`.
2. `engine.setOnAlert` intercepts it, strips the `OPEN_REPORT:` prefix, and calls
   `DesktopApi.open(new File(path))`.

**`FXDashBoard` history-reload path:**
1. `loadPage(false)` (viewing history, not the latest run) truncates history (`setMaxSize(0)`)
   then, previously, always called `webEngine.executeScript("setTimeout(100);location.reload(true);")`.
2. Now branches on `WebViewCompat.isScriptingSafe()`: unchanged `executeScript(...)` call when
   `true`; `webEngine.reload()` (no scripting) when `false`.

## 7. Protected / Do-Not-Modify Inventory

| Item | Reason |
|---|---|
| `ConsoleWebView`/`ChatWebView`'s served `baseHtml()` (HTML/CSS/JS) | Must stay byte-identical regardless of whether it's loaded via `engine.loadContent(...)` or served by `LocalScriptBridge` — this is the whole basis for "same look and behaviour on every JDK" (REQ-002). Changing it only for one load path would silently break parity. |
| `engine.setOnAlert` / `OPEN_REPORT_PREFIX` page-to-Java callback | Confirmed unaffected by the JDK 26 bug (only Java-to-page `executeScript` crashes) and left unchanged on every JDK — must keep working identically whether or not the bridge is active. |
| `WebEngine.executeScript` usage on JDK 17–25 (`bridge == null` branch of `runScript`) | Pre-existing, working behavior for the supported range below JDK 26 — must not be altered or routed through the bridge unconditionally, since the bridge exists only to route around the JDK 26+ crash, not to replace `executeScript` everywhere. |
| `ConsoleWebView.sanitize` / `classify` / `DIVIDER` / `SUMMARY_TAG` / `REPORT_PATH_TAG` | Visibility was widened (private → package-private / static) specifically so `ConsoleSwingView` reuses the *exact same* line-classification/sanitization logic as the WebView console — the two views must never diverge in how a line is tagged/colored. |
| `LocalScriptBridge`'s loopback-only binding and unguessable per-instance token path | Security property stated in its own javadoc — must not be changed to bind on all interfaces or use a predictable path. |
| `AICopilotUI.getChatWebView()` → `getChatView()` rename, return type `ChatView` | All internal call sites (`AICopilot.java`) were updated in this same commit; any code outside this diff depending on the old method name/return type (`ChatWebView`) will no longer compile — treat as a breaking internal API change, not a deprecate-and-keep. |
| `Resources/Engine/pom.xml` compiler `<release>17</release>` | The documented and now-enforced minimum; do not lower back to `11` without re-auditing for the JDK-17-only APIs this change assumes. |
| `jacoco-maven-plugin` version `>= 0.8.16` | Required for correct JDK 26 class-file instrumentation (class file major version 70); reverting the version silently drops coverage for affected classes rather than failing the build (easy-to-miss regression). |
| `.github/workflows/maven.yml` JDK `17`/`21`/`26` build matrix | The only thing actually verifying this change's compatibility claim in CI; narrowing it would re-open the "JDK 26 compatibility is unverified" gap this change closes. |

## 8. Error Handling & Edge Cases

- `ConsoleWebView`/`ChatWebView` constructors wrap a `LocalScriptBridge` bind failure
  (`IOException`) as `UncheckedIOException` and let it propagate out of the constructor; this is
  caught by `ConsoleView.create()`/`ChatView.create()`'s `try/catch (RuntimeException)`, which
  then falls back to the Swing view and logs a `WARNING` rather than failing IDE startup.
- `WebViewCompat.OVERRIDE_PROPERTY` (`ingenious.webview.scripting`) is parsed with
  `Boolean.parseBoolean(trimmed)`; any value other than a true/false-shaped override falls back to
  `false` per `Boolean.parseBoolean`'s own semantics (no separate validation/error path).
- `ConsoleView.FORCE_SWING_PROPERTY` / `ChatView.FORCE_SWING_PROPERTY` are independent per view —
  forcing the Console to Swing does not force the Chat transcript, and vice versa.
- `LocalScriptBridge.handle`: non-`GET` requests get `405`; unknown paths under the instance's
  token get `404`; the page/`poll` endpoints are the only two served paths.
- `LocalScriptBridge.poll`: `from` is clamped into `[base, base + queue.size()]` before use, so a
  stale/out-of-range `from` (e.g. after a page reload resets its own counter to a now-invalid
  value) can't throw or read out of bounds; acknowledged entries (`drop > 0`) are pruned from the
  queue so memory doesn't grow unbounded over a long session.
- `LocalScriptBridge.post` coalesces only a **pending** (not yet delivered) `updateAssistant(...)`
  call with the next one of the same kind — an already-delivered entry is never mutated/dropped
  retroactively, only pruned once acknowledged via `poll`.
- `FXDashBoard.loadPage`: the `!latest` (history view) branch is the only one touched; the
  `latest == true` branch's plain `webEngine.load(url)` is unchanged and unaffected by the JDK
  version.
- **Known gaps, called out directly in the CHANGELOG, not yet resolved as of this doc:**
  - No automated screenshot/pixel-diff comparing the JDK 26 bridge-rendered view against the
    JDK 17–25 `executeScript`-rendered view — parity was verified "by construction" (identical
    HTML/CSS/scripts served either way), not pixel-by-pixel, because macOS blocked automated
    screen capture in the environment used.
  - A full manual, human-driven IDE session on JDK 26 (a real test-case run, AI chat, and a
    dashboard refresh together in one sitting) has not yet been performed; the `FXDashBoard`
    `.reload()` substitution specifically is called out as untested.

## 9. Test Scenarios & Test Cases

<!-- Scenario/Test Case codes are placeholders — reconcile against the live RTM Masterlist (see
     the RTM-test-generator agent) once this change's confirmed Application Component / prefix is
     known. The "Steps"/"Covered by" column below names the actual automated test methods added
     in this branch, which is what the reconciled RTM entries should map onto. -->

| Scenario Code | Scenario | Test Case Code | Steps | Expected Result | Execution Mode |
|---|---|---|---|---|---|
| <PREFIX>-SC001 | JDK-based scripting-safety detection | <PREFIX>-SC001-TC001 | Covered by `WebViewCompatTest.defaultFollowsTheJdkFeatureVersion` | `isScriptingSafe()` returns `Runtime.version().feature() < 26` when no override is set | Unit |
| <PREFIX>-SC001 | Scripting-safety override | <PREFIX>-SC001-TC002 | Covered by `WebViewCompatTest.overridePropertyWinsOverTheJdkCheck` | `-Dingenious.webview.scripting=true\|false` overrides the JDK-based check in either direction | Unit |
| <PREFIX>-SC002 | Forced Swing console factory | <PREFIX>-SC002-TC001 | Covered by `WebViewCompatTest.consoleFactoryReturnsSwingViewWhenForced` | `ConsoleView.create()` returns a `ConsoleSwingView` when `ingenious.console.swing=true` | Unit |
| <PREFIX>-SC003 | Bridge serves the page with the polling script injected | <PREFIX>-SC003-TC001 | Covered by `LocalScriptBridgeTest.servesThePageWithThePollerBeforeTheClosingBodyTag` | Served page contains the original HTML plus an `XMLHttpRequest`-based poller inserted before `</body>` | Unit |
| <PREFIX>-SC003 | Bridge binds to loopback under an unguessable path | <PREFIX>-SC003-TC002 | Covered by `LocalScriptBridgeTest.listensOnLoopbackUnderAnUnguessablePath` | URL starts with `http://127.0.0.1:` and the path token is ≥32 characters | Unit |
| <PREFIX>-SC003 | Bridge rejects unknown paths | <PREFIX>-SC003-TC003 | Covered by `LocalScriptBridgeTest.otherPathsAreNotFound` | Root path, wrong base path, and unknown sub-paths all return `404` | Unit |
| <PREFIX>-SC003 | Bridge poll ordering and indexing | <PREFIX>-SC003-TC004 | Covered by `LocalScriptBridgeTest.pollReturnsQueuedScriptsInOrderWithTheNextIndex` | Queued scripts are returned in order with a correct "next index" | Unit |
| <PREFIX>-SC003 | Streaming update coalescing | <PREFIX>-SC003-TC005 | Covered by `LocalScriptBridgeTest.pendingStreamingUpdatesAreCoalescedIntoTheLatest` | Multiple pending `updateAssistant(...)` calls collapse to the latest one | Unit |
| <PREFIX>-SC003 | Delivered updates are never overwritten | <PREFIX>-SC003-TC006 | Covered by `LocalScriptBridgeTest.anUpdateAlreadySentIsNeverOverwritten` | An already-delivered (polled) script is not retroactively replaced | Unit |
| <PREFIX>-SC003 | Acknowledged scripts are pruned from the queue | <PREFIX>-SC003-TC007 | Covered by `LocalScriptBridgeTest.scriptsAcknowledgedByThePageAreDropped` | Scripts the page has already polled past are dropped from memory | Unit |
| <PREFIX>-SC003 | Non-ASCII/quoted content survives the bridge round trip | <PREFIX>-SC003-TC008 | Covered by `LocalScriptBridgeTest.nonAsciiAndQuotesSurviveTheRoundTrip` | Queued script text with quotes/non-ASCII characters is delivered unmodified | Unit |
| <PREFIX>-SC004 | Swing console parity with the WebView console (lines, labels, summary, report link, theme) | <PREFIX>-SC004-TC001..007 | Covered by `ConsoleSwingViewTest` (`showsPlaceholderUntilFirstLine`, `untaggedStderrLineGetsErrorLabel`, `summaryLineIsRenderedAsSummaryNotRawJson`, `reportPathLineShowsPathWithOpenLink`, `emojiAndAnsiAreStrippedLikeTheWebConsole`, `clearRestoresThePlaceholder`, `themeChangeKeepsExistingRows`, `linesKeepTheirOrder`) | `ConsoleSwingView` matches the WebView console's classification/sanitization/ordering/theme behavior | Unit |
| <PREFIX>-SC005 | Swing chat transcript parity with the WebView chat (messages, streaming, tool calls, errors, escaping) | <PREFIX>-SC005-TC001..006 | Covered by `ChatSwingViewTest` (`userAndAssistantMessagesAreRendered`, `streamingUpdatesReplaceTheSameBubble`, `thinkingPlaceholderIsRemovedWhenAMessageArrives`, `toolCallIsMarkedDoneOrFailedWhenResolved`, `errorsAndUsageAreEscapedNotInjectedAsMarkup`, `clearRemovesEverything`) | `ChatSwingView` matches expected behavior; user-supplied text is escaped, not interpreted as HTML | Unit |
| <PREFIX>-SC006 | Full build/test parity across the supported JDK range | <PREFIX>-SC006-TC001 | `mvn clean install` on JDK 17 and JDK 26, per the CHANGELOG's "Verified" section | Identical results on both JDKs — 1606 tests, 0 failures, on both | Build/Regression |
| <PREFIX>-SC006 | IDE starts and core CLI flows work on both JDKs | <PREFIX>-SC006-TC002 | Per CHANGELOG: IDE starts on JDK 17 and JDK 26; CLI `project create/validate/info/list` and an API test case run identically on both | Behavior is identical regardless of JDK | Manual |
| <PREFIX>-SC006 | No crash under a realistic Console/Chat load, repeated | <PREFIX>-SC006-TC003 | Per CHANGELOG: a harness feeding `ConsolePanel` (400 lines, summary, report link) and `ChatView` (streaming reply, tool call, usage) ran 3 of 3 times on both JDK 26 and JDK 17 | No crash; WebView console/chat used successfully on both JDKs | Manual / Harness |
| <PREFIX>-SC006 | Bridge survives a realistic script volume and a real alert round trip on JDK 26 | <PREFIX>-SC006-TC004 | Per CHANGELOG: standalone check — a page polling the bridge applied 1500 scripts, and a page calling `alert` reached Java 30 of 30 times, in each of 3 runs | No crash; all scripts applied; all alert callbacks received | Manual / Harness |
| <PREFIX>-SC007 | `FXDashBoard` history-reload path on JDK 26 (**gap**) | <PREFIX>-SC007-TC001 | **Gap** — per CHANGELOG, not yet checked by hand: "the dashboard refresh change is untested" | `webEngine.reload()` reloads the history view correctly when scripting is unsafe, with no behavior change visible to the user versus the JDK 17–25 `executeScript` path | Manual (to be added) |
| <PREFIX>-SC008 | Visual parity between bridge-rendered and `executeScript`-rendered views (**gap**) | <PREFIX>-SC008-TC001 | **Gap** — per CHANGELOG, verified "by construction" (identical HTML/CSS/scripts) only; screenshot/pixel-diff automation was blocked (macOS screen-capture permission) in the environment used | Visual output is pixel-identical between the two delivery paths | Manual (to be added) / Visual regression |

## 10. Rollout / Migration / Rollback

- No data migration: this is purely a runtime code-path decision made at Console/Chat
  construction time, based on the running JDK's feature version (or an explicit override) —
  nothing is persisted that needs migrating.
- Rollout gate: CI's new JDK `17`/`21`/`26` matrix on the `build` job should stay green before
  this branch is promoted further (`task/compatability-java26` → `release/feb2027` →, eventually,
  `main`); it is the only thing currently verifying the JDK 26 compatibility claim end-to-end.
- Two independent system-property escape hatches exist for recovering from a post-release
  regression **without a new build**:
  - `-Dingenious.webview.scripting=true|false` to override the JDK-based safety detection in
    either direction (e.g. if the upstream JDK/JavaFX bug is patched in a later JDK 26.x, or if a
    JDK the project hasn't tested against turns out to have the same issue).
  - `-Dingenious.console.swing=true` / `-Dingenious.chat.swing=true` to force the simplest Swing
    view regardless of what the JDK-based detection currently believes.
- Rollback risk: reverting this branch reinstates the JDK 26 crash — acceptable, since JDK 26 was
  never a supported/working configuration before this change. The one rollback consideration with
  external impact is `Resources/Engine/pom.xml`'s compiler `<release>` bump from `11` to `17`:
  anything downstream that builds the Engine module standalone against the `11` bytecode target
  would need that reverted together with the rest of this change, and `Resources/Readme.md`'s
  stated minimum should be rolled back in the same PR to avoid the two disagreeing.
- The `jacoco-maven-plugin` version bump (`0.8.12` → `0.8.16`) has no rollback risk beyond losing
  JDK 26 coverage instrumentation again (silently, not as a build failure) if reverted alone.

## 11. Open Questions & Risks

- [ ] **Rationale confidence**: §4's decisions are sourced from `WebViewCompat`'s javadoc and the
      CHANGELOG entry (written by the implementing developer in the same commit), not a live
      interview conducted in this documentation session. Please confirm those stated
      alternatives/trade-offs are complete, and answer the ones flagged as unconfirmed: why a
      100ms-interval polling bridge rather than long-polling/SSE/WebSocket; why the CI matrix is
      specifically `17`/`21`/`26` rather than some other set; why `ConsoleWebView`'s formatting
      helpers were shared via widened visibility rather than a separate shared class.
- [ ] **Git-flow position**: this doc records `task/compatability-java26` as `feature_branch` with
      `release_status: in_feature_branch` and `release_branch: release/feb2027`, to match this
      task's explicit instruction to use a feature-branch-tier `release_status` — but the branch
      currently carries a single commit with no confirmed separate dev-branch history or
      feature-accumulator relationship. Confirm or correct this against the actual intended
      git-flow path (e.g. it may in fact be a `dev_branch` not yet promoted, in which case
      `release_status` should be `in_dev_branch` instead).
- [ ] **`application_component` value**: set here to a best-guess IDE/Console/Chat label inferred
      from the changed file paths, since no existing design doc or confirmed RTM Masterlist entry
      covers this area yet. Confirm the exact Application Component name/prefix so §9's `<PREFIX>`
      placeholders can be reconciled into real RTM Scenario/Test Case codes via the
      RTM-test-generator agent.
- [ ] **Visual parity is unverified pixel-by-pixel** (§8, §9-SC008) — screenshot/visual-regression
      automation was blocked by the macOS environment used; parity currently rests on "identical
      HTML/CSS/JS served either way" by construction, not an actual rendered comparison.
- [ ] **`FXDashBoard`'s `.reload()` substitution is untested by hand** (§8, §9-SC007) — the
      CHANGELOG explicitly calls this out as not yet checked.
- [ ] **No full manual end-to-end IDE session on JDK 26** combining a real test-case run, AI chat,
      and a dashboard refresh together has been performed yet, per the CHANGELOG.
- [ ] Confirm whether the IDE's packaged distributable (not just `mvn test`) has been
      built/launched per matrix JDK — the CI matrix change covers `build`+`test`, but packaging
      (`Dist/target/*.zip`) correctness per-JDK isn't explicitly called out as separately verified.

## 12. Revision History

| Version | Date | Author | Change |
|---|---|---|---|
| 1.0 | 2026-12-03 | Julie Ann Ayap | Initial draft documenting JDK 26 WebView-compatibility change (commit `ad770193`). |
