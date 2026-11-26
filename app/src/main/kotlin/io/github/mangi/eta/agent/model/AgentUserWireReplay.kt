package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.FrozenPrefixState
import org.json.JSONArray
import org.json.JSONObject

/** Keeps live user attachments available for a warm resume. Durable history remains image-free.
 * OpenViking blocks are restored independently from its encrypted epoch cache. */
internal object AgentUserWireReplay {
    data class Scope(val sessionId: String, val epoch: FrozenPrefixState.Epoch)

    private data class Key(val scope: Scope, val messageId: String)
    private data class Entry(
        val durable: AgentModelClient.ConversationMessage,
        val imagesContent: String?,
        val screenContext: String,
    ) {
        val size = (imagesContent?.length ?: 0) + screenContext.length + durable.contentJson.length + durable.content.length
    }

    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var retainedChars = 0L

    @Synchronized
    fun restore(scope: Scope, durable: AgentModelClient.ConversationMessage, message: JSONObject) {
        if (durable.role != "user" || durable.messageId.isBlank()) return
        val entry = entries[Key(scope, durable.messageId)]?.takeIf { it.durable == durable } ?: return
        entry.imagesContent?.let { message.put("content", JSONArray(it)) }
        AssistantScreenContextProjection.attach(message, entry.screenContext)
    }

    @Synchronized
    fun remember(scope: Scope, messages: JSONArray, systemCount: Int) {
        for (index in systemCount until messages.length()) {
            val message = messages.getJSONObject(index)
            if (message.optString("role") != "user" || message.optBoolean("_eta_observation")) continue
            val id = message.optString("_eta_message_id")
            if (id.isBlank()) continue
            val key = Key(scope, id)
            entries.remove(key)?.let { retainedChars -= it.size }
            val screen = AssistantScreenContextProjection.contextOf(message)
            val imageContent = message.optJSONArray("content")?.takeIf { content ->
                (0 until content.length()).any { content.optJSONObject(it)?.let(AgentConversationCodec::isImagePart) == true }
            }
            if (screen.isBlank() && imageContent == null) continue
            val entry = Entry(AgentConversationCodec.durableMessage(message), imageContent?.toString(), screen)
            if (entry.size > MAX_CHARS) continue
            entries[key] = entry
            retainedChars += entry.size
            val oldest = entries.values.iterator()
            while (entries.size > MAX_ENTRIES || retainedChars > MAX_CHARS) {
                retainedChars -= oldest.next().size
                oldest.remove()
            }
        }
    }

    @Synchronized
    fun clear(sessionId: String) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.scope.sessionId == sessionId) {
                retainedChars -= entry.value.size
                iterator.remove()
            }
        }
    }

    private const val MAX_ENTRIES = 64
    private const val MAX_CHARS = 16 * 1024 * 1024
}
