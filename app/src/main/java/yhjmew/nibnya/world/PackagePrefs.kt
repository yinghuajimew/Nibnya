package yhjmew.nibnya.world

import android.content.Context

/**
 * 包名选择的持久化。
 *
 * 两套数据，别混：
 *   · **默认包名**（default_pkg）—— 用户「设过」的那个。
 *     之后每次启动、每次点「按应用选择」，都直接用它的路径，不再问。
 *   · **历史记录**（pkg_history）—— 用过的包名，按最近使用倒序。
 *     只用来给列表排序 / 提供候选，**不代表用户的选择**。
 *
 * 为什么分开：用户可能只是点开看过别人的存档，不代表想把它设成默认。
 * 如果只有一个字段，看一眼就等于改了默认，很容易误伤。
 *
 * 清除时只清默认、保留历史 —— 用户明确要求过。
 */
object PackagePrefs {

    private const val PREF = "nbt_config"
    private const val KEY_DEFAULT = "default_pkg"
    private const val KEY_HISTORY = "pkg_history"
    private const val KEY_USE_INTERNAL = "pkg_use_internal"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /**
     * 供 [MainActivity.PATH_STANDARD]/[PATH_INTERNAL] 这类「静态常量」使用。
     *
     * 那两个路径原本是 const val，但换成可变包名后必须有 Context 才能读偏好。
     * 这里缓存一份 —— 由 [MainActivity] 在 onCreate 里调 [attach] 注入。
     * 没注入时返回 null，调用方回退到默认包名。
     */
    @Volatile
    private var cachedDefault: String? = null

    val defaultPackageForStatic: String?
        get() = cachedDefault

    /** 由 MainActivity 在启动 / 切换包名时调用，刷新静态缓存 */
    fun attach(context: Context) {
        cachedDefault = defaultPackage(context)
    }

    /** 用户设定的默认包名；null 表示没设过 */
    fun defaultPackage(context: Context): String? =
        prefs(context).getString(KEY_DEFAULT, null)?.takeIf { it.isNotBlank() }

    fun setDefaultPackage(context: Context, pkg: String?) {
        prefs(context).edit().apply {
            if (pkg.isNullOrBlank()) remove(KEY_DEFAULT) else putString(KEY_DEFAULT, pkg)
        }.apply()
        cachedDefault = pkg?.takeIf { it.isNotBlank() }
    }

    fun clearDefaultPackage(context: Context) = setDefaultPackage(context, null)

    // ============================================
    // 已选安装（多开，2026-12-02）
    // ============================================

    /**
     * 用户勾选过的**多个**安装。
     *
     * 与 [defaultPackage] 的关系：
     *   · 默认包名是「打开存档时用哪一个」——**只有一个**，操作永远只作用于它
     *   · 这个列表是「哪些安装的存档要一起列出来」——可以有多个
     *
     * 为什么要分开：多开不等于「同时改两个存档」。用户想看两个安装的存档，
     * 但点开某一条时，编辑器只能、也只该操作那一个安装里的数据。
     * 混在一起写会立刻踩到「改了 A 的 level.dat 却存进 B」这种事。
     *
     * 顺序即用户勾选的顺序；默认包名**不在**这个列表里也算正常
     * （比如用户只设了默认、从没勾过，此时列表为空，退回单安装行为）。
     */
    const val KEY_SELECTED_PKGS = "selected_pkgs"

    /** 已勾选的安装（按勾选顺序）。 */
    fun selectedPackages(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SELECTED_PKGS, null) ?: return emptyList()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun setSelectedPackages(context: Context, pkgs: List<String>) {
        val clean = pkgs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit()
            .putString(KEY_SELECTED_PKGS, clean.joinToString("\n"))
            .apply()
    }

    /**
     * 实际要展示存档的安装列表。
     *
     * 规则：
     *   · 勾过 → 用勾选的那些
     *   · 没勾过但有默认 → 只有默认那一个（保持旧行为）
     *   · 都没有 → 空（调用方退回自定义路径 / 常规流程）
     *
     * **默认包名一定会包含在结果里**，且排在第一个：
     * 用户可能勾了三个但默认设成其中第二个，此时第一个应当是他最近在用的。
     */
    fun activePackages(context: Context): List<String> {
        val sel = selectedPackages(context)
        val def = defaultPackage(context)
        if (sel.isEmpty()) return if (def != null) listOf(def) else emptyList()
        return if (def != null && def !in sel) listOf(def) + sel else {
            // 默认在前，其余保持勾选顺序
            if (def != null) listOf(def) + sel.filter { it != def } else sel
        }
    }

    /**
     * 某个存档目录（世界文件夹名）属于哪个安装。
     *
     * 用于存档列表里标「属于哪个我的世界」。
     *
     * @param worldFolder 世界文件夹名（如 `-w14OU6m5Gk=`）
     * @param exists      「这个安装下有没有这个存档」的判定函数（可走提权）
     * @return 命中的包名；都不命中返回 null
     */
    fun ownerOfWorld(
        context: Context,
        worldFolder: String,
        exists: (pkg: String, folder: String) -> Boolean,
    ): String? {
        activePackages(context).forEach { pkg ->
            if (exists(pkg, worldFolder)) return pkg
        }
        return null
    }

    /** 历史记录（最近使用在前），最多保留 20 条 */
    fun history(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return raw.split('').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 记一笔历史（不改变默认） */
    fun rememberHistory(context: Context, pkg: String) {
        if (pkg.isBlank()) return
        val cur = history(context).toMutableList()
        cur.remove(pkg)
        cur.add(0, pkg)
        val kept = cur.take(20)
        prefs(context).edit().putString(KEY_HISTORY, kept.joinToString("")).apply()
    }

    /** 从历史里删掉一个（比如应用被卸了） */
    fun forgetHistory(context: Context, pkg: String) {
        val cur = history(context).toMutableList()
        if (!cur.remove(pkg)) return
        prefs(context).edit().putString(KEY_HISTORY, cur.joinToString("")).apply()
    }

    /**
     * 是否把「内部存储」（/data/user/0/<pkg>）也纳入路径候选。
     * 只有 root 时才有意义，由 UI 层决定是否显示这个开关。
     */
    fun useInternal(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_INTERNAL, false)

    fun setUseInternal(context: Context, use: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_INTERNAL, use).apply()
    }

    /**
     * 当前应该用哪个路径 —— 供启动时恢复用。
     *
     * 有默认包名就用它的外部路径；没有则返回 null，
     * 由调用方回退到常规的 last_path。
     */
    fun effectiveBase(context: Context): String? {
        val pkg = defaultPackage(context) ?: return null
        // ⚠️ 这里不能靠 File.exists() 判断「外部能不能读」——
        //    Android 11+ 对 Android/data 下的路径恒为 false，
        //    会导致每次都错判成「只能用内部存储」。
        //    直接按用户的选择走：勾了内部才用内部。
        return if (useInternal(context)) {
            PackageResolver.internalBase(pkg)
        } else {
            PackageResolver.externalBase(pkg)
        }
    }
}
