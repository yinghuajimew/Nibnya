package yhjmew.nibnya.map

import android.graphics.Bitmap
import android.util.Log
import yhjmew.nibnya.util.AppLogger
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 种子地形层 —— 用世界种子推演群系，**任何地方都有内容**。
 *
 * ## 为什么需要它
 * [SaveTiles] 只能画出**玩家去过**的区块。刚打开一个存档时，
 * 除了出生点周围几块，其余全是黑的 —— 用户根本不知道世界长什么样。
 * 这一层补上「没导入存档也能看见大致轮廓」。
 *
 * ## 两层怎么配合
 * ```
 * 底层  SeedTerrainSource（本类）  永远有内容，颜色 = 群系色
 * 上层  SaveTiles                  缺失区块保持透明
 * ```
 * [MapView] 先画底层再画上层，所以已探索区域被真实地表盖住，
 * 未探索区域露出群系色。两层采样档位可以不同（各自独立瓦片网格）。
 *
 * ## 引擎
 * cubiomes（MIT，© Cubitect）经 JNI 调用，见 `cpp/nibnya_seed.c`。
 * 产物 so 名固定为 `libnibnya.so`。
 *
 * ## 线程
 * 与 [SaveTiles] 同构：`get`/`key` 在 UI 线程，`request` 投递到线程池。
 * 两块瓦片可以并行 —— JNI 侧是纯函数，没有共享状态。
 */
