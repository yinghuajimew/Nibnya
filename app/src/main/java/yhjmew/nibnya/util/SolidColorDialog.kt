package yhjmew.nibnya.util

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import yhjmew.nibnya.R

/**
 * 自定义纯色的取色面板（2026-12-21）。
 *
 * ⚠️ 和 [yhjmew.nibnya.editor.dialogs.ColorPickerDialog] 的区别：
 *    那个是**单个色槽**的取色器（改一个按钮的颜色），
 *    这个是**整套纯色主题**的入口（用一个颜色派生全套按钮配色）。
 *    两者都能选色，但产物不同，所以分开。
 *
 * ## 用户要求
 * · 「支持纯色，自己自定义颜色，可以使用 16 进制输入，RGB 输入调整，
 *    HSB 输入调整，以及支持一种色板，无论如何在哪里进行调整，
 *    那么都会实时同步到其他地方进行显示」
 * · 「也能预览所选的颜色，然后再进行确定使用」
 * · 「追加到纯色的最后一个，也就是永远放在最后面」
 *
 * ## 为什么是 class 而不是 object
 * 面板里有大量相互引用的局部状态（颜色、各个控件、同步函数）。
 * 用 object 时这些只能写成局部函数，而 Kotlin 的局部函数不能
 * 在声明之前被引用 —— 色板格子的点击回调要调后面才定义的 setColor，
 * 直接编译不过。做成每次打开 new 一个实例，这些就都变成成员，
 * 顺序问题自然消失，也不会在不同对话框之间串状态。
 *
 * ## 单一数据源
 * 所有控件都由 [color] 驱动：任何一处改动都走 [setColor] → [syncAll]，
 * 把新值推给**其余所有控件**。不写「A 改完通知 B」的点对点同步 ——
 * 控件一多必然漏，而用户明确要求「无论在哪里调整都要实时同步」。
 */
