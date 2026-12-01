package io.github.mangi.eta.agent.approval

import java.util.Locale

/** 在 Eta 的 POSIX 命令文本上分类，路径分析独立于运行 JVM 的文件系统。 */
internal object ShellRiskAnalyzer {
    private val assignment = Regex("^[A-Za-z_][A-Za-z0-9_]*=")
    private val shell = setOf("sh", "bash", "ash", "dash", "zsh", "ksh", "fish")
    private val interpreter = Regex("python(?:[23](?:\\.\\d+)?)?|node(?:js)?|perl|ruby|php|lua")
    private val wrappers = mapOf(
        "sudo" to setOf("-u", "-g", "-h", "-p", "-C", "-D", "-T", "--user", "--group", "--chdir"),
        "doas" to setOf("-u", "-C"), "su" to setOf("-s", "-g", "-G", "--shell", "--group"),
        "env" to setOf("-u", "-C", "--unset", "--chdir"),
        "timeout" to setOf("-k", "-s", "--kill-after", "--signal"), "busybox" to emptySet(),
        "nohup" to emptySet(), "command" to emptySet(), "exec" to setOf("-a"),
        "nice" to setOf("-n", "--adjustment"), "ionice" to setOf("-c", "-n", "-p"),
        "time" to setOf("-f", "-o", "--format", "--output"),
        "stdbuf" to setOf("-i", "-o", "-e"), "setsid" to emptySet(),
    )
    private val warningPatterns = listOf(
        Regex("""\bmkfs(?:\.\w+)?\b|\bdd\s+[^;\n]*(?:if|of)=""") to "磁盘级操作",
        Regex(""">\s*['"]?/dev/(?:sd|nvme|mmcblk|block)""") to "写入块设备",
        Regex("""\b(?:shutdown|reboot|halt|poweroff)\b""") to "系统关机或重启",
        Regex("""\bchmod\s+(?:-[^\s]+\s+)*(?:777|a\+rwx)\b|\bchmod\s+[^\n;]*-R[^\n;]*\s/(?:\s|$)""") to "高风险权限变更",
        Regex("""\bgit\b[^;&|\n]*\bpush\b[^;&|\n]*(?:--force(?:-with-lease)?\b|\s-f\b|\s\+\S)""") to "强制推送",
        Regex(""":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:""") to "危险的进程递归",
    )
    private val codeDelete = Regex("""\b(?:shutil\.rmtree|os\.(?:remove|unlink|rmdir|removedirs)|fs\.(?:rm|rmSync|unlink|unlinkSync|rmdir|rmdirSync)|rimraf|File\.delete)\b|\.(?:unlink|rmtree)\s*\(""")
    private val codeSend = Regex("""\b(?:requests|httpx|axios)\.(?:post|put|patch|delete)\b|smtplib|sendmail|nodemailer|twilio|slack_sdk|fetch\([^)]*method\s*:\s*['"](?:POST|PUT|PATCH|DELETE)""", RegexOption.IGNORE_CASE)
    private val codeInstall = Regex("""pip\.main|(?:subprocess|os\.system).*(?:pip|npm|apt|apk).*(?:install|add)""")
    private val httpHost = Regex("""https?://(?:[^/\s@]+@)?([^/:\s?#'"]+)""", RegexOption.IGNORE_CASE)
    private val writeFlags = setOf("-d", "-F", "-T", "--data", "--data-raw", "--data-binary", "--data-urlencode",
        "--data-ascii", "--form", "--form-string", "--json", "--upload-file", "--post-data", "--post-file", "--body-data", "--body-file")
    private val writeMethods = setOf("POST", "PUT", "PATCH", "DELETE")
    private val remotePrograms = setOf("ssh", "scp", "sftp", "rsync", "ftp", "lftp", "telnet", "nc", "ncat", "netcat", "socat")

    internal val moneyWords = Regex(
        """\b(?:pay|payments?|checkout|purchases?|orders?|transfers?|alipay|wxpay|wechatpay|stripe|paypal|billing|subscribe|recharge|refund|topup)\b|支付|付款|下单|下單|转账|轉帳|充值|购买|購買|结算|結算|退款|订阅|訂閱""",
        RegexOption.IGNORE_CASE,
    )

    fun assess(command: String): ToolRiskAssessment = assess(command, 0)

