package yhjmew.nibnya.map

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.R
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 跳转坐标对话框（2026-12-20）。
 *
 * ## 参考
 * NaroX 的「跳转坐标」（`Jump to position`）面板：
 * ```
 *    X   [-16]  44        [+16]
 *    Y   [-16] 320        [+16]
 *    Z   [-16] -55        [+16]
 *    单格增减              [开关]
 *    主世界:下界 坐标比例     8
 *    [下界坐标]   [主世界坐标]
 *    坐标预览
 *    真实坐标: (44, 320, -55)
 *    区块坐标: (2, 20, -4)
 *    主世界-下界比例: (1:8)
 *    [玩家坐标]   [取消]   [确定]
 * ```
 *
 * 值得抄的四点：
 *   1. **每个轴一对 ±16 大按钮** —— 手指点 24dp 的小箭头很容易点空，
 *      48dp 的圆角块才按得准。步长可以切到 1。
 *   2. **主世界 ↔ 下界换算** —— 1:8 是游戏规则，用户经常要换算。
 *   3. **实时预览** —— 输入时就显示区块坐标，避免「少打一位跳到几千格外」。
 *   4. **玩家坐标** —— 一键把当前位置填进来。
 *
 * ## 我们这边原来缺什么
 * 地图页只能长按某点「在那里放传送标记」，没法直接输坐标。
 * 这个对话框补上。
 */
object TeleportDialog {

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
         * refresh() 会被「换算」按钮和输入监听调用，而它依赖下面才创建的
         * 预览文本框。用一个可变引用打通，避免把这些代码再挪一遍。
         */
        var refresh: () -> Unit = {}

        fun intOf(et: EditText, fallback: Int): Int =
            et.text.toString().trim().toIntOrNull() ?: fallback

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }

        val etX = axisRow(ctx, root, "X", initialX)
        val etY = axisRow(ctx, root, "Y", initialY)
        val etZ = axisRow(ctx, root, "Z", initialZ)

        /* ── 单格增减 ──
         * 勾上之后 ± 按钮每次只走 1 格，用来微调。
         * NaroX 管这个叫「单格增减」，开关放在坐标下面。
         */
        val cbStepOne = android.widget.CheckBox(ctx).apply {
            text = ctx.getString(R.string.teleport_step_single)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(2))
        }
        root.addView(cbStepOne)

        fun stepSize(): Int = if (cbStepOne.isChecked) 1 else 16

        // ± 按钮的动作要能读到最新的步长，所以在这里统一挂
        attachSteppers(ctx, root, etX, etY, etZ, ::stepSize)

        /* ── 主世界 / 下界换算 ──
         * 1:8 是硬规则：下界坐标 ×8 = 主世界坐标。
         * 两个按钮的含义是「把当前输入当成 X 坐标，换算成另一种」。
         */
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
                    // 换算只作用于 X / Z —— Y 没有比例关系
                    val x = intOf(etX, 0)
                    val z = intOf(etZ, 0)
                    val fx = if (toNether) x / 8 else x * 8
                    val fz = if (toNether) z / 8 else z * 8
                    etX.setText(fx.toString())
                    etZ.setText(fz.toString())
                    refresh()
                }
            }
        scaleRow.addView(
            scaleBtn(R.string.teleport_to_nether, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            },
        )
        scaleRow.addView(
            scaleBtn(R.string.teleport_to_overworld, false),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(scaleRow)

        /* ── 预览 ── */
        val tvPreview = TextView(ctx).apply {
            textSize = 12.5f
            setPadding(0, dp(12), 0, 0)
            setLineSpacing(0f, 1.15f)
        }
        root.addView(tvPreview)

        refresh = {
            val x = intOf(etX, initialX)
            val y = intOf(etY, initialY)
            val z = intOf(etZ, initialZ)
            tvPreview.text = ctx.getString(
                R.string.teleport_preview,
                x, y, z,
                Math.floorDiv(x, 16), Math.floorDiv(y, 16), Math.floorDiv(z, 16),
                8,
            )
        }

        listOf(etX, etY, etZ).forEach { et ->
            et.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { refresh() }
            })
        }

        val scroll = ScrollView(ctx).apply {
            addView(root)
            // 对话框在小屏上不能顶出屏幕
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
            .setNeutralButton(
                ctx.getString(R.string.teleport_player_pos),
                null,
            )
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

    /**
     * 一行坐标输入：`X [-16] [输入框] [+16]`。
     *
     * ± 按钮先做成普通 TextView 占位，动作在
     * [attachSteppers] 里统一挂 —— 因为步长依赖下面那个复选框的勾选状态，
     * 而复选框是在三个轴都建完之后才创建的。
     */
    private fun axisRow(
        ctx: Activity,
        parent: LinearLayout,
        label: String,
        initial: Int,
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

        fun pill(text: String, tag: String): TextView =
            TextView(ctx).apply {
                this.text = text
                this.tag = tag
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }

        row.addView(pill("−16", "minus"))
        val et = EditText(ctx).apply {
            setText(initial.toString())
            textSize = 15f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        row.addView(et, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(pill("+16", "plus"))

        parent.addView(row)
        return et
    }

    /**
     * 给三个轴的 ± 按钮挂上点击动作。
     *
     * 步长在每次点击时**重新读一次**（`step()`），
     * 这样用户中途勾上「单格增减」立刻生效，不用关掉重开对话框。
     */
    private fun attachSteppers(
        ctx: Activity,
        root: LinearLayout,
        etX: EditText,
        etY: EditText,
        etZ: EditText,
        step: () -> Int,
    ) {
        val axes = listOf(etX, etY, etZ)
        // 每行是 [label][minus][输入框][plus]，按顺序数
        var rowIndex = 0
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child !is LinearLayout || child.childCount != 4) continue
            val et = axes.getOrNull(rowIndex) ?: break
            rowIndex++
            val minus = child.getChildAt(1) as? TextView ?: continue
            val plus = child.getChildAt(3) as? TextView ?: continue

            fun apply(delta: Int) {
                val v = et.text.toString().trim().toIntOrNull() ?: 0
                et.setText((v + delta).toString())
            }
            minus.setOnClickListener { apply(-step()) }
            plus.setOnClickListener { apply(step()) }
        }
    }
}
