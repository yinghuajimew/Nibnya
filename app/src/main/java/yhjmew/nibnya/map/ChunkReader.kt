package yhjmew.nibnya.map

import yhjmew.nibnya.db.LevelDb
import yhjmew.nibnya.db.DbIterator
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.ByteArrayOutputStream

/**
 * 区块读取器（只读）。
 *
 * 只负责把 LevelDB 里的字节解成「某列的地表方块名」需要的原始结构，
 * 不做颜色、不做渲染 —— 那些在 [TerrainMapBuilder]。
 *
 * ## 键格式（来自 bedrock-level/docs/BedrockLevelFormat.md）
 * ```
 * [4 字节 X][4 字节 Z][1 字节 类型][1 字节 维度]  [+1 字节 Y 索引（仅 SubChunkTerrain）]
 * ```
 * 全部 **小端**。
 *
 * ## 子区块版本
 * | 版本 | 头部 |
 * |---|---|
 * | 1 | `[版本]` 只有一层，无层数、无 Y 索引 |
 * | 8 | `[版本][层数]` |
 * | 9 | `[版本][层数][Y 索引]` |
 *
 * ## 层数据
 * ```
 * [1 字节头]  bit0 = 类型(0=调色板), bit1..7 = 每方块位数 bits
 * bits == 0 : 均匀块，全层同一方块，调色板 1 项
 * bits >  0 : [ceil(4096 / (32/bits)) 个字 × 4 字节 位打包索引][4 字节 调色板长度][N 个 NBT Compound]
 * ```
 * 索引布局：`idx = y + z*16 + x*256`（不是直觉的 x 最快）。
 *
 * 参照 `bedrock-level/src/{sub_chunk,palette,data_3d}.cpp`。
 */
class ChunkReader(private val db: LevelDb) {

    companion object {
        // 区块键类型
        const val KEY_DATA_3D = 43
        const val KEY_VERSION_NEW = 44
        const val KEY_DATA_2D = 45
        const val KEY_SUBCHUNK_TERRAIN = 47
        const val KEY_VERSION_OLD = 118

        /** 一个子区块 16³。 */
        const val SUB_CHUNK_VOLUME = 4096

        /**
         * 主世界 Y 范围（1.18+）。
         * 地狱 0..127、末地 0..255，所以取最大范围来扫不会漏。
         */
        const val MIN_Y = -64
        const val MAX_Y = 319

        /** 重建空区块时写的默认群系（平原，Bedrock id 1）。 */
        const val DEFAULT_BIOME_ID = 1

        /**
         * 某维度要扫哪些子区块 yIndex（2026-12-18）。
         *
         * 地图里由 [DimensionConfig.install] 装上 —— 维度高度不再是
         * 写死的 -4..19（主世界），而是从维度配置表按维度算出来：
         * 自定义维度可以有自己的 min/max 高度。
         *
         * 默认值（没装时）是主世界范围，保证老调用方行为不变。
         */
        @Volatile
        var subChunkRangeResolver: ((dim: Int) -> IntRange)? = null

        /** 取某维度的 yIndex 范围。 */
        fun rangeFor(dim: Int): IntRange =
            subChunkRangeResolver?.invoke(dim) ?: (-4..19)

        /**
         * 找不到现有版本键时写的 chunk format 字节（2026-12-18）。
         *
         * Bedrock 的 chunk format 枚举里，20 = V1_16_100（1.16.100 那档）。
         * 这是个兜底值 —— 真实存档里几乎一定能读到现成的格式字节。
         * 写在中间偏新：太新旧版游戏不认，太旧的新结构又读不出来。
         */
        const val DEFAULT_CHUNK_FORMAT = 20
    }

    // ══════════════════════════════════════════════════════
    // 键构造
    // ══════════════════════════════════════════════════════

    /**
     * 构造区块键。
     *
     * ## 格式（来自 BedrockMap 的 `bedrock_key.cpp:chunk_key::to_raw`）
     * ```
     * dim == 0 :  [x:i32][z:i32][type:u8]               9 字节
     *             子区块再加 [yIndex:i8]                10 字节
     * dim != 0 :  [x:i32][z:i32][dim:i32][type:u8]      13 字节
     *             子区块再加 [yIndex:i8]                14 字节
     * ```
     *
     * **主世界（dim=0）不写维度字段** —— 这是之前全黑的根因：
     * 我无条件塞了一个 dim 字节，所有主世界键都错位 1 字节，一条都查不到。
     */
    private fun chunkKey(x: Int, z: Int, type: Int, dim: Int, yIndex: Int? = null): ByteArray {
        val size = 9 + (if (dim != 0) 4 else 0) + (if (yIndex != null) 1 else 0)
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(x)
        buf.putInt(z)
        if (dim != 0) buf.putInt(dim)
        buf.put(type.toByte())
        if (yIndex != null) buf.put(yIndex.toByte())
        return buf.array()
    }

    /**
     * 读一个区块的某个键类型。
     *
     * 主世界用**定长键**直接 get —— 见 [chunkKey] 的说明，键是完全确定的。
     */
    private fun getKey(cx: Int, cz: Int, type: Int, dim: Int): ByteArray? =
        try {
            db.get(chunkKey(cx, cz, type, dim))
        } catch (_: Exception) {
            null
        }


    // ══════════════════════════════════════════════════════
    // 读取
    // ══════════════════════════════════════════════════════

