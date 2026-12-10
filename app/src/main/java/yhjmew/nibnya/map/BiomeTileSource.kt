package yhjmew.nibnya.map

import android.graphics.Bitmap
import yhjmew.nibnya.db.LevelDb
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * 生物群系图层（2026-12-10）。
 *
 * 和 [SaveTiles] 一样实现 [TileSource]，所以能直接走地图现有的
 * 瓦片管线（视野裁剪、异步生成、LRU、换世界作废）。
 *
 * ## 数据从哪来
 * 存档里每个区块自带 16×16 的群系 id（[ChunkReader.readChunk] 的
 * `biomes`）。不按种子推演 —— 推演要复刻整套 noise + climate，
 * 版本一变就错。存档里有什么就画什么，没数据的区域保持透明。
 *
 * ## 为什么限制到每格 8 方块
 * 一格 16 方块以上时，一张瓦片要覆盖上千个区块，光读库就要好几秒；
 * 而这时屏幕上一格才一两个像素，根本看不出群系边界。超过就返回
 * 透明，让这张瓦片「没有群系」，比卡住强。
 */
class BiomeTileSource(db: LevelDb) : TileSource {

    companion object {
        /** 一块瓦片的采样点边长，与地形层一致。 */
        private const val CELLS = 128

        /** 缓存瓦片数。群系图比地形图小，96 张约 6 MB。 */
        private const val MAX_TILES = 96

        /** 区块群系缓存条数。 */
        private const val MAX_CHUNKS = 4096

        /** 超过这个跨度就不再生成（见类注释）。 */
        private const val MAX_STEP = 8

        /** 边界线能接受的最高精度损失（方块/格）。 */
        private const val MAX_EDGE_STEP = 4
    }

    private val reader = ChunkReader(db)

