package io.github.mangi.eta.agent.approval

import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import org.json.JSONArray
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.mcp.McpRunTool
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.repository.AgentStateFile
import java.util.Locale
import org.json.JSONObject

/** 按实际工具和动作分类，当前工具的安全限制仍独立执行。 */
internal object ToolRiskClassifier {
    private val destructive = Regex("""\b(?:delete|remove|drop|purge|destroy|erase|discard|unsubscribe|deactivate|wipe)\b|clear.all|cancel.order|删除|刪除|移除|清空|注销|註銷|解绑|退订""", RegexOption.IGNORE_CASE)
    private val outbound = Regex("""\b(?:send|post|publish|reply|comment|email|notify|message|create.issue|merge|submit|share)\b|发送|發送|发布|發佈|回复|回覆|投递|转发|评论|提交""", RegexOption.IGNORE_CASE)
    private val credentials = Regex("""log[\s_-]*in|sign[\s_-]*in|passw|(?:^|\W)(?:pwd|otp|pin|cvv|cvc)(?:\W|$)|verification[\s_-]*code|one[\s_-]*time|security[\s_-]*code|sms[\s_-]*code|captcha|登录|登陆|登入|密[码碼]|口令|验证码|驗證碼|校验码|动态码|簡訊碼|短信码|图形码|安全码""", RegexOption.IGNORE_CASE)
    private val writing = setOf("POST", "PUT", "PATCH", "DELETE")
    private val guiTools = setOf("tap_element", "long_press_element", "tap", "tap_area", "type_text", "input_text",
        "replace_text", "paste_text", "clear_text", "press_key", "browser_use")
    private val browserMutations = setOf("click", "type", "submit", "login", "hand_over")
    private val targetKeys = arrayOf("target", "recipient", "to", "phone_number", "number", "event_id", "note_id",
        "alarm_id", "path", "task_id", "recipe", "uri", "url", "package_name", "name", "id")
    private val actionWords = setOf("action", "method", "intent", "operation", "label", "selector", "field",
        "description", "reason", "title", "hint", "target_text", "button_text", "text", "url", "uri")

    fun classify(
        call: AgentModelClient.ToolCall, observedTarget: String? = null, mcpTool: McpRunTool? = null,
    ): ToolRiskAssessment {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrElse {
            return if (isReadOnly(call.name)) ToolRiskAssessment.SAFE else
                invalidArguments()
        }
        return if (mcpTool == null) classify(call.name, args, observedTarget)
            else classifyMcp(mcpTool.definition.name, "${mcpTool.server.id}/${mcpTool.definition.name}", args)
    }

    fun classify(name: String, args: JSONObject, observedTarget: String? = null): ToolRiskAssessment =
        classify(name, args, observedTarget, 0)

