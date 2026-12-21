package yhjmew.nibnya.util

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import yhjmew.nibnya.R

/**
 * 按当前配色方案给界面刷色（2026-11-02）。
 *
 * **必须在 `setContentView` 之后、界面稳定之前调用一次**，
 * 否则用户改完颜色回到主页，看到的还是布局里那份默认色。
 *
 * 处理三类东西：
 * 1. 纯色块 View（`ColorSlots.viewIds`）—— `setBackgroundColor`
 * 2. 按钮（`ColorSlots.buttonIds`）—— 用 `ColorDrawable` 覆盖 backgroundTint
 *    因为 `backgroundTint` 是布局属性，运行时改要换 tint list
 * 3. 圆形徽章 —— 保留 oval 形状，只换 solid 色
 *
 * 文字颜色：深底配白字、浅底配深字，避免用户选了浅黄之后白字看不见。
 * 这是 [ColorScheme.onColor] 的职责。
 */
object ColorApplier {

    fun apply(activity: Activity, prefs: SharedPreferences) {
        val ctx: Context = activity
        val night = ColorScheme.isNight(ctx)
        val slots = ColorSlots.build(ctx)
        val byKey = slots.associateBy { it.key }

        // ── 1) 按钮类 ──
        ColorSlots.buttonIds.forEach { (key, viewId) ->
            val slot = byKey[key] ?: return@forEach
            val v = activity.findViewById<View?>(viewId) ?: return@forEach

            // 只有用户真的改过这一项才覆盖；没改过就不碰，
            // 让布局里的 android:background / backgroundTint 原样生效。
            // ⚠️ 早期版本无条件覆盖，把 Material 按钮自带的圆角状态背景
            //    整个抹掉，按钮变成直角（2026-11-02 修）。
            if (!ColorScheme.isModified(prefs, slot, night)) {
                restoreOriginal(v, slot)
                return@forEach
            }

            val color = ColorScheme.value(prefs, slot, night)

            if (v is Button) {
                // 两种背景机制要分开处理：
                //   A) 布局写 backgroundTint="@color/xxx"（复制/保存/编辑/备份等）
                //      -> 改 tint，原 background 不动，保留圆角和按下效果
                //   B) 布局写 background="@color/xxx"（联机玩家/地图/村庄/任意 NBT/全局）
                //      -> 那是纯色，backgroundTint 对它无效，必须直接换背景
                //
                // ⚠️ 之前只处理 A，B 类按钮就「雷打不动」（2026-11-02）。
                if (usesBackgroundTint(v)) {
                    v.backgroundTintList = android.content.res.ColorStateList.valueOf(color)
                } else {
                    /*
                     * 纯色背景按钮（布局写 `background="@color/x"`）。
                     *
                     * ⚠️ 不能 `setBackgroundColor`（2026-12-19 修）：
                     * 它装的是 ColorDrawable，**没有圆角**。在默认主题下
                     * 看不出问题（系统 Button 的 shape 还在），但用户装了
                     * 第三方主题、或系统开了「强制简洁按钮样式」时，
                     * 那层 shape 被替换掉，按钮就变成硬直角 ——
                     * 用户截图里「有一部分会缺失」就是这个。
                     *
                     * 改用 roundedDrawable：颜色和圆角都由我们自己给，
                     * 不依赖控件主题，任何设备上结果一致。
                     */
                    v.background = roundedDrawable(v.context, color, cornerDp = 8f)
                }
                v.setTextColor(ColorScheme.onColor(color))
            } else {
                v.setBackgroundColor(color)
                if (v is android.view.ViewGroup) {
                    applyTextColorRecursive(v, ColorScheme.onColor(color))
                }
            }
        }

        // ── 2) 纯色块 View ──
        /*
         * 图标着色（2026-12-20）。
         *
         * 用 `setColorFilter` 而不是 `android:tint`：
         * 布局里的 tint 是静态的，用户改配色之后不会更新。
         * 这里每次 apply 都重新算一遍，日间/夜间/自定义配色都能跟上。
         *
         * 白图标那几个（彩色圆角块）直接染成白色 —— 底块是饱和色，
         * 用主题色反而看不清。
         */
        ColorSlots.iconTints.forEach { (key, cfg) ->
            val (viewId, alwaysWhite) = cfg
            val img = activity.findViewById<android.widget.ImageView?>(viewId)
                ?: return@forEach
            if (alwaysWhite) {
                img.setColorFilter(0xFFFFFFFF.toInt())
            } else {
                val slot = byKey[key] ?: return@forEach
                img.setColorFilter(ColorScheme.value(prefs, slot, night))
            }
        }

        /*
         * 图标块：用户改过配色、或者开了「强制简洁按钮样式」时都要重画（2026-12-20）。
         *
         * 用户截图反馈：开了强制简洁样式之后，顶栏那几个彩色图标块
         * 变成了白色（图标贴在白纸上）。原因是没改配色时这里走
         * `restoreOriginal` 什么都不做，全靠布局里的 `backgroundTint` ——
         * 而那正是会被第三方主题 / 简洁样式吃掉的东西。
         */
        val forcePlain = yhjmew.nibnya.ui.ButtonStyles.isForcePlain(activity)

        ColorSlots.viewIds.forEach { (key, viewId) ->
            val slot = byKey[key] ?: return@forEach
            val v = activity.findViewById<View?>(viewId) ?: return@forEach
            if (!ColorScheme.isModified(prefs, slot, night) && !forcePlain) {
                restoreOriginal(v, slot)
                return@forEach
            }
            /*
             * 图标块：直接画一个圆角实心 drawable（2026-12-19 修）。
             *
             * 布局里原来是 `@drawable/bg_rounded_tint`（纯白 shape）
             * + `backgroundTint` 上色。在用户装了第三方主题、或系统
             * 强制「简洁按钮样式」的设备上，tint 可能不生效 ——
             * 白底就露出来，图标像贴在一块白纸上（用户截图反馈）。
             *
             * 改成运行时构造 GradientDrawable：底色就是目标色本身，
             * 不依赖 tint，也不依赖任何控件主题，圆角自己带。
             * 这样任何设备、任何主题下结果都一样。
             */
            v.background = roundedDrawable(
                v.context,
                ColorScheme.value(prefs, slot, night),
                cornerDp = 4f,
            )
        }

        // ── 3) 圆形徽章：保留 oval，只换 solid ──
        run {
            val settingsBadge = activity.findViewById<View?>(R.id.badge_settings_circle)
            val aboutBadge = activity.findViewById<View?>(R.id.badge_about_circle)
            // 这个布局在对话框里，不属于 Activity，由 EditorDialogHelper 单独处理
        }
    }

