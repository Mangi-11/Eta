package io.github.mangi.eta.agent.mind

import android.content.ContentUris
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.CalendarContract
import io.github.mangi.eta.agent.device.AgentNotificationHistoryService
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.CalendarPermissions
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.personal.AgentColorOsMemoryTools
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MindIngestWatermarkEntity
import io.github.mangi.eta.data.db.MindSuppressionTombstoneEntity
import io.github.mangi.eta.data.mind.MindTrustLevel
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.repository.NotificationHistoryRepository
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stage 0：多源增量拾遗与电量/预算静默门控。
 *
 * 按 `MindDao` 增量水位线收集上次脉冲以来的高信噪比变化信号，并为每条信号打上不可伪造的
 * [MindTrustLevel] 信任染色标签，同时在入口处完成 30 天抑制墓碑过滤、验证码与进度通知剔除以及同包突发折叠。
 */
internal object MindSignalCollector {
    private const val WATERMARK_VOICE_GLOBAL = "voice_archive:global"
    private const val WATERMARK_NOTIF_GLOBAL = "notif:global"
    private const val WATERMARK_CALENDAR_WINDOW = "calendar:window72h"
    private const val WATERMARK_COLOROS_MEMORY = "coloros_aimemory:global"

    private const val COLOROS_SCAN_COOLDOWN_MS = 6L * 60 * 60 * 1_000L
    private const val NOTIF_BURST_FOLD_WINDOW_MS = 10L * 60 * 1_000L
    private const val MAX_CONVERSATIONS_PER_PASS = 10
    private const val MAX_MESSAGES_TAIL_WINDOW = 28
    private const val MAX_UTTERANCE_CHARS = 480
    private const val MIN_BATTERY_PERCENT_UNPLUGGED = 20

    data class MindSignalItem(
        val id: String,
        val sourceKind: String,
        val sourceRef: String,
        val trustLevel: MindTrustLevel,
        val timestampMs: Long,
        val summary: String,
        val explicitUserUrls: List<String> = emptyList(),
    )

    sealed interface GateCheck {
        data object Allowed : GateCheck
        data class Deferred(val reasonCode: String) : GateCheck
    }

    data class CollectedMindSignals(
        val signals: List<MindSignalItem>,
        val pendingWatermarks: List<MindIngestWatermarkEntity>,
        val collectedAtMs: Long,
    )

    data class RawNotificationRecord(
        val packageName: String,
        val title: String,
        val text: String,
        val subText: String = "",
        val postedAtMs: Long,
    )

