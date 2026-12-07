package yhjmew.nibnya.util

import android.content.Context
import android.content.DialogInterface
import android.view.View
import android.widget.ListAdapter

/**
 * 自动套用全局字体的 AlertDialog（U7，2026-12-07）。
 *
 * ## 为什么需要它
 * LayoutInflater.Factory 只拦 Activity 的 inflater。
 * AlertDialog 用它自己 Context 的 inflater —— Factory 管不到，
 * 于是弹窗里的标题、按钮、列表项全是系统字体，跟主界面不一致。
 *
 * ## 为什么用包装而不是在 show() 后扫一遍
 * 扫一遍也能做，但需要改动上百处调用点，而且**以后新写的弹窗
 * 一定会忘**（忘了就是同一类 bug 再来一次）。
 * 包一层 Builder 后，只要把 AlertDialog.Builder 换成
 * FontAlertDialog.Builder，新弹窗自动就对了。
 *
 * ## 实现说明
 * 内部用 android.app.AlertDialog.Builder（与项目原有的一致），
 * 替换时只需改类名，参数、链式调用、回调签名全都不用动。
 */
object FontAlertDialog {

    class DlgBuilder(context: Context) {

        private val inner = android.app.AlertDialog.Builder(context)

        /*
         * setOnShowListener / setCanceledOnTouchOutside 是 **Dialog** 的
         * 方法，Builder 上没有。这里先暂存，create() 时再套上去 ——
         * 这样调用方的写法与原来完全一致，不用改。
         */
        private var onShowListener: DialogInterface.OnShowListener? = null
        private var onDismissListener: DialogInterface.OnDismissListener? = null
        private var onCancelListener: DialogInterface.OnCancelListener? = null
        private var canceledOnTouchOutside: Boolean? = null

        // ---------- 标题 / 内容 ----------

        fun setTitle(title: CharSequence?): DlgBuilder = apply { inner.setTitle(title) }
        fun setTitle(title: Int): DlgBuilder = apply { inner.setTitle(title) }
        fun setCustomTitle(view: View): DlgBuilder = apply { inner.setCustomTitle(view) }

        fun setMessage(message: CharSequence?): DlgBuilder = apply { inner.setMessage(message) }
        fun setMessage(message: Int): DlgBuilder = apply { inner.setMessage(message) }

        fun setView(view: View): DlgBuilder = apply { inner.setView(view) }
        fun setIcon(resId: Int): DlgBuilder = apply { inner.setIcon(resId) }

        // ---------- 按钮（Java 接口参数）----------

        fun setPositiveButton(text: CharSequence?, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setPositiveButton(text, l) }

        fun setPositiveButton(text: Int, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setPositiveButton(text, l) }

        fun setNegativeButton(text: CharSequence?, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setNegativeButton(text, l) }

        fun setNegativeButton(text: Int, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setNegativeButton(text, l) }

        fun setNeutralButton(text: CharSequence?, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setNeutralButton(text, l) }

        fun setNeutralButton(text: Int, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setNeutralButton(text, l) }

        // ---------- 按钮（Kotlin 尾随 lambda）----------
        //
        // 项目里大量写法是 `.setPositiveButton(text) { _, _ -> ... }`。
        // 尾随 lambda 要求「最后一个参数是函数类型」，而上面那组是
        // Java 接口 —— 编译器找不到匹配签名，所以必须显式提供。

        fun setPositiveButton(text: CharSequence?, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setPositiveButton(text) { d, w -> f(d, w) } }

        fun setPositiveButton(text: Int, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setPositiveButton(text) { d, w -> f(d, w) } }

        fun setNegativeButton(text: CharSequence?, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setNegativeButton(text) { d, w -> f(d, w) } }

        fun setNegativeButton(text: Int, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setNegativeButton(text) { d, w -> f(d, w) } }

        fun setNeutralButton(text: CharSequence?, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setNeutralButton(text) { d, w -> f(d, w) } }

        fun setNeutralButton(text: Int, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setNeutralButton(text) { d, w -> f(d, w) } }

        // ---------- 列表 ----------