    private fun assess(command: String, depth: Int): ToolRiskAssessment {
        if (command.isBlank()) return ToolRiskAssessment.SAFE
        if (depth > 8) return risk(ToolRiskClass.REMOTE, "命令嵌套过深", warnings = listOf("无法核对内层命令"))
        val warnings = warningPatterns.filter { it.first.containsMatchIn(command) }.map { it.second }
        var result = if (warnings.isEmpty()) ToolRiskAssessment.SAFE else risk(ToolRiskClass.DESTRUCTIVE,
            warnings.joinToString("；"), warnings = warnings)
        for (compound in split(command, pipeline = false)) {
            val programs = split(compound, pipeline = true).map { unwrap(tokens(it), depth) }
            if (programs.zipWithNext().any { (left, right) ->
                    program(left.firstOrNull()) in setOf("curl", "wget") &&
                        (program(right.firstOrNull()) in shell || interpreter.matches(program(right.firstOrNull())))
                }) {
                result = ToolRiskAssessment.merge(result,
                    risk(ToolRiskClass.INSTALL, "运行远程下载内容", warnings = listOf("下载内容直接送入解释器")))
            }
            programs.forEach { result = ToolRiskAssessment.merge(result, simple(it, depth)) }
        }
        val heredoc = Regex("""<<-?\s*['"]?(\w+)['"]?\s*\n""").find(command)
        if (heredoc != null) {
            val body = command.substring(heredoc.range.last + 1).substringBefore("\n" + heredoc.groupValues[1])
            result = ToolRiskAssessment.merge(result, assessInline(body, depth + 1))
        }
        return promote(result, command)
    }

    private fun simple(words: List<String>, depth: Int): ToolRiskAssessment {
        val program = program(words.firstOrNull())
        val args = words.drop(1)
        val operands = operands(args)
        val verb = operands.firstOrNull()
        val result = when {
            program in shell || program == "su" -> {
                val script = args.indexOfFirst { it.matches(Regex("-[A-Za-z]*c[A-Za-z]*")) || it == "--command" }
                args.getOrNull(script + 1)?.takeIf { script >= 0 }?.let { assess(it, depth + 1) }
                    ?: ToolRiskAssessment.SAFE
            }
            interpreter.matches(program) -> {
                val index = args.indexOfFirst { it in setOf("-c", "-e", "--eval", "-r") }
                val module = args.indexOf("-m")
                when {
                    index >= 0 -> args.getOrNull(index + 1)?.let { assessInline(it, depth + 1) } ?: ToolRiskAssessment.SAFE
                    module >= 0 && depth < 8 -> simple(args.drop(module + 1), depth + 1)
                    else -> ToolRiskAssessment.SAFE
                }
            }
            program == "xargs" && depth < 8 -> {
                val inner = dropOptions(args, setOf("-I", "-n", "-L", "-P", "-d", "-E", "-s", "-a", "--replace", "--max-args"))
                simple(unwrap(inner + "<xargs-input>", depth + 1), depth + 1)
            }
            program == "rm" -> delete(operands)
            program in setOf("rmdir", "shred", "wipe", "truncate") -> delete(operands, scratchExempt = false)
            program == "find" && args.any { it in setOf("-delete", "-exec", "-execdir", "-ok", "-okdir") } -> {
                val roots = args.takeWhile { !it.startsWith("-") && it !in setOf("!", "(") }
                val executors = args.withIndex().filter { it.value in setOf("-exec", "-execdir", "-ok", "-okdir") }
                var finding = if ("-delete" in args) delete(roots.ifEmpty { listOf(".") }, scratchExempt = false) else ToolRiskAssessment.SAFE
                executors.forEach { (index, _) ->
                    val nested = args.drop(index + 1).takeWhile { it != ";" && it != "+" }
                    finding = ToolRiskAssessment.merge(finding, simple(unwrap(nested, depth + 1), depth + 1))
                }
                finding
            }
            program in setOf("pm", "am", "settings", "content", "svc", "cmd") -> androidMutation(program, args)
            program == "git" -> git(args)
            program in setOf("curl", "wget", "http", "https", "xh", "httpie") -> http(program, args)
            program in remotePrograms -> {
                val host = if (program in setOf("scp", "sftp", "rsync")) {
                    operands.firstOrNull { ':' in it && !it.matches(Regex("""^[A-Za-z]:[\\/].*""")) }
                } else operands.firstOrNull()
                if (program == "rsync" && host == null) ToolRiskAssessment.SAFE
                else risk(ToolRiskClass.REMOTE, "远程连接或复制", host?.substringBefore(':') ?: program,
                    rememberable = false)
            }
            program in setOf("mail", "mailx", "sendmail", "msmtp", "mutt", "swaks", "ssmtp") ->
                risk(ToolRiskClass.OUTBOUND, "发送邮件", operands.singleOrNull { '@' in it })
            program in setOf("gh", "aws", "gcloud", "az", "rclone", "ossutil", "lark", "lark-cli", "feishu", "feishu-cli") ->
                remoteCli(program, args, operands)
            program in setOf("npx", "bunx", "pnpx") ||
                program in setOf("apt", "apt-get", "apk", "dnf", "yum", "pip", "pip3", "pipx", "uv", "npm",
                    "pnpm", "yarn", "bun", "brew", "cargo", "gem", "go", "conda", "zypper", "opam", "pacman") &&
                (operands.take(2).any { it in setOf("install", "add", "update", "upgrade", "reinstall", "ci", "sync") } ||
                    program == "pacman" && args.any { it.startsWith("-S") }) ->
                risk(ToolRiskClass.INSTALL, "$program 安装或更新软件包", program, rememberable = false)
            program in setOf("npm", "pnpm", "yarn", "cargo", "twine", "docker", "podman", "flyctl", "vercel", "netlify") &&
                verb in setOf("publish", "upload", "push", "deploy", "release") ->
                risk(ToolRiskClass.OUTBOUND, "$program 发布内容", program, rememberable = false)
            program != "notify-send" && Regex("send|mailer|telegram|whatsapp|dingtalk|slack|discord|twilio|ntfy").containsMatchIn(program) ->
                risk(ToolRiskClass.OUTBOUND, "发送消息", program, rememberable = false)
            program == "crontab" && "-r" in args ->
                risk(ToolRiskClass.DESTRUCTIVE, "清除计划任务", "crontab")
            else -> ToolRiskAssessment.SAFE
        }
        return promote(result, words.joinToString(" "))
    }

