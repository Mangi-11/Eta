package io.github.mangi.eta.hook.system

import android.hardware.display.VirtualDisplayConfig
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.view.Display
import io.github.libxposed.api.XposedModule
import io.github.mangi.eta.agent.virtualdisplay.CanvasRoutingPolicy
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayPowerKeeper
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.hook.support.HookSupport
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.ModuleLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * 在 system_server 为 Eta 自身的后台虚拟屏授予 SYSTEM_UID 所有权、受信任显示标志、
 * 隐藏软键盘策略（DISPLAY_IME_POLICY_HIDE）与跨应用 Activity 启动放行。
 *
 * 严格限制调用方包名与虚拟屏名称（EtaAgentVirtualDisplay），不对其他应用开放权限。
 */
internal object VirtualDisplaySystemHooks {

    private const val DMS_CLASS = "com.android.server.display.DisplayManagerService"
    private const val DMS_BINDER_CLASS = "com.android.server.display.DisplayManagerService\$BinderService"
    private const val ATMS_CLASS = "com.android.server.wm.ActivityTaskManagerService"
    private const val ATS_CLASS = "com.android.server.wm.ActivityTaskSupervisor"

    private data class ManagedVirtualDisplay(
        val displayId: Int,
        val wakeLock: VirtualDisplayPowerKeeper.WakeLockHandle?,
        val deathRecipient: IBinder.DeathRecipient?,
    )

    private val activeEtaDisplayCreation = ThreadLocal.withInitial { false }
    private val activeEtaDisplayIds = ConcurrentHashMap.newKeySet<Int>()
    private val managedDisplays = ConcurrentHashMap<IBinder, ManagedVirtualDisplay>()

    fun install(
        module: XposedModule,
        rootLogger: ModuleLogger,
        classLoader: ClassLoader,
    ): HookInstallation {
        val hooks = HookRegistrar(module, rootLogger, "VirtualDisplay")
        return hooks.install {
            installDisplayManagerHooks(module, hooks, classLoader)
            installCrossAppLaunchHooks(hooks, classLoader)
            installTaskMoveHooks(hooks, classLoader)
        }
    }

    private fun installDisplayManagerHooks(module: XposedModule, hooks: HookRegistrar, classLoader: ClassLoader) {
        val dmsClass = HookSupport.findClassOrNull(classLoader, DMS_CLASS)
        val binderClass = HookSupport.findClassOrNull(classLoader, DMS_BINDER_CLASS)
        val createMethod = binderClass?.let { clazz ->
            HookSupport.findDeclaredMethods(clazz, makeAccessible = true) { method ->
                method.name == "createVirtualDisplay" &&
                    method.parameterCount >= 4 &&
                    method.parameterTypes[0] == VirtualDisplayConfig::class.java &&
                    method.parameterTypes[3] == String::class.java
            }.firstOrNull()
        }
        if (dmsClass == null || binderClass == null || createMethod == null) {
            hooks.missing(
                id = "system.virtual-display-create",
                description = "DisplayManagerService.createVirtualDisplay",
                detail = "未找到 DisplayManagerService\$BinderService.createVirtualDisplay",
            )
            return
        }
        val releaseMethod = HookSupport.findDeclaredMethods(binderClass, makeAccessible = true) { method ->
            method.name == "releaseVirtualDisplay" && method.parameterCount == 1 &&
                method.parameterTypes[0] == createMethod.parameterTypes[1]
        }.firstOrNull()
        if (releaseMethod == null) {
            hooks.missing(
                id = "system.virtual-display-release",
                description = "DisplayManagerService.releaseVirtualDisplay",
                detail = "未找到虚拟屏创建失败后的回收入口",
            )
            return
        }
        val releaseInvoker = module.getInvoker(releaseMethod)

        hooks.intercept(
            id = "system.virtual-display-create",
            executable = createMethod,
            description = "DisplayManagerService\$BinderService.createVirtualDisplay",
        ) { chain ->
            if (!Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED)) {
                return@intercept chain.proceed()
            }
            val args = chain.args.toMutableList()
            val config = args.getOrNull(0) as? VirtualDisplayConfig
            val packageName = args.getOrNull(3) as? String
            val isEta = (packageName == ModuleConfig.ETA_PACKAGE || packageName == "android") &&
                config != null &&
                config.name == CanvasRoutingPolicy.VIRTUAL_DISPLAY_NAME
            if (!isEta) {
                return@intercept chain.proceed()
            }
            val isInProcessEtaCaller = packageName == ModuleConfig.ETA_PACKAGE
            val upgraded = upgradeVirtualDisplayConfig(config) ?: config
            args[0] = upgraded
            args[3] = "android"
            activeEtaDisplayCreation.set(true)
            val identityToken = Binder.clearCallingIdentity()
            try {
                val result = chain.proceed(args.toTypedArray())
                if (result is Int && CanvasRoutingPolicy.isVirtualDisplay(result)) {
                    val imeResult = applyDisplayImePolicyHide(result)
                    if (!imeResult.ok) {
                        try {
                            releaseInvoker.invoke(chain.thisObject, args[1])
                        } catch (exception: Exception) {
                            hooks.logger.warn("Virtual display cleanup failed: type=${exception.javaClass.simpleName}")
                        }
                        hooks.logger.warn(
                            "Virtual display rejected: code=DISPLAY_IME_ISOLATION_UNAVAILABLE " +
                                "reason=${imeResult.reason} actualPolicy=${imeResult.actualPolicy} " +
                                "errorType=${imeResult.errorType}",
                        )
                        return@intercept Display.INVALID_DISPLAY
                    }
                    activeEtaDisplayIds.add(result)
                    val callbackBinder = extractCallbackBinder(args.getOrNull(1))
                    if (callbackBinder != null) {
                        // 进程内 LSPosed 路径在 system_server 以 SYSTEM_UID 持有定向屏幕锁，绕过 ColorOS HANS / Doze 丢锁；
                        // Root 路径由子进程自身以 SYSTEM_UID 持锁，此处仅登记清理表。
                        val wakeLock = if (isInProcessEtaCaller) {
                            VirtualDisplayPowerKeeper.acquire(
                                displayId = result,
                                powerService = VirtualDisplayPowerKeeper.resolvePowerService(),
                            ).also { acquired ->
                                if (acquired == null) {
                                    hooks.logger.warn("Virtual display system wake lock unavailable: displayId=$result")
                                }
                            }
                        } else {
                            null
                        }
                        registerManagedDisplay(callbackBinder, result, wakeLock)
                    }
                }
                result
            } finally {
                Binder.restoreCallingIdentity(identityToken)
                activeEtaDisplayCreation.set(false)
            }
        }

