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

    @Volatile
    private var renderCount = 0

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
        renderCount++
        if (renderCount == 1) {
            yhjmew.nibnya.util.AppLogger.info(
                "Biome", "render 首次进入 scale=$scale tile=$tileX,$tileZ"
            )
        }
        val step = blocksPerCell(scale)
        if (step > MAX_STEP) return null

        val baseX = tileX.toLong() * CELLS * step
        val baseZ = tileZ.toLong() * CELLS * step
        val pixels = IntArray(CELLS * CELLS)
        var any = false
        var sampleId = -999

        for (j in 0 until CELLS) {
            val bz = (baseZ + j * step + step / 2).toInt()
            for (i in 0 until CELLS) {
                val bx = (baseX + i * step + step / 2).toInt()
                val id = biomeAt(bx, bz)
                if (sampleId == -999) sampleId = id
                val argb = BiomeColors.argb(id)
                if (argb != 0) {
                    pixels[j * CELLS + i] = argb
                    any = true
                }
            }
        }

        if (!probed) {
            probed = true
            yhjmew.nibnya.util.AppLogger.info(
                "Biome",
                "首块瓦片 scale=$scale 有数据=$any 样本群系id=$sampleId",
            )
        }

        // 整块都没有群系数据：不缓存也不画，省一次位图分配
        if (!any) return null

        val bmp = Bitmap.createBitmap(CELLS, CELLS, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, CELLS, 0, 0, CELLS, CELLS)
        return bmp
    }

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
