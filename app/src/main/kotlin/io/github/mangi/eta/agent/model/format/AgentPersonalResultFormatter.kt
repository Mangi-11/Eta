package io.github.mangi.eta.agent.model.format

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 个人数据检索、记忆与三卷心智书房工具摘要。
 * 面向用户展示自然流畅的结论与可展开变更预览，折叠行不暴露私密正文，不堆砌底层字节数或行数等机器指标。
 */
internal object AgentPersonalResultFormatter {
    val MEMORY_AND_MIND_TOOLS = setOf(
        "memory_get",
        "character_memory_get",
        "memory_write",
        "character_memory_write",
        "mind_read",
        "mind_update",
        "mind_write_brief",
        "mind_forget",
    )

    val EXPANDABLE_PREVIEW_TOOLS = setOf(
        "memory_write",
        "character_memory_write",
        "mind_read",
        "mind_update",
        "mind_write_brief",
        "mind_forget",
    )

    fun summarizeArguments(toolName: String, argumentsJson: String): String? = runCatching {
        val args = JSONObject(argumentsJson)
        val isCharacter = toolName.startsWith("character_")
        when (toolName) {
            "memory_get", "character_memory_get" -> {
                val hasQuery = args.optString("query").trim().isNotEmpty()
                when {
                    isCharacter && hasQuery ->
                        AppStrings.get(R.string.trace_personal_arg_search_story_memory, "检索剧情记忆")
                    isCharacter ->
                        AppStrings.get(R.string.trace_personal_arg_read_story_memory, "读取剧情记忆")
                    hasQuery ->
                        AppStrings.get(R.string.trace_personal_arg_search_memory, "检索记忆")
                    else ->
                        AppStrings.get(R.string.trace_personal_arg_read_memory, "读取记忆")
                }
            }
            "memory_write", "character_memory_write" -> {
                when (args.optString("mode")) {
                    "append" -> if (isCharacter) {
                        AppStrings.get(R.string.trace_personal_arg_append_story_memory, "追加剧情记忆")
                    } else {
                        AppStrings.get(R.string.trace_personal_arg_append_memory, "追加记忆")
                    }
                    "clear" -> if (isCharacter) {
                        AppStrings.get(R.string.trace_personal_arg_clear_story_memory, "清空剧情记忆")
                    } else {
                        AppStrings.get(R.string.trace_personal_arg_clear_memory, "清空记忆")
                    }
                    else -> if (isCharacter) {
                        AppStrings.get(R.string.trace_personal_arg_update_story_memory, "更新剧情记忆")
                    } else {
                        AppStrings.get(R.string.trace_personal_arg_update_memory, "更新记忆")
                    }
                }
            }
            "mind_read" -> summarizeMindReadArguments(args)
            "mind_update" -> summarizeMindUpdateArguments(args)
            "mind_write_brief" -> AppStrings.get(R.string.trace_mind_arg_write_brief, "保存探索笔记")
            "mind_forget" -> AppStrings.get(R.string.trace_mind_arg_forget, "删除相关记录")
            else -> null
        }
    }.getOrNull()

