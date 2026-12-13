package io.github.mangi.eta.agent.virtualdisplay

import android.app.TaskInfo
import android.os.IBinder
import android.view.Display
import java.lang.reflect.InvocationTargetException
import org.json.JSONObject

/**
 * 虚拟屏到物理主屏的 RootTask 选取与迁移核心。
 *
 * 由进程内（LSPosed Hook 放行）与 Root 特权桥（[VirtualDisplayCommandMain]）共用，
 * 避免两处维护不同的任务匹配规则，并确保只迁移目标虚拟屏上真正存活的 RootTask。
 */
internal object VirtualDisplayTaskMover {

    internal data class TaskCandidate(
        val taskId: Int,
        val displayId: Int,
        val packageName: String,
        val visible: Boolean = true,
        val hasRunningActivity: Boolean = true,
    )

    internal data class MoveResult(
        val ok: Boolean,
        val code: String,
        val taskId: Int = -1,
        val source: String = "",
        val errorType: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("ok", ok)
            .put("code", code)
            .apply {
                if (taskId > 0) put("task_id", taskId)
                if (ok) put("target_display_id", Display.DEFAULT_DISPLAY)
                if (source.isNotBlank()) put("source", source)
                if (errorType.isNotBlank()) put("error_type", errorType)
            }
    }

    /**
     * 按优先级从 [candidates]（顶层优先）中选出需要移交到物理主屏的任务：
     * 严格限定在 [virtualDisplayId] 上且存在活动 Activity，绝不误选已在主屏的同名旧任务。
     */
    internal fun selectTaskForMainHandoff(
        candidates: List<TaskCandidate>,
        virtualDisplayId: Int,
        expectedPackage: String,
    ): TaskCandidate? {
        if (!CanvasRoutingPolicy.isVirtualDisplay(virtualDisplayId)) return null
        val normalizedPkg = expectedPackage.trim()
        val onVirtualDisplay = candidates.filter {
            it.taskId > 0 && it.displayId == virtualDisplayId && it.hasRunningActivity
        }
        if (onVirtualDisplay.isEmpty()) return null
        if (normalizedPkg.isNotEmpty()) {
            onVirtualDisplay.firstOrNull { it.visible && it.packageName == normalizedPkg }?.let { return it }
        }
        onVirtualDisplay.firstOrNull { it.visible }?.let { return it }
        if (normalizedPkg.isNotEmpty()) {
            onVirtualDisplay.firstOrNull { it.packageName == normalizedPkg }?.let { return it }
        }
        return onVirtualDisplay.first()
    }

    internal fun resolveActivityTaskManager(): Any? {
        val directProxy = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, "activity_task") as? IBinder ?: return@runCatching null
            val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
            stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()
        if (directProxy != null) return directProxy

