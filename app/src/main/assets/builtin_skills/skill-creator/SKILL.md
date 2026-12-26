---
name: skill-creator
description: 创建与优化 Skills 的工作流指南；当用户需要新增技能或改进现有技能时使用。
---

# Skill Creator

当任务是创建、优化或维护一个 Skill 时使用此工作流。

已安装 Skills 位于应用私有目录 `files/skills/<skill-id>/` 下（可参考 `<available_skills>` 中现有条目的父目录路径；待打包草稿也可先放在当前工作区的 `skills/<skill-id>/` 下），Agent 通过 `SKILL.md` 的 frontmatter 以及随附的 `scripts/`、`references/` 或 `assets/` 发现并使用它们。

## 核心原则

1. frontmatter 精准简洁，明确触发边界。
2. 正文短小精悍、面向执行步骤。
3. 将详细参考资料放到 `references/`，避免 `SKILL.md` 臃肿。
4. 重复出现且容易出错的操作优先沉淀为可复用脚本或模板。
5. 面向真实运行环境设计：终端、工作区文件、内置工具与 Android 自动化能力。

## 目录结构

每个 Skill 都必须包含 `SKILL.md`，按需附带子目录：

```text
skill-id/
├── SKILL.md
├── scripts/
├── references/
└── assets/
```

只创建实际需要的目录，不留空目录。

## Frontmatter 规范

仅保留以下字段：

```yaml
---
name: my-skill
description: 说明该技能解决什么问题，以及何时应该触发。
---
```

将 `description` 写成清晰的触发契约：

- 明确说明任务类型。
- 明确说明触发信号或用户意图。
- 涉及特定环境或工具时一并点明。

## 正文编写建议

正文面向 Agent 而非宣传文档，优先包含：

- 清晰的执行步骤与边界条件
- 简明判断规则
- 对具体文件或目录的引用
- 明确的异常处理方式

避免冗长背景介绍、重复常识以及应归入 `references/` 的大段参考资料。

## 附属资源选择

- `scripts/`：流程脆弱、重复编写相同代码或需要确定性输出时使用。
- `references/`：需要协议说明、字段结构、规范文档且每次仅需按需查阅局部内容时使用。
- `assets/`：需要供复制或编辑的模板、图标或示例文件时使用。

## 创建与更新流程

1. 明确该 Skill 要解决的重复任务及典型用户请求。
2. 划分哪些内容放进 `SKILL.md`，哪些放进附属资源目录。
3. 在目标 `skills/<skill-id>/` 下创建或更新文件（id 仅使用小写字母、数字与连字符，并与目录名一致）。若直接写入应用私有 `files/skills/` 目录，调用终端时**必须指定 `identity="user"`**，切勿以 `root` 身份写入或从外部目录 `mv` 移入，以免文件属主或 SELinux 标签失配导致应用进程无法读取。
4. 编写清晰的 `description` 与紧凑步骤，必要时补充附属资源。
5. 通读检查，删去显而易见、重复或过于宽泛的内容。
6. 请求创建或修改 Skill 时，直接落盘实际文件，而不是仅作文字说明。
