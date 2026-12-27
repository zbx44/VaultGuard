#!/usr/bin/env bash
# 交叉编译 Android arm64-v8a 的 libvaultllm.so（llama.cpp + mtmd + JNI 桥接）
# 用法：bash llm/build-android.sh
# 产物：llmcore/src/main/jniLibs/arm64-v8a/libvaultllm.so
# 依赖（不随仓库提交，均放在 VaultGuard/.build-tools/ 下）：
#   android-ndk-r27c   NDK r27c（Windows/Linux 均可）
#   cmake-pkg/bin      CMake 3.31+ 与 Ninja
#   llama.cpp          https://github.com/ggml-org/llama.cpp （含 tools/mtmd）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TOOLS="${ROOT}/.build-tools"
NDK="${TOOLS}/android-ndk-r27c"
CMAKE="${TOOLS}/cmake-pkg/bin/cmake.exe"
NINJA="${TOOLS}/cmake-pkg/bin/ninja.exe"
LLAMA="${TOOLS}/llama.cpp"
BUILD="${TOOLS}/llm-build/arm64-v8a"
OUT="${ROOT}/llmcore/src/main/jniLibs/arm64-v8a"

if [ ! -d "${NDK}" ]; then echo "缺少 NDK: ${NDK}" >&2; exit 1; fi
if [ ! -d "${LLAMA}" ]; then echo "缺少 llama.cpp: ${LLAMA}" >&2; exit 1; fi
[ -x "${CMAKE}" ] || CMAKE="$(command -v cmake)"
[ -x "${NINJA}" ] || NINJA="$(command -v ninja)"

"${CMAKE}" -G Ninja \
  -S "${ROOT}/llm/native" \
  -B "${BUILD}" \
  -DCMAKE_MAKE_PROGRAM="${NINJA}" \
  -DCMAKE_TOOLCHAIN_FILE="${NDK}/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_SRC="${LLAMA}"

"${CMAKE}" --build "${BUILD}" --target vaultllm -j 8

mkdir -p "${OUT}"
cp "${BUILD}/libvaultllm.so" "${OUT}/libvaultllm.so"
echo "built: ${OUT}/libvaultllm.so ($(du -h "${OUT}/libvaultllm.so" | cut -f1))"
