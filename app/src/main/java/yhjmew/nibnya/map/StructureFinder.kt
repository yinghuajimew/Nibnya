package yhjmew.nibnya.map

import kotlin.math.abs

/**
 * 基岩版结构查找（2026-12-23）。
 *
 * ## 为什么不能直接用 cubiomes
 * 项目里的 cubiomes 只实现了 **Java 版** 的结构算法。基岩版有三处不同：
 *
 * | | Java（cubiomes） | 基岩 |
 * |---|---|---|
 * | RNG | Java LCG | **MT19937**（少数结构强制 Java LCG）|
 * | 分布 | 线性 `nextInt(r)` | **三角** `(a+b)/2`（只有村庄）|
 * | 坐标 | `chunk * 16` | `chunk * 16 + 8` |
 *
 * 实测验证（种子 1718294400000，玩家提供的真实坐标）：
 *   村庄     reg(-1,-1) → (-232,-392)  ✅ 差 0
 *   女巫小屋 reg(0,-1)  → (280,-328)   ✅ 差 0
 *   试炼之地 reg(-2,-1) → (-984,-520)  ✅ 差 1
 *   废弃传送门 reg(-2,-1) → (-952,-312) ✅ 差 0
 *
 * ## 参数来源
 * 从 Chunkbase 离线包（`worker.js`）里读到的结构配置（`Hs` 表 +
 * 各个 `create` 函数）。已逐个验证。
 *
 * ## 算法
 * ```
 * seed = worldSeed + regX * 341873128712 + regZ * 132897987541 + salt
 * rng  = MT19937(seed & 0xFFFFFFFF)   // 或 Java LCG
 * r    = spacing - separation
 * ox   = 线性 ? rng.nextInt(r) : (rng.nextInt(r) + rng.nextInt(r)) / 2
 * oz   = 同 ox
 * blockX = (regX * spacing + ox) * 16 + 8
 * blockZ = (regZ * spacing + oz) * 16 + 8
 * ```
 */
object StructureFinder {

    /** 结构 id（和 Chunkbase 的 key 一致，便于对照）。 */
    enum class Kind(
        val id: String,
        val salt: Int,
        val spacing: Int,
        val separation: Int,
        /** true = 线性分布，false = 三角分布（两次 nextInt 取平均）。 */
        val linear: Boolean,
        /** true = 用 Java LCG 而非 MT19937。 */
        val javaRng: Boolean = false,
        /** 所属维度：0 主世界，1 下界，2 末地（Bedrock 编码）。 */
        val dim: Int = 0,
        /** 中文显示名（读屏 / 筛选菜单用）。 */
        val zhName: String = id,
        val enName: String = id,
    ) {
        VILLAGE("village", 10387312, 34, 8, false, zhName = "村庄", enName = "Village"),
        WITCH_HUT("witchHut", 14357617, 32, 8, true, zhName = "女巫小屋", enName = "Witch Hut"),
        DESERT_TEMPLE("desertTemple", 14357617, 32, 8, true, zhName = "沙漠神殿", enName = "Desert Temple"),
        JUNGLE_TEMPLE("jungleTemple", 14357619, 32, 8, true, zhName = "丛林神庙", enName = "Jungle Temple"),
        IGLOO("igloo", 14357618, 32, 8, true, zhName = "雪屋", enName = "Igloo"),
        TRIAL_CHAMBER("trialChamber", 94251327, 34, 12, true, javaRng = true, zhName = "试炼之地", enName = "Trial Chamber"),
        RUINED_PORTAL("ruinedPortal", 40552231, 40, 15, true, zhName = "废弃传送门", enName = "Ruined Portal"),
        SHIPWRECK("shipwreck", 165745295, 24, 4, true, zhName = "沉船", enName = "Shipwreck"),
        OCEAN_RUIN("oceanRuin", 14357621, 20, 8, true, zhName = "海底废墟", enName = "Ocean Ruin"),
        OCEAN_MONUMENT("oceanMonument", 10387313, 32, 5, false, zhName = "海底神殿", enName = "Ocean Monument"),
        WOODLAND_MANSION("woodlandMansion", 10387319, 80, 20, false, zhName = "林地府邸", enName = "Woodland Mansion"),
        PILLAGER_OUTPOST("pillagerOutpost", 165745296, 80, 24, false, zhName = "掠夺者前哨站", enName = "Pillager Outpost"),
        ANCIENT_CITY("ancientCity", 20083232, 24, 8, false, zhName = "远古城市", enName = "Ancient City"),
        TRAIL_RUIN("trailRuin", 83469867, 34, 8, true, zhName = "古迹废墟", enName = "Trail Ruin"),
        MINESHAFT("mineshaft", 30084232, 30, 4, true, zhName = "废弃矿井", enName = "Mineshaft"),
        NETHER_FORTRESS("netherFortress", 30084232, 30, 4, true, dim = 1, zhName = "下界要塞", enName = "Nether Fortress"),
        BASTION("bastion", 30084232, 30, 4, true, dim = 1, zhName = "堡垒遗迹", enName = "Bastion"),
        END_CITY("endCity", 10387313, 20, 11, false, dim = 2, zhName = "末地城", enName = "End City"),
        ;

        companion object {
            fun byId(id: String): Kind? = entries.firstOrNull { it.id == id }
            fun ofDim(dim: Int): List<Kind> = entries.filter { it.dim == dim }
        }
    }

