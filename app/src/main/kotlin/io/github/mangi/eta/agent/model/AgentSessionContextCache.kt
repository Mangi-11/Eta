package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.EndpointKind
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话级媒体与原生回放态缓存：按 `sessionId` 将工具截图、用户图片与同模型回放签名独立存放于
 * 应用缓存目录的原始二进制文件与轻索引中，避免 base64 与不透明签名撑大 `eta.db` 或跨进程传输，
 * 同时保证同一会话跨多次运行（Run）发送给模型的前缀逐字节一致以续用 Prompt Cache。
 */
internal class AgentSessionContextCache(
    initialRootDir: File? = null,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    data class RestoredHistory(
        val messages: List<AgentMessage>,
        val toolResultImages: Map<String, List<AgentModelClient.ModelImage>>,
    )

    private data class StoredImage(
        val blobName: String? = null,
        val remoteUrl: String? = null,
        val inlineReference: String? = null,
        val mimeType: String,
        val bytes: Int,
        val width: Int? = null,
        val height: Int? = null,
        val source: String = "unknown",
        val preserveOriginal: Boolean = false,
    )

    private data class StoredAssistantReplay(
        val fingerprint: String,
        val blocks: List<AgentAssistantBlock>,
        val replayState: ProviderReplayState,
    )

    private data class SessionRecord(
        var updatedAtMs: Long = 0L,
        val toolImages: LinkedHashMap<String, List<StoredImage>> = linkedMapOf(),
        val userImages: LinkedHashMap<String, List<StoredImage>> = linkedMapOf(),
        val assistantReplays: LinkedHashMap<String, StoredAssistantReplay> = linkedMapOf(),
    ) {
        fun isEmpty(): Boolean =
            toolImages.isEmpty() && userImages.isEmpty() && assistantReplays.isEmpty()

        fun referencedBlobs(): Set<String> = buildSet {
            toolImages.values.forEach { list -> list.mapNotNullTo(this) { it.blobName } }
            userImages.values.forEach { list -> list.mapNotNullTo(this) { it.blobName } }
        }
    }

    private val lock = Any()
    @Volatile
    private var rootDir: File? = initialRootDir
    private val memoryRecords = object : LinkedHashMap<String, SessionRecord>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionRecord>?): Boolean =
            size > MAX_MEMORY_SESSIONS
    }

    /** 绑定应用缓存根目录（如 `context.cacheDir`）；幂等，可在 Runtime 与 UI 侧安全重复调用。 */
    fun bindCacheDir(cacheDir: File?) {
        if (cacheDir == null) return
        val target = File(cacheDir, CACHE_DIR_NAME)
        synchronized(lock) {
            if (rootDir?.absolutePath == target.absolutePath) return
            rootDir = target
            memoryRecords.clear()
        }
    }

    /**
     * 基于当前会话缓存，将持久 `history` 中的用户图片、同模型助手回放态与工具结果截图还原到本次运行。
     * 缓存缺失、文件被系统回收或切换模型时安全降级，不影响正确性。
     */
    fun restoreHistory(
        sessionId: String,
        history: List<AgentMessage>,
        targetOrigin: ProviderReplayOrigin,
    ): RestoredHistory {
        if (sessionId.isBlank() || history.isEmpty()) {
            return RestoredHistory(history, emptyMap())
        }
        synchronized(lock) {
            val record = loadRecordLocked(sessionId) ?: return RestoredHistory(history, emptyMap())
            val sessionDir = sessionDirLocked(sessionId)
            val restoredToolImages = linkedMapOf<String, List<AgentModelClient.ModelImage>>()
            var touched = false

            val restoredMessages = history.map { message ->
                when (message) {
                    is AgentMessage.User -> restoreUserMessageLocked(message, record, sessionDir)
                        .also { if (it !== message) touched = true }
                    is AgentMessage.Assistant -> restoreAssistantMessageLocked(message, record, targetOrigin)
                        .also { if (it !== message) touched = true }
                    is AgentMessage.ToolResult -> {
                        val imageKey = message.messageId.takeIf { it.isNotBlank() && it in record.toolImages }
                            ?: message.toolCallId
                        val stored = record.toolImages[imageKey]
                        if (!stored.isNullOrEmpty()) {
                            val materialized = stored.mapNotNull { materializeImage(it, sessionDir) }
                            if (materialized.isNotEmpty()) {
                                restoredToolImages[imageKey] = materialized
                                touched = true
                            }
                        }
                        message
                    }
                    is AgentMessage.System -> message
                }
            }
            if (touched) {
                record.updatedAtMs = nowMs()
                persistRecordLocked(sessionId, record, enforceBudget = false)
            }
            return RestoredHistory(restoredMessages, restoredToolImages)
        }
    }

    fun recordToolImages(
        sessionId: String,
        toolCallId: String,
        images: List<AgentModelClient.ModelImage>,
    ) {
        if (sessionId.isBlank() || toolCallId.isBlank() || images.isEmpty()) return
        synchronized(lock) {
            val record = getOrCreateRecordLocked(sessionId)
            val sessionDir = sessionDirLocked(sessionId)
            val stored = images.mapNotNull { storeImage(it, sessionDir) }
            if (stored.isEmpty()) return
            record.toolImages[toolCallId] = stored
            record.updatedAtMs = nowMs()
            persistRecordLocked(sessionId, record, enforceBudget = true)
        }
    }

    fun recordUserMessage(
        sessionId: String,
        message: AgentMessage.User,
    ) {
        if (sessionId.isBlank() || message.messageId.isBlank()) return
        val imageParts = message.parts.filterIsInstance<AgentUserContentPart.Image>()
        synchronized(lock) {
            if (imageParts.isEmpty()) {
                val existing = loadRecordLocked(sessionId) ?: return
                if (existing.userImages.remove(message.messageId) != null) {
                    existing.updatedAtMs = nowMs()
                    cleanupOrPersistLocked(sessionId, existing)
                }
                return
            }
            val record = getOrCreateRecordLocked(sessionId)
            val sessionDir = sessionDirLocked(sessionId)
            val stored = imageParts.mapNotNull { part ->
                val modelImage = AgentModelClient.ModelImage(
                    reference = part.reference,
                    mimeType = part.mimeType.ifBlank {
                        DataUrlImage.parseBase64(part.reference)?.mimeType ?: "image/jpeg"
                    },
                    bytes = 0,
                    source = "user",
                )
                storeImage(modelImage, sessionDir)
            }
            if (stored.isEmpty()) return
            record.userImages[message.messageId] = stored
            record.updatedAtMs = nowMs()
            persistRecordLocked(sessionId, record, enforceBudget = true)
        }
    }

    fun recordAssistantReplay(
        sessionId: String,
        message: AgentMessage.Assistant,
    ) {
        val replay = message.replayState ?: return
        if (sessionId.isBlank() || message.messageId.isBlank()) return
        synchronized(lock) {
            val record = getOrCreateRecordLocked(sessionId)
            record.assistantReplays[message.messageId] = StoredAssistantReplay(
                fingerprint = assistantFingerprint(message),
                blocks = message.blocks,
                replayState = replay,
            )
            record.updatedAtMs = nowMs()
            persistRecordLocked(sessionId, record, enforceBudget = true)
        }
    }

    /** 上下文压缩后同步裁剪已被折叠出窗口的工具截图、用户图片与回放态，立即释放磁盘空间。 */
    fun pruneSession(
        sessionId: String,
        activeToolCallIds: Set<String>,
        activeUserMessageIds: Set<String>,
        activeAssistantMessageIds: Set<String>,
    ) {
        if (sessionId.isBlank()) return
        synchronized(lock) {
            val record = loadRecordLocked(sessionId) ?: return
            val toolChanged = record.toolImages.keys.retainAll(activeToolCallIds)
            val userChanged = record.userImages.keys.retainAll(activeUserMessageIds)
            val assistantChanged = record.assistantReplays.keys.retainAll(activeAssistantMessageIds)
            if (!toolChanged && !userChanged && !assistantChanged) return
            record.updatedAtMs = nowMs()
            cleanupOrPersistLocked(sessionId, record)
        }
    }

    fun deleteSession(sessionId: String) {
        if (sessionId.isBlank()) return
        synchronized(lock) {
            memoryRecords.remove(sessionId)
            sessionDirLocked(sessionId)?.deleteRecursively()
        }
    }

    private fun restoreUserMessageLocked(
        message: AgentMessage.User,
        record: SessionRecord,
        sessionDir: File?,
    ): AgentMessage.User {
        if (message.messageId.isBlank()) return message
        val hasPlaceholder = message.parts.any { part ->
            part is AgentUserContentPart.Text && part.text == AgentConversationCodec.IMAGE_OMITTED_TEXT
        }
        if (!hasPlaceholder) return message
        val stored = record.userImages[message.messageId] ?: return message
        val materialized = stored.mapNotNull { materializeImage(it, sessionDir) }
        if (materialized.isEmpty()) return message
        val restoredParts = buildList {
            for (part in message.parts) {
                if (part is AgentUserContentPart.Text && part.text == AgentConversationCodec.IMAGE_OMITTED_TEXT) {
                    materialized.forEach { img ->
                        add(AgentUserContentPart.Image(reference = img.reference, mimeType = img.mimeType))
                    }
                } else {
                    add(part)
                }
            }
        }
        return message.copy(parts = restoredParts, structuredContent = true)
    }

    private fun restoreAssistantMessageLocked(
        message: AgentMessage.Assistant,
        record: SessionRecord,
        targetOrigin: ProviderReplayOrigin,
    ): AgentMessage.Assistant {
        if (message.replayState != null || message.messageId.isBlank()) return message
        val stored = record.assistantReplays[message.messageId] ?: return message
        if (!stored.replayState.origin.isCompatibleWith(targetOrigin)) return message
        if (stored.fingerprint != assistantFingerprint(message)) return message
        return message.copy(blocks = stored.blocks, replayState = stored.replayState)
    }

    private fun getOrCreateRecordLocked(sessionId: String): SessionRecord {
        return loadRecordLocked(sessionId) ?: SessionRecord(updatedAtMs = nowMs()).also {
            memoryRecords[sessionId] = it
        }
    }

    private fun loadRecordLocked(sessionId: String): SessionRecord? {
        memoryRecords[sessionId]?.let { return it }
        val sessionDir = sessionDirLocked(sessionId) ?: return null
        val metaFile = File(sessionDir, META_FILE_NAME)
        if (!metaFile.isFile) return null
        val loaded = runCatching { decodeRecord(JSONObject(metaFile.readText(Charsets.UTF_8))) }.getOrNull()
            ?: return null
        memoryRecords[sessionId] = loaded
        return loaded
    }

    private fun cleanupOrPersistLocked(sessionId: String, record: SessionRecord) {
        if (record.isEmpty()) {
            memoryRecords.remove(sessionId)
            sessionDirLocked(sessionId)?.deleteRecursively()
            return
        }
        gcUnreferencedBlobsLocked(sessionDirLocked(sessionId), record)
        persistRecordLocked(sessionId, record, enforceBudget = false)
    }

    private fun persistRecordLocked(
        sessionId: String,
        record: SessionRecord,
        enforceBudget: Boolean,
    ) {
        val dir = sessionDirLocked(sessionId) ?: return
        try {
            if (!dir.exists() && !dir.mkdirs()) return
            val encoded = encodeRecord(record).toString()
            writeAtomically(File(dir, META_FILE_NAME), encoded.toByteArray(Charsets.UTF_8))
            if (enforceBudget) {
                enforceDiskBudgetLocked(protectedDirName = dir.name)
            }
        } catch (_: Exception) {
            // 缓存写入失败不阻断主对话流程。
        }
    }

    private fun storeImage(
        image: AgentModelClient.ModelImage,
        sessionDir: File?,
    ): StoredImage? {
        val reference = image.reference.trim()
        if (reference.isBlank()) return null
        val parsed = DataUrlImage.parseBase64(reference, requireImageMediaType = false)
        if (parsed != null) {
            if (sessionDir == null) {
                return StoredImage(
                    inlineReference = reference,
                    mimeType = parsed.mimeType,
                    bytes = image.bytes,
                    width = image.width,
                    height = image.height,
                    source = image.source,
                    preserveOriginal = image.preserveOriginal,
                )
            }
            val rawBytes = runCatching { Base64.getDecoder().decode(parsed.base64Data) }.getOrNull() ?: return null
            val blobName = "${sha256Hex(rawBytes)}.bin"
            val blobsDir = File(sessionDir, BLOBS_DIR_NAME)
            val blobFile = File(blobsDir, blobName)
            if (!blobFile.isFile) {
                if (!blobsDir.exists() && !blobsDir.mkdirs()) return null
                runCatching { writeAtomically(blobFile, rawBytes) }.onFailure { return null }
            }
            return StoredImage(
                blobName = blobName,
                mimeType = parsed.mimeType,
                bytes = if (image.bytes > 0) image.bytes else rawBytes.size,
                width = image.width,
                height = image.height,
                source = image.source,
                preserveOriginal = image.preserveOriginal,
            )
        }
        if (AgentMessage.isProviderImageReference(reference)) {
            return StoredImage(
                remoteUrl = reference,
                mimeType = image.mimeType,
                bytes = image.bytes,
                width = image.width,
                height = image.height,
                source = image.source,
                preserveOriginal = image.preserveOriginal,
            )
        }
        return null
    }

    private fun materializeImage(
        stored: StoredImage,
        sessionDir: File?,
    ): AgentModelClient.ModelImage? {
        val reference = when {
            !stored.remoteUrl.isNullOrBlank() -> stored.remoteUrl
            !stored.inlineReference.isNullOrBlank() -> stored.inlineReference
            !stored.blobName.isNullOrBlank() && sessionDir != null -> {
                val blobFile = File(File(sessionDir, BLOBS_DIR_NAME), stored.blobName)
                if (!blobFile.isFile) return null
                val rawBytes = runCatching { blobFile.readBytes() }.getOrNull() ?: return null
                val mime = stored.mimeType.ifBlank { "image/jpeg" }
                "data:$mime;base64,${Base64.getEncoder().encodeToString(rawBytes)}"
            }
            else -> return null
        }
        return AgentModelClient.ModelImage(
            reference = reference,
            mimeType = stored.mimeType,
            bytes = stored.bytes,
            width = stored.width,
            height = stored.height,
            source = stored.source,
            preserveOriginal = stored.preserveOriginal,
        )
    }

    private fun gcUnreferencedBlobsLocked(sessionDir: File?, record: SessionRecord) {
        if (sessionDir == null) return
        val blobsDir = File(sessionDir, BLOBS_DIR_NAME)
        val files = blobsDir.listFiles() ?: return
        val referenced = record.referencedBlobs()
        for (file in files) {
            if (file.isFile && file.name !in referenced) {
                file.delete()
            }
        }
    }

    private fun enforceDiskBudgetLocked(protectedDirName: String) {
        val root = rootDir ?: return
        if (maxDiskBytes <= 0L || !root.isDirectory) return
        val sessionDirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (sessionDirs.isEmpty()) return

        data class DirStats(val dir: File, val updatedAtMs: Long, val bytes: Long)

        var totalBytes = 0L
        val stats = sessionDirs.map { dir ->
            val bytes = directorySizeBytes(dir)
            totalBytes += bytes
            val meta = File(dir, META_FILE_NAME)
            val updatedAt = runCatching {
                if (meta.isFile) JSONObject(meta.readText(Charsets.UTF_8)).optLong("updated_at_ms", meta.lastModified())
                else dir.lastModified()
            }.getOrElse { dir.lastModified() }
            DirStats(dir, updatedAt, bytes)
        }
        if (totalBytes <= maxDiskBytes) return

        val targetBytes = (maxDiskBytes * EVICT_TARGET_RATIO).toLong()
        for (entry in stats.sortedBy { it.updatedAtMs }) {
            if (totalBytes <= targetBytes) break
            if (entry.dir.name == protectedDirName) continue
            entry.dir.deleteRecursively()
            totalBytes -= entry.bytes
            memoryRecords.entries.removeIf { sessionDirName(it.key) == entry.dir.name }
        }
    }

    private fun sessionDirLocked(sessionId: String): File? {
        val root = rootDir ?: return null
        return File(root, sessionDirName(sessionId))
    }

    private fun encodeRecord(record: SessionRecord): JSONObject = JSONObject().apply {
        put("version", SCHEMA_VERSION)
        put("updated_at_ms", record.updatedAtMs)
        put(
            "tool_images",
            JSONObject().apply {
                record.toolImages.forEach { (id, list) -> put(id, encodeImages(list)) }
            },
        )
        put(
            "user_images",
            JSONObject().apply {
                record.userImages.forEach { (id, list) -> put(id, encodeImages(list)) }
            },
        )
        put(
            "assistant_replays",
            JSONObject().apply {
                record.assistantReplays.forEach { (id, replay) -> put(id, encodeAssistantReplay(replay)) }
            },
        )
    }

    private fun decodeRecord(json: JSONObject): SessionRecord {
        val record = SessionRecord(updatedAtMs = json.optLong("updated_at_ms", 0L))
        json.optJSONObject("tool_images")?.let { map ->
            for (key in map.keys()) {
                val list = decodeImages(map.optJSONArray(key))
                if (list.isNotEmpty()) record.toolImages[key] = list
            }
        }
        json.optJSONObject("user_images")?.let { map ->
            for (key in map.keys()) {
                val list = decodeImages(map.optJSONArray(key))
                if (list.isNotEmpty()) record.userImages[key] = list
            }
        }
        json.optJSONObject("assistant_replays")?.let { map ->
            for (key in map.keys()) {
                map.optJSONObject(key)?.let(::decodeAssistantReplay)?.let { replay ->
                    record.assistantReplays[key] = replay
                }
            }
        }
        return record
    }

    private fun encodeImages(images: List<StoredImage>): JSONArray = JSONArray().apply {
        for (image in images) {
            put(
                JSONObject().apply {
                    image.blobName?.let { put("blob", it) }
                    image.remoteUrl?.let { put("url", it) }
                    put("mime_type", image.mimeType)
                    put("bytes", image.bytes)
                    image.width?.let { put("width", it) }
                    image.height?.let { put("height", it) }
                    put("source", image.source)
                    put("preserve_original", image.preserveOriginal)
                },
            )
        }
    }

    private fun decodeImages(array: JSONArray?): List<StoredImage> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val blob = item.optString("blob").takeIf(String::isNotBlank)
                val url = item.optString("url").takeIf(String::isNotBlank)
                if (blob == null && url == null) continue
                add(
                    StoredImage(
                        blobName = blob,
                        remoteUrl = url,
                        mimeType = item.optString("mime_type"),
                        bytes = item.optInt("bytes", 0),
                        width = if (item.has("width")) item.optInt("width") else null,
                        height = if (item.has("height")) item.optInt("height") else null,
                        source = item.optString("source", "unknown"),
                        preserveOriginal = item.optBoolean("preserve_original", false),
                    ),
                )
            }
        }
    }

    private fun encodeAssistantReplay(replay: StoredAssistantReplay): JSONObject = JSONObject().apply {
        put("fingerprint", replay.fingerprint)
        put("blocks", encodeAssistantBlocks(replay.blocks))
        put("replay_state", encodeReplayState(replay.replayState))
    }

    private fun decodeAssistantReplay(json: JSONObject): StoredAssistantReplay? {
        val fingerprint = json.optString("fingerprint").takeIf(String::isNotBlank) ?: return null
        val blocks = decodeAssistantBlocks(json.optJSONArray("blocks"))
        val replayState = json.optJSONObject("replay_state")?.let(::decodeReplayState) ?: return null
        return StoredAssistantReplay(fingerprint, blocks, replayState)
    }

    private fun encodeAssistantBlocks(blocks: List<AgentAssistantBlock>): JSONArray = JSONArray().apply {
        for (block in blocks) {
            put(
                when (block) {
                    is AgentAssistantBlock.Text -> JSONObject()
                        .put("type", "text")
                        .put("text", block.text)
                        .apply { block.textSignature?.let { put("text_signature", it) } }
                    is AgentAssistantBlock.Thinking -> JSONObject()
                        .put("type", "thinking")
                        .put("thinking", block.thinking)
                        .put("redacted", block.redacted)
                        .apply { block.signature?.let { put("signature", it) } }
                    is AgentAssistantBlock.ToolCall -> JSONObject()
                        .put("type", "tool_call")
                        .put("id", block.id)
                        .put("name", block.name)
                        .put("arguments_json", block.argumentsJson)
                        .apply { block.thoughtSignature?.let { put("thought_signature", it) } }
                },
            )
        }
    }

    private fun decodeAssistantBlocks(array: JSONArray?): List<AgentAssistantBlock> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                when (item.optString("type")) {
                    "text" -> add(
                        AgentAssistantBlock.Text(
                            text = item.optString("text"),
                            textSignature = item.optString("text_signature").takeIf { item.has("text_signature") },
                        ),
                    )
                    "thinking" -> add(
                        AgentAssistantBlock.Thinking(
                            thinking = item.optString("thinking"),
                            signature = item.optString("signature").takeIf { item.has("signature") },
                            redacted = item.optBoolean("redacted", false),
                        ),
                    )
                    "tool_call" -> add(
                        AgentAssistantBlock.ToolCall(
                            id = item.optString("id"),
                            name = item.optString("name"),
                            argumentsJson = item.optString("arguments_json", "{}"),
                            thoughtSignature = item.optString("thought_signature").takeIf { item.has("thought_signature") },
                        ),
                    )
                }
            }
        }
    }

    private fun encodeReplayState(state: ProviderReplayState): JSONObject = JSONObject().apply {
        put("origin", encodeOrigin(state.origin))
        when (state) {
            is ProviderReplayState.AnthropicSignedTurn -> {
                put("kind", "anthropic_signed_turn")
                put("has_tool_calls", state.hasToolCalls)
            }
            is ProviderReplayState.OpenAiChatReasoning -> {
                put("kind", "openai_chat_reasoning")
                state.field?.let { put("field", it) }
                state.detailsJson?.let { put("details_json", it) }
                put("content_thinking_chunks", state.contentThinkingChunks)
            }
            is ProviderReplayState.OpenAiResponses -> {
                put("kind", "openai_responses")
                put("output_items_json", JSONArray(state.outputItemsJson))
            }
            is ProviderReplayState.GeminiInteractions -> {
                put("kind", "gemini_interactions")
                put("steps_json", JSONArray(state.stepsJson))
                put("has_function_call", state.hasFunctionCall)
            }
            is ProviderReplayState.GeminiGenerateContent -> {
                put("kind", "gemini_generate_content")
                put("parts_json", JSONArray(state.partsJson))
                put("has_function_call", state.hasFunctionCall)
                put("has_signed_function_call", state.hasSignedFunctionCall)
            }
            is ProviderReplayState.VertexGenerateContent -> {
                put("kind", "vertex_generate_content")
                put("parts_json", JSONArray(state.partsJson))
                put("has_function_call", state.hasFunctionCall)
            }
        }
    }

    private fun decodeReplayState(json: JSONObject): ProviderReplayState? {
        val origin = json.optJSONObject("origin")?.let(::decodeOrigin) ?: return null
        return when (json.optString("kind")) {
            "anthropic_signed_turn" -> ProviderReplayState.AnthropicSignedTurn(
                origin = origin,
                hasToolCalls = json.optBoolean("has_tool_calls", true),
            )
            "openai_chat_reasoning" -> ProviderReplayState.OpenAiChatReasoning(
                field = json.optString("field").takeIf { json.has("field") },
                detailsJson = json.optString("details_json").takeIf { json.has("details_json") },
                contentThinkingChunks = json.optBoolean("content_thinking_chunks", false),
                origin = origin,
            )
            "openai_responses" -> ProviderReplayState.OpenAiResponses(
                outputItemsJson = json.optJSONArray("output_items_json").toStringList(),
                origin = origin,
            )
            "gemini_interactions" -> ProviderReplayState.GeminiInteractions(
                stepsJson = json.optJSONArray("steps_json").toStringList(),
                hasFunctionCall = json.optBoolean("has_function_call", false),
                origin = origin,
            )
            "gemini_generate_content" -> ProviderReplayState.GeminiGenerateContent(
                partsJson = json.optJSONArray("parts_json").toStringList(),
                hasFunctionCall = json.optBoolean("has_function_call", false),
                hasSignedFunctionCall = json.optBoolean("has_signed_function_call", false),
                origin = origin,
            )
            "vertex_generate_content" -> ProviderReplayState.VertexGenerateContent(
                partsJson = json.optJSONArray("parts_json").toStringList(),
                hasFunctionCall = json.optBoolean("has_function_call", false),
                origin = origin,
            )
            else -> null
        }
    }

    private fun encodeOrigin(origin: ProviderReplayOrigin): JSONObject = JSONObject()
        .put("endpoint", origin.endpoint.name)
        .put("source_type", origin.sourceType)
        .put("model", origin.model)

    private fun decodeOrigin(json: JSONObject): ProviderReplayOrigin? {
        val endpoint = runCatching { EndpointKind.valueOf(json.optString("endpoint")) }.getOrNull() ?: return null
        return ProviderReplayOrigin(
            endpoint = endpoint,
            sourceType = json.optString("source_type"),
            model = json.optString("model"),
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (i in 0 until length()) add(optString(i))
        }
    }

    companion object {
        internal const val CACHE_DIR_NAME = "agent_session_context"
        private const val META_FILE_NAME = "meta.json"
        private const val BLOBS_DIR_NAME = "blobs"
        private const val SCHEMA_VERSION = 1
        private const val MAX_MEMORY_SESSIONS = 4
        private const val DEFAULT_MAX_DISK_BYTES = 200L * 1024L * 1024L
        private const val EVICT_TARGET_RATIO = 0.85

        val shared = AgentSessionContextCache()

        internal fun assistantFingerprint(message: AgentMessage.Assistant): String {
            val payload = buildString {
                append(message.textContent)
                append('\u0000')
                message.toolCalls.forEachIndexed { index, call ->
                    if (index > 0) append('\u0001')
                    append(call.id).append('|').append(call.name).append('|').append(call.argumentsJson)
                }
            }
            return sha256Hex(payload.toByteArray(Charsets.UTF_8))
        }

        private fun sessionDirName(sessionId: String): String =
            sha256Hex(sessionId.toByteArray(Charsets.UTF_8)).take(32)

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun directorySizeBytes(dir: File): Long {
            var total = 0L
            dir.walkTopDown().forEach { file ->
                if (file.isFile) total += file.length()
            }
            return total
        }

        private fun writeAtomically(target: File, bytes: ByteArray) {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}
