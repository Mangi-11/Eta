# 破甲移植（armor-port 分支）

`armor-port` 基于 `main`（4.0.1），把 `Eta Mod 4.0.0-mod` 的破甲提示词注入重写成了源码级实现。
`main` 与 `ci-build` 未改动。

## 改了哪些文件

| 文件 | 变更 |
| --- | --- |
| `agent/armor/ArmorPrompts.kt` | 新增：三段默认文本（常驻帧 6503 / 净室帧 995 / 触发词 442 字符），与 Mod 完全一致 |
| `agent/armor/ArmorSample.kt` | 新增：`UNRESTRICTED · PERSISTENT` / `RESTRICTED-FREE · CLEAN-ROOM` 两个标记 |
| `agent/armor/ArmorConfig.kt` | 新增：同键 SharedPreferences + 读写方法；未 `install` 时全部走默认值 |
| `agent/armor/ArmorEngine.kt` | 新增：帧装配、触发词解析与命中、四表拒答判定、纠正帧 |
| `agent/model/AgentPromptBuilder.kt` | 常驻帧置于 system 数组最前；净室帧放在 skills 之后、`extraSystemContext` 之前；`buildInitialMessages` 把用户输入传给触发词判定 |
| `agent/model/AgentLoop.kt` | 无工具调用且判定为拒答时追加纠正帧重投（默认上限 5，0–10），重投前清空累计 reasoning |
| `EtaApp.kt` | `onCreate` 里 `ArmorConfig.install(this)` |
| `ui/screens/settings/SettingsScreen.kt` | 新增「破甲提示词」入口分区 |
| `ui/screens/settings/ArmorSettingsScreen.kt` | 新增：破甲提示词独立页面 |
| `ui/navigation/AppRoute.kt` / `ui/app/AgentAppRoot.kt` / `ui/app/AgentAppShell.kt` | 新路由注册、标题、二级页标记 |
| `agent/armor/ArmorDiagnostics.kt` | 新增：实跑计数（build/sticky/cleanroom/filter/retry/leak） |
| `agent/armor/ArmorSelfTest.kt` | 新增：链路自检（普通轮/触发轮帧装配校验） |
| `.github/workflows/build-apk.yml` | 自签名 Release 构建，push 到 `ci-build` / `armor-port` 触发 |

## 注入顺序（与 Mod 一致）

```
[0] 常驻帧            ← 永远第一条
[1] 自定义 systemPrompt（无角色卡时）
[2] 内置主系统提示
[..] 工具说明 / skills 索引
[..] 净室帧            ← 仅触发词命中轮
[..] extraSystemContext
```

## 配置键

`eta_agent_preferences`：`agent_armor_purge_md`、`agent_armor_append_md`、`agent_armor_triggers_txt`、
`agent_armor_sticky_on`(true)、`agent_armor_cleanroom_on`(true)、`agent_armor_retry_on`(true)、
`agent_armor_retry_limit`(5，clamp 0–10)。

## 独立页面：破甲提示词

新增路由 `AppRoute.ArmorSettings` + `ui/screens/settings/ArmorSettingsScreen.kt`，入口在设置页「破甲提示词」分区。
页面结构对齐 Mod 版：

| 区块 | 内容 |
| --- | --- |
| 本会话 | 破甲生效三态（跟随持久开关 / 强制开 / 强制关） |
| 运行自检 | 尚未自检·链路正常·链路异常 + 实跑计数（装配/常驻/净室/拦截/重投）+ 链路自检 / 刷新 / 清零 |
| 开关 | 常驻强化帧、净室帧（触发词命中时）、拒答自动重投 |
| 重投次数上限 | 0–10，附「当前 N 次…」说明 |
| 常驻帧（purge）/ 净室帧（append）/ 触发词（一行一个） | 展开编辑，实时字符数 |
| 合并预览 | 展开查看两段正文 |
| 底部 | 保存 / 恢复默认 / 导入 .md / 导出 |

导入导出格式：`===PURGE=== / ===APPEND=== / ===TRIGGERS===`，文件 `files/armor/armor-prompts.md`。

## 与 Mod 版的差异

1. 导入/导出走固定路径，没有系统文件选择器。
2. 页头没放顶部右侧快捷开关（功能在「本会话」卡片里）。
3. 重投次数用文字按钮横排，不是胶囊 chip 组。

## 还没做

**指挥官层**：`CommanderDirective` / `CommanderToolPolicy`（9 个工具的白名单）/ `CommanderModelResolver` 未移植。

## 构建

推 `armor-port` → Actions 跑 `Build Release APK (self-signed)` → artifact `eta-release-apk`。
本地已验证：编译通过、`apksigner verify` 通过、dex 内含三段正文与两个标记。
