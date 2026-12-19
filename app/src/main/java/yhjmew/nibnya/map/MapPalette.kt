package yhjmew.nibnya.map

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import yhjmew.nibnya.R
import yhjmew.nibnya.util.ColorScheme
import yhjmew.nibnya.util.ColorSlots

/**
 * 地图页控件的配色（2026-12-19）。
 *
 * ## 为什么需要这个
 * 用户原话：「关于第二张图也可以随着被自定义主题控制着颜色」。
 *
 * 地图页的几样东西以前是**写死的**：
 *   · chip 开启底色 `#2E2196F3`（固定蓝）
 *   · 维度胶囊 `#E9F2FC` + 边 `#C6DDF5`（固定浅蓝）
 *   · 坐标输入框 `#FAFAFA`（固定浅灰）
 *   · 浮动按钮 `#F2FFFFFF`（固定白）
 *
 * 换任何主题它们都不变 —— 粉色主题配一片蓝白控件，观感上像是另一套界面。
 *
 * ## 怎么取色
 * 全部由当前**强调色**（`c_accent` 或 `c_link_lang`）派生，保持同一主题内
 * 色调一致。派生规则集中在 [tint] 里，改一处全体跟着变。
 *
 * ## 为什么不用 drawable 里的 @color
 * 那需要为每种状态写死一个色槽，而「开启态底色」本质是
 * 「强调色 + 透明度」。用代码算出来，用户改强调色时它自动跟着走，
 * 不需要再单独提供一个色槽让他调 —— 少一个设置项，多一份一致性。
 */
object MapPalette {

    /**
     * 取某个色槽**当前生效**的颜色。
     *
     * ⚠️ 这里必须走 [ColorScheme.value]，不能 `ContextCompat.getColor`
     * （2026-12-19 修）。
     *
     * `R.color.c_link_lang` 是 colors.xml 里的**默认值**，永远等于
     * 那个固定的蓝 —— 用户换成樱花粉、赛博霓虹，地图页照样一片蓝白。
     * 第一版就是这么写的，用户截图反馈「第二张图」没跟着主题走。
     *
     * 用户的逐项微调也在这个函数后面 —— 改哪一项，这里读到的就是哪一项。
     */
    private fun slotColor(ctx: Context, prefs: android.content.SharedPreferences, key: String): Int {
        val slot = ColorSlots.build(ctx).firstOrNull { it.key == key }
            ?: return ContextCompat.getColor(ctx, R.color.c_accent)
        return ColorScheme.value(prefs, slot, ColorScheme.isNight(ctx))
    }

    /** 主强调色（跟随主题与逐项微调）。 */
    private fun accent(ctx: Context, prefs: android.content.SharedPreferences): Int =
        slotColor(ctx, prefs, "c_accent")

    /** 链接/次强调色（跟随主题与逐项微调）。 */
    private fun link(ctx: Context, prefs: android.content.SharedPreferences): Int =
        slotColor(ctx, prefs, "c_link_lang")

