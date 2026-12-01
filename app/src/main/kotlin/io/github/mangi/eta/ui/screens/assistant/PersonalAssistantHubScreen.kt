package io.github.mangi.eta.ui.screens.assistant

import io.github.mangi.eta.agent.scheduler.ScheduledTaskHealthChecker
import io.github.mangi.eta.agent.device.AgentNotificationHistoryService
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import android.provider.Settings
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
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
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import io.github.mangi.eta.data.model.ProactivityLevel
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.AgentStateFile
import io.github.mangi.eta.data.repository.AssistantScheduleRepository
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

private val heartbeatPresets = listOf(15, 30, 60, 120, 240)

@Composable
internal fun PersonalAssistantHubScreen(
    onNavigate: (AppRoute) -> Unit,
    onOpenChat: () -> Unit,
    onClearChat: () -> Unit,
    onBack: () -> Unit,
    requestNotifications: () -> Unit,
    approvalGrantCount: Int = 0,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    val update = rememberAssistantSettingsUpdate()
    var healthRefresh by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(context, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) healthRefresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val health by remember(context, healthRefresh) { AssistantScheduleRepository.observe(context) }
        .collectAsStateWithLifecycle(initialValue = AssistantScheduleRepository.snapshot(context))
    val scheduledHealth = remember(context, healthRefresh) { ScheduledTaskHealthChecker.inspect(context) }
    val goals by remember(context) { ProactiveGoalRepository.observe(context) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val tasks by remember(context) { ScheduledTaskRepository.observeTasks(context) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val providers by remember { ProviderRepository.providersFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryId by remember { RuntimeConfigRepository.selectedModelIdFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val cheapModel = providers.enabledModel(settings.heartbeatCheckModel.modelId)?.model?.displayName
        ?: providers.enabledModel(primaryId)?.model?.displayName
        ?: stringResource(R.string.assistant_models_follow_primary)
    val noSchedule = stringResource(R.string.assistant_schedule_not_scheduled)
    val lastStatus = health.lastHeartbeatStatus?.let { stringResource(runStatusLabel(it)) } ?: noSchedule
    val heartbeatInterval = settings.effectiveHeartbeatIntervalMinutes
    val intervals = (heartbeatPresets + heartbeatInterval).distinct().sorted()
    val settingsState = settings.enabled
    var confirmClear by remember { mutableStateOf(false) }

    ScaffoldPage(title = stringResource(R.string.route_personal_assistant_hub), onBack = onBack) {
        if (!health.exactAlarmsAllowed || !health.notificationsAllowed || !health.notificationListenerGranted ||
            !health.notificationListenerConnected || !scheduledHealth.ignoringBatteryOptimizations) {
            item(key = "health") {
                SmallTitle(stringResource(R.string.assistant_health_title))
                AssistantCard {
                    fun openSettings(intent: Intent, fallback: Intent = ScheduledTaskHealthChecker.appDetailsIntent(context)) {
                        runCatching { context.startActivity(intent) }
                            .onFailure { runCatching { context.startActivity(fallback) } }
                    }
                    if (!health.exactAlarmsAllowed) ArrowPreference(
                        title = stringResource(R.string.scheduled_health_exact_alarm_title),
                        summary = stringResource(R.string.scheduled_health_exact_alarm_summary),
                        onClick = { openSettings(ScheduledTaskHealthChecker.exactAlarmSettingsIntent(context)) },
                    )
                    if (!health.notificationsAllowed) ArrowPreference(
                        title = stringResource(R.string.scheduled_health_notification_title),
                        summary = stringResource(R.string.scheduled_health_notification_summary),
                        onClick = { openSettings(ScheduledTaskHealthChecker.notificationSettingsIntent(context)) },
                    )
                    if (!health.notificationListenerGranted) ArrowPreference(
                        title = stringResource(R.string.assistant_health_listener_access),
                        onClick = { openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                    ) else if (!health.notificationListenerConnected) ArrowPreference(
                        title = stringResource(R.string.assistant_health_listener_reconnect),
                        onClick = { AgentNotificationHistoryService.requestRebindIfNeeded(context) },
                    )
                    if (!scheduledHealth.ignoringBatteryOptimizations) ArrowPreference(
                        title = stringResource(R.string.scheduled_health_battery_title),
                        summary = stringResource(R.string.scheduled_health_battery_summary),
                        onClick = { openSettings(ScheduledTaskHealthChecker.batteryOptimizationIntent(context),
                            ScheduledTaskHealthChecker.batterySettingsFallbackIntent(context)) },
                    )
                }
            }
        }
        item(key = "heartbeat") {
            SmallTitle(stringResource(R.string.assistant_section_heartbeat))
            AssistantCard {
                SwitchPreference(title = stringResource(R.string.assistant_enabled), checked = settingsState,
                    onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } })
                SwitchPreference(title = stringResource(R.string.assistant_heartbeat_enabled),
                    checked = settings.heartbeatEnabled && heartbeatInterval > 0, enabled = settingsState,
                    onCheckedChange = { enabled -> update {
                        it.copy(heartbeatEnabled = enabled, heartbeatIntervalMinutes =
                            if (enabled && it.heartbeatIntervalMinutes <= 0) 30 else it.heartbeatIntervalMinutes)
                    } })
                GlassDropdownPreference(
                    title = stringResource(R.string.assistant_heartbeat_interval),
                    items = intervals.map { minutes -> when {
                        minutes == 0 -> stringResource(R.string.assistant_routine_disabled)
                        minutes % 60 == 0 -> stringResource(R.string.assistant_heartbeat_hours, minutes / 60)
                        else -> stringResource(R.string.assistant_heartbeat_minutes, minutes)
                    } },
                    selectedIndex = intervals.indexOf(heartbeatInterval), enabled = settingsState,
                    backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { index -> update {
                        it.copy(heartbeatIntervalMinutes = intervals[index], heartbeatEnabled = intervals[index] > 0)
                    } },
                )
                SwitchPreference(title = stringResource(R.string.assistant_heartbeat_skip_busy),
                    checked = settings.heartbeatSkipWhenBusy, enabled = settings.periodicHeartbeatEnabled,
                    onCheckedChange = { enabled -> update { it.copy(heartbeatSkipWhenBusy = enabled) } })
                SwitchPreference(title = stringResource(R.string.assistant_background_inspection),
                    summary = stringResource(R.string.assistant_background_inspection_hint),
                    checked = settings.backgroundLocalInspection, enabled = settingsState,
                    onCheckedChange = { enabled -> update { it.copy(backgroundLocalInspection = enabled) } })
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    AssistantMetadata(stringResource(R.string.assistant_heartbeat_next,
                        health.nextHeartbeatAt?.let(::assistantDateTime) ?: noSchedule))
                    AssistantMetadata(stringResource(R.string.assistant_heartbeat_last,
                        health.lastHeartbeatAt?.let(::assistantDateTime) ?: noSchedule, lastStatus))
                }
                ArrowPreference(title = stringResource(R.string.assistant_heartbeat_run_now),
                    summary = stringResource(R.string.assistant_heartbeat_model_summary, cheapModel),
                    enabled = settingsState, onClick = {
                        requestNotifications()
                        scope.assistantOperation(context) {
                            showAssistantRunResult(context, assistantIo { ProactiveRunner.runHeartbeatNow(context) } != null)
                        }
                    })
            }
        }
        item(key = "messages") {
            SmallTitle(stringResource(R.string.assistant_section_messages))
            AssistantCard {
                GlassDropdownPreference(title = stringResource(R.string.assistant_proactivity),
                    items = listOf(stringResource(R.string.assistant_proactivity_low),
                        stringResource(R.string.assistant_proactivity_balanced), stringResource(R.string.assistant_proactivity_high)),
                    selectedIndex = settings.proactivityLevel.ordinal, backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { index -> update { it.copy(proactivityLevel = ProactivityLevel.entries[index]) } })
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
            SmallTitle(stringResource(R.string.assistant_section_actions))
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_open_chat),
                    summary = stringResource(R.string.assistant_open_chat_hint), onClick = onOpenChat)
                ArrowPreference(title = stringResource(R.string.assistant_run_feed),
                    summary = health.nextFeedAt?.let { stringResource(R.string.assistant_schedule_next, assistantDateTime(it)) } ?: noSchedule,
                    enabled = settingsState, onClick = {
                        requestNotifications()
                        scope.assistantOperation(context) {
                            showAssistantRunResult(context, assistantIo { ProactiveRunner.runFeedNow(context) } != null)
                        }
                    })
                ArrowPreference(title = stringResource(R.string.assistant_clear_chat),
                    summary = stringResource(R.string.assistant_clear_chat_summary), onClick = { confirmClear = true })
            }
        }
        item(key = "management") {
            SmallTitle(stringResource(R.string.assistant_section_configuration))
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.route_assistant_state_files),
                    summary = stringResource(R.string.assistant_files_count, AgentStateFile.entries.size),
                    onClick = { onNavigate(AppRoute.AssistantStateFiles) })
                ArrowPreference(title = stringResource(R.string.route_proactive_goals),
                    summary = stringResource(R.string.assistant_goal_count, goals.count { it.enabled && ProactiveGoalStatus.schedules(it.status) }),
                    onClick = { onNavigate(AppRoute.ProactiveGoals) })
                ArrowPreference(title = stringResource(R.string.route_proactive_routines_feed),
                    summary = stringResource(R.string.assistant_routine_count,
                        tasks.count { it.enabled && it.sessionMode == ScheduledTaskSessionMode.PERSONAL_ASSISTANT }),
                    onClick = { onNavigate(AppRoute.ProactiveRoutinesAndFeed) })
                ArrowPreference(title = stringResource(R.string.route_approval_gate_settings),
                    summary = stringResource(R.string.assistant_grant_count, approvalGrantCount),
                    onClick = { onNavigate(AppRoute.ApprovalGateSettings) })
                ArrowPreference(title = stringResource(R.string.route_proactive_model_routing),
                    summary = stringResource(R.string.assistant_heartbeat_model_summary, cheapModel),
                    onClick = { onNavigate(AppRoute.ProactiveModelRouting) })
            }
        }
    }
    AssistantConfirm(confirmClear, stringResource(R.string.assistant_clear_chat),
        stringResource(R.string.assistant_clear_chat_summary), { confirmClear = false }) {
        confirmClear = false
        onClearChat()
    }
}
