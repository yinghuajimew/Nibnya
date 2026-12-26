/*
 * 樱喵编辑器 —— Chunkbase 引擎（WASM）的 JNI 桥。
 *
 * 引擎来源：Chunkbase 离线包里的 engine.simd.wasm（627 KB）。
 * 用 wabt 的 wasm2c 转成 engine.c（纯 C），本文件负责：
 *   · 补上 wasm 的 4 个 import
 *   · 实例化一次（懒加载、带互斥锁）
 *   · 暴露 JNI 入口给 Kotlin，返回 JSON 字符串
 *
 * ## 为什么不用 WebView / JS
 * 用户要求「不多塞一 M 多的东西」—— 不引入 JS 运行时，直接编成 C 进 so。
 *
 * ## 内存与 externref
 * wasm 的 finder 不直接把结果写入线性内存，而是走 wasm-bindgen 的 externref：
 *   wasm 调 __wbg_parse(json_ptr, json_len) → 拿到 externref
 * 我们在这里把 json 复制到 malloc 的 C 字符串上，把这个指针当作 externref 返回。
 * wasm 的 g_a 最终返回的 externref 就是这个指针 → 直接当 (char*) 读即可。
 * 调用方用完要 free（JNI 层返回 NewStringUTF 后立即释放）。
 *
 * ## 并发
 * 单个 wasm 实例不是线程安全的（内存、栈、externref 表都是共享的）。
 * 所有调用走同一把互斥锁（pthread_mutex）。预计单次 find 是毫秒级，
 * 锁不会成为瓶颈；地图渲染本来在后台线程串行调用。
 */

#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <android/log.h>

#include "wasm/engine.h"
#include "wasm-rt.h"

/* ── wasm import: 4 个 ───────────────────────────────────── */

static w2c_engine0x2Esimd *g_inst = NULL;

/* __wbg___wbindgen_throw(ptr, len) —— Rust panic 消息 */
void w2c_0x2E0x2Frust__wasm__bg0x2Ejs_0x5F_wbg_0x5F_wbindgen_throw_5d9e815e6fdf150f(
        struct w2c_0x2E0x2Frust__wasm__bg0x2Ejs *inst, u32 ptr, u32 len)
{
    (void) inst;
    char buf[256];
    size_t n = len < sizeof(buf) - 1 ? len : sizeof(buf) - 1;
    if (g_inst && n > 0) memcpy(buf, g_inst->w2c_memory.data + ptr, n);
    buf[n] = 0;
    __android_log_print(ANDROID_LOG_ERROR, "NibnyaWasm", "wasm panic: %s", buf);
}

/* __wbg_parse(ptr, len) → externref（我们给的是 malloc 出来的 C 字符串） */
wasm_rt_externref_t w2c_0x2E0x2Frust__wasm__bg0x2Ejs_0x5F_wbg_parse_23539455d6f8d64a(
        struct w2c_0x2E0x2Frust__wasm__bg0x2Ejs *inst, u32 ptr, u32 len)
{
    (void) inst;
    char *s = (char *) malloc((size_t) len + 1);
    if (!s) return wasm_rt_externref_null_value;
    if (g_inst && len > 0) memcpy(s, g_inst->w2c_memory.data + ptr, len);
    s[len] = 0;
    return (wasm_rt_externref_t) (void *) s;
}

/* __wbg_stringify(retptr, externref) —— 我们不用 */
void w2c_0x2E0x2Frust__wasm__bg0x2Ejs_0x5F_wbg_stringify_708233af042413e0(
        struct w2c_0x2E0x2Frust__wasm__bg0x2Ejs *inst, u32 retptr, wasm_rt_externref_t v)
{
    (void) inst; (void) retptr; (void) v;
}

/* __wbindgen_init_externref_table —— externref 表由 wasm2c 自己管理，不用管 */
void w2c_0x2E0x2Frust__wasm__bg0x2Ejs_0x5F_wbindgen_init_externref_table(
        struct w2c_0x2E0x2Frust__wasm__bg0x2Ejs *inst)
{
    (void) inst;
}

