cmake_minimum_required(VERSION 3.22.1)
project(vaultllm LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp 源码目录：默认取仓库内 .build-tools/llama.cpp（不随仓库提交），
# 交叉编译时可用 -DLLAMA_SRC=<path> 覆盖。
if(NOT DEFINED LLAMA_SRC)
    set(LLAMA_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../../.build-tools/llama.cpp")
endif()
get_filename_component(LLAMA_SRC "${LLAMA_SRC}" ABSOLUTE)
message(STATUS "LLAMA_SRC = ${LLAMA_SRC}")

# 只构建库：不编译 tools/examples/tests/server，静态链接进单个 libvaultllm.so
set(LLAMA_BUILD_COMMON   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD     ON  CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
set(MTMD_VIDEO           OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS    OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE          OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL      OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE       ON  CACHE BOOL "" FORCE)
set(GGML_CCACHE          OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN          OFF CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_SRC} ${CMAKE_BINARY_DIR}/llama-build EXCLUDE_FROM_ALL)

add_library(vaultllm SHARED llm_bridge.cpp)
target_include_directories(vaultllm PRIVATE
    ${LLAMA_SRC}/include
    ${LLAMA_SRC}/ggml/include
    ${LLAMA_SRC}/tools/mtmd
)
target_compile_options(vaultllm PRIVATE -O2 -fvisibility=hidden -fexceptions)
target_link_libraries(vaultllm PRIVATE mtmd llama ggml log)
target_link_options(vaultllm PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
