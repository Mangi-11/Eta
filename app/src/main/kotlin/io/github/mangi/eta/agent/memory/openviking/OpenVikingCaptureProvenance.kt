package io.github.mangi.eta.agent.memory.openviking

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent

/** Conservative whole-span gate. Labels/regex cannot prove a derivative of tool output safe. */
internal class OpenVikingCaptureProvenance {
    @Volatile private var remoteMemory = false
    private val userFacts = mutableListOf<String>()
    @Volatile
    var tainted = false
        private set
    @Volatile
    var explicitStoreBlocked = false
        private set
    @Volatile
    var failed = false
        private set
    fun sawRemoteMemory() { remoteMemory = true }

    fun taint() { tainted = true; explicitStoreBlocked = true }
    fun userInput(text: String) {
        val clean = OpenVikingCaptureSanitizer.clean(text) ?: return
        synchronized(userFacts) { if (userFacts.size < 32) userFacts += clean }
    }
    fun allowsExplicitStore(content: String): Boolean = explicitStoreSource(content) != null

    fun explicitStoreSource(content: String): String? {
        if (!explicitStoreBlocked && !remoteMemory) return content
        val clean = OpenVikingCaptureSanitizer.clean(content) ?: return null
        return synchronized(userFacts) {
            userFacts.firstOrNull { it.contains(clean) }?.let { return@synchronized clean }
            if (explicitStoreBlocked) return@synchronized null
            // A direct remember request authorizes its own payload. Preserve that actual
            // source text when a model summary cannot be distinguished from recalled data.
            userFacts.lastOrNull()?.let(::rememberedFact)
        }
    }

    fun assistantForCapture(content: String, credential: String, remoteInjected: Boolean): String? {
        val clean = OpenVikingCaptureSanitizer.clean(content, credential, assistant = true, tainted = tainted) ?: return null
        if (!remoteInjected) return clean
        // Only an exact user-backed quotation can be saved from a reply exposed to remote memory.
        // Capturing user input itself is independent of this rule.
        val quoted = confirmation.replaceFirst(clean, "").trim().trim('“', '”', '"', '「', '」')
        val source = OpenVikingCaptureSanitizer.clean(quoted, credential) ?: return null
        return clean.takeIf { synchronized(userFacts) { userFacts.any { it.contains(source) } } }
    }

    private fun rememberedFact(text: String): String? =
        remember.find(text)?.groupValues?.get(1)?.let { OpenVikingCaptureSanitizer.clean(it) }

    fun accept(event: AgentEvent) {
        when (event) {
            is AgentEvent.ToolStarted -> {
                // ToolStarted precedes dispatch. A store must not veto itself, but its result
                // still taints later automatic assistant capture. Any other tool blocks stores.
                if (event.name == "ov_memory_store") tainted = true else taint()
            }
            is AgentEvent.HostedToolStarted, is AgentEvent.SubagentProgress -> taint()
            is AgentEvent.RunFailed -> failed = true
            else -> Unit
        }
    }

    companion object {
        private val remember = Regex(
            """(?is)^(?:please\s+remember(?:\s+that)?\b|remember(?:\s+that)?\b|(?:请|帮我)?(?:记住|记下|記住|記下))[ :：，,]*([^\r\n][\s\S]*)$""",
        )
        private val confirmation = Regex(
            """(?i)^(?:(?:I(?:'ve| have) (?:noted|recorded)|noted|recorded|记住了|已记下|已記下|已记录|已記錄)[ :：，,]+)""",
        )
    }
}
