package io.github.mangi.eta.ui.screens.prompts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.SYSTEM_PROMPT_SEPARATOR
import io.github.mangi.eta.agent.prompt.AgentRequestSnapshot
import io.github.mangi.eta.agent.prompt.AgentSnapshotAnalysis
import io.github.mangi.eta.agent.prompt.PromptConflict
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.SnapshotKind
import io.github.mangi.eta.agent.prompt.SystemPromptSegment
import io.github.mangi.eta.agent.prompt.SystemSegmentKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 自定义提示词三态：未启用 / 已启用但没内容 / 生效中。 */
@Composable
internal fun customizationStateText(profile: PromptCustomization): String = when {
    !profile.enabled -> stringResource(R.string.prompt_studio_state_disabled)
    profile.segmentOverrides.isEmpty() -> stringResource(R.string.prompt_studio_state_no_content)
    else -> stringResource(R.string.prompt_studio_state_active)
}

@Composable
internal fun customizationContentText(profile: PromptCustomization): String = stringResource(
    R.string.prompt_studio_state_content,
    profile.segmentOverrides.size,
    profile.segmentOverrides.values.sumOf(String::length),
)

@Composable
internal fun ConflictRow(conflict: PromptConflict) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = conflict.title,
        )
        Text(
            text = conflict.detail,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

internal fun formatPromptTime(timestamp: Long): String =
    if (timestamp <= 0L) "—" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

internal fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

internal fun copyPromptText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("eta-prompt", text))
    toast(context, context.getString(R.string.prompt_studio_copied))
}

@Composable
internal fun segmentLabel(kind: SystemSegmentKind): String {
    kind.editableSegment?.let { return editableSegmentLabel(it) }
    return stringResource(
        when (kind) {
            SystemSegmentKind.REVIEW -> R.string.prompt_snapshot_segment_review
            SystemSegmentKind.IDENTITY -> R.string.prompt_snapshot_segment_identity
            SystemSegmentKind.CUSTOM_IDENTITY -> R.string.prompt_snapshot_segment_custom_identity
            SystemSegmentKind.CUSTOM_PERSONA -> R.string.prompt_snapshot_segment_custom_persona
            SystemSegmentKind.CUSTOM_INSTRUCTIONS -> R.string.prompt_snapshot_segment_custom_instructions
            else -> R.string.prompt_snapshot_segment_other
        },
    )
}

@Composable
internal fun snapshotSegmentLabel(segment: JSONObject): String {
    val label = segmentLabel(AgentSnapshotAnalysis.classifySegment(segment))
    return if (segment.optBoolean("overridden")) {
        stringResource(R.string.prompt_snapshot_segment_overridden, label)
    } else label
}

@Composable
internal fun editableSegmentLabel(segment: SystemPromptSegment): String = when (segment) {
    SystemPromptSegment.FULL -> stringResource(R.string.prompt_segment_full)
    SystemPromptSegment.BASE -> stringResource(R.string.prompt_segment_base)
    SystemPromptSegment.MODEL_IDENTITY -> stringResource(R.string.prompt_segment_model_identity)
    SystemPromptSegment.CORE -> stringResource(R.string.prompt_segment_core)
    SystemPromptSegment.ROOT_ACCESS -> stringResource(R.string.prompt_segment_root_access)
    SystemPromptSegment.GUI_SCREEN -> stringResource(R.string.prompt_segment_gui_screen)
    SystemPromptSegment.TERMINAL -> stringResource(R.string.prompt_segment_terminal)
    SystemPromptSegment.TERMINAL_ENV -> stringResource(R.string.prompt_segment_terminal_env)
    SystemPromptSegment.HOSTED_WEB_SEARCH -> stringResource(R.string.prompt_segment_hosted_web_search)
    SystemPromptSegment.WEB -> stringResource(R.string.prompt_segment_web)
    SystemPromptSegment.SUBAGENT -> stringResource(R.string.prompt_segment_subagent)
    SystemPromptSegment.MEMORY -> stringResource(R.string.prompt_segment_memory)
    SystemPromptSegment.MEMORY_SNAPSHOT -> stringResource(R.string.prompt_segment_memory_snapshot)
    SystemPromptSegment.OPENVIKING -> stringResource(R.string.prompt_segment_openviking)
    SystemPromptSegment.SKILLS_CATALOG -> stringResource(R.string.prompt_segment_skills_catalog)
    SystemPromptSegment.SKILLS -> stringResource(R.string.prompt_segment_skills)
    SystemPromptSegment.DEFERRED_TOOLS -> stringResource(R.string.prompt_segment_deferred_tools)
    SystemPromptSegment.OPENVIKING_IDENTITY -> stringResource(R.string.prompt_segment_openviking_identity)
    SystemPromptSegment.OPENVIKING_SOUL -> stringResource(R.string.prompt_segment_openviking_soul)
    SystemPromptSegment.STATE_SOUL -> "SOUL.md"
    SystemPromptSegment.STATE_USER -> "USER.md"
    SystemPromptSegment.STATE_HEARTBEAT -> "HEARTBEAT.md"
}

