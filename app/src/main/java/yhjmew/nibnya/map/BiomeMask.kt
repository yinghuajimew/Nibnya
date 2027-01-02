package yhjmew.nibnya.map

import android.graphics.Bitmap
import yhjmew.nibnya.db.LevelDb
import kotlin.math.max

/**
 * 群系高亮遮罩（2026-12-13 优化）。
 *
 * ## 它是什么
 * 按当前视口算一张位图：**选中的群系透明，其余压灰**，群系未知的地方
 * 不盖。绘制端一行 `drawBitmap` 贴回世界坐标即可。
 *
 * 它不参与地图的瓦片管线 —— 没有请求队列、没有缓存键、没有版本号。
 *
 * ## 性能设计（改动前先读）
 * 一次 build 要做三件事，成本差别很大：
 *   1. **整片种子推演**（JNI，几十毫秒）→ 用 [gridCache] 复用
 *   2. **读存档区块**（LevelDB，每块几毫秒）→ 用 [chunks] 缓存
 *   3. **逐点采样**（9 万次）→ 先把区块摊到局部表里，采样时零加锁
 *
 * 第 3 步原来每点都要 `synchronized(chunks)`，9 万次锁操作比真正的
 * 计算还慢。现在按区块预取一次，采样循环里只做数组下标。
 */