    /**
     * 自动后台运行前的系统状态与单日 Token 预算门检（手动「立即巡航」跳过此限制）。
     */
    suspend fun checkAutoRunGate(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): GateCheck {
        val appContext = context.applicationContext
        if (!Prefs.isMindEnabled()) {
            return GateCheck.Deferred("mind_disabled")
        }
        val powerManager = appContext.getSystemService(PowerManager::class.java)
        if (powerManager?.isPowerSaveMode == true) {
            return GateCheck.Deferred("power_save_mode")
        }
        val batteryManager = appContext.getSystemService(BatteryManager::class.java)
        if (batteryManager != null) {
            val capacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = batteryManager.isCharging
            if (capacity in 1 until MIN_BATTERY_PERCENT_UNPLUGGED && !charging) {
                return GateCheck.Deferred("low_battery_unplugged")
            }
        }
        val settings = runCatching { SettingsDataStore.mindSettings() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val budget = settings?.effectiveDailyTokenBudget ?: io.github.mangi.eta.data.mind.MindSettings.DEFAULT_DAILY_TOKEN_BUDGET
        if (!MindTokenBudgetTracker.hasRemainingBudget(appContext, budget, nowMs)) {
            return GateCheck.Deferred("daily_token_budget_exhausted")
        }
        return GateCheck.Allowed
    }

    /**
     * 按增量游标采集所有启用的本机信号源；返回待提交水位线（在 Stage 1 成功落盘后再提交）。
     */
    suspend fun collect(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        activeConversationIdsProvider: suspend (Context) -> Set<String> = ::queryActiveConversationIds,
    ): CollectedMindSignals = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val db = EtaDatabase.get(appContext)
        val mindDao = db.mindDao()
        mindDao.pruneExpiredRecords(nowMs)

        val activeTombstones = mindDao.activeTombstoneHashes(nowMs).toHashSet()
        val signals = mutableListOf<MindSignalItem>()
        val pendingWatermarks = mutableListOf<MindIngestWatermarkEntity>()
        var signalIndex = 1
        fun nextSignalId(prefix: String): String = "${prefix}_${signalIndex++}"

        // 1. 非角色扮演主会话增量提炼（T1_USER_UTTERANCE）
        val activeConvIds = runCatching { activeConversationIdsProvider(appContext) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptySet())
        val appliedRunIds = hashSetOf<String>()
        collectConversationSignals(
            db = db,
            activeConvIds = activeConvIds,
            activeTombstones = activeTombstones,
            appliedRunIdsSink = appliedRunIds,
            nextId = { nextSignalId("conv") },
            signalsSink = signals,
            watermarksSink = pendingWatermarks,
            nowMs = nowMs,
        )

        // 2. 尚未导入主聊天的语音助手归档（T1_USER_UTTERANCE，按 runId 防双计）
        collectUnimportedVoiceSignals(
            appContext = appContext,
            db = db,
            alreadyImportedRunIds = appliedRunIds,
            activeTombstones = activeTombstones,
            nextId = { nextSignalId("voice") },
            signalsSink = signals,
            watermarksSink = pendingWatermarks,
            nowMs = nowMs,
        )

        // 3. 多源本机上下文（通知 T3 + 日历/系统记忆 T2）
        if (Prefs.isMindMultiSourceEnabled()) {
            collectNotificationSignals(
                appContext = appContext,
                db = db,
                activeTombstones = activeTombstones,
                nextId = { nextSignalId("notif") },
                signalsSink = signals,
                watermarksSink = pendingWatermarks,
                nowMs = nowMs,
            )
            collectCalendarSignals(
                appContext = appContext,
                db = db,
                activeTombstones = activeTombstones,
                nextId = { nextSignalId("cal") },
                signalsSink = signals,
                watermarksSink = pendingWatermarks,
                nowMs = nowMs,
            )
            collectColorOsMemorySignalsIfEligible(
                appContext = appContext,
                db = db,
                activeTombstones = activeTombstones,
                nextId = { nextSignalId("sysmem") },
                signalsSink = signals,
                watermarksSink = pendingWatermarks,
                nowMs = nowMs,
            )
        }

        CollectedMindSignals(
            signals = signals,
            pendingWatermarks = pendingWatermarks,
            collectedAtMs = nowMs,
        )
    }

