package io.github.mangi.eta.ui.app

import io.github.mangi.eta.ui.screens.assistant.PersonalAssistantHubScreen
import io.github.mangi.eta.ui.screens.assistant.AssistantStateFilesScreen
import io.github.mangi.eta.ui.screens.assistant.AssistantStateFileEditorScreen
import io.github.mangi.eta.ui.screens.assistant.ProactiveGoalsScreen
import io.github.mangi.eta.ui.screens.assistant.ProactiveGoalEditorScreen
import io.github.mangi.eta.ui.screens.assistant.ProactiveRoutinesAndFeedScreen
import io.github.mangi.eta.ui.screens.assistant.ApprovalGateSettingsScreen
import io.github.mangi.eta.ui.screens.assistant.ProactiveModelRoutingScreen
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.state.ToggleableState
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.OpenVikingSettings
import io.github.mangi.eta.ui.screens.memory.OpenVikingSettingsPage
import io.github.mangi.eta.ui.state.OpenVikingSettingsStore
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.ui.AgentResultCard
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.screens.settings.AppearanceSettingsScreen
import io.github.mangi.eta.ui.screens.settings.SettingsScreen
import io.github.mangi.eta.ui.model.AgentMemoryUiState
import io.github.mangi.eta.ui.model.AgentSkillsUiState
import io.github.mangi.eta.ui.model.AgentToolsUiState
import io.github.mangi.eta.ui.model.PermissionHealthItemUi
import io.github.mangi.eta.ui.model.PermissionHealthUiState
import io.github.mangi.eta.ui.model.PermissionStatusUi
import io.github.mangi.eta.ui.model.SkillItemUi
import io.github.mangi.eta.ui.model.ToolGroupUi
import io.github.mangi.eta.ui.model.ToolItemUi
import io.github.mangi.eta.ui.navigation.NewProviderType
import io.github.mangi.eta.ui.screens.prompts.PromptStudioScreen
import io.github.mangi.eta.ui.screens.prompts.PromptEditorScreen
import io.github.mangi.eta.ui.screens.prompts.PromptVersionsScreen
import io.github.mangi.eta.ui.screens.prompts.PromptPresetsScreen
import io.github.mangi.eta.ui.screens.prompts.PromptSnapshotsScreen
import io.github.mangi.eta.ui.screens.prompts.PromptSnapshotDetailScreen
import io.github.mangi.eta.ui.screens.prompts.PromptEffectiveScreen
import io.github.mangi.eta.ui.screens.prompts.PromptEffectiveItemScreen
import io.github.mangi.eta.ui.screens.prompts.PromptIntegrityScreen
import io.github.mangi.eta.ui.screens.providers.CommunityCatalogScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderDetailScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderListScreen
import io.github.mangi.eta.ui.screens.backup.DataBackupScreen
import io.github.mangi.eta.ui.screens.browser.AgentBrowserScreen
import io.github.mangi.eta.ui.screens.characters.CharacterLibraryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterMemoryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterPersonaScreen
import io.github.mangi.eta.ui.screens.enhance.SystemEnhanceScreen
import io.github.mangi.eta.ui.screens.mcp.McpServersScreen
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeStep
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import io.github.mangi.eta.ui.screens.tools.ToolRecipeEditScreen
import io.github.mangi.eta.ui.screens.tools.ToolRecipesScreen
import io.github.mangi.eta.ui.screens.memory.AgentMemoryScreen
import io.github.mangi.eta.ui.screens.permissions.PermissionHealthScreen
import io.github.mangi.eta.ui.screens.settings.AssistantOverlaySettingsScreen
import io.github.mangi.eta.ui.screens.settings.ConversationTitleSettingsScreen
import io.github.mangi.eta.ui.screens.skills.AgentSkillsScreen
import io.github.mangi.eta.ui.screens.subagent.SubagentSettingsScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxEnvironmentScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxFilesScreen
import io.github.mangi.eta.ui.screens.terminal.SharedFoldersScreen
import io.github.mangi.eta.ui.screens.terminal.WorkspaceScreen
import io.github.mangi.eta.ui.screens.tools.AgentToolsScreen
import io.github.mangi.eta.ui.screens.tools.WebToolsSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechOssScreen
import io.github.mangi.eta.ui.screens.voice.SpeechRecognitionScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSynthesisScreen
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.state.CharacterLibraryStore
import io.github.mangi.eta.ui.state.CommunityCatalogStore
import io.github.mangi.eta.ui.state.description

