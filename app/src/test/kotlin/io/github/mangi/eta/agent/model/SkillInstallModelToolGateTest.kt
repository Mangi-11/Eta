package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillInstallModelToolGateTest {
    @Test
    fun `model always sees GitHub skill tools without prompt keyword gating`() {
        listOf(
            "总结这个仓库",
            "列出可安装的 Skills",
            "帮我安装 GitHub 上的 openai-docs Skill",
            "\$skill-installer linear",
            "翻译这句话：install this Skill",
        ).forEach { prompt ->
            val provider = CapturingProvider()
            complete(prompt, provider)
            assertTrue(prompt, AgentToolLoadout.GATEWAY_TOOL_NAME in provider.toolNames)
            assertTrue(prompt, provider.systemText.contains("skills_list_curated"))
            assertTrue(prompt, provider.systemText.contains("skills_inspect_github"))
            assertTrue(prompt, provider.systemText.contains("skills_install_from_github"))
        }
    }

    private fun complete(prompt: String, provider: CapturingProvider) {
        AgentModelClient.complete(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "test-model",
                contextWindow = 128_000,
                systemPrompt = "",
                browserTools = false,
            ),
            prompt = prompt,
            toolExecutor = AgentModelClient.ToolExecutor {
                error("不应执行工具")
            },
            provider = provider,
        )
    }

    private class CapturingProvider : AgentProviderClient {
        override val id: String = "capturing"
        override val capabilities = ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            toolResultImages = false,
        )
        var toolNames: Set<String> = emptySet()
        var systemText: String = ""

        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse {
            toolNames = request.tools.mapTo(mutableSetOf()) { it.name }
            systemText = request.messages.filterIsInstance<AgentMessage.System>()
                .joinToString("\n") { it.content }
            return ProviderResponse(AgentMessage.assistant(content = "完成", rawStopReason = "stop"))
        }
    }
}