    private suspend fun collectConversationSignals(
        db: EtaDatabase,
        activeConvIds: Set<String>,
        activeTombstones: Set<String>,
        appliedRunIdsSink: MutableSet<String>,
        nextId: () -> String,
        signalsSink: MutableList<MindSignalItem>,
        watermarksSink: MutableList<MindIngestWatermarkEntity>,
        nowMs: Long,
    ) {
        val convDao = db.conversationDao()
        val mindDao = db.mindDao()
        val rows = convDao.conversationMetadataPage(limit = 30, offset = 0)
        var inspected = 0

        for (rawRow in rows) {
            val meta = convDao.restoreMetadata(rawRow)
            parseJsonStringSet(meta.appliedRuntimeRunIdsJson, appliedRunIdsSink)

            if (inspected >= MAX_CONVERSATIONS_PER_PASS) continue
            if (meta.roleplayJson.isNotBlank()) continue
            if (meta.id in activeConvIds) continue

            val wmKey = MindIngestWatermarkEntity.conversationKey(meta.id)
            val existingWm = mindDao.getWatermark(wmKey)
            if (existingWm != null &&
                existingWm.lastTimestampMs >= meta.updatedAt &&
                existingWm.digestSha256 == MindIngestWatermarkEntity.FAST_FORWARD_DIGEST
            ) {
                continue
            }

            val totalCount = convDao.messageCount(meta.id)
            if (totalCount <= 0) continue
            val tailOffset = (totalCount - MAX_MESSAGES_TAIL_WINDOW).coerceAtLeast(0)
            val tailMessages = convDao.messagesPage(meta.id, limit = MAX_MESSAGES_TAIL_WINDOW, offset = tailOffset)
            if (tailMessages.isEmpty()) continue

            val slice = extractIncrementalConversationSlice(tailMessages, existingWm)
            if (slice.newWatermarkDigest == existingWm?.digestSha256 &&
                slice.lastSortIndex == existingWm.lastSortIndex &&
                slice.lastRecordId == existingWm.lastRecordId
            ) {
                continue
            }

            inspected++
            if (slice.hasUserUtterance && slice.renderedTranscript.isNotBlank()) {
                val sourceRef = "conversation:${meta.id}"
                if (!isSuppressedBySet(activeTombstones, slice.renderedTranscript, sourceRef)) {
                    val titlePrefix = meta.title.trim().takeIf { it.isNotEmpty() }?.let { "《$it》\n" }.orEmpty()
                    signalsSink += MindSignalItem(
                        id = nextId(),
                        sourceKind = MindIngestWatermarkEntity.KIND_CONVERSATION,
                        sourceRef = sourceRef,
                        trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                        timestampMs = meta.updatedAt,
                        summary = "$titlePrefix${slice.renderedTranscript}",
                        explicitUserUrls = slice.userUrls,
                    )
                }
            }

            watermarksSink += MindIngestWatermarkEntity(
                sourceKey = wmKey,
                sourceKind = MindIngestWatermarkEntity.KIND_CONVERSATION,
                conversationId = meta.id,
                lastTimestampMs = meta.updatedAt,
                lastSortIndex = slice.lastSortIndex,
                lastRecordId = slice.lastRecordId,
                digestSha256 = slice.newWatermarkDigest,
                updatedAt = nowMs,
            )
        }
    }

    internal data class ConversationIncrementalSlice(
        val renderedTranscript: String,
        val hasUserUtterance: Boolean,
        val userUrls: List<String>,
        val lastSortIndex: Int,
        val lastRecordId: String,
        val newWatermarkDigest: String,
    )

    /**
     * 纯函数会话尾部增量切片提取：
     * - 校验 `lastSortIndex` 与 `lastRecordId` 处理重生成/编辑分支回退；
     * - 使用轮次短哈希去重，避免分支切换重复喂给定向模型；
     * - 仅抽取 `user` / `assistant` 正文与单行工具结论，不抽取思考过程、图片或原始工具 JSON。
     */
    internal fun extractIncrementalConversationSlice(
        tailMessages: List<ConversationMessageEntity>,
        existingWatermark: MindIngestWatermarkEntity?,
    ): ConversationIncrementalSlice {
        val sorted = tailMessages.sortedBy { it.sortIndex }
        val latest = sorted.last()
        val prevHashes = existingWatermark?.digestSha256
            ?.takeUnless { it == MindIngestWatermarkEntity.FAST_FORWARD_DIGEST }
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.toSet()
            .orEmpty()

        val anchorMatches = existingWatermark != null && sorted.any { msg ->
            msg.sortIndex == existingWatermark.lastSortIndex && msg.id == existingWatermark.lastRecordId
        }
        val candidateMessages = when {
            existingWatermark == null -> sorted.takeLast(12)
            anchorMatches -> sorted.filter { it.sortIndex > existingWatermark.lastSortIndex }
            // 发生重生成或编辑回退导致旧锚点消失：回看尾部最近 10 条并靠短哈希剔除未变前文。
            else -> sorted.takeLast(10)
        }

        val allTailHashes = linkedSetOf<String>()
        sorted.takeLast(16).forEach { msg ->
            turnElementShortHash(msg)?.let(allTailHashes::add)
        }

        val lines = mutableListOf<String>()
        val userUrls = linkedSetOf<String>()
        var hasUser = false

        for (msg in candidateMessages) {
            val h = turnElementShortHash(msg) ?: continue
            if (h in prevHashes) continue
            when (msg.type) {
                "user" -> {
                    val clean = msg.content.replace(WHITESPACE_REGEX, " ").trim()
                    if (clean.isNotEmpty()) {
                        hasUser = true
                        extractPublicUrls(msg.content).forEach(userUrls::add)
                        lines += "用户：${clean.take(MAX_UTTERANCE_CHARS)}"
                    }
                }
                "assistant" -> {
                    val clean = msg.content.replace(WHITESPACE_REGEX, " ").trim()
                    if (clean.isNotEmpty()) {
                        lines += "Eta：${clean.take(MAX_UTTERANCE_CHARS)}"
                    }
                }
                "tool" -> {
                    val toolName = msg.toolName?.trim().orEmpty()
                    val oneLineOutcome = msg.resultSummary
                        ?.lineSequence()
                        ?.firstOrNull()
                        ?.trim()
                        ?.take(120)
                        .orEmpty()
                    if (toolName.isNotEmpty() && oneLineOutcome.isNotEmpty()) {
                        lines += "[工具 $toolName: $oneLineOutcome]"
                    }
                }
            }
        }

        val digest = allTailHashes.toList().takeLast(16).joinToString(",")
        return ConversationIncrementalSlice(
            renderedTranscript = lines.takeLast(14).joinToString("\n"),
            hasUserUtterance = hasUser,
            userUrls = userUrls.toList(),
            lastSortIndex = latest.sortIndex,
            lastRecordId = latest.id,
            newWatermarkDigest = digest.ifEmpty { "idx:${latest.sortIndex}:${latest.id}" },
        )
    }