        return runCatching {
            Class.forName("android.app.ActivityTaskManager")
                .getMethod("getService")
                .invoke(null)
        }.getOrNull()
    }

    internal fun moveVirtualTaskToMainDisplay(
        atmService: Any?,
        virtualDisplayId: Int,
        expectedPackage: String,
        focusAfterMove: Boolean = false,
    ): MoveResult {
        if (!CanvasRoutingPolicy.isVirtualDisplay(virtualDisplayId)) {
            return MoveResult(ok = false, code = "INVALID_DISPLAY_ID")
        }
        if (atmService == null) {
            return MoveResult(ok = false, code = "ATM_UNAVAILABLE")
        }

        val (candidates, source, queryErrorType) = queryCandidates(atmService, virtualDisplayId)
        val selected = selectTaskForMainHandoff(candidates, virtualDisplayId, expectedPackage)
            ?: return MoveResult(
                ok = false,
                code = if (queryErrorType.isNotBlank() && candidates.isEmpty()) "TASK_QUERY_FAILED" else "TASK_NOT_FOUND",
                source = source,
                errorType = queryErrorType,
            )

        val moveMethod = atmService.javaClass.methods.firstOrNull {
            it.name == "moveRootTaskToDisplay" &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        } ?: return MoveResult(ok = false, code = "MOVE_METHOD_NOT_FOUND", taskId = selected.taskId, source = source)

        try {
            moveMethod.invoke(atmService, selected.taskId, Display.DEFAULT_DISPLAY)
        } catch (exception: Exception) {
            val cause = unwrapCause(exception)
            return MoveResult(
                ok = false,
                code = "MOVE_EXCEPTION",
                taskId = selected.taskId,
                source = source,
                errorType = cause.javaClass.simpleName,
            )
        }

        if (focusAfterMove) {
            try {
                atmService.javaClass.methods.firstOrNull {
                    it.name == "setFocusedRootTask" &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType
                }?.invoke(atmService, selected.taskId)
            } catch (_: Exception) {
                // moveRootTaskToDisplay 已同步完成重挂与焦点恢复，setFocusedRootTask 仅作最佳努力加固。
            }
        }
        return MoveResult(
            ok = true,
            code = "OK",
            taskId = selected.taskId,
            source = source,
        )
    }

    internal fun parseBridgeResult(stdout: String): MoveResult? {
        val line = stdout.lineSequence()
            .map(String::trim)
            .lastOrNull { it.startsWith(VirtualDisplayCommandMain.RESULT_PREFIX) }
            ?: return null
        val rawJson = line.removePrefix(VirtualDisplayCommandMain.RESULT_PREFIX).trim()
        val parsed = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        return MoveResult(
            ok = parsed.optBoolean("ok", false),
            code = parsed.optString("code").ifBlank { if (parsed.optBoolean("ok", false)) "OK" else "UNKNOWN" },
            taskId = parsed.optInt("task_id", -1),
            source = parsed.optString("source"),
            errorType = parsed.optString("error_type").ifBlank { parsed.optString("type") },
        )
    }

    private data class QueryOutcome(
        val candidates: List<TaskCandidate>,
        val source: String,
        val errorType: String = "",
    )

    private fun queryCandidates(atmService: Any, virtualDisplayId: Int): QueryOutcome {
        val methods = atmService.javaClass.methods
        var lastErrorType = ""

        // 优先使用 getAllRootTaskInfosOnDisplay：直接按目标虚拟屏返回真实 RootTask 列表（按 Z 序从顶到底）
        val rootTasksMethod = methods.firstOrNull {
            it.name == "getAllRootTaskInfosOnDisplay" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }
        if (rootTasksMethod != null) {
            try {
                val rawList = rootTasksMethod.invoke(atmService, virtualDisplayId) as? List<*>
                if (rawList != null) {
                    val candidates = rawList.mapNotNull { item ->
                        extractCandidate(item, fallbackDisplayId = virtualDisplayId, resolveParentRootTask = false)
                    }
                    if (candidates.isNotEmpty()) {
                        return QueryOutcome(candidates, source = "root_tasks")
                    }
                }
            } catch (exception: Exception) {
                lastErrorType = unwrapCause(exception).javaClass.simpleName
            }
        }

        // 回退使用 getTasks：优先走带 displayId 过滤的 4 参数重载
        val getTasksMethod = methods.firstOrNull {
            it.name == "getTasks" && it.parameterCount == 4
        } ?: methods.firstOrNull {
            it.name == "getTasks" && it.parameterCount == 3
        } ?: methods.firstOrNull {
            it.name == "getTasks" && it.parameterCount == 1
        }
        if (getTasksMethod != null) {
            try {
                val rawList = when (getTasksMethod.parameterCount) {
                    4 -> getTasksMethod.invoke(atmService, 50, false, false, virtualDisplayId)
                    3 -> getTasksMethod.invoke(atmService, 50, false, false)
                    1 -> getTasksMethod.invoke(atmService, 50)
                    else -> null
                } as? List<*>
                if (rawList != null) {
                    val candidates = rawList.mapNotNull { item ->
                        extractCandidate(item, fallbackDisplayId = Display.INVALID_DISPLAY, resolveParentRootTask = true)
                    }
                    return QueryOutcome(candidates, source = "running_tasks", errorType = lastErrorType)
                }
            } catch (exception: Exception) {
                lastErrorType = unwrapCause(exception).javaClass.simpleName
            }
        }

        return QueryOutcome(emptyList(), source = "", errorType = lastErrorType)
    }

    private fun extractCandidate(
        raw: Any?,
        fallbackDisplayId: Int,
        resolveParentRootTask: Boolean,
    ): TaskCandidate? {
        if (raw == null) return null
        val leafTaskId = (raw as? TaskInfo)?.taskId ?: readIntField(raw, "taskId") ?: return null
        val parentTaskId = if (resolveParentRootTask) readIntField(raw, "parentTaskId") ?: -1 else -1
        val effectiveTaskId = if (parentTaskId > 0) parentTaskId else leafTaskId
        val displayId = readIntField(raw, "displayId") ?: fallbackDisplayId
        val packageName = extractPackageName(raw)
        val visible = readBooleanField(raw, "visible")
            ?: readBooleanField(raw, "isVisible")
            ?: readBooleanField(raw, "isVisibleRequested")
            ?: true
        val isRunning = readBooleanField(raw, "isRunning")
        val hasActivityComponent = if (raw is TaskInfo) {
            raw.topActivity != null || raw.baseActivity != null ||
                raw.baseIntent.component != null || !raw.baseIntent.`package`.isNullOrBlank()
        } else {
            packageName.isNotEmpty()
        }
        val hasRunningActivity = when (isRunning) {
            true -> hasActivityComponent
            false -> false
            null -> hasActivityComponent
        }
        return TaskCandidate(
            taskId = effectiveTaskId,
            displayId = displayId,
            packageName = packageName,
            visible = visible,
            hasRunningActivity = hasRunningActivity,
        )
    }

    private fun extractPackageName(raw: Any): String {
        if (raw is TaskInfo) {
            return raw.topActivity?.packageName
                ?: raw.baseActivity?.packageName
                ?: raw.baseIntent.component?.packageName
                ?: raw.baseIntent.`package`
                ?: ""
        }
        return readStringField(raw, "packageName")
            ?: readComponentPackage(raw, "topActivity")
            ?: readComponentPackage(raw, "baseActivity")
            ?: ""
    }

    private fun readComponentPackage(target: Any, fieldName: String): String? {
        val component = readFieldValue(target, fieldName) ?: return null
        return runCatching { component.javaClass.getMethod("getPackageName").invoke(component) as? String }.getOrNull()
    }

    private fun readIntField(target: Any, fieldName: String): Int? =
        readFieldValue(target, fieldName) as? Int

    private fun readBooleanField(target: Any, fieldName: String): Boolean? =
        readFieldValue(target, fieldName) as? Boolean

    private fun readStringField(target: Any, fieldName: String): String? =
        readFieldValue(target, fieldName) as? String

    private fun readFieldValue(target: Any, fieldName: String): Any? {
        var clazz: Class<*>? = target.javaClass
        while (clazz != null && clazz != Any::class.java) {
            val field = runCatching { clazz.getDeclaredField(fieldName) }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(target)
                }.getOrNull()
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun unwrapCause(exception: Exception): Throwable =
        (exception as? InvocationTargetException)?.cause ?: exception
}
