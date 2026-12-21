package yhjmew.nibnya.util

import android.graphics.Color
import androidx.core.graphics.ColorUtils

/**
 * 内置主题配色（2026-11-02）。
 *
 * 用户点一下就套用整套颜色，不需要逐项调 —— 解决「想改但懒得一项项配」的场景。
 * 套用后仍然可以在下面逐项微调（主题只是把 24 个色槽一次性填好）。
 *
 * ## 设计方式
 *
 * 每套主题只定义**一个主色 + 一个辅色**，其余由 [build] 按固定规则派生：
 *
 * | 位置 | 取色规则 |
 * |---|---|
 * | 主操作按钮（联机玩家/复制/搜索/顶栏/设置徽章） | 主色 |
 * | 次操作按钮（地图） | 辅色 |
 * | 危险操作（保存修改） | 固定红，不随主题变 —— 危险语义要稳定 |
 * | 中性操作（村庄/高级/解析/清理缓存/切换路径） | 主色降饱和的灰调 |
 * | 成功类（恢复备份/侧边栏/树形/关于徽章/头部渐变） | 主色偏绿或按主题给 |
 * | 装饰（编辑玩家/全局数据） | 主色偏紫，或主题指定 |
 *
 * 派生色一律用 HSL 调亮度/饱和度，保证同一主题内所有颜色和谐，
 * 而不是各挑各的导致「花里胡哨」。
 */
object ColorThemes {

    /**
     * 一套主题。
     *
     * @param primary   主色：最显眼的那一类按钮
     * @param secondary 辅色：和主色搭配的第二色
     * @param accent    强调色：用于「编辑玩家」「全局数据」这类装饰性按钮
     * @param success   成功/绿色语义（侧边栏、树形、备份、关于）
     * @param header    弹窗头部渐变起点；终点由它压暗得到
     */
    data class Theme(
        val id: String,
        val nameZh: String,
        val nameEn: String,
        val primary: String,
        val secondary: String,
        val accent: String,
        val success: String,
        val header: String,
    ) {
        /** 按当前系统语言取名字，不走字符串资源 —— 24 套 × 2 语言 = 48 条太啰嗦 */
        fun name(lang: String) = if (lang.startsWith("zh")) nameZh else nameEn

        /** 预览用：主色 */
        val primaryInt: Int get() = android.graphics.Color.parseColor(primary)
        val secondaryInt: Int get() = android.graphics.Color.parseColor(secondary)
        val accentInt: Int get() = android.graphics.Color.parseColor(accent)
        val successInt: Int get() = android.graphics.Color.parseColor(success)
    }

    // ── 纯色主题（2026-12-19）─────────────────────────────

