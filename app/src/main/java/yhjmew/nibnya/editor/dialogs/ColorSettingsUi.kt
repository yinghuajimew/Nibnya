package yhjmew.nibnya.editor.dialogs

import yhjmew.nibnya.util.FontAlertDialog
import yhjmew.nibnya.util.SolidColorDialog
import yhjmew.nibnya.util.AppFont
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import yhjmew.nibnya.R
import yhjmew.nibnya.util.CheckBoxStyler
import yhjmew.nibnya.util.ColorScheme
import yhjmew.nibnya.util.ColorSlots
import yhjmew.nibnya.util.ColorThemes

/**
 * 「外观 › 配色」区域的构建与交互（2026-11-02）。
 *
 * 挂在 `R.id.layout_color_settings` 下，整块由代码生成 ——
 * 因为色槽清单来自 [ColorSlots] 注册表，加一项颜色不需要改布局。
 *
 * ## 结构
 *
 * ```
 * 配色
 *   配色模式        [默认颜色] [自定义]      ← 单选
 *   简单模式        [✓]                     ← 只显示常用几项
 *   夜间单独配色    [ ]                     ← 打开后出现第二套
 *   日间 ⇄ 夜间 互换                        ← 仅两套模式显示
 *   ── 主页 · 功能按钮 ──
 *     编辑联机玩家      [■] #2196F3       ← 点色块调色
 *     ...
 *   全部恢复默认
 * ```
 */
object ColorSettingsUi {

    private const val PREF_SIMPLE = "color_simple_mode"

