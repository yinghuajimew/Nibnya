package yhjmew.nibnya.editor.dialogs

import yhjmew.nibnya.util.FontAlertDialog
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.MainActivity
import yhjmew.nibnya.R
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.ui.ButtonStyles

/**
 * 全局统一的「错误 / 日志」弹窗。
 *
 * ```
 * ┌────────────────────────────────┐
 * │  错误                           │
 * │  ┌──────────────────────────┐  │
 * │  │ 详细日志（等宽、可滚动、   │  │  ← 长按可选中复制
 * │  │ 长按可选中复制）           │  │
 * │  └──────────────────────────┘  │
 * │        [导出] [尝试修复] [复制] [取消]
 * └────────────────────────────────┘
 * ```
 *
 * ## 为什么自绘按钮栏，而不是用 AlertDialog 的三个按钮位
 * 1. **按钮顺序**：平台的左→右顺序是 `NEGATIVE / NEUTRAL / POSITIVE`
 *    （ICS 之后固定如此），想精确表达「导出永远在最左」很别扭；
 * 2. **数量**：存档损坏时需要「导出 + 尝试修复 + 复制 + 取消」共 4 个，
 *    平台只给 3 个位。
 * 自绘后顺序与数量都由我们说了算。
 *
 * ## 顺序约定（用户明确要求）
 * - `导出` **永远在最左**：日志可能很长、剪贴板塞不下，所以要有个稳当的落盘出口；
 * - `尝试修复`（仅存档损坏时出现）紧挨在导出**右边**；
 * - 然后是 `复制`、`取消`。
 *
 * @param title      标题（如「错误」「数据库损坏」）
 * @param detail     中间展示的详细日志；为空时显示「未知」
 * @param actionText 可选的动作按钮文案（如「尝试修复」）
 * @param onAction   动作按钮回调；[actionText] 与 [onAction] 都非空才显示该按钮
 * @param cancelText 取消按钮文案，默认「取消」
 * @param onCancel   取消按钮回调
 * @param cancelable 是否允许点外部/返回键关闭，默认 true
 *                   （数据库损坏这类必须让用户明确选择的场景传 false）
 */
