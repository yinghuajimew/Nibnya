package yhjmew.nibnya.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton

/**
 * 按钮样式的「固化」（2026-12-01）。
 *
 * ## 要解决什么问题
 * 第三方系统主题（ColorOS / MIUI / 一加…）会**重写系统 drawable**：
 * `android:drawable/btn_default` 从方角矩形变成胶囊，
 * `borderlessButtonStyle` 从透明变成带粉色底。
 *
 * 樱喵的设置页用了 14 个 `borderlessButtonStyle` 按钮，`paddingStart` 只有 4dp、
 * 右侧甚至没有 padding —— 主题一换成胶囊，文字就贴上背景边缘，
 * 用户看到的是「字被吃掉 5%」。
 *
 * ## 为什么不能靠布局/样式解决
 * `style="?android:attr/borderlessButtonStyle"` 是按**主题解析**的。
 * 我们能改的只有布局属性，改不了主题解析出来的 drawable。
 * 唯一有效的手段是**在代码里显式设置 background** —— 代码设的优先级最高，
 * 主题无法再覆盖。
 *
 * ## 两种样式（用户可在外观页开关决定）
 *  - 关闭（默认）：跟随主题，只修正内边距
 *  - 打开：每个按钮套回**它原本的**样子，不统一成一种
 */
object ButtonStyles {

    /** 设置页纯文字按钮：透明背景、左对齐。 */
    const val KIND_PLAIN = "plain"

    /** 主页彩色按钮：实心圆角块。 */
    const val KIND_SOLID = "solid"

    /**
     * 标记键。
     *
     * 用 `View.setTag(int, Object)` 这个重载，key 是一个**我们自己生成的 int**。
     *
     * ⚠️ 不能改用 `setTag(Object)`：本项目多个地方已经在用单参 tag 存业务数据，
     *    用来存样式会互相覆盖。
     * ⚠️ 也不能用 `R.id.xxx` 当 key：那会把 View 的 id 命名空间卷进来，
     *    以后加控件容易撞。
     */
    private val TAG_KEY = "nibnya.btn.style".hashCode()

    /**
     * 系统 Material 主题下按钮的圆角。
     *
     * 这个值**取自 AOSP 源码**，不是目测：
     * ```
     * values/themes_material.xml   → buttonCornerRadius = @dimen/control_corner_material
     * values/dimens_material.xml   → control_corner_material = 2dp
     * ```
     * 用 2dp 而不是 0：`GradientDrawable` 的 0 圆角在部分 ROM 上会被取整成硬直角，
     * 看起来比系统按钮更「死板」。
     */
    private const val SOLID_CORNER_DP = 2f

    /** 实心按钮找不到原色时的兜底（中性灰）。 */
    private const val FALLBACK_SOLID = 0xFF888888.toInt()

    // ============================================
    // 设置
    // ============================================

    /** 是否强制使用简洁样式（忽略第三方主题）。默认关闭 = 跟随主题。 */
    const val KEY_FORCE_PLAIN = "ui_force_plain_buttons"

