package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import io.github.mangi.eta.data.repository.AssistantScheduleRepository
import top.yukonga.miuix.kmp.basic.SmallTitle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.AgentStateFile
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import io.github.mangi.eta.data.repository.AgentStateSnapshot
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.navigation.AppRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val stateFiles = listOf(AgentStateFile.HEARTBEAT, AgentStateFile.SOUL, AgentStateFile.USER, AgentStateFile.MEMORY)

@StringRes
internal fun stateFileDescription(file: AgentStateFile): Int = when (file) {
    AgentStateFile.HEARTBEAT -> R.string.assistant_state_heartbeat
    AgentStateFile.SOUL -> R.string.assistant_state_soul
    AgentStateFile.USER -> R.string.assistant_state_user
    AgentStateFile.MEMORY -> R.string.assistant_state_memory
}

@Composable
internal fun AssistantStateFilesScreen(onNavigate: (AppRoute) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var files by remember { mutableStateOf<Map<AgentStateFile, AgentStateSnapshot?>>(emptyMap()) }
    var overview by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(true) }
    LaunchedEffect(context) {
        AgentStateFilesRepository.updates.onStart { emit(AgentStateFile.HEARTBEAT) }.collectLatest {
            files = assistantIo { stateFiles.associateWith { file -> runCatching { AgentStateFilesRepository.read(file) }.getOrNull() } }
        }
    }
    LaunchedEffect(context) {
        combine(ProactiveGoalRepository.observe(context), ScheduledTaskRepository.observeTasks(context),
            RuntimeConfigRepository.proactiveSettingsFlow(), AssistantScheduleRepository.observe(context)) { _, _, _, health -> health }
            .collectLatest { health ->
            try {
                overview = assistantIo { AgentStateFilesRepository.renderLiveScheduleOverview(context, health) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                overview = null
            }
        }
    }
    ScaffoldPage(title = stringResource(R.string.route_assistant_state_files), onBack = onBack) {
        item(key = "files") {
            SmallTitle(stringResource(R.string.assistant_files_count, stateFiles.size))
            AssistantCard {
                stateFiles.forEach { file ->
                    val snapshot = files[file]
                    val description = stringResource(stateFileDescription(file))
                    val revision = when {
                        snapshot != null -> stringResource(R.string.assistant_state_revision, snapshot.byteSize, snapshot.revision.take(12))
                        file in files -> stringResource(R.string.assistant_load_error)
                        else -> ""
                    }
                    ArrowPreference(title = file.fileName, summary = listOf(description, revision).filter(String::isNotBlank).joinToString("\n"),
                        onClick = { onNavigate(AppRoute.AssistantStateFileEditor(file.fileName)) })
                }
            }
        }
        item(key = "live_schedule") {
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_schedule_overview), onClick = { expanded = !expanded })
                if (expanded) Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val content = overview
                    if (content == null) AssistantMetadata(stringResource(R.string.assistant_load_error))
                    else content.lineSequence().filter(String::isNotBlank).drop(1).forEach { line ->
                        if (line.startsWith("## ")) Text(line.removePrefix("## "), style = MiuixTheme.textStyles.body1)
                        else AssistantMetadata(line)
                    }
                }
            }
        }
    }
}