    /**
     * 生成聊天工作过程卡片内可点击展开的详情预览（仅用于 UI 轨迹展示，不进入日志）。
     */
    fun formatExpandablePreview(toolName: String, argumentsJson: String): String? = runCatching {
        val args = JSONObject(argumentsJson)
        when (toolName) {
            "memory_write", "character_memory_write" -> formatMemoryWritePreview(toolName, args)
            "mind_read" -> formatMindReadPreview(args)
            "mind_update" -> formatMindUpdatePreview(args)
            "mind_write_brief" -> formatMindWriteBriefPreview(args)
            "mind_forget" -> formatMindForgetPreview(args)
            else -> null
        }?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun summarize(toolName: String, json: JSONObject): String? {
        if (json.opt("ok") == false || json.optString("status") in setOf("unconfirmed", "failed")) return null

        when (toolName) {
            "memory_get", "character_memory_get" -> return summarizeMemoryGet(toolName, json)
            "memory_write", "character_memory_write" -> return summarizeMemoryWrite(toolName, json)
            "mind_read" -> return summarizeMindReadResult(json)
            "mind_update" -> return summarizeMindUpdateResult(json)
            "mind_write_brief" -> return summarizeMindWriteBriefResult(json)
            "mind_forget" -> return summarizeMindForgetResult(json)
            "read_sms_code" -> {
                val count = itemCount(json)
                return if (count != null && count > 0) {
                    AppStrings.get(R.string.trace_personal_sms_code_read, "已读取验证码")
                } else {
                    AppStrings.get(R.string.trace_personal_sms_code_empty, "未收到最新验证码")
                }
            }
            "read_personal_item" -> return AppStrings.get(R.string.trace_personal_item_read, "已读取详情")
            "summarize_bills" -> return AppStrings.get(R.string.trace_personal_bills_summarized, "已汇总账单")
        }

        val target = SEARCH_TARGETS[toolName] ?: return null
        val count = itemCount(json) ?: return null
        return if (count == 0) {
            AppStrings.get(target.emptyRes, target.emptyFallback)
        } else {
            val base = AppStrings.quantity(
                target.foundPluralsRes,
                count,
                target.foundFallback,
                target.foundFallback,
                count,
            )
            val suffix = buildList {
                if (json.optBoolean("partial") || json.optBoolean("scan_limited")) {
                    add(AppStrings.get(R.string.trace_res_partial_scope, "采集范围有限"))
                }
            }.joinToString(" · ")
            if (suffix.isNotEmpty()) "$base · $suffix" else base
        }
    }

    private fun summarizeMemoryGet(toolName: String, json: JSONObject): String {
        val isCharacter = toolName.startsWith("character_")
        val matchedLines = json.optInt("matched_lines", -1)
        if (matchedLines >= 0) {
            return if (matchedLines > 0) {
                if (isCharacter) {
                    AppStrings.quantity(
                        R.plurals.trace_personal_story_found,
                        matchedLines,
                        "找到 %1\$d 条相关剧情",
                        "找到 %1\$d 条相关剧情",
                        matchedLines,
                    )
                } else {
                    AppStrings.quantity(
                        R.plurals.trace_personal_memory_found,
                        matchedLines,
                        "找到 %1\$d 条相关记忆",
                        "找到 %1\$d 条相关记忆",
                        matchedLines,
                    )
                }
            } else {
                if (isCharacter) {
                    AppStrings.get(R.string.trace_personal_story_empty, "未找到相关剧情")
                } else {
                    AppStrings.get(R.string.trace_personal_memory_empty, "未找到相关记忆")
                }
            }
        }
        val hasMore = json.optBoolean("has_more")
        return when {
            isCharacter && hasMore ->
                AppStrings.get(R.string.trace_personal_story_read_prefix, "已读取前段剧情记忆")
            isCharacter ->
                AppStrings.get(R.string.trace_personal_story_read, "已读取剧情记忆")
            hasMore ->
                AppStrings.get(R.string.trace_personal_memory_read_prefix, "已读取前段记忆")
            else ->
                AppStrings.get(R.string.trace_personal_memory_read, "已读取记忆")
        }
    }

    private fun summarizeMemoryWrite(toolName: String, json: JSONObject): String {
        val isCharacter = toolName.startsWith("character_")
        return when (json.optString("mode")) {
            "clear" -> if (isCharacter) {
                AppStrings.get(R.string.trace_personal_story_cleared, "已清空剧情记忆")
            } else {
                AppStrings.get(R.string.trace_personal_memory_cleared, "已清空记忆")
            }
            "append" -> if (isCharacter) {
                AppStrings.get(R.string.trace_personal_story_saved, "已保存剧情记忆")
            } else {
                AppStrings.get(R.string.trace_personal_memory_saved, "已保存记忆")
            }
            else -> if (isCharacter) {
                AppStrings.get(R.string.trace_personal_story_updated, "已更新剧情记忆")
            } else {
                AppStrings.get(R.string.trace_personal_memory_updated, "已更新记忆")
            }
        }
    }

    private fun summarizeMindReadArguments(args: JSONObject): String {
        val slug = args.firstNonBlank("slug", "brief_slug", "briefSlug")
        val rawVol = args.firstNonBlank("volume", "target", "scope")
        val isBrief = slug != null || rawVol?.trim()?.lowercase(Locale.ROOT)?.startsWith("brief") == true
        val targetLabel = if (isBrief) {
            AppStrings.get(R.string.trace_mind_vol_briefs, "探索笔记")
        } else {
            resolveMindVolumeLabel(rawVol)
                ?: AppStrings.get(R.string.trace_mind_vol_all, "主动智能与记忆")
        }
        val hasQuery = args.firstNonBlank("query", "keyword") != null
        return if (hasQuery) {
            AppStrings.get(R.string.trace_mind_search_target, "检索%1\$s", targetLabel)
        } else {
            AppStrings.get(R.string.trace_mind_read_target, "读取%1\$s", targetLabel)
        }
    }

    private fun summarizeMindUpdateArguments(args: JSONObject): String {
        val volumeLabel = resolveMindVolumeLabel(args.firstNonBlank("volume", "target"))
            ?: AppStrings.get(R.string.trace_mind_vol_all, "主动智能与记忆")
        val action = args.firstNonBlank("action", "mode", "operation")?.lowercase(Locale.ROOT).orEmpty()
        return when (action) {
            "add", "append" -> AppStrings.get(R.string.trace_mind_add_target, "记录%1\$s", volumeLabel)
            "remove", "delete" -> AppStrings.get(R.string.trace_mind_remove_target, "移除%1\$s", volumeLabel)
            "clear" -> AppStrings.get(R.string.trace_mind_clear_target, "清空%1\$s", volumeLabel)
            else -> AppStrings.get(R.string.trace_mind_update_target, "更新%1\$s", volumeLabel)
        }
    }

    private fun summarizeMindReadResult(json: JSONObject): String {
        val matchedCount = json.firstNonNegativeInt("matched_count", "matched_lines")
            ?: json.optJSONArray("matches")?.length()
        if (matchedCount != null) {
            return if (matchedCount > 0) {
                AppStrings.get(R.string.trace_mind_found_matches, "找到 %1\$d 条相关记录", matchedCount)
            } else {
                AppStrings.get(R.string.trace_mind_no_matches, "未找到匹配记录")
            }
        }
        val briefs = json.optJSONArray("briefs")
        if (briefs != null) {
            val count = briefs.length()
            return if (count > 0) {
                AppStrings.get(R.string.trace_mind_read_briefs_count, "已读取 %1\$d 篇探索笔记", count)
            } else {
                AppStrings.get(R.string.trace_mind_no_briefs, "暂无探索笔记")
            }
        }
        val slug = json.firstNonBlank("slug", "brief_slug", "briefSlug")
        val rawVol = json.firstNonBlank("volume", "target", "scope")
        val isBrief = slug != null || rawVol?.trim()?.lowercase(Locale.ROOT)?.startsWith("brief") == true
        val targetLabel = if (isBrief) {
            AppStrings.get(R.string.trace_mind_vol_briefs, "探索笔记")
        } else {
            resolveMindVolumeLabel(rawVol)
                ?: AppStrings.get(R.string.trace_mind_vol_all, "主动智能与记忆")
        }
        return AppStrings.get(R.string.trace_mind_read_done, "已读取%1\$s", targetLabel)
    }

    private fun summarizeMindUpdateResult(json: JSONObject): String {
        val volumeLabel = resolveMindVolumeLabel(json.firstNonBlank("volume", "target"))
            ?: AppStrings.get(R.string.trace_mind_vol_all, "主动智能与记忆")
        if (json.has("changed") && !json.optBoolean("changed", true)) {
            return AppStrings.get(R.string.trace_mind_unchanged, "%1\$s无变化", volumeLabel)
        }
        return when (json.firstNonBlank("action", "mode", "operation")?.lowercase(Locale.ROOT)) {
            "add", "append" -> AppStrings.get(R.string.trace_mind_added_done, "已记录到%1\$s", volumeLabel)
            "remove", "delete" -> AppStrings.get(R.string.trace_mind_removed_done, "已从%1\$s移除条目", volumeLabel)
            "clear" -> AppStrings.get(R.string.trace_mind_cleared_done, "已清空%1\$s章节", volumeLabel)
            "noop", "unchanged" -> AppStrings.get(R.string.trace_mind_unchanged, "%1\$s无变化", volumeLabel)
            else -> AppStrings.get(R.string.trace_mind_updated_done, "已更新%1\$s", volumeLabel)
        }
    }

    private fun summarizeMindWriteBriefResult(json: JSONObject): String {
        val cleanTitle = json.firstNonBlank("title")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.let { if (it.length <= 28) it else it.take(28) + "…" }
        val exported = json.optBoolean("exported", false)
        return when {
            exported && cleanTitle != null ->
                AppStrings.get(R.string.trace_mind_brief_exported_titled, "已生成并导出探索笔记《%1\$s》", cleanTitle)
            exported ->
                AppStrings.get(R.string.trace_mind_brief_exported, "已生成并导出探索笔记")
            cleanTitle != null ->
                AppStrings.get(R.string.trace_mind_brief_saved_titled, "已保存探索笔记《%1\$s》", cleanTitle)
            else ->
                AppStrings.get(R.string.trace_mind_brief_saved, "已保存探索笔记")
        }
    }

    private fun summarizeMindForgetResult(json: JSONObject): String {
        val removed = json.firstNonNegativeInt("removed_entries", "removed_count", "forgotten_count")
        return if (removed != null && removed > 0) {
            AppStrings.get(R.string.trace_mind_deleted_count, "已删除 %1\$d 条相关记录", removed)
        } else {
            AppStrings.get(R.string.trace_mind_deleted_done, "已删除相关记录")
        }
    }

    private fun formatMemoryWritePreview(toolName: String, args: JSONObject): String? {
        val targetTag = if (toolName.startsWith("character_")) "剧情记忆" else "MEMORY.md"
        val mode = args.optString("mode").trim().lowercase(Locale.ROOT)
        if (mode == "clear") {
            return "[$targetTag]\n- 清空全部记忆内容"
        }
        val content = args.optString("content").trim()
        if (mode == "append") {
            if (content.isEmpty()) return null
            val body = prefixPreviewLines(content, "+ ")
            return "[$targetTag · 追加]\n$body"
        }
        val startLine = args.optInt("start_line", -1)
        val endLine = args.optInt("end_line", -1)
        val rangeLabel = if (startLine > 0 && endLine >= startLine) {
            "第 $startLine..$endLine 行"
        } else {
            "局部更新"
        }
        return if (content.isEmpty()) {
            "[$targetTag · $rangeLabel]\n- 删除${rangeLabel}原有记录"
        } else {
            val body = prefixPreviewLines(content, "+ ")
            "[$targetTag · $rangeLabel]\n- 替换${rangeLabel}原有记录\n$body"
        }
    }

    private fun formatMindReadPreview(args: JSONObject): String? {
        val slug = args.firstNonBlank("slug", "brief_slug", "briefSlug")
        val rawVolume = args.firstNonBlank("volume", "target", "scope")
        val fileTag = when {
            slug != null -> "briefs/$slug.md"
            else -> resolveMindVolumeFileTag(rawVolume)
        }
        val section = normalizeSectionHeading(args.firstNonBlank("section", "heading"))
        val query = args.firstNonBlank("query", "keyword")
        val header = listOfNotNull(fileTag, section).joinToString(" · ")
        if (header.isEmpty() && query == null) return null
        return buildString {
            if (header.isNotEmpty()) append("[").append(header).append("]")
            if (query != null) {
                if (isNotEmpty()) append("\n")
                append("检索词：").append(boundPreviewText(query, maxLines = 2, maxChars = 160))
            }
        }
    }

    private fun formatMindUpdatePreview(args: JSONObject): String? {
        val fileTag = resolveMindVolumeFileTag(args.firstNonBlank("volume", "target"))
            ?: AppStrings.get(R.string.trace_mind_vol_all, "主动智能与记忆")
        val topSection = normalizeSectionHeading(args.firstNonBlank("section", "heading"))
        val header = if (topSection != null) "[$fileTag · $topSection]" else "[$fileTag]"
        val diffLines = mutableListOf<String>()
        val action = args.firstNonBlank("action", "mode", "operation")?.lowercase(Locale.ROOT).orEmpty()

        val operations = args.optJSONArray("operations")
            ?: args.optJSONArray("changes")
            ?: args.optJSONArray("patches")
        if (operations != null && operations.length() > 0) {
            for (index in 0 until operations.length().coerceAtMost(MAX_PREVIEW_OPERATIONS)) {
                val op = operations.optJSONObject(index) ?: continue
                val opSection = normalizeSectionHeading(op.firstNonBlank("section", "heading"))
                if (opSection != null && opSection != topSection) {
                    diffLines += "@ $opSection"
                }
                appendDiffEntriesForObject(op, op.firstNonBlank("action", "mode", "operation").orEmpty(), diffLines)
            }
            if (operations.length() > MAX_PREVIEW_OPERATIONS) {
                diffLines += "…"
            }
        } else {
            appendDiffEntriesForObject(args, action, diffLines)
        }

        if (diffLines.isEmpty()) return null
        val body = boundPreviewText(diffLines.joinToString("\n"), maxLines = MAX_PREVIEW_LINES, maxChars = MAX_PREVIEW_CHARS)
        return "$header\n$body"
    }

    private fun appendDiffEntriesForObject(
        source: JSONObject,
        rawAction: String,
        sink: MutableList<String>,
    ) {
        val action = rawAction.trim().lowercase(Locale.ROOT)
        if (action == "clear") {
            sink += "- 清空章节条目"
            return
        }
        val removedTexts = collectEntryStrings(
            source,
            singleKeys = arrayOf("old_entry", "old_text", "remove_entry", "target_text", "expected_text"),
            arrayKeys = arrayOf("remove_entries", "removed"),
        )
        val lineNo = source.firstNonNegativeInt("line_number", "target_line", "line")?.takeIf { it > 0 }
        if (removedTexts.isNotEmpty()) {
            removedTexts.forEach { text -> sink += prefixEachLine(text, "- ") }
        } else if (lineNo != null && action in setOf("remove", "delete", "replace")) {
            sink += "- 第 $lineNo 行原有条目"
        }

        val addedTexts = if (action in setOf("remove", "delete")) {
            emptyList()
        } else {
            collectEntryStrings(
                source,
                singleKeys = arrayOf("content", "entry", "new_entry", "new_text", "text"),
                arrayKeys = arrayOf("entries", "added", "items"),
            )
        }
        addedTexts.forEach { text -> sink += prefixEachLine(text, "+ ") }
    }

    private fun formatMindWriteBriefPreview(args: JSONObject): String? {
        val title = args.firstNonBlank("title")
        val slug = args.firstNonBlank("slug", "brief_slug", "briefSlug")
        val summary = args.firstNonBlank("summary", "takeaway", "abstract")
        val body = args.firstNonBlank("content", "markdown", "body")
        val header = when {
            title != null && slug != null -> "# $title ($slug.md)"
            title != null -> "# $title"
            slug != null -> "[briefs/$slug.md]"
            else -> "[${AppStrings.get(R.string.trace_mind_vol_briefs, "探索笔记")}]"
        }
        if (title == null && slug == null && summary == null && body == null) return null
        return buildString {
            append(header)
            if (summary != null) {
                append("\n摘要：").append(boundPreviewText(summary, maxLines = 4, maxChars = 320))
            }
            if (body != null) {
                append("\n").append(boundPreviewText(body, maxLines = 12, maxChars = 1_000))
            }
        }
    }

    private fun formatMindForgetPreview(args: JSONObject): String? {
        val targets = collectEntryStrings(
            args,
            singleKeys = arrayOf("topic", "query", "target", "entry", "content", "text"),
            arrayKeys = arrayOf("keywords", "topics", "targets"),
        )
        if (targets.isEmpty()) return null
        return buildString {
            append("[删除关联记录]")
            targets.take(6).forEach { target ->
                append("\n- ").append(boundPreviewText(target, maxLines = 2, maxChars = 160))
            }
            if (targets.size > 6) append("\n…")
            append("\n- 同步关闭关联提醒并在 30 天内不再重复提取")
        }
    }

    private fun resolveMindVolumeLabel(raw: String?): String? =
        when (raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix(".md")) {
            "memory" -> AppStrings.get(R.string.trace_mind_vol_memory, "长期记忆")
            "focus" -> AppStrings.get(R.string.trace_mind_vol_focus, "主动跟进")
            "rapport" -> AppStrings.get(R.string.trace_mind_vol_rapport, "提醒偏好")
            "brief", "briefs" -> AppStrings.get(R.string.trace_mind_vol_briefs, "探索笔记")
            else -> null
        }

    private fun resolveMindVolumeFileTag(raw: String?): String? =
        when (raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix(".md")) {
            "memory" -> "MEMORY.md"
            "focus" -> "FOCUS.md"
            "rapport" -> "RAPPORT.md"
            "brief", "briefs" -> "briefs/"
            "all" -> "MEMORY.md · FOCUS.md · RAPPORT.md"
            else -> null
        }

    private fun normalizeSectionHeading(raw: String?): String? {
        val cleaned = raw?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (cleaned.startsWith("#")) cleaned else "## $cleaned"
    }

    private fun collectEntryStrings(
        source: JSONObject,
        singleKeys: Array<String>,
        arrayKeys: Array<String>,
    ): List<String> = buildList {
        for (key in singleKeys) {
            source.firstNonBlank(key)?.let { value ->
                add(value)
                break
            }
        }
        for (key in arrayKeys) {
            val array: JSONArray = source.optJSONArray(key) ?: continue
            for (index in 0 until array.length()) {
                val item = array.opt(index)
                val text = when (item) {
                    is String -> item.trim()
                    is JSONObject -> item.firstNonBlank("content", "entry", "text").orEmpty()
                    else -> ""
                }
                if (text.isNotEmpty()) add(text)
            }
        }
    }.distinct()

    private fun prefixPreviewLines(content: String, prefix: String): String =
        boundPreviewText(prefixEachLine(content, prefix), maxLines = MAX_PREVIEW_LINES, maxChars = MAX_PREVIEW_CHARS)

    private fun prefixEachLine(content: String, prefix: String): String =
        content.trim().lines().joinToString("\n") { line ->
            val trimmed = line.trimEnd()
            if (trimmed.isEmpty()) prefix.trimEnd() else "$prefix$trimmed"
        }

    private fun boundPreviewText(text: String, maxLines: Int, maxChars: Int): String {
        val lines = text.trim().lines()
        var preview = lines.take(maxLines).joinToString("\n")
        var truncated = lines.size > maxLines
        if (preview.length > maxChars) {
            preview = preview.take(maxChars).trimEnd()
            truncated = true
        }
        return if (truncated) "$preview\n…" else preview
    }

    private fun JSONObject.firstNonBlank(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key ->
            if (!has(key) || isNull(key)) return@firstNotNullOfOrNull null
            optString(key).trim().takeIf { it.isNotEmpty() }
        }

    private fun JSONObject.firstNonNegativeInt(vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { key ->
            if (!has(key) || isNull(key)) return@firstNotNullOfOrNull null
            (opt(key) as? Number)?.toInt()?.takeIf { it >= 0 }
        }

    private const val MAX_PREVIEW_OPERATIONS = 12
    private const val MAX_PREVIEW_LINES = 20
    private const val MAX_PREVIEW_CHARS = 1_400

    private fun itemCount(json: JSONObject): Int? =
        (json.optJSONArray("items") ?: json.optJSONArray("results"))?.length()
            ?: (json.opt("count") as? Number)?.toInt()?.takeIf { it >= 0 }

    private data class SearchTarget(
        @PluralsRes val foundPluralsRes: Int,
        val foundFallback: String,
        @StringRes val emptyRes: Int,
        val emptyFallback: String,
    )

    private val SEARCH_TARGETS = mapOf(
        "search_system_memories" to SearchTarget(
            R.plurals.trace_personal_found_system_memories,
            "找到 %1\$d 条系统记忆",
            R.string.trace_personal_empty_system_memories,
            "未找到相关系统记忆",
        ),
        "search_coloros_memories" to SearchTarget(
            R.plurals.trace_personal_found_system_memories,
            "找到 %1\$d 条系统记忆",
            R.string.trace_personal_empty_system_memories,
            "未找到相关系统记忆",
        ),
        "search_notes" to SearchTarget(
            R.plurals.trace_personal_found_notes,
            "找到 %1\$d 条便签",
            R.string.trace_personal_empty_notes,
            "未找到相关便签",
        ),
        "search_coloros_notes" to SearchTarget(
            R.plurals.trace_personal_found_notes,
            "找到 %1\$d 条便签",
            R.string.trace_personal_empty_notes,
            "未找到相关便签",
        ),
        "search_calendar_events" to SearchTarget(
            R.plurals.trace_personal_found_calendar_events,
            "找到 %1\$d 个日程",
            R.string.trace_personal_empty_calendar_events,
            "未找到相关日程",
        ),
        "search_contacts" to SearchTarget(
            R.plurals.trace_personal_found_contacts,
            "找到 %1\$d 位联系人",
            R.string.trace_personal_empty_contacts,
            "未找到匹配联系人",
        ),
        "search_messages" to SearchTarget(
            R.plurals.trace_personal_found_messages,
            "找到 %1\$d 条短信",
            R.string.trace_personal_empty_messages,
            "未找到相关短信",
        ),
        "search_call_history" to SearchTarget(
            R.plurals.trace_personal_found_call_history,
            "找到 %1\$d 条通话记录",
            R.string.trace_personal_empty_call_history,
            "未找到通话记录",
        ),
        "search_saved_places" to SearchTarget(
            R.plurals.trace_personal_found_saved_places,
            "找到 %1\$d 个地点",
            R.string.trace_personal_empty_saved_places,
            "未找到相关地点",
        ),
        "search_personal_orders" to SearchTarget(
            R.plurals.trace_personal_found_personal_orders,
            "找到 %1\$d 个订单",
            R.string.trace_personal_empty_personal_orders,
            "未找到相关订单",
        ),
        "search_bills" to SearchTarget(
            R.plurals.trace_personal_found_bills,
            "找到 %1\$d 笔账单",
            R.string.trace_personal_empty_bills,
            "未找到账单记录",
        ),
        "search_todos" to SearchTarget(
            R.plurals.trace_personal_found_todos,
            "找到 %1\$d 条待办",
            R.string.trace_personal_empty_todos,
            "未找到待办",
        ),
        "search_calendar_todos" to SearchTarget(
            R.plurals.trace_personal_found_todos,
            "找到 %1\$d 条待办",
            R.string.trace_personal_empty_todos,
            "未找到待办",
        ),
        "search_flights" to SearchTarget(
            R.plurals.trace_personal_found_flights,
            "找到 %1\$d 趟航班",
            R.string.trace_personal_empty_flights,
            "未找到航班行程",
        ),
        "search_hotels" to SearchTarget(
            R.plurals.trace_personal_found_hotels,
            "找到 %1\$d 个酒店预订",
            R.string.trace_personal_empty_hotels,
            "未找到预订记录",
        ),
        "search_trains" to SearchTarget(
            R.plurals.trace_personal_found_trains,
            "找到 %1\$d 趟火车",
            R.string.trace_personal_empty_trains,
            "未找到火车行程",
        ),
        "search_daily_events" to SearchTarget(
            R.plurals.trace_personal_found_daily_events,
            "找到 %1\$d 个生活事件",
            R.string.trace_personal_empty_daily_events,
            "未找到生活事件",
        ),
        "search_memory_collections" to SearchTarget(
            R.plurals.trace_personal_found_memory_collections,
            "找到 %1\$d 个记忆合集",
            R.string.trace_personal_empty_memory_collections,
            "未找到记忆合集",
        ),
        "search_recordings" to SearchTarget(
            R.plurals.trace_personal_found_recordings,
            "找到 %1\$d 条录音",
            R.string.trace_personal_empty_recordings,
            "未找到录音",
        ),
        "search_coloros_recordings" to SearchTarget(
            R.plurals.trace_personal_found_recordings,
            "找到 %1\$d 条录音",
            R.string.trace_personal_empty_recordings,
            "未找到录音",
        ),
        "search_recording_summaries" to SearchTarget(
            R.plurals.trace_personal_found_recording_summaries,
            "找到 %1\$d 条录音摘要",
            R.string.trace_personal_empty_recording_summaries,
            "未找到录音摘要",
        ),
        "recent_notifications" to SearchTarget(
            R.plurals.trace_personal_found_notifications,
            "找到 %1\$d 条通知",
            R.string.trace_personal_empty_notifications,
            "未找到通知",
        ),
        "search_notification_history" to SearchTarget(
            R.plurals.trace_personal_found_notifications,
            "找到 %1\$d 条通知",
            R.string.trace_personal_empty_notifications,
            "未找到通知",
        ),
        "search_clipboard_history" to SearchTarget(
            R.plurals.trace_personal_found_clipboard,
            "找到 %1\$d 条剪贴板记录",
            R.string.trace_personal_empty_clipboard,
            "未找到剪贴板记录",
        ),
        "search_downloads" to SearchTarget(
            R.plurals.trace_personal_found_downloads,
            "找到 %1\$d 个下载记录",
            R.string.trace_personal_empty_downloads,
            "未找到下载记录",
        ),
        "search_media" to SearchTarget(
            R.plurals.trace_personal_found_media,
            "找到 %1\$d 个媒体文件",
            R.string.trace_personal_empty_media,
            "未找到相关媒体文件",
        ),
        "search_audio" to SearchTarget(
            R.plurals.trace_personal_found_audio,
            "找到 %1\$d 个音频文件",
            R.string.trace_personal_empty_audio,
            "未找到相关音频文件",
        ),
        "search_files" to SearchTarget(
            R.plurals.trace_personal_found_files,
            "找到 %1\$d 个文件",
            R.string.trace_personal_empty_files,
            "未找到相关文件",
        ),
        "search_qq_chat_images" to SearchTarget(
            R.plurals.trace_personal_found_chat_images,
            "找到 %1\$d 张聊天图片",
            R.string.trace_personal_empty_chat_images,
            "未找到聊天图片",
        ),
        "search_wechat_chat_images" to SearchTarget(
            R.plurals.trace_personal_found_chat_images,
            "找到 %1\$d 张聊天图片",
            R.string.trace_personal_empty_chat_images,
            "未找到聊天图片",
        ),
    )
}
