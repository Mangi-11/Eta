package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import io.github.mangi.eta.ui.components.TopBarActionButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Ok
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.AgentStateFile
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import io.github.mangi.eta.data.repository.AgentStateFilesStore
import io.github.mangi.eta.data.repository.AgentStateSnapshot
import io.github.mangi.eta.data.repository.AgentStateWriteResult
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AssistantStateFileEditorScreen(fileName: String, onBack: () -> Unit) {
    val file = AgentStateFile.fromName(fileName)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember(file) { mutableStateOf<AgentStateSnapshot?>(null) }
    var draft by remember(file) { mutableStateOf("") }
    var reload by remember(file) { mutableIntStateOf(0) }
    var loadError by remember(file) { mutableStateOf(file == null) }
    var conflict by remember(file) { mutableStateOf(false) }
    var saving by remember(file) { mutableStateOf(false) }
    var confirmReset by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file, reload) {
        if (file != null) {
            val loaded = assistantIo { runCatching { AgentStateFilesRepository.read(file) }.getOrNull() }
            loadError = loaded == null
            if (loaded != null) {
                snapshot = loaded
                draft = loaded.content
                conflict = false
            }
        }
    }

    fun save(reset: Boolean) {
        val target = file ?: return
        val revision = snapshot?.revision ?: return
        if (saving || conflict) return
        val content = draft
        saving = true
        scope.assistantOperation(context) {
            try {
                val result = assistantIo {
                    if (reset) AgentStateFilesRepository.reset(target, revision)
                    else AgentStateFilesRepository.write(target, revision, content)
                }
                when (result) {
                    is AgentStateWriteResult.Success -> {
                        snapshot = result.snapshot
                        draft = result.snapshot.content
                    }
                    is AgentStateWriteResult.Conflict -> conflict = true
                }
            } finally {
                saving = false
            }
        }
    }

    val byteSize = remember(draft) { draft.toByteArray(Charsets.UTF_8).size }
    val withinLimits = byteSize <= AgentStateFilesStore.MAX_BYTES &&
        (file != AgentStateFile.SOUL || draft.length <= AgentStateFilesStore.MAX_SOUL_CHARS)
    ScaffoldPage(
        title = file?.fileName ?: stringResource(R.string.route_assistant_state_file_editor),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        actions = {
            TopBarActionButton(icon = MiuixIcons.Glass.Ok, contentDescription = stringResource(R.string.action_save),
                enabled = snapshot != null && !conflict && !saving && withinLimits && draft != snapshot?.content,
                onClick = { save(reset = false) })
        },
    ) {
        item(key = "editor") {
            AssistantCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (loadError) Text(stringResource(R.string.assistant_load_error))
                    if (snapshot != null && file != null) {
                        AssistantMetadata(stringResource(stateFileDescription(file)))
                        TextField(state = rememberDraftTextFieldState(draft) { draft = it },
                            readOnly = saving, label = stringResource(R.string.assistant_state_editor_body),
                            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 10, maxHeightInLines = 22),
                            modifier = Modifier.fillMaxWidth())
                        AssistantMetadata(stringResource(R.string.assistant_state_counts, draft.length, byteSize, AgentStateFilesStore.MAX_BYTES))
                        if (file == AgentStateFile.SOUL) AssistantMetadata(stringResource(
                            R.string.assistant_state_soul_limit, AgentStateFilesStore.MAX_SOUL_CHARS))
                        if (conflict) Text(stringResource(R.string.assistant_state_conflict), color = MiuixTheme.colorScheme.error)
                    }
                    if (file != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(
                        10.dp, androidx.compose.ui.Alignment.End,
                    )) {
                        if (conflict || loadError) {
                            TextButton(text = stringResource(R.string.assistant_state_reload),
                                colors = ButtonDefaults.textButtonColorsPrimary(), onClick = { reload++ })
                        }
                        if (snapshot != null) {
                            TextButton(text = stringResource(R.string.assistant_state_reset),
                                enabled = !conflict && !saving, onClick = { confirmReset = true })
                        }
                    }
                }
            }
        }
    }
    AssistantConfirm(confirmReset, stringResource(R.string.assistant_state_reset),
        stringResource(R.string.assistant_state_reset_summary, fileName), { confirmReset = false }) {
        confirmReset = false
        save(reset = true)
    }
}