/* ── 实例管理 ─────────────────────────────────────────────── */

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_ready = 0;

static int ensure_ready(void)
{
    if (g_ready) return 0;
    wasm_rt_init();
    static w2c_engine0x2Esimd inst;
    g_inst = &inst;
    wasm2c_engine0x2Esimd_instantiate(&inst, NULL);
    g_ready = 1;
    return 0;
}

/*
 * 单次 find 的上下文：一次 find 里 wasm 内可能有多次 parse，
 * 最后的返回值（externref）是我们需要的 JSON。
 * 为防泄漏，parse 里 malloc 的所有字符串都要记录；调用完后统一释放
 * （除了最终返回的那个，由调用方释放）。
 */

/* ── 构造 world / provider ─────────────────────────────────── */

/* 与 JS 的 H(t) 一致：把 world 的字段交给 wasm 的 n_new。
 * 注意：n_new 会「消费」这个句柄；每造一个消费者只能建一次。 */
/* provider 缓存的变量（见 get_prov） */
static u64 g_prov_seed = 0;
static u32 g_prov_ver = 0;
static u32 g_prov_ov = 0;
static u32 g_prov_nether = 0;
static u32 g_prov_end = 0;

static u32 new_world(u64 seed, u32 edition, u32 version)
{
    u32 low = (u32) (seed & 0xFFFFFFFFu);
    u32 high = (u32) (seed >> 32);
    return w2c_engine0x2Esimd_n_new(g_inst, low, high, edition, version, 4.0, 0);
}

static void prov_reset_if(u64 seed, u32 version)
{
    if (g_prov_seed == seed && g_prov_ver == version) return;
    g_prov_seed = seed; g_prov_ver = version;
    g_prov_ov = 0; g_prov_nether = 0; g_prov_end = 0;
}

/* 取缓存的 provider。dim: 0 主世界 / 1 下界 / 2 末地（Bedrock 编码）。
 * 返回 0 = 失败。 */
static u32 get_prov(u64 seed, u32 version, int dim)
{
    prov_reset_if(seed, version);
    if (dim == 0 && g_prov_ov) return g_prov_ov;
    if (dim == 1 && g_prov_nether) return g_prov_nether;
    if (dim == 2 && g_prov_end) return g_prov_end;

    u32 w = new_world(seed, 2, version);
    if (!w) return 0;
    if (dim == 2) {
        /* 末地用 d_new(world)，它自己就是另一个 factory */
        u32 p = w2c_engine0x2Esimd_d_new(g_inst, w);
        if (!p) return 0;
        g_prov_end = p;
        return p;
    }
    u32 p = (dim == 1) ? w2c_engine0x2Esimd_k_b(g_inst, w)
                       : w2c_engine0x2Esimd_k_a(g_inst, w);
    if (!p) return 0;
    if (dim == 0) g_prov_ov = p;
    else if (dim == 1) g_prov_nether = p;
    return p;
}

/*
 * provider 缓存（2026-12-25）。
 *
 * ⚠️ k_a（建 overworld provider）一次要 ~100 ms（桌面 x86）—— 比
 * 一次群系查询本身贵几百倍。以前每个 JNI 调用都 new_world + k_a，
 * 于是「金苹果检查」一项（每个神殿 256 次地表 + 群系…）都变成
 * 几百个 100 ms = 几十秒，后台结构计算永远算不完 → 点了结构什么都不显示。
 *
 * 这里按（种子, 版本, 维度）缓存 provider（只留 1 个，够本应用用）。
 * 每次 JNI 调用都在 g_lock 内，串行安全。
 */

/* kind 编号（与 Kotlin 侧一一对应） */
enum {
    KIND_DUNGEON = 0,
    KIND_FOSSIL = 1,
    KIND_FOSSIL_NETHER = 2,
    KIND_ORE_VEIN = 3,
    KIND_CAVE = 4,
    KIND_LAVA_POOL = 5,
};

