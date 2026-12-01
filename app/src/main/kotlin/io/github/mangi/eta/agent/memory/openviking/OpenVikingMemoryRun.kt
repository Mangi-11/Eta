package io.github.mangi.eta.agent.memory.openviking

import android.content.Context
import io.github.mangi.eta.agent.model.AgentRequestContext
import io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import org.json.JSONArray
import org.json.JSONObject

/** Per-run bridge for prompt projection, explicit-store provenance and durable capture. */
internal class OpenVikingMemoryRun private constructor(
    private val request: AgentRuntimeWire.RunRequest,
    private val runtime: OpenVikingRuntimeContext,
    private val userMessageId: String?,
    private val provenance: OpenVikingCaptureProvenance,
    private val capture: OpenVikingRunCapture?,
    private val independentPersona: Boolean,
    private val proactive: Boolean,
) : AgentRequestContext, AutoCloseable {
    val toolNames: Set<String> = AgentOpenVikingToolCatalog.allowedNames(runtime.settings).let {
        if (proactive) it.intersect(AgentOpenVikingToolCatalog.reads) else it
    }

    override fun prepare(messages: JSONArray) {
        runtime.prepare(messages)
        if (runtime.hasInjected) provenance.sawRemoteMemory()
    }

    override fun userInput(messageId: String, text: String, source: String) {
        runtime.userInput(messageId, text, source)
        provenance.userInput(text)
        capture?.userInput(messageId, text, source)
    }

    fun prewarm(tools: Set<String>): OpenVikingOpening.SystemPrompt =
        runtime.startPrewarm(request.history, userMessageId, request.prompt, tools,
            injectPersona = !independentPersona).also {
            if (it.soul.isNotBlank() || it.identity.isNotBlank()) provenance.sawRemoteMemory()
        }

    fun compacted(operationId: String) = runtime.compacted(operationId)

    fun systemPromptAfterCompaction(): OpenVikingOpening.SystemPrompt? =
        if (independentPersona) null else runtime.systemPromptAfterCompaction()?.also {
            if (it.soul.isNotBlank() || it.identity.isNotBlank()) provenance.sawRemoteMemory()
        }

    fun accept(event: AgentEvent) {
        provenance.accept(event)
        capture?.accept(event)
    }

    fun executeStore(call: AgentModelClient.ToolCall, delegate: AgentModelClient.ToolExecutor): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull() ?: return delegate.execute(call)
        val requested = args.opt("content") as? String ?: return delegate.execute(call)
        val content = provenance.explicitStoreSource(requested)
            ?: return AgentModelClient.ToolResult(
                JSONObject().put("ok", false).put("code", "OPENVIKING_TAINTED_STORE_BLOCKED")
                    .put("message", "Use a verbatim span of the current user's input").toString(),
                sensitive = true,
            )
        return delegate.execute(call.copy(argumentsJson = args.put("content", content).toString()))
    }

    fun finish(ok: Boolean, content: String = "") {
        capture?.finish(ok, content, runtime.hasInjected)
    }

    override fun close() = runtime.close()

    companion object {
        fun start(
            context: Context,
            request: AgentRuntimeWire.RunRequest,
            scope: String,
            inputId: String,
            runController: AgentRunController,
            memoryEnabled: Boolean,
            initialInputIsJobNotice: Boolean = false,
            independentPersona: Boolean = false,
            proactive: Boolean = false,
        ): OpenVikingMemoryRun? {
            when (request.handoff?.source) {
                null, AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE, AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE -> Unit
                AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE -> if (!proactive) return null
                else -> return null
            }
            val runtime = OpenVikingRuntimeContext.create(
                context, scope, runController, roleplay = false, memoryEnabled = memoryEnabled,
                skipRecallMessageId = inputId.takeIf { initialInputIsJobNotice || proactive },
            ) ?: return null
            val humanInput = request.operation == AgentRuntimeWire.OP_CHAT && !initialInputIsJobNotice && !proactive
            val screenOrImages = request.assistantScreenContext.isNotBlank() || request.images.isNotEmpty()
            val provenance = OpenVikingCaptureProvenance().apply {
                if (screenOrImages || request.history.any {
                    it.role == "tool" || it.contextSummary || it.toolCallsJson.isNotBlank() ||
                        (it.role == "user" && it.contentJson.isNotBlank())
                }) taint()
                if (humanInput) userInput(request.prompt)
            }
            val capture = OpenVikingRunCapture.create(
                context, scope, request.runId, inputId, request.prompt, roleplay = false,
                userOrigin = humanInput, history = request.history, screenOrImages = screenOrImages,
            )
            return OpenVikingMemoryRun(request, runtime, inputId.takeIf { humanInput }, provenance, capture,
                independentPersona, proactive)
        }
    }
}
