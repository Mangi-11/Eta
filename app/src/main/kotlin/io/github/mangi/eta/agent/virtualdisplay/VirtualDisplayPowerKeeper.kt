package io.github.mangi.eta.agent.virtualdisplay

import android.annotation.SuppressLint
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 虚拟屏独立电源组（PowerGroup）保活与定向唤醒。
 *
 * 锁屏时 Keyguard 会通过 WindowManager 下发全局 10 秒 `userActivityTimeout`，
 * 若不为带 `FLAG_OWN_DISPLAY_GROUP` 的虚拟屏单独持有按 `displayId` 绑定的屏幕锁，
 * 虚拟屏约 10 秒后会被 PowerManagerService 压灭导致后台无障碍查询与输入持续超时。
 *
 * 安全约束：
 * - 严格校验 `displayId > 0`，绝不对物理主屏（`DEFAULT_DISPLAY`）或全局（`INVALID_DISPLAY`）生效；
 * - 仅调用显式按 `displayId` 隔离的接口（Android 16+ 的 displayContext 公开重载、3 参 `newWakeLock`、
 *   8 参 `IPowerManager.acquireWakeLock`、`wakeUpWithDisplayId` 或带 `displayId` 的 `ACQUIRE_CAUSES_WAKEUP`），
 *   绝不回退到无 `displayId` 的全局接口，避免误点亮物理主屏。
 */
internal object VirtualDisplayPowerKeeper {
    const val DEFAULT_WAKE_LOCK_TAG = "Eta:VirtualDisplay"
    const val DEFAULT_WAKE_DETAILS = "eta:virtual_display"

    /** PowerManager.WAKE_REASON_APPLICATION (AOSP PowerManager.java, API 34-37) */
    const val WAKE_REASON_APPLICATION = 2

    /** PowerManager.SCREEN_BRIGHT_WAKE_LOCK，不附带 ACQUIRE_CAUSES_WAKEUP，唤醒与保活显式分离。 */
    @Suppress("DEPRECATION")
    const val VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS = PowerManager.SCREEN_BRIGHT_WAKE_LOCK

    /** Android 14/15 缺失 wakeUpWithDisplayId 时用于按 displayId 仅唤醒目标 PowerGroup 的一次性标志。 */
    @Suppress("DEPRECATION")
    const val VIRTUAL_DISPLAY_WAKEUP_FLAGS =
        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP

