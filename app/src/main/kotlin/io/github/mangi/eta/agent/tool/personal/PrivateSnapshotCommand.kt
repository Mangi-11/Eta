package io.github.mangi.eta.agent.tool.personal

import io.github.mangi.eta.data.model.ToolRecipeTemplate.shellQuote

/** 先检查普通命名空间，缺失时从 init 的挂载命名空间取同一个文件。 */
internal fun snapshotCommand(source: String, destination: String, maxBytes: Long, includeSidecars: Boolean): String =
    buildString {
        append("source=").append(shellQuote(source)).append("; ")
        append("[ ! -L \"\$source\" ] || exit 22; ")
        append("if [ ! -f \"\$source\" ]; then source=")
            .append(shellQuote("/proc/1/root$source")).append("; fi; ")
        append("[ ! -L \"\$source\" ] && [ -f \"\$source\" ] || exit 21; ")
        // 检查应用私有目录到目标文件之间的各级目录，允许系统用户目录和 init 根目录自身为链接。
        val privateParents = source.split('/').count(String::isNotEmpty) - 4
        append("parent=\"\$source\"; ")
        repeat(privateParents.coerceAtLeast(0)) {
            append("parent=\"\${parent%/*}\"; [ ! -L \"\$parent\" ] || exit 22; ")
        }
        append("copy_bounded() { ")
        append("[ \"\$(stat -c %s \"\$1\")\" -le ").append(maxBytes).append(" ] || return 23; ")
        append("head -c ").append(maxBytes + 1).append(" \"\$1\" > \"\$2\" && ")
        append("[ \"\$(stat -c %s \"\$2\")\" -le ").append(maxBytes).append(" ]; }; ")
        append("copy_bounded \"\$source\" ").append(shellQuote(destination)).append(" || exit 24; ")
        if (includeSidecars) {
            // SQLite 重建共享索引。仅复制数据与 WAL，不复制运行中进程的共享内存文件。
            listOf("-wal", "-journal").forEach { suffix ->
                val target = shellQuote(destination + suffix)
                append("sidecar=\"\$source").append(suffix).append("\"; ")
                append("[ ! -L \"\$sidecar\" ] || exit 25; ")
                append("if [ -f \"\$sidecar\" ]; then ")
                append("copy_bounded \"\$sidecar\" ").append(target).append(" || exit 26; ")
                append("else rm -f ").append(target).append(" || exit 27; fi; ")
            }
        }
    }
