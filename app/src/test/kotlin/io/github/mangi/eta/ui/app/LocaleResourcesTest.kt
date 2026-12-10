package io.github.mangi.eta.ui.app

import android.content.Context
import android.content.res.Configuration
import io.github.mangi.eta.R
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
    fun supportedLocalesSelectExpectedResourcesAndOthersFallBackToEnglish() {
        assertEquals("Settings", localizedString("en-US", R.string.route_settings))
        assertEquals("设置", localizedString("zh-CN", R.string.route_settings))
        assertEquals("设置", localizedString("zh-SG", R.string.route_settings))
        assertEquals("設定", localizedString("zh-TW", R.string.route_settings))
        assertEquals("設定", localizedString("zh-HK", R.string.route_settings))
        assertEquals("昨日", localizedString("zh-TW", R.string.time_yesterday))
        assertEquals("Settings", localizedString("fr-FR", R.string.route_settings))
        assertEquals("Appearance & theme", localizedString("en-US", R.string.appearance_title))
        assertEquals("外观与主题", localizedString("zh-CN", R.string.appearance_title))
        assertEquals("外觀與主題", localizedString("zh-TW", R.string.appearance_title))
        assertEquals("Appearance & theme", localizedString("fr-FR", R.string.appearance_title))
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
            assertEquals("MCP", localizedString(locale, R.string.route_mcp_servers))
            assertEquals("API Key", localizedString(locale, R.string.speech_api_key))
        }
        assertEquals("Subagents", localizedString("en-US", R.string.ui_misc_route_subagents))
        assertEquals("Subagent", localizedString("zh-CN", R.string.ui_misc_route_subagents))
        assertEquals("Subagent", localizedString("zh-TW", R.string.ui_misc_route_subagents))
        assertEquals("Settings", localizedString("en-US", R.string.ui_set_up_7debf9))
        assertEquals("Tools", localizedString("en-US", R.string.ui_tool_a72ef1))
        assertEquals("About", localizedString("en-US", R.string.ui_about_bed172))
        assertEquals("Web search & reading", localizedString("en-US", R.string.web_tools_settings_title))
        assertEquals("Image generation", localizedString("en-US", R.string.image_gen_settings_title))
        assertEquals("Permissions", localizedString("en-US", R.string.ui_permission_health_3048bb))
        assertEquals("权限管理", localizedString("zh-CN", R.string.ui_permission_health_3048bb))
        assertEquals("權限管理", localizedString("zh-TW", R.string.ui_permission_health_3048bb))
        assertEquals("Notification access", localizedString("en-US", R.string.state_notice_of_use_rights_1ae29a))
        assertEquals("All files access", localizedString("en-US", R.string.permission_all_files_title))
        assertEquals("所有文件访问", localizedString("zh-CN", R.string.permission_all_files_title))
        assertEquals("所有檔案存取", localizedString("zh-TW", R.string.permission_all_files_title))
        assertEquals("Alarms & reminders", localizedString("en-US", R.string.permission_exact_alarm_title))
        assertEquals("精确闹钟", localizedString("zh-CN", R.string.permission_exact_alarm_title))
        assertEquals("精確鬧鐘", localizedString("zh-TW", R.string.permission_exact_alarm_title))
        assertEquals("Microphone", localizedString("en-US", R.string.permission_microphone_title))
        assertEquals("麦克风", localizedString("zh-CN", R.string.permission_microphone_title))
        assertEquals("麥克風", localizedString("zh-TW", R.string.permission_microphone_title))
        assertEquals("Breeno Memory", localizedString("en-US", R.string.capability_hook_breeno_memory))
        assertEquals("小布记忆", localizedString("zh-CN", R.string.capability_hook_breeno_memory))
        assertEquals("小布記憶", localizedString("zh-TW", R.string.capability_hook_breeno_memory))
        assertEquals("Host on device", localizedString("en-US", R.string.mcp_group_local_service))
        assertEquals("对外开放", localizedString("zh-CN", R.string.mcp_group_local_service))
        assertEquals("對外開放", localizedString("zh-TW", R.string.mcp_group_local_service))
        assertEquals("Local MCP server", localizedString("en-US", R.string.mcp_host_title))
        assertEquals("本地 MCP 服务", localizedString("zh-CN", R.string.mcp_host_title))
        assertEquals("本機 MCP 服務", localizedString("zh-TW", R.string.mcp_host_title))
        assertEquals("External servers", localizedString("en-US", R.string.mcp_group_external_servers))
        assertEquals("外部服务器", localizedString("zh-CN", R.string.mcp_group_external_servers))
        assertEquals("外部伺服器", localizedString("zh-TW", R.string.mcp_group_external_servers))
    }

    @Test
    fun externalizedModuleResourcesAndDynamicResolversFollowLocale() {
        AppStrings.init(context)

        assertEquals("Quick start", localizedString("en-US", R.string.scheduled_section_quick_start))
        assertEquals("快速开始", localizedString("zh-CN", R.string.scheduled_section_quick_start))
        assertEquals("快速開始", localizedString("zh-TW", R.string.scheduled_section_quick_start))

        assertEquals("Roleplay", localizedString("en-US", R.string.character_library_title))
        assertEquals("角色扮演", localizedString("zh-CN", R.string.character_library_title))
        assertEquals("角色扮演", localizedString("zh-TW", R.string.character_library_title))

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
        assertEquals("Queued…", AppStrings.get(R.string.subagent_status_queued, "排队等待执行…"))
        assertEquals("Max parallel subagents", context.getString(R.string.subagent_settings_max_concurrent))
        assertEquals("Alibaba Bailian", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"))
        assertEquals("Custom Bailian", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "Custom Bailian"))

        applyLocale("zh-CN")
        assertEquals("排队等待执行…", AppStrings.get(R.string.subagent_status_queued, "Queued…"))
        assertEquals("最大并行数量", context.getString(R.string.subagent_settings_max_concurrent))
        assertEquals("阿里百炼", BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"))

        applyLocale("zh-TW")
        assertEquals("排隊等待執行…", AppStrings.get(R.string.subagent_status_queued, "排队等待执行…"))
        assertEquals("最大平行數量", context.getString(R.string.subagent_settings_max_concurrent))
        assertEquals(
            context.getString(R.string.provider_i18n_builtin_bailian),
            BuiltinProviders.localizedDisplayName(BuiltinProviders.BAILIAN_ID, "阿里百炼"),
        )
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