class BiomeMask(
    /** null = 纯种子预览（不开存档库），只用 seedSource 推演群系。 */
    private val db: LevelDb?,
) {

    companion object {
        /**
         * 每个采样点覆盖多少屏幕像素。
         *
         * 2 表示遮罩分辨率是屏幕的一半。群系边界本来就是一格 4 方块以上
         * 的量级，再细没有意义，只会让耗时翻倍。
         */
        const val SAMPLE_STEP = 2

        /** 区块群系缓存上限。每条约 1 KB。 */
        private const val MAX_CHUNKS = 4096

        /** 「这个区块没有群系数据」的哨兵，避免反复读库。 */
        private val EMPTY = IntArray(256) { -1 }
    }

    private val reader = db?.let { ChunkReader(it) }

    /** 种子推演源；null = 只用存档数据。 */
    @Volatile
    var seedSource: SeedTerrainSource? = null

    @Volatile
    var dim: Int = 0

    /** 当前选中的群系；null / 空 = 不高亮（build 返回 null）。 */
    @Volatile
    private var highlight: Set<Int>? = null

    /** 遮罩浓度，0..255。用户可调。 */
    @Volatile
    var alpha: Int = 0x8C

    /** 区块群系缓存：区块坐标 → 256 列 id（或 [EMPTY]）。 */
    private val chunks = object : LinkedHashMap<Long, IntArray>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray>?) =
            size > MAX_CHUNKS
    }

    /**
     * 种子推演的整片结果缓存。
     *
     * 筛选变化时不需要重算推演 —— 只有视口/缩放变了才需要。
     * 这是「调一下遮罩浓度就卡一下」的主要来源。
     */
    private var gridCache: IntArray? = null
    private var gridKey: String = ""

    /** 最近一次生成的遮罩对应的左上角方块坐标与缩放。 */
    @Volatile
    var originX: Int = 0
        private set

    @Volatile
    var originZ: Int = 0
        private set

    /** 一个遮罩像素代表多少方块。 */
    @Volatile
    var blocksPerPixel: Float = 0f
        private set

    /**
     * 群系筛选是否「排除」（2026-12-20）。
     *
     * false（包含，默认）= 命中的群系**露出**，其余盖遮罩
     * true （排除）      = 命中的群系**被盖住**，其余露出
     */
    @Volatile
    private var exclude: Boolean = false

    fun setHighlight(ids: Set<Int>?, excludeMode: Boolean = false) {
        highlight = if (ids.isNullOrEmpty()) null else ids
        exclude = excludeMode
    }

    fun highlightIds(): Set<Int>? = highlight

    /** 清空全部缓存（切维度 / 换世界）。 */
    @Synchronized
    fun clear() {
        synchronized(chunks) { chunks.clear() }
        gridCache = null
        gridKey = ""
    }

    /**
     * 生成一张覆盖指定区域的遮罩位图。
     *
     * 必须在后台线程调用 —— 会读库、会调 JNI。
     *
     * @return 遮罩位图；没有高亮或算不出任何群系时返回 null
     */
    fun build(
        centerX: Double,
        centerZ: Double,
        bpp: Float,
        w: Int,
        h: Int,
    ): Bitmap? {
        val hl = highlight ?: return null
        if (w <= 0 || h <= 0 || bpp <= 0f) return null

        val step = SAMPLE_STEP
        val cols = (w + step - 1) / step
        val rows = (h + step - 1) / step
        if (cols <= 0 || rows <= 0) return null

        val blockW = (w * bpp).toInt() + 1
        val blockH = (h * bpp).toInt() + 1
        val left = (centerX - w / 2.0 * bpp).toInt()
        val top = (centerZ - h / 2.0 * bpp).toInt()

        /* ── ① 整片推演（带缓存）── */
        val gridScale = pickScale(bpp * step)
        val gridN = maxOf(
            (blockW + gridScale - 1) / gridScale,
            (blockH + gridScale - 1) / gridScale,
        ).coerceAtMost(512)

        val gridKeyNow = "$dim:$gridScale:$left:$top:$gridN"
        val seedGrid: IntArray? = if (gridN <= 0) {
            null
        } else if (gridCache != null && gridKey == gridKeyNow) {
            gridCache
        } else {
            seedSource?.biomeGrid(left, top, gridN, gridScale)?.also {
                gridCache = it
                gridKey = gridKeyNow
            }
        }

        /*
         * ── ② 预取这一片涉及的区块 ──
         *
         * ⚠️ **缩小到一定程度就必须跳过这一步**（2026-12-13 修）。
         *
         * 一个区块 = 16 方块。遮罩一格覆盖 bpp*SAMPLE_STEP 方块，
         * 当它已经盖住整个区块时，逐区块读存档毫无意义 ——
         * 一格只会取一个样本点，看不出比区块更细的东西。
         *
         * 当初没加这个判断，1px=32 时要查 324 万个区块（每块 26 个
         * LevelDB 键），直接 OOM + 卡死系统。
         *
         * 阈值取 32 而不是 16：一格盖 2×2 个区块时，存档数据仍能带来
         * 明显的「真实探索边界」效果，再大就只剩噪点了。
         */
        val blocksPerCell = bpp * SAMPLE_STEP
        val useSavedData = blocksPerCell < 32f
        val local: HashMap<Long, IntArray?>? = if (!useSavedData) {
            null
        } else {
            val cx0 = (left shr 4) - 1
            val cz0 = (top shr 4) - 1
            val cx1 = ((left + blockW) shr 4) + 1
            val cz1 = ((top + blockH) shr 4) + 1
            val n = (cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1)
            if (n > 20000) {
                // 保底：即使在阈值以内，也不让一次预取超过 2 万条
                null
            } else {
                HashMap<Long, IntArray?>(n.toInt() * 2).also { m ->
                    for (cx in cx0..cx1) {
                        for (cz in cz0..cz1) {
                            m[(cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)] = chunkAt(cx, cz)
                        }
                    }
                }
            }
        }

        /* ── ③ 采样 ── */
        val pixels = IntArray(cols * rows)
        var painted = false

        for (ry in 0 until rows) {
            val bzBase = top + ((ry * step) * bpp).toInt()
            for (rx in 0 until cols) {
                val bx = left + ((rx * step) * bpp).toInt()

                val saved = if (local != null) savedAt(bx, bzBase, local) else -1
                val seed = seedAt(bx, bzBase, seedGrid, left, top, gridScale, gridN)

                if (saved < 0 && seed < 0) continue      // 两边都未知：不盖
                /*
                 * 两个来源取并集：只要有一边命中就算命中。
                 * 包含模式（默认）：命中就露出（continue = 不盖遮罩）
                 * 排除模式：命中就盖住（不 continue）
                 */
                val hit = saved in hl || seed in hl
                if (if (exclude) !hit else hit) continue

                pixels[ry * cols + rx] = (alpha and 0xFF) shl 24
                painted = true
            }
        }

        if (!painted) return null

        val bmp = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, cols, 0, 0, cols, rows)

        originX = left
        originZ = top
        blocksPerPixel = bpp * step
        return bmp
    }

    /** cubiomes 只接受这几个采样档位，取最接近的。 */
    private fun pickScale(target: Float): Int = when {
        target <= 1f -> 1
        target <= 4f -> 4
        target <= 16f -> 16
        target <= 64f -> 64
        else -> 256
    }

    /** 从推演网格里取值；-1 表示没覆盖到。 */
    private fun seedAt(
        bx: Int,
        bz: Int,
        grid: IntArray?,
        left: Int,
        top: Int,
        gridScale: Int,
        gridN: Int,
    ): Int {
        if (grid == null || gridN <= 0) return -1
        val gx = (bx - left) / gridScale
        val gz = (bz - top) / gridScale
        if (gx < 0 || gz < 0 || gx >= gridN || gz >= gridN) return -1
        val idx = gz * gridN + gx
        return if (idx in grid.indices) grid[idx] else -1
    }

    /** 从预取的局部表里取存档群系；-1 表示没有。 */
    private fun savedAt(bx: Int, bz: Int, local: HashMap<Long, IntArray?>): Int {
        val cx = bx shr 4
        val cz = bz shr 4
        val arr = local[(cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)] ?: return -1
        return arr[((bx and 15) * 16) + (bz and 15)]
    }

    /** 取一个区块的群系；带缓存，返回 null 表示确实没有数据。 */
    private fun chunkAt(cx: Int, cz: Int): IntArray? {
        val packed = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

        synchronized(chunks) { chunks[packed] }?.let {
            return if (it === EMPTY) null else it
        }

        val arr = readChunkBiomes(cx, cz)
        synchronized(chunks) { chunks[packed] = arr ?: EMPTY }
        return arr
    }

    /**
     * 读一个区块的群系。
     *
     * ⚠️ 存档里是 **Bedrock** 的 id，必须经 [BiomeIds] 转成 Java id。
     * 选择器和配色表都基于 Java 编号 —— 不转换的话，樱花树林在存档里
     * 是 192、在选择器里是 185，永远匹配不上，玩家自己走过的区域
     * 就会全被盖进遮罩。
     */
    private fun readChunkBiomes(cx: Int, cz: Int): IntArray? {
        return try {
            val r = reader ?: return null
            val biomes = r.readChunk(cx, cz, dim)?.biomes ?: return null
            val arr = IntArray(256) { k ->
                val raw = biomes.ids[k]
                if (raw >= 0) BiomeIds.toJava(raw) else -1
            }
            if (arr.any { it >= 0 }) arr else null
        } catch (_: Throwable) {
            null
        }
    }
}
