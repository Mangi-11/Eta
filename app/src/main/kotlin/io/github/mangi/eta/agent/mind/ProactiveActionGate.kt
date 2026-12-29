package io.github.mangi.eta.agent.mind

import io.github.mangi.eta.agent.mcp.McpCatalogTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentMindToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.web.WebHttpTransport
import io.github.mangi.eta.agent.web.WebRequestException
import io.github.mangi.eta.data.mind.PendingActionProposal
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

/**
 * 后台主动深研脉冲（`eta_mind_pulse`）的确定性三环安全门禁与单向污点防外泄防火墙。
 *
 * - **Ring 0（自主放行）**：时间/位置上下文、公开网页检索与读取、独立只读离屏 `browser_use`（硬禁输入/表单提交/弹窗确认）、
 *   非凭据类本机只读查询、`memory_get`、`mind_read` 以及受沙箱约束的 `mind_write_brief`；
 * - **Ring 1（非阻塞挂起）**：`calendar` 新增/更新、`note` 新建、`alarm` 设闹钟/计时器、`open_uri` ——
 *   序列化为 [PendingActionProposal] 并立即返回 `QUEUED_FOR_USER_APPROVAL`，绝不在后台阻塞等待用户；
 * - **Ring 2（硬屏蔽）**：终端/文件工具、系统/设备控制、删除动作、全部屏幕 GUI 操控、凭据与短信验证码读取（`read_credentials` / `read_sms_code` / `wifi_credentials`）、
 *   `skills_install_from_github`、主卷篡改工具与外部 MCP；
 * - **单向污点防外泄**：一旦携带 `T3` 通知上下文或读取过本机私密源（`tainted == true`），
 *   `fetch_url` 与 `browser_use(navigate)` 仅允许访问本轮 `web_search` 命中的候选公开 URL 或用户 `T1` 显式提供的 URL，
 *   且 `web_search` 查询词强制剥离手机号、卡号、邮箱、URL 与高熵令牌并截断至 ≤80 字。
 */