/** 「当前生效提示词」的数据来源：最近一份真实的主对话请求快照，不再另算一份。 */
internal data class EffectiveSnapshot(
    val file: java.io.File,
    val json: org.json.JSONObject,
) {
    val system: JSONArray = json.optJSONArray("system") ?: JSONArray()
    val tools: JSONArray = json.optJSONArray("tools") ?: JSONArray()
    val model: String = json.optString("model")
    val at: Long = json.optLong("at")
    val systemChars: Int = (0 until system.length()).mapNotNull {
        system.optJSONObject(it)?.optString("text")?.length
    }.let { lengths ->
        lengths.sum() + (lengths.size - 1).coerceAtLeast(0) * SYSTEM_PROMPT_SEPARATOR.length
    }
    val toolsChars: Int = (0 until tools.length()).sumOf { tools.optJSONObject(it)?.optInt("chars") ?: 0 }
}

internal data class PromptSnapshotLoad(val snapshot: EffectiveSnapshot?)

@Volatile
private var latestSnapshot: PromptSnapshotLoad? = null

@Composable
internal fun rememberPromptSnapshot(fileName: String? = null): PromptSnapshotLoad? {
    val initial = latestSnapshot?.takeIf { fileName == null || it.snapshot?.file?.name == fileName }
    return rememberPromptFileData(initial, fileName) {
        if (fileName != null) {
            PromptSnapshotLoad(AgentRequestSnapshot.list().firstOrNull { it.name == fileName }?.let { file ->
                AgentRequestSnapshot.read(file)?.let { EffectiveSnapshot(file, it) }
            })
        } else {
            PromptSnapshotLoad(AgentRequestSnapshot.list().firstNotNullOfOrNull { file ->
                val json = AgentRequestSnapshot.read(file) ?: return@firstNotNullOfOrNull null
                val kind = AgentSnapshotAnalysis.kindOf(json)
                if (json.optString("purpose") == "CHAT" && (kind == SnapshotKind.CHAT || kind == SnapshotKind.CHAT_ONLY)) {
                    EffectiveSnapshot(file, json)
                } else {
                    null
                }
            }).also { latestSnapshot = it }
        }
    }
}

@Composable
internal fun rememberPromptSnapshotExport(): (EffectiveSnapshot) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<EffectiveSnapshot?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = pending
        pending = null
        if (uri == null || snapshot == null) return@rememberLauncherForActivityResult
        scope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(snapshot.json.toString())
                    } != null
                }.getOrDefault(false)
            }
            val message = if (exported) R.string.prompt_snapshot_exported else R.string.prompt_snapshot_export_failed
            toast(context, context.getString(message))
        }
    }
    return { snapshot ->
        pending = snapshot
        launcher.launch(snapshot.file.name)
    }
}

@Composable
internal fun rememberCopySnapshotSystem(): (JSONArray) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return { segments ->
        scope.launch {
            val text = withContext(Dispatchers.Default) { systemTextOf(segments) }
            copyPromptText(context, text)
        }
    }
}

internal fun systemTextOf(system: JSONArray?): String =
    (0 until (system?.length() ?: 0)).mapNotNull { system?.optJSONObject(it)?.optString("text") }
        .joinToString(SYSTEM_PROMPT_SEPARATOR)

@Composable
internal fun PromptPreferenceIcon(
    icon: ImageVector,
    tint: Color = MiuixTheme.colorScheme.onBackground,
) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.padding(end = 8.dp).size(24.dp),
        tint = tint,
    )
}
