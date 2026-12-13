package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

internal object AgentSkillToolCatalog {
    fun appendTo(
        tools: JSONArray,
        githubDiscovery: Boolean = false,
        githubInstall: Boolean = false,
    ) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "skills_list",
                    description = "列出已安装的 Skills 及其 id、名称、描述与能力，用于回答可用 Skills 或按关键词查找。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "可选关键词，按 id、名称或描述过滤。"),
                                )
                                .put(
                                    "limit",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "最多返回数量（1–200，默认 50）。"),
                                ),
                        ),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "skills_read",
                    description = "按 id、名称或路径读取已安装 Skill 的完整 SKILL.md 正文；任务匹配某个 Skill 且正文未注入时调用。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "skillId",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "Skill 的 id、名称或 SKILL.md 路径；不确定时先调用 skills_list。"),
                                )
                                .put(
                                    "maxChars",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "最多返回正文字符数（512–64000，默认 16000）。"),
                                ),
                        )
                        .put("required", JSONArray().put("skillId")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "skills_read_resource",
                    description = "读取已启用 Skill 目录内的有界 UTF-8 文本资源（如 references/guide.md），不执行脚本也不越界读取。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "skillId",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 500)
                                        .put("description", "已安装 Skill 的 id、名称或 SKILL.md 路径。"),
                                )
                                .put(
                                    "relativePath",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 1_000)
                                        .put("description", "相对于 Skill 根目录的安全路径，例如 references/guide.md。"),
                                )
                                .put(
                                    "maxChars",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 512)
                                        .put("maximum", 64_000)
                                        .put("description", "最多返回字符数，默认 16000。"),
                                ),
                        )
                        .put(
                            "required",
                            JSONArray().put("skillId").put("relativePath"),
                        ),
                ),
            )
        if (githubDiscovery) appendGitHubDiscoveryTools(tools)
        if (githubInstall) appendGitHubInstallTool(tools)
    }

    private fun appendGitHubDiscoveryTools(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "skills_list_curated",
                    description = "只读列出公开 curated 目录（openai/skills）中可安装的 Skills；后续安装时传返回的 commitSha 作为 ref 以锁定版本。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "skills_inspect_github",
                    description = "只读检查公开 GitHub 仓库并列出包含 SKILL.md 的目录，不会安装。后续安装用返回的 commitSha 作为 ref；有多个候选时询问用户精确路径。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "repository",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 500)
                                        .put("description", "公开 owner/repo 或 https://github.com/... 地址。"),
                                )
                                .put(
                                    "ref",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 200)
                                        .put("description", "可选分支、标签或提交哈希，省略则用默认分支。"),
                                )
                                .put(
                                    "path",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 1_000)
                                        .put("description", "可选仓库内相对目录，用于缩小查找范围。"),
                                ),
                        )
                        .put("required", JSONArray().put("repository")),
                ),
            )
    }

    private fun appendGitHubInstallTool(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "skills_install_from_github",
                description = "从公开 GitHub 仓库安装选定的 Skill 目录（paths 必须来自 skills_inspect_github）。若与单个可替换的用户 Skill 冲突，按原 repository、commitSha、path 与 id 传 replaceExisting=true 重试；内置 Skill 不可覆盖。安装不执行脚本，新 Skill 于下一轮生效。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "repository",
                                JSONObject()
                                    .put("type", "string")
                                    .put("maxLength", 500)
                                    .put("description", "公开 owner/repo 或 https://github.com/... 地址。"),
                            )
                            .put(
                                "ref",
                                JSONObject()
                                    .put("type", "string")
                                    .put("maxLength", 200)
                                    .put("description", "可选分支、标签或提交哈希，推荐传检查返回的 commitSha。"),
                            )
                            .put(
                                "paths",
                                JSONObject()
                                    .put("type", "array")
                                    .put("description", "检查返回的精确 Skill 相对路径列表。")
                                    .put(
                                        "items",
                                        JSONObject()
                                            .put("type", "string")
                                            .put("maxLength", 1_000),
                                    )
                                    .put("minItems", 1)
                                    .put("maxItems", 20)
                                    .put("uniqueItems", true),
                            )
                            .put(
                                "replaceExisting",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "仅在重放单个可替换的 SKILL_CONFLICT 时设 true（paths 仅含一项且 ref 为冲突返回的 commitSha）。"),
                            )
                            .put(
                                "expectedReplacementId",
                                JSONObject()
                                    .put("type", "string")
                                    .put("maxLength", 500)
                                    .put("description", "replaceExisting=true 时必填，原样复制上次 SKILL_CONFLICT 返回的 id，禁止猜测。"),
                            ),
                    )
                    .put("required", JSONArray().put("repository").put("paths")),
            ),
        )
    }
}
