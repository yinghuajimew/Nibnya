package yhjmew.nibnya.map

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 维度配置表（2026-12-18）。
 *
 * ## 为什么要有这张表（参考 NaroX）
 *
 * 之前维度是**写死**的三个（主世界/下界/末地）。但 Bedrock 里维度其实
 * 是「行为包 / 世界设置里的条目」决定的 —— 可以有第四个、第五个
 * （模组、附加包、实验性功能）。NaroX 的做法是维护一张**可编辑的
 * 维度配置表**：
 *
 * ```
 * name            名称
 * type            维度类型 id（0 主世界 / 1 下界 / 2 末地 / 3,4… 自定义）
 * defaultHeight   默认高度
 * maxHeight       最大高度
 * minHeight       最低高度
 * ```
 *
 * 这张表同时回答了三个问题：
 *
 * ```
 * ① 维度菜单里列哪些维度
 * ② 每个维度的显示名
 * ③ 每个维度要扫哪些子区块层（由 min/max 高度换算成 yIndex）
 * ```
 *
 * 表的来源有三个，按优先级：
 * ```
 * ① 用户在这台设备上编辑过的（存在 prefs 里）
 * ② 存档里实际扫描到的维度（ChunkIndex.dimensions）—— 只补 id，名字用「维度 N」
 * ③ 内置默认三项
 * ```
 * 第 ② 项是 NaroX 没有的：它从配置文件读，我们再加一条「扫描存档」，
 * 这样即使配置文件没写到的维度也能被看到。
 *
 * ## 为什么是「能被编辑器创建出来的」
 * 用户原话：「自定义维度你可以看看 narox 就在工作区里面，你看他是怎么
 * 实现的……实际上是能让编辑器创建出来的」。
 *
 * 也就是：维度不一定要在存档里先存在 —— 用户可以在这张表里先加一条
 * （比如类型 3 的「暮色森林」），再去地图里切到它。没有区块时显示空视图，
 * 之后游戏生成了区块，地图就能正常显示。
 *
 * ## 默认值
 * 与 NaroX 的兜底一致：
 * ```
 * 0 主世界   -64 .. 320   （1.18+ 高度 384）
 * 1 下界       0 .. 128
 * 2 末地       0 .. 256
 * ```
 */
object DimensionConfig {

    private const val PREF = "nibnya_map"
    private const val KEY = "dim_config"

    /**
     * 一条维度配置。
     *
     * @param id            维度类型 id（Bedrock 的 dim 字段，0/1/2/3…）
     * @param name          显示名（空 = 用内置名 / 维度 N）
     * @param defaultHeight 默认高度
     * @param maxHeight     最大高度（含）
     * @param minHeight     最低高度（含）
     */
    data class Entry(
        val id: Int,
        val name: String = "",
        val defaultHeight: Int = 64,
        val maxHeight: Int = 320,
        val minHeight: Int = -64,
    ) {
        /**
         * 子区块 yIndex 范围。
         *
         * 子区块每个 16 层，yIndex = floorDiv(高度, 16)：
         *   主世界 -64..320 → -4..20（320 是开区间上界，所以 -4..19）
         *   下界   0..128   → 0..7
         *   末地   0..256   → 0..15
         *
         * 这一步与 NaroX 的 `C1420.m7736(i) = i >> 4` 等价
         * （对负数右移也是 floor 语义）。
         */
        val subChunkMin: Int get() = Math.floorDiv(minHeight, 16)

        val subChunkMax: Int
            get() {
                /*
                 * maxHeight 是「最高能到哪」（不是含端点的层）。
                 * 320 表示世界最高 y=319 → 319>>4 = 19。
                 */
                val top = maxHeight - 1
                return Math.floorDiv(top, 16)
            }
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 内置默认三项（NaroX 的兜底表）。 */
    fun defaults(): List<Entry> = listOf(
        Entry(0, "", 64, 320, -64),
        Entry(1, "", 64, 128, 0),
        Entry(2, "", 64, 256, 0),
    )

    /**
     * 当前配置表。
     *
     * 没有存过 → 内置默认；存坏了 → 回退默认（不能让一条坏 JSON
     * 把整个维度菜单打不开）。
     */
    fun list(ctx: Context): List<Entry> {
        val raw = prefs(ctx).getString(KEY, null)
        if (raw.isNullOrBlank()) return defaults()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Entry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val e = Entry(
                    id = o.optInt("id", Int.MIN_VALUE),
                    name = o.optString("name", ""),
                    defaultHeight = o.optInt("defaultHeight", 64),
                    maxHeight = o.optInt("maxHeight", 320),
                    minHeight = o.optInt("minHeight", -64),
                )
                if (e.id == Int.MIN_VALUE) continue
                if (out.none { it.id == e.id }) out.add(e)
            }
            // 主世界（0）必须始终存在 —— 没有它就没有默认视图
            if (out.none { it.id == 0 }) out.add(0, defaults().first())
            out
        } catch (_: Throwable) {
            defaults()
        }
    }

    fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("name", e.name)
                put("defaultHeight", e.defaultHeight)
                put("maxHeight", e.maxHeight)
                put("minHeight", e.minHeight)
            })
        }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    /** 恢复默认（只保留 0/1/2）。 */
    fun reset(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }

    /**
     * 加一条维度。
     *
     * @return false = id 已存在（同一张表里维度 id 必须唯一，NaroX 也一样）
     */
    fun add(ctx: Context, entry: Entry): Boolean {
        val cur = list(ctx)
        if (cur.any { it.id == entry.id }) return false
        save(ctx, cur + entry)
        return true
    }

    fun update(ctx: Context, entry: Entry) {
        val cur = list(ctx).map { if (it.id == entry.id) entry else it }
        save(ctx, cur)
    }

    /** 删除一条。id 0（主世界）不能删。 */
    fun remove(ctx: Context, id: Int): Boolean {
        if (id == 0) return false
        val cur = list(ctx)
        if (cur.none { it.id == id }) return false
        save(ctx, cur.filter { it.id != id })
        return true
    }

    /** 上移 / 下移（delta = -1 / +1）。返回是否真的动了。 */
    fun move(ctx: Context, id: Int, delta: Int): Boolean {
        val cur = list(ctx).toMutableList()
        val i = cur.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in cur.indices) return false
        val t = cur[i]; cur[i] = cur[j]; cur[j] = t
        save(ctx, cur)
        return true
    }

    /** 找一条配置；没有就返回 null。 */
    fun find(ctx: Context, id: Int): Entry? = list(ctx).firstOrNull { it.id == id }

    /**
     * 某维度的子区块 yIndex 范围（给 ChunkReader 扫描用）。
     *
     * 配置里没有的维度 → 用主世界范围兜底（扫多点只是几次 miss，不会错）。
     */
    fun subChunkRange(ctx: Context, dim: Int): IntRange {
        val e = find(ctx, dim) ?: return Math.floorDiv(-64, 16)..Math.floorDiv(319, 16)
        return e.subChunkMin..e.subChunkMax
    }

    /**
     * 把本表装到 [ChunkReader] 上（2026-12-18）。
     *
     * ChunkReader 是只读工具，构造点有七八处（BiomeMask / ColumnProbe /
     * SaveTiles / MapSession…）。逐个传 ctx 不现实，所以用一条全局
     * 解析器 —— 和 NaroX 的静态表 `f6902` 是同一个思路。
     * 单进程只有一个地图页，全局不会打架。
     */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        ChunkReader.subChunkRangeResolver = { dim -> subChunkRange(app, dim) }
    }
}
