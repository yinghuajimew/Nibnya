package yhjmew.nibnya.map

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.R
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 跳转坐标对话框（2026-12-20，参考 NaroX 的 Jump to position）。
 *
 * ```
 *    X   [-16]  -531       [+16]
 *    Y   [-16]   320       [+16]
 *    Z   [-16]  -929       [+16]
 *    ☐ 单格增减（每次 ±1）
 *    [下界坐标]  [主世界坐标]
 *    真实坐标：-531, 320, -929
 *    区块坐标：-34, 20, -59
 *    主世界-下界比例：(1:8)
 *    [玩家坐标]      [取消]  [确定]
 * ```
 *
 * ## 2026-12-20 修的三处
 * 1. **预览文本拆成三个 TextView**。原来是一个字符串里的换行，
 *    `strings.xml` 存的是字面换行符，AAPT2 编译时把它压成空格 ——
 *    显示出来就是一整行自动折行，不是三行。
 * 2. **± 圆角的文字会跟着「单格增减」变**。原来 `axisRow` 里写死
 *    `−16`/`+16`，勾选后点击确实只走 1 格（行为对），但按钮上还写着
 *    `−16`（显示没跟上）。
 * 3. **步长下拉**：单层 / 分区。默认「分区」（用户指定）。
 *
 * ## 「单格增减」与步长下拉的关系
 * 各管各的（用户原话）：
 *   · 复选框只决定「± 按钮按 1 还是按当前单位走」
 *   · 下拉决定「当前单位是多少」（单层 = 1，分区 = 16）
 * 两者不互相改写。
 */
object TeleportDialog {

    /** 步长单位。 */
    private const val UNIT_SINGLE = 0
    private const val UNIT_CHUNK = 1

    /**
     * @param initialX   初始 X（一般取视口中心）
     * @param initialY   初始 Y（取玩家高度，取不到就 64）
     * @param initialZ   初始 Z
     * @param playerPos  玩家位置；null 时「玩家坐标」按钮置灰
     * @param onJump     确认回调：(x, y, z)
     */
    fun show(
        activity: Activity,
        initialX: Int,
        initialY: Int,
        initialZ: Int,
        playerPos: Triple<Int, Int, Int>?,
        onJump: (x: Int, y: Int, z: Int) -> Unit,
    ) {
        val ctx = activity
        val dm = ctx.resources.displayMetrics
        fun dp(v: Int): Int = (v * dm.density).toInt()

        /*
         * refresh() 会被输入监听和换算按钮调用，而它依赖后面才创建的
         * 三个预览 TextView。用一个可变引用打通。
         */
        var refresh: () -> Unit = {}

        fun intOf(et: EditText, fallback: Int): Int =
            et.text.toString().trim().toIntOrNull() ?: fallback

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }

        // 三个轴的输入框 + 各自的 ± 圆角（存在 AxisRow 里，好统一改文字）
        val rows = ArrayList<AxisRow>(3)
        val etX = axisRow(ctx, root, "X", initialX, rows)
        val etY = axisRow(ctx, root, "Y", initialY, rows)
        val etZ = axisRow(ctx, root, "Z", initialZ, rows)

