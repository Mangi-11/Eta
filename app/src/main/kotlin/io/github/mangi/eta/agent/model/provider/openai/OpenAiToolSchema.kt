package io.github.mangi.eta.agent.model.provider.openai

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI 协议族（Chat Completions / Responses）发送边界的工具参数 Schema 归一化。
 *
 * 部分上游与兼容网关会独立编译根级 `oneOf`/`anyOf` 的每个分支，要求每个分支自身都是完整对象 Schema；
 * 此处仅对只声明 `required` 的简写分支做语义等价展开，普通 Schema、完整分支及含引用的 Schema 保持原样。
 */
internal object OpenAiToolSchema {
    fun normalize(parameters: JSONObject): JSONObject {
        val result = JSONObject(parameters.toString())
        if (result.optString("type") != "object" || hasReferences(result)) return result
        val union = listOf("oneOf", "anyOf").singleOrNull(result::has) ?: return result
        val branches = result.optJSONArray(union) ?: return result
        if (branches.length() == 0) return result
        val requirements = (0 until branches.length()).map { index ->
            val branch = branches.optJSONObject(index) ?: return result
            if (branch.length() != 1) return result
            val required = branch.optJSONArray("required") ?: return result
            if ((0 until required.length()).any { required.opt(it) !is String }) return result
            required
        }
        val common = JSONObject(result.toString()).apply { remove(union) }
        val commonRequired = common.optJSONArray("required") ?: JSONArray()
        result.put(union, JSONArray().also { expanded ->
            for (required in requirements) {
                val names = linkedSetOf<String>()
                for (array in listOf(commonRequired, required)) {
                    for (index in 0 until array.length()) names += array.getString(index)
                }
                expanded.put(JSONObject(common.toString()).put("required", JSONArray(names.toList())))
            }
        })
        return result
    }

    // 引用或锚点的复制可能改变解析作用域，保留原样交给服务端解释。
    private fun hasReferences(value: Any?): Boolean = when (value) {
        is JSONObject -> value.keys().asSequence().any { key ->
            key.startsWith("$") || key == "id" || hasReferences(value.opt(key))
        }
        is JSONArray -> (0 until value.length()).any { hasReferences(value.opt(it)) }
        else -> false
    }
}
