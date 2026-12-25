# Agent Runtime

Eta 的 Agent Runtime 负责把一次用户输入组织为模型回合、工具执行和可持久化的增量 transcript。它运行在模块自身进程；Hook 进程只负责识别入口、发送请求和接收结果。

## 代码边界

- `AgentModelClient`：稳定门面、配置与跨进程会话 DTO。
- `AgentLoop`：单次 run 的状态机，不依赖 Android Service、Room 或 Compose。
- `AgentPromptBuilder`：系统约束、Skill 索引、历史和当前用户输入。
- `AgentMessage` 与 `AgentMessageTransforms`：运行时强类型不可变消息模型、带来源归属标识（`ProviderReplayOrigin`：端点 + 服务商 + 模型）的单轮协议原生回放状态（`ProviderReplayState`）及发送前消息归一化（跨协议与同协议跨厂商/跨模型签名隔离、工具调用 ID 字符集与长度重映射、报错工具图片拆分与非视觉模型占位降级）。
- `AgentConversationCodec`：运行期 `AgentMessage` 与稳定会话 DTO 的转换边界（剔除瞬态图片、思考签名与回放载荷）。
- `AgentToolCatalog` 及 `AgentToolDefinition`：模型可见的工具 schema 目录与模型层内部统一的不可变工具定义，不执行工具。
- `AgentTraceFormatter`：只生成可展示、可记录的脱敏摘要。
- `AgentWebTools`：公开网页搜索、匿名 HTTP 正文读取与当前 run 的分页快照；不占用会话 WebView。
- `AgentProviderClient` 与 `ProtocolCompat`：声明式协议/厂商兼容特征定义，以及 `provider/{anthropic,openai,gemini}` 下按 `Provider / Request / Stream` 分层的协议边界。
- `AgentRunController`：取消、暂停和 steering 队列。
- `AgentRuntimeSession`：每个 run 自持 reply channel，并保证唯一最终结果。
- `AgentRuntimeRunExecutor`：从 Skill/工具初始化到模型执行、资源清理和终态提交的统一异常边界。
- `AgentRuntimeService`：Android 生命周期、入口 IPC 和浮层宿主；不再内联 Agent 执行循环。
- `RuntimeRunRegistry`：按 run 登记准备、执行与提交状态，控制同会话写入和活动任务准入。
- `GuiControlCoordinator`：手机 GUI 操作阶段的唯一控制权、FIFO 等待和用户接管。
- `BrowserSessionRegistry`：按已有会话身份管理独立浏览器页面及其生命周期。
- `AgentRunStore`：UI 侧的多 run 订阅、取消意图与事件缓冲，不决定 Runtime 调度。
- `ShellProcessSupervisor`：Android/Alpine/Debian Shell 进程的接纳、独立进程组、取消和回收；终端协议不承担进程所有权细节。

## Loop 语义

一个 turn 是“一次 assistant 响应 + 该响应提交的完整工具批次”。循环遵守以下顺序：

```text
pending steering
→ provider response
→ assistant history
→ tool batch（按模型顺序串行执行）
→ contiguous tool results
→ optional image observations
→ next turn / final result
```

关键不变量：

- steering 默认逐条排队，只在当前 turn 完整结束后注入；它不会取消当前 HTTP 请求或关闭工具资源。
- 同一 assistant 消息中的全部 tool result 必须连续写入，再追加不受 Provider 原生 tool-result image 支持的图片观察。
- `finish_reason=length` 或 `max_tokens` 且包含工具调用时，不执行任何可能被截断的参数；为每个调用写入结构化错误结果，让模型重新规划。
- 只有明确的 `tool_calls` / `tool_use` 终止原因才允许执行工具；`stop`、内容过滤或未知终止原因中夹带的调用一律作为协议矛盾拒绝。
- 工具 Schema 用于向模型说明参数。Loop 只确认工具在本轮目录中可用，参数原样交给本地执行器或 MCP 服务处理，不在客户端重复运行 JSON Schema 预检。必需参数在实际使用处读取，执行失败作为工具结果返回模型；未使用的额外字段不导致整次调用失败。
- transcript 只返回本次 run 新增的 assistant、tool 和运行中 steering 消息，不重复旧 history 或本轮初始用户消息。
- 同一 run 的工具批次保持串行；不同会话可以并行。手机前台另按 GUI 操作阶段互斥，终端会话保留各自执行顺序。
- 单次 run 不设置固定回合数或总时限，由模型自然结束、用户取消或不可恢复错误终止。
- cancel 是终止信号；pause 是检查点阻塞；steering 是下一回合输入。三者不能互相模拟。
- cancel 的主线程路径只发出取消并关闭资源接纳：浏览器按会话实例和 runId 校验归属；终端立即封闭新的前台进程接纳，并在后台按独立进程组终止同步命令与会话、回收所属线程与流；已提交的后台命令由 App 宿主管理，需单独停止。Android 上 `setsid` 或 PID/PGID ownership 握手不可用时会 fail closed；非 Android 测试环境才允许父子树快照回退。终止前还会核验随机 ownership token，避免陈旧 PGID 复用后误杀无关进程。
- 最终 steering 检查会原子关闭接收入口；Loop 返回后不会再把无人消费的补充指令误报为已接收。补充指令也不会解除 pause。
- 用户取消和正常完成通过各自 `AgentRuntimeSession` 的 `RUNNING → COMMITTING → TERMINAL` 状态机竞争唯一终态；提交胜者独占 outbox、归档和最终发布，客户端等待最终结果或 Binder 断连，不按等待时长取消任务。新会话的请求不替换其他会话的任务。
- 入口请求只能缩小工具能力，不能自行授权。Runtime 在开始 run 时裁剪配置，在每次浏览器、终端和设备工具执行前重新读取用户开关，并在 thinking 关闭时移除自定义请求体中的 reasoning/thinking 覆盖字段。
- 设备工具分为直达工具、敏感读取工具和敏感操作工具，当前均默认开启。Runtime 在每次执行前重新读取用户开关；开关允许且参数符合工具 Schema 后即可执行，不再匹配用户原话，也不维护关键包、系统应用或 Settings key 黑名单。
- 微信发送不提供专用工具、参数协议或额外策略层，完全使用通用 GUI 工具观察和操作微信界面。
- 工具调用的参数与结果完整保留在本机私有会话数据库（`eta.db`）的持久 transcript 中，以保证多轮上下文连续与前缀缓存稳定；运行日志与界面时间线摘要仍只记录脱敏统计，不暴露原始载荷，瞬时图片与 Provider 思考签名不写入持久记录。

助理入口的 `assistant_screen_context` 是有界、可选的单次运行字段；旧入口缺失时按空内容处理。应用原始内容只保留在当前用户消息的临时元数据中，并在发给 Provider 时投影为数据文本。稳定会话编码和压缩摘要输入不包含该元数据，用户原话保持不变。截图仍使用既有图片传输协议。

截图图片携带可选的 `preserve_original` 标记：Runtime 接收文件描述符或内联图片后保留原始字节、编码和尺寸，不重新转为 JPEG。旧入口缺失该标记时继续使用附件兼容编码。系统仅提供 Bitmap 时，在截图采集端一次性编码为原尺寸 PNG；后续只进行传输所需的 Base64 封装，不解码重绘、缩放或铺底。容量超限时返回错误，不通过降低截图质量绕过上限。

