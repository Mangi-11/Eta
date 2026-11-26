package io.github.mangi.eta.agent.prompt

import android.content.Context
import io.github.mangi.eta.agent.model.EditableSystemMessage
import io.github.mangi.eta.agent.model.SYSTEM_PROMPT_SEPARATOR
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import io.github.mangi.eta.config.Prefs
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 请求快照：把每一轮真正发给模型的请求留一份本地副本。
 *
 * 记录内容：每条 system 消息全文、每个工具的名称与描述全文、其余消息只记 role 与长度、
 * 以及 provider/model/purpose 与三项字数统计。不记 API key、鉴权头与图片字节。
 *
 * 用途：确认提示词与工具描述真的生效、切换预设前后对比、排查"模型像用了旧提示词"、
 * 量化 system 与 tools 各占多少上下文。
 */
internal object AgentRequestSnapshot {
    private const val DIR = "prompt-snapshots"
    private const val DEFAULT_RETAIN = 0

    /** 上限：0 表示不记录快照；最高 30 份。 */
    const val MAX_RETAIN = 30
    private const val KEY_RETAIN = "agent_snapshot_retain"
    private const val MAX_BYTES = 8L * 1024 * 1024

    @Volatile
    private var appContext: Context? = null

    private val diskLock = Any()
    private val generation = AtomicLong()
    private val sequence = AtomicLong()
    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { runnable -> Thread(runnable, "eta-request-snapshot").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )

    fun init(context: Context) {
        appContext = context.applicationContext
        runCatching { prune() }
    }

    fun directory(): File? {
        val context = appContext ?: return null
        return File(context.filesDir, DIR)
    }

    /** Capture one local, sanitized snapshot of each logical provider request. */
    fun capture(request: ProviderRequest, now: Long = System.currentTimeMillis()) {
        val context = appContext ?: return
        val currentGeneration = generation.get()
        if (retainLimit() == 0 || !request.snapshotCaptured.compareAndSet(false, true)) return
        runCatching {
            val snapshot = encode(request, now)
            val id = sequence.incrementAndGet().toString().padStart(12, '0')
            executor.execute {
                runCatching {
                    synchronized(diskLock) {
                        if (generation.get() == currentGeneration && retainLimit() > 0) {
                            write(File(context.filesDir, DIR), "snapshot-$now-$id.json", snapshot)
                        }
                    }
                }
            }
        }
    }

    /** 最新在前。 */
    fun list(): List<File> {
        val dir = directory() ?: return emptyList()
        return dir.listFiles { file -> file.isFile && file.name.startsWith("snapshot-") && file.extension == "json" }
            ?.sortedByDescending { it.name }
            .orEmpty()
    }

    fun read(file: File): JSONObject? =
        runCatching { file.takeIf { it.length() in 1..MAX_BYTES }?.let { JSONObject(it.readText()) } }.getOrNull()

    /** Retention is zero until the user enables snapshots. */
    fun retainLimit(): Int {
        val raw = runCatching {
            Prefs.localAgentPreferences()?.getString(KEY_RETAIN, null)
        }.getOrNull()
        return raw?.toIntOrNull()?.coerceIn(0, MAX_RETAIN) ?: DEFAULT_RETAIN
    }

    fun setRetainLimit(limit: Int) = synchronized(diskLock) {
        val value = limit.coerceIn(0, MAX_RETAIN)
        val saved = runCatching {
            Prefs.localAgentPreferences()?.edit()?.putString(KEY_RETAIN, value.toString())?.commit()
        }.getOrNull() == true
        if (saved) {
            if (value == 0) {
                generation.incrementAndGet()
                setBase(null)
            }
            prune()
        }
    }

