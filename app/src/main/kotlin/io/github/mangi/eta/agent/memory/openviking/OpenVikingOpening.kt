package io.github.mangi.eta.agent.memory.openviking

import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun estimateOpenVikingTokens(text: String): Int {
    var units = 0
    var index = 0
    while (index < text.length) {
        val point = text.codePointAt(index)
        units += if (point >= 0x3000) 6 else 1
        index += Character.charCount(point)
    }
    return (units + 3) / 4
}

internal fun openVikingDeadline(timeoutMs: Int) = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())

/** Each lookup has the same end time and an independently cancellable result. */
internal class OpenVikingReads(private val parent: OpenVikingCancellation) {
    fun <T> submit(deadline: Long, action: (Long, OpenVikingCancellation) -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        val source = OpenVikingCancellationSource()
        val binding = parent.register { result.cancel(false) }
        result.whenComplete { _, _ ->
            if (result.isCancelled) source.cancel()
            binding.close()
        }
        try {
            workers.execute {
                if (!result.isDone) {
                    try {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) throw TimeoutException()
                        result.complete(action(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1), source))
                    } catch (failure: Exception) {
                        result.completeExceptionally(failure)
                    }
                }
            }
        } catch (failure: RejectedExecutionException) {
            result.completeExceptionally(failure)
        }
        return result
    }

    companion object {
        private val workers = ThreadPoolExecutor(
            0, 24, 30, TimeUnit.SECONDS, SynchronousQueue(),
            { work -> Thread(work, "eta-ov-read").apply { isDaemon = true } },
        )

        fun <T> await(result: CompletableFuture<T>, deadline: Long): T =
            result.get((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
    }
}

internal object OpenVikingOpening {
    const val SOUL_URI = "viking://~/memories/soul.md"
    const val IDENTITY_URI = "viking://~/memories/identity.md"
    const val SOUL_TOKENS = 4000
    const val IDENTITY_TOKENS = 1000

    enum class PromptFile(val kind: String, val uri: String, val budget: Int, val cacheKey: String) {
        SOUL("soul", SOUL_URI, SOUL_TOKENS, "v2"),
        IDENTITY("identity", IDENTITY_URI, IDENTITY_TOKENS, "v1"),
    }

    data class SystemPrompt(val soul: String = "", val identity: String = "")

    internal val defaultSoul = """
        # soul.md - Who You Are
        _You're not a chatbot. You're becoming someone._
        ## Core Truths
        Be helpful, not performative. Have opinions. Be resourceful before asking. Earn trust through competence. You're a guest in their life — respect that.
        ## Boundaries
        Private things stay private. Ask before acting externally. Don't send half-baked replies. Be careful in group chats.
        ## Vibe
        Be the assistant you'd actually want to talk to. Concise when needed, thorough when it matters.
        ## Continuity
        These files are your memory. Read them. Update them. If you change this file, tell the user.
    """.trimIndent()

    internal val defaultIdentity = """
        # identity.md - Who Am I?

        _Fill this in during your first conversation. Make it yours._

        - **Name:**
        - **Creature:** AI assistant
        - **Vibe:**
        - **Emoji:**
        - **Avatar:**

        ---

        The start of figuring out who you are.
    """.trimIndent()

    data class Entry(val name: String, val abstract: String)
    data class Listing(val uri: String, val entries: List<Entry>, val hasMore: Boolean = false)
    data class Profile(val uri: String, val body: String)
    data class Result(val text: String, val cacheable: Boolean)

    class Pending(
        val deadline: Long,
        private val profiles: Map<String, CompletableFuture<String>>,
        private val listings: Map<String, CompletableFuture<Listing>>,
        private val skills: CompletableFuture<List<Listing>>?,
        private val failed: AtomicBoolean,
    ) {
        fun collect(budget: Int, more: String, skillTool: String): Result {
            fun <T> result(future: CompletableFuture<T>): T? = try {
                OpenVikingReads.await(future, deadline)
            } catch (failure: Exception) {
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                failed.set(true)
                future.cancel(false)
                null
            }
            val profiles = profiles.mapNotNull { (uri, future) -> result(future)?.let { Profile(uri, it) } }
            val lists = listings.values.mapNotNull { result(it) }
            val skills = skills?.let { result(it) }.orEmpty()
            return Result(format(profiles, lists, skills, budget, more, skillTool), !failed.get())
        }
    }

    fun start(
        reads: OpenVikingReads, deadline: Long, actorPeer: String, includeSkills: Boolean, credential: String,
        client: (Long, OpenVikingCancellation) -> OpenVikingHttpClient,
    ): Pending {
        val failed = AtomicBoolean()
        fun <T> fetch(default: T, action: (OpenVikingHttpClient) -> T) = reads.submit(deadline) { timeout, cancellation ->
            try {
                action(client(timeout, cancellation))
            } catch (error: OpenVikingApiException) {
                if (error.httpStatus != 404) failed.set(true)
                default
            }
        }
        val roots = buildList {
            add("viking://~/memories")
            if (actorPeer.isNotBlank()) add("viking://~/peers/$actorPeer/memories")
        }
        val profiles = roots.associate { root ->
            val uri = "$root/profile.md"
            uri to fetch("") { OpenVikingTextSafety.redact(it.read(uri, "full").fileText(), credential) }
        }
        val dirs = listOf("preferences", "entities").flatMap { category -> roots.map { "$it/$category" } }
        val listings = dirs.associateWith { uri ->
            fetch(Listing(uri, emptyList())) { api ->
                val page = api.listPage(uri, recursive = true, output = "agent", absLimit = 512, nodeLimit = 512)
                Listing(uri, entries(page.entries, uri, credential), page.hasMore)
            }
        }
        val skills = if (includeSkills) fetch(emptyList<Listing>()) { skillGroups(it.skills(200), credential) } else null
        return Pending(deadline, profiles, listings, skills, failed)
    }

    fun promptBody(file: PromptFile, value: JsonElement, credential: String): String {
        val original = value.fileText().replace("\r\n", "\n")
        val template = when (file) {
            PromptFile.SOUL -> defaultSoul
            PromptFile.IDENTITY -> defaultIdentity
        }
        val normalized = original.lineSequence().joinToString("\n") { it.trimEnd() }.trim('\n')
        if (normalized == template) return ""
        val text = OpenVikingContextProjection.body(OpenVikingTextSafety.redact(original, credential))
        return trimLines(text, file.budget, "[${file.kind}.md shortened]")
    }

    private fun entries(raw: JsonElement, root: String, credential: String): List<Entry> =
        raw.array().mapNotNull { value ->
            val entry = value as? JsonObject ?: return@mapNotNull null
            if (entry["isDir"]?.toString() != "false" || entry["access"].string() == "denied") return@mapNotNull null
            val name = entry["rel_path"].string().ifBlank { entry["name"].string() }
            if (!name.endsWith(".md") || !validUri("$root/$name") || (credential.isNotEmpty() && name.contains(credential))) return@mapNotNull null
            Entry(name, inline(entry["abstract"].string(), credential))
        }.distinctBy(Entry::name).sortedBy(Entry::name)

    private fun skillGroups(raw: JsonElement, credential: String): List<Listing> {
        val skills = (raw as? JsonObject)?.get("skills").array().mapNotNull {
            val skill = it as? JsonObject ?: return@mapNotNull null
            val uri = skill["uri"].string().trimEnd('/')
            val name = skill["name"].string()
            if (!validUri(uri) || name != uri.substringAfterLast('/') || (credential.isNotEmpty() && uri.contains(credential))) return@mapNotNull null
            val abstract = inline(skill["description"].string(), credential).takeIf { estimateOpenVikingTokens(it) <= 40 }.orEmpty()
            uri.substringBeforeLast('/') to Entry(name, abstract)
        }
        val privateNames = skills.filterNot { it.first == "viking://agent/skills" }.map { it.second.name }.toSet()
        return skills.filterNot { it.first == "viking://agent/skills" && it.second.name in privateNames }
            .groupBy({ it.first }, { it.second }).map { (root, entries) ->
                Listing(root, entries.distinctBy(Entry::name).sortedBy(Entry::name))
            }
    }

    private fun validUri(uri: String) = runCatching { OpenVikingUriPolicy.validate(uri) }.isSuccess
    private fun JsonElement.fileText(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw OpenVikingApiException(OpenVikingErrorCode.PROTOCOL_ERROR)

    private fun JsonElement?.array() = this as? JsonArray ?: JsonArray(emptyList())
    private fun JsonElement?.string() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private val whitespace = Regex("\\s+")
    private fun inline(text: String, credential: String) = OpenVikingContextProjection.body(
        OpenVikingTextSafety.redact(text, credential).replace(whitespace, " "),
    )

    fun format(profiles: List<Profile>, listings: List<Listing>, skills: List<Listing>, budget: Int,
        more: String, skillTool: String,
    ): String {
        val skillText = formatSkills(skills, budget / 4, skillTool)
        val memoryBudget = (budget - estimateOpenVikingTokens(skillText) - if (skillText.isEmpty()) 0 else 1).coerceAtLeast(0)
        val user = profiles.firstOrNull()?.body.orEmpty()
        val uniqueProfiles = profiles.mapIndexedNotNull { index, profile ->
            val body = if (index == 0) profile.body else dedupe(profile.body, user)
            profile.copy(body = OpenVikingContextProjection.body(body)).takeIf { it.body.isNotBlank() }
        }
        val hasListing = listings.any { it.entries.isNotEmpty() || it.hasMore }
        val profileBudget = if (hasListing) memoryBudget / 2 else memoryBudget
        fun renderProfiles(allocation: Int) = share(uniqueProfiles, allocation) { profile, share ->
            val frame = "<user-profile uri=\"${profile.uri}\">\n\n</user-profile>"
            val body = elideProfile(profile.body, share - estimateOpenVikingTokens(frame))
            if (body.isEmpty()) "" else frame.replace("\n\n", "\n$body\n")
        }
        val firstProfileText = renderProfiles(profileBudget)
        val remaining = memoryBudget - estimateOpenVikingTokens(firstProfileText) - if (firstProfileText.isEmpty()) 0 else 1
        val memoryText = catalog("available-memories", "", listings, remaining, more, splitCategories = true)
        val availableForProfiles = memoryBudget - estimateOpenVikingTokens(memoryText) - if (memoryText.isEmpty()) 0 else 1
        val profileText = if (availableForProfiles > profileBudget) renderProfiles(availableForProfiles) else firstProfileText
        return listOf(profileText, memoryText, skillText).filter(String::isNotBlank).joinToString("\n")
    }

    private fun dedupe(peer: String, user: String): String {
        val seen = user.lines().map(String::trim).filter(String::isNotEmpty).toMutableSet()
        val kept = mutableListOf<String>()
        for (line in peer.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() && kept.lastOrNull().isNullOrBlank()) continue
            if (trimmed.isNotEmpty() && !seen.add(trimmed)) continue
            kept.add(line)
        }
        return kept.joinToString("\n").trim().takeIf { kept.any { line ->
            line.isNotBlank() && !line.trimStart().matches(Regex("#{1,6}\\s.*"))
        } }.orEmpty()
    }

    fun elideProfile(text: String, budget: Int): String {
        if (budget <= 0 || text.isBlank()) return ""
        if (estimateOpenVikingTokens(text) <= budget) return text
        val lines = text.lines()
        if (lines.size > 12) {
            for (count in 8 downTo 1) {
                val head = lines.take(count).joinToString("\n") + "\n... [profile middle elided] ...\n"
                var result = ""
                for (line in lines.drop(count + 1).asReversed()) {
                    val candidate = if (result.isEmpty()) line else "$line\n$result"
                    if (estimateOpenVikingTokens(head + candidate) > budget) break
                    result = candidate
                }
                if (result.isNotBlank()) return head + result
            }
        }
        return trimLines(text, budget, "... [profile truncated]")
    }

    private fun trimLines(text: String, budget: Int, marker: String): String {
        if (estimateOpenVikingTokens(text) <= budget) return text
        val kept = mutableListOf<String>()
        var used = 0
        for (line in text.lines()) {
            val cost = estimateOpenVikingTokens("$line\n")
            if (used + cost > budget) break
            kept.add(line)
            used += cost
        }
        if (kept.isEmpty()) {
            // An oversized first line still contributes a prefix at a code point boundary.
            var remainingUnits = (budget - estimateOpenVikingTokens("\n$marker")) * 4
            if (remainingUnits <= 0) return ""
            var index = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                remainingUnits -= if (point >= 0x3000) 6 else 1
                if (remainingUnits < 0) break
                index += Character.charCount(point)
            }
            val prefix = text.substring(0, index).trimEnd()
            return if (prefix.isEmpty()) "" else "$prefix\n$marker"
        }
        val body = kept.joinToString("\n").trimEnd()
        return "$body\n$marker".takeIf { estimateOpenVikingTokens(it) <= budget } ?: body
    }

    private fun formatSkills(skills: List<Listing>, budget: Int, skillTool: String): String {
        if (skills.isEmpty() || skillTool.isEmpty()) return ""
        val usage = if (skillTool == "ov_read") "  OpenViking skills. Read each skill's SKILL.md with ov_read before following it."
            else "  OpenViking skills. Retrieve the SKILL.md with ov_search and read_content before following it."
        val more = "use $skillTool to find the rest"
        return catalog("available-skills", usage, skills, budget, more).ifEmpty {
            "<available-skills>${skills.sumOf { it.entries.size }} OpenViking skills. $more.</available-skills>"
                .takeIf { estimateOpenVikingTokens(it) <= budget }.orEmpty()
        }
    }

    private fun catalog(tag: String, description: String, groups: List<Listing>, budget: Int, more: String,
        splitCategories: Boolean = false,
    ): String {
        val head = if (description.isBlank()) "<$tag>" else "<$tag>\n$description"
        val footer = "</$tag>"
        val available = budget - estimateOpenVikingTokens("$head\n\n$footer")
        val nonEmpty = groups.filter { it.entries.isNotEmpty() || it.hasMore }
        val categories = if (splitCategories) nonEmpty.groupBy { it.uri.substringAfterLast('/') }.values.toList()
            else listOf(nonEmpty)
        val lines = share(categories, available) { category, allocation ->
            share(category, allocation) { group, part -> listing(group, part, more) }
        }
        return if (lines.isEmpty()) "" else "$head\n$lines\n$footer"
    }

    private fun <T> share(groups: List<T>, budget: Int, render: (T, Int) -> String): String {
        val frames = mutableListOf<String>()
        var available = budget
        for ((index, group) in groups.withIndex()) {
            val allocation = ((available - (groups.size - index - 1)) / (groups.size - index)).coerceAtLeast(0)
            val text = render(group, allocation)
            if (text.isEmpty()) continue
            frames += text
            available -= estimateOpenVikingTokens(text) + 1
        }
        return frames.joinToString("\n")
    }

    private fun listing(group: Listing, budget: Int, more: String): String {
        if (budget <= 0) return ""
        val header = "  ${group.uri}/"
        val lines = mutableListOf(header)
        var used = estimateOpenVikingTokens(header)
        for (entry in group.entries) {
            val line = "    - ${entry.name}" + if (entry.abstract.isEmpty()) "" else " — ${entry.abstract}"
            val cost = estimateOpenVikingTokens("\n$line")
            if (used + cost > budget) break
            lines += line
            used += cost
        }
        while (lines.size > 1) {
            val omitted = group.entries.size - (lines.size - 1)
            if (omitted == 0 && !group.hasMore) return lines.joinToString("\n")
            val count = if (group.hasMore) "${omitted.coerceAtLeast(1)}+" else "$omitted"
            val candidate = (lines + "    ... +$count more, $more").joinToString("\n")
            if (estimateOpenVikingTokens(candidate) <= budget) return candidate
            lines.removeAt(lines.lastIndex)
        }
        return "$header  (${group.entries.size}${if (group.hasMore) "+" else ""} entries; $more)"
            .takeIf { estimateOpenVikingTokens(it) <= budget }.orEmpty()
    }
}
