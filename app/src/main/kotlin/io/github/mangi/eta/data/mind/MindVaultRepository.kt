package io.github.mangi.eta.data.mind

import android.content.Context
import android.util.AtomicFile
import io.github.mangi.eta.agent.terminal.TerminalPrivateStorage
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MindSuppressionTombstoneEntity
import io.github.mangi.eta.data.repository.AgentMemoryException
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.AgentMemoryWriteResult
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 透明个人心智书房仓库。
 *
 * 统一托管：
 * - 三卷核心透明文档：`MEMORY.md`（委托 [AgentMemoryRepository]）、`filesDir/mind/FOCUS.md`、`filesDir/mind/RAPPORT.md`；
 * - 后台自主调研简报夹：`filesDir/mind/briefs/<slug>.md`（严格校验 slug 与规范路径，并支持一键导出至用户工作区 `briefs/`）；
 * - 每卷最近 10 版环形快照：`filesDir/mind/.history/<volume>/` 及一键无损回滚；
 * - 级联彻底遗忘：单次同步清洗匹配条目、关闭关联未读主动来信、写入 30 天 TTL 无明文 SHA-256 抑制墓碑。
 */
internal object MindVaultRepository {
    const val MAX_HISTORY_VERSIONS = 10
    const val MAX_BRIEF_BYTES = 64 * 1024
    const val MAX_BRIEFS_COUNT = 64
    const val TOMBSTONE_TTL_MS = 30L * 24 * 60 * 60 * 1_000L

    private const val MIND_DIR_NAME = "mind"
    private const val BRIEFS_DIR_NAME = "briefs"
    private const val HISTORY_DIR_NAME = ".history"
    private const val WORKSPACE_BRIEFS_DIR_NAME = "briefs"
    private const val TOMBSTONE_HASH_SALT = "eta-mind-tombstone:v1"

    private val SLUG_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
    private val SNAPSHOT_ID_REGEX = Regex("^[0-9]{1,19}_[0-9]{1,9}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val NON_SLUG_CHARS = Regex("[^a-z0-9_-]+")

    private val vaultLock = Any()
    private val historySeq = AtomicLong(0L)
    private val metaJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _pulseRunState = MutableStateFlow<MindPulseRunState>(MindPulseRunState.Idle)
    val pulseRunState: StateFlow<MindPulseRunState> = _pulseRunState.asStateFlow()

    fun updatePulseRunState(state: MindPulseRunState) {
        _pulseRunState.value = state
    }

    // ── 三卷透明认知文档（MEMORY / FOCUS / RAPPORT） ──────────────────────────

    fun snapshot(context: Context, volume: MindVolume): MindVolumeSnapshot = synchronized(vaultLock) {
        snapshotLocked(context.applicationContext, volume)
    }

    fun replaceVolumeIfRevision(
        context: Context,
        volume: MindVolume,
        content: String,
        expectedRevision: String,
        trustLevel: MindTrustLevel = MindTrustLevel.T0_USER_DIRECT,
        reason: String = "manual_edit",
    ): MindWriteResult = synchronized(vaultLock) {
        ensureTrustAllowed(volume, trustLevel)
        val appContext = context.applicationContext
        val current = snapshotLocked(appContext, volume)
        if (current.revision != expectedRevision) {
            return@synchronized MindWriteResult.Conflict(current)
        }
        if (current.content == content && !current.isDefaultSkeleton) {
            return@synchronized MindWriteResult.Success(current)
        }
        val written = commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = content,
            expectedMemoryRevision = expectedRevision.takeIf { volume == MindVolume.MEMORY },
            reason = reason,
        )
        written
    }

