package yhjmew.nibnya.util

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File

/**
 * 全局字体（U7，2026-12-06）。
 *
 * ## 为什么要拦截 View 创建
 * 项目里有大量布局和运行时 `new TextView(...)`。
 * 逐个 `setTypeface` 不可能维护 —— 加一个新界面就漏一处，
 * 漏掉的地方字体突然变回默认，比不做还难看。
 *
 * `LayoutInflater.Factory2` 能在**每个 View 被创建时**拿到实例，
 * 统一设置字体。
 *
 * ## 为什么必须自己反射创建 View
 * `onCreateView` 返回 null 只是「交给系统默认创建」，
 * 那时我们拿不到实例、自然也就设不了字体。要真正接管，
 * 必须用反射把 View 建出来（与 AppCompat 的做法一致）。
 *
 * ## 局限
 * 只对**通过 LayoutInflater 创建**的 View 生效。
 * 代码里直接 `TextView(ctx)` 的不会被拦截 —— 那类靠
 * [applyToTree] 在 setContentView 后扫一遍兜底。
 */
object AppFont {

    private const val PREF = "nbt_config"

    const val KEY_FONT = "app_font"
    const val KEY_CUSTOM_FONT = "app_font_custom_path"

    const val FONT_SYSTEM = "system"
    const val FONT_CUSTOM = "custom"

    @Volatile
    private var cachedFace: Typeface? = null

    /** 是否已经算过缓存（null 既可能是「系统字体」也可能是「还没算」）。 */
    @Volatile
    private var cachedReady = false

    // ============================================
    // 读取 / 写入
    // ============================================

    fun selectedId(context: Context): String = try {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_FONT, FONT_SYSTEM) ?: FONT_SYSTEM
    } catch (_: Throwable) {
        FONT_SYSTEM
    }

    fun setSelectedId(context: Context, id: String) {
        try {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY_FONT, id).apply()
            invalidateCache()
        } catch (_: Throwable) {
        }
    }

    fun customPath(context: Context): String = try {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_FONT, "") ?: ""
    } catch (_: Throwable) {
        ""
    }

    fun setCustomPath(context: Context, path: String) {
        try {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM_FONT, path).apply()
            invalidateCache()
        } catch (_: Throwable) {
        }
    }

    fun invalidateCache() {
        cachedFace = null
        cachedReady = false
    }

    // ============================================
    // 加载
    // ============================================

    /**
     * 当前应当使用的字体；null = 跟随系统。
     *
     * 解析结果缓存到进程结束（改设置时清空）：
     * View 创建是列表滚动、弹窗打开的热路径，
     * 每次都读文件解析字体会有几十毫秒的卡顿。
     */
    fun current(context: Context): Typeface? {
        if (cachedReady) return cachedFace

        val id = selectedId(context)
        val face = if (id == FONT_SYSTEM) {
            null
        } else {
            try {
                val path = customPath(context)
                val f = File(path)
                if (path.isNotBlank() && f.exists() && f.length() > 0) {
                    Typeface.createFromFile(f)
                } else {
                    null
                }
            } catch (_: Throwable) {
                /*
                 * 字体损坏 / 格式不支持：静默退回系统字体。
                 *
                 * 绝不能在这里抛 —— 它会在每个 View 创建时被调用，
                 * 抛一次就等于整页崩掉。
                 */
                null
            }
        }

        cachedFace = face
        cachedReady = true
        return face
    }

    /**
     * 是否需要接管 View 创建。
     *
     * 跟随系统字体时返回 false —— 此时 Factory 什么都不用做。
     *
     * 为什么重要：反射建 View 比系统默认路径慢得多（每个控件多一次
     * 类查找 + 构造器调用）。列表滚动、弹窗打开都会受影响。
     * 绝大多数用户用默认字体，不该为这个功能付出性能代价。
     */
    fun isActive(context: Context): Boolean = selectedId(context) != FONT_SYSTEM

    /** 给单个 View 应用字体（只处理 TextView 及其子类）。 */
    fun apply(view: View) {
        val tv = view as? TextView ?: return
        val face = try {
            current(tv.context)
        } catch (_: Throwable) {
            return
        } ?: return
        tv.typeface = face
    }

    /**
     * 给整棵视图树应用字体。
     *
     * 兜底用：Factory 拦不到「已存在的 View」和代码里直接 new 的。
     * 只在关键节点调（setContentView 后），不放进绘制路径。
     */
    fun applyToTree(root: View?) {
        if (root == null) return
        apply(root)
        if (root is ViewGroup) {
            var i = 0
            while (i < root.childCount) {
                applyToTree(root.getChildAt(i))
                i++
            }
        }
    }

    /*
     * View 创建的接管在 FontFactory.java 里（U7，2026-12-06）。
     *
     * 原因：Kotlin 编译器在这个项目里解析不出
     * LayoutInflater.Factory2 的两个重载（报「Potential signatures for
     * overriding:」后面是空的），换全限定名、重写都没用。
     * 用 Java 实现同一个接口没有任何障碍，所以挪过去了。
     */
}
