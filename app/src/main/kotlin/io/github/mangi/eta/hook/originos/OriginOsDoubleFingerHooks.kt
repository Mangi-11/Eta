package io.github.mangi.eta.hook.originos

import android.content.Context
import io.github.libxposed.api.XposedModule
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.ModuleLogger
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.hook.support.HookSupport

internal object OriginOsDoubleFingerHooks {
    private enum class Signature(
        val starter: String,
        val event: String,
        val state: String,
        val owner: String,
    ) {
        OS6("uj0", "c", "b", "m"),
        OS5("e30", "b", "a", "l"),
        OS7("mm0", "c", "b", "m"),
    }

    private const val ACTIVE_DOUBLE_FINGER_EVENT = 8
    private const val HOOK_ID = "originos.double-finger-long-press"
    private const val DESCRIPTION = "StarterCircleSearchDoubleFinger dispatch"

    fun install(
        module: XposedModule,
        logger: ModuleLogger,
        loader: ClassLoader,
    ): HookInstallation =
        HookRegistrar(module, logger, "OriginOsDoubleFinger").install {
            val (signature, starter) = Signature.entries.firstNotNullOfOrNull { signature ->
                val name = "com.vivo.accessibilityenhance.dc.${signature.starter}"
                val candidate = HookSupport.findClassOrNull(loader, "$name\$a") ?: return@firstNotNullOfOrNull null
                val owner = HookSupport.findField(candidate, signature.owner)
                if (owner?.type?.name == name && Runnable::class.java.isAssignableFrom(candidate)) {
                    signature to owner
                } else {
                    null
                }
            } ?: run {
                missing(HOOK_ID, DESCRIPTION, "OriginOS: 未找到双指长按分发入口")
                return@install
            }
            val dispatcher = starter.declaringClass
            val runDispatch = HookSupport.findMethod(dispatcher, "run")
            val eventType = HookSupport.findField(dispatcher, signature.event)
            val gestureState = HookSupport.findField(dispatcher, signature.state)
            val isGestureActive = gestureState?.let { HookSupport.findMethod(it.type, "a") }
            val context = HookSupport.findField(starter.type, "c")
            if (runDispatch == null || runDispatch.returnType != Void.TYPE ||
                eventType == null || eventType.type != Int::class.javaPrimitiveType ||
                gestureState == null || isGestureActive == null || isGestureActive.returnType != Boolean::class.javaPrimitiveType ||
                context == null || context.type != Context::class.java
            ) {
                missing(HOOK_ID, DESCRIPTION, "OriginOS: 双指长按分发签名不匹配")
                return@install
            }

            val searchGesture = OriginOsContextualSearch.Gesture.DOUBLE_FINGER
            // 系统在排程前已完成前台窗口和场景校验。引导和取消事件继续走原分发。
            intercept(HOOK_ID, runDispatch, DESCRIPTION) { chain ->
                if (!Prefs.isEnabled(searchGesture.preferenceKey)) return@intercept chain.proceed()
                val dispatch = chain.getThisObject()
                if (eventType.getInt(dispatch) != ACTIVE_DOUBLE_FINGER_EVENT ||
                    isGestureActive.invoke(gestureState.get(dispatch)) != true
                ) {
                    return@intercept chain.proceed()
                }

                val dispatchContext = context.get(starter.get(dispatch)) as Context
                if (OriginOsContextualSearch.tryStart(dispatchContext, searchGesture, this.logger)) null else chain.proceed()
            }
        }
}