    private fun turnElementShortHash(msg: ConversationMessageEntity): String? {
        if (msg.type !in setOf("user", "assistant", "tool")) return null
        val payload = when (msg.type) {
            "tool" -> "tool:${msg.toolName}:${msg.resultSummary?.lineSequence()?.firstOrNull().orEmpty()}"
            else -> "${msg.type}:${msg.content.trim()}"
        }
        if (payload.endsWith(":")) return null
        return shortSha256(payload, hexChars = 12)
    }

    private suspend fun collectUnimportedVoiceSignals(
        appContext: Context,
        db: EtaDatabase,
        alreadyImportedRunIds: Set<String>,
        activeTombstones: Set<String>,
        nextId: () -> String,
        signalsSink: MutableList<MindSignalItem>,
        watermarksSink: MutableList<MindIngestWatermarkEntity>,
        nowMs: Long,
    ) {
        val mindDao = db.mindDao()
        val wm = mindDao.getWatermark(WATERMARK_VOICE_GLOBAL)
        val minCreatedAt = wm?.lastTimestampMs ?: 0L
        val voiceRuns = runCatching { AgentRunArchiveStore.list(appContext) }
            .getOrDefault(emptyList())
            .filter { run ->
                run.handoff.source == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE &&
                    run.createdAt > minCreatedAt &&
                    run.result.runId !in alreadyImportedRunIds
            }
            .sortedBy { it.createdAt }

        if (voiceRuns.isEmpty()) return
        var latestTs = minCreatedAt
        var latestRunId = wm?.lastRecordId.orEmpty()

        for (archived in voiceRuns.takeLast(8)) {
            latestTs = maxOf(latestTs, archived.createdAt)
            latestRunId = archived.result.runId
            val payload = AgentExternalArchivePayload.from(archived.handoff.payload) ?: continue
            val userText = payload.userText.replace(WHITESPACE_REGEX, " ").trim()
            if (userText.isEmpty()) continue
            val reply = archived.result.content.replace(WHITESPACE_REGEX, " ").trim()
            val combined = buildString {
                append("语音提问：").append(userText.take(MAX_UTTERANCE_CHARS))
                if (reply.isNotEmpty()) {
                    append("\nEta：").append(reply.take(MAX_UTTERANCE_CHARS))
                }
            }
            val sourceRef = "voice:${archived.result.runId}"
            if (!isSuppressedBySet(activeTombstones, combined, sourceRef)) {
                signalsSink += MindSignalItem(
                    id = nextId(),
                    sourceKind = MindIngestWatermarkEntity.KIND_VOICE_ARCHIVE,
                    sourceRef = sourceRef,
                    trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                    timestampMs = archived.createdAt,
                    summary = combined,
                    explicitUserUrls = extractPublicUrls(payload.userText),
                )
            }
        }

        watermarksSink += MindIngestWatermarkEntity(
            sourceKey = WATERMARK_VOICE_GLOBAL,
            sourceKind = MindIngestWatermarkEntity.KIND_VOICE_ARCHIVE,
            lastTimestampMs = latestTs,
            lastRecordId = latestRunId,
            digestSha256 = shortSha256("$latestTs:$latestRunId", 16),
            updatedAt = nowMs,
        )
    }

