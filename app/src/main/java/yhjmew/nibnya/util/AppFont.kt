package yhjmew.nibnya.util

import yhjmew.nibnya.util.AppFont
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
    // 已导入字体清单（2026-12-07）
    // ============================================

    /**
     * 用户导入过的所有字体（文件名列表）。
     *
     * ## 为什么需要保留清单
     * 之前只有一个 `custom_font.ttf` 固定文件名，导第二个就覆盖第一个。
     * 用户「切回默认」之后再也找不回之前导的那个 —— 文件可能还在，
     * 但界面上没有任何入口，等于丢了。
     *
     * 而且卸载时**只清设置、不删文件**：用户可能只是暂时想回到系统字体，
     * 过两天又想换回来。删文件是不可逆的，没必要替他做这个决定。
     * 真占空间了就几十 KB 到几 MB，可以接受。
     */
    fun fontDir(context: Context): File = File(context.filesDir, "fonts")

    /** 磁盘上实际存在的字体文件（按名字排序）。 */
    fun installedFonts(context: Context): List<File> = try {
        fontDir(context).listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedBy { it.name }
            ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    /** 用户给某个字体文件起的显示名（默认为文件名）。 */
    fun displayNameOf(f: File): String = f.nameWithoutExtension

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

    /**
     * 取「当前字体 + 指定样式」的 Typeface（2026-12-07）。
     *
     * ## 为什么必须用这个
     * `tv.setTypeface(null, Typeface.BOLD)` 的语义是
     * 「**把字族清空**，只保留 BOLD」—— 于是控件退回系统默认字族。
     *
     * 项目里 11 处这么写（底部三格导航、设置页标签、树形图标的
     * 类型字母……），表现就是：主界面大部分地方换了字体，唯独
     * 这几个地方还是系统字体。
     *
     * 正确写法是 `tv.setTypeface(AppFont.styled(ctx, Typeface.BOLD))`：
     * 在用户选的字族上派生 BOLD，两者都要。
     *
     * 跟随系统时返回 null —— 这时 `setTypeface(null, style)`
     * 恰好就是原来的行为，不用特判。
     */
    /** 与 [styled] 相同，只是调用处读起来更顺（`styledOf(tv.context, BOLD)`）。 */
    fun styledOf(context: Context, style: Int): Typeface? = styled(context, style)

    fun styled(context: Context, style: Int): Typeface? {
        val base = current(context) ?: return null
        return try {
            Typeface.create(base, style)
        } catch (_: Throwable) {
            base
        }
    }

    /**
     * 给「代码里直接 new 出来的」控件套字体（2026-12-07）。
     *
     * Factory 只拦 LayoutInflater。项目里大量地方是
     * `TextView(ctx).apply { ... }`，那些 View 完全绕过 Factory，
     * 表现就是「这个弹窗里有的字换了、有的没换」。
     *
     * 用法：`TextView(ctx).apply { tf() }` —— 只加一行，读起来也不打断。
     *
     * 名字取 `tf` 而不是 `applyFont`：这些地方往往是长链式调用，
     * 短名字更不碍事（项目里到处都是 apply{}）。
     */
    fun TextView.tf() {
        try {
            val face = current(context) ?: return
            typeface = face
        } catch (_: Throwable) {
        }
    }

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
     * 给一个已经建好的弹窗套用字体（2026-12-07）。
     *
     * ## 为什么需要这个
     * `LayoutInflater.Factory` 只拦 Activity 的 inflater。
     * `AlertDialog.Builder(this).show()` 内部用的是**另一套**
     * inflater（dialog 自己的 Context 里新建的），我们的 Factory
     * 根本管不到 —— 于是弹窗里的标题、按钮、列表项全是系统字体。
     *
     * 用户看到的就是「有的地方换了、有的地方没换」。
     *
     * 解法：在每个弹窗 `show()` 之后调一次这里，遍历它的窗口内容。
     * 这是唯一能覆盖系统弹窗的办法（不改 AlertDialog 的源码）。
     */
    fun applyToDialog(dialog: android.app.Dialog?) {
        val d = dialog ?: return
        try {
            val window = d.window ?: return
            applyToTree(window.decorView)
        } catch (_: Throwable) {
        }
    }

    /** 给 PopupWindow / PopupMenu 之类（它们同样不走 Activity 的 inflater）。 */
    fun applyToPopup(root: View?) = applyToTree(root)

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