        hooks.intercept(
            id = "system.virtual-display-release",
            executable = releaseMethod,
            description = "DisplayManagerService\$BinderService.releaseVirtualDisplay",
        ) { chain ->
            extractCallbackBinder(chain.args.getOrNull(0))?.let(::releaseManagedDisplay)
            chain.proceed()
        }

        val checkPermMethod = HookSupport.findDeclaredMethods(dmsClass, makeAccessible = true) { method ->
            method.name == "checkCallingPermission" &&
                method.parameterCount == 2 &&
                method.parameterTypes[0] == String::class.java &&
                method.parameterTypes[1] == String::class.java &&
                method.returnType == Boolean::class.javaPrimitiveType
        }.firstOrNull()

        if (checkPermMethod != null) {
            hooks.intercept(
                id = "system.virtual-display-permission",
                executable = checkPermMethod,
                description = "DisplayManagerService.checkCallingPermission",
            ) { chain ->
                if (activeEtaDisplayCreation.get() == true) {
                    true
                } else {
                    chain.proceed()
                }
            }
        }
    }

    /**
     * 放行虚拟屏内部的跨应用 Activity 启动（App A -> App B），避免 ActivityTaskSupervisor 因跨 UID 拦截导致崩溃。
     */
    private fun installCrossAppLaunchHooks(hooks: HookRegistrar, classLoader: ClassLoader) {
        val atsClass = HookSupport.findClassOrNull(classLoader, ATS_CLASS) ?: return
        val canPlaceMethods = HookSupport.findDeclaredMethods(atsClass, makeAccessible = true) { method ->
            method.name == "canPlaceEntityOnDisplay" &&
                method.parameterCount >= 3 &&
                method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                method.returnType == Boolean::class.javaPrimitiveType
        }
        canPlaceMethods.forEachIndexed { index, method ->
            hooks.intercept(
                id = if (index == 0) "system.virtual-display-can-place" else "system.virtual-display-can-place-$index",
                executable = method,
                description = "ActivityTaskSupervisor.canPlaceEntityOnDisplay#$index",
            ) { chain ->
                val displayId = chain.args.getOrNull(0) as? Int ?: Display.DEFAULT_DISPLAY
                if (displayId in activeEtaDisplayIds) {
                    true
                } else {
                    chain.proceed()
                }
            }
        }
    }

    private fun extractCallbackBinder(callback: Any?): IBinder? = when (callback) {
        is IBinder -> callback
        is IInterface -> callback.asBinder()
        else -> null
    }

    private fun registerManagedDisplay(
        callbackBinder: IBinder,
        displayId: Int,
        wakeLock: VirtualDisplayPowerKeeper.WakeLockHandle?,
    ) {
        val recipient = IBinder.DeathRecipient { releaseManagedDisplay(callbackBinder) }
        val linked = try {
            callbackBinder.linkToDeath(recipient, 0)
            true
        } catch (_: Exception) {
            false
        }
        val entry = ManagedVirtualDisplay(
            displayId = displayId,
            wakeLock = wakeLock,
            deathRecipient = if (linked) recipient else null,
        )
        managedDisplays.put(callbackBinder, entry)?.let { previous ->
            cleanupManagedDisplay(callbackBinder, previous)
        }
        if (!linked && !callbackBinder.isBinderAlive) {
            releaseManagedDisplay(callbackBinder)
        }
    }

    private fun releaseManagedDisplay(callbackBinder: IBinder) {
        val removed = managedDisplays.remove(callbackBinder) ?: return
        cleanupManagedDisplay(callbackBinder, removed)
    }

    private fun cleanupManagedDisplay(
        callbackBinder: IBinder,
        entry: ManagedVirtualDisplay,
    ) {
        entry.deathRecipient?.let { recipient ->
            try {
                callbackBinder.unlinkToDeath(recipient, 0)
            } catch (_: Exception) {
                // 对端已死亡时忽略 unlink 失败
            }
        }
        val identityToken = Binder.clearCallingIdentity()
        try {
            entry.wakeLock?.close()
        } finally {
            Binder.restoreCallingIdentity(identityToken)
        }
        activeEtaDisplayIds.remove(entry.displayId)
    }

    private fun applyDisplayImePolicyHide(displayId: Int): CanvasRoutingPolicy.ImePolicyCheckResult {
        return try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wms = wmgClass.getMethod("getWindowManagerService").invoke(null)
            CanvasRoutingPolicy.applyDisplayImePolicyHide(wms = wms, displayId = displayId)
        } catch (exception: Exception) {
            val cause = (exception as? java.lang.reflect.InvocationTargetException)?.cause ?: exception
            CanvasRoutingPolicy.ImePolicyCheckResult(
                ok = false,
                reason = "WMS_LOOKUP_EXCEPTION",
                errorType = cause.javaClass.simpleName,
            )
        }
    }

    @android.annotation.SuppressLint("WrongConstant")
    private fun upgradeVirtualDisplayConfig(config: VirtualDisplayConfig): VirtualDisplayConfig? {
        if (config.name != CanvasRoutingPolicy.VIRTUAL_DISPLAY_NAME) return null
        return runCatching {
            VirtualDisplayConfig.Builder(
                config.name,
                config.width,
                config.height,
                config.densityDpi,
            ).apply {
                config.surface?.let(::setSurface)
                setFlags(config.flags or CanvasRoutingPolicy.TRUSTED_INTERACTIVE_FLAGS)
                if (config.requestedRefreshRate > 0f) {
                    setRequestedRefreshRate(config.requestedRefreshRate)
                }
            }.build()
        }.getOrDefault(config)
    }

    private fun installTaskMoveHooks(hooks: HookRegistrar, classLoader: ClassLoader) {
        val atmsClass = HookSupport.findClassOrNull(classLoader, ATMS_CLASS) ?: return

        HookSupport.findMethod(
            atmsClass,
            "getAllRootTaskInfosOnDisplay",
            Int::class.javaPrimitiveType!!,
        )?.let { listMethod ->
            hooks.intercept(
                id = "system.virtual-display-list-tasks",
                executable = listMethod,
                description = "ActivityTaskManagerService.getAllRootTaskInfosOnDisplay",
            ) { chain ->
                val displayId = chain.args.getOrNull(0) as? Int ?: Display.INVALID_DISPLAY
                if (displayId !in activeEtaDisplayIds ||
                    !Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED) ||
                    !isEtaCaller(chain.thisObject)
                ) {
                    return@intercept chain.proceed()
                }
                val token = Binder.clearCallingIdentity()
                try {
                    chain.proceed()
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
        }

        val moveMethod = HookSupport.findMethod(
            atmsClass,
            "moveRootTaskToDisplay",
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
        ) ?: return

        hooks.intercept(
            id = "system.virtual-display-move-task",
            executable = moveMethod,
            description = "ActivityTaskManagerService.moveRootTaskToDisplay",
        ) { chain ->
            val targetDisplayId = chain.args.getOrNull(1) as? Int ?: Display.INVALID_DISPLAY
            val allowedTarget = targetDisplayId == Display.DEFAULT_DISPLAY || targetDisplayId in activeEtaDisplayIds
            if (activeEtaDisplayIds.isEmpty() ||
                !allowedTarget ||
                !Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED) ||
                !isEtaCaller(chain.thisObject)
            ) {
                return@intercept chain.proceed()
            }
            val token = Binder.clearCallingIdentity()
            try {
                chain.proceed()
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }

    private fun isEtaCaller(target: Any?): Boolean {
        val context = SystemServerContextResolver.resolve(target) ?: return false
        val callingUid = Binder.getCallingUid()
        return runCatching {
            context.packageManager.getPackagesForUid(callingUid)
                ?.any { it == ModuleConfig.ETA_PACKAGE } == true
        }.getOrDefault(false)
    }
}
