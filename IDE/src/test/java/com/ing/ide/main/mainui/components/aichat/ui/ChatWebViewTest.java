package com.ing.ide.main.mainui.components.aichat.ui;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.web.WebEngine;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

public class ChatWebViewTest {

    @BeforeClass
    public void startJavaFx() throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            throw new SkipException(
                "Embedded WebView tests require a graphical JavaFX environment"
            );
        }
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> started.complete(null));
        started.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void groupsToolsWithLiveStatusAndIndependentFinalAnswer() throws Exception {
        inWebView(
            engine -> {
                engine.executeScript(
                    "beginToolActivity();appendToolCall('1','project_info','project=Demo');" +
                    "appendToolCall('2','object_list','{}');" +
                    "resolveToolCall('1','Found',false,'Project details');"
                );
                assertEquals(
                    1,
                    number(engine, "document.querySelectorAll('.tool-activity').length")
                );
                assertEquals(
                    2,
                    number(engine, "toolActivity.querySelectorAll('.toolcall').length")
                );
                assertEquals(Boolean.FALSE, engine.executeScript("toolActivity.open"));
                assertTrue(
                    engine
                        .executeScript("toolActivity.querySelector('summary').textContent")
                        .toString()
                        .contains("2 tools) \u25CC 1 running")
                );
                engine.executeScript(
                    "toolActivity.open=true;" +
                    "resolveToolCall('2','Lookup failed',true,'Error details');"
                );
                assertEquals(Boolean.TRUE, engine.executeScript("toolActivity.open"));
                assertTrue(
                    engine
                        .executeScript("toolActivity.querySelector('summary').textContent")
                        .toString()
                        .contains("1 failed")
                );
                engine.executeScript(
                    "endToolActivity();appendMessage('assistant','Final answer');"
                );
                assertEquals("Final answer", engine.executeScript("chat.lastChild.textContent"));
                assertEquals(
                    Boolean.FALSE,
                    engine.executeScript(
                        "chat.lastChild.parentNode.classList.contains('tool-activity')"
                    )
                );
            }
        );
    }

    @Test
    public void separatesTurnsHandlesCancellationAndTreatsToolTextAsText() throws Exception {
        inWebView(
            engine -> {
                engine.executeScript(
                    "beginToolActivity();appendToolCall('same','<b>tool</b>','<img src=x>');" +
                    "endToolActivity();beginToolActivity();appendToolCall('same','next','args');" +
                    "resolveToolCall('same','<b>done</b>',false,'details');"
                );
                assertEquals(
                    2,
                    number(engine, "document.querySelectorAll('.tool-activity').length")
                );
                assertEquals(
                    0,
                    number(engine, "document.querySelectorAll('.toolcall b,.toolcall img').length")
                );
                assertTrue(
                    engine
                        .executeScript("chat.firstChild.querySelector('summary').textContent")
                        .toString()
                        .contains("1 failed")
                );
                assertEquals(
                    "<b>done</b>",
                    engine.executeScript("toolActivity.querySelector('.toolcall').title")
                );
                engine.executeScript("toolActivity.querySelector('.toolcall').click();");
                assertEquals(
                    "true",
                    engine.executeScript(
                        "toolActivity.querySelector('.toolcall').getAttribute('aria-expanded')"
                    )
                );
                assertTrue(
                    engine
                        .executeScript("toolActivity.querySelector('.tdetail').textContent")
                        .toString()
                        .contains("args\n\ndetails")
                );
                engine.executeScript("endToolActivity();appendToolCall('late','late_tool','{}');");
                assertEquals(
                    2,
                    number(engine, "document.querySelectorAll('.tool-activity').length")
                );
                engine.executeScript("clearAll();beginToolActivity();");
                assertEquals(0, number(engine, "chat.children.length"));
            }
        );
    }

    @Test
    public void rendersCollapsibleSectionsWithoutInlineArgumentsOrResults() throws Exception {
        inWebView(
            engine -> {
                engine.executeScript(
                    "beginToolActivity();appendToolCall('1','project_info','Arguments','Project');"
                );
                assertEquals(
                    "\u2514\u2500\u2500 project_info \u25CC",
                    engine.executeScript("toolActivity.querySelector('.toolcall').textContent")
                );
                engine.executeScript(
                    "var names=['project_info','object_list','testcase_list','action_search','testcase_create'];" +
                    "var sections=['Project','Object Repository','Test Design','Actions','Test Design'];" +
                    "for(var i=1;i<names.length;i++){appendToolCall(String(i+1),names[i],'Arguments',sections[i]);}" +
                    "for(var i=0;i<names.length;i++){resolveToolCall(String(i+1),'Done',false,'Detailed result');}" +
                    "toolActivity.open=true;"
                );
                assertEquals(
                    "Tool Activity (5 tools) \u2713",
                    engine.executeScript("toolActivity.querySelector('summary').textContent")
                );
                assertEquals(
                    "Project (1 tool) \u2713\n" +
                    "Object Repository (1 tool) \u2713\n" +
                    "Test Design (2 tools) \u2713\n" +
                    "Actions (1 tool) \u2713",
                    engine.executeScript(
                        "Array.prototype.map.call(toolActivity.querySelectorAll('.tool-group>summary')," +
                        "function(s){return s.textContent;}).join('\\n')"
                    )
                );
                assertEquals(
                    Boolean.FALSE,
                    engine.executeScript("toolActivity.querySelectorAll('.tool-group')[2].open")
                );
                assertEquals(
                    "\u251c\u2500\u2500 testcase_list \u2713\n" +
                    "\u2514\u2500\u2500 testcase_create \u2713",
                    engine.executeScript(
                        "Array.prototype.map.call(toolActivity.querySelectorAll('.tool-group')[2]" +
                        ".querySelectorAll('.toolcall'),function(row){return row.textContent;}).join('\\n')"
                    )
                );
                assertEquals(
                    "none",
                    engine.executeScript(
                        "window.getComputedStyle(toolActivity.querySelector('.tdetail')).display"
                    )
                );
                engine.executeScript(
                    "toolActivity.open=false;endToolActivity();appendMessage('assistant','Answer');"
                );
                assertEquals(Boolean.FALSE, engine.executeScript("chat.firstChild.open"));
                assertEquals("Answer", engine.executeScript("chat.lastChild.textContent"));
                assertEquals(
                    1,
                    number(engine, "document.querySelectorAll('.tool-activity').length")
                );
            }
        );
    }

    private static int number(WebEngine engine, String script) {
        return ((Number) engine.executeScript(script)).intValue();
    }

    private static void inWebView(java.util.function.Consumer<WebEngine> assertions)
        throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(
            () -> {
                WebEngine engine = new WebEngine();
                engine
                    .getLoadWorker()
                    .stateProperty()
                    .addListener(
                        (observable, oldState, newState) -> {
                            if (newState == Worker.State.SUCCEEDED) {
                                try {
                                    assertions.accept(engine);
                                    done.complete(null);
                                } catch (Throwable error) {
                                    done.completeExceptionally(error);
                                }
                            } else if (newState == Worker.State.FAILED) {
                                done.completeExceptionally(engine.getLoadWorker().getException());
                            }
                        }
                    );
                engine.loadContent(ChatWebView.baseHtml(14.5, ""));
            }
        );
        done.get(15, TimeUnit.SECONDS);
    }
}
