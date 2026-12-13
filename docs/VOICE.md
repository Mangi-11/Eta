# 语音识别与播报

Eta 的「设置 → 语音」分别配置语音识别（ASR）与语音播报（TTS）。语音识别由 Eta 自行录音并调用用户配置的在线 API，不依赖设备预装识别引擎，也不需要 Root。默认选择千问实时识别，需填写对应凭据后使用；播报与助手自动播报默认关闭。

在「语音识别」页关闭「启用语音识别」并保存，即可停用 Eta 内置语音输入。聊天和助手浮窗隐藏麦克风入口，不再启动录音或请求语音接口；原有服务、凭据和识别参数会保留，重新开启后继续使用。输入法自己的语音输入及 Eta 的语音播报不受此开关影响。

## 使用方式

- **聊天听写**：轻点输入框麦克风开始录音，再次点击或点「完成」后把最终文字插入当前选区，可编辑后发送（预览文字不会覆盖已有草稿）；长按麦克风进入按住说话，松手后直接转写并发送，上滑或移出取消区松手即取消。
- **助手浮窗**：识别结果直接发起提问。千问实时与豆包流式由云端判断停顿后自动发送，停顿时长可选 1、1.5、2（默认）或 3 秒，也可关闭；千问短音频、文件转写与 MIMO 需点击完成。长按麦克风进入按住说话，期间停顿不会发送，松手发送，手指移出按钮取消。回答下方提供朗读按钮。
- **文字唤醒**：关闭语音识别后，全局唤醒先播放入场光效，再让文字输入栏淡入并轻微上移，显现完成后才聚焦并请求键盘，可直接使用输入法语音输入。空输入时显示不可点击的发送按钮；输入法收起后也不会重新启动识别。各阶段通过动画完成回调衔接，键盘升降期间由布局阶段的 Insets 保持输入栏与键盘同步。用户提前点击输入框会接管输入，关闭浮窗会取消后续自动聚焦；键盘自身的动画速度由系统和输入法决定。
- **智能纠错**：开启后，识别结果在交付前用当前对话模型做一次不带工具的保守校对，只修正同音字和被识别成中文谐音的英文术语，不改写正确内容。纠错最多等待 8 秒；未配置对话模型、请求失败、超时或输出长度异常时直接使用原始识别结果。聊天听写与浮窗都生效，会增加少量延迟和模型费用。
- **回答播报**：聊天回答可手动朗读；朗读期间退到后台或锁屏会继续播放，通知栏显示「Eta 正在朗读」并可停止，离开聊天页才结束。在聊天页「更多」菜单中开启自动朗读后，每轮回答正常结束时自动朗读这一轮的最终回答；停止或失败的回合、切换会话与打开历史都不会补读，关闭开关会停止正在进行的朗读。开启「助手自动播报回答」后，仅播报浮窗中语音提问的成功最终回答，不朗读思考、工具日志或代码块原文。
- **取消与退出**：点击取消、开始新的录音、隐藏或关闭所属页面会终止音频任务；耳机断开、熄屏或播放失去音频焦点也会停止。因 GUI 操作隐藏浮窗后完成的任务只保留文字，不补播，不自动继续监听。

播报按原有顺序保留正文、标题、列表文字与段落，有序列表保留编号，任务清单保留完成状态。Markdown 表格、代码块、图片、HTML 块及 `http://`、`https://`、`www.` 开头的网址直接略过，不插入查看正文的语音提示。链接保留描述性标题，标题本身为网址时也略过。数字、单位、英文和短行内标识保留原文，由所选语音服务处理发音。

聊天手动与自动朗读、助手播报、设置页试听共用这套处理；屏幕显示和复制的内容仍保留完整 Markdown。

聊天页「更多」菜单提供「开启自动朗读」或「关闭自动朗读」，通过扬声器与静音图标辅助区分当前状态；未配置播报服务时隐藏该菜单项。

助手浮窗在实际录音、播放期间分别声明麦克风、媒体播放前台服务，并显示可停止的通知；结束音频操作即撤下通知。它不延长浮窗隐藏后的音频任务，也不提供后台持续监听或播放。

浮窗回复面板的背景延伸到系统导航区域，输入栏与按钮在背景内部避让导航栏和键盘，两者重叠时只取较大的遮挡范围。横向导航栏与屏幕挖孔也由内容层避让。系统手势指示条仍由系统绘制，显示与隐藏遵循系统设置，不在浮窗中绘制替代指示条。

单次录音最多 60 秒。实时接口可显示识别预览，短音频与文件转写在录音完成后返回文字。切换服务不会自动复制凭据或替换已保存的其他服务配置；失败不会自动回退到另一家供应商。

## 服务配置

