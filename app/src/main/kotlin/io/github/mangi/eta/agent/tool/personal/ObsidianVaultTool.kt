package io.github.mangi.eta.agent.tool.personal

import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import org.json.JSONObject

/** 只在共享存储的显式资料库内巡检 Markdown，并限制遍历及读取预算。 */
internal class ObsidianVaultTool(private val sharedStorage: Path) {
    fun execute(args: JSONObject): JSONObject {
        val mode = args.optString("mode", "recent")
        val query = args.optString("query").trim().take(200)
        if (mode !in setOf("recent", "todos", "search") || mode == "search" && query.isEmpty()) {
            return patrolError("INVALID_ARGUMENT", "请提供有效的巡检模式；文本搜索需要 query")
        }
        val vault = resolveVault(sharedStorage, args.optString("vault_path"))
            ?: return patrolError("VAULT_UNAVAILABLE", "资料库不在共享存储中，或缺少读取权限")
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        return runCatching {
            val notes = mutableListOf<Note>()
            var visited = 0
            var examinedNotes = 0
            var truncated = false
            fun walk(directory: Path, depth: Int) {
                if (depth > 12) {
                    truncated = true
                    return
                }
                Files.newDirectoryStream(directory).use { entries ->
                    for (entry in entries) {
                        if (++visited > 4_096 || examinedNotes >= 500) {
                            truncated = true
                            break
                        }
                        if (entry.fileName.toString().startsWith('.') || Files.isSymbolicLink(entry)) continue
                        if (Files.isDirectory(entry, NOFOLLOW_LINKS)) {
                            runCatching { walk(entry, depth + 1) }.onFailure { truncated = true }
                        } else if (entry.fileName.toString().endsWith(".md", ignoreCase = true) &&
                            Files.isRegularFile(entry, NOFOLLOW_LINKS)) {
                            examinedNotes++
                            val bytes = Files.size(entry)
                            if (bytes <= MAX_NOTE_BYTES) {
                                notes += Note(entry, Files.getLastModifiedTime(entry, NOFOLLOW_LINKS).toMillis(), bytes.toInt())
                            } else truncated = true
                        }
                    }
                }
            }
            walk(vault, 0)
            var remainingBytes = 8 * 1024 * 1024
            val items = notes.sortedByDescending(Note::modifiedAt).asSequence().takeWhile { note ->
                val withinBudget = note.bytes <= remainingBytes
                if (!withinBudget) truncated = true
                withinBudget
            }.flatMap { note ->
                remainingBytes -= note.bytes
                val text = readBoundedUtf8(note.path, note.bytes) ?: return@flatMap emptySequence()
                val title = note.path.fileName.toString().substringBeforeLast('.')
                fun item() = JSONObject()
                    .put("title", title.take(200))
                    .put("path", vault.relativize(note.path).toString().take(512))
                    .put("modified_at", note.modifiedAt)
                when (mode) {
                    "recent" -> sequenceOf(item().put("excerpt", text.trim().take(400)))
                    "todos" -> text.lineSequence().mapIndexedNotNull { index, line ->
                        todo.matchEntire(line)?.groupValues?.get(1)?.let {
                            item().put("line", index + 1).put("text", it.take(400))
                        }
                    }
                    else -> text.lineSequence().mapIndexedNotNull { index, line ->
                        val match = line.indexOf(query, ignoreCase = true)
                        if (match < 0) null else item().put("line", index + 1)
                            .put("excerpt", line.drop((match - 100).coerceAtLeast(0)).take(400).trim())
                    }
                }
            }.take(limit).toList()
            patrolResult(AgentPatrolToolCatalog.OBSIDIAN, items)
                .put("mode", mode).put("scanned_files", examinedNotes).put("scan_limited", truncated)
        }.getOrElse { patrolError("VAULT_UNAVAILABLE", "无法读取资料库") }
    }

    private data class Note(val path: Path, val modifiedAt: Long, val bytes: Int)

    companion object {
        private const val MAX_NOTE_BYTES = 256 * 1024
        private val todo = Regex("""\s*[-+*]\s+\[ ]\s+(.+)""")

        internal fun resolveVault(sharedStorage: Path, requested: String): Path? = runCatching {
            val root = sharedStorage.toAbsolutePath().normalize()
            val path = Paths.get(requested.ifBlank { "Documents/Obsidian Vault" })
            if (path.any { it.toString() == ".." } || requested.length > 512) return null
            val absolute = root.resolve(path).normalize()
            if (absolute == root || !absolute.startsWith(root)) return null
            val relative = root.relativize(absolute)
            var candidate = root.toRealPath()
            for (component in relative) {
                if (component.toString().startsWith('.')) return null
                candidate = candidate.resolve(component)
                if (!Files.isDirectory(candidate, NOFOLLOW_LINKS)) return null
            }
            candidate
        }.getOrNull()
    }
}

/** 限制实际读取量，并拒绝最终目标为符号链接。 */
internal fun readBoundedUtf8(path: Path, maxBytes: Int): String? = runCatching {
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > maxBytes) return null
    Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var remaining = maxBytes + 1
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(remaining, buffer.size))
            if (read < 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
        if (remaining == 0) null else output.toString(Charsets.UTF_8.name())
    }
}.getOrNull()
