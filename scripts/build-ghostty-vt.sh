#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

# 构建模式：默认构建 Android arm64-v8a JNI 动态库；传入 --host-test 时在本机编译并运行原生单测。
eta_mode=android
eta_optimize=${ETA_GHOSTTY_OPTIMIZE:-ReleaseFast}
eta_clean=0
for arg in "$@"; do
    case "$arg" in
        --host-test) eta_mode=host-test ;;
        --android) eta_mode=android ;;
        --clean) eta_clean=1 ;;
        --optimize=*) eta_optimize=${arg#--optimize=} ;;
        -h|--help)
            printf '%s\n' \
                '用法: scripts/build-ghostty-vt.sh [--android | --host-test] [--optimize=ReleaseFast|ReleaseSmall] [--clean]'
            exit 0
            ;;
        *)
            printf '未知参数：%s\n' "$arg" >&2
            exit 64
            ;;
    esac
done

case "$eta_optimize" in
    ReleaseFast|ReleaseSmall|ReleaseSafe|Debug) ;;
    *)
        printf '不支持的优化级别：%s\n' "$eta_optimize" >&2
        exit 64
        ;;
esac

eta_repo=$(cd "$(dirname "$0")/.." && pwd)
eta_sources=${ETA_NATIVE_SOURCES:-$eta_repo/.analysis/eta-native-sources}
eta_build=${ETA_NATIVE_BUILD:-$eta_repo/.analysis/eta-native-build}
eta_output="$eta_repo/app/src/main/jniLibs/arm64-v8a"
eta_api=34

# 固定上游官方版本与 SHA-256（ghostty-org/ghostty vt-1.1.0，commit 62d5ea833c7cb469d5c67e75c5c7616433d5b4ba）
eta_vt_version="1.1.0"
eta_vt_url="https://release.files.ghostty.org/libghostty-vt/${eta_vt_version}/libghostty-vt-${eta_vt_version}.tar.gz"
eta_vt_sha256="e6bc7f1299b57c74c61fbf8d8a05cc102974d0a848731dae568bb7a362eee570"
eta_vt_deps_url="https://release.files.ghostty.org/libghostty-vt/${eta_vt_version}/libghostty-vt-${eta_vt_version}-deps.tar.gz"
eta_vt_deps_sha256="a4165a3ad16193a0740eb77d1b1379d43cfd90f42d42a89bf74ce21794eb5ac8"

# 固定 Zig 0.17.1（满足 libghostty-vt 1.1.0 build.zig.zon 的 minimum_zig_version = 0.17.0）
eta_zig_version="0.17.1"
eta_os=$(uname -s)
eta_arch=$(uname -m)
case "${eta_os}:${eta_arch}" in
    Darwin:arm64)
        eta_zig_target="aarch64-macos"
        eta_zig_sha256="75f1bc7a1e9852f17ec9a0c1895f767c4ec56d46bc8a834920eece1d0359dd8d"
        eta_ndk_host="darwin-x86_64"
        ;;
    Darwin:x86_64)
        eta_zig_target="x86_64-macos"
        eta_zig_sha256="9af07b20319fbd0c92ee46ad23e81d6a782b1aaea2cfb8dcbff35f1d2c7ddbb7"
        eta_ndk_host="darwin-x86_64"
        ;;
    Linux:x86_64)
        eta_zig_target="x86_64-linux"
        eta_zig_sha256="3581863e3cbcfd0fce0efc682ce7e9e93da96668a977791d356a26d2a7e9b17a"
        eta_ndk_host="linux-x86_64"
        ;;
    Linux:aarch64)
        eta_zig_target="aarch64-linux"
        eta_zig_sha256="a1546d5646eb184437918d6635ca6b762a0e889eac09cef720ee7a1ed3fe7795"
        eta_ndk_host="linux-x86_64"
        ;;
    *)
        printf '不支持的构建主机：%s %s\n' "$eta_os" "$eta_arch" >&2
        exit 64
        ;;
esac
eta_zig_name="zig-${eta_zig_target}-${eta_zig_version}"
eta_zig_url="https://ziglang.org/download/${eta_zig_version}/${eta_zig_name}.tar.xz"

# 裁剪纯文本无头终端未使用的图片/自绘字形/快照特性以保持 APK 体积克制，同时保留完整 NEON SIMD 加速。
eta_vt_features="-kitty-graphics,-glyph-protocol,-snapshot"

mkdir -p "$eta_sources" "$eta_build"
export LC_ALL=C