    private fun remoteCli(program: String, args: List<String>, operands: List<String>): ToolRiskAssessment {
        val verbs = operands.map { it.removePrefix("+").lowercase(Locale.ROOT) }
        return when {
            verbs.any { it in setOf("rm", "delete", "purge", "remove", "terminate", "destroy") } ->
                risk(ToolRiskClass.DESTRUCTIVE, "$program 删除远程数据", program, rememberable = false)
            verbs.any { it in setOf("cp", "sync", "mv", "put", "upload", "copy", "move", "publish", "send",
                "invoke", "create", "edit", "comment", "merge", "update", "reply") } ||
                program == "gh" && "api" in verbs && args.any { it in setOf("-f", "-F", "--input", "--raw-field", "--field") } ->
                risk(ToolRiskClass.OUTBOUND, "$program 修改远程数据", program, rememberable = false)
            else -> ToolRiskAssessment.SAFE
        }
    }

    private fun assessInline(code: String, depth: Int): ToolRiskAssessment {
        var result = if (Regex("""(?:^|[;\n])\s*(?:rm|curl|wget|git|pip|npm|find|ssh|scp|rsync)\b""").containsMatchIn(code)) {
            assess(code, depth + 1)
        } else ToolRiskAssessment.SAFE
        if (codeDelete.containsMatchIn(code)) result = ToolRiskAssessment.merge(result,
            risk(ToolRiskClass.DESTRUCTIVE, "内联脚本删除文件", rememberable = false))
        if (codeSend.containsMatchIn(code)) result = ToolRiskAssessment.merge(result,
            risk(ToolRiskClass.OUTBOUND, "内联脚本发送数据", httpHost.find(code)?.groupValues?.get(1), rememberable = false))
        if (codeInstall.containsMatchIn(code)) result = ToolRiskAssessment.merge(result,
            risk(ToolRiskClass.INSTALL, "内联脚本安装软件", rememberable = false))
        return promote(result, code)
    }

    private fun http(program: String, args: List<String>): ToolRiskAssessment {
        val submits = args.withIndex().any { (i, arg) ->
            when {
                arg in setOf("-X", "--request", "--method") -> args.getOrNull(i + 1)?.uppercase(Locale.ROOT) in writeMethods
                arg.startsWith("--request=") || arg.startsWith("--method=") -> arg.substringAfter('=').uppercase(Locale.ROOT) in writeMethods
                arg.startsWith("-X") -> arg.drop(2).uppercase(Locale.ROOT) in writeMethods
                arg.substringBefore('=') in writeFlags -> true
                arg.length > 2 && arg.take(2) in setOf("-d", "-F", "-T") -> true
                program !in setOf("curl", "wget") -> arg.uppercase(Locale.ROOT) in writeMethods ||
                    Regex("""^[\w-]+(?:=|:=).+""").matches(arg)
                else -> false
            }
        }
        return if (submits) risk(ToolRiskClass.OUTBOUND, "HTTP 请求发送或修改数据",
            args.firstNotNullOfOrNull { httpHost.find(it)?.groupValues?.get(1) }) else ToolRiskAssessment.SAFE
    }

