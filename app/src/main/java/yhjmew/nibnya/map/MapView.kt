package yhjmew.nibnya.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import yhjmew.nibnya.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 可拖动、可缩放的地形图视图（瓦片版）。
 *
 * ## 与旧版（单 Bitmap）的区别
 * 旧版：`setMap(bitmap)` → 整张图画一次，`clampOffset()` 不让它滑出边界。
 * 新版：`setTileSource(src)` → 视图自己算「视野内需要哪几块瓦片」，
 * 缺的异步补，**没有任何边界** —— 滑到哪渲染到哪。
 *
 * ## 坐标模型（照 SeedCraft）
 * 不存 offset，存 **中心方块坐标** `centerX / centerZ` + **缩放 `bpp`**
 * （blocks per pixel，每屏幕像素覆盖多少方块）。
 *
 * 这样比 offset 模型好在：缩放时只要改 bpp，中心不动就自然对准；
 * 用 offset 的话每次缩放都要反算锚点，很容易累积误差。
 *
 * ```
 * 屏幕 x → 方块 x :  centerX + (px - width/2) * bpp
 * 方块 x → 屏幕 x :  width/2 + (blockX - centerX) / bpp
 * ```
 *
 * ## 缩放层级（T3）
 * `bpp` 是连续的，但瓦片按 [SCALES] 量化，避免每个像素都生成一套图。
 * 切换策略**不对称**，理由见 [scaleFor]。
 */
class MapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    companion object {
        /**
         * 一次最多选多少个区块（2026-12-17）。
         *
         * 32×32 区块（512×512 方块）已经比绝大多数玩家的活动范围大。
         * 再大就不该用「手点」来表达了，而且批量操作也会变得危险。
         */
        const val MAX_SELECTION_CHUNKS = 1024

        /*
         * bpp 范围：0.2 ~ 64。
         *   0.2 → 一个方块占 5 像素，能看清单方块
         *   64  → 一个屏幕像素 64 方块，一屏约 2 万方块（1250 区块）
         */
        /*
     * 放大上限（2026-12-09 从 0.2 改到 0.02）。
     *
     * bpp = 一个方块占多少像素（越大越远）。0.2 只允许放大到
     * 1 格 5 像素 —— 用户反馈「再往里放大就动不了了」，
     * 而 BedrockMap 能一直放大到看清单个方块。
     *
     * 0.02 = 1 格 50 像素，一屏看到十来个方块，足够看清建筑结构。
     * 再深没有意义：瓦片本身是 1 方块 1 像素渲染的，继续放大只是
     * 把同样的色块摊得更大。
     */
    private const val MIN_BPP = 0.02f
        private const val MAX_BPP = 64f

        /** 默认 bpp：一屏约 500 方块（30 区块），比旧版 3px/方块差不多。 */
        private const val DEFAULT_BPP = 1.6f

        /**
         * 采样档位（blocks per cell），**2 的幂**。
         *
         * ## 为什么从 4 的幂改成 2 的幂
         *
         * 原来是 `{1, 4, 16, 64, 256}`（相邻差 4 倍）。问题不是档位本身，
         * 而是**一个采样点占多少屏幕像素**会随档位突跳：
         *
         * | bpp  | 选中档 | 采样点屏幕尺寸 |
         * |------|--------|----------------|
         * | 1.4  | 1      | 1.4 px         |
         * | 1.5  | **4**  | **6.0 px**  ← 突跳 |
         * | 5.9  | 4      | 23.6 px（马赛克）|
         * | 6.0  | **16** | **24 px**   ← 突跳 |
         *
         * 2 的幂后每次只变 2 倍，不会有「6 px 突然变 24 px」的断层。
         *
         * ## 为什么最小档是 1
         * SeedCraft 的表是 `{4, 16, 64, 256}`，放大到 `bpp = 0.2`
         * （一方块占 5 屏幕像素）时，一个采样点仍覆盖 4 方块 = 20 px，
         * 是 4×4 的大色块。加 `1` 档之后才能看清单方块。
         *
         * ## 上限为什么是 256
         * BedrockMap 只到 32 是因为它有 overview 图兜底；
         * 我们缩到底没有替代图，所以要能显示 32768 方块/瓦片的稀疏数据。
         *
         * ⚠️ **种子层只支持 1/4/16/64/256**（cubiomes 的硬限制）。
         * 2/8/32/128 这几个中间档由 [SeedTerrainSource.blocksPerCell]
         * 向上钳到最近的合法档，见那里的注释。
         */
        private val SCALES = intArrayOf(1, 2, 4, 8, 16, 32, 64, 128, 256)

        /**
         * 细网格可读的最小屏幕间距（px）。
         *
         * 原来是 10px，意味着 `bpp <= 1.6` 就整级不画细线 ——
         * 而 1:3 这个**最常用的浏览区间** `chunkPx ≈ 5.3`，
         * 细网格正好被排除，用户只能看到每 8 区块一条的粗线。
         *
         * 4px 是「1px 线 + 3px 空隙」，仍然能分辨，不会糊成一片。
         */
        private const val MIN_MINOR_GAP_PX = 4f

        /** 粗网格间隔（区块）。 */
        private const val MAJOR_CHUNKS = 8

        /**
         * 粗网格可读的最小屏幕间距（px）。
         *
         * 粗线间距 = 8 区块 × chunkPx。缩得很远时这个值会小于 1px，
         * 那时画出来的只是一条糊掉的实心线，不如不画。
         */
        private const val MIN_MAJOR_GAP_PX = 4f

        /** 区块描边可读的最小屏幕尺寸（px）。独立阈值，不与网格混用。 */
        private const val MIN_BOUNDARY_CHUNK_PX = 2f

        private const val MINOR_STROKE_PX = 1f
        private const val MAJOR_STROKE_PX = 2f

