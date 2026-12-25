package yhjmew.nibnya.map

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.util.FontAlertDialog
import kotlin.math.roundToInt

/**
 * 实体筛选对话框（2026-12-18）。
 *
 * ## 用户要求
 * 「实体也可以进行长按去筛选出要展示的或者不展示的，就像群系那样，
 * 但是他实际上点击的行为像选区那样，但是不会有另一个多出来的选择，
 * 只有点击开和关，以及长按它是有一个菜单显示出来」。
 *
 * 所以：单击 = 开关（在 MapPageController 里），长按 = 这个对话框。
 *
 * ## 为什么和群系选择器几乎一样
 * 它们解决的是同一个问题：「存档里有一百种东西，我只想看清其中几种」。
 * 布局、搜索、取消回滚都直接照搬 —— 用户学会一个就会用另一个。
 * 区别只有两点：
 *   · 左边用实体图标（而不是色块）
 *   · 列的是**当前存档里真实出现过**的实体，不是固定全集
 *
 * ## 空集 = 不过滤
 * 和群系那边一致：空集表示「都画」，而不是「一个都不画」。
 * 「一个都不画」直接关掉实体层就完了，没必要多一种状态。
 */
object EntityPickerDialog {

    /**
     * @param all     当前维度出现过的实体 id → 数量
     * @param selected 当前筛选（空集 = 全部显示）
     * @param onPreview 勾选变化时的实时回调
     */
    fun show(
        ctx: Context,
        all: Map<String, Int>,
        selected: Set<String>,
        exclude: Boolean = false,
        /**
         * 结构筛选复用这个对话框（2026-12-23）。
         * 两者交互完全一样（搜索 / 包含排除 / 全选 / 取消回滚），
         * 只有「条目长什么样」不同：
         *   · 实体：有图标 + 数量
         *   · 结构：没有图标，用我们自己的中文名
         *
         * 所以这里开三个可选参数，不传就是原来的实体行为。
         */
        labels: Map<String, String>? = null,
        /** 条目图标（结构筛选用结构图标；不传 = 走实体图标表）。 */
        iconOf: ((String) -> Int?)? = null,
        titleRes: Int = yhjmew.nibnya.R.string.entity_filter_title,
        emptyRes: Int = yhjmew.nibnya.R.string.entity_filter_empty,
        searchHint: String? = null,
        showManual: Boolean = true,
        /**
         * 额外的一行操作（2026-12-25）：结构筛选用它放「版本：xxx」。
         *
         * 结构 chip 单击改成直接开筛选后，原来「结构」菜单里的
         * 版本选择就没入口了 —— 所以把它挪进筛选对话框。
         * 传 null 就不显示（实体/群系用不到）。
         */
        extraLabel: (() -> String)? = null,
        onExtra: (() -> Unit)? = null,
        /** 额外行的 TextView 建好后回调一次（控制器用它刷新版本文字）。 */
        onExtraView: ((TextView) -> Unit)? = null,
        onPreview: (Set<String>, Boolean) -> Unit,
        onDone: (Set<String>, Boolean) -> Unit,
    ) {
        /*
         * 包含 / 排除（2026-12-20）。语义同 BiomePickerDialog：
         *   包含 = 勾选的才显示（原行为，默认）
         *   排除 = 勾选的不显示
         */
        var excludeMode = exclude
        if (all.isEmpty()) {
            // 这个维度没有实体：说清楚，而不是弹一个空列表
            FontAlertDialog.DlgBuilder(ctx)
                .setTitle(ctx.getString(titleRes))
                .setMessage(ctx.getString(emptyRes))
                .setPositiveButton(ctx.getString(yhjmew.nibnya.R.string.btn_confirm), null)
                .show()
            return
        }

        val ids = all.keys.sorted()
        val chosen = HashSet(selected)
        /*
         * 上次由「手动输入」贡献的实体 id（跨对话框重开也记得，
         * 这样改文本时的「删」也能生效）。
         */
        var manualAdded: Set<String> =
            ManualFilterDialog.lastEntities(yhjmew.nibnya.R.string.filter_manual_entity)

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
            hint = searchHint ?: ctx.getString(yhjmew.nibnya.R.string.entity_filter_search)
            setSingleLine()
            textSize = 14f
        }
        root.addView(
            search,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        /*
         * 模式切换 + 手动输入入口（2026-12-20）。
         *
         * 「手动输入」放在这里而不是另开一个按钮：它和「包含/排除」
         * 是同一类操作（都是「怎么挑实体」），挨着放用户不用找。
         */
        val modeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        val tvMode = TextView(ctx).apply {
            textSize = 13f
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
        }
        modeRow.addView(tvMode)

        val tvManual = TextView(ctx).apply {
            text = ctx.getString(yhjmew.nibnya.R.string.filter_manual_entity)
            visibility = if (showManual) View.VISIBLE else View.GONE
            textSize = 13f
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
            setOnClickListener {
                ManualFilterDialog.show(
                    ctx,
                    yhjmew.nibnya.R.string.filter_manual_entity,
                    yhjmew.nibnya.R.string.filter_manual_entity_hint,
                ) { text ->
                    // 候选 = 存档里有的 + 全量已知识别的（手输未来会出现的种类也能先加进去）
                    val got = ManualFilterDialog.resolveEntities(
                        text,
                        all.keys + ManualFilterDialog.allKnownEntityIds(),
                    )
                    /*
                     * 手动输入 =「接着添加或者删除」（2026-12-24）。
                     * 文本框会预填上次输入；确认时按这次解析结果同步上次手动
                     * 加过的那些：没了的去掉（删），新出现的加上（添）。
                     * 只动「手动贡献」部分，用户自己勾的不会被误删。
                     */
                    val added = HashSet(got)
                    chosen.removeAll(manualAdded - added)
                    chosen.addAll(added)
                    manualAdded = added
                    ManualFilterDialog.rememberEntities(
                        yhjmew.nibnya.R.string.filter_manual_entity, added,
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

        /*
         * 额外操作（结构筛选的「版本：xxx」）—— 2026-12-25。
         * 点一下打开版本选择；选完回来文字要刷新，所以 label 用 lambda。
         */
        if (extraLabel != null) {
            val tvExtra = TextView(ctx).apply {
                text = extraLabel.invoke()
                textSize = 13f
                setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
                setOnClickListener { onExtra?.invoke() }
            }
            onExtraView?.invoke(tvExtra)
            modeRow.addView(tvExtra)
        }
        root.addView(modeRow)

        fun refreshMode() {
            tvMode.text = ctx.getString(
                if (excludeMode) yhjmew.nibnya.R.string.filter_mode_exclude
                else yhjmew.nibnya.R.string.filter_mode_include
            )
            onPreview(HashSet(chosen), excludeMode)
        }
        tvMode.setOnClickListener {
            excludeMode = !excludeMode
            refreshMode()
        }
        // 初始就要把文字填上（2026-12-20）：原来只在点击时调，
        // 第一次打开时这个「包含/排除」按钮是空白的。
        refreshMode()

        // ── 列表（两列）──
        val scroll = ScrollView(ctx)
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(grid)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(ctx, 340),
            ).apply { topMargin = dp(ctx, 8) },
        )

        rebuild = { filter ->
            // 记住滚动位置：每点一项都要重建列表，不还原会弹回顶部
            val keepY = scroll.scrollY

            grid.removeAllViews()

            val f = filter.trim().lowercase()
            val shown = ids.filter { id ->
                if (f.isEmpty()) return@filter true
                val nm = labels?.get(id) ?: entityName(id)
                nm.lowercase().contains(f) || id.lowercase().contains(f)
            }

            var i = 0
            while (i < shown.size) {
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val idA = shown[i]
                row.addView(
                    makeItem(ctx, idA, all[idA] ?: 0, chosen, labels, iconOf) {
                        toggle(chosen, idA) { onPreview(it, excludeMode) }
                        rebuild(search.text.toString())
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (i + 1 < shown.size) {
                    val idB = shown[i + 1]
                    row.addView(
                        makeItem(ctx, idB, all[idB] ?: 0, chosen, labels, iconOf) {
                            toggle(chosen, idB) { onPreview(it, excludeMode) }
                            rebuild(search.text.toString())
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                } else {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                }
                grid.addView(row)
                i += 2
            }

            if (shown.isEmpty()) {
                grid.addView(TextView(ctx).apply {
                    text = ctx.getString(yhjmew.nibnya.R.string.entity_filter_none)
                    setPadding(0, dp(ctx, 16), 0, 0)
                    gravity = Gravity.CENTER
                })
            }

            scroll.post { scroll.scrollTo(0, keepY) }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = rebuild(s?.toString() ?: "")
        })

        rebuild("")

        val before = HashSet(selected)

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(titleRes))
            .setView(root)
            .setNeutralButton(ctx.getString(yhjmew.nibnya.R.string.entity_filter_all)) { d, _ ->
                // 「全部」= 清空筛选 = 不过滤
                chosen.clear()
                onDone(emptySet(), excludeMode)
                d.dismiss()
            }
            .setNegativeButton(ctx.getString(yhjmew.nibnya.R.string.btn_cancel)) { d, _ ->
                onPreview(before, excludeMode)
                d.dismiss()
            }
            .setPositiveButton(ctx.getString(yhjmew.nibnya.R.string.btn_ok)) { d, _ ->
                // 全选等价于不过滤：不要留下「选了 156 项」这种没意义的状态
                onDone(if (chosen.size >= all.size) emptySet() else HashSet(chosen), excludeMode)
                d.dismiss()
            }
            .show()
    }

    private fun toggle(chosen: MutableSet<String>, id: String, onPreview: (Set<String>) -> Unit) {
        if (!chosen.remove(id)) chosen.add(id)
        onPreview(HashSet(chosen))
    }

    /**
     * 显示名。
     *
     * 没有做完整的中文名表 —— 那要维护 150+ 条且每个版本都会变。
     * 这里把 id 整理成人能读的形式：去掉命名空间、下划线转空格。
     * 搜索同时匹配 id 和这个名字。
     */
    fun entityName(id: String): String {
        /*
         * 优先用翻译表（2026-12-20）。
         *
         * 之前只有 `zombie` / `cow` 这种英文 id —— 中文界面上
         * 实体列表全是英文，用户原话：「中文及英文的群系以及实体界面上，
         * 用户能看得见的文本可以检查各自哪里有缺中英文」。
         *
         * 翻译表缺条目时退回 id（去掉命名空间、下划线换空格）。
         */
        yhjmew.nibnya.nbt.NbtTranslator.getEntityTranslation(id)?.let { return it }
        return id.substringAfter(':').replace('_', ' ')
    }

    /** 一行 = 勾选框 + 图标 + 名称 + 数量。 */
    private fun makeItem(
        ctx: Context,
        id: String,
        count: Int,
        chosen: Set<String>,
        labels: Map<String, String>?,
        iconOf: ((String) -> Int?)?,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { onClick() }
            isClickable = true
            isFocusable = true
            /*
             * 最小 40dp：两行名字会把它撑高，但单行的格子不能因此变矮 ——
             * 否则单行区域比两行区域小一半，点起来很不均匀。
             */
            minimumHeight = dp(ctx, 40)
            setPadding(0, dp(ctx, 2), 0, dp(ctx, 2))
        }

        val on = id in chosen

        // 勾选框用图标（2026-12-19）：☑/☐ 在不同字体里大小不一致
        row.addView(android.widget.ImageView(ctx).apply {
            setImageResource(
                if (on) yhjmew.nibnya.R.drawable.ic_check_box
                else yhjmew.nibnya.R.drawable.ic_check_box_blank
            )
            setColorFilter(ctx.getColor(yhjmew.nibnya.R.color.c_link_lang))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18)).apply {
                marginEnd = dp(ctx, 5)
            }
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        })

        /*
         * 图标：查不到就画一个小圆点。
         * 不能留空 —— 空位会让整行看起来没渲染好。
         */
        val iconRes = iconOf?.invoke(id) ?: MinecraftIcons.entity(id)
        row.addView(if (iconRes != null) {
            ImageView(ctx).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
        } else {
            View(ctx).apply {
                background = GradientDrawable().apply {
                    setColor(0x66000000)
                    cornerRadius = dp(ctx, 3).toFloat()
                }
            }
        }, LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14)).apply { marginEnd = dp(ctx, 6) })

