package io.github.mangi.eta.ui.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.github.mangi.eta.agent.device.CalendarPermissions
import io.github.mangi.eta.agent.device.DeviceLocationProvider
import io.github.mangi.eta.ui.model.LOCAL_NETWORK_PERMISSION_ITEM_ID

internal const val AUTOSTART_PERMISSION_ITEM_ID = "autostart"

internal fun startActivitySafely(context: Context, intent: Intent): Boolean =
    try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

internal fun openAppDetailsSettings(context: Context) {
    startActivitySafely(
        context,
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ),
    )
}

internal fun openNotificationSettings(context: Context) {
    if (!startActivitySafely(
            context,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    ) {
        openAppDetailsSettings(context)
    }
}

/**
 * 统一分发权限健康页与初次引导页的所有权限跳转。
 * 后台完全运行与自启动在各 ROM 入口差异大，统一打开应用详情页由用户自行设置，避免跳偏。
 */
internal fun handlePermissionItemAction(
    itemId: String,
    context: Context,
    preferRuntimeNotificationPrompt: Boolean,
    onRequestLocalNetwork: () -> Unit,
    onRequestRuntimePermissions: (Array<String>, Boolean) -> Unit,
    onRefreshPermissions: () -> Unit,
    onRequestRoot: () -> Unit,
) {
    when (itemId) {
        LOCAL_NETWORK_PERMISSION_ITEM_ID -> onRequestLocalNetwork()
        AUTOSTART_PERMISSION_ITEM_ID,
        "background",
        "app_list" -> openAppDetailsSettings(context)
        "notifications" -> {
            val granted = context.getSystemService(android.app.NotificationManager::class.java)
                ?.areNotificationsEnabled() == true
            if (preferRuntimeNotificationPrompt && !granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                onRequestRuntimePermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), false)
            } else {
                openNotificationSettings(context)
            }
        }
        "overlay" -> {
            if (!startActivitySafely(
                    context,
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            ) {
                openAppDetailsSettings(context)
            }
        }
        "accessibility" -> {
            if (!startActivitySafely(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
                openAppDetailsSettings(context)
            }
        }
        "exact_alarm" -> {
            if (!startActivitySafely(
                    context,
                    Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            ) {
                openAppDetailsSettings(context)
            }
        }
        "all_files" -> {
            val opened = startActivitySafely(
                context,
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
            if (!opened && !startActivitySafely(
                    context,
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                )
            ) {
                openAppDetailsSettings(context)
            }
        }
        "microphone" -> {
            val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            onRequestRuntimePermissions(arrayOf(Manifest.permission.RECORD_AUDIO), granted)
        }
        "calendar" -> {
            val granted = CalendarPermissions.granted(context, true)
            onRequestRuntimePermissions(CalendarPermissions.requested, granted)
        }
        "notification_policy" -> {
            if (!startActivitySafely(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))) {
                openAppDetailsSettings(context)
            }
        }
        "location" -> {
            when (DeviceLocationProvider.accessState(context)) {
                DeviceLocationProvider.AccessState.DENIED -> {
                    onRequestRuntimePermissions(
                        arrayOf(
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        ),
                        false,
                    )
                }
                DeviceLocationProvider.AccessState.FOREGROUND_ONLY -> openAppDetailsSettings(context)
                DeviceLocationProvider.AccessState.DISABLED -> {
                    if (!startActivitySafely(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))) {
                        openAppDetailsSettings(context)
                    }
                }
                DeviceLocationProvider.AccessState.AVAILABLE -> onRefreshPermissions()
            }
        }
        "notification_history" -> {
            if (!startActivitySafely(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) {
                openAppDetailsSettings(context)
            }
        }
        "usage_access" -> {
            if (!startActivitySafely(context, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
                openAppDetailsSettings(context)
            }
        }
        "root" -> onRequestRoot()
    }
}
