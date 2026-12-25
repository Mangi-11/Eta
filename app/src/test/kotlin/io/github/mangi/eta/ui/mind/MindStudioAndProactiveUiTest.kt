package io.github.mangi.eta.ui.mind

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.mangi.eta.R
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.mind.PendingActionProposal
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.app.AgentAppTheme
import io.github.mangi.eta.ui.components.chat.ProactiveLeadActionBlock
import io.github.mangi.eta.ui.components.chat.ProactiveOriginMarker
import io.github.mangi.eta.ui.components.chat.QuietDeskNoteList
import io.github.mangi.eta.ui.components.pane.ConversationSidePaneScaffold
import io.github.mangi.eta.ui.components.pane.rememberConversationPaneState
import io.github.mangi.eta.ui.model.AgentMemoryAction
import io.github.mangi.eta.ui.model.AgentMemoryUiState
import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.model.MindBriefSummaryUi
import io.github.mangi.eta.ui.model.MindPulseUiState
import io.github.mangi.eta.ui.model.MindStudioCallbacks
import io.github.mangi.eta.ui.model.MindVolumeUiState
import io.github.mangi.eta.ui.model.ProactiveConversationLeadUi
import io.github.mangi.eta.ui.model.ProactiveDispatchUi
import io.github.mangi.eta.ui.model.ProactiveHomeCallbacks
import io.github.mangi.eta.ui.model.ProactivePendingActionUi
import io.github.mangi.eta.ui.screens.memory.AgentMemoryScreen
import io.github.mangi.eta.ui.state.AgentMemoryStore
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class MindStudioAndProactiveUiTest {

    @Suppress("DEPRECATION")
    @Before
    fun resetLocaleForDeterministicAssertions() {
        val resources = RuntimeEnvironment.getApplication().resources
        val configuration = Configuration(resources.configuration).apply {
            setLocale(Locale.US)
        }
        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    @Test
    fun mindStudioThreeTabsPulseBannerBriefsAndRawModeWork() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val recomposeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(recomposeScope.coroutineContext)

        val focusMarkdown = "# 正在关注\n\n## 正在跟进\n- 跟进下周二 **CA1501** 出差航班动态\n\n## 近期动态\n- 周五前确认报销单据 [至 12-27]\n\n## 待办想法"
        val memoryMarkdown = "# 核心记忆\n\n## 职业背景\n自由段落说明（工号 `80423027`）\n\n## 时间线\n- 偏好 **靠窗座位** 与 `Kotlin` 简洁结论\n- 第二条历史时间线记录"
        val rapportMarkdown = "# 提醒偏好\n\n## 打扰时机\n- 夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰"

        fun volumeUi(volume: MindVolume, content: String): MindVolumeUiState {
            val sections = AgentMemoryStore.projectStructuredSections(volume, content)
            return MindVolumeUiState(
                volume = volume,
                draft = content,
                savedContent = content,
                savedRevision = "rev-${volume.wireName}",
                draftBytes = content.toByteArray(Charsets.UTF_8).size,
                maxBytes = volume.maxBytes,
                sections = sections,
            )
        }

        val volumesMap = mapOf(
            MindVolume.FOCUS to volumeUi(MindVolume.FOCUS, focusMarkdown),
            MindVolume.MEMORY to volumeUi(MindVolume.MEMORY, memoryMarkdown),
            MindVolume.RAPPORT to volumeUi(MindVolume.RAPPORT, rapportMarkdown),
        )

        val selectedVolumes = mutableListOf<MindVolume>()
        val forgottenItems = mutableListOf<Pair<MindVolume, String>>()
        var manualPulseClicks = 0
        var uiState by mutableStateOf(
            AgentMemoryUiState(
                isLoading = false,
                enabled = true,
                activeVolume = MindVolume.FOCUS,
                draft = focusMarkdown,
                savedContent = focusMarkdown,
                draftBytes = volumesMap.getValue(MindVolume.FOCUS).draftBytes,
                maxBytes = MindVolume.FOCUS.maxBytes,
                volumes = volumesMap,
                briefs = listOf(
                    MindBriefSummaryUi(
                        slug = "flight-check",
                        title = "出差直飞航班对比简报",
                        summary = "已对比早班与午班准点率及退改条款",
                    ),
                ),
                pulseState = MindPulseUiState.Running(
                    stageLabel = "整理近期航班脉络",
                    startedAtMs = 1_000L,
                ),
            ),
        )

        val callbacks = MindStudioCallbacks(
            onSelectVolume = { nextVolume ->
                selectedVolumes += nextVolume
                val target = volumesMap.getValue(nextVolume)
                uiState = uiState.copy(
                    activeVolume = nextVolume,
                    draft = target.draft,
                    savedContent = target.savedContent,
                    draftBytes = target.draftBytes,
                    maxBytes = target.maxBytes,
                )
            },
            onToggleRawMarkdownMode = {
                uiState = uiState.copy(isRawMarkdownMode = !uiState.isRawMarkdownMode)
            },
            onTriggerManualPulse = { manualPulseClicks++ },
            onForgetItem = { volume, item -> forgottenItems += volume to item.text },
        )
        uiState = uiState.copy(callbacks = callbacks)

        try {
            mountWithDeterministicRecomposer(activity, recomposeScope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    AgentMemoryScreen(
                        state = uiState,
                        onAction = { action ->
                            if (action is AgentMemoryAction.DraftChanged) {
                                val vol = uiState.activeVolume
                                val updatedVol = uiState.volumes.getValue(vol).copy(
                                    draft = action.content,
                                    draftBytes = action.content.toByteArray(Charsets.UTF_8).size,
                                )
                                uiState = uiState.copy(
                                    draft = action.content,
                                    draftBytes = updatedVol.draftBytes,
                                    volumes = uiState.volumes + (vol to updatedVol),
                                )
                            }
                        },
                    )
                }
            }

            repeat(6) { pumpFrames(activity, frameClock) }

            val focusTabLabel = activity.getString(R.string.mind_tab_focus)
            val memoryTabLabel = activity.getString(R.string.mind_tab_memory)
            val rapportTabLabel = activity.getString(R.string.mind_tab_rapport)
            val expectedRunningBanner = activity.getString(
                R.string.mind_pulse_running_prefix,
                "整理近期航班脉络",
            )

            val initialTexts = collectAllTexts(activity)
            assertTrue("Expected Focus tab label", initialTexts.contains(focusTabLabel))
            assertTrue("Expected Memory tab label", initialTexts.contains(memoryTabLabel))
            assertTrue("Expected Rapport tab label", initialTexts.contains(rapportTabLabel))
            assertTrue("Expected live pulse banner", initialTexts.contains(expectedRunningBanner))
            assertTrue(
                "Expected inline Markdown stripped bold markers in focus item",
                initialTexts.contains("跟进下周二 CA1501 出差航班动态"),
            )
            assertTrue("Expected stripped fade body text", initialTexts.contains("周五前确认报销单据"))
            assertTrue(
                "Expected separated fade-until caption",
                initialTexts.contains(activity.getString(R.string.mind_item_fade_until, "12-27")),
            )
            assertTrue("Expected research brief title on Focus tab", initialTexts.contains("出差直飞航班对比简报"))
            assertFalse(
                "Populated cards should not repeat loud blue add rows",
                initialTexts.contains(activity.getString(R.string.mind_item_add_action)),
            )

            // 整理结束后顶栏「立即整理」按钮可点击触发
            uiState = uiState.copy(pulseState = MindPulseUiState.Idle)
            repeat(6) { pumpFrames(activity, frameClock) }
            clickByLabel(activity, activity.getString(R.string.mind_action_pulse_now))
            assertEquals(1, manualPulseClicks)

            // 切换至「长期记忆」：自由段落与列表项均按原生 StaticMarkdown 渲染，且可开启「逐条删除」逐个点删
            clickByLabel(activity, memoryTabLabel)
            repeat(18) { pumpFrames(activity, frameClock) }
            assertEquals(MindVolume.MEMORY, uiState.activeVolume)
            val memoryTexts = collectAllTexts(activity)
            assertTrue(
                "Expected rendered freeform Markdown paragraph in Memory tab",
                memoryTexts.any { it.contains("80423027") },
            )
            assertTrue(
                "Expected rendered Markdown bullet under timeline section",
                memoryTexts.any { it.contains("靠窗座位") && it.contains("Kotlin") },
            )
            assertTrue("Expected timeline section header", memoryTexts.contains("时间线"))
            assertFalse(
                "Empty `# 核心记忆` H1 wrapper must not produce an empty section header",
                memoryTexts.contains("核心记忆"),
            )

            // 在「长期记忆」直接点击单条记录即可编辑或删除，无需额外管理模式
            clickByLabel(activity, "第二条历史时间线记录")
            repeat(8) { pumpFrames(activity, frameClock) }
            clickByLabel(activity, activity.getString(R.string.mind_item_forget_action))
            repeat(8) { pumpFrames(activity, frameClock) }
            clickByLabel(activity, activity.getString(R.string.mind_item_forget_action))
            repeat(8) { pumpFrames(activity, frameClock) }
            assertEquals(
                listOf(MindVolume.MEMORY to "第二条历史时间线记录"),
                forgottenItems,
            )
            forgottenItems.clear()

            clickByLabel(activity, rapportTabLabel)
            repeat(18) { pumpFrames(activity, frameClock) }
            assertEquals(MindVolume.RAPPORT, uiState.activeVolume)
            assertTrue(
                "Expected rapport entry after switching to Rapport tab",
                collectAllTexts(activity).contains("夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰"),
            )
            assertTrue(selectedVolumes.containsAll(listOf(MindVolume.MEMORY, MindVolume.RAPPORT)))

            // 通过右上角更多菜单打开切换至 Markdown 源码编辑视图，再一键返回阅读视图
            clickByLabel(activity, activity.getString(R.string.action_more))
            repeat(8) { pumpFrames(activity, frameClock) }
            assertTrue(
                "More menu should house Version History",
                collectAllTexts(activity).contains(activity.getString(R.string.mind_action_history)),
            )
            clickByLabel(activity, activity.getString(R.string.mind_menu_raw_markdown))
            repeat(8) { pumpFrames(activity, frameClock) }

            assertTrue("Expected raw markdown mode enabled", uiState.isRawMarkdownMode)
            val rawTexts = collectAllTexts(activity)
            assertTrue("Expected RAPPORT.md header in raw mode", rawTexts.contains("RAPPORT.md"))

            clickByLabel(activity, activity.getString(R.string.mind_menu_structured_view))
            repeat(8) { pumpFrames(activity, frameClock) }
            assertFalse("Expected return to reading view", uiState.isRawMarkdownMode)

            // 点击结构化条目进入编辑弹窗，并可通过弹窗内的「删除」入口触发删除与静默防重提
            clickByLabel(activity, "夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰")
            repeat(8) { pumpFrames(activity, frameClock) }
            clickByLabel(activity, activity.getString(R.string.mind_item_forget_action))
            repeat(8) { pumpFrames(activity, frameClock) }
            clickByLabel(activity, activity.getString(R.string.mind_item_forget_action))
            repeat(8) { pumpFrames(activity, frameClock) }
            assertEquals(
                listOf(MindVolume.RAPPORT to "夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰"),
                forgottenItems,
            )
        } finally {
            recomposer.cancel()
            recomposeScope.cancel()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun quietDeskAndProactiveThreadComponentsRenderAndHandleActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val recomposeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(recomposeScope.coroutineContext)

        val openedDispatchIds = mutableListOf<String>()
        val dismissedDispatchIds = mutableListOf<String>()
        val mutedDispatchIds = mutableListOf<String>()
        val approvedDispatchIds = mutableListOf<String>()
        val openedBriefSlugs = mutableListOf<String>()

        var leadState by mutableStateOf(
            ProactiveConversationLeadUi(
                dispatchId = "lead-dispatch-1",
                originSummary = "源于昨日提及的签证材料核对清单",
                briefSlug = "visa-checklist",
                isDismissed = false,
                pendingAction = ProactivePendingActionUi(
                    id = "prop-1",
                    title = "写入周四上午递签提醒",
                    summary = "将在系统日历新增 09:30 签证中心提醒",
                    toolName = "calendar",
                    status = PendingActionProposal.STATUS_PENDING,
                ),
            ),
        )

        val callbacks = ProactiveHomeCallbacks(
            onOpenDispatch = { openedDispatchIds += it },
            onDismissDispatch = { dismissedDispatchIds += it },
            onMuteDispatchTopic = { id ->
                mutedDispatchIds += id
                leadState = leadState.copy(isDismissed = true)
            },
            onApprovePendingAction = { id ->
                approvedDispatchIds += id
                leadState = leadState.copy(
                    pendingAction = leadState.pendingAction?.copy(
                        status = PendingActionProposal.STATUS_EXECUTED,
                    ),
                )
            },
        )

        val threeDispatches = listOf(
            ProactiveDispatchUi(
                id = "desk-1",
                topicKey = "flight",
                title = "航班登机口已变更至 B12",
                preview = "比原计划提前 15 分钟开始登机",
            ),
            ProactiveDispatchUi(
                id = "desk-2",
                topicKey = "weather",
                title = "目的地傍晚有阵雨",
                preview = "建议随身携带折叠伞",
            ),
            ProactiveDispatchUi(
                id = "desk-3",
                topicKey = "overflow",
                title = "不应在空态展示的第三张留笺",
                preview = "超出 2 张上限",
            ),
        )

        try {
            mountWithDeterministicRecomposer(activity, recomposeScope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        QuietDeskNoteList(
                            dispatches = threeDispatches,
                            compact = false,
                            onOpenDispatch = callbacks.onOpenDispatch,
                            onDismissDispatch = callbacks.onDismissDispatch,
                        )
                        ProactiveOriginMarker(
                            lead = leadState,
                            onClick = {},
                        )
                        ProactiveLeadActionBlock(
                            lead = leadState,
                            callbacks = callbacks,
                            onOpenBrief = { openedBriefSlugs += it },
                        )
                    }
                }
            }

            repeat(6) { pumpFrames(activity, frameClock) }

            val texts = collectAllTexts(activity)
            // 桌角留笺严格限制 ≤ 2 张
            assertTrue(texts.contains("航班登机口已变更至 B12"))
            assertTrue(texts.contains("目的地傍晚有阵雨"))
            assertFalse(
                "Quiet Desk must render at most 2 notes",
                texts.contains("不应在空态展示的第三张留笺"),
            )
            // AI 先开口会话溯源胶囊与待决提案渲染
            assertTrue(texts.contains("源于昨日提及的签证材料核对清单"))
            assertTrue(texts.contains("写入周四上午递签提醒"))

            // 点击第一张留笺打开会话，点击其忽略按钮记录负反馈
            clickByLabel(activity, "航班登机口已变更至 B12")
            assertEquals(listOf("desk-1"), openedDispatchIds)

            clickByLabel(activity, activity.getString(R.string.mind_inbox_dismiss_desc))
            assertEquals(listOf("desk-1"), dismissedDispatchIds)

            // 点击查看简报、批准执行待决动作与「不用盯这事了」
            clickByLabel(activity, activity.getString(R.string.mind_proactive_action_view_brief))
            assertEquals(listOf("visa-checklist"), openedBriefSlugs)

            val approveLabel = activity.getString(
                R.string.mind_proactive_action_approve_format,
                "写入周四上午递签提醒",
            )
            clickByLabel(activity, approveLabel)
            repeat(6) { pumpFrames(activity, frameClock) }
            assertEquals(listOf("lead-dispatch-1"), approvedDispatchIds)
            assertTrue(
                "Approved proposal should transition to executed state",
                collectAllTexts(activity).contains(activity.getString(R.string.mind_proactive_pending_executed)),
            )

            clickByLabel(activity, activity.getString(R.string.mind_proactive_action_stop_tracking))
            repeat(6) { pumpFrames(activity, frameClock) }
            assertEquals(listOf("lead-dispatch-1"), mutedDispatchIds)
            assertTrue(
                "Muted topic should display calm feedback",
                collectAllTexts(activity).contains(
                    activity.getString(R.string.mind_proactive_action_stopped_feedback),
                ),
            )
        } finally {
            recomposer.cancel()
            recomposeScope.cancel()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun conversationPaneHidesProactiveSectionWhenEmptyAndCapsAtThreeWhenUnread() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val recomposeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(recomposeScope.coroutineContext)

        val openedInboxIds = mutableListOf<String>()
        val dismissedInboxIds = mutableListOf<String>()

        var paneState by mutableStateOf(
            ConversationPaneUiState(
                conversations = listOf(
                    ConversationSummaryUi(
                        id = "conv-1",
                        title = "常规技术讨论",
                        preview = "查看架构文档",
                        timeLabel = "今天",
                        updatedAtMillis = 1_000L,
                        mode = ConversationModeUi.Chat,
                    ),
                ),
                selectedConversationId = "conv-1",
                searchQuery = "",
                proactiveDispatches = emptyList(),
                onOpenProactiveDispatch = { openedInboxIds += it.id },
                onDismissProactiveDispatch = { dismissedInboxIds += it },
            ),
        )

        try {
            mountWithDeterministicRecomposer(activity, recomposeScope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    val paneController = rememberConversationPaneState(initialOpen = true)
                    ConversationSidePaneScaffold(
                        state = paneState,
                        paneState = paneController,
                        backHandlerEnabled = true,
                        onSearchChange = { query -> paneState = paneState.copy(searchQuery = query) },
                        onNewConversation = {},
                        onConversationSelected = {},
                        onConversationTogglePin = {},
                        onConversationRename = {},
                        onConversationExport = {},
                        onConversationDelete = {},
                        onOpenSettings = {},
                        onOpenModelProviders = {},
                        onOpenScheduledTasks = {},
                        onOpenPermissions = {},
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }

            repeat(6) { pumpFrames(activity, frameClock) }
            val inboxSectionTitle = activity.getString(R.string.mind_inbox_section_title)

            // 1. 无未读主动来信时 0 占位呈现
            assertFalse(
                "Proactive inbox section must have zero placeholder when empty",
                collectAllTexts(activity).contains(inboxSectionTitle),
            )

            // 2. 注入 4 条未读主动来信时展示分组标题，且最多渲染 3 条
            paneState = paneState.copy(
                proactiveDispatches = listOf(
                    ProactiveDispatchUi(
                        id = "inbox-1",
                        topicKey = "t1",
                        title = "主动来信一：日程时间冲突提醒",
                        preview = "下午三点两场会议重叠",
                    ),
                    ProactiveDispatchUi(
                        id = "inbox-2",
                        topicKey = "t2",
                        title = "主动来信二：依赖库新版发布说明",
                        preview = "包含关键性能修复",
                    ),
                    ProactiveDispatchUi(
                        id = "inbox-3",
                        topicKey = "t3",
                        title = "主动来信三：快递取件码即将超时",
                        preview = "驿站今晚九点打烊",
                    ),
                    ProactiveDispatchUi(
                        id = "inbox-4",
                        topicKey = "t4",
                        title = "主动来信四：超出三条上限的隐藏项",
                        preview = "不展示",
                    ),
                ),
            )
            repeat(8) { pumpFrames(activity, frameClock) }

            val populatedTexts = collectAllTexts(activity)
            assertTrue("Proactive inbox section header must appear", populatedTexts.contains(inboxSectionTitle))
            assertTrue(populatedTexts.contains("主动来信一：日程时间冲突提醒"))
            assertTrue(populatedTexts.contains("主动来信二：依赖库新版发布说明"))
            assertTrue(populatedTexts.contains("主动来信三：快递取件码即将超时"))
            assertFalse(
                "Side pane proactive inbox must cap visible items at 3",
                populatedTexts.contains("主动来信四：超出三条上限的隐藏项"),
            )

            // 点击忽略按钮与点击来信条目均准确回调
            clickByLabel(activity, activity.getString(R.string.mind_inbox_dismiss_desc))
            assertEquals(listOf("inbox-1"), dismissedInboxIds)

            clickByLabel(activity, "主动来信二：依赖库新版发布说明")
            assertEquals(listOf("inbox-2"), openedInboxIds)
        } finally {
            recomposer.cancel()
            recomposeScope.cancel()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
    }

    private fun mountWithDeterministicRecomposer(
        activity: ComponentActivity,
        scope: CoroutineScope,
        recomposer: Recomposer,
        content: @Composable () -> Unit,
    ) {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composeView = ComposeView(activity).apply {
            setParentCompositionContext(recomposer)
            setContent(content)
        }
        activity.setContentView(composeView)
    }

    private fun collectAllTexts(activity: ComponentActivity): List<String> =
        collectSemanticsNodes(activity.window.decorView, unmerged = true).flatMap { node ->
            (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }) +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }

    private fun clickByLabel(activity: ComponentActivity, label: String) {
        val mergedTarget = collectSemanticsNodes(activity.window.decorView, unmerged = false).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && (
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label }
                )
        }
        val target = mergedTarget ?: collectSemanticsNodes(activity.window.decorView, unmerged = true)
            .firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) && (
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label }
                    )
            }
            ?: error("Expected clickable node with label '$label'")
        val clicked = target.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, clicked)
    }

    private fun pumpFrames(activity: ComponentActivity, frameClock: BroadcastFrameClock) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(4) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            measureAndLayoutActivity(activity)
            looper.idle()
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val decor = activity.window.decorView
        forceLayoutTree(decor)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
        decor.measure(widthSpec, heightSpec)
        decor.layout(0, 0, 1080, 2400)
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                forceLayoutTree(view.getChildAt(i))
            }
        }
    }

    private fun collectSemanticsNodes(root: View, unmerged: Boolean = false): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    runCatching {
                        val ownerField = child.javaClass.getMethod("getSemanticsOwner")
                        val semanticsOwner = ownerField.invoke(child)
                        val rootMethod = if (unmerged) "getUnmergedRootSemanticsNode" else "getRootSemanticsNode"
                        val rootNode = semanticsOwner.javaClass
                            .getMethod(rootMethod)
                            .invoke(semanticsOwner) as SemanticsNode
                        fun collect(node: SemanticsNode) {
                            result.add(node)
                            node.children.forEach(::collect)
                        }
                        collect(rootNode)
                    }.getOrNull()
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