verify_sha256() {
    local file=$1 expected=$2
    python3 - "$file" "$expected" <<'PY'
import hashlib, pathlib, sys
actual = hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest()
if actual != sys.argv[2]:
    raise SystemExit(f'SHA-256 校验失败：{sys.argv[1]}\n  预期：{sys.argv[2]}\n  实际：{actual}')
PY
}

fetch_file() {
    local url=$1 dest=$2 digest=$3
    if [[ ! -f "$dest" ]]; then
        printf '下载：%s\n' "$url"
        curl --fail --location --retry 3 "$url" -o "$dest.partial"
        mv "$dest.partial" "$dest"
    fi
    verify_sha256 "$dest" "$digest"
}

eta_vt_archive="$eta_sources/libghostty-vt-${eta_vt_version}.tar.gz"
eta_vt_deps_archive="$eta_sources/libghostty-vt-${eta_vt_version}-deps.tar.gz"
eta_zig_archive="$eta_sources/${eta_zig_name}.tar.xz"

fetch_file "$eta_vt_url" "$eta_vt_archive" "$eta_vt_sha256"
fetch_file "$eta_vt_deps_url" "$eta_vt_deps_archive" "$eta_vt_deps_sha256"
fetch_file "$eta_zig_url" "$eta_zig_archive" "$eta_zig_sha256"

eta_vt_src="$eta_sources/libghostty-vt-${eta_vt_version}"
eta_vt_deps="$eta_sources/libghostty-vt-${eta_vt_version}-deps"
eta_zig_dir="$eta_sources/${eta_zig_name}"

if [[ ! -f "$eta_vt_src/LIB_VERSION" ]]; then
    rm -rf "$eta_vt_src"
    mkdir -p "$eta_vt_src"
    tar -xzf "$eta_vt_archive" -C "$eta_vt_src" --strip-components=1
fi
if [[ ! -d "$eta_vt_deps" ]]; then
    tar -xzf "$eta_vt_deps_archive" -C "$eta_sources"
fi
if [[ ! -x "$eta_zig_dir/zig" ]]; then
    rm -rf "$eta_zig_dir"
    tar -xJf "$eta_zig_archive" -C "$eta_sources"
fi

eta_zig="$eta_zig_dir/zig"

if [[ "$eta_mode" == "host-test" ]]; then
    eta_host_prefix="$eta_build/ghostty-vt-host"
    eta_host_cache="$eta_build/zig-cache-host"
    eta_host_global="$eta_build/zig-global-host"
    eta_host_stamp="$eta_host_prefix/.eta-build-stamp"
    eta_host_key="${eta_vt_version}:${eta_zig_version}:${eta_zig_target}:ReleaseSafe:${eta_vt_features}"

    if [[ "$eta_clean" -eq 1 || ! -f "$eta_host_prefix/lib/libghostty-vt.a" || "$(cat "$eta_host_stamp" 2>/dev/null || true)" != "$eta_host_key" ]]; then
        # Zig 0.17 配合 --system 时使用独立干净目录，避免受 ~/.cache/zig 中其他包污染。
        rm -rf "$eta_host_global" "$eta_host_prefix"
        mkdir -p "$eta_host_prefix" "$eta_host_global"
        printf '编译本机 libghostty-vt 静态库（%s，ReleaseSafe 用于宿主测试）...\n' "$eta_zig_target"
        (
            cd "$eta_vt_src"
            GIT_CEILING_DIRECTORIES="$eta_sources" \
            ZIG_GLOBAL_CACHE_DIR="$eta_host_global" \
            ZIG_LOCAL_CACHE_DIR="$eta_host_cache" \
            "$eta_zig" build \
                --prefix "$eta_host_prefix" \
                --system "$eta_vt_deps" \
                -Doptimize=ReleaseSafe \
                -Dsimd=true \
                -Dvt-features="$eta_vt_features"
        )
        printf '%s\n' "$eta_host_key" > "$eta_host_stamp"
    fi

    eta_test_bin="$eta_build/eta_ghostty_vt_host_test"
    eta_host_cc=${CC:-clang}
    printf '编译并运行原生 C 单元测试...\n'
    "$eta_host_cc" -std=c11 -O1 -g -Wall -Wextra -Werror \
        -fsanitize=address,undefined -fno-omit-frame-pointer \
        -DETA_GHOSTTY_VT_NO_JNI \
        -I"$eta_host_prefix/include" \
        -I"$eta_repo/app/src/main/cpp" \
        "$eta_repo/app/src/main/cpp/eta_ghostty_vt.c" \
        "$eta_repo/app/src/test/cpp/eta_ghostty_vt_test.c" \
        "$eta_host_prefix/lib/libghostty-vt.a" \
        -lpthread -lm \
        -o "$eta_test_bin"
    "$eta_test_bin"
    exit 0
