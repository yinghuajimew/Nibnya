package yhjmew.nibnya.util

/**
 * 让弹窗自动套用字体（U7，2026-12-07）。
 *
 * ## 问题
 * LayoutInflater.Factory 只拦 Activity 的 inflater。
 * AlertDialog 用它自己 Context 的 inflater，Factory 管不到 ——
 * 弹窗里全是系统字体，主界面却已经换了。
 *
 * ## 为什么不用 View.OnAttachStateChangeListener
 * 试过，但这个项目的 Kotlin 编译器解析不出它的两个回调
 * （和 LayoutInflater.Factory2 是同一类问题），编译期直接报
 * 「overrides nothing」。所以改用 show 之后直接扫一遍。
 */
object FontDialogHook {

    fun attach(dialog: android.app.Dialog?) {
        val d = dialog ?: return
        try {
            val ctx = d.context
            if (!AppFont.isActive(ctx)) return

            val decor = d.window?.decorView ?: return
            AppFont.applyToTree(decor)

            /*
             * 弹窗里的 ListView 在滚动时**新建**行（getView 每次 inflate），
             * 那些行不在上面那次遍历的范围内 —— 于是滚着滚着字体就变回
             * 系统字体了。
             *
             * 用 OnGlobalLayout 兜：ListView 每次布局完（新行已建好）
             * 就再扫一次它自己。开销很小，只在用户真的换过字体时才跑。
             */
            decorateListViews(decor)
        } catch (_: Throwable) {
            // 字体不该影响任何功能
        }
    }

    /** 递归找出所有 ListView，给它们挂「布局完就套字体」的监听。 */
    private fun decorateListViews(root: android.view.View?) {
        val v = root ?: return

        if (v is android.widget.ListView) {
            try {
                v.viewTreeObserver.addOnGlobalLayoutListener {
                    try {
                        for (i in 0 until v.childCount) {
                            AppFont.applyToTree(v.getChildAt(i))
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
            return
        }

        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) decorateListViews(v.getChildAt(i))
        }
    }
}