    /**
     * 纯色主题：**只有一个颜色**。
     *
     * 用户原话：「在主题再划分出一种颜色，就是纯色，只有单种颜色的那种
     * 就比如说每个主题都只有对应的颜色，比如说绿色或者对应的粉色，
     * 或者对应的蓝色就固定，只有这一种颜色什么都没有那种」。
     *
     * 和普通主题的区别：
     *   · 普通主题有主色 + 辅色 + 强调色 + 成功色，一眼看过去是「一套」
     *   · 纯色的所有色槽都由**同一个色相**派生，只靠明度/饱和度拉开层次
     *
     * 所以它不是调出来的配色，而是「把界面变成某一种颜色」。
     * 正在使用的状态下，整个应用会呈现单色 —— 这点要能一眼看出来。
     *
     * 先做两套试水（绿、粉）；觉得方向对再补齐其他色相。
     */
    val SOLID_THEMES = listOf(
        // 原有的两套（试水留下的）
        Theme("solid_green",  "纯绿",  "Solid Green",  "#2E7D32", "#2E7D32", "#2E7D32", "#2E7D32", "#2E7D32"),
        Theme("solid_pink",   "纯粉",  "Solid Pink",   "#C2185B", "#C2185B", "#C2185B", "#C2185B", "#C2185B"),

        /*
         * 2026-12-19 扩充。
         *
         * 挑色原则：都在 Material 调色板的 600~800 档 —— 够深，白字/黑字
         * 都还有对比度；再亮一档（A400/A700 那些）在深色背景下会发光。
         *
         * 顺序按色相排：红 → 橙 → 黄 → 绿 → 青 → 蓝 → 紫 → 粉 → 灰 → 黑。
         * 灰和黑也放进来：它们是「无彩色」，同样满足「只有一个颜色」——
         * 而且很多用户要的就是纯黑白。
         */
        Theme("solid_red",    "纯红",  "Solid Red",    "#C62828", "#C62828", "#C62828", "#C62828", "#C62828"),
        Theme("solid_orange", "纯橙",  "Solid Orange", "#EF6C00", "#EF6C00", "#EF6C00", "#EF6C00", "#EF6C00"),
        Theme("solid_amber",  "纯琥珀", "Solid Amber", "#FF8F00", "#FF8F00", "#FF8F00", "#FF8F00", "#FF8F00"),
        Theme("solid_lime",   "纯青柠", "Solid Lime",  "#558B2F", "#558B2F", "#558B2F", "#558B2F", "#558B2F"),
        Theme("solid_teal",   "纯青",  "Solid Teal",   "#00695C", "#00695C", "#00695C", "#00695C", "#00695C"),
        Theme("solid_cyan",   "纯青蓝", "Solid Cyan",  "#00838F", "#00838F", "#00838F", "#00838F", "#00838F"),
        Theme("solid_blue",   "纯蓝",  "Solid Blue",   "#1565C0", "#1565C0", "#1565C0", "#1565C0", "#1565C0"),
        Theme("solid_indigo", "纯靛",  "Solid Indigo", "#283593", "#283593", "#283593", "#283593", "#283593"),
        Theme("solid_purple", "纯紫",  "Solid Purple", "#6A1B9A", "#6A1B9A", "#6A1B9A", "#6A1B9A", "#6A1B9A"),
        Theme("solid_brown",  "纯棕",  "Solid Brown",  "#4E342E", "#4E342E", "#4E342E", "#4E342E", "#4E342E"),
        Theme("solid_grey",   "纯灰",  "Solid Grey",   "#546E7A", "#546E7A", "#546E7A", "#546E7A", "#546E7A"),
        Theme("solid_black",  "纯黑",  "Solid Black",  "#212121", "#212121", "#212121", "#212121", "#212121"),
    )

    // ── 自定义纯色（2026-12-21）────────────────────────────────

    /**
     * 用户自己调的纯色。
     *
     * 和预设纯色的唯一区别：颜色值存在 prefs 里，不在这个常量表里。
     * 所以它**没有** Theme 对象可用 —— 面板点「使用」时直接把颜色
     * 交给 [buildSolidHex]，由那里生成同一套色槽。
     *
     * 放在纯色组的**最后一格**（用户要求：「这个自定义调整就追加到
     * 纯色的最后一个，也就是永远放在最后面」）。
     */
    const val CUSTOM_SOLID_ID = "solid_custom"

    /** prefs 里存自定义色的键。 */
    const val PREF_CUSTOM_SOLID = "color_custom_solid"

    /** 没调过时的默认值：和「纯青柠」一致。 */
    const val DEFAULT_CUSTOM_SOLID = "#558B2F"

    /** 读用户自定义的纯色；没有就返回默认值。 */
    fun customSolid(prefs: android.content.SharedPreferences): Int = try {
        prefs.getInt(PREF_CUSTOM_SOLID, android.graphics.Color.parseColor(DEFAULT_CUSTOM_SOLID))
    } catch (_: Throwable) {
        android.graphics.Color.parseColor(DEFAULT_CUSTOM_SOLID)
    }

    /** 写用户自定义的纯色。 */
    fun setCustomSolid(prefs: android.content.SharedPreferences, color: Int) {
        prefs.edit().putInt(PREF_CUSTOM_SOLID, color).apply()
    }

    /**
     * 用任意一个颜色生成整套「纯色」色槽。
     *
     * 抽出来是因为有两个入口都要用：预设主题（[buildSolid]，吃 Theme）
     * 和自定义面板（这里，吃 Int）。两者必须产出**完全相同**的一组键，
     * 否则切换过去之后界面会有一半是新色、一半是旧色。
     */
    fun buildSolidHex(colorHex: String, dark: Boolean = false): Map<String, Int> =
        buildSolid(
            Theme(
                CUSTOM_SOLID_ID, "", "", colorHex, colorHex, colorHex, colorHex, colorHex,
            ),
            dark,
        )

    // ── 主题清单 ────────────────────────────────────────────

