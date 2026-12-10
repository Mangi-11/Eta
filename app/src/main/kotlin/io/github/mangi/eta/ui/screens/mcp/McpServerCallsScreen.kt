package io.github.mangi.eta.ui.screens.mcp

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.server.EtaMcpServerHost
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.screens.scheduled.ScheduledTaskUiFormatting
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card

/** 调用记录只在内存中保留，页面只展示最近 24 小时。 */
internal const val MCP_CALLS_WINDOW_MS = 24L * 60 * 60 * 1000

@Composable
internal fun McpServerCallsScreen(onBack: () -> Unit) {
    val calls by EtaMcpServerHost.recentCalls.collectAsStateWithLifecycle()
    val now = System.currentTimeMillis()
    val visible = calls.filter { it.atEpochMs >= now - MCP_CALLS_WINDOW_MS }
    val okLabel = stringResource(R.string.mcp_host_call_ok)

    ScaffoldPage(
        title = stringResource(R.string.mcp_host_calls),
        onBack = onBack,
    ) {
        item(key = "calls") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                if (visible.isEmpty()) {
                    ListEmptyState(title = stringResource(R.string.mcp_host_calls_empty))
                } else {
                    visible.forEach { call ->
                        BasicComponent(
                            title = call.toolName,
                            summary = stringResource(
                                R.string.mcp_host_call_summary,
                                ScheduledTaskUiFormatting.formatTimestamp(call.atEpochMs, now),
                                call.clientName,
                                if (call.ok) okLabel else call.code ?: "ERROR",
                                call.durationMs,
                            ),
                        )
                    }
                }
            }
        }
    }
}
