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
        onPreview: (Set<Int>) -> Unit,
        onDone: (Set<Int>) -> Unit,
    ) {
        val ids = BiomeColors.ALL_IDS
        val chosen = HashSet(selected)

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

        // 每行的两个槽位，重绘时复用
        var rowViews = ArrayList<View>()

        fun rebuild(filter: String) {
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
                val name = BiomeColors.nameOf(id) ?: ""
                name.lowercase().contains(f) || id.toString() == f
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
                    toggle(chosen, idA, onPreview)
                    rebuild(search.text.toString())
                }
                row.addView(a, LinearLayout.LayoutParams(0, dp(ctx, 40), 1f))

                if (i + 1 < shown.size) {
                    val idB = shown[i + 1]
                    val b = makeItem(ctx, idB, chosen) {
                        toggle(chosen, idB, onPreview)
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
                 * 「全部」= 清空筛选集合。
                 *
                 * 空集合在数据层的含义是「不筛选，所有群系都上色」，
                 * 和「一个都不选」是两回事 —— 后者在 UI 上没法表达，
                 * 因为选完列表再全部取消和没选是一模一样的。
                 */
                chosen.clear()
                onDone(emptySet())
                d.dismiss()
            }
            .setNegativeButton(ctx.getString(yhjmew.nibnya.R.string.btn_cancel)) { d, _ ->
                // 取消：把预览恢复成打开前的状态
                onPreview(before)
                d.dismiss()
            }
            .setPositiveButton(ctx.getString(yhjmew.nibnya.R.string.btn_ok)) { d, _ ->
                onDone(HashSet(chosen))
                d.dismiss()
            }
            .show()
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

        val check = TextView(ctx).apply {
            text = if (on) "☑" else "☐"
            textSize = 15f
            setPadding(0, 0, dp(ctx, 6), 0)
            setTextColor(ctx.getColor(yhjmew.nibnya.R.color.c_link_lang))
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

        val label = TextView(ctx).apply {
            text = BiomeColors.nameOf(id) ?: "#$id"
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        return row
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).roundToInt()
}