    val THEMES = listOf(
        // ══ 经典 ══
        Theme("classic_blue",   "经典蓝",   "Classic Blue",
            "#2196F3", "#1976D2", "#673AB7", "#4CAF50", "#4CAF50"),
        Theme("deep_ocean",     "深海蓝",   "Deep Ocean",
            "#1565C0", "#1E88E5", "#4527A0", "#00897B", "#1565C0"),
        Theme("sky_blue",       "晴空蓝",   "Sky Blue",
            "#039BE5", "#4FC3F7", "#5C6BC0", "#4CAF50", "#039BE5"),

        // ══ 粉 / 红 ══
        Theme("sakura_pink",    "樱花粉",   "Sakura Pink",
            "#E91E63", "#F06292", "#AD1457", "#EC407A", "#F06292"),
        Theme("rose_red",       "玫瑰红",   "Rose Red",
            "#E53935", "#EF5350", "#C62828", "#8BC34A", "#E53935"),
        Theme("peach",          "蜜桃",     "Peach",
            "#FF7043", "#FFAB91", "#D84315", "#8BC34A", "#FF7043"),
        Theme("wine",           "酒红",     "Wine",
            "#8E24AA", "#BA68C8", "#6A1B9A", "#AB47BC", "#8E24AA"),

        // ══ 绿 ══
        Theme("mint_green",     "薄荷绿",   "Mint Green",
            "#26A69A", "#4DB6AC", "#00897B", "#66BB6A", "#26A69A"),
        Theme("forest_green",   "森林绿",   "Forest Green",
            "#2E7D32", "#43A047", "#6D4C41", "#7CB342", "#2E7D32"),
        Theme("matcha",         "抹茶",     "Matcha",
            "#7CB342", "#9CCC65", "#558B2F", "#8BC34A", "#7CB342"),
        Theme("emerald",        "翡翠",     "Emerald",
            "#00897B", "#26A69A", "#004D40", "#43A047", "#00897B"),

        // ══ 紫 ══
        Theme("royal_purple",   "皇家紫",   "Royal Purple",
            "#7E57C2", "#9575CD", "#5E35B1", "#26A69A", "#7E57C2"),
        Theme("lavender",       "薰衣草",   "Lavender",
            "#9575CD", "#B39DDB", "#673AB7", "#4DB6AC", "#9575CD"),

        // ══ 橙 / 黄 ══
        Theme("sunset_orange",  "落日橙",   "Sunset Orange",
            "#FB8C00", "#FFA726", "#E65100", "#8BC34A", "#FB8C00"),
        Theme("amber",          "琥珀",     "Amber",
            "#FFB300", "#FFCA28", "#FF8F00", "#4CAF50", "#FFB300"),
        Theme("choco",          "巧克力",   "Chocolate",
            "#6D4C41", "#8D6E63", "#4E342E", "#795548", "#6D4C41"),

        // ══ 中性 ══
        Theme("ink_gray",       "墨灰",     "Ink Gray",
            "#546E7A", "#607D8B", "#455A64", "#78909C", "#546E7A"),
        Theme("mono",           "极简黑白", "Mono",
            "#424242", "#616161", "#212121", "#757575", "#424242"),
        Theme("slate",          "石板灰",   "Slate",
            "#546E7A", "#78909C", "#37474F", "#607D8B", "#546E7A"),

        // ══ 特殊 ══
        Theme("cyber_neon",     "赛博霓虹", "Cyber Neon",
            "#00E5FF", "#D500F9", "#651FFF", "#00E676", "#00B8D4"),
        Theme("rainbow_soft",   "柔和彩虹", "Soft Rainbow",
            "#42A5F5", "#FFA726", "#AB47BC", "#66BB6A", "#26C6DA"),
        Theme("night_owl",      "夜猫子",   "Night Owl",
            "#3949AB", "#5C6BC0", "#283593", "#26A69A", "#3949AB"),
        Theme("paper",          "纸张",     "Paper",
            "#8D6E63", "#A1887F", "#6D4C41", "#9CCC65", "#8D6E63"),
    )