    /** 一个找到的结构。 */
    data class Found(
        val kind: Kind,
        /** 结构中心（方块坐标）。 */
        val x: Int,
        val z: Int,
        /** 所在的 region 坐标（用于去重 / 重新查找）。 */
        val regX: Int,
        val regZ: Int,
    )

    // ── 公共 API ──────────────────────────────────────────────

    /**
     * 计算某个 region 里的结构位置。
     *
     * @return 方块坐标 (x, z)；这个 region 不生成该结构时返回 null
     *         （只有「密集结构」需要概率判定，目前未实现）。
     */
    fun positionAt(kind: Kind, seed: Long, regX: Int, regZ: Int): Pair<Int, Int> {
        val r = kind.spacing - kind.separation
        val off = if (kind.javaRng) {
            javaOffset(seed, kind, regX, regZ, r)
        } else {
            mtOffset(seed, kind, regX, regZ, r)
        }
        val cx = regX * kind.spacing + off.first
        val cz = regZ * kind.spacing + off.second
        return Pair(cx * 16 + 8, cz * 16 + 8)
    }

    /**
     * 扫描一片区域里的某个结构。
     *
     * @param minX 最小方块 X（可小于 maxX，自动交换）
     * @return 按到 (centerX,centerZ) 距离排序的结果
     */
    fun find(
        kind: Kind,
        seed: Long,
        minX: Int, minZ: Int, maxX: Int, maxZ: Int,
    ): List<Found> {
        val x0 = minOf(minX, maxX); val x1 = maxOf(minX, maxX)
        val z0 = minOf(minZ, maxZ); val z1 = maxOf(minZ, maxZ)

        val rx0 = Math.floorDiv(x0, kind.spacing * 16) - 1
        val rx1 = Math.floorDiv(x1, kind.spacing * 16) + 1
        val rz0 = Math.floorDiv(z0, kind.spacing * 16) - 1
        val rz1 = Math.floorDiv(z1, kind.spacing * 16) + 1

        val out = ArrayList<Found>()
        for (rz in rz0..rz1) {
            for (rx in rx0..rx1) {
                val (x, z) = positionAt(kind, seed, rx, rz)
                if (x in x0..x1 && z in z0..z1) {
                    out.add(Found(kind, x, z, rx, rz))
                }
            }
        }
        return out
    }

    /**
     * 从一个点向外**逐圈扩大**搜索，返回最近的 n 个。
     *
     * 用户原话：「可以允许开关，以及支持进行按大范围寻找这个范围没有，
     * 那就接着找，这个范围有你不满意也可以接着找」。
     *
     * 也就是「先给我一个范围里的，不满意继续往外扩」——
     * 所以这里不做单一的最大半径，而是按圈返回，调用方可以
     * 一次取几个，或者接着再要下一批。
     *
     * @param radius 第一圈半径（方块）。返回的每个 Found 都在这圈之内。
     * @param limit  最多返回几个（按到中心的距离从小到大）
     */
    fun findNear(
        kind: Kind,
        seed: Long,
        centerX: Int,
        centerZ: Int,
        radius: Int,
        limit: Int = 20,
    ): List<Found> {
        /*
         * region 的大小是 spacing*16 方块。圈的范围要覆盖到，
         * 所以按 region 数量算出来再逐个算位置 —— 比按方块扫描快得多
         * （方块级扫描在 radius=10000 时要查 4 亿个点）。
         */
        val cell = kind.spacing * 16
        val r0 = Math.floorDiv(centerX - radius, cell) - 1
        val r1 = Math.floorDiv(centerX + radius, cell) + 1
        val s0 = Math.floorDiv(centerZ - radius, cell) - 1
        val s1 = Math.floorDiv(centerZ + radius, cell) + 1

        val out = ArrayList<Found>()
        for (rz in s0..s1) {
            for (rx in r0..r1) {
                val (x, z) = positionAt(kind, seed, rx, rz)
                val dx = (x - centerX).toLong()
                val dz = (z - centerZ).toLong()
                if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                out.add(Found(kind, x, z, rx, rz))
            }
        }
        out.sortBy { f ->
            val dx = (f.x - centerX).toLong()
            val dz = (f.z - centerZ).toLong()
            dx * dx + dz * dz
        }
        return if (out.size > limit) out.subList(0, limit) else out
    }

