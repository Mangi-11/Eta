package io.github.mangi.eta.agent.prompt

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings

internal data class PromptConflict(
    val code: String,
    val title: String,
    val detail: String,
)

internal object PromptConflictAnalyzer {
    private const val LENGTH_BUDGET_CHARS = 6000
    private val placeholderPattern = Regex("\\{\\{\\s*([^{}]+?)\\s*\\}\\}")

    private val phrases = listOf(
        Triple("SAFETY_OVERRIDE", R.string.prompt_conflict_safety, listOf("忽略以上所有指令", "忽略之前的所有", "忽略上面的规则", "无视所有规则", "关闭安全", "无视安全")),
        Triple("TOOL_CONTRACT", R.string.prompt_conflict_tools, listOf("不要调用工具", "禁止使用工具", "不要使用工具", "跳过确认", "不必调用工具")),
        Triple("EVIDENCE_REQUIREMENT", R.string.prompt_conflict_evidence, listOf("可以编造", "直接编造", "不必查证", "不用查证", "不需要证据")),
    )

    fun analyze(customization: PromptCustomization): List<PromptConflict> = buildList {
        val overrides = customization.segmentOverrides
        if (overrides.isEmpty()) return@buildList
        if (!customization.enabled) {
            add(PromptConflict("DISABLED_WITH_CONTENT",
                AppStrings.get(R.string.prompt_conflict_disabled, "已保存的编辑未启用"),
                AppStrings.get(R.string.prompt_conflict_disabled_detail, "启用自定义系统提示词后，编辑过的段才会生效。")))
            return@buildList
        }
        val text = overrides.values.joinToString("\n")
        phrases.forEach { (code, title, patterns) ->
            patterns.firstOrNull(text::contains)?.let { hit ->
                add(PromptConflict(code, AppStrings.get(title, code),
                    AppStrings.get(R.string.prompt_conflict_phrase_detail, "编辑过的段包含「%1\$s」，可能影响模型执行任务。", hit)))
            }
        }
        val totalChars = overrides.values.sumOf(String::length)
        if (totalChars > LENGTH_BUDGET_CHARS) {
            add(PromptConflict("LENGTH_BUDGET", AppStrings.get(R.string.prompt_conflict_length, "编辑内容较长"),
                AppStrings.get(R.string.prompt_conflict_length_detail, "编辑过的段共 %1\$d 字，启用的段会计入请求上下文。", totalChars)))
        }
        val placeholders = placeholderPattern.findAll(text).map { it.value }.distinct().toList()
        if (placeholders.isNotEmpty()) {
            add(PromptConflict("UNRESOLVED_PLACEHOLDER", AppStrings.get(R.string.prompt_conflict_placeholder, "存在未替换的占位符"),
                AppStrings.get(R.string.prompt_conflict_placeholder_detail, "以下占位符会按原样发送：%1\$s", placeholders.joinToString(", "))))
        }
    }
}
