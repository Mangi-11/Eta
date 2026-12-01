package io.github.mangi.eta.agent.approval

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/** 会话授权由内存持有，永久授权在磁盘原子替换后发布。 */
internal class ApprovalGrantStore(root: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val path = root.toPath().resolve("assistant").resolve("approval_grants.json")
    private val temporary = path.resolveSibling("approval_grants.json.tmp")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val conversations = ConcurrentHashMap<String, Set<String>>()
    private val persistent = MutableStateFlow(load())
    val alwaysGrants = persistent.asStateFlow()

    fun allows(tool: String, assessment: ToolRiskAssessment, conversationId: String?): Boolean {
        val key = key(tool, assessment)
        return (assessment.canGrantConversation && conversationId != null && key in conversations[conversationId].orEmpty()) ||
            (assessment.canGrantAlways && persistent.value.any { it.key == key })
    }

    fun grant(tool: String, assessment: ToolRiskAssessment, scope: ApprovalGrantScope, conversationId: String?): Boolean =
        synchronized(lock) {
            val key = key(tool, assessment)
            val grant = ApprovalGrant(key, assessment.riskClass, assessment.target, scope,
                conversationId.takeIf { scope == ApprovalGrantScope.CONVERSATION },
                ToolRiskClassifier.preview(tool, assessment), clock())
            when (scope) {
                ApprovalGrantScope.CONVERSATION -> {
                    if (!assessment.canGrantConversation || conversationId.isNullOrBlank()) return@synchronized false
                    conversations[conversationId] = conversations[conversationId].orEmpty() + key
                }
                ApprovalGrantScope.ALWAYS -> {
                    if (!assessment.canGrantAlways) return@synchronized false
                    save(persistent.value.filterNot { it.key == key } + grant)
                }
            }
            true
        }

    fun clearConversation(conversationId: String) { synchronized(lock) { conversations.remove(conversationId) } }

    fun revoke(key: String): Unit = synchronized(lock) {
        val retained = persistent.value.filterNot { it.key == key }
        if (retained.size != persistent.value.size) save(retained)
    }

    fun clearAll() = synchronized(lock) {
        if (persistent.value.isNotEmpty()) save(emptyList())
        conversations.clear()
    }

    private fun load(): List<ApprovalGrant> = runCatching {
        if (!Files.isRegularFile(path) || Files.size(path) > 2_000_000) return@runCatching emptyList()
        json.decodeFromString<List<ApprovalGrant>>(Files.readString(path))
            .filter { it.scope == ApprovalGrantScope.ALWAYS && !it.target.isNullOrBlank() && it.conversationId == null }
            .distinctBy { it.key }
    }.getOrDefault(emptyList())

    private fun save(grants: List<ApprovalGrant>) {
        val encoded = json.encodeToString(grants)
        check(encoded.toByteArray().size <= 2_000_000) { "永久授权文件已达到容量上限" }
        Files.createDirectories(path.parent)
        try {
            Files.writeString(temporary, encoded)
            try {
                Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, path, REPLACE_EXISTING)
            }
            persistent.value = grants
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun key(tool: String, assessment: ToolRiskAssessment): String =
        MessageDigest.getInstance("SHA-256").digest(
            listOf(tool, assessment.riskClass.name, assessment.target.orEmpty()).joinToString("\u0000").toByteArray(),
        ).joinToString("") { "%02x".format(it) }
}
