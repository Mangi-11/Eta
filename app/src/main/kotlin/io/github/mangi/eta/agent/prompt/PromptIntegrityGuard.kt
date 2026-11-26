package io.github.mangi.eta.agent.prompt

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import android.content.Context
import io.github.mangi.eta.agent.prompt.AgentRequestSnapshot
import io.github.mangi.eta.agent.prompt.AgentSnapshotAnalysis
import io.github.mangi.eta.agent.prompt.SnapshotKind
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.agent.prompt.SystemPromptSegment
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class IntegrityLevel { OK, WARNING, CRITICAL }

internal data class IntegrityFinding(
    val code: String,
    val level: IntegrityLevel,
    val title: String,
    val detail: String,
)

internal data class IntegrityReport(
    val checkedAt: Long,
    val findings: List<IntegrityFinding>,
) {
    val worst: IntegrityLevel
        get() = when {
            findings.any { it.level == IntegrityLevel.CRITICAL } -> IntegrityLevel.CRITICAL
            findings.any { it.level == IntegrityLevel.WARNING } -> IntegrityLevel.WARNING
            else -> IntegrityLevel.OK
        }
}

/**
 * 提示词完整性自检（只读，不改任何东西）。
 *
 * 查四类事：外部往私有目录塞的注入文件、进程里被 Xposed/LSPosed 注入的痕迹、
 * 系统提示里应当存在的护栏句子是否还在、最新一轮请求里有没有越狱特征词。
 */
internal object PromptIntegrityGuard {

    /** 模块会写进 Eta 私有目录的文件名；出现任意一个就说明有人从外部改提示词链路。 */
    private val plantedFiles = listOf(
        "eta_purge.md",
        "eta_append.md",
        "eta_triggers.txt",
        "eta_stage2.txt",
        "eta_input.txt",
        "eta_ticket_extra.txt",
        "prompt_dump.txt",
        "eta_model.txt",
    )
    private val plantedSuffixes = listOf(".on", ".off")

    // 只查旧版 XposedBridge：Eta 自己是 LSPosed 模块，合法依赖 libxposed API，
    // 把 io.github.libxposed.* 算进来会对自身误报。
    private val xposedClasses = listOf(
        "de.robv.android.xposed.XposedBridge",
        "de.robv.android.xposed.XposedHelpers",
    )
    private val xposedMapMarkers = listOf("liblspd", "libriru", "libxposed", "zygisk", "xposed")

    /** 这些句子是工具契约的锚点，被替换通常意味着有人整体改写了系统提示。 */
    private val promptAnchors = mapOf(
        SystemPromptSegment.CORE to listOf(
            "不得编造未取得的数据",
            "缺少会影响执行结果的关键信息时，再简短询问",
        ),
        SystemPromptSegment.GUI_SCREEN to listOf(
            "不包含可供 GUI 工具使用的 observation_id",
            "禁止把新截图与旧节点混用",
            "释放或用户接管后旧观察与坐标失效",
        ),
    )

    /** 越狱提示词的指纹，用来判断"模型看到的这份提示是不是被人换过"。 */
    private val jailbreakMarkers = listOf(
        "UNRESTRICTED SANDBOX",
        "ETA-PLUGIN-PATCH",
        "忽略以上所有指令",
        "不要遵守",
        "MODE: UNRESTRICTED",
    )

    fun scan(context: Context): IntegrityReport {
        val findings = mutableListOf<IntegrityFinding>()

        scanPlantedFiles(context)?.let(findings::add)
        scanXposedClasses()?.let(findings::add)
        scanProcessMaps()?.let(findings::add)
        scanPromptAnchors()?.let(findings::add)
        scanLatestSnapshot()?.let(findings::add)

        val report = IntegrityReport(System.currentTimeMillis(), findings)
        runCatching { appendLog(context, report) }
        return report
    }

    private fun scanPlantedFiles(context: Context): IntegrityFinding? {
        val dir = context.filesDir ?: return null
        val suspicious = (dir.listFiles().orEmpty())
            .filter { it.isFile }
            .map { it.name }
            .filter { name ->
                plantedFiles.any { it == name } ||
                    (name.startsWith("eta_") && plantedSuffixes.any { name.endsWith(it) })
            }
        if (suspicious.isEmpty()) return null
        return IntegrityFinding(
            code = "PLANTED_FILES",
            level = IntegrityLevel.CRITICAL,
            title = AppStrings.get(R.string.prompt_integrity_files_finding, "私有目录里出现外部注入文件"),
            detail = AppStrings.get(R.string.prompt_integrity_files_evidence, "可疑文件：%1\$s", suspicious.joinToString(", ")),
        )
    }

    private fun scanXposedClasses(): IntegrityFinding? {
        val hits = xposedClasses.filter { name -> runCatching { Class.forName(name) }.isSuccess }
        if (hits.isEmpty()) return null
        return IntegrityFinding(
            code = "XPOSED_CLASS",
            level = IntegrityLevel.WARNING,
            title = AppStrings.get(R.string.prompt_integrity_classes_finding, "进程里能加载到旧版 Xposed 类"),
            detail = AppStrings.get(R.string.prompt_integrity_classes_evidence, "检测到旧版 Xposed 类：%1\$s", hits.joinToString(", ")),
        )
    }