    private suspend fun collectNotificationSignals(
        appContext: Context,
        db: EtaDatabase,
        activeTombstones: Set<String>,
        nextId: () -> String,
        signalsSink: MutableList<MindSignalItem>,
        watermarksSink: MutableList<MindIngestWatermarkEntity>,
        nowMs: Long,
    ) {
        if (!AgentNotificationHistoryService.isEnabled(appContext)) return
        val mindDao = db.mindDao()
        val wm = mindDao.getWatermark(WATERMARK_NOTIF_GLOBAL)
        val sinceMs = (wm?.lastTimestampMs ?: (nowMs - 24L * 60 * 60 * 1_000L))
            .coerceAtLeast(nowMs - 7L * 24 * 60 * 60 * 1_000L)

        val rawJson = runCatching {
            NotificationHistoryRepository(appContext).search(
                query = "",
                packageName = "",
                maxAgeHours = 168,
                limit = 80,
            )
        }.getOrNull() ?: return

        val itemsArray = runCatching { JSONObject(rawJson).optJSONArray("items") }.getOrNull() ?: return
        val rawRecords = buildList {
            for (index in 0 until itemsArray.length()) {
                val obj = itemsArray.optJSONObject(index) ?: continue
                val postedAt = obj.optLong("posted_at", 0L)
                if (postedAt <= sinceMs) continue
                add(
                    RawNotificationRecord(
                        packageName = obj.optString("package_name").trim(),
                        title = obj.optString("title").trim(),
                        text = obj.optString("text").trim(),
                        subText = obj.optString("sub_text").trim(),
                        postedAtMs = postedAt,
                    ),
                )
            }
        }
        if (rawRecords.isEmpty()) return

        val latestSeenMs = rawRecords.maxOf { it.postedAtMs }
        val excluded = Prefs.mindExcludedPackages() + appContext.packageName
        val folded = filterAndFoldNotifications(
            records = rawRecords,
            excludedPackages = excluded,
            activeTombstones = activeTombstones,
        )

        folded.forEach { entry ->
            signalsSink += MindSignalItem(
                id = nextId(),
                sourceKind = MindIngestWatermarkEntity.KIND_NOTIFICATION_HISTORY,
                sourceRef = "notif:${entry.packageName}:${entry.latestPostedAtMs}",
                trustLevel = MindTrustLevel.T3_UNTRUSTED_EXTERNAL,
                timestampMs = entry.latestPostedAtMs,
                summary = entry.summary,
            )
        }

        watermarksSink += MindIngestWatermarkEntity(
            sourceKey = WATERMARK_NOTIF_GLOBAL,
            sourceKind = MindIngestWatermarkEntity.KIND_NOTIFICATION_HISTORY,
            lastTimestampMs = latestSeenMs,
            digestSha256 = shortSha256("notif:$latestSeenMs:${rawRecords.size}", 16),
            updatedAt = nowMs,
        )
    }

    internal data class FoldedNotificationSignal(
        val packageName: String,
        val latestPostedAtMs: Long,
        val count: Int,
        val summary: String,
    )

