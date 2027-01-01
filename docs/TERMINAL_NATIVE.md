# 终端原生组件

Eta 在 `jniLibs/arm64-v8a/` 中打包两类原生组件：

1. **独立终端辅助可执行程序**（`libeta_pty.so`、`libproot_exec.so`、`libproot_loader.so`）：利用 Android 安装器提取到只读的 `nativeLibraryDir`，由子进程直接执行，不通过 JNI 加载，也不从可写目录执行。
2. **无头终端 VT 引擎 JNI 库**（`libeta_ghostty_vt.so`）：基于官方上游 `ghostty-org/ghostty` 发布的 `libghostty-vt` 1.1.0（MIT 协议）与 `app/src/main/cpp/eta_ghostty_vt.c` 静态链接而成，仅向 `io.github.mangi.eta.agent.terminal.GhosttyVtBridge` 暴露 JNI 入口，承担 VT 解析、滚回、重排、键鼠编码与紧凑帧快照打包。

- **ABI 与链接约束**：APK 仅支持 `arm64-v8a`（`app/build.gradle.kts` 的 `ndk.abiFilters` 同时过滤本地与依赖 AAR）；全部 ELF 均满足 16 KiB 页对齐。PRoot 静态链接 talloc 与 libandroid-shmem，`libeta_ghostty_vt.so` 静态链接 `libghostty-vt.a`，运行时仅依赖 Android 系统库（Bionic），仅运行本机 64 位 Linux rootfs、不提供 Root 权限。
- **运行契约**：PTY 参数与帧协议以 `app/src/main/cpp/eta_pty.c` 注释为准；VT 引擎 C 接口与快照布局以 `app/src/main/cpp/eta_ghostty_vt.h` / `eta_ghostty_vt.c` 为准；PRoot 调用方须设 `PROOT_LOADER` 指向当前 `nativeLibraryDir/libproot_loader.so`，并设 `PROOT_TMP_DIR` 为 Eta 私有可写目录（共享内存补丁共用该目录，不依赖 `/tmp`，缺失 loader 不回退查找其他应用路径）。

## 重建 PRoot 与 PTY

需安装与 `gradle/libs.versions.toml` 中 `ndk` 条目完全一致的 Android NDK，以及 Python 3、GNU make、patch 与 tar（macOS / Linux）：

```sh
ANDROID_NDK_HOME=/path/to/android-ndk scripts/build-terminal-native.sh
```

- 脚本先核对 NDK `source.properties` 版本，再优先复用随包源码压缩包并校验 SHA-256，缺失时按脚本固定地址下载；可通过 `ETA_NATIVE_SOURCES` 与 `ETA_NATIVE_BUILD` 分别指定源码缓存和临时构建目录。
- `app/src/main/assets/native-sources/` 附带 PRoot、talloc、libandroid-shmem 原始源码及脚本自动生成的 `eta-native-build.tgz`（**严禁手工修改**）；源码包固定使用 `.tgz` 后缀，避免 Android 资源打包自动解压 `.gz` 导致文件名与校验值变化。
- 解压 `eta-native-build.tgz` 恢复仓库相对路径并将原始源码目录传给 `ETA_NATIVE_SOURCES` 即可复现构建；重新生成二进制时须同步更新源码包。相关许可证见 `assets/licenses/` 与[第三方声明](THIRD_PARTY_NOTICES.md)。

## 重建 libeta_ghostty_vt.so 与原生单测

构建脚本固定拉取并校验官方 `libghostty-vt` 1.1.0 源码包、离线依赖包及 Zig 0.17.1 工具链（均缓存于 `.analysis/eta-native-sources/`，中间构建位于 `.analysis/eta-native-build/`，不进入仓库）：

```sh
# 交叉编译 Android arm64-v8a JNI 动态库并自动校验 16 KiB 对齐与符号表
scripts/build-ghostty-vt.sh

# 在本机（macOS / Linux）编译并运行带 ASan/UBSan 的原生 C 单元测试
scripts/build-ghostty-vt.sh --host-test
```

- 未设置 `ANDROID_NDK_HOME` 时，脚本自动按 `gradle/libs.versions.toml` 中固定的 `ndk` 版本在默认 Android SDK 目录查找并核对 `source.properties`。
- 默认使用 `ReleaseFast` 与 NEON SIMD（裁剪未使用的 Kitty 图像协议、自定义字形协议与序列化快照特性）；也可通过 `--optimize=ReleaseSmall` 切换优化级别。
- 脚本末尾通过 NDK `llvm-readelf` 自动校验所有 `PT_LOAD` 段 `p_align >= 0x4000`、`DT_NEEDED` 仅含 Bionic 系统库、无异常未解析符号，且版本脚本 `app/src/main/cpp/eta_ghostty_vt.map` 仅导出 `GhosttyVtBridge` JNI 入口。
