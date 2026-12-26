package io.github.mangi.eta.ui.components.chat.composer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.markdown.EditorialLineHeightStyle
import io.github.mangi.eta.ui.model.ComposerSentMentionHighlightUi
import io.github.mangi.eta.ui.model.ComposerSentSkillPillUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 用户消息气泡顶部的单行折叠 Skill 微胶囊行（每枚高 `26.dp`）：
 * 默认仅呈现图标、等宽技能名与轻箭头，避免将长提示词摊入对话气泡；点按拉起 `GlassBottomSheet` 查看技能来源与摘要。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatSkillInvocationPillRow(
    skills: List<ComposerSentSkillPillUi>,
    modifier: Modifier = Modifier,
) {
    if (skills.isEmpty()) return
    var inspectedSkill by remember { mutableStateOf<ComposerSentSkillPillUi?>(null) }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        skills.forEach { skill ->
            ChatSkillInvocationPill(
                skill = skill,
                onClick = { inspectedSkill = skill },
            )
        }
    }

    SkillInvocationDetailSheet(
        skill = inspectedSkill,
        onDismiss = { inspectedSkill = null },
    )
}

@Composable
internal fun ChatSkillInvocationPill(
    skill: ComposerSentSkillPillUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val pillShape = RoundedCornerShape(percent = 50)
    val bgColor = colors.primary.copy(alpha = if (isDark) 0.16f else 0.10f)
    val borderColor = colors.primary.copy(alpha = if (isDark) 0.28f else 0.20f)
    val label = skill.skillName.ifBlank { skill.skillId }

    Row(
        modifier = modifier
            .height(26.dp)
            .clip(pillShape)
            .background(bgColor, pillShape)
            .border(0.5.dp, borderColor, pillShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Widget),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = colors.primary,
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = "/$label",
            style = MiuixTheme.textStyles.footnote1.copy(
                fontFamily = EtaMonospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(modifier = Modifier.width(3.dp))
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = colors.primary.copy(alpha = 0.72f),
        )
    }
}

/**
 * 为已发送用户气泡正文中的内联 `@` 引用构造克制的着色 `AnnotatedString`。
 */
internal fun buildSentMentionAnnotatedText(
    text: String,
    highlights: List<ComposerSentMentionHighlightUi>,
    accentColor: Color,
    isDark: Boolean,
): AnnotatedString {
    if (highlights.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    val chipBg = accentColor.copy(alpha = if (isDark) 0.16f else 0.10f)
    return buildAnnotatedString {
        append(text)
        highlights.forEach { range ->
            val start = range.start.coerceIn(0, text.length)
            val end = range.end.coerceIn(start, text.length)
            if (end > start) {
                addStyle(
                    style = SpanStyle(
                        color = accentColor,
                        background = chipBg,
                        fontWeight = FontWeight.Medium,
                    ),
                    start = start,
                    end = end,
                )
            }
        }
    }
}

@Composable
private fun SkillInvocationDetailSheet(
    skill: ComposerSentSkillPillUi?,
    onDismiss: () -> Unit,
) {
    var retainedSkill by remember { mutableStateOf<ComposerSentSkillPillUi?>(null) }
    if (skill != null) {
        retainedSkill = skill
    }
    val displaySkill = skill ?: retainedSkill
    val density = LocalDensity.current
    val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.56f

    GlassBottomSheet(
        show = skill != null,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = displaySkill?.let { "/${it.skillName.ifBlank { it.skillId }}" },
        onDismissRequest = onDismiss,
        onDismissFinished = {
            if (skill == null) retainedSkill = null
        },
    ) { innerPadding ->
        if (displaySkill != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Widget),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MiuixTheme.colorScheme.primary,
                            )
                            Text(
                                text = displaySkill.skillId,
                                style = MiuixTheme.textStyles.body2.copy(
                                    fontFamily = EtaMonospace,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MiuixTheme.colorScheme.onSurfaceContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val sourceLabel = resolveSkillSourceLabel(displaySkill.source)
                        if (sourceLabel.isNotBlank()) {
                            Text(
                                text = sourceLabel,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            text = displaySkill.description.ifBlank {
                                "本次发送已显式加载该技能，并在用户消息侧按安全预算展开执行。"
                            },
                            style = MiuixTheme.textStyles.body2.copy(
                                lineHeight = 20.sp,
                                lineHeightStyle = EditorialLineHeightStyle,
                            ),
                            color = MiuixTheme.colorScheme.onSurfaceContainer,
                        )
                    }
                }
            }
        }
    }
}

private fun resolveSkillSourceLabel(source: String): String = when (source.trim().lowercase()) {
    "builtin", "system" -> "来源 · 内置技能"
    "project", "workspace" -> "来源 · 项目技能"
    "user", "" -> "来源 · 已安装技能"
    else -> "来源 · $source"
}
