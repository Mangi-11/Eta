package io.github.mangi.eta.ui.screens.prompts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.IntegrityLevel
import io.github.mangi.eta.agent.prompt.IntegrityReport
import io.github.mangi.eta.agent.prompt.PromptIntegrityGuard
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 提示词完整性自检（只读）。
 *
 * 不阻止任何请求，只把"提示词链路被人动过"的证据摊开：注入文件、注入框架痕迹、
 * 护栏句子缺失、最近一轮请求里的越狱特征。
 */
@Composable
internal fun PromptIntegrityScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<IntegrityReport?>(null) }
    var scanRequest by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, scanRequest) {
        report = withContext(Dispatchers.IO) { PromptIntegrityGuard.scan(context) }
    }

    val current = report
    ScaffoldPage(
        title = stringResource(R.string.prompt_integrity_title),
        onBack = onBack,
    ) {
        item(key = "status") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = when {
                        current == null -> stringResource(R.string.prompt_integrity_scanning)
                        current.worst == IntegrityLevel.OK -> stringResource(R.string.prompt_integrity_ok)
                        current.worst == IntegrityLevel.WARNING -> stringResource(R.string.prompt_integrity_warning)
                        else -> stringResource(R.string.prompt_integrity_critical)
                    },
                    summary = current?.let {
                        stringResource(
                            R.string.prompt_integrity_summary,
                            formatPromptTime(it.checkedAt),
                            it.findings.size,
                        )
                    } ?: stringResource(R.string.prompt_integrity_summary_none),
                    startAction = {
                        PromptPreferenceIcon(
                            icon = if (current?.worst == IntegrityLevel.OK) {
                                Icons.Rounded.GppGood
                            } else {
                                Icons.Rounded.GppMaybe
                            },
                            tint = when (current?.worst) {
                                IntegrityLevel.CRITICAL -> StatusError
                                IntegrityLevel.WARNING -> StatusWarning
                                else -> StatusSuccess
                            },
                        )
                    },
                    onClick = { scanRequest++ },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_integrity_rescan),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Refresh) },
                    onClick = { scanRequest++ },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_integrity_copy),
                    summary = stringResource(R.string.prompt_integrity_copy_hint),
                    startAction = { PromptPreferenceIcon(icon = Icons.Rounded.Shield) },
                    onClick = {
                        val text = buildString {
                            val snapshot = report ?: return@BasicComponent
                            appendLine(context.getString(R.string.prompt_integrity_title) + " · " + formatPromptTime(snapshot.checkedAt))
                            appendLine(snapshot.worst.name + " · " + context.getString(R.string.prompt_integrity_findings, snapshot.findings.size))
                            snapshot.findings.forEach { finding ->
                                appendLine("- [${finding.level.name}] ${finding.code} · ${finding.title}")
                                appendLine("  ${finding.detail}")
                            }
                        }
                        copyPromptText(context, text)
                    },
                )
            }
        }

        if (current != null && current.findings.isNotEmpty()) {
            item(key = "findings_title") {
                SmallTitle(stringResource(R.string.prompt_integrity_findings, current.findings.size))
            }
            items(current.findings.size, key = { index -> "finding-$index" }) { index ->
                val finding = current.findings[index]
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = finding.title,
                            color = if (finding.level == IntegrityLevel.CRITICAL) {
                                StatusError
                            } else {
                                MiuixTheme.colorScheme.onSurface
                            },
                        )
                        Text(
                            text = finding.detail,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Text(
                            text = finding.code,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }

        item(key = "scope_title") {
            SmallTitle(stringResource(R.string.prompt_integrity_scope_group))
        }
        item(key = "scope") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    listOf(
                        R.string.prompt_integrity_scope_files,
                        R.string.prompt_integrity_scope_xposed,
                        R.string.prompt_integrity_scope_maps,
                        R.string.prompt_integrity_scope_anchors,
                        R.string.prompt_integrity_scope_snapshot,
                    ).forEach { res ->
                        Text(
                            text = "· " + stringResource(res),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.prompt_integrity_scope_readonly),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}