    private fun git(args: List<String>): ToolRiskAssessment {
        val rest = dropOptions(args, setOf("-C", "-c", "--git-dir", "--work-tree", "--namespace"))
        val tail = rest.drop(1)
        return when (rest.firstOrNull()) {
            "push" -> risk(ToolRiskClass.OUTBOUND, "推送 Git 变更", operands(tail).firstOrNull()?.let { "git:$it" })
            "clean" -> if (tail.any { it == "--force" || it.startsWith('-') && !it.startsWith("--") && 'f' in it }) {
                risk(ToolRiskClass.DESTRUCTIVE, "删除 Git 未追踪文件")
            } else ToolRiskAssessment.SAFE
            "reset" -> if ("--hard" in tail) risk(ToolRiskClass.DESTRUCTIVE, "丢弃 Git 工作区改动") else ToolRiskAssessment.SAFE
            "restore" -> if (tail.isNotEmpty()) risk(ToolRiskClass.DESTRUCTIVE, "覆盖 Git 工作区文件") else ToolRiskAssessment.SAFE
            "checkout" -> if (tail.any { it == "--" || it == "." || it == "-f" }) risk(ToolRiskClass.DESTRUCTIVE, "覆盖 Git 工作区文件") else ToolRiskAssessment.SAFE
            "branch" -> if ("-D" in tail) risk(ToolRiskClass.DESTRUCTIVE, "删除 Git 分支") else ToolRiskAssessment.SAFE
            "stash" -> if (tail.firstOrNull() in setOf("drop", "clear")) risk(ToolRiskClass.DESTRUCTIVE, "删除 Git 暂存项") else ToolRiskAssessment.SAFE
            else -> ToolRiskAssessment.SAFE
        }
    }

    private fun androidMutation(program: String, args: List<String>): ToolRiskAssessment {
        if (program == "cmd") {
            val service = args.firstOrNull()
            return when (service) {
                "package" -> androidMutation("pm", args.drop(1))
                "activity" -> androidMutation("am", args.drop(1))
                "settings", "content" -> androidMutation(service, args.drop(1))
                else -> ToolRiskAssessment.SAFE
            }
        }
        val tail = dropOptions(args, setOf("--user"))
        val action = tail.firstOrNull().orEmpty()
        val parameters = operands(dropOptions(tail.drop(1), setOf("--user", "--flags")))
        val target = when {
            program == "pm" && (action in setOf("clear", "uninstall") || action.startsWith("disable")) ->
                parameters.lastOrNull()
            program == "am" && (action == "force-stop" || action.startsWith("kill")) -> parameters.lastOrNull()
            program == "settings" && action in setOf("put", "delete") ->
                parameters.take(2).takeIf { it.isNotEmpty() }?.joinToString("/")
            program == "content" && action in setOf("delete", "update") ->
                args.getOrNull(args.indexOf("--uri") + 1)?.takeIf { "--uri" in args }?.substringBefore('?')
            program == "svc" && tail.lastOrNull() == "disable" -> action
            else -> return ToolRiskAssessment.SAFE
        }
        return risk(ToolRiskClass.DESTRUCTIVE, "$program $action 修改设备或应用状态", target,
            rememberable = !target.isNullOrBlank())
    }

    private fun delete(raw: List<String>, scratchExempt: Boolean = true): ToolRiskAssessment {
        val paths = raw.map(::normalizeShellPath).filterNot { scratchExempt && it.isScratch() }
        if (paths.isEmpty()) return ToolRiskAssessment.SAFE
        val broad = paths.any { it in setOf("/", ".", "/root", "/home", "/etc", "/usr", "/var", "/data", "/data/data", "/system", "/sdcard", "/storage/emulated/0", "\$HOME", "\${HOME}", "~", "/*") || '*' in it }
        val target = paths.singleOrNull()?.takeIf { it.startsWith('/') && it.none { char -> char in "$*?[" } }
        return risk(ToolRiskClass.DESTRUCTIVE, "删除或清空文件", target,
            warnings = if (broad) listOf("删除范围包含目录根或通配符") else emptyList(),
            rememberable = target != null)
    }

    private fun String.isScratch(): Boolean =
        listOf("/tmp", "/var/tmp").any { startsWith("$it/") && length > it.length + 1 } &&
            none { it in "$~" }

