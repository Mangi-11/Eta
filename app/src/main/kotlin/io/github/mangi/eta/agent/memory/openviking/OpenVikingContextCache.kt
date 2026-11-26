package io.github.mangi.eta.agent.memory.openviking

import androidx.room.withTransaction
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.OpenVikingCacheEntity
import io.github.mangi.eta.data.db.OpenVikingInjectionEntity
import io.github.mangi.eta.data.model.openVikingHash
import io.github.mangi.eta.data.repository.OpenVikingPayloadCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class OpenVikingContextCache(
    private val db: EtaDatabase,
    private val cipher: OpenVikingPayloadCipher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.openVikingDao()
    suspend fun epoch(connection: String, scope: String): Int =
        epochForScopeKey(connection, openVikingHash(scope))

    suspend fun epochForScopeKey(connection: String, key: String): Int =
        value(connection, "epoch", key)?.substringBefore('\n')?.toInt() ?: 0

    /** Idempotent for duplicate completed events. Ordinary checkpoints never call this. */
    suspend fun advance(connection: String, scope: String, compactionId: String): Int = db.withTransaction {
        val key = openVikingHash(scope)
        val old = dao.cache(connection, "epoch", key)?.let {
            cipher.decrypt(it.payloadCipher, aad(connection, "epoch", key)).toString(Charsets.UTF_8)
        }.orEmpty()
        val current = old.substringBefore('\n').toIntOrNull() ?: 0
        val receipt = openVikingHash("$scope\n$compactionId")
        if (old.substringAfter('\n', "") == compactionId ||
            dao.cache(connection, "compaction_receipt", receipt) != null) return@withTransaction current
        val next = Math.addExact(current, 1)
        dao.putCache(OpenVikingCacheEntity(connection, "epoch", key,
            cipher.encrypt("$next\n$compactionId".toByteArray(Charsets.UTF_8), aad(connection, "epoch", key)), Long.MAX_VALUE))
        putValue(connection, "closed_epoch", windowKey(scope, current), "")
        putValue(connection, "compaction_receipt", receipt, "")
        next
    }

    suspend fun frozen(connection: String, scope: String, message: String, epoch: Int): String? =
        dao.injection(connection, openVikingHash(scope), message, epoch)?.let {
            it.payloadCipher?.let { bytes -> cipher.decrypt(bytes, injectionAad(connection, scope, message, epoch)).toString(Charsets.UTF_8) } ?: ""
        }

    suspend fun freeze(connection: String, scope: String, message: String, epoch: Int, rendered: String): String = db.withTransaction {
        frozen(connection, scope, message, epoch)?.let { return@withTransaction it }
        dao.putInjection(OpenVikingInjectionEntity(connection, openVikingHash(scope), message, epoch,
            if (rendered.isBlank()) "EMPTY" else "INJECTED",
            rendered.takeIf(String::isNotBlank)?.let { cipher.encrypt(it.toByteArray(Charsets.UTF_8), injectionAad(connection, scope, message, epoch)) },
            tokenCount = estimateOpenVikingTokens(rendered), createdAt = now()))
        rendered
    }

    @Serializable
    data class Window(val opened: Boolean = false, val spent: Int = 0, val uris: List<String> = emptyList()) {
        fun exclusions(): List<String> = uris.flatMap { uri ->
            if ('.' in uri.substringAfterLast('/')) listOf(uri)
            else listOf("$uri/.abstract.md", "$uri/.overview.md")
        }.distinct().takeLast(200)
    }

    suspend fun window(connection: String, scope: String, epoch: Int): Window =
        value(connection, "window", windowKey(scope, epoch))?.let { Json.decodeFromString<Window>(it) } ?: Window()

    suspend fun freezeTurn(connection: String, scope: String, id: String, epoch: Int,
        opening: String, recall: String, recalledUris: List<String>, openingComplete: Boolean = false,
    ): String = db.withTransaction {
        frozen(connection, scope, id, epoch)?.let { return@withTransaction it }
        val window = window(connection, scope, epoch)
        val first = opening.takeUnless { window.opened }.orEmpty()
        val block = OpenVikingContextProjection.render(listOf(first, recall).filter(String::isNotBlank).joinToString("\n\n"))
        freeze(connection, scope, id, epoch, block)
        val next = Window(
            opened = window.opened || first.isNotBlank() || openingComplete,
            spent = window.spent + estimateOpenVikingTokens(recall),
            uris = (window.uris + recalledUris).asReversed().distinct().take(200).asReversed(),
        )
        if (next != window) putValue(connection, "window", windowKey(scope, epoch), Json.encodeToString(Window.serializer(), next))
        block
    }

    suspend fun pinSystemPrompt(connection: String, scope: String, epoch: Int, prompt: OpenVikingOpening.SystemPrompt):
        OpenVikingOpening.SystemPrompt = db.withTransaction {
        val key = windowKey(scope, epoch)
        suspend fun pin(file: OpenVikingOpening.PromptFile, text: String): String {
            val kind = "${file.kind}_pin"
            return value(connection, kind, key) ?: text.also { putValue(connection, kind, key, it) }
        }
        OpenVikingOpening.SystemPrompt(
            soul = pin(OpenVikingOpening.PromptFile.SOUL, prompt.soul),
            identity = pin(OpenVikingOpening.PromptFile.IDENTITY, prompt.identity),
        )
    }

    suspend fun pinnedPromptFile(connection: String, scope: String, epoch: Int, file: OpenVikingOpening.PromptFile): String? =
        value(connection, "${file.kind}_pin", windowKey(scope, epoch))

    suspend fun cachedPromptFile(connection: String, file: OpenVikingOpening.PromptFile): String? =
        value(connection, file.kind, file.cacheKey)

    suspend fun value(connection: String, kind: String, key: String): String? =
        dao.cache(connection, kind, key)?.takeIf { it.expiresAt > now() }?.let {
            cipher.decrypt(it.payloadCipher, aad(connection, kind, key)).toString(Charsets.UTF_8)
        }

    suspend fun putValue(connection: String, kind: String, key: String, text: String, ttl: Long? = null) =
        dao.putCache(OpenVikingCacheEntity(connection, kind, key,
            cipher.encrypt(text.toByteArray(Charsets.UTF_8), aad(connection, kind, key)), ttl?.let { now() + it } ?: Long.MAX_VALUE))

    private fun windowKey(scope: String, epoch: Int) = "${openVikingHash(scope)}:$epoch"
    private fun injectionAad(c: String, s: String, m: String, e: Int) = "$c:injections:${openVikingHash(s)}:$m:$e:v1"
    private fun aad(c: String, kind: String, key: String) = "$c:cache:$kind:$key:v1"
}