    private fun classify(name: String, args: JSONObject, observedTarget: String?, depth: Int): ToolRiskAssessment {
        if (name in AgentToolGroupCatalog.discoveryNames) return ToolRiskAssessment.SAFE
        if (name == AgentToolGroupCatalog.CALL) {
            if (depth >= 4) return risk(ToolRiskClass.REMOTE, "工具嵌套过深", rememberable = false)
            val target = args.text("name") ?: return invalidArguments()
            val arguments = if (args.has("arguments")) args.optJSONObject("arguments") else JSONObject()
            return if (arguments == null) {
                if (isReadOnly(target)) ToolRiskAssessment.SAFE else invalidArguments()
            } else classify(target, arguments, observedTarget, depth + 1)
        }
        val lowerName = name.lowercase(Locale.ROOT)
        val action = args.optString("action").lowercase(Locale.ROOT)
        val target = targetKeys.firstNotNullOfOrNull { key -> args.text(key)?.let { raw ->
            if (key == "uri" || key == "url") safeUriTarget(raw) else raw.take(220)
        } }
        val semantics = args.keys().asSequence().filter { it.lowercase(Locale.ROOT) in actionWords }
            .mapNotNull { args.text(it) }.joinToString(" ")
        val words = semantics.replace('_', '-')
        val money = ShellRiskAnalyzer.moneyWords.containsMatchIn(words)
        return when {
            lowerName in setOf("terminal", "terminal_job", "terminal_daemon") -> ShellRiskAnalyzer.assess(args.optString("command"))
            lowerName == "assistant_state_write" && AgentStateFile.fromName(args.optString("file")) == AgentStateFile.SOUL ->
                risk(ToolRiskClass.DESTRUCTIVE, "修改助理人格文件", AgentStateFile.SOUL.fileName, false)
            lowerName == "ov_memory_forget" || lowerName.startsWith("delete_") ||
                lowerName == "eta_delete_recipe" || lowerName == "eta_author_tool" && action == "delete" ||
                lowerName in setOf("calendar", "scheduled_tasks") && action in setOf("delete", "remove", "clear") ||
                lowerName == "memory_write" && action == "clear" ->
                risk(ToolRiskClass.DESTRUCTIVE, "删除用户数据", target)
            lowerName in setOf("send_sms", "make_call") ->
                risk(if (money) ToolRiskClass.MONEY else ToolRiskClass.OUTBOUND, "发送短信或拨打电话", target)
            lowerName == "open_uri" || lowerName == "browser_use" && action == "navigate" -> {
                val scheme = args.text(if (lowerName == "open_uri") "uri" else "url")
                    .orEmpty().substringBefore(':').lowercase(Locale.ROOT)
                when (scheme) {
                    "alipay", "alipays", "weixin", "wxpay", "wechatpay", "paypal", "upi" ->
                        risk(ToolRiskClass.MONEY, "打开付款应用", scheme, rememberable = false)
                    "tel", "sms", "smsto", "mms", "mailto" -> risk(ToolRiskClass.OUTBOUND, "打开外发操作", target)
                    else -> ToolRiskAssessment.SAFE
                }
            }
            lowerName in setOf("set_setting", "app_state_control", "set_device_state") ->
                risk(ToolRiskClass.DESTRUCTIVE, "修改设备或应用状态",
                    target ?: listOf(args.optString("namespace"), args.optString("key")).filter(String::isNotBlank)
                        .joinToString("/").ifBlank { null })
            lowerName in AgentLocalTools.DEVICE_SENSITIVE_ACTION_TOOL_NAMES ||
                lowerName in setOf("set_volume", "media_control", "set_alarm") ->
                risk(ToolRiskClass.REMOTE, "修改设备状态或用户数据", target, rememberable = false)
            lowerName == "present_to_user" -> when {
                money -> handoff(ToolRiskClass.MONEY, "需要用户确认付款")
                credentials.containsMatchIn(words) || action == "hand_over" ->
                    handoff(ToolRiskClass.SAFE, "需要用户操作登录或验证界面")
                else -> ToolRiskAssessment.SAFE
            }
            lowerName in guiTools -> {
                val relevant = "$words ${observedTarget.orEmpty()}"
                val guiMoney = ShellRiskAnalyzer.moneyWords.containsMatchIn(relevant)
                val mutable = lowerName != "browser_use" || action in browserMutations
                when {
                    !mutable -> ToolRiskAssessment.SAFE
                    guiMoney -> handoff(ToolRiskClass.MONEY, "需要用户确认付款")
                    credentials.containsMatchIn(relevant) || action == "hand_over" || action == "login" ->
                        handoff(ToolRiskClass.SAFE, "需要用户操作登录或验证界面")
                    destructive.containsMatchIn(relevant) -> risk(ToolRiskClass.DESTRUCTIVE, "界面操作会删除或清空数据", rememberable = false)
                    outbound.containsMatchIn(relevant) || args.optBoolean("submit") ->
                        risk(ToolRiskClass.OUTBOUND, "界面操作可能发送或提交内容", rememberable = false)
                    else -> ToolRiskAssessment.SAFE
                }
            }
            lowerName.startsWith("mcp_") -> {
                val operation = if (lowerName.startsWith("mcp__")) name.drop(5).substringAfter("__")
                    else name.drop(4).substringAfter('_').substringBeforeLast('_')
                classifyMcp(operation, name, args)
            }
            lowerName in setOf("skills_install_from_github", "skill_github_install", "install_skill", "install_app") ->
                risk(ToolRiskClass.INSTALL, "安装外部内容", target)
            else -> ToolRiskAssessment.SAFE
        }
    }

    private fun classifyMcp(operation: String, target: String, args: JSONObject): ToolRiskAssessment {
        val details = "$operation ${args.toString().take(32_000)}".replace('_', ' ').replace('-', ' ')
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
        val method = args.optString("method").uppercase(Locale.ROOT)
        return when {
            ShellRiskAnalyzer.moneyWords.containsMatchIn(details) -> risk(ToolRiskClass.MONEY, "MCP 资金操作", target)
            destructive.containsMatchIn(details) || method == "DELETE" -> risk(ToolRiskClass.DESTRUCTIVE, "MCP 删除或清空数据", target)
            outbound.containsMatchIn(details) || method in writing -> risk(ToolRiskClass.OUTBOUND, "MCP 向外部发送或修改数据", target)
            else -> ToolRiskAssessment.SAFE
        }
    }

