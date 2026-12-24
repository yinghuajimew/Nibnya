package yhjmew.nibnya.map

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.util.FontAlertDialog
import kotlin.math.roundToInt

/**
 * 群系筛选对话框（2026-12-12）。
 *
 * ## 为什么自己拼 View 而不用 setMultiChoiceItems
 * 系统自带的列表是单列、没有色块、也没有搜索。67 个群系单列要滚很久，
 * 而且名字是纯文本 —— 用户不知道「针叶林」画出来是什么颜色。
 *
 * ## 布局
 * ```
 * [搜索框]
 * ☑ ■森林      ☐ ■沙漠        ← 两列，每项带色块
 * ☐ ■海洋      ☑ ■平原
 * ...
 * ```
 *
 * ## 交互
 * 勾选**立即写回回调**（预览是实时的），但只在点「确定」后才落 prefs。
 * 取消就把回调恢复成打开前的状态。
 */
object BiomePickerDialog {

    /**
     * @param selected 当前已选的 id；空集表示「全部」
     * @param onPreview 勾选变化时的实时回调（用于即时预览）
     */
    fun show(
        ctx: Context,
        selected: Set<Int>,
        exclude: Boolean = false,
        alpha: Int = 0x8C,
        onAlphaPreview: (Int) -> Unit = {},
        onPreview: (Set<Int>, Boolean) -> Unit,
        onDone: (Set<Int>, Boolean) -> Unit,
    ) {
        /*
         * 包含 / 排除（2026-12-20）。
         *
         * 用户原话：「群系跟实体，我希望可以在全部的旁边增加一个按钮，
         * 就是黑白名单……白名单可以改成包含，黑名单改成排除」。
         *
         *   包含 = 勾选的才显示（原行为，默认）
         *   排除 = 勾选的不显示
         */
        var excludeMode = exclude
        val ids = BiomeColors.ALL_IDS
        val chosen = HashSet(selected)
        /*
         * 上次由「手动输入」贡献的群系 id（用于下次编辑文本时增 / 删同步）。
         * 初值从 ManualFilterDialog 取（跨对话框重开也记得）→ 删也能生效。
         */
        var manualAdded: Set<Int> =
            ManualFilterDialog.lastBiomes(yhjmew.nibnya.R.string.filter_manual_biome)

        /*
         * rebuild 定义在后面（要先有 grid/scroll 才能重建），
         * 而「手动输入」的入口在它之前就挂好了 —— 用一个可变引用打通。
         */
        var rebuild: (String) -> Unit = {}

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(ctx, 14)
            setPadding(pad, dp(ctx, 10), pad, 0)
        }

