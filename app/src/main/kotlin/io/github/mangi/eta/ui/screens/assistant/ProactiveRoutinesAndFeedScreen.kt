package io.github.mangi.eta.ui.screens.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.proactive.ProactiveRunner
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunner
import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.repository.ProactiveRunRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.chat.AssistantBadge
import io.github.mangi.eta.ui.components.chat.assistantOriginLabel
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@StringRes
private fun runStatusLabel(status: ProactiveRunStatus): Int = when (status) {
    ProactiveRunStatus.RUNNING -> R.string.assistant_run_running
    ProactiveRunStatus.DELIVERED -> R.string.assistant_run_delivered
    ProactiveRunStatus.QUIET -> R.string.assistant_run_quiet
    ProactiveRunStatus.FAILED -> R.string.assistant_run_failed
    ProactiveRunStatus.CANCELLED -> R.string.assistant_run_cancelled
    ProactiveRunStatus.TIMEOUT -> R.string.assistant_run_timeout
}

@Composable
internal fun ProactiveRoutinesAndFeedScreen(
    onNavigate: (AppRoute) -> Unit, onBack: () -> Unit, requestNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    val update = rememberAssistantSettingsUpdate()
    val tasks by remember(context) { ScheduledTaskRepository.observeTasks(context) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val routines = tasks.filter { it.sessionMode == ScheduledTaskSessionMode.PERSONAL_ASSISTANT }
    val runs by remember(context) { ProactiveRunRepository.observe(limit = 200, context = context) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeTasks by ScheduledTaskRunner.activeTaskIds.collectAsStateWithLifecycle()
    var preferences by remember { mutableStateOf(settings.feedPreferences) }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(settings.feedPreferences) {
        if (!editing) preferences = settings.feedPreferences
    }

    ScaffoldPage(title = stringResource(R.string.route_proactive_routines_feed), onBack = onBack) {
        item(key = "feed") {
            SmallTitle(stringResource(R.string.assistant_feed_title))
            AssistantCard {
                SwitchPreference(title = stringResource(R.string.assistant_feed_enabled), checked = settings.feedEnabled,
                    onCheckedChange = { value -> update { it.copy(feedEnabled = value) } })
                AssistantTimePreference(stringResource(R.string.assistant_feed_time), settings.feedHour,
                    settings.feedMinute, settings.feedEnabled) { h, m ->
                    update { it.copy(feedHour = h, feedMinute = m) }
                }
                Column(Modifier.padding(16.dp)) {
                    SettingsTextField(stringResource(R.string.assistant_feed_preferences), preferences,
                        singleLine = false, enabled = !saving) { value ->
                        editing = true
                        preferences = value.take(4000)
                    }
                    TextButton(text = stringResource(R.string.action_save), enabled = editing && !saving, onClick = {
                        val value = preferences
                        saving = true
                        scope.assistantOperation(context) {
                            try {
                                RuntimeConfigRepository.updateProactiveSettings { it.copy(feedPreferences = value) }
                                editing = false
                            } finally { saving = false }
                        }
                    })
                }
                ArrowPreference(title = stringResource(R.string.assistant_run_once), enabled = settings.enabled, onClick = {
                    requestNotifications()
                    scope.assistantOperation(context) {
                        showAssistantRunResult(context, assistantIo { ProactiveRunner.runFeedNow(context) } != null)
                    }
                })
            }
        }
        item(key = "routines") {
            SmallTitle(stringResource(R.string.assistant_routines))
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_routine_add),
                    onClick = { onNavigate(AppRoute.ScheduledTaskEditor(personalAssistant = true)) })
            }
            if (routines.isEmpty()) FooterHint(text = stringResource(R.string.assistant_routine_empty))
        }
        items(routines, key = { "routine:${it.id}" }) { task ->
            AssistantCard {
                ArrowPreference(title = task.name, summary = when {
                    !task.enabled -> stringResource(R.string.assistant_routine_disabled)
                    task.nextRunAt != null -> assistantDateTime(task.nextRunAt)
                    else -> task.prompt.take(160)
                }, onClick = { onNavigate(AppRoute.ScheduledTaskDetail(task.id)) })
                ArrowPreference(title = stringResource(R.string.assistant_run_once),
                    enabled = settings.enabled && task.id !in activeTasks, onClick = {
                        requestNotifications()
                        scope.assistantOperation(context) {
                            val result = assistantIo { ScheduledTaskRunner.triggerManualRun(context, task.id) }
                            showAssistantRunResult(context, result == ScheduledTaskRunner.ManualTriggerResult.Started)
                        }
                    })
                ArrowPreference(title = stringResource(R.string.action_edit),
                    onClick = { onNavigate(AppRoute.ScheduledTaskEditor(taskId = task.id)) })
            }
        }
        item(key = "recent") {
            SmallTitle(stringResource(R.string.assistant_runs_recent))
            if (runs.isEmpty()) FooterHint(text = stringResource(R.string.assistant_runs_empty))
        }
        items(runs, key = { "run:${it.id}" }) { run ->
            AssistantCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val origin = ProactiveTurnOrigin.fromWireValue(run.origin)
                    AssistantBadge(assistantOriginLabel(origin, run.label))
                    Text(if (origin == ProactiveTurnOrigin.FEED) stringResource(R.string.assistant_feed_title) else run.label,
                        style = MiuixTheme.textStyles.title3)
                    ProactiveRunStatus.entries.firstOrNull { it.wireValue == run.status }?.let { status ->
                        Text(stringResource(runStatusLabel(status)))
                    }
                    if (run.modelLabel.isNotBlank()) Text(run.modelLabel, style = MiuixTheme.textStyles.body2)
                    if (run.summary.isNotBlank()) Text(run.summary)
                    Text(assistantDateTime(run.startedAt), style = MiuixTheme.textStyles.body2)
                }
            }
        }
    }
}