        /* ── 单格增减 + 步长下拉（同一行）──
         * 复选框单独一行，下拉靠右 —— 两者各管各的，不做联动。
         */
        val stepRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(2))
        }

        val cbStepOne = android.widget.CheckBox(ctx).apply {
            text = ctx.getString(R.string.teleport_step_single)
            textSize = 13f
        }
        stepRow.addView(cbStepOne, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
        ))

        /*
         * 步长单位下拉。
         *
         * 用 TextView + 点击弹选择框，而不是 Spinner：
         * 项目里 Spinner 的弹层背景被主题涂成粉色（用户反馈过），
         * 这里不需要那种表现。一个两选项的选择框更轻。
         */
        val tvUnit = TextView(ctx).apply {
            textSize = 13f
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setCompoundDrawablePadding(dp(4))
        }
        stepRow.addView(tvUnit)

        root.addView(stepRow)

        // 当前单位：默认「分区」（用户指定）
        var unit = UNIT_CHUNK

        /** 当前实际步长：勾了复选框就走 1，否则按单位。 */
        fun stepSize(): Int = if (cbStepOne.isChecked) 1 else if (unit == UNIT_SINGLE) 1 else 16

        /** 把三个轴的 ± 圆角文字刷新成当前步长。 */
        fun refreshStepperText() {
            val s = stepSize()
            val label = if (s == 1) "1" else "16"
            rows.forEach { r ->
                r.minus.text = "−$label"
                r.plus.text = "+$label"
            }
        }

        fun refreshUnitLabel() {
            tvUnit.text = ctx.getString(
                if (unit == UNIT_SINGLE) R.string.teleport_unit_single
                else R.string.teleport_unit_chunk
            )
            val arrow = androidx.core.content.ContextCompat
                .getDrawable(ctx, R.drawable.ic_arrow_drop_down)?.mutate()?.apply {
                    val px = dp(16)
                    setBounds(0, 0, px, px)
                }
            tvUnit.setCompoundDrawablesRelative(null, null, arrow, null)
        }

        // ± 按钮的动作：每次点击重读 stepSize()，所以改动立刻生效
        rows.forEach { r ->
            r.axis.apply {
                r.minus.setOnClickListener {
                    val v = text.toString().trim().toIntOrNull() ?: 0
                    setText((v - stepSize()).toString())
                }
                r.plus.setOnClickListener {
                    val v = text.toString().trim().toIntOrNull() ?: 0
                    setText((v + stepSize()).toString())
                }
            }
            r.axis.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { refresh() }
            })
        }

        // 勾选 → 立刻把按钮文字切成 ±1（或切回 ±16）
        cbStepOne.setOnCheckedChangeListener { _, _ -> refreshStepperText() }

        // 点下拉 → 弹两个选项
        tvUnit.setOnClickListener {
            val opts = arrayOf(
                ctx.getString(R.string.teleport_unit_single),
                ctx.getString(R.string.teleport_unit_chunk),
            )
            FontAlertDialog.DlgBuilder(ctx)
                .setTitle(R.string.teleport_unit_title)
                .setSingleChoiceItems(opts, unit) { d, w ->
                    unit = w
                    refreshUnitLabel()
                    refreshStepperText()
                    d.dismiss()
                }
                .show()
        }

        /* ── 主世界 / 下界换算 ── */
        val scaleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(2))
        }
        fun scaleBtn(textRes: Int, toNether: Boolean): TextView =
            TextView(ctx).apply {
                text = ctx.getString(textRes)
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener {
                    // 只作用于 X / Z —— Y 没有比例关系
                    val x = intOf(etX, initialX)
                    val z = intOf(etZ, initialZ)
                    etX.setText(if (toNether) (x / 8).toString() else (x * 8).toString())
                    etZ.setText(if (toNether) (z / 8).toString() else (z * 8).toString())
                    refresh()
                }
            }
        val btnNether = scaleBtn(R.string.teleport_to_nether, true)
        val btnOver = scaleBtn(R.string.teleport_to_overworld, false)
        scaleRow.addView(btnNether, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
        ).apply { marginEnd = dp(6) })
        scaleRow.addView(btnOver, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
        ))
        root.addView(scaleRow)

        /* ── 预览：三行独立 TextView（2026-12-20）──
         * 不再用一个字符串塞换行 —— 那条路在 AAPT2 里会被压成空格。
         */
        val tvReal = previewLine(ctx, tvSpacingTop = dp(12))
        val tvChunk = previewLine(ctx)
        val tvScale = previewLine(ctx)
        root.addView(tvReal)
        root.addView(tvChunk)
        root.addView(tvScale)

        refresh = {
            val x = intOf(etX, initialX)
            val y = intOf(etY, initialY)
            val z = intOf(etZ, initialZ)
            tvReal.text = ctx.getString(R.string.teleport_preview_real, x, y, z)
            tvChunk.text = ctx.getString(
                R.string.teleport_preview_chunk,
                Math.floorDiv(x, 16), Math.floorDiv(y, 16), Math.floorDiv(z, 16),
            )
            tvScale.text = ctx.getString(R.string.teleport_preview_scale, 8)
        }

        refreshUnitLabel()
        refreshStepperText()

        val scroll = ScrollView(ctx).apply {
            addView(root)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (dm.heightPixels * 0.62f).toInt(),
            )
        }

        val dlg = FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.teleport_title))
            .setView(scroll)
            .setPositiveButton(ctx.getString(R.string.btn_ok)) { _, _ ->
                onJump(intOf(etX, initialX), intOf(etY, initialY), intOf(etZ, initialZ))
            }
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .setNeutralButton(ctx.getString(R.string.teleport_player_pos), null)
            .create()

        dlg.setOnShowListener {
            /*
             * 「玩家坐标」要能反复点（点完对话框不关），
             * 所以不能用 setNeutralButton 自带回调 —— 那会直接 dismiss。
             */
            val nb = dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)
            if (playerPos == null) {
                nb.isEnabled = false
                nb.alpha = 0.4f
            } else {
                nb.setOnClickListener {
                    etX.setText(playerPos.first.toString())
                    etY.setText(playerPos.second.toString())
                    etZ.setText(playerPos.third.toString())
                    refresh()
                }
            }
            refresh()
        }
        dlg.show()
    }

    /** 一行预览文本。 */
    private fun previewLine(
        ctx: Activity,
        tvSpacingTop: Int = 0,
    ): TextView = TextView(ctx).apply {
        textSize = 12.5f
        setPadding(0, tvSpacingTop, 0, 0)
    }

    /** 一个轴的三个控件，方便统一改 ± 文字。 */
    private class AxisRow(
        val axis: EditText,
        val minus: TextView,
        val plus: TextView,
    )

    /** 一行坐标输入：`X [-16] [输入框] [+16]`。 */
    private fun axisRow(
        ctx: Activity,
        parent: LinearLayout,
        label: String,
        initial: Int,
        into: MutableList<AxisRow>,
    ): EditText {
        val dm = ctx.resources.displayMetrics
        fun dp(v: Int): Int = (v * dm.density).toInt()

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }

        row.addView(TextView(ctx).apply {
            text = label
            textSize = 12f
        }, LinearLayout.LayoutParams(dp(22), LinearLayout.LayoutParams.WRAP_CONTENT))

        fun pill(t: String): TextView = TextView(ctx).apply {
            text = t
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val minus = pill("−16")
        val plus = pill("+16")
        row.addView(minus)

        val et = EditText(ctx).apply {
            setText(initial.toString())
            textSize = 15f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        row.addView(et, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(plus)

        parent.addView(row)
        into.add(AxisRow(et, minus, plus))
        return et
    }
}
