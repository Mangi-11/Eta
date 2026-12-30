package io.github.mangi.eta.ui.screens.onboarding

import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.ui.model.PermissionGroupUi
import io.github.mangi.eta.ui.model.PermissionHealthItemUi
import io.github.mangi.eta.ui.model.PermissionStatusUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingSetupControllerTest {

    @Test
    fun `selectOnboardingCorePermissions and extraPermissions preserve order and autostart state`() {
        val items = listOf(
            permissionItem("location", PermissionStatusUi.Missing),
            permissionItem("accessibility", PermissionStatusUi.Missing),
            permissionItem("notifications", PermissionStatusUi.Available),
            permissionItem("overlay", PermissionStatusUi.Missing),
            permissionItem("background", PermissionStatusUi.Available),
            permissionItem("exact_alarm", PermissionStatusUi.Missing),
            permissionItem("all_files", PermissionStatusUi.Missing),
            permissionItem("microphone", PermissionStatusUi.Available),
            permissionItem("calendar", PermissionStatusUi.Missing),
            permissionItem("notification_policy", PermissionStatusUi.Missing),
            permissionItem("root", PermissionStatusUi.Missing),
        )

        val coreBeforeVisit = selectOnboardingCorePermissions(
            items = items,
            autostartVisited = false,
            autostartTitle = "允许自启动",
            autostartSummary = "请在系统应用设置中自行开启自启动",
        )
        assertEquals(
            listOf("notifications", "background", "autostart", "overlay", "accessibility", "exact_alarm"),
            coreBeforeVisit.map(PermissionHealthItemUi::id),
        )
        assertEquals("autostart", nextPendingPermissionId(coreBeforeVisit))

        val coreAfterVisit = selectOnboardingCorePermissions(
            items = items,
            autostartVisited = true,
            autostartTitle = "允许自启动",
            autostartSummary = "请在系统应用设置中自行开启自启动",
        )
        assertEquals("overlay", nextPendingPermissionId(coreAfterVisit))

        val extra = selectOnboardingExtraPermissions(items)
        assertEquals(
            listOf("root", "all_files", "microphone", "calendar", "location", "notification_policy"),
            extra.map(PermissionHealthItemUi::id),
        )
    }

    @Test
    fun `nextPendingPermissionId picks first non-available permission in order`() {
        val items = listOf(
            permissionItem("notifications", PermissionStatusUi.Available),
            permissionItem("background", PermissionStatusUi.Missing),
            permissionItem("overlay", PermissionStatusUi.Missing),
            permissionItem("accessibility", PermissionStatusUi.Available),
        )

        assertEquals("background", nextPendingPermissionId(items))
        assertNull(
            nextPendingPermissionId(
                items.map { it.copy(status = PermissionStatusUi.Available) },
            ),
        )
    }

    @Test
    fun `hasExistingUserConfiguration detects api key and oauth accounts`() {
        val emptyProvider = OpenAiCompatibleProviderSetting(
            id = "p1",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            apiKey = "   ",
        )
        val keyedProvider = emptyProvider.copy(id = "p2", apiKey = "configured-token")
        val oauthProvider = emptyProvider.copy(
            id = "p3",
            authMode = ProviderAuthModes.OPENAI_CHATGPT,
        )

        assertFalse(hasExistingUserConfiguration(listOf(emptyProvider)) { false })
        assertTrue(hasExistingUserConfiguration(listOf(emptyProvider, keyedProvider)) { false })
        assertTrue(hasExistingUserConfiguration(listOf(oauthProvider)) { true })
        assertFalse(hasExistingUserConfiguration(listOf(oauthProvider)) { false })
    }

    @Test
    fun `normalizeCustomBaseUrl and deriveCustomProviderName handle common inputs`() {
        assertEquals(
            "https://api.example.com/v1",
            normalizeCustomBaseUrl("  api.example.com/v1/  "),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1",
            normalizeCustomBaseUrl("http://127.0.0.1:8080/v1/"),
        )
        assertNull(normalizeCustomBaseUrl("   "))
        assertEquals(
            "Example",
            deriveCustomProviderName("https://api.example.com/v1", "自定义"),
        )
    }

    @Test
    fun `buildCustomProviderSetting maps ApiProtocol to matching setting and endpoint mode`() {
        val responses = buildCustomProviderSetting(
            id = "id-1",
            protocol = ApiProtocol.OPENAI_RESPONSES,
            name = "Proxy",
            baseUrl = "https://proxy.example.com/v1",
            apiKey = "test-key",
            models = emptyList(),
        ) as OpenAiCompatibleProviderSetting
        val chat = buildCustomProviderSetting(
            id = "id-2",
            protocol = ApiProtocol.OPENAI_CHAT_COMPLETIONS,
            name = "Proxy",
            baseUrl = "https://proxy.example.com/v1",
            apiKey = "test-key",
            models = emptyList(),
        ) as OpenAiCompatibleProviderSetting
        val anthropic = buildCustomProviderSetting(
            id = "id-3",
            protocol = ApiProtocol.ANTHROPIC_MESSAGES,
            name = "Proxy",
            baseUrl = "https://proxy.example.com",
            apiKey = "test-key",
            models = emptyList(),
        )
        val geminiInteractions = buildCustomProviderSetting(
            id = "id-4",
            protocol = ApiProtocol.GEMINI_INTERACTIONS,
            name = "Proxy",
            baseUrl = "https://proxy.example.com/v1beta",
            apiKey = "test-key",
            models = emptyList(),
        ) as GeminiProviderSetting
        val geminiGenerate = buildCustomProviderSetting(
            id = "id-5",
            protocol = ApiProtocol.GEMINI_GENERATE_CONTENT,
            name = "Proxy",
            baseUrl = "https://proxy.example.com/v1beta",
            apiKey = "test-key",
            models = emptyList(),
        ) as GeminiProviderSetting

        assertEquals(OpenAiEndpointMode.RESPONSES, responses.endpointMode)
        assertEquals(OpenAiEndpointMode.CHAT_COMPLETIONS, chat.endpointMode)
        assertTrue(anthropic is AnthropicProviderSetting)
        assertEquals(GeminiEndpointMode.AI_STUDIO, geminiInteractions.endpointMode)
        assertEquals(GeminiEndpointMode.GENERATE_CONTENT, geminiGenerate.endpointMode)
    }

    private fun permissionItem(
        id: String,
        status: PermissionStatusUi,
    ): PermissionHealthItemUi = PermissionHealthItemUi(
        id = id,
        title = id,
        summary = "",
        status = status,
        primaryActionLabel = null,
        group = PermissionGroupUi.Core,
    )
}