    /** 对比基准跨页面共享：存在私有配置里，切页不会丢。 */
    fun baseName(): String? = runCatching {
        Prefs.localAgentPreferences()?.getString("agent_snapshot_base", null)
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun setBase(name: String?) {
        runCatching {
            val editor = Prefs.localAgentPreferences()?.edit() ?: return
            if (name == null) editor.remove("agent_snapshot_base") else editor.putString("agent_snapshot_base", name)
            editor.commit()
        }
    }

    fun clearAll(): Int = synchronized(diskLock) {
        generation.incrementAndGet()
        list().count { file -> runCatching { file.delete() }.getOrDefault(false) }
    }

    internal fun encode(request: ProviderRequest, now: Long): JSONObject {
        val system = JSONArray()
        val tools = JSONArray()
        val messages = JSONArray()
        var systemChars = 0
        var toolsChars = 0

        for (index in 0 until request.messages.length()) {
            val message = request.messages.optJSONObject(index) ?: continue
            val role = message.optString("role")
            if (role == "system") {
                val content = message.optString("content")
                if (system.length() > 0) systemChars += SYSTEM_PROMPT_SEPARATOR.length
                system.put(
                    JSONObject()
                        .put("i", index)
                        .put("chars", content.length)
                        .put("text", content).apply {
                            if (message is EditableSystemMessage) {
                                put("segment", message.segment.id)
                                put("overridden", message.overridden)
                            }
                        },
                )
                systemChars += content.length
            } else {
                val chars = when (val content = message.opt("content")) {
                    is String -> content.length
                    is JSONArray -> (0 until content.length()).sumOf { part ->
                        content.optJSONObject(part)?.optString("text").orEmpty().length
                    }
                    else -> 0
                }
                messages.put(JSONObject().put("role", role).put("chars", chars))
            }
        }

        val effectiveTools = request.effectiveTools
        for (index in 0 until effectiveTools.length()) {
            val function = effectiveTools.optJSONObject(index)?.optJSONObject("function") ?: continue
            val description = function.optString("description")
            tools.put(
                JSONObject()
                    .put("name", function.optString("name"))
                    .put("chars", description.length)
                    .put("description", description),
            )
            toolsChars += description.length
        }

        // 同一次对话里会混着不同工具集的请求（主对话 185 个、自动复盘 2 个、纯聊天 0 个）。
        // 抓一个"配置指纹"，让对比只跟同配置的请求比，不会拿 185 个工具的去比 2 个工具的。
        val signature = runCatching {
            val joined = (0 until tools.length())
                .map { tools.getJSONObject(it).optString("name") }
                .sorted()
                .joinToString(",")
            java.security.MessageDigest.getInstance("SHA-256")
                .digest((request.purpose.name + "|" + joined).toByteArray(Charsets.UTF_8))
                .joinToString("") { byte -> "%02x".format(byte) }
                .take(10)
        }.getOrDefault("")

        val config = request.effectiveConfig
        val json = JSONObject()
            .put("at", now)
            .put("signature", signature)
            .put("session", request.sessionId)
            .put("purpose", request.purpose.name)
            .put("provider", config.providerType)
            .put("model", config.model)
            .put("endpoint", config.openAiEndpointMode)
            .put("system", system)
            .put("tools", tools)
            .put("messages", messages)
            .put(
                "counts",
                JSONObject()
                    .put("system", system.length())
                    .put("system_chars", systemChars)
                    .put("tools", tools.length())
                    .put("tools_chars", toolsChars)
                    .put("messages", messages.length()),
            )

        request.omittedSystemSegments?.let { json.put("omitted_system_segments", JSONArray(it)) }
        return json
    }

    private fun write(dir: File, name: String, snapshot: JSONObject) {
        val bytes = snapshot.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return
        Files.createDirectories(dir.toPath())
        val temporary = Files.createTempFile(dir.toPath(), ".pending-", ".tmp")
        try {
            Files.write(temporary, bytes)
            Files.move(temporary, File(dir, name).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
        prune(dir)
    }

    private fun prune(target: File? = directory()) {
        val dir = target ?: return
        val files = dir.listFiles { file -> file.isFile && file.name.startsWith("snapshot-") && file.extension == "json" }
            ?.sortedByDescending { it.name }
            .orEmpty()
        var total = 0L
        val limit = retainLimit()
        files.forEachIndexed { index, file ->
            total += file.length()
            if (index >= limit || total > MAX_BYTES) runCatching { file.delete() }
        }
    }
}
