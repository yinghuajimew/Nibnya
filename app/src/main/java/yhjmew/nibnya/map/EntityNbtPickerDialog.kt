package yhjmew.nibnya.map

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.util.ColorScheme
import yhjmew.nibnya.util.ColorSlots
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 选一个实体去编辑 NBT（2026-12-19）。
 *
 * ## 为什么不是「直接进编辑」
 * 一个区块里可能躺着十几只东西（猪、僵尸、掉落物、经验球…）。
 * 直接进去只能看到第一个，用户没法选。
 *
 * 所以先列出来：图标 + 名字 + 坐标，点哪个编哪个。
 * 只有一个实体时调用方直接跳过本对话框 —— 少一次点击。
 *
 * ## 为什么用 ListView 而不是 RecyclerView
 * 区块内实体数量是个位数到几十，没有复用价值。
 * 手写 LinearLayout 即可，也不用引入 Adapter 样板。
 */
object EntityNbtPickerDialog {

    /**
     * @param records 该区块里的实体（来自 [EntityIndex.entitiesInChunk]）
     * @param onPick  选中后的回调，参数是数据库里的 uid
     */
    /**
     * @param highlightedUid 准星正指着的那只实体（2026-12-20 加）。
     *        有值时会在列表顶部单独显示一行「准星指向」，并把该行高亮。
     */
    /**
     * @param onDelete 长按某一项 → 选「删除」时回调（2026-12-20）。
     *        传 null 表示当前不支持删除（例如只读查看）。
     * @param onAdd 底部「添加实体」回调（2026-12-20）。
     *        传 null 时不显示这个按钮。
     */
    fun show(
        ctx: Context,
        records: List<EntityIndex.Record>,
        highlightedUid: Long? = null,
        onDelete: ((EntityIndex.Record) -> Unit)? = null,
        onAdd: (() -> Unit)? = null,
        onPick: (Long) -> Unit,
    ) {
        /*
         * 空区块（2026-12-21 改）。
         *
         * 用户原话：「比如说某个区块没有任何实体可以创建，而不是说显示
         * 第二张图片这里没有实体，就导致没办法去在此处创建实体」。
         *
         * 原来直接弹一个只有「确定」的提示框，就把用户挡在门外了 ——
         * 明明下面就是要建一个实体。现在走同一套对话框，
         * 只是列表为空、只留「添加实体」。
         */
        if (records.isEmpty() && onAdd == null) {
            FontAlertDialog.DlgBuilder(ctx)
                .setTitle(ctx.getString(yhjmew.nibnya.R.string.map_entity_edit_title))
                .setMessage(ctx.getString(yhjmew.nibnya.R.string.map_entity_edit_none))
                .setPositiveButton(ctx.getString(yhjmew.nibnya.R.string.btn_ok), null)
                .show()
            return
        }

        val prefs = (ctx as? yhjmew.nibnya.MainActivity)?.prefs
        val night = ColorScheme.isNight(ctx)
        val slots = ColorSlots.build(ctx)
        fun slotColor(key: String, fallback: Int): Int {
            if (prefs == null) return fallback
            val slot = slots.firstOrNull { it.key == key } ?: return fallback
            return ColorScheme.value(prefs, slot, night)
        }
        val textColor = slotColor("c_map_text", 0xFF222222.toInt())
        val dimColor = slotColor("c_map_text_dim", 0xFF666666.toInt())
        val accent = slotColor("c_link_lang", 0xFF2196F3.toInt())
        // 删除用红色，和菜单里其它项区分开
        val dangerColor = slotColor("c_btn_save", 0xFFF44336.toInt())

        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }

