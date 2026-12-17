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
import yhjmew.nibnya.R
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 群系选择对话框（单选，2026-12-17）。
 *
 * ## 为什么和 [BiomePickerDialog] 分开
 * 那个是**筛选器**：多选、用 Java id（Chunkbase 配色表）。
 * 这个是**写回**：选一个群系写进存档，用 **Bedrock 原始 id**。
 *
 * 两套 id 不能混：存档里存的是 Bedrock id，如果拿 Java id 写回去
 * 会写成完全不同的群系（樱花林 185 vs 192 这种）。
 * 用户明确要求「用基岩版，不要再用转换」。
 *
 * ## 交互
 * 单选，点一下就选中并关闭 —— 不用「选中 + 确认」两步。
 */
object BedrockBiomePickerDialog {

    fun show(
        ctx: Context,
        onPick: (BedrockBiomes.Entry) -> Unit,
    ) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(ctx, 14)
            setPadding(pad, dp(ctx, 10), pad, 0)
        }

        val search = EditText(ctx).apply {
            hint = ctx.getString(R.string.biome_pick_bedrock_search)
            setSingleLine()
            textSize = 14f
        }
        root.addView(search, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        val scroll = ScrollView(ctx)
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(ctx, 360),
        ).apply { topMargin = dp(ctx, 8) })

        lateinit var dlg: android.app.AlertDialog

        fun rebuild(query: String) {
            val keepY = scroll.scrollY
            list.removeAllViews()

            for (e in BedrockBiomes.search(query)) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(ctx, 4), 0, 0, 0)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dlg.dismiss()
                        onPick(e)
                    }
                }

                val swatch = View(ctx).apply {
                    background = GradientDrawable().apply {
                        // 用 Java 侧同族的配色只是为了让列表看着好认，
                        // 写回用的永远是 e.id（Bedrock）。
                        val javaId = BiomeIds.toJava(e.id)
                        setColor(0xFF000000.toInt() or BiomeColors.rgbOf(javaId))
                        cornerRadius = dp(ctx, 3).toFloat()
                    }
                }
                row.addView(swatch, LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14)).apply {
                    marginEnd = dp(ctx, 8)
                })

                val label = TextView(ctx).apply {
                    text = "${e.name}  (${e.id})"
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                row.addView(label, LinearLayout.LayoutParams(0, dp(ctx, 40), 1f))

                list.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(ctx, 42),
                ))
            }

            scroll.post { scroll.scrollY = keepY }
        }

        rebuild("")

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                rebuild(s?.toString() ?: "")
            }
        })

        dlg = FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.biome_pick_bedrock_title))
            .setView(root)
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .show()
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
}
