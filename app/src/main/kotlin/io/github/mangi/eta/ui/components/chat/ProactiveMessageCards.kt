package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import io.github.mangi.eta.ui.screens.assistant.AssistantMetadata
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
internal fun AssistantBadge(
    label: String, modifier: Modifier = Modifier, emphasized: Boolean = false, tint: Color? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val accent = if (emphasized) scheme.error else tint
    Text(label,
        modifier = modifier.clip(RoundedCornerShape(12.dp))
            .background(accent?.copy(alpha = 0.13f) ?: scheme.secondaryContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        color = accent ?: scheme.onSurface,
        style = MiuixTheme.textStyles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun assistantOriginLabel(origin: ProactiveTurnOrigin, label: String): String = when (origin) {
    ProactiveTurnOrigin.HUMAN -> label
    ProactiveTurnOrigin.BACKGROUND_JOB -> stringResource(R.string.assistant_origin_background, label)
    ProactiveTurnOrigin.ROUTINE -> stringResource(R.string.assistant_origin_routine, label)
    ProactiveTurnOrigin.FEED -> stringResource(R.string.assistant_origin_feed)
    ProactiveTurnOrigin.GOAL_CHECK -> stringResource(R.string.assistant_origin_goal, label)
    ProactiveTurnOrigin.HEARTBEAT -> stringResource(R.string.assistant_heartbeat_title)
}

@Composable
internal fun AssistantOriginBadge(origin: ProactiveTurnOrigin, label: String, modifier: Modifier = Modifier) {
    val colors = MiuixTheme.colorScheme
    val tint = when (origin) {
        ProactiveTurnOrigin.HEARTBEAT -> colors.primary
        ProactiveTurnOrigin.FEED -> colors.onTertiaryContainer
        ProactiveTurnOrigin.GOAL_CHECK -> colors.onSecondaryContainer
        ProactiveTurnOrigin.ROUTINE -> colors.onSurfaceVariantSummary
        ProactiveTurnOrigin.HUMAN, ProactiveTurnOrigin.BACKGROUND_JOB -> null
    }
    AssistantBadge(assistantOriginLabel(origin, label), modifier, tint = tint)
}

/** 卡片读取已持久化的结构化数据，支持只含卡片而没有正文的结果。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProactiveMessageCards(
    meta: ProactiveMessageMeta, onOpenGoals: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        meta.goalUpdates.forEach { goal ->
            Card(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                ArrowPreference(title = goal.goalTitle ?: goal.goalId, onClick = onOpenGoals)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    AssistantBadge(stringResource(goalStatusLabel(goal.status)), emphasized = goal.status == "attention")
                    AssistantProgress(goal.progress)
                    AssistantMetadata(stringResource(R.string.assistant_goal_progress, goal.progress))
                    if (goal.completedSteps.isNotEmpty()) {
                        Text(stringResource(R.string.assistant_goal_completed_steps, goal.completedSteps.joinToString(", ")),
                            style = MiuixTheme.textStyles.body2)
                    }
                    if (goal.note.isNotBlank()) Text(goal.note, style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        meta.goalsCreated.forEach { goal ->
            Card(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                ArrowPreference(title = goal.title, summary = stringResource(R.string.assistant_goal_created), onClick = onOpenGoals)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    AssistantMetadata(goalCadence(goal.checkEveryHours, goal.checkTime))
                    goal.steps.forEachIndexed { index, step -> Text("${index + 1}. $step") }
                }
            }
        }
        meta.feed.forEach { post ->
            Card(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (post.emoji.isNotBlank()) Text(post.emoji)
                        Text(post.title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.title3)
                        AssistantBadge(stringResource(feedTypeLabel(post.type)))
                    }
                    Text(post.body, style = MiuixTheme.textStyles.body2)
                    val sources = post.source.filter(String::isNotBlank)
                    if (sources.isNotEmpty()) FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        sources.forEach { AssistantBadge(it, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) }
                    }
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