        fun setItems(items: Array<out CharSequence>?, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setItems(items, l) }

        fun setItems(items: Array<out CharSequence>?, f: (DialogInterface, Int) -> Unit): DlgBuilder =
            apply { inner.setItems(items) { d, w -> f(d, w) } }

        fun setSingleChoiceItems(
            items: Array<out CharSequence>?,
            checked: Int,
            l: DialogInterface.OnClickListener?,
        ): DlgBuilder = apply { inner.setSingleChoiceItems(items, checked, l) }

        fun setSingleChoiceItems(
            items: Array<out CharSequence>?,
            checked: Int,
            f: (DialogInterface, Int) -> Unit,
        ): DlgBuilder = apply { inner.setSingleChoiceItems(items, checked) { d, w -> f(d, w) } }

        fun setSingleChoiceItems(
            adapter: ListAdapter?,
            checked: Int,
            l: DialogInterface.OnClickListener?,
        ): DlgBuilder = apply { inner.setSingleChoiceItems(adapter, checked, l) }

        fun setMultiChoiceItems(
            items: Array<out CharSequence>?,
            checked: BooleanArray?,
            l: DialogInterface.OnMultiChoiceClickListener?,
        ): DlgBuilder = apply { inner.setMultiChoiceItems(items, checked, l) }

        fun setMultiChoiceItems(
            items: Array<out CharSequence>?,
            checked: BooleanArray?,
            f: (DialogInterface, Int, Boolean) -> Unit,
        ): DlgBuilder = apply {
            inner.setMultiChoiceItems(items, checked) { d, w, on -> f(d, w, on) }
        }

        fun setAdapter(adapter: ListAdapter?, l: DialogInterface.OnClickListener?): DlgBuilder =
            apply { inner.setAdapter(adapter, l) }

        // ---------- 行为 ----------

        fun setCancelable(cancelable: Boolean): DlgBuilder = apply { inner.setCancelable(cancelable) }

        fun setOnShowListener(l: DialogInterface.OnShowListener?): DlgBuilder =
            apply { onShowListener = l }

        fun setOnShowListener(f: (DialogInterface) -> Unit): DlgBuilder =
            apply { onShowListener = DialogInterface.OnShowListener { d -> f(d) } }

        fun setOnDismissListener(l: DialogInterface.OnDismissListener?): DlgBuilder =
            apply { onDismissListener = l }

        fun setOnDismissListener(f: (DialogInterface) -> Unit): DlgBuilder =
            apply { onDismissListener = DialogInterface.OnDismissListener { d -> f(d) } }

        fun setOnCancelListener(l: DialogInterface.OnCancelListener?): DlgBuilder =
            apply { onCancelListener = l }

        fun setOnCancelListener(f: (DialogInterface) -> Unit): DlgBuilder =
            apply { onCancelListener = DialogInterface.OnCancelListener { d -> f(d) } }

        fun setCanceledOnTouchOutside(cancel: Boolean): DlgBuilder =
            apply { canceledOnTouchOutside = cancel }

        // ---------- 创建 / 显示 ----------

        /**
         * 只创建不显示。
         *
         * 字体在这里就套一遍，show() 时再套一遍：
         *   · create() 后内容已建好，先套能把「已存在」的控件覆盖掉
         *   · show() 前可能又有代码动态加控件（列表 Adapter 等），
         *     所以 OnShowListener 里还要再扫一次
         */
        fun create(): android.app.AlertDialog {
            val d = inner.create()

            onDismissListener?.let { d.setOnDismissListener(it) }
            onCancelListener?.let { d.setOnCancelListener(it) }
            canceledOnTouchOutside?.let { d.setCanceledOnTouchOutside(it) }

            val userShow = onShowListener
            d.setOnShowListener { dialog ->
                userShow?.onShow(dialog)
                /*
                 * OnShowListener 的参数类型是 DialogInterface，
                 * 但实际对象一定是 Dialog —— 强转即可。
                 */
                FontDialogHook.attach(dialog as? android.app.Dialog)
            }

            return d
        }

        fun show(): android.app.AlertDialog {
            val d = create()
            d.show()
            return d
        }
    }
}
