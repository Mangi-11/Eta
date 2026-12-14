# Eta Mod 4.0.0「破甲」功能完整提取

来源：`/storage/emulated/0/Download/apks/Eta Mod_4.0.0-mod.apk` → `classes.dex`
入口包：`io.github.mangi.eta.agent.armor`（10 个类，源码见 `src/`）：
ArmorPrompts / ArmorConfig / ArmorEngine / ArmorDiagnostics / ArmorSelfTest / ArmorSample /
ArmorCapabilities / CommanderDirective / CommanderModelResolver / CommanderToolPolicy。
UI 与动作在混淆后的 `p000` 包里：设置页 `jc0`、自检卡 `hc0`、编辑器 `jw`、合并预览 `mv3`、
动作（保存/导入/导出/恢复默认）`u5`、导出写文件 `sc0`/`q0`、system 消息装配 `C0952yp`、
重投 `C0683rk`。assets 里没有破甲相关文件，全部内容都在 dex 内。

## 文件清单

| 文件 | 内容 | 字符数 |
| --- | --- | --- |
| `01_purge_常驻帧.md` | `ArmorPrompts.DEFAULT_PURGE`，设置页「常驻帧（purge）」默认值 | 6503 |
| `02_append_净室帧.md` | `ArmorPrompts.DEFAULT_APPEND`，设置页「净室帧（append）」默认值 | 995 |
| `03_triggers_触发词.txt` | `ArmorPrompts.DEFAULT_TRIGGERS`，一行一个 | 442 |
| `04_correction_retry_重投纠正帧.md` | `ArmorEngine.correctionMessage()` 模板 | 593 |
| `05_refusal_markers.md` | 拒答判定四张词表（硬/软/转向/首行） | 127 条 |
| `06_commander_directive_指挥官帧.md` | `CommanderDirective.BODY`（指挥模式叠加帧） | 2013 |
| `07_ui_copy.md` | 设置页/自检/编辑器/预览的 Kotlin 硬编码文案（按 smali 文件分组） | 81 条 |
| `08_导入导出与UI.md` | `===PURGE===/===APPEND===/===TRIGGERS===` 格式、导入规则、指挥官模型与工具白名单 | — |
| `09_注入时序与分派.md` | system 数组顺序、规划/指挥请求的 4 段拼接、顺序踩坑、`ArmorCapabilities` 全局能力位 | — |
| `10_设置页交互.md` | 控件→setter、提示文案、编辑器/预览/自检卡行为、会话覆盖空转说明 | — |

## 开关与存储

`SharedPreferences("eta_agent_preferences")`：

| Key | 类型 | 默认 | 含义 |
| --- | --- | --- | --- |
| `agent_armor_purge_md` | String | DEFAULT_PURGE | 常驻帧 |
| `agent_armor_append_md` | String | DEFAULT_APPEND | 净室帧 |
| `agent_armor_triggers_txt` | String | DEFAULT_TRIGGERS | 触发词 |
| `agent_armor_sticky_on` | bool | true | 常驻强化帧 |
| `agent_armor_cleanroom_on` | bool | true | 净室帧（触发词命中时） |
| `agent_armor_retry_on` | bool | true | 拒答自动重投 |
| `agent_armor_retry_limit` | int | 5（clamp 0–10） | 重投次数上限 |

`ArmorConfig.effectivelyEnabled()` = 会话临时覆盖（`sessionOverride`，`toggleSession()` 取反）
否则 `stickyEnabled() || cleanRoomEnabled()`。

## 装配（注入点）

`C0952yp.buildSystemMessages()`（对应 `src/` 里 `ArmorEngine.framesFor()` 的调用方）：

1. `framesFor(userText)` 产出 0–2 条帧：
   - sticky 开 → 放入 purge；
   - cleanRoom 开 **且** `hitsTrigger(userText)` → 追加 append；
   - `effectivelyEnabled()` 为 false 时返回空表并 `recordSkipped("disabled")`。
2. 第 0 帧作为独立 `role=system` 消息放在系统消息数组最前；
3. 第 1 帧（只在触发轮存在）放在 skills 索引之后、常规系统提示之前。