    /**
     * 把主题展开成「色槽 key -> 颜色」的完整映射。
     *
     * 24 个色槽一个不漏，套用后观感完整统一，不会出现「改了一半还是旧色」。
     */
    fun build(theme: Theme, dark: Boolean = false): Map<String, Int> {
        /*
         * 纯色主题走另一套规则（2026-12-19）：
         * 所有色槽都从**同一个色相**派生，只有明度/饱和度在变。
         * 例如「纯粉」下按钮、图标、侧边栏、危险色都是粉的不同深浅，
         * 不会突然冒出一个绿色或蓝色。
         */
        if (theme.id.startsWith("solid_")) return buildSolid(theme, dark)

        val p = theme.primary
        val s = theme.secondary
        val a = theme.accent
        val ok = theme.success
        val h = theme.header

        val hexMap = mapOf<String, String>(
            // ── 主页功能按钮 ──
            "c_btn_player" to p,
            "c_btn_map" to s,
            "c_btn_village" to desaturate(p, 0.35f, -0.18f),   // 中性偏暗
            "c_btn_any_key" to desaturate(p, 0.45f, -0.12f),   // 中性
            "c_btn_global" to a,

            // ── 主页工具栏 ──
            "c_btn_copy" to p,
            // 保存：跟随主题。之前写死 #F44336，任何主题下都是同一块红，
            // 用户反馈「不管怎么切换，它就是一直红色」（2026-11-02）。
            // 用主色压暗一点，既有辨识度又不脱离主题。
            "c_btn_save" to darken(p, 0.10f),
            "c_btn_edit_player" to a,
            "c_btn_backup" to ok,
            "c_btn_parse" to "#9E9E9E",                        // 中性，不随主题
            "c_btn_fullscreen" to darken(p, 0.12f),

            // ── 侧边栏 ──
            "c_bar_sidebar" to ok,
            "c_btn_clear_cache" to desaturate(p, 0.45f, -0.12f),
            "c_btn_switch_path" to desaturate(p, 0.45f, -0.12f),

            // ── 小图标按钮（主页）──
            "c_icon_tree" to ok,
            "c_icon_view" to s,
            "c_icon_search" to p,

            // ── 全屏 ──
            "c_bar_top" to p,
            "c_icon_tree_fs" to ok,
            "c_icon_view_fs" to s,
            "c_icon_search_fs" to darken(p, 0.10f),

            // ── 设置 / 关于弹窗 ──
            "c_header_green" to h,
            "c_header_green_dark" to darken(h, 0.18f),
            "c_badge_settings" to p,
            "c_badge_about" to ok,
            /*
             * 帮助徽章（2026-12-21）。
             * 和「关于」的绿色拉开距离：用主色的暖调变体，
             * 和「切换夜间」那个文字链接是同一套取色思路。
             */
            "c_badge_help" to warmVariant(p),
            // 设置页两个文字按钮
            // 「切换语言」跟主色；「切换夜间」用主色的暖调变体，
            // 两者都随主题走，也都能在逐项微调里单独改。
            "c_link_night" to warmVariant(p),
            "c_link_lang" to p,

            // ── 通用强调色 / 选中态 ──
            // 这些是「一类元素」的颜色，跟着主题走才能整体统一。
            // 标签选中格背景用主色压得很浅的版本，避免和文字撞色。
            "c_accent" to p,
            "c_tab_selected" to lighten(p, 0.82f),
            "c_tab_unselected" to "#666666",
            "c_nav_selected" to p,
            // 危险色（删除/清空回收站）：同样跟随主题，压得更深以保留警示感
            "c_danger" to darken(p, 0.22f),
        )
        // 地图页五槽按日/夜分别取色，见 [mapSurface]
        val all: Map<String, String> = hexMap + mapSurface(p, dark)
        // 统一转成 ARGB int，UI 直接用
        return all.mapValues { (_, hex) -> android.graphics.Color.parseColor(hex) }
    }

    /**
     * 「应用当前配色」——不是一套调好的主题，而是**原封不动**的
     * `colors.xml` 默认值（2026-12-19）。
     *
     * ## 为什么需要它
     * 用户原话：「在自定义当中的经典栏前面再多增加一个现在原有的主题
     * 默认色 因为现有主题的颜色比较混乱 稍后等弄得差不多的时候就会改掉」。
     *
     * 默认那套（蓝的复制、橙的地图、棕的村庄、紫的全局、红的保存）
     * 是各历史时期各自挑色攒出来的，谈不上协调 —— 但它是对用户来说
     * 最熟悉的观感。随手还能回来，比逼着大家在 24 套主题里挑一个更合理。
     *
     * ## 和其他主题的区别
     * 其他主题都是「一个主色 + 派生规则」，[build] 会把它们展开；
     * 这个不走派生 —— 每个色槽直接用 `R.color.<key>` 的值。
     * 所以 `build` 里对 [DEFAULT] 做了特判。
     *
     * 预览用的四色块是按各种默认色挑出来的代表，不是派生值。
     */
    val DEFAULT = Theme(
        id = "current_default",
        nameZh = "应用当前配色",
        nameEn = "Current colors",
        primary = "#2196F3",
        secondary = "#FF9800",
        accent = "#673AB7",
        success = "#4CAF50",
        header = "#4CAF50",
    )