    fun build(ctx: Context, prefs: SharedPreferences, container: LinearLayout, onChange: () -> Unit) {
        container.removeAllViews()

        val slots = ColorSlots.build(ctx)
        val night = ColorScheme.isNight(ctx)
        val isDefault = ColorScheme.isDefault(prefs)
        val nightSep = ColorScheme.isNightSeparate(prefs)
        val simple = prefs.getBoolean(PREF_SIMPLE, false)

        val accent = ContextCompat.getColor(ctx, R.color.nbt_key)
        val dim = ContextCompat.getColor(ctx, R.color.app_text_secondary)
        val primary = ContextCompat.getColor(ctx, R.color.app_text_primary)

        // ── 小标题「配色」 ──
        container.addView(sectionTitle(ctx, ctx.getString(R.string.color_section_title), primary))

        // ── 配色模式：两个单选行 ──
        container.addView(subLabel(ctx, ctx.getString(R.string.color_mode_label), dim))

        fun modeRow(label: String, desc: String, value: String) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                // 上下各 9dp：两行挨着时不至于粘成一坨
                setPadding(0, dp(ctx, 9), 0, dp(ctx, 9))
                isClickable = true
                setOnClickListener {
                    ColorScheme.setMode(prefs, value)
                    onChange()
                }
            }
            // ⚠️ 用真正的 RadioButton，而不是用 ◉ / ○ 这两个字符画：
            //    字符在不同字体下宽度不一致，配 fixed width 会被裁切/错位，
            //    看起来「大小不对、有东西影响了」（2026-11-02 反馈）。
            // ⚠️ RadioButton 在 Theme.Material 下需要显式给尺寸和 tintMode，
            //    否则圆钮可能完全不绘制（2026-11-02 用户反馈「圆钮丢失」）。
            //    这里最小化依赖：直接自己画一个圆，不依赖控件主题。
            /*
             * 单选圆用官方图标（2026-12-19 再改）。
             *
             * 之前是自绘三层同心圆（外环 + 白隙 + 内点）。它确实能跟随
             * 主题强调色，但：
             *   · 形状是「我们发明的」，和系统/其他应用的单选圆不一致
             *   · 白隙那层是硬编码白色，深色主题下会亮得刺眼
             *
             * 现在用 Material Symbols 的 radio_button_checked /
             * radio_button_unchecked，颜色走 tint → 照样跟随主题，
             * 而且形状和用户在别处见到的一致。
             */
            val selected = ColorScheme.mode(prefs) == value
            val radio = android.widget.ImageView(ctx).apply {
                setImageResource(
                    if (selected) R.drawable.ic_radio_checked
                    else R.drawable.ic_radio_unchecked
                )
                setColorFilter(if (selected) accent else dim)
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20)).apply {
                    topMargin = dp(ctx, 2)
                    marginEnd = dp(ctx, 10)
                }
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                isClickable = false
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = label
                textSize = 14f
                setTextColor(primary)
                setTypeface(AppFont.styledOf(ctx, if (ColorScheme.mode(prefs) == value) Typeface.BOLD else Typeface.NORMAL))
            })
            col.addView(TextView(ctx).apply {
                text = desc
                textSize = 11f
                setTextColor(dim)
                setPadding(0, dp(ctx, 2), 0, 0)
            })
            row.addView(radio)
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(row)
        }

        modeRow(
            ctx.getString(R.string.color_mode_default),
            ctx.getString(R.string.color_mode_default_desc),
            ColorScheme.MODE_DEFAULT,
        )
        modeRow(
            ctx.getString(R.string.color_mode_custom),
            ctx.getString(R.string.color_mode_custom_desc),
            ColorScheme.MODE_CUSTOM,
        )

        if (isDefault) {
            // 默认模式下不展示调色列表，避免用户以为调了没反应
            container.addView(hint(ctx, ctx.getString(R.string.color_mode_default_desc), dim))
            container.addView(resetButton(ctx, prefs, slots, onChange))
            return
        }

        // ── 主题配色 ──
        // 一套主题 = 24 个色槽一次性填好，用户不用逐项调。
        // 套完仍可往下逐项微调，主题不是「锁定」状态。
        addThemeSection(ctx, prefs, slots, container, primary, dim, accent, night, onChange)

        // ── 简单模式 ──
        container.addView(checkRow(
            ctx,
            ctx.getString(R.string.color_simple_mode),
            ctx.getString(R.string.color_simple_mode_desc),
            simple,
            primary, dim, accent,
        ) { on ->
            prefs.edit().putBoolean(PREF_SIMPLE, on).apply()
            onChange()
        })

        // ── 夜间单独配色 ──
        container.addView(checkRow(
            ctx,
            ctx.getString(R.string.color_night_separate),
            ctx.getString(R.string.color_night_separate_desc),
            nightSep,
            primary, dim, accent,
        ) { on ->
            // 打开时把日间当前值复制到夜间作为起点（见 ColorScheme.setNightSeparate）
            ColorScheme.setNightSeparate(prefs, on, slots)
            onChange()
        })

        // ── 互换（仅两套模式）──
        if (nightSep) {
            container.addView(actionRow(
                ctx,
                ctx.getString(R.string.color_swap_day_night),
                ctx.getString(R.string.color_swap_day_night_desc),
                accent, dim,
            ) {
                val changed = ColorScheme.swapDayNight(prefs, slots)
                if (changed) {
                    onChange()
                } else {
                    // 两套内容一样时换完看不出区别，必须给反馈，
                    // 否则用户会以为按钮坏了（2026-11-02）
                    android.widget.Toast.makeText(
                        ctx,
                        ctx.getString(R.string.color_swap_same_hint),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            })
        }

        // ── 逐项微调（可折叠）──
        // 24 个色槽竖直排下来要滑好几屏，折叠起来避免设置页被撑得老长。
        // 折叠状态存在 prefs 里，下次打开还是上次的样子。
        val expandedKey = "color_slots_expanded"
        var expanded = prefs.getBoolean(expandedKey, false)

        // 折叠头（整行可点，右侧箭头指示状态）
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 12), 0, dp(ctx, 6))
            isClickable = true
        }
        val headerTitle = TextView(ctx).apply {
            text = ctx.getString(R.string.color_manual_tune)
            textSize = 14f
            setTypeface(AppFont.styledOf(ctx, Typeface.BOLD))
            setTextColor(primary)
        }
        val headerArrow = arrowIcon(ctx, expanded, dim)
        headerRow.addView(headerTitle)
        headerRow.addView(headerArrow)

        val bodyWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expanded) View.VISIBLE else View.GONE
        }

        headerRow.setOnClickListener {
            expanded = !expanded
            prefs.edit().putBoolean(expandedKey, expanded).apply()
            setArrowIcon(headerArrow, expanded)
            bodyWrap.visibility = if (expanded) View.VISIBLE else View.GONE
            onChange()
        }
        container.addView(headerRow)
        container.addView(bodyWrap)

        // 折叠体内部的内容
        val visible = slots.filter { if (simple) it.key in ColorScheme.SIMPLE_KEYS else true }

        fun addSection(isNightSection: Boolean) {
            var lastGroup = -1
            visible.forEach { slot ->
                val cur = ColorScheme.value(prefs, slot, isNightSection)
                if (slot.groupRes != lastGroup) {
                    lastGroup = slot.groupRes
                    bodyWrap.addView(subLabel(ctx, ctx.getString(slot.groupRes), dim, top = dp(ctx, 12)))
                }
                bodyWrap.addView(colorRow(ctx, prefs, slot, isNightSection, cur, primary, dim, onChange))
            }
        }

        if (nightSep) {
            bodyWrap.addView(subLabel(ctx, ctx.getString(R.string.color_day_palette), accent, top = dp(ctx, 10)))
            addSection(false)
            bodyWrap.addView(subLabel(ctx, ctx.getString(R.string.color_night_palette), accent, top = dp(ctx, 18)))
            addSection(true)
        } else {
            addSection(night)
        }

        container.addView(resetButton(ctx, prefs, slots, onChange))
    }

    // ══════════════════════════════════════════════════════
    // 主题配色
    // ══════════════════════════════════════════════════════

    /**
     * 主题色卡：一行一个色卡，显示「五个色块 + 名字」。
     *
     * 点一下 = 把 24 个色槽全部填成这套主题的颜色，并切到「自定义」模式。
     * 正在使用的主题右侧标一个勾。
     */
    private fun addThemeSection(
        ctx: Context,
        prefs: SharedPreferences,
        slots: List<ColorScheme.Slot>,
        container: LinearLayout,
        primary: Int,
        dim: Int,
        accent: Int,
        isNight: Boolean,
        onChange: () -> Unit,
    ) {
        container.addView(subLabel(ctx, ctx.getString(R.string.color_theme_label), dim, top = dp(ctx, 10)))

        // 主题列表折叠状态（23 套全展开太长）
        val themeExpandedKey = "color_theme_expanded"
        var themeExpanded = prefs.getBoolean(themeExpandedKey, false)

        val themeBody = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        val toggleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
            isClickable = true
        }
        val currentId = ColorScheme.currentTheme(prefs)
        val currentName = ColorThemes.findById(currentId)
            ?.name(ctx.resources.configuration.locales[0].language)
            ?: ctx.getString(R.string.color_theme_none)
        val toggleLabel = TextView(ctx).apply {
            text = ctx.getString(R.string.color_theme_current, currentName)
            textSize = 13f
            setTextColor(primary)
        }
        val toggleArrow = arrowIcon(ctx, themeExpanded, dim)
        toggleRow.addView(toggleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleRow.addView(toggleArrow)

        // 当前主题的色条预览
        ColorThemes.findById(currentId)?.let { th ->
            toggleRow.addView(themeDots(ctx, th, sizeDp = 10))
        }

        container.addView(toggleRow)
        container.addView(themeBody)
        themeBody.visibility = if (themeExpanded) View.VISIBLE else View.GONE

        fun rebuildThemes() {
            themeBody.removeAllViews()

            // 两列网格：每个格子是「色块在上、名字在下」
            //    颜色      颜色二
            //    颜色名    颜色名二
            // 比一行一个省一半高度，一屏能看到更多主题（2026-11-02 用户要求）
            val grid = android.widget.GridLayout(ctx).apply {
                columnCount = 2
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            /*
             * 「应用当前配色」作为网格的**第 0 格**（2026-12-19）。
             *
             * 用户原话：「在自定义当中的经典栏前面再多增加一个现在原有的
             * 主题默认色 因为现有主题的颜色比较混乱 稍后等弄得差不多的时候
             * 就会改掉」。
             *
             * 现在 colors.xml 里那套（蓝/橙/棕/紫/红混在一起）虽然不协调，
             * 但它是用户已经习惯的默认观感。加一个入口能一键回去，
             * 等以后把默认色调顺手了，这一格自动跟着变（读的就是 colors.xml）。
             *
             * ⚠️ 必须放进 grid，不能直接 addView 到 themeBody ——
             *    themeCell 返回的 View 用的是 GridLayout.LayoutParams
             *    （width = 0 + columnSpec），塞进 LinearLayout 会宽度为 0、
             *    整格看不见，只剩一条空白（2026-12-19 修）。
             */
            /*
             * 分组顺序（2026-12-19）：
             *   1. 应用当前配色（读 colors.xml 原值）
             *   2. 纯色（只有一个色相，先放两套试水）
             *   3. 内置主题（有主色/辅色的成对配色）
             *
             * 用户要求纯色放在现有主题**前面**，方便一眼看到。
             * 每组前加一个小标题 —— 这次是因为真的分了三类，
             * 不标出来用户不知道「纯绿」和「森林绿」差在哪。
             */
            /** 和 [addGroup] 一样，但把建好的网格返回出来。 */
            fun addGroup2(
                titleRes: Int,
                themeList: List<ColorThemes.Theme>,
                startIndex: Int,
                columns: Int = 2,
            ): android.widget.GridLayout {
                themeBody.addView(subLabel(ctx, ctx.getString(titleRes), dim, top = dp(ctx, 8)))
                val g = android.widget.GridLayout(ctx).apply {
                    columnCount = columns
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                themeList.forEachIndexed { i, theme ->
                    g.addView(themeCell(
                        ctx, prefs, slots, theme, isNight, accent, dim,
                        startIndex + i, columns,
                    ) { onChange() })
                }
                themeBody.addView(g)
                return g
            }

            fun addGroup(
                titleRes: Int,
                themeList: List<ColorThemes.Theme>,
                startIndex: Int,
                columns: Int = 2,
            ): Int {
                themeBody.addView(subLabel(ctx, ctx.getString(titleRes), dim, top = dp(ctx, 8)))
                val g = android.widget.GridLayout(ctx).apply {
                    columnCount = columns
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                themeList.forEachIndexed { i, theme ->
                    g.addView(themeCell(
                        ctx, prefs, slots, theme, isNight, accent, dim,
                        startIndex + i, columns,
                    ) {
                        onChange()
                    })
                }
                themeBody.addView(g)
                return startIndex + themeList.size
            }

            /*
             * 分组（2026-12-19 调整）：
             *   纯色          —— 只有一种颜色 + 中性
             *   内置主题      —— 「应用当前配色」排在这一组的最前面
             *
             * 「应用当前配色」原本单开一行，用户指出那不妥：
             * 它本质就是一套配色，和内置主题是一类东西，
             * 单独分组反而让它看起来像别的东西。
             */
            var next = 0
            /*
             * 纯色用 3 列（2026-12-19）。
             *
             * 用户原话：「纯色可以改成一行三个，然后的话可以划分出每一个框的
             * 点击位置，不然有点空空的」。
             *
             * 纯色的格子只有「一个圆点 + 名字」，横着看比内置主题那排
             * 五个色块窄得多，两列会空出一大片。三列刚好填满。
             */
            /*
             * 纯色组（3 列）。addGroup2 额外把建好的 GridLayout 返回出来，
             * 让「自定义」那一格能追加到同一个网格里 —— 否则它会另起
             * 一行、和上面的纯色格对不齐。
             */
            val solidGrid = addGroup2(
                R.string.color_theme_group_solid, ColorThemes.SOLID_THEMES, next, columns = 3,
            )
            next += ColorThemes.SOLID_THEMES.size
            /*
             * 「自定义」永远排在纯色组的最后一个（2026-12-21）。
             *
             * 用户原话：「这个自定义调整就追加到纯色的最后一个，
             * 也就是永远放在最后面」。
             *
             * 它和上面的预设纯色是同一类东西，只是颜色由用户自己定。
             * 不属于 SOLID_THEMES 常量表 —— 颜色值存在 prefs 里。
             */
            addCustomCell(
                ctx, prefs, slots, isNight, accent, dim, next, solidGrid,
            ) { onChange(); rebuildThemes() }
            next += 1
            addGroup(
                R.string.color_theme_group_builtin,
                listOf(ColorThemes.DEFAULT) + ColorThemes.THEMES,
                next,
            )
        }
        rebuildThemes()

        toggleRow.setOnClickListener {
            themeExpanded = !themeExpanded
            prefs.edit().putBoolean(themeExpandedKey, themeExpanded).apply()
            themeBody.visibility = if (themeExpanded) View.VISIBLE else View.GONE
            themeArrow(toggleArrow, themeExpanded)
            onChange()
        }
    }

    /** 给颜色加透明度（0x00..0xFF）。 */
    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha shl 24)

    private fun themeArrow(v: android.widget.ImageView, expanded: Boolean) =
        setArrowIcon(v, expanded)

    /**
     * 折叠箭头（2026-12-19 换）。
     *
     * 原来是 `▲` / `▼` 两个字符。字体缺字形时（部分 ROM 的中文字体
     * 不带这些几何符号）会显示成豆腐块或歪斜的小方块，而且大小
     * 随字号漂移，和旁边的文字对不齐。换成 Material Symbols 的
     * arrow_drop_up / arrow_drop_down。
     */
    private fun arrowIcon(
        ctx: Context,
        expanded: Boolean,
        tint: Int,
    ): android.widget.ImageView = android.widget.ImageView(ctx).apply {
        setImageResource(if (expanded) R.drawable.ic_arrow_drop_up else R.drawable.ic_arrow_drop_down)
        setColorFilter(tint)
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18)).apply {
            marginStart = dp(ctx, 4)
        }
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
    }

    private fun setArrowIcon(v: android.widget.ImageView, expanded: Boolean) {
        v.setImageResource(
            if (expanded) R.drawable.ic_arrow_drop_up else R.drawable.ic_arrow_drop_down
        )
    }

    /**
     * 一个主题格子：上面五个预览色块，下面主题名。
     *
     * 两列布局下这样排最紧凑，也符合用户给的示意：
     * ```
     * 颜色      颜色二
     * 颜色名    颜色名二
     * ```
     * 正在使用的主题：名字加粗变色，右侧补一个小勾。
     */
    /**
     * 纯色组末尾的「自定义」格（2026-12-21）。
     *
     * 外观和其他纯色格一致：一个圆点 + 名字，只是圆点显示的是
     * 用户上次调好的颜色。点开调色面板，确定后立刻套用并重建列表
     * （重建是为了让「正在使用」的高亮跳到这一格）。
     */
    private fun addCustomCell(
        ctx: Context,
        prefs: SharedPreferences,
        slots: List<ColorScheme.Slot>,
        isNight: Boolean,
        accent: Int,
        dim: Int,
        index: Int,
        solidGrid: android.widget.GridLayout,
        onApplied: () -> Unit,
    ) {
        val cur = ColorThemes.customSolid(prefs)
        val isCurrent = ColorScheme.currentTheme(prefs) == ColorThemes.CUSTOM_SOLID_ID

        val cellBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 10).toFloat()
            if (isCurrent) {
                setColor(withAlpha(accent, 0x22))
                setStroke(dp(ctx, 1), withAlpha(accent, 0x66))
            } else {
                setColor(withAlpha(ctx.getColor(R.color.app_text_primary), 0x0A))
            }
        }

        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 4), dp(ctx, 9), dp(ctx, 4), dp(ctx, 9))
            isClickable = true
            background = cellBg
            layoutParams = android.widget.GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = android.widget.GridLayout.spec(index % 3, 1f)
                rowSpec = android.widget.GridLayout.spec(index / 3)
            }
        }

        // 圆点：直接显示用户选的那个色
        cell.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cur)
                setStroke(dp(ctx, 1), 0x33000000)
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 15), dp(ctx, 15))
        })

        val name = TextView(ctx).apply {
            text = ctx.getString(R.string.color_custom)
            textSize = 12f
            setPadding(0, dp(ctx, 5), 0, 0)
            setTextColor(if (isCurrent) accent else ContextCompat.getColor(ctx, R.color.app_text_primary))
            setTypeface(AppFont.styledOf(ctx, if (isCurrent) Typeface.BOLD else Typeface.NORMAL))
        }
        cell.addView(name)

        cell.setOnClickListener {
            SolidColorDialog(ctx, ColorThemes.customSolid(prefs)) { picked ->
                val hex = String.format("#%06X", picked and 0xFFFFFF)
                val colors = ColorThemes.buildSolidHex(hex, dark = ColorScheme.isNight(ctx))
                ColorScheme.applyTheme(prefs, slots, colors, night = isNight)
                ColorThemes.setCustomSolid(prefs, picked and 0xFFFFFF)
                ColorScheme.setCurrentTheme(prefs, ColorThemes.CUSTOM_SOLID_ID)
                onApplied()
            }.show()
        }

        solidGrid.addView(cell)
    }

    private fun themeCell(
        ctx: Context,
        prefs: SharedPreferences,
        slots: List<ColorScheme.Slot>,
        theme: ColorThemes.Theme,
        isNight: Boolean,
        accent: Int,
        dim: Int,
        index: Int,
        columns: Int = 2,
        onApplied: () -> Unit,
    ): View {
        val isCurrent = ColorScheme.currentTheme(prefs) == theme.id

        /*
         * 每格的点击区域（2026-12-19）。
         *
         * 用户原话：「可以划分出每一个框的点击位置，不然有点空空的」。
         *
         * 之前格子没有背景：只有圆点和名字那片像素能点，格子之间的
         * 空白既没有边界也没有反馈，看起来像散落的文字而不是一组选项。
         *
         * 现在：
         *   · 每格画一个圆角底（未选中极淡、选中用强调色的浅色 + 描边）
         *   · 整块都是点击区，边缘留出内边距，视觉上互不粘连
         */
        val cellBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 10).toFloat()
            if (isCurrent) {
                setColor(withAlpha(accent, 0x22))
                setStroke(dp(ctx, 1), withAlpha(accent, 0x66))
            } else {
                setColor(withAlpha(ctx.getColor(R.color.app_text_primary), 0x0A))
            }
        }
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 4), dp(ctx, 9), dp(ctx, 4), dp(ctx, 9))
            isClickable = true
            background = cellBg

            // 每列平分宽度
            layoutParams = android.widget.GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = android.widget.GridLayout.spec(index % columns, 1f)
                rowSpec = android.widget.GridLayout.spec(index / columns)
            }
        }

        // 上：五个色块（themeDots 返回 View，转成 LinearLayout 才能设 gravity）
        val dots = themeDots(ctx, theme, sizeDp = 15)
        (dots as? LinearLayout)?.gravity = Gravity.CENTER
        cell.addView(dots)

        // 下：名字（+ 选中勾）
        val nameRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 5), 0, 0)
        }
        nameRow.addView(TextView(ctx).apply {
            text = theme.name(ctx.resources.configuration.locales[0].language)
            textSize = 12f
            setTextColor(
                if (isCurrent) accent
                else ContextCompat.getColor(ctx, R.color.app_text_primary)
            )
            setTypeface(AppFont.styledOf(ctx, if (isCurrent) Typeface.BOLD else Typeface.NORMAL))
        })
        if (isCurrent) {
            // 选中勾换成图标（2026-12-19）：字符 ✓ 在不同字体里粗细差很多
            nameRow.addView(android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(accent)
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14)).apply {
                    marginStart = dp(ctx, 4)
                }
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            })
        }
        cell.addView(nameRow)

        cell.setOnClickListener {
            val colors = if (theme.id == ColorThemes.DEFAULT.id) {
                /*
                 * 「应用当前配色」= 逐槽写回 colors.xml 里的默认值。
                 *
                 * 直接调 resetAll 不行：那是「回到默认颜色模式」
                 * （清空所有自定义项），和「套一套叫默认的主题」
                 * 是两回事 —— 后者仍然算自定义配色，用户还能在下面
                 * 逐项微调，也还能切夜间单独配色。
                 */
                slots.associate { it.key to it.defaultResId }
            } else {
                ColorThemes.build(theme, dark = ColorScheme.isNight(ctx))
            }
            ColorScheme.applyTheme(prefs, slots, colors, night = isNight)
            ColorScheme.setCurrentTheme(prefs, theme.id)
            onApplied()
        }
        return cell
    }

    /** 五个小色块，横向排开作为主题预览 */
    private fun themeDots(ctx: Context, theme: ColorThemes.Theme, sizeDp: Int): View {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        /*
         * 「应用当前配色」的预览不能用派生色 —— 它本来就不是派生出来的。
         * 直接取几个最有代表性的默认色槽（复制/地图/村庄/全局/保存），
         * 用户看一眼就能认出那是自己平常见到的那排颜色。
         */
        val preview = if (theme.id == ColorThemes.DEFAULT.id) {
            listOf(
                R.color.c_btn_copy, R.color.c_btn_map, R.color.c_btn_village,
                R.color.c_btn_global, R.color.c_btn_save,
            ).map { ContextCompat.getColor(ctx, it) }
        } else if (theme.id.startsWith("solid_")) {
            /*
             * 纯色主题只画**一个**色块（2026-12-19）。
             *
             * 以前画四个，是因为普通主题有四色；纯色主题显示四个
             * 深浅不同的绿会让人以为它还带派生色 —— 正好和它的定义相反。
             * 画一个反而更准确地表达「只有这一种颜色」。
             */
            listOf(theme.primaryInt)
        } else {
            listOf(theme.primaryInt, theme.secondaryInt, theme.accentInt, theme.successInt)
        }
        preview.forEach { c ->
            wrap.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = sizeDp / 3f * ctx.resources.displayMetrics.density
                    setColor(c)
                    setStroke(dp(ctx, 1), 0x33000000)
                }
                layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
                    .apply { marginEnd = dp(ctx, 3) }
            })
        }
        return wrap
    }

    // ══════════════════════════════════════════════════════
    // 组件
    // ══════════════════════════════════════════════════════

    private fun sectionTitle(ctx: Context, text: String, color: Int) =
        TextView(ctx).apply {
            this.text = text
            textSize = 15f
            setTypeface(AppFont.styledOf(ctx, Typeface.BOLD))
            setTextColor(color)
            setPadding(0, dp(ctx, 6), 0, dp(ctx, 4))
        }

    private fun subLabel(ctx: Context, text: String, color: Int, top: Int = dp(ctx, 8)) =
        TextView(ctx).apply {
            this.text = text
            textSize = 12f
            setTextColor(color)
            setPadding(0, top, 0, dp(ctx, 2))
        }

    private fun hint(ctx: Context, text: String, color: Int) =
        TextView(ctx).apply {
            this.text = text
            textSize = 11f
            setTextColor(color)
            setPadding(0, dp(ctx, 8), 0, dp(ctx, 4))
        }

    private fun checkRow(
        ctx: Context,
        label: String,
        desc: String,
        checked: Boolean,
        primary: Int,
        dim: Int,
        accent: Int,
        onToggle: (Boolean) -> Unit,
    ): View {
        // ⚠️ 用 TOP 而不是 CENTER_VERTICAL：
        //    说明文字换行时整块变高，CENTER_VERTICAL 会把勾选框拉到中间偏下，
        //    看起来像压在文字上（2026-11-02 截图反馈）。
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(ctx, 7), 0, dp(ctx, 7))
        }
        val cb = CheckBox(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onToggle(v) }
            /*
             * 图形换成官方 XML（2026-12-19）。
             *
             * 原来只设 buttonTintList —— 那只改颜色，**形状还是系统主题画的**。
             * 在第三方主题 / 强制简洁按钮样式下，方框会变成圆角方块甚至
             * 只剩空心框。CheckBoxStyler 挂的是我们自己的两态 drawable，
             * 形状和颜色都归我们管。
             */
            CheckBoxStyler.apply(this, accent, dim)
        }
        row.addView(cb, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 2)
            // 勾选框和文字之间留白，勾选框是 20dp 见方，8dp 间距刚好
            marginEnd = dp(ctx, 8)
        })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply {
            text = label
            textSize = 14f
            setTextColor(primary)
        })
        col.addView(TextView(ctx).apply {
            text = desc
            textSize = 11f
            setTextColor(dim)
        })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun actionRow(
        ctx: Context,
        label: String,
        desc: String,
        color: Int,
        dim: Int,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 8), 0, dp(ctx, 4))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 14f
            setTextColor(color)
            setTypeface(AppFont.styledOf(ctx, Typeface.BOLD))
        })
        row.addView(TextView(ctx).apply {
            text = desc
            textSize = 11f
            setTextColor(dim)
        })
        return row
    }

    private fun resetButton(
        ctx: Context,
        prefs: SharedPreferences,
        slots: List<ColorScheme.Slot>,
        onChange: () -> Unit,
    ): View {
        val b = Button(ctx).apply {
            text = ctx.getString(R.string.color_reset_all)
            isAllCaps = false
            textSize = 13f
            setTextColor(0xFFE53935.toInt())
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 10))
            setOnClickListener {
                FontAlertDialog.DlgBuilder(ctx)
                    .setTitle(R.string.color_reset_confirm_title)
                    .setMessage(R.string.color_reset_confirm_msg)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        ColorScheme.resetAll(prefs, slots)
                        onChange()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        b.background = null
        return b
    }

    private fun colorRow(
        ctx: Context,
        prefs: SharedPreferences,
        slot: ColorScheme.Slot,
        isNight: Boolean,
        current: Int,
        primary: Int,
        dim: Int,
        onChange: () -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 5), 0, dp(ctx, 5))
            isClickable = true
        }

        val name = TextView(ctx).apply {
            text = ctx.getString(slot.labelRes)
            textSize = 13f
            setTextColor(primary)
        }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // 已修改标记
        if (ColorScheme.isModified(prefs, slot, isNight)) {
            row.addView(TextView(ctx).apply {
                text = "·"
                textSize = 18f
                setTextColor(dim)
                setPadding(0, 0, dp(ctx, 6), 0)
            })
        }

        // 色值文字
        row.addView(TextView(ctx).apply {
            text = ColorScheme.toHex(current)
            textSize = 11f
            setTextColor(dim)
            setPadding(0, 0, dp(ctx, 8), 0)
        })

        // 色块
        val swatch = View(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 5).toFloat()
                setColor(current)
                setStroke(dp(ctx, 1), 0x33000000)
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 22))
        }
        row.addView(swatch)

        row.setOnClickListener {
            ColorPickerDialog.show(
                ctx,
                ctx.getString(slot.labelRes),
                current,
            ) { picked ->
                ColorScheme.setValue(prefs, slot, isNight, picked)
                if (ColorScheme.mode(prefs) == ColorScheme.MODE_DEFAULT) {
                    ColorScheme.setMode(prefs, ColorScheme.MODE_CUSTOM)
                }
                onChange()
            }
        }
        return row
    }

    /** dp 的 Float 版本（描边宽度需要小数） */
    private fun dpF(ctx: Context, v: Float): Int =
        (v * ctx.resources.displayMetrics.density).toInt()

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
}