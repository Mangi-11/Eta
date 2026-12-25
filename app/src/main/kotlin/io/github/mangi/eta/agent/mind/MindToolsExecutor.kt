package io.github.mangi.eta.agent.mind

import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentMindToolCatalog
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.mind.MindMarkdownStructuredCodec
import io.github.mangi.eta.data.mind.MindTrustLevel
import io.github.mangi.eta.data.mind.MindVaultException
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.mind.MindWriteResult
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * 主对话与受控运行时中的四项心智书房工具（`mind_read` / `mind_update` / `mind_write_brief` / `mind_forget`）执行器。
 */
internal class MindToolsExecutor(
    private val context: Context,
    private val memoryToolsEnabled: () -> Boolean,
    private val writable: Boolean,
) {
    private val appContext: Context = context.applicationContext

    fun execute(toolName: String, args: JSONObject): String {
        if (!Prefs.isMindEnabled() && !memoryToolsEnabled()) {
            return errorJson("MIND_DISABLED", "记忆与主动心智已在设置中关闭")
        }
        if (!writable && toolName in AgentMindToolCatalog.writeNames) {
            return errorJson("REAL_MEMORY_READ_ONLY", "角色会话的心智书房只读；剧情请使用角色记忆工具")
        }
        return try {
            when (toolName) {
                AgentMindToolCatalog.READ -> executeRead(args)
                AgentMindToolCatalog.UPDATE -> executeUpdate(args)
                AgentMindToolCatalog.WRITE_BRIEF -> executeWriteBrief(args)
                AgentMindToolCatalog.FORGET -> executeForget(args)
                else -> errorJson("UNKNOWN_TOOL", "未知心智工具：$toolName")
            }
        } catch (failure: MindVaultException) {
            errorJson(failure.code, failure.message ?: "心智书房操作失败")
        } catch (failure: IllegalArgumentException) {
            errorJson("INVALID_ARGUMENT", failure.message ?: "参数无效")
        }
    }

    private fun executeRead(args: JSONObject): String {
        val rawSlug = args.optString("slug").trim()
        val rawVolume = args.optString("volume", "focus").trim().lowercase(Locale.ROOT)
        val query = args.optString("query").trim()
        val maxChars = args.optInt("max_chars", DEFAULT_READ_MAX_CHARS)
            .coerceIn(MIN_READ_MAX_CHARS, MAX_READ_MAX_CHARS)

        if (rawSlug.isNotEmpty()) {
            val cleanSlug = MindVaultRepository.sanitizeBriefSlug(rawSlug)
            val brief = MindVaultRepository.readBrief(appContext, cleanSlug)
                ?: return errorJson("MIND_BRIEF_NOT_FOUND", "未找到研究简报：$cleanSlug")
            val body = filterAndBoundContent(brief.content, query, maxChars)
            return JSONObject()
                .put("ok", true)
                .put("volume", "briefs")
                .put("slug", brief.slug)
                .put("title", brief.title)
                .put("summary", brief.summary)
                .put("revision", brief.revision)
                .put("updated_at_ms", brief.updatedAtMs)
                .put("topic_key", brief.topicKey)
                .put("content", body.text)
                .put("has_more", body.truncated)
                .also { if (body.matchedCount != null) it.put("matched_count", body.matchedCount) }
                .toString()
        }

        if (rawVolume == "brief" || rawVolume == "briefs") {
            val briefs = MindVaultRepository.listBriefs(appContext, limit = 50)
            val filtered = if (query.isEmpty()) {
                briefs
            } else {
                briefs.filter { item ->
                    item.title.contains(query, ignoreCase = true) ||
                        item.summary.contains(query, ignoreCase = true) ||
                        item.slug.contains(query, ignoreCase = true) ||
                        item.topicKey.contains(query, ignoreCase = true)
                }
            }
            val array = JSONArray().also { arr ->
                filtered.forEach { item ->
                    arr.put(
                        JSONObject()
                            .put("slug", item.slug)
                            .put("title", item.title)
                            .put("summary", item.summary)
                            .put("topic_key", item.topicKey)
                            .put("updated_at_ms", item.updatedAtMs)
                            .put("revision", item.revision),
                    )
                }
            }
            return JSONObject()
                .put("ok", true)
                .put("volume", "briefs")
                .put("briefs", array)
                .put("count", array.length())
                .also { if (query.isNotEmpty()) it.put("matched_count", array.length()) }
                .toString()
        }

        if (rawVolume == "all") {
            val perVolumeCap = (maxChars / 3).coerceAtLeast(800)
            val volumesObj = JSONObject()
            var totalMatched = 0
            for (vol in listOf(MindVolume.FOCUS, MindVolume.RAPPORT, MindVolume.MEMORY)) {
                val snap = MindVaultRepository.snapshot(appContext, vol)
                val projected = filterAndBoundContent(snap.content, query, perVolumeCap)
                if (projected.matchedCount != null) totalMatched += projected.matchedCount
                volumesObj.put(
                    vol.wireName,
                    JSONObject()
                        .put("file", vol.fileName)
                        .put("revision", snap.revision)
                        .put("content", projected.text)
                        .put("has_more", projected.truncated),
                )
            }
            val recentBriefs = JSONArray().also { arr ->
                MindVaultRepository.listBriefs(appContext, limit = 10).forEach { item ->
                    arr.put(
                        JSONObject()
                            .put("slug", item.slug)
                            .put("title", item.title)
                            .put("summary", item.summary),
                    )
                }
            }
            return JSONObject()
                .put("ok", true)
                .put("volume", "all")
                .put("volumes", volumesObj)
                .put("recent_briefs", recentBriefs)
                .also { if (query.isNotEmpty()) it.put("matched_count", totalMatched) }
                .toString()
        }

        val volume = MindVolume.fromWireName(rawVolume)
            ?: return errorJson("INVALID_ARGUMENT", "不支持的 volume：$rawVolume（可选 focus、rapport、memory、briefs、all）")
        val snapshot = MindVaultRepository.snapshot(appContext, volume)
        val projected = filterAndBoundContent(snapshot.content, query, maxChars)
        return JSONObject()
            .put("ok", true)
            .put("volume", volume.wireName)
            .put("file", volume.fileName)
            .put("revision", snapshot.revision)
            .put("line_count", snapshot.lineCount)
            .put("content", projected.text)
            .put("has_more", projected.truncated)
            .also { if (projected.matchedCount != null) it.put("matched_count", projected.matchedCount) }
            .toString()
    }

    private fun executeUpdate(args: JSONObject): String {
        val rawVolume = args.optString("volume").trim()
        val volume = MindVolume.fromWireName(rawVolume)
            ?: return errorJson("INVALID_ARGUMENT", "无效的目标卷宗：$rawVolume（可选 focus、rapport、memory）")
        val action = args.optString("action").trim().lowercase(Locale.ROOT)
        val expectedRevision = args.optString("expected_revision").trim().takeIf { it.isNotEmpty() }
        val section = args.optString("section").trim().ifEmpty { defaultSectionFor(volume) }
        val content = args.optString("content").trim()
        val oldText = args.optString("old_text").trim().takeIf { it.isNotEmpty() }
        val startLine = args.optInt("start_line", -1)
        val endLine = args.optInt("end_line", startLine).coerceAtLeast(startLine)

        if (containsObviousSecret(content)) {
            return errorJson("SECRET_REJECTED", "禁止向心智卷宗写入密钥、令牌或一次性验证码")
        }

        return when (action) {
            "upsert", "add" -> {
                if (content.isEmpty()) {
                    return errorJson("INVALID_ARGUMENT", "$action 操作必须提供非空 content")
                }
                val writeResult = MindVaultRepository.upsertSectionItem(
                    context = appContext,
                    volume = volume,
                    sectionTitle = section,
                    itemText = content,
                    replaceMatching = if (action == "upsert") oldText else null,
                    expectedRevision = expectedRevision,
                    trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                    reason = "agent_mind_update",
                )
                toWriteResultJson(volume, action, writeResult)
            }

            "replace" -> {
                if (startLine > 0) {
                    val writeResult = MindVaultRepository.replaceSectionItem(
                        context = appContext,
                        volume = volume,
                        startLine = startLine,
                        endLine = endLine,
                        expectedText = oldText,
                        newItemText = content,
                        expectedRevision = expectedRevision,
                        trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                        reason = "agent_mind_replace",
                    )
                    toWriteResultJson(volume, action, writeResult)
                } else if (oldText != null && content.isNotEmpty()) {
                    val writeResult = MindVaultRepository.upsertSectionItem(
                        context = appContext,
                        volume = volume,
                        sectionTitle = section,
                        itemText = content,
                        replaceMatching = oldText,
                        expectedRevision = expectedRevision,
                        trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                        reason = "agent_mind_replace",
                    )
                    toWriteResultJson(volume, action, writeResult)
                } else {
                    errorJson("INVALID_ARGUMENT", "replace 操作需要提供 start_line 或同时提供 old_text 与非空 content")
                }
            }

            "remove" -> {
                if (startLine > 0) {
                    val writeResult = MindVaultRepository.deleteSectionItem(
                        context = appContext,
                        volume = volume,
                        startLine = startLine,
                        endLine = endLine,
                        expectedText = oldText,
                        expectedRevision = expectedRevision,
                        trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                        reason = "agent_mind_remove",
                    )
                    toWriteResultJson(volume, action, writeResult)
                } else {
                    val needle = oldText ?: content.takeIf { it.isNotEmpty() }
                        ?: return errorJson("INVALID_ARGUMENT", "remove 操作需要提供 old_text、content 或 start_line")
                    val current = MindVaultRepository.snapshot(appContext, volume)
                    if (expectedRevision != null && current.revision != expectedRevision) {
                        return conflictJson(volume, current.revision)
                    }
                    val removal = MindMarkdownStructuredCodec.removeMatchingItems(current.content, needle)
                    if (removal.removedItems.isEmpty()) {
                        return JSONObject()
                            .put("ok", true)
                            .put("volume", volume.wireName)
                            .put("action", action)
                            .put("changed", false)
                            .put("removed_count", 0)
                            .put("revision", current.revision)
                            .toString()
                    }
                    when (
                        val committed = MindVaultRepository.replaceVolumeIfRevision(
                            context = appContext,
                            volume = volume,
                            content = removal.content,
                            expectedRevision = current.revision,
                            trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                            reason = "agent_mind_remove",
                        )
                    ) {
                        is MindWriteResult.Conflict -> conflictJson(volume, committed.snapshot.revision)
                        is MindWriteResult.Success -> JSONObject()
                            .put("ok", true)
                            .put("volume", volume.wireName)
                            .put("action", action)
                            .put("changed", true)
                            .put("removed_count", removal.removedItems.size)
                            .put("revision", committed.snapshot.revision)
                            .toString()
                    }
                }
            }

            else -> errorJson("INVALID_ARGUMENT", "不支持的 action：$action（可选 upsert、add、replace、remove）")
        }
    }

    private fun executeWriteBrief(args: JSONObject): String {
        val rawSlug = args.optString("slug").trim()
        val rawTitle = args.optString("title").trim()
        val rawContent = args.optString("content").trim()
        if (rawContent.isEmpty()) {
            return errorJson("INVALID_ARGUMENT", "研究简报 content 不能为空")
        }
        val slug = MindVaultRepository.sanitizeBriefSlug(rawSlug.ifEmpty { rawTitle })
        val normalizedMarkdown = if (rawTitle.isNotEmpty() && !rawContent.startsWith("#")) {
            "# $rawTitle\n\n$rawContent"
        } else {
            rawContent
        }
        val topicKey = args.optString("topic_key").trim()
        val doc = MindVaultRepository.writeBrief(
            context = appContext,
            slug = slug,
            content = normalizedMarkdown,
            topicKey = topicKey,
        )
        val shouldExport = args.optBoolean("export_to_workspace", false)
        var exported = false
        if (shouldExport) {
            MindVaultRepository.exportBriefToWorkspace(appContext, doc.slug)
            exported = true
        }
        return JSONObject()
            .put("ok", true)
            .put("slug", doc.slug)
            .put("title", doc.title)
            .put("summary", doc.summary)
            .put("revision", doc.revision)
            .put("exported", exported)
            .toString()
    }

    private fun executeForget(args: JSONObject): String {
        val query = args.optString("query").trim()
        val topicKey = args.optString("topic_key").trim().takeIf { it.isNotEmpty() }
        val briefSlug = args.optString("brief_slug").trim().takeIf { it.isNotEmpty() }
        val cleanRapport = args.optBoolean("clean_rapport", false)

        val result = runBlocking(Dispatchers.IO) {
            val forgetOutcome = MindVaultRepository.cascadeForget(
                context = appContext,
                query = query,
                topicKey = topicKey,
                briefSlug = briefSlug,
                cleanRapport = cleanRapport,
            )
            forgetOutcome.dismissedDispatchIds.forEach { id ->
                MindProactiveNotificationManager.cancelNotification(appContext, id)
            }
            forgetOutcome
        }

        val totalRemoved = result.removedMemoryItems + result.removedFocusItems + result.removedRapportItems
        return JSONObject()
            .put("ok", true)
            .put("removed_entries", totalRemoved)
            .put("removed_memory_items", result.removedMemoryItems)
            .put("removed_focus_items", result.removedFocusItems)
            .put("removed_rapport_items", result.removedRapportItems)
            .put("deleted_briefs", result.deletedBriefs)
            .put("dismissed_dispatches", result.dismissedDispatches)
            .put("written_tombstones", result.writtenTombstones)
            .toString()
    }

    private fun toWriteResultJson(
        volume: MindVolume,
        action: String,
        result: MindWriteResult,
    ): String = when (result) {
        is MindWriteResult.Conflict -> conflictJson(volume, result.snapshot.revision)
        is MindWriteResult.Success -> {
            val added = result.addedItems.size
            val removed = result.removedItems.size
            val isReplace = added > 0 && removed > 0
            JSONObject()
                .put("ok", true)
                .put("volume", volume.wireName)
                .put("action", action)
                .put("changed", added > 0 || removed > 0)
                .put("added_count", if (isReplace) 0 else added)
                .put("updated_count", if (isReplace) added else 0)
                .put("removed_count", if (isReplace) 0 else removed)
                .put("revision", result.snapshot.revision)
                .toString()
        }
    }

    private fun conflictJson(volume: MindVolume, latestRevision: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", "MIND_CONFLICT")
            .put("volume", volume.wireName)
            .put("revision", latestRevision)
            .put("message", "${volume.fileName} 已发生变化，请先调用 mind_read 获取最新内容后重试")
            .toString()

    private fun defaultSectionFor(volume: MindVolume): String = when (volume) {
        MindVolume.FOCUS -> MindMarkdownStructuredCodec.FOCUS_SECTION_ACTIVE
        MindVolume.RAPPORT -> MindMarkdownStructuredCodec.RAPPORT_SECTION_BOUNDARIES
        MindVolume.MEMORY -> MindMarkdownStructuredCodec.MEMORY_SECTION_CORE
    }

    private data class ProjectedContent(
        val text: String,
        val truncated: Boolean,
        val matchedCount: Int?,
    )

    private fun filterAndBoundContent(
        rawContent: String,
        query: String,
        maxChars: Int,
    ): ProjectedContent {
        if (query.isEmpty()) {
            val truncated = rawContent.length > maxChars
            val slice = if (truncated) rawContent.take(maxChars) else rawContent
            return ProjectedContent(text = slice, truncated = truncated, matchedCount = null)
        }
        val doc = MindMarkdownStructuredCodec.parse(rawContent)
        val matchedSections = buildList {
            for (section in doc.sections) {
                val sectionMatches = section.title.contains(query, ignoreCase = true)
                val items = if (sectionMatches) {
                    section.items
                } else {
                    section.items.filter { it.text.contains(query, ignoreCase = true) }
                }
                if (items.isNotEmpty()) {
                    add(section to items)
                }
            }
        }
        val matchedCount = matchedSections.sumOf { it.second.size }
        if (matchedCount == 0) {
            // 回退普通行匹配，兼容尚未写成列表项的段落文本。
            val rawLines = rawContent.lines().filter { it.contains(query, ignoreCase = true) }
            val joined = rawLines.joinToString("\n")
            val truncated = joined.length > maxChars
            return ProjectedContent(
                text = if (truncated) joined.take(maxChars) else joined,
                truncated = truncated,
                matchedCount = rawLines.size,
            )
        }
        val rendered = buildString {
            matchedSections.forEachIndexed { idx, (sec, items) ->
                if (idx > 0) append("\n\n")
                if (sec.title.isNotEmpty()) {
                    append("#".repeat(sec.level.coerceIn(1, 2))).append(' ').appendLine(sec.title)
                }
                items.forEach { item ->
                    appendLine(item.rawLines.joinToString("\n"))
                }
            }
        }.trim()
        val truncated = rendered.length > maxChars
        return ProjectedContent(
            text = if (truncated) rendered.take(maxChars) else rendered,
            truncated = truncated,
            matchedCount = matchedCount,
        )
    }

    private fun containsObviousSecret(text: String): Boolean =
        text.isNotEmpty() && OBVIOUS_SECRET_REGEX.containsMatchIn(text)

    private fun errorJson(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private companion object {
        const val MIN_READ_MAX_CHARS = 1_000
        const val DEFAULT_READ_MAX_CHARS = 12_000
        const val MAX_READ_MAX_CHARS = 32_000
        val OBVIOUS_SECRET_REGEX =
            Regex("(?i)\\b(?:sk-[A-Za-z0-9_-]{16,}|ghp_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{20,})\\b")
    }
}
