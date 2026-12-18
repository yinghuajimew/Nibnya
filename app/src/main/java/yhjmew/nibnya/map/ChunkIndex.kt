package yhjmew.nibnya.map

import yhjmew.nibnya.db.LevelDb
import yhjmew.nibnya.db.DbIterator
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 扫描存档里实际有哪些区块，算出范围与中心。
 *
 * ## 为什么需要它
 * 2026-11-02 实测「我的世界.mcworld」：主世界区块 X 从 -316 到 592、
 * Z 从 -276 到 206，而第一版固定画以 (0,0) 为中心 5 区块，
 * 那里**根本没有区块数据** —— 所以整张图全黑。
 *
 * 中心必须跟着存档走，不能写死原点点。
 *
 * ## 只读
 * 全程只 seek/next，不写。
 */
class ChunkIndex(private val db: LevelDb) {

    companion object {
        /** 过滤明显不合理坐标：解析错位时会得到天文数字。 */
        private const val SANE_LIMIT = 1_000_000

        /** 把区块坐标压成一个 Long，给 [collect] 的返回值用。 */
        fun pack(cx: Int, cz: Int): Long =
            (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
    }

    /**
     * 收集该维度**真实存在**的所有区块坐标（打包成 Long，已排序）。
     *
     * ## 与 [scan] 的区别
     * [scan] 只求包围盒；这个要每一个区块 —— 给「已加载」描边用。
     *
     * ## 为什么描边不能再用渲染时的采样集合
     * 地图按瓦片渲染，一张瓦片里每隔 step 个方块取一个采样点。
     * 缩得越远 step 越大，于是只有**被采到的那些区块**被记成「已加载」，
     * 中间一大片真实存在的区块反而没被记录。
     *
     * 结果是描边变成一堆孤立的小方框，而且缩放过一次之后这些方框
     * 会永久留下 —— 看起来就像「加载完了，线还在那里」。
     * 用数据库里的真实键就不会有这个问题。
     *
     * ⚠️ 全库扫一遍，必须在 IO 线程调用。
     */
    fun collect(dim: Int = 0): LongArray {
        val keys = ArrayList<Long>(8192)
        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    if (key != null) {
                        val typeOffset = if (dim == 0) 8 else 12
                        val subChunkLen = if (dim == 0) 10 else 14
                        if (key.size == subChunkLen &&
                            (key[typeOffset].toInt() and 0xFF) == 47
                        ) {
                            val buf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
                            val x = buf.getInt(0)
                            val z = buf.getInt(4)
                            val keyDim = if (dim == 0) 0 else buf.getInt(8)
                            if (keyDim == dim &&
                                x in -SANE_LIMIT..SANE_LIMIT &&
                                z in -SANE_LIMIT..SANE_LIMIT
                            ) {
                                keys.add(pack(x, z))
                            }
                        }
                    }
                    it.next()
                }
            }
        } catch (_: Throwable) {
        }
        val arr = keys.toLongArray()
        arr.sort()
        return arr
    }

    /** 区块覆盖范围（含端点）。 */
    data class Bounds(
        val minCx: Int, val maxCx: Int,
        val minCz: Int, val maxCz: Int,
        val chunkCount: Int,
    ) {
        val centerCx: Int get() = (minCx + maxCx) / 2
        val centerCz: Int get() = (minCz + maxCz) / 2
        val widthChunks: Int get() = maxCx - minCx + 1
        val depthChunks: Int get() = maxCz - minCz + 1
        val isEmpty: Boolean get() = chunkCount == 0
    }

    /**
     * 扫描指定维度所有子区块，求包围盒。
     *
     * 用前缀 `[00 00 00 00][00 00 00 00][2f][dim]` 不够 —— 坐标不固定。
     * 所以直接全库遍历，只挑 `key[8] == 47 && key[9] == dim`。
     *
     * @param dim 0 主世界 / 1 地狱 / 2 末地
     */
    fun scan(dim: Int = 0): Bounds {
        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var minZ = Int.MAX_VALUE
        var maxZ = Int.MIN_VALUE
        var count = 0

        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    if (key != null) {
                        // 键格式见 ChunkReader.chunkKey：
                        //   dim == 0 : [x][z][type][y]     10 字节
                        //   dim != 0 : [x][z][dim:i32][type][y]  14 字节
                        val typeOffset = if (dim == 0) 8 else 12
                        val subChunkLen = if (dim == 0) 10 else 14
                        if (key.size == subChunkLen &&
                            (key[typeOffset].toInt() and 0xFF) == 47
                        ) {
                            val buf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
                            val x = buf.getInt(0)
                            val z = buf.getInt(4)
                            val keyDim = if (dim == 0) 0 else buf.getInt(8)
                            if (keyDim == dim &&
                                x in -SANE_LIMIT..SANE_LIMIT &&
                                z in -SANE_LIMIT..SANE_LIMIT
                            ) {
                                if (x < minX) minX = x
                                if (x > maxX) maxX = x
                                if (z < minZ) minZ = z
                                if (z > maxZ) maxZ = z
                                count++
                            }
                        }
                    }
                    it.next()
                }
            }
        } catch (_: Exception) {
        }

        return if (count == 0) {
            Bounds(0, 0, 0, 0, 0)
        } else {
            Bounds(minX, maxX, minZ, maxZ, count)
        }
    }

    /**
     * 存档里**实际存在**的维度列表（2026-12-18）。
     *
     * 用户原话：「现在写死主世界 / 下界 / 末地，需读存档里实际存在的维度」。
     *
     * 以前维度胶囊里只有三个写死的选项。但存档可能：
     *   · 只玩过主世界（下界/末地一个区块都没有）
     *   · 装了模组 / 插件，有 dim 3、dim 4 之类自定义维度
     *
     * 所以这里全库扫一遍，收集所有出现过的维度号，再排序返回。
     * 主世界（0）永远排第一 —— 它是默认视图，即使暂时没有区块。
     *
     * ⚠️ 全库扫，必须在 IO 线程调用。
     */
    fun dimensions(): IntArray {
        val set = java.util.TreeSet<Int>()
        /* 0 永远在列表里：没数据时用户还能停在主世界空视图 */
        set.add(0)
        try {
            db.iterator().use { it ->
                it.seekToFirst()
                while (it.isValid()) {
                    val key = it.key
                    if (key != null) {
                        /*
                         * 只认子区块键（type 47）：
                         *   dim 0   → 10 字节，[x][z][47][y]
                         *   dim !=0 → 14 字节，[x][z][dim][47][y]
                         *
                         * ⚠️ 长度是判定维度的关键：主世界键没有 dim 字段，
                         *    如果按「14 字节就有 dim」去读 10 字节的键会越界。
                         */
                        if (key.size == 10) {
                            if ((key[8].toInt() and 0xFF) == 47) {
                                // dim 0
                                set.add(0)
                            }
                        } else if (key.size == 14) {
                            if ((key[12].toInt() and 0xFF) == 47) {
                                val buf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
                                val d = buf.getInt(8)
                                if (d in -1..255) set.add(d)
                            }
                        }
                    }
                    it.next()
                }
            }
        } catch (_: Throwable) {
        }
        return set.toIntArray()
    }
}
