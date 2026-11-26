package io.github.mangi.eta.agent.prompt

import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import org.json.JSONObject

/** System message categories for snapshot labels and comparisons. */
internal enum class SystemSegmentKind(val editableSegment: SystemPromptSegment? = null) {
    FULL(SystemPromptSegment.FULL),
    BASE(SystemPromptSegment.BASE),
    MODEL_IDENTITY(SystemPromptSegment.MODEL_IDENTITY),
    CORE(SystemPromptSegment.CORE),
    ROOT_ACCESS(SystemPromptSegment.ROOT_ACCESS),
    GUI_SCREEN(SystemPromptSegment.GUI_SCREEN),
    TERMINAL(SystemPromptSegment.TERMINAL),
    TERMINAL_ENV(SystemPromptSegment.TERMINAL_ENV),
    HOSTED_WEB_SEARCH(SystemPromptSegment.HOSTED_WEB_SEARCH),
    WEB(SystemPromptSegment.WEB),
    SUBAGENT(SystemPromptSegment.SUBAGENT),
    MEMORY(SystemPromptSegment.MEMORY),
    MEMORY_SNAPSHOT(SystemPromptSegment.MEMORY_SNAPSHOT),
    OPENVIKING(SystemPromptSegment.OPENVIKING),
    SKILLS_CATALOG(SystemPromptSegment.SKILLS_CATALOG),
    SKILLS(SystemPromptSegment.SKILLS),
    DEFERRED_TOOLS(SystemPromptSegment.DEFERRED_TOOLS),
    OPENVIKING_IDENTITY(SystemPromptSegment.OPENVIKING_IDENTITY),
    OPENVIKING_SOUL(SystemPromptSegment.OPENVIKING_SOUL),
    REVIEW,
    IDENTITY,
    CUSTOM_IDENTITY,
    CUSTOM_PERSONA,
    CUSTOM_INSTRUCTIONS,
    OTHER,
}

/** 请求类型：一轮对话里会混着这几种，快照必须标出来。 */
internal enum class SnapshotKind {
    CHAT,
    REVIEW,
    CHAT_ONLY,
    COMPACTION,
    MEMORY,
}

internal enum class SegmentChangeState { ADDED, REMOVED, CHANGED }

internal data class SegmentChange(
    val kind: SystemSegmentKind,
    val beforeChars: Int,
    val afterChars: Int,
    val state: SegmentChangeState,
)

internal data class ToolDescChange(val name: String, val beforeChars: Int, val afterChars: Int)

/**
 * 两份快照的结构化差异。
 *
 * 只在"能看出结论"的层面聚合：system 按段类型比，工具按新增/移除/描述改写分组，
 * 不再把 170 个工具逐行列成"38 →（移除）字"。
 */
internal data class SnapshotDiff(
    val systemCountBefore: Int,
    val systemCountAfter: Int,
    val systemCharsBefore: Int,
    val systemCharsAfter: Int,
    val toolsBefore: Int,
    val toolsAfter: Int,
    val toolsCharsBefore: Int,
    val toolsCharsAfter: Int,
    val systemChanges: List<SegmentChange>,
    val unchangedSegments: Int,
    val toolsAdded: List<String>,
    val toolsRemoved: List<String>,
    val toolDescRewritten: List<ToolDescChange>,
) {
    val identical: Boolean
        get() = systemChanges.isEmpty() && toolsAdded.isEmpty() && toolsRemoved.isEmpty() &&
            toolDescRewritten.isEmpty()
}

internal object AgentSnapshotAnalysis {

    private val kindsById = SystemSegmentKind.entries.mapNotNull { kind ->
        kind.editableSegment?.let { it.id to kind }
    }.toMap()

    fun classifySegment(segment: JSONObject): SystemSegmentKind =
        kindsById[segment.optString("segment")] ?: classifySegment(segment.optString("text"))

    fun classifySegment(text: String): SystemSegmentKind {
        val head = text.take(160)
        return when {
            head.startsWith(AgentToolGroups.INDEX_HEADING) -> SystemSegmentKind.DEFERRED_TOOLS
            head.contains("后台经验复盘器") -> SystemSegmentKind.REVIEW
            head.startsWith("<custom_identity") -> SystemSegmentKind.CUSTOM_IDENTITY
            head.startsWith("<custom_persona") -> SystemSegmentKind.CUSTOM_PERSONA
            head.startsWith("<custom_instructions") -> SystemSegmentKind.CUSTOM_INSTRUCTIONS
            head.startsWith("持久记忆已启用") -> SystemSegmentKind.MEMORY
            head.startsWith("以下为本会话开始时的记忆快照") -> SystemSegmentKind.MEMORY_SNAPSHOT
            head.startsWith("已启用 Skills 索引") -> SystemSegmentKind.SKILLS_CATALOG
            head.startsWith("只把上面的索引当作目录") -> SystemSegmentKind.SKILLS
            head.startsWith("Eta 内置文件与终端工具") -> SystemSegmentKind.TERMINAL
            head.startsWith("本次运行的命令和文件工具共用默认执行上下文") -> SystemSegmentKind.TERMINAL_ENV
            head.startsWith("当前配置的模型：") -> SystemSegmentKind.MODEL_IDENTITY
            head.startsWith("你可以回答日常问题") -> SystemSegmentKind.CORE
            head.startsWith("当前尚未确认可用的设备 Root 授权") ||
                head.startsWith("专用读取工具不存在或数据不足时") -> SystemSegmentKind.ROOT_ACCESS
            head.startsWith("用户消息已附助理唤醒时的截图") -> SystemSegmentKind.GUI_SCREEN
            head.startsWith("按后续人物设定交流") -> SystemSegmentKind.IDENTITY
            head.startsWith("网页搜索使用当前 Provider 托管的") -> SystemSegmentKind.HOSTED_WEB_SEARCH
            head.startsWith("查找公开网页") || head.startsWith("需要补充读取托管搜索") -> SystemSegmentKind.WEB
            head.startsWith("独立多源取证") || head.startsWith("当任务包含互不依赖的多源取证") -> SystemSegmentKind.SUBAGENT
            head.contains("<openviking_identity") -> SystemSegmentKind.OPENVIKING_IDENTITY
            head.contains("<openviking_soul") -> SystemSegmentKind.OPENVIKING_SOUL
            head.startsWith("OpenViking") -> SystemSegmentKind.OPENVIKING
            head.startsWith("你是 Eta。") -> SystemSegmentKind.IDENTITY
            head.startsWith("你是 Eta，") -> SystemSegmentKind.BASE
            else -> SystemSegmentKind.OTHER
        }
    }

