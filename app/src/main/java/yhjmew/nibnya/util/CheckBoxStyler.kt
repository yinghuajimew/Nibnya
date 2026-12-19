package yhjmew.nibnya.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import yhjmew.nibnya.R

/**
 * 复选框 / 单选框的图形（2026-12-19）。
 *
 * ## 为什么要自己做
 * 系统 `CheckBox` / `RadioButton` 的方框和圆圈由**控件主题**画。
 * 用户装了第三方主题、或系统开了「强制简洁按钮样式」时，那层图形
 * 会被整个换掉：颜色不对、形状变成圆角方块、甚至只剩一个空心框。
 * 我们只能改 tint，改不了形状 —— 因为形状不在我们手里。
 *
 * 改成 `setButtonDrawable(...)` 挂自己的 StateListDrawable 之后，
 * 图形完全由我们决定，任何主题下都一样。
 *
 * ## 图形来源
 * Material Symbols（Google，Apache-2.0）的 check_box /
 * check_box_outline_blank / radio_button_checked / radio_button_unchecked。
 * 都是 `res/drawable/ic_check_box*.xml` 那批。
 *
 * ## 颜色
 * 选中态用主题强调色，未选中态用次级文字色 —— 和原来
 * `buttonTintList` 的取色规则一致，所以视觉上没有跳变。
 */
object CheckBoxStyler {

    /**
     * 给一个 CheckBox 换图形。
     *
     * 位置信息：`setButtonDrawable` 之后控件仍然按原生方式排版
     * （图形在左、文字在右、间距用 [CompoundButton] 的 padding 规则），
     * 所以**布局里写的尺寸和间距都不用改**。
     */
    fun apply(cb: CheckBox, accent: Int, dim: Int) {
        val ctx = cb.context
        cb.buttonDrawable = twoState(
            ctx,
            checkedRes = R.drawable.ic_check_box,
            uncheckedRes = R.drawable.ic_check_box_blank,
            checkedColor = accent,
            uncheckedColor = dim,
        )
        // 系统默认图形被替换后，buttonTintList 就失效了；清掉避免残留
        cb.buttonTintList = null
    }

    /** 单选框同一套逻辑，换的是圆形图标。 */
    fun apply(rb: RadioButton, accent: Int, dim: Int) {
        val ctx = rb.context
        rb.buttonDrawable = twoState(
            ctx,
            checkedRes = R.drawable.ic_radio_checked,
            uncheckedRes = R.drawable.ic_radio_unchecked,
            checkedColor = accent,
            uncheckedColor = dim,
        )
        rb.buttonTintList = null
    }

    /**
     * 选中 / 未选中两态的背景。
     *
     * 每个状态各取一份 drawable 副本再染色 —— 同一个 Drawable 实例
     * 挂到多个控件上时只有最后一个能显示（它记着唯一的 callback）。
     */
    private fun twoState(
        ctx: Context,
        checkedRes: Int,
        uncheckedRes: Int,
        checkedColor: Int,
        uncheckedColor: Int,
    ): Drawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_checked),
            tinted(ctx, checkedRes, checkedColor),
        )
        addState(
            intArrayOf(-android.R.attr.state_checked),
            tinted(ctx, uncheckedRes, uncheckedColor),
        )
    }

    private fun tinted(ctx: Context, res: Int, color: Int): Drawable? =
        ContextCompat.getDrawable(ctx, res)?.mutate()?.apply {
            // 24dp 源图缩到实际显示尺寸：CheckBox 的按钮区约 20dp
            val size = (20 * ctx.resources.displayMetrics.density).toInt()
            setBounds(0, 0, size, size)
            setTintList(ColorStateList.valueOf(color))
        }

    /**
     * 扫一遍整棵 View 树，把所有 CheckBox / RadioButton 换成我们的图形。
     *
     * 用于设置对话框这种「布局里散落十几个控件」的场景：
     * 一个个手动调太容易漏，扫一遍最省事。
     */
    fun applyToTree(root: android.view.View, accent: Int, dim: Int) {
        fun walk(v: android.view.View) {
            when (v) {
                is RadioButton -> apply(v, accent, dim)
                is CheckBox -> apply(v, accent, dim)
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
    }
}
