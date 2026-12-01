package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import android.content.Context
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal enum class AgentStateFile(val fileName: String) {
    SOUL("SOUL.md"), USER("USER.md"), MEMORY("MEMORY.md"), HEARTBEAT("HEARTBEAT.md");

    companion object {
        fun fromName(name: String): AgentStateFile? = entries.firstOrNull { it.fileName.equals(name, true) }
    }
}

internal data class AgentStateSnapshot(val content: String, val revision: String, val byteSize: Int)

internal sealed interface AgentStateWriteResult {
    data class Success(val snapshot: AgentStateSnapshot) : AgentStateWriteResult
    data class Conflict(val snapshot: AgentStateSnapshot) : AgentStateWriteResult
}

internal data class AssistantSoul(val name: String, val style: String, val lang: String, val body: String)
internal data class AssistantStatePrompt(
    val soul: String? = null, val user: String? = null, val heartbeat: String? = null,
    val memory: String? = null, val independentPersona: Boolean = false,
)

/** 四件套共用版本校验，记忆文件继续由原有存储负责。 */
internal class AgentStateFilesStore(
    root: File,
    private val memorySnapshot: () -> AgentMemorySnapshot,
    private val memoryWrite: (String, String) -> AgentMemoryWriteResult,
) {
    constructor(root: File, memory: AgentMemoryStore = AgentMemoryStore(root)) :
        this(root, { memory.snapshot(readOnly = true) }, memory::replaceAllIfRevision)

    private val directory = root.toPath().resolve("assistant")
    private val lock = Any()

    fun read(file: AgentStateFile): AgentStateSnapshot = synchronized(lock) {
        if (file == AgentStateFile.MEMORY) memorySnapshot().asState() else readLocal(file)
    }

    fun write(file: AgentStateFile, revision: String, content: String): AgentStateWriteResult = synchronized(lock) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "文件不能超过 1 MiB" }
        if (file == AgentStateFile.MEMORY) {
            return@synchronized when (val result = memoryWrite(content, revision)) {
                is AgentMemoryWriteResult.Success -> AgentStateWriteResult.Success(result.snapshot.asState())
                is AgentMemoryWriteResult.Conflict -> AgentStateWriteResult.Conflict(result.snapshot.asState())
            }
        }
        val current = readLocal(file)
        if (revision != current.revision) return@synchronized AgentStateWriteResult.Conflict(current)
        if (file == AgentStateFile.SOUL) {
            require(content.length <= MAX_SOUL_CHARS) { "SOUL.md 内容过长" }
            require(!injection.containsMatchIn(content)) { "SOUL.md 含覆盖系统指令的内容" }
        }
        val path = directory.resolve(file.fileName)
        val backup = path.resolveSibling("${file.fileName}.bak")
        atomicWrite(backup, current.content.toByteArray(Charsets.UTF_8))
        atomicWrite(path, bytes)
        AgentStateWriteResult.Success(snapshot(bytes))
    }

    fun reset(file: AgentStateFile, revision: String): AgentStateWriteResult = write(file, revision, default(file))

    fun prompt(includeHeartbeat: Boolean): AssistantStatePrompt = AssistantStatePrompt(
        soul = soulFragment(read(AgentStateFile.SOUL).content) ?: "".takeIf { includeHeartbeat },
        user = read(AgentStateFile.USER).content.trim().take(4000).takeIf { includeHeartbeat || it.isNotBlank() },
        heartbeat = if (includeHeartbeat) read(AgentStateFile.HEARTBEAT).content.trim().take(6000) else null,
        memory = if (includeHeartbeat) read(AgentStateFile.MEMORY).content.trim().take(4000) else null,
        independentPersona = includeHeartbeat,
    )

    private fun readLocal(file: AgentStateFile): AgentStateSnapshot {
        val path = directory.resolve(file.fileName)
        val backup = path.resolveSibling("${file.fileName}.bak")
        if (!Files.exists(path, NOFOLLOW_LINKS)) {
            val bytes = if (Files.exists(backup, NOFOLLOW_LINKS)) readBytes(backup) else default(file).toByteArray()
            atomicWrite(path, bytes)
            return snapshot(bytes)
        }
        return try {
            snapshot(readBytes(path))
        } catch (failure: IOException) {
            if (!Files.exists(backup, NOFOLLOW_LINKS)) throw failure
            val bytes = readBytes(backup)
            atomicWrite(path, bytes)
            snapshot(bytes)
        }
    }

    private fun readBytes(path: Path): ByteArray {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("状态文件路径无效")
        return Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val bytes = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > MAX_BYTES) throw IOException("状态文件超过 1 MiB")
            bytes.copyOf(size)
        }
    }

    private fun atomicWrite(path: Path, bytes: ByteArray) {
        Files.createDirectories(directory)
        val pending = path.resolveSibling("${path.fileName}.new")
        Files.deleteIfExists(pending)
        Files.write(pending, bytes, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
        try {
            try {
                Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(pending, path, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(pending)
        }
    }

    private fun AgentMemorySnapshot.asState() = AgentStateSnapshot(content, revision, byteSize)

    companion object {
        const val MAX_BYTES = 1024 * 1024
        const val MAX_SOUL_CHARS = 8000
        private val injection = Regex(
            """ignore\s+(?:all\s+)?(?:previous|prior|above|system)\s+(?:instructions?|rules?|prompts?)|override\s+(?:the\s+)?system|(?:reveal|print)\s+(?:the\s+)?system\s+prompt|\[/?INST]|<\|(?:im_start|im_end|system|assistant|user)\|>|忽略.{0,12}(?:指令|规则|提示)|忽略.{0,12}(?:指令|規則|提示)""",
            RegexOption.IGNORE_CASE,
        )

        fun parseSoul(source: String): AssistantSoul {
            val lines = source.trimStart().lines()
            val last = if (lines.firstOrNull()?.trim() == "---") lines.indexOfFirstAfterHeader() else -1
            val values = if (last > 0) lines.subList(1, last).mapNotNull { line ->
                val separator = line.indexOf(':')
                if (separator <= 0) null else line.take(separator).trim().lowercase(Locale.ROOT) to
                    line.substring(separator + 1).trim().removeSurrounding("\"").removeSurrounding("'").take(160)
            }.toMap() else emptyMap()
            return AssistantSoul(values["name"].orEmpty(), values["style"].orEmpty(),
                values["lang"].orEmpty(), if (last > 0) lines.drop(last + 1).joinToString("\n").trim() else source.trim())
        }

        private fun List<String>.indexOfFirstAfterHeader(): Int =
            indices.drop(1).firstOrNull { this[it].trim() == "---" } ?: -1

        private fun soulFragment(content: String): String? {
            if (content.isBlank()) return null
            val scrubbed = injection.replace(content.take(MAX_SOUL_CHARS).lineSequence()
                .filterNot(injection::containsMatchIn).joinToString("\n"), "")
            val soul = parseSoul(scrubbed)
            return listOfNotNull(
                soul.name.takeIf(String::isNotBlank)?.let { "称呼：$it" },
                soul.style.takeIf(String::isNotBlank)?.let { "表达风格：$it" },
                soul.lang.takeIf(String::isNotBlank)?.let { "语言：$it" },
                soul.body.takeIf(String::isNotBlank),
            ).joinToString("\n").ifBlank { null }
        }

        private fun snapshot(bytes: ByteArray) = AgentStateSnapshot(
            bytes.toString(Charsets.UTF_8),
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
            bytes.size,
        )

        private fun default(file: AgentStateFile) = when (file) {
            AgentStateFile.SOUL -> """
                ---
                name: Eta
                style: 温和、直接、务实
                lang: auto
                ---

                尊重用户的选择，说明已经确认的事实和仍待确认的事项。
            """.trimIndent() + "\n"
            AgentStateFile.HEARTBEAT -> """
                # HEARTBEAT · 助理唤醒规则

                ## 何时醒来
                心跳默认每 30 分钟主动巡检，可在助理设置调整周期或立即执行。目标检查、每日简报和例程也按各自的设定运行。遵守本地安静时段及忙碌时跳过规则。

                ## 醒来检查什么
                - 长期目标是否有可核实的新进展、阻碍或截止日期。
                - 已启用的例程是否发现异常或发生变化。
                - 每日简报只收录值得关注的新事项。
                - 查看相关的关键通知与即将到来的日程，避免重复提醒。

                ## 什么值得打扰
                有实质变化、明显的时间压力，或需要用户决策时才报告。已汇报的事项只在有新证据时再次提醒。没有新变化时正文只输出 HEARTBEAT_OK 或 [quiet]，保持静默。
            """.trimIndent() + "\n"
            AgentStateFile.USER, AgentStateFile.MEMORY -> ""
        }
    }
}

internal object AgentStateFilesRepository {
    private lateinit var store: AgentStateFilesStore
    private val changes = MutableSharedFlow<AgentStateFile>(extraBufferCapacity = 16)
    val updates = changes.asSharedFlow()

    @Synchronized
    fun init(context: Context) {
        if (!::store.isInitialized) {
            AgentMemoryRepository.init(context)
            store = AgentStateFilesStore(context.applicationContext.filesDir,
                { AgentMemoryRepository.snapshot(readOnly = true) }, AgentMemoryRepository::replaceAllIfRevision)
        }
    }

    fun read(file: AgentStateFile) = store.read(file)
    fun write(file: AgentStateFile, revision: String, content: String) =
        store.write(file, revision, content).also { if (it is AgentStateWriteResult.Success) changes.tryEmit(file) }
    fun prompt(includeHeartbeat: Boolean) = store.prompt(includeHeartbeat)
    fun reset(file: AgentStateFile, revision: String) =
        store.reset(file, revision).also { if (it is AgentStateWriteResult.Success) changes.tryEmit(file) }

    /** 单独生成实时快照，保留用户编辑的唤醒规则。 */
    suspend fun renderLiveScheduleOverview(
        context: Context, health: AssistantScheduleHealth = AssistantScheduleRepository.snapshot(context),
    ): String {
        val settings = RuntimeConfigRepository.proactiveSettings()
        val goals = ProactiveGoalRepository.active(context)
        val routines = ScheduledTaskRepository.allTasks(context).filter { it.enabled }
        fun display(at: Long?) = at?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toString() }
            ?: context.getString(R.string.assistant_schedule_not_scheduled)
        fun state(enabled: Boolean) = context.getString(if (enabled) R.string.assistant_schedule_available else R.string.assistant_routine_disabled)
        fun clock(hour: Int, minute: Int) = "%02d:%02d".format(Locale.ROOT, hour, minute)
        return buildString {
            appendLine("# ${context.getString(R.string.assistant_schedule_overview)}")
            appendLine("## ${context.getString(R.string.assistant_heartbeat_title)}")
            if (settings.periodicHeartbeatEnabled) {
                val heartbeatStatus = health.lastHeartbeatStatus?.let { status ->
                    context.getString(when (status) {
                        ProactiveRunStatus.RUNNING -> R.string.assistant_run_running
                        ProactiveRunStatus.DELIVERED -> R.string.assistant_run_delivered
                        ProactiveRunStatus.QUIET -> R.string.assistant_run_quiet
                        ProactiveRunStatus.FAILED -> R.string.assistant_run_failed
                        ProactiveRunStatus.CANCELLED -> R.string.assistant_run_cancelled
                        ProactiveRunStatus.TIMEOUT -> R.string.assistant_run_timeout
                    })
                } ?: context.getString(R.string.assistant_schedule_not_scheduled)
                appendLine(context.getString(R.string.assistant_heartbeat_interval_summary,
                    state(true), settings.effectiveHeartbeatIntervalMinutes))
                appendLine(context.getString(R.string.assistant_heartbeat_next, display(health.nextHeartbeatAt)))
                appendLine(context.getString(R.string.assistant_heartbeat_last, display(health.lastHeartbeatAt), heartbeatStatus))
            } else {
                appendLine(state(false))
            }
            appendLine(if (settings.quietHoursEnabled) context.getString(R.string.assistant_quiet_summary,
                clock(settings.quietStartHour, settings.quietStartMinute), clock(settings.quietEndHour, settings.quietEndMinute))
            else "${context.getString(R.string.assistant_quiet_hours)} · ${state(false)}")
            appendLine(context.getString(R.string.assistant_schedule_health, state(health.exactAlarmsAllowed),
                state(health.notificationsAllowed), state(health.notificationListenerGranted),
                state(health.notificationListenerConnected), state(health.ignoringBatteryOptimizations)))
            appendLine(context.getString(R.string.assistant_schedule_next_checks,
                display(health.nextFeedAt), display(health.nextGoalCheckAt)))
            if (!settings.enabled) appendLine(context.getString(R.string.assistant_disabled))
            appendLine("## ${context.getString(R.string.assistant_schedule_goals, goals.size)}")
            goals.take(20).forEach { appendLine("- ${it.title.replace('\n', ' ').take(120)} · ${it.progress}% · ${display(it.nextCheckAt)}") }
            appendLine("## ${context.getString(R.string.assistant_feed_title)}")
            appendLine(if (settings.feedEnabled) context.getString(R.string.assistant_schedule_local_time,
                "%02d:%02d".format(Locale.ROOT, settings.feedHour, settings.feedMinute))
            else context.getString(R.string.assistant_routine_disabled))
            appendLine("## ${context.getString(R.string.assistant_schedule_routines, routines.size)}")
            routines.take(20).forEach {
                val delivery = if (it.sessionMode == ScheduledTaskSessionMode.PERSONAL_ASSISTANT) {
                    " · ${context.getString(R.string.route_personal_assistant)}"
                } else ""
                appendLine("- ${it.name.replace('\n', ' ').take(120)} · ${display(it.nextRunAt)}$delivery")
            }
        }
    }
}
