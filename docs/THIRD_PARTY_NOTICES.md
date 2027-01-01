# 第三方声明

## 终端原生组件

Eta 的免 Root Linux 后端以独立进程运行 [PRoot](https://github.com/termux/proot)，并静态链接 [talloc](https://talloc.samba.org/) 与 [libandroid-shmem](https://github.com/termux/libandroid-shmem)。PRoot 源码采用 GPL-2.0-or-later；talloc 采用 LGPL-3.0-or-later；libandroid-shmem 采用 BSD-3-Clause。附带的组合 PRoot 可执行程序按 GPL-3.0-or-later 分发，各组件版权与许可证保留。

APK 的 `assets/native-sources` 附带校验过的原始源码，以及从实际构建入口自动生成的脚本、PTY 源码和补丁包；`assets/licenses` 附带许可证全文。构建脚本与说明位于 [终端原生组件](TERMINAL_NATIVE.md)。这些独立第三方程序继续适用各自许可证。

## 终端仿真引擎（libghostty-vt）

Eta 内置终端的无头 VT 解析与状态引擎使用官方上游 [Ghostty](https://github.com/ghostty-org/ghostty) 发布的 `libghostty-vt` 1.1.0（tag `vt-1.1.0`，commit `62d5ea833c7cb469d5c67e75c5c7616433d5b4ba`，源码与离线依赖包来自 `https://release.files.ghostty.org/libghostty-vt/1.1.0/`），由 `scripts/build-ghostty-vt.sh` 静态编译后与 `app/src/main/cpp/eta_ghostty_vt.c` 链接为 `app/src/main/jniLibs/arm64-v8a/libeta_ghostty_vt.so`。

`libghostty-vt` 采用 MIT License，版权归 Mitchell Hashimoto 与 Ghostty contributors；许可全文随 APK 保存在 [`assets/licenses/ghostty-MIT.txt`](../app/src/main/assets/licenses/ghostty-MIT.txt)。其静态链接的上游子依赖（见上游 `deps/libghostty-vt-third-party.json`）继续适用各自许可证：`simdutf` 9.0.0（Apache-2.0 OR MIT）、`highway` 1.2.0（Apache-2.0 OR BSD-3-Clause）与 `uucode` 0.2.0（MIT AND Unicode-3.0）。构建方式见 [终端原生组件](TERMINAL_NATIVE.md)。

## models.dev 模型目录

Eta 的离线模型目录快照来自 [models.dev](https://models.dev/api.json)，由 `scripts/update-models-dev-catalog.py` 获取原始 JSON 并压缩后随 APK 分发。models.dev 的目录数据和源码采用 [MIT License](https://github.com/anomalyco/models.dev/blob/dev/LICENSE)，版权归 © 2025 models.dev。版权与许可全文随 APK 保存在 [`assets/licenses/models-dev-MIT.txt`](../app/src/main/assets/licenses/models-dev-MIT.txt)。

## 网页正文解析

Eta 使用 [jsoup](https://jsoup.org/) 在本机解析已经下载的 HTML。jsoup 采用 MIT License，版权归 Jonathan Hedley；许可全文随 APK 保存在 [`assets/licenses/jsoup-MIT.txt`](../app/src/main/assets/licenses/jsoup-MIT.txt)。依赖版本以 `gradle/libs.versions.toml` 为准。

Android 标准库兼容使用 [desugar_jdk_libs](https://github.com/google/desugar_jdk_libs) 的 NIO 规格，按 GNU GPL v2 with Classpath Exception 分发，许可全文保存在 [`assets/licenses/desugar-jdk-libs-LICENSE.txt`](../app/src/main/assets/licenses/desugar-jdk-libs-LICENSE.txt)。这些组件保留各自许可证权利。

## 账号身份验证

Eta 使用 [Nimbus JOSE + JWT](https://connect2id.com/products/nimbus-jose-jwt) 校验 OAuth 登录的签名和身份声明。该库由 Connect2id Ltd. 维护，采用 Apache License 2.0；许可全文随 APK 保存在 [`assets/licenses/nimbus-jose-jwt-Apache-2.0.txt`](../app/src/main/assets/licenses/nimbus-jose-jwt-Apache-2.0.txt)。依赖版本以 `gradle/libs.versions.toml` 为准。

## Miuix

Eta 的应用界面、导航与功能图标使用 [Miuix](https://github.com/compose-miuix-ui/miuix)（含 `miuix-icons-symbol` 等模块，采用 [Apache License 2.0](https://github.com/compose-miuix-ui/miuix/blob/main/LICENSE)）。依赖版本以 `gradle/libs.versions.toml` 为准。

## DexKit

Eta 使用 [DexKit](https://github.com/LuckyPray/DexKit) 解析系统应用的 DEX 特征，定位经过混淆的 Hook 目标。依赖版本以 `gradle/libs.versions.toml` 为准，官方发布记录见 [Releases](https://github.com/LuckyPray/DexKit/releases)。

DexKit 的 JVM 接口等非 `Core/` 代码采用 [Apache License 2.0](https://github.com/LuckyPray/DexKit/blob/2.3.1/LICENSE)，`Core/` 原生解析代码采用 [GNU LGPL v3](https://github.com/LuckyPray/DexKit/blob/2.3.1/Core/LICENSE)。Eta 通过官方 AAR 使用其独立原生动态库；上游源码、构建配置与版权声明可在 [官方源码](https://github.com/LuckyPray/DexKit/tree/2.3.1) 获取。这些第三方组件继续适用各自许可证。

## 数学公式渲染（RaTeX 与 KaTeX 字体）

Eta 使用 [RaTeX](https://github.com/erweixin/RaTeX)（`ratex-android`）原生渲染 LaTeX 数学公式，并随其分发 KaTeX 数学字体。RaTeX 采用 MIT License，版权归 erweixin；许可全文随 APK 保存在 [`assets/licenses/ratex-MIT.txt`](../app/src/main/assets/licenses/ratex-MIT.txt)。KaTeX 数学字体采用 SIL Open Font License 1.1，版权归 Design Science, Inc. 与 Khan Academy；许可全文随 APK 保存在 [`assets/licenses/katex-fonts-OFL.txt`](../app/src/main/assets/licenses/katex-fonts-OFL.txt)。依赖版本以 `gradle/libs.versions.toml` 为准。

## JetBrains Mono

终端界面使用 [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) 2.304 的无连字版本（Regular、Bold），以字体资源随 APK 分发。该字体采用 SIL Open Font License 1.1，版权归 The JetBrains Mono Project Authors；许可全文随 APK 保存在 [`assets/licenses/jetbrains-mono-OFL.txt`](../app/src/main/assets/licenses/jetbrains-mono-OFL.txt)。

## 应用图标

Eta 的应用图标取材自 Google [AI Edge Gallery](https://github.com/google-ai-edge/gallery) 的应用图标，转换为 VectorDrawable 并保留安全留白，通知图标为其单色变体。AI Edge Gallery 采用 [Apache License 2.0](https://github.com/google-ai-edge/gallery/blob/main/LICENSE)。

## Lucide Atom

思考图标使用 [Lucide Atom](https://github.com/lucide-icons/lucide/blob/main/icons/atom.svg)，以本地 VectorDrawable 资源保存，不依赖 Lucide 图标库。该图标采用 ISC License：

```text
ISC License

Copyright (c) 2026 Lucide Icons and Contributors

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```

## Android Hidden API Bypass

Eta 使用 [Android Hidden API Bypass](https://github.com/LSPosed/AndroidHiddenApiBypass) 解除应用内预测性返回设置与后台虚拟屏所需的隐藏 API 限制。该库采用 [Apache License 2.0](https://github.com/LSPosed/AndroidHiddenApiBypass/blob/main/LICENSE)。

## 其他主要运行时依赖

以下直接依赖版本均以 `gradle/libs.versions.toml` 为准；其余 AndroidX 与 Kotlin 官方库适用各自开源许可证（主要为 Apache License 2.0）：

| 组件 | 来源 | 许可证 |
| --- | --- | --- |
| libxposed API / Service | [libxposed/api](https://github.com/libxposed/api) / [libxposed/service](https://github.com/libxposed/service) | Apache License 2.0 |
| OkHttp / OkHttp SSE | [square/okhttp](https://github.com/square/okhttp) | Apache License 2.0 |
| JetBrains Markdown | [JetBrains/markdown](https://github.com/JetBrains/markdown) | Apache License 2.0 |
| Apache Commons Compress | [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/) | Apache License 2.0 |
| XZ for Java | [Tukaani XZ for Java](https://tukaani.org/xz/java.html) | 0BSD License |

## Lobe Icons

模型与提供商品牌图标来自
[Lobe Icons](https://github.com/lobehub/lobe-icons) 的
`@lobehub/icons-static-avatar` 1.13.0。原始 1280×1280 WebP 素材在不改变颜色和比例的前提下，无损缩放为 128×128 后随 Eta 本地打包。

| Eta 资源 | Lobe Icons Avatar |
| --- | --- |
| `provider_logo_openai.webp` | `openai.webp` |
| `provider_logo_anthropic.webp` | `anthropic.webp` |
| `provider_logo_bailian.webp` | `bailian.webp` |
| `provider_logo_deepseek.webp` | `deepseek.webp` |
| `provider_logo_kimi.webp` | `kimi.webp` |
| `provider_logo_mimo.webp` | `xiaomimimo.webp` |
| `provider_logo_minimax.webp` | `minimax.webp` |
| `provider_logo_stepfun.webp` | `stepfun.webp` |
| `provider_logo_siliconflow.webp` | `siliconcloud.webp` |
| `provider_logo_openrouter.webp` | `openrouter.webp` |
| `model_logo_claude.webp` | `claude.webp` |
| `model_logo_qwen.webp` | `qwen.webp` |
| `model_logo_zai.webp` | `zai.webp` |
| `model_logo_chatglm.webp` | `chatglm.webp` |
| `model_logo_gemini.webp` | `gemini.webp` |
| `model_logo_gemma.webp` | `gemma.webp` |
| `model_logo_grok.webp` | `grok.webp` |
| `model_logo_meta.webp` | `meta.webp` |
| `model_logo_mistral.webp` | `mistral.webp` |
| `model_logo_doubao.webp` | `doubao.webp` |
| `model_logo_hunyuan.webp` | `hunyuan.webp` |
| `model_logo_yi.webp` | `yi.webp` |

Lobe Icons 使用 MIT License：

```text
MIT License

Copyright (c) 2023 LobeHub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

OpenAI、Anthropic、Claude、阿里云百炼、Qwen、DeepSeek、Kimi、Xiaomi MiMo、MiniMax、StepFun、Z.ai、ChatGLM、Gemini、Gemma、Grok、Meta、Mistral、豆包、混元、Yi、硅基流动和 OpenRouter 的名称、图标及其他品牌标识归各自权利人所有。Eta 展示这些图标仅用于准确标识用户正在配置的模型服务，不表示这些厂商对 Eta 的赞助、认可或合作关系。OpenAI 图标的使用还应遵循其[品牌规范](https://openai.com/brand/)。

## 可选语言运行时

Eta 不把 uv 或 Node.js 打包进 APK。用户主动安装对应工具时，Eta 下载当前固定的最新正式版制品；Debian 使用 Node.js 官方 Linux glibc 发行包，Alpine 使用其稳定仓库中的 `nodejs-current`，uv 按所选发行版下载官方 glibc 或 musl 制品。

| 工具 | 来源 | 许可证 |
| --- | --- | --- |
| uv / uvx | [astral-sh/uv](https://github.com/astral-sh/uv) | Apache License 2.0 / MIT |
| Node.js / npm / npx | [nodejs/node](https://github.com/nodejs/node) | MIT 及发行包内第三方许可证 |

## 可选 APK 分析工具

Eta 不把下列工具打包进 APK。用户在 Linux 工具环境页面主动安装“APK 分析”时，Eta 从固定官方 Release 下载并校验制品；工具保存在用户当前选择的 Alpine 或 Debian 环境中，适用各自许可证：

| 工具 | 来源 | 许可证 |
| --- | --- | --- |
| JADX | [skylot/jadx](https://github.com/skylot/jadx) | Apache License 2.0 |
| Apktool | [iBotPeaches/Apktool](https://github.com/iBotPeaches/Apktool) | Apache License 2.0 |
| smali / baksmali | [baksmali/smali](https://github.com/baksmali/smali) | BSD 3-Clause License |
| AAPT2 | Google Maven `com.android.tools.build:aapt2`（`linux_arm64`） | Apache License 2.0（及制品内 `NOTICE`） |

JADX 与 AAPT2 的许可证 / `NOTICE` 会随所需 CLI 文件一并保留；Apktool、smali 与 baksmali 的许可证和第三方声明保留在各自 JAR 制品中。Eta 仅提供经过校验的安装、命令入口和能力边界，不对这些工具重新授权。

GitHub 的实际制品域名不可达或较慢时，安装器可能通过 `gh-proxy.com` 请求同一个公开 Release URL；Node.js 制品可能先通过 `cdn.npmmirror.com` 请求。下载入口会获知用户的网络地址及所请求的公开制品；Eta 不向其发送账号、Cookie、API Key 或其他 Eta 数据，并在落盘前继续校验内置的官方制品大小与 SHA-256。不希望使用下载入口的用户可以不安装对应可选工具。

## 可选 Android 构建工具

Eta 不把 Android CLI 或 Android SDK 打包进 APK。用户在 Debian 环境中主动安装“Android 构建”时，Eta 从 Google 官方发布地址（`dl.google.com`）下载并校验固定版本的 Linux ARM64 Android CLI，随后通过该 CLI 安装所选 Android SDK 平台与 Build-Tools，并复用 Debian 仓库中的 OpenJDK 25。这些组件保存在用户本机的 Debian 环境中，适用 [Android Software Development Kit 许可协议](https://developer.android.com/studio/terms)。

## Magpie（可选本机网关与图标）

Eta 不把 [Magpie](https://github.com/yetone/magpie) 的二进制打包进 APK。用户主动安装“Magpie 本机网关”时，Eta 从 `usemagpie.ai` 官方发布清单获取并校验 `magpie-cli-linux-arm64` 制品（按清单提供的官方地址与 GitHub 备用地址下载，落盘前校验精确字节长度与 SHA-256），安装到用户当前选择的 Linux 环境中。

Eta 界面中用于标识 Magpie 本机网关与对应模型提供商的矢量图标（`ic_magpie.xml`、`provider_logo_magpie.xml`）取材自 Magpie 官方图标，采用 MIT License：

```text
MIT License

Copyright (c) 2026 yetone

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
