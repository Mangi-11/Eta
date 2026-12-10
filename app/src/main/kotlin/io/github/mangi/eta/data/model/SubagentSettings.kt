package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * Subagent 运行与模型配置。
 *
 * - [modelId]：独立子分身（`fork = false`）的工作模型；为空表示跟随当前会话主模型并复用前缀缓存，
 *   指定轻量/快速模型时支持“主模型规划指挥 + 子智能体并行检索与编码执行”。
 * - `fork = true` 的派生子分身始终沿用父会话当前模型，以保证完整历史前缀缓存与推理块兼容。
 */
@Serializable
internal data class SubagentSettings(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)

    val effectiveMaxConcurrent: Int
        get() = maxConcurrent.coerceIn(MIN_MAX_CONCURRENT, MAX_MAX_CONCURRENT)

    val effectiveMaxSteps: Int
        get() = maxSteps.coerceIn(MIN_MAX_STEPS, MAX_MAX_STEPS)

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 4
        const val MIN_MAX_CONCURRENT = 1
        const val MAX_MAX_CONCURRENT = 8

        const val DEFAULT_MAX_STEPS = 24
        const val MIN_MAX_STEPS = 8
        const val MAX_MAX_STEPS = 64

        val CONCURRENT_CHOICES = listOf(2, 3, 4, 6, 8)
        val MAX_STEPS_CHOICES = listOf(16, 24, 32, 48)
    }
}
