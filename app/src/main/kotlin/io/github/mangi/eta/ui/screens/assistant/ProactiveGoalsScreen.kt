package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import io.github.mangi.eta.ui.components.TopBarActionButton
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProactiveGoalsScreen(onNavigate: (AppRoute) -> Unit, onBack: () -> Unit, requestNotifications: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    val goals by remember(context) { ProactiveGoalRepository.observe(context) }.collectAsStateWithLifecycle(initialValue = emptyList())

    fun changeStatus(goal: ProactiveGoalEntity, status: String) {
        scope.assistantOperation(context) {
            assistantIo { ProactiveGoalRepository.update(goal.id, context) { current ->
                current.copy(status = status, enabled = status != ProactiveGoalStatus.PAUSED && status != ProactiveGoalStatus.DONE,
                    progress = if (status == ProactiveGoalStatus.DONE) 100 else current.progress,
                    updatedAt = System.currentTimeMillis())
            } }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.route_proactive_goals),
        onBack = onBack,
        actions = {
            TopBarActionButton(icon = MiuixIcons.Glass.Add, contentDescription = stringResource(R.string.assistant_goal_new),
                onClick = { onNavigate(AppRoute.ProactiveGoalEditor()) })
        },
    ) {
        if (goals.isEmpty()) item(key = "empty") { FooterHint(text = stringResource(R.string.assistant_goal_empty)) }
        items(goals, key = { it.id }) { goal ->
            val active = goal.enabled && ProactiveGoalStatus.schedules(goal.status)
            AssistantCard {
                Column(Modifier.fillMaxWidth().clickable { onNavigate(AppRoute.ProactiveGoalEditor(goal.id)) }
                    .padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(goal.title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.title3,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        AssistantBadge(stringResource(goalStatusLabel(goal.status)), emphasized = goal.status == ProactiveGoalStatus.ATTENTION)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { AssistantProgress(goal.progress) }
                        AssistantMetadata(stringResource(R.string.assistant_goal_progress, goal.progress))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AssistantMetadata(goalCadence(goal.checkEveryHours, assistantTime(goal.checkHour, goal.checkMinute)))
                        goal.nextCheckAt?.let { AssistantMetadata(stringResource(R.string.assistant_goal_next_check, assistantDateTime(it))) }
                        goal.dueDate?.let { AssistantMetadata(stringResource(R.string.assistant_goal_due_display, it)) }
                    }
                    goal.lastNote?.let {
                        Text(it, style = MiuixTheme.textStyles.body2, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    if (goal.status != ProactiveGoalStatus.DONE) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (active) {
                                TextButton(text = stringResource(R.string.assistant_goal_check_now), enabled = settings.enabled,
                                    colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                                        requestNotifications()
                                        scope.assistantOperation(context) {
                                            showAssistantRunResult(context, assistantIo { ProactiveRunner.checkGoalNow(context, goal.id) } != null)
                                        }
                                    })
                                TextButton(text = stringResource(R.string.assistant_goal_pause),
                                    onClick = { changeStatus(goal, ProactiveGoalStatus.PAUSED) })
                            } else TextButton(text = stringResource(R.string.assistant_goal_resume),
                                onClick = { changeStatus(goal, ProactiveGoalStatus.ACTIVE) })
                            TextButton(text = stringResource(R.string.assistant_goal_mark_done),
                                onClick = { changeStatus(goal, ProactiveGoalStatus.DONE) })
                        }
                    }
                }
            }
        }
    }
}