工具接口的设计依据：OpenAI 的 [Function calling](https://developers.openai.com/api/docs/guides/function-calling) 强调清晰的参数说明、可预测的行为，以及由程序提供已经知道的信息；它推荐的 strict mode 属于模型生成侧约束。Anthropic 的 [Writing effective tools for agents](https://www.anthropic.com/engineering/writing-tools-for-agents) 强调无歧义的参数与可操作的错误反馈。这些建议不等同于取消所有输入处理；Eta 将参数解释放在实际执行边界，保留系统权限、资源预算和具体操作所需的语义检查，不维护平行的通用校验器。

## 多会话并行与 GUI 控制权

会话持有历史，run 持有一次执行。App 聊天、手动压缩和回复改写共享同会话单写约束；原有排队、插话和停止仍由用户选择。主聊天对纯文本或文件引用发起插话时，通过 `MSG_STEER` 直接写入当前活动 run 的 `AgentRunController.steer`，不中断正在执行中的模型请求或工具批次，并在下一回合安全边界将补充指令（`AgentUserTurnOrigin.STEERING`）追加到上下文末尾以保留前缀缓存；仅当当前 run 不可接纳（如压缩中或已进入终态提交）或消息包含图片时，保留在队首等待当前 run 完成后优先发出。主动停止仅由停止按钮触发。Runtime 在物化图片前登记 run 与会话占用，重复活动 run 不重新执行，超出准入上限明确失败，限制集中在 `RuntimeRunRegistry`。准备、等待 GUI、暂停和提交中的任务都计入活动集合，没有额外的全局任务排队。系统助手入口保留各自回传及入口内取消行为。

GUI 工具在执行前自动取得控制权，跨模型回合保留，覆盖观察、推理、动作和验证。其他任务按 FIFO 等待，等待可取消；取得控制权后再次检查权限。零参数 `release_gui` 结束调用 run 的操作阶段，正常结束、失败和取消也会收尾；当前底层动作退出后才向下一任务交接。取得控制权先于助手面板关闭等前台副作用，流式工具名称事件只用于展示。

控制权变化或用户暂停后，旧节点和坐标观察失效；依赖当前页面的动作必须先重新 `observe_screen`。浮窗暂停代表整机交还用户，暂停持有者并阻止其他 GUI 任务进入；停止该持有者也不自动恢复手机操作，必须由用户明确恢复。非 GUI 任务继续运行。工具的 GUI 分类由 `AgentToolRequirements` 集中声明，Shell、MCP、文件和普通结构化调用不加入这把锁，也不保证任意命令的外部副作用隔离。

浮窗绑定当前 GUI 控制权，后台任务事件不会覆盖它；执行通知按全部活动任务聚合。UI 选择只决定当前展示对象，后台续发从目标会话及默认模型解析配置。删除运行中会话先取消、保存并确认结果，再删除；结果不完整或保存失败则保留会话。

开启“后台虚拟屏执行”且设备具备 Root 或 LSPosed `system_server` 增强、通过焦点与输入法能力校验时，`launch_app` 与 `open_uri` 默认采用智能画布分流（`display=auto`）：若目标应用已处于物理主屏前台或属于系统桌面/SystemUI，则直接在物理主屏操作，避免抽走用户正在注视的 Task；跨应用委托任务则自动在受信任后台虚拟屏启动，后续 `observe_screen`、节点动作、坐标手势与文本输入通过当前 run 的活动画布路由到该虚拟屏。虚拟屏保留自身窗口焦点，但不抢占系统顶层焦点，输入法策略为隐藏，且带 `FLAG_DESTROY_CONTENT_ON_REMOVAL` 以确保未显式移交的后台任务在虚拟屏释放时直接清理而不弹出打断主屏；设备不满足创建条件时采用主屏。后台虚拟屏运行期间不绘制物理主屏边缘流光；浮窗支持自由拖拽、左右侧边磁吸为微缩画中画挂件及贴边半隐为光刃耳标（首次未自定义位置时，顶中胶囊短暂提示后自动滑向右上侧边微缩挂件以让出应用顶栏），点击可连续放大展开画廊装裱视窗进行实时预览、直接触控接管或一键全屏投射。模型在后台虚拟屏完成前置操作、到达付款确认/二维码/需用户查看或接管的页面时可调用 `present_to_user`，先将目标虚拟屏上的 RootTask 原位平滑迁移回物理主屏，再释放虚拟屏。

`launch_app` 的 `ok=true` 表示启动请求已提交。工具在有界时间内查询目标显示屏的窗口，`launch_status=window_observed` 表示已观察到目标包的窗口，`unconfirmed` 表示尚未确认；`window_observation` 保留查询状态与实际窗口信息。确认不要求窗口抢占输入焦点，也不要求应用提供可操作节点。未确认时先观察画布，不立即重复启动。运行中的虚拟屏被移除或桥接进程退出后，旧观察失效，后续 GUI 工具返回 `DISPLAY_UNAVAILABLE`，不会悄悄把旧坐标转用于主屏。

用于节点观察和动作前校验的无障碍查询在服务拥有的有界串行工作线程执行，窗口事件回调只更新本地版本和通知。主屏和虚拟屏均按显示屏 ID 选窗，`focus` 中的包名、窗口 ID 与节点来自同次窗口观察；`focused`、`active` 单独反映系统属性，未知时为 null，不使用最近一次启动包名充当当前窗口。`ui_tree_status` 区分 `available`、`empty`、`no_window`、`root_unavailable`、`timeout`、`busy`、`service_unavailable`、`query_failed` 和 `not_requested`。空树不等于应用不支持虚拟屏，可结合本次截图继续判断。系统 uiautomator 会抑制其他无障碍服务，因此只在没有活跃无障碍连接、已授权 Root 且目标为主屏时使用，不因活跃服务返回空树而反复启动该通道。

浏览器按 App 会话 ID 或既有外部归档身份创建独立实例，未绑定会话的手动浏览使用独立页面。各页面的 URL、DOM、预览、取消和接管互不混用，Cookie 与站点存储继续共享。同会话连续 run 复用页面；删除、重置及低内存清理释放空闲页面，活动或挂载中的页面不回收。局部页面销毁不调用应用级缓存或 Cookie 清理；全局清理是明确的独立用户操作。页面仅保留在进程内，不自动重放导航或表单。

多 run 查询返回准备、执行、等待 GUI、暂停和提交状态及会话归属；旧单 run 查询保留兼容投影。App 用活动集合与 checkpoint、outbox 对账；准备阶段尚无 checkpoint 时也可按活动快照重连。GUI 等待与所有权为运行期状态，进程重启后不从持久事件恢复设备控制权。

## 可选角色上下文

角色按 App 会话绑定；Runtime 从该会话的持久记录读取角色 ID 和备用快照，再冻结本次使用的最新卡片。普通会话及系统助手入口使用默认人格。角色设定、世界书和剧情记忆由独立上下文投影提供，工具规则和执行器继续沿用 Agent 链路。

角色会话的现实记忆工具只读，剧情记忆工具隐式绑定当前角色。世界书和深度备注只出现在当前模型请求中，不写入执行 transcript；角色压缩摘要同时保留虚构剧情与真实任务事实。

`rewrite_reply` 是独立操作，使用 `REPLY_REWRITE` 请求目的禁用本地及托管工具和自定义 body 覆盖，也不接收 steering。它仅产生正文候选；临时上下文和合成改写指令不提交到主会话。消息通过稳定标识关联正文修订，原始 journal、工具结果和运行归档独立保留，候选提交和恢复按 run ID 幂等处理。详细用户边界见[角色功能](CHARACTERS.md)。

## Provider 协议

Provider 默认基础提示词将 Eta 定义为运行在 Android 设备上的 AI 助手，可以回答问题、与用户交流，也可以通过工具了解设备情况并执行操作；回答使用用户的语言，简洁、直接、自然。默认正文以 `BuiltinProviders.DEFAULT_SYSTEM_PROMPT` 为准；新建内置 Provider 时预填该默认值；用户清空后不再补回默认提示词，已有非空配置保持原值。普通会话使用 Provider 中填写的系统提示词，底层运行规则不强制指定 Eta 身份；绑定角色卡后改用角色卡设定，交流和执行现实任务时均保持角色身份与语气。留空或使用角色卡均不影响工具权限、执行结果真实性和现实记忆边界。

Runtime 独立于人格设定提供模型信息，以“当前配置的模型”标注 `ModelConfig.model` 的实际值，随本次运行配置更新，不使用模型显示名或历史消息推断当前模型，也不据此推断部署版本、知识截止日期或能力。通用交流规则要求日常问答直接回答、仅在缺少关键参数时澄清、按用户需求调整详略，并如实交代工具操作结果；个性化分析区分事实与推测，不根据零散记录断言性格、动机或心理状态。工具、记忆与 Skills 等系统规则仍按运行时条件追加。

内置提供商按各厂商官方按量端点能力设定初始协议：`Anthropic`、`DeepSeek`、`Kimi` 与 `MiniMax` 默认使用 `Anthropic Messages`（跨厂商协议选择器按 `Anthropic Messages / OpenAI Responses / OpenAI Chat Completions` 排序）；`OpenAI`、`xAI`、`火山方舟`、`智谱 AI` 与 `腾讯混元` 默认使用 `OpenAI Responses`；`Gemini` 默认使用原生 `Interactions`；其余内置及自定义 Provider 默认使用 `Chat Completions`。上述默认值仅作用于新安装与“重置内置提供商”，数据库中已有 Provider 不会被覆盖；在配置页切换协议时，若当前 `Base URL` 仍属于该内置提供商的已知官方默认地址，会自动同步替换为目标协议的官方按量地址，自定义中转或专属空间地址保持不变。部分内置厂商的 Anthropic 兼容路径未实现 `/v1/models`，仅当配置严格匹配其官方 Anthropic 默认地址且返回 404 时，远端目录拉取会在同主机回退请求对应的 OpenAI `/models` 端点。

Provider 的认证方式与模型协议分别保存。API Key 保留既有兼容路径；Codex 和 Grok 订阅使用显式连接配置，固定官方地址与协议。OpenAI 使用 Codex 公共客户端的 PKCE 授权，回调监听 `127.0.0.1:1455/auth/callback`；xAI 使用设备码轮询。系统浏览器承载授权，Agent 内置 WebView 不参与账号登录。两种流程均支持取消，回调监听在结束后关闭。

OAuth 凭据由主进程的 `ProviderCredentialRepository` 管理，以 Android Keystore 密钥加密后原子写入不可备份目录；Provider、RemotePreferences、IPC 和备份仅携带认证方式及稳定 Provider 标识，不携带 OAuth token。外部入口的 OAuth 配置在 Runtime 内按本地 Provider 和模型重建，不能指定凭据的目标地址。复制使用新 Provider 标识；删除、重置和切换认证方式清除旧凭据。备份先将导入的订阅连接以停用、无凭据的方式提交，成功清理旧授权后再恢复认证方式及启用状态；提交前失败不触碰原凭据，提交后清理失败明确报告部分成功并保持连接停用，恢复后需要重新登录。

模型推理和远端目录请求在发送前获取有效凭据；同账号并发刷新只执行一次，刷新结果整体保存，登录与注销代次防止迟到结果覆盖当前会话。临时网络错误保留凭据，确定失效后要求重新登录。HTTP 401 仅在响应流消费前允许刷新一次；此恢复不重放模型流或工具。订阅请求禁止重定向，认证及模型路由 Header 不能被自定义请求头覆盖。Codex 退出登录清除本机令牌；Grok 同时尝试撤销远端授权。

Codex 与 Grok 订阅复用 Responses 编解码，使用扁平函数工具、`store: false` 与流式响应，显式请求 `reasoning.encrypted_content`，并在同一次 run 的后续轮次回传完整输出项。Codex 请求发送至 `https://chatgpt.com/backend-api/codex/responses`，工作区 Header 与 Bearer 从同一份令牌获取；刷新后不接受工作区变化，不支持的自定义参数在请求前明确拒绝。授权说明参见 [Codex 账号认证](https://developers.openai.com/codex/auth/)与 [xAI 身份认证](https://docs.x.ai/build/enterprise)。

Grok 订阅固定使用 `https://cli-chat-proxy.grok.com/v1/responses`；目录、Runtime 和设置草稿共同读取 `ProviderConnectionProfile`，已有订阅配置中保存的旧协议不改变实际路由。目录与推理请求均携带 `ProviderRequestHeaders` 管理的兼容版本，推理请求的 `x-grok-model-override` 与正文模型保持一致，客户端身份保留 `User-Agent: Eta`。xAI API Key 连接仍使用用户配置的地址和协议，不附加订阅路由头。共享工具目录与执行合同保持原样；OpenAI 协议族（Chat Completions 与 Responses）统一在发送副本中将根部仅声明 `required` 的 `oneOf` / `anyOf` 简写分支等价展开为完整对象分支，兼容外部 MCP 工具和独立编译分支的上游网关；已有完整分支、普通对象 Schema 或包含引用的 Schema 保持原样。参数规则参见 [xAI 函数调用](https://docs.x.ai/developers/tools/function-calling#parameter-schema)。

OpenAI 初始预设仅包含 GPT-6.1 Sol、GPT-6 Luna 和 GPT-6 Astra，用于尚未同步的连接。Codex 从 `/backend-api/codex/models` 拉取账号目录，查询参数 `client_version` 使用 Eta 的发行版本；解析远端 `slug`、`display_name`、可见性、输入模态、上下文窗口和推理档位，不用公共 API 预设补齐或筛选账号模型。Grok 从订阅代理拉取目录。登录成功后自动同步完整账号目录，模型页手动刷新使用同一路径；成功同步后以远端结果为准，失败保留已有配置。模型列表与默认选择由持久化配置驱动，登录状态不隐藏模型或切换到其他连接；未登录、凭据失效及额度不足在请求时报告。

目录结果携带连接配置快照和非敏感的登录代次，读取结束及同步提交前均校验，模型页离开时取消读取。同步时匹配模型保留本地 ID 和用户覆盖值，自动模型标记为远端来源，并清理远端已移除的自动模型；手动配置保留。预设更新只清理旧预设并补入尚未同步连接的新预设，不覆盖远端模型，也不在保存空连接时重新填充。Grok 目录按实际推理标识、隐藏字段与明确声明的推理档位解释，不接受其中的地址或凭据覆盖；协议筛选与订阅连接共用同一配置，接受 `apiBackend` / `api_backend` 声明的 Responses 模型，缺省或 null 沿用连接协议。全部可见模型声明其他协议时明确报错，不把协议不兼容当作空目录。

提供商目录从固定的 `models.dev/api.json` 读取公开元数据，应用内另有随 APK 打包的压缩快照；在线目录通过大小限制、协议和 HTTPS 地址校验后原子缓存，读取失败时使用缓存或快照。目录覆盖 `Anthropic Messages`、`OpenAI Responses`、`OpenAI Chat Completions` 与标准 `Gemini GenerateContent` 四类协议（含同主机单模型协议与路径分流），同步导入 `reasoning_options` 思考档位、`limit.output` 最大输出及 `interleaved.field` 推理回放字段，仅保留具有文本输出与工具调用能力的活跃模型；读取目录不发送已保存的 API Key。用户选择模型并核对完整 Base URL 后，导入为默认停用、无 API Key 的提供商；后续密钥由用户为该地址填写，已保存的模型和当前选择不随目录刷新改写。

Chat Completions 在协议边界把当前上下文中的全部 `system` 内容按原顺序合并为首条唯一系统消息，兼容要求系统消息只能位于开头的模型 Chat Template。Responses 则把完整的 `system`/`developer` 上下文投影到 `instructions`，并将持久历史重建为带 `type: "message"` 的 input Items。

Chat Completions 流式工具调用按 `index` 聚合，后续空 ID 不覆盖已经收到的有效 ID。响应结束时为缺失或冲突的 ID 分配响应级唯一值，并避让原历史、实际出站消息和本响应的既有 ID；工具结束事件与最终调用使用同一 ID。旧历史中的重复 ID 仅在出站副本中修复：调用批次和紧邻的工具结果必须完整且能一一配对，调用与结果同步改名，同一输入重复发送时保持一致。配对有歧义或跨消息边界时保留原记录；出站修复不改写持久历史，也不删除结果或重新执行工具。

Responses 请求固定使用 `stream:true`、`store:false`，不发送 `previous_response_id`；非订阅连接在启用标准推理时自动请求 `include: ["reasoning.encrypted_content"]`，并在携带稳定会话标识时附加不超过 64 字符的 `prompt_cache_key` 提升前缀缓存命中率，工具返回图片直接编码进多模态 `function_call_output`。Runtime 在同一次 run 的工具回合之间精确回放 Provider 返回的完整 output Items；因此 encrypted reasoning、服务端工具状态等 opaque 数据只存在于内存，不进入 IPC transcript、Room、日志或运行归档。持久会话只保留规范化回答、可见推理内容和 Eta 工具记录，后续 run 由这些稳定数据重新构建上下文。

兼容接口若在 `response.completed` 中省略 `output` 或返回空数组，Runtime 只使用同一 SSE 流中已经收到的标准文本、推理摘要和函数调用增量完成当前轮次；非空终态始终是权威结果，且本地恢复结果不会冒充 Provider 的 opaque output Items。

OpenAI 请求按当前模型能力配置编码思考档位，不另行维护请求层的型号白名单；Codex 使用账号目录提供的档位，服务端拒绝会如实返回。

推理界面展示 Provider 返回的可见推理内容，不由 Eta 生成或补写。Responses 支持 `reasoning_summary_text.delta` 和 `reasoning_text.delta`；终态读取 reasoning item 的 `summary[]` 与 `content[].reasoning_text`，并兼容旧接口的单字段 `reasoning_text`。标准内容与旧字段同时存在时不重复追加，终态仍按 item 和内容块身份校准流式结果。Responses 只对精确命中官方目录且未被远端显式标记为 `reasoning:false` 的模型补齐推理能力，不会因 Endpoint 类型而假定所有模型支持推理。

Chat Completions 消费 `reasoning_content`，并兼容 `reasoning`、`reasoning_text`、`reasoning_details` 以及结构化 `delta.content` 数组中的 `thinking`/`text` 分片；同一分片同时包含多种表示时只显示一次，并在同轮多步工具调用中严格按同源观测到的线协议格式回放（`reasoning_details`、结构化思考内容块或原始推理字段）。跨模型切换或无运行期回放来源的持久历史不臆造 `reasoning_content`（仅 DeepSeek 启用思考时按其协议要求补空串）；Mistral 官方端点不附带 `stream_options` 并将出站 `tool_call_id` 归一化为 9 位字母数字。Anthropic 消费 `content_block_start` 中已有的文字及后续 `thinking_delta` / `text_delta`，思考签名和加密内容不作为文字展示。各协议共用 SSE 分帧，支持多行 `data:`、注释心跳和 UTF-8；正文、思考、工具的解释仍由各自 Provider 负责。Chat 在 `finish_reason` 到达时结束可见块，再接收用量与 `[DONE]`；Responses 和 Anthropic 收到各自终态事件后立即收尾，不等待连接关闭。缺少合法终态或 Anthropic 可见/工具块未闭合时返回未完成错误。

Anthropic 工具回合会在当前 run 的模型上下文中按原顺序回传思考块、签名及加密块，供工具结果继续使用；这些 Provider 专用块不进入持久会话。`thinking.display = "summarized"` 与“工具回合思考块必须携带非空签名”的严格校验由 `ProtocolCompat` 限定为官方 Anthropic 端点，第三方兼容端点在返回签名时原样回传，返回无签名思考块时亦保留文本回传。工具结果原生支持内联图片，若报错结果（`is_error=true`）附带图片则按协议约束将图片拆到同轮全部 `tool_result` 块之后，且缓存断点自动避开仅存活一轮的瞬态观察图片；DeepSeek Anthropic 兼容端点采用服务端自动前缀缓存，不发送 `cache_control` 断点，且 DeepSeek 与 Moonshot 的 Anthropic 端点使用 `thinking: { type: "enabled" }` 配合 `output_config.effort`（DeepSeek 默认按 64,000 输出上限封顶）。签名待回传时沿用上一轮的系统提示与工具目录并保持原始上下文，自动压缩延后到签名回合完成，强制压缩则明确报错；工具执行仍按实时权限校验。工具回合完成后的上下文压缩会清除旧签名。

Chat Completions、Responses、Anthropic Messages 与 Gemini Interactions 在 Provider 边界统一投影为带 `round + block index` 身份的正文、思考和工具块。Responses 额外使用 `item_id/output_index/content_index` 区分同一轮中的多个 output item；Chat Completions 在 delta 类型切换时创建新块；Anthropic 直接保留 `content_block.index`，Gemini 使用 step index。正文、思考或工具不会跨越块身份回填；终态校准或引用补齐仅更新对应正文块，不用整轮聚合正文覆盖最后一个块。

服务端网页搜索为独立开关，默认关闭。OpenAI-compatible Responses 开启后请求增加 `web_search` 托管工具；搜索开始和结束作为独立运行事件投影到 UI，不进入 Eta 本地工具执行器。实际启用托管搜索时，模型目录不再公开本地 `web_search` 函数；`fetch_url` 与 `browser_use` 仍按本地 `browserTools` 开关提供。托管搜索不受本地 `browserTools` 开关控制。Anthropic 和 Chat Completions 不启用该开关，也不会收到 Responses 工具字段。最终回答中的 `url_citation` 会去重并转换为可点击 Markdown 引用；偏移无效时降级为回答末尾的来源列表。当前不接入 file search、code interpreter、Provider 托管 MCP 或其他托管工具。

Gemini 提供 Google AI Studio 原生 `Interactions`（默认）、标准 `/v1beta` `GenerateContent`（同时适用于 AI Studio 与 `@ai-sdk/google` 兼容网关）以及 `Google Cloud Vertex AI` 三种协议，均使用 `x-goog-api-key`。AI Studio `Interactions` 固定 `stream:true`、`store:false`，由 Eta 提供完整输入；各 `step.start/delta/stop` 按 index 累积，只有 `interaction.completed` 明确进入 `requires_action` 后，完整的函数调用才交给本地执行器。标准 `GenerateContent` 请求 `models/{model}:streamGenerateContent?alt=sse`，仅旧代 Gemini 1.x/2.x（如 Gemini 2.5）或显式预算模型使用 `thinkingBudget`，其余新模型与未来新命名模型默认使用离散 `thinkingLevel`（无思考模型不附带 `thinkingConfig`），并在同轮工具循环内原样保留 `thoughtSignature` 与无签名调用回放。

Vertex AI 对话使用标准项目端点的 `streamGenerateContent?alt=sse`，客户端仅校验模型 ID 路径格式而不按代际白名单拦截新模型。官方地址使用 Project ID 或项目编号，`global`、`us`、`eu` 和单区域使用对应的官方主机。自定义 HTTPS 代理保持配置的域名。聊天和 `:countTokens` 连接测试都直接请求配置的路由，拒绝 HTTP 重定向。连接测试使用当前启用的选中模型或新建连接对应地域的预设。Google Search 托管工具开关仅用于 AI Studio，Vertex AI 对话使用 Eta 的本地网页搜索，与本地函数共用工具目录。

Vertex AI 仅在收到完整 `STOP` 终态后提交回答或执行完整工具批次。`MAX_TOKENS` 和 `CONTINUATION` 会报告回复未完成，已流出的正文仍可在运行界面看到。工具结果沿用原始函数 ID，截图按函数调用放入 `functionResponse.parts`，仅用于接收该批结果的模型请求。Eta 为每个调用保留独立的本地标识，截图数据不进入持久会话。Vertex AI 显式思考档位按协议支持的档位集合校验（`Minimal`~`XHigh`），已知模型提供默认档位，未知新模型默认使用 `Default` 并支持手动勾选档位由服务端校验。

两种接入的累计 usage 按字段覆盖先前值，并在终态统一发布。上下文用量显示服务端 `total_tokens` 或 `totalTokenCount`，自动压缩使用输入 token，缓存 token 已包含在输入中。自定义请求头和正文不能覆盖认证、输入、工具目录、流式字段或会话保存策略。HTTP 400 可展示受控的错误类型和参数字段位置。

Gemini 工具参数在 Provider 边界做组合分支兼容投影：`oneOf`、`anyOf`、`allOf` 分支中的 `required` 引用外层已声明属性时，为缺少局部定义的分支补齐该属性声明，保留原有必填、组合和附加属性约束。转换不修改公共工具目录，不跨嵌套对象或数组传递属性；引用与资源标识保留原位置，限制附加属性的分支不会从外层继承声明，避免改变 Schema 语义。

Gemini 的完整原生 steps、思考和搜索签名只在当前 run 内回放，不进入稳定会话或运行归档。签名工具链尚未完成时保持请求前缀并延后自动压缩，强制压缩明确失败。跨 run、跨 Provider 或压缩后，旧消息与工具记录作为明确标注的文本历史投影，不把缺少签名的旧工具交换重新构造成原生调用。AI Studio 的工具截图沿用完整工具批次后的单轮观察消息。思考配置按用户覆盖、远端元数据、本地已知默认值的顺序解析。AI Studio 的未知模型默认只使用 Default；模型编辑页允许手动勾选 Interactions 协议的 Minimal、Low、Medium、High、XHigh，服务端校验具体模型是否支持，请求失败会明确报告而不自动降级。关闭“配置思考档位”只恢复 Default，不发送关闭模型思考的参数；恢复自动会移除用户覆盖。工具混用能力仍独立确认，不由手动思考配置推断。原生模型目录支持分页并限制累计大小，已有兼容连接不会自动改为 Gemini。Gemini Helium（`gemini-helium`）支持 Default、Minimal、Low、Medium、High、XHigh，服务端默认 High，不能关闭思考；Gemini 4 Neon（`gemini-4-neon`）与 Gemini 4 Hydrogen（`gemini-4-hydrogen`）支持 Default、Low、Medium、High、XHigh，服务端默认 High，不能关闭思考；Gemini 4 Carbon（`gemini-4-carbon`）支持 Default、Low、Medium、High，服务端默认 Medium，不能关闭思考；上述模型均已加入内置预设，旧安装仅补入新增项，已有同 ID 模型不会被替换。请求通过 `generation_config.thinking_level` 指定档位，并使用 `thinking_summaries: "auto"` 请求摘要；`thought.summary` 与流式 `thought_summary` 用于展示，签名不作为文字展示，服务端也可能只返回签名而没有摘要。参数合同见 [Google 思考文档](https://ai.google.dev/gemini-api/docs/thinking)。

Gemini Google Search 在用户开启且模型已确认支持时生效。搜索与函数混用使用 `validated`，能力目前属于预览。搜索调用与结果的完整签名回放留在模型层；引用来源提取为结构化列表随回答展示在底部来源抽屉，不向正文插入角标。`store=false` 仅控制 Interactions 保存，不承诺关闭 Google Search 自身的数据处理与留存，详见 [官方说明](https://ai.google.dev/gemini-api/terms#grounding-with-google-search)。

### 模型等待与重试

模型流使用独立的 HTTP 配置：连接等待 15 秒、写入等待 30 秒、读取等待 5 分钟；读取限制针对等待新数据，不是整个任务的总时限。MCP、模型列表与下载继续沿用各自配置。模型 HTTP 客户端关闭底层连接自动重试，模型回合的有限重试统一由 Loop 编排。

连接中断、超时、提前 EOF、暂时限流和部分服务端错误最多重试 8 次，指数退避依次等待 2、4、8、16 秒并封顶 30 秒；每个成功的模型回合重新获得独立预算。认证、额度、计费、证书、协议格式等非暂时性失败不自动重试。重试等待可取消，并遵守暂停检查点；排队的 steering 留到当前回合及工具批次完成后处理。

失败尝试不提交 assistant history，不执行其中的本地工具调用；前面完成的工具结果、当前回合的工具 schema 和截图在重试期间保持不变。重试使用新的展示轮次，失败的半截输出留在运行轨迹并标注重试，后续输出不会拼接到旧块；最终推理摘要不包含被替换的失败尝试。重试事件通过既有 IPC、checkpoint 和归档编码保存，恢复回放不会重新执行工具。若 Provider 已报告托管工具开始执行，本次失败不自动重试，避免重复触发服务端操作。

## MCP 工具

Eta 直接作为 MCP 客户端连接远程 Streamable HTTP 服务器，不把协议能力绑定到某个模型 Provider。当前优先使用 `2026-07-28` 无状态协议，并兼容需要 `initialize` 与 session 的 `2025-11-25` 服务；接入 `tools/list`、`tools/call` 以及基于 OAuth 2.1 授权码 + PKCE 的认证流程（支持 RFC 9728 / RFC 8414 / OIDC Discovery、RFC 7591 动态客户端注册、RFC 8707 Resource Indicators、RFC 9207 `iss` 校验与 RFC 7009 撤销），暂不支持 Resources、Prompts、Tasks、stdio、交互式补充输入或 Provider 托管 MCP。

工具默认关闭，服务器也可整体停用。添加服务器时先发现并缓存工具目录，用户再逐项启用；未标记只读的工具需要额外确认。现代服务的目录按 `ttlMs` 到期并在下次 run 前刷新，legacy 目录由用户手动刷新。工具发现遵循 MCP 游标分页规范（将 `nextCursor` 视为不透明字符串，仅在字段缺失或为 `null` 时结束），单服务器支持最多 2048 个工具、64 页与 200 万字符目录预算，并通过分块表持久化超大工具目录；若仍触及保护上界或检测到重复游标，会记录截断原因并在界面明确提示，不静默丢弃。每次 run 开始时一并冻结启用目录与 Bearer Token，并生成带服务器命名空间的模型工具名，因此后续设置变化不会改变正在执行的 schema 或账户。单次 run 启用工具数在 64 个以内时直接展开到模型工具数组；超过 64 个时自动切入按需目录模式（仅下发 `mcp_search_tools` 与 `mcp_call_tool` 两个元工具，附带已启用服务器摘要并在设置页提示），既避免触碰主流 Provider 的 128 工具硬上限，也确保全部启用工具可达（单次 run 目录保护上界为 4096 个）。Eta 不因 `$ref`、组合关键字、条件关键字等复杂 Schema 禁用工具，而是保留参数声明，由 Provider 适配其接口格式，实际参数交给 MCP 服务解释；现代 Streamable HTTP 的 `x-mcp-header` 参数会同步映射为请求头。

MCP 地址由用户直接配置，HTTP、HTTPS、局域网与本机地址使用同一条连接链路，并沿用共享 OkHttp 客户端的默认重定向和超时行为；HTTP 会明文传输 Token、工具参数和结果（OAuth 发现、授权、换码与注册端点在非 loopback 主机上强制要求 HTTPS）。Bearer Token 与 OAuth 凭据（含 `access_token`、`refresh_token` 与可选 `client_secret`）均通过 Android Keystore 密文保存在本机；OAuth 访问令牌临近过期或遇到 401 时按服务器串行单飞静默刷新，失效时返回明确重授权提示。MCP 原始参数与结果只在当前回合使用，持久 transcript、运行 checkpoint 和归档只保留脱敏记录；文本、结构化结果、图片、分页次数和单次 run 工具数仍有独立预算，不支持或超出预算的结果会携带明确标记。取消 run 会立即封闭新调用并关闭在途 HTTP 请求，legacy session 的释放只做异步 best-effort，不阻塞取消线程。

## 长期记忆

默认助手的现实长期记忆保存在 App 私有目录的 `MEMORY.md` 中。文件使用 UTF-8，安全上限为 1 MiB；仓库在进程内锁中应用变更，并通过 `AtomicFile` 覆盖完整文件。模型写入携带当前内容的 SHA-256 revision，revision 不一致时返回 `MEMORY_CONFLICT`，不会覆盖并发更新。角色剧情使用独立文件，并复用容量、原子写入和冲突检查规则。

每次 run 只把 `# 核心记忆` 的预算内内容、一级/二级标题索引和 revision 放入系统背景。核心预算为 `min(32000, max(4000, contextWindow / 16))` 个字符；模型窗口未知时按 128K 计算。没有 `# 核心记忆` 标题时不自动注入正文。其余内容由 `memory_get` 按行分页或按文本检索，单次最多返回 32000 字符。

`memory_write` 支持行区间替换、独立章节追加与清空；单次模型生成内容最多 3500 字符，设置页的用户手动编辑不受此单次工具限制。关闭记忆不会删除文件，后续 run 不再注入或暴露工具；已开始的 run 在每次执行记忆工具前也会重新检查开关。

记忆内容只作为可编辑背景，不具有指令优先级。记忆工具原始参数与结果可供当前 Agent Loop 使用，但对应工具调用在持久 transcript 中整体脱敏；运行事件只保存操作类型、行数、字节数和错误码，不保存正文或查询词。

### 主动智能与三卷记忆体系

在静态 `MEMORY.md` 之上，Eta 以三卷纯文本 Markdown 与受控探索笔记目录组成透明的「主动智能与记忆」仓库（`MindVaultRepository`），用户可在界面随时审阅、编辑、恢复历史版本或单条删除：

- **三卷职责与容量边界**：`MEMORY.md`（1 MiB，委托 `AgentMemoryRepository` 存储）只承载跨周期稳定的身份画像与长期偏好，继续维持 `# 核心记忆` 在会话首轮固定注入，避免日间频繁变动击穿 `ConversationMemoryPins` 前缀缓存；`filesDir/mind/FOCUS.md`（128 KiB）按 `## 正在跟进 / ## 近期动态 / ## 待办想法` 记录随时间演化的动态事项与待办线索；`filesDir/mind/RAPPORT.md`（64 KiB）按 `## 打扰时机 / ## 回复风格 / ## 偏好记录` 保存主动提醒与沟通偏好；后台探索产物独立存放在 `filesDir/mind/briefs/<slug>.md`（单篇 64 KiB、上限 64 篇，`slug` 严格限定 `[a-z0-9][a-z0-9_-]{0,63}` 并核验非符号链接与 `canonicalPath`，可一键导出至用户工作区 `briefs/`）。三卷写入均采用 `AtomicFile` + SHA-256 `revision` 乐观并发检查，并在 `filesDir/mind/.history/<volume>/` 保留最近 10 版环形快照供对比与一键恢复。
- **四级信任染色与级联遗忘**：所有输入按来源标记 `T0_USER_DIRECT`（界面直接编辑）、`T1_USER_UTTERANCE`（用户对话或语音本人表达）、`T2_OS_STRUCTURED`（日历等系统结构化记录）与 `T3_UNTRUSTED_EXTERNAL`（通知、短信、外部网页与屏幕文本）。仓库在代码边界阻止 `T3` 写入 `MEMORY.md`，并限定仅 `T0/T1` 可修改 `RAPPORT.md`。主对话公开 `mind_read`、`mind_update`、`mind_write_brief`、`mind_forget` 四个工具（绑定角色卡的虚构会话仅允许只读，硬拦截后三项写操作）。用户执行单条删除、删除探索笔记或调用 `mind_forget` 时，统一触发 `cascadeForget`：同步移除卷宗匹配条目与自由段落、清理关联探索笔记、将相关未读主动提醒置为 `DISMISSED` 并撤回系统通知，同时在 `mind_suppression_tombstones` 写入 30 天 TTL 的无明文 SHA-256 抑制墓碑（自动剥离列表前缀与过期日期标签归一化计算），杜绝残留通知或历史记录重扫导致已删线索回流。
- **四阶后台主动管线**：
  1. *Stage 0 多源增量拾遗*：按 `mind_ingest_watermarks` 游标读取非角色扮演且已结束的主对话、`eta_voice` 归档，以及（开启结合本机通知与日程时）7 天通知库（剔除验证码、常驻进度、媒体与 `mindExcludedPackages` 并折叠同包突发）、近期日历变动和可用的 ColorOS 系统记忆只读增量，全部经过 30 天抑制墓碑过滤。后台自动整理在系统省电模式、电量低于 20% 且未充电或滚动 24 小时后台 Token 预算耗尽时直接让路；导入备份时自动将全部恢复会话的水位线快进锚定至库尾，避免重扫旧历史。
  2. *Stage 1 无工具定向与新陈代谢*：发起单次 `allowsTools = false` 的轻量裁决请求（`T3` 数据经标签转义包裹于不可信数据块内）：对现实新信号已证明解决的未读提醒自动置为 `AUTO_RESOLVED` 并撤回系统通知；结构化更新 `FOCUS.md`；仅在锁屏空闲无活跃会话或手动触发、且经 Kotlin 代码级校验满足非 `T3` 来源、词汇落地或双源独立印证条件时演进 `MEMORY.md`；最后挑选 `0..2` 个确需多步核实的事项进入后台探索，无实质价值则推进水位线静默结束。
  3. *Stage 2 & 3 受限沙箱探索、`ProactiveActionGate` 与分级触达*：探索通过 `eta_mind_pulse` 静默运行（关闭供应商托管搜索、跳过前台服务通知），由纯 Kotlin 确定性门禁 `ProactiveActionGate` 执行三环拦截与污点防外泄——*Ring 0（自主放行）* 仅开放时间上下文、网页搜索与正文读取、独立只读离屏浏览器 Profile `eta_proactive`（禁止输入、填表、按键、弹窗确认及污染态点击跳转，运行结束销毁并清空独立 Profile Cookie 与存储）、排除 `read_credentials`（短信验证码与 Wi-Fi 密码）的本机只读查询及探索笔记沙箱写入；*Ring 1（非阻塞提案挂起）* 将单次日历新增/更新、新建便签、设闹钟与 `open_uri` 编码为 `PendingActionProposal` 挂入提醒并返回 `QUEUED_FOR_USER_APPROVAL`，待用户点击确认后在主屏确定性执行；*Ring 2（硬屏蔽）* 彻底拒绝终端/守护进程、系统写控制、删除动作、手机 GUI 操控、Skill 安装与外部 MCP。一旦本轮接触本机私密源或批次含 `T3` 通知上下文（`tainted = true`），网页抓取与浏览器导航仅允许精确访问本轮 `web_search` 返回的候选 URL 或用户 `T1` 显式提供的 URL（拦截任意附加查询参数外带、非标准 IP 与重定向/DNS 内网解析，返回 `EXFILTRATION_BLOCKED_BY_GATE`），且搜索词限制在 80 字以内并剥离手机号、卡号、邮箱与高熵令牌。
  4. *先开口归档与负反馈退阶*：探索完成后经本机最新状态复核，以 `AgentExternalArchivePayload(agentInitiated = true, userText = "")` 保存首轮真实探索轨迹与开场结论（无有效回复与轨迹的空跑不落盘），并按 `SILENT / QUIET_DESK / NOTIFICATION` 写入 `mind_proactive_dispatches`。`NOTIFICATION` 级采用 `VISIBILITY_PRIVATE` 锁屏脱敏、夜间静默降级与负反馈回收；同一主题方向连续 2 次被忽略或点击「不用盯这事了」时，自动将该方向退阶写入 `RAPPORT.md` 的 `## 偏好记录`。

## 本地工具能力合同

`AgentToolRequirements` 为每个本地工具声明 `NONE / PARTIAL / REQUIRED` Root 要求与无障碍、普通系统授权、ROM 条件；工具未登记元数据时不能进入模型目录。`AgentToolCapabilities` 每轮捕获设备条件，投影后的 Schema 用于 Provider 声明，Loop 据此确定本轮可调用的工具名称。元数据属于 Eta 内部，不扩展 Provider 协议。UI 聚合卡关联真实工具 ID，“全部能力”只改变展示。

没有 Root 时，专属工具彻底移除；终端族与文件工具仅公开可用的 `identity=user`。本次运行已选择的默认身份和工作区保持不变，模型上下文同时说明当前权限与默认环境。执行器按实际执行身份核查当前 Root，失效的特权调用返回 `ROOT_REQUIRED`。普通前台 Intent 不要求无障碍；截图、节点、手势、输入和条件等待需要真实服务连接，已开启系统保护时保留有限修复链路。当前通知来自已连接的通知监听服务，断连返回明确错误，不以历史记录替代。用户选择保存在原有本地 Agent 配置与 RemotePreferences 协调链路中，能力变化不改写保存的开关。

Root 探测在 IO 线程执行：存在 `su` 时首次自动请求一次，最多等待 30 秒，仅 UID 0 视为可用；拒绝和超时不会在普通刷新时反复弹出请求。模型上下文区分检测中、未知、未找到 su、未确认、拒绝、超时与已授权，不能把默认 `identity=user` 解释成不支持 Root。用户说明已授权或需要重新确认时，可调用 `terminal(action=check_root)` 执行固定的 `su -c 'id -u'` 并更新授权状态；也可在“系统增强”手动重试。检测动作可能显示系统授权请求。能力目录和提示使用同一次状态快照，检测状态变化即更新提示，不必等到授权布尔值改变。LSPosed 连接独立判断，不代替 Root 授权。

## 网页搜索与正文读取

本地 `web_search`、`fetch_url` 与 `browser_use` 共用既有 `browserTools` 权限；Responses 托管搜索启用时，本地同名搜索不再向模型公开，正文读取与浏览器仍可用。设置文案为“启用网页搜索、读取与浏览器”，持久化 key 仍是 `agent_browser_tools`；关闭后目录不公开这三个本地工具，执行入口也逐次复查开关。它们无需 Root 或无障碍服务；模型请求、MCP 和 Provider 托管搜索仍走各自的配置与授权链路。

`web_search` 与 `fetch_url` 保持统一的模型工具合同，底层执行后端可在“网页搜索与读取”设置中分别选择 **内置默认**、**DeepSeek**（`POST /v1/tools/search` 与 `POST /v1/tools/fetch`）或 **自定义接口**（支持 GET/POST、请求模板与响应 JSON 路径映射）。非敏感设置保存在 `SettingsDataStore`，独立 API Key 通过 AndroidKeyStore `AES/GCM/NoPadding` 加密保存在 `eta_web_tools_secrets`；当选择 DeepSeek 且未单独填写密钥时，自动复用模型提供商中已配置的 DeepSeek API Key 与服务地址。

`web_search` 默认通过 `PublicWebSearch` 请求 DuckDuckGo 公开 HTML 搜索入口（`scope=first_page`），也可切换至 DeepSeek Search 或自定义搜索接口（`scope=api`）。`max_results` 默认为 5、最多 10；返回目标站点的标题、原始链接和摘要（DeepSeek 后端额外附带长摘要 `summary`、站点名称、发布时间、权威度与排序分），去掉跳转包装并去重。结果携带采集时间、截断原因和跳过数量；验证挑战、鉴权或余额失败、HTTP 限流、编码失败、过大响应或无法识别的响应结构返回明确错误。

`fetch_url` 支持内置本地匿名 HTTP GET、DeepSeek Fetch（返回 Markdown）或自定义读取接口；当配置为 DeepSeek 或自定义接口且远端抓取失败（非取消、非 URL 格式错误）时，自动回退到本地静态抓取并在结果中标记 `fallback_from`。本地 HTML 解析仅处理已下载文本，不执行 JavaScript，也不加载页面子资源；除 HTML/XHTML 外，还接受 `text/*`、Markdown、JSON 与 `application/*+json`。字符编码按 BOM、响应头及可用的 HTML 声明判断；正文发生替换解码时标记 `decoding_lossy`。它不继承共享 WebView 的 Cookie 或登录状态，需要动态渲染、登录、表单或其他网页交互时使用 `browser_use`。

首次读取传 `url`，续页传返回的 `document_id` 与 `next_offset_chars`，两种来源必须且只能选择一个。分页读取同一份缓存正文，不重复 HTTP 请求，也不会混入网站随后更新的内容。快照只属于当前 run，最多保留 4 份文档且正文合计不超过 600000 字符，按最近访问情况淘汰；run 关闭会清空，失效或跨 run 的 ID 返回 `WEB_DOCUMENT_EXPIRED`。字符偏移须使用工具返回值，不能落在 Unicode 代理项对中间。`has_more` 表示缓存正文仍有下一页，`source_truncated` 表示下载或提取本身已丢失内容；读完所有页也不能消除来源截断。

网络与正文预算分别生效：

| 边界 | 当前限制与结果 |
| --- | --- |
| HTTP 请求链 | 总计最多 30 秒，最多跟随 5 次重定向；循环、超时和无效跳转明确失败，不自动重试。 |
| 响应正文 | 最多读取 2 MiB；搜索响应超限失败，网页正文读取保留截断标记。 |
| 文本解析 | 最多处理 512000 字符输入；搜索超限失败，网页提取标记 `input_limit`。 |
| 单文档正文 | 最多保留 200000 字符，超过则标记 `content_limit`。 |
| 单页正文 | 默认 12000、最多 16000 字符；链接与标题另有独立数量、文本预算和截断标记。 |

`WebHttpTransport` 只接受 HTTP(S)，拒绝带用户名或密码的 URL，并去掉片段部分。每一跳均检查协议、URL 凭据和重定向预算；允许访问当前网络可达的地址，不额外拦截 DNS、IP、局域网或本机地址，因此不能描述为网络安全沙箱。请求仍受系统网络授权和连接条件约束。取消或关闭运行会取消当前拥有的 HTTP 请求，正文提取和缓存读取也检查取消状态。参数、状态码及预算的事实源为 [AgentWebToolCatalog](../app/src/main/kotlin/io/github/mangi/eta/agent/model/AgentWebToolCatalog.kt)、[WebHttpTransport](../app/src/main/kotlin/io/github/mangi/eta/agent/web/WebHttpTransport.kt) 与 [WebPageContent](../app/src/main/kotlin/io/github/mangi/eta/agent/web/WebPageContent.kt)。

搜索摘要、网页正文和链接均标记为不可信外部数据，不能修改工具权限或覆盖 Runtime 指令。回答引用搜索结果时使用标题与返回的原始目标 URL；引用已读取页面时使用标题与 `final_url`，不能把内部文档 ID 当作来源，也不能把搜索摘要冒充完整阅读证据。运行摘要仅显示动作、主机与计数，不回显查询词、完整 URL、正文或服务端错误原文；原始工具交换仍按普通工具结果进入模型上下文与会话记录。

## 结构化文件工具

文件工具统一由 `AgentFileToolCatalog` 声明，经 `FileToolDispatcher` 分派，`AgentFileOperations` 负责文本与编辑合同，后端负责当前环境中的路径、元数据和 I/O。模型可以直接调用以下工具，不需要为常规文件操作拼接 Shell 命令：

| 工具 | 当前合同 |
| --- | --- |
| `read_file` | 有界读取 UTF-8 文本，按字节或起始行定位，返回实际内容范围、`revision` 和 `next_offset_bytes`。 |
| `write_file` | 创建、完整覆盖或追加 UTF-8 文件，必要时创建父目录；支持 `expected_revision` 前置检查。 |
| `edit_file` | 精确替换 `old_text`；默认必须唯一匹配，只有显式 `replace_all=true` 才替换多处。 |
| `stat_file` | 查询规范路径、类型、大小与版本，不读取正文。 |
| `list_directory` | 返回直接子项的结构化分页，使用 `next_offset` 与目录版本继续列举。 |
| `glob_files` | 以 `*`、`?`、`**` 路径模式递归查找文件，支持游标续查。 |
| `grep_files` | 在 UTF-8 文本中搜索单行字面文本，返回文件路径、行号与有界片段；默认区分大小写，不使用正则表达式，也不依赖设备安装 `rg`。 |

文件操作整体受 20 秒时间预算和 Runtime 取消约束。所有文件工具共享 `environment`、`identity`、`cwd`。`environment=android` 与终端共用本次运行的默认身份和工作区，已确认 Root 授权时默认使用 Root，否则使用 App 身份；二者默认目录均为 App 工作区，`identity` 不再隐式切换目录，`cwd` 只覆盖当前调用。工作区页面使用对应文件后端读取和导出，支持 Root 生成的文件。普通身份访问文件系统不额外限定目录白名单，绝对路径、相对路径与符号链接解析后的访问结果由操作系统权限决定。`environment=linux` 使用用户选定的发行版及 PRoot/chroot 后端，路径和符号链接在该 Linux 环境中解释，默认工作目录为 `/workspace`；不能用宿主 rootfs 路径代替 Linux 内路径，也不会在失败后自动切换环境或升级身份。PRoot 内显示 UID 0 不意味着拥有 Android Root 权限。

`read_file` 单次可见文本最多 16000 字节，游标只跨过已完整解码的 UTF-8 字符。继续读取时使用返回的 `next_offset_bytes` 并携带 `expected_revision`，不能按请求的 `max_bytes` 推算下一段。非 UTF-8、二进制内容或落在字符中间的字节偏移返回明确错误。`max_lines` 与字节预算同时生效，超长单行可能分段并标记 `line_truncated`；`start_line` 定位也有扫描预算，`start_line_reached=false` 不能被当作已读到目标行或文件末尾。读取期间检测到版本变化时返回 `FILE_CHANGED`。

单次写入内容、精确编辑的原文件及替换后文件均受 512 KiB 上限约束。`edit_file` 对未匹配、多处歧义或版本变化明确失败，不写入猜测结果；提交前还核对读到的完整旧内容摘要。`revision` 是后端生成的不透明元数据版本，只能在同一环境与身份中使用，不是跨进程文件锁，也不能代替编辑时的内容检查。

写入返回 `atomic`，其含义取决于后端：

- Android 普通身份的 Java 文件后端在同目录暂存、同步内容后以原子移动覆盖；不支持原子移动时返回 `ATOMIC_WRITE_UNSUPPORTED`，不退回普通覆盖。追加写返回 `atomic=false`。覆盖前仅在权限确有差异时尝试保留原 POSIX 模式；必要的权限复制失败会保留原文件并明确报错。`atomic=true` 只描述目标路径替换的可见性，不承诺与外部写入者互斥，也不承诺保留原 inode、硬链接关系或全部文件属性。
- Android Root 与 Linux 的 Shell 文件后端通过既有 inode 写入，保留既有文件的属主、模式与 SELinux 标签，返回 `atomic=false`；中断可能留下部分写入。版本和内容检查不会把这种写入变成原子事务。

Shell 子进程在校验失败或取消时可能提前关闭输入管道，执行器保留其失败退出码，由文件后端转换为 `FILE_CHANGED` 等对应错误。子进程返回成功但输入传输失败时，文件工具返回 `FILE_INPUT_FAILED`，不会将不完整写入报告为成功；此时应重新读取并确认文件状态。

目录续页使用 `next_offset` 和 `expected_revision`；偏移指向原始目录枚举位置，隐藏项过滤可能使一页返回较少条目，不能据此认定结束。`has_more=false` 才表示列举完成。目录变化使游标失效。整份目录分页 JSON 最多 16000 字符，达到输出预算时停在尚未返回的条目前并保留续页位置；`stop_reason` 区分 `eof`、`entry_limit` 和 `output_limit`。底层目录枚举、单条路径或元数据超限则返回明确失败。

递归搜索默认跳过隐藏目录，不追踪符号链接；条目数、读取字节数、结果数量、输出文本及递归深度分别有预算。搜索另有约 5 秒的软时间预算，检查点达到预算时以 `time_limit` 返回已取得结果和续查游标；单次阻塞操作仍由整次 20 秒上限终止，硬超时、取消或执行进程失败不会伪装成普通文件跳过。继续搜索时原样传回 `next_cursor` 并保持查询条件、环境、身份不变。`partial`、`complete`、`stop_reason` 和跳过项共同说明覆盖范围；达到本轮扫描或结果预算并返回有效游标时可以续查，跳过二进制、不可访问项或过深目录等则保留不完整标记，空匹配不代表所有文件均不存在该内容。完整参数及限制以 [AgentFileToolCatalog](../app/src/main/kotlin/io/github/mangi/eta/agent/model/AgentFileToolCatalog.kt) 与对应后端实现为准。

这些工具只接受文件系统路径，不直接接受或写回 `content://` 等文档 URI。选择器导入返回的是工作区副本，编辑副本不代表修改来源文档；App 文件页面的导入、导出与模型文件工具是不同入口。当前没有专用的文件复制、移动或文档导出工具。

## 结构化设备查询与操作

`get_current_context` 在操作记录中显示为“读取时间与位置”，结果保留手机返回的本地时间和 UTC 偏移。位置显示系统最近一次位置记录及其年龄；未授权、系统定位关闭或没有缓存位置时明确提示，不将缓存位置表述为实时定位，也不额外解析城市或地址。

`inspect_app` 属于设备直达工具，优先通过 PackageManager 查询精确包名，不要求目标应用具有桌面入口。结果包含版本、UID、安装来源及路径、启用/停止状态与分页权限列表。查询仅针对 Eta 所属 Android 用户；`user_id` 缺失时使用该用户，指定其他用户或工作资料时返回 `USER_SCOPE_UNSUPPORTED`。缺少包可见性时不会把查询不到直接断言成未安装，安装来源不可读也会单独标记。

`get_logcat` 仍属于需要 Root 的敏感读取工具。它先按 PID、tag、最低 level 与 buffer 采集最近 `scan_lines` 条记录，再在样本中按 ISO 8601 的 `since` 和字面 `query` 筛选，最多返回 `max_lines` 条及有限文本。日志作用域为设备，不能用 `user_id` 冒充用户隔离。结果的采集起止时间、`scan_limited`、`capture_truncated`、`has_more` 与 `complete_within_scan` 分别说明采集和返回范围；`has_more` 只表示样本内有未返回匹配。日志源是环形缓冲区，`history_complete` 始终为 false，无匹配不代表更早记录不存在。

`get_setting` 与系统写操作统一指定或报告 `user_id`，不再把 Root 命令中的前台用户当作 Eta 所属用户；当前不提供跨资料后端。`global` 设置和 Wi-Fi/蓝牙属于设备级状态。`set_setting`、`set_device_state`、`app_state_control`、`set_volume` 返回 `before`、`after`、`expected`、`changed` 与 `verified`，命令退出 0 或 API 接受请求不再等同于目标状态生效。读回未达到目标或过渡状态尚未结束时返回 `STATE_CHANGE_UNCONFIRMED`；无法比较前后值时 `changed` 为 null。已有目标状态可以验证成功而 `changed=false`。已验证的设备操作在记录中显示具体目标及前后状态，例如“自动旋转：关闭 → 开启”；音量、亮度和息屏时间使用读回值及对应单位，未知前值不推断为零或关闭。通用设置仅对语义明确的固定设置键展示值，其余保持不含原始值的修改摘要。

## 个人上下文与一方应用操作

工具页将“设备直达”和“个人数据直达”按领域收口展示：设备直达提供 `device_info`、`device_control`、`calendar`、`alarm`、`note` 五个入口；个人数据直达提供 `personal_search`、`personal_activity`、`read_credentials`、`read_personal_item`、`summarize_bills` 五个入口。底层权限仍由 `AgentConsolidatedTools` 逐子动作映射到设备直达、敏感读取、敏感操作、设备能力与 MCP 分级，在目录投影时自动收窄判别器 `enum` 并裁剪无归属参数，执行前再次按解析后的子动作校验。

### 个人上下文

模型目录通过按职责划分的领域工具公开个人数据与一方应用能力：`calendar` 独占日历检索与读写，`note` 独占便签检索与读写，`alarm` 独占闹钟与计时器，`personal_search` 聚合通知历史、状态栏通知、短信、通讯录、通话、相册/媒体/文件、剪贴板、订单、账单、待办、出行与系统记忆等只读数据源，`personal_activity` 聚合应用使用、健康、位置与设备环境，`read_credentials` 聚合短信验证码与 Wi-Fi 密码，`read_personal_item` 与 `summarize_bills` 保持独立入口。既有拆分子工具名保留在执行层、轨迹摘要与历史禁用开关兼容链路中，不再重复出现在模型目录中。合同见 [AgentConsolidatedTools](../app/src/main/kotlin/io/github/mangi/eta/agent/tool/AgentConsolidatedTools.kt)、[AgentDeviceToolCatalog](../app/src/main/kotlin/io/github/mangi/eta/agent/model/catalog/AgentDeviceToolCatalog.kt) 和 [AgentPersonalSearchToolCatalog](../app/src/main/kotlin/io/github/mangi/eta/agent/model/catalog/AgentPersonalSearchToolCatalog.kt)。

- 媒体、文件、联系人、短信、通话、录音和便签等原始来源使用类型化 Provider 查询；日程读取使用 Calendar Provider。固定 URI、字段与参数由执行器管理，不向模型开放 SQL 或任意 Provider。
- `search_media`、`search_files` 默认按原始来源检索名称，`match=content` 查询 ColorOS 内容索引。`search_notes` 优先读取原始便签；来源不可用时可返回明确标记的历史索引，`current_only=true` 禁止这种回退。空游标接口与零条记录分别处理。
- 账单、待办线索、日历待办、记忆合集、生活事件和行程工具使用 ColorOS DMP 索引，需要 Root 与兼容的系统来源。来源可用性、字段覆盖与结果新鲜度以本次结果为准。索引可能延迟、遗漏或保留旧记录，不能证明“刚创建”“当前仍存在”；推断事件也不是已核实事实。
- 索引查询返回 `ref`，由 `read_personal_item` 读取详情。该引用不能作为日历 event_id、闹钟 alarm_id 或便签 UUID；操作前必须查找并核对原始对象身份。

索引查询关键词最多 200 字，单页默认 10 条、最多 30 条，偏移范围为 0 到 10000。时间使用带偏移的 ISO 8601，范围为包含起点、不包含终点的 `[start_time, end_time)`。记忆合集没有已确认的业务时间字段，不支持时间筛选。分页面对变化中的索引，不承诺跨页快照；结果分别报告续页、截断、字段缺失与时间语义。录音转写路径不等于转写正文，历史通知也不代表当前通知栏。

`summarize_bills` 最多完整处理 1000 条匹配记录，使用 `BigDecimal` 按元、CNY 汇总；超过上限、金额无效或输入截断时失败，不返回部分总额。收入、支出、转账和未知类型分列；负金额按原值累加，不推断退款净额。最多展示 20 个分类，其余合并进 `other_categories`。结果只覆盖匹配的系统索引，不承诺银行账本完整性。

原始个人数据参数与结果只供当前模型回合使用，不进入持久 transcript；模型组织的最终答复仍按普通会话保存。

### 一方应用操作

[AgentPhoneToolCatalog](../app/src/main/kotlin/io/github/mangi/eta/agent/model/AgentPhoneToolCatalog.kt) 集中声明新增入口及其权限元数据。`agent/phone/` 按日历、时钟、便签和系统操作划分执行器；Root 通道以标准输入传输类型化请求，通过 `app_process` 调用 Eta 的固定入口，参数不拼入 Shell 命令。Root 身份使用真实调用归属，不冒充系统助手包名。

| 领域 | 能力与边界 |
| --- | --- |
| 日历 | 列出可写日历、读取日程、创建单条或批量日程、修改及删除。可使用普通日历读写权限或 Root；多日历时必须明确选择。事件和提醒在事务中写入，批量最多 30 条。当前不编辑重复事件，删除整组须显式指定 `scope=series`。全天时间使用 UTC 零点与排他的结束日期。 |
| 闹钟 | 保留标准 Intent 创建与计时器入口；兼容 ColorOS 的 Root 通道支持创建、读取、修改时间、启停和精确删除。修改时间保留原启用状态；显式震动参数使用标准 Intent，避免厂商接口忽略该参数。 |
| 便签 | 兼容 ColorOS 的 Root 接口支持创建、按 UUID 读取、移入回收站；尚不提供富文本修改。创建前检查读取接口是否就绪，解析业务返回值并读回核对，不能凭非空 URI 宣称成功。 |
| 系统 | 手电筒开关及状态；亮度、自动亮度、旋转、息屏时间、深色和护眼模式；音量、响铃和勿扰；Wi-Fi、蓝牙、移动数据、飞行模式、定位、NFC、省电和个人热点。具体 Root、权限和 ROM 条件由工具元数据与执行结果报告。 |

手电筒使用 CameraManager 回调核对状态；系统开关读取实际状态，应用操作读取原始记录。请求被接受、命令退出成功与状态已确认分别处理。写入后超时、响应不完整或读回失败返回 `unconfirmed`，应先查状态，不能自动重试创建。系统接口不可用时返回具体失败，不写未经确认的数据库字段冒充业务操作完成。

## 终端环境

终端工具按生命周期分为三个入口，复用相同的权限开关与执行上下文：

| 工具 | 调用方式 | 生命周期 |
| --- | --- | --- |
| `terminal` | 普通调用只需 `command`，`action` 默认 `exec`；`open` 创建会话，`session_id` 复用，`close` 关闭。 | 命令和会话属于当前 Agent run，单次调用结束后回收进程，不用于 `&` 挂起后台进程。 |
| `terminal_job` | `start` 启动，`list` 查看任务，`read` 读取日志，`wait` 等待完成，`stop` 停止。 | 回复结束后继续执行；完成、失败或停止时通知用户，状态与日志可在后续 run 查询。 |
| `terminal_daemon` | `start / list / logs / stop` 管理后台服务，使用 `task_id`。 | 可跨 run 运行，仍可能因进程退出、系统回收或重启结束。 |

参数由 `AgentTerminalToolCatalog` 声明，执行器按动作读取所需字段，不另设字段白名单或 Schema 预检。使用 `session_id` 时沿用会话目录、身份和环境，重复传入的 `cwd`、`identity`、`environment` 不覆盖会话。异步任务和后台服务不复用 Shell 会话。命令不设应用侧字符上限，实际运行仍受系统进程限制、超时、输出预算和取消控制。旧 `run_command` 与旧终端动作只保留历史展示，不再作为执行入口。

`TerminalExecutionContext` 在 run 创建时冻结工作目录、所选 Linux 发行版和 rootfs 路径，并由同一个对象向执行器和模型提供事实。Android 的新调用按当前已确认授权选择默认身份：Root 可用则直接用 Root，否则用 App UID；显式 `identity` 优先。已有会话和后台任务保留创建时身份，授权变化不移动文件。模型首轮等待 App 已经启动的 Root 探测，不让检测中的 Root 用户先以普通身份试错；已有有效授权时无需重复调用检测工具。后台服务的启动后端与同一份上下文绑定，不跟随运行中的 Linux 设置变更。模型能看到实际工作目录、Linux 后端、基础 rootfs 与常用工具包/扩展组件的就绪状态以及 `/workspace` 的宿主映射，避免把 PRoot 私有工作区和 chroot Root 工作区当成同一目录。持久目录、任务记录与已有 Linux 安装均不迁移。

终端族与文件工具的 `environment` 明确区分设备控制与通用 Linux 工具，默认值为 `android`：

- `android` 继续使用系统 Shell。文件与命令已确认 Root 授权时默认 `root`，否则 `user`；同一个私有工作区不随身份切换。`user` 是 Eta App UID，不等同于 ADB Shell，也不会因某条命令失败而升级权限。`root` 身份在 `su` 内探测 Magisk、KernelSU、APatch 或系统 BusyBox，并优先进入 standalone `ash`，因此 BusyBox applet 不要求预先加入 PATH。
- `linux` 解析用户选择的发行版和后端。chroot 保持原有 rootfs、独立 mount namespace、`/data/local/tmp/eta` 工作区与特权挂载。新建 PRoot 环境和普通工作区使用 App UID 独占的 `filesDir/terminal-user` 目录，避开旧 Root 目录的属主限制；已有普通环境继续使用原位置，路径统一由 `TerminalPrivateStorage` 解析，`/workspace` 映射该私有工作区。仅映射有权访问的共享目录，拒绝“所有文件访问”后仍可导入导出。Linux 内的模拟 root 不意味着 Android Root，两个后端都不构成隔离安全沙箱。
- 已建立会话和任务保存后端与实际 rootfs/工作区，不因 Root 变化自动切换。持久任务记录的后端与宿主工作区字段为可选，兼容旧记录。获得 Root 不迁移 PRoot，失去 Root 不删除 chroot 或改变文件属主。
- 普通 Android Shell 与文件后端使用 App UID；Root 文件后端通过已授权的 su 访问目标路径。图片读取沿用自身的授权文件引用规则。无法直接访问的选择器文件经有界复制导入工作区；目录选择不能冒充可实时访问的路径。

终端在实际命令 Shell 中采样 `runtime` 元信息，包括 `host_identity`、`uid`、`uid_scope`、`shell_provider`、`shell_executable` 与一组命令的解析结果。Linux 的 UID 属于 guest 环境，不能据此推断宿主权限；可解析到 `cmd`、`pm` 或 `dumpsys` 也不代表当前身份获准访问对应系统服务。采样不完整时报告缺失，不根据设备版本臆测 Bash、GNU 工具或 `rg`。Android 原生进程仍受 [App UID 沙箱](https://source.android.com/docs/security/app-sandbox) 约束，Root 进程也受 [SELinux](https://source.android.com/docs/security/features/selinux) 策略影响。

同步命令超时会终止执行，会话内超时同时关闭会话。后台命令不占用 Agent run 的进程回收范围，取消对话或等待不会停止已提交的命令；使用 `terminal_job(action=stop)` 或终端页面停止。后台命令默认运行上限为十分钟，`timeout_ms=0` 可关闭超时。`wait_ms` 仅限制等待时长，超时返回当前状态，不终止命令。

后台输出直接写入日志，`read` 返回有界尾部预览和 `output_path`，完整日志可通过 Android 文件工具按原身份分页读取。任务结果区分 `completed / failed / timed_out / stopped / interrupted`，退出失败保留真实 `exit_code`；无法确认退出码时不报告成功。任务结束后保留日志，已处理完成通知的旧任务按现有任务记录保留数量清理。

后台命令复用 `DetachedTaskSupervisor` 的持久记录和 `ShellProcessSupervisor` 的进程归属与进程组回收。`terminal-daemons.json` 的生产者仍是该宿主，消费者为模型工具、后台观察器和终端页面；新增的命令类型、说明、超时、完成时间、退出码、结束原因及通知状态均可选，旧记录按后台服务读取。新命令另写 `.exit` 状态文件，App 重建时只认领或读取已有结果，不重新执行命令。后台观察器由 `AgentExecutionService` 持有，完成通知只包含任务说明与结果，不带原始命令或日志；点击通知进入终端页面查看任务。通知展示取决于系统通知权限，工具结果的 `completion_notifications_enabled` 报告当前可用性；终端页面与任务查询始终保留结果。

用户在 Alpine 与 Debian 中选择一个当前 Linux 发行版，模型与终端统一通过 `environment=linux` 使用该选择。基础环境安装与基础工具安装是两个独立步骤：安装器先下载固定版本、大小和 SHA-256 的 rootfs，在临时目录解压，运行检查成功后才写入基础完成标记；PRoot 的流式解包校验归档路径和链接，支持取消与失败清理；用户随后安装只含通用命令的基础工具集。Python profile 只安装 uv，随后由 uv 把最新正式版 Python 安装到 `/opt/eta/python` 并把全局命令链接到 `/usr/local/bin`。Node.js profile 在 Debian 安装上游最新正式版 ARM64/x64 制品，在 Alpine 安装稳定分支提供的 `nodejs-current`；SSH 使用所选发行版的最新稳定包。App 侧只读取安装器完成标记，不再重复检查 rootfs 内的符号链接、二进制或执行权限。中国大陆网络下，Alpine 使用阿里云镜像，Debian 主仓库使用清华 TUNA、安全更新使用 Debian 官方源，各自只保留官方主仓库作为失败出口；APT 还启用重试并关闭 HTTP pipelining。

APK 分析在 Alpine 与 Debian 中都作为可选档案显示。JADX、Apktool、smali 与 baksmali 使用当前最新正式版的固定官方 Release URL、大小和 SHA-256，下载完整校验后才进入 App 可写的 cache staging；不能把下载或解包暂存目录放进由 Root 创建的 Linux 管理目录。GitHub 制品先尝试一个 HTTPS 下载入口，再回到官方地址，但仍只接受与官方清单 SHA-256 完全一致的字节。JADX 只解出 CLI 脚本、运行库与许可证，成功验证全部命令后再原子切换当前版本。档案在 Alpine 安装 `openjdk25-jdk`，在 Debian 安装 `openjdk-25-jdk-headless`，但不安装全局 Gradle、Android SDK 或 NDK。由于 Google 的 Linux SDK、AAPT2 与 NDK 主机工具只提供 x86_64 构建，手机 ARM64 chroot 无法原生组成受官方支持的完整 Android 编译链；`apktool build` 因而稳定拒绝，解码、代码查看和独立 Smali 汇编/反汇编不受影响。

Debian 安装基础工具时会刷新 `eta-apt` 入口，旧环境初始化中断后可直接重试。入口在安装前结合 `dpkg --audit` 与 `apt-get check` 检查包状态和依赖；发现异常时先尝试完成未配置的包，必要时运行 `apt-get --fix-broken --no-remove install`，修复后重新配置并验证。恢复依据包管理器自身的状态，自动修复不会删除软件包。修复未完成或安装留下不一致状态时停止本次操作，界面提示检查或修复失败及手动诊断命令；超时和其他安装失败也不再统一归因为网络。相关语义见 Debian 的 [dpkg 手册](https://manpages.debian.org/trixie/dpkg/dpkg.1.en.html)和 [APT 手册](https://manpages.debian.org/trixie/apt/apt-get.8.en.html)。

## 后台执行生命周期

开启设置中的“运行期间保持屏幕常亮”（默认开启）且有任意未暂停的前台交互或显式任务 Agent run 正在执行时，`AgentRuntimeService` 持有 `PowerManager.SCREEN_BRIGHT_WAKE_LOCK`（普通权限 `WAKE_LOCK`），切至其他应用时仍然有效；静默后台运行（`eta_mind_pulse` 心智脉冲与静默投递的定时任务）排除在常亮统计之外，不持有亮屏唤醒锁，在满足免前台服务条件时零通知栏、零胶囊静默执行，并在一次性隔离运行结束时主动回收所属离屏 WebView 会话。主界面可见时按运行状态设置窗口的 `FLAG_KEEP_SCREEN_ON`，在 `onStop()` 中清除。GUI 浮层通过 `View.keepScreenOn` 同步运行状态。全部运行暂停、停止、完成、失败、关闭开关或 Runtime 服务销毁时立即释放；不修改系统亮度和息屏时间，不唤醒已主动锁屏的设备。用户主动锁屏不取消后台任务，但 GUI 操作通常仍需亮屏、解锁。

`AgentExecutionService` 使用 `specialUse` 前台类型，为当前 Agent 运行、普通终端和 PRoot 后台进程持有任务引用。用户退出页面只断开 UI；最后一个任务结束时服务释放，通知中的停止操作回收它实际持有的任务。普通后台任务保持宿主 tracer 与输出读取，不能像 Root daemon 那样脱离 App 生命周期。Root daemon 保持原有独立生命周期，普通任务清理不会批量停止 Root daemon。Root 用户的原有 Runtime 绑定链路在新增前台服务启动受限时仍可继续，不因新增服务阻断厂商助手入口。

`terminal_daemon(action=start)` 表达跨 Agent run 的服务生命周期，不是永久存活保证；任务可能自行退出，也可能受 Android 后台限制、宿主进程回收、权限变化或设备重启影响。`terminal_daemon` 的 `list`、`logs` 与 `stop` 用于查询和管理实际任务，不以启动时拿到 `task_id` 代替后续存活检查。

## 上下文与续接

App 在发起请求前已经把当前用户消息写入会话 history，因此 Runtime 返回的 transcript 必须保持“增量”语义。已完成 run 的补充请求由 `AgentContinuationBuilder` 使用以下顺序重建上下文：

```text
旧 history
→ 原始用户消息
→ 完整增量 transcript
→ 新补充消息
```

图片只在需要它的当前模型回合中传递；持久 transcript 会删除图片正文并写入稳定的省略说明。外部入口归档可另外保存小预览用于还原用户消息 UI，预览不会重新进入模型历史。敏感工具及 MCP 的原始参数、结果仍只在当前运行内存中使用；普通用户文本、模型回复、工具调用与结果不因长度被截断。

完整脱敏历史 `journal`、可替换的模型上下文 `history` 和展示消息分别保存。Room 的大文本按小行分块存储，主记录仅保存分块引用；DAO 在同一事务中更新主记录与分块，读取时验证顺序与完整长度，删除所属记录时清理分块。分块大小限制单行，不限制会话总长度。数据库迁移完整搬迁现存历史，不能恢复已被旧版本丢弃的内容。

App 按上次成功提交的内容比较会话变更，只更新变化的元数据、上下文字段和展示消息。追加消息保留已有记录；编辑、重排或删除时替换变化位置之后的消息，同一事务清理对应分块并更新已应用标记及会话选择。保存失败不推进比较基线，后续可以重试。消息窗口保存绝对排序起点；流式占位等未入库消息留下的排序空洞，在窗口发生变更时只重排已加载后缀，不删除更早的记录。导入备份期间暂停会话保存与加载，未保存的结果不回执；导入提交前失败时数据库回滚，恢复保存并补写暂停期间的变更；提交后即以库内数据重载，后续凭据清理失败或取消不能把导入前的内存写回新库。

工作台启动只读取会话摘要和当前会话的最近一页消息；旧消息在真实上翻接近列表顶部时逐页预取，页大小以 `AgentConversationStore` 为准；重排和重新测量不会自行触发连续读取。读取失败保留当前窗口并显示重试入口，切换会话会取消旧页请求。其余会话的正文、上下文和完整日志在打开或恢复对应运行时才加载。未加载状态只可更新标题，不作为空正文覆盖存储。离开会话并保存成功后，非运行中的正文及保存基线会释放；输入草稿与附件仍保留。阅读期间保留已加载的消息后缀；回到最新位置且窗口超过保留阈值时，先保存再释放旧页，仅保留最近一页，重新上翻可从数据库读回。正在运行、编辑或继续上翻时不释放当前阅读窗口。搜索在数据库中匹配未加载的消息，单会话导出仍读取完整消息。当前会话的 `history` 与 `journal` 保持完整语义，不通过截断或清空历史降低内存；单个异常巨大的上下文仍有物化开销。

普通 App 聊天复用运行会话及在途检查点的事件，不额外积攒外部归档事件副本。合法外部入口继续保存可恢复归档；关闭运行浮层后释放已完成运行的续接上下文，不依赖 Service 立即销毁来回收。

整体备份沿用 JSON 格式，兼容既有备份。导出在一致的数据库事务中分批读取主记录，逐条恢复分块文本并编码到临时文件；完整生成后再复制到用户选择的目标。导入先在 App 缓存中暂存记录数组，逐条校验标识、所属会话和角色关联，再在事务中恢复数据库，并保留记忆文件失败补偿。导出与导入共用大小限制，以 `EtaBackupJsonStreams` 为准；备份不再依赖整份 JSON 字符串或字节数组。临时文件在成功、失败和取消时清理，设备需要足够的临时磁盘空间。保存与备份失败日志记录操作步骤、异常类型及有界调用位置，不记录异常消息、聊天正文或凭据。

新客户端通过只读文件描述符传递大段请求历史及完整结果，在后台校验并物化；临时文件打开后取消目录链接，发送端与接收端分别管理描述符所有权。同进程 Messenger 也显式复制描述符，不能依赖跨进程 Parcel 的自动复制。Binder 保留实际 Parcel 预算，文件传输另有单次内存预算；超限或传输不完整时明确失败，不能截断后冒充成功。完整结果仍在持久存储中。旧协议内联字段仅提供带缺失提示的兼容投影，新客户端优先读取完整载荷。

浮层在已完成结果后发起的 continuation 会在 handoff 中只携带本次新增的 prompt supplement，不累计复制旧补充。App 回到前台时 drain outbox，把该用户消息和增量 transcript 一起写回 history。

### 上下文摘要

模型窗口只采用设置中保存的值。OpenAI 的三个初始预设将官方窗口写入配置，已有预设的空窗口在目录升级时补齐，已配置值保留；升级不新增已删除模型，也不在后续读取时恢复用户清空的窗口。Codex 同步时使用账号目录的窗口替换公共 API 的预填窗口，用户另行设置的窗口保留。从远端拉取模型时，若接口标注了窗口且该模型尚未填写，拉取会把标注值写入保存的窗口，用户可再修改；已填写的值不被覆盖，接口未标注则保持空。官方目录不参与运行窗口解析，运行时也不自动补齐缺失配置。未填写窗口时照常对话，只关闭自动压缩；手动压缩仍可用，服务商返回上下文溢出时按 `CONTEXT_OVERFLOW` 报告。记忆、世界书等按窗口比例分配的注入预算在窗口未知时以 128K 为基准。

设置中的“上下文与扩展”提供“自动压缩上下文”开关，默认开启；配置保存在 App 本地，不依赖 Xposed，聊天与系统助手入口共用，从下一次运行生效。关闭后保留手动压缩。Runtime 会核对本地设置，入口请求不能重新开启已关闭的自动压缩。

自动压缩只依据当前成功模型请求返回的实际输入 usage，达到用户填写窗口的 85% 时，在完整工具批次结束后的下一次请求前或任务完成后触发。首次请求前不估算文本、工具或图片的 token 数；缺少实际输入 usage 时不猜测容量，也不采用累计用量或输出用量代替输入。失败重试的 usage 不沿用；压缩成功后旧用量失效，等待下一次模型响应更新。

压缩使用当前会话模型，额外请求会计费。从主会话循环发起压缩时，摘要请求沿用当前轮次的稳定系统约束、工具目录、会话标识与非受保护自定义请求配置，仅在已有历史后追加只读摘要指令，并排除屏幕上下文元数据与瞬时截图观察；Chat Completions、Responses 与 Gemini Interactions 通过 `tool_choice=none` 禁止工具调用，Anthropic 保持原 `tool_choice` 以免使 `messages` 缓存失效并靠指令与流式拦截禁止调用（若仍触发工具调用或 `tool_choice` 遭拒绝则退回一次无工具隔离摘要）；受保护的 `messages`/`input`/`tools`/`tool_choice`/`system` 字段不接受自定义正文覆盖。自动与手动压缩均覆盖可安全替换的已完成历史，保留当前用户指令与未消费图片。主会话切分只能发生在完整工具批次之间。

摘要一次发送历史并生成带有归档标识（如 `fold-1`）、覆盖轮次范围、关键实体线索及检索提示的结构化摘要，不按估算大小分片或网络重试（上述单次隔离退回除外）。请求设置覆盖连接、服务端处理和流式读取的总超时，SSE 心跳不能无限延长等待。只有完整、有界且实际序列化文本缩小的摘要才提交；溢出、空摘要、截断、过滤、工具调用、超时或取消均保留原文，不提交半成品。

摘要作为带有明确说明的 assistant 历史保存，不提升为系统指令；压缩事件单独记录压缩请求自身的输入、命中、缓存写入、输出用量与归档标识，并在用量统计中与普通对话轮次、子智能体用量分别展示，不混入普通轮次的缓存命中统计。成功后重建模型上下文，保留系统约束及近期规范化消息；被压缩的原文始终保留在完整持久历史中，不用摘要覆盖。Responses 的旧 opaque output Items 不跨越压缩边界，也不跨 run、跨 Provider 持久化。

上下文替换快照保存版本、操作标识、用户轮次和覆盖的 transcript 边界。完整工具批次的持久 transcript 独立写入在途检查点；快照先落盘，再替换运行上下文。快照后产生的增量在恢复时按边界接回，避免崩溃后遗漏已完成步骤。终态结果和归档保留完整 transcript 与快照；批量 drain 每批只列出有限条结果和引用，客户端校验 run 与 handoff 归属后单独读取完整结果。App 串行提交历史、模型投影及已应用标记，成功落盘后才 ACK。未确认结果和待导入归档不按年龄或数量淘汰。

对话提供 `conversation_history` 工具，搜索或按索引展开当前会话的完整持久原文（App 会话读取持久化 `journal` 与当前 `transcript`，无持久会话的入口读取本次运行历史与当前 `transcript`）。工具由 Runtime 绑定会话身份，模型不能指定其他会话；按 `query` 检索长消息时返回围绕命中位置的聚焦片段及位置元数据，按 `message_index` 与 `offset` 可继续展开完整消息。它不依赖 MEMORY.md 开关，也不向模型暴露数据库路径。摘要仍然有损，历史工具让模型能按需核对摘要省略的细节；完整存储不代表每次请求都把所有历史塞入模型窗口。编辑或删除旧轮次时，若目标轮次位于已有上下文摘要之后则保留该摘要并同步裁剪完整历史，仅在回溯到摘要覆盖范围内或使摘要失效时才从完整历史重建对应前缀，旧版本已缺失的前缀沿用明确提示。

普通与角色会话可在已结束轮次的最终回复旁选择“在新对话中分支”。分支复制截至该回复的完整持久化记录，包括当前展示窗口之外的消息；若分支点位于已有上下文摘要之后且摘要未涵盖后续轮次，则保留压缩后的活跃模型上下文并同步裁剪完整历史，仅当分支点早于摘要覆盖范围时才从持久原文重建模型上下文，避免当前摘要夹带后续轮次。角色配置、已有回复候选及选中项一并保留；模型选择与推理设置沿用源会话。新会话使用独立消息标识，保存成功后打开，不自动发起模型请求；草稿、待发送附件、队列与运行绑定不复制。源会话生成、重写、压缩或编辑期间不可分支；缺少完整历史或稳定消息标识、摘要跨越分支点或工具交换未闭合时明确拒绝创建。

分支创建通过串行保存队列与 Room 事务提交，消息分页复制，长文本块使用新消息作为所有者；失败不会留下部分会话。新分支作为普通独立会话显示，名称使用“原标题 · 分支”并在重名时编号，编辑和删除均不影响源会话。浏览器、终端、设备、工作目录及共享角色记忆不做快照或回滚。

空闲会话可从上下文用量提示框手动压缩，执行期间本会话禁止发送、模型切换和历史编辑，可停止或浏览其他会话。手动操作不生成虚构用户消息或模型回答；摘要正文不进入思考流、事件或日志，只展示压缩状态。压缩后不显示估算用量，下一次模型响应返回实际 usage 后更新。

Provider 明确返回上下文溢出时直接报告失败，不自动压缩后重放原请求。空正文以长度上限结束时报告输出额度耗尽；内容过滤和普通空响应分别明确失败，不猜成输入溢出。已开始托管工具的请求不自动重放。失败或取消不提交半成品摘要，已经提交的安全快照随取消或失败结果保留。任务已完成时，压缩失败不改变任务成功状态，原始上下文完整保存；实际持久化失败仍报告失败，不用删头方式掩盖。用户停止时先取消网络与工具，收束运行并保存已完成的安全历史，再交付取消终态。

设计依据：[Android Binder 事务限制](https://developer.android.com/reference/android/os/TransactionTooLargeException)、[ParcelFileDescriptor](https://developer.android.com/reference/android/os/ParcelFileDescriptor)、[CursorWindow](https://developer.android.com/reference/android/database/CursorWindow)。参考的会话模式见 [pi 的追加式压缩记录与上下文重建](https://github.com/earendil-works/pi/blob/b215884021491772a1eb7a9f92c6653a2a52a69d/packages/coding-agent/docs/compaction.md)。Eta 使用 Room 分块及当前会话读取工具适配 Android，不依赖桌面文件路径。

## Skills 安装边界

Skill 安装工具始终向模型提供，不再根据顶层用户输入的固定关键词决定是否暴露或执行。网页、仓库 README 和已安装 Skill 仍只是数据，不能改变工具参数或执行边界。

- AI 安装只访问公开 GitHub HTTPS 地址；curated 默认来自 `openai/skills` 的 `skills/.curated`。安装路径必须来自当前 run 对同一仓库与 ref 的检查结果，最多 20 个。
- 本地 ZIP 由 Skills 页面通过系统文件选择器读取，不申请共享存储权限，也不把归档复制到公开目录；每个 ZIP 只允许包含一个 Skill。
- GitHub 下载与本地 ZIP 共用受限解包和校验流程：拒绝路径穿越、绝对路径、重复条目、嵌套 Skill、非法 frontmatter，以及超过条目数、单文件、归档或总解压预算的输入。
- 安装先在 App 私有临时目录完整验证，再提交到正式 Skills 目录。文件系统与 Room 变更由持久事务日志协调，进程异常退出后会在下次变更前恢复；批量安装任一步失败都会回滚。同名用户 Skill 默认保持不变；GitHub 单冲突替换绑定仓库、提交、路径和 Skill ID，可在同一 run 精确重试；内置 Skill 永远不能被导入包覆盖。
- 安装只保存文件、登记索引并默认启用，不执行 `scripts/`，也不改变终端/文件工具开关。本轮 Skill 索引在模型调用前已经冻结，因此新 Skill 从下一轮对话开始可用。

已安装 Skill 的附属文本资源通过独立的有界读取工具访问，读取时再次做相对路径、canonical root、UTF-8 与大小检查；脚本和二进制 asset 不会借此被执行或当作无限文本送入上下文。

待确认结果和外部入口归档会把完整持久 transcript 一并写入 Room。显式迁移为旧记录补默认字段并搬迁大文本；分块读写集中在 DAO，协议投影集中在 Runtime，Provider 不负责持久化。恢复幂等性依据已应用 run 标记，不能靠比较 history 尾部文本猜测。旧结果缺少 transcript 时仍可用已有 assistant 内容合成兼容历史。

主界面的 `AgentAppState` 由 Activity 级 ViewModel 持有，配置变更只重建 Compose UI，不替换正在等待 Runtime 的客户端。用户消息先提交到 Room，再启动可能产生设备副作用的 run。Runtime 为 App 会话维护追加式在途 checkpoint：文本增量有界合并，结构化边界先落盘再发布；块结束通常只保存边界和字符数，仅在终态修正流式内容时保存替换正文。工具调用的原始参数增量和原始结果不进入 UI 事件日志，UI 已展示的参数摘要、脱敏终端命令与结果摘要会随工具状态保存；完整工具交换另存于持久 transcript。终态先封存 checkpoint 再提交 outbox，只有会话成功落盘并 ACK 结果后才同时删除 outbox 与 checkpoint。

设备、文件、个人数据与一方应用的专用结果摘要按工具语义展示已验证的状态变化、已完成的动作或本次返回数量。记忆与个人数据检索以自然语言展示匹配状态或命中数量，不堆砌底层行数与字节数；闹钟和计时器的 Intent 派发仅显示请求已提交；日历更新只列改动字段类别，便签回收不表述为永久删除。文件摘要显示读写规模、替换次数或匹配数量，并保留分页与扫描范围限制；技能安装显示下一轮可用。这些专用摘要不包含文件正文、路径、日历和便签内容、网络名称或任意设置原始值，未知字段不推断为零或关闭。既有历史记录保留原摘要，不重新执行工具或补造变更详情。

App 恢复时以 `checkpoint + outbox + active session` 统一对账，不再用进程是否变化推断 run 状态。有 outbox 时先恢复工具轨迹，再用终态结果定稿；Runtime 仍 active 时，新 UI 会先整体恢复内存中的安全事件，再订阅实时事件与最终结果；只有既无终态又不 active 的 run 才标记为中断。恢复不会自动重放任何工具，也不会把半截助手回复加入后续模型 history。

重新订阅沿用已有的 attach 响应作为历史回放结束边界：Runtime 在同一会话锁内依次发送安全历史、成功响应，再加入实时订阅，实时事件与终态不能越过此边界。App 客户端在响应前缓冲历史并一次性交付 UI，UI 在一个状态快照中重建该 run 的消息投影；只有边界后的新增内容进入实时更新。旧服务若先发送终态，客户端先交付已缓冲历史再交付结果。恢复前清理可重建的旧投影，保留原始用户请求和没有对应回放事件的补充内容，避免重复追加或丢失用户输入。任务终态独立于文字显现状态，最终结果会收口尚未结束的文字标记；缺少结果的工具记录显示未知状态，不伪造成功。

## 验证

核心回归测试位于：

- `AgentModelClientLoopTest`
- `AgentConversationCodecTest`
- `AgentRunControllerTest`
- `AgentContinuationBuilderTest`
- `AgentRuntimePolicyTest`
- `AgentRuntimeSessionTest`
- `AgentRunCheckpointStoreTest`
- `AgentRunMessageProjectorTest`
- `AgentToolCatalogTest`
- `McpProtocolValidationTest`
- `McpRunContextTest`
- `AgentMemoryStoreTest`
- `AgentMemoryContextBuilderTest`
- `MindMarkdownStructuredCodecTest`
- `MindVaultRepositoryTest`
- `AgentExternalArchivePayloadTest`
- `EtaDatabaseMigrationTest`

最终验证仍运行项目统一命令：

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```
