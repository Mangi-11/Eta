package io.github.mangi.eta.ui.screens.prompts

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentTokenEstimator
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PromptTextField(
    label: String,
    subtitle: String?,
    value: String,
    editable: Boolean,
    hasOverride: Boolean,
    onValueChange: (String) -> Unit,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestEdit by rememberUpdatedState(onValueChange)
    val latestValue by rememberUpdatedState(value)
    val canEdit by rememberUpdatedState(editable)
    val stats = rememberPromptAnalysis(FieldStats(), value, debounceMillis = PROMPT_EDIT_DEBOUNCE_MILLIS) {
        FieldStats(value.length, AgentTokenEstimator.text(value), value.toByteArray(Charsets.UTF_8).size)
    }
    val paste: () -> Unit = {
        val previousValue = latestValue
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                if (clip == null || clip.itemCount == 0) "" else clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
            }
            if (canEdit && latestValue == previousValue) {
                if (text.isEmpty()) toast(context, context.getString(R.string.prompt_field_paste_empty))
                else latestEdit(text)
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(label, modifier = Modifier.padding(bottom = 8.dp))
        if (subtitle != null) {
            Text(
                text = subtitle,
                modifier = Modifier.padding(bottom = 8.dp),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(180.dp))
        } else {
            PromptInput(label, value, editable, onValueChange, Modifier.height(180.dp))
        }
        PromptFieldActions(
            stats, value.isNotEmpty(), editable, hasOverride, { expanded = true }, paste, { onValueChange("") }, onReset,
        )
    }

    GlassDialog(
        show = expanded,
        backdrop = currentGlassOverlayBackdrop(),
        onDismissRequest = { expanded = false },
        title = label,
        maxWidth = 720.dp,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.7f)) {
            PromptInput(label, value, editable, onValueChange, Modifier.weight(1f))
            PromptFieldActions(
                stats, value.isNotEmpty(), editable, hasOverride, null, paste, { onValueChange("") }, onReset,
            )
            TextButton(
                text = stringResource(R.string.action_done),
                onClick = { expanded = false },
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
}

private data class FieldStats(val characters: Int = 0, val tokens: Int = 0, val bytes: Int = 0)

@Composable
private fun PromptInput(
    label: String,
    value: String,
    editable: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
) {
    TextField(
        state = rememberDraftTextFieldState(value, onValueChange),
        readOnly = !editable,
        textStyle = MiuixTheme.textStyles.body1,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}

@Composable
private fun PromptFieldActions(
    stats: FieldStats,
    hasText: Boolean,
    editable: Boolean,
    modified: Boolean,
    onExpand: (() -> Unit)?,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    onReset: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = stringResource(R.string.prompt_field_stats, stats.characters, stats.tokens, stats.bytes),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onExpand != null) PromptFieldAction(Icons.Rounded.OpenInFull, R.string.prompt_field_expand, true, onExpand)
            PromptFieldAction(Icons.Rounded.ContentPaste, R.string.prompt_field_paste, editable, onPaste)
            PromptFieldAction(Icons.Rounded.Delete, R.string.prompt_field_clear, editable && (!modified || hasText), onClear)
            PromptFieldAction(Icons.Rounded.RestartAlt, R.string.prompt_field_reset, editable && modified, onReset)
        }
    }
}

@Composable
private fun PromptFieldAction(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    val description = stringResource(label)
    val modifier = Modifier.size(48.dp)
    IconButton(onClick = onClick, modifier = modifier, enabled = enabled) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                modifier = Modifier.size(20.dp),
                tint = if (enabled) MiuixTheme.colorScheme.onBackground
                    else MiuixTheme.colorScheme.disabledOnSecondaryVariant,
            )
    }
}
