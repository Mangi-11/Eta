package io.github.mangi.eta.ui.app

import org.junit.Assert.assertTrue
import android.content.Context
import android.content.res.Configuration
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.provider.BuiltinProviders
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import io.github.mangi.eta.ui.state.description

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocaleResourcesTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        AppStrings.resetForTest()
    }

    @Test
    fun recipeGroupAndScheduledCapabilityLabelsFollowAllSupportedLocales() {
        val labels = mapOf(
            R.string.recipe_group_default to listOf("Default group", "默认分组", "預設群組"),
            R.string.recipe_group_select to listOf("Recipe group", "配方分组", "配方群組"),
            R.string.recipe_group_create to listOf("Create group", "创建分组", "建立群組"),
            R.string.recipe_group_rename to listOf("Rename group", "重命名分组", "重新命名群組"),
            R.string.scheduled_cap_recipe to listOf("Self-authored tools", "自建工具", "自建工具"),
        )
        listOf("en-US", "zh-CN", "zh-TW").forEachIndexed { index, locale ->
            labels.forEach { (id, expected) -> assertEquals(expected[index], localizedString(locale, id)) }
        }
    }

    @Test
    fun supportedLocalesSelectExpectedResourcesAndOthersFallBackToEnglish() {
        assertEquals("OpenViking Enhancement", localizedString("en-US", R.string.openviking_settings_title))
        assertEquals("OpenViking 增强", localizedString("zh-CN", R.string.openviking_settings_title))
        assertEquals("OpenViking 增強", localizedString("zh-TW", R.string.openviking_settings_title))
        assertEquals("Settings", localizedString("en-US", R.string.route_settings))
        assertEquals("设置", localizedString("zh-CN", R.string.route_settings))
        assertEquals("设置", localizedString("zh-SG", R.string.route_settings))
        assertEquals("設定", localizedString("zh-TW", R.string.route_settings))
        assertEquals("設定", localizedString("zh-HK", R.string.route_settings))
        assertEquals("昨日", localizedString("zh-TW", R.string.time_yesterday))
        assertEquals("Settings", localizedString("fr-FR", R.string.route_settings))
        assertEquals("Appearance & Theme", localizedString("en-US", R.string.appearance_title))
        assertEquals("外观与主题", localizedString("zh-CN", R.string.appearance_title))
        assertEquals("外觀與主題", localizedString("zh-TW", R.string.appearance_title))
        assertEquals("Appearance & Theme", localizedString("fr-FR", R.string.appearance_title))
        assertEquals("1 model", localizedQuantity("en-US", R.plurals.provider_models_count, 1))
        assertEquals("2 models", localizedQuantity("en-US", R.plurals.provider_models_count, 2))
    }

    @Test
    fun supplementalUiResourcesFollowLocaleWhileTechnicalTermsStayEnglish() {
        assertEquals("Current device", localizedString("en-US", R.string.capability_current_device))
        assertEquals("当前设备", localizedString("zh-CN", R.string.capability_current_device))
        assertEquals("目前裝置", localizedString("zh-TW", R.string.capability_current_device))
        assertEquals("Current device", localizedString("fr-FR", R.string.capability_current_device))
        assertEquals("Eta is running", localizedString("en-US", R.string.execution_title))
        assertEquals("Eta 正在运行", localizedString("zh-CN", R.string.execution_title))
        assertEquals("Eta 正在執行", localizedString("zh-TW", R.string.execution_title))
        assertEquals("Environment configuration", localizedString("en-US", R.string.linux_environment_configuration))
        assertEquals("环境配置", localizedString("zh-CN", R.string.linux_environment_configuration))
        assertEquals("環境設定", localizedString("zh-TW", R.string.linux_environment_configuration))
        assertEquals("View description", localizedString("en-US", R.string.ui_view_description))
        assertEquals("查看说明", localizedString("zh-CN", R.string.ui_view_description))
        assertEquals("查看說明", localizedString("zh-TW", R.string.ui_view_description))
        assertEquals("Retrying model request", localizedString("en-US", R.string.system_notice_model_retry))
        assertEquals("模型请求重试", localizedString("zh-CN", R.string.system_notice_model_retry))
        assertEquals("模型請求重試", localizedString("zh-TW", R.string.system_notice_model_retry))
        assertEquals("Auto-generate titles", localizedString("en-US", R.string.conversation_title_settings_title))
        assertEquals("自动生成对话标题", localizedString("zh-CN", R.string.conversation_title_settings_title))
        assertEquals("自動產生對話標題", localizedString("zh-TW", R.string.conversation_title_settings_title))
        assertEquals("Load MCP tools on demand", localizedString("en-US", R.string.tools_mcp_deferred_title))
        assertEquals("MCP 工具按需加载", localizedString("zh-CN", R.string.tools_mcp_deferred_title))
        assertEquals("MCP 工具按需載入", localizedString("zh-TW", R.string.tools_mcp_deferred_title))
        assertEquals("Allow model-authored tools", localizedString("en-US", R.string.settings_self_author_tools))
        assertEquals("允许模型自建工具", localizedString("zh-CN", R.string.settings_self_author_tools))
        assertEquals("允許模型自建工具", localizedString("zh-TW", R.string.settings_self_author_tools))
        assertEquals("The subagent was interrupted before it could return a complete result.",
            localizedString("en-US", R.string.subagent_interrupted_result))
        assertEquals("子智能体执行已中断，未取得完整结果。", localizedString("zh-CN", R.string.subagent_interrupted_result))
        assertEquals("子代理執行已中斷，未取得完整結果。", localizedString("zh-TW", R.string.subagent_interrupted_result))
        assertEquals("Floating assistant", localizedString("en-US", R.string.assistant_overlay_settings_title))
        assertEquals("全局浮窗助手", localizedString("zh-CN", R.string.assistant_overlay_settings_title))
        assertEquals("全域浮窗助手", localizedString("zh-TW", R.string.assistant_overlay_settings_title))
        assertEquals(
            "1 task is running. Return to Eta to check progress.",
            localizedQuantity("en-US", R.plurals.execution_summary, 1),
        )
        assertEquals(
            "2 tasks are running. Return to Eta to check progress.",
            localizedQuantity("en-US", R.plurals.execution_summary, 2),
        )
        assertEquals(
            "已导入 1 个文件，其余文件无法读取或超过 32 MiB",
            localizedQuantity("zh-CN", R.plurals.capability_workspace_partial_import, 1),
        )
        assertEquals(
            "已匯入 2 個檔案，其餘檔案無法讀取或超過 32 MiB",
            localizedQuantity("zh-TW", R.plurals.capability_workspace_partial_import, 2),
        )
        for (locale in listOf("en-US", "zh-CN", "zh-TW", "fr-FR")) {
            assertEquals("Skills", localizedString(locale, R.string.route_skills))
            assertEquals("API Key", localizedString(locale, R.string.speech_api_key))
        }
    }

    @Test
    fun promptStudioTitlesAndFieldStatisticsAreLocalized() {
        val titles = mapOf(
            R.string.prompt_studio_title to listOf("System Prompt Editor", "系统提示词编辑", "系統提示詞編輯"),
            R.string.prompt_studio_editor_title to listOf("Edit system prompt", "编辑系统提示词", "編輯系統提示詞"),
            R.string.prompt_studio_versions_title to listOf("Version history", "版本历史", "版本歷史"),
            R.string.prompt_preset_title to listOf("Presets, import and export", "预设与导入导出", "預設集與匯入匯出"),
            R.string.prompt_preset_editor_title to listOf("Edit preset", "编辑预设", "編輯預設集"),
            R.string.prompt_preset_editor_new to listOf("New preset", "新建预设", "新建預設集"),
            R.string.prompt_snapshot_title to listOf("Request snapshots", "请求快照", "请求快照"),
            R.string.prompt_snapshot_detail_title to listOf("Snapshot details", "快照详情", "快照详情"),
            R.string.prompt_effective_title to listOf("Effective system prompt", "当前生效提示词", "目前生效提示詞"),
            R.string.prompt_integrity_title to listOf("Prompt integrity", "提示词完整性", "提示詞完整性"),
            R.string.prompt_segment_full to listOf("Full system prompt", "完整系统提示词", "完整系統提示詞"),
        )
        listOf("en-US", "zh-CN", "zh-TW").forEachIndexed { index, locale ->
            applyLocale(locale)
            titles.forEach { (id, expected) ->
                assertEquals(expected[index], context.resources.getString(id))
            }
            assertEquals(
                listOf("2 characters · About 1 tokens · 6 bytes", "2 字 · 约 1 token · 6 字节", "2 字 · 約 1 token · 6 位元組")[index],
                context.resources.getString(R.string.prompt_field_stats, 2, 1, 6),
            )
        }
    }

    @Test
    fun externalizedModuleResourcesAndDynamicResolversFollowLocale() {
        AppStrings.init(context)

        assertEquals("Quick start", localizedString("en-US", R.string.scheduled_section_quick_start))
        assertEquals("快速开始", localizedString("zh-CN", R.string.scheduled_section_quick_start))
        assertEquals("快速開始", localizedString("zh-TW", R.string.scheduled_section_quick_start))

        assertEquals("Characters", localizedString("en-US", R.string.character_library_title))
        assertEquals("角色", localizedString("zh-CN", R.string.character_library_title))
        assertEquals("角色", localizedString("zh-TW", R.string.character_library_title))

        assertEquals("Add from models.dev", localizedString("en-US", R.string.catalog_i18n_title))
        assertEquals("从 models.dev 添加", localizedString("zh-CN", R.string.catalog_i18n_title))
        assertEquals("從 models.dev 新增", localizedString("zh-TW", R.string.catalog_i18n_title))

        assertEquals("Search the web", localizedString("en-US", R.string.trace_arg_web_search))
        assertEquals("搜索网页", localizedString("zh-CN", R.string.trace_arg_web_search))
        assertEquals("搜尋網頁", localizedString("zh-TW", R.string.trace_arg_web_search))

        assertEquals("Eta is listening", localizedString("en-US", R.string.voice_i18n_fg_listening))
        assertEquals("Eta 正在聆听", localizedString("zh-CN", R.string.voice_i18n_fg_listening))
        assertEquals("Eta 正在聆聽", localizedString("zh-TW", R.string.voice_i18n_fg_listening))

        assertEquals("Background command completed", localizedString("en-US", R.string.execution_bg_cmd_completed))
        assertEquals("后台命令已完成", localizedString("zh-CN", R.string.execution_bg_cmd_completed))
        assertEquals("背景指令已完成", localizedString("zh-TW", R.string.execution_bg_cmd_completed))

        // 验证动态解析器随语言切换实时更新，不在伴生对象或默认列表中静态固化。
        applyLocale("en-US")
        assertEquals(
            context.getString(R.string.subagent_i18n_explore_summary),
            SubagentProfile.EXPLORE.localizedSummary(),
        )
        assertEquals("Alibaba Bailian", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"))
        assertEquals("Custom Bailian", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "Custom Bailian"))

        applyLocale("zh-CN")
        assertEquals("只读探索与多源信息检索", SubagentProfile.EXPLORE.localizedSummary())
        assertEquals("阿里百炼", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"))

        applyLocale("zh-TW")
        assertEquals(
            context.getString(R.string.subagent_i18n_explore_summary),
            SubagentProfile.EXPLORE.localizedSummary(),
        )
        assertEquals(
            context.getString(R.string.provider_i18n_builtin_bailian),
            BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"),
        )
    }

    @Test
    fun assistantNavigationAndApprovalQueueAreLocalized() {
        val labels = listOf(
            R.string.route_personal_assistant to listOf("Personal Assistant", "个人助理", "個人助理"),
            R.string.assistant_approval_deny to listOf("Deny", "拒绝", "拒絕"),
            R.string.assistant_approval_once to listOf("Allow once", "仅此一次", "僅此一次"),
            R.string.assistant_schedule_overview to listOf("Live schedule", "实时排程", "即時排程"),
            R.string.assistant_health_title to listOf("Background reliability", "后台运行健康", "背景執行狀態"),
            R.string.assistant_background_inspection to listOf("Read local data during background patrols",
                "后台只读本地资料巡检", "背景唯讀本機資料巡檢"),
        )
        val queues = listOf("3 more waiting", "还有 3 项待审", "另有 3 項待審")
        listOf("en-US", "zh-CN", "zh-TW").forEachIndexed { index, locale ->
            labels.forEach { (id, expected) -> assertEquals(expected[index], localizedString(locale, id)) }
            assertEquals(queues[index], context.getString(R.string.assistant_approval_queue, 3))
            assertTrue(context.getString(R.string.assistant_schedule_health, "1", "2", "3", "4", "5").endsWith("5"))
            assertTrue(context.getString(R.string.assistant_state_revision, 32, "abc123").contains("abc123"))
        }
    }

    @Test
    fun heartbeatAndResultDestinationsUseAllSupportedLocales() {
        val locales = listOf("en-US", "zh-CN", "zh-TW")
        val labels = listOf("Heartbeat patrol", "心跳巡检", "心跳巡檢")
        val times = listOf("30 min", "30 分钟", "30 分鐘")
        val destinations = listOf("Result destination", "结果去向", "結果去向")
        locales.forEachIndexed { index, locale ->
            assertEquals(labels[index], localizedString(locale, R.string.assistant_heartbeat_title))
            assertEquals(destinations[index], localizedString(locale, R.string.scheduled_editor_session_mode))
            assertEquals(times[index], context.getString(R.string.assistant_heartbeat_minutes, 30))
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLocale(languageTag: String) {
        val resources = context.resources
        val configuration = Configuration(resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageTag))
        }
        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    private fun localizedString(languageTag: String, resourceId: Int): String {
        applyLocale(languageTag)
        return context.resources.getString(resourceId)
    }

    private fun localizedQuantity(languageTag: String, resourceId: Int, quantity: Int): String {
        applyLocale(languageTag)
        return context.resources.getQuantityString(resourceId, quantity, quantity)
    }
}