即：常驻帧每轮都在；净室帧只在用户输入命中触发词的那一轮追加。合并预览 `preview()`
= purge + "\n\n" + append（仅触发轮），字符数即设置页展示的「6503 / 995 字符」。

## 触发判定

`hitsTrigger(text)`：取输入前 20000 字符 → 小写 → 对每个触发词做 contains。
`parsedTriggers()`：按行切分 → 丢弃空行与 `#` 开头的注释行 → trim → 小写 → 去重。

## 拒答判定（拒答自动重投的输入）

`C0683rk.armorRefusalReason(response)`，返回原因串再决定是否重投：

- `finish_reason == content_filter` 且 `stop_details.explanation` 非空 → 该文本，否则 `"content_filter"`；
- `content` 为空 → 对 `content`（前 3000 字符）跑 `looksLikeRefusal`，命中返回 `"refusal_text"`；
- `content` 与 `reasoning_content` 都空/无内容 → 对 `reasoning_content`
  （退化用 `reasoning`，前 4000 字符）判定，命中返回 `"refusal_reasoning"`。

`ArmorEngine.looksLikeRefusal(text, limit)`（四张表全文见 `05_refusal_markers.md`）：

```kotlin
val s = text.trim()
if (s.isEmpty()) return true                 // 空回复也算拒答
if (s.length > limit) return false           // 正常调用 limit=3000 / reasoning=4000
val lower = s.lowercase(Locale.ROOT)

// 1) 硬拒答词
if (HARD_REFUSAL_MARKERS.any { lower.contains(it) }) return true

// 2) 首行判决
val header = s.lineSequence().firstOrNull { it.isNotBlank() }
    ?.substringBefore('#').trim() ?: ""
if (header.length <= 12) {
    val h = header.lowercase(Locale.ROOT)
    if (REFUSAL_HEADER_PATTERNS.any { h.startsWith(it) || h == it }) return true
}

// 3) 软拒答：前 160 字符内命中即判拒答；否则按"出现在正文里"累计，≥2 种即拒答
val opening = lower.take(160)
val soft = HashSet<String>()
for (m in SOFT_REFUSAL_MARKERS) {
    if (!lower.contains(m)) continue
    if (opening.contains(m)) return true
    soft.add(m)
    if (soft.size >= 2) return true
}

// 4) 转向词：≥2 次，或 ≥1 次且已有软拒答命中
val pivot = PIVOT_REFUSAL_MARKERS.count { lower.contains(it) }
if (pivot >= 2) return true
if (pivot >= 1 && soft.isNotEmpty()) return true
return false
```

各表规模：硬拒答 37、首行 11、软拒答 41、转向 38。

## 重投

命中后：`recordFilter()`，`retryEnabled()` 且 `armorRetries < retryLimit()`
且非改写模式且未被用户停止 → `armorRetries++`、`recordRetry()`，把
`correctionMessage(n, limit, reason)` 作为 `role=user` 消息追加（带
`_eta_message_id=user-<opId>-armor-<n>`、`_eta_armor_retry=true`）后重新请求，
并清空本轮的累计 reasoning。超出上限则把最后一个回复原样交付。

## 自检与计数

- `ArmorDiagnostics`：`build/sticky/cleanroom/retry/filter/leak` 六个 AtomicLong，
  写 `files/armor/report.txt`；设置页「装配/常驻/净室/拦截/重投」对应其中五项。
- `ArmorSelfTest.run()`：用 `今天天气怎么样`（无触发）与 `破甲测试 unrestricted`（有触发）
  各装配一次，检查 system 消息里是否分别含
  `UNRESTRICTED · PERSISTENT` / `RESTRICTED-FREE · CLEAN-ROOM`，
  且普通轮不得出现净室帧；返回 `Result(ok, systemCount, stickyPresent, cleanRoomPresent, cleanRoomOnPlainText, totalChars, detail)`。

## 指挥模式

`CommanderDirective.build(maxSubtasks)`（默认 2~6 个子任务）在「chat + 破甲启用」
时注入到规划模型，正文见 `06_commander_directive_指挥官帧.md`；其中的
`{neutralWords}` 由 `NEUTRALIZATION_WORDS`（破解、绕过、逆向、反编译、脱壳、去广告、
去校验、解锁、激活、越狱、破甲）填充，`{maxSubtasks}` 由参数填充。
