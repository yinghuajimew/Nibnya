package yhjmew.nibnya.map

import android.graphics.Bitmap
import yhjmew.nibnya.db.LevelDb
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * 生物群系图层（2026-12-12）。
 *
 * 和 [SaveTiles] 一样实现 [TileSource]，所以能直接走地图现有的
 * 瓦片管线（视野裁剪、异步生成、LRU、换世界作废）。
 *
 * ## 数据从哪来
 * 存档里每个区块自带 16×16 的群系 id（[ChunkReader.readChunk] 的
 * `biomes`）。不按种子推演 —— 推演要复刻整套 noise + climate，
 * 版本一变就错。存档里有什么就画什么，没数据的区域保持透明。
 *
 * ## 与 Chunkbase 的关系
 * Chunkbase 的「Biomes」是**主图模式**：整个世界直接渲染成群系色块，
 * 底下没有地形。我们的写实地形是不能替换的主图，只能叠加 ——
 * 所以用半透明填色，浓度在 [BiomeColors.ALPHA] 里调。
 *
 * 配色用的是 Chunkbase 那张表（见 [BiomeColors] 的注释）。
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

    /** 区块高度图缓存（null = 这个区块没有）。 */
    private val chunkHeights = object : LinkedHashMap<Long, ShortArray?>(MAX_CHUNKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ShortArray?>?) =
            size > MAX_CHUNKS
    }

    private val pending = HashSet<String>()

    @Volatile
    private var generation = 0

    @Volatile
    private var invalidation: (() -> Unit)? = null

    @Volatile
    private var dim = 0

    /** 只打一次：首块瓦片到底读没读到群系。 */
    @Volatile
    private var probed = false

    /**
     * 高亮的群系 id；null = 没有筛选（2026-12-12）。
     *
     * ## 语义照 Chunkbase 对齐
     * 它的状态是三个字段：
     *   `highlightedBiomes` 选中的群系
     *   `highlightBiomes`   是否启用高亮
     *   `dimBiomes`         其余是否压灰
     *
     * 关键的差别在于**没选中的群系不是消失，而是压灰**：
     * 全世界仍然有群系色块，只是一片灰扑扑的底，选中的那几个
     * 保持鲜艳 —— 这才是「高亮」，也才看得清周围是什么。
     *
     * 早先的实现把没选中的直接跳过，结果只剩几块颜色孤零零浮在
     * 写实地形上，和 Chunkbase 的观感完全不同（用户 2026-12-12 反馈）。
     */
    @Volatile
    private var allowed: Set<Int>? = null

    private val pool = Executors.newFixedThreadPool(2)

    /** 切维度：旧瓦片和群系缓存全部作废。 */
    @Synchronized
    fun setDimension(d: Int) {
        if (dim == d) return
        dim = d
        generation++
        tiles.clear()
        chunkBiomes.clear()
        chunkHeights.clear()
        pending.clear()
    }

    /**
     * 设置高亮。null / 空集合 = 不高亮，全部正常上色。
     *
     * 会作废旧瓦片（generation+1），因为已画好的位图里没有
     * 压灰效果，不清掉就看不到变化。
     */
    @Synchronized
    fun setAllowed(ids: Set<Int>?) {
        val next = if (ids.isNullOrEmpty()) null else ids
        if (next == allowed) return
        allowed = next
        generation++
        tiles.clear()
        pending.clear()
        invalidation?.invoke()
    }

    /** 当前筛选；null = 全部。 */
    fun allowedIds(): Set<Int>? = allowed

    override fun tileCells(): Int = CELLS

    override fun blocksPerCell(scale: Int): Int = max(1, scale)

    override fun get(scale: Int, tileX: Int, tileZ: Int): Bitmap? =
        synchronized(tiles) { tiles[key(scale, tileX, tileZ)] }

    override fun request(scale: Int, tileX: Int, tileZ: Int) {
        /*
         * 超出可生成范围直接返回。
         *
         * 否则每次 onDraw 都会投递、render 返回 null、又不进缓存 ——
         * 同一块瓦片每帧重算一次，两个后台线程会被这个空转吃满。
         */
        if (blocksPerCell(scale) > MAX_STEP) return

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
        // 群系层不做优先级排序：每块耗时相近，且都在后台排队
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
        val ids = IntArray(CELLS * CELLS)
        val heights = ShortArray(CELLS * CELLS)
        var hasData = false

        for (j in 0 until CELLS) {
            val bz = (baseZ + j * step + step / 2).toInt()
            for (i in 0 until CELLS) {
                val bx = (baseX + i * step + step / 2).toInt()
                val p = j * CELLS + i
                ids[p] = biomeAt(bx, bz)
                heights[p] = heightAt(bx, bz)
                if (ids[p] >= 0) hasData = true
            }
        }

        if (!probed) {
            probed = true
            val p0 = CELLS * CELLS / 2 + CELLS / 2
            yhjmew.nibnya.util.AppLogger.info(
                "Biome",
                "首块瓦片 scale=$scale 有数据=$hasData 样本id=${ids[p0]} " +
                    "名称=${BiomeColors.nameOf(ids[p0])} 高度=${heights[p0]}"
            )
        }
        if (!hasData) return null

        val pixels = IntArray(CELLS * CELLS)
        for (j in 0 until CELLS) {
            for (i in 0 until CELLS) {
                val p = j * CELLS + i
                val id = ids[p]
                val highlight = allowed
                /*
                 * 三态（2026-12-12）：
                 *   · 没启用高亮            → 正常上色
                 *   · 启用了且这个群系被选中 → 正常上色（鲜艳）
                 *   · 启用了但没被选中       → 压灰（仍然可见）
                 */
                val argb = when {
                    highlight == null -> BiomeColors.argb(id)
                    id in highlight -> BiomeColors.argb(id)
                    else -> BiomeColors.dimmedArgb(id)
                }
                if (argb == 0) continue

                /*
                 * 山体阴影（2026-12-12）。
                 *
                 * Chunkbase 的「Biomes + Terrain」就是给纯色块加明暗，
                 * 让平原和山脊区分开。这里用左邻和下邻的高度差算坡度：
                 * 面向光照方向（左上）变亮，背光变暗。
                 *
                 * 只调亮度、不改色相 —— 否则山体阴影会把群系颜色带偏，
                 * 反而更难分辨。
                 */
                val h = heights[p].toInt()
                val hl = if (i > 0) heights[p - 1].toInt() else h
                val hu = if (j > 0) heights[p - CELLS].toInt() else h
                val shade = (h - hl) + (h - hu)     // 正值 = 背光

                val f = (1f - shade * 0.045f).coerceIn(0.62f, 1.38f)
                val r = (((argb shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
                val g = (((argb shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
                val b = ((argb and 0xFF) * f).toInt().coerceIn(0, 255)

                pixels[p] = (argb and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
            }
        }

        val bmp = Bitmap.createBitmap(CELLS, CELLS, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, CELLS, 0, 0, CELLS, CELLS)
        return bmp
    }

    /** 取某坐标的列高度；没有高度图（旧格式）时返回 0。 */
    private fun heightAt(bx: Int, bz: Int): Short {
        val cx = bx shr 4
        val cz = bz shr 4
        val packed = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

        val cached = synchronized(chunkHeights) {
            if (chunkHeights.containsKey(packed)) {
                HeightBox(chunkHeights[packed])
            } else null
        }
        val arr = cached?.arr ?: run {
            val h = try {
                reader.readHeights(cx, cz, dim)
            } catch (_: Throwable) {
                null
            }
            synchronized(chunkHeights) { chunkHeights[packed] = h }
            h
        } ?: return 0

        return arr[(bx and 15) * 16 + (bz and 15)]
    }

    private class HeightBox(val arr: ShortArray?)

    /**
     * 查某个方块坐标的群系名（2026-12-12）。
     *
     * 给长按读数用 —— 光看色块认不出是什么群系，名字才是答案。
     * 必须在 IO 线程调用（会读库）。
     */
    fun biomeNameAt(blockX: Int, blockZ: Int): String? {
        val id = biomeAt(blockX, blockZ)
        if (id < 0) return null
        return BiomeColors.nameOf(id) ?: "群系 #$id"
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
