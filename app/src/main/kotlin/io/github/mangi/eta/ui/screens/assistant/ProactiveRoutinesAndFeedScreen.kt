package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import io.github.mangi.eta.ui.components.chat.AssistantOriginBadge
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
import io.github.mangi.eta.ui.components.chat.AssistantBadge
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@StringRes
internal fun runStatusLabel(status: ProactiveRunStatus): Int = when (status) {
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

    ScaffoldPage(title = stringResource(R.string.route_proactive_routines_feed), onBack = onBack, modifier = Modifier.imePadding()) {
        item(key = "feed") {
            SmallTitle(stringResource(R.string.assistant_feed_title))
            AssistantCard {
                SwitchPreference(title = stringResource(R.string.assistant_feed_enabled), checked = settings.feedEnabled,
                    onCheckedChange = { value -> update { it.copy(feedEnabled = value) } })
                AssistantTimePreference(stringResource(R.string.assistant_feed_time), settings.feedHour,
                    settings.feedMinute, settings.feedEnabled) { h, m ->
                    update { it.copy(feedHour = h, feedMinute = m) }
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), horizontalAlignment = Alignment.End) {
                    AssistantField(stringResource(R.string.assistant_feed_preferences), preferences,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 6),
                        enabled = !saving) { value ->
                        editing = true
                        preferences = value.take(4000)
                    }
                    Spacer(Modifier.height(10.dp))
                    TextButton(text = stringResource(R.string.action_save), enabled = editing && !saving,
                        colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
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
                ArrowPreference(title = stringResource(R.string.assistant_manage_all_tasks),
                    summary = stringResource(R.string.assistant_manage_all_tasks_hint),
                    onClick = { onNavigate(AppRoute.ScheduledTasks) })
                ArrowPreference(title = stringResource(R.string.assistant_routine_add),
                    onClick = { onNavigate(AppRoute.ScheduledTaskEditor(personalAssistant = true)) })
            }
            if (routines.isEmpty()) FooterHint(text = stringResource(R.string.assistant_routine_empty))
        }
        items(routines, key = { "routine:${it.id}" }) { task ->
            AssistantCard {
                BasicComponent(title = task.name, summary = when {
                    task.id in activeTasks -> stringResource(R.string.assistant_run_running)
                    !task.autoDisabledReason.isNullOrBlank() -> task.autoDisabledReason
                    !task.enabled -> stringResource(R.string.assistant_routine_disabled)
                    task.nextRunAt != null -> stringResource(R.string.assistant_schedule_next, assistantDateTime(task.nextRunAt))
                    else -> stringResource(R.string.assistant_schedule_not_scheduled)
                }, onClick = { onNavigate(AppRoute.ScheduledTaskDetail(task.id)) }, endActions = {
                    TextButton(text = stringResource(R.string.assistant_routine_run_short),
                        enabled = settings.enabled && task.id !in activeTasks, onClick = {
                            requestNotifications()
                            scope.assistantOperation(context) {
                                val result = assistantIo { ScheduledTaskRunner.triggerManualRun(context, task.id) }
                                showAssistantRunResult(context, result == ScheduledTaskRunner.ManualTriggerResult.Started)
                            }
                        })
                })
            }
        }
        item(key = "recent") {
            SmallTitle(stringResource(R.string.assistant_runs_recent))
            if (runs.isEmpty()) FooterHint(text = stringResource(R.string.assistant_runs_empty))
        }
        items(runs, key = { "run:${it.id}" }) { run ->
            AssistantCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val origin = ProactiveTurnOrigin.fromWireValue(run.origin)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistantOriginBadge(origin, run.label, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.weight(1f))
                        AssistantMetadata(assistantDateTime(run.startedAt), maxLines = 1)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProactiveRunStatus.entries.firstOrNull { it.wireValue == run.status }?.let { status ->
                            val scheme = MiuixTheme.colorScheme
                            val tint: Color = when (status) {
                                ProactiveRunStatus.DELIVERED, ProactiveRunStatus.RUNNING -> scheme.primary
                                ProactiveRunStatus.FAILED, ProactiveRunStatus.TIMEOUT -> scheme.error
                                ProactiveRunStatus.QUIET, ProactiveRunStatus.CANCELLED -> scheme.onSurfaceVariantSummary
                            }
                            AssistantBadge(stringResource(runStatusLabel(status)), tint = tint)
                        }
                        if (run.modelLabel.isNotBlank()) AssistantMetadata(run.modelLabel, maxLines = 1)
                    }
                    if (run.summary.isNotBlank()) Text(run.summary, style = MiuixTheme.textStyles.body2,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