fi

# Android arm64-v8a 构建：校验固定 NDK 版本（支持回退到 macOS 默认 SDK 路径）。
eta_expected_ndk=$(python3 - "$eta_repo/gradle/libs.versions.toml" <<'PY'
import pathlib, re, sys
catalog = pathlib.Path(sys.argv[1]).read_text()
m = re.search(r'^ndk\s*=\s*"([^"]+)"\s*$', catalog, re.MULTILINE)
if m is None:
    raise SystemExit('版本目录缺少 ndk 条目')
print(m.group(1))
PY
)

eta_ndk=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
if [[ -z "$eta_ndk" && -d "$HOME/Library/Android/sdk/ndk/$eta_expected_ndk" ]]; then
    eta_ndk="$HOME/Library/Android/sdk/ndk/$eta_expected_ndk"
elif [[ -z "$eta_ndk" && -d "$HOME/Android/Sdk/ndk/$eta_expected_ndk" ]]; then
    eta_ndk="$HOME/Android/Sdk/ndk/$eta_expected_ndk"
fi
if [[ -z "$eta_ndk" ]]; then
    printf '请设置 ANDROID_NDK_HOME，指向固定 Android NDK %s。\n' "$eta_expected_ndk" >&2
    exit 64
fi

python3 - "$eta_ndk/source.properties" "$eta_expected_ndk" <<'PY'
import pathlib, sys
properties = pathlib.Path(sys.argv[1])
expected = sys.argv[2]
if not properties.is_file():
    raise SystemExit('无法读取 NDK source.properties：' + str(properties))
values = dict(line.split('=', 1) for line in properties.read_text().splitlines() if '=' in line)
revision = next((value.strip() for key, value in values.items() if key.strip() == 'Pkg.Revision'), '')
if revision != expected:
    raise SystemExit(f'此构建固定使用 NDK {expected}，实际版本：{revision or "未知"}')
PY

export ANDROID_NDK_HOME="$eta_ndk"
eta_toolchain="$eta_ndk/toolchains/llvm/prebuilt/$eta_ndk_host/bin"
eta_cc="$eta_toolchain/aarch64-linux-android${eta_api}-clang"
eta_strip="$eta_toolchain/llvm-strip"
eta_readelf="$eta_toolchain/llvm-readelf"
eta_nm="$eta_toolchain/llvm-nm"

eta_android_prefix="$eta_build/ghostty-vt-android-${eta_optimize}"
eta_android_cache="$eta_build/zig-cache-android-${eta_optimize}"
eta_android_global="$eta_build/zig-global-android-${eta_optimize}"
eta_android_stamp="$eta_android_prefix/.eta-build-stamp"
eta_android_key="${eta_vt_version}:${eta_zig_version}:aarch64-linux-android.${eta_api}:${eta_expected_ndk}:${eta_optimize}:${eta_vt_features}"

mkdir -p "$eta_output"
if [[ "$eta_clean" -eq 1 || ! -f "$eta_android_prefix/lib/libghostty-vt.a" || "$(cat "$eta_android_stamp" 2>/dev/null || true)" != "$eta_android_key" ]]; then
    rm -rf "$eta_android_global" "$eta_android_prefix"
    mkdir -p "$eta_android_prefix" "$eta_android_global"
    printf '交叉编译 libghostty-vt 静态库（aarch64-linux-android.%s，%s）...\n' "$eta_api" "$eta_optimize"
    (
        cd "$eta_vt_src"
        GIT_CEILING_DIRECTORIES="$eta_sources" \
        ZIG_GLOBAL_CACHE_DIR="$eta_android_global" \
        ZIG_LOCAL_CACHE_DIR="$eta_android_cache" \
        "$eta_zig" build \
            --prefix "$eta_android_prefix" \
            --system "$eta_vt_deps" \
            -Dtarget="aarch64-linux-android.${eta_api}" \
            -Dcpu=baseline \
            -Doptimize="$eta_optimize" \
            -Dstrip=true \
            -Dsimd=true \
            -Dvt-features="$eta_vt_features"
    )
    printf '%s\n' "$eta_android_key" > "$eta_android_stamp"
fi

