package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.text.input.TextFieldLineLimits
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.TextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.NumberPicker
import top.yukonga.miuix.kmp.basic.Text
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 助理页面统一使用设置页间距与 Miuix 卡片。 */
@Composable
internal fun AssistantCard(content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        content()
    }
}

@Composable
internal fun AssistantField(
    label: String,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    onEdit: (String) -> Unit,
) {
    TextField(state = rememberDraftTextFieldState(value, onEdit), label = label,
        modifier = modifier, enabled = enabled, lineLimits = lineLimits)
}

@Composable
internal fun AssistantMetadata(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier = modifier, style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
internal fun AssistantConfirm(
    show: Boolean, title: String, summary: String? = null,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    GlassDialog(show = show, title = title, summary = summary, backdrop = currentGlassOverlayBackdrop(),
        onDismissRequest = onDismiss) {
        DialogActions(confirmText = stringResource(R.string.action_confirm), destructive = true,
            onCancel = onDismiss, onConfirm = onConfirm)
    }
}

@Composable
internal fun assistantSettings(): ProactiveSettings {
    val flow = remember { RuntimeConfigRepository.proactiveSettingsFlow() }
    return flow.collectAsStateWithLifecycle(initialValue = ProactiveSettings()).value
}

@Composable
internal fun rememberAssistantSettingsUpdate(): ((ProactiveSettings) -> ProactiveSettings) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) {
        { transform -> scope.assistantOperation(context) { RuntimeConfigRepository.updateProactiveSettings(transform) } }
    }
}

internal fun CoroutineScope.assistantOperation(
    context: Context,
    block: suspend () -> Unit,
) = launch {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Toast.makeText(context, R.string.assistant_save_error, Toast.LENGTH_SHORT).show()
    }
}

internal suspend fun <T> assistantIo(action: suspend () -> T): T = withContext(Dispatchers.IO) { action() }

internal fun showAssistantRunResult(context: Context, accepted: Boolean) {
    Toast.makeText(context, if (accepted) R.string.assistant_run_accepted else R.string.assistant_run_unavailable,
        Toast.LENGTH_SHORT).show()
}

internal fun assistantTime(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
internal fun assistantDateTime(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

@Composable
internal fun AssistantTimePreference(
    title: String, hour: Int, minute: Int, enabled: Boolean = true, onSave: (Int, Int) -> Unit,
) {
    var show by remember { mutableStateOf(false) }
    var pickedHour by remember { mutableStateOf(hour) }
    var pickedMinute by remember { mutableStateOf(minute) }
    ArrowPreference(title = title, summary = assistantTime(hour, minute), enabled = enabled, onClick = {
        pickedHour = hour.coerceIn(0, 23)
        pickedMinute = minute.coerceIn(0, 59)
        show = true
    })
    if (show) GlassDialog(show = true, title = title, backdrop = currentGlassOverlayBackdrop(),
        onDismissRequest = { show = false }) {
        val hourLabel = stringResource(R.string.assistant_hour)
        val minuteLabel = stringResource(R.string.assistant_minute)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            NumberPicker(value = pickedHour, onValueChange = { pickedHour = it }, range = 0..23,
                wrapAround = true, label = { it.toString().padStart(2, '0') },
                modifier = Modifier.weight(1f).semantics { contentDescription = hourLabel })
            Text(":", style = MiuixTheme.textStyles.title1)
            NumberPicker(value = pickedMinute, onValueChange = { pickedMinute = it }, range = 0..59,
                wrapAround = true, label = { it.toString().padStart(2, '0') },
                modifier = Modifier.weight(1f).semantics { contentDescription = minuteLabel })
        }
        DialogActions(confirmText = stringResource(R.string.action_save), onCancel = { show = false },
            onConfirm = {
                show = false
                onSave(pickedHour, pickedMinute)
            })
    }
}

@Composable
internal fun AssistantProgress(progress: Int) {
    LinearProgressIndicator(progress = { progress.coerceIn(0, 100) / 100f })
}