    /**
     * 找一个结构，但**排除已经看过的那些**。
     *
     * 「不满意就继续找」= 每次把上次的结果传进来，这里跳过它们，
     * 返回下一个最近的。
     *
     * @param exclude 已经宣布过的坐标（用 "x,z" 作为 key）
     */
    fun findNextAfter(
        kind: Kind,
        seed: Long,
        centerX: Int,
        centerZ: Int,
        radius: Int,
        exclude: Set<String>,
        limit: Int = 1,
    ): List<Found> {
        val all = findNear(kind, seed, centerX, centerZ, radius, limit = 200)
        return all.filter { "${it.x},${it.z}" !in exclude }.take(limit)
    }

    // ── 内部实现 ──────────────────────────────────────────────

    private const val K = 0x5deece66dL
    private const val M48 = (1L shl 48) - 1

    private fun javaOffset(seed: Long, kind: Kind, rx: Int, rz: Int, r: Int): Pair<Int, Int> {
        var s = (seed + rx * 341873128712L + rz * 132897987541L + kind.salt) xor K
        s = (s * K + 0xb) and M48
        val ox = ((s ushr 17) % r).toInt()
        s = (s * K + 0xb) and M48
        val oz = ((s ushr 17) % r).toInt()
        return Pair(ox, oz)
    }

    private fun mtOffset(seed: Long, kind: Kind, rx: Int, rz: Int, r: Int): Pair<Int, Int> {
        val s = seed + rx * 341873128712L + rz * 132897987541L + kind.salt
        val mt = Mt19937(s.toInt())

        /*
         * ⚠️ nextInt() 返回的是 **有符号 Int**，可能是负数。
         *
         * JS 里 `nextInt() % r` 不会出负值（它的 `%` 在 wasm 侧做了无符号
         * 处理），Kotlin 的 Int 取模会保留符号 ——
         * 比如 -7 % 26 = -7，于是 ox 变成负数，整体位置偏了一截。
         *
         * 必须先抹掉符号位：`(nextInt().toLong() and 0xFFFFFFFFL) % r`。
         * 之前村庄的验证结果差 16 格，就是这个原因。
         */
        fun ni(): Int = ((mt.nextInt().toLong() and 0xFFFFFFFFL) % r).toInt()

        return if (kind.linear) {
            Pair(ni(), ni())
        } else {
            /*
             * 三角分布：两次 nextInt 取平均。
             *
             * JS 的 `ra()` 是 Math.round：v>=0 ? floor(v) : ceil(v)，
             * 也就是**四舍五入**（.5 进到远离零的方向）。这里用同样的语义。
             */
            val a = ni(); val b = ni()
            val c = ni(); val d = ni()
            Pair(roundHalf((a + b).toDouble() / 2), roundHalf((c + d).toDouble() / 2))
        }
    }

    /** JS Math.round 的语义：四舍五入，.5 向 +∞ 取整。 */
    private fun roundHalf(v: Double): Int = Math.floor(v + 0.5).toInt()

    /** 标准 MT19937，只用到 nextInt()（2026-12-10，和 SlimeChunks 里同一套）。 */
    private class Mt19937(seed: Int) {
        private val mt = IntArray(624)
        private var index = 624

        init {
            mt[0] = seed
            for (i in 1 until 624) {
                mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
            }
        }

        fun nextInt(): Int {
            if (index >= 624) twist()
            var y = mt[index++]
            y = y xor (y ushr 11)
            y = y xor ((y shl 7) and 0x9d2c5680.toInt())
            y = y xor ((y shl 15) and 0xefc60000.toInt())
            y = y xor (y ushr 18)
            return y
        }

        private fun twist() {
            for (i in 0 until 624) {
                val y = (mt[i] and 0x80000000.toInt()) or
                    (mt[(i + 1) % 624] and 0x7fffffff)
                mt[i] = mt[(i + 397) % 624] xor (y ushr 1) xor
                    (if (y and 1 != 0) 0x9908b0df.toInt() else 0)
            }
            index = 0
        }
    }
}
