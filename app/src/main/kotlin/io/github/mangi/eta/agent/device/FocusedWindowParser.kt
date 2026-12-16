package io.github.mangi.eta.agent.device

/** 从 dumpsys window 中提取精确前台包，避免 `contains` 把相似包名判成同一 App。 */
internal object FocusedWindowParser {
    data class Result(
        val packageName: String,
        val component: String,
        val rawLine: String,
        val userId: Int? = null,
    )

    fun parse(output: String): Result? {
        val lines = output.lineSequence().map(String::trim).toList()
        val candidates = sequenceOf("mCurrentFocus=", "mFocusedApp=")
            .flatMap { marker -> lines.asSequence().filter { line -> marker in line } }
        for (line in candidates) {
            if (line.substringAfter('=', "").trim().startsWith("null")) continue
            val componentMatch = COMPONENT.find(line) ?: continue
            val component = componentMatch.value
            val prefix = line.substring(0, componentMatch.range.first)
            val userId = USER_TOKEN.findAll(prefix).lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()
            return Result(
                packageName = component.substringBefore('/'),
                component = component,
                rawLine = line,
                userId = userId,
            )
        }
        return null
    }

    private val COMPONENT = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+""")
    private val USER_TOKEN = Regex("""\bu(\d+)\b""")
}