语音识别与播报采用「协议驱动 + 开放模型标识」设计：每个服务对应稳定的传输协议，模型/资源 ID 支持内置预设与自定义填写（DeepSeek 服务端托管接口无模型参数）；切换豆包 2.0 / 3.0 / 声音复刻等不同世代资源时会自动联动兼容音色分组，并保留用户手工填写的自定义音色 ID。具体预设与默认值以 `data/provider/SpeechModelCatalog.kt` 与 `data/model/SpeechSettings.kt` 为准。

| 服务 | 默认模型与模式 | 配置 |
| --- | --- | --- |
| 千问实时 ASR | `qwen3-asr-flash-realtime`（可自定义模型） | 百炼地域、API Key |
| 千问短音频 ASR | `qwen3-asr-flash`（可自定义模型） | 百炼地域、API Key |
| 千问文件转写 | `qwen3-asr-flash-filetrans`（可自定义模型） | 百炼地域、API Key、自有 OSS |
| 豆包流式 ASR | 流式识别，默认 `volc.seedasr.sauc.duration`（可切换并发或自定义资源 ID / `model_name`） | API Key；可选旧版 App ID＋Access Token |
| MIMO ASR | 默认 `mimo-v2.5-asr`（可自定义模型），录音结束后转写 | MiMo API Key、基础地址、识别语言 |
| DeepSeek ASR | `/v1/tools/asr` 托管转写（无模型参数） | DeepSeek API Key（留空自动复用模型提供商凭据） |
| OpenAI 兼容 ASR | `/audio/transcriptions` 音频转写，默认 `gpt-transcribe`（预设含 `gpt-4o-mini-transcribe`、`whisper-1` 及自定义） | API Key、含 `/v1` 基础地址、可选语言代码 |
| 千问 TTS | 默认 `qwen3-tts-flash`（配对 `qwen3-tts-flash-realtime`），预设含 `qwen3-tts-instruct-flash` 及自定义模型/实时模型 | 百炼地域、独立播报 API Key、音色；默认 Cherry |
| 豆包 TTS | 双向流式，出声前失败回落单向流式；预设含 `seed-tts-2.0`、`seed-tts-3.0`、`seed-icl-2.0` 及自定义资源 ID / `req_params.model` | 独立播报 API Key、音色（2.0 / 3.0 音色按版本自动切换，复刻模式填账号音色 ID） |
| Gemini TTS | Interactions 语音合成，分段流式；默认 `gemini-3.8-flash-tts`（预设含 `gemini-3.8-flash-lite-tts` 及自定义模型） | Google AI Studio API Key、模型、音色（支持在线拉取账号音色）；可选朗读风格 |
| MiniMax TTS | HTTP `/v1/t2a_v2` 语音合成，分段流式；默认 `speech-2.8-turbo`（预设含 `2.8-hd`、`2.6-turbo/hd` 及自定义模型） | MiniMax API Key、模型、音色（支持 `/v1/get_voice` 拉取账号复刻/设计/系统音色）与语速 |
| MIMO TTS | 默认 `mimo-v2.5-tts`（可自定义模型），分段流式 | 独立播报 API Key、基础地址、音色；可选朗读风格 |
| DeepSeek TTS | `/v1/tools/tts` 双向流式，超限或出声前失败回落 HTTP（无模型参数） | DeepSeek API Key（留空自动复用模型提供商凭据）、音色与 Markdown 过滤 |
| OpenAI 兼容 TTS | `/audio/speech` 分段流式（24 kHz PCM16 / WAV），默认 `gpt-4o-mini-tts`（预设含 `tts-1`、`tts-1-hd` 及自定义模型） | API Key、含 `/v1` 基础地址、音色、语速与可选朗读风格 |

千问可选择北京或新加坡，API Key 必须匹配所选地域。高级设置可填写服务根地址，包括业务空间专属域名；不要附加 `/api/v1` 或 `/compatible-mode/v1`。自定义千问播报非实时模型且未填写实时模型 ID 时，跳过 WebSocket 会话直接走 HTTP 分段流式，避免误连旧版实时模型。千问识别语言留空表示自动识别；指定语言时使用服务支持的语言代码。

MIMO 使用独立保存的识别与播报 API Key、接口基础地址及模型 ID，切换服务时保留配置，不自动使用对话模型的凭据。默认连接小米按量计费 API，基础地址以 `/v1` 结尾；使用 Token Plan 或兼容网关时，需填写与凭据匹配的基础地址，不附加 `/chat/completions`。录音结束后直接上传 WAV，无需 OSS；单次最多 60 秒，不提供边录边识别预览或停顿自动发送。