fun MainActivity.showLogDialog(
    title: String,
    detail: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    cancelText: String? = null,
    onCancel: (() -> Unit)? = null,
    cancelable: Boolean = true,
    titleTrailing: View? = null,
    onContentTextView: ((TextView) -> Unit)? = null,
    /**
     * 打开后是否滚到最底部。
     *
     * 日志「越往下越新」，默认滚到底。但用户切到「仅应用」/「仅系统」时
     * 只想要那一部分的开头，自动滚到底反而要往上翻（2026-12-01 用户要求）。
     */
    scrollToBottom: Boolean = true,
    /** 拿到一个「滚到顶/底」的控制器，用于切换来源后重新定位。 */
    onScrollControllerReady: ((scrollTo: (Boolean) -> Unit) -> Unit)? = null,
    /**
     * 拿到正文 TextView 与它所在的 ScrollView，供调用方做「搜索定位」。
     *
     * 传出去而不是在内部实现搜索：搜索的 UI（输入框、上一条/下一条按钮）
     * 属于调用方那一屏，塞进这个通用弹窗会让它变成日志专用组件。
     */
    onTextViewReady: ((TextView, android.widget.ScrollView) -> Unit)? = null,
    /**
     * 拿到一条**空的可显隐按钮栏**（默认 GONE），供调用方塞自己的按钮。
     *
     * 底栏 [addButton] 的按钮点了会关窗，而搜索的「上一条 / 下一条」
     * 需要反复点、不关窗，所以要另起一行。
     */
    onExtraBarReady: ((LinearLayout) -> Unit)? = null,
) {
    val body = detail.ifBlank { getString(R.string.label_sub_unknown) }

    // 等宽字体 + 可选中：日志/堆栈对齐好看，且长按能选中复制
    val tv = TextView(this).apply {
        text = body
        typeface = Typeface.MONOSPACE
        textSize = 12f
        setPadding(40, 32, 40, 32)
        setTextIsSelectable(true)
    }

    onContentTextView?.invoke(tv)

    // 高度最多占屏幕一半：日志再长也不会把底部按钮挤出屏幕
    val scroll = object : ScrollView(this) {
        override fun onMeasure(w: Int, h: Int) {
            val cap = (resources.displayMetrics.heightPixels * 0.5f).toInt()
            val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val hs = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
            super.onMeasure(ws, hs)
        }
    }.apply { addView(tv) }

    lateinit var dialog: AlertDialog

    // ---- 自绘按钮栏：从左到右 = 导出 / 尝试修复 / 复制 / 取消 ----
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(16, 0, 16, 12)
    }
    /*
     * 附加按钮栏（2026-12-02）：给搜索的「上一条 / 下一条」用。
     *
     * 默认 GONE —— 没有搜索时它不该占任何空间。
     */
    val extraBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(16, 0, 16, 0)
        visibility = View.GONE
    }

    fun addButton(label: String, onClick: () -> Unit) {
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setOnClickListener {
                dialog.dismiss()
                onClick()
            }
            /*
             * 第三方主题会把 borderlessButtonStyle 改成胶囊，4dp 的内边距
             * 会让文字贴边。这里统一给足左右间距（2026-12-01）。
             */
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, paddingTop, pad, paddingBottom)
            // 用户开了「强制简洁样式」时，套回透明无背景
            if (ButtonStyles.isForcePlain(this@showLogDialog)) {
                ButtonStyles.apply(this, ButtonStyles.KIND_PLAIN)
            }
            bar.addView(this)
        }
    }

    /*
     * 最左：保存（导出 / 复制二选一）。
     *
     * 2026-11-29 合并：原先这里是「导出」「复制」两个独立按钮。
     * 用户明确要求合成一个，点开再选，底栏也就腾出一个位置。
     *
     * ⚠️ 这里传的是弹窗**当前显示的内容**（body），而不是重新从
     * AppLogger 取 —— 弹窗里可能正显示某一天的日志或某个级别过滤后的
     * 结果，用户点「保存」时想存的就是眼前这份。
     */
    /*
     * 2026-12-28：这里原来是 R.string.btn_save（"保存修改"）——
     * 在日志语境里意思不对（不是保存修改，是导出日志）。
     * 换成专用文案 "导出日志" / "Export logs"。
     */
    addButton(getString(R.string.btn_export_logs)) { showSaveLogsDialog(logsProvider = { body }) }
    // 右边：仅「存档损坏」这类需要引导用户动作时才出现
    if (actionText != null && onAction != null) {
        addButton(actionText) { onAction() }
    }
    addButton(cancelText ?: getString(R.string.btn_cancel)) { onCancel?.invoke() }

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // 标题栏右侧要挂下拉时，不能用 setTitle —— 平台的标题栏塞不下自定义 View，
        // 只能自己画一行：标题占满剩余宽度，下拉靠右。
        if (titleTrailing != null) {
            val density = resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val row = LinearLayout(this@showLogDialog).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(20), dp(12), dp(2))
            }
            val titleTv = TextView(this@showLogDialog).apply {
                text = title
                textSize = 20f
            }
            row.addView(titleTv, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(titleTrailing, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        addView(extraBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    val builder = FontAlertDialog.DlgBuilder(this).setView(root)
    if (titleTrailing == null) builder.setTitle(title)
    dialog = builder.create()
    dialog.setCancelable(cancelable)

    /*
     * 打开后滚到最底部（2026-11-29）。
     *
     * 日志是「越往下越新」，用户打开弹窗要看的永远是最后几行。
     * 不滚的话每次都得自己往上/往下翻 —— 长日志尤其烦。
     *
     * 用 post 而不是直接 fullScroll：show() 返回时布局还没测量完，
     * 此时 scrollView 的内容高度是 0，fullScroll 会静默无效。
     *
     * 只在打开时滚一次。用户之后手动往上翻，不会被拽回底部。
     */
    dialog.setOnShowListener {
        if (scrollToBottom) {
            scrollToBottomNow(scroll)
        }
    }

    /*
     * 把滚动器交给调用方，让「切换来源」时能按新来源重新决定要不要滚。
     *
     * 只能在 setOnShowListener 里用 —— show() 之前 scroll 还没有内容高度。
     */
    onScrollControllerReady?.invoke { shouldBottom ->
        /*
         * 切换来源 / 级别 / 日期后重新定位。
         *
         * ⚠️ 不能用 fullScroll()（2026-12-01 第二次修）。
         *
         * `ScrollView.fullScroll()` 内部依赖 `findFocus()`：
         * 它先找当前聚焦的子 View，找不到就**直接 return，什么都不做**。
         * 而日志的 TextView 虽然 `setTextIsSelectable(true)` 让它「可聚焦」，
         * 但调用这一刻它未必持有焦点 —— 于是滚不滚成了碰运气，
         * 表现就是「切到仅系统能滚、切到仅应用内不动」。
         *
         * 改成直接 scrollTo(y)，不依赖任何焦点状态。
         */
        if (shouldBottom) scrollToBottomNow(scroll)
        else scroll.smoothScrollTo(0, 0)
    }

    onTextViewReady?.invoke(tv, scroll)
    onExtraBarReady?.invoke(extraBar)

    dialog.show()
}

/**
 * 把 ScrollView 滚到**真正的**最底部。
 *
 * ## 为什么不用 ScrollView.fullScroll(View.FOCUS_DOWN)
 * 它内部是「找聚焦的子 View → 把那个 View 滚进视野」。
 * 没有聚焦的子 View 时它直接返回，**什么都不做**。
 *
 * 日志的 TextView 是可聚焦的（`setTextIsSelectable`），但调用时未必持有焦点，
 * 所以 fullScroll 时灵时不灵。
 *
 * ## 为什么 postOnAnimation
 * 调用方通常刚改过 `tv.text`，本帧的 measure/layout 还没跑。
 * `post` 排在本帧布局**之前**，算出来的高度是旧的。
 * `postOnAnimation` 排在下一次帧回调，此时高度已更新。
 */
private fun scrollToBottomNow(scroll: android.widget.ScrollView) {
    /*
     * 滚到底，并且「确认真的到底了」。
     *
     * ## 为什么要两步
     * 调用方一般都刚改过 `tv.text`。此时：
     *   1. 本帧的 measure/layout 还没跑 → 内容高度是旧的
     *   2. 文本较长时，Layout 计算可能横跨两帧
     *
     * 只等一次 `postOnAnimation` 在多数情况下够，但长日志偶尔会差一点点。
     * 所以再补一次校验：如果滚完后发现没到底（高度还在变），再滚一次。
     * 两次是上限 —— 无限重试会在用户手动上翻时把人拽回去。
     */
    fun doScroll(attempt: Int) {
        scroll.postOnAnimation {
            val child = scroll.getChildAt(0) ?: return@postOnAnimation
            val target = child.height - scroll.height
            val want = if (target > 0) target else 0
            scroll.scrollTo(0, want)

            // 校验：滚完还差得多（>2px）说明布局又变了，补一次
            if (attempt < 2 && scroll.scrollY < want - 2) {
                doScroll(attempt + 1)
            }
        }
    }
    doScroll(0)
}

/**
 * 「保存日志」二选一弹窗。
 *
 * ```
 * ┌──────────────┐
 * │  保存日志     │
 * │  导出到文件   │
 * │  复制到剪贴板 │
 * └──────────────┘
 * ```
 *
 * 2026-11-29 由原来的「导出」「复制」两个按钮合并而来。
 *
 * @param logsProvider 取要保存的正文。**必须是 lambda**：
 *       日志页弹窗里用户可能正切着级别/日期，保存的应当是**当时**那份内容，
 *       而不是构造弹窗时的那份。
 */
fun MainActivity.showSaveLogsDialog(logsProvider: () -> String) {
    FontAlertDialog.DlgBuilder(this)
        .setTitle(getString(R.string.title_save_logs))
        .setItems(
            arrayOf(
                getString(R.string.dialog_save_to_file),
                getString(R.string.dialog_copy_to_clipboard),
            )
        ) { d, which ->
            d.dismiss()
            val text = logsProvider()
            when (which) {
                0 -> exportLogsToFile()
                else -> copyToClipboard(getString(R.string.title_logs), text)
            }
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

/**
 * 导出日志到文件。
 * 与调试菜单「💾 导出日志到文件」**完全同一条路径**（都走 [AppLogger.exportToFile]，
 * 落盘在 `Download/Nibnya/Crash_Logs/`），提示文案也一致。
 */
internal fun MainActivity.exportLogsToFile() {
    val file = AppLogger.exportToFile()
    if (file != null) {
        toast(getString(R.string.toast_logs_exported, file.absolutePath))
    } else {
        toast(getString(R.string.msg_no_logs_to_export))
    }
}

/** 复制文本到系统剪贴板（统一入口，顺带给出 toast 反馈） */
internal fun MainActivity.copyToClipboard(label: String, text: String) {
    if (text.isBlank()) {
        toast(getString(R.string.msg_no_logs_to_copy))
        return
    }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newPlainText(label, text))
    toast(getString(R.string.toast_copied))
}
