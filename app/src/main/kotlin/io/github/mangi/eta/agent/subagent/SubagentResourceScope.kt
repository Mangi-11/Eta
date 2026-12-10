package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.browser.AgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * 单个子分身激活周期的独占与池化 Android 资源容器。
 *
 * - 离屏浏览器（`browser_use`）采用懒分配：不调用网页交互的子分身不创建 WebView，
 *   调用时绑定独立 `sessionKey` 并通过全局 WebView 并发信号量避免撑爆主线程与 Native 内存，
 *   子分身结束时自动请求销毁回收离屏页面；
 * - 记录当前子分身自身提交的后台命令（`terminal_job`），以便在交接报告中向主 Agent 提示未结束的后台任务。
 */
internal class SubagentResourceScope(
    private val parentBrowserKey: String,
    private val parentRunId: String,
    private val subagentId: String,
    private val isCancelled: () -> Boolean,
) : AutoCloseable {
    val browserRunId: String = "$parentRunId:$subagentId"
    val browserSessionKey: String = "$parentBrowserKey:subagent:$subagentId"

    private val closed = AtomicBoolean(false)
    private val browserLock = Any()
    private var browserBinding: AutoCloseable? = null
    private val startedJobIds = LinkedHashSet<String>()
    private val delegatesToClose = mutableListOf<AutoCloseable>()

    fun attachCloseable(resource: AutoCloseable) {
        if (closed.get()) {
            closeResource(resource)
            return
        }
        synchronized(browserLock) {
            if (closed.get()) {
                closeResource(resource)
            } else {
                delegatesToClose += resource
            }
        }
    }

    fun acquireIsolatedBrowserSession(): AgentBrowserSession {
        synchronized(browserLock) {
            check(!closed.get()) { "Subagent resource scope already closed" }
            if (browserBinding == null) {
                browserBinding = BrowserSessionRegistry.acquireRun(browserSessionKey, browserRunId)
            }
            return BrowserSessionRegistry.get(browserSessionKey)
        }
    }

    fun executeWithResourceGuards(
        call: AgentModelClient.ToolCall,
        delegate: AgentModelClient.ToolExecutor,
    ): AgentModelClient.ToolResult {
        if (call.name == "browser_use") {
            return withBrowserPermit {
                delegate.execute(call)
            }
        }
        val result = delegate.execute(call)
        if (call.name == "terminal_job") {
            trackBackgroundTerminalJob(result.content)
        }
        return result
    }

    fun startedTerminalJobIds(): List<String> = synchronized(startedJobIds) {
        startedJobIds.toList()
    }

    private fun withBrowserPermit(block: () -> AgentModelClient.ToolResult): AgentModelClient.ToolResult {
        var acquired = false
        try {
            while (!acquired) {
                if (closed.get() || isCancelled()) {
                    throw io.github.mangi.eta.agent.runtime.AgentRunCancelledException()
                }
                acquired = BROWSER_CONCURRENCY_SEMAPHORE.tryAcquire(150L, TimeUnit.MILLISECONDS)
            }
            return block()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw io.github.mangi.eta.agent.runtime.AgentRunCancelledException()
        } finally {
            if (acquired) {
                BROWSER_CONCURRENCY_SEMAPHORE.release()
            }
        }
    }

    private fun trackBackgroundTerminalJob(resultJson: String) {
        val parsed = runCatching { JSONObject(resultJson) }.getOrNull() ?: return
        if (!parsed.optBoolean("ok", false)) return
        val action = parsed.optString("action")
        val jobId = parsed.optString("job_id").trim()
        if (jobId.isEmpty()) return
        synchronized(startedJobIds) {
            when (action) {
                "start" -> startedJobIds += jobId
                "stop" -> startedJobIds -= jobId
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val toClose: List<AutoCloseable>
        val binding: AutoCloseable?
        synchronized(browserLock) {
            toClose = delegatesToClose.toList()
            delegatesToClose.clear()
            binding = browserBinding
            browserBinding = null
        }
        toClose.forEach(::closeResource)
        if (binding != null) {
            closeResource(binding)
            runCatching { BrowserSessionRegistry.requestRemove(browserSessionKey) }.onFailure { err ->
                AndroidAgentLogger.warn("Subagent browser session removal failed: type=${err.javaClass.simpleName}")
            }
        }
    }

    private fun closeResource(resource: AutoCloseable) {
        runCatching { resource.close() }.onFailure { err ->
            AndroidAgentLogger.warn("Subagent attached resource close failed: type=${err.javaClass.simpleName}")
        }
    }

    companion object {
        /** 限制子分身并发驱动离屏 WebView 的同时活跃数，保护 Android 主线程与 Chromium Native 内存。 */
        private const val MAX_CONCURRENT_SUBAGENT_BROWSERS = 2
        private val BROWSER_CONCURRENCY_SEMAPHORE = Semaphore(MAX_CONCURRENT_SUBAGENT_BROWSERS, true)
    }
}
