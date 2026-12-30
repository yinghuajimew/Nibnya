package yhjmew.nibnya.util

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 两列网格菜单（2026-12-19）。
 *
 * ## 为什么不用 AlertDialog.setItems
 * `setItems` 只能排成**单列**，而且行高固定。区块长按菜单已经有 8 项，
 * 再加就是十几行 —— 一屏放不下、要滚，而每行只有一个短词，
 * 横向空间全浪费。
 *
 * 两列之后同样的项数只占一半高度，一屏就能看全。
 *
 * ## 布局
 * ```
 * ┌─────────┬─────────┐
 * │ 设为传送 │ 设为重生 │
 * ├─────────┼─────────┤
 * │ 复制坐标 │ 复制方块 │
 * └─────────┴─────────┘
 * ```
 * 单元格等宽（`GridLayout.spec(..., 1f)` 权重），文字过长自动换行，
 * 不会把相邻那格挤窄。
 *
 * ## 项数为奇数
 * 最后一格左对齐、右边留空。比强行拉满一行好读 ——
 * 拉满会让最后一项看起来「更重要」。
 */
object GridMenuDialog {

    /**
     * @param activity 用于取主题色和构造控件
     * @param title    标题（通常是「坐标 + 区块」这类上下文信息）
     * @param actions  菜单项；`first` 是显示文字，`second` 是点击回调
     * @param onDismiss 关闭时回调（含取消）
     */
    /**
     * 一个菜单项。
     *
     * @param label   显示文字
     * @param enabled false = 置灰不可点（文字仍显示，让用户知道「有这个功能，
     *                只是当前条件下用不了」，比直接不列出来清楚）
     * @param onClick 点击回调
     */
    data class Item(
        val label: String,
        val enabled: Boolean = true,
        val onClick: () -> Unit,
    )

    fun show(
        activity: Activity,
        title: CharSequence,
        actions: List<Item>,
        onDismiss: (() -> Unit)? = null,
        /**
         * 标题下方的提示文字（2026-12-29）。
         *
         * 结构弹窗用：seedmap 的可靠性标签（很可能 / 有可能 / ±8 方块 /
         * ±24 方块 / Y 不可靠 / 可能在地下……）。一个结构可能有多种提示，
         * 用换行连起来；显示在标题与按钮网格之间、居中。
         */
        hint: CharSequence? = null,
        /**
         * 标题 TextView 的实时引用（2026-12-31）。
         *
         * 标题是自定义视图里的 TextView，dlg.setTitle() 改的是 AlertDialog
         * 自己的标题栏（这里根本没显示）—— 所以异步查到群系/方块信息后
         * 要更新这个 TextView。调用方拿引用后自己 setText。
         */
        onTitleView: ((TextView) -> Unit)? = null,
    ): android.app.AlertDialog? {
        val ctx: Context = activity
        val prefs: SharedPreferences = (activity as? yhjmew.nibnya.MainActivity)?.prefs
            ?: return null
        val slots = ColorSlots.build(ctx)
        val night = ColorScheme.isNight(ctx)
        fun slotColor(key: String, fallback: Int): Int {
            val slot = slots.firstOrNull { it.key == key } ?: return fallback
            return ColorScheme.value(prefs, slot, night)
        }

        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val textColor = slotColor("c_map_text", 0xFF222222.toInt())
        val cellFill = slotColor("c_link_lang", 0xFF2196F3.toInt())

        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        /*
         * 标题放在滚动区外 —— 滚动时它不跟着走，
         * 用户随时知道自己在看哪一格。
         */
        val titleView = TextView(ctx).apply {
            text = title
            textSize = 15f
            setTextColor(textColor)
            setPadding(dp(4), dp(4), dp(4), if (hint.isNullOrBlank()) dp(10) else dp(4))
        }
        root.addView(titleView)
        onTitleView?.invoke(titleView)

        if (!hint.isNullOrBlank()) {
            root.addView(TextView(ctx).apply {
                text = hint
                textSize = 12.5f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(textColor)
                alpha = 0.75f
                setLineSpacing(0f, 1.15f)
                setPadding(dp(8), 0, dp(8), dp(10))
            })
        }

        val grid = GridLayout(ctx).apply {
            columnCount = 2
            useDefaultMargins = false
        }
        val gap = dp(6)
        /*
         * dialog 要等所有格子建完才能 create，而格子需要在点击时关闭它 ——
         * 用一个可变引用打通。
         */
        var dlgRef: android.app.Dialog? = null
        actions.forEachIndexed { index, item ->
            val cell = menuCell(
                ctx, item.label, cellFill, textColor, dp(12),
                enabled = item.enabled,
                dismiss = { dlgRef?.dismiss() },
            ) { item.onClick() }
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % 2, 1f)
                rowSpec = GridLayout.spec(index / 2)
                setMargins(gap / 2, gap / 2, gap / 2, gap / 2)
            })
        }

        /*
         * 滚动区：项数多时不超过屏幕 45%，否则整块跟着对话框顶出屏幕。
         * 用自定义 ScrollView 在 onMeasure 里夹住高度 ——
         * Android 的 ScrollView 没有 maxHeight 属性。
         */
        val maxScroll = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
        val scroller = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(
                    w,
                    MeasureSpec.makeMeasureSpec(maxScroll, MeasureSpec.AT_MOST),
                )
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            isFillViewport = false
        }
        scroller.addView(grid, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(scroller)

        val dlg = FontAlertDialog.DlgBuilder(ctx)
            .setView(root)
            .setNegativeButton(ctx.getString(yhjmew.nibnya.R.string.btn_cancel), null)
            .show()
        dlgRef = dlg

        onDismiss?.let { dlg.setOnDismissListener { it() } }
        return dlg
    }

    /**
     * 一个菜单格。
     *
     * 用 Button 而不是 TextView：Button 自带最小触控区和按下反馈，
     * 手写这两样容易在窄屏上点不中。
     *
     * 背景用圆角实心 —— 不依赖系统按钮背景，
     * 第三方主题 / 「强制简洁按钮样式」下不会变样。
     */
    private fun menuCell(
        ctx: Context,
        label: String,
        fill: Int,
        textColor: Int,
        padding: Int,
        enabled: Boolean,
        /** 点完之后先关掉菜单再执行动作（2026-12-20）。 */
        dismiss: () -> Unit = {},
        onClick: () -> Unit,
    ): Button = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        gravity = Gravity.CENTER
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(padding, padding, padding, padding)
        isEnabled = enabled
        /*
         * 置灰用 alpha 而不是改字色：
         * 改字色要区分日/夜两套，还会跟主题强调色打架；
         * 整格降透明度既保留形状，也一眼看得出「不可用」。
         */
        alpha = if (enabled) 1f else 0.4f
        setTextColor(textColor)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8 * ctx.resources.displayMetrics.density
            setColor(withAlpha(fill, 0x1F))
        }
        /*
         * 点完就关（2026-12-20 修）。
         *
         * 用户反馈：「当我选中了某个实体之后点击这个菜单并不会关闭」。
         * 原来是 `if (enabled) onClick()` —— 只执行动作、不 dismiss，
         * 依赖调用方自己关；而「编辑实体 / 区块详情」这类会弹新界面的
         * 动作根本没机会关，旧菜单就一直压在下面。
         */
        setOnClickListener {
            if (!enabled) return@setOnClickListener
            dismiss()
            onClick()
        }
    }

    /** 给颜色加透明度（0x00..0xFF）。 */
    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha shl 24)
}