    private fun invalidArguments(): ToolRiskAssessment = ToolRiskAssessment(
        ToolRiskClass.REMOTE, "工具参数不是有效的 JSON 对象",
        warnings = listOf("无法核对操作参数"), rememberable = false,
    )

    private fun isReadOnly(name: String): Boolean =
        name in AgentToolGroupCatalog.discoveryNames || name in AgentPatrolToolCatalog.names ||
            name in setOf("assistant_state_read", "read_file", "stat_file", "read_image",
            "list_directory", "glob_files", "grep_files", "get_current_context", "fetch_url", "web_search",
            "ov_memory_recall", "ov_search", "ov_read", "ov_list", "ov_grep", "ov_glob")

    private val secretKey = Regex(
        "passw|passphrase|secret|token|authorization|api.?key|credential|cookie|otp|captcha|verif|pin|cvv|cvc|密码|验证码|密钥|令牌",
        RegexOption.IGNORE_CASE,
    )
    private val privateTextKeys = setOf("body", "content", "text", "message", "password", "value", "headers", "data")
    private val secretArgument = Regex(
        """(?i)(?:(?:--?[\w-]*?(?:password|token|secret|api[_-]?key|otp|cookie|authorization)[\w-]*)(?:\s+|=)|(?:[\w-]*(?:password|token|secret|api[_-]?key|authorization|cookie)[\w-]*)\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^;\s&|]+)"""
    )
    private val bearer = Regex("""(?i)\b(?:bearer|basic)\s+[\w+=./_-]+""")
    private val payloadOption = Regex("""(?i)(?:--(?:data(?:-[a-z]+)?|json|form(?:-string)?|header|body|user)(?:\s+|=)|(?<!\S)-(?:d|H|F|u)\s*)(?:"[^"]*"|'[^']*'|[^;\s&|]+)""")
    private val urlCredentials = Regex("""(?i)(https?://)[^/\s@]+@""")
    private val urlQuery = Regex("""(?i)(https?://[^\s?"']+)\?[^\s"']*""")

    fun argumentsPreview(call: AgentModelClient.ToolCall): String {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull() ?: return "Invalid JSON"
        return redactObject(args, 0).toString().replace("\\/", "/").take(640)
    }

    private fun redactObject(args: JSONObject, depth: Int): JSONObject = JSONObject().apply {
        args.keys().asSequence().take(12).forEach { key ->
            val value = args.opt(key)
            put(key.take(60), if (secretKey.containsMatchIn(key) || key.lowercase(Locale.ROOT) in privateTextKeys) {
                "[redacted]"
            } else previewValue(value, depth))
        }
    }

    private fun previewValue(value: Any?, depth: Int): Any = when (value) {
        is JSONObject -> if (depth >= 2) "[object]" else redactObject(value, depth + 1)
        is JSONArray -> if (depth >= 2) "[array]" else JSONArray().apply {
            for (i in 0 until minOf(value.length(), 5)) put(previewValue(value.opt(i), depth + 1))
        }
        is String -> urlQuery.replace(urlCredentials.replace(payloadOption.replace(
            secretArgument.replace(bearer.replace(value.take(4096), "[redacted]"), "[redacted]"), "[redacted]"),
            "$1[redacted]@"), "$1?[redacted]").take(220)
        is Number, is Boolean -> value
        else -> JSONObject.NULL
    }

    fun preview(name: String, assessment: ToolRiskAssessment): String =
        listOf(name, assessment.reason.take(220), assessment.target?.take(120))
            .filterNotNull().filter(String::isNotBlank).joinToString(" · ")

    private fun safeUriTarget(raw: String): String? = runCatching {
        val uri = java.net.URI(raw)
        when (uri.scheme?.lowercase(Locale.ROOT)) {
            "https", "http" -> uri.host?.take(220)
            "tel", "sms", "smsto", "mms", "mailto" -> uri.rawSchemeSpecificPart
                ?.substringBefore('?')?.take(120)
            else -> uri.scheme
        }
    }.getOrNull()

    private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim()?.takeIf(String::isNotBlank)

    private fun handoff(kind: ToolRiskClass, reason: String, target: String? = null) =
        ToolRiskAssessment(kind, reason, target, rememberable = false, requiresHumanHandoff = true,
            handoffHint = "需要你接管（登录/验证码/付款确认）。操作完成后请选择「我已完成」。")

    private fun risk(kind: ToolRiskClass, reason: String, target: String? = null, rememberable: Boolean = true) =
        ToolRiskAssessment(kind, reason, target, rememberable = rememberable)
}
