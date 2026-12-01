package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.proactive.ProactiveRunner
import io.github.mangi.eta.data.model.ProactivityLevel
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun PersonalAssistantHubScreen(
    onNavigate: (AppRoute) -> Unit, onOpenChat: () -> Unit, onClearChat: () -> Unit,
    onBack: () -> Unit, requestNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    val update = rememberAssistantSettingsUpdate()
    var confirmClear by remember { mutableStateOf(false) }
    val levels = ProactivityLevel.entries
    ScaffoldPage(title = stringResource(R.string.route_personal_assistant_hub), onBack = onBack) {
        item(key = "behavior") {
            AssistantCard {
                SwitchPreference(title = stringResource(R.string.assistant_enabled), checked = settings.enabled,
                    onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } })
                GlassDropdownPreference(title = stringResource(R.string.assistant_proactivity),
                    items = listOf(stringResource(R.string.assistant_proactivity_low),
                        stringResource(R.string.assistant_proactivity_balanced), stringResource(R.string.assistant_proactivity_high)),
                    selectedIndex = settings.proactivityLevel.ordinal, backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { index -> update { it.copy(proactivityLevel = levels[index]) } })
                SwitchPreference(title = stringResource(R.string.assistant_quiet_hours), checked = settings.quietHoursEnabled,
                    onCheckedChange = { enabled -> update { it.copy(quietHoursEnabled = enabled) } })
                AssistantTimePreference(stringResource(R.string.assistant_quiet_start), settings.quietStartHour,
                    settings.quietStartMinute, settings.quietHoursEnabled) { h, m ->
                    update { it.copy(quietStartHour = h, quietStartMinute = m) }
                }
                AssistantTimePreference(stringResource(R.string.assistant_quiet_end), settings.quietEndHour,
                    settings.quietEndMinute, settings.quietHoursEnabled) { h, m ->
                    update { it.copy(quietEndHour = h, quietEndMinute = m) }
                }
            }
        }
        item(key = "actions") {
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_open_chat), onClick = onOpenChat)
                ArrowPreference(title = stringResource(R.string.assistant_run_feed), enabled = settings.enabled, onClick = {
                    requestNotifications()
                    scope.assistantOperation(context) {
                        showAssistantRunResult(context, assistantIo { ProactiveRunner.runFeedNow(context) } != null)
                    }
                })
                ArrowPreference(title = stringResource(R.string.assistant_clear_chat), onClick = { confirmClear = true })
            }
        }
        item(key = "management") {
            AssistantCard {
                listOf(
                    R.string.route_assistant_state_files to AppRoute.AssistantStateFiles,
                    R.string.route_proactive_goals to AppRoute.ProactiveGoals,
                    R.string.route_proactive_routines_feed to AppRoute.ProactiveRoutinesAndFeed,
                    R.string.route_approval_gate_settings to AppRoute.ApprovalGateSettings,
                    R.string.route_proactive_model_routing to AppRoute.ProactiveModelRouting,
                ).forEach { (label, route) ->
                    ArrowPreference(title = stringResource(label), onClick = { onNavigate(route) })
                }
            }
        }
    }
    AssistantConfirm(confirmClear, stringResource(R.string.assistant_clear_chat),
        stringResource(R.string.assistant_clear_chat_summary), { confirmClear = false }) {
        confirmClear = false
        onClearChat()
    }
}
