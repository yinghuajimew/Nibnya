package yhjmew.nibnya.map

import yhjmew.nibnya.db.LevelDb

/**
 * 查某一列方块，算出一个「站得住」的 Y（2026-12-09）。
 *
 * ## 为什么需要它
 * 传送只改 x/z 时，Y 还是原地的旧值 —— 目标若是山坡，玩家会卡在
 * 石头里；若是水面，会直接掉进去。光看地图（俯视）根本判断不出高度。
 *
 * ## 判定规则
 * 「能站」= 脚下一格实心 + 脚、头两格可穿过。
 * 从上往下找第一处满足的，找不到再往上找。
 *
 * ## 为什么不做完整碰撞盒
 * 这个 App 只读方块名，没有方块的 collision shape 数据。
 * 与其维护一张永远不全的表，不如只把「明显可穿过」的方块列出来，
 * 其余一律算实心 —— 宁可站高一点，也不要把人塞进石头里。
 */
class ColumnProbe(db: LevelDb) {

    companion object {
        /** Bedrock 世界高度范围（1.18+）。 */
        const val MIN_Y = -64
        const val MAX_Y = 320

        /**
         * 可以穿过的方块。
         *
         * 只收「站进去不会卡住」的：空气、液体、花草、火把、铁轨之类。
         * 门、栅栏、台阶这些虽然能走，但占体积，按实心处理更安全。
         */
        private val PASSABLE = setOf(
            "air", "cave_air", "void_air",
            "water", "flowing_water", "lava", "flowing_lava",
            "short_grass", "tallgrass", "tall_grass", "fern", "large_fern",
            "double_plant", "grass", "dead_bush", "vine", "seagrass", "kelp",
            "sugar_cane", "reeds", "sweet_berry_bush",
            "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet",
            "red_tulip", "orange_tulip", "white_tulip", "pink_tulip",
            "oxeye_daisy", "cornflower", "lily_of_the_valley",
            "sunflower", "lilac", "rose_bush", "peony",
            "red_flower", "yellow_flower",
            "snow_layer", "torch", "lantern", "soul_lantern",
            "rail", "powered_rail", "detector_rail", "activator_rail",
            "redstone_wire", "tripwire", "trip_wire", "web", "cobweb",
            "fire", "soul_fire",
        )
    }

    private val reader = ChunkReader(db)

    // 只缓存最后一块：一次扫描本来就在同一个区块里
    private var cachedCx = Int.MIN_VALUE
    private var cachedCz = Int.MIN_VALUE
    private var cachedDim = Int.MIN_VALUE
    private var cached: ParsedChunk? = null

    /** 取某个方块的名字；区块不存在或没有这一层时返回 null。 */
    private fun blockAt(x: Int, y: Int, z: Int, dim: Int): String? {
        if (y < MIN_Y || y > MAX_Y) return null
        val cx = x shr 4
        val cz = z shr 4
        if (cx != cachedCx || cz != cachedCz || dim != cachedDim) {
            cached = reader.readChunk(cx, cz, dim)
            cachedCx = cx
            cachedCz = cz
            cachedDim = dim
        }
        val chunk = cached ?: return null
        val sub = chunk.subChunks[y shr 4] ?: return null
        return sub.layer.entryAt(x and 15, y and 15, z and 15)?.name
            ?.removePrefix("minecraft:")
    }

    private fun isPassable(name: String?): Boolean {
        // 读不到就当空 —— 没数据的地方本来也站不住，由「脚下实心」兜住
        if (name == null) return true
        return name in PASSABLE
    }

    private fun isSolid(name: String?): Boolean = name != null && name !in PASSABLE

    private fun canStand(x: Int, y: Int, z: Int, dim: Int): Boolean =
        isPassable(blockAt(x, y, z, dim)) &&
            isPassable(blockAt(x, y + 1, z, dim)) &&
            isSolid(blockAt(x, y - 1, z, dim))

    /**
     * 找一个能站的 Y。
     *
     * ## 方向很重要
     *   ① 起点在方块里（山体内部）→ **向上**找出口。
     *      如果先向下，会顺着山坡一路钻到山脚，人就被埋进山里了。
     *   ② 起点悬空（旧 Y 偏高，或者目标在水面）→ **向下**找地面。
     *   ③ 都找不到再反向兜一圈。
     *
     * 这两个方向都试过之后还是没有可站的位置，就返回 null，
     * 调用方保持原 Y —— 宁可不改，也不要瞎猜一个。
     *
     * @return null = 这一列没有可站的位置（虚空 / 纯水柱）。
     */
    @Synchronized
    fun findSafeY(x: Int, z: Int, dim: Int, preferredY: Int): Int? {
        val start = preferredY.coerceIn(MIN_Y + 1, MAX_Y - 1)

        if (isSolid(blockAt(x, start, z, dim))) {
            var y = start + 1
            while (y <= MAX_Y - 1) {
                if (canStand(x, y, z, dim)) return y
                y++
            }
        } else {
            var y = start
            while (y >= MIN_Y + 1) {
                if (canStand(x, y, z, dim)) return y
                y--
            }
        }

        var y = start + 1
        while (y <= MAX_Y - 1) {
            if (canStand(x, y, z, dim)) return y
            y++
        }
        return null
    }
}
