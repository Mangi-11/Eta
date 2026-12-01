package io.github.mangi.eta.ui.screens.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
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
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.chat.AssistantBadge
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@StringRes
internal fun goalStatusLabel(status: String): Int = when (status) {
    ProactiveGoalStatus.ATTENTION -> R.string.assistant_goal_attention
    ProactiveGoalStatus.PAUSED -> R.string.assistant_goal_paused
    ProactiveGoalStatus.DONE -> R.string.assistant_goal_done
    else -> R.string.assistant_goal_on_track
}

@Composable
internal fun goalCadence(hours: Int, time: String): String =
    if (hours > 0) stringResource(R.string.assistant_goal_interval, hours)
    else stringResource(R.string.assistant_goal_daily, time)

@Composable
internal fun ProactiveGoalsScreen(onNavigate: (AppRoute) -> Unit, onBack: () -> Unit, requestNotifications: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    val goals by remember(context) { ProactiveGoalRepository.observe(context) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var deletion by remember { mutableStateOf<ProactiveGoalEntity?>(null) }

    fun changeStatus(goal: ProactiveGoalEntity, status: String) {
        scope.assistantOperation(context) {
            assistantIo { ProactiveGoalRepository.update(goal.id, context) { current ->
                current.copy(status = status, enabled = status != ProactiveGoalStatus.PAUSED && status != ProactiveGoalStatus.DONE,
                    progress = if (status == ProactiveGoalStatus.DONE) 100 else current.progress,
                    updatedAt = System.currentTimeMillis())
            } }
        }
    }

    ScaffoldPage(title = stringResource(R.string.route_proactive_goals), onBack = onBack) {
        item(key = "add_goal") {
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_goal_new),
                    onClick = { onNavigate(AppRoute.ProactiveGoalEditor()) })
            }
            if (goals.isEmpty()) FooterHint(text = stringResource(R.string.assistant_goal_empty))
        }
        items(goals, key = { it.id }) { goal ->
            AssistantCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(goal.title, style = MiuixTheme.textStyles.title3)
                    AssistantBadge(stringResource(goalStatusLabel(goal.status)), emphasized = goal.status == ProactiveGoalStatus.ATTENTION)
                    AssistantProgress(goal.progress)
                    Text(stringResource(R.string.assistant_goal_progress, goal.progress))
                    Text(goalCadence(goal.checkEveryHours, assistantTime(goal.checkHour, goal.checkMinute)), style = MiuixTheme.textStyles.body2)
                    goal.nextCheckAt?.let { Text(stringResource(R.string.assistant_goal_next_check, assistantDateTime(it))) }
                    goal.dueDate?.let { Text(stringResource(R.string.assistant_goal_due_display, it)) }
                    goal.lastNote?.let { Text(it, style = MiuixTheme.textStyles.body2) }
                }
                if (goal.enabled && ProactiveGoalStatus.schedules(goal.status)) {
                    ArrowPreference(title = stringResource(R.string.assistant_goal_check_now), enabled = settings.enabled, onClick = {
                        requestNotifications()
                        scope.assistantOperation(context) {
                            showAssistantRunResult(context, assistantIo { ProactiveRunner.checkGoalNow(context, goal.id) } != null)
                        }
                    })
                    ArrowPreference(title = stringResource(R.string.assistant_goal_pause),
                        onClick = { changeStatus(goal, ProactiveGoalStatus.PAUSED) })
                } else if (goal.status != ProactiveGoalStatus.DONE) {
                    ArrowPreference(title = stringResource(R.string.assistant_goal_resume),
                        onClick = { changeStatus(goal, ProactiveGoalStatus.ACTIVE) })
                }
                if (goal.status != ProactiveGoalStatus.DONE) {
                    ArrowPreference(title = stringResource(R.string.assistant_goal_mark_done),
                        onClick = { changeStatus(goal, ProactiveGoalStatus.DONE) })
                }
                ArrowPreference(title = stringResource(R.string.action_edit), onClick = { onNavigate(AppRoute.ProactiveGoalEditor(goal.id)) })
                ArrowPreference(title = stringResource(R.string.assistant_goal_delete), onClick = { deletion = goal })
            }
        }
    }
    val goal = deletion
    if (goal != null) AssistantConfirm(true, stringResource(R.string.assistant_goal_delete),
        stringResource(R.string.assistant_goal_delete_summary, goal.title), { deletion = null }) {
        deletion = null
        scope.assistantOperation(context) { assistantIo { ProactiveGoalRepository.delete(goal.id, context) } }
    }
}
