package yhjmew.nibnya.util

import android.app.Dialog

/**
 * 让弹窗自动套用字体（U7，2026-12-07）。
 *
 * ## 问题
 * LayoutInflater.Factory 只拦 Activity 的 inflater。
 * AlertDialog 用它自己 Context 的 inflater，Factory 管不到 ——
 * 弹窗里全是系统字体，主界面却已经换了。
 *
 * ## 为什么不在这里做复杂钩子
 * 试过 View.OnAttachStateChangeListener，但这个项目的 Kotlin
 * 编译器解析不出它的两个回调（和 LayoutInflater.Factory2 是同一类问题），
 * 编译期直接报「overrides nothing」。
 *
 * 现在只用最简单可靠的一条：**显示后立刻扫一遍**。
 * 弹窗的内容在 show() 返回时就已经建好并测量过了，
 * 此时遍历能覆盖到全部控件。
 *
 * 限制：弹窗里之后才动态添加的控件不在覆盖范围内
 * （比如列表 Adapter 懒加载的行）—— 那类需要各自在绑定数据时单独处理。
 */
object FontDialogHook {

    fun attach(dialog: Dialog?) {
        val d = dialog ?: return
        try {
            val ctx = d.context ?: return
            if (!AppFont.isActive(ctx)) return
            val decor = d.window?.decorView ?: return
            AppFont.applyToTree(decor)
        } catch (_: Throwable) {
            // 字体不该影响任何功能
        }
    }
}