    private val tiles = object : LinkedHashMap<String, Bitmap>(MAX_TILES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) =
            size > MAX_TILES
    }

    private val chunkBiomes = object : LinkedHashMap<Long, Int>(MAX_CHUNKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Int>?) =
            size > MAX_CHUNKS
    }

    private val pending = HashSet<String>()
    private val wanted = HashSet<String>()

    @Volatile
    private var generation = 0

    @Volatile
    private var invalidation: (() -> Unit)? = null

    @Volatile
    private var dim = 0

    private val pool = Executors.newFixedThreadPool(2)

    /** 只打一次诊断：第一块瓦片到底读没读到群系。 */
    @Volatile
    private var probed = false

    @Volatile
    private var loggedSkip = false

    /** 切维度：旧瓦片和群系缓存全部作废。 */
    @Synchronized
    fun setDimension(d: Int) {
        if (dim == d) return
        dim = d
        generation++
        tiles.clear()
        chunkBiomes.clear()
        pending.clear()
    }

    override fun tileCells(): Int = CELLS

    override fun blocksPerCell(scale: Int): Int = max(1, scale)

    override fun get(scale: Int, tileX: Int, tileZ: Int): Bitmap? =
        synchronized(tiles) { tiles[key(scale, tileX, tileZ)] }

    override fun request(scale: Int, tileX: Int, tileZ: Int) {
        /*
         * 超出可生成范围直接返回（2026-12-10）。
         *
         * 否则每次 onDraw 都会投递、render 返回 null、又不进缓存 ——
         * 同一块瓦片每帧重算一次，两个后台线程会被这个空转吃满。
         */
        if (blocksPerCell(scale) > MAX_STEP) {
            if (!loggedSkip) {
                loggedSkip = true
                yhjmew.nibnya.util.AppLogger.info(
                    "Biome", "跳过: scale=$scale 每格=${blocksPerCell(scale)} 上限=$MAX_STEP"
                )
            }
            return
        }

        val k = key(scale, tileX, tileZ)
        synchronized(pending) {
            if (pending.contains(k) || get(scale, tileX, tileZ) != null) return
            pending.add(k)
        }
        val gen = generation
        pool.execute {
            val bmp = try {
                render(scale, tileX, tileZ)
            } catch (_: Throwable) {
                null
            }
            synchronized(pending) {
                pending.remove(k)
                if (bmp != null && gen == generation) tiles[k] = bmp
            }
            if (bmp != null && gen == generation) invalidation?.invoke()
        }
    }

    override fun setWanted(keys: Collection<String>) {
        synchronized(wanted) {
            wanted.clear()
            wanted.addAll(keys)
        }
    }

    override fun key(scale: Int, tileX: Int, tileZ: Int): String =
        "b$generation:$dim:$scale:$tileX:$tileZ"

    /** 群系层不依赖「世界打开完成」——没数据就是透明。 */
    override fun isReady(): Boolean = true

    override fun generationId(): Int = generation

    override fun setInvalidation(callback: (() -> Unit)?) {
        invalidation = callback
    }

    private fun render(scale: Int, tileX: Int, tileZ: Int): Bitmap? {
        val step = blocksPerCell(scale)
        if (step > MAX_STEP) return null

        val baseX = tileX.toLong() * CELLS * step
        val baseZ = tileZ.toLong() * CELLS * step

        /*
         * 只画**边界**，不整片填色（2026-12-10 改）。
         *
         * 原因：底图本身已经有高度明暗和植被纹理，再叠一层 67% 的
         * 半透明色块，两者互相打架 —— 不同群系的色差被地形的
         * 明暗差淹没，看起来「没什么区别」。
         *
         * 改成只在群系交界处落线，和粉色描边是同一个视觉语言：
         * 边界清楚，地形不被糊掉。颜色仍取自具体群系，所以能顺便
         * 看出「界线那边是哪种群系」。
         */
        val ids = IntArray(CELLS * CELLS)
        var hasData = false
        for (j in 0 until CELLS) {
            val bz = (baseZ + j * step + step / 2).toInt()
            for (i in 0 until CELLS) {
                val bx = (baseX + i * step + step / 2).toInt()
                val id = biomeAt(bx, bz)
                ids[j * CELLS + i] = id
                if (id >= 0) hasData = true
            }
        }

        if (!probed) {
            probed = true
            yhjmew.nibnya.util.AppLogger.info(
                "Biome",
                "首块瓦片 scale=$scale 有数据=$hasData 样本群系id=${ids[0]}",
            )
        }
        if (!hasData) return null

        val pixels = IntArray(CELLS * CELLS)
        var anyEdge = false

        for (j in 0 until CELLS) {
            for (i in 0 until CELLS) {
                val p = j * CELLS + i
                val id = ids[p]
                if (id < 0) continue

                /*
                 * 判断「自己这一侧是不是边界」：
                 * 只要有一侧邻居的群系不同（或缺数据），就在这一格里落线。
                 *
                 * 用 4 邻域而不是 8 邻域：8 邻域会让斜向交界变粗，
                 * 缩小时糊成一团。
                 */
                val left = if (i > 0) ids[p - 1] else OTHER
                val right = if (i < CELLS - 1) ids[p + 1] else OTHER
                val up = if (j > 0) ids[p - CELLS] else OTHER
                val down = if (j < CELLS - 1) ids[p + CELLS] else OTHER

                if (id != left || id != right || id != up || id != down) {
                    val c = BiomeColors.edgeArgb(id)
                    if (c != 0) {
                        pixels[p] = c
                        anyEdge = true
                    }
                }
            }
        }

        if (!anyEdge) return null

        /*
         * 每格覆盖的方块太多时，一条「界线」会变成两三个区块宽的粗带
         * （一格 = step 个方块，画出来就有 step×bpp 像素厚）。
         * 超过 4 方块/格就认为精度不够，整层透明 —— 与其画一条误导性的
         * 粗带，不如不画。
         */
        if (step > MAX_EDGE_STEP) return null

        val bmp = Bitmap.createBitmap(CELLS, CELLS, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, CELLS, 0, 0, CELLS, CELLS)
        return bmp
    }

    /** 邻居缺失时的占位值，保证「瓦片边缘也算边界」。 */
    private val OTHER = -1000

    /** 取某坐标的群系 id；区块缓存避免同一块反复读库。 */
    private fun biomeAt(bx: Int, bz: Int): Int {
        val cx = bx shr 4
        val cz = bz shr 4
        val packed = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

        val cached = synchronized(chunkBiomes) { chunkBiomes[packed] }
        if (cached != null) return cached

        val id = try {
            reader.readChunk(cx, cz, dim)?.biomes?.at(bx and 15, bz and 15) ?: -1
        } catch (_: Throwable) {
            -1
        }
        synchronized(chunkBiomes) { chunkBiomes[packed] = id }
        return id
    }
}
