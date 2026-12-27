# 樱喵编辑器 —— 原生层构建。
#
# 产物：libnibnya.so（固定用软件英文名，不带 ABI 后缀以外的修饰）
#
# 包含两部分：
#   1. nibnya_seed.c   —— 本项目写的 JNI 桥（MIT）
#   2. cubiomes/*.c    —— 群系生成引擎（MIT，© Cubitect）
#
# ## 为什么排除 quadbase.c
# 它依赖 windows.h / pthread.h 做高度图采样，而 T4 只用群系色块，
# 不读高度。带上它反而会在 Android 上编译失败。
#
# ## 为什么不开 -ffast-math
# cubiomes 的噪声计算依赖 IEEE 语义，打开后地形会变样（不是变快）。

cmake_minimum_required(VERSION 3.22.1)
project(nibnya C)

set(CUBIOMES_DIR ${CMAKE_CURRENT_SOURCE_DIR}/cubiomes)

add_library(nibnya SHARED
        nibnya_seed.c

        ${CUBIOMES_DIR}/generator.c
        ${CUBIOMES_DIR}/biomenoise.c
        ${CUBIOMES_DIR}/layers.c
        ${CUBIOMES_DIR}/noise.c
        ${CUBIOMES_DIR}/biomes.c
        ${CUBIOMES_DIR}/finders.c
        ${CUBIOMES_DIR}/util.c
)

target_include_directories(nibnya PRIVATE
        ${CUBIOMES_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}
)

# log：给 __android_log_print 用（现在没用到，留着方便排查）
find_library(log-lib log)
target_link_libraries(nibnya ${log-lib})

# -O2 而非 -O3：cubiomes 是整数/浮点混合的密集循环，
# -O3 的向量化收益很小，反而让 so 体积和首次加载时间上去。
# Android 上首次 JNI 调用要 dlopen + 重定位，so 越小越好。
target_compile_options(nibnya PRIVATE
        -O2
        -fno-strict-aliasing
        -Wall
        -Wno-unused-parameter
)

# ── Chunkbase 引擎（wasm2c） ─────────────────────────────────
#
# engine.simd.wasm 用 wabt 的 wasm2c 转成 C（app/src/main/cpp/wasm/）。
# 它的 SIMD 运算走 simde（wasm/simde/ 下只保留用到的 12 个头文件）。
# 另外还带 wabt 的 wasm-rt 运行时（wasm-rt-impl.c / wasm-rt-mem-impl.c）。
set(WASM_DIR ${CMAKE_CURRENT_SOURCE_DIR}/wasm)
target_sources(nibnya PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/nibnya_wasm.c
        ${WASM_DIR}/engine.c
        ${WASM_DIR}/bridge_deferred.c
        ${WASM_DIR}/wasm-rt-impl.c
        ${WASM_DIR}/wasm-rt-mem-impl.c
)
target_include_directories(nibnya PRIVATE
        ${WASM_DIR}
        ${WASM_DIR}/simde
)
# wasm2c 的代码默认不定义 WASM_RT_SIMD；用的是 simde 的 v128 类型（不需要额外宏）
# WASM_RT_USE_MMAP=0：Android 上没有现成的 mmap 保护页实现，走普通 malloc
target_compile_definitions(nibnya PRIVATE
        WASM_RT_USE_MMAP=0
        WASM_RT_SIMD=1
)
# wasm2c 生成的 engine.c 很大（28 万行），开 -O2 会很慢；用 -O1 兼顾速度
set_source_files_properties(${WASM_DIR}/engine.c PROPERTIES COMPILE_OPTIONS "-O1")
set_source_files_properties(${WASM_DIR}/bridge_deferred.c PROPERTIES COMPILE_OPTIONS "-O1")
# 依赖 pthread（wasm-rt-impl.c 用了）
find_package(Threads REQUIRED)
target_link_libraries(nibnya Threads::Threads)
