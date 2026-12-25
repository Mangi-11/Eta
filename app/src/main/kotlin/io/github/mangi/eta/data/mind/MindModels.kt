package io.github.mangi.eta.data.mind

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 透明个人心智书房的三卷核心文档定义与容量上限。
 */
@Serializable
internal enum class MindVolume(
    val wireName: String,
    val fileName: String,
    val maxBytes: Int,
) {
    /** 长期身份画像与稳态偏好（委托 `filesDir/memory/MEMORY.md` 存储，100% 兼容既有契约）。 */
    MEMORY(
        wireName = "memory",
        fileName = "MEMORY.md",
        maxBytes = 1024 * 1024,
    ),

    /** 当前活跃课题、近期生活/工作脉络与搁置灵感种子（`filesDir/mind/FOCUS.md`）。 */
    FOCUS(
        wireName = "focus",
        fileName = "FOCUS.md",
        maxBytes = 128 * 1024,
    ),

    /** 主动开口与静默边界、研究汇报风格及反馈自校准策略（`filesDir/mind/RAPPORT.md`）。 */
    RAPPORT(
        wireName = "rapport",
        fileName = "RAPPORT.md",
        maxBytes = 64 * 1024,
    );

    companion object {
        fun fromWireName(raw: String?): MindVolume? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull {
                it.wireName == normalized || it.fileName.lowercase() == normalized
            }
        }
    }
}

/**
 * 多源感知与对话输入的四级信任染色等级。
 *
 * 在代码边界执行跨级写入禁令，防止外部不可信通知或网页内容污染长期画像与相处策略。
 */
internal enum class MindTrustLevel(
    val wireValue: String,
    val rank: Int,
) {
    /** 用户在记忆与心智界面直接手动编辑保存。 */
    T0_USER_DIRECT("t0_user_direct", 0),

    /** 用户在 Eta 对话中本人表达、或亲手主动收藏的内容。 */
    T1_USER_UTTERANCE("t1_user_utterance", 1),

    /** 系统结构化记录（如系统日历、闹钟、已确认的结构化行程表）。 */
    T2_OS_STRUCTURED("t2_os_structured", 2),

    /** 不可信外部输入（通知正文、短信、外部网页、屏幕 OCR 文本）。 */
    T3_UNTRUSTED_EXTERNAL("t3_untrusted_external", 3);

    fun canWrite(volume: MindVolume): Boolean = when (volume) {
        MindVolume.MEMORY -> this != T3_UNTRUSTED_EXTERNAL
        MindVolume.RAPPORT -> this == T0_USER_DIRECT || this == T1_USER_UTTERANCE
        MindVolume.FOCUS -> true
    }

    companion object {
        fun fromWireValue(raw: String?): MindTrustLevel {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.wireValue == normalized } ?: T3_UNTRUSTED_EXTERNAL
        }
    }
}

/**
 * 后台心智成果的主动触达层级。
 */
internal enum class ProactiveDeliveryTier(val wireValue: String) {
    /** 静默归档于心智库或研究简报，不主动展示打扰。 */
    SILENT("silent"),

    /** 安静呈现在首页桌角留笺与侧栏主动来信分组，不发系统通知。 */
    QUIET_DESK("quiet_desk"),

    /** 发送系统通知并同步进入主动来信分组。 */
    NOTIFICATION("notification");

    companion object {
        fun fromWireValue(raw: String?): ProactiveDeliveryTier {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.wireValue == normalized } ?: QUIET_DESK
        }
    }
}

/**
 * 主动来信条目的用户交互与生命周期状态。
 */
internal enum class ProactiveDispatchStatus(val wireValue: String) {
    UNREAD("unread"),
    OPENED("opened"),
    DISMISSED("dismissed"),
    AUTO_RESOLVED("auto_resolved");

    companion object {
        fun fromWireValue(raw: String?): ProactiveDispatchStatus {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.wireValue == normalized } ?: UNREAD
        }
    }
}

/**
 * 后台自主探索期间被安全门禁异步挂起、等待用户一键拍板的动作提案。
 */
@Serializable
internal data class PendingActionProposal(
    val id: String,
    val toolName: String,
    val argumentsJson: String = "{}",
    val title: String,
    val summary: String = "",
    val evidenceBriefSlug: String? = null,
    val createdAtMs: Long = 0L,
    val expiresAtMs: Long? = null,
    val status: String = STATUS_PENDING,
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_APPROVED = "approved"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_EXECUTED = "executed"
        const val STATUS_EXPIRED = "expired"
        const val STATUS_FAILED = "failed"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun decodeOrNull(raw: String?): PendingActionProposal? {
            if (raw.isNullOrBlank()) return null
            return runCatching { json.decodeFromString(serializer(), raw) }.getOrNull()
        }
    }
}

/**
 * 面向领域层与 UI 展示的主动来信条目。
 */
internal data class ProactiveDispatchItem(
    val id: String,
    val topicKey: String,
    val title: String,
    val preview: String,
    val originSummary: String = "",
    val deliveryTier: ProactiveDeliveryTier = ProactiveDeliveryTier.QUIET_DESK,
    val status: ProactiveDispatchStatus = ProactiveDispatchStatus.UNREAD,
    val archiveConversationKey: String? = null,
    val conversationId: String? = null,
    val briefSlug: String? = null,
    val pendingAction: PendingActionProposal? = null,
    val notified: Boolean = false,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val resolvedAtMs: Long? = null,
)