@RunWith(RobolectricTestRunner::class)
@Config(application = EtaApp::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class AppThemeAndScreensTest {

    @Test
    fun switchingThemeModePreservesStateAndUsesSystemDensity() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val baseDensity = activity.resources.displayMetrics.density

        var appearance by mutableStateOf(AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT))
        var resolvedDark by mutableStateOf<Boolean?>(null)
        var pageDensity by mutableStateOf(0f)
        var dialogDensity by mutableStateOf(0f)
        var mountCount = 0
        var latestDraft = ""

        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        fun settle() {
            repeat(6) {
                Snapshot.sendApplyNotifications()
                looper.idleFor(Duration.ofMillis(16))
                frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                forceLayoutTree(activity.window.decorView)
                measureAndLayoutActivity(activity)
                looper.idle()
            }
        }

        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(
                    appearance = appearance,
                    onResolvedDarkModeChange = { resolvedDark = it },
                ) {
                    var draftText by rememberSaveable { mutableStateOf("initial-draft") }
                    var counter by remember { mutableIntStateOf(1) }
                    LaunchedEffect(Unit) {
                        mountCount += 1
                        draftText = "edited-draft-$counter"
                    }
                    latestDraft = draftText
                    pageDensity = LocalDensity.current.density
                    Box(Modifier.size(100.dp))
                    Dialog(onDismissRequest = {}) {
                        dialogDensity = LocalDensity.current.density
                        Box(Modifier.size(40.dp))
                    }
                }
            }
            activity.setContentView(view)
            settle()

            assertEquals(false, resolvedDark)
            assertEquals(1, mountCount)
            assertEquals("edited-draft-1", latestDraft)
            assertEquals(baseDensity, pageDensity, 0.001f)
            assertEquals(baseDensity, dialogDensity, 0.001f)

            appearance = appearance.copy(themeMode = AppearanceThemeMode.DARK)
            settle()

            assertEquals(true, resolvedDark)
            assertEquals(1, mountCount)
            assertEquals("edited-draft-1", latestDraft)
            assertEquals(baseDensity, pageDensity, 0.001f)
            assertEquals(baseDensity, activity.resources.displayMetrics.density, 0.001f)
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun primaryAndSecondaryScreensComposeAndInteract() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val appInfo = activity.application.applicationInfo
        val previousLocaleConfig = ReflectionHelpers.getField<Int>(appInfo, "localeConfigRes")
        val recipeStore = AgentToolRecipeRepository.get(activity)
        val originalRecipes = recipeStore.all()
        val fixture = ToolRecipe(
            "fixture_recipe", "A fixture recipe", JSONObject().put("type", "object").put("properties", JSONObject()),
            listOf(ToolRecipeStep.Literal("fixture")), group = "Fixture group",
        )
        recipeStore.restoreBackup(listOf(fixture))

        var screenIndex by mutableIntStateOf(0)
        var backPressedCount = 0
        val baseDensity = activity.resources.displayMetrics.density
        var pageDensity = 0f

        val toolsState = AgentToolsUiState(
            groups = listOf(
                ToolGroupUi(
                    id = "device",
                    title = "设备控制",
                    tools = listOf(
                        ToolItemUi(id = "terminal", title = "终端", summary = "执行命令"),
                    ),
                ),
            ),
        )
        val skillsState = AgentSkillsUiState(
            isLoading = false,
            skills = listOf(
                SkillItemUi(
                    id = "demo-skill",
                    name = "Demo Skill",
                    description = "测试技能描述",
                    source = "builtin",
                    installed = true,
                    enabled = true,
                    capabilities = emptyList(),
                ),
            ),
        )
        val permissionsState = PermissionHealthUiState(
            items = listOf(
                PermissionHealthItemUi(
                    id = "overlay",
                    title = "悬浮窗权限",
                    summary = "用于显示运行胶囊",
                    status = PermissionStatusUi.Available,
                    primaryActionLabel = "已授权",
                ),
            ),
        )
        val memoryState = AgentMemoryUiState(
            isLoading = false,
            enabled = true,
            savedContent = "# Memory",
            draft = "# Memory",
        )
        val frameClock = BroadcastFrameClock()
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(storeScope.coroutineContext)
        val view = ComposeView(activity)
        val characterStore = CharacterLibraryStore(activity, storeScope)
        val catalogStore = CommunityCatalogStore(activity, storeScope)
        val browserSession = BrowserSessionRegistry.get("test-session")

        try {
            // Robolectric 的 ApplicationInfo 未载入 Manifest 引用的语言资源。
            ReflectionHelpers.setField(appInfo, "localeConfigRes", R.xml.locales_config)
            storeScope.launch { recomposer.runRecomposeAndApplyChanges() }
            view.setParentCompositionContext(recomposer)
            view.setContent {
                key(screenIndex) {
                    AgentAppTheme(appearance = AppearanceSettings(), provideGlassHost = true) {
                        pageDensity = LocalDensity.current.density
                        when (screenIndex) {
                            0 -> AppearanceSettingsScreen(onBack = { backPressedCount++ })
                            1 -> SettingsScreen(context = activity, onNavigate = {}, onBack = { backPressedCount++ })
                            2 -> ModelProviderListScreen(onNavigate = {}, onBack = { backPressedCount++ })
                            3 -> ModelProviderDetailScreen(
                                newType = NewProviderType.OpenAiCompatible,
                                onBack = { backPressedCount++ },
                            )
                            4 -> AgentToolsScreen(state = toolsState, onAction = {})
                            5 -> WebToolsSettingsScreen(onBack = { backPressedCount++ })
                            6 -> AgentSkillsScreen(state = skillsState, onAction = {})
                            7 -> SubagentSettingsScreen(onBack = { backPressedCount++ })
                            8 -> McpServersScreen(onNavigate = {}, onBack = { backPressedCount++ })
                            9 -> PermissionHealthScreen(state = permissionsState, onAction = {})
                            10 -> SystemEnhanceScreen(onAction = {})
                            11 -> DataBackupScreen(
                                context = activity,
                                onBack = { backPressedCount++ },
                                onExport = { error("unused") },
                                onImport = { error("unused") },
                            )
                            12 -> AgentMemoryScreen(state = memoryState, onAction = {})
                            13 -> SpeechSettingsScreen(onBack = { backPressedCount++ }, onNavigate = {})
                            14 -> SpeechRecognitionScreen(onBack = { backPressedCount++ }, onOpenOss = {})
                            15 -> SpeechSynthesisScreen(onBack = { backPressedCount++ })
                            16 -> SpeechOssScreen(onBack = { backPressedCount++ })
                            17 -> CommunityCatalogScreen(store = catalogStore, onNavigate = {}, onBack = { backPressedCount++ })
                            18 -> CharacterLibraryScreen(store = characterStore, onNavigate = {}, onBack = { backPressedCount++ })
                            19 -> CharacterPersonaScreen(store = characterStore, onBack = { backPressedCount++ })
                            20 -> CharacterMemoryScreen(id = "char-1", store = characterStore, onBack = { backPressedCount++ })
                            21 -> LinuxEnvironmentScreen(context = activity, onNavigate = {}, onBack = { backPressedCount++ })
                            22 -> LinuxFilesScreen(context = activity, distribution = "alpine", onBack = { backPressedCount++ })
                            23 -> SharedFoldersScreen(context = activity, onBack = { backPressedCount++ })
                            24 -> WorkspaceScreen(onBack = { backPressedCount++ })
                            25 -> AgentBrowserScreen(session = browserSession, onBack = { backPressedCount++ })
                            26 -> AgentResultCard(
                                state = AgentOverlayState(
                                    phase = AgentOverlayPhase.FINISHED,
                                    status = AgentOverlayStatus.ResultReady,
                                    detailText = "Task completed",
                                ),
                                onClose = {},
                                onOpenEta = {},
                            )
                            27 -> AgentAppRoot()
                            28 -> ConversationTitleSettingsScreen(onBack = { backPressedCount++ })
                            29 -> AssistantOverlaySettingsScreen(onBack = { backPressedCount++ })
                            30 -> ToolRecipesScreen(onEdit = {}, onBack = { backPressedCount++ })
                            31 -> ToolRecipeEditScreen(name = "fixture_recipe", onBack = { backPressedCount++ })
                            32 -> PromptStudioScreen(onBack = {}, onNavigate = {})
                            33 -> PromptEditorScreen(onBack = {})
                            34 -> PromptVersionsScreen(onBack = {})
                            35 -> PromptPresetsScreen(onBack = {}, onEditPreset = { _, _ -> })
                            36 -> PromptEditorScreen(onBack = {}, presetMode = true)
                            37 -> PromptSnapshotsScreen(onBack = {}, onOpen = {})
                            38 -> PromptSnapshotDetailScreen(fileName = "snapshot-test.json", onBack = {})
                            39 -> PromptEffectiveScreen(onBack = {}, onOpenSegment = { _, _ -> })
                            40 -> PromptEffectiveItemScreen(segment = -1, fileName = "snapshot-test.json", onBack = {})
                            41 -> PromptIntegrityScreen(onBack = {})
                            42 -> PersonalAssistantHubScreen(onNavigate = {}, onOpenChat = {}, onClearChat = {}, onBack = {}, requestNotifications = {})
                            43 -> AssistantStateFilesScreen(onNavigate = {}, onBack = {})
                            44 -> AssistantStateFileEditorScreen(fileName = "HEARTBEAT.md", onBack = {})
                            45 -> ProactiveGoalsScreen(onNavigate = {}, onBack = {}, requestNotifications = {})
                            46 -> ProactiveGoalEditorScreen(goalId = null, onBack = {})
                            47 -> ProactiveRoutinesAndFeedScreen(onNavigate = {}, onBack = {}, requestNotifications = {})
                            48 -> ApprovalGateSettingsScreen(pending = null, grants = emptyList(), onRevoke = {}, onClearGrants = {}, onBack = {})
                            49 -> ProactiveModelRoutingScreen(onBack = {})
                        }
                    }
                }
            }

            activity.setContentView(view)
            for (index in 0..49) {
                screenIndex = index
                repeat(3) { composeFrame(activity, frameClock) }
                assertEquals(baseDensity, pageDensity, 0.001f)
                val nodes = collectSemanticsNodes(activity.window.decorView)
                assertTrue(
                    "Expected non-empty semantics tree for screenIndex=$index",
                    nodes.isNotEmpty(),
                )
                val promptTitle = when (index) {
                    32 -> R.string.prompt_studio_title
                    33 -> R.string.prompt_studio_editor_title
                    34 -> R.string.prompt_studio_versions_title
                    35 -> R.string.prompt_preset_title
                    37 -> R.string.prompt_snapshot_title
                    38 -> R.string.prompt_snapshot_detail_title
                    39, 40 -> R.string.prompt_effective_title
                    41 -> R.string.prompt_integrity_title
                    else -> null
                }
                if (promptTitle != null) assertTrue("Expected prompt title for screenIndex=$index", showsText(activity, promptTitle))
                val assistantTitle = when (index) {
                    42 -> R.string.route_personal_assistant_hub
                    43 -> R.string.route_assistant_state_files
                    45 -> R.string.route_proactive_goals
                    46 -> R.string.assistant_goal_new
                    47 -> R.string.route_proactive_routines_feed
                    48 -> R.string.route_approval_gate_settings
                    49 -> R.string.route_proactive_model_routing
                    else -> null
                }
                if (assistantTitle != null) {
                    assertTrue("Expected assistant title for screenIndex=$index", showsText(activity, assistantTitle))
                }
                if (index == 42) {
                    assertTrue(showsText(activity, R.string.assistant_section_heartbeat))
                    assertTrue(showsText(activity, R.string.assistant_heartbeat_enabled))
                }
                if (index == 44) assertTrue(showsText(activity, "HEARTBEAT.md"))
                if (index == 36) {
                    assertTrue(showsText(activity, R.string.prompt_preset_editor_new) ||
                        showsText(activity, R.string.prompt_preset_editor_title))
                }
                if (index == 30) {
                    for (action in listOf(R.string.recipe_import, R.string.recipe_group_create)) {
                        assertTrue(nodes.any { node ->
                            activity.getString(action) in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                        })
                    }
                    awaitText(activity, frameClock, "Fixture group 1/1")
                    assertTrue(showsText(activity, "Fixture group · 1/1"))
                }
                if (index == 31) awaitText(activity, frameClock, activity.getString(R.string.recipe_group_select))
                if (index == 1 || index == 8 || index == 30) {
                    assertEquals("MCP exposure switch at screenIndex=$index", index == 8,
                        showsText(activity, R.string.tools_mcp_deferred_title))
                }
                if (index == 1 || index == 12) {
                    val openViking = showsText(activity, R.string.openviking_settings_title)
                    assertEquals("OpenViking entry at screenIndex=$index", index == 12, openViking)
                }
            }

            // 验证 AppearanceSettingsScreen 返回按钮语义点击可触发 onBack
            screenIndex = 0
            repeat(3) { composeFrame(activity, frameClock) }
            val backLabel = activity.getString(R.string.action_back)
            val backButtons = collectSemanticsNodes(activity.window.decorView, merged = true).filter { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == backLabel } == true
            }
            assertTrue(backButtons.isNotEmpty())
            val clicked = backButtons.first().config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(true, clicked)
            assertEquals(1, backPressedCount)
        } finally {
            view.disposeComposition()
            recomposer.cancel()
            storeScope.cancel()
            controller.pause().stop().destroy()
            ReflectionHelpers.setField(appInfo, "localeConfigRes", previousLocaleConfig)
            recipeStore.restoreBackup(originalRecipes)
        }
    }

    @Test
    fun openVikingRendersLoadingThenTheEnabledFormWithAdvancedFieldsCollapsed() {
        val original = runBlocking { SettingsDataStore.openVikingSettings() }
        runBlocking { SettingsDataStore.setOpenVikingSettings(OpenVikingSettings(enabled = true)) }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        val store = OpenVikingSettingsStore(activity, scope)
        val view = ComposeView(activity)
        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(appearance = AppearanceSettings()) {
                    OpenVikingSettingsPage(store, onBack = {})
                }
            }
            activity.setContentView(view)
            repeat(6) { composeFrame(activity, frameClock) }
            assertTrue(showsText(activity, R.string.openviking_loading))

            store.start()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!store.uiState.value.loaded && System.nanoTime() < deadline) {
                composeFrame(activity, frameClock)
                if (!store.uiState.value.loaded) Thread.sleep(5)
            }
            repeat(6) { composeFrame(activity, frameClock) }
            assertTrue(showsText(activity, R.string.openviking_enabled))
            assertFalse(showsText(activity, R.string.openviking_loading))
            assertFalse(showsText(activity, R.string.openviking_deadline))
            assertTrue(collectSemanticsNodes(activity.window.decorView).any { node ->
                node.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
            })
        } finally {
            view.disposeComposition()
            store.close()
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
            runBlocking { SettingsDataStore.setOpenVikingSettings(original) }
        }
    }

    private fun showsText(activity: ComponentActivity, resource: Int): Boolean =
        showsText(activity, activity.getString(resource))

    private fun showsText(activity: ComponentActivity, text: String): Boolean =
        collectSemanticsNodes(activity.window.decorView).any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
        }

    private fun awaitText(activity: ComponentActivity, frameClock: BroadcastFrameClock, text: String) {
        val deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos()
        while (!showsText(activity, text) && System.nanoTime() < deadline) {
            composeFrame(activity, frameClock)
            Thread.yield()
        }
        assertTrue("Expected visible text $text", showsText(activity, text))
    }

    private fun composeFrame(activity: ComponentActivity, frameClock: BroadcastFrameClock) {
        Snapshot.sendApplyNotifications()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(16))
        frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
        forceLayoutTree(activity.window.decorView)
        measureAndLayoutActivity(activity)
        looper.idle()
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) forceLayoutTree(view.getChildAt(index))
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val decor = activity.window.decorView
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
        decor.measure(widthSpec, heightSpec)
        decor.layout(0, 0, 1080, 2400)
    }

    private fun collectSemanticsNodes(root: View, merged: Boolean = false): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    runCatching {
                        val ownerField = child.javaClass.getMethod("getSemanticsOwner")
                        val semanticsOwner = ownerField.invoke(child)
                        val rootMethod = if (merged) "getRootSemanticsNode" else "getUnmergedRootSemanticsNode"
                        val rootNode = semanticsOwner.javaClass
                            .getMethod(rootMethod)
                            .invoke(semanticsOwner) as SemanticsNode
                        fun collect(node: SemanticsNode) {
                            result.add(node)
                            node.children.forEach(::collect)
                        }
                        collect(rootNode)
                    }
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    visitView(view.getChildAt(i))
                }
            }
        }
        visitView(root)
        return result
    }
}
