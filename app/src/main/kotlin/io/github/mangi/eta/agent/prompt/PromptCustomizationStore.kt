package io.github.mangi.eta.agent.prompt

import android.content.SharedPreferences
import io.github.mangi.eta.data.repository.PromptCustomizationRepository

/**
 * 自定义提示词的持久化。
 *
 * 存在 App 私有的 Agent 配置里（[PromptCustomizationRepository]），不经过 Hook 进程，
 * 也不读取任何外部目录；外部写入的配置文件永远不会被这里当成提示词。
 */
internal object PromptCustomizationStore {
    val updates = PromptCustomizationRepository.updates

    private var cachedRaw: String? = null

    private var cachedValue: PromptCustomization = PromptCustomization()

    @Synchronized
    fun load(): PromptCustomization {
        val raw = PromptCustomizationRepository.read()
        if (raw == cachedRaw) return cachedValue
        val value = PromptCustomization.decode(raw)
        cachedRaw = raw
        cachedValue = value
        return value
    }

    @Synchronized
    fun save(value: PromptCustomization, editPreferences: SharedPreferences.Editor.() -> Unit = {}): Boolean {
        val raw = value.toJson().toString()
        val written = PromptCustomizationRepository.write(raw, editPreferences)
        if (written) {
            cachedRaw = raw
            cachedValue = value
        }
        return written
    }
}