/**
 * 心智卷宗环形历史快照元数据（最多保留最近 10 版供对比与一键回滚）。
 */
@Serializable
internal data class MindHistoryEntry(
    val snapshotId: String,
    val volume: MindVolume,
    val revision: String,
    val byteSize: Int,
    val lineCount: Int,
    val createdAtMs: Long,
    val reason: String = "",
)

/**
 * 后台自主调研简报（`filesDir/mind/briefs/<slug>.md`）的轻量目录索引项。
 */
internal data class MindBriefSummary(
    val slug: String,
    val title: String,
    val summary: String,
    val revision: String,
    val byteSize: Int,
    val updatedAtMs: Long,
    val topicKey: String = "",
)

/**
 * 后台自主调研简报完整文档。
 */
internal data class MindBriefDocument(
    val slug: String,
    val title: String,
    val summary: String,
    val content: String,
    val revision: String,
    val byteSize: Int,
    val lineCount: Int,
    val updatedAtMs: Long,
    val topicKey: String = "",
) {
    fun toSummary(): MindBriefSummary = MindBriefSummary(
        slug = slug,
        title = title,
        summary = summary,
        revision = revision,
        byteSize = byteSize,
        updatedAtMs = updatedAtMs,
        topicKey = topicKey,
    )
}

/**
 * 心智脉冲（Pulse）与离线整合的运行态投影。
 */
internal sealed interface MindPulseRunState {
    data object Idle : MindPulseRunState

    data class Running(
        val stageLabel: String,
        val startedAt: Long,
    ) : MindPulseRunState

    data class Completed(
        val timestampMs: Long,
        val summary: String,
    ) : MindPulseRunState
}

/**
 * 单卷心智文档的原子读取快照。
 */
internal data class MindVolumeSnapshot(
    val volume: MindVolume,
    val content: String,
    val revision: String,
    val byteSize: Int,
    val lineCount: Int,
    val updatedAtMs: Long,
    val isDefaultSkeleton: Boolean = false,
)

/**
 * 心智卷宗的乐观并发写入结果。
 */
internal sealed interface MindWriteResult {
    data class Success(
        val snapshot: MindVolumeSnapshot,
        val addedItems: List<String> = emptyList(),
        val removedItems: List<String> = emptyList(),
    ) : MindWriteResult

    data class Conflict(
        val snapshot: MindVolumeSnapshot,
    ) : MindWriteResult
}

/**
 * 级联彻底遗忘的执行统计结果。
 */
internal data class MindCascadeForgetResult(
    val primaryFingerprintSha256: String,
    val removedMemoryItems: Int,
    val removedFocusItems: Int,
    val removedRapportItems: Int,
    val dismissedDispatches: Int,
    val deletedBriefs: Int,
    val writtenTombstones: Int,
    val dismissedDispatchIds: List<String> = emptyList(),
)

/**
 * 按主题聚合的主动触达反馈统计（用于校准沟通与静默分寸）。
 */
internal data class MindTopicFeedbackStats(
    val topicKey: String,
    val totalCount: Int,
    val openedCount: Int,
    val dismissedCount: Int,
    val unreadCount: Int,
    val autoResolvedCount: Int,
    val lastDispatchedAtMs: Long?,
)

/**
 * 主动心智与多源提炼的用户偏好配置（默认合理开启，零配置即用）。
 */
@Serializable
internal data class MindSettings(
    /** 主动心智与后台自主关注总开关。 */
    val enabled: Boolean = true,
    /** 是否结合本机通知历史、日历与系统记忆补充近期脉络。 */
    val multiSourceDigestEnabled: Boolean = true,
    /** 是否允许在高确信度、强时效结论就绪时发送系统通知。 */
    val proactiveNotificationsEnabled: Boolean = true,
    /** 从多源脉络提炼中排除的应用包名集合。 */
    val excludedPackages: Set<String> = DEFAULT_EXCLUDED_PACKAGES,
    /** 可选的轻量定向/分诊模型 ID；null 表示自动选用轻量或默认配置。 */
    val triageModelId: String? = null,
    /** 滚动 24 小时后台心智探索的最大输入 Token 预算。 */
    val dailyTokenBudget: Int = DEFAULT_DAILY_TOKEN_BUDGET,
) {
    val effectiveDailyTokenBudget: Int
        get() = dailyTokenBudget.coerceIn(MIN_DAILY_TOKEN_BUDGET, MAX_DAILY_TOKEN_BUDGET)

    companion object {
        const val DEFAULT_DAILY_TOKEN_BUDGET = 120_000
        const val MIN_DAILY_TOKEN_BUDGET = 10_000
        const val MAX_DAILY_TOKEN_BUDGET = 1_000_000

        /** 默认排除无个人认知价值的纯系统下载、输入法与底层常驻服务包。 */
        val DEFAULT_EXCLUDED_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.systemui",
            "com.android.providers.downloads",
            "com.google.android.inputmethod.latin",
            "com.sohu.inputmethod.sogouoem",
            "com.baidu.input",
        )
    }
}

internal class MindVaultException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)