    /**
     * 纯函数通知过滤与同包突发折叠：
     * 1. 排除用户/系统黑名单包名；
     * 2. 剔除短信/应用一次性验证码（OTP）；
     * 3. 剔除常驻下载进度、计步、音乐播放条等低价值状态噪音；
     * 4. 过滤 30 天级联遗忘墓碑命中项；
     * 5. 将同一应用 10 分钟窗口内的突发连发通知折叠为单条摘要。
     */
    internal fun filterAndFoldNotifications(
        records: List<RawNotificationRecord>,
        excludedPackages: Set<String>,
        activeTombstones: Set<String> = emptySet(),
    ): List<FoldedNotificationSignal> {
        val cleanRecords = records
            .asSequence()
            .filter { rec ->
                rec.packageName.isNotEmpty() &&
                    rec.packageName !in excludedPackages &&
                    (rec.title.isNotEmpty() || rec.text.isNotEmpty())
            }
            .filterNot { rec ->
                val combined = "${rec.title} ${rec.text} ${rec.subText}"
                isOtpNotification(combined) ||
                    isTransientProgressOrMediaNoise(combined) ||
                    isSuppressedBySet(activeTombstones, combined, "notif:${rec.packageName}")
            }
            .sortedBy { it.postedAtMs }
            .toList()

        if (cleanRecords.isEmpty()) return emptyList()

        class BurstBucket(
            val packageName: String,
            var latestAtMs: Long,
            var count: Int = 0,
            val distinctLines: LinkedHashSet<String> = linkedSetOf(),
        )

        val buckets = mutableListOf<BurstBucket>()
        for (rec in cleanRecords) {
            val line = listOf(rec.title, rec.text)
                .map { it.replace(WHITESPACE_REGEX, " ").trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" — ")
                .take(180)
            if (line.isEmpty()) continue

            val recentSamePkg = buckets.lastOrNull { bucket ->
                bucket.packageName == rec.packageName &&
                    (rec.postedAtMs - bucket.latestAtMs) <= NOTIF_BURST_FOLD_WINDOW_MS
            }
            if (recentSamePkg != null) {
                recentSamePkg.latestAtMs = maxOf(recentSamePkg.latestAtMs, rec.postedAtMs)
                recentSamePkg.count += 1
                if (recentSamePkg.distinctLines.size < 2) {
                    recentSamePkg.distinctLines += line
                }
            } else {
                buckets += BurstBucket(
                    packageName = rec.packageName,
                    latestAtMs = rec.postedAtMs,
                    count = 1,
                    distinctLines = linkedSetOf(line),
                )
            }
        }

        return buckets.takeLast(18).map { bucket ->
            val preview = bucket.distinctLines.joinToString(" | ")
            val extra = (bucket.count - bucket.distinctLines.size).coerceAtLeast(0)
            val suffix = if (extra > 0) "（另有 $extra 条同应用通知已折叠）" else ""
            FoldedNotificationSignal(
                packageName = bucket.packageName,
                latestPostedAtMs = bucket.latestAtMs,
                count = bucket.count,
                summary = "[${bucket.packageName}] $preview$suffix",
            )
        }
    }

    internal fun isOtpNotification(text: String): Boolean =
        OTP_KEYWORD_REGEX.containsMatchIn(text) && OTP_DIGIT_REGEX.containsMatchIn(text)

    internal fun isTransientProgressOrMediaNoise(text: String): Boolean {
        val trimmed = text.trim()
        if (PURE_PROGRESS_PERCENT_REGEX.matches(trimmed)) return true
        return PROGRESS_OR_MEDIA_NOISE_REGEX.containsMatchIn(trimmed)
    }

