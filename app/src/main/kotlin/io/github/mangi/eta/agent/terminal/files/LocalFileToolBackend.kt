package io.github.mangi.eta.agent.terminal.files

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

internal class LocalFileToolBackend(
    workspace: File,
    home: File = workspace,
    override val environment: String = "android",
    override val identity: String = "user",
    private val isCancelled: () -> Boolean = { false },
) : FileToolBackend {
    private val workspace = workspace.canonicalFile
    private val home = home.canonicalFile

    override fun resolve(path: String): String {
        checkActive()
        if (path.indexOf('\u0000') >= 0) throw FileToolException("INVALID_PATH", "路径包含无效字符")
        val candidate = when {
            path.isEmpty() -> workspace
            path == "~" -> home
            path.startsWith("~/") -> File(home, path.substring(2))
            File(path).isAbsolute -> File(path)
            else -> File(workspace, path)
        }.canonicalFile
        return candidate.path
    }

    override fun stat(path: String): FileToolStat = metadata(File(resolve(path)).toPath())

    override fun readBytes(path: String, offset: Long, limit: Int): ByteArray {
        require(offset >= 0 && limit in 1..MAX_READ_BYTES)
        val file = File(resolve(path))
        if (metadata(file.toPath()).kind != FileToolKind.FILE) {
            throw FileToolException("NOT_REGULAR_FILE", "目标不是普通文件")
        }
        return RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            val bytes = ByteArray(minOf(limit.toLong(), (input.length() - offset).coerceAtLeast(0)).toInt())
            var count = 0
            while (count < bytes.size) {
                checkActive()
                val read = input.read(bytes, count, bytes.size - count)
                if (read < 0) break
                count += read
            }
            if (count == bytes.size) bytes else bytes.copyOf(count)
        }
    }

    override fun list(path: String, offset: Int, limit: Int): FileToolDirectoryPage {
        require(offset >= 0 && limit in 1..MAX_DIRECTORY_PAGE)
        val directory = File(resolve(path)).toPath()
        val info = metadata(directory)
        if (info.kind != FileToolKind.DIRECTORY) throw FileToolException("NOT_DIRECTORY", "目标不是目录")
        val entries = ArrayList<FileToolStat>(limit)
        var position = 0
        var hasMore = false
        Files.newDirectoryStream(directory).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                checkActive()
                val entry = iterator.next()
                if (position < offset) {
                    position++
                    continue
                }
                if (entries.size == limit) {
                    hasMore = true
                    break
                }
                entries += metadata(entry)
                position++
            }
        }
        return FileToolDirectoryPage(entries, position, hasMore, info.revision)
    }

    override fun write(
        path: String,
        bytes: ByteArray,
        append: Boolean,
    ): FileToolWriteResult = synchronized(writeLock) {
        checkActive()
        val target = File(resolve(path)).toPath()
        val existing = try { metadata(target) } catch (_: NoSuchFileException) { null }
        if (existing != null && existing.kind != FileToolKind.FILE) {
            throw FileToolException("NOT_REGULAR_FILE", "目标不是普通文件")
        }
        target.parent?.let(Files::createDirectories)
        if (append) {
            checkActive()
            FileOutputStream(target.toFile(), true).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            return@synchronized FileToolWriteResult(metadata(target), atomic = false)
        }
        val temporary = Files.createTempFile(target.parent, ".eta-write-", ".tmp")
        try {
            FileOutputStream(temporary.toFile()).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (existing != null) {
                // 尽量保留原有 POSIX 权限；Android 共享存储不支持时静默忽略，不阻断正常写入。
                try {
                    val permissions = Files.getPosixFilePermissions(target)
                    if (Files.getPosixFilePermissions(temporary) != permissions) {
                        Files.setPosixFilePermissions(temporary, permissions)
                    }
                } catch (_: Exception) {
                }
            }
            checkActive()
            val atomic = try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                false
            }
            FileToolWriteResult(metadata(target), atomic = atomic)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun metadata(path: Path): FileToolStat {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val kind = when {
            attributes.isSymbolicLink -> FileToolKind.SYMLINK
            attributes.isRegularFile -> FileToolKind.FILE
            attributes.isDirectory -> FileToolKind.DIRECTORY
            else -> FileToolKind.OTHER
        }
        return FileToolStat(
            path = path.toAbsolutePath().toString(),
            name = path.fileName?.toString().orEmpty(),
            kind = kind,
            sizeBytes = attributes.size(),
            revision = "${attributes.lastModifiedTime()}:${attributes.size()}:${attributes.fileKey()}",
        )
    }

    override fun checkActive() {
        if (isCancelled() || Thread.currentThread().isInterrupted) throw InterruptedException("文件操作已取消")
    }

    private companion object {
        val writeLock = Any()
        const val MAX_READ_BYTES = 16 * 1024 * 1024
        const val MAX_DIRECTORY_PAGE = 200
    }
}
