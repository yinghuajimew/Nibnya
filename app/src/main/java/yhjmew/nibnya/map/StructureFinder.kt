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

    /**
     * 基岩版版本档位（2026-12-23）。
     *
     * ## 为什么需要它
     * 用户原话：「我记得它里面是可以选择版本的，可以把选择版本给添加进去，
     * 这样子就不会说不能选择对应的种子版本而搜索到不对应的版本」。
     *
     * 结构参数（spacing / separation / 线性 or 三角 / RNG 类型）在版本之间
     * **会变**。举几个从 Chunkbase worker.js 里读到的例子：
     *
     *   村庄     <1.18: 27/10 三角      ≥1.18: 34/8 三角
     *   沉船     <1.18: 10/5  三角      ≥1.18: 24/4 线性
     *   海底废墟 <1.18: 12/7  三角      ≥1.18: 20/8 线性
     *   古迹废墟 <1.20.60: MT19937      ≥1.20.60: Java LCG
     *   下界要塞 永远 spacing=30（Java 是 27）
     *
     * 用错版本 → 算出来的坐标整个偏掉。
     *
     * ## 值
     * 用 `major*10000 + minor*100 + patch` 编码（1.18.0 = 101800），
     * 和 Chunkbase 的 `$e.V1_18 = 101800` 一致 —— 方便对照。
     */
    enum class Version(val code: Int, val label: String) {
        V1_14(101400, "1.14"),
        V1_16(101600, "1.16"),
        V1_17(101700, "1.17"),
        V1_18(101800, "1.18"),
        V1_19(101900, "1.19"),
        V1_20(102000, "1.20"),
        V1_20_60(102006, "1.20.60"),
        V1_21(102100, "1.21"),
        V1_21_40(102104, "1.21.40"),
        V1_21_50(102105, "1.21.50"),
        V1_21_60(102106, "1.21.60"),
        V1_21_70(102107, "1.21.70"),
        V1_21_80(102108, "1.21.80"),
        V1_21_90(102109, "1.21.90"),
        V1_21_110(102111, "1.21.110"),
        V1_21_120(102112, "1.21.120"),
        V26_30(263000, "26.30"),
        V26_40(264000, "26.40"),
        V26_50(265000, "26.50"),
        V26_60(266000, "26.60"),
        V26_70(267000, "26.70"),
        ;

        companion object {
            /**
             * 从存档版本号（如 "1.26.70" / "1.21.120"）映射到档位。
             *
             * 游戏 1.26.x 之后改名成 26.x —— 所以 major 是 1 时看 minor，
             * major 是 26/27 时看 major 本身。
             */
            fun fromVersionString(v: String?): Version {
                if (v.isNullOrBlank()) return V26_70
                val p = v.split('.')
                val a = p.getOrNull(0)?.toIntOrNull() ?: return V26_70
                val b = p.getOrNull(1)?.toIntOrNull() ?: 0
                val c = p.getOrNull(2)?.toIntOrNull() ?: 0
                if (a >= 26) {
                    return when {
                        a >= 26 && b >= 70 -> V26_70
                        a >= 26 && b >= 60 -> V26_60
                        a >= 26 && b >= 50 -> V26_50
                        a >= 26 && b >= 40 -> V26_40
                        else -> V26_30
                    }
                }
                if (a != 1) return V26_70
                return when {
                    b >= 21 && c >= 120 -> V1_21_120
                    b >= 21 && c >= 110 -> V1_21_110
                    b >= 21 && c >= 90 -> V1_21_90
                    b >= 21 && c >= 80 -> V1_21_80
                    b >= 21 && c >= 70 -> V1_21_70
                    b >= 21 && c >= 60 -> V1_21_60
                    b >= 21 && c >= 50 -> V1_21_50
                    b >= 21 && c >= 40 -> V1_21_40
                    b >= 21 -> V1_21
                    b == 20 && c >= 60 -> V1_20_60
                    b == 20 -> V1_20
                    b == 19 -> V1_19
                    b == 18 -> V1_18
                    b == 17 -> V1_17
                    b == 16 -> V1_16
                    else -> V1_14
                }
            }
        }
    }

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
        /**
         * 允许生成的群系（Java/cubiomes id）。
         *
         * ## 为什么必须有这个
         * 用户截图：「陆地上哪来的沉船，还有深海里哪来的女巫小屋以及村庄？」
         *
         * 结构位置只是**候选**：游戏还会检查落点的群系，不对就不生成。
         * 我们之前只算了位置、没做这一步，于是把「候选」当成了「一定存在」，
         * 陆地上出现沉船、深海里出现村庄。
         *
         * 数据来源：Chunkbase 的 `allowedBiomes` 表（worker.js）。
         * 空数组 = 不检查（该结构不看群系，或还没收录）。
         *
         * 值是 **Java/cubiomes id** —— 因为 SeedTerrainSource.biomeAt()
         * 返回的就是这套（cubiomes 是 Java 版引擎）。
         */
        val biomes: IntArray = IntArray(0),
        /**
         * 缩放到多大时还显示（Chunkbase 的 maxTileSize 档位，2026-12-25）。
         *
         * seedmap 在缩小时会**逐档隐藏**结构（见 app.js 的 nN）：
         *   可见 ⇔ maxTileSize >= 256 || bpp <= maxTileSize / 4
         * 档位（Cn）：chunkClassifier=8, veryBig=16, big=32,
         *             normal=128, small=256
         * 这样缩得很远时不会把成千上万个点全画出来（卡）。
         * 值取自 app.js 每个 POI 的 maxTileSize。
         */
        val maxTileSize: Int = 128,
    ) {
        VILLAGE("village", 10387312, 34, 8, false, zhName = "村庄", enName = "Village",
            biomes = intArrayOf(1, 129, 35, 12, 5, 19, 30, 31, 2, 177)),
        WITCH_HUT("witchHut", 14357617, 32, 8, true, zhName = "女巫小屋", enName = "Witch Hut",
            biomes = intArrayOf(6, 134)),
        DESERT_TEMPLE("desertTemple", 14357617, 32, 8, true, zhName = "沙漠神殿", enName = "Desert Temple",
            biomes = intArrayOf(2, 17)),
        JUNGLE_TEMPLE("jungleTemple", 14357617, 32, 8, true, zhName = "丛林神庙", enName = "Jungle Temple",
            biomes = intArrayOf(21, 22)),
        IGLOO("igloo", 14357617, 32, 8, true, zhName = "雪屋", enName = "Igloo",
            biomes = intArrayOf(12, 30, 179)),
        TRIAL_CHAMBER("trialChamber", 94251327, 34, 12, true, javaRng = true, zhName = "试炼之地", enName = "Trial Chamber", maxTileSize = 32),
        RUINED_PORTAL("ruinedPortal", 40552231, 40, 15, true, zhName = "废弃传送门", enName = "Ruined Portal", maxTileSize = 32),
        /*
         * 下界废弃传送门（2026-12-23 补）。
         * spacing 25 / separation 10（主世界是 40/15）——
         * 来自 MCBE-seedcracker 的 structures.json。
         */
        RUINED_PORTAL_NETHER("ruinedPortalNether", 40552231, 25, 10, true, dim = 1,
            zhName = "废弃传送门（下界）", enName = "Ruined Portal (Nether)", maxTileSize = 32),
        SHIPWRECK("shipwreck", 165745295, 24, 4, true, zhName = "沉船", enName = "Shipwreck",
            biomes = intArrayOf(16, 26, 15, 0, 24, 46, 49, 45, 48, 10, 50, 44), maxTileSize = 32),
        OCEAN_RUIN("oceanRuin", 14357621, 20, 8, true, zhName = "海底废墟", enName = "Ocean Ruin",
            biomes = intArrayOf(24, 47, 48, 49, 50) /* 只要深海系（浅海不该出现） */, maxTileSize = 32),
        OCEAN_MONUMENT("oceanMonument", 10387313, 32, 5, false, zhName = "海底神殿", enName = "Ocean Monument",
            biomes = intArrayOf(24, 47, 48, 49, 50) /* deep_ocean/deep_warm/deep_lukewarm/deep_cold/deep_frozen */),
        WOODLAND_MANSION("woodlandMansion", 10387319, 80, 20, false, zhName = "林地府邸", enName = "Woodland Mansion",
            biomes = intArrayOf(29, 157, 186, 175, 174, 187, 189) /* 黑森林 + 苍白之园 */, maxTileSize = 256),
        PILLAGER_OUTPOST("pillagerOutpost", 165745296, 80, 24, false, zhName = "掠夺者前哨站", enName = "Pillager Outpost",
            biomes = intArrayOf(1, 2, 17, 35, 36, 5, 19, 12, 30, 31, 32, 33, 160, 161, 179)),
        ANCIENT_CITY("ancientCity", 20083232, 24, 8, false, zhName = "远古城市", enName = "Ancient City",
            /*
             * 2026-12-30：不要用 MapView 的「地表群系」过滤 —— deep_dark 是
             * 地下群系，地表 biomeAt 永远查不到它，会把所有远古城市筛掉。
             * 真正的判定在 find() 里：biomeAt(chunk*16, -27, chunk*16) == 183。
             */
            biomes = intArrayOf()),
        TRAIL_RUIN("trailRuin", 83469867, 34, 8, true, zhName = "古迹废墟", enName = "Trail Ruin",
            biomes = intArrayOf(5, 30, 32, 160, 155, 21) /* Chunkbase Cu：taiga/snowy_taiga/old_growth_pine_taiga/old_growth_spruce_taiga/old_growth_birch_forest/jungle */),
        /*
         * 废弃矿井：**不走区域网格**，是 carver RNG 逐区块判定
         * （2026-12-23 发现）。
         *
         * 之前按「spacing 30 / salt 30084232」算，那是错的 ——
         * 查 Chunkbase 的 wasm 输出发现坐标对不上，才会去翻
         * MCBE-seedcracker 的实现。见 [perChunk]。
         *
         * spacing/separation 留 0（占位，不走通用路径）。
         */
        MINESHAFT("mineshaft", 0, 0, 0, true, zhName = "废弃矿井", enName = "Mineshaft", maxTileSize = 16),

        /*
         * 废弃营地（2026-12-23 第三轮）。
         *
         * 普通区域网格 + Java LCG（seedcracker 的 structures.json）：
         * salt 91231127 / spacing 37 / separation 8 / linear。
         * 1.26.50+ 才有（Chunkbase 的 supportsWorld 要求 bedrock >= V26_50）。
         *
         * 验证：Chunkbase wasm 给出的 149 个营地，按 4-chunk grid
         * 全都能对上（建筑跨区块，CB 记的是实际放置块）。
         */
        ABANDONED_CAMP("abandonedCamp", 91231127, 37, 8, true, javaRng = true,
            zhName = "废弃营地", enName = "Abandoned Camp"),
        NETHER_FORTRESS("netherFortress", 30084232, 30, 4, true, dim = 1, zhName = "下界要塞", enName = "Nether Fortress", maxTileSize = 32),
        BASTION("bastion", 30084232, 30, 4, true, dim = 1, zhName = "堡垒遗迹", enName = "Bastion", maxTileSize = 32),
        END_CITY("endCity", 10387313, 20, 11, false, dim = 2, zhName = "末地城", enName = "End City"),

        /*
         * 要塞（2026-12-23 补）。
         *
         * 基岩版的要塞分两部分（见 Chunkbase 的 `mc.create`）：
         *   · `jc` —— 地形扫描版（3 个，找村庄附近的）← 需要噪声引擎，做不了
         *   · `kc` —— 纯公式版（每 200×200 区块一个 tile，25% 概率）
         * 这里只做 `kc` 这部分 —— 已经用 wasm 跑出的真实坐标验证过。
         *
         * ⚠️ 这不是「全部要塞」：还有 3 个由地形扫描决定的要塞看不到。
         * 但 `kc` 那部分是精确的。
         */
        STRONGHOLD("stronghold", 0, 200, 0, true,
            zhName = "要塞", enName = "Stronghold", maxTileSize = 256),

        /*
         * 埋藏宝藏（2026-12-23 补）。
         * spacing 4 / separation 2 / salt 16842397 / 三角分布。
         * 群系：沙滩 + 雪滩 + 石岸 + 蘑菇岛岸（Chunkbase 的 Ao）。
         */
        BURIED_TREASURE("buriedTreasure", 16842397, 4, 2, false,
            zhName = "埋藏的宝藏", enName = "Buried Treasure",
            biomes = intArrayOf(16, 26, 25, 15), maxTileSize = 32),

        /*
         * 以下是「逐区块」结构（2026-12-23 补，第二轮）。
         *
         * 它们不走区域网格（region grid），而是**每个区块**用
         * decoration / carver RNG 判一次。算法来自开源项目
         * Alist2930/MCBE-seedcracker 的 core/native_src/crack_low32.c
         * （注释里写明是对真实存档验证过的），并用 Chunkbase 的 wasm
         * 引擎逐点核过：
         *
         *   沙漠水井  121/121  ✓
         *   紫水晶洞  54872/54872 ✓
         *   废弃矿井  5766/5766 ✓
         *
         * 它们都只看世界种子的**低 32 位**（MT19937 的 setSeed 会截断）。
         */
        DESERT_WELL("desertWell", 0, 0, 0, true,
            zhName = "沙漠水井", enName = "Desert Well",
            biomes = intArrayOf(2), maxTileSize = 32),          // desert
        AMETHYST_GEODE("amethystGeode", 0, 0, 0, true,
            zhName = "紫水晶洞", enName = "Amethyst Geode", maxTileSize = 8),

        /*
         * 峡谷（2026-12-23 第四轮）。
         * 也是逐区块：每区块 nextInt(100)==0（1.21.60+）
         * 或 nextInt(150)==0（更早版本）。
         * 验证：Chunkbase 的 359 条全中（x/y/z/thickness 全对）。
         */
        RAVINE("ravine", 0, 0, 0, true,
            zhName = "峡谷", enName = "Ravine", maxTileSize = 8),

        /*
         * 地牢（2026-12-24 补）。
         *
         * ⚠️ 逐区块，**不是每区块最多一个**：还能有"洞穴位"的另一类（y 0..319）。
         * 见 [dungeonAt]。
         */
        DUNGEON("dungeon", 0, 0, 0, true,
            zhName = "地牢", enName = "Dungeon", maxTileSize = 8),

        /*
         * 以下是「Chunkbase 引擎」版结构（2026-12-24）。
         *
         * 它们都需要 **方块级地形**（洞穴/空气/石头），cubiomes 做不了。
         * 实现方式：把 Chunkbase 的 engine.simd.wasm 用 wasm2c 转成 C
         * 编进 so（见 cpp/wasm/），通过 SeedTerrainSource.wasmFind 调。
         * 所以这些结构的 [StructureFinder.find] 会走 wasm 分支。
         *
         * spacing/separation 留 0（不走区域网格）。
         */
        FOSSIL("fossil", 0, 0, 0, true, zhName = "化石", enName = "Fossil", maxTileSize = 8),
        FOSSIL_NETHER("fossilNether", 0, 0, 0, true, dim = 1,
            zhName = "下界化石", enName = "Nether Fossil", maxTileSize = 8),
        ORE_VEIN("oreVein", 0, 0, 0, true, zhName = "矿脉", enName = "Ore Vein", maxTileSize = 8),
        CAVE("cave", 0, 0, 0, true, zhName = "洞穴", enName = "Cave", maxTileSize = 16),
        LAVA_POOL("lavaPool", 0, 0, 0, true, zhName = "岩浆池", enName = "Lava Pool", maxTileSize = 8),
        /*
         * 末地折跃门（2026-12-24）。
         *
         * 算法在 JS 层（kl），不在 wasm finder 里：用 wasm 的 chunkGen 高度图
         * + End 群系区域，在 Kotlin 里复刻。见 [endGatewayFind]。
         */
        END_GATEWAY("endGateway", 0, 0, 0, true, dim = 2,
            zhName = "末地折跃门", enName = "End Gateway"),
        /*
         * 附魔金苹果（2026-12-24）。
         *
         * 不是「结构」而是沙漠神殿的战利品 —— 位置 = 沙漠神殿位置，
         * 判定 = 模拟该神殿的战利品表是否出了 enchanted_golden_apple。
         * 见 [goldenAppleFind]。
         */
        GOLDEN_APPLE("goldenApple", 0, 0, 0, true,
            zhName = "附魔金苹果", enName = "Enchanted Golden Apple", maxTileSize = 256),
        /*
         * 出生点（2026-12-25）。Chunkbase 的 Spawn POI：
         * 位置 = 游戏的世界出生点（wasm provider.k / findSpawnPosition），
         * 不是结构、也不看区域网格 —— 每个世界只有一个。
         */
        SPAWN("spawn", 0, 0, 0, true, zhName = "出生点", enName = "Spawn", maxTileSize = 256),
        ;

        companion object {
            fun byId(id: String): Kind? = entries.firstOrNull { it.id == id }
            fun ofDim(dim: Int): List<Kind> = entries.filter { it.dim == dim }

            /**
             * 每个维度的「默认显示」结构（2026-12-27）。
             *
             * 用户原话：「主世界显示出生点，村庄，林地府邸，要塞；下界就显示
             * 猪灵堡垒和下界要塞；末地就显示末地城……如果需要显示别的，让
             * 用户自己去长按出弹窗选择」。
             *
             * 结构 chip 单击打开时如果用户没手动筛过，就只显示这些固定项，
             * 不再一次把几十种全算出来。长按的筛选对话框里会预先勾好这些，
             * 用户改过之后（structureFilterTouched）就以用户的选择为准。
             */
            fun defaults(dim: Int): Set<String> = when (dim) {
                0 -> setOf("spawn", "village", "woodlandMansion", "stronghold")
                1 -> setOf("bastion", "netherFortress")
                2 -> setOf("endCity")
                else -> emptySet()
            }

            /**
             * 这个缩放级别（bpp = 每像素多少方块）下还画不画这类结构。
             *
             * 照 seedmap 的规则（app.js 的 nN）：
             *   visible ⇔ maxTileSize >= 256 || bpp <= maxTileSize / 4
             * 缩得越远、隐藏的类别越多 —— 这样不会一缩小就把
             * 成千上万个点全算/全画出来（用户：「不会因为一直缩小就导致
             * 展示全部，然后就卡」）。
             */
            fun visibleAt(kind: Kind, bpp: Float): Boolean =
                kind.maxTileSize >= 256 || bpp <= kind.maxTileSize / 4f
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
        /**
         * 图标变体（2026-12-25）。
         *
         * 同一类结构在游戏里还有细分：矿脉分铜/铁（raw-copper / raw-iron）、
         * 地牢分骷髅/僵尸/蜘蛛…… 图标要跟着变，不能一律用同一张。
         */
        val variant: String? = null,
        /**
         * 结构的高度（Y，可空；2026-12-26）。
         *
         * 只有「查得出 Y」的结构才有 —— 跟 Chunkbase 一样：
         *   · 有 Y：地牢 / 洞穴 / 矿脉 / 岩浆池 / 峡谷 / 化石 /
         *           下界化石 / 远古城市(-51)
         *   · 没 Y：村庄、神殿这些只有 X/Z 的（Chunkbase 也没有）
         */
        val y: Int? = null,
        /**
         * 洞穴大小（wasm 的 count，2026-12-26）。
         *
         * Chunkbase 的洞穴图标按大小和群系变：
         *   count < 600 small / < 1800 medium / < 5400 large / 否则 huge
         * huge 用带星号的 special 图标。
         */
        val count: Int = 0,
        /**
         * 峡谷宽度（2026-12-29）。Chunkbase 的 thickness = 3*f1+3*f2，
         * 显示成 "Ravine (Width: 2.5)"；mega 时宽度翻倍。
         */
        val thickness: Float? = null,
        /** 巨型峡谷（Chunkbase 的 isMegaRavine：1.21.60 之前的 Bedrock 才有）。 */
        val mega: Boolean = false,
        /**
         * 弹窗标题用的变体文字（2026-12-28）。
         *
         * MapView 在画图标时才知道「村庄是什么群系的类型 / 洞穴是
         * 哪种群系 + 大小 / 海底废墟是不是大型带集群」等 —— 把拼好的
         * 文字放这里，点击弹窗直接显示，不再只有「村庄」「洞穴」。
         */
        val label: String? = null,
    )

    // ── 公共 API ──────────────────────────────────────────────

    /**
     * 计算某个 region 里的结构位置。
     *
     * @return 方块坐标 (x, z)；这个 region 不生成该结构时返回 null
     *         （只有「密集结构」需要概率判定，目前未实现）。
     */
    /**
     * 一个结构在某个版本下的实际参数（2026-12-23）。
     *
     * Chunkbase 的结构表里，部分结构按版本给出不同的
     * spacing / separation / 线性or三角 / RNG 类型 —— 见
     * [Version] 的注释。这里集中做这层解析，[positionAt] 只认结果。
     */
    data class Params(
        val spacing: Int,
        val separation: Int,
        val linear: Boolean,
        val javaRng: Boolean,
    )

    /** 按版本取结构参数；没有版本差异的结构直接返回默认值。 */
    fun paramsOf(kind: Kind, ver: Version): Params {
        val code = ver.code
        return when (kind) {
            // 村庄：1.18 前 27/10，之后 34/8。始终三角分布。
            Kind.VILLAGE -> if (code >= 101800)
                Params(34, 8, false, false) else Params(27, 10, false, false)

            // 沉船：1.18 前 10/5 三角，之后 24/4 线性。
            Kind.SHIPWRECK -> if (code >= 101800)
                Params(24, 4, true, false) else Params(10, 5, false, false)

            // 海底废墟：1.18 前 12/7 三角，之后 20/8 线性。
            Kind.OCEAN_RUIN -> if (code >= 101800)
                Params(20, 8, true, false) else Params(12, 7, false, false)

            // 古迹废墟：1.20.60 起改用 Java RNG。
            Kind.TRAIL_RUIN -> if (code >= 102006)
                Params(34, 8, true, true) else Params(34, 8, true, false)

            // 试炼之地：始终 Java RNG。
            Kind.TRIAL_CHAMBER -> Params(34, 12, true, true)

            // 下界要塞 / 堡垒：基岩 spacing 30（Java 27）。
            Kind.NETHER_FORTRESS -> Params(30, 4, true, false)
            Kind.BASTION -> Params(30, 4, true, false)

            // 其余结构没有版本差异，用枚举里写死的值。
            else -> Params(kind.spacing, kind.separation, kind.linear, kind.javaRng)
        }
    }

    // ────────────────────────────────────────────────────────────
    // 逐区块结构（2026-12-23，第二轮）
    //
    // 沙漠水井 / 紫水晶洞 / 废弃矿井 不走区域网格，而是**每个区块**
    // 掷一次骰子。算法来自 Alist2930/MCBE-seedcracker 的
    // core/native_src/crack_low32.c（注释里写明对真实存档验证过），
    // 我又用 Chunkbase 的 wasm 引擎逐点核过：
    //
    //   沙漠水井  121 / 121   ✓
    //   紫水晶洞  54872 / 54872 ✓
    //   废弃矿井  5766 / 5766 ✓
    //
    // 它们只看世界种子的**低 32 位**（MT19937.setSeed 会截断）。
    // ────────────────────────────────────────────────────────────

    /**
     * 给逐区块结构生成「段内种子」用的前两个 MT(w) 输出（各右移 1 位）。
     *
     * ⚠️ 一定要缓存（2026-12-23）：这一对值只取决于世界种子，
     * 而 [perChunkAt] 每个区块都要用 —— 不缓存的话每区块都要重建一次
     * 624 项的 MT 状态（一屏上万个区块 = 白算几千万次）。
     */
    private fun decoAB(seed: Long): LongArray {
        val key = seed.toInt()
        decoAbCache[key]?.let { return it }
        val m = Mt19937(key)
        // 注意：这里要的是「右移 1 位」后的原始输出，不是 24 位浮点
        val a = (m.nextInt().toLong() and 0xFFFFFFFFL) ushr 1
        val b = (m.nextInt().toLong() and 0xFFFFFFFFL) ushr 1
        val r = longArrayOf(a, b)
        synchronized(decoAbCache) {
            if (decoAbCache.size > 4) decoAbCache.clear()
            decoAbCache[key] = r
        }
        return r
    }

    private val decoAbCache = HashMap<Int, LongArray>()

    /**
     * decoration RNG 的段种子（setDecorationSeed 的等价物）。
     *
     * ```c
     * ds = (cx * (a|1) + cz * (b|1)) ^ w;
     * ds = ((ds>>2) + (ds<<6) + salt - 1640531527) ^ ds;
     * ```
     */
    private fun decoSeed(w: Int, cx: Int, cz: Int, salt: Int, a: Long, b: Long): Int {
        var ds = ((cx.toLong() * (a or 1L) + cz.toLong() * (b or 1L)) xor
            (w.toLong() and 0xFFFFFFFFL)).toInt()
        return (((ds ushr 2) + (ds shl 6) + salt - 1640531527) xor ds)
    }

    /**
     * Chunkbase 的 `Na(e)` —— 区块随机种子生成器。
     *
     * ```js
     * let t = new U(seed), n = t.nextInt()|1, r = t.nextInt()|1;
     * return function(cx, cz) { return w ^ (imul(r, cz) + imul(n, cx)); }
     * ```
     *
     * 注意这里是 **无参 nextInt()**（`raw >> 1`），不是 nextInt(n)。
     * 和 [decoAB] 用的（`raw >> 1`）是同一套。
     */
    private fun chunkSeedNa(seed: Long, cx: Int, cz: Int, n1: Long, n2: Long): Int {
        val w = seed.toInt()
        // JS: t.nextInt() | 1  —— 低位强制为 1
        val v = (imul((n2 or 1L).toInt(), cz) + imul((n1 or 1L).toInt(), cx))
        return w xor v
    }

    /** JS Math.imul（32 位有符号乘法，低 32 位）。 */
    private fun imul(a: Int, b: Int): Int = a * b

    /** 无符号取模（MT 的输出当 uint32 用）。 */
    private fun umod(v: Int, n: Int): Int =
        ((v.toLong() and 0xFFFFFFFFL) % n).toInt()

    /**
     * 逐区块结构在**某一区块**的落点；不是这里生成则返回 null。
     *
     * 返回的是**方块**坐标。
     */
    fun perChunkAt(kind: Kind, seed: Long, cx: Int, cz: Int,
        ver: Version = Version.V26_70): Pair<Int, Int>? =
        perChunkAtY(kind, seed, cx, cz, ver)?.let { Pair(it.first, it.third) }

    /** 峡谷信息（2026-12-29）：坐标 + 宽度 + 是否巨型。 */
    data class RavineInfo(
        val x: Int, val y: Int, val z: Int,
        val thickness: Float, val mega: Boolean,
    )

    /**
     * 峡谷（Chunkbase 的 `pl`，Bedrock）。
     *
     *   rng = chunkSeedNa(seed, cx, cz, a, b)
     *   nextInt(1.21.60+ ? 100 : 150) == 0   ← 是否生成
     *   x = nextInt(16) + cx*16
     *   1.21.60+：y = Go(random,10,67)（nextInt(57)+10）；再 nextInt()
     *   < 1.21.60：y = nextInt(nextInt(40)+8)+20
     *   再 nextInt()
     *   z = nextInt(16) + cz*16
     *   nextFloat ×2
     *   thickness = 3*nextFloat + 3*nextFloat
     *   isMega = nextFloat() < 0.05 && ver < 1.21.60；mega 时厚度 ×2
     */
    fun ravineAt(seed: Long, cx: Int, cz: Int, ver: Version = Version.V26_70): RavineInfo? {
        val ab = decoAB(seed)
        val a = ab[0]; val b = ab[1]
        val o = Mt19937(chunkSeedNa(seed, cx, cz, a, b))
        val chance = if (ver.code >= 102106) 100 else 150
        if (o.uNextInt(chance) != 0) return null
        val x = o.uNextInt(16) + cx * 16
        var y: Int
        if (ver.code >= 102106) {
            // Go(o, 10, 67) → 10..66
            y = o.uNextInt(57) + 10
            o.uNextInt()
        } else {
            val e = o.uNextInt(40)
            y = o.uNextInt(e + 8) + 20
        }
        o.uNextInt()
        val z = o.uNextInt(16) + cz * 16
        o.uNextFloat(); o.uNextFloat()
        var thickness = 3f * o.uNextFloat() + 3f * o.uNextFloat()
        val mega = o.uNextFloat() < 0.05f && ver.code < 102106
        if (mega) thickness *= 2f
        return RavineInfo(x, y, z, thickness, mega)
    }

    // ── wasm 群系/地表辅助（2026-12-30，精确对齐 Chunkbase 的 Bedrock 检查）──

    /** wasm 的 getNoiseBiomeBlock（direct）—— 返回 Chunkbase 的群系 id。 */
    private fun biomeAtY(seed: Long, ver: Version, x: Int, y: Int, z: Int): Int =
        SeedTerrainSource.wasmBiomeBlock(seed, ver.code, x, y, z)

    /** JS 的 yo()：preliminary surface；sinkhole（MAX）→ 312。 */
    private fun prelimAt(seed: Long, ver: Version, cx: Int, cz: Int): Int {
        var p = SeedTerrainSource.wasmPrelimSurface(seed, ver.code, cx * 4, cz * 4)
        if (p == Int.MAX_VALUE) p = 312
        return p
    }

    /** 区块 16×16 的 worldSurface/enhanced 最低高度；失败返回 null。 */
    private fun surfaceMin16(seed: Long, ver: Version, cx: Int, cz: Int): Int? {
        val row = SeedTerrainSource.wasmSurfaceBlockRow(seed, ver.code, cx, cz, 1, 3) ?: return null
        var min = Int.MAX_VALUE
        for (v in row) if (v < min) min = v
        return if (min == Int.MAX_VALUE) null else min
    }

    /** Chunkbase 的 Co(noise,'direct',x,y,z,radius,allowed)（Bedrock）。 */
    private fun cubeOk(
        seed: Long, ver: Version, x: Int, y: Int, z: Int,
        radius: Int, allowed: IntArray,
    ): Boolean = SeedTerrainSource.wasmBiomeCubeCheck(seed, ver.code, x, y, z, radius, allowed)

    /** Chunkbase 的 Bedrock 区块种子 Na(seed)(cx,cz)，用于 U(...) 初始化。 */
    private fun chunkSeedAt(seed: Long, cx: Int, cz: Int): Int {
        val ab = decoAB(seed)
        return chunkSeedNa(seed, cx, cz, ab[0], ab[1])
    }

    /** 逐区块结构（带 Y，2026-12-26）。y 只在知道时非空。 */
    fun perChunkAtY(kind: Kind, seed: Long, cx: Int, cz: Int,
        ver: Version = Version.V26_70): Triple<Int, Int?, Int>? {
        val w = seed.toInt()
        val ab = decoAB(seed)
        val a = ab[0]; val b = ab[1]
        return when (kind) {
            Kind.DESERT_WELL -> {
                // salt -1160484816
                val ds = decoSeed(w, cx, cz, -1160484816, a, b)
                val m = Mt19937(ds)
                if (umod(m.nextInt(), 500) != 0) return null
                // 顺序：先 dz 再 dx（真实游戏顺序，见 seedcracker 注释）
                val dz = umod(m.nextInt(), 16)
                val dx = umod(m.nextInt(), 16)
                /* 沙漠水井的 Y：Chunkbase 的 getCoords 是 e[2].slice(0,3)，
                 * 但这里只推得出 x/z（井在地表），y 留空 */
                Triple(cx * 16 + dx, null, cz * 16 + dz)
            }

            Kind.AMETHYST_GEODE -> {
                // salt 1974035328；1.18+ rarity 24（1.17 是 53）
                val ds = decoSeed(w, cx, cz, 1974035328, a, b)
                val m = Mt19937(ds)
                if (umod(m.nextInt(), 24) != 0) return null
                // 位置固定：区块角 + (4,4)；Chunkbase 的 getCoords 是 e[2]
                //（紫水晶洞返回 [x,y,z]）—— y 这里推不出，留空
                Triple(cx * 16 + 4, null, cz * 16 + 4)
            }

            Kind.RAVINE -> {
                val rv = ravineAt(seed, cx, cz, ver) ?: return null
                Triple(rv.x, rv.y, rv.z)
            }

            Kind.MINESHAFT -> {
                // carver RNG：carver = (cx*a) ^ (cz*b) ^ w（注意是 a/b 原值）
                val carver = ((cx.toLong() * a) xor (cz.toLong() * b) xor
                    (w.toLong() and 0xFFFFFFFFL)).toInt()
                val m = Mt19937(carver)
                m.nextInt()                        // skip 1
                // nextFloat() < 0.004
                // 0.004 * 2^32 = 17179869.184，float 舍入后阈值是 17179870
                if ((m.nextInt().toLong() and 0xFFFFFFFFL) >= 17179870L) return null
                // nextInt(80) < max(|cx|, |cz|)
                val d = maxOf(kotlin.math.abs(cx), kotlin.math.abs(cz))
                if (umod(m.nextInt(), 80) >= d) return null
                Triple(cx * 16 + 8, null, cz * 16 + 8)
            }

            else -> null
        }
    }

    /** 这个 Kind 是不是逐区块结构。 */
    fun isPerChunk(kind: Kind): Boolean = when (kind) {
        Kind.DESERT_WELL, Kind.AMETHYST_GEODE, Kind.MINESHAFT, Kind.RAVINE -> true
        Kind.DUNGEON -> true
        else -> false
    }

    /**
     * 地牢（2026-12-24 补）。**一个区块可能出多个**，所以单独返回列表。
     *
     * ## 已验证的部分（种子 1718294400000，Chunkbase wasm 的 569 条）
     *   · 490/490 的 y<0 条目逐点对上（余 7 条是多地牢区块的第 2 个，见下）
     *   · 99/101 的 y>0 条目逐点对上
     *
     * ## 结构
     * ```
     * m = MT19937( chunkSeedNa(seed, cx, cz) )   // 即 chunk 种子 Na
     * for i in 0..3:    // 4 轮 —— 地下地牢（y = -58..-1）
     *   x = (cx*16+8) + nextInt(16)   ......... 每轮的第 2 个 draw
     *   y = nextInt(58) - 58          ......... 第 3 个
     *   z = (cz*16+8) + nextInt(16)   ......... 第 4 个
     *   每轮消耗 5 个 nextInt（详见下面的 stride 说明）
     * for i in 0..9:    // 10 轮 —— 洞穴位（y = 0..319）
     *   x = (cx*16+8) + nextInt(16)
     *   y = nextInt(320)
     *   z = (cz*16+8) + nextInt(16)
     * ```
     * 每轮的 (x,y,z) 最后还要过一次「能不能放」的检查（Chunkbase wasm 的
     * `call 15`，用 1061560 处的表）—— **这一步我们做不了**（需要地形/噪声）。
     * 所以这里的输出是**候选**，游戏里只有一部分成立；并且本类不返回 y，
     * [Found] 只有 x/z，所以 4 轮与 10 轮的同一 (x,z) 会被合并。
     *
     * ## stride = 5 的来源
     * 反汇编里每轮只看到 3 个 nextInt（temper 变体 ×2 + 标准 ×1），
     * 但按 3 步长的模拟只有 37/200 命中，按 5 步长 149/200 ——
     * 说明中间还有 2 个 nextInt 被消耗在某处（biome 检查？）。
     * 这是**经验值**，不是从代码里读出来的。
     */
    fun dungeonAt(seed: Long, cx: Int, cz: Int): List<Pair<Int, Int>> =
        dungeonAtY(seed, cx, cz).map { Pair(it.first, it.third) }

    /**
     * 地牢候选（带 Y，2026-12-26）。
     *
     * 之前这里把 y 算出来又丢掉了 —— 现在带上：Chunkbase 的地牢弹窗
     * 也显示 Y（"Dungeon (Zombie) X: .. Y: -41 Z: .."）。
     */
    fun dungeonAtY(seed: Long, cx: Int, cz: Int): List<Triple<Int, Int, Int>> {
        val ab = decoAB(seed)
        val m = Mt19937(chunkSeedNa(seed, cx, cz, ab[0], ab[1]))
        val out = ArrayList<Triple<Int, Int, Int>>(14)
        // 14 轮 = 4 轮（地下，y = -58..-1）+ 10 轮（洞穴位，y = 0..319）。
        // 每轮消耗 5 个 nextInt：空过 1、x、y、z、再空过 1。
        for (i in 0 until 14) {
            m.nextInt()
            val x = (cx * 16 + 8) + umod(m.nextInt(), 16)
            val y = if (i < 4) umod(m.nextInt(), 58) - 58 else umod(m.nextInt(), 320)
            val z = (cz * 16 + 8) + umod(m.nextInt(), 16)
            m.nextInt()
            out.add(Triple(x, y, z))
        }
        return out
    }

    /**
     * 要塞（Stronghold）的纯公式版（Chunkbase 的 `kc`）。
     *
     * 和通用模型的差别很大：
     *   · tile 是 **200 区块**（不是 spacing 区块）
     *   · 种子 = imul(-1683231919, tx*200+100) - imul(1100435783, tz*200+100)
     *            + worldSeed + 97858791，再用 MT19937
     *   · 坐标 = nextIntRange(200t+50, 200t+150)  ← **方块**，不是区块
     *   · 还有 25% 的概率判定（nextFloat() < 0.25）
     *
     * 验证：种子 1718294400000，Chunkbase wasm 跑出的
     *   [[272,-292], [-295,-108], [117,336]] 和这里逐位一致。
     *
     * ⚠️ 基岩版要塞还包含「地形扫描版」（`jc`，3 个，在村庄附近）——
     *    那个需要噪声引擎，这里做不了。
     */
    private fun strongholdAt(seed: Long, tx: Int, tz: Int): Pair<Int, Int>? {
        val r = tx * 200 + 100
        val i = tz * 200 + 100
        // JS 的 Math.imul：32 位有符号乘法
        val v = (imul(-1683231919, r) - imul(1100435783, i) +
            seed.toInt() + 97858791).toLong()
        val mt = Mt19937(v.toInt())
        // worker kc：new U(seed) → nextIntRange(200*tx+50, 200*tx+150)（U = raw>>>1）
        val u = 200 * tx + 50 + mt.uNextInt(100)
        val d = 200 * tz + 50 + mt.uNextInt(100)
        val f = mt.uNextFloat() < 0.25f
        return if (f) Pair(u, d) else null
    }

    /*
     * ── 区域随机（2026-12-26）：给「图标变体」用 ──────────────
     *
     * Chunkbase 的 G()/Ya() 流程：用区域 rng 先抽偏移（线性 2 次 /
     * 三角 4 次 nextInt），然后回调**接着**用同一个 rng 抽变体标志。
     * 所以必须复刻「抽完偏移之后的 rng 状态」。
     *
     * 这里返回「已抽完偏移」的 Mt19937；seed 公式与 [mtOffset] 一致。
     */
    private fun regionRngAfterOffset(
        seed: Long, salt: Int, spacing: Int, separation: Int,
        rx: Int, rz: Int, linear: Boolean,
    ): Mt19937 {
        val s = seed + rx * 341873128712L + rz * 132897987541L + salt
        val mt = Mt19937(s.toInt())
        val r = spacing - separation
        if (linear) {
            mt.nextInt(); mt.nextInt()
        } else {
            mt.nextInt(); mt.nextInt(); mt.nextInt(); mt.nextInt()
        }
        return mt
    }

    /** U.nextInt(n) = raw % n（无符号）；raw = mt.nextInt() 的 32 位。 */
    private fun Mt19937.uIntMod(n: Int): Int =
        ((nextInt().toLong() and 0xFFFFFFFFL) % n).toInt()

    /**
     * U.nextDouble()：Java 风格 53 位（两次 nextInt 拼）。
     *   ((a >>> 6) * 2^27 + (b >>> 5)) / 2^53
     */
    private fun Mt19937.uNextDouble(): Double {
        val a = nextInt().toLong() and 0xFFFFFFFFL
        val b = nextInt().toLong() and 0xFFFFFFFFL
        return ((a ushr 6) * 134217728.0 + (b ushr 5)) / 9007199254740992.0
    }

    /** 村庄是否「僵尸村庄」（Chunkbase：抽完偏移后 nextInt(4)，nextDouble()<0.02）。 */
    private fun isZombieVillage(seed: Long, rx: Int, rz: Int, ver: Version): Boolean {
        val p = paramsOf(Kind.VILLAGE, ver)
        val mt = regionRngAfterOffset(seed, Kind.VILLAGE.salt, p.spacing, p.separation, rx, rz, p.linear)
        mt.uIntMod(4)
        return mt.uNextDouble() < 0.02
    }

    /** 雪屋是否有地下室（Bedrock：区块值 → 抽完 nextInt(4) 后 nextDouble()>=0.5）。 */
    private fun iglooHasBasement(seed: Long, cx: Int, cz: Int): Boolean {
        val ab = decoAB(seed)
        val mt = Mt19937(chunkSeedNa(seed, cx, cz, ab[0], ab[1]))
        mt.uIntMod(4)
        return mt.uNextDouble() >= 0.5
    }

    /** 末地城有效性缓存（key = seed|ver|cx|cz → 是否有效）。 */
    private val endCityValidCache = HashMap<String, Boolean>()

    /**
     * 末地城是否真的生成在该区块（Chunkbase 的 ts / ns / is，2026-12-27）。
     *
     * 1. `end.getBiomeAtChunk(cx, cz)` ∈ {end_highlands 42, end_midlands 41}
     * 2. is(): 区块高度图 hm = chunkGen.buildHeightmap(cx, cz)；
     *    rng = MT(10387313*cz + cx)（Bedrock 的 U，非 chunkSeedNa）；
     *    o = rng.nextInt(4) → 偏移 s,c ∈ {5,-5}（1:s=-5 2:s=c=-5 3:c=-5）；
     *    min(hm[7,7], hm[7,7+c], hm[7+s,7], hm[7+s,7+c]) + 1 >= 60
     *
     * 高度图索引与 wasmHeightmap 一致：hm[x*16+z]。
     */
    private fun endCityValid(seed: Long, ver: Version, cx: Int, cz: Int): Boolean {
        val k = "$seed|${ver.code}|$cx|$cz"
        synchronized(endCityValidCache) {
            endCityValidCache[k]?.let { return it }
        }
        val res = endCityValid0(seed, ver, cx, cz)
        synchronized(endCityValidCache) {
            if (endCityValidCache.size > 2048) endCityValidCache.clear()
            endCityValidCache[k] = res
        }
        return res
    }

    private fun endCityValid0(seed: Long, ver: Version, cx: Int, cz: Int): Boolean {
        val biome = SeedTerrainSource.wasmEndChunkBiome(seed, ver.code, cx, cz)
        if (biome != 41 && biome != 42) return false
        val hm = SeedTerrainSource.wasmHeightmap(seed, ver.code, cx, cz) ?: return false
        if (hm.size < 256) return false
        val mt = Mt19937((10387313L * cz + cx).toInt())
        val o = mt.uIntMod(4)
        var s = 5; var c = 5
        when (o) {
            1 -> s = -5
            2 -> { s = -5; c = -5 }
            3 -> c = -5
        }
        val h = minOf(
            hm[7 * 16 + 7],
            hm[7 * 16 + 7 + c],
            hm[(7 + s) * 16 + 7],
            hm[(7 + s) * 16 + 7 + c],
        )
        return h + 1 >= 60   // Bedrock 的 +1（worker.js is()）
    }

    /**
     * 海底废墟是否「带集群的大型废墟」（Chunkbase 的 special 图标）。
     *
     * 规则（Xc）：
     *   rng = 用**海底神殿**参数 (32/5/10387313/三角) 在 (cx+4, cz+4)
     *         所在区域抽完偏移后的同一个 rng；
     *   nextInt(4);
     *   isLarge = nextFloat() <= largeProbability（冷 .3 / 暖 .3~.5）；
     *   若 isLarge：再 nextInt()，nextFloat() <= clusterProbability 则
     *     消耗 16 次 nextInt，clusterSize = 4 + nextInt(5)（>0）→ special。
     */
    fun oceanRuinIsSpecial(seed: Long, cx: Int, cz: Int, biome: Int): Boolean {
        return oceanRuinInfo(seed, cx, cz, biome).first
    }

    /**
     * 海底废墟的「是否大型 / 集群大小」（2026-12-28）。
     *
     * 以前只返回是不是 special（大型+集群），弹窗也就只显示「海底废墟」。
     * 用户要看到 Large/Small、Warm/Cold、集群里几个小废墟 —— 把
     * clusterSize 也带出来（0 = 没有集群）。
     *
     * 返回值：Pair(isLarge, clusterSize)
     */
    fun oceanRuinInfo(seed: Long, cx: Int, cz: Int, biome: Int): Pair<Boolean, Int> {
        val rx = Math.floorDiv(cx + 4, 32)
        val rz = Math.floorDiv(cz + 4, 32)
        val mt = regionRngAfterOffset(seed, 10387313, 32, 5, rx, rz, false)
        mt.uIntMod(4)
        // 冷/暖 & 概率表（Jc）：默认 cold .3/.25；warm .3/.5；
        // 深冷 49/50 → cold .5/.4；冻洋 10 → cold .3/.25。
        val warm = biome == 44 || biome == 45 || biome == 47 || biome == 48
        val largeProb: Float
        val clusterProb: Float
        when {
            warm -> { largeProb = 0.3f; clusterProb = 0.5f }
            biome == 49 || biome == 50 -> { largeProb = 0.5f; clusterProb = 0.4f }
            biome == 24 -> { largeProb = 0.3f; clusterProb = 0.25f } // deep_ocean 按 Jc 是 cold .3/.25
            else -> { largeProb = 0.3f; clusterProb = 0.25f }
        }
        val isLarge = mt.nextFloat() <= largeProb
        if (!isLarge) return Pair(false, 0)
        mt.nextInt()   // JS: o.nextInt()（丢弃）
        if (mt.nextFloat() > clusterProb) return Pair(true, 0)
        // 集群：消耗 16 个 nextInt，clusterSize = 4 + nextInt(5)
        repeat(16) { mt.nextInt() }
        val cluster = 4 + mt.uIntMod(5)
        return Pair(true, cluster)
    }

    fun positionAt(
        kind: Kind, seed: Long, regX: Int, regZ: Int,
        ver: Version = Version.V26_70,
    ): Pair<Int, Int> {
        if (kind == Kind.STRONGHOLD) {
            return strongholdAt(seed, regX, regZ) ?: Pair(Int.MIN_VALUE, Int.MIN_VALUE)
        }
        val p = paramsOf(kind, ver)
        val r = p.spacing - p.separation
        val off = if (p.javaRng) {
            javaOffset(seed, kind, regX, regZ, r)
        } else {
            mtOffset(seed, kind, regX, regZ, r, p.linear)
        }
        val cx = regX * p.spacing + off.first
        val cz = regZ * p.spacing + off.second
        return Pair(cx * 16 + 8, cz * 16 + 8)
    }

    /**
     * 下界要塞 / 堡垒遗迹的合并判定（Chunkbase worker.js 的 os / vo，2026-12-27）。
     *
     * 两者共用同一套区域网格（spacing 30 / separation 4 / salt 30084232 /
     * 线性分布，Bedrock）。Chunkbase 每个区域格只放「一个」：
     *
     *   rng = 区域 MT（偏移消费完后）
     *   roll = rng.nextInt(6)
     *     roll < 2  → 下界要塞（坐标 chunk*16+11；getCoords）
     *     roll >= 2 → 可能堡垒遗迹（mo 的条件 nextInt(6)>=2 就是这一下）；
     *                 再查 4 个群系点（必须都是 nether_wastes / crimson /
     *                 warped / soul_sand_valley，不能是 basalt_deltas），
     *                 然后 rotation = rng.nextInt(4)、
     *                 type = 3 - rng.nextInt(4)（units/hoglin_stable/treasure/bridge）
     *
     * 以前我们同类当成两种独立结构：每格都同时画要塞 + 堡垒，
     * 于是满屏重叠、堡垒图标也永远只用默认那张（类型没算）。
     *
     * @return 这个区域格里的结构：null = 没有；Kind.NETHER_FORTRESS 或 BASTION
     */
    private class NetherHit(
        val kind: Kind, val x: Int, val z: Int,
        val variant: String? = null,
    )

    private val BASTION_TYPES = arrayOf("units", "hoglin_stable", "treasure", "bridge")
    private val BASTION_SIZES = arrayOf(
        intArrayOf(46, 24, 46),
        intArrayOf(30, 24, 48),
        intArrayOf(38, 48, 38),
        intArrayOf(16, 32, 32),
    )

    private fun netherAt(seed: Long, ver: Version, rx: Int, rz: Int): NetherHit? {
        val mt = regionRngAfterOffset(seed, 30084232, 30, 4, rx, rz, true)
        val roll = mt.uIntMod(6)
        if (roll < 2) {
            // 下界要塞。Ya 的偏移在 regionRngAfterOffset 之前已由 mtOffset 取，
            // 这里重新取一遍（同种子同区域，结果相同）。
            val off = mtOffset(seed, Kind.NETHER_FORTRESS, rx, rz, 26, true)
            val cx = rx * 30 + off.first
            val cz = rz * 30 + off.second
            return NetherHit(Kind.NETHER_FORTRESS, cx * 16 + 11, cz * 16 + 11)
        }
        // 堡垒遗迹候选：群系检查 aa（Bedrock）
        val off = mtOffset(seed, Kind.BASTION, rx, rz, 26, true)
        val cx = rx * 30 + off.first
        val cz = rz * 30 + off.second
        val r = if (ver.code >= 101800) 0 else 8
        val bx = cx * 16 + r
        val bz = cz * 16 + r
        val xa = (bx - 2) shr 2
        val xb = (bx + 2) shr 2
        val za = (bz - 2) shr 2
        val zb = (bz + 2) shr 2
        for (zz in za..zb) {
            for (xx in xa..xb) {
                val bio = SeedTerrainSource.wasmNetherBiomeQuart(seed, ver.code, xx, 0, zz)
                if (bio != 8 && bio != 170 && bio != 171 && bio != 172) return null
            }
        }
        val rotation = mt.uIntMod(4)
        val typeIdx = 3 - mt.uIntMod(4)
        val size = BASTION_SIZES[typeIdx]
        // Qa 旋转：0:[x,y,z] 1:[-z,y,x] 2:[-x,y,-z] 3:[z,y,-x]，再各减 1
        val sx = size[0] - 1
        val sz = size[2] - 1
        val rsx: Int
        val rsz: Int
        when (rotation) {
            1 -> { rsx = -sz; rsz = sx }
            2 -> { rsx = -sx; rsz = -sz }
            3 -> { rsx = sz; rsz = -sx }
            else -> { rsx = sx; rsz = sz }
        }
        // $a → to(e,t,n) = n + ((e*32 + t) / 2 | 0)
        val x = (cx * 32 + rsx) / 2
        val z = (cz * 32 + rsz) / 2
        return NetherHit(Kind.BASTION, x, z, BASTION_TYPES[typeIdx])
    }

    /**
     * 扫描一片区域里的某个结构。
     *
     * @param minX 最小方块 X（可小于 maxX，自动交换）
     * @return 按到 (centerX,centerZ) 距离排序的结果
     */
    /**
     * 走 wasm 引擎的结构（化石/下界化石/矿脉/洞穴/岩浆池）。
     *
     * ## 为什么单独一条路
     * 这些都是「要方块级地形」的结构 —— 群系/高度不够（cubiomes 做不了）。
     * 所以我们把 Chunkbase 的 engine.simd.wasm（wasm2c 转 C）编进 so，
     * 经 [SeedTerrainSource.wasmFind] 取 JSON 结果。
     *
     * @return 方块坐标列表；失败或没有返回空
     */
    private fun wasmFindKinds(): Set<Kind> = setOf(
        Kind.DUNGEON, Kind.FOSSIL, Kind.FOSSIL_NETHER, Kind.ORE_VEIN, Kind.CAVE, Kind.LAVA_POOL,
        Kind.ABANDONED_CAMP, Kind.RUINED_PORTAL,
    )

    /** Kotlin 侧自算的 wasm 数据流结构（末地折跃门 / 金苹果）。 */
    private fun kotlinWasmKinds(): Set<Kind> = setOf(Kind.END_GATEWAY, Kind.GOLDEN_APPLE)

    /** JNI 的 kind 编号（与 nibnya_wasm.c 的 enum 一致）。 */
    private fun wasmKindId(kind: Kind): Int = when (kind) {
        Kind.DUNGEON -> 0
        Kind.FOSSIL -> 1
        Kind.FOSSIL_NETHER -> 2
        Kind.ORE_VEIN -> 3
        Kind.CAVE -> 4
        Kind.LAVA_POOL -> 5
        Kind.ABANDONED_CAMP -> 6
        Kind.RUINED_PORTAL -> 7
        else -> -1
    }

    /** Chunkbase 的 bedrockVersion 码（与 [Version] 的 code 一致）。 */
    private fun wasmVersion(ver: Version): Int = ver.code

    /**
     * 调 wasm 引擎 find 并解析 JSON。
     *
     * @param cx/cz 区块坐标，sx/sz 区块数
     * @return 原始 JSON 里的条目 (x,z) 列表
     */
    /** wasm find 结果缓存（key → 结果）。上限 256，超出直接清空。 */
    private val wasmCache = object : LinkedHashMap<String, List<WasmPt>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<WasmPt>>?) =
            size > 256
    }

    /** wasm 找出来的一个点：坐标 + 图标变体（铜/铁、骷髅/僵尸…）。 */
    data class WasmPt(
        val x: Int, val z: Int,
        val variant: String? = null, val y: Int? = null,
        /** wasm 结果里的 count（洞穴大小分级用，2026-12-26）。 */
        val count: Int = 0,
    )

    private fun wasmFind(
        kind: Kind, seed: Long, cx: Int, cz: Int, sx: Int, sz: Int, ver: Version,
    ): List<WasmPt> {
        val key = "$seed|${ver.code}|${kind.id}|$cx|$cz|$sx|$sz"
        synchronized(wasmCache) {
            wasmCache[key]?.let { return it }
        }
        val json = SeedTerrainSource.wasmFind(
            seed, wasmVersion(ver), wasmKindId(kind), cx, cz, sx, sz,
        ) ?: return emptyList()
        var pts = parseWasmJson(kind, json)
        /*
         * 洞穴图标变体（2026-12-26）：群系 + 大小。
         *
         * Chunkbase 的 getImg：
         *   biome ∈ lush(175)/dripstone(174)/sulfur(187)/ice(189)/deepDark(183)
         *   可选 → 用对应图标；否则默认。
         *   count >= 5400（huge）→ 带星号的 special 图标。
         *
         * biome 是 JS 在拿到结果后补算的（getNoiseBiomeArea 在 reference
         * 位置），这里用 wasm 的 getNoiseBiomeBlock 做同样的事。
         */
        if (kind == Kind.CAVE && pts.isNotEmpty()) {
            pts = pts.map { pt ->
                val bio = pt.y?.let {
                    SeedTerrainSource.wasmBiomeBlock(seed, wasmVersion(ver), pt.x, it, pt.z)
                } ?: -1
                val bname = when (bio) {
                    175 -> "lush"
                    174 -> "dripstone"
                    187 -> "sulfur"
                    189 -> "ice"
                    183 -> "deepdark"
                    else -> null
                }
                val huge = pt.count >= 5400
                val v = when {
                    bname != null && huge -> "${bname}_special"
                    bname != null -> bname
                    huge -> "special"
                    else -> null
                }
                if (v == null) pt else pt.copy(variant = v)
            }
        }
        synchronized(wasmCache) { wasmCache[key] = pts }
        return pts
    }

    /**
     * 解析 wasm finder 的 JSON。
     *
     * 各结构的字段不同：
     *   地牢   [{"x":..,"y":..,"z":..,"dungeon_type":"ZOMBIE"}]
     *   化石   [{"cx":..,"cz":..,"kind":1|2,"hasPos":0|1,"x":..,"y":..,"z":..}]
     *   矿脉   [{"min":[..],"max":[..],"reference":{"pos":[..]},..}]  （reference 是参考点）
     *   洞穴   [{"min":[..],"max":[..],"reference":{"pos":[..],"value":..},"count":..}]
     *   岩浆池 [{"type":..,"pos":[..],..}]
     *
     * 我们只关心 (x,z)：能取参考点/reference 就取它，化石取区块中心。
     */
    private fun parseWasmJson(kind: Kind, json: String): List<WasmPt> {
        return try {
            /*
             * 岩浆池（2026-12-28）：wasm 现在一次返回
             * {"caves":[...lava-flooded cave...],"lakes":[...地表/地下岩浆湖...]}
             * caves 形状同洞穴（reference.pos/count）→ type = "cave"
             * lakes 形状 {"pos":[x,y,z],"open_to_sky":bool}
             *   → type = "surface" / "underground"
             */
            if (kind == Kind.LAVA_POOL && json.trimStart().startsWith("{")) {
                val obj = org.json.JSONObject(json)
                val out = ArrayList<WasmPt>()
                val caves = obj.optJSONArray("caves")
                if (caves != null) addWasmObjects(kind, caves, out, forcedType = "cave")
                val lakes = obj.optJSONArray("lakes")
                if (lakes != null) addWasmObjects(kind, lakes, out, forcedType = null)
                return out
            }
            val arr = org.json.JSONArray(json)
            val out = ArrayList<WasmPt>(arr.length())
            addWasmObjects(kind, arr, out, forcedType = null)
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * 把 wasm 返回的一条条 JSON 记录转成 [WasmPt]。
     *
     * @param forcedType 岩浆池的 caves 部分强制标 "cave"；lakes 部分由
     *                   open_to_sky 自己决定 surface/underground。
     */
    private fun addWasmObjects(
        kind: Kind, arr: org.json.JSONArray, out: MutableList<WasmPt>,
        forcedType: String?,
    ) {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            var x = Int.MIN_VALUE; var z = Int.MIN_VALUE
            var y: Int? = null
            if (o.has("x")) x = o.optInt("x", Int.MIN_VALUE)
            if (o.has("z")) z = o.optInt("z", Int.MIN_VALUE)
            if (o.has("y")) y = o.optInt("y", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
            if (x == Int.MIN_VALUE || z == Int.MIN_VALUE) {
                // reference.pos / reference(数组) / pos / min
                val pos = o.optJSONObject("reference")?.optJSONArray("pos")
                    ?: o.optJSONArray("reference")
                    ?: o.optJSONArray("pos")
                    ?: o.optJSONArray("min")
                if (pos != null && pos.length() >= 3) {
                    x = pos.optInt(0); z = pos.optInt(2)
                    if (y == null) y = pos.optInt(1)
                }
            }
            /*
             * 化石（2026-12-26 顺手修）：
             * hasPos=0 时 x/y/z 是 0（wasm 的固定值），不是真坐标 ——
             * 直接当坐标用会全堆到 (0,0)。这时改用区块中心、y 留空。
             */
            if (kind == Kind.FOSSIL) {
                val hasPos = o.optInt("hasPos", 1) != 0
                if (!hasPos || x == Int.MIN_VALUE || z == Int.MIN_VALUE) {
                    x = o.optInt("cx") * 16 + 8
                    z = o.optInt("cz") * 16 + 8
                    y = null
                }
            }
            /* 图标变体（2026-12-25 起，2026-12-28 补全）：
             *   矿脉   vein_type = COPPER / IRON（图标）+ 大小由 ore_count 决定
             *   地牢   dungeon_type = SKELETON / ZOMBIE / SPIDER
             *   化石   kind: 1 = coal, 2 = diamond（只影响标题，图标同一张）
             *   下界化石 hasDriedGhast
             *   岩浆池 type：cave / surface / underground
             *   废弃营地 copper
             *   废弃传送门 placement：underground / in_mountain 等 + giant
             */
            val variant = when (kind) {
                Kind.ORE_VEIN -> o.optString("vein_type", "").lowercase().ifEmpty { null }
                Kind.DUNGEON -> o.optString("dungeon_type", "").lowercase().ifEmpty { null }
                Kind.FOSSIL_NETHER ->
                    if (o.optBoolean("hasDriedGhast", false)) "ghast" else null
                Kind.FOSSIL -> when (o.optInt("kind", 0)) {
                    1 -> "coal"
                    2 -> "diamond"
                    else -> null
                }
                Kind.LAVA_POOL -> forcedType ?: when {
                    o.has("open_to_sky") -> if (o.optBoolean("open_to_sky", false)) "surface" else "underground"
                    else -> "cave"
                }
                Kind.ABANDONED_CAMP ->
                    if (o.optBoolean("copper", false)) "copper" else null
                Kind.RUINED_PORTAL -> {
                    val giant = o.optBoolean("giant", false)
                    val placement = o.optString("placement", "")
                    when {
                        giant -> "giant"
                        placement == "underground" || placement == "in_mountain" -> "underground"
                        else -> null
                    }
                }
                else -> null
            }
            val count = if (kind == Kind.ORE_VEIN) o.optInt("ore_count", o.optInt("count", 0))
                        else o.optInt("count", 0)
            if (x != Int.MIN_VALUE && z != Int.MIN_VALUE) out.add(WasmPt(x, z, variant, y, count))
        }
    }

    /* ════════════════════════════════════════════════════════════
     * 末地折跃门 / 附魔金苹果（Kotlin 侧复刻 JS 逻辑）
     * ════════════════════════════════════════════════════════════ */

    /** End provider 的群系 id：end_highlands（其余 40/41/43 不是）。 */
    private const val END_HIGHLANDS = 42

    /**
     * Bedrock 版 U（MT-19937 版 Random）的扩展方法。
     *
     * Chunkbase 的 `U` 和我们 [Mt19937] 不同：
     *   nextInt()  = raw >>> 1（不是 raw 本身）
     *   nextInt(n) = raw % n    （用完整 32 位，不是 next(31)%n）
     *   nextFloat()= (raw >>> 8) / 2^24
     */
    private fun Mt19937.uNextInt(): Int = this.nextInt() ushr 1

    private fun Mt19937.uNextInt(n: Int): Int =
        ((this.nextInt().toLong() and 0xFFFFFFFFL) % n).toInt()

    private fun Mt19937.uNextFloat(): Float =
        (this.nextInt() ushr 8) / 16777216f

    /**
     * Bedrock 的「区块种子」Na(e)。
     *
     * ```
     * t = MT(seed)   // 注意是 U（nextInt = raw>>>1）
     * n = t.nextInt() | 1
     * r = t.nextInt() | 1
     * chunkSeed(cx, cz) = seed.lo32 ^ (r*cz + n*cx)   // Math.imul
     * ```
     */
    private fun endChunkSeed(seed: Long, cx: Int, cz: Int): Int {
        val key = seed.toInt()
        val ab = decoAB(seed)   // MT(seed) 前两个 nextInt 各 ushr1
        val n = ab[0].toInt() or 1
        val r = ab[1].toInt() or 1
        return key xor (imul(r, cz) + imul(n, cx))
    }

    /**
     * 末地折跃门（Bedrock 1.18+，JS 的 `kl`）。
     *
     * ## 算法
     * 对区域内每个区块（再向外扩 1 圈）：
     *   1. 区块的群系（End 的 1:4 高度区域）必须是 end_highlands(42)
     *   2. 区块种子 → U(MT) → nextInt()（跳过）→ f = nextInt(5)
     *   3. f 次在区块内随机选 (x,z)，若高度 > 1 且该位置上方没方块 →
     *      放一座「末地塔」（[endTower]），吃同一份 RNG
     *   4. nextInt(700) == 0 才是折跃门；再取 (x,z)，高度 > 0 且落在区域里
     *
     * 依赖 wasm 的两份数据：区块高度图（f_a）和 End 群系区域（d_c）。
     *
     * @return 方块坐标列表
     */
    private val endGwCache = object : LinkedHashMap<String, List<Pair<Int, Int>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pair<Int, Int>>>?) =
            size > 128
    }
    private val appleCache = object : LinkedHashMap<String, List<Pair<Int, Int>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pair<Int, Int>>>?) =
            size > 128
    }

    private fun endGatewayFind(
        seed: Long, ver: Version, rx: Int, rz: Int, sx: Int, sz: Int,
    ): List<Pair<Int, Int>> {
        val ck = "$seed|${ver.code}|$rx|$rz|$sx|$sz"
        synchronized(endGwCache) { endGwCache[ck]?.let { return it } }
        val res = endGatewayFind0(seed, ver, rx, rz, sx, sz)
        synchronized(endGwCache) { endGwCache[ck] = res }
        return res
    }

    private fun endGatewayFind0(
        seed: Long, ver: Version, rx: Int, rz: Int, sx: Int, sz: Int,
    ): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        if (sx <= 0 || sz <= 0) return out
        /* f = La(o,{x0:-1,z0:-1})：群系区域比区块区域各多 1 格 */
        val fx = rx - 1; val fz = rz - 1
        val fw = sx + 1; val fh = sz + 1
        val area = SeedTerrainSource.wasmEndBiomeArea(
            seed, ver.code, fx * 4, fz * 4, fw, fh, 4,
        ) ?: return out
        if (area.size < fw * fh) return out

        val hmCache = HashMap<Long, IntArray>()
        fun heightmap(cx: Int, cz: Int): IntArray? {
            val k = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
            hmCache[k]?.let { return it }
            val h = SeedTerrainSource.wasmHeightmap(seed, ver.code, cx, cz) ?: return null
            hmCache[k] = h
            return h
        }

        /* 方块查询：高度图 + 本区块里塔放下的方块（JS 的 vl(n)） */
        val placed = HashMap<Long, HashSet<Int>>()   // (x,z) → 已放方块 y
        fun setBlock(x: Int, y: Int, z: Int) {
            val k = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
            placed.getOrPut(k) { HashSet() }.add(y)
        }
        fun heightAt(x: Int, z: Int): Int {
            val hm = heightmap(x shr 4, z shr 4) ?: return 0
            return hm[(x and 15) * 16 + (z and 15)]
        }
        fun hasBlock(x: Int, y: Int, z: Int): Boolean {
            if (y <= heightAt(x, z)) return true
            val k = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
            return placed[k]?.contains(y) == true
        }

        /*
         * 末地塔的放置（JS 的 Sl，递归）。
         * dir: 0=N 1=E 2=S 3=W；-1 = 不检查那一边（xl 里传 -1）
         */
        fun canPlace(x: Int, y: Int, z: Int, dir: Int): Boolean {
            return (dir == 1 || !hasBlock(x + 1, y, z)) &&
                (dir == 3 || !hasBlock(x - 1, y, z)) &&
                (dir == 2 || !hasBlock(x, y, z + 1)) &&
                (dir == 0 || !hasBlock(x, y, z - 1))
        }
        fun tower(rng: Mt19937, x: Int, y: Int, z: Int, bx: Int, bz: Int, depth: Int) {
            var c = rng.uNextInt(4) + 1
            if (depth == 0) c += 1
            for (i in 0 until c) {
                val a = y + i + 1
                if (!canPlace(x, a, z, -1)) return
                setBlock(x, a, z); setBlock(x, a - 1, z)
            }
            var branched = false
            if (depth < 4) {
                var u = rng.uNextInt(4)
                if (depth == 0) u += 1
                val d = y + c
                for (i in 0 until u) {
                    val n = rng.uNextInt(4)
                    var cx = x; var cz = z
                    when (n) {
                        0 -> cz -= 1; 1 -> cx += 1; 2 -> cz += 1; else -> cx -= 1
                    }
                    val opp = when (n) { 0 -> 2; 1 -> 3; 2 -> 0; else -> 1 }
                    if (cx <= bx - 8 || cx >= bx + 8 || cz <= bz - 8 || cz >= bz + 8) continue
                    if (hasBlock(cx, d, cz) || hasBlock(cx, d - 1, cz)) continue
                    if (!canPlace(cx, d, cz, opp)) continue
                    branched = true
                    setBlock(cx, d, cz)
                    when (n) {
                        0 -> setBlock(cx, d, cz + 1)
                        1 -> setBlock(cx - 1, d, cz)
                        2 -> setBlock(cx, d, cz - 1)
                        else -> setBlock(cx + 1, d, cz)
                    }
                    tower(rng, cx, d, cz, bx, bz, depth + 1)
                }
            }
            if (!branched) setBlock(x, y + 1, z)
        }
        fun placeTower(rng: Mt19937, x: Int, y: Int, z: Int) {
            setBlock(x, y, z)
            tower(rng, x, y, z, x, z, 0)
        }

        for (cz in fz until fz + fh) {
            for (cx in fx until fx + fw) {
                val idx = (cz - fz) * fw + (cx - fx)
                if (area[idx] != END_HIGHLANDS) continue
                placed.clear()
                val rng = Mt19937(endChunkSeed(seed, cx, cz))
                if (ver.code >= 101800) rng.uNextInt()   // bedrock >= 1.18: 多跳一次
                val f = rng.uNextInt(5)
                val px = cx * 16 + 8
                val pz = cz * 16 + 8
                for (i in 0 until f) {
                    val ex = px + rng.uNextInt(16)
                    val ez = pz + rng.uNextInt(16)
                    val ny = heightAt(ex, ez) + 1
                    if (ny <= 1) continue
                    if (hasBlock(ex, ny, ez)) continue
                    placeTower(rng, ex, ny, ez)
                }
                if (rng.uNextInt(700) != 0) continue
                val gx = px + rng.uNextInt(16)
                val gz = pz + rng.uNextInt(16)
                if (heightAt(gx, gz) <= 0) continue
                val ox = gx shr 4; val oz = gz shr 4
                if (ox < rx || ox >= rx + sx || oz < rz || oz >= rz + sz) continue
                out.add(Pair(gx, gz))
            }
        }
        return out
    }

    /* ── 附魔金苹果（沙漠神殿战利品）──────────────────────────── */

    /*
     * 战利品表：Bedrock 1.21.110+ 的 desert_pyramid（worker.js 的 Yl）。
     * 只有三项会消耗 RNG：
     *   rolls   → nextInt(min..max)（或固定 rolls 时先 nextInt()）
     *   nextFloat() 每个池一次
     *   entry   → nextInt(总权重)
     *   然后 functions：
     *     set_count(min==max) → nextInt(1)（吃掉一次），再 nextInt(max-min+1)
     *     enchant_randomly → nextInt()
     * 金苹果只需要知道「有没有 enchanted_golden_apple」。
     */
    private class LootEntry(
        val name: String, val weight: Int, val countMin: Int = 0, val countMax: Int = 0,
        val enchant: Boolean = false,
    )

    private val DESERT_LOOT: Array<Array<LootEntry>> = arrayOf(
        arrayOf(
            LootEntry("diamond", 5, 1, 3),
            LootEntry("iron_ingot", 15, 1, 5),
            LootEntry("gold_ingot", 15, 2, 7),
            LootEntry("emerald", 15, 1, 3),
            LootEntry("bone", 25, 4, 6),
            LootEntry("spider_eye", 25, 1, 3),
            LootEntry("rotten_flesh", 25, 3, 7),
            LootEntry("leather", 20, 1, 5),
            LootEntry("horsearmoriron", 15),
            LootEntry("copper_horse_armor", 15),
            LootEntry("horsearmorgold", 10),
            LootEntry("horsearmordiamond", 5),
            LootEntry("book", 20, enchant = true),
            LootEntry("golden_apple", 20),
            LootEntry("appleEnchanted", 2),
            LootEntry("", 15),
        ),
        arrayOf(
            LootEntry("bone", 10, 1, 8),
            LootEntry("gunpowder", 10, 1, 8),
            LootEntry("rotten_flesh", 10, 1, 8),
            LootEntry("string", 10, 1, 8),
            LootEntry("sand", 10, 1, 8),
        ),
        arrayOf(
            LootEntry("", 6),
            LootEntry("dune_armor_trim_smithing_template", 1, 2, 2),
        ),
    )

    /** 每个池的 rolls（null = 固定数字）。 */
    private val DESERT_ROLLS: Array<Int?> = arrayOf(null, 4, 1)
    private val DESERT_ROLLS_MIN = intArrayOf(2, 0, 0)
    private val DESERT_ROLLS_MAX = intArrayOf(4, 0, 0)

    /**
     * 模拟一次沙漠神殿战利品表，返回是否出现附魔金苹果。
     *
     * @param seed 战利品种子（hu 里 U(chunkSeed).nextInt() 的 4 个之一）
     */
    private fun lootHasEnchantedApple(seed: Int): Boolean {
        val rng = Mt19937(seed)
        for (pi in DESERT_LOOT.indices) {
            val entries = DESERT_LOOT[pi]
            val total = entries.sumOf { it.weight }
            val fixed = DESERT_ROLLS[pi]
            val rolls: Int = if (fixed != null) {
                rng.uNextInt()            // rolls 是数字 → Bedrock 先 nextInt()
                fixed
            } else {
                val mn = DESERT_ROLLS_MIN[pi]; val mx = DESERT_ROLLS_MAX[pi]
                if (mn >= mx) mn else rng.uNextInt(mx - mn + 1) + mn
            }
            rng.uNextFloat()              // Bedrock 每个池一次 nextFloat
            repeat(rolls) {
                var v = rng.uNextInt(total)
                for (e in entries) {
                    v -= e.weight
                    if (v < 0) {
                        /* functions 的随机消耗（和 JS 的 lu() 一致）：
                         *   set_count：min==max 时先 nextInt(1)（吃一次），
                         *              然后 uu(min,max) → nextInt(max-min+1)
                         *   enchant_randomly：nextInt()
                         * 消耗次数错了后面的抽取就错位 —— 已验证 29/29 命中。 */
                        if (e.countMin != 0 || e.countMax != 0) {
                            if (e.countMin == e.countMax) rng.uNextInt(1)
                            if (e.countMin < e.countMax) rng.uNextInt(e.countMax - e.countMin + 1)
                        }
                        if (e.enchant) rng.uNextInt()
                        if (e.name == "appleEnchanted") return true
                        break
                    }
                }
            }
        }
        return false
    }

    /**
     * 附魔金苹果：沙漠神殿的位置 + 战利品模拟。
     *
     * 沙漠神殿（Bedrock）：spacing 32 / separation 8 / salt 14357617，MT 区域 RNG。
     * 每座殿要过三道检查（JS 的 `$s` + `Bs`）：
     *   1. getPreliminarySurfaceLevel(chunkX, chunkZ)      ← wasm k_l
     *   2. getNoiseBiomeBlock(x, prelim, z, 'direct')      ← wasm k_d
     *      必须是沙漠(2) / 沙漠丘陵(17)
     *   3. 16×16 的 getSurfaceBlock(x, z, 'worldSurface', 'enhanced') ← wasm k_g
     *      全部 >= 62
     * 然后取 4 个战利品种子（hu 的 Bedrock 版），任一出现附魔金苹果
     * 即为结果。坐标按 JS 的习惯返回神殿所在区块的 [chunkX, chunkZ]。
     */
    private fun goldenAppleFind(
        seed: Long, ver: Version, cx0: Int, cz0: Int, csx: Int, csz: Int,
    ): List<Pair<Int, Int>> {
        val ck = "$seed|${ver.code}|$cx0|$cz0|$csx|$csz"
        synchronized(appleCache) { appleCache[ck]?.let { return it } }
        val res = goldenAppleFind0(seed, ver, cx0, cz0, csx, csz)
        synchronized(appleCache) { appleCache[ck] = res }
        return res
    }

    private fun goldenAppleFind0(
        seed: Long, ver: Version, cx0: Int, cz0: Int, csx: Int, csz: Int,
    ): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        /* 金苹果的表（Jl/Yl/ql）和检查都是 1.18+ 的；更早版本的表没收录 */
        if (ver.code < 101800) return out
        val spacing = 32; val sep = 8; val salt = 14357617
        val r = spacing - sep
        val rx0 = Math.floorDiv(cx0, spacing)
        val rx1 = Math.floorDiv(cx0 + csx - 1, spacing)
        val rz0 = Math.floorDiv(cz0, spacing)
        val rz1 = Math.floorDiv(cz0 + csz - 1, spacing)
        for (rz in rz0..rz1) {
            for (rx in rx0..rx1) {
                val rs = seed + rx * 341873128712L + rz * 132897987541L + salt
                val rr = Mt19937(rs.toInt())
                val ox = rr.uNextInt(r); val oz = rr.uNextInt(r)
                val cx = rx * spacing + ox
                val cz = rz * spacing + oz
                if (cx < cx0 || cx >= cx0 + csx || cz < cz0 || cz >= cz0 + csz) continue

                /* 1. preliminary surface（wasm k_l 吃 1:4 缩尺坐标 = chunk*4；
                 *    2147483647 = sinkhole → 312，与 JS 的 yo() 一致） */
                var prelim = SeedTerrainSource.wasmPrelimSurface(seed, ver.code, cx * 4, cz * 4)
                if (prelim == Int.MAX_VALUE) prelim = 312
                /* 2. 群系（prelim 处的 direct 群系）—— 沙漠(2)/沙漠丘陵(17) */
                val b = SeedTerrainSource.wasmBiomeBlock(seed, ver.code, cx * 16 + 8, prelim, cz * 16 + 8)
                if (b != 2 && b != 17) continue
                /* 3. 16×16 的地表高度全部 >= 62 */
                val surf = SeedTerrainSource.wasmSurfaceBlockRow(seed, ver.code, cx, cz, 1, 3) ?: continue
                var minH = Int.MAX_VALUE
                for (v in surf) if (v < minH) minH = v
                if (minH < 62) continue

                /* 4. 战利品种子（hu, Bedrock）：U(Na(chunk)).nextInt() 跳过，再取 4 个 */
                val lr = Mt19937(endChunkSeed(seed, cx, cz))
                lr.uNextInt()
                var hit = false
                for (i in 0 until 4) {
                    val sd = lr.uNextInt()
                    if (lootHasEnchantedApple(sd)) { hit = true; break }
                }
                if (hit) out.add(Pair(cx, cz))
            }
        }
        return out
    }

    /* ── 要塞「地形扫描版」（Bedrock 的 jc，3 个）───────────────── */

    /*
     * Bedrock 的要塞 = 公式版（kc，每 200×200 区块一个，25% 概率）+ 地形扫描版（jc，3 个）。
     *
     * jc（worker.js）：
     *   o = f32(f32(nextFloat()) * f32(π) * 2)     // 起始角度
     *   s = nextInt(16) + 40                        // 起始半径（区块）
     *   循环最多 3 次找村庄：
     *     cx = floor(f32(s * sinTable(o + π/2)))
     *     cz = floor(f32(s * sinTable(o)))
     *     在 (cx-8..cx+7, cz-8..cz+7) 的 16×16 区块里找第一个有村庄的区块
     *     找到 → 记下来，o += 0.6π，s += 8；没找到 → o += 0.25π，s += 4
     *
     * 三角表：JS 用 Float32Array(65536) 存 sin(i*2π/65536)，
     * 查表索引 = trunc(fround(fround(fround(o) * fround(10430.378)) + 偏移)) mod 65536。
     * 这些 fround 必须一模一样，否则索引差 1 就会走到别的村庄。
     */

    /** JS 的 Math.fround（float32 舍入）。 */
    private fun f32(v: Float): Float = v
    private fun f32(v: Double): Float = v.toFloat()

    /** sin 表（65536 项，float32），懒初始化。 */
    private val sinTable: FloatArray by lazy {
        val sc = 65536
        val t = FloatArray(sc)
        for (i in 0 until sc) t[i] = Math.sin(i * Math.PI * 2.0 / sc).toFloat()
        t
    }

    private const val SIN_SC = 65536

    /** JS 的 `cc = Math.fround(10430.378)` —— 是 float32 常量。 */
    private val SIN_CC: Float = 10430.378f

    /**
     * JS 的 `dc(e, t)`：sin 表索引。
     *
     * ```js
     * Math.trunc(Math.fround(Math.fround(Math.fround(e) * cc) + t)) % sc
     * ```
     * 乘法/加法都在 double 里做，每一步之后 fround 回 float32 ——
     * Kotlin 的 Float 运算默认每步都舍入，顺序必须手动对齐。
     */
    private fun sinIndex(e: Float, t: Int): Int {
        val mul = f32(e.toDouble() * SIN_CC.toDouble())
        val v = f32(mul.toDouble() + t.toDouble())
        val tr = if (v >= 0f) Math.floor(v.toDouble()).toInt() else Math.ceil(v.toDouble()).toInt()
        return ((tr % SIN_SC) + SIN_SC) % SIN_SC
    }

    private fun sinAt(e: Float): Float = sinTable[sinIndex(e, 0)]
    private fun cosAt(e: Float): Float = sinTable[sinIndex(e, SIN_SC / 4)]

    /**
     * Bedrock 的「村庄检查」（JS 的 wo，半径 2、村庄群系表 Ss）。
     *
     * 先算 prelim（1:4 坐标），再查立方体采样点是否都在村庄群系里。
     * 走 JNI 的 wasmVillageOk（一次调用查完整圈）。
     */
    private fun villageOkAt(seed: Long, ver: Version, cx: Int, cz: Int): Boolean {
        /*
         * ⚠️ 先过「村庄网格」（2026-12-25 修）。
         *
         * JS 的 jc 里 `i({x,z,sizeX:1,sizeZ:1})` 是**村庄 finder**，
         * 它先看这个区块是不是村庄区域网格（spacing 34 / sep 8 /
         * salt 10387312 / 三角分布）给出的候选区块，再查群系。
         * 以前这里只做了群系那一步（wasmVillageOk）→ 16×16 区块里
         * 几乎每个区块都会「通过」，扫描结果和 Chunkbase 对不上。
         */
        val sp = Kind.VILLAGE.spacing
        val sep = Kind.VILLAGE.separation
        val rx = Math.floorDiv(cx, sp)
        val rz = Math.floorDiv(cz, sp)
        val off = mtOffset(seed, Kind.VILLAGE, rx, rz, sp - sep, Kind.VILLAGE.linear)
        if (rx * sp + off.first != cx ||
            rz * sp + off.second != cz) return false
        return SeedTerrainSource.wasmVillageOk(seed, ver.code, cx, cz) == true
    }

    /**
     * 要塞的地形扫描版（JS 的 jc）：最多 3 个，位置在村庄附近。
     *
     * 返回的是**区块坐标**（与 JS 一致；调用方转方块坐标）。
     */
    /*
     * ⚠️ 缓存（2026-12-25）：jc 要扫描整个世界的村庄（几百上千次 villageOk），
     * 很贵 —— 每帧/每次 find 都重跑会把后台计算拖到永远算不完（点结构不显示）。
     * 结果只取决于 (seed, ver)，记下来。
     */
    private val scanCache = object : LinkedHashMap<String, List<Pair<Int, Int>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pair<Int, Int>>>?) =
            size > 8
    }

    private fun strongholdScanFind(seed: Long, ver: Version): List<Pair<Int, Int>> {
        val ckey = "$seed|${ver.code}"
        synchronized(scanCache) { scanCache[ckey]?.let { return it } }
        val res = strongholdScanFind0(seed, ver)
        synchronized(scanCache) { scanCache[ckey] = res }
        return res
    }

    private fun strongholdScanFind0(seed: Long, ver: Version): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(3)
        /* JS: U(e.seed) → nextFloat / nextInt(16) */
        val rng = Mt19937(seed.toInt())
        /* JS: Math.fround(a.nextFloat() * Math.fround(Math.PI) * 2)
         *   → 乘法在 double 里做，最后才 fround 成 float32。
         *   Kotlin 的 Float 运算会在每一步都舍入 —— 必须照 JS 的次序来。 */
        var o = f32(rng.uNextFloat().toDouble() * f32(Math.PI).toDouble() * 2.0)
        var s = rng.uNextInt(16) + 40
        var c = 0
        var guard = 0
        while (c < 3 && guard++ < 4096) {
            val ex = Math.floor(f32(s * cosAt(o)).toDouble()).toInt()
            val ez = Math.floor(f32(s * sinAt(o)).toDouble()).toInt()
            var found = false
            outer@ for (ax in ex - 8 until ex + 8) {
                for (az in ez - 8 until ez + 8) {
                    if (villageOkAt(seed, ver, ax, az)) {
                        out.add(Pair(ax, az))
                        c++
                        found = true
                        break@outer
                    }
                }
            }
            if (found) {
                o = f32(o.toDouble() + f32(0.6 * Math.PI).toDouble())
                s += 8
            } else {
                o = f32(o.toDouble() + f32(0.25 * Math.PI).toDouble())
                s += 4
            }
        }
        return out
    }

    /**
     * 沙漠神殿 / 丛林神庙 / 女巫小屋 / 雪屋（Chunkbase worker 的 ec 族，2026-12-30）。
     *
     * Bedrock 1.18+ 的流程：
     *   1. 区域网格（spacing 32 / sep 8 / 线性；salt 都是 14357617）
     *      chunk = region*32 + U(regionSeed).nextInt(24)
     *   2. 群系：prelim = getPreliminarySurfaceLevel(chunk*4)
     *      biome = direct biome at (chunk*16+8, prelim, chunk*16+8)
     *      必须 ∈ allowed
     *   3. checkChunk（Vs = Bs）：整块 16×16 的 worldSurface/enhanced 高度
     *      都必须 >= 62（雪屋/沙漠神殿/丛林神庙/女巫小屋都用这一条）
     *   4. 雪屋额外：rotation + basement（U(chunkSeedNa)），
     *      最终坐标 = chunk*16 + 漂移（[3,4] / [-4,3] / [-3,-4] / [4,-3]）
     *
     * 之前雪屋/丛林神庙用了 Java 版 salt（14357618/14357619），
     * 而且所有 ec 结构都没做地表高度检查 → 标点处经常什么都没有。
     */
    /**
     * 古迹废墟（2026-12-30，Chunkbase 的 wu / ao）。
     *
     * Bedrock >= 1.20.60 起 forceRngType = java：
     *   1. 区域网格 spacing 34 / sep 8 / salt 83469867 / 线性 / Java RNG
     *   2. chunkX = region*34 + nextInt(26)（区域 rng 偏移）
     *   3. chunk 内：rng = JavaRandom(Java 区块种子)（Ji(..., 'java')）
     *        rotation = rng.nextInt(4)
     *        tower = Su[rng.nextInt(5)]   // 5 种 tower，size 5×13×5 或 7×13×7
     *        rotatedSize = Qa[rotation](w-1, h-1, d-1)
     *        x = (chunkX*32 + rotatedSize[0]) / 2 | 0
     *        z = (chunkZ*32 + rotatedSize[2]) / 2 | 0
     *        y = -15 + getSurfaceBlock(x, z, worldSurface, topmostAccurate) + 1
     *        biome(x, y, z) ∈ Cu = taiga/snowy_taiga/old_growth_pine_taiga/
     *                              old_growth_spruce_taiga/old_growth_birch_forest/jungle
     *   4. 坐标只取 x/z（Chunkbase 的 getCoords 是 e[0]/e[2]）；
     *      y 是 NBT 用，UI 不显示（seedmap 也没 Y）
     *
     * 之前只做了网格偏移（chunk*16+8），没有 ao 的旋转/塔型/高度检查
     * → 90% 标点处没有。
     */
    private fun trailRuinFind(
        seed: Long, ver: Version,
        x0: Int, z0: Int, x1: Int, z1: Int,
    ): List<Found> {
        val out = ArrayList<Found>()
        if (ver.code < 102006) return out
        val spacing = 34
        val sep = 8
        val r = spacing - sep
        val salt = 83469867
        val allowed = intArrayOf(5, 30, 32, 160, 155, 21)
        val rx0 = Math.floorDiv(x0, spacing * 16) - 2
        val rx1 = Math.floorDiv(x1, spacing * 16) + 2
        val rz0 = Math.floorDiv(z0, spacing * 16) - 2
        val rz1 = Math.floorDiv(z1, spacing * 16) + 2
        // Su：tower_1 [5,13,5], tower_2 [5,13,5], tower_3/4/5 [7,13,7]
        val sizes = arrayOf(
            intArrayOf(5, 13, 5), intArrayOf(5, 13, 5), intArrayOf(7, 13, 7),
            intArrayOf(7, 13, 7), intArrayOf(7, 13, 7),
        )
        for (rz in rz0..rz1) {
            for (rx in rx0..rx1) {
                /*
                 * 区域 rng（ta 的 Java 版本）：seed + rx*341873128712 +
                 * rz*132897987541 + salt，然后 setSeed(seed ^ K)。
                 * 注意 worker 里 BigInt 先做乘加再转成 Java seed。
                 */
                val rseed0 = (seed + rx * 341873128712L + rz * 132897987541L + salt) xor K
                var rseed = rseed0 and M48
                fun lcgNext(bits: Int): Int {
                    rseed = (rseed * K + 0xBL) and M48
                    return (rseed ushr (48 - bits)).toInt()
                }
                fun lcgInt(n: Int): Int {
                    if ((n and -n) == n) return ((n.toLong() * lcgNext(31)) shr 31).toInt()
                    var bits: Int
                    var v: Int
                    do {
                        bits = lcgNext(31)
                        v = bits % n
                    } while (bits - v + (n - 1) < 0)
                    return v
                }
                val cx = rx * spacing + lcgInt(r)
                val cz = rz * spacing + lcgInt(r)

                // chunk 内的 ao RNG：Ji(seed, chunkX, chunkZ, undefined, 'java')
                val jr0 = JavaRandom(seed)
                val l1 = cx.toLong() * jr0.nextLong()
                val l2 = cz.toLong() * jr0.nextLong()
                val jr = JavaRandom(l1 xor l2 xor seed)

                val rot = jr.nextInt(4)
                val size = sizes[jr.nextInt(5)]
                val w = size[0]; val h = size[1]; val d = size[2]
                // Qa[rot](w-1, h-1, d-1)
                val rx1s: Int; val rz1s: Int
                when (rot) {
                    1 -> { rx1s = -(d - 1); rz1s = w - 1 }
                    2 -> { rx1s = -(w - 1); rz1s = -(d - 1) }
                    3 -> { rx1s = d - 1; rz1s = -(w - 1) }
                    else -> { rx1s = w - 1; rz1s = d - 1 }
                }
                val bx = (cx * 32 + rx1s) / 2
                val bz = (cz * 32 + rz1s) / 2
                val surf = SeedTerrainSource.wasmSurfaceBlock(seed, ver.code, bx, bz, 1, 4)
                val y = -15 + surf + 1
                val b = biomeAtY(seed, ver, bx, y, bz)
                if (b !in allowed) continue
                if (bx in x0..x1 && bz in z0..z1) {
                    out.add(Found(Kind.TRAIL_RUIN, bx, bz, rx, rz))
                }
            }
        }
        return out
    }

    private fun ecFind(
        kind: Kind, seed: Long, ver: Version,
        x0: Int, z0: Int, x1: Int, z1: Int,
    ): List<Found> {
        val out = ArrayList<Found>()
        val spacing = 32
        val sep = 8
        val r = spacing - sep
        val salt = 14357617
        val allowed: IntArray = when (kind) {
            Kind.IGLOO -> intArrayOf(12, 30, 179)                 // snowy_plains/snowy_taiga/snowy_slopes
            Kind.DESERT_TEMPLE -> intArrayOf(2, 17)               // desert/desert_hills
            Kind.JUNGLE_TEMPLE -> intArrayOf(21, 22)              // jungle/jungle_hills
            Kind.WITCH_HUT -> intArrayOf(6, 134)                  // swamp/swamp_hills
            else -> return out
        }
        // 雪屋漂移最多 ±4 格，区域范围向外放一格
        val margin = if (kind == Kind.IGLOO) spacing * 16 else 0
        val rx0 = Math.floorDiv(x0 - margin, spacing * 16) - 1
        val rx1 = Math.floorDiv(x1 + margin, spacing * 16) + 1
        val rz0 = Math.floorDiv(z0 - margin, spacing * 16) - 1
        val rz1 = Math.floorDiv(z1 + margin, spacing * 16) + 1
        for (rz in rz0..rz1) {
            for (rx in rx0..rx1) {
                val rs = seed + rx * 341873128712L + rz * 132897987541L + salt
                val mt = Mt19937(rs.toInt())
                val cx = rx * spacing + mt.uNextInt(r)
                val cz = rz * spacing + mt.uNextInt(r)
                val bx0 = cx * 16
                val bz0 = cz * 16
                // 群系：prelim 处。
                val prelim = prelimAt(seed, ver, cx, cz)
                val b = biomeAtY(seed, ver, bx0 + 8, prelim, bz0 + 8)
                if (b !in allowed) continue
                // checkChunk（Bs）：16×16 地表都 >= 62。
                val minH = surfaceMin16(seed, ver, cx, cz) ?: continue
                if (minH < 62) continue
                var fx = bx0 + 8
                var fz = bz0 + 8
                var variant: String? = null
                if (kind == Kind.IGLOO) {
                    val rng = Mt19937(chunkSeedAt(seed, cx, cz))
                    val rot = rng.uNextInt(4)
                    val basement = rng.uNextDouble() >= 0.5
                    // Fs([3,4],[0,0], Ps[rot], 'none') 的四种结果
                    val dx: Int; val dz: Int
                    when (rot) {
                        1 -> { dx = -4; dz = 3 }    // cw90
                        2 -> { dx = -3; dz = -4 }   // cw180
                        3 -> { dx = 4; dz = -3 }    // ccw90
                        else -> { dx = 3; dz = 4 }  // none
                    }
                    fx = bx0 + dx
                    fz = bz0 + dz
                    variant = if (basement) "basement" else null
                }
                if (fx in x0..x1 && fz in z0..z1) {
                    out.add(Found(kind, fx, fz, rx, rz, variant = variant))
                }
            }
        }
        return out
    }

    fun find(
        kind: Kind,
        seed: Long,
        minX: Int, minZ: Int, maxX: Int, maxZ: Int,
        ver: Version = Version.V26_70,
    ): List<Found> {
        val x0 = minOf(minX, maxX); val x1 = maxOf(minX, maxX)
        val z0 = minOf(minZ, maxZ); val z1 = maxOf(minZ, maxZ)

        /* 出生点：每个世界一个，不看区域网格（2026-12-25）。 */
        if (kind == Kind.SPAWN) {
            val out = ArrayList<Found>()
            val sp = SeedTerrainSource.wasmSpawn(seed, wasmVersion(ver))
            if (sp != null && sp.size >= 2) {
                val x = sp[0]; val z = sp[1]
                if (x in x0..x1 && z in z0..z1) {
                    out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16)))
                }
            }
            return out
        }

        /* wasm 引擎的结构（化石/矿脉/洞穴/岩浆池）走单独的通道 */
        if (kind in wasmFindKinds()) {
            val cx0 = Math.floorDiv(x0, 16)
            val cx1 = Math.floorDiv(x1, 16)
            val cz0 = Math.floorDiv(z0, 16)
            val cz1 = Math.floorDiv(z1, 16)
            val out = ArrayList<Found>()
            /*
             * ⚠️ 范围上限（2026-12-24）：wasm finder 很贵。
             *   实测（桌面 x86）：
             *     地牢   32×32 区块 ≈ 4.4 秒（128×128 ≈ 100 秒）
             *     岩浆池 128×128 ≈ 12.9 秒、洞穴 ≈ 6.4 秒、矿脉 ≈ 1.1 秒
             *   视口缩得很远时一屏能覆盖上百个区块 —— 一次全算就是几十秒。
             *   这里把一次调用限制在 32×32 区块（缩到视野中心），
             *   多出来的部分等视野移动时再说；地牢最慢，单独再收紧到 16×16。
             */
            /*
             * ⚠️ 分块（2026-12-25）：以前只把范围「截断」到 16×16 / 32×32，
             * 而且是从左上角截 —— 一屏 68×68 区块时只算左上那一小块，
             * 剩下大半屏永远是空的（用户：「只显示那固定几个，其他的
             * 都不显示」）。
             * 现在按 cap 大小切成小块，**从视口中心向外**逐块算，
             * 每块算完就合并进结果 —— 视野中心先出现，再慢慢铺满。
             */
            val cap = if (kind == Kind.DUNGEON) 16 else 32
            val scx = (cx0 + cx1) / 2
            val scz = (cz0 + cz1) / 2
            // 生成所有块的起点，按到视口中心的距离排序
            val tiles = ArrayList<Pair<Int, Int>>()
            var tx = cx0
            while (tx <= cx1) {
                var tz = cz0
                while (tz <= cz1) {
                    tiles.add(Pair(tx, tz))
                    tz += cap
                }
                tx += cap
            }
            tiles.sortBy { val dx = it.first + cap / 2 - scx; val dz = it.second + cap / 2 - scz; dx * dx + dz * dz }
            for ((bx0, bz0) in tiles) {
                val sx = (cx1 - bx0 + 1).coerceAtMost(cap)
                val sz = (cz1 - bz0 + 1).coerceAtMost(cap)
                val pts = wasmFind(kind, seed, bx0, bz0, sx, sz, ver)
                for (pt in pts) {
                    val x = pt.x; val z = pt.z
                    if (x in x0..x1 && z in z0..z1) {
                        out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16), pt.variant, pt.y, pt.count))
                    }
                }
            }
            return out
        }

        /*
         * 末地折跃门：算法在 Kotlin 里（[endGatewayFind]），数据走 wasm。
         * 同样是「逐区块」。
         */
        if (kind == Kind.END_GATEWAY) {
            val cx0 = Math.floorDiv(x0, 16)
            val cx1 = Math.floorDiv(x1, 16)
            val cz0 = Math.floorDiv(z0, 16)
            val cz1 = Math.floorDiv(z1, 16)
            val out = ArrayList<Found>()
            val sxc = (cx1 - cx0 + 1).coerceAtMost(64)
            val szc = (cz1 - cz0 + 1).coerceAtMost(64)
            if (sxc.toLong() * szc <= 65536L) {
                for ((x, z) in endGatewayFind(seed, ver, cx0, cz0, sxc, szc)) {
                    if (x in x0..x1 && z in z0..z1) out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16)))
                }
            }
            return out
        }

        /*
         * 附魔金苹果：位置 = 沙漠神殿，判定 = 模拟其战利品表。
         * 同样是「逐区块」（这里区块来自区域网格）。
         */
        if (kind == Kind.GOLDEN_APPLE) {
            val cx0 = Math.floorDiv(x0, 16)
            val cx1 = Math.floorDiv(x1, 16)
            val cz0 = Math.floorDiv(z0, 16)
            val cz1 = Math.floorDiv(z1, 16)
            val out = ArrayList<Found>()
            val sxc = (cx1 - cx0 + 1).coerceAtMost(64)
            val szc = (cz1 - cz0 + 1).coerceAtMost(64)
            if (sxc.toLong() * szc <= 65536L * 4) {
                for ((cx, cz) in goldenAppleFind(seed, ver, cx0, cz0, sxc, szc)) {
                    val bx = cx * 16 + 8; val bz = cz * 16 + 8
                    if (bx in x0..x1 && bz in z0..z1) out.add(Found(kind, bx, bz, cx, cz))
                }
            }
            return out
        }

        /*
         * 逐区块结构（2026-12-23）：不在区域网格里，每个区块判一次。
         * 见 [perChunkAt]。
         */
        if (isPerChunk(kind)) {
            val out = ArrayList<Found>()
            val cx0 = Math.floorDiv(x0, 16) - 1
            val cx1 = Math.floorDiv(x1, 16) + 1
            val cz0 = Math.floorDiv(z0, 16) - 1
            val cz1 = Math.floorDiv(z1, 16) + 1
            // 安全阀：一屏最多这么多区块（避免大范围时爆）
            if ((cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1) > 65536L) return out
            for (cz in cz0..cz1) {
                for (cx in cx0..cx1) {
                    if (kind == Kind.DUNGEON) {
                        for (p in dungeonAt(seed, cx, cz)) {
                            if (p.first in x0..x1 && p.second in z0..z1) {
                                out.add(Found(kind, p.first, p.second, cx, cz))
                            }
                        }
                        continue
                    }
                    if (kind == Kind.RAVINE) {
                        val rv = ravineAt(seed, cx, cz, ver) ?: continue
                        if (rv.x in x0..x1 && rv.z in z0..z1) {
                            out.add(Found(kind, rv.x, rv.z, cx, cz,
                                y = rv.y, thickness = rv.thickness, mega = rv.mega))
                        }
                        continue
                    }
                    val p = perChunkAtY(kind, seed, cx, cz, ver) ?: continue
                    if (p.first in x0..x1 && p.third in z0..z1) {
                        out.add(Found(kind, p.first, p.third, cx, cz, y = p.second))
                    }
                }
            }
            return out
        }

        /*
         * 要塞：公式版（kc，200×200 区块 tile，25% 概率）+ 地形扫描版（jc，3 个）。
         * 见 [strongholdAt] 和 [strongholdScanFind]。
         */
        if (kind == Kind.STRONGHOLD) {
            val out = ArrayList<Found>()
            val tileBlocks = 200 * 16
            val rx0 = Math.floorDiv(x0, tileBlocks) - 1
            val rx1 = Math.floorDiv(x1, tileBlocks) + 1
            val rz0 = Math.floorDiv(z0, tileBlocks) - 1
            val rz1 = Math.floorDiv(z1, tileBlocks) + 1
            for (rz in rz0..rz1) {
                for (rx in rx0..rx1) {
                    val (cx, cz) = strongholdAt(seed, rx, rz) ?: continue
                    /* kc 返回的是区块坐标（JS 的 getCoords 再 *16+4） */
                    val bx = cx * 16 + 4; val bz = cz * 16 + 4
                    if (bx in x0..x1 && bz in z0..z1) out.add(Found(kind, bx, bz, cx, cz))
                }
            }
            /* 地形扫描版（3 个，区块坐标） */
            for ((cx, cz) in strongholdScanFind(seed, ver)) {
                val bx = cx * 16 + 4; val bz = cz * 16 + 4
                if (bx in x0..x1 && bz in z0..z1) out.add(Found(kind, bx, bz, cx, cz))
            }
            return out
        }

        /* ec 族：沙漠神殿/丛林神庙/女巫小屋/雪屋（2026-12-30） */
        if (kind == Kind.DESERT_TEMPLE || kind == Kind.JUNGLE_TEMPLE ||
            kind == Kind.WITCH_HUT || kind == Kind.IGLOO) {
            return ecFind(kind, seed, ver, x0, z0, x1, z1)
        }
        if (kind == Kind.TRAIL_RUIN) {
            return trailRuinFind(seed, ver, x0, z0, x1, z1)
        }

        val p = paramsOf(kind, ver)
        val tileBlocks = p.spacing * 16
        val rx0 = Math.floorDiv(x0, tileBlocks) - 1
        val rx1 = Math.floorDiv(x1, tileBlocks) + 1
        val rz0 = Math.floorDiv(z0, tileBlocks) - 1
        val rz1 = Math.floorDiv(z1, tileBlocks) + 1

        val out = ArrayList<Found>()
        for (rz in rz0..rz1) {
            for (rx in rx0..rx1) {
                /*
                 * 下界要塞 / 堡垒（2026-12-27）：两者共用一套区域网格，
                 * 每格只出一个 —— 走 netherAt 的合并判定。
                 */
                if (kind == Kind.NETHER_FORTRESS || kind == Kind.BASTION) {
                    val hit = netherAt(seed, ver, rx, rz) ?: continue
                    if (hit.kind != kind) continue
                    if (hit.x in x0..x1 && hit.z in z0..z1) {
                        out.add(Found(kind, hit.x, hit.z, rx, rz, variant = hit.variant))
                    }
                    continue
                }
                val (x, z) = positionAt(kind, seed, rx, rz, ver)
                // MIN_VALUE = 这个 tile 不生成（要塞的 25% 概率判定）
                if (x == Int.MIN_VALUE) continue
                if (x in x0..x1 && z in z0..z1) {
                    val cx = x shr 4
                    val cz = z shr 4
                    /*
                     * 末地城（2026-12-27）：Chunkbase 不是「每个区域格都生成」。
                     *
                     * worker.js 的 ts/ns/is：
                     *   1. 区块群系必须是 end_highlands(42) 或 end_midlands(41)
                     *      （wasm End provider 的 getBiomeAtChunk → d_a(cx,cz)）
                     *   2. 区块高度图四角（RNG 抽偏移）最小值 + 1(Bedrock) >= 60
                     *
                     * 以前我们只算了区域坐标，没做这两步 → 虚空中也画末地城。
                     */
                    if (kind == Kind.END_CITY && !endCityValid(seed, ver, cx, cz)) continue
                    /*
                     * 林地府邸（2026-12-30）：Chunkbase zc 的 Bedrock 分支
                     *   Co(noise,'direct', cx*16+8, prelim, cz*16+8, 32, Fc)
                     * Fc = 黑森林(29/157) + 洞穴(175/174) + 苍白之园(186) +
                     *      硫磺洞(187) + 冰洞(189)
                     * 之前没做这道检查，只在中心点看群系 → 满地标记。
                     */
                    if (kind == Kind.WOODLAND_MANSION) {
                        val mc = intArrayOf(29, 157, 175, 174, 186, 187, 189)
                        val pr = prelimAt(seed, ver, cx, cz)
                        if (!cubeOk(seed, ver, cx * 16 + 8, pr, cz * 16 + 8, 32, mc)) continue
                    }
                    /*
                     * 海底神殿（2026-12-30）：Chunkbase ps 的 Bedrock 分支
                     *   1. ±16 内全是深海系：deep_cold/frozen/lukewarm/ocean/warm
                     *   2. ±29 内全是水性群系（海洋/深海/冻洋/河流/冻河）
                     * 之前只看一个点，浅海边也被标出来。
                     */
                    if (kind == Kind.OCEAN_MONUMENT) {
                        val deep = intArrayOf(49, 50, 48, 24, 47)
                        val water = intArrayOf(0, 10, 24, 44, 45, 46, 47, 48, 49, 50, 7, 11)
                        val pr = prelimAt(seed, ver, cx, cz)
                        if (!cubeOk(seed, ver, cx * 16 + 8, pr, cz * 16 + 8, 16, deep)) continue
                        if (!cubeOk(seed, ver, cx * 16 + 8, pr, cz * 16 + 8, 29, water)) continue
                    }
                    /*
                     * 沉船（2026-12-30）：Bedrock >=1.18 先在 prelim 处看群系，
                     * 再要求半径 10（沙滩类）/20（海洋类）内都是同一群系。
                     * （Chunkbase Qs 后面还有一段 10×10 区块的重叠检查，这里先做前两段）
                     */
                    if (kind == Kind.SHIPWRECK) {
                        val allowed = intArrayOf(16, 26, 15, 0, 24, 46, 49, 45, 48, 10, 50, 44)
                        val pr = prelimAt(seed, ver, cx, cz)
                        val b = biomeAtY(seed, ver, cx * 16 + 8, pr, cz * 16 + 8)
                        if (b !in allowed) continue
                        val rad = if (b == 16 || b == 26 || b == 15) 10 else 20
                        if (!cubeOk(seed, ver, cx * 16 + 8, pr, cz * 16 + 8, rad, intArrayOf(b))) continue
                    }
                    /*
                     * 远古城市（2026-12-30）：Chunkbase 的 Ul 在 Bedrock 上
                     * 只查一点：noise.getNoiseBiomeBlock(chunk*16, -27, chunk*16) == deep_dark。
                     * 之前只按群系表（已改 183）—— 再补这一条，去掉边缘误报。
                     */
                    if (kind == Kind.ANCIENT_CITY) {
                        val bb = biomeAtY(seed, ver, cx * 16, -27, cz * 16)
                        if (bb != 183) continue
                    }
                    val variant = when (kind) {
                        Kind.VILLAGE ->
                            if (isZombieVillage(seed, rx, rz, ver)) "zombie" else null
                        Kind.IGLOO ->
                            if (iglooHasBasement(seed, cx, cz)) "basement" else null
                        Kind.END_CITY -> {
                            /*
                             * Chunkbase 的 getImg：hasShip==null||hasShip → ship。
                             * wasm s_a 能明确告诉有没有船；失败(-1) 就按默认带船。
                             */
                            val ship = SeedTerrainSource.wasmEndCityShip(seed, wasmVersion(ver), cx, cz)
                            if (ship == 0) "noship" else "ship"
                        }
                        else -> null
                    }
                    out.add(Found(kind, x, z, rx, rz, variant = variant,
                        y = if (kind == Kind.ANCIENT_CITY) -51 else null))
                }
            }
        }
        return out
    }

    /**
     * 分块查找（2026-12-25）：wasm 类按 cap 切成小块，从视口中心向外
     * 逐块算，每块算完回调一次（合并后的累计结果），并可通过 [isStale]
     * 中途放弃。其它类型直接调 [find] 一次。
     *
     * 这样贵的那几类也能「先看到中心的一批，再慢慢铺满」，
     * 而不是等整轮算完才一次性出现（或干脆永远等不到）。
     */
    fun findProgressive(
        kind: Kind,
        seed: Long,
        x0: Int, z0: Int, x1: Int, z1: Int,
        ver: Version,
        isStale: () -> Boolean,
        onPartial: (List<Found>) -> Unit,
    ): List<Found> {
        if (kind !in wasmFindKinds()) {
            val found = try { find(kind, seed, x0, z0, x1, z1, ver) } catch (_: Throwable) { emptyList() }
            if (!isStale()) onPartial(found)
            return found
        }
        val cx0 = Math.floorDiv(x0, 16)
        val cx1 = Math.floorDiv(x1, 16)
        val cz0 = Math.floorDiv(z0, 16)
        val cz1 = Math.floorDiv(z1, 16)
        val cap = if (kind == Kind.DUNGEON) 16 else 32
        val scx = (cx0 + cx1) / 2
        val scz = (cz0 + cz1) / 2
        val tiles = ArrayList<Pair<Int, Int>>()
        var tx = cx0
        while (tx <= cx1) {
            var tz = cz0
            while (tz <= cz1) { tiles.add(Pair(tx, tz)); tz += cap }
            tx += cap
        }
        tiles.sortBy { val dx = it.first + cap / 2 - scx; val dz = it.second + cap / 2 - scz; dx * dx + dz * dz }
        val out = ArrayList<Found>()
        for ((bx0, bz0) in tiles) {
            if (isStale()) return out
            val sx = (cx1 - bx0 + 1).coerceAtMost(cap)
            val sz = (cz1 - bz0 + 1).coerceAtMost(cap)
            val pts = wasmFind(kind, seed, bx0, bz0, sx, sz, ver)
            for (pt in pts) {
                val x = pt.x; val z = pt.z
                if (x in x0..x1 && z in z0..z1) {
                    out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16), pt.variant, pt.y, pt.count))
                }
            }
            if (!isStale()) onPartial(ArrayList(out))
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
        ver: Version = Version.V26_70,
    ): List<Found> {
        /*
         * region 的大小是 spacing*16 方块。圈的范围要覆盖到，
         * 所以按 region 数量算出来再逐个算位置 —— 比按方块扫描快得多
         * （方块级扫描在 radius=10000 时要查 4 亿个点）。
         */
        /* 出生点：每个世界一个（2026-12-25）。 */
        if (kind == Kind.SPAWN) {
            val out = ArrayList<Found>()
            val sp = SeedTerrainSource.wasmSpawn(seed, wasmVersion(ver))
            if (sp != null && sp.size >= 2) {
                val x = sp[0]; val z = sp[1]
                val dx = (x - centerX).toLong(); val dz = (z - centerZ).toLong()
                if (dx * dx + dz * dz <= radius.toLong() * radius.toLong()) {
                    out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16)))
                }
            }
            return out
        }

        /* wasm 引擎的结构（化石/矿脉/洞穴/岩浆池）走单独的通道 */
        if (kind in wasmFindKinds()) {
            val cx0 = Math.floorDiv(centerX - radius, 16)
            val cx1 = Math.floorDiv(centerX + radius, 16)
            val cz0 = Math.floorDiv(centerZ - radius, 16)
            val cz1 = Math.floorDiv(centerZ + radius, 16)
            val out = ArrayList<Found>()
            if ((cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1) <= 65536L) {
                val pts = wasmFind(kind, seed, cx0, cz0, cx1 - cx0 + 1, cz1 - cz0 + 1, ver)
                for (pt in pts) {
                    val x = pt.x; val z = pt.z
                    val dx = (x - centerX).toLong(); val dz = (z - centerZ).toLong()
                    if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                    out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16), pt.variant, pt.y, pt.count))
                }
            }
            out.sortBy { val dx = (it.x - centerX).toLong(); val dz = (it.z - centerZ).toLong(); dx * dx + dz * dz }
            return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
        }

        /* 末地折跃门：Kotlin 侧算法 + wasm 数据 */
        if (kind == Kind.END_GATEWAY) {
            val cx0 = Math.floorDiv(centerX - radius, 16)
            val cx1 = Math.floorDiv(centerX + radius, 16)
            val cz0 = Math.floorDiv(centerZ - radius, 16)
            val cz1 = Math.floorDiv(centerZ + radius, 16)
            val out = ArrayList<Found>()
            val sxc = cx1 - cx0 + 1; val szc = cz1 - cz0 + 1
            if (sxc.toLong() * szc <= 65536L) {
                for ((x, z) in endGatewayFind(seed, ver, cx0, cz0, sxc, szc)) {
                    val dx = (x - centerX).toLong(); val dz = (z - centerZ).toLong()
                    if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                    out.add(Found(kind, x, z, Math.floorDiv(x, 16), Math.floorDiv(z, 16)))
                }
            }
            out.sortBy { val dx = (it.x - centerX).toLong(); val dz = (it.z - centerZ).toLong(); dx * dx + dz * dz }
            return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
        }

        /* 附魔金苹果：Kotlin 侧（沙漠神殿 + 战利品模拟），数据走 wasm */
        if (kind == Kind.GOLDEN_APPLE) {
            val cx0 = Math.floorDiv(centerX - radius, 16)
            val cx1 = Math.floorDiv(centerX + radius, 16)
            val cz0 = Math.floorDiv(centerZ - radius, 16)
            val cz1 = Math.floorDiv(centerZ + radius, 16)
            val out = ArrayList<Found>()
            val sxc = cx1 - cx0 + 1; val szc = cz1 - cz0 + 1
            if (sxc.toLong() * szc <= 65536L * 4) {
                for ((cx, cz) in goldenAppleFind(seed, ver, cx0, cz0, sxc, szc)) {
                    val bx = cx * 16 + 8; val bz = cz * 16 + 8
                    val dx = (bx - centerX).toLong(); val dz = (bz - centerZ).toLong()
                    if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                    out.add(Found(kind, bx, bz, cx, cz))
                }
            }
            out.sortBy { val dx = (it.x - centerX).toLong(); val dz = (it.z - centerZ).toLong(); dx * dx + dz * dz }
            return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
        }

        if (isPerChunk(kind)) {
            val out = ArrayList<Found>()
            val cx0 = Math.floorDiv(centerX - radius, 16) - 1
            val cx1 = Math.floorDiv(centerX + radius, 16) + 1
            val cz0 = Math.floorDiv(centerZ - radius, 16) - 1
            val cz1 = Math.floorDiv(centerZ + radius, 16) + 1
            if ((cx1 - cx0 + 1).toLong() * (cz1 - cz0 + 1) > 65536L) return out
            for (cz in cz0..cz1) {
                for (cx in cx0..cx1) {
                    if (kind == Kind.RAVINE) {
                        val rv = ravineAt(seed, cx, cz, ver) ?: continue
                        val dx = (rv.x - centerX).toLong()
                        val dz = (rv.z - centerZ).toLong()
                        if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                        out.add(Found(kind, rv.x, rv.z, cx, cz,
                            y = rv.y, thickness = rv.thickness, mega = rv.mega))
                        continue
                    }
                    val ps: List<Triple<Int, Int, Int?>> = if (kind == Kind.DUNGEON)
                        dungeonAtY(seed, cx, cz).map { Triple(it.first, it.third, it.second) }
                    else listOfNotNull(
                        perChunkAtY(kind, seed, cx, cz, ver)?.let { Triple(it.first, it.third, it.second) }
                    )
                    for (p in ps) {
                        val dx = (p.first - centerX).toLong()
                        val dz = (p.second - centerZ).toLong()
                        if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                        out.add(Found(kind, p.first, p.second, cx, cz, y = p.third))
                    }
                }
            }
            out.sortBy { val dx = (it.x - centerX).toLong(); val dz = (it.z - centerZ).toLong(); dx * dx + dz * dz }
            return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
        }

        /*
         * 要塞：公式版 + 地形扫描版（3 个）。见 [strongholdAt] / [strongholdScanFind]。
         */
        if (kind == Kind.STRONGHOLD) {
            val out = ArrayList<Found>()
            val cell = 200 * 16
            val r0 = Math.floorDiv(centerX - radius, cell) - 1
            val r1 = Math.floorDiv(centerX + radius, cell) + 1
            val s0 = Math.floorDiv(centerZ - radius, cell) - 1
            val s1 = Math.floorDiv(centerZ + radius, cell) + 1
            for (rz in s0..s1) {
                for (rx in r0..r1) {
                    val (cx, cz) = strongholdAt(seed, rx, rz) ?: continue
                    val bx = cx * 16 + 4; val bz = cz * 16 + 4
                    val dx = (bx - centerX).toLong(); val dz = (bz - centerZ).toLong()
                    if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                    out.add(Found(kind, bx, bz, cx, cz))
                }
            }
            for ((cx, cz) in strongholdScanFind(seed, ver)) {
                val bx = cx * 16 + 4; val bz = cz * 16 + 4
                val dx = (bx - centerX).toLong(); val dz = (bz - centerZ).toLong()
                if (dx * dx + dz * dz > radius.toLong() * radius.toLong()) continue
                out.add(Found(kind, bx, bz, cx, cz))
            }
            out.sortBy { f ->
                val dx = (f.x - centerX).toLong()
                val dz = (f.z - centerZ).toLong()
                dx * dx + dz * dz
            }
            return if (out.size > limit) out.subList(0, limit) else out
        }

        val cell = paramsOf(kind, ver).spacing * 16
        val r0 = Math.floorDiv(centerX - radius, cell) - 1
        val r1 = Math.floorDiv(centerX + radius, cell) + 1
        val s0 = Math.floorDiv(centerZ - radius, cell) - 1
        val s1 = Math.floorDiv(centerZ + radius, cell) + 1

        val out = ArrayList<Found>()
        for (rz in s0..s1) {
            for (rx in r0..r1) {
                val (x, z) = positionAt(kind, seed, rx, rz, ver)
                if (x == Int.MIN_VALUE) continue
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
        ver: Version = Version.V26_70,
    ): List<Found> {
        val all = findNear(kind, seed, centerX, centerZ, radius, limit = 200, ver = ver)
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

    private fun mtOffset(
        seed: Long, kind: Kind, rx: Int, rz: Int, r: Int,
        linear: Boolean,
    ): Pair<Int, Int> {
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

        return if (linear) {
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
            /*
             * ⚠️ 不能四舍五入（2026-12-24 修正）。
             *
             * JS 的 ra() 是「向零截断」：e>=0 ? floor(e) : ceil(e)。
             * (a+b) 是奇数时 floor 与四舍五入差 1 —— 之前用 roundHalf，
             * 600×600 区块的 56 个村庄只对上了 15 个；改回截断后 56/56。
             */
            Pair(truncHalf(a + b), truncHalf(c + d))
        }
    }

    /**
     * JS `ra(e) = e>=0 ? Math.floor(e) : Math.ceil(e)` 的等价物（向零截断）。
     *
     * 用于三角分布 `ra((a+b)/2)`：`(a+b)` 的整数除法向零截断。
     */
    private fun truncHalf(sum: Int): Int = sum / 2

    /**
     * Java 的 Random（48 位 LCG，2026-12-30）。
     *
     * 只用于 Chunkbase 里强制 `forceRngType: 'java'` 的 Bedrock 结构
     * （古迹废墟 >=1.20.60、试炼之地等）。语义严格照 java.util.Random：
     *   next(bits) = (seed * 0x5DEECE66D + 0xB) & (2^48-1) 的高 bits 位
     *   nextInt(n) = 拒绝采样（非 2 的幂时循环直到 r < n）
     */
    private class JavaRandom(seed: Long) {
        private var seed: Long = (seed xor K) and M48

        private fun next(bits: Int): Int {
            seed = (seed * K + 0xBL) and M48
            return (seed ushr (48 - bits)).toInt()
        }

        fun nextInt(): Int = next(32)

        fun nextInt(n: Int): Int {
            if (n <= 0) return 0
            if ((n and -n) == n) {
                return ((n.toLong() * next(31)) shr 31).toInt()
            }
            var bits: Int
            var v: Int
            do {
                bits = next(31)
                v = bits % n
            } while (bits - v + (n - 1) < 0)
            return v
        }

        fun nextLong(): Long = (next(32).toLong() shl 32) + next(32)
    }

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

        /** 24 位浮点（Java 语义：nextInt()>>8 / 2^24）。 */
        fun nextFloat(): Float = (nextInt() ushr 8) / 16777216f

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
