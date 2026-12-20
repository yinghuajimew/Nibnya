package yhjmew.nibnya.map

/**
 * 群系 id → 颜色 / 名称（2026-12-12）。
 *
 * ## 来源
 * 配色与中文名直接取自 Chunkbase 的 Seed Map（`app.js` 里 `rt({id:...,
 * key:"...",name:"...",rgb:[...]})` 那张表），比之前从 btr 抄的
 * 109 色更完整、也更接近实际观感。
 *
 * ## 为什么覆盖掉 btr 的
 * btr 那套是早年枚举，缺新群系（苍白之园、樱花林、硫磺洞穴……），
 * 而且它把「水」「岸边」这类派生色也混在同一个表里，语义不一致。
 *
 * ## 与 Chunkbase 的差别
 * Chunkbase 的「Biomes」是**主图模式**——整个世界直接渲染成群系色块，
 * 没有地形明暗。我们的写实地形是不能替换的主图，只能叠加，所以
 * 用 [ALPHA] 控制浓度，并额外提供悬浮读数告诉用户这是什么群系。
 */
object BiomeColors {

    /**
     * 叠加浓度（2026-12-12 调）。
     *
     * 太淡看不出差别，太浓会把地形纹理盖住。0x99（60%）是反复试出来
     * 的折中：草地/森林这类相近的绿还能区分，同时山体阴影仍可见。
     */
    const val ALPHA = 0x99

    /** 渐隐系数：越淡越接近地形，越浓越接近纯色块。 */
    fun withAlpha(id: Int, alpha: Int): Int {
        val rgb = RGB[id] ?: return 0
        return ((alpha.coerceIn(0, 255)) shl 24) or rgb
    }

    private val RGB: Map<Int, Int> = mapOf(
        0 to 0x000070, // 海洋
        1 to 0x8DB360, // 平原
        2 to 0xFA9418, // 沙漠
        3 to 0x606060, // 风袭丘陵
        4 to 0x056621, // 森林
        5 to 0x0B6659, // 针叶林
        6 to 0x07F9B2, // 沼泽
        7 to 0x0000FF, // 河流
        8 to 0xBF3B3B, // 下界荒地
        9 to 0x8080FF, // 末地
        10 to 0x7070D6, // 冰冻海洋
        11 to 0xA0A0FF, // 冻河
        12 to 0xFFFFFF, // 雪原
        14 to 0xFF00FF, // 蘑菇岛
        16 to 0xFADE55, // 沙滩
        18 to 0x22551C, // 风袭森林
        21 to 0x537B09, // 丛林
        23 to 0x628B17, // 稀疏丛林
        24 to 0x000030, // 深海
        25 to 0xA2A284, // 石岸
        26 to 0xFAF0C0, // 积雪沙滩
        27 to 0x307444, // 桦木森林
        29 to 0x40511A, // 黑森林
        30 to 0x31554A, // 积雪针叶林
        32 to 0x596651, // 原始松树针叶林
        35 to 0xBDB25F, // 热带草原
        36 to 0xA79D64, // 热带高原
        37 to 0xD94515, // 恶地
        38 to 0xB09765, // 繁茂恶地
        40 to 0x00002A, // 末地小型岛屿
        41 to 0xEBF8B6, // 末地内陆
        42 to 0xC3BD89, // 末地高地
        43 to 0x909072, // 末地荒地
        44 to 0x0000AC, // 温暖海洋
        45 to 0x000090, // 温水海洋
        46 to 0x202070, // 冷水海洋
        47 to 0x000050, // 温暖深海
        48 to 0x000040, // 温水深海
        49 to 0x202038, // 寒冷深海
        50 to 0x404090, // 冰冻深海
        131 to 0x888888, // 风袭沙砾丘陵
        132 to 0x2D8E49, // 繁花森林
        140 to 0xB4DCDC, // 冰刺之地
        155 to 0x589C6C, // 原始桦木森林
        160 to 0x818E79, // 原始云杉针叶林
        163 to 0xE5DA87, // 风袭热带草原
        165 to 0xFF6D3D, // 风蚀恶地
        168 to 0x768E14, // 竹林
        170 to 0x5E3830, // 灵魂沙峡谷
        171 to 0xDD0808, // 绯红森林
        172 to 0x49907B, // 诡异森林
        173 to 0x403636, // 玄武岩三角洲
        174 to 0xC1A58F, // 溶洞
        175 to 0xDF9634, // 繁茂洞穴
        177 to 0x8CA470, // 草甸
        178 to 0x92B2A0, // 雪林
        179 to 0xDAF1F1, // 积雪山坡
        180 to 0xCDD7FF, // 冰封山峰
        181 to 0xBABCB6, // 尖峭山峰
        182 to 0xD1D1D1, // 裸岩山峰
        183 to 0x000000, // 深暗之域
        184 to 0x24C48E, // 红树林沼泽
        185 to 0xF7B9DC, // 樱花树林
        186 to 0x6C6F96, // 苍白之园
        187 to 0xC8C828, // 硫磺洞穴
        188 to 0x9A3F35, // Dappled Forest
        189 to 0x8CD1FF, // 冰洞
    )

