package io.github.mangi.eta.ui.components.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.ui.screens.assistant.AssistantProgress
import io.github.mangi.eta.ui.screens.assistant.goalCadence
import io.github.mangi.eta.ui.screens.assistant.goalStatusLabel
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AssistantBadge(label: String, modifier: Modifier = Modifier, emphasized: Boolean = false) {
    val scheme = MiuixTheme.colorScheme
    Text(label,
        modifier = modifier.clip(RoundedCornerShape(12.dp))
            .background(if (emphasized) scheme.error.copy(alpha = 0.12f) else scheme.secondaryContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        color = if (emphasized) scheme.error else scheme.onSurface,
        style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun assistantOriginLabel(origin: ProactiveTurnOrigin, label: String): String = when (origin) {
    ProactiveTurnOrigin.HUMAN -> label
    ProactiveTurnOrigin.BACKGROUND_JOB -> stringResource(R.string.assistant_origin_background, label)
    ProactiveTurnOrigin.ROUTINE -> stringResource(R.string.assistant_origin_routine, label)
    ProactiveTurnOrigin.FEED -> stringResource(R.string.assistant_origin_feed)
    ProactiveTurnOrigin.GOAL_CHECK -> stringResource(R.string.assistant_origin_goal, label)
}

/** 卡片读取已持久化的结构化数据，支持只含卡片而没有正文的结果。 */
@Composable
internal fun ProactiveMessageCards(
    meta: ProactiveMessageMeta, onOpenGoals: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        meta.goalUpdates.forEach { goal ->
            Card(modifier = Modifier.fillMaxWidth()) {
                ArrowPreference(title = goal.goalTitle ?: goal.goalId, onClick = onOpenGoals)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    AssistantBadge(stringResource(goalStatusLabel(goal.status)), emphasized = goal.status == "attention")
                    AssistantProgress(goal.progress)
                    Text(stringResource(R.string.assistant_goal_progress, goal.progress))
                    if (goal.completedSteps.isNotEmpty()) {
                        Text(stringResource(R.string.assistant_goal_completed_steps, goal.completedSteps.joinToString(", ")),
                            style = MiuixTheme.textStyles.body2)
                    }
                    if (goal.note.isNotBlank()) Text(goal.note, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        meta.goalsCreated.forEach { goal ->
            Card(modifier = Modifier.fillMaxWidth()) {
                ArrowPreference(title = goal.title, summary = stringResource(R.string.assistant_goal_created), onClick = onOpenGoals)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(goalCadence(goal.checkEveryHours, goal.checkTime), style = MiuixTheme.textStyles.body2)
                    goal.steps.forEachIndexed { index, step -> Text("${index + 1}. $step") }
                }
            }
        }
        meta.feed.forEach { post ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (post.emoji.isNotBlank()) Text(post.emoji)
                        Text(post.title, style = MiuixTheme.textStyles.title3)
                    }
                    AssistantBadge(stringResource(feedTypeLabel(post.type)))
                    Text(post.body, style = MiuixTheme.textStyles.body1)
                    post.source.filter(String::isNotBlank).forEach { AssistantBadge(it) }
                }
            }
        }
    }
}

@StringRes
private fun feedTypeLabel(type: String): Int = when (type) {
    "brief" -> R.string.assistant_feed_brief
    "reminder" -> R.string.assistant_feed_reminder
    "idea" -> R.string.assistant_feed_idea
    "goal" -> R.string.assistant_feed_goal
    "memory" -> R.string.assistant_feed_memory
    else -> R.string.assistant_feed_note
}