        /*
         * 实体多的时候要能滚。上限给到屏幕 55% ——
         * 再多就把对话框顶出屏幕，底部的取消就够不着了。
         */
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.55f).toInt()
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll)

        /*
         * 空区块也要有内容 —— 一句说明，而不是一片空白（2026-12-21）。
         * 用户要求把那句「这个区块里没有保存的实体」搬到列表里来用。
         */
        if (records.isEmpty()) {
            list.addView(TextView(ctx).apply {
                text = ctx.getString(yhjmew.nibnya.R.string.map_entity_edit_none)
                textSize = 13f
                setTextColor(dimColor)
                setPadding(dp(6), dp(16), dp(6), dp(16))
                AppFont.apply(this)
            })
        }

        var dlg: android.app.AlertDialog? = null

        /*
         * 准星指着的那只排最前（2026-12-20）。
         *
         * 用户原话：「把准星对准了某个生物……长按此区块后，那么这个被
         * 十字准星指着的生物有一个类似的标记，就相当于被十字准星指着，
         * 这样子就不用去看十字准心指着的方块位置」。
         */
        val sorted = records.sortedWith(
            compareByDescending<EntityIndex.Record> { it.uid == highlightedUid }
                .thenBy { it.uid }
        )
        sorted.forEach { rec ->
            /*
             * 准星指着的那只：加一层底色 + 顶部一行「准星指向」。
             * 不用「标记」图形，避免和实体图标混在一起看不清。
             */
            val isTarget = highlightedUid != null && rec.uid == highlightedUid

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
                isClickable = true
                isFocusable = true
                if (isTarget) {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor((accent and 0x00FFFFFF) or (0x22 shl 24))
                        cornerRadius = dp(6).toFloat()
                    }
                }
                setOnClickListener {
                    dlg?.dismiss()
                    onPick(rec.uid)
                }
            }

            /*
             * 长按 = 这一只的操作菜单（2026-12-20）。
             *
             * 用户原话：「支持长按列表当中的某一个实体，弹出成下拉选择
             * 弹出菜单，可以直接删除，目前就只有这一个功能」。
             *
             * 只有一项，所以不弹 GridMenu（那要标题和两列），
             * 直接锚在这一行下方弹一个单条气泡，点一下就删。
             */
            if (onDelete != null) {
                row.isLongClickable = true
                row.setOnLongClickListener { v ->
                    android.widget.ListPopupWindow(ctx).apply {
                        val adapter = object : android.widget.BaseAdapter() {
                            override fun getCount() = 1
                            override fun getItem(position: Int): Any = 0
                            override fun getItemId(position: Int): Long = 0L
                            override fun getView(
                                position: Int,
                                convertView: android.view.View?,
                                parent: android.view.ViewGroup?,
                            ): android.view.View {
                                return TextView(ctx).apply {
                                    text = ctx.getString(yhjmew.nibnya.R.string.map_entity_delete)
                                    textSize = 14f
                                    setPadding(dp(16), dp(12), dp(16), dp(12))
                                    setTextColor(dangerColor)
                                    AppFont.apply(this)
                                }
                            }
                        }
                        setAdapter(adapter)
                        anchorView = v
                        isModal = true
                        inputMethodMode = android.widget.ListPopupWindow.INPUT_METHOD_NOT_NEEDED
                        setBackgroundDrawable(
                            androidx.core.content.ContextCompat.getDrawable(
                                ctx, yhjmew.nibnya.R.drawable.bg_map_dropdown,
                            )
                        )
                        width = (150 * density).toInt()
                        height = android.widget.ListPopupWindow.WRAP_CONTENT
                        verticalOffset = dp(2)
                        setAnimationStyle(0)
                        setOnItemClickListener { _, _, _, _ ->
                            dismiss()
                            dlg?.dismiss()
                            onDelete(rec)
                        }
                        show()
                    }
                    true
                }
            }

            // 实体图标：查不到就画一个中性小圆角块，别留空
            val iconRes = MinecraftIcons.entity(rec.entity.typeId)
            if (iconRes != null) {
                row.addView(ImageView(ctx).apply {
                    setImageResource(iconRes)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            } else {
                row.addView(View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0x33000000)
                        cornerRadius = dp(3).toFloat()
                    }
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            }

            // 名字 + 坐标
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            col.addView(TextView(ctx).apply {
                /*
                 * 空实体没有 identifier，名字会是空串（2026-12-20）。
                 * 显示成「（未命名实体）」，让用户知道这条是占位记录。
                 */
                text = if (rec.entity.typeId.isBlank()) {
                    ctx.getString(yhjmew.nibnya.R.string.map_entity_unnamed)
                } else {
                    EntityPickerDialog.entityName(rec.entity.typeId)
                }
                textSize = 14f
                setTextColor(textColor)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                AppFont.apply(this)
            })
            col.addView(TextView(ctx).apply {
                text = "%d, %d, %d".format(
                    rec.entity.x.toInt(), rec.entity.y.toInt(), rec.entity.z.toInt(),
                )
                textSize = 11f
                setTextColor(dimColor)
                AppFont.apply(this)
            })
            if (isTarget) {
                col.addView(TextView(ctx).apply {
                    text = ctx.getString(yhjmew.nibnya.R.string.map_crosshair_target)
                    textSize = 11f
                    setTextColor(accent)
                    AppFont.apply(this)
                })
            }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            // 右箭头：暗示「点进去」
            row.addView(ImageView(ctx).apply {
                setImageResource(yhjmew.nibnya.R.drawable.ic_arrow_right)
                setColorFilter(accent)
                alpha = 0.6f
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(16), dp(16)))

            list.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }

        val builder = FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(yhjmew.nibnya.R.string.map_entity_edit_title))
            .setView(root)
            .setNegativeButton(ctx.getString(yhjmew.nibnya.R.string.btn_cancel), null)

        /*
         * 「添加实体」放在「取消」左边（2026-12-20）。
         *
         * 用户原话：「在取消的最左边可以增加一个，添加实体」。
         * 用 neutral 位（AlertDialog 里 neutral 在 negative 左侧）。
         */
        if (onAdd != null) {
            builder.setNeutralButton(
                ctx.getString(yhjmew.nibnya.R.string.map_entity_add),
            ) { _, _ ->
                dlg?.dismiss()
                onAdd()
            }
        }

        dlg = builder.show()
    }
}