    fun kindOf(json: JSONObject): SnapshotKind {
        val purpose = json.optString("purpose")
        if (purpose == "COMPACTION") return SnapshotKind.COMPACTION
        val system = json.optJSONArray("system")
        if (system != null && system.length() > 0) {
            val head = system.optJSONObject(0)?.optString("text").orEmpty().take(160)
            if (head.contains("后台经验复盘器")) return SnapshotKind.REVIEW
        }
        val tools = json.optJSONObject("counts")?.optInt("tools") ?: 0
        if (tools == 0) return SnapshotKind.CHAT_ONLY
        // 后台记忆抽取等任务同样以 purpose=CHAT 发出，只能靠工具指纹区分：
        // 只带 memory_* 的请求不是主对话。
        val names = json.optJSONArray("tools")
        if (names != null && names.length() > 0) {
            val allMemory = (0 until names.length()).all { index ->
                names.optJSONObject(index)?.optString("name").orEmpty().startsWith("memory_")
            }
            if (allMemory) return SnapshotKind.MEMORY
        }
        return SnapshotKind.CHAT
    }

    fun diff(before: JSONObject, after: JSONObject): SnapshotDiff {
        val beforeCounts = before.optJSONObject("counts")
        val afterCounts = after.optJSONObject("counts")
        val beforeSegments = segmentsByKind(before)
        val afterSegments = segmentsByKind(after)

        val changes = mutableListOf<SegmentChange>()
        var unchanged = 0
        SystemSegmentKind.entries.forEach { kind ->
            val b = beforeSegments[kind]
            val a = afterSegments[kind]
            when {
                b == null && a == null -> Unit
                b == null && a != null -> changes += SegmentChange(kind, 0, a.sumOf(String::length), SegmentChangeState.ADDED)
                b != null && a == null -> changes += SegmentChange(kind, b.sumOf(String::length), 0, SegmentChangeState.REMOVED)
                b != null && a != null -> if (b != a) {
                    changes += SegmentChange(kind, b.sumOf(String::length), a.sumOf(String::length), SegmentChangeState.CHANGED)
                } else {
                    unchanged++
                }
            }
        }

        val beforeTools = toolsOf(before)
        val afterTools = toolsOf(after)
        val removed = beforeTools.keys.filterNot(afterTools::containsKey).sorted()
        val added = afterTools.keys.filterNot(beforeTools::containsKey).sorted()
        val rewritten = beforeTools.keys.sorted().mapNotNull { name ->
            val previous = beforeTools.getValue(name)
            val next = afterTools[name] ?: return@mapNotNull null
            if (previous == next) null else ToolDescChange(name, previous.length, next.length)
        }

        return SnapshotDiff(
            systemCountBefore = beforeCounts?.optInt("system") ?: 0,
            systemCountAfter = afterCounts?.optInt("system") ?: 0,
            systemCharsBefore = beforeCounts?.optInt("system_chars") ?: 0,
            systemCharsAfter = afterCounts?.optInt("system_chars") ?: 0,
            toolsBefore = beforeCounts?.optInt("tools") ?: 0,
            toolsAfter = afterCounts?.optInt("tools") ?: 0,
            toolsCharsBefore = beforeCounts?.optInt("tools_chars") ?: 0,
            toolsCharsAfter = afterCounts?.optInt("tools_chars") ?: 0,
            systemChanges = changes,
            unchangedSegments = unchanged,
            toolsAdded = added,
            toolsRemoved = removed,
            toolDescRewritten = rewritten,
        )
    }

    private fun segmentsByKind(json: JSONObject): Map<SystemSegmentKind, List<String>> {
        val result = linkedMapOf<SystemSegmentKind, MutableList<String>>()
        val system = json.optJSONArray("system") ?: return result
        for (index in 0 until system.length()) {
            val message = system.optJSONObject(index) ?: continue
            val kind = classifySegment(message)
            result.getOrPut(kind, ::mutableListOf).add(message.optString("text"))
        }
        return result
    }

    private fun toolsOf(json: JSONObject): Map<String, String> {
        val tools = json.optJSONArray("tools") ?: return emptyMap()
        val map = linkedMapOf<String, String>()
        for (index in 0 until tools.length()) {
            val tool = tools.optJSONObject(index) ?: continue
            map[tool.optString("name")] = tool.optString("description")
        }
        return map
    }
}
