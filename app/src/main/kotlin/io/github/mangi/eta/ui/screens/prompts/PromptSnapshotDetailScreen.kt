package io.github.mangi.eta.ui.screens.prompts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.AgentRequestSnapshot
import io.github.mangi.eta.agent.prompt.AgentSnapshotAnalysis
import io.github.mangi.eta.agent.prompt.SegmentChangeState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusRunning
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.chat.ExpandChevron
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 快照详情：概览 → 与基准的差异 → system 分段 → 工具清单。
 *
 * 每一段只显示一行摘要，正文按需展开；差异只给"能得出结论"的聚合，不逐个工具刷屏。
 */
@Composable
internal fun PromptSnapshotDetailScreen(
    fileName: String,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val result = rememberPromptSnapshot(fileName)
    val loaded = result?.snapshot
    val export = rememberPromptSnapshotExport()
    val copySystem = rememberCopySnapshotSystem()
    val initialBase = rememberPromptFileData(null, fileName, load = AgentRequestSnapshot::baseName)
    var baseName by remember(fileName, initialBase) { mutableStateOf(initialBase) }
    var expandedSegment by remember(fileName) { mutableStateOf<Int?>(null) }
    var showTools by remember(fileName) { mutableStateOf(false) }

    val json = loaded?.json
    val selectedBase = baseName
    val diff = androidx.compose.runtime.produceState<io.github.mangi.eta.agent.prompt.SnapshotDiff?>(null, selectedBase, json) {
        value = null
        if (json != null && selectedBase != null && selectedBase != fileName) {
            value = withContext(Dispatchers.IO) {
                val base = AgentRequestSnapshot.list().firstOrNull { it.name == selectedBase }
                    ?.let(AgentRequestSnapshot::read)
                base?.let { AgentSnapshotAnalysis.diff(it, json) }
            }
        }
    }.value

    if (loaded == null || json == null) {
        ScaffoldPage(title = stringResource(R.string.prompt_snapshot_detail_title), onBack = onBack) {
            item(key = "missing") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Text(
                        text = stringResource(
                            if (result == null) R.string.prompt_effective_loading else R.string.prompt_snapshot_missing,
                        ),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        return
    }

    val counts = json.optJSONObject("counts")
    val system = json.optJSONArray("system")
    val tools = json.optJSONArray("tools")

    ScaffoldPage(
        title = stringResource(R.string.prompt_snapshot_detail_title),
        onBack = onBack,
    ) {
        item(key = "overview_title") {
            SmallTitle(stringResource(R.string.prompt_snapshot_overview_group))
        }
        item(key = "overview") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = stringResource(
                            R.string.prompt_snapshot_row_title,
                            formatPromptTime(json.optLong("at")),
                            kindLabel(AgentSnapshotAnalysis.kindOf(json)),
                        ),
                    )
                    Text(
                        text = stringResource(
                            R.string.prompt_snapshot_overview_meta,
                            json.optString("model"),
                            counts?.optInt("system") ?: 0,
                            counts?.optInt("system_chars") ?: 0,
                            counts?.optInt("tools") ?: 0,
                            counts?.optInt("tools_chars") ?: 0,
                        ),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                BasicComponent(
                    title = if (baseName == fileName) {
                        stringResource(R.string.prompt_snapshot_base_clear)
                    } else {
                        stringResource(R.string.prompt_snapshot_base_set)
                    },
                    summary = if (baseName == fileName) null else stringResource(R.string.prompt_snapshot_base_hint),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Compare) },
                    onClick = {
                        val next = if (baseName == fileName) null else fileName
                        scope.launch {
                            withContext(Dispatchers.IO) { AgentRequestSnapshot.setBase(next) }
                            baseName = next
                        }
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_snapshot_copy_all),
                    summary = stringResource(R.string.prompt_snapshot_copy_all_hint),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.ContentCopy) },
                    onClick = {
                        system?.let(copySystem)
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_snapshot_export),
                    summary = loaded.file.name,
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.IosShare) },
                    onClick = { export(loaded) },
                )
            }
        }

        if (diff != null) {
            item(key = "diff_title") {
                SmallTitle(stringResource(R.string.prompt_snapshot_diff_group))
            }
            item(key = "diff_summary") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = stringResource(
                                R.string.prompt_snapshot_diff_headline,
                                diff.systemCountAfter - diff.systemCountBefore,
                                diff.systemCharsAfter - diff.systemCharsBefore,
                                diff.toolsAfter - diff.toolsBefore,
                            ),
                            color = StatusRunning,
                        )
                        if (diff.identical) {
                            Text(
                                text = stringResource(R.string.prompt_snapshot_diff_same),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        diff.systemChanges.forEach { change ->
                            Text(
                                text = stringResource(
                                    R.string.prompt_snapshot_diff_segment,
                                    segmentLabel(change.kind),
                                    change.beforeChars,
                                    change.afterChars,
                                    when (change.state) {
                                        SegmentChangeState.ADDED -> stringResource(R.string.prompt_snapshot_diff_added)
                                        SegmentChangeState.REMOVED -> stringResource(R.string.prompt_snapshot_diff_removed)
                                        SegmentChangeState.CHANGED -> stringResource(R.string.prompt_snapshot_diff_changed)
                                    },
                                ),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (diff.unchangedSegments > 0) {
                            Text(
                                text = stringResource(R.string.prompt_snapshot_diff_unchanged, diff.unchangedSegments),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    if (diff.toolsRemoved.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.prompt_snapshot_diff_tools_removed, diff.toolsRemoved.size),
                                color = StatusError,
                            )
                            Text(
                                text = diff.toolsRemoved.take(NAME_LIMIT).joinToString("、") +
                                    if (diff.toolsRemoved.size > NAME_LIMIT) {
                                        " 等 ${diff.toolsRemoved.size} 个"
                                    } else {
                                        ""
                                    },
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    if (diff.toolsAdded.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.prompt_snapshot_diff_tools_added, diff.toolsAdded.size),
                                color = StatusSuccess,
                            )
                            Text(
                                text = diff.toolsAdded.take(NAME_LIMIT).joinToString("、"),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    if (diff.toolDescRewritten.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.prompt_snapshot_diff_tools_rewritten,
                                    diff.toolDescRewritten.size,
                                ),
                            )
                            val rewrittenParts = mutableListOf<String>()
                            for (change in diff.toolDescRewritten.take(NAME_LIMIT)) {
                                rewrittenParts += stringResource(
                                    R.string.prompt_snapshot_diff_tools_rewritten_item,
                                    change.name,
                                    change.beforeChars,
                                    change.afterChars,
                                )
                            }
                            Text(
                                text = rewrittenParts.joinToString("、"),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "system_title") {
            SmallTitle(stringResource(R.string.prompt_snapshot_system_group, system?.length() ?: 0))
        }
        items(system?.length() ?: 0, key = { index -> "seg-$index" }) { index ->
            val message = system?.optJSONObject(index) ?: return@items
            val text = message.optString("text")
            val expanded = expandedSegment == index
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    endActions = { ExpandChevron(expanded, contentDescription = null) },
                    title = stringResource(
                        R.string.prompt_snapshot_segment_row,
                        snapshotSegmentLabel(message),
                        message.optInt("chars"),
                    ),
                    summary = text.take(48).replace('\n', ' '),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.ViewAgenda) },
                    onClick = { expandedSegment = if (expanded) null else index },
                )
                if (expanded) {
                    Text(
                        text = text,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }

        item(key = "tools_title") {
            SmallTitle(stringResource(R.string.prompt_snapshot_tools_group, tools?.length() ?: 0))
        }
        item(key = "tools_toggle") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    endActions = { ExpandChevron(showTools, contentDescription = null) },
                    title = stringResource(
                        if (showTools) R.string.prompt_snapshot_collapse
                        else R.string.prompt_snapshot_tools_expand,
                    ),
                    summary = stringResource(
                        R.string.prompt_snapshot_tools_summary,
                        tools?.length() ?: 0,
                        counts?.optInt("tools_chars") ?: 0,
                    ),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Terminal) },
                    onClick = { showTools = !showTools },
                )
            }
        }
        if (showTools) {
            items(tools?.length() ?: 0, key = { index -> "tool-$index" }) { index ->
                val tool = tools?.optJSONObject(index) ?: return@items
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(
                            text = tool.optString("name"),
                        )
                        Text(
                            text = stringResource(R.string.prompt_snapshot_tool_chars, tool.optInt("chars")),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}


private const val NAME_LIMIT = 10