    private val NAMES: Map<Int, String> = mapOf(
        0 to "海洋",
        1 to "平原",
        2 to "沙漠",
        3 to "风袭丘陵",
        4 to "森林",
        5 to "针叶林",
        6 to "沼泽",
        7 to "河流",
        8 to "下界荒地",
        9 to "末地",
        10 to "冰冻海洋",
        11 to "冻河",
        12 to "雪原",
        14 to "蘑菇岛",
        16 to "沙滩",
        18 to "风袭森林",
        21 to "丛林",
        23 to "稀疏丛林",
        24 to "深海",
        25 to "石岸",
        26 to "积雪沙滩",
        27 to "桦木森林",
        29 to "黑森林",
        30 to "积雪针叶林",
        32 to "原始松树针叶林",
        35 to "热带草原",
        36 to "热带高原",
        37 to "恶地",
        38 to "繁茂恶地",
        40 to "末地小型岛屿",
        41 to "末地内陆",
        42 to "末地高地",
        43 to "末地荒地",
        44 to "温暖海洋",
        45 to "温水海洋",
        46 to "冷水海洋",
        47 to "温暖深海",
        48 to "温水深海",
        49 to "寒冷深海",
        50 to "冰冻深海",
        131 to "风袭沙砾丘陵",
        132 to "繁花森林",
        140 to "冰刺之地",
        155 to "原始桦木森林",
        160 to "原始云杉针叶林",
        163 to "风袭热带草原",
        165 to "风蚀恶地",
        168 to "竹林",
        170 to "灵魂沙峡谷",
        171 to "绯红森林",
        172 to "诡异森林",
        173 to "玄武岩三角洲",
        174 to "溶洞",
        175 to "繁茂洞穴",
        177 to "草甸",
        178 to "雪林",
        179 to "积雪山坡",
        180 to "冰封山峰",
        181 to "尖峭山峰",
        182 to "裸岩山峰",
        183 to "深暗之域",
        184 to "红树林沼泽",
        185 to "樱花树林",
        186 to "苍白之园",
        187 to "硫磺洞穴",
        188 to "斑驳森林",
        189 to "冰洞",
    )

    /**
     * 英文名（2026-12-20 加）。
     *
     * 之前只有中文名 —— 英文界面下群系选择器里全是中文，
     * 反过来中文界面的实体列表全是英文。两边各补一份。
     *
     * 名称取自 Minecraft 官方译名（Bedrock 英文）。
     */
    private val NAMES_EN: Map<Int, String> = mapOf(
        0 to "Ocean",
        1 to "Plains",
        2 to "Desert",
        3 to "Windswept Hills",
        4 to "Forest",
        5 to "Taiga",
        6 to "Swamp",
        7 to "River",
        8 to "Nether Wastes",
        9 to "The End",
        10 to "Frozen Ocean",
        11 to "Frozen River",
        12 to "Snowy Plains",
        14 to "Mushroom Fields",
        16 to "Beach",
        18 to "Windswept Forest",
        21 to "Jungle",
        23 to "Sparse Jungle",
        24 to "Deep Ocean",
        25 to "Stony Shore",
        26 to "Snowy Beach",
        27 to "Birch Forest",
        29 to "Dark Forest",
        30 to "Snowy Taiga",
        32 to "Old Growth Pine Taiga",
        35 to "Savanna",
        36 to "Savanna Plateau",
        37 to "Badlands",
        38 to "Wooded Badlands",
        40 to "Small End Islands",
        41 to "End Midlands",
        42 to "End Highlands",
        43 to "End Barrens",
        44 to "Warm Ocean",
        45 to "Lukewarm Ocean",
        46 to "Cold Ocean",
        47 to "Warm Deep Ocean",
        48 to "Lukewarm Deep Ocean",
        49 to "Deep Cold Ocean",
        50 to "Deep Frozen Ocean",
        131 to "Windswept Gravelly Hills",
        132 to "Flower Forest",
        140 to "Ice Spikes",
        155 to "Old Growth Birch Forest",
        160 to "Old Growth Spruce Taiga",
        163 to "Windswept Savanna",
        165 to "Eroded Badlands",
        168 to "Bamboo Jungle",
        170 to "Soul Sand Valley",
        171 to "Crimson Forest",
        172 to "Warped Forest",
        173 to "Basalt Deltas",
        174 to "Dripstone Caves",
        175 to "Lush Caves",
        177 to "Meadow",
        178 to "Grove",
        179 to "Snowy Slopes",
        180 to "Frozen Peaks",
        181 to "Jagged Peaks",
        182 to "Stony Peaks",
        183 to "Deep Dark",
        184 to "Mangrove Swamp",
        185 to "Cherry Grove",
        186 to "Pale Garden",
        187 to "Sulfur Caves",
        188 to "Dappled Forest",
        189 to "Ice Cave",
    )

