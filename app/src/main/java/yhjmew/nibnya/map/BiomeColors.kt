package yhjmew.nibnya.map

/**
 * 群系 id → 颜色（2026-12-10）。
 *
 * ## 来源
 * 颜色表取自 Blocktopograph（btr）的 `Biome` 枚举 —— 那套值是按
 * Minecraft 官方群系配色调的，比按温度/湿度算出来的自然得多。
 *
 * ## 为什么带 alpha
 * 群系层是**叠加**在地形上的：完全不透明会盖掉高度明暗，
 * 全透明又看不出边界。0xAA（约 67%）刚好能同时看清两者。
 *
 * 未知 id（新版本新增的群系）返回 0，调用方按透明处理。
 */
object BiomeColors {

    /** 叠加透明度。 */
    const val ALPHA = 0xAA

    /** 群系 id → 0xRRGGBB。 */
    private val RGB: Map<Int, Int> = mapOf(
        0 to 0x000070,
        1 to 0x8CB060,
        2 to 0xFB941B,
        3 to 0x5D635D,
        4 to 0x026320,
        5 to 0x09665B,
        6 to 0x04C88B,
        7 to 0x0101FF,
        8 to 0xFF0001,
        9 to 0x8281FE,
        10 to 0x8E8DA1,
        11 to 0x9FA3FF,
        12 to 0xFFFEFF,
        13 to 0xA29D9D,
        14 to 0xFE01FF,
        15 to 0x9E03FD,
        16 to 0xFADF55,
        17 to 0xD45E0F,
        18 to 0x25561E,
        19 to 0x193631,
        20 to 0x73769D,
        21 to 0x527A07,
        22 to 0x2E4003,
        23 to 0x638E18,
        24 to 0x02002F,
        25 to 0xA2A484,
        26 to 0xFAEEC1,
        27 to 0x307546,
        28 to 0x1D5E33,
        29 to 0x425218,
        30 to 0x31554B,
        31 to 0x223D34,
        32 to 0x5C6954,
        33 to 0x464C3B,
        34 to 0x4F6F51,
        35 to 0xC0B45E,
        36 to 0xA89D62,
        37 to 0xDC4213,
        38 to 0xAE9864,
        39 to 0xCA8B62,
        40 to 0x43D5EE,
        41 to 0x206478,
        42 to 0x45ADD4,
        43 to 0x23576A,
        44 to 0x3274A8,
        45 to 0x193A54,
        46 to 0x476C99,
        47 to 0x24364D,
        48 to 0x768E14,
        49 to 0x586C0F,
        127 to 0x211621,
        128 to 0x514FC3,
        129 to 0xDCFFB1,
        130 to 0xFFE665,
        131 to 0xB1B0AE,
        132 to 0x52B46E,
        133 to 0x5AB6AB,
        134 to 0x57FFFF,
        135 to 0x524FFF,
        136 to 0xFF5053,
        137 to 0xD2D3FF,
        138 to 0xE2E0F1,
        139 to 0xEFF2FF,
        140 to 0xDFFFFF,
        141 to 0xEDEDEE,
        142 to 0xFF52FF,
        143 to 0xF352FF,
        144 to 0xFFFFA2,
        145 to 0xFFB164,
        146 to 0x71A76D,
        147 to 0x678786,
        148 to 0xC4CBEA,
        149 to 0xA0CB5C,
        150 to 0x7F9256,
        151 to 0xB3D969,
        152 to 0x524F82,
        153 to 0xF2F3D1,
        154 to 0xFFFFFF,
        155 to 0x83C294,
        156 to 0x6FAF85,
        157 to 0x8F9E6D,
        158 to 0x84A39C,
        159 to 0x718F88,
        160 to 0xA8B4A4,
        161 to 0x969E8C,
        162 to 0xA1C29E,
        163 to 0xFFFFAD,
        164 to 0xF7EEB4,
        165 to 0xFF9765,
        166 to 0xFFEAB3,
        167 to 0xFFDCB8,
        178 to 0x427172,
        179 to 0x8D1E28,
        180 to 0x167E86,
        181 to 0x4B4547,
        182 to 0xB8C8CD,
        183 to 0xD2DCE6,
        184 to 0xC8D2DC,
        185 to 0x788C82,
        186 to 0x64B464,
        187 to 0x5AA05A,
        188 to 0x968C78,
        189 to 0xA0A0A0,
        190 to 0x1E1E28,
        191 to 0x3C7850,
        192 to 0xFFC8DC,
        193 to 0xA0AAA0,
        194 to 0xC8B43C,
        255 to 0x010101,
    )

    /** 填充用的半透明 ARGB；未知群系返回 0（不画）。 */
    fun argb(id: Int): Int {
        val rgb = RGB[id] ?: return 0
        return (ALPHA shl 24) or rgb
    }

    /**
     * 边界线用的 ARGB（2026-12-10）。
     *
     * 比填充色更亮、更不透明：线只有一像素宽，太淡就完全看不见。
     * 向白色方向提亮 45%，让线在深色和浅色地形上都能读出来。
     */
    fun edgeArgb(id: Int): Int {
        val rgb = RGB[id] ?: return 0
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val nr = r + (255 - r) * 45 / 100
        val ng = g + (255 - g) * 45 / 100
        val nb = b + (255 - b) * 45 / 100
        return (0xE6 shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}