    fun isForcePlain(context: Context): Boolean = try {
        context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_PLAIN, false)
    } catch (_: Throwable) {
        false
    }

    fun setForcePlain(context: Context, on: Boolean) {
        try {
            context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_FORCE_PLAIN, on).apply()
        } catch (_: Throwable) {
        }
    }

    /**
     * 记录每个实心按钮**原本的颜色**。
     *
     * 必须在第一次 [applyAll] 之前读出来 —— 一旦我们把 background 换掉、
     * 把 backgroundTintList 清空，原色就再也读不到了。
     * 用 `WeakHashMap` 避免长期持有 Activity 里的 View。
     */
    private val originalColors = java.util.WeakHashMap<View, Int>()

    /** 记住这个按钮的原色（在主线程、首次设置样式前调用）。 */
    /**
     * 记住按钮该用的颜色。
     *
     * ⚠️ **每次都要重新读**，不能因为缓存里有了就直接 return（2026-12-22）。
     *
     * 用户反馈：「当我从默认颜色切换到纯色的时候，主页并不会那几个按钮
     * 随着纯色去实时更改，反过来从纯色选择回默认色主页那几个按钮就不会
     * 实时更改回来」。
     *
     * 根因就在原来的 `if (originalColors.containsKey(b)) return`：
     * 换色之后按钮的 backgroundTint 已经是新颜色了，但缓存里还是旧值，
     * 而且永远不会更新 —— 于是重画出来的还是换色前的颜色。
     *
     * 更麻烦的是：ColorApplier 每次换色都会重新 setBackgroundTintList，
     * 而 apply() 又会把 tint 清空。所以「读一次缓存用到底」这条路本身
     * 就是错的 —— 必须每次都从当前 tint 重新取。
     */
    fun rememberOriginalColor(btn: View) {
        val b = btn as? Button ?: return
        val tint = b.backgroundTintList
        if (tint != null) {
            originalColors[b] = tint.defaultColor
        } else if (!originalColors.containsKey(b)) {
            /*
             * 读不到 tint（已经被 apply() 清空过）且缓存里也没有 ——
             * 说明这个按钮从来就没有 tint，走兜底灰。
             * 注意这里是「缓存为空才兜底」，缓存有值就保留，
             * 不然第二次调用会把已知颜色冲掉。
             */
            originalColors[b] = FALLBACK_SOLID
        }
    }

    /**
     * 把按钮固化成指定样式。
     *
     * @param kind [KIND_PLAIN] 或 [KIND_SOLID]
     */
    fun apply(btn: Button, kind: String) {
        val ctx = btn.context
        val density = ctx.resources.displayMetrics.density

        val isSolid = kind == KIND_SOLID
        val fill = if (isSolid) {
            originalColors[btn] ?: run {
                rememberOriginalColor(btn)
                originalColors[btn] ?: FALLBACK_SOLID
            }
        } else {
            Color.TRANSPARENT
        }

        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = if (isSolid) SOLID_CORNER_DP * density else 0f
        }

        /*
         * ⚠️ 必须包 RippleDrawable。
         *
         * 直接 setBackground(shape) 会让按钮按下时毫无反馈 ——
         * 那比被裁字更难用，用户会以为按钮坏了。
         *
         * 纯文字按钮（透明底）用浅色涟漪；实心按钮用同色系遮罩。
         */
        val rippleColor = if (isSolid) 0x40FFFFFF else 0x22000000
        btn.background = RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            shape,
            null,
        )

        /*
         * 主题会通过 backgroundTint 给按钮染色。我们已经自己画了形状，
         * 留着 tint 会把这个形状也染一遍（彩色按钮会变成脏色）。
         */
        btn.backgroundTintList = null

        // 去掉 Material 的阴影与抬升，避免和主题的 elevation 打架
        btn.stateListAnimator = null
        btn.elevation = 0f

        /*
         * 内边距与最小高度（2026-12-01 第二次修）。
         *
         * ## 为什么第一次没修好
         * 只改左右 padding 不够 —— 第三方主题同时会把按钮的**高度**压得很紧，
         * 或者用更高的字号。固定高度 + 单行会让文字被垂直裁掉一截，
         * 表现就是主页那几张彩色按钮里有字下半部分不见了。
         *
         * ## 现在
         *   · 左右各 16dp（纯文字按钮；彩色按钮保持原样）
         *   · 最小高度 48dp，够容纳任何常见字号的一整行
         *   · `maxLines` 放回 Int.MAX_VALUE，宁可换行也不裁字
         *   · 上下各留 4dp，防止文字顶到形状边缘
         */
        /*
         * 内边距与高度（2026-12-22 第三次修）。
         *
         * 用户反馈：「这四个按钮的字，在强制简洁样式下怎么感觉有点往上呢？
         * 不是很居中的样子」。
         *
         * 根因：这里原来无条件 `minHeight = 48dp`，但主页那两行按钮在
         * main.xml 里是**固定 42dp**。minHeight 比实际高度还大时，
         * Button 内部按 48dp 分配内容区、控件本身却只有 42dp ——
         * 多出来的 6dp 被裁掉，文字看起来就整体上移了。
         *
         * 现在：
         *   · minHeight 只在「按钮没有固定高度」时才设（wrap_content 场景，
         *     比如设置页里那些自适应按钮）
         *   · 有固定高度的按钮保持原样，不强行拉高
         *   · 垂直 padding 归零 —— 高度固定时靠 gravity 居中就够了，
         *     额外的 4dp 上下留白反而破坏垂直居中
         */
        val padH = if (isSolid) btn.paddingLeft else (16 * density).toInt()
        val hasFixedHeight = btn.layoutParams?.height != null &&
                btn.layoutParams.height >= 0 &&
                btn.layoutParams.height != android.view.ViewGroup.LayoutParams.WRAP_CONTENT &&
                btn.layoutParams.height != android.view.ViewGroup.LayoutParams.MATCH_PARENT

        if (hasFixedHeight) {
            // 高度已由布局定死：左右留白，上下归零，交给 gravity 居中
            btn.setPadding(padH, 0, padH, 0)
            btn.gravity = android.view.Gravity.CENTER
        } else {
            val padV = (4 * density).toInt()
            btn.setPadding(padH, padV, padH, padV)
            btn.minHeight = (48 * density).toInt()
        }

        btn.maxLines = Int.MAX_VALUE
        btn.isSingleLine = false
    }

    /**
     * 用**指定颜色**把按钮画成实心块，不走记忆色（2026-12-21）。
     *
     * ## 与 [apply] 的区别
     * [apply] 的 KIND_SOLID 靠 [originalColors] 里记下的「原始 tint」上色。
     * 那个值取决于**第一次 apply 时**按钮的状态 —— 顺序一变、或者某个
     * 按钮先被别处改过背景，读到的就可能不是预期颜色。
     *
     * 实测遇到的情况：撤销 / 重做 / 重新解析在 XML 里属性完全一样，
     * 强制简洁样式下却是两个不同的灰（一个 #9E9E9E、一个走 FALLBACK
     * #888888），并排放在一起明显不一样。
     *
     * 这个方法直接吃一个颜色，同一组按钮传同一个值就永远一致。
     *
     * 其余处理（涟漪、去 tint、去阴影、内边距）与 [apply] 完全一致。
     */
    fun applyFixedColor(btn: Button, color: Int, cornerDp: Float = SOLID_CORNER_DP) {
        val ctx = btn.context
        val density = ctx.resources.displayMetrics.density

        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = cornerDp * density
        }

        // 同 apply()：必须包 RippleDrawable，否则按下毫无反馈
        btn.background = RippleDrawable(
            ColorStateList.valueOf(0x40FFFFFF),
            shape,
            null,
        )

        // 留着 tint 会把我们画的形状再染一遍
        btn.backgroundTintList = null

        btn.stateListAnimator = null
        btn.elevation = 0f

        /*
         * 内边距/高度**不动**。
         *
         * apply() 里会 setPadding(h, 4dp, h, 4dp) 和 minHeight=48dp，
         * 那是给主页那些自适应高度的彩色按钮用的。
         * 这三个按钮在 main.xml 里是**固定 34dp 高**的一行，
         * 套上 48dp 的最小高度反而会把这一行撑开、和上下的按钮错位。
         */
    }

    /**
     * 换配色后，用**色槽的当前值**重画这些按钮的背景（2026-12-22）。
     *
     * ## 为什么需要它
     * 用户反馈：「当我从默认颜色切换到纯色的时候，主页并不会那几个按钮
     * 随着纯色去实时更改，反过来从纯色选择回默认色主页那几个按钮就不会
     * 实时更改回来」。
     *
     * [apply] 是靠 [rememberOriginalColor] 记下的 tint 上色的，但
     * `apply()` 自己会把 `backgroundTintList` 清空（因为留着会把我们
     * 画的形状再染一遍）。清空之后：
     *   · ColorApplier 后续换色只能改 tint —— 而 tint 已经被清掉了
     *   · ButtonStyles 再读 tint 也读不到新颜色
     * 两边都失效，按钮就永远停在第一次 apply 时的颜色。
     *
     * 这个方法绕开 tint：颜色直接由调用方从 ColorScheme 取（那是配色
     * 的唯一真源），按 viewId → 色槽 key 的对应关系逐个重画。
     *
     * @param pairs `(按钮 id, 当前应使用的 ARGB)` 列表
     */
    fun reapplyColors(pairs: List<Pair<android.view.View, Int>>) {
        pairs.forEach { (v, color) ->
            val btn = v as? Button ?: return@forEach
            applyFixedColor(btn, color)
        }
    }

    /** 给按钮打上样式标记。 */
    fun mark(btn: View, kind: String) {
        btn.setTag(TAG_KEY, kind)
    }

    /** 读回标记；没标记返回 null。 */
    fun kindOf(btn: View): String? = btn.getTag(TAG_KEY) as? String

    /**
     * 从 root 开始，给所有打了标记的按钮应用对应样式。
     *
     * 递归遍历而不是只查一层：设置页的按钮嵌在 `LinearLayout` 里好几层深。
     */
    fun applyAll(root: View) {
        when (root) {
            is Button -> {
                val kind = kindOf(root) ?: return
                apply(root, kind)
            }
            is ImageButton -> Unit   // 图标按钮不参与，见类注释
            is ViewGroup -> {
                for (i in 0 until root.childCount) applyAll(root.getChildAt(i))
            }
        }
    }

    /**
     * 重启应用进程。样式改动需要它才生效。
     *
     * 为什么不是 `recreate()`：
     * `recreate()` 只重建 Activity，Application 与进程仍在，
     * 而我们这个开关影响的是**所有** Activity/弹窗里创建按钮时的判断，
     * 而且用户可能还开着别的弹窗。直接结束进程最干净。
     */
    fun restartApp(activity: android.app.Activity) {
        try {
            activity.finishAffinity()
        } catch (_: Throwable) {
        }
        android.os.Process.killProcess(android.os.Process.myPid())
        @Suppress("DEPRECATION")
        System.exit(0)
    }

    /**
     * 先记下所有实心按钮的原色，再统一应用样式。
     *
     * 分两趟是必要的：`applyAll` 会把 `backgroundTintList` 清空，
     * 一旦清掉，后面再想读原色就读不到了。
     */
    fun rememberThenApplyAll(root: View) {
        walk(root) { v ->
            if (kindOf(v) == KIND_SOLID) rememberOriginalColor(v)
        }
        applyAll(root)
    }

    private fun walk(root: View, action: (View) -> Unit) {
        action(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) walk(root.getChildAt(i), action)
        }
    }
}