    /** 把颜色改成指定透明度（0..255）。 */
    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    /**
     * 按当前主题给地图页控件上色。
     *
     * 由 [MapPageController] 在初始化时调用一次（Activity 重建时会再来一次，
     * 所以改主题后 `recreate()` 就能生效，不需要额外的监听）。
     */
    fun apply(ctx: Context, prefs: android.content.SharedPreferences, controller: MapPageController) {
        val accent = accent(ctx, prefs)
        val link = link(ctx, prefs)

        /*
         * ── 0) 底色与文字（2026-12-19 新增）──
         *
         * 这几个是「地图页自己的」色槽，用户可以在逐项微调里单独改。
         * 布局里已经把 app_surface / app_text_* 换成 c_map_*，
         * 所以只要按当前值再刷一遍控件，逐项微调就能立刻生效。
         */
        applyMapColors(ctx, prefs, controller)

        // ── 1) 抽屉 chip：开关态靠 applyChip 设背景，这里只准备两个 drawable ──
        controller.setChipColors(
            onBg = chipOn(ctx, accent),
            offBg = chipOff(ctx, slotColor(ctx, prefs, "c_map_surface")),
        )

        // ── 2) 维度胶囊：淡底 + 边 ──
        controller.setPillBackground(pill(ctx, link))

        // ── 3) 坐标输入框：用 c_map_input 色槽（用户可单独改）──
        controller.setInputBackgrounds(
            inputBox(ctx, slotColor(ctx, prefs, "c_map_input"),
                slotColor(ctx, prefs, "c_map_text_faint")),
        )

        // ── 4) 浮动按钮：底色跟随表面色 ──
        controller.setFabBackground(fab(ctx))

        // ── 5) 顶栏保存按钮：实心强调色（文字色按亮度取黑/白）──
        controller.setSaveBadgeBackground(saveBadge(ctx, link), ColorScheme.onColor(link))
    }

    /**
     * 刷地图页的底色与三级文字。
     *
     * 布局已经引用 `@color/c_map_*`，没改过时它们就是资源默认值，
     * 这里再刷一遍不会有副作用；改过之后则以用户值为准。
     */
    private fun applyMapColors(
        ctx: Context,
        prefs: android.content.SharedPreferences,
        controller: MapPageController,
    ) {
        val surface = slotColor(ctx, prefs, "c_map_surface")
        val text = slotColor(ctx, prefs, "c_map_text")
        val dim = slotColor(ctx, prefs, "c_map_text_dim")
        val faint = slotColor(ctx, prefs, "c_map_text_faint")
        val input = slotColor(ctx, prefs, "c_map_input")
        controller.applyMapSurface(surface, text, dim, faint, input)
    }

    /** chip 开启态：强调色 18% 透明度填充。 */
    private fun chipOn(ctx: Context, accent: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14)
            setColor(withAlpha(accent, 0x2E))
        }

    /** chip 关闭态：地图底色压暗一点点（浅色主题下是浅灰，深色下是深灰）。 */
    private fun chipOff(ctx: Context, surface: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14)
            setColor(blend(surface, if (isDark(surface)) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), 0.06f))
        }

    /** 维度胶囊：链接色 12% 透明度填充 + 25% 的边。 */
    private fun pill(ctx: Context, link: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 15)
            setColor(withAlpha(link, 0x1F))
            setStroke(dpPx(ctx, 1), withAlpha(link, 0x40))
        }

    /** 输入框：用色槽给的底色 + 一点边。 */
    private fun inputBox(ctx: Context, fill: Int, border: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 7)
            setColor(fill)
            setStroke(dpPx(ctx, 1), withAlpha(border, 0x55))
        }

    /** 颜色偏暗吗（用来决定「压暗」应该往黑还是往白偏）。 */
    private fun isDark(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000 < 128
    }

    /** 浮动按钮：表面色 95% 不透明（要压得住底下的地形）。 */
    private fun fab(ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(withAlpha(ContextCompat.getColor(ctx, R.color.app_surface), 0xF2))
            setStroke(dpPx(ctx, 1), 0x22000000)
        }

    /** 顶栏保存按钮：实心链接色。 */
    private fun saveBadge(ctx: Context, link: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 15)
            setColor(link)
        }

    /** 两色按比例混合；ratio 是后者占比。 */
    private fun blend(a: Int, b: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val av = (a shr shift) and 0xFF
            val bv = (b shr shift) and 0xFF
            return (av + (bv - av) * r).toInt().coerceIn(0, 255)
        }
        return Color.argb(0xFF, ch(16), ch(8), ch(0))
    }

    /** 描边宽度要整数像素，单独给一个 Int 版本。 */
    private fun dpPx(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()

    private fun dp(ctx: Context, v: Int): Float =
        v * ctx.resources.displayMetrics.density
}