eta_so="$eta_output/libeta_ghostty_vt.so"
printf '链接 Android JNI 动态库：%s\n' "$eta_so"
"$eta_cc" -std=c11 -shared -fPIC -O2 -Wall -Wextra -Werror \
    -fvisibility=hidden -ffunction-sections -fdata-sections \
    -ffile-prefix-map="$eta_repo"=. \
    -I"$eta_android_prefix/include" \
    -I"$eta_repo/app/src/main/cpp" \
    "$eta_repo/app/src/main/cpp/eta_ghostty_vt.c" \
    "$eta_android_prefix/lib/libghostty-vt.a" \
    -Wl,-z,max-page-size=16384 \
    -Wl,-z,relro,-z,now \
    -Wl,-z,noexecstack \
    -Wl,--gc-sections \
    -Wl,--exclude-libs,ALL \
    -Wl,--version-script="$eta_repo/app/src/main/cpp/eta_ghostty_vt.map" \
    -Wl,-soname,libeta_ghostty_vt.so \
    -Wl,--as-needed -lc -lm -ldl -llog \
    -o "$eta_so"

"$eta_strip" "$eta_so"

# 自动验证 ELF 对齐、动态依赖、未解析符号与导出符号卫生。
python3 - "$eta_so" "$eta_readelf" "$eta_nm" <<'PY'
import gzip, hashlib, pathlib, re, subprocess, sys

so = pathlib.Path(sys.argv[1])
readelf = sys.argv[2]
nm = sys.argv[3]

# 1. 检查所有 PT_LOAD 段满足 16 KiB 页对齐
headers = subprocess.check_output([readelf, '-lW', str(so)], text=True)
alignments = [int(line.split()[-1], 16) for line in headers.splitlines() if line.lstrip().startswith('LOAD')]
if not alignments or min(alignments) < 16384:
    raise SystemExit(f'ELF 未满足 16 KiB 页对齐：{alignments}')

# 2. 检查 DT_NEEDED 仅含允许的 Android 系统库
dynamic = subprocess.check_output([readelf, '-d', str(so)], text=True)
needed = re.findall(r'Shared library: \[(.+?)\]', dynamic)
allowed = {'libc.so', 'libdl.so', 'libm.so', 'libandroid.so', 'liblog.so'}
extra = set(needed) - allowed
if extra:
    raise SystemExit(f'ELF 存在未允许的 DT_NEEDED：{sorted(extra)}')
if 'libc.so' not in needed:
    raise SystemExit('ELF 缺少 libc.so 依赖')

# 3. 检查未解析符号均来自 Bionic/NDK（不得出现非版本化神秘符号或 __tls_get_addr 等）
dyn_syms = subprocess.check_output([readelf, '--dyn-syms', '-W', str(so)], text=True)
bad_undef = []
exported = []
for line in dyn_syms.splitlines():
    parts = line.split()
    if len(parts) < 8 or not parts[0].endswith(':'):
        continue
    sym_type, bind, vis, ndx, name = parts[3], parts[4], parts[5], parts[6], parts[7]
    if ndx == 'UND':
        if name == '' or bind == 'WEAK':
            continue
        if '@LIBC' not in name and '@LIBLOG' not in name:
            bad_undef.append(name)
    else:
        if bind in ('GLOBAL', 'WEAK') and vis == 'DEFAULT':
            exported.append(name)

if bad_undef:
    raise SystemExit(f'ELF 存在异常未解析外部符号：{bad_undef}')

# 4. 检查仅暴露预期的 JNI 入口符号
unexpected_exports = [
    s for s in exported
    if not s.startswith('Java_io_github_mangi_eta_agent_terminal_GhosttyVtBridge_')
]
if unexpected_exports:
    raise SystemExit(f'ELF 暴露了非预期符号：{unexpected_exports}')
if not exported:
    raise SystemExit('ELF 未导出任何 JNI 符号')

raw = so.read_bytes()
gz = gzip.compress(raw, compresslevel=9)
print(f'ELF 验证通过：{so.name}')
print(f'  PT_LOAD align: {[hex(a) for a in alignments]}')
print(f'  DT_NEEDED:     {needed}')
print(f'  JNI exports:   {len(exported)} symbols')
print(f'  Raw size:      {len(raw)} bytes ({len(raw) / 1024:.1f} KiB)')
print(f'  Gzip size:     {len(gz)} bytes ({len(gz) / 1024:.1f} KiB)')
print(f'  SHA-256:       {hashlib.sha256(raw).hexdigest()}')
PY
