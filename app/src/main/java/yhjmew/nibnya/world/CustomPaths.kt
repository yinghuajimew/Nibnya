package yhjmew.nibnya.world

import android.content.Context
import android.content.SharedPreferences

/**
 * 用户自定义的存档扫描根目录（2026-12-17）。
 *
 * ## 为什么改成「列表」
 * 用户原话：「自定义路径实际上可以像 BedrockMap，相当于就是像选择应用
 * 那样是多个的，也可以单个，也能被全部进行扫描」。
 *
 * 以前只有一个自定义路径（`map_custom_path`），换成另一个就把前一个
 * 丢了 —— 但一个玩家可能同时有：共存版的目录、网易版目录、
 * 自己从别处导出的存档目录。只能填一个的框，等于逼他每次重填。
 *
 * ## 存储
 * 用 JSON 数组存，而不是多个 key —— 条目数量不定，且要保序。
 *
 * ## 路径规范化
 * 统一带尾斜杠（`/a/b/`）。否则 `/a/b` 和 `/a/b/` 会被当成两条，
 * 「重复」判断就失效了。
 */
object CustomPaths {

    private const val KEY = "map_custom_paths"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("nibnya_map", Context.MODE_PRIVATE)

    /** 规范化：去空白、去尾斜杠、补回一个。 */
    fun normalize(path: String): String {
        var p = path.trim()
        if (p.isEmpty()) return ""
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        // file:// / content:// 不做尾斜杠处理（SAF 另有入口）
        if (p.startsWith("content://") || p.startsWith("file://")) return p
        return "$p/"
    }

    /**
     * 当前所有自定义路径（已规范化、已去重、保序）。
     */
    fun list(ctx: Context): List<String> {
        val raw = prefs(ctx).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = normalize(arr.optString(i, ""))
                if (s.isNotEmpty() && !out.contains(s)) out.add(s)
            }
            out
        } catch (_: Throwable) {
            // 存坏了就当没有 —— 不能因为一条坏 JSON 让「路径」整页打不开
            emptyList()
        }
    }

    private fun save(ctx: Context, list: List<String>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    /**
     * 加一条。重复时返回 false，并且**不重复加**。
     *
     * @return true = 新增成功；false = 路径为空或已存在
     */
    fun add(ctx: Context, path: String): Boolean {
        val p = normalize(path)
        if (p.isEmpty()) return false
        val cur = list(ctx)
        if (cur.contains(p)) return false
        save(ctx, cur + p)
        return true
    }

    fun remove(ctx: Context, path: String) {
        val p = normalize(path)
        save(ctx, list(ctx).filter { it != p })
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }

    /** 某条路径是否已经存在（用于「重复」提示）。 */
    fun contains(ctx: Context, path: String): Boolean =
        list(ctx).contains(normalize(path))
}
