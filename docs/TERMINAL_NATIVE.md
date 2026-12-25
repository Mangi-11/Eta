# 终端原生组件

Eta 将终端原生辅助程序以 `.so` 后缀打包在 `jniLibs/arm64-v8a/` 中（`libeta_pty.so`、`libproot_exec.so`、`libproot_loader.so`），利用 Android 安装器提取到只读的 `nativeLibraryDir`，不通过 JNI 加载，也不从可写目录执行。

- **ABI 与链接约束**：APK 仅支持 `arm64-v8a`（`app/build.gradle.kts` 的 `ndk.abiFilters` 同时过滤本地与依赖 AAR）；ELF 均满足 16 KiB 页对齐。PRoot 静态链接 talloc 与 libandroid-shmem，运行时只依赖 Android 系统库，仅运行本机 64 位 Linux rootfs、不提供 Root 权限。
- **运行契约**：PTY 参数与帧协议以 `app/src/main/cpp/eta_pty.c` 注释为准；PRoot 调用方须设 `PROOT_LOADER` 指向当前 `nativeLibraryDir/libproot_loader.so`，并设 `PROOT_TMP_DIR` 为 Eta 私有可写目录（共享内存补丁共用该目录，不依赖 `/tmp`，缺失 loader 不回退查找其他应用路径）。

## 重建

需安装与 `gradle/libs.versions.toml` 中 `ndk` 条目完全一致的 Android NDK，以及 Python 3、GNU make、patch 与 tar（macOS / Linux）：

```sh
ANDROID_NDK_HOME=/path/to/android-ndk scripts/build-terminal-native.sh
```

- 脚本先核对 NDK `source.properties` 版本，再优先复用随包源码压缩包并校验 SHA-256，缺失时按脚本固定地址下载；可通过 `ETA_NATIVE_SOURCES` 与 `ETA_NATIVE_BUILD` 分别指定源码缓存和临时构建目录。
- `app/src/main/assets/native-sources/` 附带 PRoot、talloc、libandroid-shmem 原始源码及脚本自动生成的 `eta-native-build.tgz`（**严禁手工修改**）；源码包固定使用 `.tgz` 后缀，避免 Android 资源打包自动解压 `.gz` 导致文件名与校验值变化。
- 解压 `eta-native-build.tgz` 恢复仓库相对路径并将原始源码目录传给 `ETA_NATIVE_SOURCES` 即可复现构建；重新生成二进制时须同步更新源码包。相关许可证见 `assets/licenses/` 与[第三方声明](THIRD_PARTY_NOTICES.md)。
