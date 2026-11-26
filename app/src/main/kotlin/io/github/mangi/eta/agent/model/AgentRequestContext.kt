package io.github.mangi.eta.agent.model

import org.json.JSONArray

/** Prepares request sidecars that the conversation codec excludes from durable history. */
internal fun interface AgentRequestContext {
    fun prepare(messages: JSONArray)
    fun userInput(messageId: String, text: String, source: String) = Unit
}
