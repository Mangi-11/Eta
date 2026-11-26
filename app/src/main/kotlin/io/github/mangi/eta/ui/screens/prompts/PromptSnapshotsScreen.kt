package io.github.mangi.eta.ui.screens.prompts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.AgentRequestSnapshot
import io.github.mangi.eta.agent.prompt.AgentSnapshotAnalysis
import io.github.mangi.eta.agent.prompt.SnapshotKind
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.StatusRunning
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.chat.ExpandChevron
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 快照列表：一行一份，只给摘要；正文与差异全部下沉到详情页。
 */
@Composable
internal fun PromptSnapshotsScreen(
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<SnapshotFile>>(emptyList()) }
    var baseName by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var showBasePicker by remember { mutableStateOf(false) }
    var showCleanup by remember { mutableStateOf(false) }
    var retain by remember { mutableStateOf(MIN_RETAIN) }
    var manualInput by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val writes = remember { Mutex() }

    suspend fun refresh() {
        writes.withLock {
            val (entries, base, limit) = withContext(Dispatchers.IO) {
                Triple(listSnapshotFiles(), AgentRequestSnapshot.baseName(), AgentRequestSnapshot.retainLimit())
            }
            files = entries
            baseName = base
            retain = limit
            loaded = true
        }
    }
    PromptResumeEffect { refresh() }

    fun applyRetain(value: Int) {
        val next = value.coerceIn(MIN_RETAIN, MAX_RETAIN)
        retain = next
        manualInput = next.toString()
        scope.launch {
            writes.withLock {
                val (updated, base) = withContext(Dispatchers.IO) {
                    AgentRequestSnapshot.setRetainLimit(next)
                    val files = listSnapshotFiles()
                    val selected = AgentRequestSnapshot.baseName()
                    val base = if (selected != null && files.none { it.name == selected }) {
                        AgentRequestSnapshot.setBase(null)
                        null
                    } else {
                        selected
                    }
                    files to base
                }
                files = updated
                baseName = base
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.prompt_snapshot_title),
        onBack = onBack,
        overlay = {
            BasePickerDialog(
                show = showBasePicker,
                files = files,
                baseName = baseName,
                onPick = { name ->
                    showBasePicker = false
                    scope.launch {
                        writes.withLock {
                            withContext(Dispatchers.IO) { AgentRequestSnapshot.setBase(name) }
                            baseName = name
                        }
                    }
                },
                onDismiss = { showBasePicker = false },
            )
        },
    ) {
        item(key = "actions") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = stringResource(R.string.prompt_snapshot_refresh),
                    summary = stringResource(R.string.prompt_snapshot_hint),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Refresh) },
                    onClick = { scope.launch { refresh() } },
                )
                // 点这一行弹窗挑基准：不再就地铺一长串列表。
                ArrowPreference(
                    title = if (baseName == null) {
                        stringResource(R.string.prompt_snapshot_base_none)
                    } else {
                        stringResource(R.string.prompt_snapshot_base_set_named, baseName.orEmpty())
                    },
                    summary = stringResource(R.string.prompt_snapshot_base_hint),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Compare) },
                    enabled = loaded,
                    onClick = { showBasePicker = true },
                )
                BasicComponent(
                    endActions = { ExpandChevron(showCleanup, contentDescription = null) },
                    title = stringResource(R.string.prompt_snapshot_manage),
                    summary = stringResource(R.string.prompt_snapshot_manage_summary, files.size, retain),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.DeleteSweep) },
                    enabled = loaded,
                    onClick = { showCleanup = !showCleanup },
                )
                if (showCleanup) {
                    val retentionOptions = (MIN_RETAIN..MAX_RETAIN).toList()
                    GlassDropdownPreference(
                        backdrop = currentGlassOverlayBackdrop(),
                        title = stringResource(R.string.prompt_snapshot_keep_value, retain),
                        summary = stringResource(R.string.prompt_snapshot_capture_hint),
                        items = retentionOptions.map { count ->
                            if (count == 0) stringResource(R.string.prompt_snapshot_keep_off) else count.toString()
                        },
                        selectedIndex = retain,
                        onSelectedIndexChange = ::applyRetain,
                    )
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingsTextField(
                            value = manualInput ?: retain.toString(),
                            onChange = { raw -> manualInput = raw.filter(Char::isDigit).take(2) },
                            label = stringResource(R.string.prompt_snapshot_keep_manual),
                            singleLine = true,
                        )
                        val requested = manualInput?.toIntOrNull()?.takeIf { it in MIN_RETAIN..MAX_RETAIN }
                        TextButton(
                            text = stringResource(R.string.action_confirm),
                            enabled = requested != null && requested != retain,
                            onClick = { requested?.let(::applyRetain) },
                        )
                        Text(
                            text = stringResource(R.string.prompt_snapshot_keep_manual_hint),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    BasicComponent(
                        title = stringResource(R.string.prompt_snapshot_prune_now),
                        onClick = {
                            val limit = retain
                            scope.launch {
                                writes.withLock {
                                    files = withContext(Dispatchers.IO) {
                                        AgentRequestSnapshot.setRetainLimit(limit)
                                        listSnapshotFiles()
                                    }
                                    toast(context, resources.getString(R.string.prompt_snapshot_kept, limit))
                                }
                            }
                        },
                    )
                    BasicComponent(
                        titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                        title = stringResource(
                            if (confirmClear) R.string.prompt_snapshot_clear_confirm
                            else R.string.prompt_snapshot_clear_all,
                        ),
                        onClick = {
                            if (!confirmClear) {
                                confirmClear = true
                            } else {
                                confirmClear = false
                                scope.launch {
                                    writes.withLock {
                                        val removed = withContext(Dispatchers.IO) {
                                            AgentRequestSnapshot.clearAll().also { AgentRequestSnapshot.setBase(null) }
                                        }
                                        baseName = null
                                        files = emptyList()
                                        toast(context, resources.getString(R.string.prompt_snapshot_cleared, removed))
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }

        if (files.isEmpty()) {
            item(key = "empty") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Text(
                        text = stringResource(
                            if (loaded) R.string.prompt_snapshot_empty else R.string.prompt_snapshot_loading,
                        ),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            item(key = "list_title") {
                SmallTitle(stringResource(R.string.prompt_snapshot_list_group, files.size))
            }
        }

        items(files, key = { it.name }) { file ->
            val summary by produceState<SnapshotRowSummary?>(null, file) {
                value = withContext(Dispatchers.IO) {
                    val json = AgentRequestSnapshot.read(file.file)
                    val counts = json?.optJSONObject("counts")
                    SnapshotRowSummary(
                        at = json?.optLong("at") ?: 0L,
                        kind = json?.let(AgentSnapshotAnalysis::kindOf),
                        segments = counts?.optInt("system") ?: 0,
                        systemChars = counts?.optInt("system_chars") ?: 0,
                        tools = counts?.optInt("tools") ?: 0,
                        kib = (file.bytes / 1024).coerceAtLeast(1),
                    )
                }
            }
            val isBase = file.name == baseName
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = summary?.let {
                        stringResource(R.string.prompt_snapshot_row_title, formatPromptTime(it.at), kindLabel(it.kind))
                    } ?: file.name,
                    summary = summary?.let {
                        stringResource(R.string.prompt_snapshot_row_summary, it.segments, it.systemChars, it.tools, it.kib)
                    },
                    startAction = {
                        PromptPreferenceIcon(
                            icon = Icons.Rounded.Description,
                            tint = if (isBase) StatusSuccess else StatusRunning,
                        )
                    },
                    endActions = {
                        if (isBase) {
                            Text(
                                text = stringResource(R.string.prompt_snapshot_base_badge),
                                style = MiuixTheme.textStyles.body2,
                                color = StatusSuccess,
                            )
                        }
                    },
                    onClick = { onOpen(file.name) },
                )
            }
        }
    }

}

@Composable
internal fun kindLabel(kind: SnapshotKind?): String = stringResource(
    when (kind) {
        SnapshotKind.REVIEW -> R.string.prompt_snapshot_kind_review
        SnapshotKind.CHAT_ONLY -> R.string.prompt_snapshot_kind_chat_only
        SnapshotKind.COMPACTION -> R.string.prompt_snapshot_kind_compaction
        SnapshotKind.MEMORY -> R.string.prompt_snapshot_kind_memory
        else -> R.string.prompt_snapshot_kind_chat
    },
)

private const val MIN_RETAIN = 0
private const val MAX_RETAIN = AgentRequestSnapshot.MAX_RETAIN

/** 选择对比基准的弹窗：列表滚动，取消基准是底部一个小按钮。 */
@Composable
private fun BasePickerDialog(
    show: Boolean,
    files: List<SnapshotFile>,
    baseName: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        backdrop = currentGlassOverlayBackdrop(),
        show = show,
        title = stringResource(R.string.prompt_snapshot_base_picker_title),
        summary = stringResource(R.string.prompt_snapshot_base_hint),
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            files.forEach { file ->
                BasicComponent(
                    title = formatPromptTime(file.modifiedAt),
                    summary = file.name,
                    endActions = { RadioButton(selected = file.name == baseName, onClick = null) },
                    onClick = { onPick(file.name) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                text = stringResource(R.string.prompt_snapshot_base_clear),
                onClick = { onPick(null) },
                enabled = baseName != null,
            )
            TextButton(
                text = stringResource(R.string.prompt_snapshot_base_close),
                onClick = onDismiss,
            )
        }
    }
}

private data class SnapshotFile(val file: java.io.File, val modifiedAt: Long, val bytes: Long) {
    val name: String get() = file.name
}

private fun listSnapshotFiles(): List<SnapshotFile> =
    AgentRequestSnapshot.list().map { SnapshotFile(it, it.lastModified(), it.length()) }

private data class SnapshotRowSummary(
    val at: Long,
    val kind: SnapshotKind?,
    val segments: Int,
    val systemChars: Int,
    val tools: Int,
    val kib: Long,
)
