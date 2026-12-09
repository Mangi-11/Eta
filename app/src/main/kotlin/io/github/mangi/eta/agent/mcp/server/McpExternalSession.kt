package io.github.mangi.eta.agent.mcp.server

import android.content.Context
import android.os.SystemClock
import android.view.Display
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.GuiControlCoordinator
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONObject

/**
 * 外部 MCP 客户端共享的一份工具执行上下文。MCP 2026-07-28 无会话，
 * observation_id、终端 session_id 等句柄都作为普通参数往返，因此一份长生命周期的 [AgentLocalTools] 即可承载。
 * 调用逐个串行，避免外部并发请求同时操作屏幕或终端会话。
 */
internal class McpExternalSession(
    context: Context,
    allowRoot: () -> Boolean,
    onGuiStatus: (GuiControlStatus) -> Unit,
) : AutoCloseable {
    private val runId: String = "mcp-external-${UUID.randomUUID()}"
    private val appContext = context.applicationContext
    private val controller = AgentRunController()
    private val guiRun = GuiControlCoordinator.shared.openRun(runId, controller, onGuiStatus)
    private val lock = ReentrantLock(true)
    @Volatile private var lastGuiAtMs = 0L
    @Volatile private var usedVirtualDisplay = false
    private val rootAvailable = { allowRoot() && RootAccess.isGranted }
    private val tools = AgentLocalTools(
        context = appContext,
        logger = AndroidAgentLogger,
        browserRunId = runId,
        memoryToolsEnabled = { false },
        memoryWritable = false,
        guiControl = guiRun,
        rootAvailable = rootAvailable,
        beforeToolExecution = ::beforeToolExecution,
    )

    fun execute(name: String, arguments: JSONObject): AgentModelClient.ToolResult = lock.withLock {
        val call = AgentModelClient.ToolCall(id = "mcp-${UUID.randomUUID()}", name = name, argumentsJson = arguments.toString())
        try {
            tools.execute(call)
        } finally {
            if (AgentToolRequirements.requiresGuiControl(name)) {
                lastGuiAtMs = SystemClock.elapsedRealtime()
                if (VirtualDisplayController.currentDisplayId() != Display.DEFAULT_DISPLAY) usedVirtualDisplay = true
            }
        }
    }

    /**
     * 外部 Agent 常常忘记 release_gui；空闲超时后代为释放，避免锁住 Eta 自己的对话。
     * 外部会话没有"运行结束"时机，因此同时回收本会话用过的后台虚拟屏，对齐 Eta 运行结束时的清理。
     */
    fun releaseGuiIfIdle(idleMs: Long) {
        if (SystemClock.elapsedRealtime() - lastGuiAtMs < idleMs) return
        val ownsGui = GuiControlCoordinator.shared.state.value.ownerRunId == runId
        if (!ownsGui && !usedVirtualDisplay) return
        if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) return
        try {
            if (ownsGui) {
                tools.execute(AgentModelClient.ToolCall(id = "mcp-idle-release", name = "release_gui", argumentsJson = "{}"))
            }
            releaseVirtualDisplayIfUnowned()
        } catch (_: RuntimeException) {
        } finally {
            lock.unlock()
        }
    }

    // shortcut: 检查与回收之间 Eta 自身运行可能恰好取得操作权，届时它会收到 DISPLAY_UNAVAILABLE 并重新启动应用；需要严格互斥时改为在协调器锁内回收。
    private fun releaseVirtualDisplayIfUnowned() {
        val gui = GuiControlCoordinator.shared
        val state = gui.state.value
        if (!usedVirtualDisplay || state.ownerRunId != null || state.userPaused) return
        usedVirtualDisplay = false
        // 之后有 Eta 自身运行接手过手机时，虚拟屏可能仍在其阶段间使用，交由它结束时回收
        if (gui.lastOwnerRunId != runId) return
        VirtualDisplayController.release(appContext, rootAvailable)
    }

    override fun close() {
        controller.cancel()
        tools.close()
        guiRun.close()
        runCatching { releaseVirtualDisplayIfUnowned() }
    }

    private fun beforeToolExecution(toolName: String): ToolExecutionDecision {
        // 确认通知在 SystemUI 中无法保护；等待确认期间冻结屏幕工具，防止外部 Agent 自己下拉通知点"允许"
        if (AgentToolRequirements.requiresGuiControl(toolName) && McpServerConfirmation.hasPending()) {
            return ToolExecutionDecision.Reject("CONFIRMATION_PENDING", "手机主人正在确认一项敏感调用，确认结束前屏幕工具暂不可用；稍后重试")
        }
        if (!AgentToolRequirements.requiresAccessibility(toolName)) return ToolExecutionDecision.Allow
        val accessibility = AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
        return if (accessibility.available) {
            ToolExecutionDecision.Allow
        } else {
            ToolExecutionDecision.Reject(accessibility.code, accessibility.message)
        }
    }
}
