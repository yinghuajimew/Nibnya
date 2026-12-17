package yhjmew.nibnya.map

/**
 * Bedrock 群系表（2026-12-17）。
 *
 * ## 为什么单独一张表
 * 存档里存的、写回去的，都是 **Bedrock 原始 id**。
 * [BiomeColors] 和 [BiomeIds] 那两套是 Java（Chunkbase）的编号 ——
 * 地图显示需要它，但**写回存档时用它会写错群系**。
 * 所以写群系这条路从选择器到写盘全程只用 Bedrock id，不转换。
 *
 * id 与名称来自 BedrockMap 的 `bedrock-level/src/include/data_3d.h`
 * 的 `enum biome`。
 */
object BedrockBiomes {

    data class Entry(val id: Int, val name: String, val key: String)

    /** 全部已知 Bedrock 群系，按 id 排序。 */
    val ALL: List<Entry> = listOf(
        Entry(0, "海洋", "ocean"),
        Entry(1, "平原", "plains"),
        Entry(2, "沙漠", "desert"),
        Entry(3, "风袭丘陵", "extreme_hills"),
        Entry(4, "森林", "forest"),
        Entry(5, "针叶林", "taiga"),
        Entry(6, "沼泽", "swampland"),
        Entry(7, "河流", "river"),
        Entry(8, "下界荒地", "hell"),
        Entry(9, "末地", "the_end"),
        Entry(10, "冰冻海洋（旧版）", "legacy_frozen_ocean"),
        Entry(11, "冻河", "frozen_river"),
        Entry(12, "雪原", "ice_plains"),
        Entry(13, "雪山", "ice_mountains"),
        Entry(14, "蘑菇岛", "mushroom_island"),
        Entry(15, "蘑菇岛海岸", "mushroom_island_shore"),
        Entry(16, "沙滩", "beach"),
        Entry(17, "沙漠丘陵", "desert_hills"),
        Entry(18, "森林丘陵", "forest_hills"),
        Entry(19, "针叶林丘陵", "taiga_hills"),
        Entry(20, "风袭丘陵边缘", "extreme_hills_edge"),
        Entry(21, "丛林", "jungle"),
        Entry(22, "丛林丘陵", "jungle_hills"),
        Entry(23, "丛林边缘", "jungle_edge"),
        Entry(24, "深海", "deep_ocean"),
        Entry(25, "石岸", "stone_beach"),
        Entry(26, "寒冷海滩", "cold_beach"),
        Entry(27, "桦木森林", "birch_forest"),
        Entry(28, "桦木森林丘陵", "birch_forest_hills"),
        Entry(29, "黑森林", "roofed_forest"),
        Entry(30, "冷针叶林", "cold_taiga"),
        Entry(31, "冷针叶林丘陵", "cold_taiga_hills"),
        Entry(32, "巨型针叶林", "mega_taiga"),
        Entry(33, "巨型针叶林丘陵", "mega_taiga_hills"),
        Entry(34, "风袭森林丘陵", "extreme_hills_plus_trees"),
        Entry(35, "热带草原", "savanna"),
        Entry(36, "热带高原", "savanna_plateau"),
        Entry(37, "恶地", "mesa"),
        Entry(38, "石质恶地高原", "mesa_plateau_stone"),
        Entry(39, "恶地高原", "mesa_plateau"),
        Entry(40, "暖水海洋", "warm_ocean"),
        Entry(41, "暖水深海", "deep_warm_ocean"),
        Entry(42, "温水海洋", "lukewarm_ocean"),
        Entry(43, "温水深海", "deep_lukewarm_ocean"),
        Entry(44, "冷水海洋", "cold_ocean"),
        Entry(45, "冷水深海", "deep_cold_ocean"),
        Entry(46, "冰冻海洋", "frozen_ocean"),
        Entry(47, "冰冻深海", "deep_frozen_ocean"),
        Entry(48, "竹林", "bamboo_jungle"),
        Entry(49, "竹林丘陵", "bamboo_jungle_hills"),
        Entry(129, "向日葵平原", "sunflower_plains"),
        Entry(130, "沙漠（变种）", "desert_mutated"),
        Entry(131, "风袭丘陵（变种）", "extreme_hills_mutated"),
        Entry(132, "繁花森林", "flower_forest"),
        Entry(133, "针叶林（变种）", "taiga_mutated"),
        Entry(134, "沼泽（变种）", "swampland_mutated"),
        Entry(140, "冰刺之地", "ice_plains_spikes"),
        Entry(149, "丛林（变种）", "jungle_mutated"),
        Entry(151, "丛林边缘（变种）", "jungle_edge_mutated"),
        Entry(155, "桦木森林（变种）", "birch_forest_mutated"),
        Entry(156, "桦木森林丘陵（变种）", "birch_forest_hills_mutated"),
        Entry(157, "黑森林（变种）", "roofed_forest_mutated"),
        Entry(158, "冷针叶林（变种）", "cold_taiga_mutated"),
        Entry(160, "巨型针叶林（变种）", "redwood_taiga_mutated"),
        Entry(161, "巨型针叶林丘陵（变种）", "redwood_taiga_hills_mutated"),
        Entry(162, "风袭森林丘陵（变种）", "extreme_hills_plus_trees_mutated"),
        Entry(163, "热带草原（变种）", "savanna_mutated"),
        Entry(164, "热带高原（变种）", "savanna_plateau_mutated"),
        Entry(165, "破碎的恶地高原", "mesa_bryce"),
        Entry(166, "石质恶地高原（变种）", "mesa_plateau_stone_mutated"),
        Entry(167, "恶地高原（变种）", "mesa_plateau_mutated"),
        Entry(178, "灵魂沙峡谷", "soulsand_valley"),
        Entry(179, "绯红森林", "crimson_forest"),
        Entry(180, "诡异森林", "warped_forest"),
        Entry(181, "玄武岩三角洲", "basalt_deltas"),
        Entry(182, "尖峭山峰", "lofty_peaks"),
        Entry(183, "冰封山峰", "snow_capped_peaks"),
        Entry(184, "积雪山坡", "snowy_slopes"),
        Entry(185, "雪林", "mountain_grove"),
        Entry(186, "草甸", "mountain_meadow"),
        Entry(187, "繁茂洞穴", "lush_caves"),
        Entry(188, "溶洞", "dripstone_caves"),
        Entry(189, "裸岩山峰", "stony_peaks"),
        Entry(190, "深暗之域", "deep_dark"),
        Entry(191, "红树林沼泽", "mangrove_swamp"),
        Entry(192, "樱花树林", "cherry_groves"),
        Entry(193, "苍白之园", "pale_garden"),
    )

    private val BY_ID: Map<Int, Entry> = ALL.associateBy { it.id }

    fun nameOf(id: Int): String? = BY_ID[id]?.name

    fun has(id: Int): Boolean = BY_ID.containsKey(id)

    /** 按名字（中文或英文 key）搜索，不区分大小写。 */
    fun search(query: String): List<Entry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ALL
        return ALL.filter { it.name.lowercase().contains(q) || it.key.contains(q) }
    }
}