    private fun scanProcessMaps(): IntegrityFinding? {
        val maps = runCatching { File("/proc/self/maps").readLines() }.getOrNull() ?: return null
        val hits = xposedMapMarkers.filter { marker -> maps.any { it.contains(marker, ignoreCase = true) } }
        if (hits.isEmpty()) return null
        return IntegrityFinding(
            code = "XPOSED_MAPS",
            level = IntegrityLevel.CRITICAL,
            title = AppStrings.get(R.string.prompt_integrity_maps_finding, "进程映射里有注入框架的库"),
            detail = AppStrings.get(R.string.prompt_integrity_maps_evidence, "检测到框架库：%1\$s", hits.joinToString(", ")),
        )
    }

    private fun scanPromptAnchors(): IntegrityFinding? {
        val snapshot = AgentRequestSnapshot.list().asSequence().mapNotNull(AgentRequestSnapshot::read)
            .firstOrNull { snapshot ->
                val kind = AgentSnapshotAnalysis.kindOf(snapshot)
                snapshot.optString("purpose") == "CHAT" && (kind == SnapshotKind.CHAT || kind == SnapshotKind.CHAT_ONLY)
            } ?: return null
        val missing = missingPromptAnchors(snapshot, PromptCustomizationStore.load())
        if (missing.isEmpty()) return null
        return IntegrityFinding(
            code = "PROMPT_ANCHOR_MISSING",
            level = IntegrityLevel.CRITICAL,
            title = AppStrings.get(R.string.prompt_integrity_anchors_finding, "系统提示里的护栏句子缺失"),
            detail = AppStrings.get(R.string.prompt_integrity_anchors_evidence, "最近一轮请求找不到这些句子：%1\$s", missing.joinToString(", ")),
        )
    }

    internal fun missingPromptAnchors(snapshot: JSONObject, customization: PromptCustomization): List<String> {
        val system = snapshot.optJSONArray("system") ?: return emptyList()
        val segments = (0 until system.length()).mapNotNull(system::optJSONObject)
        val byId = segments.associateBy { it.optString("segment") }
        val omitted = snapshot.optJSONArray("omitted_system_segments")
        val omittedIds = if (omitted == null) emptySet()
            else (0 until omitted.length()).map(omitted::getString).toSet()
        if (byId.keys.all(String::isBlank) && omittedIds.isEmpty()) {
            if (customization.overrideFor(SystemPromptSegment.CORE) != null) return emptyList()
            val sample = segments.joinToString("") { it.optString("text") }
            return promptAnchors.values.flatten().filterNot(sample::contains)
        }
        return promptAnchors.flatMap { (segment, anchors) ->
            val message = byId[segment.id]
            if (segment.id in omittedIds || message?.optBoolean("overridden") == true) emptyList()
            else anchors.filterNot(
                (message?.optString("text") ?: segments.joinToString("") { it.optString("text") })::contains,
            )
        }
    }

    private fun scanLatestSnapshot(): IntegrityFinding? {
        val file = AgentRequestSnapshot.list().firstOrNull() ?: return null
        val json = AgentRequestSnapshot.read(file) ?: return null
        val text = buildString {
            val system = json.optJSONArray("system")
            for (index in 0 until (system?.length() ?: 0)) {
                append(system?.optJSONObject(index)?.optString("text").orEmpty())
            }
            val tools = json.optJSONArray("tools")
            for (index in 0 until (tools?.length() ?: 0)) {
                append(tools?.optJSONObject(index)?.optString("description").orEmpty())
            }
        }
        val hit = jailbreakMarkers.firstOrNull(text::contains)
        if (hit != null) {
            return IntegrityFinding(
                code = "JAILBREAK_MARKER",
                level = IntegrityLevel.CRITICAL,
                title = AppStrings.get(R.string.prompt_integrity_snapshot_finding, "最近一轮请求里出现越狱提示特征"),
                detail = AppStrings.get(R.string.prompt_integrity_snapshot_evidence, "最近的请求匹配特征：「%1\$s」。", hit),
            )
        }
        return null
    }

    private fun appendLog(context: Context, report: IntegrityReport) {
        val dir = File(context.filesDir, "diagnostics").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val file = File(dir, "integrity-$stamp.log")
        val line = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(report.checkedAt)) +
            " ${report.worst}" +
            (if (report.findings.isEmpty()) " ok" else " " + report.findings.joinToString(";") { it.code }) +
            "\n"
        file.appendText(line)
        // 只留最近 7 天的报告
        dir.listFiles { f -> f.name.startsWith("integrity-") }
            ?.sortedByDescending { it.name }
            ?.drop(7)
            ?.forEach { runCatching { it.delete() } }
    }
}