    /**
     * 给一个具体的控件列表套上某个色槽的颜色。
     *
     * 用于「同一个色槽影响多处」的场景，例如 c_accent 同时作用于
     * 标签栏、勾选框、链接文字 —— 这些不在 [ColorSlots.buttonIds] 里，
     * 因为它们不是「一个有 id 的按钮」，而是散落在各处的通用元素。
     */
    fun applyToViews(prefs: SharedPreferences, night: Boolean, key: String, views: List<View?>) {
        val slot = ColorSlots.build(views.firstOrNull()?.context ?: return)
            .firstOrNull { it.key == key } ?: return
        if (!ColorScheme.isModified(prefs, slot, night)) return
        val color = ColorScheme.value(prefs, slot, night)
        views.forEach { v ->
            when (v) {
                null -> {}
                is TextView -> v.setTextColor(color)
                else -> v.setBackgroundColor(color)
            }
        }
    }

    /** 只刷 Activity 自身布局里的东西；对话框另走 [applyToDialogView] */
    fun applyToDialogView(
        root: View,
        prefs: SharedPreferences,
        night: Boolean,
        settingsBadgeRes: Int,
        aboutBadgeRes: Int,
        helpBadgeRes: Int,
    ) {
        val ctx = root.context
        val slots = ColorSlots.build(ctx).associateBy { it.key }

        // ⚠️ 这里必须区分「有自定义值」和「没有」两种情况，两种都要处理：
        //    有值  -> 画成自定义颜色
        //    没值  -> 还原成布局里的默认资源
        //
        //    早期只做了前者，代码是 `changed(key)?.let { ... }`，
        //    切回「默认颜色」时 changed 返回 null，整段直接跳过 ——
        //    于是上一次留下的自定义背景永远留在控件上。
        //    用户反馈「切回默认后顶部渐变不变」就是这个原因（2026-11-02）。

        // ── 设置徽章 ──
        slots["c_badge_settings"]?.let { slot ->
            root.findViewById<View?>(settingsBadgeRes)?.let { v ->
                v.background = if (ColorScheme.isModified(prefs, slot, night)) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ColorScheme.value(prefs, slot, night))
                    }
                } else {
                    // 还原：用布局里写的那个 drawable
                    androidx.core.content.ContextCompat.getDrawable(
                        ctx, R.drawable.bg_circle_settings,
                    )
                }
            }
        }

        // ── 关于徽章 ──
        slots["c_badge_about"]?.let { slot ->
            root.findViewById<View?>(aboutBadgeRes)?.let { v ->
                v.background = if (ColorScheme.isModified(prefs, slot, night)) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ColorScheme.value(prefs, slot, night))
                    }
                } else {
                    androidx.core.content.ContextCompat.getDrawable(
                        ctx, R.drawable.bg_circle_about,
                    )
                }
            }
        }

        // ── 帮助徽章（2026-12-21）──
        // 与关于用同一套写法，只是色槽和 drawable 换成 help 的
        slots["c_badge_help"]?.let { slot ->
            root.findViewById<View?>(helpBadgeRes)?.let { v ->
                v.background = if (ColorScheme.isModified(prefs, slot, night)) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ColorScheme.value(prefs, slot, night))
                    }
                } else {
                    androidx.core.content.ContextCompat.getDrawable(
                        ctx, R.drawable.bg_circle_help,
                    )
                }
            }
        }

        // ── 对话框里的文字按钮（切换夜间 / 切换语言）──
        // 它们的文字色就是唯一可见的颜色，跟着主题走。
        root.findViewById<TextView?>(R.id.btn_dialog_theme)?.let { v ->
            slots["c_link_night"]?.let { slot ->
                v.setTextColor(
                    if (ColorScheme.isModified(prefs, slot, night))
                        ColorScheme.value(prefs, slot, night)
                    else slot.defaultResId
                )
            }
        }
        root.findViewById<TextView?>(R.id.btn_dialog_lang)?.let { v ->
            slots["c_link_lang"]?.let { slot ->
                v.setTextColor(
                    if (ColorScheme.isModified(prefs, slot, night))
                        ColorScheme.value(prefs, slot, night)
                    else slot.defaultResId
                )
            }
        }

        // ── 顶部渐变头 ──
        // 同样两种都要处理：有自定义值画渐变，没有就还原成布局里的 bg_gradient_header。
        val headerView = root.findViewById<View?>(R.id.dialog_color_header)
        val startSlot = slots["c_header_green"]
        val endSlot = slots["c_header_green_dark"]
        if (headerView != null && startSlot != null && endSlot != null) {
            val custom = ColorScheme.isModified(prefs, startSlot, night) ||
                ColorScheme.isModified(prefs, endSlot, night)
            headerView.background = if (custom) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        ColorScheme.value(prefs, startSlot, night),
                        ColorScheme.value(prefs, endSlot, night),
                    ),
                ).apply {
                    cornerRadii = floatArrayOf(
                        dp(ctx, 8f), dp(ctx, 8f),   // 左上
                        dp(ctx, 8f), dp(ctx, 8f),   // 右上
                        0f, 0f,                      // 右下
                        0f, 0f,                      // 左下
                    )
                }
            } else {
                androidx.core.content.ContextCompat.getDrawable(
                    ctx, R.drawable.bg_gradient_header,
                )
            }
        }
    }

    /**
     * 这个控件是否用 backgroundTint 上色。
     *
     * 布局里 `backgroundTint="@color/x"` 会被解析成非空 ColorStateList；
     * 而 `background="@color/x"` 是纯色 ColorDrawable，没有 tint。
     * 依赖 tint 的控件，改 background 会丢掉圆角状态，必须改 tint。
     */
    private fun usesBackgroundTint(v: View): Boolean {
        // 布局写 background="@color/x" 时，background 是纯色 ColorDrawable，
        // 此时 backgroundTintList 可能非 null（Material 的默认 tint），
        // 光看 tint 不够，要先排除「纯色背景」这一种。
        if (v.background is android.graphics.drawable.ColorDrawable) return false
        return v.backgroundTintList != null
    }

    /**
     * 把控件还原成「布局里写的那个颜色」。
     *
     * ⚠️ 早期版本用 WeakHashMap 缓存 View 的原始 background/tint，有两个坑：
     *
     *   1. `restoreOriginal` 用 `remove()` 取一次就删，下次上色又记一次，
     *      而这时 View 上残留的是上一次覆盖的颜色 —— 被当成原值存进缓存。
     *   2. Activity 与 Dialog 共用同一个 object 的缓存，
     *      两边的同一批控件（若 id 相同）会互相覆盖对方的「原值」。
     *
     * 结果：切主题时某些按钮「雷打不动」，切回默认时又回不到原样。
     *
     * 现在改成不做缓存 —— 直接把这个 slot 对应的**资源默认值**取出来写回去。
     * slot 里已经带着 `defaultResId`（已解析的 ARGB），见 ColorScheme.Slot。
     */
    private fun restoreOriginal(v: View, slot: ColorScheme.Slot) {
        /*
         * 图标块（ColorSlots.viewIds 里的那几个）统一改回「圆角实心 shape」。
         *
         * 不能走 tint 分支 —— 那正是上一版在第三方主题下漏白的原因。
         * 按控件类型判断太脆（同样是 View，有的是图标块有的是别的东西），
         * 所以这里按「这个 slot 是否在 viewIds 里」来分。
         */
        if (slot.key in ColorSlots.viewIds) {
            v.background = roundedDrawable(v.context, slot.defaultResId, cornerDp = 4f)
            return
        }
        if (usesBackgroundTint(v)) {
            v.backgroundTintList = android.content.res.ColorStateList.valueOf(slot.defaultResId)
        } else if (v is Button) {
            // 和上色分支保持一致：同样补圆角，否则切回默认会变直角
            v.background = roundedDrawable(v.context, slot.defaultResId, cornerDp = 8f)
        } else {
            v.setBackgroundColor(slot.defaultResId)
        }
        if (v is TextView) v.setTextColor(ColorScheme.onColor(slot.defaultResId))
    }

    /** 圆角纯色 drawable —— 用于替代 Material 按钮背景时保住圆角 */
    private fun roundedDrawable(ctx: Context, color: Int, cornerDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerDp * ctx.resources.displayMetrics.density
            setColor(color)
        }

    private fun applyTextColorRecursive(v: android.view.ViewGroup, color: Int) {
        for (i in 0 until v.childCount) {
            when (val child = v.getChildAt(i)) {
                is TextView -> child.setTextColor(color)
                is android.view.ViewGroup -> applyTextColorRecursive(child, color)
            }
        }
    }

    private fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
}