    /** 填充用的默认 ARGB；未知群系返回 0（不画）。 */
    fun argb(id: Int): Int {
        val rgb = RGB[id] ?: return 0
        return (ALPHA shl 24) or rgb
    }

    /**
     * 群系名（按当前界面语言，2026-12-20 改）。
     *
     * 英文界面返回 [NAMES_EN]，其它返回 [NAMES]。
     * 用 AppLanguage 而不是系统 locale —— 应用内有自己的语言开关。
     */
    fun nameOf(id: Int): String? {
        val en = isEnglish()
        return if (en) (NAMES_EN[id] ?: NAMES[id]) else (NAMES[id] ?: NAMES_EN[id])
    }

    /**
     * 这个群系在**两种语言下**的所有名字（去重）。
     *
     * 2026-12-21 加：手动输入要能同时认出「末地」和 `The End`。
     * 只查当前语言的话，中文界面下输英文名永远对不上。
     */
    fun nameOfAnyLanguage(id: Int): List<String> {
        val a = NAMES[id]
        val b = NAMES_EN[id]
        return when {
            a != null && b != null && a != b -> listOf(a, b)
            a != null -> listOf(a)
            b != null -> listOf(b)
            else -> emptyList()
        }
    }

    /**
     * 当前是不是英文界面。
     *
     * 读应用自己的 `app_language`（不是系统 locale）——
     * 项目里的语言开关只改这个 prefs。取不到时按系统 locale 兜底，
     * 和 NbtTranslator.init 的判断保持一致。
     */
    private fun isEnglish(): Boolean = try {
        /*
         * 用 Application 的 prefs。项目里没有全局 Context 持有者，
         * 但 MainActivity 每次启动都会把 applicationContext 记到
         * LevelDbEngine；这里借它一次，拿不到就按系统 locale 兜底。
         */
        val ctx = yhjmew.nibnya.db.LevelDbEngine.appContextOrNull()
        val lang = ctx?.getSharedPreferences("nbt_config", android.content.Context.MODE_PRIVATE)
            ?.getString("app_language", null)
            ?: if (java.util.Locale.getDefault().language.contains("zh")) "zh" else "en"
        lang != "zh"
    } catch (_: Throwable) {
        !java.util.Locale.getDefault().language.contains("zh")
    }

    /** 有没有这个 id 的配色。 */
    fun has(id: Int): Boolean = RGB.containsKey(id)

    /**
     * 全部已知群系 id，按中文名排序（2026-12-12）。
     *
     * 给筛选器列表用。按名字排而不是按 id：用户找「沙漠」时
     * 不会去记它的数字 id。
     */
    val ALL_IDS: List<Int> by lazy {
        RGB.keys.sortedBy { NAMES[it] ?: "\uffff" }
    }

    /**
     * 压灰版本（2026-12-12）。
     *
     * 对应 Chunkbase 的 `dimBiomes`：没被选中的群系不是消失，而是
     * 降饱和度 + 降亮度，仍然能看出轮廓，但不再抢眼。
     *
     * 只降饱和不调亮度的话，深色群系（海洋、深暗之域）会变成纯黑，
     * 和地形糊在一起；所以同时提一点亮度下限。
     */
    fun dimmedArgb(id: Int): Int {
        val rgb = RGB[id] ?: return 0
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF

        // 亮度（感知加权）
        val lum = (r * 299 + g * 587 + b * 114) / 1000

        /*
         * 向亮度靠拢 = 降饱和。取 0.82 表示「几乎全灰、只留一点色相」，
         * 再把整体亮度拉高一点（+18），避免深色群系压成黑块。
         */
        // 2026-12-12 调强：0.18 → 0.06。只留 6% 色相、亮度压 25%，
        // 选中项才会真正跳出来（用户反馈「还是有点薄」）。
        val lum2 = lum * 0.75f
        val nr = (lum2 + (r - lum) * 0.06f).toInt().coerceIn(0, 255)
        val ng = (lum2 + (g - lum) * 0.06f).toInt().coerceIn(0, 255)
        val nb = (lum2 + (b - lum) * 0.06f).toInt().coerceIn(0, 255)

        return (DIM_ALPHA shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /** 压灰层的透明度：比正常填色淡，让地形透出来。 */
    private const val DIM_ALPHA = 0x8C

    /** 纯 RGB（不含 alpha），给选择器画色块用。 */
    fun rgbOf(id: Int): Int = RGB[id] ?: 0
}