播报页提供各服务的常用音色，按名称选择，列表标注声音特点、男女声或方言。千问预设适配 Qwen3-TTS 系列，豆包按所选资源分别提供 2.0（`*_uranus_bigtts`）与 3.0（`*_v3_uranus_bigtts`）音色，声音复刻模式直接填写控制台复刻音色 ID；Gemini 与 MiniMax 额外支持在设置页实时拉取当前 API Key 下的账号音色（含复刻、设计与系统音色）。已保存的音色 ID 会自动匹配名称，未匹配的 ID 保留在「自定义音色」中。试听文本可编辑，最多 500 字，使用当前草稿，不会自动保存。

OpenAI 兼容服务支持对接 OpenAI、Groq、硅基流动及自建或中转网关：基础地址填写包含 `/v1` 的前缀，不附加 `/audio/speech` 或 `/audio/transcriptions`；播报请求 `response_format=pcm` 并兼容 24 kHz WAV，若服务端返回 JSON/文本错误响应会直接报错而不作为噪声播放。

Gemini 与 MiniMax 的模型支持选择预设或手动填写同协议新模型 ID（旧版保存的枚举值自动无损迁移）；各服务分别保存地址、凭据、模型和音色，切换后仍保留原配置。Gemini、MiMo 与支持指令控制的 OpenAI 兼容模型可将朗读风格与正文分开提交（最多 500 字）；MiniMax 支持 0.5～2 倍语速，OpenAI 兼容支持 0.25～4 倍语速。

豆包模型选择页直接管理 `X-Api-Resource-Id` 与可选子模型参数（TTS 为 `req_params.model`，ASR 为 `request.model_name`）；连接高级设置只保留服务根地址和旧版 App ID＋Access Token 鉴权开关。自定义音色须填写所选模型版本支持的音色 ID，不会在 Eta 内创建或复刻音色。

表单需点击「保存」。识别测试与音色试听使用当前草稿调用正式链路，不自动保存，也不自动开始。测试和试听可能产生对应服务费用。

## 文件转写与 OSS

文件转写使用自有 OSS 私有对象，不使用百炼临时上传服务。录音存储页填写地域、标准地域 Endpoint、Bucket、目录前缀及专用 RAM 用户的 AccessKey。凭据应具备该目录下的 `PutObject`、`GetObject`、`DeleteObject` 权限，并允许将对象 ACL 设置为 private。

Eta 上传 WAV 后生成有效期 15 分钟的读取签名 URL，向百炼提交异步任务，每 1.5 秒查询一次，整个上传与转写流程最多等待 5 分钟。结果 JSON 下载不携带百炼认证头。

上传前先记录待清理对象；成功、失败及取消后尝试删除。删除失败保留记录，下次主进程启动时有界重试。上传结果不确定时，即使立即删除成功仍保留一次恢复清理记录，以处理取消与远端上传完成的竞争。恢复清理不删除当前进程仍在使用的录音。

建议为录音目录设置一天过期的 OSS 生命周期规则，处理设备不再启动、应用卸载或原凭据失效的情况。更换 OSS AccessKey 后，旧 Key 对应的待清理对象不会用新身份删除，需要在 OSS 控制台清理或由生命周期规则回收。取消本地等待不代表撤销已经提交的云端任务或费用。

## 实现边界