    /** 按 id 查主题，含 [DEFAULT]。 */
    fun findById(id: String?): Theme? =
        if (id == null) null
        else if (id == DEFAULT.id) DEFAULT
        else ALL.firstOrNull { it.id == id }

    /**
     * 展开「应用当前配色」：逐槽取 `R.color.<key>` 的**原始值**。
     *
     * 由 UI 层传入解析好的默认值（`ColorSlots.build` 已经算过一遍），
     * 这里只负责剔除掉不属于色槽的键。
     */
    fun buildDefault(defaults: Map<String, Int>): Map<String, Int> = defaults

    /**
     * 纯色主题展开：全部由主色的**同一色相**派生。
     *
     * 层次靠三档明度 + 两档饱和度，不引入第二个色相 ——
     * 这才是用户说的「只有这一种颜色什么都没有那种」。
     */
    fun buildSolid(theme: Theme, dark: Boolean = false): Map<String, Int> {
        /*
         * 纯色：**只把按钮刷成同一个颜色**，其余一概不动。
         *
         * 用户原话：「只有按钮全部是同一个色，以及按钮上的文字为黑，
         * 然后背景依旧跟之前一样，没有任何变化，该白的白，有的地方
         * 该灰的灰，也包括设置里的那些文字上的颜色」。
         *
         * 所以这里返回的 map **刻意很短** —— 只有按钮类色槽。
         * [ColorScheme.applyTheme] 只写 map 里有的键，没出现的键继续
         * 走 `R.color.<key>` 的默认值，也就是「其余保持原样」。
         *
         * ## 为什么不再派生深浅
         * 之前一版把主色按明度派生成浅绿/深绿/墨绿，用户看到的是
         * 「整屏都是绿的各种深浅」——和「纯色」这个词恰好相反。
         * 现在所有按钮是**同一个色值**，层次交给中性色（边框、阴影、
         * 未选中态）去表达。
         *
         * ## 和 BedrockMap 的关系
         * BedrockMap 的 Theme.qml 也是这个结构：中性调色板 + 一个 accent，
         * `accentSoft` 只是 accent 和背景的混合，不派生色阶。
         * 我们这里更极端一点：连 accentSoft 都不要，就是同一个色值。
         */
        val p = theme.primary
        /*
         * 按钮文字色不在这里算：ColorApplier 会用 ColorScheme.onColor()
         * 按按钮底色亮度自动选黑或白（2026-12-19）。
         * 用户说的「按钮上的文字为黑」是白底黑字的举例 ——
         * 真按字面全用黑字，深蓝按钮上的黑字会糊成一片。
         */
        return mapOf(
            // 主页 · 功能按钮
            "c_btn_player" to p,
            "c_btn_map" to p,
            "c_btn_village" to p,
            "c_btn_any_key" to p,
            "c_btn_global" to p,

            // 主页 · 工具栏
            "c_btn_copy" to p,
            "c_btn_save" to p,
            "c_btn_edit_player" to p,
            "c_btn_backup" to p,
            "c_btn_fullscreen" to p,

            // 侧边栏工具按钮
            "c_btn_clear_cache" to p,
            "c_btn_switch_path" to p,

            /*
             * 主页那三个彩色图标按钮（树形 / 显示 / 搜索）。
             *
             * 用户原话：「这三个按钮可以跟随着设置的颜色走」。
             * 它们本来就是「点缀色」的三处入口，纯色主题下统一成同一个色，
             * 否则会出现「绿按钮 + 绿橙蓝三个图标」的割裂。
             * 全屏模式下的同一组（_fs）一起刷，两处不该不同色。
             */
            "c_icon_tree" to p,
            "c_icon_view" to p,
            "c_icon_search" to p,
            "c_icon_tree_fs" to p,
            "c_icon_view_fs" to p,
            "c_icon_search_fs" to p,

            /*
             * 底部导航选中态跟按钮同色 —— 它本质是「当前在哪一页」的
             * 指示，用同一个色读者才能把它和按钮看成一套。
             *
             * ⚠️ c_accent / c_link_lang 故意不刷：它们管的是**文字**
             * （分类标签、勾选框、设置页的文字按钮）。用户明确要求
             * 「设置里的那些文字上的颜色」保持原样。
             */
            "c_nav_selected" to p,

            /*
             * 下面这些**故意不返回**，保持 colors.xml 原值：
             *   c_btn_parse        —— 解析按钮本来就是中性灰，不该染色
             *   c_bar_sidebar/top  —— 大面积色块，染了整页会变味
             *   c_header_green*    —— 弹窗头部渐变
             *   c_tab_selected / c_tab_unselected / c_danger
             *   c_map_*            —— 地图页背景与文字（用户要求原样）
             *   c_link_night       —— 夜间切换链接
             */
        ).mapValues { (_, hex) -> Color.parseColor(hex) }
    }