class SeedTerrainSource(
    /** 世界种子。负数也要能正确处理，所以用 Long。 */
    private val seed: Long,
    /** 版本档位，见 [MC_LEVEL] 的说明。由 [fromVersionString] 算出。 */
    private val mcLevel: Int,
    /** 维度：0 主世界，-1 下界，1 末地。 */
    private val dimension: Int,
) : TileSource {

    /** 公开的种子访问器（结构层要用，2026-12-23）。 */
    val worldSeed: Long get() = seed

    companion object {
        private const val TAG = "SeedTerrain"

        /** 一块瓦片的采样点数。与 [SaveTiles.CELLS] 保持一致，便于叠加。 */
        private const val CELLS = 128

        /**
         * 缓存上限。一块瓦片 128×128×4 字节 = 64 KB。
         *
         * ⚠️ 2027-01-02 从 64 提到 192：
         * 视口 + PREFETCH_MARGIN_PX 需要的瓦片数在最坏情况下是
         * 8×11 ≈ 88 块（瓦片最小显示 192px）。64 块的 LRU 装不下
         * 「当前要的全部瓦片」→ 刚生成的瓦片马上被挤掉、下一帧又
         * 请求，永远转圈：用户截图里存档和种子预览都一直
         * 「加载 48/54」「49/54」闪烁，就是这里的缓存抖动。
         * 192 块约 12 MB，足够覆盖约 2 个视口的余量。
         */
        private const val CACHE_TILES = 192

        /**
         * 在途请求上限（2026-12-13）。
         *
         * ## 为什么必须限
         * 拖动时每隔几十毫秒换一个视口，每个视口要 21 块瓦片。
         * 原来 `inflight` 是个无上限的 Set，请求只是往里加 ——
         * 队列越积越长，两个线程永远追不上，而每一块积压的
         * 瓦片最终都要算出来（几十毫秒的 CPU + 64KB 内存）。
         *
         * 天玑 700 这类机器上拖一会儿就能积几百条，直接卡死。
         *
         * 现在超出的请求直接拒绝：反正用户已经拖走了，
         * 那块地方也不需要了 —— 视口停下后会重新请求。
         */
        /**
         * 在途请求上限（2027-01-02 从 48 提到 96）。
         * 视口+预取最坏约 88 块瓦片；48 时超出的请求会被丢弃、
         * 等前面的完成再由重绘补回来 —— 用户看到的「加载 48/54」
         * 长时间不动/反复就是这些被丢的尾块。96 可一次覆盖整个视口。
         */
        private const val MAX_INFLIGHT = 96

        /**
         * 版本档位 → cubiomes 的 MCVersion。
         *
         * 与 `nibnya_seed.c` 的 `map_mc()` **必须一致**。
         * 分开定义是因为 Kotlin 侧要打日志说明「你用的是哪一版地形」。
         *
         * 注意：cubiomes 最新只到 1.21，而新版存档可能是 1.26。
         * 超出范围时钳到最新 —— 宁可地形略有偏差也不能全黑。
         */
        private val MC_LEVEL_NAMES = arrayOf(
            "1.21+", "1.20", "1.19", "1.18", "1.17", "1.16"
        )

        /**
         * 从 `level.dat` 的 `InventoryVersion` 或
         * `lastOpenedWithVersion` 解析出档位。
         *
         * 输入形如 `"1.26.52"`、`"1.21.50"`。
         * 解析失败返回 0（= 最新的 1.21+ 档），这是最不会出错的选择：
         * 群系布局在各版本之间差异主要在 1.18 前后，
         * 取最新的总比取最老的好。
         */
        fun fromVersionString(version: String?): Int {
            if (version.isNullOrBlank()) return 0
            val parts = version.split('.')
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return 0
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: return 0

            // 1.x 的世界生成版本线：1.16 / 1.17 / 1.18 / 1.19 / 1.20 / 1.21+
            if (major != 1) return 0
            return when {
                minor >= 21 -> 0
                minor == 20 -> 1
                minor == 19 -> 2
                minor == 18 -> 3
                minor == 17 -> 4
                minor == 16 -> 5
                else -> 5   // 1.15 及更早：cubiomes 支持，但没必要细分
            }
        }

        fun mcName(level: Int): String =
            MC_LEVEL_NAMES.getOrNull(level) ?: MC_LEVEL_NAMES[0]

        /** so 是否加载成功。false 时整层降级为「不画」。 */
        var available: Boolean = false
            private set

        /** 日志级别：1=info 2=warn 3=error（与 C 侧约定） */
        private const val LVL_ERROR = 3

        /**
         * C 侧回调入口。
         *
         * ⚠️ 由 native 线程直接调用，可能在任意时刻进来。
         * 只做「打日志」，不要碰 UI、不要加锁、不要 throw。
         */
        @JvmStatic
        fun onNativeLog(level: Int, msg: String) {
            try {
                when {
                    level >= LVL_ERROR -> Log.e(TAG, msg)
                    level == 2 -> Log.w(TAG, msg)
                    else -> Log.i(TAG, msg)
                }
                // 只把 warn/error 进 AppLogger：info 是逐块统计，
                // 一秒几十条会把 500 条环形缓冲刷满，把真正的错误挤掉。
                if (level >= 2) {
                    AppLogger.warn(TAG, msg)
                }
            } catch (_: Throwable) {
                // 日志本身失败不能反过来引发崩溃
            }
        }

        /*
         * 这两个是 static native（C 侧第二个参数是 jclass）。
         * 声明必须带 @JvmStatic 且在 companion 里，否则 Kotlin 会把它们
         * 编译成实例方法，JNI 就找不到对应的 Java_yhjmew_..._nativeXxx。
         */
        @JvmStatic
        private external fun nativeInstallCrashHandler(path: String): Int

        @JvmStatic
        private external fun nativeStats(): LongArray?

        /**
         * 安装 native 崩溃捕获。
         *
         * Java 的 UncaughtExceptionHandler 抓不到 SIGSEGV —— 内核直接杀进程，
         * 一行 Java 都执行不到。所以必须在 native 里装信号处理器。
         *
         * @param path 崩溃日志绝对路径（App 私有目录，保证可写）
         * @return 0 成功；-1 so 未加载；-2 调用异常；其他见 C 侧
         */
        fun installNativeCrashHandler(path: String): Int {
            if (!available) return -1
            return try {
                nativeInstallCrashHandler(path)
            } catch (t: Throwable) {
                Log.w(TAG, "安装 native 崩溃捕获失败", t)
                -2
            }
        }

        /**
         * 调 Chunkbase 引擎（wasm2c 编进 so）做各种结构的 find。
         *
         * @param version Chunkbase 的 bedrockVersion 码（如 267000）
         * @param kind    0=地牢 1=化石 2=下界化石 3=矿脉 4=洞穴 5=岩浆池
         * @return JSON 字符串（由 wasm 侧原样给出）；失败返回 null
         *
         * 见 nibnya_wasm.c 的 [nativeWasmFind]。
         */
        fun wasmFind(
            seed: Long, version: Int, kind: Int,
            x: Int, z: Int, sizeX: Int, sizeZ: Int,
        ): String? {
            if (!available) return null
            return try {
                nativeWasmFind(seed, version, 2, kind, x, z, sizeX, sizeZ)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmFind 失败 kind=$kind", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmFind(
            seed: Long, version: Int, edition: Int, kind: Int,
            x: Int, z: Int, sizeX: Int, sizeZ: Int,
        ): String?

        /**
         * wasm 的 chunkGen.buildHeightmap(cx, cz) → 256 个高度（行优先）。
         *
         * 末地折跃门的算法（JS 层）要用它。失败返回 null。
         */
        fun wasmHeightmap(seed: Long, version: Int, cx: Int, cz: Int): IntArray? {
            if (!available) return null
            return try {
                nativeWasmHeightmap(seed, version, cx, cz)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmHeightmap 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmHeightmap(
            seed: Long, version: Int, cx: Int, cz: Int,
        ): IntArray?

        /**
         * wasm 的 End provider.getBiomeArea(x, z, w, h, scale) → 群系 id 数组。
         *
         * 末地折跃门要用它判断区块是不是末地高地（the_end）。
         */
        fun wasmEndBiomeArea(
            seed: Long, version: Int,
            x: Int, z: Int, w: Int, h: Int, scale: Int,
        ): IntArray? {
            if (!available) return null
            return try {
                nativeWasmEndBiomeArea(seed, version, x, z, w, h, scale)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmEndBiomeArea 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmEndBiomeArea(
            seed: Long, version: Int,
            x: Int, z: Int, w: Int, h: Int, scale: Int,
        ): IntArray?

        /**
         * 末地城所在区块有没有「船」（wasm s_a，2026-12-26）。
         * @return 1 有船 / 0 没船 / -1 失败
         */
        fun wasmEndCityShip(seed: Long, version: Int, cx: Int, cz: Int): Int {
            if (!available) return -1
            return try {
                nativeWasmEndCityShip(seed, version, cx, cz)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmEndCityShip 失败", t)
                -1
            }
        }

        @JvmStatic
        private external fun nativeWasmEndCityShip(
            seed: Long, version: Int, cx: Int, cz: Int,
        ): Int

        /**
         * 末地某区块群系（wasm d_a，2026-12-27）。
         * 40 small_end_islands / 41 end_midlands / 42 end_highlands /
         * 43 end_barrens / 9 the_end；失败 -1。
         */
        fun wasmEndChunkBiome(seed: Long, version: Int, cx: Int, cz: Int): Int {
            if (!available) return -1
            return try {
                nativeWasmEndChunkBiome(seed, version, cx, cz)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmEndChunkBiome 失败", t)
                -1
            }
        }

        @JvmStatic
        private external fun nativeWasmEndChunkBiome(
            seed: Long, version: Int, cx: Int, cz: Int,
        ): Int

        /**
         * 下界 noise provider 的 quart 群系（wasm k_c，2026-12-27）。
         * 用于堡垒遗迹的群系检查（Chunkbase 的 aa）。
         * 群系 id：8 nether_wastes / 170 soul_sand_valley /
         * 171 crimson_forest / 172 warped_forest / 173 basalt_deltas。
         * 失败返回 -1。
         */
        fun wasmNetherBiomeQuart(seed: Long, version: Int, x: Int, y: Int, z: Int): Int {
            if (!available) return -1
            return try {
                nativeWasmNetherBiomeQuart(seed, version, x, y, z)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmNetherBiomeQuart 失败", t)
                -1
            }
        }

        @JvmStatic
        private external fun nativeWasmNetherBiomeQuart(
            seed: Long, version: Int, x: Int, y: Int, z: Int,
        ): Int

        /**
         * 村庄细节（2026-12-28，Chunkbase 1.26.71 的 w_a）。
         *
         * 返回 IntArray(2)：[0] = 武器匠宝箱数（>0 即带武器匠宝箱）、
         * [1] = 建筑数（>=20 即 Large Village）。失败返回 null。
         *
         * @param typeIdx 0 plains / 1 desert / 2 savanna / 3 snowy / 4 taiga
         */
        fun wasmVillageCounts(
            seed: Long, version: Int, cx: Int, cz: Int, typeIdx: Int,
        ): IntArray? {
            if (!available) return null
            if (typeIdx < 0 || typeIdx > 4) return null
            return try {
                nativeWasmVillageCounts(seed, version, cx, cz, typeIdx)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmVillageCounts 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmVillageCounts(
            seed: Long, version: Int, cx: Int, cz: Int, typeIdx: Int,
        ): IntArray?

        /** 末地 5 个群系的 ARGB（与 cubiomes 调色板一致，2026-12-27）。 */
        private val END_COLORS = mapOf(
            9 to 0xFF8080FF.toInt(),    // the_end
            40 to 0xFF4B4BAB.toInt(),   // small_end_islands
            41 to 0xFFC9C959.toInt(),   // end_midlands
            42 to 0xFFB5B536.toInt(),   // end_highlands
            43 to 0xFF7070CC.toInt(),   // end_barrens
        )
        private const val END_NEUTRAL = 0xFF1B2A3A.toInt()

        /**
         * 种子层版本档位（0..5）→ Chunkbase bedrockVersion 码（wasm 用）。
         */
        fun wasmVersionCode(mcLevel: Int): Int = when (mcLevel) {
            1 -> 102000
            2 -> 101900
            3 -> 101800
            4 -> 101700
            5 -> 101600
            else -> 267000
        }

        /**
         * 末地底图渲染（2026-12-27）：走 wasm End provider d_c。
         *
         * cubiomes 的末地是 Java 的 end noise 近似：主岛（the_end）半径
         * 1024 方块、外圈是平滑噪声斑块。Bedrock 的 End provider 实测主岛
         * 半径只有 ~260 方块，外岛分布也不同 —— 这就是「主岛外圈形状
         * 不对」的来源。
         *
         * Chunkbase 的种子地图也是用这个 provider：step>=4 时直接
         * getBiomeArea(blockX, blockZ, cells, cells, step)（worker.js od）。
         *
         * @return 成功填好 out 返回 true；否则回退 cubiomes。
         */
        private fun renderEndWasm(
            seed: Long, version: Int, blockX: Int, blockZ: Int,
            cells: Int, bpc: Int, out: IntArray,
        ): Boolean {
            if (!available) return false
            /*
             * d_c 的坐标单位是 **quart（4 方块）**，每个格子 = scale 个 quart
             * （= 4*scale 方块）（2026-12-27 修）。Chunkbase 的 t_e 就是
             * getBiomeTileData(..., floor(blockX/4), floor(blockZ/4), 64, 64,
             * floor(blocksPerCell/4))。
             *
             * 之前直接把 blockX / bpc 传进去 → 整张末地偏了 4 倍、主岛
             * 半径只剩 1/4（用户看到直径 150~200 方块的"空心圈"）。
             */
            val area = wasmEndBiomeArea(
                seed, version, Math.floorDiv(blockX, 4), Math.floorDiv(blockZ, 4),
                cells, cells, bpc / 4,
            ) ?: return false
            if (area.size < cells * cells) return false
            for (i in 0 until cells * cells) {
                out[i] = END_COLORS[area[i]] ?: END_NEUTRAL
            }
            return true
        }


        /**
         * getPreliminarySurfaceLevel(x*4, z*4)（wasm k_l）。
         *
         * ⚠️ 参数是 **1:4 缩尺坐标**（区块坐标 ×4），不是区块坐标！
         * JS：`noise().getPreliminarySurfaceLevel(n*4, r*4)`。
         * 返回 2147483647 = sinkhole（调用方按 312 处理）。
         */
        fun wasmPrelimSurface(seed: Long, version: Int, cx: Int, cz: Int): Int {
            if (!available) return 24
            return try {
                nativeWasmPrelimSurface(seed, version, cx, cz)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmPrelimSurface 失败", t)
                24
            }
        }

        @JvmStatic
        private external fun nativeWasmPrelimSurface(
            seed: Long, version: Int, cx: Int, cz: Int,
        ): Int

        /**
         * 世界出生点（wasm k_k = findSpawnPosition，与 Chunkbase 的
         * Spawn POI 一致）。
         *
         * 比 cubiomes 的 estimateSpawn 更准 —— 就是游戏实际用的那个点。
         *
         * @return [x, z]（方块坐标）；失败返回 null
         */
        fun wasmSpawn(seed: Long, version: Int): IntArray? {
            if (!available) return null
            return try {
                nativeWasmSpawn(seed, version)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmSpawn 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmSpawn(seed: Long, version: Int): IntArray?

        /**
         * getNoiseBiomeBlock(x, y, z, 'direct')（wasm k_d）。
         */
        fun wasmBiomeBlock(seed: Long, version: Int, x: Int, y: Int, z: Int): Int {
            if (!available) return -1
            return try {
                nativeWasmBiomeBlock(seed, version, x, y, z)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmBiomeBlock 失败", t)
                -1
            }
        }

        /**
         * 立方体群系检查（2026-12-30，对应 Chunkbase 的 Co/wo）。
         *
         * 以 (x,y,z) 为中心、半径 radius 的立方体内每 4 格采样一次
         * getNoiseBiomeBlock(direct)，全部 ∈ allowed 时返回 true。
         * 走 C 侧循环，避免几千次 JNI 调用。
         */
        fun wasmBiomeCubeCheck(
            seed: Long, version: Int,
            x: Int, y: Int, z: Int, radius: Int, allowed: IntArray,
        ): Boolean {
            if (!available) return true
            return try {
                nativeWasmBiomeCubeCheck(seed, version, x, y, z, radius, allowed) == 1
            } catch (t: Throwable) {
                Log.w(TAG, "wasmBiomeCubeCheck 失败", t)
                true
            }
        }

        @JvmStatic
        private external fun nativeWasmBiomeCubeCheck(
            seed: Long, version: Int,
            x: Int, y: Int, z: Int, radius: Int, allowed: IntArray,
        ): Int

        @JvmStatic
        private external fun nativeWasmBiomeBlock(
            seed: Long, version: Int, x: Int, y: Int, z: Int,
        ): Int

        /**
         * 单个点的高度（2026-12-30，getSurfaceBlock）。
         *
         * htype: worldSurface=1 / oceanFloor=2 / caveDepth=3 / bottom=4 / depth0=5
         * stype: fastApproximate=1 / enhancedNoCaves=2 / enhanced=3 / topmostAccurate=4
         */
        fun wasmSurfaceBlock(
            seed: Long, version: Int, x: Int, z: Int, htype: Int, stype: Int,
        ): Int {
            if (!available) return 0
            return try {
                nativeWasmSurfaceBlock(seed, version, x, z, htype, stype)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmSurfaceBlock 失败", t)
                0
            }
        }

        @JvmStatic
        private external fun nativeWasmSurfaceBlock(
            seed: Long, version: Int, x: Int, z: Int, htype: Int, stype: Int,
        ): Int

        /**
         * 一个区块 16×16 的 getSurfaceBlock(x, z, htype, stype)。
         *
         * 2026-12-25：C 侧改用 k_h（getSurfaceArea）一次算整片
         * （256 次 k_g ≈ 1.4s → 1 次 k_h ≈ 10ms，输出排列与 k_g 逐点一致）。
         *
         * @param htype 1 = worldSurface；stype 3 = enhanced
         * @return 256 个高度（int，按 x 主序 z 次序：i*16+j），失败返回 null
         */
        fun wasmSurfaceBlockRow(
            seed: Long, version: Int, chunkX: Int, chunkZ: Int, htype: Int, stype: Int,
        ): IntArray? {
            if (!available) return null
            return try {
                nativeWasmSurfaceBlockRow(seed, version, chunkX, chunkZ, htype, stype)
            } catch (t: Throwable) {
                Log.w(TAG, "wasmSurfaceBlockRow 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmSurfaceBlockRow(
            seed: Long, version: Int, chunkX: Int, chunkZ: Int, htype: Int, stype: Int,
        ): IntArray?

        /**
         * Bedrock 的「村庄检查」（JS 的 wo，半径 2、村庄群系表 Ss）。
         *
         * 要塞的地形扫描版（jc）用它判定某个区块有没有村庄。
         *
         * @return true 通过，false 不通过，null 失败
         */
        fun wasmVillageOk(seed: Long, version: Int, chunkX: Int, chunkZ: Int): Boolean? {
            if (!available) return null
            return try {
                when (nativeWasmVillageOk(seed, version, chunkX, chunkZ)) {
                    1 -> true
                    0 -> false
                    else -> null
                }
            } catch (t: Throwable) {
                Log.w(TAG, "wasmVillageOk 失败", t)
                null
            }
        }

        @JvmStatic
        private external fun nativeWasmVillageOk(
            seed: Long, version: Int, chunkX: Int, chunkZ: Int,
        ): Int

        /** native 统计：{成功瓦片数, 失败瓦片数, 累计毫秒}。失败返回 null。 */
        fun stats(): LongArray? {
            if (!available) return null
            return try {
                nativeStats()
            } catch (_: Throwable) {
                null
            }
        }

        init {
            available = try {
                System.loadLibrary("nibnya")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "libnibnya.so 加载失败，种子层禁用", t)
                false
            }
        }
    }

    // ── JNI（方法名必须与 nibnya_seed.c 的 Java_yhjmew_nibnya_map_SeedTerrainSource_* 对应）──

    /**
     * 生成一块瓦片。
     *
     * @param out 长度 >= cells*cells 的 ARGB 缓冲，由 C 侧直接填色
     * @return 0 成功；负数见 `nibnya_seed.c` 的注释
     */
    private external fun nativeTile(
        seed: Long, mcLevel: Int, dim: Int,
        blockX: Int, blockZ: Int, cells: Int, blocksPerCell: Int,
        out: IntArray,
    ): Int

    /**
     * 批量取群系 ID（2026-12-12）。
     *
     * 一次调用算整片，复用同一个 Generator。
     *
     * ⚠️ 不要逐点调用 [biomeAt]：那个每点都要重建整套噪声生成器，
     * 一片 128×128 就是 16384 次重建，实测两秒以上。
     *
     * @param blockX/blockZ 左上角方块坐标
     * @param cells 每边采样点数
     * @param blocksPerCell 每格方块数（只支持 1/4/16/64/256）
     * @return 群系 ID 数组（长度 cells*cells，行优先）；失败返回 null
     */
    fun biomeGrid(
        blockX: Int,
        blockZ: Int,
        cells: Int,
        blocksPerCell: Int,
    ): IntArray? {
        if (!available) return null
        val out = IntArray(cells * cells)
        val rc = try {
            nativeBiomeGrid(
                seed, mcLevel, dimensionOverride,
                blockX, blockZ, cells, blocksPerCell, out,
            )
        } catch (_: Throwable) {
            -1
        }
        return if (rc == 0) out else null
    }

    /** 单点群系 ID；只用于长按读数这类低频查询。 */
    fun biomeAt(blockX: Int, blockZ: Int): Int {
        if (!available) return -1
        return try {
            nativeBiomeAt(seed, mcLevel, dimensionOverride, blockX, blockZ)
        } catch (_: Throwable) {
            -1
        }
    }

    private external fun nativeBiomeGrid(
        seed: Long, mcLevel: Int, dim: Int,
        blockX: Int, blockZ: Int, cells: Int, blocksPerCell: Int,
        out: IntArray,
    ): Int

    private external fun nativeBiomeAt(
        seed: Long, mcLevel: Int, dim: Int, blockX: Int, blockZ: Int,
    ): Int

    private external fun nativeSpawn(seed: Long, mcLevel: Int): IntArray?

    /*
     * 以下两个是 static —— 由 C 侧用 CallStaticVoidMethod 调用，
     * 不依赖具体实例（崩溃可能发生在任何一块瓦片上）。
     */


    // ── C → Java 的日志桥 ──

    /** 错误码 → 用户能看懂的原因。 */
    private fun describeRc(rc: Int): String = when (rc) {
        0 -> "成功"
        -1 -> "参数非法"
        -2 -> "版本档位不支持"
        -3 -> "内存不足"
        -4 -> "缓存尺寸计算失败"
        -5 -> "群系生成失败"
        -6 -> "JNI 数组访问失败"
        -7 -> "维度非法"
        else -> "未知错误 $rc"
    }

    // ── 状态 ──

    private val lock = Any()
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "seed-tile").apply { isDaemon = true }
    }

    /** 已完成瓦片。用 LRU 是因为远景底图很少回头再看。 */
    private val cache: MutableMap<String, Bitmap> =
        Collections.synchronizedMap(object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
                size > CACHE_TILES
        })

    /** 正在生成中的键，避免同一块瓦片重复排队。 */
    private val inflight = HashSet<String>()

    /**
     * 暂停生成（拖动/缩放期间）。
     *
     * 已经在跑的那几块没法中断，但它们跑完也就结束了。
     */
    @Volatile
    var paused: Boolean = false

    /** 视图当前需要的瓦片。生成完发现不在集合里就直接丢弃。 */
    @Volatile
    private var wanted: Set<String> = emptySet()

    @Volatile
    private var invalidation: (() -> Unit)? = null

    @Volatile
    private var generation = 0

    @Volatile
    private var dimensionOverride: Int = dimension

    // ── TileSource ──

    override fun tileCells(): Int = CELLS

    /**
     * 把视图档位映射到 cubiomes 接受的值。
     *
     * ## 为什么需要映射
     *
     * 视图用 2 的幂（1/2/4/8/16/32/64/128/256），相邻只差 2 倍，
     * 缩放时采样点尺寸平滑。但 **cubiomes 只接受 1/4/16/64/256**
     * （`generator.c` 里按 4 的幂查层叠表），传 2/8/32/128 会算错甚至除零。
     *
     * ## 为什么向上取整
     *
     * `2 → 4`、`8 → 16`、`32 → 64`、`128 → 256`。
     * 取更粗的那一档意味着**采样点变稀、瓦片覆盖变大**：
     * 请求 2 档时按 4 档生成，画面比期望粗一点，但**内容完整**。
     *
     * 如果向下取整（`2 → 1`），覆盖范围会小一半 ——
     * 一块瓦片只画出应有面积的 1/4，边缘露白，看起来像缺图。
     * 宁可粗，不可缺。
     *
     * ## 为什么下限是 4 而不是 1
     *
     * 这层是远景底图。1 方块/采样点时点数会翻 16 倍，
     * 生成明显变慢，而这个缩放级别下存档层已经盖在上面，
     * 种子层根本看不见。存档层（[SaveTiles]）才需要 1 档。
     */
    override fun blocksPerCell(scale: Int): Int {
        val s = scale.coerceIn(1, 256)
        return when {
            s <= 4 -> 4      // 1、2 → 4
            s <= 16 -> 16    // 8 → 16
            s <= 64 -> 64    // 32 → 64
            else -> 256      // 128、256 → 256
        }
    }

    /**
     * 缓存键用**实际采样档位**而不是视图传来的 scale。
     *
     * [blocksPerCell] 会把 1 钳成 4，所以 scale=1 和 scale=4 生成的是
     * 完全相同的瓦片。若键里用 scale，同一块地形会被算两遍、占两份内存。
     */
    override fun key(scale: Int, tileX: Int, tileZ: Int): String =
        "$generation/$dimensionOverride/seed/${blocksPerCell(scale)}/$tileX/$tileZ"

    override fun get(scale: Int, tileX: Int, tileZ: Int): Bitmap? =
        cache[key(scale, tileX, tileZ)]

    override fun isReady(): Boolean = available

    override fun generationId(): Int = generation

    override fun setInvalidation(callback: (() -> Unit)?) {
        invalidation = callback
    }

    override fun setWanted(keys: Collection<String>) {
        wanted = keys.toHashSet()

        /*
         * 把不再需要的请求从在途队列里踢掉（2026-12-13）。
         *
         * 拖动时视口一换，上一批请求就白算了。留着它们只会
         * 占着两个线程做无用功，让新视口迟迟出不来。
         *
         * ⚠️ 只是移出集合，已经在跑的那一块没法中断 ——
         * 它跑完发现 key 不在 wanted 里，结果直接丢弃。
         * 这一点在 render 后的判断里已经处理了。
         */
        synchronized(lock) {
            if (inflight.size > MAX_INFLIGHT) {
                val keep = keys.toHashSet()
                inflight.retainAll(keep)
            }
        }
    }

    override fun hasAnyData(): Boolean = available

    override fun request(scale: Int, tileX: Int, tileZ: Int) {
        if (!available) return
        /*
         * 拖动/缩放期间不生成（2026-12-13）。
         *
         * 用户滑得快的时候，画面上那些瓦片根本来不及看清就被
         * 下一帧盖掉了。为它们烧 CPU 是纯浪费，而且会让积压
         * 越来越严重（用户反馈疯狂拖拽时系统开始杀后台应用）。
         *
         * 停下 200ms 后 MapView 会 invalidate，届时重新请求即可。
         */
        if (paused) return
        val k = key(scale, tileX, tileZ)
        if (cache.containsKey(k)) return
        synchronized(lock) {
            if (inflight.size >= MAX_INFLIGHT) return   // 队列已满：直接丢弃
            if (!inflight.add(k)) return
        }

        val gen = generation
        val dim = dimensionOverride
        val bpc = blocksPerCell(scale)

        pool.execute {
            /*
             * ⚠️ inflight 的移除必须在 finally 里。
             *
             * 原先是「成功分支删一次、catch 分支删一次」，但中间有个
             * `if (gen != generation) return@execute` —— 换世界/切维度时
             * 从那里返回，**两个分支都没走到**，这个键就永久留在 inflight
             * 里了。之后同名的瓦片再也不会被请求（`inflight.add` 返回 false），
             * 表现为「那块区域永远是空的，怎么滑都不出现」。
             */
            try {
                val bmp = render(scale, tileX, tileZ, bpc, dim)

                // 换世界了 → 这块钱作废（Bitmap 也要回收，否则泄漏 native 内存）
                if (gen != generation) {
                    bmp?.recycle()
                    return@execute
                }

                if (bmp != null) {
                    cache[k] = bmp
                }
                if (wanted.contains(k)) invalidation?.invoke()
            } catch (t: Throwable) {
                // 这里只能抓到 Java 异常；native 崩溃由信号处理器负责
                Log.w(TAG, "渲染失败 $k", t)
                AppLogger.warn(TAG, "渲染失败 $k: ${t.message}")
            } finally {
                synchronized(lock) { inflight.remove(k) }
            }
        }
    }

    // ── 渲染 ──

    /**
     * 真正干活的地方。返回 null 表示这块瓦片没有任何内容（全空）。
     */
    private fun render(
        scale: Int, tileX: Int, tileZ: Int, bpc: Int, dim: Int,
    ): Bitmap? {
        /*
         * 自定义维度（dim 之外 0/1/2）：种子层算不出来（2026-12-18）。
         *
         * cubiomes 只认识主世界 / 下界 / 末地三种维度 —— native 那边
         * `bedrock_to_cubiomes_dim` 收到 3、4…… 会直接返回 ERR_BAD_DIM。
         * 与其每块瓦片都失败、还刷一大堆日志，不如在这里就返回 null：
         * 那个维度只有存档里的真实数据（没数据的地方就是空）。
         *
         * 不做「把自定义维度当主世界算」这种近似 —— 那会画出根本不存在
         * 的群系，比空白更误导。
         */
        if (dim != 0 && dim != 1 && dim != 2) return null

        val pixels = IntArray(CELLS * CELLS)

        // 瓦片左上角的方块坐标
        val blockX = tileX * CELLS * bpc
        val blockZ = tileZ * CELLS * bpc

        /*
         * 末地（dim==2）优先走 wasm End provider（2026-12-27）：
         * cubiomes 的末地是 Java 噪声近似，主岛 1024 方块；Bedrock 实测
         * 主岛只有 ~260 方块，外岛形状也不一样。wasm 失败再回退 cubiomes。
         */
        if (dim == 2 && renderEndWasm(
                seed, wasmVersionCode(mcLevel), blockX, blockZ, CELLS, bpc, pixels,
            )) {
            val bmp0 = Bitmap.createBitmap(CELLS, CELLS, Bitmap.Config.ARGB_8888)
            bmp0.setPixels(pixels, 0, CELLS, 0, 0, CELLS, CELLS)
            return bmp0
        }

        val rc = nativeTile(
            seed, mcLevel, dim,
            blockX, blockZ, CELLS, bpc,
            pixels,
        )
        if (rc != 0) {
            /*
             * 每个码单独处理，不要把「版本不支持」和「内存不足」混在一起。
             * 版本不支持是环境问题（打一次就够），其余是异常（要能追）。
             */
            when (rc) {
                -2 -> if (!warnedVersion) {
                    warnedVersion = true
                    val msg = "cubiomes 不支持版本档位 $mcLevel（${mcName(mcLevel)}），种子层停用"
                    Log.w(TAG, msg)
                    AppLogger.warn(TAG, msg)
                }
                -3 -> Log.w(TAG, "瓦片内存不足（cells=$CELLS bpc=$bpc）")
                else -> Log.w(TAG, "nativeTile 失败 rc=$rc: ${describeRc(rc)}")
            }
            return null
        }

        val bmp = Bitmap.createBitmap(CELLS, CELLS, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, CELLS, 0, 0, CELLS, CELLS)
        return bmp
    }

    @Volatile
    private var warnedVersion = false

    // ── 生命周期 ──

    /**
     * 切维度。
     *
     * ## 为什么**不**作废旧瓦片
     *
     * [key] 的构成是 `generation/dim/seed/bpc/tx/tz` —— 维度本来就是
     * 键的一部分。不同维度的瓦片互不冲突，不需要作废。
     *
     * 早先这里调 bumpGeneration()：generation++ 让全部旧键失效，
     * 再加上 cache.clear() 只丢引用不 recycle，来回切主世界/下界/末地
     * 十几次就把几十 MB 原生位图堆在 GC 里，最后 OOM 连系统一起崩
     * （用户 2026-11-28 反馈）。
     *
     * 现在只记下维度，各维度的图在 LRU 里共存，来回切是秒开的。
     */
    fun setDimension(dim: Int) {
        dimensionOverride = dim
    }

    private fun bumpGeneration() {
        generation++
        clearCache()
        synchronized(lock) { inflight.clear() }
    }

    /** 清缓存并**显式回收**位图，别等 GC。 */
    private fun clearCache() {
        val snapshot = ArrayList<Bitmap>()
        synchronized(cache) {
            snapshot.addAll(cache.values)
            cache.clear()
        }
        for (b in snapshot) {
            if (!b.isRecycled) b.recycle()
        }
    }

    /** 世界种子变化（换存档）—— 由调用方新建实例，这里只做收尾。 */
    fun shutdown() {
        pool.shutdownNow()
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        clearCache()
        synchronized(lock) { inflight.clear() }
    }

    /** 世界出生点（主世界）。失败返回 null。 */
    fun spawnPoint(): Pair<Int, Int>? {
        if (!available) return null
        val arr = nativeSpawn(seed, mcLevel) ?: return null
        if (arr.size < 2) return null
        return Pair(arr[0], arr[1])
    }
}