    class WakeLockHandle internal constructor(
        private val releaseAction: () -> Unit,
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        val isClosed: Boolean
            get() = closed.get()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                releaseAction()
            } catch (_: Throwable) {
                // 释放阶段的异常不再向外抛出
            }
        }
    }

    /**
     * 为指定虚拟屏获取按 `displayId` 隔离的屏幕保活锁。
     *
     * 优先顺序：
     * 1. Android 16+（API 36+）通过 `displayContext` 走公开 SDK 2 参 `newWakeLock`（系统已自动绑定 `mContext.getDisplayId()`）；
     * 2. 3 参隐藏重载 `PowerManager.newWakeLock(int, String, int)`（绝不回退全局 2 参）；
     * 3. 直连 `IPowerManager.acquireWakeLock(..., displayId)`（适配 `app_process` / `system_server` 及隐藏 API 受限场景）。
     */
    fun acquire(
        powerManager: Any? = null,
        displayId: Int,
        tag: String = DEFAULT_WAKE_LOCK_TAG,
        powerService: Any? = null,
        appContext: Context? = null,
        display: Display? = null,
        opPackageName: String = "android",
        tokenProvider: () -> IBinder = ::Binder,
    ): WakeLockHandle? {
        if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) return null
        acquireViaDisplayContext(appContext, display, displayId, tag)?.let { return it }
        acquireViaPowerManager(powerManager, displayId, tag, VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS)?.let { return it }
        return acquireViaPowerService(
            powerService = powerService,
            displayId = displayId,
            tag = tag,
            flags = VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS,
            opPackageName = opPackageName,
            tokenProvider = tokenProvider,
        )
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireViaDisplayContext(
        appContext: Context?,
        display: Display?,
        displayId: Int,
        tag: String,
    ): WakeLockHandle? {
        if (appContext == null || display == null || display.displayId != displayId) return null
        val sdkInt = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
        if (sdkInt < 36) return null
        val displayContext = runCatching { appContext.createDisplayContext(display) }.getOrNull() ?: return null
        if (runCatching { displayContext.display.displayId }.getOrNull() != displayId) return null
        val pm = runCatching { displayContext.getSystemService(PowerManager::class.java) }.getOrNull() ?: return null
        val wakeLock = runCatching {
            @Suppress("DEPRECATION")
            pm.newWakeLock(VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS, tag).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull() ?: return null
        return WakeLockHandle {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun acquireViaPowerManager(
        powerManager: Any?,
        displayId: Int,
        tag: String,
        flags: Int,
    ): WakeLockHandle? {
        if (powerManager == null) return null
        val newWakeLock = powerManager.javaClass.methods.firstOrNull { method ->
            method.name == "newWakeLock" &&
                method.parameterCount == 3 &&
                method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                method.parameterTypes[1] == String::class.java &&
                method.parameterTypes[2] == Int::class.javaPrimitiveType
        } ?: return null

        val wakeLock = runCatching {
            newWakeLock.invoke(powerManager, flags, tag, displayId)
        }.getOrNull() ?: return null

        try {
            wakeLock.javaClass.methods.firstOrNull {
                it.name == "setReferenceCounted" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }?.invoke(wakeLock, false)
        } catch (_: Throwable) {
            // 忽略不支持 setReferenceCounted 的自定义实现
        }

        val acquireMethod = wakeLock.javaClass.methods.firstOrNull {
            it.name == "acquire" && it.parameterCount == 0
        } ?: return null

        val acquired = runCatching {
            acquireMethod.invoke(wakeLock)
            true
        }.getOrDefault(false)
        if (!acquired) return null

        val isHeldMethod = wakeLock.javaClass.methods.firstOrNull {
            it.name == "isHeld" && it.parameterCount == 0
        }
        val releaseMethod = wakeLock.javaClass.methods.firstOrNull {
            it.name == "release" && it.parameterCount == 0
        }
        return WakeLockHandle {
            val held = isHeldMethod?.let { runCatching { it.invoke(wakeLock) as? Boolean }.getOrNull() } ?: true
            if (held) {
                releaseMethod?.invoke(wakeLock)
            }
        }
    }

    private fun acquireViaPowerService(
        powerService: Any?,
        displayId: Int,
        tag: String,
        flags: Int,
        opPackageName: String,
        tokenProvider: () -> IBinder,
    ): WakeLockHandle? {
        if (powerService == null) return null
        val acquireMethod = powerService.javaClass.methods.firstOrNull { method ->
            method.name == "acquireWakeLock" &&
                method.parameterCount in 7..8 &&
                IBinder::class.java.isAssignableFrom(method.parameterTypes[0]) &&
                method.parameterTypes[1] == Int::class.javaPrimitiveType &&
                method.parameterTypes[2] == String::class.java &&
                method.parameterTypes[3] == String::class.java &&
                method.parameterTypes[6] == Int::class.javaPrimitiveType
        } ?: return null
        val releaseMethod = powerService.javaClass.methods.firstOrNull { method ->
            method.name == "releaseWakeLock" &&
                method.parameterCount == 2 &&
                IBinder::class.java.isAssignableFrom(method.parameterTypes[0]) &&
                method.parameterTypes[1] == Int::class.javaPrimitiveType
        } ?: return null

        val token = runCatching(tokenProvider).getOrNull() ?: return null
        val args = arrayOfNulls<Any?>(acquireMethod.parameterCount).apply {
            this[0] = token
            this[1] = flags
            this[2] = tag
            this[3] = opPackageName
            this[4] = null // WorkSource
            this[5] = null // historyTag
            this[6] = displayId
        }
        val acquired = runCatching {
            acquireMethod.invoke(powerService, *args)
            true
        }.getOrDefault(false)
        if (!acquired) return null

        return WakeLockHandle {
            releaseMethod.invoke(powerService, token, 0)
        }
    }

    /**
     * 仅唤醒指定虚拟屏所属的 `PowerGroup`（需要 `DEVICE_POWER` / `TURN_SCREEN_ON`，供 Root 桥与 system_server 使用）。
     *
     * 优先顺序：
     * 1. Android 16+：`IPowerManager.wakeUpWithDisplayId(long, int, String, String, int)`；
     * 2. Android 16+：`PowerManager.wakeUp(long, int, String, int)`；
     * 3. Android 14/15 通用回退：短暂申请并立即释放绑在 `displayId` 上的 `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP`，
     *    在 AOSP 中由 `applyWakeLockFlagsOnAcquireLocked` 定向调用 `wakePowerGroupLocked(virtualGroupId)`，绝不唤醒物理主屏。
     */
    fun wakeDisplay(
        displayId: Int,
        powerManager: Any? = null,
        powerService: Any? = null,
        uptimeMillis: Long? = null,
        opPackageName: String = "android",
        reason: Int = WAKE_REASON_APPLICATION,
        details: String = DEFAULT_WAKE_DETAILS,
        tokenProvider: () -> IBinder = ::Binder,
    ): Boolean {
        if (!CanvasRoutingPolicy.isVirtualDisplay(displayId)) return false
        val now = uptimeMillis ?: runCatching { SystemClock.uptimeMillis() }.getOrDefault(0L)

        if (powerService != null) {
            val binderWake = powerService.javaClass.methods.firstOrNull { method ->
                method.name == "wakeUpWithDisplayId" &&
                    method.parameterCount == 5 &&
                    method.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    method.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    method.parameterTypes[2] == String::class.java &&
                    method.parameterTypes[3] == String::class.java &&
                    method.parameterTypes[4] == Int::class.javaPrimitiveType
            }
            if (binderWake != null) {
                val ok = runCatching {
                    binderWake.invoke(powerService, now, reason, details, opPackageName, displayId)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        if (powerManager != null) {
            val managerWake = powerManager.javaClass.methods.firstOrNull { method ->
                method.name == "wakeUp" &&
                    method.parameterCount == 4 &&
                    method.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    method.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    method.parameterTypes[2] == String::class.java &&
                    method.parameterTypes[3] == Int::class.javaPrimitiveType
            }
            if (managerWake != null) {
                val ok = runCatching {
                    managerWake.invoke(powerManager, now, reason, details, displayId)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        // Android 14/15 无 wakeUpWithDisplayId，使用严格绑定 displayId 的一次性 ACQUIRE_CAUSES_WAKEUP 仅唤醒虚拟屏 PowerGroup。
        val pulseHandle = acquireViaPowerManager(
            powerManager = powerManager,
            displayId = displayId,
            tag = "$DEFAULT_WAKE_LOCK_TAG:Wake",
            flags = VIRTUAL_DISPLAY_WAKEUP_FLAGS,
        ) ?: acquireViaPowerService(
            powerService = powerService,
            displayId = displayId,
            tag = "$DEFAULT_WAKE_LOCK_TAG:Wake",
            flags = VIRTUAL_DISPLAY_WAKEUP_FLAGS,
            opPackageName = opPackageName,
            tokenProvider = tokenProvider,
        )
        if (pulseHandle != null) {
            pulseHandle.close()
            return true
        }

        return false
    }

    /** 直接解析 `IPowerManager` Binder 代理，供 `app_process` 与 `system_server` 调用。 */
    fun resolvePowerService(): Any? = runCatching {
        val smClass = Class.forName("android.os.ServiceManager")
        val binder = smClass.getMethod("getService", String::class.java)
            .invoke(null, Context.POWER_SERVICE) as? IBinder ?: return@runCatching null
        val stubClass = Class.forName("android.os.IPowerManager\$Stub")
        stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }.getOrNull()
}
