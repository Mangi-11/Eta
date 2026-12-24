package io.github.mangi.eta.agent.context

import android.content.Context
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import java.io.File
import org.json.JSONObject

/**
 * 通过 Root 启动 [DmpSqliteQueryMain] 读取 DMP 明文索引库只读快照，
 * 不依赖 `content query` 调用方白名单或设备预装的 `sqlite3` 二进制。
 */
internal class RootSqliteDmpQueryTransport internal constructor(
    private val userId: Int,
    private val apkPath: String,
    private val cleanupStaleSnapshots: () -> Unit = {},
    private val execute: (
        command: String,
        timeoutMillis: Long,
        maxOutputBytes: Int,
        input: ByteArray,
    ) -> BoundedRootCommandExecutor.Result,
) : DmpQueryTransport {
    constructor(context: Context, root: BoundedRootCommandExecutor, userId: Int) : this(
        userId = userId,
        apkPath = context.applicationInfo.sourceDir,
        cleanupStaleSnapshots = { cleanupStaleSnapshotDirs(context.cacheDir) },
        execute = { command, timeoutMillis, maxOutputBytes, input ->
            root.execute(command, timeoutMillis, maxOutputBytes, input)
        },
    )

    @Volatile
    private var cleanedStaleSnapshots = false

    override fun query(query: DmpQuery): DmpQueryResult {
        if (!DmpSqliteProtocol.validQuery(userId, query)) {
            return DmpQueryResult.Failure("DMP_INVALID_QUERY")
        }
        if (!cleanedStaleSnapshots) {
            cleanedStaleSnapshots = true
            try {
                cleanupStaleSnapshots()
            } catch (_: Exception) {
            }
        }
        val payload = DmpSqliteProtocol.encodeRequest(userId, query)
            .toString()
            .toByteArray(Charsets.UTF_8)
        if (payload.size > DmpSqliteProtocol.MAX_INPUT_BYTES) {
            return DmpQueryResult.Failure("DMP_INVALID_QUERY")
        }
        val result = execute(
            DmpSqliteProtocol.buildAppProcessCommand(apkPath),
            QUERY_TIMEOUT_MS,
            MAX_COMMAND_OUTPUT_BYTES,
            payload,
        )
        if (result.errorCode.isNotEmpty()) {
            return DmpQueryResult.Failure(
                if (result.errorCode in ROOT_ERRORS) result.errorCode else "DMP_PROVIDER_ERROR",
            )
        }
        if (result.timedOut) return DmpQueryResult.Failure("DMP_QUERY_TIMEOUT")
        if (result.truncated) return DmpQueryResult.Failure("DMP_OUTPUT_LIMIT")
        if (!result.ok) return DmpQueryResult.Failure("DMP_PROVIDER_ERROR")
        val responseLine = DmpSqliteProtocol.extractResponseLine(result.stdout)
            ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
        val json = runCatching { JSONObject(responseLine) }.getOrNull()
            ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
        return DmpSqliteProtocol.decodeResult(json)
    }

    private companion object {
        const val QUERY_TIMEOUT_MS = 20_000L
        const val MAX_COMMAND_OUTPUT_BYTES = DmpSqliteProtocol.MAX_OUTPUT_BYTES + 4096
        val ROOT_ERRORS = setOf("ROOT_REQUIRED", "ROOT_UNAVAILABLE", "ROOT_EXECUTOR_CLOSED")

        fun cleanupStaleSnapshotDirs(cacheDir: File) {
            cacheDir.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith(DmpSqliteProtocol.SNAPSHOT_PREFIX) }
                ?.forEach { dir ->
                    dir.listFiles()?.forEach(File::delete)
                    dir.delete()
                }
        }
    }
}

/**
 * 优先走 DMP ContentProvider 通道（保留老系统上的重复日程展开与隐藏/加密应用保护）；
 * 仅在收到 `DMP_NO_CURSOR`（新版 ColorOS DMP 拒绝 `pkg:root` 返回 null cursor）时切换到只读 SQLite 快照。
 */
internal class FallbackDmpQueryTransport(
    private val primary: DmpQueryTransport,
    private val fallback: DmpQueryTransport,
) : DmpQueryTransport {
    @Volatile
    private var preferFallback = false

    override fun query(query: DmpQuery): DmpQueryResult {
        if (preferFallback) return fallback.query(query)
        val result = primary.query(query)
        if (result is DmpQueryResult.Failure && result.code == FALLBACK_TRIGGER_CODE) {
            preferFallback = true
            return fallback.query(query)
        }
        return result
    }

    private companion object {
        const val FALLBACK_TRIGGER_CODE = "DMP_NO_CURSOR"
    }
}