        /** 块边缘超出视野多少像素时仍算「需要」——预取一圈，滑动时不露白。 */
        private const val PREFETCH_MARGIN_PX = 96f
    }

    // ── 数据源 ──

    /** 主图层（存档地表）。 */
    private var source: TileSource? = null

    /**
     * 底图层（种子地形）。
     *
     * T4 之前一直是 null；接口先留着，实况模式接上时只需要
     * `setBaseSource(seedTiles)`，视图不用改。
     */
    private var baseSource: TileSource? = null

    // ── 视口 ──

    /** 屏幕中心对应的方块坐标。 */
    private var centerX = 0.0
    private var centerZ = 0.0

    /** 每屏幕像素多少方块。 */
    private var bpp = DEFAULT_BPP

    /** 上一次算出的采样档位，用来触发重新请求。 */
    private var activeScale = SCALES[0]

    /** 上一次请求的瓦片签名，避免每帧都重建 wanted 集合。 */
    private var wantedSigSource = ""
    private var wantedSigBase = ""

    /** 没画出来的瓦片数，>0 时显示加载提示。 */
    private var missingTiles = 0
    private var loadTotal = 0
    private var loadDone = 0

    /** 是否显示区块网格。 */
    /**
     * 三个显示开关都带 setter 触发重绘（2026-12-09 修）。
     *
     * 之前只改字段不 invalidate()，界面上要等下一次触摸（拖动）才更新 ——
     * 用户点开关看着像「没反应」，摸一下地图才突然生效。
     */
    var showChunkGrid: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * 是否画区块坐标标签（2026-12-09）。
     *
     * 单独一个开关而不是跟着网格走：有人只想要网格线定位，
     * 不想要满屏数字（缩小时标签会变密）。
     */
    var showGridLabels: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * 是否画玩家标记（2026-12-09）。
     *
     * 关掉它只是不画，位置数据仍然保留 —— 再打开立刻就在原处。
     */
    var showPlayerMarker: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    // ── 浏览足迹（2026-12-09）──

    /**
     * App 真正把哪些区块显示到过屏幕上。
     *
     * 以前青色线用的是「渲染时采样过的区块」：缩小时一格采样点跳过
     * 好几个区块，于是线变成散落的小方框，而且永不消失。
     * 改成记录视口矩形 —— 语义就是字面意思（你浏览过这片区域），
     * 而且只在手势结束时写入，不会有性能问题。
     */
    private val visitedChunks = HashSet<Long>()

    private fun packChunk(cx: Int, cz: Int): Long =
        (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    /** 记录当前视口覆盖的区块。手势结束 / 程序化跳转时调用。 */
    fun markViewportVisited() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        // 区块小到画不出线时也没必要记 —— 否则记忆量瞬间爆炸
        val chunkPx = 16f / bpp.toFloat()
        if (chunkPx < MIN_BOUNDARY_CHUNK_PX * 2f) return

        val halfW = w / 2f * bpp
        val halfH = h / 2f * bpp
        val cx0 = floor((centerX - halfW) / 16.0).toInt()
        val cx1 = floor((centerX + halfW) / 16.0).toInt()
        val cz0 = floor((centerZ - halfH) / 16.0).toInt()
        val cz1 = floor((centerZ + halfH) / 16.0).toInt()

        val count = (cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1)
        if (count > 60_000L) return

        // 上限：40 万个区块约 10 MB，超过就重来
        if (visitedChunks.size + count > 400_000L) visitedChunks.clear()

        for (cz in cz0..cz1) {
            for (cx in cx0..cx1) visitedChunks.add(packChunk(cx, cz))
        }
    }

    /** 换世界 / 换维度时清空。 */
    fun clearVisited() {
        visitedChunks.clear()
        invalidate()
    }

    // ── 实体叠加层（2026-12-09）──

    /** 实体图层开关（2026-12-09）。 */
    var showEntities: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var showBiomes: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 史莱姆区块（2026-12-10）。纯坐标计算，与种子无关。 */
    var showSlime: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * 结构图层（2026-12-23）。
     *
     * 默认关闭 —— 它和实体层不同：实体是「存档里真实存在的东西」，
     * 结构是「按种子推演出来的」。
     */
    var showStructures: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) requestStructureFind(immediate = true)
            invalidate()
        }

    /** 当前世界的种子；null = 还不知道，结构层不画。 */
    var worldSeed: Long? = null
        set(value) {
            if (field == value) return
            field = value
            clearStructureCache()
            structureFindKey = null
            if (showStructures) requestStructureFind(immediate = true)
        }

    /** 当前维度（0 主世界 / 1 下界 / 2 末地），由控制器同步。 */
    var structureDim: Int = 0
        set(value) {
            if (field == value) return
            field = value
            if (showStructures) requestStructureFind(immediate = true)
        }

    /** 结构查找用的基岩版本档位（2026-12-23）。 */
    var structureVer: StructureFinder.Version = StructureFinder.Version.V26_70
        set(value) {
            if (field == value) return
            field = value
            if (showStructures) requestStructureFind(immediate = true)
        }

    /** 当前视口中心的世界坐标（结构搜索的起点）。 */
    fun viewCenterX(): Int = centerX.toInt()
    fun viewCenterZ(): Int = centerZ.toInt()

    /** 只画这些结构（空集 = 全部）。 */
    private var structureFilter: Set<String> = emptySet()

    /** 结构筛选的包含/排除，语义同实体。 */
    private var structureFilterExclude: Boolean = false

    fun setStructureFilter(ids: Set<String>, exclude: Boolean = false) {
        if (structureFilter == ids && structureFilterExclude == exclude) return
        structureFilter = ids
        structureFilterExclude = exclude
        /* 筛选变了 → 缓存签名变了，下次 requestStructureFind 会清缓存 */
        if (showStructures) requestStructureFind(immediate = true)
        invalidate()
    }

    /**
     * 当前视野里能找到的结构（供筛选菜单列选项用）。
     *
     * 只算视野范围，避免一上来就扫全世界。
     */
    fun structureCounts(): Map<String, Int> {
        val s = worldSeed ?: return emptyMap()
        val kinds = StructureFinder.Kind.ofDim(currentDimForStructures())
        val w = width / 2f * bpp; val h = height / 2f * bpp
        val cx0 = floor(centerX - w).toInt(); val cx1 = kotlin.math.ceil(centerX + w).toInt()
        val cz0 = floor(centerZ - h).toInt(); val cz1 = kotlin.math.ceil(centerZ + h).toInt()
        val out = HashMap<String, Int>()
        for (k in kinds) {
            val n = StructureFinder.find(k, s, cx0, cz0, cx1, cz1, structureVer).size
            if (n > 0) out[k.id] = n
        }
        return out
    }

    /**
     * MapView 的「当前显示维度」。
     *
     * 地图用 0/1/2（Bedrock 编码），而结构表里的 dim 也是这套 ——
     * 直接读 [dimension]，不要再转换。
     */
    private fun currentDimForStructures(): Int = structureDim

    /**
     * 史莱姆判定结果缓存：区块坐标 → 是否史莱姆。
     *
     * ⚠️ **必须有上限**（2026-12-13 修）。
     *
     * 原来是普通 HashMap，拖动地图时每个新区块都会塞一条，
     * 永不清理。长时间浏览后能涨到几十万条 —— 需要 2048 条
     * 就够了：判定本身只有几纳秒，缓存只是省重复计算。
     */
    private val slimeCache = object : LinkedHashMap<Long, Boolean>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) =
            size > 2048
    }

    /*
     * ── 群系遮罩（2026-12-12 重做）──
     *
     * 位图由 [BiomeMask] 在后台生成，这里只负责「什么时候重算」和「怎么画」。
     * 它不参与瓦片管线：没有请求队列、没有缓存键、没有版本号。
     */
    private var biomeMask: BiomeMask? = null

    /** 遮罩位图，以及它对应的筛选 / 视口，用于判断是否过期。 */
    private var maskBmp: android.graphics.Bitmap? = null
    private var maskCenterX = 0.0
    private var maskCenterZ = 0.0
    private var maskKey = -1

    /** 后台是否正在生成，防止请求堆积。 */
    @Volatile
    private var maskBusy = false

    /** 生成当前位图时用的 bpp；缩放变了就要重算。 */
    private var maskBpp = 0f

    /** 防抖：拖动停下 160ms 后才重建，避免每一帧都排队。 */
    private var maskDebounce: Runnable? = null

    /** 遮罩生成时的视口放大倍数（多算一圈，减少拖动重算）。 */
    private val BUILD_MARGIN = 1.5f

    /** 遮罩诊断日志计数。 */
    private var maskLogCount = 0

    private val maskPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = true
    }

    /** 遮罩专用线程（单线程即可：它只处理最新一帧）。 */
    private val maskPool = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "biome-mask").apply { isDaemon = true }
    }

    /**
     * 群系遮罩：选中项露出、其余压灰。
     *
     * 位图在后台算好，这里只管画。视口或筛选变化才重算 ——
     * 拖动过程中沿用旧图（会有一点滞后），停下来后 120ms 补一张新的。
     */
    /**
     * 群系遮罩：选中项露出、其余压灰。
     *
     * ## 重建策略（2026-12-13 优化）
     *
     * 分三类处理，目的是让「拖动」和「调浓度」都不卡：
     *
     * | 变化 | 处理 |
     * |---|---|
     * | 筛选 / 缩放 / 首次 | 立刻重建（用户主动操作，等会显得迟钝） |
     * | 只是拖出覆盖范围 | 防抖 160ms，停下再算 |
     * | 拖动中 | 沿用旧图，边缘短暂露白 |
     *
     * 拖动时每帧都会超出边界，如果立刻重建，手指一动就排几十个
     * 任务，每个要算九万点 —— 反而更卡。宁可短暂露边。
     */
    private fun drawBiomeMask(canvas: Canvas) {
        val mask = biomeMask ?: return
        val hl = mask.highlightIds() ?: return

        val w = width
        val h = height
        val bpp = this.bpp
        if (w <= 0 || h <= 0 || bpp <= 0f) return

        val key = hl.hashCode()
        val hardChange = maskKey != key || maskBmp == null || maskBpp != bpp

        if (hardChange) {
            maskKey = key
            maskBpp = bpp
            requestMaskBuild(w, h, bpp, immediate = true)
        } else if (!coversViewport(w, h, bpp)) {
            requestMaskBuild(w, h, bpp, immediate = false)
        }

        val bmp = maskBmp ?: return
        val mBpp = mask.blocksPerPixel
        if (mBpp <= 0f) return

        /*
         * 把遮罩贴回世界坐标。
         *
         * 位图是按「某个方块原点 + 每像素 N 方块」算出来的，
         * 这里按当前视口反算它在屏幕上的位置。
         * ⚠️ 不能直接拉伸铺满屏幕：那样地图一平移，遮罩会停在原地，
         * 灰色就盖到错误的群系上了。
         */
        val sx = w / 2f + ((mask.originX - centerX) / bpp).toFloat()
        val sy = h / 2f + ((mask.originZ - centerZ) / bpp).toFloat()
        val size = bmp.width * mBpp / bpp

        val dst = android.graphics.RectF(sx, sy, sx + size, sy + size)
        maskPaint.alpha = 255
        canvas.drawBitmap(bmp, null, dst, maskPaint)
    }

    /**
     * 请求重建遮罩。
     *
     * @param immediate true = 立刻投递；false = 等 160ms（拖动防抖）
     */
    private fun requestMaskBuild(w: Int, h: Int, bpp: Float, immediate: Boolean) {
        val mask = biomeMask ?: return
        if (w <= 0 || h <= 0 || bpp <= 0f) return
        if (maskBusy) return           // 已有一个在算，不排队

        val run = Runnable {
            if (maskBusy) return@Runnable
            maskBusy = true

            val cx = centerX
            val cz = centerZ
            val bb = bpp
            // 多算一圈：小幅拖动不必重算，也不会露出边界
            val bw = (w * BUILD_MARGIN).toInt()
            val bh = (h * BUILD_MARGIN).toInt()

            maskPool.execute {
                val bmp = try {
                    mask.build(cx, cz, bb, bw, bh)
                } catch (_: Throwable) {
                    null
                }
                post {
                    maskBmp = bmp
                    maskBusy = false
                    /*
                     * 算不出来时必须留下痕迹。
                     * 之前失败是完全静默的：用户看到「怎么调都没有
                     * 遮罩」，日志里也什么都没有，只能靠猜。
                     */
                    if (maskLogCount < 6) {
                        maskLogCount++
                        val got = if (bmp != null) "有 ${bmp.width}x${bmp.height}" else "无"
                        yhjmew.nibnya.util.AppLogger.info(
                            "BiomeMask",
                            "生成=$got bpp=$bb 请求=${bw}x${bh} 中心=${cx.toInt()},${cz.toInt()}"
                        )
                    }
                    invalidate()
                }
            }
        }

        if (immediate) {
            maskDebounce?.let { removeCallbacks(it) }
            maskDebounce = null
            run.run()
        } else {
            maskDebounce?.let { removeCallbacks(it) }
            maskDebounce = run
            postDelayed(run, 160L)
        }
    }

    /** 现有遮罩位图盖得住当前视口吗？ */
    private fun coversViewport(w: Int, h: Int, bpp: Float): Boolean {
        val bmp = maskBmp ?: return false
        val m = biomeMask ?: return false
        val mBpp = m.blocksPerPixel
        if (mBpp <= 0f) return false

        val vLeft = centerX - w / 2.0 * bpp
        val vRight = centerX + w / 2.0 * bpp
        val vTop = centerZ - h / 2.0 * bpp
        val vBottom = centerZ + h / 2.0 * bpp

        val mLeft = m.originX.toDouble()
        val mTop = m.originZ.toDouble()
        val mRight = mLeft + bmp.width * mBpp
        val mBottom = mTop + bmp.height * mBpp

        return mLeft <= vLeft && mTop <= vTop && mRight >= vRight && mBottom >= vBottom
    }

    /** 群系筛选是否「排除」（2026-12-20，见 [entityFilterExclude]）。 */
    private var biomeFilterExclude: Boolean = false

    fun setBiomeFilter(ids: Set<Int>?, exclude: Boolean = false) {
        biomeFilterExclude = exclude
        biomeMask?.setHighlight(ids, exclude)
        // 筛选变了，下一帧必须重算遮罩
        maskKey = -1
        maskBmp = null
        invalidate()
    }

    /**
     * 注入群系遮罩计算器（2026-12-12）。
     *
     * 由控制器创建并传入 —— 它需要 db 和种子源，MapView 不该自己拼。
     */
    /** 遮罩浓度（0..255）。改完会重算一次遮罩。 */
    fun setBiomeMaskAlpha(a: Int) {
        biomeMask?.alpha = a.coerceIn(0, 255)
        maskBmp = null
        maskKey = -1
        invalidate()
    }

    fun setBiomeMask(mask: BiomeMask?) {
        biomeMask = mask
        maskBmp = null
        maskKey = -1
        invalidate()
    }


    /**
     * 丢掉所有可重建的缓存（2026-12-13）。
     *
     * 内存紧张时调用。遮罩会重算，史莱姆判定会重判 ——
     * 都比进程被杀掉好。
     */
    fun dropCaches() {
        synchronized(slimeCache) { slimeCache.clear() }
        maskBmp = null
        maskKey = -1
        maskBpp = 0f
        invalidate()
    }

    fun clearSlimeCache() {
        synchronized(slimeCache) { slimeCache.clear() }
        invalidate()
    }

    private var entities: List<MapEntity> = emptyList()
    private val entityIcons = HashMap<String, android.graphics.Bitmap?>()

    /**
     * 只画这些实体 id（2026-12-18）。
     *
     * 空集 = 不过滤（全部画）。和群系筛选同一个语义 ——
     * 「空集 = 关掉筛选」，而不是「一个都不选」。
     */
    private var entityFilter: Set<String> = emptySet()

    /**
     * 实体筛选是「包含」还是「排除」（2026-12-20）。
     *
     * 用户原话：「黑色的意思是被勾选的就不展示，白色的意思是被勾选的
     * 才展示」。后来把名字改成「包含 / 排除」：
     *   · false（包含）= 集合里的才显示，默认
     *   · true （排除）= 集合里的不显示
     */
    private var entityFilterExclude: Boolean = false

    /** 每种实体各有多少个（筛选菜单据此列）。 */
    fun entityTypeCounts(): Map<String, Int> =
        entities.groupingBy { it.typeId }.eachCount()

    fun setEntityFilter(ids: Set<String>, exclude: Boolean = false) {
        entityFilter = ids
        entityFilterExclude = exclude
        invalidate()
    }

    fun setEntities(list: List<MapEntity>) {
        entities = list
        invalidate()
    }

    private fun entityIcon(ctx: android.content.Context, typeId: String): android.graphics.Bitmap? =
        entityIcons.getOrPut(typeId) {
            val res = MinecraftIcons.entity(typeId) ?: return@getOrPut null
            try {
                android.graphics.BitmapFactory.decodeResource(ctx.resources, res)
            } catch (_: Throwable) {
                null
            }
        }

    /** 视口变化回调（用于顶部坐标显示）。 */
    var onViewportChanged: ((centerX: Int, centerZ: Int, bpp: Float) -> Unit)? = null

    /**
     * 用户**手动**改变视口（拖动 / 缩放 / 双指）时回调（2026-12-19）。
     *
     * 与 [onViewportChanged] 的区别：那个连程序自己居中也会触发，
     * 这个只在用户手上动作时触发。定位按钮靠它判断「用户离开了玩家附近」。
     */
    var onUserMovedViewport: (() -> Unit)? = null

    /** 本次手势里是否已经通知过「用户动过视口」（2026-12-20）。 */
    private var userMoveNotified = false

    /** 本次手势里是否发生了缩放（用于 ACTION_UP 时补发通知）。 */
    private var zoomedThisGesture = false

    /**
     * 是否接受拖动与缩放。
     *
     * 没有打开世界时设为 false：页面本来就没有数据，允许滑动只会
     * 让坐标读数在空页面上乱跑，看着像地图在动。
     */
    var gesturesEnabled: Boolean = true
        private set

    fun setGesturesEnabled(enabled: Boolean) {
        if (gesturesEnabled == enabled) return
        gesturesEnabled = enabled
        if (!enabled) {
            // 正在进行的缩放别残留半截状态
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        invalidate()
    }

    /**
     * 视口回到原点、缩放回到默认档。
     *
     * 「原点」指方块坐标 (0, 0)，也就是区块 (0, 0) 的中心。
     * 注意这与**出生点**不同：打开世界时仍按出生点居中（见
     * [MapPageController.openWorld]），因为出生点周围才有数据；
     * 这个方法只用于「没有世界」的空态。
     */
    fun resetViewport() {
        centerX = 0.0
        centerZ = 0.0
        bpp = DEFAULT_BPP
        notifyViewport()
        invalidate()
    }

    /**
     * 哪些区块是真实存在的。
     *
     * 用它给「已探索区域」描一圈边 —— 只画线，不参与取色，
     * 所以即使 mask 不全（比如只扫了包围盒）也不会画错颜色。
     */
    /**
     * 区块描边的数据源。
     *
     * 两个方法对应两条线，**都必须实现**：
     *
     * | 方法 | 含义 | 描边颜色 |
     * |---|---|---|
     * | [hasChunk] | 玩家真正加载过（数据库里有非透明方块） | 粉 `#FF7AB8` |
     * | [isKnown]  | App 查过这个区块（含没加载的） | 青 `#00E5FF` |
     *
     * ## 为什么必须分开
     *
     * 地图按**瓦片**批量查询：一块瓦片 128×128 个区块，滑到某处时
     * 整块瓦片都会被查一遍 —— 包括数据库里根本没有区块的那些。
     * 所以「查过」的范围永远由完整瓦片拼成，严格对齐瓦片边界；
     * 而「有数据」的范围贴着真实地形走。
     *
     * 两者混用会得到两个都不像的结果：
     *   · 只用 isKnown  → 一个包住黑色区域的大矩形，看不出玩家玩到哪
     *   · 只用 hasChunk → 纯海面区块被当成「没数据」，相邻处四条边全画，
     *                     呈棋盘状 X
     */
    interface ChunkMask {
        /** 玩家**真正加载过**这个区块吗？（有非透明方块）→ 粉色线 */
        fun hasChunk(cx: Int, cz: Int): Boolean

        /** App **查过**这个区块吗？（不管有没有数据）→ 青色线 */
        fun isKnown(cx: Int, cz: Int): Boolean
    }

    /** 区块边界描边用的数据源；null = 不描边。 */
    private var chunkMask: ChunkMask? = null

    /** 是否画「已加载区域」的粉色描边。 */
    private var showLoadedBoundary = true

    /** 是否画「浏览足迹」的青色描边。 */
    private var showVisitedBoundary = true

    /**
     * 粉色：玩家**真正加载过**的区块边界（数据库里有非透明方块）。
     *
     * 就是用户说的「正常框出已经被玩家加载过的地方」。
     * 颜色沿用原来的 #FF7AB8 —— 它是这套配色里辨识度最高的暖色，
     * 压在地形上不会被绿色群系吃掉。
     */
    private val loadedBoundaryPaint = Paint().apply {
        color = 0xE6FF7AB8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        isAntiAlias = false
    }

    /**
     * 青色：玩家**拖动浏览过**的范围，包括没加载的区块。
     *
     * 语义是「我看过这里」，不是「这里有数据」——
     * 所以它总会比粉色大一圈（查看时整块瓦片都会被查询，
     * 包括数据库里根本没区块的那些）。
     *
     * 颜色选青色（#00E5FF）而不是另一种暖色：
     * 两条线在图上大量重叠，暖色+暖色会糊成一片，
     * 冷色+暖色拉开明度差才分得清。
     */
    private val visitedBoundaryPaint = Paint().apply {
        color = 0xE600E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        isAntiAlias = false
    }

    fun setChunkMask(mask: ChunkMask?) {
        chunkMask = mask
        invalidate()
    }

    /** 两个描边开关各自独立 —— 想只留一条线时不必连有用的那条一起关掉。 */
    fun setBoundaryVisible(loaded: Boolean, visited: Boolean) {
        showLoadedBoundary = loaded
        showVisitedBoundary = visited
        invalidate()
    }

    // ── 画笔 ──

    private val mapPaint = Paint().apply {
        isFilterBitmap = false   // 像素画风格，放大不要糊
        isAntiAlias = false
    }

    private val minorGridPaint = Paint().apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = MINOR_STROKE_PX
        isAntiAlias = false
    }

    private val majorGridPaint = Paint().apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = MAJOR_STROKE_PX
        isAntiAlias = false
    }

    private val emptyPaint = Paint().apply {
        color = 0xFF1A1A1A.toInt()   // 未探索区域：深灰，和「有数据」区分
        style = Paint.Style.FILL
        isAntiAlias = false
    }

    /**
     * 网格坐标标签（U5-1，2026-12-08）。
     *
     * ## 为什么单独一套 Paint
     * [textPaint] 是居中对齐的，用在「等待数据…」那类提示上。
     * 坐标标签要的是「贴在交叉点右下角」，左对齐更好排。
     *
     * ## 为什么带描边
     * 标签压在地形上，浅色草地会让白字消失。先画一遍深色描边
     * （strokeWidth 3dp），再填白字 —— 任何背景上都读得清。
     */
    private val labelPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.LEFT
        isAntiAlias = true
    }

    private val labelStrokePaint = Paint().apply {
        color = 0xB3000000.toInt()
        textAlign = Paint.Align.LEFT
        isAntiAlias = true
        style = Paint.Style.STROKE
    }

    /** 标签之间的最小间距（像素）。小于它就抽稀。 */
    private val MIN_LABEL_GAP_PX = 120f * resources.displayMetrics.density

    private val textPaint = Paint().apply {
        color = 0xCCFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
    }

    /*
     * 玩家标记（U5-1，2026-12-08）。
     *
     * ## 为什么按真实方块坐标画，而不是对齐到区块栅格
     * 玩家站在区块内的哪里是有意义的（比如站在自己家的门边）。
     * 对齐到格子会让标记「跳」着走，而且看起来像是站在区块中心 ——
     * 那是假的信息。
     *
     * ## 为什么是 nullable
     * 新世界还没有玩家数据；或者玩家在别的维度。
     * 这两种情况都不该画标记 —— 画在 (0,0) 会让人以为玩家真的在那儿。
     */
    private var playerX: Double? = null
    private var playerZ: Double? = null

    /**
     * 长按地图回调（U5-1，2026-12-08）。
     *
     * 传的是**方块坐标**（不是区块坐标）—— 用户点在哪里，
     * 那里就是几号方块。区块坐标由接收方自己除 16 得到。
     */
    var onLongPress: ((blockX: Int, blockZ: Int) -> Unit)? = null

    /**
     * 单击结构图标回调（2026-12-25；2026-12-28 改成列表）。
     *
     * 同一个位置/同一个抽稀格里可能有多个结构（比如同一区块里
     * 既有普通化石又有钻石化石），图标右上角显示数量；点击后把
     * 这一组一起传出去，让用户自己选（像实体那样）。
     */
    var onStructureTap: ((List<StructureFinder.Found>) -> Unit)? = null

    /** 抽稀格里的结构分组（anchor 坐标 + 成员）。 */
    data class StructureGroup(val x: Int, val z: Int, val members: List<StructureFinder.Found>)

    /** 最近一次 drawStructures 画出来的分组（供单击命中检测）。 */
    @Volatile
    private var structureHitList: List<StructureGroup> = emptyList()

    /**
     * 选区 / 多选模式（2026-12-17，第二大部分）。
     *
     * ## 交互设计
     * 用户原话：「可以有一个像多选一样，进入多选模式后可以点击多个区块，
     * 然后也可以像那样进行框选区块，但拖拉不受区块影响」。
     *
     * 所以分两种状态，**互不干扰**：
     *
     * ```
     * 普通状态   单指拖动 = 平移地图（和以前完全一样）
     * 多选状态   单指拖动 = 框选方块；点一下 = 选/取消一个区块
     *            平移改由双指完成（和缩放一起）
     * ```
     *
     * 「拖动平移」是地图最核心的操作，不能因为它进入某个模式就悄悄变味；
     * 但框选本质上也是拖，两者没法用同一根手指同时表达 —— 所以把平移
     * 挪到双指，并在进入模式时**明确告知**用户，而不是让他自己发现。
     */
    var selectionMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                // 退出多选：清掉框选预览，已选区块保留（用户可能还要用）
                dragFromX = null
                dragFromZ = null
                dragToX = null
                dragToZ = null
            }
            invalidate()
        }

    /** 已选中的区块（区块坐标），用 Long 打包 (cx, cz) 省内存。 */
    private val selectedChunks = LinkedHashSet<Long>()

    /** 框选预览：按下点与当前点（方块坐标）；拖动中才有值。 */
    private var dragFromX: Int? = null
    private var dragFromZ: Int? = null
    private var dragToX: Int? = null
    private var dragToZ: Int? = null

    /** 按下时的屏幕坐标，用来判断这是「点」还是「拖」。 */
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var downBlockX: Int = 0
    private var downBlockZ: Int = 0

    /**
     * 本次手势是否已经是多指（2026-12-17）。
     *
     * ## 为什么需要这个标记
     * 多选模式下「单指 = 框选、双指 = 平移」。但触摸事件是**同一个序列**：
     * ```
     * ACTION_DOWN         第一根手指落下 → 被当成框选起点
     * ACTION_POINTER_DOWN 第二根手指落下 → 此时必须放弃框选
     * ACTION_MOVE         → 走双指平移
     * ACTION_POINTER_UP   一根抬起       → 仍未结束
     * ACTION_UP           最后一根抬起   → 不能提交框选
     * ```
     * 之前没处理 POINTER_DOWN/POINTER_UP，结果双指平移时：
     * 起点还留在第一根手指的位置，松手就被当成一次框选提交了。
     */
    private var multiTouch = false

    /**
     * 上一次 onScale 的焦点位置（2026-12-17）。
     *
     * ## 为什么要自己记
     * `ScaleGestureDetector` 只给 `scaleFactor`（缩放倍数）和当前焦点，
     * **不给焦点位移**。而双指平移恰恰是「焦点在两帧之间移动了多少」。
     * 不记录上一帧就没法算出这部分位移。
     *
     * ## 为什么不能靠 GestureDetector 的 onScroll
     * 现在分发是：
     * ```
     * scaleGesture.onTouchEvent(event)
     * if (!scaleGesture.isInProgress) gesture.onTouchEvent(event)
     * ```
     * 双指期间 `isInProgress == true`，onScroll **根本不跑** ——
     * 所以平移完全丢失。这就是「平移和缩放打架」的根源。
     */
    private var lastFocusX = 0f
    private var lastFocusZ = 0f

    /** 选区变化回调。传的是已选区块数。 */
    var onSelectionChanged: ((chunkCount: Int) -> Unit)? = null

    /**
     * 「这次框选超过了上限，整块被丢弃」通知（2026-12-18）。
     *
     * 传的是**想选的数量**（不是已选数量）。
     *
     * ## 为什么需要它
     * 之前超限时 `addChunksInRange` 直接 `return`，界面上什么都不发生
     * —— 用户拖了一个大框，松手后选区没变，会以为「拖坏了 / 卡住了」。
     * 用户原话：「超过 1024 区块时目前静默丢弃，应明确告知」。
     *
     * 丢还是丢（不把几千个区块塞进选区），但要说一声。
     */
    var onSelectionOverflow: ((wanted: Int) -> Unit)? = null

    /** 打包区块坐标。用 Int 上下位避免每次分配对象。 */
    private fun chunkKey(cx: Int, cz: Int): Long =
        (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    fun selectedChunkCount(): Int = selectedChunks.size

    fun clearSelection() {
        if (selectedChunks.isEmpty()) return
        selectedChunks.clear()
        onSelectionChanged?.invoke(0)
        invalidate()
    }

    /** 选中 / 取消一个区块。返回操作后是否处于选中状态。 */
    fun toggleChunk(cx: Int, cz: Int): Boolean {
        val k = chunkKey(cx, cz)
        val nowSelected = if (!selectedChunks.remove(k)) {
            /*
             * 点选也要守上限（2026-12-18）。
             *
             * 框选有保护、点选没有 —— 一直点也能点到 1024 以上。
             * 超了就拒绝并告知，不能悄悄突破。
             */
            if (selectedChunks.size >= MAX_SELECTION_CHUNKS) {
                onSelectionOverflow?.invoke(selectedChunks.size + 1)
                invalidate()
                return false
            }
            selectedChunks.add(k)
            true
        } else false
        onSelectionChanged?.invoke(selectedChunks.size)
        invalidate()
        return nowSelected
    }

    /**
     * 已选区块的坐标快照（区块坐标）。
     *
     * 返回副本而不是内部集合 —— 调用方（导出、批量操作）可能在
     * 另一个线程上遍历，直接暴露可变集合会 ConcurrentModificationException。
     */
    fun selectedChunksSnapshot(): List<Pair<Int, Int>> =
        selectedChunks.map { k ->
            (k ushr 32).toInt() to (k and 0xFFFFFFFFL).toInt()
        }

    /**
     * 选区的包围盒（区块坐标）。没有选中时返回 null。
     *
     * 「适配到选区」用它 —— 遍历所有点求 min/max 比逐个判断省得多。
     */
    fun selectionBounds(): IntArray? {
        if (selectedChunks.isEmpty()) return null
        var minX = Int.MAX_VALUE
        var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxZ = Int.MIN_VALUE
        for (k in selectedChunks) {
            val cx = (k ushr 32).toInt()
            val cz = (k and 0xFFFFFFFFL).toInt()
            if (cx < minX) minX = cx
            if (cx > maxX) maxX = cx
            if (cz < minZ) minZ = cz
            if (cz > maxZ) maxZ = cz
        }
        return intArrayOf(minX, minZ, maxX, maxZ)
    }

    /**
     * 反选（2026-12-17）。
     *
     * 以**当前视口**为范围取反 —— 不是整个世界（那没有意义），
     * 也不是选区包围盒（那样只会把矩形填满，用户看不出「反选」）。
     * 「把这一屏里没选的都选上」是最符合直觉的解释。
     */
    /**
     * @return true = 已执行；false = 视口内区块太多，没动。
     *
     * ⚠️ 不能用「回调传 -1」表达失败（2026-12-17 修）：
     * `onSelectionChanged` 的契约是「当前选了几个」，传 -1 会被
     * 界面直接显示成「已选 -1 个区块」。
     */
    fun invertSelectionInViewport(): Boolean {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return false

        val halfW = w / 2f * bpp
        val halfH = h / 2f * bpp
        val c0x = floor((centerX - halfW) / 16.0).toInt()
        val c1x = floor((centerX + halfW) / 16.0).toInt()
        val c0z = floor((centerZ - halfH) / 16.0).toInt()
        val c1z = floor((centerZ + halfH) / 16.0).toInt()

        val total = (c1x - c0x + 1).toLong() * (c1z - c0z + 1)
        if (total > MAX_SELECTION_CHUNKS) {
            // 一屏太大：不执行，让调用方提示
            return false
        }

        for (cz in c0z..c1z) {
            for (cx in c0x..c1x) {
                val k = chunkKey(cx, cz)
                if (!selectedChunks.remove(k)) selectedChunks.add(k)
            }
        }
        onSelectionChanged?.invoke(selectedChunks.size)
        invalidate()
        return true
    }

    /** 把矩形范围内的区块全部加入（不取消已有的）。 */
    private fun addChunksInRange(x0: Int, z0: Int, x1: Int, z1: Int) {
        val c0x = minOf(x0, x1) shr 4
        val c1x = maxOf(x0, x1) shr 4
        val c0z = minOf(z0, z1) shr 4
        val c1z = maxOf(z0, z1) shr 4
        /*
         * 上限保护（2026-12-17）。
         *
         * 用户可能全屏拖一下，那是几千个区块 —— 存是存得下，但
         * 后续操作（批量写回）绝不该接这么大的量，而且界面上也
         * 表达不清。超过就拒绝，并让调用方给出提示。
         */
        val wanted = (c1x - c0x + 1).toLong() * (c1z - c0z + 1)
        if (wanted > MAX_SELECTION_CHUNKS) {
            /*
             * 超过上限：整块丢弃，但告诉调用方（2026-12-18）。
             * 静默 return 会让人以为拖动没生效。
             */
            onSelectionOverflow?.invoke(wanted.toInt())
            invalidate()
            return
        }
        for (cz in c0z..c1z) {
            for (cx in c0x..c1x) {
                selectedChunks.add(chunkKey(cx, cz))
            }
        }
        onSelectionChanged?.invoke(selectedChunks.size)
    }

    /** 玩家头像。null 时用内置的简易头像。 */
    private var playerAvatar: android.graphics.Bitmap? = null

    /** 史莱姆区块：半透明绿，能看清底下的地形。 */
    private val slimePaint = Paint().apply {
        color = 0x4000FF00
        style = Paint.Style.FILL
        isAntiAlias = false
    }

    /** 实体图标画笔：16×16 放大，关插值保持像素感。 */
    private val entityPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = false
    }

    private val avatarPaint = Paint().apply {
        isAntiAlias = true
        /*
         * 关掉插值（2026-12-09）：头像是 16×16 的像素图，放大到 56dp
         * 时开插值会糊成一团棕色，认不出是谁。关掉保持方块感。
         */
        isFilterBitmap = false
    }

    private val avatarRingPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        color = 0xFFFFFFFF.toInt()
    }

    private val avatarShadowPaint = Paint().apply {
        isAntiAlias = true
        color = 0x66000000
    }

    private val pillPaint = Paint().apply {
        color = 0xE6141C26.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    // ── 选区画笔（2026-12-17）──
    private val selStrokePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        color = 0xFF7FD4FF.toInt()
        isAntiAlias = true
    }

    private val selFillPaint = Paint().apply {
        style = Paint.Style.FILL
        color = 0x337FD4FF
        isAntiAlias = true
    }

    private val selLabelPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 11f * resources.displayMetrics.scaledDensity
        isAntiAlias = true
    }

    private val selLabelBgPaint = Paint().apply {
        style = Paint.Style.FILL
        color = 0xE6141C26.toInt()
        isAntiAlias = true
    }

    /** 复用的矩形，避免每帧 new。 */
    private val dst = RectF()
    private val srcRect = Rect()

    // ── 手势 ──

    private val gesture by lazy {
        GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            /**
             * 长按（U5-1）。
             *
             * ## 为什么阈值是 400ms
             * 系统默认 LongPress 也是 500ms 左右。但地图上「拖一下看看」
             * 的动作很频繁，阈值太短会误触发；400ms 略短于系统默认，
             * 因为用户长按地图是**有明确目的**的（想看这里是什么），
             * 不像长按普通列表项那样容易误触。
             */
            override fun onLongPress(e: MotionEvent) {
                if (!gesturesEnabled) return
                /*
                 * 准星模式（2026-12-19）：
                 * 长按落在准星中心附近时，改指向**准星中心那一格**，
                 * 而不是手指实际压到的位置。
                 *
                 * 用户原话：「当进行长按十字中间那个被指着的实体就可以
                 * 精准的编辑被十字指着的实体」。
                 *
                 * 判据用 32dp 半径：比准星本身大一圈，方便手指按不准 ——
                 * 目标本来就是「屏幕正中」，差几个像素没区别。
                 */
                val hit = if (showCrosshair) {
                    val d = resources.displayMetrics.density
                    val r = 32f * d
                    val dx = e.x - width / 2f
                    val dy = e.y - height / 2f
                    dx * dx + dy * dy <= r * r
                } else {
                    false
                }
                val bx: Int
                val bz: Int
                if (hit) {
                    bx = centerBlockX
                    bz = centerBlockZ
                } else {
                    bx = (centerX + (e.x - width / 2f) * bpp).toInt()
                    bz = (centerZ + (e.y - height / 2f) * bpp).toInt()
                }
                onLongPress?.invoke(bx, bz)
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent,
                distanceX: Float, distanceY: Float,
            ): Boolean {
                if (!gesturesEnabled) return false

                /*
                 * 多选模式：单指 = 框选，双指 = 平移（2026-12-17）。
                 *
                 * ⚠️ GestureDetector 在双指期间**仍会**回调 onScroll
                 * （它只看到「有指针在移动」）。如果只判断 selectionMode，
                 * 双指平移会同时画出框选矩形 —— 用户反馈的正是这个。
                 *
                 * 判据用 multiTouch（在 ACTION_POINTER_DOWN 置位）
                 * 而不是 pointerCount：后者在两根手指落下、抬起一根之后
                 * 就变成 1，会让余下的那根手指突然开始框选。
                 */
                /*
                 * 多指期间**完全不管**（2026-12-17）。
                 *
                 * 双指平移+缩放已经由 [scaleGesture.onScale] 负责 —— 那里
                 * 用焦点位移做平移、用距离比做缩放，两者在同一帧一起应用。
                 * 如果这里再按 onScroll 平移一次，位移会被加两遍，
                 * 手感就是「拖一点、跑很远」，也就是用户说的「一起干起来」。
                 *
                 * 只在**确认为单指**时接管：
                 *   · multiTouch == false   → 整段手势没出现第二根手指
                 *   · pointerCount <= 1     → 此刻确实只有一根
                 */
                if (multiTouch || e2.pointerCount > 1) return true

                if (selectionMode) {
                    val (bx, bz) = screenToBlock(e2.x, e2.y)
                    dragToX = bx
                    dragToZ = bz
                    invalidate()
                    return true
                }

                // 手指往左移（distanceX>0）→ 视野往右走
                centerX += distanceX * bpp
                centerZ += distanceY * bpp
                /*
                 * 一滑动就立刻通知（2026-12-20 改）。
                 *
                 * 用户原话：「如果我去定位玩家，当前的时候我定位完后一点击
                 * 进行拖动，那么那个按钮不会归位成未定位的状态，而是必须
                 * 等待手松开了才会去计算，我的想法是只要定位完后玩家一滑动，
                 * 那么就应该立即变成未定位的状态」。
                 *
                 * 原来只在 ACTION_UP 通知，拖动全程按钮还是「已定位」的样子。
                 * 现在第一帧滚动就通知；外部的 setLocateFound 有去重，
                 * 连续调用不会重复刷新。
                 */
                if (!userMoveNotified) {
                    userMoveNotified = true
                    onUserMovedViewport?.invoke()
                }
                notifyViewport()
                invalidate()
                return true
            }

            /**
             * 单击（2026-12-25）：命中结构图标 → 弹结构信息/复制/传送指令。
             *
             * 多选模式下不用（单击是选区块）。胶囊半径按 22dp 图标一半
             * 再放大 1.5 倍，手指按不准也能点到。
             */
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!gesturesEnabled || selectionMode) return false
                val cb = onStructureTap ?: return false
                if (!showStructures) return false
                val list = structureHitList
                if (list.isEmpty()) return false
                val density = resources.displayMetrics.density
                val r = 22f * density
                var best: StructureGroup? = null
                var bestD = r * r
                for (g in list) {
                    val sx = width / 2f + ((g.x - centerX) / bpp).toFloat()
                    val sy = height / 2f + ((g.z - centerZ) / bpp).toFloat()
                    val dx = e.x - sx; val dy = e.y - sy
                    val d = dx * dx + dy * dy
                    if (d <= bestD) { bestD = d; best = g }
                }
                val g = best ?: return false
                cb.invoke(g.members)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!gesturesEnabled) return false

                /*
                 * 多选模式下双击缩放必须禁用（2026-12-17）。
                 *
                 * 用户反馈：「当我在进行多选的时候，就是单点点块的时候，
                 * 会导致地图的缩放，这个是不应该的」。
                 *
                 * 原因：连续点两个区块选/取消，系统会把它判成双击 →
                 * 走 onDoubleTap → 地图缩放。但用户的意思明明是
                 * 「把这两个区块选上」，不是「放大」。
                 *
                 * 多选模式下缩放只能靠双指捏合。
                 */
                if (selectionMode) return false

                val target = if (abs(bpp - DEFAULT_BPP) < 0.05f) DEFAULT_BPP / 4f else DEFAULT_BPP
                zoomAround(e.x, e.y, target / bpp)
                invalidate()
                return true
            }
        })
    }

    private val scaleGesture by lazy {
        ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!gesturesEnabled) return false
                lastFocusX = detector.focusX
                lastFocusZ = detector.focusY
                return true
            }

            /**
             * 缩放 + 平移，二合一（2026-12-17）。
             *
             * ## 为什么要合并
             * 用户反馈：「双指平移时有概率和缩放一起干起来」。
             *
             * 原来这是两套独立逻辑：
             * ```
             * 缩放 → onScale 按焦点缩放（焦点下方不动）
             * 平移 → onScroll 平移视口
             * ```
             * 但双指期间 `scaleGesture.isInProgress == true`，
             * 分发那里会**跳过 onScroll** —— 平移整个丢失。
             * 于是用户的感受是「想平移，结果地图只会缩放，位置还不跟手」。
             *
             * ## 现在的算法
             * 把双指手势拆成两个正交分量，**同一帧里一起应用**：
             * ```
             * ① 焦点位移 (dx, dy)   → 平移视口
             * ② 两指间距变化 factor → 围绕**当前焦点**缩放
             * ```
             * 先平移再缩放，顺序很重要：缩放锚点用的是「平移后的焦点」，
             * 这样手指按住的那块地形在整个过程中都不会漂。
             */
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!gesturesEnabled) return false

                val fx = detector.focusX
                val fz = detector.focusY

                // ① 焦点位移 = 平移。两指整体移动时 scaleFactor 接近 1，
                //    这一段就承担全部平移量。
                val dx = fx - lastFocusX
                val dz = fz - lastFocusZ
                /*
                 * 缩放/双指平移也算「用户动过画面」（2026-12-20）。
                 * 到位后立刻通知，不必等手指抬起。
                 */
                zoomedThisGesture = true
                if (!userMoveNotified) {
                    userMoveNotified = true
                    onUserMovedViewport?.invoke()
                }
                if (dx != 0f || dz != 0f) {
                    centerX -= dx * bpp
                    centerZ -= dz * bpp
                }
                lastFocusX = fx
                lastFocusZ = fz

                // ② 围绕当前焦点缩放（zoomAround 内部会 notifyViewport）
                //    detector.scaleFactor > 1 表示两指分开（放大），bpp 要变小
                zoomAround(fx, fz, 1f / detector.scaleFactor)

                notifyViewport()
                invalidate()
                return true
            }
        })
    }

    /** 以屏幕点 ([px], [py]) 为锚点缩放：该点下方的方块保持不动。 */
    private fun zoomAround(px: Float, py: Float, bppFactor: Float) {
        val old = bpp
        val target = (old * bppFactor).coerceIn(MIN_BPP, MAX_BPP)
        if (target == old) return

        // 锚点当前对应的方块坐标
        val anchorBlockX = centerX + (px - width / 2f) * old
        val anchorBlockZ = centerZ + (py - height / 2f) * old

        bpp = target

        // 反解新的中心，让同一个方块仍落在 (px,py)
        centerX = anchorBlockX - (px - width / 2f) * target
        centerZ = anchorBlockZ - (py - height / 2f) * target
        notifyViewport()
    }

    // ── 数据接口 ──

    /** 设置主图层。会自动订阅它的完成回调。 */
    /**
     * 设置玩家位置（U5-1，2026-12-08）。
     *
     * 传 null 表示「不显示」（没有数据 / 不在当前维度）。
     */
    /** 屏幕坐标 → 方块坐标。给长按菜单、将来的选区工具共用。 */
    /**
     * 屏幕中心准星（2026-12-19）。
     *
     * 用户原话：「屏幕中心十字是可以用于将滑动地图，然后指向地图中的
     * 某一个实体。当进行长按十字中间那个被指着的实体就可以精准的编辑
     * 被十字指着的实体」。
     *
     * 所以它不只是装饰：
     *   · 划动地图 = 移动准星指向的位置
     *   · 长按准星中心 = 对「被指着的那一格」弹菜单
     *
     * 默认**关闭**（用户要求「默认是不开启十字功能」），
     * 开关在 MapSettings.crosshairEnabled。
     */
    var showCrosshair: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /** 准星图标（延迟加载，见 drawCrosshair）。 */
    private var crosshairDrawable: android.graphics.drawable.Drawable? = null

    /** 准星当前指向的方块坐标（屏幕中心 = 视口中心）。 */
    fun crosshairBlock(): Pair<Int, Int> = centerBlockX to centerBlockZ

    /**
     * 画中心准星。
     *
     * ## 形状（2026-12-20 改）
     * 用户原话：「关于那个箭头不是像游戏那样四个边都有一根竖，而是必须
     * 像个十字一样中间没有断掉的那种十字」。
     *
     * 所以是**完整连通**的两笔：一条横线 + 一条竖线，在中心交叉。
     * 上一版画的是四段短线、中间留空 —— 那更像「瞄准镜分划」，
     * 不是十字。
     *
     * ## 为什么还是双层描边
     * 纯白在雪地/云层上看不见，纯黑在基岩/深板岩上又看不见。
     * 深色外圈 + 白色内芯，任何底色上都能分辨。
     * 线端用方头（Cap.BUTT）而不是圆头 —— 圆头会让十字四端看起来
     * 像被磨圆了，不像游戏里的准星。
     */
    /**
     * 画中心准星（2026-12-20 换成图标）。
     *
     * 用户提供了 `crosshair.xml`：黑白双层 —— 外层深灰描边、内层白色。
     * 这种「双色」画法比程序里手绘一条线更稳：无论地形是雪地（亮）
     * 还是深板岩（暗），总有一层能看见。
     *
     * ## 为什么还要在代码里兜底
     * drawable 加载失败（资源被裁、或用户机型的 vector 支持有坑）时
     * 回落到手绘十字，而不是「准星开关打开了但什么都看不见」。
     */
    private fun drawCrosshair(canvas: Canvas, cx: Float, cy: Float) {
        if (crosshairDrawable == null) {
            crosshairDrawable = try {
                androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_crosshair)
            } catch (_: Throwable) {
                null
            }
        }
        val d = crosshairDrawable
        if (d != null) {
            /*
             * 尺寸固定 28dp：准星是用来「指」的，太大挡地形，
             * 太小又对不准。原图 48dp 在手机上过于醒目。
             */
            val size = (28 * resources.displayMetrics.density).toInt()
            d.setBounds(
                (cx - size / 2f).toInt(), (cy - size / 2f).toInt(),
                (cx + size / 2f).toInt(), (cy + size / 2f).toInt(),
            )
            d.draw(canvas)
            return
        }

        // ── 兜底：手绘十字 ──
        val dd = resources.displayMetrics.density
        val half = 11f * dd
        val stroke = 1.6f * dd
        val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke + 1.8f * dd
            color = 0xB0000000.toInt()
            strokeCap = Paint.Cap.BUTT
        }
        val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = 0xFFFFFFFF.toInt()
            strokeCap = Paint.Cap.BUTT
        }
        fun cross(p: Paint) {
            canvas.drawLine(cx - half, cy, cx + half, cy, p)
            canvas.drawLine(cx, cy - half, cx, cy + half, p)
        }
        cross(outer)
        cross(inner)
    }

    fun screenToBlock(sx: Float, sy: Float): Pair<Int, Int> {
        val bx = (centerX + (sx - width / 2f) * bpp).toInt()
        val bz = (centerZ + (sy - height / 2f) * bpp).toInt()
        return bx to bz
    }

    fun setPlayerPosition(x: Double?, z: Double?) {
        if (playerX == x && playerZ == z) return
        playerX = x
        playerZ = z
        invalidate()
    }

    /**
     * 设置玩家头像。
     *
     * 现在传进来的是内置图；将来从皮肤解析出真头像时也走这个入口，
     * 不需要改绘制逻辑。
     */
    fun setPlayerAvatar(bmp: android.graphics.Bitmap?) {
        playerAvatar = bmp
        invalidate()
    }

    fun setTileSource(src: TileSource?) {
        source?.setInvalidation(null)
        source = src
        src?.setInvalidation { post { invalidate() } }
        wantedSigSource = ""
        invalidate()
    }

    /** 设置底图层（种子地形）。可为 null。 */
    fun setBaseSource(src: TileSource?) {
        baseSource?.setInvalidation(null)
        baseSource = src
        src?.setInvalidation { post { invalidate() } }
        wantedSigBase = ""
        invalidate()
    }

    /** 把视口移到指定方块。 */
    fun centerOn(blockX: Int, blockZ: Int) {
        // 跳转后立刻记一笔：否则「回到玩家」之后那片区域不算浏览过
        markViewportVisited()
        centerX = blockX.toDouble()
        centerZ = blockZ.toDouble()
        notifyViewport()
        invalidate()
    }

    /** 手动设缩放（blocks per pixel）。 */
    /**
     * 让指定方块范围正好铺满视口（2026-12-09）。
     *
     * ## 为什么留 8% 边距
     * 正好贴边时，最外圈区块的描边会被裁掉一半，看起来像地图没加载完。
     * 留一点余量，外圈是完整的一格。
     *
     * ## 为什么取 max(bppX, bppZ)
     * bpp 是「一个方块占多少像素」——数值越大看得越远。
     * 要同时装下宽和高，必须按**更吃空间**的那一轴来，否则另一轴会溢出。
     */
    fun fitBlockRange(minX: Int, maxX: Int, minZ: Int, maxZ: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (maxX < minX || maxZ < minZ) return

        val spanX = (maxX - minX + 1).coerceAtLeast(1).toFloat()
        val spanZ = (maxZ - minZ + 1).coerceAtLeast(1).toFloat()

        val pad = 0.92f
        val bppX = spanX / (w * pad)
        val bppZ = spanZ / (h * pad)
        val fit = maxOf(bppX, bppZ).coerceIn(MIN_BPP, MAX_BPP)

        centerX = (minX + maxX) / 2.0
        centerZ = (minZ + maxZ) / 2.0
        bpp = fit
        notifyViewport()
        invalidate()
    }

    fun setBpp(value: Float) {
        bpp = value.coerceIn(MIN_BPP, MAX_BPP)
        notifyViewport()
        invalidate()
    }

    val currentBpp: Float get() = bpp
    val centerBlockX: Int get() = centerX.toInt()
    val centerBlockZ: Int get() = centerZ.toInt()

    private fun notifyViewport() {
        onViewportChanged?.invoke(centerX.toInt(), centerZ.toInt(), bpp)
        if (showStructures) requestStructureFind(immediate = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        notifyViewport()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        /*
         * 手势禁用时**照样返回 true**（消费事件），只是不移动视口。
         *
         * 返回 false 会让事件往上冒，被 ViewPager / 底部导航之类的
         * 父容器接走 —— 在空页面上左右划会切页面，比「划不动」更让人困惑。
         */
        if (!gesturesEnabled) return true

        /*
         * 记录「正在快速操作」（2026-12-13）。
         *
         * 拖动/缩放期间，底层数据源暂停生成新瓦片 —— 用户看到的
         * 是快速滑过的画面，等停下来才有意义。这能显著减少
         * 前后台一起算的压力（用户反馈疯狂拖拽会把系统内存拖垮，
         * 系统开始杀其他后台应用）。
         *
         * 200ms 无操作后视为「停下」，恢复生成。
         */
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN -> markInteracting()
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> markIdleSoon()
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                downX = event.x
                downY = event.y
                val (bx, bz) = screenToBlock(event.x, event.y)
                downBlockX = bx
                downBlockZ = bz
                if (selectionMode) {
                    // 记下框选起点；松手时若没移动，就当成「点选区块」
                    dragFromX = bx
                    dragFromZ = bz
                    dragToX = bx
                    dragToZ = bz
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                /*
                 * 第二根手指落下 = 用户要缩放/平移，不是框选（2026-12-17）。
                 *
                 * 立刻作废框选预览，并把整段手势标记成多指 ——
                 * 后面哪怕只剩一根手指，「松手提交框选」也不能发生，
                 * 否则就会凭空多出一块根本没拖过的选区。
                 */
                multiTouch = true
                dragFromX = null
                dragFromZ = null
                dragToX = null
                dragToZ = null
                invalidate()
            }

            MotionEvent.ACTION_POINTER_UP -> {
                /*
                 * 抬起一根、还剩一根：手势仍在进行中。
                 * 这里**不**重置 multiTouch —— 双指平移完接着用单指平移
                 * 是自然的连贯动作，不该在中途突然变成框选。
                 * 真正重置要等整段手势结束（ACTION_UP）。
                 */
            }

            MotionEvent.ACTION_UP -> {
                if (selectionMode && !multiTouch) finishSelectionGesture(event)
                /*
                 * 手势结束（2026-12-20 改）。
                 *
                 * 「用户动过画面」的判定已经挪到 onScroll 的第一帧，
                 * 这里只把标志复位，供下一次手势使用。
                 * 若整段手势是纯点击（没滚动），则在这里补一次通知 ——
                 * 用户可能是点了缩放手势之外的操作，画面没动，
                 * 但按语义也不算「还在跟随玩家」。
                 */
                if (!userMoveNotified) {
                    // 没滚动 → 可能是缩放或纯点击，交给 scale 那边判断；
                    // 这里只在有缩放时才补发
                    if (zoomedThisGesture) onUserMovedViewport?.invoke()
                }
                userMoveNotified = false
                zoomedThisGesture = false
                dragFromX = null
                dragFromZ = null
                dragToX = null
                dragToZ = null
                multiTouch = false
            }

            MotionEvent.ACTION_CANCEL -> {
                dragFromX = null
                dragFromZ = null
                dragToX = null
                dragToZ = null
                multiTouch = false
                invalidate()
            }
        }

        scaleGesture.onTouchEvent(event)

        /*
         * 手势分配（2026-12-17）。
         *
         * 仍然用 isInProgress 做门槛（而不是 pointerCount）：
         * GestureDetector 需要**连续的**事件流才能正确判断「这一次是
         * 长按 / 双击 / 拖动」。如果双指期间完全不喂事件，等抬起一根
         * 再喂，它会拿旧起点和新位置算成一次大位移 —— 表现为画面猛跳。
         *
         * 重复位移不会发生：onScroll 内部已经用 multiTouch 拦掉了
         * 多指期间的平移，双指平移只由 onScale 做一次。
         */
        if (!scaleGesture.isInProgress) gesture.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        // 手势结束才记足迹：拖动过程中每帧都写会白白烧 CPU
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            markViewportVisited()
        }
        return true
    }

    /**
     * 多选模式下松手时的判定（2026-12-17）。
     *
     * ```
     * 位移很小（< 8dp）→ 这是一次「点按」：选/取消那一块所在的区块
     * 位移够大         → 这是一次「框选」：范围内区块全部加入
     * ```
     *
     * 阈值用 8dp 而不是 0：手指按下时总会有几像素抖动，
     * 严格判定会让「点一下」几乎永远变成「框选一个小区域」。
     */
    private fun finishSelectionGesture(event: MotionEvent) {
        val fx = dragFromX
        val fz = dragFromZ
        dragFromX = null
        dragFromZ = null
        dragToX = null
        dragToZ = null

        if (fx == null || fz == null) {
            invalidate()
            return
        }

        val density = resources.displayMetrics.density
        val moved = hypot(event.x - downX, event.y - downY) > 8f * density

        if (!moved) {
            // 点按：切换按下位置所在区块
            toggleChunk(downBlockX shr 4, downBlockZ shr 4)
        } else {
            val (bx, bz) = screenToBlock(event.x, event.y)
            addChunksInRange(fx, fz, bx, bz)
            invalidate()
        }
    }

    /**
     * 正在快速操作（拖动/缩放）时为 true。
     *
     * 数据源据此暂停生成 —— 值不值得算，等手指停下来再说。
     */
    @Volatile
    var interacting: Boolean = false
        private set

    /** 拖动状态变化回调；控制器据此暂停/恢复数据源。 */
    var onInteractionChanged: ((Boolean) -> Unit)? = null

    private val idleRunnable = Runnable {
        interacting = false
        onInteractionChanged?.invoke(false)
        // 恢复后重新通知一次，让数据源把当前视口排进队列
        invalidate()
    }

    private fun markInteracting() {
        if (!interacting) {
            interacting = true
            onInteractionChanged?.invoke(true)
        }
        removeCallbacks(idleRunnable)
    }

    private fun markIdleSoon() {
        removeCallbacks(idleRunnable)
        postDelayed(idleRunnable, 200L)
    }

    // ── 绘制 ──

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF0E141B.toInt())

        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val src = source
        if (src == null || !src.isReady()) {
            drawCenteredText(canvas, context.getString(R.string.map_waiting_data), w / 2f, h / 2f)
            return
        }

        val px = w / 2f
        val py = h / 2f
        activeScale = scaleFor(bpp)

        // 底图层先画，主图层盖上去
        baseSource?.let { if (it.isReady()) drawLayer(canvas, px, py, it, activeScale, slot = 1) }
        drawLayer(canvas, px, py, src, activeScale, slot = 0)
        /*
         * 群系高亮遮罩（2026-12-12 重做）。
         *
         * 不再走瓦片管线：它是一张和视口同尺寸的位图，按「这个像素
         * 是不是选中的群系」直接决定灰 / 透明。没有请求队列、没有缓存键、
         * 没有版本号 —— 之前那套状态机的 bug 全部不适用。
         */
        if (showBiomes) drawBiomeMask(canvas)
        if (showSlime) drawSlimeChunks(canvas, px, py)

        if (showChunkGrid) drawChunkGrid(canvas, px, py)
        // 边界描边独立于网格开关：网格关掉时更需要它来分辨「探索到哪」
        drawChunkBoundary(canvas, px, py)

        // 选区叠在网格/描边之上：它是用户当前操作的对象，必须显眼
        drawSelection(canvas, px, py)

        // 结构推演层：在实体之下（实体是存档里真实存在的）
        drawStructures(canvas, px, py)

        // 实体叠在描边之上：描边是背景参照，实体是内容
        drawEntities(canvas, px, py)

        // 玩家标记画在最上层：它是最需要一眼看到的东西
        drawPlayerMarker(canvas, px, py)

        // 准星在最顶：用户要靠它瞄准实体
        if (showCrosshair) drawCrosshair(canvas, px, py)

        if (missingTiles > 0) drawLoading(canvas, w, h)
    }

    /**
     * 画选区（2026-12-17）。
     *
     * ## 三态
     * ```
     * 只定了一个点  → 那个方块描一个小框 + 十字准心
     * 两端都定了    → 整块半透明填充 + 边框 + 右上角尺寸标签
     * 没有选区      → 什么都不画
     * ```
     *
     * 边框用 2dp 描边：1px 在高分屏上几乎看不见，太粗又会盖住地形。
     */
    private fun drawSelection(canvas: Canvas, px: Float, py: Float) {
        val density = resources.displayMetrics.density

        /*
         * 世界坐标 → 屏幕像素。
         *
         * ⚠️ bpp 是 Double、px/py 是 Float，混算会推成 Double，
         * 而 Canvas.drawRect 只收 Float（2026-12-17 编译错误）。
         */
        val fBpp = bpp.toFloat()
        fun sx(bx: Int): Float = px + ((bx - centerX) / bpp).toFloat()
        fun sz(bz: Int): Float = py + ((bz - centerZ) / bpp).toFloat()

        /*
         * ① 已选区块（2026-12-17 重做）。
         *
         * 按区块整格画，不是按方块 —— 用户选中的单位就是区块，
         * 画成方块尺寸会让人以为自己选了一小块地。
         */
        if (selectedChunks.isNotEmpty()) {
            val chunkPx = 16f / bpp
            for (k in selectedChunks) {
                val cx = (k ushr 32).toInt()
                val cz = (k and 0xFFFFFFFFL).toInt()
                val left = sx(cx shl 4)
                val top = sz(cz shl 4)
                // 太小的格子（缩到很小）只画边框，不然整片糊成一块
                if (chunkPx >= 3f) {
                    canvas.drawRect(left, top, left + chunkPx, top + chunkPx, selFillPaint)
                }
                canvas.drawRect(left, top, left + chunkPx, top + chunkPx, selStrokePaint)
            }
        }

        /*
         * ② 拖动中的框选预览。
         *
         * 只在拖动过程中存在（松手就提交成区块）。矩形按方块边界画，
         * 让用户看清「从哪格到哪格」，而不是预估要选哪些区块。
         */
        val fx = dragFromX
        val fz = dragFromZ
        val tx = dragToX
        val tz = dragToZ
        if (selectionMode && fx != null && fz != null && tx != null && tz != null) {
            val x0 = sx(minOf(fx, tx))
            val z0 = sz(minOf(fz, tz))
            // 终点方块本身包含在内
            val x1 = sx(maxOf(fx, tx)) + 1f / fBpp
            val z1 = sz(maxOf(fz, tz)) + 1f / fBpp

            canvas.drawRect(x0, z0, x1, z1, selFillPaint)
            canvas.drawRect(x0, z0, x1, z1, selStrokePaint)

            // 尺寸标签（按区块算，因为最终选中的是区块）
            val ccx = (maxOf(fx, tx) shr 4) - (minOf(fx, tx) shr 4) + 1
            val ccz = (maxOf(fz, tz) shr 4) - (minOf(fz, tz) shr 4) + 1
            val label = if (resources.configuration.locales[0].language == "zh")
                "$ccx × $ccz 区块" else "$ccx × $ccz chunks"
            val tw = selLabelPaint.measureText(label)
            val pad = 4f * density
            val lh = selLabelPaint.textSize + pad * 2
            val ly = (z0 - lh - pad).let { if (it < 0f) z1 + pad else it }
            canvas.drawRect(x0, ly, x0 + tw + pad * 2, ly + lh, selLabelBgPaint)
            canvas.drawText(
                label, x0 + pad, ly + lh - pad - selLabelPaint.descent(), selLabelPaint,
            )
        }
    }

    /**
     * 画一层瓦片。
     *
     * 与 SeedCraft `MapView.drawLayer` 对齐，但去掉了「向父级回退」那段：
     * 父级回退靠 `scale / 4` 命中更粗的缓存，只有在缩放切换瞬间有用，
     * 而我们的 [scaleFor] 已经保证不会出现空档（见那里的注释）。
     * 少一段代码就少一处内存泄漏点。
     */
    private fun drawLayer(
        canvas: Canvas,
        px: Float,
        py: Float,
        layer: TileSource,
        scale: Int,
        slot: Int,          // 0 = 主层，1 = 种子底图，2 = 群系
    ) {
        val isBase = slot != 0
        val cells = layer.tileCells()
        val cellScale = max(1, layer.blocksPerCell(scale))
        val tileBlocks = cells.toDouble() * cellScale

        // 视野对应的方块范围（含预取边距）
        val halfW = (width / 2f + PREFETCH_MARGIN_PX) * bpp
        val halfH = (height / 2f + PREFETCH_MARGIN_PX) * bpp
        val left = centerX - halfW
        val right = centerX + halfW
        val top = centerZ - halfH
        val bottom = centerZ + halfH

        val tx0 = floor(left / tileBlocks).toInt()
        val tx1 = floor(right / tileBlocks).toInt()
        val tz0 = floor(top / tileBlocks).toInt()
        val tz1 = floor(bottom / tileBlocks).toInt()

        /*
         * 告诉数据源视野中心，供它给请求排优先级（近的先出）。
         *
         * 只对存档层有意义 —— 种子层是 CPU 推演、每块耗时相近，
         * 且都在主线程之外排队，排序收益不明显。
         * 这里统一调用，种子层忽略即可（它没实现 setViewCenter）。
         */
        if (!isBase) {
            (layer as? SaveTiles)?.setViewCenter(
                (tx0 + tx1) / 2,
                (tz0 + tz1) / 2,
            )
        }

        // 更新 wanted（签名没变就不动，避免每帧分配）
        val sig = "${layer.generationId()}:$scale:$cellScale:$tx0:$tx1:$tz0:$tz1"
        val lastSig = if (slot == 1) wantedSigBase else wantedSigSource
        if (sig != lastSig) {
            if (slot == 1) wantedSigBase = sig else wantedSigSource = sig
            layer.setWanted(buildKeys(layer, scale, tx0, tx1, tz0, tz1))
        }

        var missing = 0
        var total = 0
        val oldAlpha = mapPaint.alpha
        if (slot == 1) mapPaint.alpha = 204   // 推演地形当背景，略透明

        for (tz in tz0..tz1) {
            for (tx in tx0..tx1) {
                val blockX = tx * tileBlocks
                val blockZ = tz * tileBlocks
                val sx = px + ((blockX - centerX) / bpp).toFloat()
                val sy = py + ((blockZ - centerZ) / bpp).toFloat()
                val size = (tileBlocks / bpp).toFloat()
                dst.set(sx, sy, sx + size, sy + size)

                /*
                 * 先判断是否在屏幕内，再决定「画不画」和「算不算进度」。
                 *
                 * ⚠️ 注意顺序：**预取边距内的瓦片必须照常 request**，
                 * 只是不画。
                 * 早期版本在这里写 `if (屏幕外) continue`，结果预取区永远
                 * 不会发起请求 —— 边距形同虚设，一滑动就整屏空白再等半天。
                 */
                val onScreen = dst.right >= 0f && dst.bottom >= 0f &&
                        dst.left <= width && dst.top <= height

                val bmp = layer.get(scale, tx, tz)
                if (bmp != null) {
                    if (onScreen) canvas.drawBitmap(bmp, null, dst, mapPaint)
                    if (onScreen && slot == 0) total++
                    continue
                }

                // 没缓存 → 投递。屏内屏外都要投，屏外那群正是预取
                layer.request(scale, tx, tz)
                if (slot != 0 || !onScreen) continue

                total++
                // 没画出来：统一刷成未探索色，避免闪烁的空白
                canvas.drawRect(dst, emptyPaint)
                missing++
            }
        }

        if (slot == 1) mapPaint.alpha = oldAlpha
        if (slot == 0) {
            missingTiles = missing
            loadTotal = total
            loadDone = total - missing
        }
    }

    private fun buildKeys(
        layer: TileSource,
        scale: Int,
        tx0: Int, tx1: Int,
        tz0: Int, tz1: Int,
    ): List<String> {
        val out = ArrayList<String>((tx1 - tx0 + 1) * (tz1 - tz0 + 1))
        for (tz in tz0..tz1) {
            for (tx in tx0..tx1) out.add(layer.key(scale, tx, tz))
        }
        return out
    }

    /**
     * 当前应使用的采样档位。
     *
     * ## 为什么是 4 的幂
     * 相邻档位正好 4 倍，一块 128 采样的瓦片在粗档覆盖 4 倍边长，
     * 于是粗档的 1 块 = 细档的 4×4 块。缩放时视觉上是「逐渐变粗」，
     * 不会有 2 倍那种半粗不细的中间态。
     *
     * ## 阈值为什么是 bpp × 1.5
     * 目标：**一个采样点落在 1.5~6 个屏幕像素上**。
     *   · 小于 1.5px → 采样点比像素还密，白算
     *   · 大于 6px  → 能看出明显的方块感，像马赛克
     * 取 1.5 而不再往上，是为了让「放大」尽早上更细的档（更清晰）；
     * 代价是瓦片生成更频繁，由 LRU + wanted 过滤兜住。
     *
     * ## 与 BedrockMap 的关系
     * BedrockMap 的档位是 2 的幂，且**缩小立即切、放大等 120ms**。
     * 这里只有同步的状态判断（`onDraw` 用了新档位就立刻请求），
     * 即「两个方向都立即」——
     * 因为我们的瓦片来自 LevelDB 而不是 GPU 图集，
     * 没有「旧图集露出灰块」的问题：没画出来的那块直接刷未探索色，
     * 反而比留着旧档更清楚。
     *
     * 如果以后接了 T4 的种子层（CPU 推演，较慢），
     * 再把「放大延迟切换」加进 [SaveTiles.request] 侧即可。
     */
    private fun scaleFor(bpp: Float): Int {
        var s = SCALES[0]
        while (s < SCALES[SCALES.size - 1] && s < bpp * 1.5f) {
            s *= 2
        }
        return s
    }

    /**
     * 区块边界：只描「已存在区块 与 不存在区块 之间」那条线。
     *
     * ## 为什么不用网格代替
     * 网格是均匀的（每 16 方块一条），看不出存档的**形状**；
     * 描边是沿着数据的轮廓走的，一眼就能看出探索到哪、
     * 哪一块是断开的飞地。
     *
     * ## 为什么要有 60000 上限
     * 缩得很远时，一屏可能盖住几十万个区块，
     * 每个都要做 4 次 mask 查询 —— 那是几百万次调用，必然卡顿。
     * 超过上限就直接不画：那个尺度下线条也糊成一片了。
     */
    private fun drawChunkBoundary(canvas: Canvas, px: Float, py: Float) {
        val mask = chunkMask ?: return
        if (!showLoadedBoundary && !showVisitedBoundary) return

        val chunkPx = 16f / bpp
        if (chunkPx < MIN_BOUNDARY_CHUNK_PX) return

        val halfW = width / 2f * bpp
        val halfH = height / 2f * bpp
        val cx0 = floor((centerX - halfW) / 16.0).toInt() - 1
        val cx1 = floor((centerX + halfW) / 16.0).toInt() + 1
        val cz0 = floor((centerZ - halfH) / 16.0).toInt() - 1
        val cz1 = floor((centerZ + halfH) / 16.0).toInt() + 1

        val count = (cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1)
        if (count > 60_000L) return

        /*
         * 两条线分开画，各自的判断条件和画笔都不同：
         *
         *   ① 已加载（粉）—— hasChunk：数据库里确实解析出了非透明方块
         *   ② 浏览足迹（青）—— isKnown：App 查过这个区块（不管有没有数据）
         *
         * ⚠️ 顺序有讲究：青色先画、粉色后画。
         *    青色范围更大且经常把粉色整个包住，若反过来，
         *    粉色会被青色覆盖掉一半，看着像「粉色缺了一段」。
         */
        if (showVisitedBoundary) {
            drawOutline(canvas, mask, cx0, cx1, cz0, cz1, px, py, visited = true)
        }
        if (showLoadedBoundary) {
            drawOutline(canvas, mask, cx0, cx1, cz0, cz1, px, py, visited = false)
        }
    }

    /**
     * 画一圈轮廓。
     *
     * 只在「自己在内、邻居不在」的那一侧落线 —— 连续区域的内部
     * 因此不会出现任何线，只有最外沿那一圈。
     *
     * @param visited true = 问 [ChunkMask.isKnown]（浏览过），
     *                false = 问 [ChunkMask.hasChunk]（有数据）
     */
    private fun drawOutline(
        canvas: Canvas,
        mask: ChunkMask,
        cx0: Int, cx1: Int, cz0: Int, cz1: Int,
        px: Float, py: Float,
        visited: Boolean,
    ) {
        val paint = if (visited) visitedBoundaryPaint else loadedBoundaryPaint
        val size = 16f / bpp
        val inside: (Int, Int) -> Boolean =
            if (visited) { cx, cz -> visitedChunks.contains(packChunk(cx, cz)) }
            else { cx, cz -> mask.hasChunk(cx, cz) }

        for (cz in cz0..cz1) {
            for (cx in cx0..cx1) {
                if (!inside(cx, cz)) continue
                val l = px + ((cx * 16.0 - centerX) / bpp).toFloat()
                val tp = py + ((cz * 16.0 - centerZ) / bpp).toFloat()
                val r = l + size
                val b = tp + size

                if (!inside(cx - 1, cz)) canvas.drawLine(l, tp, l, b, paint)
                if (!inside(cx + 1, cz)) canvas.drawLine(r, tp, r, b, paint)
                if (!inside(cx, cz - 1)) canvas.drawLine(l, tp, r, tp, paint)
                if (!inside(cx, cz + 1)) canvas.drawLine(l, b, r, b, paint)
            }
        }
    }

    /**
     * 区块网格。
     *
     * 与旧版的三点区别：
     * 1. **不再依赖 Bitmap**——线只画在视野内，与瓦片无关
     * 2. **分级降噪**——细线间距 < [MIN_MINOR_GAP_PX] 时整级跳过
     * 3. **粗线每 [MAJOR_CHUNKS] 区块一条**，缩得再小也保留
     *
     * 与 SeedCraft `MapView.drawGrid` 的差别：它把「区块边界」和「网格」
     * 分成两个方法（前者按 mask 描边，后者画线），
     * 这里暂时只做网格；边界描边等 T2 接 ChunkMask 时再加。
     */
    /**
     * 画区块坐标标签（U5-1，2026-12-08）。
     *
     * ## 参照 btr
     * btr 在每条粗线交叉处写 `(-768, -832)` —— 数字是**区块坐标**，
     * 不是方块坐标。截图里那些 `-768 / -832` 就是它。
     *
     * ## 为什么是区块坐标而不是方块坐标
     * 网格线本身按区块画，标签标在交叉点上，两者一一对应。
     * 用方块坐标的话数字会是 -12288 这种四位数，既长又对不齐网格。
     *
     * ## 抽稀
     * 缩得很小时，一个屏幕能装上百条粗线。全标会糊成一片。
     * 所以按「步长」抽：标签间距不足 [MIN_LABEL_GAP_PX] 就把步长翻倍，
     * 直到够宽为止。效果是缩小时标签自动变稀，而不是消失。
     */
    private fun drawChunkGridLabels(canvas: Canvas, px: Float, py: Float, chunkPx: Float) {
        /*
         * 粗线间距（像素）= 每 MAJOR_CHUNKS 个区块的宽度。
         * 小于 1px 说明缩得太狠，标什么都是噪音。
         */
        var stepChunks = MAJOR_CHUNKS
        var gapPx = chunkPx * stepChunks
        if (gapPx <= 0f) return

        while (gapPx < MIN_LABEL_GAP_PX && stepChunks < 4096) {
            stepChunks *= 2
            gapPx = chunkPx * stepChunks
        }
        if (gapPx <= 0f) return

        labelPaint.textSize = 11f * resources.displayMetrics.density
        labelStrokePaint.textSize = labelPaint.textSize
        labelStrokePaint.strokeWidth = 3f * resources.displayMetrics.density

        // 视野内的区块范围
        val halfW = width / 2f * bpp
        val halfH = height / 2f * bpp
        val cx0 = floor((centerX - halfW) / 16.0).toInt()
        val cx1 = floor((centerX + halfW) / 16.0).toInt() + 1
        val cz0 = floor((centerZ - halfH) / 16.0).toInt()
        val cz1 = floor((centerZ + halfH) / 16.0).toInt() + 1

        /*
         * 对齐到 stepChunks 的整数倍，保证标签不会随拖动乱跳。
         *
         * 用显式的 Long 除法 + 负数修正，而不是 Math.floorDiv：
         * 后者是 API 24+，本项目 minSdk 23。
         */
        fun alignDown(v: Int, step: Int): Int {
            val q = v / step
            return if (v % step != 0 && v < 0) (q - 1) * step else q * step
        }
        val startX = alignDown(cx0, stepChunks)
        val startZ = alignDown(cz0, stepChunks)

        // 安全上限：即使步长算错也不至于画上万条
        var guard = 0

        var cz = startZ
        while (cz <= cz1 && guard < 400) {
            var cx = startX
            while (cx <= cx1 && guard < 400) {
                val sx = px + ((cx * 16.0 - centerX) / bpp).toFloat()
                val sy = py + ((cz * 16.0 - centerZ) / bpp).toFloat()

                // 只画屏幕内的，且避开最上边缘（贴边看不清）
                if (sx >= 0 && sx <= width && sy >= 0 && sy <= height) {
                    val text = "($cx, $cz)"
                    val tx = sx + 4f * resources.displayMetrics.density
                    val ty = sy + labelPaint.textSize + 2f * resources.displayMetrics.density

                    canvas.drawText(text, tx, ty, labelStrokePaint)
                    canvas.drawText(text, tx, ty, labelPaint)
                }

                cx += stepChunks
                guard++
            }
            cz += stepChunks
            if (guard < 400) guard++ else break
        }
    }

    private fun drawChunkGrid(canvas: Canvas, px: Float, py: Float) {
        val chunkPx = 16f / bpp
        if (chunkPx < 1f) return   // 一个区块不到 1px，画了也没信息

        val drawMinor = chunkPx >= MIN_MINOR_GAP_PX

        // 视野内的区块范围
        val halfW = width / 2f * bpp
        val halfH = height / 2f * bpp
        val cx0 = floor((centerX - halfW) / 16.0).toInt()
        val cx1 = floor((centerX + halfW) / 16.0).toInt() + 1
        val cz0 = floor((centerZ - halfH) / 16.0).toInt()
        val cz1 = floor((centerZ + halfH) / 16.0).toInt() + 1

        // 线越多越慢，给个上限。一屏最多约 200×200 区块，够用
        if ((cx1 - cx0).toLong() * (cz1 - cz0) > 250_000L) return

        // ① 细线
        if (drawMinor) {
            for (c in cx0..cx1) {
                if (c % MAJOR_CHUNKS == 0) continue
                val x = px + ((c * 16.0 - centerX) / bpp).toFloat()
                if (x < 0 || x > width) continue
                canvas.drawLine(x, 0f, x, height.toFloat(), minorGridPaint)
            }
            for (r in cz0..cz1) {
                if (r % MAJOR_CHUNKS == 0) continue
                val y = py + ((r * 16.0 - centerZ) / bpp).toFloat()
                if (y < 0 || y > height) continue
                canvas.drawLine(0f, y, width.toFloat(), y, minorGridPaint)
            }
        }

        // ② 粗线 —— 同样过密就不画
        if (chunkPx * MAJOR_CHUNKS < MIN_MAJOR_GAP_PX) return
        for (c in cx0..cx1) {
            if (c % MAJOR_CHUNKS != 0) continue
            val x = px + ((c * 16.0 - centerX) / bpp).toFloat()
            if (x < 0 || x > width) continue
            canvas.drawLine(x, 0f, x, height.toFloat(), majorGridPaint)
        }
        for (r in cz0..cz1) {
            if (r % MAJOR_CHUNKS != 0) continue
            val y = py + ((r * 16.0 - centerZ) / bpp).toFloat()
            if (y < 0 || y > height) continue
            canvas.drawLine(0f, y, width.toFloat(), y, majorGridPaint)
        }
        // 坐标标签画在网格之上（U5-1）
        if (showGridLabels) drawChunkGridLabels(canvas, px, py, chunkPx)
    }

    /** 右上角加载提示。 */
    /**
     * 画玩家标记（U5-1，2026-12-08）。
     *
     * ## 为什么画「圆形头像 + 白边 + 投影」
     * 直接贴一张方形 player 头像，在花花绿绿的地形上很难认出来 ——
     * 那张图本身就是 8×8 的像素脸，和草地的纹理太像。
     * 加一圈白边和一层投影，能让它在任何背景上都跳出来。
     *
     * 这也是 btr 的做法：它用的是地图标记图钉，我们用头像更直观。
     */
    /**
     * 画史莱姆区块（2026-12-10）。
     *
     * 绿色半透明方块叠在地形上。判定结果按区块缓存 ——
     * MT19937 每个区块要初始化 624 个状态，每帧重算会明显掉帧。
     */
    private fun drawSlimeChunks(canvas: Canvas, px: Float, py: Float) {
        val chunkPx = 16f / bpp
        if (chunkPx < MIN_BOUNDARY_CHUNK_PX) return

        val halfW = width / 2f * bpp
        val halfH = height / 2f * bpp
        val cx0 = floor((centerX - halfW) / 16.0).toInt() - 1
        val cx1 = floor((centerX + halfW) / 16.0).toInt() + 1
        val cz0 = floor((centerZ - halfH) / 16.0).toInt() - 1
        val cz1 = floor((centerZ + halfH) / 16.0).toInt() + 1

        if ((cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1) > 60_000L) return

        for (cz in cz0..cz1) {
            for (cx in cx0..cx1) {
                val key = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
                val slime = synchronized(slimeCache) {
                    slimeCache.getOrPut(key) { SlimeChunks.isSlime(cx, cz) }
                }
                if (!slime) continue

                val l = px + ((cx * 16.0 - centerX) / bpp).toFloat()
                val t = py + ((cz * 16.0 - centerZ) / bpp).toFloat()
                canvas.drawRect(l, t, l + chunkPx, t + chunkPx, slimePaint)
            }
        }
    }

    /**
     * 画结构标记（2026-12-23）。
     *
     * 每个结构一个彩色圆点 + 单字母缩写。不用图标资源 ——
     * 项目里没有对应的 drawable，而且结构种类多，自绘能保证
     * 「换主题不改色」。
     *
     * ## 和实体的关键区别
     * 结构是**按种子推演**出来的（不一定真的生成了 —— 群系不对时
     * 就不会生成）。所以这一层默认关闭，由用户手动开。
     */
        private val structureBadgeBgPaint = Paint().apply {
        color = 0xCC000000.toInt()
        isAntiAlias = true
    }
    private val structureBadgeTextPaint = Paint().apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
        isFakeBoldText = true
    }

    private fun drawStructures(canvas: Canvas, px: Float, py: Float) {
        if (!showStructures) return
        val seed = worldSeed ?: return

        val kinds = StructureFinder.Kind.ofDim(structureDim)
        if (kinds.isEmpty()) return

        val density = resources.displayMetrics.density
        val size = 22f * density
        val half = size / 2f

        val halfW = width / 2f * bpp
        val halfH = height / 2f * bpp
        val x0 = floor(centerX - halfW).toInt()
        val x1 = kotlin.math.ceil(centerX + halfW).toInt()
        val z0 = floor(centerZ - halfH).toInt()
        val z1 = kotlin.math.ceil(centerZ + halfH).toInt()

        /*
         * 抽稀：缩得越远，画面里结构越多。按世界坐标做固定格子，
         * 每格只画一个（和实体层同一套思路），避免一屏几十个重在一起。
         */
        val cell = structureDedupCell(bpp)
        var drawn = 0

        /*
         * 只画后台算好的点（2026-12-24）。
         *
         * 以前这里在 onDraw 里**每帧**调 StructureFinder.find —— 而
         * wasm 版结构（地牢/化石/矿脉/洞穴/岩浆池/末地折跃门/金苹果）
         * 实测很贵（地牢 32×32 区块 ≈ 4.4 秒），一帧跑一次直接 ANR。
         * 现在由 [requestStructureFind] 在后台算，这里只读结果。
         */
        if (structurePoints.isEmpty()) {
            // 还没算完 → 让后台算一次，算完会 invalidate 重画
            requestStructureFind(immediate = true)
            return
        }
        /*
         * 去重按「种类」分开（2026-12-25）。
         *
         * 以前 occupied 是跨种类共用的一个集合 —— 1:1 缩放下格宽约
         * 72 方块，村庄和神庙挨着时只有先遍历到的那个能画出来，
         * 别的种类被当成「重复」丢掉了（用户：「只显示那固定几个」）。
         */
        /*
         * 分组（2026-12-28）：**同一坐标**可能有多个结构（比如一个
         * 区块里同时有普通化石和钻石化石、或者洞穴和矿脉叠在一起）。
         * 不再「后到的直接丢掉」，而是按精确 (x,z) 放进同一组：
         * 组内数量 >1 时在图标右上角画数字角标，点击弹出列表让用户选。
         *
         * 注意：抽稀（按种类分格）还是保留的 —— 缩远了同种结构太密
         * 仍然只留一个；但那个位置上的其它结构不会被连带藏掉（它们
         * 各自有各自的坐标，只有坐标完全一样才合并）。
         */
        val occupiedByKind = HashMap<String, HashSet<Long>>()
        // 精确坐标 → 组（同位置多个结构合并成一个图标 + 数字角标）
        val groups = LinkedHashMap<Long, ArrayList<StructureFinder.Found>>()
        val hit = ArrayList<StructureGroup>()
        // 先收集所有通过过滤的结构（算好 variant/label），再分组绘制
        val prepared = ArrayList<StructureFinder.Found>()
        for (f in structurePoints) {
            if (prepared.size >= 400) break
            val k = f.kind
            if (!StructureFinder.Kind.visibleAt(k, bpp)) continue
            val fx = f.x; val fz = f.z
            val sx = px + ((fx - centerX) / bpp).toFloat()
            val sy = py + ((fz - centerZ) / bpp).toFloat()
            if (sx < -half || sx > width + half ||
                sy < -half || sy > height + half) continue

            /* 群系过滤（2026-12-23 第二次）：结构位置只是候选 */
            /*
             * 种子源：存档模式在 baseSource（底图），种子预览模式
             * 直接是主图层（source）—— 以前只查 baseSource，预览下为
             * null，群系过滤被整段跳过，于是海里也刷满村庄/沉船。
             */
            val seedSrc = (baseSource as? SeedTerrainSource)
                ?: (source as? SeedTerrainSource)
            var bio = -1
            val needBio = k.biomes.isNotEmpty() || k == StructureFinder.Kind.RAVINE
            if (needBio && seedSrc != null) {
                val bkey = (seed xor (fx.toLong() shl 32) xor (fz.toLong() and 0xFFFFFFFFL))
                bio = synchronized(structureBiomeCache) {
                    if (structureBiomeCache.size > 16384) structureBiomeCache.clear()
                    structureBiomeCache.getOrPut(bkey) { seedSrc.biomeAt(fx, fz) }
                }
                if (k.biomes.isNotEmpty() && bio >= 0 && bio !in k.biomes) continue
            }

            /* 变体（图标 + 标题文字） */
            val variant: String? = when {
                k == StructureFinder.Kind.VILLAGE && f.variant == "zombie" -> "zombie"
                k == StructureFinder.Kind.VILLAGE && bio >= 0 -> when (bio) {
                    2 -> "desert"
                    35 -> "savanna"
                    12 -> "snowy"
                    5, 19, 30, 31 -> "taiga"
                    else -> f.variant
                }
                k == StructureFinder.Kind.RAVINE -> {
                    val under = bio >= 0 && bio in OCEAN_BIOMES
                    when {
                        under && f.mega -> "underwater_special"
                        f.mega -> "special"
                        under -> "underwater"
                        else -> f.variant
                    }
                }
                /* 海底废墟（2026-12-28）：large / cluster 由 oceanRuinInfo 给出 */
                k == StructureFinder.Kind.OCEAN_RUIN -> when (val info = oceanRuinInfoFor(f, bio)) {
                    null -> f.variant
                    else -> if (info.first) "special" else "small"
                }
                else -> f.variant
            }
            val oceanInfo = if (k == StructureFinder.Kind.OCEAN_RUIN)
                oceanRuinInfoFor(f, bio) else null
            val oceanLarge = oceanInfo?.first ?: false
            val oceanCluster = oceanInfo?.second ?: 0

            var label = if (k == StructureFinder.Kind.OCEAN_RUIN) {
                oceanRuinLabel(variant, bio, oceanLarge, oceanCluster)
            } else {
                buildStructureLabel(k, variant, f.count, bio, f.thickness)
            }
            /*
             * 村庄细节（2026-12-28，Chunkbase 1.26.71 的 Buildings /
             * Weaponsmith chests）：在村庄群系名字后面再带一段标记。
             *   武器匠宝箱 > 0 → " · 武器匠宝箱"
             *   建筑数 >= 20  → " · 大型村庄（20+ 建筑）"
             * 用户：「就直接在对应的村庄群系后面名称再带一个这种消息就行」。
             */
            if (k == StructureFinder.Kind.VILLAGE) {
                val typeIdx = when (variant) {
                    "desert" -> 1
                    "savanna" -> 2
                    "snowy" -> 3
                    "taiga" -> 4
                    else -> 0
                }
                val vkey = ((f.x shr 4).toLong() shl 40) xor
                    ((f.z shr 4).toLong() shl 20) xor
                    (typeIdx.toLong() shl 16) xor structureVer.code.toLong()
                val vc = synchronized(villageCountCache) {
                    if (villageCountCache.size > 8192) villageCountCache.clear()
                    villageCountCache.getOrPut(vkey) {
                        SeedTerrainSource.wasmVillageCounts(
                            seed, structureVer.code, f.x shr 4, f.z shr 4, typeIdx,
                        ) ?: IntArray(0)
                    }
                }
                if (vc != null) {
                    val zh = resources.configuration.locales[0].language == "zh"
                    val wc = vc.getOrElse(0) { 0 }
                    val bld = vc.getOrElse(1) { 0 }
                    if (wc > 0) {
                        label += if (zh) " · 武器匠宝箱" else " · Weaponsmith Chest"
                    }
                    if (bld >= 20) {
                        label += if (zh) " · 大型村庄（20+ 建筑）"
                                 else " · Large Village (20+ Buildings)"
                    }
                }
            }
            val nf = f.copy(
                variant = variant, label = label,
                count = if (k == StructureFinder.Kind.OCEAN_RUIN) oceanCluster else f.count,
            )
            prepared.add(nf)
        }

        /*
         * 分组绘制：
         *  · 同种类按固定格抽稀（缩远了不堆满屏）—— 被抽稀的直接不画；
         *  · 精确同一坐标（x,z）的多个结构合并成一组，只画第一个，
         *    组大小 >1 时在图标右上角画数字角标；
         *  · 点击时把整组交给页面弹列表选择。
         */
        for (nf in prepared) {
            val k = nf.kind
            if (!StructureFinder.Kind.visibleAt(k, bpp)) continue
            val gx = floor(nf.x / cell).toInt()
            val gy = floor(nf.z / cell).toInt()
            val occKey = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
            val occ = occupiedByKind.getOrPut(k.id) { HashSet(64) }
            val exactKey = (nf.x.toLong() shl 32) or (nf.z.toLong() and 0xFFFFFFFFL)
            val existing = groups[exactKey]
            if (existing != null) {
                existing.add(nf)
                continue
            }
            if (!occ.add(occKey)) continue   // 同种抽稀掉的，不画
            val group = ArrayList<StructureFinder.Found>(2)
            group.add(nf)
            groups[exactKey] = group

            val sx = px + ((nf.x - centerX) / bpp).toFloat()
            val sy = py + ((nf.z - centerZ) / bpp).toFloat()
            val bmp = structureIcon(k, nf.variant)
            if (bmp != null) {
                canvas.drawBitmap(
                    bmp, null,
                    android.graphics.RectF(sx - half, sy - half, sx + half, sy + half),
                    entityPaint,
                )
            } else {
                structureTextPaint.textSize = 11f * density
                structureTextPaint.color = android.graphics.Color.WHITE
                val ty = sy - (structureTextPaint.descent() + structureTextPaint.ascent()) / 2f
                canvas.drawText(structureLabel(k), sx, ty, structureTextPaint)
            }
            drawn++
            hit.add(StructureGroup(nf.x, nf.z, group))
        }
        // 画角标（组大小在循环结束后才是最终的）
        for (g in hit) {
            if (g.members.size <= 1) continue
            val sx = px + ((g.x - centerX) / bpp).toFloat()
            val sy = py + ((g.z - centerZ) / bpp).toFloat()
            drawStructureBadge(canvas, sx + half * 0.7f, sy - half * 0.7f, g.members.size, density)
        }
        structureHitList = hit
    }

    /** 结构图标右上角的数字角标。 */
    private fun drawStructureBadge(
        canvas: Canvas, cx: Float, cy: Float, count: Int, density: Float,
    ) {
        val r = 8f * density
        canvas.drawCircle(cx, cy, r, structureBadgeBgPaint)
        structureBadgeTextPaint.textSize = 9f * density
        val text = if (count > 99) "99+" else count.toString()
        val ty = cy - (structureBadgeTextPaint.descent() + structureBadgeTextPaint.ascent()) / 2f
        canvas.drawText(text, cx, ty, structureBadgeTextPaint)
    }

    /**
     * 结构弹窗标题（2026-12-28）：按变体/大小/群系拼出更具体的名字。
     *
     * 用户：「有的是平原村庄，有的是沙漠村庄……而不是一概全部标记为
     * 村庄」「洞穴有分大中小……还有繁茂洞穴/硫磺洞穴/深暗之域/冰洞」
     * 「地牢是骷髅、蜘蛛、僵尸」「废弃营地有带铜箱子的」等等。
     */
    /**
     * 海底废墟标签（2026-12-28）：
     *   Large, Warm Ruin with Cluster (6 small ruins) / Small, Cold Ruin
     * 冷暖从落点群系判断（冷水：海洋/深海/冷水/冻洋类），
     * 大型/小型 + 集群大小由 [StructureFinder.oceanRuinInfo] 算出。
     */
    /** 海底废墟 info（带缓存）。 */
    private fun oceanRuinInfoFor(f: StructureFinder.Found, bio: Int): Pair<Boolean, Int> {
        val cx = f.x shr 4; val cz = f.z shr 4
        val b = if (bio >= 0) bio else 0
        val ck = ((cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)) xor (b.toLong() shl 48)
        return synchronized(oceanRuinSpecialCache) {
            if (oceanRuinSpecialCache.size > 8192) oceanRuinSpecialCache.clear()
            oceanRuinSpecialCache.getOrPut(ck) {
                StructureFinder.oceanRuinInfo(worldSeed ?: 0L, cx, cz, b)
            }
        }
    }

    private fun oceanRuinLabel(
        variant: String?, bio: Int, large: Boolean, cluster: Int,
    ): String {
        val zh = resources.configuration.locales[0].language == "zh"
        // 暖水海洋 44/45/47/48（cubiomes id：warm_ocean/lukewarm/deep_warm/deep_lukewarm）
        val warm = bio == 44 || bio == 45 || bio == 47 || bio == 48
        val sizeZh = if (large) "大型" else "小型"
        val sizeEn = if (large) "Large" else "Small"
        val tempZh = if (warm) "暖水" else "冷水"
        val tempEn = if (warm) "Warm" else "Cold"
        if (cluster > 0) {
            return if (zh) "${sizeZh}${tempZh}废墟群（$cluster 个小废墟）"
                   else "$sizeEn, $tempEn Ruin with Cluster ($cluster small ruins)"
        }
        return if (zh) "${sizeZh}${tempZh}废墟" else "$sizeEn, $tempEn Ruin"
    }

    private fun buildStructureLabel(
        k: StructureFinder.Kind, variant: String?, count: Int, bio: Int,
        thickness: Float? = null,
    ): String {
        val zh = resources.configuration.locales[0].language == "zh"
        fun pick(zhS: String, enS: String) = if (zh) zhS else enS
        val caveSize: String
        val caveSizeEn: String
        when {
            count < 600 -> { caveSize = "小型"; caveSizeEn = "small" }
            count < 1800 -> { caveSize = "中型"; caveSizeEn = "medium" }
            count < 5400 -> { caveSize = "大型"; caveSizeEn = "large" }
            else -> { caveSize = "巨大"; caveSizeEn = "huge" }
        }
        val oreSize: String
        val oreSizeEn: String
        when {
            count < 6 -> { oreSize = "小型"; oreSizeEn = "small" }
            count < 9 -> { oreSize = "中型"; oreSizeEn = "medium" }
            else -> { oreSize = "大型"; oreSizeEn = "large" }
        }
        val caveBiome = when {
            variant == null -> null
            variant.startsWith("lush") -> pick("繁茂洞穴", "Lush Cave")
            variant.startsWith("dripstone") -> pick("溶洞", "Dripstone Cave")
            variant.startsWith("sulfur") -> pick("硫磺洞穴", "Sulfur Cave")
            variant.startsWith("ice") -> pick("冰洞", "Ice Cave")
            variant.startsWith("deepdark") -> pick("深暗之域", "Deep Dark")
            else -> null
        }
        return when (k) {
            StructureFinder.Kind.VILLAGE -> when (variant) {
                "zombie" -> pick("僵尸村庄", "Zombie Village")
                "desert" -> pick("沙漠村庄", "Desert Village")
                "savanna" -> pick("热带草原村庄", "Savanna Village")
                "snowy" -> pick("雪原村庄", "Snowy Village")
                "taiga" -> pick("针叶林村庄", "Taiga Village")
                else -> pick("平原村庄", "Plains Village")
            }
            StructureFinder.Kind.IGLOO -> if (variant == "basement")
                pick("带地下室的雪屋", "Igloo (with basement)")
            else pick("无地下室的雪屋", "Igloo (without basement)")
            StructureFinder.Kind.DUNGEON -> when (variant) {
                "spider" -> pick("地牢（蜘蛛）", "Dungeon (Spider)")
                "skeleton" -> pick("地牢（骷髅）", "Dungeon (Skeleton)")
                "zombie" -> pick("地牢（僵尸）", "Dungeon (Zombie)")
                else -> pick("地牢", "Dungeon")
            }
            StructureFinder.Kind.CAVE -> {
                val base = if (zh) "洞穴（$caveSize" else "Cheese Cave ($caveSizeEn"
                if (caveBiome != null) {
                    if (zh) "$base · $caveBiome）" else "$base in $caveBiome)"
                } else {
                    if (zh) "$base）" else "$base)"
                }
            }
            StructureFinder.Kind.LAVA_POOL -> when (variant) {
                "surface" -> pick("地表岩浆池", "Surface Lava Pool")
                "underground" -> pick("地下岩浆湖", "Underground Lava Lake")
                else -> pick("被岩浆淹没的洞穴", "Lava-Flooded Cave")
            }
            StructureFinder.Kind.ORE_VEIN -> {
                val ore = if (variant == "copper") pick("铜矿脉", "Copper Vein")
                          else pick("铁矿脉", "Iron Vein")
                if (zh) "$ore（$oreSize）" else "$ore ($oreSizeEn)"
            }
            StructureFinder.Kind.FOSSIL -> when (variant) {
                "diamond" -> pick("钻石化石", "Diamond Fossil")
                "coal" -> pick("煤炭化石", "Coal Fossil")
                else -> pick("普通化石", "Fossil")
            }
            StructureFinder.Kind.FOSSIL_NETHER -> if (variant == "ghast")
                pick("下界化石（带失水恶魂）", "Nether Fossil (Dried Ghast)")
            else pick("下界化石", "Nether Fossil")
            StructureFinder.Kind.ABANDONED_CAMP -> if (variant == "copper")
                pick("带铜箱的废弃营地", "Abandoned Camp (Copper Chest)")
            else pick("废弃营地", "Abandoned Camp")
            StructureFinder.Kind.RUINED_PORTAL -> when (variant) {
                "giant" -> pick("巨型废弃传送门", "Giant Ruined Portal")
                "underground" -> pick("地下废弃传送门", "Ruined Portal (underground)")
                else -> pick("地表废弃传送门", "Ruined Portal")
            }
            StructureFinder.Kind.BASTION -> when (variant) {
                "hoglin_stable" -> pick("堡垒遗迹（野猪兽棚）", "Bastion (Stables)")
                "treasure" -> pick("堡垒遗迹（宝藏室）", "Bastion (Treasure)")
                "bridge" -> pick("堡垒遗迹（桥）", "Bastion (Bridge)")
                else -> pick("堡垒遗迹（居住区）", "Bastion (Housing units)")
            }
            StructureFinder.Kind.END_CITY ->
                if (variant == "noship") pick("末地城（无船）", "End City (no ship)")
                else pick("末地城（带船）", "End City (with ship)")
            StructureFinder.Kind.OCEAN_RUIN -> {
                // 海底废墟的 variant 由调用方另算（special/large/small），
                // 这里仅给默认名字；详细标签由 oceanRuinLabel 生成
                pick("海底废墟", "Ocean Ruin")
            }
            StructureFinder.Kind.RAVINE -> {
                val mega = variant == "special" || variant == "underwater_special"
                val under = variant == "underwater" || variant == "underwater_special"
                val base = when {
                    mega && under -> pick("水下巨型峡谷", "Underwater Mega Ravine")
                    mega -> pick("巨型峡谷", "Mega Ravine")
                    under -> pick("水下峡谷", "Underwater Ravine")
                    else -> pick("峡谷", "Ravine")
                }
                if (thickness != null) {
                    val w = String.format(java.util.Locale.US, "%.1f", thickness)
                    if (zh) "$base（宽度 $w）" else "$base (Width: $w)"
                } else base
            }
            else -> if (zh) k.zhName else k.enName
        }
    }

    /**
     * 结构 → 图标（2026-12-23）。
     *
     * 图标来自 `seedmap/assets/pois.webp` —— 那是 Chunkbase 的结构图标
     * 精灵图（253×212，69 个图标）。已按它的坐标表 `Fm` 切成独立 PNG
     * 放进 `res/drawable-nodpi/ic_struct_*.png`。
     *
     * 之前一版用的是实体图标（村民/女巫……），能用但不是「结构自己的
     * 图标」—— 用户要求换成真正的结构图标。
     */
    private fun structureIcon(k: StructureFinder.Kind, variant: String? = null): android.graphics.Bitmap? {
        val res = when (k) {
            StructureFinder.Kind.VILLAGE -> when (variant) {
                "zombie" -> R.drawable.ic_struct_village_zombie
                "desert" -> R.drawable.ic_struct_village_desert
                "savanna" -> R.drawable.ic_struct_village_savanna
                "snowy" -> R.drawable.ic_struct_village_snowy
                "taiga" -> R.drawable.ic_struct_village_taiga
                else -> R.drawable.ic_struct_village
            }
            StructureFinder.Kind.WITCH_HUT -> R.drawable.ic_struct_witch_hut
            StructureFinder.Kind.DESERT_TEMPLE -> R.drawable.ic_struct_desert_temple
            StructureFinder.Kind.JUNGLE_TEMPLE -> R.drawable.ic_struct_jungle_temple
            StructureFinder.Kind.IGLOO -> when (variant) {
                "basement" -> R.drawable.ic_struct_igloo_basement
                else -> R.drawable.ic_struct_igloo
            }
            StructureFinder.Kind.TRIAL_CHAMBER -> R.drawable.ic_struct_trial_chamber
            StructureFinder.Kind.RUINED_PORTAL -> when (variant) {
                "giant" -> R.drawable.ic_struct_ruined_portal_giant
                "underground" -> R.drawable.ic_struct_ruined_portal
                else -> R.drawable.ic_struct_ruined_portal
            }
            StructureFinder.Kind.SHIPWRECK -> R.drawable.ic_struct_shipwreck
            StructureFinder.Kind.OCEAN_RUIN -> when (variant) {
                "special" -> R.drawable.ic_struct_ocean_ruin_special
                else -> R.drawable.ic_struct_ocean_ruin
            }
            StructureFinder.Kind.OCEAN_MONUMENT -> R.drawable.ic_struct_ocean_monument
            StructureFinder.Kind.WOODLAND_MANSION -> R.drawable.ic_struct_mansion
            StructureFinder.Kind.PILLAGER_OUTPOST -> R.drawable.ic_struct_outpost
            StructureFinder.Kind.ANCIENT_CITY -> R.drawable.ic_struct_ancient_city
            StructureFinder.Kind.TRAIL_RUIN -> R.drawable.ic_struct_trail_ruin
            StructureFinder.Kind.MINESHAFT -> R.drawable.ic_struct_mineshaft
            StructureFinder.Kind.NETHER_FORTRESS -> R.drawable.ic_struct_nether_fortress
            /*
             * 堡垒遗迹（2026-12-26 修默认）：Chunkbase getImg 在不知道
             * 类型时返回 units（"units" 是 else 分支），不是 bastion.png。
             */
            StructureFinder.Kind.BASTION -> when (variant) {
                "hoglin_stable" -> R.drawable.ic_struct_bastion_stables
                "treasure" -> R.drawable.ic_struct_bastion_treasure
                "bridge" -> R.drawable.ic_struct_bastion_bridge
                else -> R.drawable.ic_struct_bastion_units
            }
            /*
             * 末地城（2026-12-26 修）：Chunkbase 的 getImg 是
             * hasShip==null||hasShip → ship；只有明确没有船才 default。
             * 以前我们默认画没船的，正好反了。hasShip 由 wasm s_a 查
             * （variant == "noship" 时用无船图标）。
             */
            StructureFinder.Kind.END_CITY -> when (variant) {
                "noship" -> R.drawable.ic_struct_end_city
                else -> R.drawable.ic_struct_end_city_ship
            }
            StructureFinder.Kind.STRONGHOLD -> R.drawable.ic_struct_stronghold
            StructureFinder.Kind.BURIED_TREASURE -> R.drawable.ic_struct_buried_treasure
            StructureFinder.Kind.DESERT_WELL -> R.drawable.ic_struct_desert_well
            StructureFinder.Kind.AMETHYST_GEODE -> R.drawable.ic_struct_amethyst
            StructureFinder.Kind.RUINED_PORTAL_NETHER -> R.drawable.ic_struct_ruined_portal
            StructureFinder.Kind.ABANDONED_CAMP -> when (variant) {
                "copper" -> R.drawable.ic_struct_abandoned_camp_copper
                else -> R.drawable.ic_struct_abandoned_camp
            }
            StructureFinder.Kind.RAVINE -> when (variant) {
                "underwater" -> R.drawable.ic_struct_ravine_underwater
                "underwater_special" -> R.drawable.ic_struct_ravine_underwater_special
                "special" -> R.drawable.ic_struct_ravine_special
                else -> R.drawable.ic_struct_ravine
            }
            /*
             * 地牢（2026-12-26 修默认）：Chunkbase 的 getImg 是
             * zombie/skeleton/其它一律 spider —— 未知时画蜘蛛，
             * 不是 generic dungeon（那张网格图 Chunkbase 实际不用）。
             */
            StructureFinder.Kind.DUNGEON -> when (variant) {
                "skeleton" -> R.drawable.ic_struct_dungeon_skeleton
                "zombie" -> R.drawable.ic_struct_dungeon_zombie
                else -> R.drawable.ic_struct_dungeon_spider
            }
            StructureFinder.Kind.FOSSIL -> R.drawable.ic_struct_fossil
            /*
             * 下界化石（2026-12-26 修）：默认是普通化石（骨头）——
             * 只有 hasDriedGhast 才用恶魂图标。以前全画恶魂，反了。
             */
            StructureFinder.Kind.FOSSIL_NETHER -> when (variant) {
                "ghast" -> R.drawable.ic_struct_fossil_ghast
                else -> R.drawable.ic_struct_fossil
            }
            /*
             * 矿脉按类型换图标（2026-12-25）：
             * 之前用紫水晶图标是错的 —— Chunkbase 用 raw-copper / raw-iron。
             */
            StructureFinder.Kind.ORE_VEIN -> when (variant) {
                "copper" -> R.drawable.ic_struct_raw_copper
                "iron" -> R.drawable.ic_struct_raw_iron
                else -> R.drawable.ic_struct_raw_iron
            }
            /*
             * 洞穴（2026-12-26）：按群系 + 大小换图标。
             * variant: null / "lush" / "dripstone" / "sulfur" / "ice" /
             *          "deepdark"（+ "_special" 表示 huge）。
             * 以前只有 cave-default；现在 5 种群系 + 星号版都用上了。
             */
            StructureFinder.Kind.CAVE -> when (variant) {
                "lush" -> R.drawable.ic_struct_cave_lush
                "lush_special" -> R.drawable.ic_struct_cave_lush_special
                "dripstone" -> R.drawable.ic_struct_cave_dripstone
                "dripstone_special" -> R.drawable.ic_struct_cave_dripstone_special
                "sulfur" -> R.drawable.ic_struct_cave_sulfur
                "sulfur_special" -> R.drawable.ic_struct_cave_sulfur_special
                "ice" -> R.drawable.ic_struct_cave_ice
                "ice_special" -> R.drawable.ic_struct_cave_ice_special
                "deepdark" -> R.drawable.ic_struct_cave_deepdark
                "deepdark_special" -> R.drawable.ic_struct_cave_deepdark_special
                "special" -> R.drawable.ic_struct_cave_special
                else -> R.drawable.ic_struct_cave
            }
            /*
             * 岩浆池（2026-12-26）：我们现在只实现了「被岩浆淹没的洞穴」
             * 这一类（wasm 的 i_a 是 JS 的 cave 部分；地表湖 / 地下湖来自
             * 另一个 finder，还没接）—— 所以用 cave-lava 图标，而不是
             * 通用 lava.png。等接上 surface/underground 再按 variant 分。
             */
            StructureFinder.Kind.LAVA_POOL -> when (variant) {
                "surface" -> R.drawable.ic_struct_lava_surface
                "underground" -> R.drawable.ic_struct_lava_underground
                else -> R.drawable.ic_struct_cave_lava
            }
            StructureFinder.Kind.END_GATEWAY -> R.drawable.ic_struct_end_gateway
            StructureFinder.Kind.GOLDEN_APPLE -> R.drawable.ic_struct_golden_apple
            StructureFinder.Kind.SPAWN -> R.drawable.ic_struct_spawn
        }
        return structureIcons.getOrPut(res) {
            try {
                android.graphics.BitmapFactory.decodeResource(resources, res)
            } catch (_: Throwable) {
                null
            }
        }
    }

    /** 结构图标缓存（key = 资源 id）。 */
    private val structureIcons = HashMap<Int, android.graphics.Bitmap?>()

    /**
     * 结构落点的群系缓存（key = 坐标 + 种子的混合值）。
     * 上限 4096，超出直接清空 —— 它只是省重复计算，不是数据。
     */
    private val structureBiomeCache = HashMap<Long, Int>()

    /** 换世界 / 换版本时清掉群系缓存（旧的群系判定不再有效）。 */
    fun clearStructureBiomeCache() {
        synchronized(structureBiomeCache) { structureBiomeCache.clear() }
        synchronized(villageCountCache) { villageCountCache.clear() }
        synchronized(oceanRuinSpecialCache) { oceanRuinSpecialCache.clear() }
    }

    /*
     * ── 结构查找的后台化（2026-12-24）──
     *
     * 用户反馈：点「结构」直接无响应（ANR）。
     *
     * 因为 drawStructures 原来在 onDraw 里**每帧同步**调
     * StructureFinder.find —— 而 wasm 版的结构（地牢/化石/矿脉/洞穴/
     * 岩浆池/末地折跃门/金苹果）实测很贵：
     *   地牢   32×32 区块 ≈ 4.4 秒（128×128 ≈ 100 秒）
     *   岩浆池 128×128  ≈ 12.9 秒
     *   洞穴   128×128  ≈ 6.4 秒
     * 在 UI 线程上跑一遍就是 ANR。
     *
     * 现在：
     *   · 结构列表由后台单线程算出（[structurePool]），结果放 [structurePoints]
     *   · onDraw 只读 [structurePoints]，**不调 find**
     *   · 视口/筛选/版本变化 → 防抖 200ms 后在后台重算（拖动中沿用旧结果）
     */

    /**
     * 结构点（2026-12-25 重做缓存）。
     *
     * 之前：视口一变（拖动 / 抽屉开合导致 onSizeChanged）就按整个
     * 视口范围重算，并且把 structurePoints 整个替换 —— 用户看到
     * 「滑一下就重新算一遍」。
     *
     * 现在：按 16 区块（256 方块）一格的瓦片缓存结果。
     *   · 已经算过的瓦片记在 [structureTileDone]，永不清（除非换种子 /
     *     维度 / 版本 / 筛选）
     *   · 平移/缩放/尺寸变化只补「新出现的瓦片」，已加载的不再重算
     *   · 结果按 (kind,x,z) 去重后追加到 [structurePoints]
     * 和实体层一样：只有大退重开（或换世界）才需要重新等。
     */
    @Volatile
    private var structurePoints: List<StructureFinder.Found> = emptyList()
    private val structurePointKeys: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val structureTileDone: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val structureTileInflight: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /*
     * 结构点缓存上限（2026-12-31）。
     *
     * 之前 structurePoints / structureTileDone 只增不减 —— 用户长时间
     * 划图测试结构真实性时，几十种结构 × 成百上千个 256 方块瓦片
     * 会一直堆在内存里（系统因此弹过「应用内存异常，持续运行可能
     * 导致系统卡顿，建议退出应用」——那是手机系统提示，不是 App 弹窗）。
     *
     * 现在：超过 MAX_STRUCTURE_POINTS 时只保留当前视口外扩 1 瓦片的点，
     * 其余连同去重键一起清掉，同时清空 structureTileDone，
     * 之后回到旧区域会重新算。占用压在几 MB 以内。
     */
    private val MAX_STRUCTURE_POINTS = 20000
    @Volatile private var structKeepX0 = Int.MIN_VALUE
    @Volatile private var structKeepX1 = Int.MAX_VALUE
    @Volatile private var structKeepZ0 = Int.MIN_VALUE
    @Volatile private var structKeepZ1 = Int.MAX_VALUE

    /** 缓存签名：种子|维度|版本|筛选|排除。变了就清空上面所有缓存。 */
    private var structureCacheSig: String = ""

    /** 正在后台算的那次查找的 key（防抖 + 避免重复排队）。 */
    private var structureFindKey: String? = null

    /** 防抖：拖动停下来再算。 */
    private var structureFindDebounce: Runnable? = null

    /** 结构查找专用线程（单线程：wasm 实例有全局锁，串行即可）。 */
    private val structurePool = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "structure-find").apply { isDaemon = true }
    }

    private fun structureSig(seed: Long, dim: Int, ver: StructureFinder.Version): String =
        "$seed|$dim|${ver.code}|${structureFilter.sorted()}|$structureFilterExclude"

    private fun clearStructureCache() {
        structurePoints = emptyList()
        structurePointKeys.clear()
        structureTileDone.clear()
        structureTileInflight.clear()
    }

    /** 供控制器在 dropSession / 换世界时调用（清空结构瓦片缓存）。 */
    fun clearStructureCacheNow() {
        synchronized(structureTileDone) {
            structureCacheSig = ""
            clearStructureCache()
            structureFindKey = null
        }
    }

    /** 结构点/瓦片缓存超限时，只留当前视口附近的点（2026-12-31）。 */
    private fun trimStructurePoints() {
        val kx0 = structKeepX0; val kx1 = structKeepX1
        val kz0 = structKeepZ0; val kz1 = structKeepZ1
        val kept = ArrayList<StructureFinder.Found>(structurePoints.size)
        for (f in structurePoints) {
            if (f.x in kx0..kx1 && f.z in kz0..kz1) kept.add(f)
        }
        structurePoints = kept
        structurePointKeys.clear()
        for (f in kept) structurePointKeys.add(structurePointKey(f))
        /*
         * 已完成的瓦片标记也清掉：回到旧区域时重新算，
         * 避免 structureTileDone 这个字符串集合无限增长。
         */
        structureTileDone.clear()
        post { invalidate() }
    }

    private fun structurePointKey(f: StructureFinder.Found): Long =
        (f.x.toLong() shl 32) xor (f.z.toLong() and 0xFFFFFFFFL) xor
            (f.kind.ordinal.toLong() shl 48)

    /**
     * 计算并缓存一个瓦片（tile 是 16 区块对齐的区块坐标，16×16 区块）。
     * 返回新找到的点（不修改 structurePoints —— 调用方在主线程合并）。
     */
    private fun computeStructureTile(
        seed: Long, dim: Int, ver: StructureFinder.Version,
        kind: StructureFinder.Kind, tx: Int, tz: Int,
    ): List<StructureFinder.Found> {
        val x0 = tx * 256; val z0 = tz * 256
        val x1 = x0 + 255; val z1 = z0 + 255
        return try {
            StructureFinder.find(kind, seed, x0, z0, x1, z1, ver)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** 后台结构计算：对每个可见种类、每个可见瓦片补算（只算没算过的）。 */
    private fun requestStructureFind(immediate: Boolean) {
        if (!showStructures) return
        val seed = worldSeed ?: return
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val halfW = w / 2f * bpp
        val halfH = h / 2f * bpp
        val x0 = floor(centerX - halfW).toInt()
        val x1 = kotlin.math.ceil(centerX + halfW).toInt()
        val z0 = floor(centerZ - halfH).toInt()
        val z1 = kotlin.math.ceil(centerZ + halfH).toInt()
        // 裁剪结构点时保留的范围：视口外扩 1 个瓦片（256 方块）
        structKeepX0 = x0 - 256
        structKeepX1 = x1 + 256
        structKeepZ0 = z0 - 256
        structKeepZ1 = z1 + 256

        val dim = structureDim
        val ver = structureVer
        val sig = structureSig(seed, dim, ver)
        if (sig != structureCacheSig) {
            structureCacheSig = sig
            clearStructureCache()
        }

        /*
         * 只保留当前可见、且当前筛选允许的种类。
         */
        val kinds = StructureFinder.Kind.ofDim(dim).filter { k ->
            StructureFinder.Kind.visibleAt(k, bpp) &&
                (if (structureFilter.isEmpty()) true else {
                    val hit = k.id in structureFilter
                    if (structureFilterExclude) !hit else hit
                })
        }

        /* 可见瓦片（16 区块一格 = 256 方块）。 */
        val tx0 = Math.floorDiv(x0, 256); val tx1 = Math.floorDiv(x1, 256)
        val tz0 = Math.floorDiv(z0, 256); val tz1 = Math.floorDiv(z1, 256)
        val centerTx = (tx0 + tx1) / 2; val centerTz = (tz0 + tz1) / 2
        val tiles = ArrayList<Pair<Int, Int>>()
        for (tz in tz0..tz1) for (tx in tx0..tx1) tiles.add(Pair(tx, tz))
        tiles.sortBy { val dx = it.first - centerTx; val dz = it.second - centerTz; dx * dx + dz * dz }

        /*
         * 组装当前视口内已有的点（每帧绘制读 [structurePoints]，这里
         * 不再整体替换 —— 只把缓存里的点组一份给绘制层）。
         * 为避免列表无限增长：这里按视口过滤一次。
         */
        val newTasks = ArrayList<Triple<StructureFinder.Kind, Int, Int>>()
        for (k in kinds) {
            for ((tx, tz) in tiles) {
                val tkey = "${sig}|${k.id}|$tx|$tz"
                if (tkey in structureTileDone || tkey in structureTileInflight) continue
                newTasks.add(Triple(k, tx, tz))
            }
        }

        /*
         * 先按已有缓存刷新一次绘制结果（视口可能变了，旧的
         * structurePoints 里包含视口外的点 —— 没关系，drawStructures
         * 会按屏幕范围裁剪；这里不用做任何重算）。
         */
        if (newTasks.isEmpty()) {
            invalidate()
            return
        }

        val key = "$sig|$x0|$z0|$x1|$z1|${(bpp * 100f).toInt()}"
        if (key == structureFindKey) return
        structureFindKey = key

        val run = Runnable {
            if (structureFindKey != key) return@Runnable
            structurePool.execute {
                for ((k, tx, tz) in newTasks) {
                    val tkey = "${sig}|${k.id}|$tx|$tz"
                    if (tkey in structureTileDone || !structureTileInflight.add(tkey)) continue
                    val found = computeStructureTile(seed, dim, ver, k, tx, tz)
                    structureTileInflight.remove(tkey)
                    /* 计算期间筛选/种子可能变了 → 丢弃结果 */
                    if (structureCacheSig != sig) return@execute
                    if (structureTileDone.add(tkey) && found.isNotEmpty()) {
                        val pl = ArrayList(structurePoints)
                        var added = false
                        for (f in found) {
                            if (structurePointKeys.add(structurePointKey(f))) {
                                pl.add(f)
                                added = true
                            }
                        }
                        if (added) {
                            structurePoints = pl
                            if (pl.size > MAX_STRUCTURE_POINTS) {
                                trimStructurePoints()
                            } else {
                                post { invalidate() }
                            }
                        }
                    }
                }
            }
        }
        structureFindDebounce?.let { removeCallbacks(it) }
        structureFindDebounce = run
        if (immediate) run.run() else postDelayed(run, 200L)
    }

    /** 海底废墟 (是否大型, 集群大小) 缓存（2026-12-28）。 */
    private val oceanRuinSpecialCache =
        HashMap<Long, Pair<Boolean, Int>>()

    /** 村庄建筑/武器匠宝箱数缓存（key = chunk + type + seed 混合，2026-12-28）。 */
    private val villageCountCache = HashMap<Long, IntArray>()

    /** 海洋类群系 id（Java/cubiomes 口径），峡谷水下变体用。 */
    private val OCEAN_BIOMES = setOf(0, 24, 25, 44, 45, 46, 47, 48, 49, 10, 50)

    /** 结构去重格宽（同实体层的思路：2 的幂，跨档才变）。 */
    private fun structureDedupCell(bpp: Float): Double {
        val density = resources.displayMetrics.density
        val want = (24f * density * bpp).toDouble().coerceAtLeast(1.0)
        var c = 1.0
        while (c * 2 <= want) c *= 2.0
        return c
    }

    /** 结构的代表色。 */
    private fun structureColor(k: StructureFinder.Kind): Int = when (k) {
        StructureFinder.Kind.VILLAGE -> 0xFF8D6E63.toInt()
        StructureFinder.Kind.WITCH_HUT -> 0xFF6A1B9A.toInt()
        StructureFinder.Kind.DESERT_TEMPLE -> 0xFFC0A030.toInt()
        StructureFinder.Kind.JUNGLE_TEMPLE -> 0xFF00695C.toInt()
        StructureFinder.Kind.IGLOO -> 0xFF90CAF9.toInt()
        StructureFinder.Kind.TRIAL_CHAMBER -> 0xFF37474F.toInt()
        StructureFinder.Kind.RUINED_PORTAL -> 0xFF7B1FA2.toInt()
        StructureFinder.Kind.SHIPWRECK -> 0xFF5D4037.toInt()
        StructureFinder.Kind.OCEAN_RUIN -> 0xFF00838F.toInt()
        StructureFinder.Kind.OCEAN_MONUMENT -> 0xFF00ACC1.toInt()
        StructureFinder.Kind.WOODLAND_MANSION -> 0xFF4E342E.toInt()
        StructureFinder.Kind.PILLAGER_OUTPOST -> 0xFF795548.toInt()
        StructureFinder.Kind.ANCIENT_CITY -> 0xFF263238.toInt()
        StructureFinder.Kind.TRAIL_RUIN -> 0xFF8D6E63.toInt()
        StructureFinder.Kind.MINESHAFT -> 0xFF6D4C41.toInt()
        StructureFinder.Kind.NETHER_FORTRESS -> 0xFFB71C1C.toInt()
        StructureFinder.Kind.BASTION -> 0xFF424242.toInt()
        StructureFinder.Kind.END_CITY -> 0xFF6A1B9A.toInt()
        StructureFinder.Kind.STRONGHOLD -> 0xFFC62828.toInt()
        StructureFinder.Kind.BURIED_TREASURE -> 0xFF8D6E63.toInt()
        StructureFinder.Kind.DESERT_WELL -> 0xFFD4A53A.toInt()
        StructureFinder.Kind.AMETHYST_GEODE -> 0xFF7E57C2.toInt()
        StructureFinder.Kind.RUINED_PORTAL_NETHER -> 0xFF7B1FA2.toInt()
        StructureFinder.Kind.ABANDONED_CAMP -> 0xFF8D6E63.toInt()
        StructureFinder.Kind.RAVINE -> 0xFF546E7A.toInt()
        StructureFinder.Kind.DUNGEON -> 0xFF8D6E63.toInt()
        StructureFinder.Kind.FOSSIL -> 0xFF9E9E9E.toInt()
        StructureFinder.Kind.FOSSIL_NETHER -> 0xFF7E57C2.toInt()
        StructureFinder.Kind.ORE_VEIN -> 0xFF00695C.toInt()
        StructureFinder.Kind.CAVE -> 0xFF455A64.toInt()
        StructureFinder.Kind.LAVA_POOL -> 0xFFE65100.toInt()
        StructureFinder.Kind.END_GATEWAY -> 0xFFAB47BC.toInt()
        StructureFinder.Kind.GOLDEN_APPLE -> 0xFFFFC107.toInt()
        StructureFinder.Kind.SPAWN -> 0xFF212121.toInt()
    }

    /** 圆点上的单字母缩写。 */
    private fun structureLabel(k: StructureFinder.Kind): String = when (k) {
        StructureFinder.Kind.VILLAGE -> "村"
        StructureFinder.Kind.WITCH_HUT -> "巫"
        StructureFinder.Kind.DESERT_TEMPLE -> "沙"
        StructureFinder.Kind.JUNGLE_TEMPLE -> "丛"
        StructureFinder.Kind.IGLOO -> "雪"
        StructureFinder.Kind.TRIAL_CHAMBER -> "试"
        StructureFinder.Kind.RUINED_PORTAL -> "传"
        StructureFinder.Kind.SHIPWRECK -> "船"
        StructureFinder.Kind.OCEAN_RUIN -> "海"
        StructureFinder.Kind.OCEAN_MONUMENT -> "殿"
        StructureFinder.Kind.WOODLAND_MANSION -> "府"
        StructureFinder.Kind.PILLAGER_OUTPOST -> "塔"
        StructureFinder.Kind.ANCIENT_CITY -> "古"
        StructureFinder.Kind.TRAIL_RUIN -> "迹"
        StructureFinder.Kind.MINESHAFT -> "矿"
        StructureFinder.Kind.NETHER_FORTRESS -> "堡"
        StructureFinder.Kind.BASTION -> "堡"
        StructureFinder.Kind.END_CITY -> "城"
        StructureFinder.Kind.STRONGHOLD -> "堡"
        StructureFinder.Kind.BURIED_TREASURE -> "宝"
        StructureFinder.Kind.DESERT_WELL -> "井"
        StructureFinder.Kind.AMETHYST_GEODE -> "紫"
        StructureFinder.Kind.RUINED_PORTAL_NETHER -> "门"
        StructureFinder.Kind.ABANDONED_CAMP -> "营"
        StructureFinder.Kind.RAVINE -> "峡"
        StructureFinder.Kind.DUNGEON -> "牢"
        StructureFinder.Kind.FOSSIL -> "骨"
        StructureFinder.Kind.FOSSIL_NETHER -> "骨"
        StructureFinder.Kind.ORE_VEIN -> "矿"
        StructureFinder.Kind.CAVE -> "洞"
        StructureFinder.Kind.LAVA_POOL -> "浆"
        StructureFinder.Kind.END_GATEWAY -> "门"
        StructureFinder.Kind.GOLDEN_APPLE -> "果"
        StructureFinder.Kind.SPAWN -> "生"
    }

    private val structureDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val structureTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    /**
     * 画实体图标（2026-12-09）。
     *
     * ## 缩小时为什么还要画
     * 原来有个 `bpp > 8 就整个跳过` 的判断 —— 结果用户缩到 1:12
     * 时一个实体都看不到，看起来像功能没做。正确做法是**抽稀**
     * 而不是不画：按屏幕网格去重，同一个格子里只画一个。
     *
     * 这样缩得越远，留下的越稀疏，但始终能看出「这片有东西」。
     */
    private fun drawEntities(canvas: Canvas, px: Float, py: Float) {
        if (!showEntities || entities.isEmpty()) return

        val density = resources.displayMetrics.density
        val size = 20f * density
        val half = size / 2f
        val ctx = context
        var drawn = 0

        /*
         * 去重格必须按**世界坐标**分，不能按屏幕坐标（2026-12-09 修）。
         *
         * 之前用 sx / cell：地图一平移，格子边界跟着屏幕动，
         * 同一个实体上一帧落在 A 格、下一帧落到 B 格，一旦和别的实体
         * 撞格就被跳过 —— 表现就是「一滑动，羊驼一会儿没了一会儿又回来」。
         *
         * 改成用实体自身的世界坐标除格宽：平移时分组完全不变，
         * 只有真正进出视野才会变。
         *
         * ## 格宽为什么**不能**跟着 bpp 变（2026-12-18 修）
         * 原来写的是 `cellBlocks = size * bpp` —— 格宽随缩放连续变化，
         * 于是**同一群实体**在缩放过程中会不断重新分组：
         * 某一帧 A 和 B 同格（留下 A），下一帧格宽变了它们分到两格
         * （A、B 都画），再下一帧又并回去。用户的描述是「显示实体进行
         * 放大跟缩小会有闪烁的问题，就那种堆积在一块的」——正是这个。
         *
         * 现在格宽取**固定的世界尺寸**步进（2/4/8/16/32… 区块方块），
         * 只在跨过档位时变一次，缩放时绝大多数帧分组完全一致。
         * 档位跟当前 bpp 走，保证屏幕上一个图标格大约就是一个图标大。
         */
        val cellBlocks = dedupCellBlocks(bpp)
        val occupied = HashSet<Long>(512)

        for (e in entities) {
            if (drawn >= 300) break
            /*
             * 筛选：空集不筛（与群系筛选取同一个语义）。
             * 2026-12-20 区分包含/排除：
             *   包含 → 不在集合里的跳过
             *   排除 → 在集合里的跳过
             */
            if (entityFilter.isNotEmpty()) {
                val hit = e.typeId in entityFilter
                if (if (entityFilterExclude) hit else !hit) continue
            }
            val sx = px + ((e.x - centerX) / bpp).toFloat()
            val sy = py + ((e.z - centerZ) / bpp).toFloat()
            if (sx < -half || sx > width + half || sy < -half || sy > height + half) continue

            val gx = kotlin.math.floor(e.x / cellBlocks).toInt()
            val gy = kotlin.math.floor(e.z / cellBlocks).toInt()
            val key = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
            if (!occupied.add(key)) continue

            val bmp = entityIcon(ctx, e.typeId) ?: continue
            canvas.drawBitmap(
                bmp, null,
                android.graphics.RectF(sx - half, sy - half, sx + half, sy + half),
                entityPaint,
            )
            drawn++
        }
    }

    /**
     * 实体去重的格宽（方块数）。
     *
     * 取 2 的幂（1、2、4、8、16、32、64…）：跨档时才变，
     * 缩放过程中分组稳定 —— 避免图标闪烁。目标是一个格子在屏幕上
     * 约等于一个图标大（20dp）。
     */
    private fun dedupCellBlocks(bpp: Float): Double {
        val density = resources.displayMetrics.density
        val want = (20f * density * bpp).toDouble().coerceAtLeast(1.0)
        var cell = 1.0
        while (cell * 2 <= want) cell *= 2.0
        return cell
    }

    private fun drawPlayerMarker(canvas: Canvas, px: Float, py: Float) {
        if (!showPlayerMarker) return
        val bx = playerX ?: return
        val bz = playerZ ?: return

        // 世界坐标 → 屏幕坐标（与瓦片完全一致的换算，不做任何对齐）
        val sx = px + ((bx - centerX) / bpp).toFloat()
        val sy = py + ((bz - centerZ) / bpp).toFloat()

        val density = resources.displayMetrics.density
        val radius = 14f * density

        // 视野外不画（留一点余量，避免半张脸贴边突然消失）
        if (sx < -radius * 2 || sx > width + radius * 2 ||
            sy < -radius * 2 || sy > height + radius * 2
        ) {
            return
        }

        // ① 投影：往下偏一点，看起来像「立在地面上」
        canvas.drawCircle(sx, sy + 2f * density, radius, avatarShadowPaint)

        // ② 头像
        val bmp = playerAvatar ?: makeDefaultAvatar(radius.toInt())
        if (bmp != null) {
            // 圆形裁切：用 clipPath，比 shader 简单且不额外分配 Bitmap
            canvas.save()
            val clip = android.graphics.Path().apply {
                addCircle(sx, sy, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)
            val dst = android.graphics.RectF(
                sx - radius, sy - radius, sx + radius, sy + radius,
            )
            canvas.drawBitmap(bmp, null, dst, avatarPaint)
            canvas.restore()
        }

        // ③ 白边（画在头像之上，盖住裁切的锯齿）
        canvas.drawCircle(sx, sy, radius, avatarRingPaint)
    }

    /**
     * 内置的默认头像：一张极简的 Steve 脸。
     *
     * 不引入图片资源：这里只用到几个矩形，直接画比打包一张 PNG 更省事，
     * 而且能随半径任意缩放不失真。
     *
     * 只在真的需要显示玩家时才调用一次（[avatarPrepared] 记住结果）。
     */
    private fun makeDefaultAvatar(sizePx: Int): android.graphics.Bitmap? {
        /*
         * 记住结果：造一次就够了，之后每帧都是同一个 Bitmap。
         *
         * ⚠️ 不能只用一个「已准备」布尔值 —— 那样第二次进来
         *    返回的是 playerAvatar（还是 null），头像就永远不出现。
         *    所以直接把它存进 playerAvatar，让绘制那段统一从那里取。
         */
        playerAvatar?.let { return it }
        if (sizePx <= 0) return null

        return try {
            val bmp = android.graphics.Bitmap.createBitmap(
                sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888,
            )
            val c = android.graphics.Canvas(bmp)
            val p = android.graphics.Paint().apply { isAntiAlias = false }
            val s = sizePx.toFloat()

            // 底色：皮肤
            p.color = 0xFFC68863.toInt()
            c.drawRect(0f, 0f, s, s, p)

            // 头发
            p.color = 0xFF3B2A20.toInt()
            c.drawRect(0f, 0f, s, s * 0.26f, p)

            // 眼睛
            p.color = 0xFFFFFFFF.toInt()
            c.drawRect(s * 0.18f, s * 0.38f, s * 0.40f, s * 0.58f, p)
            c.drawRect(s * 0.60f, s * 0.38f, s * 0.82f, s * 0.58f, p)
            p.color = 0xFF4A3AA0.toInt()
            c.drawRect(s * 0.26f, s * 0.40f, s * 0.36f, s * 0.56f, p)
            c.drawRect(s * 0.68f, s * 0.40f, s * 0.78f, s * 0.56f, p)

            // 嘴
            p.color = 0xFF8A5A42.toInt()
            c.drawRect(s * 0.34f, s * 0.70f, s * 0.66f, s * 0.80f, p)

            playerAvatar = bmp
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun drawLoading(canvas: Canvas, w: Int, h: Int) {
        val label = if (loadTotal > 0)
            context.getString(R.string.map_loading_fmt, loadDone, loadTotal)
        else context.getString(R.string.map_loading_plain)
        textPaint.textSize = 26f
        val tw = textPaint.measureText(label)
        val padH = 22f
        val padV = 12f
        val bw = tw + padH * 2
        val bh = textPaint.textSize + padV * 2
        val left = w - bw - 28f
        val top = 28f
        dst.set(left, top, left + bw, top + bh)
        canvas.drawRoundRect(dst, bh / 2f, bh / 2f, pillPaint)
        val baseline = top + bh / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, left + bw / 2f, baseline, textPaint)
    }

    private fun drawCenteredText(canvas: Canvas, text: String, cx: Float, cy: Float) {
        textPaint.textSize = 32f
        canvas.drawText(text, cx, cy, textPaint)
    }
}
