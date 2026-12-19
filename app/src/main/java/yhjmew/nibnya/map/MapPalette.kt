package yhjmew.nibnya.map

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import yhjmew.nibnya.R
import yhjmew.nibnya.util.ColorScheme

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

    /** 主强调色（跟随主题）。 */
    private fun accent(ctx: Context): Int =
        ContextCompat.getColor(ctx, R.color.c_accent)

    /** 链接/次强调色（跟随主题）。 */
    private fun link(ctx: Context): Int =
        ContextCompat.getColor(ctx, R.color.c_link_lang)

    /** 把颜色改成指定透明度（0..255）。 */
    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    /**
     * 按当前主题给地图页控件上色。
     *
     * 由 [MapPageController] 在初始化时调用一次（Activity 重建时会再来一次，
     * 所以改主题后 `recreate()` 就能生效，不需要额外的监听）。
     */
    fun apply(ctx: Context, controller: MapPageController) {
        val accent = accent(ctx)
        val link = link(ctx)

        // ── 1) 抽屉 chip：开关态靠 applyChip 设背景，这里只准备两个 drawable ──
        controller.setChipColors(
            onBg = chipOn(ctx, accent),
            offBg = chipOff(ctx),
        )

        // ── 2) 维度胶囊：淡底 + 边 ──
        controller.setPillBackground(pill(ctx, link))

        // ── 3) 坐标输入框：淡底 + 边 ──
        controller.setInputBackgrounds(input(ctx))

        // ── 4) 浮动按钮：底色跟随表面色 ──
        controller.setFabBackground(fab(ctx))

        // ── 5) 顶栏保存按钮：实心强调色（文字色按亮度取黑/白）──
        controller.setSaveBadgeBackground(saveBadge(ctx, link), ColorScheme.onColor(link))
    }

    /** chip 开启态：强调色 18% 透明度填充。 */
    private fun chipOn(ctx: Context, accent: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14)
            setColor(withAlpha(accent, 0x2E))
        }

    /** chip 关闭态：表面色压暗一点点（浅色主题下是浅灰，深色下是深灰）。 */
    private fun chipOff(ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14)
            setColor(blend(
                ContextCompat.getColor(ctx, R.color.app_surface),
                ContextCompat.getColor(ctx, R.color.app_text_primary),
                0.07f,
            ))
        }

    /** 维度胶囊：链接色 12% 透明度填充 + 25% 的边。 */
    private fun pill(ctx: Context, link: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 15)
            setColor(withAlpha(link, 0x1F))
            setStroke(dpPx(ctx, 1), withAlpha(link, 0x40))
        }

    /** 输入框：表面色略压暗 + 细边。 */
    private fun input(ctx: Context): GradientDrawable {
        val surface = ContextCompat.getColor(ctx, R.color.app_surface)
        val text = ContextCompat.getColor(ctx, R.color.app_text_primary)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 7)
            setColor(blend(surface, text, 0.04f))
            setStroke(dpPx(ctx, 1), blend(surface, text, 0.13f))
        }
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