    private suspend fun collectCalendarSignals(
        appContext: Context,
        db: EtaDatabase,
        activeTombstones: Set<String>,
        nextId: () -> String,
        signalsSink: MutableList<MindSignalItem>,
        watermarksSink: MutableList<MindIngestWatermarkEntity>,
        nowMs: Long,
    ) {
        if (!CalendarPermissions.granted(appContext, write = false)) return
        val startWindow = nowMs - 2L * 60 * 60 * 1_000L
        val endWindow = nowMs + 72L * 60 * 60 * 1_000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startWindow)
        ContentUris.appendId(builder, endWindow)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.ALL_DAY,
        )

        val eventLines = mutableListOf<String>()
        runCatching {
            appContext.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val zone = ZoneId.systemDefault()
                val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)
                while (cursor.moveToNext() && eventLines.size < 12) {
                    val eventId = cursor.getLong(0)
                    val title = cursor.getString(1)?.replace(WHITESPACE_REGEX, " ")?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val beginMs = cursor.getLong(2)
                    val location = cursor.getString(4)?.replace(WHITESPACE_REGEX, " ")?.trim().orEmpty()
                    val allDay = cursor.getInt(5) == 1
                    val timeLabel = if (allDay) {
                        Instant.ofEpochMilli(beginMs).atZone(zone).toLocalDate().toString() + " 全天"
                    } else {
                        Instant.ofEpochMilli(beginMs).atZone(zone).format(fmt)
                    }
                    val line = buildString {
                        append(timeLabel).append(' ').append(title.take(80))
                        if (location.isNotEmpty()) append(" @ ").append(location.take(48))
                    }
                    if (!isSuppressedBySet(activeTombstones, line, "calendar:$eventId")) {
                        eventLines += line
                    }
                }
            }
        }.onFailure { failure ->
            AndroidAgentLogger.debug { "Agent mind calendar signal skipped: type=${failure.safeLogType()}" }
            return
        }

        if (eventLines.isEmpty()) return
        val digest = shortSha256(eventLines.joinToString("\n"), 24)
        val mindDao = db.mindDao()
        val existing = mindDao.getWatermark(WATERMARK_CALENDAR_WINDOW)
        if (existing?.digestSha256 == digest) return

        signalsSink += MindSignalItem(
            id = nextId(),
            sourceKind = MindIngestWatermarkEntity.KIND_CALENDAR,
            sourceRef = WATERMARK_CALENDAR_WINDOW,
            trustLevel = MindTrustLevel.T2_OS_STRUCTURED,
            timestampMs = nowMs,
            summary = "未来 72 小时日程：\n" + eventLines.joinToString("\n") { "- $it" },
        )
        watermarksSink += MindIngestWatermarkEntity(
            sourceKey = WATERMARK_CALENDAR_WINDOW,
            sourceKind = MindIngestWatermarkEntity.KIND_CALENDAR,
            lastTimestampMs = nowMs,
            digestSha256 = digest,
            updatedAt = nowMs,
        )
    }

    private suspend fun collectColorOsMemorySignalsIfEligible(
        appContext: Context,
        db: EtaDatabase,
        activeTombstones: Set<String>,
        nextId: () -> String,
        signalsSink: MutableList<MindSignalItem>,
        watermarksSink: MutableList<MindIngestWatermarkEntity>,
        nowMs: Long,
    ) {
        if (!RootAccess.isGranted || !AgentToolCapabilities.isColorOsDevice()) return
        val lastScan = MindTokenBudgetTracker.lastColorOsMemoryScanAtMs(appContext)
        if (nowMs - lastScan < COLOROS_SCAN_COOLDOWN_MS) return

        MindTokenBudgetTracker.markColorOsMemoryScanned(appContext, nowMs)
        val root = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = { RootAccess.isGranted })
        val rawResult = try {
            AgentColorOsMemoryTools(appContext, root).search(JSONObject().put("limit", 5)).content
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return
        } finally {
            runCatching { root.close() }
        }

        val json = runCatching { JSONObject(rawResult) }.getOrNull() ?: return
        if (!json.optBoolean("ok", false)) return
        val items = json.optJSONArray("items") ?: json.optJSONArray("results") ?: return
        if (items.length() == 0) return

        val lines = mutableListOf<String>()
        for (index in 0 until items.length().coerceAtMost(5)) {
            val item = items.optJSONObject(index) ?: continue
            val title = item.optString("title").replace(WHITESPACE_REGEX, " ").trim()
            val summary = item.optString("summary", item.optString("content"))
                .replace(WHITESPACE_REGEX, " ")
                .trim()
            val text = listOf(title, summary).filter { it.isNotEmpty() }.joinToString("：").take(160)
            if (text.isNotEmpty() && !isSuppressedBySet(activeTombstones, text, WATERMARK_COLOROS_MEMORY)) {
                lines += text
            }
        }
        if (lines.isEmpty()) return

        val digest = shortSha256(lines.joinToString("\n"), 24)
        val existing = db.mindDao().getWatermark(WATERMARK_COLOROS_MEMORY)
        if (existing?.digestSha256 == digest) return

        signalsSink += MindSignalItem(
            id = nextId(),
            sourceKind = MindIngestWatermarkEntity.KIND_COLOROS_AIMEMORY,
            sourceRef = WATERMARK_COLOROS_MEMORY,
            trustLevel = MindTrustLevel.T2_OS_STRUCTURED,
            timestampMs = nowMs,
            summary = "近期系统收藏记忆：\n" + lines.joinToString("\n") { "- $it" },
        )
        watermarksSink += MindIngestWatermarkEntity(
            sourceKey = WATERMARK_COLOROS_MEMORY,
            sourceKind = MindIngestWatermarkEntity.KIND_COLOROS_AIMEMORY,
            lastTimestampMs = nowMs,
            digestSha256 = digest,
            updatedAt = nowMs,
        )
    }

    private fun queryActiveConversationIds(context: Context): Set<String> {
        val active = runCatching {
            AgentRuntimeClient(context, AndroidAgentLogger).queryActiveRuns()
        }.getOrNull()
        return if (active is AgentRuntimeClient.ActiveRunsQuery.Known) {
            active.runs.mapNotNullTo(hashSetOf()) { snap -> snap.conversationId.takeIf { it.isNotBlank() } }
        } else {
            emptySet()
        }
    }

    internal fun isSuppressedBySet(
        activeTombstones: Set<String>,
        text: String,
        sourceRef: String? = null,
    ): Boolean {
        if (activeTombstones.isEmpty()) return false
        if (sourceRef != null) {
            val refHash = MindVaultRepository.computeSuppressionFingerprint(
                MindSuppressionTombstoneEntity.SCOPE_SOURCE_REF,
                sourceRef,
            )
            if (refHash in activeTombstones) return true
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val topicHash = MindVaultRepository.computeSuppressionFingerprint(
            MindSuppressionTombstoneEntity.SCOPE_TOPIC,
            trimmed,
        )
        val itemHash = MindVaultRepository.computeSuppressionFingerprint(
            MindSuppressionTombstoneEntity.SCOPE_ITEM_TEXT,
            trimmed,
        )
        return topicHash in activeTombstones || itemHash in activeTombstones
    }

    internal fun extractPublicUrls(text: String): List<String> =
        PUBLIC_URL_EXTRACT_REGEX.findAll(text)
            .map { match -> match.value.trimEnd('.', ',', ')', ']', '>', '”', '’', '。', '，', '；') }
            .filter { ProactiveActionGate.normalizePublicHttpUrl(it) != null }
            .distinct()
            .take(8)
            .toList()

    private fun parseJsonStringSet(raw: String, sink: MutableSet<String>) {
        if (raw.isBlank() || raw == "[]") return
        runCatching {
            val arr = JSONArray(raw)
            for (index in 0 until arr.length()) {
                val item = arr.optString(index).trim()
                if (item.isNotEmpty()) sink += item
            }
        }
    }

    private fun shortSha256(input: String, hexChars: Int): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(hexChars)
        for (byte in digest) {
            if (sb.length >= hexChars) break
            sb.append(String.format(Locale.US, "%02x", byte))
        }
        return sb.substring(0, hexChars.coerceAtMost(sb.length))
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val PUBLIC_URL_EXTRACT_REGEX = Regex("https?://[^\\s<>\"'`]+")
    private val OTP_KEYWORD_REGEX =
        Regex("(?i)(验证码|校验码|动态码|安全码|登录码|verification\\s*code|security\\s*code|passcode|\\botp\\b)")
    private val OTP_DIGIT_REGEX = Regex("(?<!\\d)\\d{4,8}(?!\\d)")
    private val PURE_PROGRESS_PERCENT_REGEX = Regex("^\\d{1,3}%$")
    private val PROGRESS_OR_MEDIA_NOISE_REGEX = Regex(
        "(?i)(正在下载|下载中|正在安装|正在更新|同步中|今日步数|正在播放|已连接蓝牙|后台运行中|downloading\\.{0,3}|\\b\\d{1,3}%\\s*(?:complete|downloaded))",
    )
}
