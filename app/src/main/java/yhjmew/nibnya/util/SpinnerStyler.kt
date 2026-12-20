package yhjmew.nibnya.util

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import yhjmew.nibnya.R

/**
 * 统一设置页里那些 Spinner 的弹出列表外观（2026-12-20）。
 *
 * ## 修的是什么
 * 用户截图：展开「并发线程数」的下拉框，弹出来一整块**粉色**的圆角面板，
 * 里面只有几行黑字。
 *
 * 那块粉色不是我们画的 —— 它是 `PopupWindow` 的背景，默认取主题里的
 * `android:popupBackground`。在本项目的 AppTheme 里这个值最终跟着
 * `colorAccent`（用户的粉色主题）走，于是整个面板被涂成粉色。
 *
 * ## 怎么修
 * 给每个 Spinner 显式设 `popupBackground`。背景是运行时构造的
 * GradientDrawable，不依赖控件默认样式 —— 和项目里处理
 * 「第三方主题 / 强制简洁按钮样式」的思路一致。
 *
 * ⚠️ **不要**在这里替换 adapter。
 * 曾经想包一层自定义 adapter 来统一文字色，但那样有两个问题：
 *   1. `sp.adapter = ...` 会把当前选中项重置回第 0 项
 *   2. 有些 adapter 是匿名子类，包一层后 `getItem` 的类型对不上
 * 下拉行的文字色改由布局 `item_spinner_dropdown` 负责
 * （已经引用 `@color/app_text_primary`），不需要代码插手。
 */
object SpinnerStyler {

    /**
     * 扫一遍整棵 View 树，把所有 Spinner 的弹出面板改成主题色。
     *
     * 扫整棵树而不是一个个列 id：设置页有 20 个 Spinner，
     * 以后还会加，逐个挂太容易漏。
     */
    fun applyToTree(root: View) {
        fun walk(v: View) {
            if (v is android.widget.Spinner) apply(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
    }

    private fun apply(sp: android.widget.Spinner) {
        val ctx: Context = sp.context

        /*
         * 圆角 8dp 与对话框里其它面板一致；给一圈极淡的边，
         * 免得在浅色对话框上「白底叠白底」看不出边界。
         */
        sp.setPopupBackgroundDrawable(GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * ctx.resources.displayMetrics.density
            setColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.app_surface))
            setStroke(1, 0x14000000)
        })
    }
}