        /*
         * 名字 + 数量（2026-12-19 再改：支持换行）。
         *
         * 用户原话：「有些英文词它就比较长，没有换行的话，没有办法看到
         * 完整的，所以不管是区块还是生物在英文环境下，它的名字可能会很长，
         * 所以说就需要换行一下」。
         *
         * 之前是单行 + ellipsize，`wandering trader`、`zombie villager`
         * 这类长名字在英文下直接变成 `wandering trade…`。
         *
         * 现在最多两行：第一行放得下就一行，放不下就折到第二行。
         * 数量仍然紧跟在名字后面（同一个 Spannable），
         * 这样它不会因为换行被推到看不见的地方。
         *
         * 行高从固定 40dp 改成最小 40dp —— 两行的格子自己会变高，
         * 同一行的两格用 align 对齐。
         */
        /*
         * 结构筛选时 labels 里有自己的名字；实体筛选时为 null，
         * 退回 entityName（就是原来的行为）。
         */
        val name = labels?.get(id) ?: entityName(id)
        val countText = if (count > 0) "  $count" else ""
        val label = android.text.SpannableString(name + countText)
        if (countText.isNotEmpty()) label.setSpan(
            android.text.style.ForegroundColorSpan(
                ctx.getColor(yhjmew.nibnya.R.color.app_text_secondary)
            ),
            name.length, label.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 12.5f
            maxLines = 2
            // 两行还放不下才截断 —— 这已经比单行好得多
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 0.9f)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        return row
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).roundToInt()
}