    private fun normalizeShellPath(raw: String): String {
        val path = when {
            raw.startsWith("\$TMPDIR/") -> "/tmp/" + raw.drop(8)
            raw.startsWith("\${TMPDIR}/") -> "/tmp/" + raw.drop(10)
            else -> raw
        }
        val parts = ArrayDeque<String>()
        for (piece in path.split('/')) when (piece) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty() && parts.last() != "..") parts.removeLast()
                else if (!path.startsWith('/')) parts.addLast(piece) else Unit
            else -> parts.addLast(piece)
        }
        return (if (path.startsWith('/')) "/" else "") + parts.joinToString("/").ifEmpty { if (path.startsWith('/')) "" else "." }
    }

    private fun promote(result: ToolRiskAssessment, text: String): ToolRiskAssessment =
        if (result.riskClass in setOf(ToolRiskClass.OUTBOUND, ToolRiskClass.REMOTE) && moneyWords.containsMatchIn(text)) {
            result.copy(riskClass = ToolRiskClass.MONEY, reason = "疑似资金操作；" + result.reason)
        } else result

    private fun risk(
        kind: ToolRiskClass, reason: String, target: String? = null,
        warnings: List<String> = emptyList(), rememberable: Boolean = true,
    ) = ToolRiskAssessment(kind, reason, target, warnings, rememberable)

    private fun program(word: String?) = word.orEmpty().substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)

    private fun operands(args: List<String>): List<String> {
        val end = args.indexOf("--")
        return if (end < 0) args.filterNot { it.startsWith('-') } else
            args.take(end).filterNot { it.startsWith('-') } + args.drop(end + 1)
    }

    private fun unwrap(words: List<String>, depth: Int): List<String> {
        var rest = words
        while (rest.isNotEmpty()) {
            val head = program(rest.first())
            if (head == "su" && rest.any { it == "-c" || it == "--command" }) return rest
            if (head == "env" && depth < 8) {
                val splitAt = rest.indexOfFirst { it == "-S" || it == "--split-string" }
                if (splitAt >= 0 && splitAt + 1 < rest.size) {
                    rest = tokens(rest[splitAt + 1]) + rest.drop(splitAt + 2)
                    continue
                }
            }
            rest = when {
                assignment.containsMatchIn(rest.first()) || head in setOf("!", "{", "(") -> rest.drop(1)
                head !in wrappers -> return rest
                head in setOf("timeout", "su") -> dropOptions(rest.drop(1), wrappers.getValue(head)).drop(1)
                else -> dropOptions(rest.drop(1), wrappers.getValue(head))
            }
        }
        return rest
    }

    private fun dropOptions(args: List<String>, valueOptions: Set<String>): List<String> {
        var i = 0
        while (i < args.size) {
            val token = args[i]
            if (token == "--") return args.drop(i + 1)
            if (!token.startsWith('-') || token == "-") return args.drop(i)
            i += if (token in valueOptions) 2 else 1
        }
        return emptyList()
    }

    private fun split(text: String, pipeline: Boolean): List<String> {
        val result = mutableListOf<String>()
        var quote: Char? = null
        var start = 0
        var i = 0
        while (i < text.length) {
            val char = text[i]
            if (char == '\\' && quote != '\'') { i += 2; continue }
            if (quote != null) {
                if (char == quote) quote = null
            } else if (char == '\'' || char == '"' || char.code == 96) {
                quote = char
            } else {
                val length = if (pipeline) {
                    if (char == '|' && text.getOrNull(i + 1) != '|' && text.getOrNull(i - 1) != '|') 1 else 0
                } else when {
                    text.startsWith("&&", i) || text.startsWith("||", i) -> 2
                    char == ';' || char == '\n' || char == '&' && text.getOrNull(i - 1) != '>' && text.getOrNull(i + 1) != '>' -> 1
                    else -> 0
                }
                if (length > 0) {
                    result += text.substring(start, i)
                    i += length
                    start = i
                    continue
                }
            }
            i++
        }
        result += text.substring(start)
        return result
    }

    private fun tokens(text: String): List<String> {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var started = false
        var i = 0
        fun flush() {
            if (started) words += current.toString()
            current.clear()
            started = false
        }
        while (i < text.length) {
            val char = text[i++]
            when {
                char == '\\' && quote != '\'' && i < text.length -> {
                    val escaped = text[i++]
                    if (escaped != '\n') { current.append(escaped); started = true }
                }
                quote != null -> if (char == quote) quote = null else current.append(char)
                char == '\'' || char == '"' -> { quote = char; started = true }
                char.isWhitespace() -> flush()
                !started && char == '#' -> break
                else -> { current.append(char); started = true }
            }
        }
        flush()
        return words
    }
}