    /**
     * 读一个区块的地形。
     *
     * @return 解析失败或区块不存在时返回 null（调用方视为空区块）
     */
    fun readChunk(cx: Int, cz: Int, dim: Int = 0): ParsedChunk? {
        val subChunks = HashMap<Int, SubChunk>(24)

        // 子区块 Y 索引：主世界 -4..19（-64..319）。
        // 旧存档（1.18 前）只有 0..15，多扫几个不存在的键只是几次 miss，很便宜。
        for (yIndex in rangeFor(dim)) {
            val raw = try {
                db.get(chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex))
            } catch (_: Exception) {
                null
            } ?: continue

            parseSubChunk(raw)?.let { (_, sub) ->
                subChunks[yIndex] = sub
            }
        }

        val biomes = readBiomes(cx, cz, dim)

        if (subChunks.isEmpty() && biomes == null) return null
        return ParsedChunk(cx, cz, dim, subChunks, biomes)
    }

    /**
     * 一个区块的体检结果（2026-12-18）。
     *
     * 「损坏」在存档里其实是三类东西，混在一起没法给用户做决定：
     *
     * ```
     * ① 缺失     —— 这个坐标压根没有键（从没生成过 / 被删了）
     * ② 损坏     —— 有键，但字节解析不出来（版本不认识 / 长度不对 / 截断）
     * ③ 孤儿子块 —— 没有版本键，却有子区块键（半写坏的状态）
     * ```
     *
     * 只有②③需要修；①是「没有」，用户要的「重建」是凭空造一块地形。
     */
    data class ChunkHealth(
        val cx: Int,
        val cz: Int,
        val dim: Int,
        /** 有几个子区块键。0 = 没有地形数据。 */
        val subChunkKeys: Int,
        /** 解析成功的子区块数。 */
        val validSubChunks: Int,
        /** 解析失败（损坏）的子区块数。 */
        val brokenSubChunks: Int,
        /** 有没有版本键（0x2c / 0x76）—— 老存档可能没有。 */
        val hasVersion: Boolean,
        /** 群系数据状态。 */
        val biomeState: String,
    ) {
        /** 有键但一个都解析不出来 → 损坏。 */
        val isBroken: Boolean
            get() = subChunkKeys > 0 && validSubChunks == 0 || brokenSubChunks > 0

        /** 什么都没有 → 缺失。 */
        val isMissing: Boolean
            get() = subChunkKeys == 0 && !hasVersion
    }

    /**
     * 检查一个区块（2026-12-18）。
     *
     * ⚠️ 会读该区块的所有子区块键（最多 24 个），必须在 IO 线程调用。
     */
    fun inspectChunk(cx: Int, cz: Int, dim: Int = 0): ChunkHealth {
        var keys = 0
        var valid = 0
        var broken = 0
        for (yIndex in rangeFor(dim)) {
            val raw = try {
                db.get(chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex))
            } catch (_: Exception) {
                null
            } ?: continue
            keys++
            if (parseSubChunk(raw) != null) valid++ else broken++
        }

        val hasVersion = getKey(cx, cz, KEY_VERSION_NEW, dim) != null ||
            getKey(cx, cz, KEY_VERSION_OLD, dim) != null

        val biomeState = when {
            getKey(cx, cz, KEY_DATA_3D, dim) != null -> "3d"
            getKey(cx, cz, KEY_DATA_2D, dim) != null -> "2d"
            else -> "none"
        }

        return ChunkHealth(cx, cz, dim, keys, valid, broken, hasVersion, biomeState)
    }

    /**
     * 删掉一个区块的**所有**键（2026-12-18）。
     *
     * 用途：① 清掉损坏的区块，让游戏下次重新生成；
     *      ② 「删除区块」这个操作本身。
     *
     * ⚠️ 删的是这个坐标在**该维度**下的全部键：子区块、版本、群系。
     *    不能只删子区块 —— 留下 Data3D / 版本键会让游戏以为「区块还在，
     *    只是空的」，不会重新生成。
     *
     * @return 实际删掉的键数
     */
    /**
     * 删区块前快照（2026-12-31，撤销用）。
     *
     * 把 deleteChunk 会删掉的那些键的当前值全部记下来，返回
     * [(key, value)]；恢复时原样 put 回去。空区块返回空列表。
     */
    fun snapshotChunkForDelete(cx: Int, cz: Int, dim: Int = 0): List<Pair<ByteArray, ByteArray>> {
        val out = ArrayList<Pair<ByteArray, ByteArray>>()
        try {
            for (yIndex in rangeFor(dim)) {
                val k = chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex)
                val v = db.get(k)
                if (v != null) out.add(Pair(k, v))
            }
            for (type in intArrayOf(KEY_VERSION_NEW, KEY_VERSION_OLD, KEY_DATA_3D, KEY_DATA_2D)) {
                val k = chunkKey(cx, cz, type, dim)
                val v = db.get(k)
                if (v != null) out.add(Pair(k, v))
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** 把快照里记录的键值写回去（删除区块的撤销）。 */
    fun restoreChunkSnapshot(items: List<Pair<ByteArray, ByteArray>>): Boolean {
        return try {
            for ((k, v) in items) db.put(k, v)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteChunk(cx: Int, cz: Int, dim: Int = 0): Int {
        var n = 0
        for (yIndex in rangeFor(dim)) {
            val k = chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex)
            try {
                if (db.get(k) != null) {
                    db.delete(k)
                    n++
                }
            } catch (_: Exception) {
            }
        }
        for (type in intArrayOf(KEY_VERSION_NEW, KEY_VERSION_OLD, KEY_DATA_3D, KEY_DATA_2D)) {
            val k = chunkKey(cx, cz, type, dim)
            try {
                if (db.get(k) != null) {
                    db.delete(k)
                    n++
                }
            } catch (_: Exception) {
            }
        }
        return n
    }

    /**
     * 把损坏/缺失的区块「重建」成一块干净的地形（2026-12-18）。
     *
     * ## 重建 = 删地形 + 留版本键
     *
     * 参照 BedrockMap `chunkeditservice::createVoidChunks`：
     * ```
     * 删掉所有子区块键（SubChunkTerrain）
     *   → 保留 / 写入版本键（VersionNew 或 VersionOld，值是 chunk format 字节）
     * ```
     *
     * 这样游戏里那块地方变成「一个存在但空的区块」，下次进入会按种子
     * 重新生成地形 —— 相当于把这块地重置。
     *
     * ⚠️ 不能自己编造地形：编出来的一定接不上旁边。空区块至少诚实。
     *
     * ⚠️ 版本键必须留：游戏靠它判断「这个区块存在」，没有它的话
     *    这块区域读起来就是「不存在」，玩家走过去才会重新生成 ——
     *    两种行为都不算错，但保留版本键更接近 BedrockMap 的做法，
     *    也更稳（不然旧版本键还会残留，读起来就是旧地形）。
     *
     * @return true = 至少写入了版本键
     */
    fun rebuildChunk(cx: Int, cz: Int, dim: Int = 0): Boolean {
        /*
         * ① 先删干净所有子区块。
         *    只删子区块、不动版本键 —— 我们随后要重写版本键。
         */
        for (yIndex in rangeFor(dim)) {
            val k = chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex)
            try {
                if (db.get(k) != null) db.delete(k)
            } catch (_: Exception) {
            }
        }
        /* ② 群系也要清掉（不然残留的 Data3D 会把旧群系显示出来） */
        for (type in intArrayOf(KEY_DATA_3D, KEY_DATA_2D)) {
            val k = chunkKey(cx, cz, type, dim)
            try {
                if (db.get(k) != null) db.delete(k)
            } catch (_: Exception) {
            }
        }

        /*
         * ③ 版本键：格式字节在 VersionNew 的 payload[0]。
         *    读现有的；读不到就用「现代格式」的默认值。
         *
         *    这里的默认值 20 = V1_16_100（1.18 之前一档）—— 不写太新的
         *    是因为旧版游戏可能不认识；不写太旧的又会让新结构读不出来。
         *    真实存档里几乎一定能读到现成的值，默认值只是兜底。
         */
        val existing = getKey(cx, cz, KEY_VERSION_NEW, dim)
            ?: getKey(cx, cz, KEY_VERSION_OLD, dim)
        val formatByte: Byte = existing?.firstOrNull() ?: DEFAULT_CHUNK_FORMAT.toByte()

        val versionType = if (getKey(cx, cz, KEY_VERSION_OLD, dim) != null &&
            getKey(cx, cz, KEY_VERSION_NEW, dim) == null
        ) KEY_VERSION_OLD else KEY_VERSION_NEW

        val key = chunkKey(cx, cz, versionType, dim)
        return try {
            db.put(key, byteArrayOf(formatByte))
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 区块子区块版本（2026-12-18，参考 NaroX 的「修改区块版本」）。
     *
     * ## v8 与 v9 的差别
     * ```
     * v8： [0x08][层数]              —— 没有 yIndex 字节
     * v9： [0x09][层数][yIndex:i8]   —— 多了 1 个字节记录自己在哪一层
     * ```
     * 1.18+（含 -64 高度的新世界）用 v9；更早的存档用 v8。
     * 版本对不上时游戏读出来的地形会「错层 / 消失」，这时可以转一下。
     *
     * ## 为什么要有这个操作
     * 用户把旧存档搬进新版本、或把新存档放回旧版本时，子区块版本
     * 与游戏期望的不一致 —— 表现就是「区块存在但什么都没显示」。
     * NaroX 那里叫「修改区块版本」，我们照做。
     */
    enum class SubChunkVersion(val byte: Int) {
        V8(8), V9(9);

        companion object {
            fun of(b: Int): SubChunkVersion? = when (b) {
                8 -> V8
                9 -> V9
                else -> null
            }
        }
    }

    /**
     * 把一个区块的所有子区块在 v8 ↔ v9 之间转换（2026-12-18）。
     *
     * ## 转换规则（与 NaroX 的 `ChunkVersion` 一致）
     * ```
     * v8 → v9： [8][层数][...]  →  [9][层数][yIndex][...]
     * v9 → v8： [9][层数][y][...] → [8][层数][...]
     * ```
     * yIndex 从**键名**里取（键的最后一字节就是它）—— 不改数据本体。
     * 同时把版本键（44 / 118）的字节同步过去：
     * ```
     * 44  (VersionNew) 的 payload 是 1 字节 chunk format
     * 118 (VersionOld) 同理
     * ```
     * 这里只改「版本键的值」，不增删键 —— 版本键在哪个就用哪个。
     *
     * @param target 目标版本（V8 或 V9）
     * @return 实际改动的子区块数；0 = 没有需要改的
     */
    fun convertSubChunkVersion(cx: Int, cz: Int, dim: Int, target: SubChunkVersion): Int {
        var changed = 0
        for (yIndex in rangeFor(dim)) {
            val key = chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex)
            val raw = try {
                db.get(key)
            } catch (_: Exception) {
                null
            } ?: continue
            if (raw.isEmpty()) continue

            val from = raw[0].toInt() and 0xFF
            if (from == target.byte.toInt()) continue
            val src = SubChunkVersion.of(from) ?: continue
            if (src == target) continue

            val out: ByteArray = when {
                src == SubChunkVersion.V8 && target == SubChunkVersion.V9 -> {
                    /* v8: [8][层数][body…] → v9: [9][层数][yIndex][body…] */
                    val out = ByteArray(raw.size + 1)
                    out[0] = target.byte.toByte().toByte()
                    if (raw.size > 1) System.arraycopy(raw, 1, out, 2, raw.size - 1)
                    out[1] = raw.getOrNull(1) ?: 0
                    out[2] = yIndex.toByte()
                    out
                }
                src == SubChunkVersion.V9 && target == SubChunkVersion.V8 -> {
                    /* v9: [9][层数][y][body…] → v8: [8][层数][body…] */
                    if (raw.size < 3) continue
                    val out = ByteArray(raw.size - 1)
                    out[0] = target.byte.toByte().toByte()
                    out[1] = raw[1]
                    System.arraycopy(raw, 3, out, 2, raw.size - 3)
                    out
                }
                else -> continue
            }
            try {
                db.put(key, out)
                changed++
            } catch (_: Exception) {
            }
        }

        /*
         * 版本键字节：NaroX 在 v9 时写 42 (0x2a = 1.18 那档)，
         * v8 时写 19 (0x13)。我们照它的值，因为那正是它验证过的组合。
         * 只改已有的那个键 —— 不凭空造。
         */
        val markerByte = if (target == SubChunkVersion.V9) 42 else 19
        for (type in intArrayOf(KEY_VERSION_NEW, KEY_VERSION_OLD)) {
            val k = chunkKey(cx, cz, type, dim)
            try {
                val cur = db.get(k) ?: continue
                if (cur.size == 1 && cur[0].toInt() == markerByte) continue
                db.put(k, byteArrayOf(markerByte.toByte()))
            } catch (_: Exception) {
            }
        }
        return changed
    }

    /**
     * 读一个区块所有子区块的版本分布（给「修改区块版本」界面显示）。
     *
     * @return 版本字节 -> 层数；空表示没有子区块
     */
    fun subChunkVersions(cx: Int, cz: Int, dim: Int): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        for (yIndex in rangeFor(dim)) {
            val key = chunkKey(cx, cz, KEY_SUBCHUNK_TERRAIN, dim, yIndex)
            val raw = try {
                db.get(key)
            } catch (_: Exception) {
                null
            } ?: continue
            if (raw.isEmpty()) continue
            val v = raw[0].toInt() and 0xFF
            out[v] = (out[v] ?: 0) + 1
        }
        return out
    }

    /**
     * 读一个区块的列高度（2026-12-12）。
     *
     * 1.18+ 的 `Data3D`(0x2b) 开头就是 512 字节高度图：256 个 int16，
     * 索引 `x*16+z`，与群系数据同源。旧格式没有这张图，返回 null。
     *
     * 群系图层用它做山体阴影 —— Chunkbase 的 hillshade 也是同一思路：
     * 让纯色块有起伏感，而不是一片死板的色板。
     */
    fun readHeights(cx: Int, cz: Int, dim: Int): ShortArray? {
        val raw = getKey(cx, cz, KEY_DATA_3D, dim) ?: return null
        if (raw.size < 512) return null
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val out = ShortArray(256)
        for (i in 0 until 256) out[i] = buf.getShort(i * 2)
        return out
    }

    /**
     * 读群系数据。
     *
     * 1.18+ 用 `Data3D`(0x2b)，每 16³ 子区块一包；
     * 更早用 `Data2D`(0x2d)，每区块 16×16 一包。
     * 这里统一转成「该列顶部群系」的 256 长数组，够 TerrainMapBuilder 用。
     */
    private fun readBiomes(cx: Int, cz: Int, dim: Int): BiomeColumn? {
        getKey(cx, cz, KEY_DATA_3D, dim)?.let { raw ->
            parseBiome3D(raw)?.let { return it }
        }
        getKey(cx, cz, KEY_DATA_2D, dim)?.let { raw ->
            parseBiome2D(raw)?.let { return it }
        }
        return null
    }

    // ══════════════════════════════════════════════════════
    // 子区块解析
    // ══════════════════════════════════════════════════════

    /**
     * @return (Y 索引, 子区块)；不支持的版本返回 null
     */
    private fun parseSubChunk(raw: ByteArray): Pair<Int, SubChunk>? {
        if (raw.isEmpty()) return null
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)

        val version = buf.get().toInt() and 0xFF
        var layersNum: Int
        var yIndex: Int

        when (version) {
            1 -> {
                // v1：只有一层，没有层数字节，也没有 Y 索引
                layersNum = 1
                yIndex = 0
            }
            8 -> {
                if (buf.remaining() < 1) return null
                layersNum = buf.get().toInt() and 0xFF
                yIndex = 0
            }
            9 -> {
                if (buf.remaining() < 2) return null
                layersNum = buf.get().toInt() and 0xFF
                yIndex = buf.get().toInt() // 有符号，-4..19
            }
            else -> return null  // 不认识的版本，跳过
        }
        if (layersNum <= 0) return null

        // 读第 0 层；若存在第 1 层（水/植物覆盖层）也一并保留 ——
        // 地表扫描时第 0 层是空气才回看第 1 层，这样海洋才会显示成蓝色水面，
        // 而不是海底的沙石。
        val primary = parseLayer(buf) ?: return null
        var secondary: BlockLayer? = null
        if (layersNum >= 2 && buf.remaining() > 0) {
            secondary = parseLayer(buf)
        }
        return yIndex to SubChunk(yIndex, primary, secondary)
    }

    private fun parseLayer(buf: ByteBuffer): BlockLayer? {
        if (buf.remaining() < 1) return null
        val header = buf.get().toInt() and 0xFF
        val bits = header ushr 1

        val indices: IntArray
        val paletteLen: Int

        if (bits == 0) {
            // 均匀层：4096 个方块全是调色板第 0 项
            indices = IntArray(SUB_CHUNK_VOLUME)
            paletteLen = 1
        } else {
            if (bits > 32) return null
            // 异常位数会导致整数溢出，先挡掉
            if (bits > 16) return null

            val perWord = 32 / bits
            if (perWord <= 0) return null
            var wordCount = SUB_CHUNK_VOLUME / perWord
            if (SUB_CHUNK_VOLUME % perWord != 0) wordCount++

            val needBytes = wordCount * 4 + 4
            if (buf.remaining() < needBytes) return null

            indices = IntArray(SUB_CHUNK_VOLUME)
            val mask = if (bits == 32) -1 else (1 shl bits) - 1
            var pos = 0
            repeat(wordCount) {
                if (buf.remaining() < 4) return null
                val word = buf.getInt().toLong() and 0xFFFFFFFFL
                // 关键：槽位序号用 `pos % perWord` 而不是每个 word 内从 0 数。
                // bits=3/5/6 时 wordCount*perWord 会超出 4096（如 4100），
                // 多出的槽位也要吃掉 pos，否则后续 word 的错位会累积。
                var b = 0
                while (b < perWord) {
                    if (pos < SUB_CHUNK_VOLUME) {
                        indices[pos] = ((word ushr ((pos % perWord) * bits)) and mask.toLong()).toInt()
                    }
                    pos++
                    b++
                }
            }
            if (buf.remaining() < 4) return null
            paletteLen = buf.getInt()
            if (paletteLen <= 0 || paletteLen > 4096) return null
        }

        // 调色板：paletteLen 个连续 NBT Compound
        val palette = ArrayList<PaletteEntry>(paletteLen)
        for (i in 0 until paletteLen) {
            palette.add(readPaletteEntry(buf) ?: return null)
        }

        return BlockLayer(indices, palette)
    }

    /**
     * 解析一个调色板条目。
     *
     * 格式：`[0x0A][名字长度 u16][名字][compound 内容]`，
     * 与 `BedrockParser.parseBytes` 期望的根格式一致，
     * 所以直接把「从当前位置到本条结束」的字节切出来交给它。
     */
    private fun readPaletteEntry(buf: ByteBuffer): PaletteEntry? {
        if (buf.remaining() < 3) return null
        val start = buf.position()

        val type = buf.get().toInt()
        if (type != 10) return null  // 必须是 Compound
        val nameLen = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < nameLen) return null
        buf.position(buf.position() + nameLen)

        // 扫描 compound 找结束位置：需要跳过所有嵌套值
        val end = scanCompoundEnd(buf, buf.position()) ?: return null
        val length = end - start

        val slice = ByteArray(length)
        buf.position(start)
        buf.get(slice)
        // ⚠️ 必须前进到条目末尾（end），不是回到读头部之后的位置。
        // 之前写成了「恢复到 buf.position()」，结果指针原地不动，
        // 第二条从第一条中间开始读 → type != 10 → 整个调色板解析失败
        // → 区块被判为空 → 整张图全黑。
        buf.position(end)

        val json = try {
            yhjmew.nibnya.nbt.BedrockParser.parseBytes(slice)
        } catch (_: Exception) {
            null
        } ?: return null

        // ⚠️ parseBytes 只解开最外层，**每个字段仍然包着 {"t":..,"v":..}**。
        // 实测：
        //   json = {"name":{"t":8,"v":"minecraft:dirt"},
        //           "states":{"t":10,"v":{...}},
        //           "version":{"t":3,"v":18153475}}
        // 所以不能直接 json.get("name").asString —— 那是对 JsonObject
        // 调 asString，会抛异常，然后被上面的 catch 吞掉，整条作废。
        val name = unwrapString(json.get("name")) ?: return null

        // 状态值：同样要先解包
        val tags = ArrayList<String>(4)
        val statesObj = unwrapObject(json.get("states"))
        statesObj?.entrySet()?.forEach { (k, v) ->
            val s = unwrapString(v)
            if (!s.isNullOrEmpty()) tags.add(s)
            tags.add(k)
        }
        return PaletteEntry(name, tags)
    }

    /** 从 `{"t":8,"v":"x"}` 里取出 `"x"`；已经是纯值时直接返回。 */
    private fun unwrapString(el: com.google.gson.JsonElement?): String? {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonPrimitive) return el.asString
        if (el.isJsonObject) {
            val o = el.asJsonObject
            val v = o.get("v") ?: return null
            if (v.isJsonPrimitive) return v.asString
        }
        return null
    }

    /** 从 `{"t":10,"v":{...}}` 里取出 `{...}`；已经是对象时直接返回。 */
    private fun unwrapObject(el: com.google.gson.JsonElement?): com.google.gson.JsonObject? {
        if (el == null || el.isJsonNull || !el.isJsonObject) return null
        val o = el.asJsonObject
        // 有 v 且 v 是对象 → 那是包装，取内层；否则本身就是内容
        val v = o.get("v")
        if (v != null && v.isJsonObject) return v.asJsonObject
        return o
    }

    /**
     * 从 `pos` 开始（compound 内容起点）扫描到匹配的 END(0x00)。
     * @return END 之后的位置；数据不足返回 null
     */
    private fun scanCompoundEnd(buf: ByteBuffer, pos: Int): Int? {
        var p = pos
        fun u8(at: Int): Int = buf.get(at).toInt() and 0xFF
        fun require(n: Int): Boolean = n <= buf.limit()

        try {
            while (true) {
                if (!require(p + 1)) return null
                val tagType = u8(p)
                p++
                if (tagType == 0) return p  // END

                if (!require(p + 2)) return null
                val nameLen = ((u8(p)) or (u8(p + 1) shl 8))
                p += 2 + nameLen

                val skip = skipValue(buf, p, tagType) ?: return null
                p = skip
            }
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
    }

    /** 跳过一个 tag 的值，返回之后的位置。 */
    private fun skipValue(buf: ByteBuffer, start: Int, type: Int): Int? {
        fun u8(at: Int): Int = buf.get(at).toInt() and 0xFF
        fun i32(at: Int): Int =
            (u8(at)) or (u8(at + 1) shl 8) or (u8(at + 2) shl 16) or (u8(at + 3) shl 24)

        return try {
            when (type) {
                1 -> start + 1                      // byte
                2 -> start + 2                      // short
                3, 5 -> start + 4                   // int / float
                4, 6 -> start + 8                   // long / double
                7 -> start + 4 + i32(start)         // byte array
                11 -> start + 4 + i32(start) * 4    // int array
                12 -> start + 4 + i32(start) * 8    // long array
                8 -> {                              // string
                    val len = (u8(start)) or (u8(start + 1) shl 8)
                    start + 2 + len
                }
                9 -> {                              // list
                    val elem = u8(start)
                    val len = i32(start + 1)
                    var p = start + 5
                    if (elem == 0 || len <= 0) {
                        p
                    } else {
                        repeat(len) {
                            p = skipValue(buf, p, elem) ?: return null
                        }
                        p
                    }
                }
                10 -> scanCompoundEnd(buf, start)   // compound
                else -> null
            }
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    // ══════════════════════════════════════════════════════
    // 群系解析
    // ══════════════════════════════════════════════════════

    /** Data3D：512 字节高度图 + 若干 16³ 群系子区块，逐个累积成整列。 */
    private fun parseBiome3D(raw: ByteArray): BiomeColumn? {
        if (raw.size < 512) return null

        // 512 字节高度图（256 × int16）之后才是群系子区块。
        var offset = 512

        // 整列群系栈：每个子区块 16 层。用「当前最高层」直接覆盖，
        // 因为子区块是按 Y 从低到高排列的，后写的自然更高。
        val top = IntArray(256) { -1 }

        while (offset < raw.size) {
            val consumed = parseBiomeSubChunk(raw, offset, top) ?: break
            if (consumed <= 0) break
            offset += consumed
        }
        return if (top.any { it >= 0 }) BiomeColumn(top) else null
    }

    /**
     * 解析一个 16³ 群系子区块，把该子区块内每列最高的群系写进 [top]。
     *
     * 子区块按 Y 从低到高排列，所以调用方按顺序累积即可，
     * 后写的自然覆盖先写的，最终得到整列最高层群系。
     *
     * @return 消耗的字节数；格式不对返回 null
     */
    private fun parseBiomeSubChunk(raw: ByteArray, start: Int, top: IntArray): Int? {
        var p = start
        val head = raw[p].toInt() and 0xFF
        p++

        // 0xFF = 该子区块全是 none
        if (head == 0xFF) return 1

        val bits = head ushr 1
        val indices = IntArray(SUB_CHUNK_VOLUME)
        var paletteLen = 1

        if (bits != 0) {
            if (bits > 32) return null
            val perWord = 32 / bits
            if (perWord <= 0) return null
            var wordCount = SUB_CHUNK_VOLUME / perWord
            if (SUB_CHUNK_VOLUME % perWord != 0) wordCount++
            if (p + wordCount * 4 + 4 > raw.size) return null

            val mask = (1L shl bits) - 1
            var pos = 0
            repeat(wordCount) {
                val word = (raw[p].toLong() and 0xFF) or
                    ((raw[p + 1].toLong() and 0xFF) shl 8) or
                    ((raw[p + 2].toLong() and 0xFF) shl 16) or
                    ((raw[p + 3].toLong() and 0xFF) shl 24)
                p += 4
                // 同方块子区块：用 pos % perWord，溢出槽位也要吃掉 pos
                var b = 0
                while (b < perWord) {
                    if (pos < SUB_CHUNK_VOLUME) {
                        indices[pos] = ((word ushr ((pos % perWord) * bits)) and mask).toInt()
                    }
                    pos++
                    b++
                }
            }
            paletteLen = (raw[p].toInt() and 0xFF) or
                ((raw[p + 1].toInt() and 0xFF) shl 8) or
                ((raw[p + 2].toInt() and 0xFF) shl 16) or
                ((raw[p + 3].toInt() and 0xFF) shl 24)
            p += 4
        }
        if (paletteLen <= 0 || paletteLen > 4096) return null

        val palette = IntArray(paletteLen)
        if (p + paletteLen * 4 > raw.size) return null
        for (i in 0 until paletteLen) {
            palette[i] = (raw[p].toInt() and 0xFF) or
                ((raw[p + 1].toInt() and 0xFF) shl 8) or
                ((raw[p + 2].toInt() and 0xFF) shl 16) or
                ((raw[p + 3].toInt() and 0xFF) shl 24)
            p += 4
        }

        // 取每列「该子区块内最高」的非 none 群系。
        // 子区块从低到高排列，所以后写的覆盖先写的，最终就是整列最高层。
        // 列顺序是 x*16+z，见 data_3d.cpp:134 `layer[x * 16 + z]`。
        for (x in 0 until 16) {
            for (z in 0 until 16) {
                var found = -1
                for (y in 15 downTo 0) {
                    val idx = y + z * 16 + x * 256
                    val bi = indices[idx]
                    if (bi in palette.indices) {
                        val id = palette[bi]
                        /*
                         * ⚠️ 必须是 `>= 0`，不能是 `> 0`（2026-12-17 修）。
                         *
                         * 群系 id 0 = 海洋，是**合法群系**。写成 `> 0`
                         * 会让整片海洋被判成「没有群系数据」：地图上那片
                         * 灰掉、长按也读不出群系名。
                         *
                         * 无效值用的是 -1（palette 里的 none），不是 0。
                         */
                        if (id >= 0) {
                            found = id
                            break
                        }
                    }
                }
                if (found >= 0) {
                    top[x * 16 + z] = found
                }
            }
        }
        return p - start
    }

    /** writeChunkBiome 的结果（2026-12-17）。 */
    enum class BiomeWriteResult {
        /** 写了。 */
        WRITTEN,
        /** 区块已有群系数据，但开关要求跳过。 */
        SKIPPED,
        /** 区块没有群系数据，且不允许新建。 */
        NO_DATA,
        /** 写入失败（读/解析/写异常）。 */
        FAILED,
    }

    /**
     * 写回一个键。
     *
     * 直连 [LevelDb.put]：ChunkReader 拿到的就是 LevelDb 接口
     * （不是 PlayerDbManager），而 put 本来就是接口的一部分。
     */
    private fun writeRaw(key: ByteArray, value: ByteArray): Boolean =
        try {
            db.put(key, value)
            true
        } catch (_: Throwable) {
            false
        }

    // ══════════════════════════════════════════════════
    // 群系写入（2026-12-17）
    // ══════════════════════════════════════════════════

    /**
     * 把一个区块的群系**全部**改成 [biomeId]（Bedrock 原始 id）。
     *
     * ## 做法照搬 BedrockMap
     * 对应它 `bedrock-level/src/data_3d.cpp` 的
     * `set_raw_chunk_biome`：
     * ```
     * 读 Data3D（没有则退回 Data2D）
     *   → 解析高度图 + 群系子块栈
     *   → set_all(b)：所有 Y 层填同一个值
     *   → to_raw()：高度图原样写回，群系子块重新打包
     *   → 覆盖写回原键
     * ```
     * **不碰全局 `BiomeData`**（BedrockMap 也不碰）。
     *
     * ⚠️ 写的是**整个区块所有高度**，不是只改地表那层 ——
     * 这是 BedrockMap 的行为，用户也确认按它的做法。
     *
     * @return true = 写成功；false = 该区块没有群系数据（或格式不认识）
     */
    /**
     * @param biomeId Bedrock 原始群系 id
     * @param overwriteLoaded false = 已有群系数据的区块跳过（只写没探索过的）
     * @param allowCreate true = 区块还没有任何群系数据时，新建一份最小 Data3D
     *
     * @return 写入结果（见 [BiomeWriteResult]）
     */
    fun writeChunkBiome(
        cx: Int,
        cz: Int,
        dim: Int,
        biomeId: Int,
        overwriteLoaded: Boolean = true,
        allowCreate: Boolean = true,
    ): BiomeWriteResult {
        // 有没有现成的群系数据？
        val key3d = chunkKey(cx, cz, KEY_DATA_3D, dim)
        val raw3d = try { db.get(key3d) } catch (_: Exception) { null }
        val has3d = raw3d != null && raw3d.size >= 512

        val key2d = chunkKey(cx, cz, KEY_DATA_2D, dim)
        val raw2d = if (has3d) null else (try { db.get(key2d) } catch (_: Exception) { null })
        val has2d = raw2d != null && raw2d.size == 768

        if (!overwriteLoaded && (has3d || has2d)) {
            return BiomeWriteResult.SKIPPED
        }

        if (has3d) {
            // 旧版区块可能有更少/更多的子块 —— 这里保留原数量
            val next = rewriteBiome3D(raw3d!!, biomeId) ?: return BiomeWriteResult.FAILED
            return if (writeRaw(key3d, next)) BiomeWriteResult.WRITTEN
            else BiomeWriteResult.FAILED
        }

        if (has2d) {
            /*
             * Data2D：`[512 高度图][256 群系]`，群系是每列 1 字节。
             * 直接覆写后 256 字节即可 —— 高度图不动。
             */
            val next = raw2d!!.copyOf()
            for (i in 0 until 256) {
                next[512 + i] = (biomeId and 0xFF).toByte()
            }
            return if (writeRaw(key2d, next)) BiomeWriteResult.WRITTEN
            else BiomeWriteResult.FAILED
        }

        if (!allowCreate) return BiomeWriteResult.NO_DATA

        /*
         * 区块完全没有群系数据（从没被游戏加载过）→ 新建一份最小 Data3D。
         *
         * 用户原话：「如果在一个没有加载出来的群系去框选它的时候，
         * 应该是可以提前写入好对应的生成群系条件，而不是说我还得再选一个
         * 区块已经有生成其他群系的区块」。
         *
         * 最小形式：512 字节高度图（全 0）+ 一个扁平群系子块。
         *
         * ⚠️ 高度图填 0 是安全值：真实的高度图只在「顶层方块在哪」时
         * 有用（比如找地表），游戏自己重算它。我们不依赖它做地形。
         *
         * 子块数 = 该维度的高度层数：
         *   主世界（1.18+）  384 / 16 = 24 个子块
         *   下界 / 末地      256 / 16 = 16 个子块
         *
         * ⚠️ 不要按 384 写满所有维度 —— 维度最低 Y 不同（-64 vs 0），
         * 多写出来的空层会让游戏读到底部不存在的子块。
         */
        val layers = if (dim == 0) 24 else 16
        val head = 5
        val out = ByteArray(head + layers * 5)
        // ① 512 字节高度图全 0（默认值）
        // ② 每个子块：0x00 + palette[0] = biomeId
        var p = head
        repeat(layers) {
            out[p] = 0x00
            writeIntLe(out, p + 1, biomeId)
            p += 5
        }
        return if (writeRaw(key3d, out)) BiomeWriteResult.WRITTEN
        else BiomeWriteResult.FAILED
    }

    /**
     * 把 Data3D 里所有群系层改成同一个值，返回新的字节串。
     *
     * 保留 512 字节高度图原样不动，只重写后面的群系子块
     * —— 和 BedrockMap 的 `biome3d::to_raw()` 一致。
     */
    private fun rewriteBiome3D(raw: ByteArray, biomeId: Int): ByteArray? {
        if (raw.size < 512) return null

        // 数一下子块个数：跳过 512 字节头，按子块头里的位宽逐个算长度。
        val subCount = countBiomeSubChunks(raw)
        if (subCount <= 0) return null

        val out = ByteArrayOutputStream(raw.size)
        // ① 高度图原样拷贝
        out.write(raw, 0, 512)

        /*
         * ② 每个子块重写。
         *
         * 全是同一个群系时，BedrockMap 的 append_packed_biome_sub_chunk
         * 走的是最简形式：
         *   `0x00` + int32(palette[0])   ← bits=0，没有索引数组
         * 这一个分支就把 4096 个索引全省了（整个子块只剩 5 字节）。
         * 只有 palette 为空或 none 时才写 0xff。
         */
        val head = 0x00.toByte()
        val payload = ByteArray(5)
        payload[0] = head
        writeIntLe(payload, 1, biomeId)

        repeat(subCount) {
            out.write(payload)
        }

        return out.toByteArray()
    }

    /**
     * 数一下 Data3D 里有多少个群系子块。
     *
     * 不能只用「(总长-512)/固定长度」：子块长度随 palette 变化
     * （5 字节、几个字节、到几十字节不等）。所以得按格式走一遍。
     */
    private fun countBiomeSubChunks(raw: ByteArray): Int {
        var offset = 512
        var n = 0
        while (offset < raw.size) {
            val p = offset
            val head = raw[p].toInt() and 0xFF
            if (head == 0xFF) {
                offset += 1
                n++
                continue
            }
            val bits = head ushr 1
            var q = p + 1
            var paletteLen = 1
            if (bits != 0) {
                if (bits > 32) return n
                val perWord = 32 / bits
                if (perWord <= 0) return n
                var wordCount = SUB_CHUNK_VOLUME / perWord
                if (SUB_CHUNK_VOLUME % perWord != 0) wordCount++
                q += wordCount * 4
                if (q + 4 > raw.size) return n
                paletteLen = readIntLe(raw, q)
                q += 4
            }
            if (paletteLen <= 0 || paletteLen > 4096) return n
            q += paletteLen * 4
            if (q > raw.size) return n
            offset = q
            n++
        }
        return n
    }

    private fun readIntLe(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or
            ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun writeIntLe(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v ushr 8) and 0xFF).toByte()
        b[at + 2] = ((v ushr 16) and 0xFF).toByte()
        b[at + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    /** Data2D：`[512 字节高度图][256 字节群系，每列 1 字节]`，共 768 字节。 */
    private fun parseBiome2D(raw: ByteArray): BiomeColumn? {
        if (raw.size < 768) return null
        val top = IntArray(256)
        for (x in 0 until 16) {
            for (z in 0 until 16) {
                // data_3d.cpp:198 -> data[512 + x + 16 * z]
                top[x * 16 + z] = raw[512 + x + 16 * z].toInt() and 0xFF
            }
        }
        return BiomeColumn(top)
    }
}

/** 调色板条目：方块名 + 状态候选串。 */
class PaletteEntry(val name: String, val tags: List<String>)

/** 一个子区块的第 0 层。 */
class BlockLayer(val indices: IntArray, val palette: List<PaletteEntry>) {
    /** 按 `x + z*16 + y*256` 之外的顺序取值：注意这里是 `y + z*16 + x*256`。 */
    fun entryAt(x: Int, y: Int, z: Int): PaletteEntry? {
        val idx = y + z * 16 + x * 256
        if (idx !in indices.indices) return null
        val pi = indices[idx]
        return palette.getOrNull(pi)
    }
}

class SubChunk(
    val yIndex: Int,
    /** 第 0 层：主体方块。 */
    val layer: BlockLayer,
    /** 第 1 层：水/植物等覆盖层，可能为 null。 */
    val overlay: BlockLayer? = null,
)

/** 每列顶部群系 id，索引 `x*16 + z`（与存档里 Layer[x*16+z] 一致）。 */
class BiomeColumn(val ids: IntArray) {
    fun at(x: Int, z: Int): Int = ids.getOrElse(x * 16 + z) { -1 }
}

/** 解析后的区块。 */
class ParsedChunk(
    val cx: Int,
    val cz: Int,
    val dim: Int,
    val subChunks: Map<Int, SubChunk>,
    val biomes: BiomeColumn?,
) {
    /** 该区块是否有地形数据。 */
    val hasTerrain: Boolean get() = subChunks.isNotEmpty()

    /** 子区块的 Y 索引范围（含端点）。 */
    val yIndexRange: IntRange?
        get() = if (subChunks.isEmpty()) null else {
            val keys = subChunks.keys
            keys.min()..keys.max()
        }
}
