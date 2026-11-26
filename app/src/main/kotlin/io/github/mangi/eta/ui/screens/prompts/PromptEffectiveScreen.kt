package io.github.mangi.eta.ui.screens.prompts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.SystemSegmentKind
import io.github.mangi.eta.agent.tool.AgentToolNaming
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 当前生效提示词：直接展示最近一份「主对话」请求快照。
 *
 * 不再用配置重建一份（那条路反复与实发不一致），这里看到的与快照页完全同源。
 */
@Composable
internal fun PromptEffectiveScreen(
    onBack: () -> Unit,
    onOpenSegment: (String, Int) -> Unit,
) {
    val result = rememberPromptSnapshot()
    val pv = result?.snapshot
    val copySystem = rememberCopySnapshotSystem()
    val export = rememberPromptSnapshotExport()

    ScaffoldPage(
        title = stringResource(R.string.prompt_effective_title),
        onBack = onBack,
    ) {
        if (result == null) {
            item(key = "loading") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Text(
                        text = stringResource(R.string.prompt_effective_loading),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            return@ScaffoldPage
        }
        if (pv == null) {
            item(key = "empty") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Text(
                        text = stringResource(R.string.prompt_effective_no_snapshot),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            return@ScaffoldPage
        }

        item(key = "summary") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        text = stringResource(R.string.prompt_studio_preview_model, pv.model.ifBlank { "—" }),
                    )
                    Text(
                        text = stringResource(
                            R.string.prompt_effective_summary,
                            pv.system.length(),
                            pv.systemChars,
                            pv.tools.length(),
                        ),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.prompt_effective_source,
                            formatPromptTime(pv.at),
                            pv.file.name,
                        ),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }

        item(key = "segments-title") {
            SmallTitle(stringResource(R.string.prompt_effective_segments_group, pv.system.length()))
        }
        items(pv.system.length(), key = { index -> "seg-$index" }) { index ->
            val segment = pv.system.optJSONObject(index) ?: return@items
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = snapshotSegmentLabel(segment),
                    summary = stringResource(R.string.prompt_effective_chars, segment.optInt("chars")),
                    onClick = { onOpenSegment(pv.file.name, index) },
                )
            }
        }

        item(key = "tools-title") { SmallTitle(stringResource(R.string.prompt_effective_tools_group)) }
        item(key = "tools-entry") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = stringResource(R.string.prompt_effective_tools_entry, pv.tools.length()),
                    summary = stringResource(R.string.prompt_effective_tools_chars, pv.toolsChars),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Terminal) },
                    onClick = { onOpenSegment(pv.file.name, -1) },
                )
            }
        }

        item(key = "actions") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = stringResource(R.string.prompt_studio_preview_copy),
                    summary = stringResource(R.string.prompt_studio_preview_count, pv.system.length()),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.ContentCopy) },
                    onClick = { copySystem(pv.system) },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_effective_export),
                    summary = pv.file.name,
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.IosShare) },
                    onClick = { export(pv) },
                )
            }
        }
    }
}

/** 单段全文 / 工具清单页（segment = -1 表示工具清单），同样读那份快照。 */
@Composable
internal fun PromptEffectiveItemScreen(
    segment: Int,
    fileName: String?,
    onBack: () -> Unit,
) {
    val result = rememberPromptSnapshot(fileName)
    val pv = result?.snapshot
    val context = LocalContext.current
    if (pv == null) {
        ScaffoldPage(
            title = stringResource(R.string.prompt_effective_title),
            onBack = onBack,
        ) {
            item {
                Text(
                    stringResource(if (result == null) R.string.prompt_effective_loading else R.string.prompt_snapshot_missing),
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    if (segment < 0) {
        ScaffoldPage(
            title = stringResource(R.string.prompt_effective_tools_group),
            onBack = onBack,
        ) {
            val tools = pv.tools
            item(key = "tools-meta") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            text = stringResource(R.string.prompt_effective_tools_meta, tools.length(), pv.toolsChars),
                        )
                    }
                }
            }
            items(tools.length(), key = { index -> "tool-$index" }) { index ->
                val tool = tools.optJSONObject(index) ?: return@items
                val name = tool.optString("name")
                PreferenceGroupItem(isFirst = index == 0, isLast = index == tools.length() - 1) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(text = AgentToolNaming.face(name).label)
                        Text(
                            text = name + " · " + stringResource(R.string.prompt_effective_chars, tool.optInt("chars")),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        return
    }

    val segmentJson = pv.system.optJSONObject(segment)
    val content = segmentJson?.optString("text").orEmpty()
    val label = if (segmentJson != null) snapshotSegmentLabel(segmentJson) else segmentLabel(SystemSegmentKind.OTHER)
    ScaffoldPage(
        title = stringResource(R.string.prompt_effective_segment_title, segment + 1, label),
        onBack = onBack,
        compactTitle = true,
    ) {
        item(key = "actions") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = stringResource(R.string.prompt_effective_copy_segment),
                    summary = stringResource(R.string.prompt_effective_chars, content.length),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.ContentCopy) },
                    enabled = segmentJson != null,
                    onClick = { copyPromptText(context, content) },
                )
            }
        }
        item(key = "body") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Text(
                    text = content.ifBlank { stringResource(R.string.prompt_effective_empty_segment) },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

/** 概览页那一行的摘要：同样读快照，避免与页面里显示的不是同一个来源。 */
@Composable
internal fun rememberEffectiveSnapshotSummary(): String {
    val result = rememberPromptSnapshot()
    val value = result?.snapshot
    return when {
        result == null -> stringResource(R.string.prompt_effective_loading)
        value == null -> stringResource(R.string.prompt_effective_no_snapshot_short)
        else -> stringResource(
            R.string.prompt_effective_entry_summary,
            value.system.length(),
            value.systemChars,
            value.tools.length(),
        )
    }
}