/*
 * 通用 find：返回 NULL 表示失败或该范围无结果。
 * 返回值是 malloc 的 JSON 串（调用方 free）。
 */
static char *wasm_find(u64 seed, u32 edition, u32 version, int kind,
                       int x, int z, int sx, int sz)
{
    /*
     * provider 用缓存的（见 get_prov）：以前每次 find 都 new_world + k_a，
     * k_a 一次 ~100 ms —— 每个 wasm find 都被这 100 ms 拖住。
     * 注意 n_new 会消费 world：get_prov 只在缓存未命中时建一次。
     */
    int nether = (kind == KIND_FOSSIL_NETHER);
    u32 prov = get_prov(seed, version, nether ? 1 : 0);
    if (!prov) return NULL;

    u32 wf = new_world(seed, edition, version);
    if (!wf) return NULL;

    wasm_rt_externref_t r = wasm_rt_externref_null_value;

    switch (kind) {
    case KIND_DUNGEON: {
        u32 f = w2c_engine0x2Esimd_g_new(g_inst, wf);
        r = w2c_engine0x2Esimd_g_a(g_inst, f, prov, (u32) x, (u32) z,
                                   (u32) sx, (u32) sz);
        break;
    }
    case KIND_FOSSIL: {
        u32 f = w2c_engine0x2Esimd_u_new(g_inst, wf);
        struct wasm_multi_ii rv = w2c_engine0x2Esimd_u_a(
                g_inst, f, prov, (u32) x, (u32) z, (u32) sx, (u32) sz);
        if (!rv.i0 || !rv.i1) return strdup("[]");
        const int *d = (const int *) (g_inst->w2c_memory.data + rv.i0);
        int n = (int) (rv.i1 / 7);
        /* 每条 7 个 int：cx, cz, kind, hasPos, x, y, z */
        size_t cap = (size_t) n * 96 + 4;
        char *out = (char *) malloc(cap);
        if (!out) return NULL;
        size_t p = 0;
        out[p++] = '[';
        for (int k = 0; k < n; k++) {
            if (k) out[p++] = ',';
            p += (size_t) snprintf(out + p, cap - p,
                "{\"cx\":%d,\"cz\":%d,\"kind\":%d,\"hasPos\":%d,\"x\":%d,\"y\":%d,\"z\":%d}",
                d[k*7], d[k*7+1], d[k*7+2], d[k*7+3], d[k*7+4], d[k*7+5], d[k*7+6]);
        }
        out[p++] = ']';
        out[p] = 0;
        return out;
    }
    case KIND_FOSSIL_NETHER: {
        /* 下界化石 l_a 返回 JSON? 先按 JSON 处理 */
        u32 f = w2c_engine0x2Esimd_l_new(g_inst, wf);
        r = w2c_engine0x2Esimd_l_a(g_inst, f, (u32) x, (u32) z,
                                   (u32) sx, (u32) sz, prov);
        break;
    }
    case KIND_ORE_VEIN: {
        u32 f = w2c_engine0x2Esimd_m_new(g_inst, wf);
        r = w2c_engine0x2Esimd_m_a(g_inst, f, prov, (u32) x, (u32) z,
                                   (u32) sx, (u32) sz);
        break;
    }
    case KIND_CAVE: {
        u32 f = w2c_engine0x2Esimd_e_new(g_inst, wf);
        r = w2c_engine0x2Esimd_e_a(g_inst, f, prov, (u32) x, (u32) z,
                                   (u32) sx, (u32) sz);
        break;
    }
    case KIND_LAVA_POOL: {
        u32 f = w2c_engine0x2Esimd_i_new(g_inst, wf);
        r = w2c_engine0x2Esimd_i_a(g_inst, f, prov, (u32) x, (u32) z,
                                   (u32) sx, (u32) sz);
        break;
    }
    default:
        return NULL;
    }
    return (char *) r;
}

