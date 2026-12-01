package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.approval.ApprovalDecision
import io.github.mangi.eta.agent.approval.ApprovalGrantStore
import io.github.mangi.eta.agent.approval.ToolApprovalGate
import io.github.mangi.eta.agent.approval.ToolRiskAssessment
import io.github.mangi.eta.agent.approval.ToolRiskClassifier
import io.github.mangi.eta.data.repository.AgentStateFile
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import io.github.mangi.eta.agent.device.RootShellDeviceController
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.AgentScreenObservationContract
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.GuiControlCoordinator
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeStep
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentLocalToolsPermissionTest {
    @Test
    fun cancellationDuringObservationDoesNotPublishOrReturnALateSnapshot() {
        lateinit var instance: AgentLocalTools
        instance = tools(
            screenObservationProvider = {
                instance.close()
                observation("late", true)
            },
        )
        instance.use {
            assertThrows(AgentRunCancelledException::class.java) {
                it.execute(AgentModelClient.ToolCall("observe", "observe_screen", "{}"))
            }
        }
    }

    @Test
    fun lostVirtualDisplayDoesNotSilentlyObserveOrOperateTheMainDisplay() {
        tools(
            screenObservationProvider = { error("虚拟屏已失效，不应把观察路由到主屏") },
        ).use { tools ->
            AgentLocalTools::class.java.getDeclaredField("activeDisplayId").apply {
                isAccessible = true
                setInt(tools, 11)
            }
            listOf(
                "observe_screen" to "{}",
                "press_key" to """{"button":"BACK"}""",
            ).forEach { (name, arguments) ->
                val result = JSONObject(tools.execute(AgentModelClient.ToolCall(name, name, arguments)).content)
                assertFalse(result.getBoolean("ok"))
                assertEquals("DISPLAY_UNAVAILABLE", result.getString("code"))
            }
        }
    }

    @Test
    fun releaseAndUserTakeoverInvalidateBothNodesAndRawScreenCoordinates() {
        val coordinator = GuiControlCoordinator()
        val control = coordinator.openRun("gui-test", AgentRunController())
        val tools = tools(
            guiControl = control,
            screenObservationProvider = { observation("observed", it.includeScreenshot) },
            beforeToolExecution = { name ->
                if (name in setOf("observe_screen", "release_gui")) ToolExecutionDecision.Allow
                else ToolExecutionDecision.Reject("ACTION_REACHED", "动作执行前测试边界")
            },
        )
        fun call(name: String, arguments: String = "{}") = JSONObject(
            tools.execute(AgentModelClient.ToolCall(name, name, arguments)).content,
        )
        tools.use {
            assertTrue(call("observe_screen").getBoolean("ok"))
            assertEquals("ACTION_REACHED", call("tap", """{"x":1,"y":1,"coordinate_space":"screen"}""").getString("code"))
            assertTrue(call("release_gui").getBoolean("ok"))
            assertEquals("NO_OBSERVATION", call("tap", """{"x":1,"y":1,"coordinate_space":"screen"}""").getString("code"))
            assertEquals("NO_OBSERVATION", call("tap_element", """{"index":0,"observation_id":"observed"}""").getString("code"))
            assertTrue(call("observe_screen").getBoolean("ok"))
            assertTrue(coordinator.pauseForUser("gui-test"))
            assertTrue(coordinator.resumeForUser())
            assertEquals("NO_OBSERVATION", call("type_text", """{"text":"旧页面不能输入"}""").getString("code"))
            assertTrue(call("observe_screen").getBoolean("ok"))
            assertEquals("ACTION_REACHED", call("type_text", """{"text":"新观察后到达动作边界"}""").getString("code"))
        }
    }

    @Test
    fun backgroundToolsDoNotAcquireAnotherRunsGuiControl() {
        val coordinator = GuiControlCoordinator()
        val owner = coordinator.openRun("owner", AgentRunController())
        owner.withAction { }
        val background = coordinator.openRun("background", AgentRunController())
        try {
            tools(guiControl = background).use { tools ->
                val result = tools.execute(AgentModelClient.ToolCall("terminal", "terminal", "{}"))
                assertEquals("TERMINAL_TOOLS_DISABLED", JSONObject(result.content).getString("code"))
                assertEquals("owner", coordinator.state.value.ownerRunId)
            }
        } finally {
            owner.close()
        }
    }

    @Test
    fun revokedRootRejectsOldPrivilegedCallsBeforeAnyOperation() {
        val root = AtomicBoolean(true)
        val tools = tools(
            rootAvailable = root::get,
            terminalEnabled = { true },
        )
        root.set(false)
        listOf(
            "search_bills" to "{}",
            "set_setting" to "{}",
            "terminal" to "{\"action\":\"open\",\"identity\":\"root\"}",
            "edit_file" to "{\"path\":\"x\",\"identity\":\"root\",\"old_text\":\"a\",\"new_text\":\"b\"}",
            "press_key" to "{\"button\":\"PASTE\"}",
        ).forEach { (name, args) ->
            val result = tools.execute(AgentModelClient.ToolCall("old-$name", name, args))
            assertEquals("ROOT_REQUIRED", JSONObject(result.content).getString("code"))
        }
        tools.close()
    }

    @Test
    fun personalContextRechecksSensitiveReadPermissionAndRedactsDeniedCalls() {
        val enabled = AtomicBoolean(true)
        val tools = tools(rootAvailable = { true }, sensitiveReadEnabled = enabled::get,
            beforeToolExecution = { error("已关闭个人信息读取时不能进入数据源执行阶段") })
        tools.use {
            enabled.set(false)
            val result = it.execute(AgentModelClient.ToolCall("personal", "search_bills", "{}"))
            assertEquals("DEVICE_SENSITIVE_READ_TOOLS_DISABLED", JSONObject(result.content).getString("code"))
            assertTrue(result.sensitive)
        }
    }

    @Test
    fun terminalPermissionIsRecheckedImmediatelyBeforeExecution() {
        val enabled = AtomicBoolean(true)
        val tools = tools(terminalEnabled = enabled::get)
        enabled.set(false)

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "terminal",
                argumentsJson = "{\"command\":\"id\"}",
            )
        )

        assertEquals("TERMINAL_TOOLS_DISABLED", JSONObject(result.content).getString("code"))
        listOf("terminal_job", "terminal_daemon", "read_file", "edit_file", "glob_files", "grep_files", "stat_file").forEach { name ->
            val fileResult = tools.execute(AgentModelClient.ToolCall("disabled-$name", name, "{}"))
            assertEquals(name, "TERMINAL_TOOLS_DISABLED", JSONObject(fileResult.content).getString("code"))
        }
        tools.close()
    }

    @Test
    fun browserPermissionIsRecheckedImmediatelyBeforeExecution() {
        val enabled = AtomicBoolean(true)
        val tools = tools(browserEnabled = enabled::get)
        enabled.set(false)

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "browser_use",
                argumentsJson = "{\"action\":\"get_page_info\"}",
            )
        )

        assertEquals("BROWSER_TOOLS_DISABLED", JSONObject(result.content).getString("code"))
        listOf("web_search", "fetch_url").forEach { name ->
            val webResult = tools.execute(AgentModelClient.ToolCall("disabled-$name", name, "{}"))
            assertEquals(name, "BROWSER_TOOLS_DISABLED", JSONObject(webResult.content).getString("code"))
        }
        tools.close()
    }

    @Test
    fun openVikingRechecksMemoryAndRoleplayBeforeAnyExecutionOrRemoteSetup() {
        val names = io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog.names
        for ((enabled, writable, expected) in listOf(
            Triple(false, true, "MEMORY_DISABLED"),
            Triple(true, false, "OPENVIKING_ROLEPLAY_BLOCKED"),
        )) {
            tools(memoryEnabled = { enabled }, memoryWritable = writable,
                beforeToolExecution = { error("Denied remote tools must stop before the execution boundary") }).use { instance ->
                names.forEach { name ->
                    val result = instance.execute(AgentModelClient.ToolCall("denied-$name", name, "{}"))
                    assertTrue(result.sensitive)
                    assertEquals(expected, JSONObject(result.content).getString("code"))
                }
            }
        }
    }

    @Test
    fun readOnlyProactiveRunAllowsOpenVikingSearchThroughTheToolPermissionBoundary() {
        val readTools = listOf("ov_memory_recall", "ov_search", "ov_read", "ov_list", "ov_grep", "ov_glob")
        val reached = mutableListOf<String>()
        tools(memoryEnabled = { true }, memoryWritable = false, readOnlyOpenViking = true,
            beforeToolExecution = { name ->
                reached += name
                ToolExecutionDecision.Reject("FIXTURE_BOUNDARY", "The test stops before remote network I/O")
            }).use { instance ->
            for (name in readTools) {
                val result = instance.execute(AgentModelClient.ToolCall("read-$name", name, "{}"))
                assertEquals(name, "FIXTURE_BOUNDARY", JSONObject(result.content).getString("code"))
            }
            val forget = instance.execute(AgentModelClient.ToolCall("write", "ov_memory_forget", "{}"))
            assertEquals("OPENVIKING_ROLEPLAY_BLOCKED", JSONObject(forget.content).getString("code"))
            assertEquals(readTools, reached)
        }
    }

    @Test
    fun soulWriteRequiresAnExplicitSingleUseDecisionAndThenUpdatesTheRealFile() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        AgentStateFilesRepository.init(context)
        val snapshot = AgentStateFilesRepository.read(AgentStateFile.SOUL)
        val args = JSONObject().put("file", "SOUL.md").put("revision", snapshot.revision).put("content", "Fixture persona")
        val tool = "assistant_state_write"
        fun write(approved: Boolean) = JSONObject(AssistantStateTools.execute(tool, args, writable = true, soulApproved = approved))
        assertEquals("APPROVAL_REQUIRED", write(false).getString("code"))
        val gate = ToolApprovalGate(ApprovalGrantStore(context.filesDir))
        val decision = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("soul", "chat", tool, ToolRiskClassifier.classify(tool, args), AgentRunController())
        }
        val request = checkNotNull(gate.pending.value)
        assertFalse(gate.resolve(request.id, ApprovalDecision.ALLOW_ALWAYS))
        assertTrue(gate.resolve(request.id, ApprovalDecision.ALLOW_ONCE))
        try {
            assertTrue(write(decision.await() == ApprovalDecision.ALLOW_ONCE).getBoolean("ok"))
            val changed = AgentStateFilesRepository.read(AgentStateFile.SOUL)
            assertEquals("Fixture persona", changed.content)
            assertEquals("APPROVAL_REQUIRED", write(false).getString("code"))
        } finally {
            val current = AgentStateFilesRepository.read(AgentStateFile.SOUL)
            AgentStateFilesRepository.write(AgentStateFile.SOUL, current.revision, snapshot.content)
        }
    }

    @Test
    fun memoryPermissionIsRecheckedImmediatelyBeforeExecution() {
        val enabled = AtomicBoolean(true)
        val tools = tools(memoryEnabled = enabled::get)
        enabled.set(false)

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-memory",
                name = "memory_get",
                argumentsJson = "{}",
            ),
        )

        assertEquals("MEMORY_DISABLED", JSONObject(result.content).getString("code"))
        assertEquals(true, result.sensitive)
        tools.close()
    }

    @Test
    fun roleplayCannotWriteRealMemoryEvenWithAStaleToolDeclaration() {
        val tools = tools(memoryEnabled = { true }, memoryWritable = false)
        try {
            val result = tools.execute(AgentModelClient.ToolCall("write", "memory_write", "{}"))
            assertEquals("REAL_MEMORY_READ_ONLY", JSONObject(result.content).getString("code"))
            assertTrue(result.sensitive)
        } finally {
            tools.close()
        }
    }

    @Test
    fun foregroundToolIsRejectedWhenEntrySurfaceIsNotReady() {
        val tools = tools(
            beforeToolExecution = {
                ToolExecutionDecision.Reject(
                    code = "ENTRY_SURFACE_NOT_READY",
                    message = "入口窗口尚未确认关闭",
                )
            },
        )

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "tap",
                argumentsJson = "{\"x\":100,\"y\":200,\"coordinate_space\":\"screen\"}",
            ),
        )

        assertEquals("ENTRY_SURFACE_NOT_READY", JSONObject(result.content).getString("code"))
        tools.close()
    }

    @Test
    fun foregroundToolPropagatesAccessibilityGateFailure() {
        val tools = tools(
            beforeToolExecution = {
                ToolExecutionDecision.Reject(
                    code = "ACCESSIBILITY_PROTECTION_UNAVAILABLE",
                    message = "无障碍保护后端不可用",
                )
            },
        )

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "scroll",
                argumentsJson = "{\"direction\":\"down\"}",
            ),
        )
        val json = JSONObject(result.content)

        assertEquals("ACCESSIBILITY_PROTECTION_UNAVAILABLE", json.getString("code"))
        assertEquals("无障碍保护后端不可用", json.getString("message"))
        tools.close()
    }

    @Test
    fun screenshotCoordinatesRequireACurrentScreenshotCoordinateSpace() {
        val tools = tools()

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "tap",
                argumentsJson = "{\"x\":100,\"y\":200,\"coordinate_space\":\"screenshot\"}",
            ),
        )

        assertEquals("INVALID_ARGUMENT", JSONObject(result.content).getString("code"))
        tools.close()
    }

    @Test
    fun missingActionArgumentsDoNotBecomeZeroCoordinatesOrEmptyText() {
        val tools = tools()
        try {
            listOf(
                "tap" to """{"coordinate_space":"screen","y":10}""",
                "swipe" to """{"coordinate_space":"screen","y1":10,"x2":20,"y2":20}""",
                "type_text" to "{}",
                "set_clipboard" to "{}",
            ).forEach { (name, arguments) ->
                val result = tools.execute(AgentModelClient.ToolCall("missing", name, arguments))
                assertEquals(name, "INVALID_ARGUMENT", JSONObject(result.content).getString("code"))
            }
        } finally { tools.close() }
    }

    @Test
    fun missingAndNonTextInputDoNotChangeClipboardOrReachDeviceActions() {
        val context = RuntimeEnvironment.getApplication() as Context
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "existing text"))
        tools().use { tools ->
            listOf("type_text", "input_text", "replace_text", "set_clipboard", "paste_text", "wait_for_text").forEach { name ->
                listOf("{}", """{"text":null}""", """{"text":{"value":"replacement"}}""").forEach { args ->
                    val result = JSONObject(tools.execute(AgentModelClient.ToolCall("invalid-$name", name, args)).content)
                    assertEquals(result.toString(), "INVALID_ARGUMENT", result.getString("code"))
                    assertEquals("existing text", clipboard.primaryClip!!.getItemAt(0).text.toString())
                }
            }
            val cleared = JSONObject(tools.execute(AgentModelClient.ToolCall("clear", "set_clipboard", """{"text":""}""")).content)
            assertTrue(cleared.toString(), cleared.getBoolean("ok"))
            assertEquals("", clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
    }

    @Test
    fun coordinateToolsRequireExplicitCoordinateSpace() {
        val tools = tools()
        listOf(
            "{\"x\":100,\"y\":200}",
            "{\"x\":100,\"y\":200,\"coordinate_space\":\"pixel\"}",
            "{\"x\":1000,\"y\":200,\"coordinate_space\":\"normalized\"}",
        ).forEach { arguments ->
            val result = tools.execute(AgentModelClient.ToolCall(id = "call-1", name = "tap", argumentsJson = arguments))
            assertEquals(arguments, "INVALID_ARGUMENT", JSONObject(result.content).getString("code"))
        }
        tools.close()
    }

    @Test
    fun typeTextRejectsInvalidModesBeforeTouchingTheScreen() {
        val tools = tools()
        listOf(
            "{\"text\":\"hi\",\"mode\":\"paste\"}",
            "{\"text\":\"\",\"mode\":\"append\"}",
            "{\"text\":\"hi\",\"mode\":\"append\",\"index\":1}",
        ).forEach { arguments ->
            val result = tools.execute(AgentModelClient.ToolCall(id = "call-1", name = "type_text", argumentsJson = arguments))
            assertEquals(arguments, "INVALID_ARGUMENT", JSONObject(result.content).getString("code"))
        }
        // 无障碍未连接时 replace 明确失败，不会退回到盲发按键。
        val replace = tools.execute(AgentModelClient.ToolCall(id = "call-2", name = "type_text", argumentsJson = "{\"text\":\"hi\"}"))
        assertEquals("ACCESSIBILITY_UNAVAILABLE", JSONObject(replace.content).getString("code"))
        tools.close()
    }

    @Test
    fun textInputWithoutAccessibilityDoesNotSendBlindShellKeys() {
        val tools = tools()

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-1",
                name = "input_text",
                argumentsJson = "{\"text\":\"hello\"}",
            ),
        )

        assertEquals("ACCESSIBILITY_UNAVAILABLE", JSONObject(result.content).getString("code"))
        tools.close()
    }

    @Test
    fun defaultScreenObservationReturnsTreeWithoutImage() {
        var received: AgentScreenObservationContract.Options? = null
        val tools = tools(
            screenObservationProvider = { options ->
                received = options
                observation(
                    observationId = "o-tree",
                    screenshotRequested = false,
                )
            },
        )

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "observe-tree",
                name = "observe_screen",
                argumentsJson = "{}",
            ),
        )
        val content = JSONObject(result.content)

        assertFalse(checkNotNull(received).includeScreenshot)
        assertTrue(checkNotNull(received).includeUiTree)
        assertEquals(60, checkNotNull(received).maxNodes)
        assertEquals("o-tree", content.getString("observation_id"))
        assertFalse(content.getJSONObject("screenshot").getBoolean("requested"))
        assertTrue(result.images.isEmpty())
        tools.close()
    }

    @Test
    fun explicitScreenshotRefreshesTreeAndReturnsImage() {
        var received: AgentScreenObservationContract.Options? = null
        val image = AgentModelClient.ModelImage(
            reference = "data:image/webp;base64,AA==",
            mimeType = "image/webp",
            bytes = 1,
            width = 1080,
            height = 2400,
            source = "screen",
        )
        val tools = tools(
            screenObservationProvider = { options ->
                received = options
                observation(
                    observationId = "o-image",
                    screenshotRequested = true,
                    image = image,
                )
            },
        )

        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "observe-image",
                name = "observe_screen",
                argumentsJson = """{"include_screenshot":true}""",
            ),
        )

        assertTrue(checkNotNull(received).includeScreenshot)
        assertTrue(checkNotNull(received).includeUiTree)
        assertEquals("o-image", JSONObject(result.content).getString("observation_id"))
        assertEquals(listOf(image), result.images)
        tools.close()
    }

    @Test
    fun disabledIndividualToolReturnsToolDisabledErrorCode() {
        val tools = AgentLocalTools(
            context = RuntimeEnvironment.getApplication() as Context,
            logger = NoOpLogger,
            browserRunId = "test-run",
            rootAvailable = { true },
            deviceSensitiveReadToolsEnabled = { true },
            isToolEnabled = { it != "read_sms_code" },
        )
        val result = tools.execute(
            AgentModelClient.ToolCall(
                id = "call-disabled",
                name = "read_sms_code",
                argumentsJson = "{}",
            ),
        )
        val json = JSONObject(result.content)
        assertFalse(json.getBoolean("ok"))
        assertEquals("TOOL_DISABLED", json.getString("code"))
        assertTrue(result.sensitive)
        tools.close()
    }

    @Test
    fun recipeExecutionUsesTheRunPermissionsForEveryStepIncludingComposedRecipes() {
        val context = RuntimeEnvironment.getApplication() as Context
        val store = AgentToolRecipeRepository.get(context)
        val original = store.all()
        var rootGranted = false
        var recipesEnabled = true
        fun recipe(name: String, step: ToolRecipeStep) = ToolRecipe(
            name, "Fixture", JSONObject().put("type", "object").put("properties", JSONObject()), listOf(step),
        )
        val recipes = listOf(
            recipe("plain_fixture", ToolRecipeStep.Literal("fixture executed")),
            recipe("web_fixture", ToolRecipeStep.HttpRequest("https://example.invalid")),
            recipe("file_fixture", ToolRecipeStep.FileRead("/tmp/eta-fixture")),
            recipe("read_fixture", ToolRecipeStep.SettingsRead("system", "fixture")),
            recipe("write_fixture", ToolRecipeStep.SettingsWrite("system", "fixture", "1")),
            recipe("root_fixture", ToolRecipeStep.RootShell("id")),
            recipe("composed_fixture", ToolRecipeStep.Compose("web_fixture")),
        )
        try {
            store.restoreBackup(recipes)
            AgentLocalTools(
                context = context,
                logger = NoOpLogger,
                recipeToolsEnabled = { recipesEnabled },
                browserToolsEnabled = { false },
                terminalToolsEnabled = { false },
                deviceSensitiveReadToolsEnabled = { false },
                deviceSensitiveActionToolsEnabled = { false },
                rootAvailable = { rootGranted },
                isToolEnabled = { true },
            ).use { tools ->
                fun call(name: String) = JSONObject(tools.execute(AgentModelClient.ToolCall(name, name, "{}")).content)
                assertEquals("fixture executed", call("recipe_plain_fixture").getString("result"))
                assertEquals("ROOT_REQUIRED", call("recipe_root_fixture").getString("code"))
                rootGranted = true
                for (name in listOf("web", "file", "read", "write", "root", "composed")) {
                    assertEquals(name, "RECIPE_STEP_DISABLED", call("recipe_${name}_fixture").getString("code"))
                }
                recipesEnabled = false
                assertEquals("RECIPES_UNAVAILABLE", call("recipe_plain_fixture").getString("code"))
                assertEquals("RECIPES_UNAVAILABLE", call("eta_list_recipes").getString("code"))
            }
        } finally {
            store.restoreBackup(original)
        }
    }

    @Test
    fun unattendedExecutorPermitsOnlyThePublishedLocalReadPaths() {
        val reached = mutableListOf<String>()
        tools(
            readOnlyFilesEnabled = { true },
            unattendedPatrol = true,
            sensitiveReadEnabled = { true },
            rootAvailable = { true },
            beforeToolExecution = { name ->
                reached += name
                ToolExecutionDecision.Reject("TEST_REACHED_READ", "Stop before contacting the real device")
            },
        ).use { executor ->
            fun code(name: String) = JSONObject(executor.execute(AgentModelClient.ToolCall(name, name, "{}")).content)
                .getString("code")
            val reads = setOf("read_file", "glob_files", "grep_files", "list_directory", "stat_file", "read_image",
                "inspect_obsidian_vault", "read_folo_updates", "get_reading_progress", "search_browser_history", "top_battery_apps")
            reads.forEach { assertEquals(it, "TEST_REACHED_READ", code(it)) }
            setOf(
                "write_file", "edit_file", "terminal", "terminal_job", "terminal_daemon",
                "eta_author_tool", "eta_delete_recipe", "eta_list_recipes", "assistant_state_write",
                "tap", "open_uri", "set_alarm", "set_timer", "set_volume", "media_control",
                "set_setting", "set_device_state", "app_state_control",
            ).forEach {
                assertEquals(it, "PATROL_READ_ONLY", code(it))
            }
            assertEquals(reads, reached.toSet())
        }
    }

    @Test
    fun unattendedExecutorRunsReadOnlyRecipeAndRejectsNestedMutation() {
        val context = RuntimeEnvironment.getApplication() as Context
        val store = AgentToolRecipeRepository.get(context)
        val source = ToolRecipe("patrol_fixture_reader", "Read fixture",
            JSONObject().put("type", "object").put("properties", JSONObject()),
            listOf(ToolRecipeStep.Literal("unchanged")))
        val nested = source.copy(name = "patrol_fixture_nested", steps = listOf(ToolRecipeStep.Compose(source.name)))
        try {
            store.save(source)
            store.save(nested)
            AgentLocalTools(context, NoOpLogger, terminalToolsEnabled = { false },
                readOnlyFileToolsEnabled = { true }, unattendedPatrol = true,
                recipeToolsEnabled = { true }, memoryWritable = false, rootAvailable = { false }).use { executor ->
                fun call() = JSONObject(executor.execute(AgentModelClient.ToolCall("recipe", nested.modelToolName, "{}")).content)
                val snapshot = executor.recipeSnapshot(false)
                assertTrue(snapshot.schema(nested.modelToolName) != null)
                val groups = snapshot.deferredGroups()
                assertTrue(groups.any { nested.modelToolName in it.toolNames })
                assertTrue(AgentToolGroups.indexMessage(groups, searchEnabled = true).orEmpty().contains(nested.name))
                assertEquals("unchanged", call().getString("result"))
                val write = ToolRecipeStep.FileWrite("/sdcard/eta-patrol-fixture.txt", "changed")
                store.save(source.copy(steps = listOf(write)))
                assertEquals(listOf(write), store.find(source.name)?.steps)
                val updated = executor.recipeSnapshot(false)
                assertTrue(updated.schema(nested.modelToolName) == null)
                assertTrue(updated.deferredGroups().none { nested.modelToolName in it.toolNames })
                assertEquals("RECIPE_NOT_READ_ONLY", call().getString("code"))
            }
        } finally {
            store.delete(nested.name)
            store.delete(source.name)
        }
    }

    @Test
    fun unattendedQueryWrapperFailsClosedAndPresentsActualQuotedArguments() {
        val context = RuntimeEnvironment.getApplication() as Context
        val store = AgentToolRecipeRepository.get(context)
        val recipe = ToolRecipe("patrol_query_fixture", "Check shell wrapper approval",
            JSONObject().put("type", "object").put("properties", JSONObject()),
            listOf(ToolRecipeStep.RootShell("sh /data/local/tmp/eta/fixture.sh query '{{action}}'")))
        try {
            store.save(recipe)
            fun perform(approve: ((String, ToolRiskAssessment) -> AgentModelClient.ToolResult?)?) =
                AgentLocalTools(context, NoOpLogger, terminalToolsEnabled = { false },
                    readOnlyFileToolsEnabled = { true }, unattendedPatrol = true, approvePatrolQuery = approve,
                    recipeToolsEnabled = { true }, memoryWritable = false, rootAvailable = { true }).use { executor ->
                    JSONObject(executor.execute(AgentModelClient.ToolCall("query", recipe.modelToolName,
                        JSONObject().put("action", "status").toString())).content).getString("code")
                }
            assertEquals("APPROVAL_REQUIRED", perform(null))
            assertEquals("APPROVAL_DENIED", perform { command, assessment ->
                assertEquals("sh /data/local/tmp/eta/fixture.sh query 'status'", command)
                assertEquals("/data/local/tmp/eta/fixture.sh", assessment.target)
                assertFalse(assessment.canGrantAlways)
                assertFalse(assessment.canGrantConversation)
                AgentModelClient.ToolResult("""{"ok":false,"code":"APPROVAL_DENIED","message":"Denied"}""")
            })
        } finally {
            store.delete(recipe.name)
        }
    }

    private fun tools(
        terminalEnabled: () -> Boolean = { false },
        browserEnabled: () -> Boolean = { false },
        memoryEnabled: () -> Boolean = { false },
        memoryWritable: Boolean = true,
        readOnlyOpenViking: Boolean = false,
        rootAvailable: () -> Boolean = { false },
        sensitiveReadEnabled: () -> Boolean = { false },
        screenObservationProvider: (
            (AgentScreenObservationContract.Options) -> RootShellDeviceController.Observation
        )? = null,
        beforeToolExecution: (String) -> ToolExecutionDecision = {
            ToolExecutionDecision.Allow
        },
        guiControl: GuiControlCoordinator.RunControl? = null,
        readOnlyFilesEnabled: () -> Boolean = terminalEnabled,
        unattendedPatrol: Boolean = false,
    ): AgentLocalTools =
        AgentLocalTools(
            context = RuntimeEnvironment.getApplication() as Context,
            logger = NoOpLogger,
            browserRunId = "test-run",
            terminalToolsEnabled = terminalEnabled,
            readOnlyFileToolsEnabled = readOnlyFilesEnabled,
            unattendedPatrol = unattendedPatrol,
            browserToolsEnabled = browserEnabled,
            memoryToolsEnabled = memoryEnabled,
            memoryWritable = memoryWritable,
            readOnlyOpenViking = readOnlyOpenViking,
            rootAvailable = rootAvailable,
            deviceSensitiveReadToolsEnabled = sensitiveReadEnabled,
            screenObservationProvider = screenObservationProvider,
            beforeToolExecution = beforeToolExecution,
            guiControl = guiControl,
        )

    private fun observation(
        observationId: String,
        screenshotRequested: Boolean,
        image: AgentModelClient.ModelImage? = null,
    ): RootShellDeviceController.Observation {
        val elementObservation = RootShellDeviceController.ElementObservation(
            id = observationId,
            source = RootShellDeviceController.ElementSource.ACCESSIBILITY,
            packageName = "example.app",
            windowId = 1,
            nodes = emptyList(),
            maxNodes = 60,
            truncated = false,
        )
        val content = JSONObject()
            .put("ok", true)
            .put("tool", "observe_screen")
            .put("observation_id", observationId)
            .put(
                "screenshot",
                JSONObject()
                    .put("requested", screenshotRequested)
                    .put("attached", image != null),
            )
            .toString()
        return RootShellDeviceController.Observation(
            content = content,
            image = image,
            elementObservation = elementObservation,
            coordinateSpace = image?.let {
                RootShellDeviceController.CoordinateSpace(
                    screenWidth = 1080,
                    screenHeight = 2400,
                    screenshotWidth = checkNotNull(it.width),
                    screenshotHeight = checkNotNull(it.height),
                )
            },
        )
    }

    private object NoOpLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
