package io.github.mangi.eta.ui.navigation

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AppRouteSerializationTest {
    @Test
    fun promptRoutesKeepOptionalDefaultsWhenRestored() {
        fun decode(name: String, parameters: String = "") = Json.decodeFromString<AppRoute>(
            """{"type":"io.github.mangi.eta.ui.navigation.AppRoute.$name"$parameters}""",
        )
        assertEquals(AppRoute.PromptPresetEditor(), decode("PromptPresetEditor"))
        assertEquals(AppRoute.PromptEffectiveItem(-1), decode("PromptEffectiveItem", ""","segment":-1"""))
    }

    @Test
    fun legacyBrowserRouteRestoresTheManualPage() {
        val restored = Json.decodeFromString<AppRoute>(
            """{"type":"io.github.mangi.eta.ui.navigation.AppRoute.Browser"}""",
        )
        assertEquals(AppRoute.Browser(), restored)
    }

    @Test
    fun legacyScheduledEditorKeepsItsOriginalDefaults() {
        val restored = Json.decodeFromString<AppRoute>(
            """{"type":"io.github.mangi.eta.ui.navigation.AppRoute.ScheduledTaskEditor","presetId":"daily"}""",
        )
        assertEquals(AppRoute.ScheduledTaskEditor(presetId = "daily"), restored)
    }

    @Test
    fun allRoutesRoundTripWithMiuixNavJsonConfiguration() {
        val routes = listOf<AppRoute>(
            AppRoute.Home,
            AppRoute.Browser(),
            AppRoute.Browser("conversation-a"),
            AppRoute.Browser("conversation-b"),
            AppRoute.Terminal,
            AppRoute.Tools,
            AppRoute.PromptStudio,
            AppRoute.PromptEditor,
            AppRoute.PromptVersions,
            AppRoute.PromptPresets,
            AppRoute.PromptPresetEditor(),
            AppRoute.PromptPresetEditor("coding", builtin = true),
            AppRoute.PromptPresetEditor("User preset"),
            AppRoute.PromptSnapshots,
            AppRoute.PromptSnapshotDetail("snapshot-123.json"),
            AppRoute.PromptEffective,
            AppRoute.PromptEffectiveItem(-1),
            AppRoute.PromptEffectiveItem(2, "snapshot-123.json"),
            AppRoute.PromptIntegrity,
            AppRoute.ToolRecipes,
            AppRoute.ToolRecipeEdit("lookup_weather"),
            AppRoute.WebToolsSettings,
            AppRoute.OpenVikingSettings,
            AppRoute.ImageGenSettings,
            AppRoute.ImageGenGallery,
            AppRoute.Skills,
            AppRoute.PersonalAssistantHub,
            AppRoute.AssistantStateFiles,
            AppRoute.AssistantStateFileEditor("HEARTBEAT.md"),
            AppRoute.ProactiveGoals,
            AppRoute.ProactiveGoalEditor(),
            AppRoute.ProactiveGoalEditor("goal-1"),
            AppRoute.ProactiveRoutinesAndFeed,
            AppRoute.ApprovalGateSettings,
            AppRoute.ProactiveModelRouting,
            AppRoute.ScheduledTasks,
            AppRoute.ScheduledTaskDetail("task-1"),
            AppRoute.ScheduledTaskEditor(),
            AppRoute.ScheduledTaskEditor(personalAssistant = true),
            AppRoute.ScheduledTaskEditor(taskId = "task-1"),
            AppRoute.ScheduledTaskEditor(presetId = "evening_briefing"),
            AppRoute.Subagents,
            AppRoute.ConversationTitleSettings,
            AppRoute.AssistantOverlaySettings,
            AppRoute.Characters,
            AppRoute.CharacterDetail("character"),
            AppRoute.CharacterEditor(),
            AppRoute.CharacterEditor("character"),
            AppRoute.CharacterPersona,
            AppRoute.CharacterMemory("character"),
            AppRoute.Permissions,
            AppRoute.SystemEnhance,
            AppRoute.Settings,
            AppRoute.AppearanceSettings,
            AppRoute.SpeechSettings,
            AppRoute.SpeechRecognition,
            AppRoute.SpeechSynthesis,
            AppRoute.SpeechOss,
            AppRoute.DataBackup,
            AppRoute.Memory,
            AppRoute.LinuxEnvironment,
            AppRoute.SharedFolders,
            AppRoute.Workspace,
            AppRoute.LinuxFiles("alpine"),
            AppRoute.ModelProviders,
            AppRoute.CommunityCatalog,
            AppRoute.CommunityCatalogProvider("provider"),
            AppRoute.McpServers,
            AppRoute.McpServerDetail("mcp-server"),
            AppRoute.ModelProviderDetail("provider"),
            AppRoute.ModelProviderNew(NewProviderType.OpenAiCompatible),
            AppRoute.ModelProviderNew(NewProviderType.Anthropic),
            AppRoute.ModelProviderNew(NewProviderType.Gemini),
        )
        val json = Json { ignoreUnknownKeys = true }

        val encoded = json.encodeToString(routes)

        assertEquals(routes, json.decodeFromString<List<AppRoute>>(encoded))
    }
}