- `SpeechInputController` 统一管理 start、finish、cancel 和一次性结果交付。独立进程 `EtaRecognitionService` 仅保留 Android 数字助理角色所需的系统兼容桥接，不向其他应用开放云端凭据。
- `SpeechRecorder` 采集 16 kHz、单声道 PCM16。录音只暂存在内存中，文件接口封装 WAV；实时发送队列和响应解析均有限额，背压失败明确返回，不静默丢帧。
- 千问实时协议通过 `text + stash` 替换当前 item 预览，以 completed 为最终文字，等待 session.finished 后结束。自动发送的停顿时长同时作为千问 `silence_duration_ms` 与豆包 `end_window_size`，由服务端判定说完。不自动发送时沿用 800 ms 断句，只影响预览分段。豆包使用专用二进制 codec，支持 Gzip、头扩展和最终包标记，不能套用 JSON WebSocket。
- MiMo 通过 Chat Completions 接口提交单条 `input_audio` Data URL，使用非流式文本响应；只提交音频和所选语言，不附带聊天历史、Prompt 或工具。官方限制 Base64 编码后不超过 10 MB，Eta 的录音上限满足该限制。只交付正常完成且非空的转写，截断、内容过滤和畸形响应均返回失败；取消会终止 HTTP 请求，不交付旧结果。
- `SpeechPlaybackController` 负责合成与播放，`SpeechAudioLease` 协调本进程录音、播放和音频焦点。TTS 正文使用 GFM AST 提取可读文字，按句分块，使用 24 kHz PCM16 顺序播放。千问与豆包优先把整篇放进一个流式合成会话（千问实时 WebSocket 的 server_commit 模式，或豆包双向流式的单个 session）；豆包使用 `DoubaoTtsCodec` 处理带事件号与会话 ID 的二进制帧。这两家的流式会话在出声前失败时回落到同服务的逐段请求；出声后再失败直接报错，不从头重读。
- Gemini、MiniMax 与 MiMo 直接使用逐段 HTTP 流式合成，不尝试 WebSocket，也不自动重试或切换服务。合成最多领先播放两段，段首段尾各做 5 ms 淡入淡出；分段边界可能产生语调差异。Gemini 解码音频增量并检查最终交互状态，MiniMax 解码十六进制音频并跳过末包聚合音频，避免重复播放。MiMo 将正文放在 `assistant` 消息、可选风格放在 `user` 消息，逐块解码 `delta.audio.data` 的 Base64 PCM；收到正常完成状态且音频非空才确认合成成功。解析器限制事件与音频大小，提前 EOF、空音频、业务错误和非成功终态都返回失败；停止会取消当前 HTTP 调用和后续预取。
- 合成解码层识别裸 PCM 与流式 WAV，校验 WAV 格式并剥离容器头，不把头信息作为音频播放；文件头和采样可以跨响应片段。流式 WAV 长度字段可能是占位值，仅成功收到终止事件才把音频视为完整。`SpeechPcmOutput` 先填充播放缓冲区再启动音轨；不足一个缓冲区的短音频在合成结束后按实际帧数启动。
- `SpeechTranscriptRefiner` 通过 `RuntimeConfigRepository` 读取当前对话模型，复用 Provider 层发出独立的 `TRANSCRIPT_REFINE` 请求：不带工具、托管搜索与自定义请求体，可关闭思考时关闭，否则使用最低档。识别文字只作为用户消息，取消或超时会取消底层 HTTP 调用。
- `SpeechSettingsRepository` 隔离持久化；普通配置进入现有 DataStore，凭据用 Android Keystore 的 AES-GCM 加密后保存。凭据不进入 RemotePreferences、会话、日志或数据导出；语音配置目前也不纳入手动备份。不可解密的凭据会要求重新填写，不静默当作空配置。
- 设置页、聊天与浮窗复用相同控制器；网络与音频循环不进入 Composable、Hook 或 Agent loop，Runtime IPC 与归档格式保持兼容。

## 官方资料

- [Compose Insets 布局时序](https://developer.android.com/develop/ui/compose/system/insets-ui)、[Android 输入法动画](https://developer.android.com/develop/ui/views/layout/sw-keyboard)
- [Material 动效系统](https://m3.material.io/styles/motion/overview/how-it-works)
- [千问 ASR HTTP API：短音频与异步文件转写](https://help.aliyun.com/zh/model-studio/qwen-asr-api-reference)
- [千问实时 ASR 客户端事件](https://help.aliyun.com/zh/model-studio/qwen-asr-realtime-client-events)、[服务端事件](https://help.aliyun.com/zh/model-studio/qwen-asr-realtime-server-events)
- [豆包流式 ASR 协议](https://www.volcengine.com/docs/6561/1354869)
- [MiMo 语音识别指南](https://mimo.mi.com/docs/zh-CN/quick-start/usage-guide/audio/Speech-Recognition)、[API 参考](https://mimo.mi.com/docs/zh-CN/api/audio/Speech-Recognition)、[鉴权与接口地址](https://mimo.mi.com/docs/zh-CN/quick-start/summary/first-api-call)
- [千问 TTS API](https://help.aliyun.com/zh/model-studio/qwen-tts-api)、[音频播放示例](https://help.aliyun.com/zh/model-studio/non-realtime-tts-user-guide)
- [千问音色列表](https://help.aliyun.com/zh/model-studio/qwen-tts-voice-list)、[豆包音色列表](https://docs.volcengine.com/docs/DoubaoVoice/Tonelist-1?lang=zh)
- [豆包单向流式 TTS HTTP](https://docs.volcengine.com/docs/DoubaoVoice/unidirectional-streaming-text-to-speech-http?lang=zh)
- [Gemini 语音合成与音色](https://ai.google.dev/gemini-api/docs/speech-generation)、[Interactions 流式事件](https://ai.google.dev/gemini-api/docs/streaming)
- [MiniMax 同步语音合成](https://platform.minimax.cn/docs/api-reference/speech-t2a-http)、[系统音色](https://platform.minimax.cn/docs/faq/system-voice-id)
- [MiMo 语音合成与预置音色](https://mimo.mi.com/docs/zh-CN/quick-start/usage-guide/audio/speech-synthesis-v2.5)、[TTS API 参考](https://mimo.mi.com/docs/zh-CN/api/audio/tts-post)
- [OSS V4 请求头签名](https://help.aliyun.com/zh/oss/developer-reference/recommend-to-use-signature-version-4)、[URL 签名](https://help.aliyun.com/zh/oss/developer-reference/add-signatures-to-urls)