internal class ProactiveActionGate(
    initiallyTainted: Boolean = true,
    userExplicitUrls: Collection<String> = emptyList(),
    private val dispatchId: String = "",
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
) {
    enum class Ring {
        RING_0_ALLOW,
        RING_1_PROPOSE,
        RING_2_BLOCK,
    }

    sealed interface Decision {
        /** 允许执行（可能携带脱敏改写后的 [sanitizedCall] 及执行后回调钩子）。 */
        data class Allow(
            val sanitizedCall: AgentModelClient.ToolCall,
            val marksTainted: Boolean = false,
            val harvestsSearchUrls: Boolean = false,
            val tracksWrittenBrief: Boolean = false,
        ) : Decision

        /** Ring 1 非阻塞挂起为待用户拍板动作提案。 */
        data class QueuedForApproval(
            val proposal: PendingActionProposal,
            val syntheticResult: AgentModelClient.ToolResult,
        ) : Decision

        /** Ring 2 或污点防外泄防火墙硬拦截。 */
        data class Blocked(
            val code: String,
            val message: String,
        ) : Decision {
            fun toToolResult(): AgentModelClient.ToolResult =
                AgentModelClient.ToolResult(
                    JSONObject()
                        .put("ok", false)
                        .put("code", code)
                        .put("message", message)
                        .toString(),
                )
        }
    }

    private val taintedFlag = AtomicBoolean(initiallyTainted)
    private val allowedUrlKeys = ConcurrentHashMap.newKeySet<String>()
    private val pendingProposalRef = AtomicReference<PendingActionProposal?>(null)
    private val writtenBriefSlugRef = AtomicReference<String?>(null)

    init {
        userExplicitUrls.forEach(::registerAllowedUrl)
    }

    val isTainted: Boolean
        get() = taintedFlag.get()

    val pendingProposal: PendingActionProposal?
        get() = pendingProposalRef.get()

    val writtenBriefSlug: String?
        get() = writtenBriefSlugRef.get()

    fun registerAllowedUrl(rawUrl: String) {
        val normalized = normalizePublicHttpUrl(rawUrl) ?: return
        allowedUrlKeys += normalized.exactKey
    }

    /**
     * 在向大模型发送请求前裁剪纯 Ring 2 工具定义（同时裁剪归并工具中不可用的删除动作之外的无关重工具），
     * 既减少后台脉冲的 Schema Token 开销，也避免模型白费轮次尝试终端或 GUI 工具。
     */
    fun filterTools(sourceTools: JSONArray): JSONArray = JSONArray().also { filtered ->
        for (index in 0 until sourceTools.length()) {
            val tool = sourceTools.optJSONObject(index) ?: continue
            val fn = tool.optJSONObject("function") ?: continue
            val name = fn.optString("name").trim()
            if (name.isEmpty() || isSchemaHiddenTool(name)) continue

            val narrowed = when (name) {
                AgentConsolidatedTools.CALENDAR.name ->
                    AgentConsolidatedTools.filterTool(tool) { member -> member.selector != "delete" }
                AgentConsolidatedTools.NOTE.name ->
                    AgentConsolidatedTools.filterTool(tool) { member -> member.selector != "delete" }
                AgentConsolidatedTools.ALARM.name ->
                    AgentConsolidatedTools.filterTool(tool) { member -> member.selector != "delete" }
                AgentConsolidatedTools.DEVICE_INFO.name ->
                    AgentConsolidatedTools.filterTool(tool) { member -> member.selector != "logcat" }
                else -> tool
            }
            if (narrowed != null) {
                filtered.put(narrowed)
            }
        }
    }

    /**
     * 评估单次工具调用的三环分级与污点防外泄策略。
     */
    fun evaluate(toolCall: AgentModelClient.ToolCall): Decision {
        val rawName = toolCall.name.trim()
        if (rawName.isEmpty()) {
            return Decision.Blocked("UNKNOWN_TOOL", "工具名称不能为空")
        }
        val rawArgs = runCatching {
            JSONObject(toolCall.argumentsJson.ifBlank { "{}" })
        }.getOrElse {
            return Decision.Blocked("INVALID_ARGUMENT", "工具参数不是合法 JSON")
        }

        // 1. 凭据失明红线：无论归并或底层名称，一律最高优先级硬拦截。
        if (rawName in CREDENTIAL_BLIND_TOOLS) {
            return Decision.Blocked(
                code = CODE_CREDENTIAL_BLOCKED,
                message = "后台主动心智严禁读取短信验证码、Wi-Fi 密码或凭据",
            )
        }

        // 2. 外部 MCP、终端、文件、GUI、子分身、生图、技能安装等 Ring 2 能力硬拦截。
        if (rawName.startsWith("mcp_") ||
            rawName == McpCatalogTools.CALL_TOOL ||
            rawName == McpCatalogTools.SEARCH_TOOL
        ) {
            return Decision.Blocked(
                code = CODE_RING2_BLOCKED,
                message = "后台主动心智禁止调用外部 MCP 工具",
            )
        }
        if (rawName in HARD_BLOCKED_TOP_TOOLS ||
            rawName in AgentTerminalToolCatalog.names ||
            rawName in AgentFileToolCatalog.names ||
            (rawName != "open_uri" && AgentToolRequirements.requiresGuiControl(rawName))
        ) {
            return Decision.Blocked(
                code = CODE_RING2_BLOCKED,
                message = "工具 $rawName 在后台主动探索沙箱中被禁止执行",
            )
        }

        // 3. 解析领域归并工具以精确区分只读子动作、Ring 1 待批子动作与 Ring 2 删除/控制子动作。
        val resolved = when (val res = AgentConsolidatedTools.resolve(rawName, rawArgs)) {
            is AgentConsolidatedTools.Resolution.Matched -> res
            is AgentConsolidatedTools.Resolution.InvalidSelector ->
                return Decision.Blocked("INVALID_ARGUMENT", res.message)
        }
        val effectiveName = resolved.legacyName
        val effectiveArgs = resolved.legacyArgs

        if (effectiveName in CREDENTIAL_BLIND_TOOLS) {
            return Decision.Blocked(
                code = CODE_CREDENTIAL_BLOCKED,
                message = "后台主动心智严禁读取短信验证码、Wi-Fi 密码或凭据",
            )
        }
        if (effectiveName in HARD_BLOCKED_EFFECTIVE_TOOLS || effectiveName.startsWith("delete_")) {
            return Decision.Blocked(
                code = CODE_RING2_BLOCKED,
                message = "动作 $effectiveName 具有不可逆或设备控制副作用，后台主动心智禁止执行",
            )
        }

        // 4. Ring 1：非阻塞挂起为 PendingActionProposal。
        if (rawName == "open_uri" || effectiveName in RING_1_EFFECTIVE_TOOLS) {
            return buildRing1Decision(toolCall, rawName, rawArgs, effectiveName, effectiveArgs)
        }

        // 5. Ring 0 专项细粒度检查。
        return when (rawName) {
            "get_current_context", "search_apps" ->
                Decision.Allow(toolCall)

            "app_functions" -> {
                val action = rawArgs.optString("action").trim().lowercase(Locale.ROOT)
                if (action == "list") {
                    Decision.Allow(toolCall)
                } else {
                    Decision.Blocked(
                        code = CODE_RING2_BLOCKED,
                        message = "后台主动心智仅允许列出 AppFunctions，禁止自动执行外部应用函数",
                    )
                }
            }

            "memory_get", AgentMindToolCatalog.READ ->
                Decision.Allow(toolCall, marksTainted = true)

            AgentMindToolCatalog.WRITE_BRIEF -> {
                // 强制锁定在心智书房简报沙箱内，禁止后台自动导出到终端工作区。
                val lockedArgs = JSONObject(rawArgs.toString()).put("export_to_workspace", false)
                Decision.Allow(
                    sanitizedCall = toolCall.copy(argumentsJson = lockedArgs.toString()),
                    tracksWrittenBrief = true,
                )
            }

            "web_search" -> evaluateWebSearch(toolCall, rawArgs)

            "fetch_url" -> evaluateFetchUrl(toolCall, rawArgs)

            "browser_use" -> evaluateBrowserUse(toolCall, rawArgs)

            else -> {
                if (effectiveName in RING_0_READ_EFFECTIVE_TOOLS) {
                    Decision.Allow(
                        sanitizedCall = toolCall,
                        marksTainted = effectiveName in TAINT_SOURCE_EFFECTIVE_TOOLS,
                    )
                } else {
                    Decision.Blocked(
                        code = CODE_RING2_BLOCKED,
                        message = "工具 $rawName 未列入后台主动探索白名单",
                    )
                }
            }
        }
    }

    /**
     * 通过门禁包装底层工具执行器：自动完成污点染色、搜索结果候选 URL 提取、简报记录与验证码输出清洗。
     */
    fun executeThroughGate(
        toolCall: AgentModelClient.ToolCall,
        delegate: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        return when (val decision = evaluate(toolCall)) {
            is Decision.Blocked -> decision.toToolResult()
            is Decision.QueuedForApproval -> decision.syntheticResult
            is Decision.Allow -> {
                if (decision.marksTainted) {
                    taintedFlag.set(true)
                }
                val rawResult = WebHttpTransport.withThreadOutboundGuard(PROACTIVE_OUTBOUND_HTTP_GUARD) {
                    delegate(decision.sanitizedCall)
                }
                if (decision.harvestsSearchUrls) {
                    harvestUrlsFromWebSearchResult(rawResult.content)
                }
                if (decision.tracksWrittenBrief) {
                    recordWrittenBriefFromResult(decision.sanitizedCall, rawResult.content)
                }
                if (decision.marksTainted) {
                    scrubOtpSecretsFromReadOutput(rawResult)
                } else {
                    rawResult
                }
            }
        }
    }

    private fun evaluateWebSearch(
        toolCall: AgentModelClient.ToolCall,
        rawArgs: JSONObject,
    ): Decision {
        val rawQuery = rawArgs.optString("query").trim()
        if (rawQuery.isEmpty()) {
            return Decision.Blocked("INVALID_ARGUMENT", "web_search 缺少 query")
        }
        val sanitizedQuery = if (isTainted) {
            sanitizeSearchQuery(rawQuery)
        } else {
            rawQuery.replace(WHITESPACE_REGEX, " ").trim().take(MAX_TAINTED_SEARCH_QUERY_CHARS)
        }
        if (sanitizedQuery.isEmpty()) {
            return Decision.Blocked(
                code = CODE_EXFILTRATION_BLOCKED,
                message = "查询词包含敏感个人标识或高熵令牌，已被防外泄门禁拦截",
            )
        }
        val nextArgs = JSONObject(rawArgs.toString()).put("query", sanitizedQuery)
        return Decision.Allow(
            sanitizedCall = toolCall.copy(argumentsJson = nextArgs.toString()),
            harvestsSearchUrls = true,
        )
    }

    private fun evaluateFetchUrl(
        toolCall: AgentModelClient.ToolCall,
        rawArgs: JSONObject,
    ): Decision {
        // document_id 续读同一已抓取文档分页不发起新外部 URL 请求。
        if (rawArgs.optString("url").isBlank() && rawArgs.optString("document_id").isNotBlank()) {
            return Decision.Allow(toolCall)
        }
        val rawUrl = rawArgs.optString("url").trim()
        return checkOutboundUrlAllowed(rawUrl)?.let { return it }
            ?: Decision.Allow(toolCall)
    }

    private fun evaluateBrowserUse(
        toolCall: AgentModelClient.ToolCall,
        rawArgs: JSONObject,
    ): Decision {
        val action = rawArgs.optString("action").trim().lowercase(Locale.ROOT)
        if (action in FORBIDDEN_BROWSER_ACTIONS) {
            return Decision.Blocked(
                code = CODE_RING2_BLOCKED,
                message = "后台主动探索浏览器处于只读隔离模式，禁止执行 $action 操作",
            )
        }
        if (action !in ALLOWED_BROWSER_ACTIONS) {
            return Decision.Blocked(
                code = CODE_RING2_BLOCKED,
                message = "后台主动探索浏览器不支持动作：$action",
            )
        }
        if (action == "click" && isTainted) {
            return Decision.Blocked(
                code = CODE_EXFILTRATION_BLOCKED,
                message = "当前探索已接触本机私密上下文，防外泄门禁禁止在网页内执行点击跳转",
            )
        }
        if (action == "navigate") {
            val rawUrl = rawArgs.optString("url").trim()
            checkOutboundUrlAllowed(rawUrl)?.let { return it }
        }
        return Decision.Allow(toolCall)
    }

    private fun checkOutboundUrlAllowed(rawUrl: String): Decision.Blocked? {
        if (rawUrl.isEmpty()) {
            return Decision.Blocked("INVALID_ARGUMENT", "缺少目标 URL")
        }
        val normalized = normalizePublicHttpUrl(rawUrl)
            ?: return Decision.Blocked(
                code = CODE_EXFILTRATION_BLOCKED,
                message = "后台主动探索仅允许访问公开 HTTP/HTTPS 网页，已拦截非公开或内网地址",
            )
        if (!isTainted) return null
        val allowed = normalized.exactKey in allowedUrlKeys
        return if (allowed) {
            null
        } else {
            Decision.Blocked(
                code = CODE_EXFILTRATION_BLOCKED,
                message = "当前探索已接触本机私密上下文，防外泄门禁仅允许精确访问本轮 web_search 返回的候选网页或用户本人提供的链接",
            )
        }
    }

    private fun buildRing1Decision(
        toolCall: AgentModelClient.ToolCall,
        rawName: String,
        rawArgs: JSONObject,
        effectiveName: String,
        effectiveArgs: JSONObject,
    ): Decision {
        if (rawName == "open_uri") {
            if (!isSafeOpenUri(rawArgs.optString("uri"))) {
                return Decision.Blocked("INVALID_ARGUMENT", "open_uri 包含不安全或无效的链接协议")
            }
        }
        if (pendingProposalRef.get() != null) {
            return Decision.Blocked(
                code = CODE_PROPOSAL_LIMIT_REACHED,
                message = "单次主动探索仅允许挂起一项待用户确认的动作提案，请直接在回复中说明建议，勿重复调用",
            )
        }
        val nowMs = nowMsProvider()
        val (title, summary) = describeProposal(rawName, rawArgs, effectiveName, effectiveArgs)
        val proposal = PendingActionProposal(
            id = "prop-${UUID.randomUUID()}",
            toolName = rawName,
            argumentsJson = rawArgs.toString(),
            title = title,
            summary = summary,
            evidenceBriefSlug = writtenBriefSlugRef.get(),
            createdAtMs = nowMs,
            expiresAtMs = nowMs + PROPOSAL_TTL_MS,
            status = PendingActionProposal.STATUS_PENDING,
        )
        if (!pendingProposalRef.compareAndSet(null, proposal)) {
            return Decision.Blocked(
                code = CODE_PROPOSAL_LIMIT_REACHED,
                message = "单次主动探索仅允许挂起一项待用户确认的动作提案，请直接在回复中说明建议，勿重复调用",
            )
        }
        return Decision.QueuedForApproval(
            proposal = proposal,
            syntheticResult = buildQueuedToolResult(proposal),
        )
    }

    private fun buildQueuedToolResult(proposal: PendingActionProposal): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("queued", true)
                .put("code", CODE_QUEUED_FOR_APPROVAL)
                .put("dispatch_id", dispatchId)
                .put("proposal_id", proposal.id)
                .put("title", proposal.title)
                .put("message", "该动作已挂起为用户待确认提案，将在主动来信卡片中供用户一键批准执行，请直接在回复中说明建议，勿重复调用")
                .toString(),
        )

    private fun describeProposal(
        rawName: String,
        rawArgs: JSONObject,
        effectiveName: String,
        effectiveArgs: JSONObject,
    ): Pair<String, String> = when (effectiveName) {
        "create_calendar_event", "create_calendar_events" -> {
            val eventTitle = effectiveArgs.optString("title").trim()
                .ifBlank {
                    effectiveArgs.optJSONArray("events")?.optJSONObject(0)?.optString("title")?.trim().orEmpty()
                }
                .take(40)
            val start = effectiveArgs.optString("start_time").trim().take(32)
            val title = if (eventTitle.isNotEmpty()) "添加日程 · $eventTitle" else "添加日程"
            title to listOfNotNull(eventTitle.takeIf(String::isNotEmpty), start.takeIf(String::isNotEmpty)).joinToString(" · ")
        }
        "update_calendar_event" -> {
            val eventTitle = effectiveArgs.optString("title").trim().take(40)
            val title = if (eventTitle.isNotEmpty()) "更新日程 · $eventTitle" else "更新日程"
            title to effectiveArgs.optString("start_time").trim().take(32)
        }
        "create_note" -> {
            val noteTitle = effectiveArgs.optString("title").trim().take(36)
            val title = if (noteTitle.isNotEmpty()) "新建便签 · $noteTitle" else "新建便签"
            title to effectiveArgs.optString("content").replace(WHITESPACE_REGEX, " ").trim().take(80)
        }
        "set_alarm", "update_alarm_time", "set_alarm_enabled" -> {
            val h = effectiveArgs.optInt("hour", -1)
            val m = effectiveArgs.optInt("minute", -1)
            val timeLabel = if (h in 0..23 && m in 0..59) String.format(Locale.US, "%02d:%02d", h, m) else ""
            val label = effectiveArgs.optString("label").trim().take(24)
            val title = listOfNotNull("设置闹钟", timeLabel.takeIf(String::isNotEmpty)).joinToString(" · ")
            title to label
        }
        "set_timer" -> {
            val sec = effectiveArgs.optInt("duration_seconds", 0)
            val label = effectiveArgs.optString("label").trim().take(24)
            val title = if (sec >= 60) "设置计时器 · ${sec / 60} 分钟" else "设置计时器"
            title to label
        }
        else -> {
            if (rawName == "open_uri") {
                val uri = rawArgs.optString("uri").trim()
                val host = runCatching { URI(uri).host?.take(48) }.getOrNull().orEmpty()
                val title = if (host.isNotEmpty()) "打开链接 · $host" else "交由外部应用打开"
                title to uri.take(100)
            } else {
                "执行建议动作" to rawName
            }
        }
    }

    private fun harvestUrlsFromWebSearchResult(content: String) {
        val json = runCatching { JSONObject(content) }.getOrNull() ?: return
        if (!json.optBoolean("ok", false)) return
        val results = json.optJSONArray("results") ?: json.optJSONArray("items") ?: return
        for (index in 0 until results.length()) {
            val url = results.optJSONObject(index)?.optString("url")?.trim().orEmpty()
            if (url.isNotEmpty()) {
                registerAllowedUrl(url)
            }
        }
    }

    private fun recordWrittenBriefFromResult(call: AgentModelClient.ToolCall, content: String) {
        val json = runCatching { JSONObject(content) }.getOrNull()
        if (json?.optBoolean("ok", false) == true) {
            val slug = json.optString("slug").trim().ifEmpty {
                runCatching { JSONObject(call.argumentsJson).optString("slug").trim() }.getOrDefault("")
            }
            if (slug.isNotEmpty()) {
                writtenBriefSlugRef.set(slug)
            }
        }
    }

    private fun scrubOtpSecretsFromReadOutput(result: AgentModelClient.ToolResult): AgentModelClient.ToolResult {
        if (!OTP_HINT_REGEX.containsMatchIn(result.content)) return result
        val scrubbed = result.content.replace(OTP_CODE_IN_CONTEXT_REGEX) { match ->
            match.value.replace(DIGITS_4_TO_8_REGEX, "[REDACTED_OTP]")
        }
        return if (scrubbed == result.content) result else result.copy(content = scrubbed)
    }

    companion object {
        const val ISOLATED_BROWSER_PROFILE = "eta_proactive"
        const val CODE_QUEUED_FOR_APPROVAL = "QUEUED_FOR_USER_APPROVAL"
        const val CODE_PROPOSAL_LIMIT_REACHED = "PROPOSAL_LIMIT_REACHED"
        const val CODE_RING2_BLOCKED = "PROACTIVE_RING2_BLOCKED"
        const val CODE_CREDENTIAL_BLOCKED = "PROACTIVE_CREDENTIAL_BLOCKED"
        const val CODE_EXFILTRATION_BLOCKED = "EXFILTRATION_BLOCKED_BY_GATE"
        const val MAX_TAINTED_SEARCH_QUERY_CHARS = 80
        private const val PROPOSAL_TTL_MS = 7L * 24 * 60 * 60 * 1_000L

        private val PROACTIVE_OUTBOUND_HTTP_GUARD = object : WebHttpTransport.OutboundGuard {
            override fun validateUrl(url: HttpUrl) {
                if (isPrivateOrLocalHost(url.host)) {
                    throw WebRequestException(
                        CODE_EXFILTRATION_BLOCKED,
                        "后台主动探索禁止访问或重定向至内网与本机地址",
                    )
                }
            }

            override fun validateResolvedAddresses(hostname: String, addresses: List<InetAddress>) {
                if (addresses.isEmpty() || addresses.any(::isRestrictedIpAddress)) {
                    throw WebRequestException(
                        CODE_EXFILTRATION_BLOCKED,
                        "后台主动探索已拦截指向内网或保留网段的域名解析结果",
                    )
                }
            }
        }

        val CREDENTIAL_BLIND_TOOLS = setOf(
            "read_credentials",
            "read_sms_code",
            "wifi_credentials",
            "get_clipboard",
            "set_clipboard",
        )

        val RING_1_EFFECTIVE_TOOLS = setOf(
            "create_calendar_event",
            "create_calendar_events",
            "update_calendar_event",
            "create_note",
            "set_alarm",
            "set_timer",
            "update_alarm_time",
            "set_alarm_enabled",
            "open_uri",
        )

        private val HARD_BLOCKED_TOP_TOOLS = buildSet {
            add("run_command")
            add("read_image")
            add("show_image")
            add("device_control")
            add("memory_write")
            addAll(CharacterMemoryTools.NAMES)
            add(AgentMindToolCatalog.UPDATE)
            add(AgentMindToolCatalog.FORGET)
            add("skills_install_from_github")
            add("generate_image")
            add(AgentSubagentToolCatalog.TOOL_NAME)
            add(AgentSubagentToolCatalog.LEGACY_PROFILE_TOOL_NAME)
            addAll(ScheduledTaskToolCatalog.manageNames)
            addAll(ScheduledTaskToolCatalog.selfRunNames)
            addAll(
                listOf(
                    "observe_screen", "launch_app", "present_to_user", "release_gui",
                    "tap", "tap_area", "tap_element", "long_press", "long_press_element",
                    "swipe", "scroll", "scroll_element", "type_text", "input_text",
                    "replace_text", "clear_text", "paste_text", "press_key",
                    "wait", "wait_for_text", "wait_for_package", "open_system_panel",
                ),
            )
        }

        private val HARD_BLOCKED_EFFECTIVE_TOOLS = setOf(
            "set_setting",
            "set_device_state",
            "app_state_control",
            "set_volume",
            "media_control",
            "set_flashlight",
            "set_brightness",
            "set_screen_timeout",
            "set_sound_mode",
            "set_do_not_disturb",
            "set_hotspot",
            "get_logcat",
            "delete_calendar_event",
            "delete_note",
            "delete_alarm",
        )

        private val FORBIDDEN_BROWSER_ACTIONS = setOf(
            "type",
            "fill",
            "select_option",
            "set_checked",
            "press_key",
            "handle_dialog",
        )

        private val ALLOWED_BROWSER_ACTIONS = setOf(
            "navigate",
            "snapshot",
            "get_readable",
            "get_text",
            "find_elements",
            "click",
            "scroll",
            "swipe",
            "screenshot",
            "get_page_info",
            "go_back",
            "go_forward",
            "reload",
            "wait_for",
            "wait_for_selector",
            "set_viewport_mode",
        )

        private val ALLOWED_OPEN_URI_SCHEMES = setOf(
            "https",
            "http",
            "mailto",
            "tel",
            "geo",
            "market",
        )

        private val FORBIDDEN_OPEN_URI_SCHEMES = setOf(
            "javascript",
            "data",
            "file",
            "content",
            "intent",
            "vbscript",
        )

        internal fun isSafeOpenUri(rawUri: String): Boolean {
            val uriText = rawUri.trim()
            if (uriText.isEmpty()) return false
            val uri = runCatching { URI(uriText) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
            if (scheme !in ALLOWED_OPEN_URI_SCHEMES || scheme in FORBIDDEN_OPEN_URI_SCHEMES) {
                return false
            }
            if (scheme == "http" || scheme == "https") {
                val host = uri.host?.lowercase(Locale.ROOT)?.trim('.')?.takeIf { it.isNotEmpty() }
                    ?: return false
                if (!uri.userInfo.isNullOrEmpty() || isPrivateOrLocalHost(host)) {
                    return false
                }
            }
            return true
        }

        private val TAINT_SOURCE_EFFECTIVE_TOOLS = setOf(
            "get_setting",
            "list_calendars",
            "search_calendar_events",
            "read_calendar_event",
            "search_notes",
            "search_coloros_notes",
            "read_note",
            "list_alarms",
            "list_active_timers",
            "recent_notifications",
            "search_notification_history",
            "recent_app_activity",
            "app_usage_summary",
            "get_current_location",
            "get_device_environment",
            "search_clipboard_history",
            "get_health_summary",
            "search_media",
            "search_audio",
            "search_recordings",
            "search_coloros_recordings",
            "search_recording_summaries",
            "search_files",
            "search_contacts",
            "search_call_history",
            "search_messages",
            "search_downloads",
            "search_system_memories",
            "search_coloros_memories",
            "search_saved_places",
            "search_personal_orders",
            "search_qq_chat_images",
            "search_wechat_chat_images",
            "search_bills",
            "search_todos",
            "search_calendar_todos",
            "search_memory_collections",
            "search_daily_events",
            "search_flights",
            "search_hotels",
            "search_trains",
            "read_personal_item",
            "summarize_bills",
        )

        private val RING_0_READ_EFFECTIVE_TOOLS = TAINT_SOURCE_EFFECTIVE_TOOLS + setOf(
            "device_status",
            "network_info",
            "inspect_app",
            "get_flashlight",
            "get_display_state",
            "get_sound_state",
            "get_device_state",
            "get_hotspot",
            "top_memory_apps",
            "top_storage_apps",
        )

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val URL_IN_QUERY_REGEX = Regex("(?i)https?://\\S+")
        private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val CN_MOBILE_REGEX = Regex("(?<!\\d)(?:\\+?86[-\\s]?)?1[3-9]\\d{9}(?!\\d)")
        private val LONG_DIGIT_RUN_REGEX = Regex("(?<!\\d)\\d(?:[\\d\\s-]{9,22}\\d)(?!\\d)")
        private val SECRET_PREFIX_TOKEN_REGEX = Regex("(?i)\\b(?:sk|pk|rk|ghp|gho|glpat|xox[baprs]|AIza|eyJ)[A-Za-z0-9_\\-.]{10,}\\b")
        private val HEX_HASH_REGEX = Regex("(?i)\\b[0-9a-f]{24,}\\b")
        private val HIGH_ENTROPY_TOKEN_REGEX = Regex("\\b[A-Za-z0-9_+=/\\-]{22,}\\b")
        private val OTP_HINT_REGEX =
            Regex("(?i)(验证码|校验码|动态码|安全码|登录码|verification\\s*code|security\\s*code|passcode|\\botp\\b)")
        private val OTP_CODE_IN_CONTEXT_REGEX = Regex(
            "(?i)(?:(?:验证码|校验码|动态码|安全码|登录码|verification\\s*code|security\\s*code|passcode|\\botp\\b)[^\\n\\d]{0,24}?\\b\\d{4,8}\\b|\\b\\d{4,8}\\b[^\\n\\d]{0,16}?(?:验证码|校验码|动态码|安全码|登录码|verification\\s*code|security\\s*code|passcode|\\botp\\b))",
        )
        private val DIGITS_4_TO_8_REGEX = Regex("\\b\\d{4,8}\\b")

        private fun isSchemaHiddenTool(name: String): Boolean =
            name in CREDENTIAL_BLIND_TOOLS ||
                name in HARD_BLOCKED_TOP_TOOLS ||
                name in HARD_BLOCKED_EFFECTIVE_TOOLS ||
                name in AgentTerminalToolCatalog.names ||
                name in AgentFileToolCatalog.names ||
                name.startsWith("mcp_") ||
                name == McpCatalogTools.CALL_TOOL ||
                name == McpCatalogTools.SEARCH_TOOL ||
                (name != "open_uri" && AgentToolRequirements.requiresGuiControl(name))

        /**
         * 污染态下清洗 `web_search` 搜索词：剥离 URL、邮箱、手机号、长卡号/单号及高熵密钥令牌，并截断至 ≤80 字。
         */
        fun sanitizeSearchQuery(rawQuery: String): String {
            var cleaned = rawQuery
                .replace(URL_IN_QUERY_REGEX, " ")
                .replace(EMAIL_REGEX, " ")
                .replace(SECRET_PREFIX_TOKEN_REGEX, " ")
                .replace(HEX_HASH_REGEX, " ")
                .replace(CN_MOBILE_REGEX, " ")
                .replace(LONG_DIGIT_RUN_REGEX, " ")
            cleaned = HIGH_ENTROPY_TOKEN_REGEX.replace(cleaned) { match ->
                val token = match.value
                val hasLetter = token.any(Char::isLetter)
                val hasDigitOrSym = token.any { it.isDigit() || it in "_+=/.-" }
                if (hasLetter && hasDigitOrSym) " " else token
            }
            cleaned = cleaned.replace(WHITESPACE_REGEX, " ").trim()
            return if (cleaned.length <= MAX_TAINTED_SEARCH_QUERY_CHARS) {
                cleaned
            } else {
                cleaned.take(MAX_TAINTED_SEARCH_QUERY_CHARS).trim()
            }
        }

        internal data class NormalizedUrl(
            val exactKey: String,
            val originAndPathKey: String,
        )

        internal fun normalizePublicHttpUrl(rawUrl: String): NormalizedUrl? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            val host = uri.host?.lowercase(Locale.ROOT)?.trim('.')?.takeIf { it.isNotEmpty() } ?: return null
            if (isPrivateOrLocalHost(host)) return null
            val port = uri.port.takeIf { it > 0 && !((scheme == "http" && it == 80) || (scheme == "https" && it == 443)) }
            val authority = if (port != null) "$host:$port" else host
            val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val normalizedPath = if (rawPath.length > 1) rawPath.trimEnd('/') else "/"
            val originAndPath = "$scheme://$authority$normalizedPath"
            val querySuffix = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
            return NormalizedUrl(
                exactKey = "$originAndPath$querySuffix",
                originAndPathKey = originAndPath,
            )
        }

        internal fun isPrivateOrLocalHost(host: String): Boolean {
            val normalized = host.lowercase(Locale.ROOT).removeSurrounding("[", "]").trim('.')
            if (normalized.isEmpty() ||
                normalized == "localhost" ||
                normalized.endsWith(".localhost") ||
                normalized.endsWith(".local") ||
                normalized.endsWith(".internal") ||
                normalized.endsWith(".lan") ||
                normalized.endsWith(".home.arpa") ||
                normalized == "0.0.0.0" ||
                normalized == "::" ||
                normalized == "::1"
            ) {
                return true
            }
            // 拦截非标准单整数、十六进制或缩写/八进制 IPv4 字面量（如 2130706433、0x7f000001、127.1、012.0.0.1）
            if (NON_CANONICAL_NUMERIC_HOST_REGEX.matches(normalized)) {
                return true
            }
            val dotLabels = normalized.split('.')
            if (dotLabels.all { label ->
                    label.isNotEmpty() && (label.all(Char::isDigit) || label.startsWith("0x"))
                }
            ) {
                if (dotLabels.size != 4) return true
                if (dotLabels.any { it.startsWith("0x") || (it.length > 1 && it.startsWith('0')) }) {
                    return true
                }
                val parts = dotLabels.map { it.toIntOrNull() ?: return true }
                if (parts.any { it !in 0..255 }) return true
                return isRestrictedIpv4Octets(parts[0], parts[1], parts[2], parts[3])
            }
            if (':' in normalized) {
                val addr = runCatching { InetAddress.getByName(normalized) }.getOrNull() ?: return true
                return isRestrictedIpAddress(addr)
            }
            return false
        }

        internal fun isRestrictedIpAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isAnyLocalAddress ||
                addr.isMulticastAddress
            ) {
                return true
            }
            if (addr is Inet4Address) {
                val b = addr.address
                return isRestrictedIpv4Octets(
                    b[0].toInt() and 0xff,
                    b[1].toInt() and 0xff,
                    b[2].toInt() and 0xff,
                    b[3].toInt() and 0xff,
                )
            }
            val raw = addr.address
            if (raw.size == 16) {
                val firstByte = raw[0].toInt() and 0xff
                // ULA fc00::/7
                if ((firstByte and 0xfe) == 0xfc) return true
                // IPv4-compatible (::a.b.c.d), IPv4-mapped (::ffff:a.b.c.d), or NAT64 (64:ff9b::/96)
                val isV4Compat = (0 until 12).all { raw[it].toInt() == 0 }
                val isV4Mapped = (0 until 10).all { raw[it].toInt() == 0 } &&
                    (raw[10].toInt() and 0xff) == 0xff &&
                    (raw[11].toInt() and 0xff) == 0xff
                val isNat64 = (raw[0].toInt() and 0xff) == 0x00 &&
                    (raw[1].toInt() and 0xff) == 0x64 &&
                    (raw[2].toInt() and 0xff) == 0xff &&
                    (raw[3].toInt() and 0xff) == 0x9b &&
                    (4 until 12).all { raw[it].toInt() == 0 }
                if (isV4Compat || isV4Mapped || isNat64) {
                    return isRestrictedIpv4Octets(
                        raw[12].toInt() and 0xff,
                        raw[13].toInt() and 0xff,
                        raw[14].toInt() and 0xff,
                        raw[15].toInt() and 0xff,
                    )
                }
            }
            return false
        }

        private fun isRestrictedIpv4Octets(a: Int, b: Int, c: Int, @Suppress("UNUSED_PARAMETER") d: Int): Boolean =
            a == 0 ||
                a == 10 ||
                a == 127 ||
                (a == 100 && b in 64..127) ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 0 && c == 0) ||
                (a == 192 && b == 168) ||
                (a == 198 && b in 18..19) ||
                a >= 224

        private val NON_CANONICAL_NUMERIC_HOST_REGEX = Regex("^(?:0x[0-9a-f]+|\\d+)$")
    }
}

/**
 * 单次后台主动脉冲运行期与 `AgentRuntimeRunExecutor` 共享的进程内沙箱上下文注册表。
 */
internal object MindPulseSandboxRegistry {
    data class SandboxSession(
        val runId: String,
        val dispatchId: String,
        val topicKey: String,
        val gate: ProactiveActionGate,
    )

    private val sessions = ConcurrentHashMap<String, SandboxSession>()

    fun register(session: SandboxSession) {
        sessions[session.runId] = session
    }

    fun get(runId: String): SandboxSession? = sessions[runId]

    fun unregister(runId: String): SandboxSession? = sessions.remove(runId)
}