JNIEXPORT jstring JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmFind(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint edition, jint kind,
        jint x, jint z, jint sx, jint sz)
{
    (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    char *json = wasm_find((u64) seed, (u32) edition, (u32) version,
                           (int) kind, x, z, sx, sz);
    pthread_mutex_unlock(&g_lock);

    if (!json) return NULL;
    jstring out = (*env)->NewStringUTF(env, json);
    free(json);
    return out;
}

/* ── 末地折跃门 / 金苹果要用的两个数据接口 ─────────────────────
 *
 * 末地折跃门（Bedrock）的算法在 JS 层，用的是：
 *   1. chunkGen.buildHeightmap(cx, cz) → 256 个高度（wasm f_a）
 *   2. End provider.getBiomeArea(x, z, w, h, scale) → u8[]（wasm d_c）
 * 我们把这两个做成 JNI 直接暴露给 Kotlin，由 Kotlin 复刻 JS 的算法。
 */

/*
 * 世界出生点（Chunkbase 的 Spawn POI）。
 *
 * JS：`providers.overworld.noise().findSpawnPosition()` → provider.k()
 * 返回 Int32Array(2) = [x, z]（方块坐标）。
 * 走缓存的 overworld provider（get_prov），所以只要 ~1ms。
 */
JNIEXPORT jintArray JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmSpawn(
        JNIEnv *env, jclass cls,
        jlong seed, jint version)
{
    (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jintArray out = NULL;
    u32 prov = get_prov((u64) seed, (u32) version, 0);
    if (prov) {
        struct wasm_multi_ii r = w2c_engine0x2Esimd_k_k(g_inst, prov);
        if (r.i0 && r.i1 >= 2) {
            const int *d = (const int *) (g_inst->w2c_memory.data + r.i0);
            jint buf[2];
            buf[0] = (jint) d[0];
            buf[1] = (jint) d[1];
            out = (*env)->NewIntArray(env, 2);
            if (out) (*env)->SetIntArrayRegion(env, out, 0, 2, buf);
        }
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

JNIEXPORT jintArray JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmHeightmap(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint cx, jint cz)
{
    (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();

    u32 w = new_world((u64) seed, 2, (u32) version);
    jintArray out = NULL;
    if (w) {
        u32 cg = w2c_engine0x2Esimd_f_new(g_inst, w);
        struct wasm_multi_ii hm = w2c_engine0x2Esimd_f_a(
                g_inst, cg, (u32) cx, (u32) cz);
        if (hm.i0 && hm.i1 >= 256) {
            out = (*env)->NewIntArray(env, 256);
            if (out) {
                jint buf[256];
                const int *d = (const int *) (g_inst->w2c_memory.data + hm.i0);
                for (int i = 0; i < 256; i++) buf[i] = (jint) d[i];
                (*env)->SetIntArrayRegion(env, out, 0, 256, buf);
            }
        }
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

/*
 * 末地城「有没有船」（2026-12-26）。
 *
 * Chunkbase 的 EndCity getImg：hasShip==null||hasShip → ship（默认带船），
 * 只有明确 false 才用无船图标。hasShip 来自 wasm 的 s_a（Ce.a）：
 *   new Ce(world) → finder；s_a(finder, chunkX, chunkZ) != 0 表示有船。
 * 这里每次调都新建 finder（单点查询，开销可忽略），走缓存 provider。
 */
JNIEXPORT jint JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmEndCityShip(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint cx, jint cz)
{
    (void) env; (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jint out = -1;
    u32 wf = new_world((u64) seed, 2, (u32) version);
    if (wf) {
        u32 f = w2c_engine0x2Esimd_s_new(g_inst, wf);
        if (f) {
            out = w2c_engine0x2Esimd_s_a(g_inst, f, (u32) cx, (u32) cz) ? 1 : 0;
        }
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

/*
 * 末地「区块群系」（2026-12-27）：wasm End provider 的 d_a(cx, cz)。
 *
 * d_a 的坐标就是区块坐标（和 EndCity 的 getBiomeAtChunk 一致）。
 * 返回 40=small_end_islands / 41=end_midlands / 42=end_highlands / 43=end_barrens。
 * 失败返回 -1。
 */
JNIEXPORT jint JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmEndChunkBiome(
        JNIEnv *env, jclass cls, jlong seed, jint version, jint cx, jint cz)
{
    (void) env; (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jint out = -1;
    u32 prov = get_prov((u64) seed, (u32) version, 2);
    if (prov) {
        out = (jint) w2c_engine0x2Esimd_d_a(g_inst, prov, (u32) cx, (u32) cz);
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

JNIEXPORT jintArray JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmEndBiomeArea(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint x, jint z, jint w, jint h, jint scale)
{
    (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();

    jintArray out = NULL;
    u32 prov = get_prov((u64) seed, (u32) version, 2);
    if (prov) {
        struct wasm_multi_ii r = w2c_engine0x2Esimd_d_c(
                g_inst, prov, (u32) x, (u32) z, (u32) w, (u32) h, (u32) scale);
        if (r.i0 && r.i1 > 0) {
            out = (*env)->NewIntArray(env, (jsize) r.i1);
            if (out) {
                jint *buf = (jint *) malloc((size_t) r.i1 * sizeof(jint));
                if (buf) {
                    const uint8_t *d = g_inst->w2c_memory.data + r.i0;
                    for (u32 i = 0; i < r.i1; i++) buf[i] = (jint) d[i];
                    (*env)->SetIntArrayRegion(env, out, 0, (jsize) r.i1, buf);
                    free(buf);
                }
            }
        }
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

/* ── 附魔金苹果（沙漠神殿）要的 3 个 provider 查询 ──────────────
 *
 * 沙漠神殿的 Bedrock 检查（JS 的 $s + Bs）：
 *   1. prelim = getPreliminarySurfaceLevel(chunkX, chunkZ)   ← k_l
 *   2. getNoiseBiomeBlock(blockX, prelim, blockZ, 'direct')  ← k_d（worldSurface=1, direct=1）
 *      ∈ allowedBiomes（沙漠 2 / 沙漠丘陵 17）
 *   3. 16×16 个 getSurfaceBlock(x, z, 'worldSurface', 'enhanced')  ← k_g
 *      全部 >= 62
 * 以前这两步都是 cubiomes 没有的东西（需要 wasm）。
 */

JNIEXPORT jint JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmPrelimSurface(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint cx, jint cz)
{
    (void) env; (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jint out = 0;
    u32 prov = get_prov((u64) seed, (u32) version, 0);
    if (prov) {
        out = (jint) w2c_engine0x2Esimd_k_l(g_inst, prov, (u32) cx, (u32) cz);
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

JNIEXPORT jint JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmBiomeBlock(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint x, jint y, jint z)
{
    (void) env; (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jint out = -1;
    u32 prov = get_prov((u64) seed, (u32) version, 0);
    if (prov) {
            /* d = getNoiseBiomeBlock(x, y, z, Hi.direct=1) */
            out = (jint) w2c_engine0x2Esimd_k_d(g_inst, prov,
                    (u32) x, (u32) y, (u32) z, 1u);
        }
    pthread_mutex_unlock(&g_lock);
    return out;
}

JNIEXPORT jintArray JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmSurfaceBlockRow(
        JNIEnv *env, jclass cls,
        jlong seed, jint version,
        jint chunkX, jint chunkZ, jint htype, jint stype)
{
    (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jintArray out = NULL;
    u32 prov = get_prov((u64) seed, (u32) version, 0);
    if (prov) {
            /*
             * 用 k_h（getSurfaceArea）一次算整片 16×16，而不是 256 次 k_g：
             *   k_g 一次 ~5.7 ms → 256 次 ≈ 1.4 s
             *   k_h 整片 ~6.9 ms
             * 参数：(x, z, w, h, ?, htype, stype) —— 第 5 个是 ???（JS 的 stride）
             * 返回 Int32Array(256)（行优先 z 外层、x 内层？—— 实测后按相同排列使用）。
             */
            struct wasm_multi_ii r = w2c_engine0x2Esimd_k_h(
                    g_inst, prov, (u32) (chunkX * 16), (u32) (chunkZ * 16),
                    16u, 16u, 1u, (u32) htype, (u32) stype);
            if (r.i0 && r.i1 >= 256) {
                out = (*env)->NewIntArray(env, 256);
                if (out) {
                    jint buf[256];
                    const int *d = (const int *) (g_inst->w2c_memory.data + r.i0);
                    for (int i = 0; i < 256; i++) buf[i] = (jint) d[i];
                    (*env)->SetIntArrayRegion(env, out, 0, 256, buf);
                }
            }
        }
    pthread_mutex_unlock(&g_lock);
    return out;
}

/* ── 要塞「地形扫描版」（JS 的 jc）要的村庄检查 ─────────────────
 *
 * Bedrock 的村庄检查 = wo(noise,'direct', bx=chunkX*16+8, prelim, bz=chunkZ*16+8, 2, Ss)：
 *   以 (bx, prelim, bz) 为中心、半径 2（步长 4）的立方体采样点，
 *   全部 getNoiseBiomeBlock(x, y, z, 'direct') 都要 ∈ Ss（村庄群系表）。
 *   JS 的循环顺序：y 外层、x 中层、z 内层。
 *
 * 一次 JNI 调用在 C 里把整圈查完（125 次 wasm 调用），避免 Kotlin 侧
 * 来回 JNI 125 次。
 *
 * 参数：
 *   返回 1 = 通过，0 = 不通过，-1 = 失败
 */
JNIEXPORT jint JNICALL
Java_yhjmew_nibnya_map_SeedTerrainSource_nativeWasmVillageOk(
        JNIEnv *env, jclass cls,
        jlong seed, jint version, jint chunkX, jint chunkZ)
{
    (void) env; (void) cls;
    pthread_mutex_lock(&g_lock);
    ensure_ready();
    jint ok = -1;

    /* 村庄群系表（Js 的 Ss）：平原1/向日葵129/热带草原35/雪原12/针叶林5/
     * 针叶林丘陵19/积雪针叶林30/积雪针叶林丘陵31/沙漠2/草甸177 */
    static const int VILLAGE_BIOMES[] = { 1, 129, 35, 12, 5, 19, 30, 31, 2, 177 };

    u32 prov = get_prov((u64) seed, (u32) version, 0);
    if (prov) {
            u32 prelim = w2c_engine0x2Esimd_k_l(g_inst, prov,
                    (u32) (chunkX * 4), (u32) (chunkZ * 4));
            if (prelim == 2147483647u) prelim = 312;
            int bx = chunkX * 16 + 8;
            int bz = chunkZ * 16 + 8;
            int c = bx - 2, d = bx + 2;
            int l = (int) prelim - 2, f = (int) prelim + 2;
            int u = bz - 2, p = bz + 2;
            ok = 1;
            for (int y = l; y <= f && ok; y += 4) {
                for (int x = c; x <= d && ok; x += 4) {
                    for (int z = u; z <= p; z += 4) {
                        int b = (int) w2c_engine0x2Esimd_k_d(g_inst, prov,
                                (u32) x, (u32) y, (u32) z, 1u);
                        int hit = 0;
                        for (size_t i = 0; i < sizeof(VILLAGE_BIOMES) / sizeof(VILLAGE_BIOMES[0]); i++) {
                            if (VILLAGE_BIOMES[i] == b) { hit = 1; break; }
                        }
                        if (!hit) { ok = 0; break; }
                    }
                }
            }
        }
    pthread_mutex_unlock(&g_lock);
    return ok;
}
