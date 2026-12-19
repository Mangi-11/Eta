package io.github.mangi.eta.hook.originos

import android.content.Context
import io.github.libxposed.api.XposedModule
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.ModuleLogger
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.hook.support.HookSupport
import java.lang.reflect.Modifier

internal object OriginOsGestureHooks {
    private const val GROUP = "OriginOsGesture"
    private const val HOOK_ID = "originos.nav-handle-long-press"

    private enum class Signature(
        val dispatch: String,
        val context: String,
        val instance: String,
        val guide: String,
    ) {
        OS5("bindCopilotService", "mContext", "sInstance", "isShowForceNotice"),
        OS6("m", "a", "r", "y"),
        OS7("m", "a", "s", "z"),
    }

    fun install(module: XposedModule, logger: ModuleLogger, loader: ClassLoader): HookInstallation {
        val hooks = HookRegistrar(module, logger, GROUP)
        return hooks.install {
            val eventProcess = HookSupport.findClassOrNull(loader, "com.vivo.upslide.navigation.sideslide.CopilotEventProcess")
            val (signature, currentEventProcess) = Signature.entries.firstNotNullOfOrNull { signature ->
                val field = eventProcess?.let { HookSupport.findField(it, signature.instance) }
                field?.takeIf { it.type == eventProcess && Modifier.isStatic(it.modifiers) }?.let { signature to it }
            } ?: run {
                missing(HOOK_ID, "CopilotEventProcess", "OriginOS: 手势条长按单例字段不匹配")
                return@install
            }
            val packageName = if (signature == Signature.OS5) "utils" else "navigation"
            val dispatcher = HookSupport.findClassOrNull(loader, "com.vivo.upslide.$packageName.CopilotTriggerAnimStatusManager")
            val dispatch = dispatcher?.let { HookSupport.findMethod(it, signature.dispatch) }
            val contextField = dispatcher?.let { HookSupport.findField(it, signature.context) }
            val shouldShowGuide = HookSupport.findMethod(currentEventProcess.type, signature.guide)
            val description = "CopilotTriggerAnimStatusManager.${signature.dispatch}"
            if (dispatch == null || dispatch.returnType != Void.TYPE ||
                contextField == null || contextField.type != Context::class.java ||
                shouldShowGuide == null || shouldShowGuide.returnType != Boolean::class.javaPrimitiveType
            ) {
                missing(HOOK_ID, description, "OriginOS: 手势条长按分发签名不匹配")
                return@install
            }

            // UpSlide 的系统引导和长按搜索共用同一入口，不能拦截引导流程。
            intercept(HOOK_ID, dispatch, description) { chain ->
                if (!Prefs.isEnabled(Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH)) return@intercept chain.proceed()
                val events = currentEventProcess.get(null) ?: return@intercept chain.proceed()
                if (shouldShowGuide.invoke(events) == true) return@intercept chain.proceed()

                val context = contextField.get(chain.getThisObject()) as Context
                if (OriginOsContextualSearch.tryStart(context, OriginOsContextualSearch.Gesture.NAVIGATION_HANDLE, hooks.logger)) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }
    }
}