    /**
     * 向指定卷的 `## 章节` 受控合入或原位取代单条记录，保留全部用户自定义排版。
     */
    fun upsertSectionItem(
        context: Context,
        volume: MindVolume,
        sectionTitle: String,
        itemText: String,
        replaceMatching: String? = null,
        headingLevel: Int = 2,
        expectedRevision: String? = null,
        trustLevel: MindTrustLevel = MindTrustLevel.T1_USER_UTTERANCE,
        reason: String = "section_upsert",
    ): MindWriteResult = synchronized(vaultLock) {
        ensureTrustAllowed(volume, trustLevel)
        val appContext = context.applicationContext
        val current = snapshotLocked(appContext, volume)
        if (expectedRevision != null && current.revision != expectedRevision) {
            return@synchronized MindWriteResult.Conflict(current)
        }
        val patch = MindMarkdownStructuredCodec.upsertSectionItem(
            markdown = current.content,
            sectionTitle = sectionTitle,
            newItemText = itemText,
            replaceMatching = replaceMatching,
            headingLevel = headingLevel,
            createSectionIfMissing = true,
        )
        if (!patch.changed) {
            return@synchronized MindWriteResult.Success(current)
        }
        val committed = commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = patch.content,
            expectedMemoryRevision = current.revision.takeIf { volume == MindVolume.MEMORY },
            reason = reason,
        )
        when (committed) {
            is MindWriteResult.Success -> committed.copy(
                addedItems = listOfNotNull(patch.addedItem),
                removedItems = listOfNotNull(patch.replacedItem),
            )
            is MindWriteResult.Conflict -> committed
        }
    }

    /**
     * 按行号区间与原文校验删除单条列表记录（供结构化条目左滑删除使用）。
     */
    fun deleteSectionItem(
        context: Context,
        volume: MindVolume,
        startLine: Int,
        endLine: Int = startLine,
        expectedText: String? = null,
        expectedRevision: String? = null,
        trustLevel: MindTrustLevel = MindTrustLevel.T0_USER_DIRECT,
        reason: String = "delete_item",
    ): MindWriteResult = synchronized(vaultLock) {
        ensureTrustAllowed(volume, trustLevel)
        val appContext = context.applicationContext
        val current = snapshotLocked(appContext, volume)
        if (expectedRevision != null && current.revision != expectedRevision) {
            return@synchronized MindWriteResult.Conflict(current)
        }
        val updatedContent = MindMarkdownStructuredCodec.deleteItem(
            markdown = current.content,
            startLine = startLine,
            endLine = endLine,
            expectedText = expectedText,
            pruneEmptySubSectionHeading = volume == MindVolume.MEMORY,
        )
        val removed = expectedText?.trim()?.takeIf { it.isNotEmpty() }
            ?: current.content.replace("\r\n", "\n").replace('\r', '\n')
                .split('\n').subList(startLine - 1, endLine).joinToString("\n").trim()
        val committed = commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = updatedContent,
            expectedMemoryRevision = current.revision.takeIf { volume == MindVolume.MEMORY },
            reason = reason,
        )
        when (committed) {
            is MindWriteResult.Success -> committed.copy(removedItems = listOfNotNull(removed.takeIf { it.isNotEmpty() }))
            is MindWriteResult.Conflict -> committed
        }
    }

    /**
     * 按行号区间与原文校验内联修改单条列表记录。
     */
    fun replaceSectionItem(
        context: Context,
        volume: MindVolume,
        startLine: Int,
        endLine: Int = startLine,
        expectedText: String? = null,
        newItemText: String,
        isBullet: Boolean = true,
        expectedRevision: String? = null,
        trustLevel: MindTrustLevel = MindTrustLevel.T0_USER_DIRECT,
        reason: String = "replace_item",
    ): MindWriteResult = synchronized(vaultLock) {
        ensureTrustAllowed(volume, trustLevel)
        val appContext = context.applicationContext
        val current = snapshotLocked(appContext, volume)
        if (expectedRevision != null && current.revision != expectedRevision) {
            return@synchronized MindWriteResult.Conflict(current)
        }
        val updatedContent = MindMarkdownStructuredCodec.replaceItem(
            markdown = current.content,
            startLine = startLine,
            endLine = endLine,
            expectedText = expectedText,
            newItemText = newItemText,
            isBullet = isBullet,
        )
        val committed = commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = updatedContent,
            expectedMemoryRevision = current.revision.takeIf { volume == MindVolume.MEMORY },
            reason = reason,
        )
        when (committed) {
            is MindWriteResult.Success -> committed.copy(
                addedItems = listOfNotNull(newItemText.trim().takeIf { it.isNotEmpty() }),
                removedItems = listOfNotNull(expectedText?.trim()?.takeIf { it.isNotEmpty() }),
            )
            is MindWriteResult.Conflict -> committed
        }
    }

    // ── 最近 10 版环形快照与一键回滚（filesDir/mind/.history/<volume>/） ──────

    fun listHistory(context: Context, volume: MindVolume): List<MindHistoryEntry> = synchronized(vaultLock) {
        listHistoryLocked(context.applicationContext, volume)
    }

    fun readHistoryContent(
        context: Context,
        volume: MindVolume,
        snapshotId: String,
    ): String? = synchronized(vaultLock) {
        val file = resolveHistoryContentFileLocked(context.applicationContext, volume, snapshotId)
            ?: return@synchronized null
        if (!file.isFile) return@synchronized null
        runCatching {
            val raw = AtomicFile(file).openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            MindMarkdownStructuredCodec.migrateLegacyTerminology(volume, raw)
        }.getOrNull()
    }

    fun rollbackToHistory(
        context: Context,
        volume: MindVolume,
        snapshotId: String,
        expectedCurrentRevision: String? = null,
    ): MindWriteResult = synchronized(vaultLock) {
        val appContext = context.applicationContext
        val current = snapshotLocked(appContext, volume)
        if (expectedCurrentRevision != null && current.revision != expectedCurrentRevision) {
            return@synchronized MindWriteResult.Conflict(current)
        }
        val contentFile = resolveHistoryContentFileLocked(appContext, volume, snapshotId)
            ?: throw MindVaultException("MIND_HISTORY_NOT_FOUND", "未找到指定的历史快照版本")
        if (!contentFile.isFile) {
            throw MindVaultException("MIND_HISTORY_NOT_FOUND", "指定的历史快照已不存在")
        }
        val restoredText = try {
            AtomicFile(contentFile).openRead().use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (failure: IOException) {
            throw MindVaultException("MIND_HISTORY_READ_FAILED", "无法读取历史快照版本", failure)
        }
        commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = restoredText,
            expectedMemoryRevision = current.revision.takeIf { volume == MindVolume.MEMORY },
            reason = "rollback",
        )
    }

    // ── 后台自主调研简报（filesDir/mind/briefs/<slug>.md）与工作区导出 ────────

    fun isValidBriefSlug(slug: String): Boolean = SLUG_REGEX.matches(slug)

    fun sanitizeBriefSlug(raw: String, fallback: String = "brief"): String {
        val cleaned = raw.trim()
            .lowercase(Locale.ROOT)
            .replace(NON_SLUG_CHARS, "-")
            .trim('-', '_')
            .take(64)
            .trimEnd('-', '_')
        val candidate = if (cleaned.isNotEmpty() && cleaned[0].isLetterOrDigit()) {
            cleaned
        } else if (cleaned.isNotEmpty()) {
            "b-$cleaned".take(64)
        } else {
            fallback
        }
        return if (isValidBriefSlug(candidate)) candidate else "brief"
    }

    fun writeBrief(
        context: Context,
        slug: String,
        content: String,
        expectedRevision: String? = null,
        topicKey: String = "",
    ): MindBriefDocument = synchronized(vaultLock) {
        val appContext = context.applicationContext
        val briefFile = resolveBriefFileLocked(appContext, slug)
        val metaFile = resolveBriefMetaFileLocked(appContext, slug)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BRIEF_BYTES) {
            throw MindVaultException(
                code = "MIND_BRIEF_TOO_LARGE",
                message = "单篇研究简报不能超过 ${MAX_BRIEF_BYTES / 1024} KiB",
            )
        }
        if (expectedRevision != null) {
            val existingRevision = if (briefFile.isFile) {
                sha256(AtomicFile(briefFile).openRead().use { it.readBytes() })
            } else {
                sha256(ByteArray(0))
            }
            if (existingRevision != expectedRevision) {
                throw MindVaultException(
                    code = "MIND_BRIEF_CONFLICT",
                    message = "研究简报已发生变化，请重新读取后再更新",
                )
            }
        }
        writeAtomicBytes(briefFile, bytes)
        val nowMs = System.currentTimeMillis()
        val (title, summary) = MindMarkdownStructuredCodec.extractBriefTitleAndSummary(content, slug)
        val revision = sha256(bytes)
        val storedMeta = StoredBriefMeta(
            slug = slug,
            title = title,
            summary = summary,
            topicKey = topicKey.trim().take(128),
            updatedAtMs = nowMs,
        )
        runCatching {
            writeAtomicBytes(
                metaFile,
                metaJson.encodeToString(StoredBriefMeta.serializer(), storedMeta).toByteArray(Charsets.UTF_8),
            )
        }
        pruneBriefsIfNeededLocked(appContext, protectedSlug = slug)
        MindBriefDocument(
            slug = slug,
            title = title,
            summary = summary,
            content = content,
            revision = revision,
            byteSize = bytes.size,
            lineCount = lineCountOf(content),
            updatedAtMs = nowMs,
            topicKey = storedMeta.topicKey,
        )
    }

    fun readBrief(context: Context, slug: String): MindBriefDocument? = synchronized(vaultLock) {
        if (!isValidBriefSlug(slug)) return@synchronized null
        val appContext = context.applicationContext
        val briefFile = runCatching { resolveBriefFileLocked(appContext, slug) }.getOrNull()
            ?: return@synchronized null
        if (!briefFile.isFile || Files.isSymbolicLink(briefFile.toPath())) return@synchronized null
        val bytes = runCatching { AtomicFile(briefFile).openRead().use { it.readBytes() } }.getOrNull()
            ?: return@synchronized null
        if (bytes.size > MAX_BRIEF_BYTES) return@synchronized null
        val content = bytes.toString(Charsets.UTF_8)
        val meta = readBriefMetaLocked(appContext, slug)
        val (parsedTitle, parsedSummary) = MindMarkdownStructuredCodec.extractBriefTitleAndSummary(content, slug)
        MindBriefDocument(
            slug = slug,
            title = meta?.title?.takeIf { it.isNotBlank() } ?: parsedTitle,
            summary = meta?.summary?.takeIf { it.isNotBlank() } ?: parsedSummary,
            content = content,
            revision = sha256(bytes),
            byteSize = bytes.size,
            lineCount = lineCountOf(content),
            updatedAtMs = meta?.updatedAtMs?.takeIf { it > 0L } ?: briefFile.lastModified(),
            topicKey = meta?.topicKey.orEmpty(),
        )
    }

    fun listBriefs(context: Context, limit: Int = 50): List<MindBriefSummary> = synchronized(vaultLock) {
        listAllBriefsLocked(context.applicationContext)
            .take(limit.coerceIn(1, MAX_BRIEFS_COUNT))
    }

    private fun listAllBriefsLocked(appContext: Context): List<MindBriefSummary> {
        val briefsDir = briefsDir(appContext)
        if (!briefsDir.isDirectory || Files.isSymbolicLink(briefsDir.toPath())) return emptyList()
        val canonicalRoot = runCatching { briefsDir.canonicalFile.toPath() }.getOrNull()
            ?: return emptyList()
        return briefsDir.listFiles()
            .orEmpty()
            .asSequence()
            .filter { file ->
                file.isFile &&
                    file.name.endsWith(".md") &&
                    !file.name.endsWith(".meta.json") &&
                    !Files.isSymbolicLink(file.toPath()) &&
                    runCatching { file.canonicalFile.toPath().startsWith(canonicalRoot) }.getOrDefault(false)
            }
            .mapNotNull { file ->
                val slug = file.name.removeSuffix(".md")
                if (!isValidBriefSlug(slug)) return@mapNotNull null
                val bytes = runCatching { AtomicFile(file).openRead().use { it.readBytes() } }.getOrNull()
                    ?: return@mapNotNull null
                if (bytes.size > MAX_BRIEF_BYTES) return@mapNotNull null
                val meta = readBriefMetaLocked(appContext, slug)
                val (title, summary) = if (meta != null && meta.title.isNotBlank()) {
                    meta.title to meta.summary
                } else {
                    MindMarkdownStructuredCodec.extractBriefTitleAndSummary(bytes.toString(Charsets.UTF_8), slug)
                }
                MindBriefSummary(
                    slug = slug,
                    title = title,
                    summary = summary,
                    revision = sha256(bytes),
                    byteSize = bytes.size,
                    updatedAtMs = meta?.updatedAtMs?.takeIf { it > 0L } ?: file.lastModified(),
                    topicKey = meta?.topicKey.orEmpty(),
                )
            }
            .sortedByDescending { it.updatedAtMs }
            .toList()
    }

    fun deleteBrief(context: Context, slug: String): Boolean = synchronized(vaultLock) {
        deleteBriefLocked(context.applicationContext, slug)
    }

    /**
     * 将指定简报一键导出至用户工作区 `filesDir/terminal-user/workspace/briefs/<slug>.md`。
     */
    fun exportBriefToWorkspace(context: Context, slug: String): File = synchronized(vaultLock) {
        val appContext = context.applicationContext
        val brief = readBrief(appContext, slug)
            ?: throw MindVaultException("MIND_BRIEF_NOT_FOUND", "要导出的研究简报不存在")
        val workspaceRoot = TerminalPrivateStorage.workspace(appContext.filesDir).canonicalFile
        val targetDir = File(workspaceRoot, WORKSPACE_BRIEFS_DIR_NAME)
        if (Files.exists(targetDir.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(targetDir.toPath())
        ) {
            throw MindVaultException("MIND_WORKSPACE_UNSAFE_PATH", "工作区简报目录不能为符号链接")
        }
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory) {
            throw MindVaultException("MIND_WORKSPACE_WRITE_FAILED", "无法创建工作区简报目录")
        }
        val canonicalDir = targetDir.canonicalFile
        if (!canonicalDir.toPath().startsWith(workspaceRoot.toPath())) {
            throw MindVaultException("MIND_WORKSPACE_UNSAFE_PATH", "工作区简报目录路径越界")
        }
        val destination = File(canonicalDir, "$slug.md")
        if (Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(destination.toPath())
        ) {
            throw MindVaultException("MIND_WORKSPACE_UNSAFE_PATH", "目标文件不能为符号链接")
        }
        val tempPath = try {
            Files.createTempFile(canonicalDir.toPath(), ".${slug}_", ".tmp")
        } catch (failure: IOException) {
            throw MindVaultException("MIND_WORKSPACE_EXPORT_FAILED", "无法创建工作区临时导出文件", failure)
        }
        try {
            Files.write(tempPath, brief.content.toByteArray(Charsets.UTF_8))
            if (Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isSymbolicLink(destination.toPath())
            ) {
                throw MindVaultException("MIND_WORKSPACE_UNSAFE_PATH", "目标文件不能为符号链接")
            }
            Files.move(
                tempPath,
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            destination.canonicalFile
        } catch (failure: IOException) {
            runCatching { Files.deleteIfExists(tempPath) }
            throw MindVaultException("MIND_WORKSPACE_EXPORT_FAILED", "导出研究简报到工作区失败", failure)
        } catch (failure: Throwable) {
            runCatching { Files.deleteIfExists(tempPath) }
            throw failure
        }
    }

    // ── 级联彻底遗忘与无明文 SHA-256 抑制墓碑 ────────────────────────────────

    fun computeSuppressionFingerprint(scope: String, rawValue: String): String {
        val base = if (
            scope == MindSuppressionTombstoneEntity.SCOPE_ITEM_TEXT ||
            scope == MindSuppressionTombstoneEntity.SCOPE_TOPIC
        ) {
            MindMarkdownStructuredCodec.stripItemDecorations(rawValue).ifEmpty { rawValue.trim() }
        } else {
            rawValue.trim()
        }
        val normalized = base
            .replace(WHITESPACE_REGEX, " ")
            .lowercase(Locale.ROOT)
        return sha256("$TOMBSTONE_HASH_SALT:$scope:$normalized".toByteArray(Charsets.UTF_8))
    }

    suspend fun isSuppressed(
        context: Context,
        queryOrTopic: String? = null,
        topicKey: String? = null,
        sourceRef: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = withContext(Dispatchers.IO) {
        val dao = EtaDatabase.get(context.applicationContext).mindDao()
        val hashes = buildList {
            queryOrTopic?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(computeSuppressionFingerprint(MindSuppressionTombstoneEntity.SCOPE_TOPIC, it))
                add(computeSuppressionFingerprint(MindSuppressionTombstoneEntity.SCOPE_ITEM_TEXT, it))
            }
            topicKey?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(computeSuppressionFingerprint(MindSuppressionTombstoneEntity.SCOPE_TOPIC, it))
            }
            sourceRef?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(computeSuppressionFingerprint(MindSuppressionTombstoneEntity.SCOPE_SOURCE_REF, it))
            }
        }.distinct()
        if (hashes.isEmpty()) return@withContext false
        val activeSet = dao.activeTombstoneHashes(nowMs).toHashSet()
        hashes.any { it in activeSet }
    }

    /**
     * 级联彻底遗忘：
     * 1. 单次同步清理 `MEMORY.md`、`FOCUS.md`（及可选 `RAPPORT.md`）中匹配的条目并留存快照；
     * 2. 清理关联简报并将匹配的未读主动来信置为 `DISMISSED`；
     * 3. 写入 30 天 TTL 的无明文 SHA-256 抑制墓碑，杜绝后台重扫残留通知或旧会话导致“记忆诈尸”。
     */
    suspend fun cascadeForget(
        context: Context,
        query: String = "",
        topicKey: String? = null,
        briefSlug: String? = null,
        sourceRefs: List<String> = emptyList(),
        cleanRapport: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): MindCascadeForgetResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val needle = query.trim()
        val cleanTopic = topicKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanBrief = briefSlug?.trim()?.takeIf { it.isNotEmpty() }
        val cleanRefs = sourceRefs.map { it.trim() }.filter { it.isNotEmpty() }
        if (needle.isEmpty() && cleanTopic == null && cleanBrief == null && cleanRefs.isEmpty()) {
            throw MindVaultException("MIND_FORGET_EMPTY_TARGET", "请提供要遗忘的内容或主题标识")
        }

        val strippedNeedle = MindMarkdownStructuredCodec.stripItemDecorations(needle)
        val effectiveTextQuery = strippedNeedle.ifEmpty { needle }.ifEmpty { cleanTopic.orEmpty() }
        val removedTexts = mutableListOf<String>()
        val deletedBriefSlugs = linkedSetOf<String>()
        var removedMemoryCount = 0
        var removedFocusCount = 0
        var removedRapportCount = 0
        var deletedBriefCount = 0

        synchronized(vaultLock) {
            if (effectiveTextQuery.isNotEmpty()) {
                removedMemoryCount = removeMatchingFromVolumeLocked(
                    appContext = appContext,
                    volume = MindVolume.MEMORY,
                    query = effectiveTextQuery,
                    removedCollector = removedTexts,
                )
                removedFocusCount = removeMatchingFromVolumeLocked(
                    appContext = appContext,
                    volume = MindVolume.FOCUS,
                    query = effectiveTextQuery,
                    removedCollector = removedTexts,
                )
                if (cleanRapport) {
                    removedRapportCount = removeMatchingFromVolumeLocked(
                        appContext = appContext,
                        volume = MindVolume.RAPPORT,
                        query = effectiveTextQuery,
                        removedCollector = removedTexts,
                    )
                }
            }
            if (cleanBrief != null && isValidBriefSlug(cleanBrief)) {
                if (deleteBriefLocked(appContext, cleanBrief)) {
                    deletedBriefCount++
                    deletedBriefSlugs += cleanBrief
                }
            }
            if (cleanTopic != null || needle.isNotEmpty()) {
                val matchQuery = strippedNeedle.ifEmpty { needle }
                listAllBriefsLocked(appContext).forEach { summary ->
                    val topicMatches = cleanTopic != null && summary.topicKey.equals(cleanTopic, ignoreCase = true)
                    val queryMatches = matchQuery.isNotEmpty() && (
                        summary.title.contains(matchQuery, ignoreCase = true) ||
                            summary.summary.contains(matchQuery, ignoreCase = true)
                        )
                    if ((topicMatches || queryMatches) && deleteBriefLocked(appContext, summary.slug)) {
                        deletedBriefCount++
                        deletedBriefSlugs += summary.slug
                    }
                }
            }
        }

        val dao = EtaDatabase.get(appContext).mindDao()
        val dismissedIds = mutableListOf<String>()
        val matchQuery = strippedNeedle.ifEmpty { needle }
        dao.listUnreadDispatches(limit = 200).forEach { entity ->
            val matchesTopic = cleanTopic != null && entity.topicKey.equals(cleanTopic, ignoreCase = true)
            val matchesBrief = (cleanBrief != null && entity.briefSlug == cleanBrief) ||
                (entity.briefSlug != null && entity.briefSlug in deletedBriefSlugs)
            val matchesQuery = matchQuery.isNotEmpty() && (
                entity.title.contains(matchQuery, ignoreCase = true) ||
                    entity.preview.contains(matchQuery, ignoreCase = true) ||
                    entity.topicKey.contains(matchQuery, ignoreCase = true)
                )
            if (matchesTopic || matchesBrief || matchesQuery) {
                dao.updateDispatchStatus(
                    id = entity.id,
                    status = ProactiveDispatchStatus.DISMISSED.wireValue,
                    updatedAt = nowMs,
                    resolvedAt = nowMs,
                )
                dismissedIds += entity.id
            }
        }
        val dismissedCount = dismissedIds.size

        val expiresAt = nowMs + TOMBSTONE_TTL_MS
        val tombstones = linkedMapOf<String, MindSuppressionTombstoneEntity>()
        fun addTombstone(scope: String, rawValue: String?) {
            val v = rawValue?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val hash = computeSuppressionFingerprint(scope, v)
            tombstones[hash] = MindSuppressionTombstoneEntity(
                fingerprintSha256 = hash,
                scope = scope,
                createdAt = nowMs,
                expiresAt = expiresAt,
            )
        }
        addTombstone(MindSuppressionTombstoneEntity.SCOPE_TOPIC, cleanTopic)
        addTombstone(MindSuppressionTombstoneEntity.SCOPE_TOPIC, needle)
        addTombstone(MindSuppressionTombstoneEntity.SCOPE_ITEM_TEXT, needle)
        addTombstone(MindSuppressionTombstoneEntity.SCOPE_BRIEF, cleanBrief)
        deletedBriefSlugs.forEach { addTombstone(MindSuppressionTombstoneEntity.SCOPE_BRIEF, it) }
        removedTexts.forEach { addTombstone(MindSuppressionTombstoneEntity.SCOPE_ITEM_TEXT, it) }
        cleanRefs.forEach { addTombstone(MindSuppressionTombstoneEntity.SCOPE_SOURCE_REF, it) }

        if (tombstones.isNotEmpty()) {
            dao.upsertTombstones(tombstones.values.toList())
        }
        dao.pruneExpiredTombstones(nowMs)

        val primaryHash = tombstones.keys.firstOrNull()
            ?: computeSuppressionFingerprint(MindSuppressionTombstoneEntity.SCOPE_TOPIC, "empty")

        AndroidAgentLogger.info(
            "Agent mind cascade_forget completed: mem=$removedMemoryCount focus=$removedFocusCount " +
                "dispatches=$dismissedCount briefs=$deletedBriefCount tombstones=${tombstones.size}",
        )

        MindCascadeForgetResult(
            primaryFingerprintSha256 = primaryHash,
            removedMemoryItems = removedMemoryCount,
            removedFocusItems = removedFocusCount,
            removedRapportItems = removedRapportCount,
            dismissedDispatches = dismissedCount,
            deletedBriefs = deletedBriefCount,
            writtenTombstones = tombstones.size,
            dismissedDispatchIds = dismissedIds,
        )
    }

    // ── 内部文件与历史管理实现 ────────────────────────────────────────────────

    private fun ensureTrustAllowed(volume: MindVolume, trustLevel: MindTrustLevel) {
        if (!trustLevel.canWrite(volume)) {
            throw MindVaultException(
                code = "MIND_TRUST_DENIED",
                message = "来源信任等级（${trustLevel.wireValue}）无权修改 ${volume.fileName}",
            )
        }
    }

    private fun snapshotLocked(appContext: Context, volume: MindVolume): MindVolumeSnapshot {
        if (volume == MindVolume.MEMORY) {
            AgentMemoryRepository.init(appContext)
            val mem = try {
                AgentMemoryRepository.snapshot()
            } catch (failure: AgentMemoryException) {
                throw MindVaultException(failure.code, failure.message ?: "无法读取记忆文件", failure)
            }
            val memoryFile = File(File(appContext.filesDir, "memory"), MindVolume.MEMORY.fileName)
            return MindVolumeSnapshot(
                volume = MindVolume.MEMORY,
                content = mem.content,
                revision = mem.revision,
                byteSize = mem.byteSize,
                lineCount = mem.lineCount,
                updatedAtMs = memoryFile.takeIf { it.isFile }?.lastModified() ?: 0L,
                isDefaultSkeleton = false,
            )
        }

        val file = volumeFileLocked(appContext, volume)
        if (!file.exists()) {
            val skeleton = MindMarkdownStructuredCodec.defaultSkeleton(volume)
            val bytes = skeleton.toByteArray(Charsets.UTF_8)
            return MindVolumeSnapshot(
                volume = volume,
                content = skeleton,
                revision = sha256(bytes),
                byteSize = bytes.size,
                lineCount = lineCountOf(skeleton),
                updatedAtMs = 0L,
                isDefaultSkeleton = true,
            )
        }
        val bytes = try {
            AtomicFile(file).openRead().use { it.readBytes() }
        } catch (failure: IOException) {
            throw MindVaultException("MIND_READ_FAILED", "无法读取 ${volume.fileName}", failure)
        }
        if (bytes.size > volume.maxBytes) {
            throw MindVaultException(
                "MIND_VOLUME_TOO_LARGE",
                "${volume.fileName} 超过 ${volume.maxBytes / 1024} KiB 安全上限",
            )
        }
        val rawContent = bytes.toString(Charsets.UTF_8)
        val migrated = MindMarkdownStructuredCodec.migrateLegacyTerminology(volume, rawContent)
        val finalContent: String
        val finalBytes: ByteArray
        if (migrated != rawContent) {
            val candidateBytes = migrated.toByteArray(Charsets.UTF_8)
            val persisted = candidateBytes.size <= volume.maxBytes &&
                runCatching { writeAtomicBytes(file, candidateBytes) }.isSuccess
            if (persisted) {
                finalContent = migrated
                finalBytes = candidateBytes
            } else {
                finalContent = rawContent
                finalBytes = bytes
            }
        } else {
            finalContent = rawContent
            finalBytes = bytes
        }
        return MindVolumeSnapshot(
            volume = volume,
            content = finalContent,
            revision = sha256(finalBytes),
            byteSize = finalBytes.size,
            lineCount = lineCountOf(finalContent),
            updatedAtMs = file.lastModified(),
            isDefaultSkeleton = false,
        )
    }

    private fun commitVolumeLocked(
        appContext: Context,
        volume: MindVolume,
        previous: MindVolumeSnapshot,
        newContent: String,
        expectedMemoryRevision: String?,
        reason: String,
    ): MindWriteResult {
        val effectiveContent = MindMarkdownStructuredCodec.migrateLegacyTerminology(volume, newContent)
        val newBytes = effectiveContent.toByteArray(Charsets.UTF_8)
        if (newBytes.size > volume.maxBytes) {
            throw MindVaultException(
                code = "MIND_VOLUME_TOO_LARGE",
                message = "${volume.fileName} 不能超过 ${volume.maxBytes / 1024} KiB",
            )
        }

        if (volume == MindVolume.MEMORY) {
            AgentMemoryRepository.init(appContext)
            val rev = expectedMemoryRevision ?: previous.revision
            val memResult = try {
                AgentMemoryRepository.replaceAllIfRevision(effectiveContent, rev)
            } catch (failure: AgentMemoryException) {
                throw MindVaultException(failure.code, failure.message ?: "无法保存记忆文件", failure)
            }
            return when (memResult) {
                is AgentMemoryWriteResult.Conflict -> MindWriteResult.Conflict(
                    snapshotLocked(appContext, MindVolume.MEMORY),
                )
                is AgentMemoryWriteResult.Success -> {
                    if (previous.content.isNotEmpty() && previous.content != effectiveContent) {
                        recordHistorySnapshotLocked(appContext, volume, previous.content, reason)
                    }
                    MindWriteResult.Success(snapshotLocked(appContext, MindVolume.MEMORY))
                }
            }
        }

        val targetFile = volumeFileLocked(appContext, volume)
        if (!previous.isDefaultSkeleton && previous.content != effectiveContent) {
            recordHistorySnapshotLocked(appContext, volume, previous.content, reason)
        }
        writeAtomicBytes(targetFile, newBytes)
        val nowMs = System.currentTimeMillis()
        return MindWriteResult.Success(
            MindVolumeSnapshot(
                volume = volume,
                content = effectiveContent,
                revision = sha256(newBytes),
                byteSize = newBytes.size,
                lineCount = lineCountOf(effectiveContent),
                updatedAtMs = targetFile.lastModified().takeIf { it > 0L } ?: nowMs,
                isDefaultSkeleton = false,
            )
        )
    }

    private fun removeMatchingFromVolumeLocked(
        appContext: Context,
        volume: MindVolume,
        query: String,
        removedCollector: MutableList<String>,
    ): Int {
        val current = snapshotLocked(appContext, volume)
        if (current.content.isBlank()) return 0
        val removal = MindMarkdownStructuredCodec.removeMatchingItems(
            markdown = current.content,
            query = query,
            pruneEmptySubSections = volume == MindVolume.MEMORY,
        )
        if (removal.removedItems.isEmpty()) return 0
        val committed = commitVolumeLocked(
            appContext = appContext,
            volume = volume,
            previous = current,
            newContent = removal.content,
            expectedMemoryRevision = current.revision.takeIf { volume == MindVolume.MEMORY },
            reason = "cascade_forget",
        )
        return if (committed is MindWriteResult.Success) {
            removal.removedItems.forEach { removedCollector += it.text }
            removal.removedItems.size
        } else {
            0
        }
    }

    private fun recordHistorySnapshotLocked(
        appContext: Context,
        volume: MindVolume,
        previousContent: String,
        reason: String,
    ) {
        runCatching {
            ensureSafeMindRootLocked(appContext)
            val historyRoot = File(mindRootDir(appContext), HISTORY_DIR_NAME)
            ensureSafeDirectory(historyRoot, appContext)
            val dir = historyVolumeDir(appContext, volume)
            ensureSafeDirectory(dir, appContext)
            val nowMs = System.currentTimeMillis()
            val seq = historySeq.incrementAndGet() % 1_000_000L
            val snapshotId = "${nowMs}_${seq}"
            val bytes = previousContent.toByteArray(Charsets.UTF_8)
            val entry = MindHistoryEntry(
                snapshotId = snapshotId,
                volume = volume,
                revision = sha256(bytes),
                byteSize = bytes.size,
                lineCount = lineCountOf(previousContent),
                createdAtMs = nowMs,
                reason = reason.take(64),
            )
            writeAtomicBytes(File(dir, "$snapshotId.md"), bytes)
            writeAtomicBytes(
                File(dir, "$snapshotId.meta.json"),
                metaJson.encodeToString(MindHistoryEntry.serializer(), entry).toByteArray(Charsets.UTF_8),
            )
            val existing = listHistoryLocked(appContext, volume)
            if (existing.size > MAX_HISTORY_VERSIONS) {
                existing.drop(MAX_HISTORY_VERSIONS).forEach { stale ->
                    File(dir, "${stale.snapshotId}.md").delete()
                    File(dir, "${stale.snapshotId}.meta.json").delete()
                }
            }
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("mind_history_snapshot_failed") {
                "Agent mind history snapshot failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun listHistoryLocked(appContext: Context, volume: MindVolume): List<MindHistoryEntry> {
        val dir = historyVolumeDir(appContext, volume)
        if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return emptyList()
        return dir.listFiles()
            .orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.endsWith(".meta.json") && !Files.isSymbolicLink(it.toPath()) }
            .mapNotNull { metaFile ->
                val snapshotId = metaFile.name.removeSuffix(".meta.json")
                if (!SNAPSHOT_ID_REGEX.matches(snapshotId)) return@mapNotNull null
                if (!File(dir, "$snapshotId.md").isFile) return@mapNotNull null
                runCatching {
                    val raw = AtomicFile(metaFile).openRead().use { it.readBytes().toString(Charsets.UTF_8) }
                    metaJson.decodeFromString(MindHistoryEntry.serializer(), raw)
                }.getOrNull()?.takeIf { it.volume == volume && it.snapshotId == snapshotId }
            }
            .sortedWith(
                compareByDescending<MindHistoryEntry> { it.createdAtMs }
                    .thenByDescending { it.snapshotId },
            )
            .toList()
    }

    private fun resolveHistoryContentFileLocked(
        appContext: Context,
        volume: MindVolume,
        snapshotId: String,
    ): File? {
        if (!SNAPSHOT_ID_REGEX.matches(snapshotId)) return null
        val dir = historyVolumeDir(appContext, volume)
        if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return null
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        val target = File(canonicalDir, "$snapshotId.md")
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(target.toPath())
        ) {
            return null
        }
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return null
        return canonicalTarget.takeIf { it.toPath().startsWith(canonicalDir.toPath()) }
    }

    private fun deleteBriefLocked(appContext: Context, slug: String): Boolean {
        if (!isValidBriefSlug(slug)) return false
        val briefFile = runCatching { resolveBriefFileLocked(appContext, slug) }.getOrNull() ?: return false
        val metaFile = runCatching { resolveBriefMetaFileLocked(appContext, slug) }.getOrNull()
        val existed = briefFile.exists()
        briefFile.delete()
        File(briefFile.parentFile, "${briefFile.name}.bak").delete()
        metaFile?.delete()
        metaFile?.let { File(it.parentFile, "${it.name}.bak").delete() }
        return existed
    }

    private fun pruneBriefsIfNeededLocked(appContext: Context, protectedSlug: String) {
        val all = listAllBriefsLocked(appContext)
        if (all.size <= MAX_BRIEFS_COUNT) return
        all.drop(MAX_BRIEFS_COUNT)
            .filterNot { it.slug == protectedSlug }
            .forEach { stale -> deleteBriefLocked(appContext, stale.slug) }
    }

    private fun readBriefMetaLocked(appContext: Context, slug: String): StoredBriefMeta? {
        val metaFile = runCatching { resolveBriefMetaFileLocked(appContext, slug) }.getOrNull()
            ?: return null
        if (!metaFile.isFile || Files.isSymbolicLink(metaFile.toPath())) return null
        return runCatching {
            val raw = AtomicFile(metaFile).openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            metaJson.decodeFromString(StoredBriefMeta.serializer(), raw)
        }.getOrNull()
    }

    private fun mindRootDir(appContext: Context): File = File(appContext.filesDir, MIND_DIR_NAME)

    private fun briefsDir(appContext: Context): File = File(mindRootDir(appContext), BRIEFS_DIR_NAME)

    private fun historyVolumeDir(appContext: Context, volume: MindVolume): File =
        File(File(mindRootDir(appContext), HISTORY_DIR_NAME), volume.wireName)

    private fun volumeFileLocked(appContext: Context, volume: MindVolume): File {
        require(volume != MindVolume.MEMORY) { "MEMORY 卷委托 AgentMemoryRepository 存储" }
        val canonicalRoot = ensureSafeMindRootLocked(appContext)
        val file = File(canonicalRoot, volume.fileName)
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(file.toPath())
        ) {
            throw MindVaultException("MIND_UNSAFE_PATH", "${volume.fileName} 不能为符号链接")
        }
        val canonicalFile = file.canonicalFile
        if (!canonicalFile.toPath().startsWith(canonicalRoot.toPath())) {
            throw MindVaultException("MIND_UNSAFE_PATH", "${volume.fileName} 路径越界")
        }
        return canonicalFile
    }

    private fun resolveBriefFileLocked(appContext: Context, slug: String): File =
        resolveSafeChildInBriefsLocked(appContext, slug, "$slug.md")

    private fun resolveBriefMetaFileLocked(appContext: Context, slug: String): File =
        resolveSafeChildInBriefsLocked(appContext, slug, "$slug.meta.json")

    private fun resolveSafeChildInBriefsLocked(
        appContext: Context,
        slug: String,
        fileName: String,
    ): File {
        if (!isValidBriefSlug(slug)) {
            throw MindVaultException(
                code = "MIND_INVALID_BRIEF_SLUG",
                message = "研究简报标识格式无效（仅支持小写字母、数字、下划线与短横线，最长 64 字符）",
            )
        }
        ensureSafeMindRootLocked(appContext)
        val dir = briefsDir(appContext)
        ensureSafeDirectory(dir, appContext)
        val canonicalDir = dir.canonicalFile
        val candidate = File(canonicalDir, fileName)
        if (Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(candidate.toPath())
        ) {
            throw MindVaultException("MIND_UNSAFE_PATH", "简报文件不能为符号链接")
        }
        val canonicalTarget = candidate.canonicalFile
        if (!canonicalTarget.toPath().startsWith(canonicalDir.toPath())) {
            throw MindVaultException("MIND_UNSAFE_PATH", "简报文件路径越界")
        }
        return canonicalTarget
    }

    private fun ensureSafeMindRootLocked(appContext: Context): File {
        val root = mindRootDir(appContext)
        ensureSafeDirectory(root, appContext)
        return root.canonicalFile
    }

    private fun ensureSafeDirectory(dir: File, appContext: Context? = null) {
        if (Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isSymbolicLink(dir.toPath())
        ) {
            throw MindVaultException("MIND_UNSAFE_PATH", "心智存储目录不能为符号链接")
        }
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw MindVaultException("MIND_DIR_CREATE_FAILED", "无法创建心智存储目录")
        }
        if (appContext != null) {
            val canonicalFilesRoot = appContext.filesDir.canonicalFile.toPath()
            if (!dir.canonicalFile.toPath().startsWith(canonicalFilesRoot)) {
                throw MindVaultException("MIND_UNSAFE_PATH", "心智存储目录路径越界")
            }
        }
    }

    private fun writeAtomicBytes(target: File, bytes: ByteArray) {
        val parent = target.parentFile
            ?: throw MindVaultException("MIND_WRITE_FAILED", "缺少父目录")
        ensureSafeDirectory(parent)
        val atomic = AtomicFile(target)
        val stream = try {
            atomic.startWrite()
        } catch (failure: IOException) {
            throw MindVaultException("MIND_WRITE_FAILED", "无法开始写入心智文件", failure)
        }
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw MindVaultException("MIND_WRITE_FAILED", "无法保存心智文件", failure)
        }
    }

    private fun lineCountOf(content: String): Int =
        if (content.isEmpty()) 0 else content.split('\n').size

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }

    @Serializable
    private data class StoredBriefMeta(
        val slug: String,
        val title: String,
        val summary: String,
        val topicKey: String = "",
        val updatedAtMs: Long,
    )
}