        // ── 搜索框 ──
        val search = EditText(ctx).apply {
            hint = ctx.getString(yhjmew.nibnya.R.string.biome_filter_search)
            setSingleLine()
            textSize = 14f
        }
        root.addView(search, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        /* 模式切换 + 手动输入入口（2026-12-20），同 EntityPickerDialog。 */
        val modeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        val tvMode = TextView(ctx).apply {
            textSize = 13f
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
        }
        modeRow.addView(tvMode)

        val tvManual = TextView(ctx).apply {
            text = ctx.getString(yhjmew.nibnya.R.string.filter_manual_biome)
            textSize = 13f
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
            setOnClickListener {
                ManualFilterDialog.show(
                    ctx,
                    yhjmew.nibnya.R.string.filter_manual_biome,
                    yhjmew.nibnya.R.string.filter_manual_biome_hint,
                ) { text ->
                    val got = ManualFilterDialog.resolveBiomes(text)
                    /*
                     * 手动输入 =「接着添加或者删除」（2026-12-24）。
                     *
                     * 文本框会预填上次输入（ManualFilterDialog 记住的）。
                     * 确认时按「这次解析出的集合」同步上次手动加的那些：
                     *   上次手动加过、这次文本里没了的 → 从 chosen 里去掉（= 删）
                     *   这次文本里新增的 → 加进 chosen（= 添）
                     * 只动「手动贡献」的那部分，用户自己勾的不会被误删。
                     */
                    val added = HashSet(got)
                    chosen.removeAll(manualAdded - added)
                    chosen.addAll(added)
                    manualAdded = added
                    ManualFilterDialog.rememberBiomes(
                        yhjmew.nibnya.R.string.filter_manual_biome, added,
                    )
                    if (got.isEmpty() && added.isEmpty()) {
                        android.widget.Toast.makeText(
                            ctx,
                            ctx.getString(yhjmew.nibnya.R.string.filter_manual_none),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                    rebuild(search.text.toString())
                    onPreview(HashSet(chosen), excludeMode)
                }
            }
        }
        modeRow.addView(tvManual)
        root.addView(modeRow)

        fun refreshMode() {
            tvMode.text = ctx.getString(
                if (excludeMode) yhjmew.nibnya.R.string.filter_mode_exclude
                else yhjmew.nibnya.R.string.filter_mode_include
            )
            reapply(ctx, chosen, excludeMode, onPreview)
        }
        tvMode.setOnClickListener {
            excludeMode = !excludeMode
            refreshMode()
        }
        refreshMode()

        // ── 列表（两列）──
        val scroll = ScrollView(ctx)
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(grid)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(ctx, 340),
        ).apply { topMargin = dp(ctx, 8) })

        /*
         * ── 遮罩浓度（2026-12-12）──
         *
         * 放在列表下方而不是列表里：它只影响观感，和「选哪些群系」
         * 是两件事。拖动时实时预览，关掉对话框就保持上次的值。
         */
        val alphaLabel = TextView(ctx).apply {
            text = ctx.getString(yhjmew.nibnya.R.string.biome_mask_alpha, alpha * 100 / 255)
            textSize = 12f
            setPadding(0, dp(ctx, 10), 0, 0)
        }
        root.addView(alphaLabel)

        val alphaBar = android.widget.SeekBar(ctx).apply {
            max = 255
            min = 40
            progress = alpha
        }
        alphaBar.setOnSeekBarChangeListener(object :
            android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, v: Int, fromUser: Boolean) {
                alphaLabel.text = ctx.getString(
                    yhjmew.nibnya.R.string.biome_mask_alpha, v * 100 / 255
                )
                if (fromUser) onAlphaPreview(v)
            }

            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })
        root.addView(alphaBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(ctx, 6) })

        // 每行的两个槽位，重绘时复用
        var rowViews = ArrayList<View>()

        rebuild = { filter ->
            /*
             * 记住滚动位置再重建（2026-12-12）。
             *
             * 每点一项都要重建整个列表（勾选状态变了），
             * 不还原滚动位置的话，用户在列表中间点一下就被弹回顶部，
             * 想连选几个相邻群系会非常难受。
             */
            val keepY = scroll.scrollY

            grid.removeAllViews()
            rowViews = ArrayList()

            val f = filter.trim().lowercase()
            val shown = ids.filter { id ->
                if (f.isEmpty()) return@filter true
                /*
                 * 两种语言都搜（2026-12-21）。
                 * 中文界面下搜 `the end` 也要能搜到「末地」，
                 * 反过来英文界面下搜「末地」也要能搜到。
                 */
                val hitName = BiomeColors.nameOfAnyLanguage(id).any {
                    it.lowercase().contains(f)
                }
                hitName || id.toString() == f
            }

            /*
             * ⚠️ 每项的 id 必须在**构造时**取出成 val（2026-12-12 修）。
             *
             * 原来闭包里直接写 shown[i] / shown[i + 1]，捕获的是变量 i。
             * 循环把 i 加到 68 之后，用户点一下就会拿 68 去索引长度 67
             * 的列表 —— IndexOutOfBoundsException，直接崩。
             *
             * 这类 bug 只在点击时爆，编译和首屏都正常，很容易漏。
             */
            var i = 0
            while (i < shown.size) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                val idA = shown[i]
                val a = makeItem(ctx, idA, chosen) {
                    toggle(chosen, idA) { reapply(ctx, it, excludeMode, onPreview) }
                    rebuild(search.text.toString())
                }
                row.addView(a, LinearLayout.LayoutParams(0, dp(ctx, 40), 1f))

                if (i + 1 < shown.size) {
                    val idB = shown[i + 1]
                    val b = makeItem(ctx, idB, chosen) {
                        toggle(chosen, idB) { reapply(ctx, it, excludeMode, onPreview) }
                        rebuild(search.text.toString())
                    }
                    row.addView(b, LinearLayout.LayoutParams(0, dp(ctx, 40), 1f))
                } else {
                    // 奇数个时补一个空位，保持两列等宽
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                }

                grid.addView(row)
                i += 2
            }

            if (shown.isEmpty()) {
                grid.addView(TextView(ctx).apply {
                    text = ctx.getString(yhjmew.nibnya.R.string.biome_filter_none)
                    setPadding(0, dp(ctx, 16), 0, 0)
                    gravity = Gravity.CENTER
                })
            }

            // 布局完成后才能滚：现在的高度还是 0
            scroll.post { scroll.scrollTo(0, keepY) }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                rebuild(s?.toString() ?: "")
            }
        })

        rebuild("")

        val before = HashSet(selected)

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(yhjmew.nibnya.R.string.biome_filter_title))
            .setView(root)
            .setNeutralButton(ctx.getString(yhjmew.nibnya.R.string.biome_filter_all)) { d, _ ->
                /*
                 * 「全部」= 清空筛选集合 = 不高亮，所有群系正常上色。
                 *
                 * 空集合在数据层里表示「关掉高亮」，不是「一个都不选」——
                 * 后者会得到一片灰图，没有意义。
                 */
                chosen.clear()
                onDone(emptySet(), excludeMode)
                d.dismiss()
            }
            .setNegativeButton(ctx.getString(yhjmew.nibnya.R.string.btn_cancel)) { d, _ ->
                // 取消：把预览恢复成打开前的状态
                onPreview(before, excludeMode)
                d.dismiss()
            }
            .setPositiveButton(ctx.getString(yhjmew.nibnya.R.string.btn_ok)) { d, _ ->
                onDone(HashSet(chosen), excludeMode)
                d.dismiss()
            }
            .show()
    }

    /** 把当前选择 + 模式一起交给外部预览。 */
    private fun reapply(
        ctx: android.content.Context,
        chosen: Set<Int>,
        exclude: Boolean,
        onPreview: (Set<Int>, Boolean) -> Unit,
    ) {
        onPreview(chosen, exclude)
    }

    private fun toggle(chosen: MutableSet<Int>, id: Int, onPreview: (Set<Int>) -> Unit) {
        if (!chosen.remove(id)) chosen.add(id)
        onPreview(HashSet(chosen))
    }

    /** 一行 = 勾选框 + 色块 + 名称。 */
    private fun makeItem(
        ctx: Context,
        id: Int,
        chosen: Set<Int>,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { onClick() }
            isClickable = true
            isFocusable = true
        }

        val on = id in chosen

        /*
         * 勾选框换成图标（2026-12-19）。
         *
         * 原来用 ☑ / ☐ 两个字符：它们在中文字体里是「全角方框」，
         * 和英文环境下的大小完全不一样，两列布局里经常一列宽松、
         * 一列挤在一起。Material Symbols 的 check_box / check_box_blank
         * 是固定 24×24 的图形，两种语言下完全一致。
         */
        val check = android.widget.ImageView(ctx).apply {
            setImageResource(
                if (on) yhjmew.nibnya.R.drawable.ic_check_box
                else yhjmew.nibnya.R.drawable.ic_check_box_blank
            )
            setColorFilter(ctx.getColor(yhjmew.nibnya.R.color.c_link_lang))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18)).apply {
                marginEnd = dp(ctx, 5)
            }
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        row.addView(check)

        // 色块：直接用该群系的配色，让用户知道选中后是什么颜色
        val swatch = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(0xFF000000.toInt() or BiomeColors.rgbOf(id))
                cornerRadius = dp(ctx, 3).toFloat()
            }
        }
        row.addView(swatch, LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14)).apply {
            marginEnd = dp(ctx, 6)
        })

        /*
         * 名字后面带数字 id（2026-12-21）。
         *
         * 用户原话：「第一个群系后面没有对应的数字ID就可以像实体那样」。
         *
         * 数字 id 是存档里真正存的东西，也是手动输入的另一种写法，
         * 用户想知道某个群系对应哪个 id 时不用去别处查。
         *
         * 另外把 maxLines 从 1 放到 2：两列的列表宽度有限，
         * 「原始云杉针叶林 (160)」这种一行放不下，原来直接截成
         * 「原始云杉针…」，现在折一行就能看全。
         */
        val name = BiomeColors.nameOf(id)
        val label = TextView(ctx).apply {
            text = if (name != null) "$name ($id)" else "#$id"
            textSize = 12.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        return row
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).roundToInt()
}