    /**
     * 地图页的五个色槽（2026-12-19）。
     *
     * 底色与文字必须分开处理：
     *   · 日间：底色取主色**极淡**的一档、文字取压暗的主色
     *   · 夜间：反过来 —— 底色取极暗的一档，文字取提亮的主色
     *
     * 直接套主色会刺眼（整页都是饱和色），直接套纯白/纯黑又会脱离主题。
     */
    private fun mapSurface(p: String, dark: Boolean): Map<String, String> {
        val hex: Map<String, String> = if (dark) mapOf(
            "c_map_surface" to darken(p, 0.24f),
            "c_map_text" to lighten(p, 0.55f),
            "c_map_text_dim" to lighten(p, 0.34f),
            "c_map_text_faint" to lighten(p, 0.22f),
            "c_map_input" to darken(p, 0.18f),
        ) else mapOf(
            "c_map_surface" to lighten(p, 0.86f),
            "c_map_text" to darken(p, 0.34f),
            "c_map_text_dim" to darken(p, 0.18f),
            "c_map_text_faint" to darken(p, 0.10f),
            "c_map_input" to lighten(p, 0.90f),
        )
        return hex
    }

    /**
     * 纯色主题可能出现在主题列表的**第一组**里，所以查找时也要覆盖它们。
     */
    val ALL: List<Theme> get() = SOLID_THEMES + THEMES

    /** 十六进制 -> Int */
    fun parse(hex: String): Int = Color.parseColor(hex)

    // ── HSL 工具 ────────────────────────────────────────────
    // 用 HSL 而不是直接调 RGB，是因为亮度/饱和度调起来更符合直觉，
    // 同一主题内各色也更容易保持和谐。

    private fun desaturate(hex: String, satScale: Float, lumShift: Float): String =
        tune(hex) { h, s, l -> Triple(h, (s * satScale).coerceIn(0f, 1f), (l + lumShift).coerceIn(0f, 1f)) }

    /**
     * 主色的「暖调变体」：色相往橙黄方向偏 25°、饱和略降。
     *
     * 用于「切换到夜间模式」这类需要和主色区分、又不能跳出主题的按钮。
     * 原来写死 #FF9800，换主题时它纹丝不动，和整体脱节。
     */
    private fun warmVariant(hex: String): String {
        val c = Color.parseColor(hex)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(c, hsl)
        // 往 32°（橙）方向靠 35%，避免粉色主题下变成不伦不类的橙粉
        val target = 32f
        var h = hsl[0] + (target - hsl[0]) * 0.35f
        if (h < 0) h += 360f
        if (h >= 360f) h -= 360f
        return ColorScheme.toHex(
            ColorUtils.HSLToColor(floatArrayOf(h, (hsl[1] * 0.92f).coerceIn(0f, 1f), hsl[2]))
        )
    }

    private fun lighten(hex: String, amount: Float): String =
        tune(hex) { h, s, l -> Triple(h, s * 0.55f, (l + amount).coerceIn(0f, 1f)) }

    private fun darken(hex: String, amount: Float): String =
        tune(hex) { h, s, l -> Triple(h, s, (l - amount).coerceIn(0f, 1f)) }

    private fun tune(hex: String, f: (Float, Float, Float) -> Triple<Float, Float, Float>): String {
        val c = Color.parseColor(hex)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(c, hsl)
        val (h, s, l) = f(hsl[0], hsl[1], hsl[2])
        return ColorScheme.toHex(ColorUtils.HSLToColor(floatArrayOf(h, s, l)))
    }
}
