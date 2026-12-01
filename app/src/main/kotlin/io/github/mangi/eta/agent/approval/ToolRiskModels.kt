package io.github.mangi.eta.agent.approval

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import kotlinx.serialization.Serializable

@Serializable
internal enum class ToolRiskClass { SAFE, INSTALL, DESTRUCTIVE, OUTBOUND, REMOTE, MONEY }

@Serializable
internal data class ToolRiskAssessment(
    val riskClass: ToolRiskClass,
    val reason: String = "",
    val target: String? = null,
    val warnings: List<String> = emptyList(),
    val rememberable: Boolean = true,
    val requiresHumanHandoff: Boolean = false,
    val handoffHint: String? = null,
) {
    val requiresApproval: Boolean get() = riskClass != ToolRiskClass.SAFE || warnings.isNotEmpty() || requiresHumanHandoff
    val canGrantConversation: Boolean get() = canRemember && riskClass != ToolRiskClass.MONEY
    val canGrantAlways: Boolean get() = canRemember && !target.isNullOrBlank()
    private val canRemember: Boolean get() = requiresApproval && rememberable && warnings.isEmpty() && !requiresHumanHandoff

    companion object {
        val SAFE = ToolRiskAssessment(ToolRiskClass.SAFE)

        /** 组合命令保留全部警告，跨目标的风险不能用同一授权覆盖。 */
        fun merge(a: ToolRiskAssessment, b: ToolRiskAssessment): ToolRiskAssessment {
            val primary = if (a.riskClass >= b.riskClass) a else b
            val conflicting = a.requiresApproval && b.requiresApproval && a.target != b.target
            val mixed = a.riskClass != ToolRiskClass.SAFE && b.riskClass != ToolRiskClass.SAFE && a.riskClass != b.riskClass
            return primary.copy(
                reason = listOf(a.reason, b.reason).filter(String::isNotBlank).distinct().joinToString("；"),
                target = primary.target.takeUnless { conflicting },
                warnings = (a.warnings + b.warnings).distinct(),
                rememberable = a.rememberable && b.rememberable && !conflicting && !mixed,
                requiresHumanHandoff = a.requiresHumanHandoff || b.requiresHumanHandoff,
                handoffHint = a.handoffHint ?: b.handoffHint,
            )
        }
    }
}

@Serializable
internal enum class ApprovalGrantScope { CONVERSATION, ALWAYS }

@Serializable
internal enum class ApprovalDecision {
    ALLOW_ONCE, ALLOW_CONVERSATION, ALLOW_ALWAYS, DENY, TIMEOUT, HANDOFF_COMPLETED, HANDOFF_CANCELLED,
}

@Serializable
internal data class ApprovalRequest(
    val id: String,
    val runId: String,
    val conversationId: String?,
    val toolName: String,
    val argumentsPreview: String,
    val assessment: ToolRiskAssessment,
    val canGrantConversation: Boolean,
    val canGrantAlways: Boolean,
    val createdAt: Long,
    val timeoutMs: Long,
    val handoffSessionKey: String? = null,
)

@Serializable
internal data class ApprovalGrant(
    val key: String,
    val riskClass: ToolRiskClass,
    val target: String?,
    val scope: ApprovalGrantScope,
    val conversationId: String?,
    val label: String,
    val grantedAt: Long,
)

@get:StringRes
internal val ToolRiskClass.labelRes: Int
    get() = when (this) {
        ToolRiskClass.SAFE -> R.string.assistant_approval_safe
        ToolRiskClass.INSTALL -> R.string.assistant_approval_install
        ToolRiskClass.DESTRUCTIVE -> R.string.assistant_approval_destructive
        ToolRiskClass.OUTBOUND -> R.string.assistant_approval_outbound
        ToolRiskClass.REMOTE -> R.string.assistant_approval_remote
        ToolRiskClass.MONEY -> R.string.assistant_approval_money
    }
