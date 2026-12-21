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

    /** 当前颜色（去掉 alpha，纯色主题不用透明度）。 */
    private var color: Int = initial and 0xFFFFFF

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
    private fun buildPreview(body: LinearLayout) {
        val wrap = android.widget.FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        // 底层：纯 View，背景百分之百是我们画的
        val fill = View(ctx).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72),
            )
        }
        wrap.addView(fill)

        // 上层：只负责文字，背景永远透明
        val label = TextView(ctx).apply {
            text = ctx.getString(R.string.color_preview_sample)
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72),
            )
        }
        wrap.addView(label)

        body.addView(wrap)

        previewPaints.add { c ->
            fill.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(c)
            }
            // 文字色按底色亮度选黑/白 —— 和真实按钮的 ColorScheme.onColor 一致
            label.setTextColor(ColorScheme.onColor(c))
            fill.invalidate()
            label.invalidate()
        }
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
                color = Color.HSVToColor(hsv) and 0xFFFFFF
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
        val v = c and 0xFFFFFF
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
                val on = (presets[i] and 0xFFFFFF) == color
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