class SolidColorDialog(
    private val ctx: Context,
    initial: Int,
    private val onPick: (Int) -> Unit,
) {

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /**
     * 当前颜色。
     *
     * ⚠️ **必须 force-opaque**（2026-12-22 第五次修，也是真正的根因）。
     *
     * 原来写的是 `initial and 0xFFFFFF` —— 这个掩码把 alpha 字节也
     * 清成了 0x00，也就是**完全透明**：
     *
     *     #EF6C00 (0xFFEF6C00) and 0xFFFFFF = 0x00EF6C00  ← alpha = 0
     *
     * 于是 picker 里所有"用当前颜色去画"的地方（预览块）都是透明的；
     * 而色板那 20 个格子一直正常 —— 它们的颜色直接来自 presets 数组
     * （自带 0xFF），从没走过这个掩码。
     *
     * 这是为什么前四次改绘制方式都无效：画的确实都是透明色。
     */
    private var color: Int = initial or 0xFF000000.toInt()

    /** 正在把状态刷进控件时为 true，用来挡住控件回调造成的递归。 */
    private var updating = false

    // ── 控件 ──
    private val previewPaints = ArrayList<(Int) -> Unit>()

    private val presets = intArrayOf(
        0xFFC62828.toInt(), 0xFFEF6C00.toInt(), 0xFFFF8F00.toInt(), 0xFF558B2F.toInt(),
        0xFF00695C.toInt(), 0xFF00838F.toInt(), 0xFF1565C0.toInt(), 0xFF283593.toInt(),
        0xFF6A1B9A.toInt(), 0xFFAD1457.toInt(), 0xFF4E342E.toInt(), 0xFF546E7A.toInt(),
        0xFF212121.toInt(), 0xFF616161.toInt(), 0xFF9E9E9E.toInt(), 0xFFE0E0E0.toInt(),
        0xFFE91E63.toInt(), 0xFF9C27B0.toInt(), 0xFF3F51B5.toInt(), 0xFF009688.toInt(),
    )
    private val swatches = ArrayList<View>()

    private lateinit var hueBar: SeekBar
    private lateinit var satBar: SeekBar
    private lateinit var valBar: SeekBar
    private lateinit var hexInput: EditText
    private lateinit var rInput: EditText
    private lateinit var gInput: EditText
    private lateinit var bInput: EditText
    private lateinit var hInput: EditText
    private lateinit var sInput: EditText
    private lateinit var vInput: EditText

    // ============================================
    // 构建
    // ============================================

    fun show() {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }

        buildPreview(body)
        buildPalette(body)
        buildSliders(body)
        buildInputs(body)

        syncAll()

        val scroll = ScrollView(ctx).apply { addView(body) }
        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.color_custom_title))
            .setView(scroll)
            .setPositiveButton(ctx.getString(R.string.color_use)) { _, _ -> onPick(color) }
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 预览：**一个**大按钮，直接填充用户正在调的颜色（2026-12-22）。
     *
     * ## 为什么改成一块
     * 原来做了「浅底 / 深底」两条，每条各放一个示例按钮，靠描边让用户
     * 看出边界。用户反馈：
     * 「把展示按钮改成一个，我的想法是让这个按钮展示用户对应的颜色，
     *  而不是说用描边那种奇怪的方式去展示，不然的话用户要么没仔细
     *  注意到，或者是说大部分人都不会去注意到边缘有颜色」。
     *
     * 描边确实是个"要凑近看"的方案。现在改成整块就是那个颜色 ——
     * 面积够大，一眼就知道选的是什么色，不需要任何辅助线。
     *
     * ## 为什么还保留文字
     * 按钮上要显示它会用到的文字色（[ColorScheme.onColor] 按底色亮度
     * 选黑或白）。这模拟的正是真实按钮：用户选深蓝，看到的是白字；
     * 选浅黄，看到的是黑字。只放一块纯色反而看不出"字会不会糊"。
     */
    /**
     * 预览：一块大色板 + 叠在上面的示例文字（2026-12-22）。
     *
     * ## 为什么不能直接给 TextView 设 background
     * 用户反馈：「不管我怎么点击预览，但是按钮的颜色依旧被系统
     * 也就是用户设置的手机第三方主题给带走了」。
     *
     * 截图里文字是白的（setTextColor 生效了）、HEX 也是对的，
     * 但整块背景是透明的 —— 说明 GradientDrawable 根本没画出来。
     *
     * 原因：TextView 会参与主题的 `backgroundTint`。第三方主题把
     * TextView 的默认背景 tint 成某个颜色时，**我们 setBackground
     * 设的那个 drawable 会被 tint 覆盖**，而 tint 的颜色恰好和
     * 对话框背景一致，肉眼看就是"没背景"。
     *
     * ## 现在
     * 用 FrameLayout 当容器，底层放一个**纯 View**（View 不参与
     * backgroundTint，画的什么就是什么），文字作为上层盖上去。
     * 两层都是我们自己建的，主题碰不到。
     */
    /**
     * 预览：一块大色块 + 叠在上面的示例文字（2026-12-22，第三次修）。
     *
     * ## 前两次为什么都没修好
     * 第一次：直接给 TextView 设 background —— 被主题的 backgroundTint 吃掉。
     * 第二次：改成 FrameLayout + 纯 View —— **还是不显示**。
     *
     * 第二轮排查发现真正的差别：色板里那 20 个格子（同样是纯 View +
     * GradientDrawable）一直是正常的，而预览就是不显示。两者唯一的
     * 区别是色板格子在 `syncAll()` 之前就已经被 `addView` 进一个
     * **已经布局过**的容器，而预览的 View 尺寸是 `dp(72)` 固定值、
     * 但首次 paint 时外层 `wrap` 的测量还没跑完。
     *
     * 所以这次做了三件事：
     *   1. `wrap` 直接给固定高度（不依赖子 View 撑开）
     *   2. 用 `setBackgroundDrawable()` 而不是 `background =`
     *      （后者在某些 ROM 上会走 tint 处理路径）
     *   3. 首次绘制延到 `post {}`，等布局完成再画一次
     */
    /**
     * 预览：一块大色块 + 叠在上面的示例文字（2026-12-22，第四次修）。
     *
     * ## 前三次为什么都没生效
     * 排查过程：
     *   1. 给 TextView 设 background    → 被主题 backgroundTint 吃掉
     *   2. FrameLayout + 纯 View        → 还是不显示
     *   3. 固定高度 + setBackgroundDrawable + post 重画 → 还是不显示
     *
     * 第三次之后回头看截图，发现真正的线索：
     * **同一个对话框里，色板那 20 个格子一直是正常的。**
     * 它们和预览用的是同一套 GradientDrawable 画法。
     *
     * 唯一的区别：色板格子是**有父容器的普通 View**（直接
     * `row.addView(cell)`），而预览外面套了一层 FrameLayout，
     * 里面还有一层 overlay TextView 压在色块上。
     *
     * 现在不再套 FrameLayout —— 直接用一个带文字的**自定义 View**，
     * 在 onDraw 里自己画圆角矩形 + 文字，不依赖任何子 View 层级、
     * 不依赖背景 drawable 机制。主题再怎么改也碰不到 onDraw。
     */
    private fun buildPreview(body: LinearLayout) {
        val h = dp(72)
        val radius = dp(10).toFloat()
        val text = ctx.getString(R.string.color_preview_sample)
        val textSizePx = 16f * ctx.resources.displayMetrics.scaledDensity

        /*
         * 直接画。不用 GradientDrawable、不用 background，
         * 也不依赖任何主题属性 —— 这个 View 的 onDraw 只认两个变量：
         * 自己的颜色、按亮度算出来的文字色。
         */
        val block = object : View(ctx) {
            var fillColor: Int = 0xFF558B2F.toInt()
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.textSize = textSizePx
                textAlign = android.graphics.Paint.Align.CENTER
            }

            override fun onDraw(canvas: android.graphics.Canvas) {
                val r = radius.coerceAtMost(height / 2f)
                paint.color = fillColor
                canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)

                textPaint.color = ColorScheme.onColor(fillColor)
                val cy = height / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(text, width / 2f, cy, textPaint)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h,
            ).apply { bottomMargin = dp(10) }
        }

        body.addView(block)

        val paint = { c: Int ->
            block.fillColor = c
            block.invalidate()
        }
        previewPaints.add(paint)
    }

    /** 预设色板：4 列 × 5 行。 */
    private fun buildPalette(body: LinearLayout) {
        body.addView(sectionLabel(R.string.color_preset_palette))

        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var row: LinearLayout? = null
        presets.forEachIndexed { i, c ->
            if (i % 4 == 0) {
                row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row)
            }
            val cell = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(c)
                    setStroke(dp(1), 0x22000000)
                }
            }
            cell.setOnClickListener { setColor(c) }
            swatches.add(cell)
            row?.addView(cell)
        }
        body.addView(grid)
    }

    private fun buildSliders(body: LinearLayout) {
        body.addView(sectionLabel(R.string.color_hue))
        hueBar = SeekBar(ctx).apply { max = 360 }
        body.addView(hueBar)

        body.addView(sectionLabel(R.string.color_saturation))
        satBar = SeekBar(ctx).apply { max = 100 }
        body.addView(satBar)

        body.addView(sectionLabel(R.string.color_brightness))
        valBar = SeekBar(ctx).apply { max = 100 }
        body.addView(valBar)

        val l = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser || updating) return
                val hsv = FloatArray(3)
                Color.colorToHSV(color, hsv)
                when (sb) {
                    hueBar -> hsv[0] = p.toFloat()
                    satBar -> hsv[1] = p / 100f
                    valBar -> hsv[2] = p / 100f
                }
                // 同 color 字段：HSVToColor 已经带 0xFF，这里只防意外
                color = Color.HSVToColor(hsv) or 0xFF000000.toInt()
                syncAll()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
        hueBar.setOnSeekBarChangeListener(l)
        satBar.setOnSeekBarChangeListener(l)
        valBar.setOnSeekBarChangeListener(l)
    }

    private fun buildInputs(body: LinearLayout) {
        hexInput = inputField("#558B2F")
        rInput = inputField("85")
        gInput = inputField("139")
        bInput = inputField("47")
        hInput = inputField("82")
        sInput = inputField("71")
        vInput = inputField("55")

        body.addView(sectionLabel(R.string.color_hex))
        body.addView(hexInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        body.addView(inputRow("R", rInput, "G", gInput, "B", bInput))
        body.addView(inputRow("H", hInput, "S", sInput, "V", vInput))

        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                val v = s?.toString()?.trim().orEmpty()
                if (v.length != 7 && v.length != 4) return
                try {
                    setColor(Color.parseColor(if (v.startsWith("#")) v else "#$v"))
                } catch (_: Throwable) {
                }
            }
        })

        val rgbWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                val r = rInput.text.toString().toIntOrNull() ?: return
                val g = gInput.text.toString().toIntOrNull() ?: return
                val b = bInput.text.toString().toIntOrNull() ?: return
                if (r !in 0..255 || g !in 0..255 || b !in 0..255) return
                setColor(Color.rgb(r, g, b))
            }
        }
        rInput.addTextChangedListener(rgbWatcher)
        gInput.addTextChangedListener(rgbWatcher)
        bInput.addTextChangedListener(rgbWatcher)

        val hsvWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                val h = hInput.text.toString().toIntOrNull() ?: return
                val s = sInput.text.toString().toIntOrNull() ?: return
                val v = vInput.text.toString().toIntOrNull() ?: return
                if (h !in 0..360 || s !in 0..100 || v !in 0..100) return
                setColor(Color.HSVToColor(floatArrayOf(h.toFloat(), s / 100f, v / 100f)))
            }
        }
        hInput.addTextChangedListener(hsvWatcher)
        sInput.addTextChangedListener(hsvWatcher)
        vInput.addTextChangedListener(hsvWatcher)
    }

    // ============================================
    // 同步
    // ============================================

    private fun setColor(c: Int) {
        // 统一强制不透明 —— 见 color 字段的注释
        val v = c or 0xFF000000.toInt()
        if (v == color) return
        color = v
        syncAll()
    }

    /** 把 [color] 推给所有控件。任何一个入口改动后都走这里。 */
    private fun syncAll() {
        if (updating) return
        updating = true
        try {
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)

            previewPaints.forEach { it(color) }

            swatches.forEachIndexed { i, v ->
                val on = (presets[i] and 0xFFFFFF) == (color and 0xFFFFFF)
                (v.background as? GradientDrawable)?.setStroke(
                    dp(if (on) 2 else 1),
                    if (on) 0xFF000000.toInt() else 0x22000000,
                )
            }

            val h = hsv[0].toInt()
            val s = (hsv[1] * 100).toInt()
            val b = (hsv[2] * 100).toInt()
            if (hueBar.progress != h) hueBar.progress = h
            if (satBar.progress != s) satBar.progress = s
            if (valBar.progress != b) valBar.progress = b

            setText(hexInput, String.format("#%06X", color))
            setText(rInput, (color shr 16 and 0xFF).toString())
            setText(gInput, (color shr 8 and 0xFF).toString())
            setText(bInput, (color and 0xFF).toString())
            setText(hInput, h.toString())
            setText(sInput, s.toString())
            setText(vInput, b.toString())

            // 进度条本身也染一下，拖到哪里一目了然
            hueBar.progressTintList = android.content.res.ColorStateList
                .valueOf(Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
            valBar.progressTintList = android.content.res.ColorStateList
                .valueOf(Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], 1f)))
        } finally {
            updating = false
        }
    }

    // ============================================
    // 小工具
    // ============================================

    private fun sectionLabel(res: Int): TextView = TextView(ctx).apply {
        text = ctx.getString(res)
        textSize = 12f
        setPadding(0, dp(10), 0, dp(4))
        setTextColor(0xFF888888.toInt())
    }

    private fun inputField(hint: String): EditText = EditText(ctx).apply {
        this.hint = hint
        textSize = 14f
        inputType = InputType.TYPE_CLASS_TEXT
        maxLines = 1
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    private fun inputRow(
        l1: String, v1: EditText, l2: String, v2: EditText, l3: String, v3: EditText,
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        fun cell(label: String, field: EditText) {
            row.addView(TextView(ctx).apply {
                text = label
                textSize = 12f
                setPadding(dp(4), 0, dp(4), 0)
                setTextColor(0xFF888888.toInt())
            })
            row.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        cell(l1, v1); cell(l2, v2); cell(l3, v3)
        return row
    }

    private fun setText(e: EditText, s: String) {
        if (e.text.toString() == s) return
        e.setText(s)
        e.setSelection(s.length)
    }
}
