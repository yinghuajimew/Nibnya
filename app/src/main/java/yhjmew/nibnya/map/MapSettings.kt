package yhjmew.nibnya.map

import android.content.Context
import android.content.SharedPreferences

/**
 * 地图相关设置的存取。
 *
 * ## 为什么集中一处
 *
 * 这几个值有 5 个使用点：设置页（读写）、[SaveTiles]（缓存与线程）、
 * [ChunkSurfaceCache]（缓存条数）、[MapView]（描边开关）、
 * [SeedTerrainSource]（种子层开关）。
 * 如果各写各的 `prefs.getXxx("map_xxx")`，键名拼错一次就是「设了不生效」，
 * 而且默认值容易三处不一致。全部收在这里，改默认值只动一处。
 *
 * ## 为什么修改后要重启地图页
 *
 * 缓存、线程池、种子层都是构造时创建的。改完立刻生效需要重建整个
 * `MapSession`，代价比「下次打开地图页生效」大得多。设置页因此显示
 * 「重启地图页后生效」，而不是假装即时生效。
 */
object MapSettings {

    private const val PREF = "nibnya_map"

    /** 瓦片缓存上限（MB）。 */
    const val CACHE_MB_MIN = 8
    const val CACHE_MB_MAX = 64
    const val CACHE_MB_DEFAULT = 20

    /** 区块缓存条数。每条约 1.5 KB。 */
    const val CHUNK_ENTRIES_MIN = 512
    const val CHUNK_ENTRIES_MAX = 16384
    const val CHUNK_ENTRIES_DEFAULT = 4096

    /** 渲染线程数。 */
    const val THREADS_MIN = 1
    const val THREADS_MAX = 4
    const val THREADS_DEFAULT = 2

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // ── 种子历史（2027-01-03）──

    const val SEED_HISTORY_LIMIT_MIN = 5
    const val SEED_HISTORY_LIMIT_MAX = 500
    const val SEED_HISTORY_LIMIT_DEFAULT = 50

    /** 种子历史保留条数（用户可在设置里调整，默认 50）。 */
    fun seedHistoryLimit(ctx: Context): Int =
        prefs(ctx).getInt("seed_history_limit", SEED_HISTORY_LIMIT_DEFAULT)
            .coerceIn(SEED_HISTORY_LIMIT_MIN, SEED_HISTORY_LIMIT_MAX)

    fun setSeedHistoryLimit(ctx: Context, n: Int) {
        prefs(ctx).edit()
            .putInt("seed_history_limit", n.coerceIn(SEED_HISTORY_LIMIT_MIN, SEED_HISTORY_LIMIT_MAX))
            .apply()
    }

    /** 一条种子历史：种子、是否手动输入、时间戳。 */
    data class SeedHistoryEntry(val seed: Long, val manual: Boolean, val time: Long)

    /**
     * 种子历史，最近使用的在前。
     * 存成 "seed|manual(0/1)|time" 每行一条的字符串 —— 条目少、
     * 结构简单，不用引入 JSON。
     */
    fun seedHistory(ctx: Context): List<SeedHistoryEntry> {
        val raw = prefs(ctx).getString("seed_history", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<SeedHistoryEntry>()
        for (line in raw.split('\n')) {
            val p = line.split('|')
            if (p.size < 3) continue
            val seed = p[0].toLongOrNull() ?: continue
            val manual = p[1] == "1"
            val time = p[2].toLongOrNull() ?: 0L
            out.add(SeedHistoryEntry(seed, manual, time))
        }
        return out
    }

    /** 记录一次种子预览：去重后放最前，并按上限裁剪。 */
    fun addSeedHistory(ctx: Context, seed: Long, manual: Boolean) {
        val limit = seedHistoryLimit(ctx)
        val list = seedHistory(ctx).filter { it.seed != seed }
        val out = ArrayList<SeedHistoryEntry>(limit)
        out.add(SeedHistoryEntry(seed, manual, System.currentTimeMillis()))
        for (e in list) {
            if (out.size >= limit) break
            out.add(e)
        }
        val raw = out.joinToString("\n") {
            "${it.seed}|${if (it.manual) 1 else 0}|${it.time}"
        }
        prefs(ctx).edit().putString("seed_history", raw).apply()
    }

    fun clearSeedHistory(ctx: Context) {
        prefs(ctx).edit().putString("seed_history", "").apply()
    }

    /** 修改保留数量后立刻按新上限裁剪已有历史。 */
    fun trimSeedHistory(ctx: Context, limit: Int = seedHistoryLimit(ctx)) {
        val list = seedHistory(ctx)
        if (list.size <= limit) return
        val raw = list.take(limit).joinToString("\n") {
            "${it.seed}|${if (it.manual) 1 else 0}|${it.time}"
        }
        prefs(ctx).edit().putString("seed_history", raw).apply()
    }

    // ── 瓦片缓存 ──

    fun cacheMb(ctx: Context): Int =
        prefs(ctx).getInt("cache_mb", CACHE_MB_DEFAULT)
            .coerceIn(CACHE_MB_MIN, CACHE_MB_MAX)

    fun setCacheMb(ctx: Context, mb: Int) {
        prefs(ctx).edit().putInt("cache_mb", mb.coerceIn(CACHE_MB_MIN, CACHE_MB_MAX)).apply()
    }

    /**
     * 是否保留地图工作副本（`Works/working_db_map_*`）。
     *
     * ## 默认开启
     * 开着才能做增量同步：下次打开同一存档只复制变化的文件。
     * 关掉后每次打开都全量复制（几百 MB），第二次打开明显变慢。
     *
     * 与「保留工作副本」（编辑器自己的 `working_db_*`）**不是同一个东西**：
     *   · working_db_*  → 编辑器打开存档时的可写副本，可能含未保存的编辑
     *   · working_db_map_* → 地图页的只读快照，随时可重建
     */
    fun keepMapCopies(ctx: Context): Boolean =
        prefs(ctx).getBoolean("keep_map_copies", true)

    fun setKeepMapCopies(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("keep_map_copies", on).apply()
    }

    // ── 瓦片磁盘缓存（U3，2026-12-07）──

    /**
     * 是否把瓦片写到磁盘。
     *
     * 默认**关闭**：一张探索范围大的图可能占几百 MB，
     * 用户没主动打开的话不该替他吃这个空间。
     *
     * 打开后第二次看同一张图几乎是瞬间铺满 —— 省掉重新解析
     * 几百个区块的时间。
     */
    fun diskCacheEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("disk_cache", false)

    fun setDiskCacheEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("disk_cache", on).apply()
    }

    /** 磁盘缓存上限（MB）。超出后按最久未用淘汰整个存档目录。 */
    const val DISK_MB_MIN = 64
    const val DISK_MB_MAX = 2048
    const val DISK_MB_DEFAULT = 512

    fun diskCacheMb(ctx: Context): Int =
        prefs(ctx).getInt("disk_cache_mb", DISK_MB_DEFAULT)
            .coerceIn(DISK_MB_MIN, DISK_MB_MAX)

    fun setDiskCacheMb(ctx: Context, mb: Int) {
        prefs(ctx).edit().putInt("disk_cache_mb", mb.coerceIn(DISK_MB_MIN, DISK_MB_MAX)).apply()
    }

    // ── 区块缓存条数 ──

    fun chunkEntries(ctx: Context): Int =
        prefs(ctx).getInt("chunk_entries", CHUNK_ENTRIES_DEFAULT)
            .coerceIn(CHUNK_ENTRIES_MIN, CHUNK_ENTRIES_MAX)

    fun setChunkEntries(ctx: Context, n: Int) {
        prefs(ctx).edit()
            .putInt("chunk_entries", n.coerceIn(CHUNK_ENTRIES_MIN, CHUNK_ENTRIES_MAX))
            .apply()
    }

    // ── 线程数 ──

    fun threads(ctx: Context): Int =
        prefs(ctx).getInt("threads", THREADS_DEFAULT)
            .coerceIn(THREADS_MIN, THREADS_MAX)

    fun setThreads(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("threads", n.coerceIn(THREADS_MIN, THREADS_MAX)).apply()
    }

    // ── 种子层 ──

    /**
     * 是否显示种子地形层（底层群系推演）。
     *
     * 关掉能省一半 CPU —— 种子层是纯 C 计算，不吃 IO 但吃 CPU。
     * 低端机上关掉之后拖动会明显顺滑。
     */
    fun seedLayerEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("seed_layer", true)

    fun setSeedLayerEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("seed_layer", on).apply()
    }

    // ── 维度 ──

    /** 主世界 */
    const val DIM_OVERWORLD = 0

    /** 下界 */
    const val DIM_NETHER = 1

    /** 末地 */
    const val DIM_END = 2

    /**
     * 上次查看的维度。
     *
     * 与「存档」无关：用户在 A 存档看下界，换到 B 存档仍然从下界开始，
     * 因为「我正在看哪个维度」是操作习惯，不是存档属性。
     */
    /*
     * ⚠️ 不再 coerceIn(0, 2)（2026-12-18）。
     *
     * 以前写死三个维度，现在存档可能带自定义维度（模组 / 插件），
     * 维度号可以是 3、4…… 如果还夹到 2，用户刚切到 dim 3，
     * 下次进地图页又被拉回末地 —— 看起来像「切了没用」。
     */
    fun dimension(ctx: Context): Int =
        prefs(ctx).getInt("map_dim", DIM_OVERWORLD).coerceIn(0, 255)

    fun setDimension(ctx: Context, dim: Int) {
        prefs(ctx).edit().putInt("map_dim", dim).apply()
    }

    // ── 状态气泡 ──

    /** 气泡停留秒数的最小值（0 = 不自动消失，由下一次消息顶掉） */
    const val STATUS_SECONDS_MIN = 0

    /** 气泡停留秒数的最大值 */
    const val STATUS_SECONDS_MAX = 30

    /**
     * 状态气泡停留秒数。0 表示一直显示到被新消息替换。
     *
     * 默认 3 秒：状态行一次只有一条，3 秒足够读完又不挡地图。
     */
    fun statusSeconds(ctx: Context): Int =
        prefs(ctx).getInt("map_status_seconds", 3).coerceIn(STATUS_SECONDS_MIN, STATUS_SECONDS_MAX)

    fun setStatusSeconds(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt("map_status_seconds", v).apply()
    }

    /** 气泡位置：0 左上 / 1 右上 / 2 左下 / 3 右下。 */
    const val CORNER_TOP_START = 0
    const val CORNER_TOP_END = 1
    const val CORNER_BOTTOM_START = 2
    const val CORNER_BOTTOM_END = 3

    fun statusCorner(ctx: Context): Int =
        prefs(ctx).getInt("map_status_corner", CORNER_TOP_START).coerceIn(0, 3)

    fun setStatusCorner(ctx: Context, corner: Int) {
        prefs(ctx).edit().putInt("map_status_corner", corner).apply()
    }

    // ── 描边（两条线各自独立）──

    /**
     * 粉色线：玩家真正加载过的区块。
     *
     * 键名用 `boundary_loaded`。旧版本只有一个 `boundary` 开关，
     * 这里不迁移它 —— 旧值不分青红皂白，迁过来只会让「本来关着的人
     * 突然多出一条青色线」，不如都回到默认全开。
     */
    fun loadedBoundaryEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("boundary_loaded", true)

    fun setLoadedBoundaryEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("boundary_loaded", on).apply()
    }

    /**
     * 青色线：玩家拖动浏览过的范围（含没加载的区块）。
     *
     * 默认**关闭**。理由：它严格对齐瓦片边界，看起来是大矩形，
     * 对多数人来说是噪声；想看「我扫到哪」时再打开。
     */
    fun visitedBoundaryEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("boundary_visited", false)

    fun setVisitedBoundaryEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("boundary_visited", on).apply()
    }

    // ── 预加载半径（已有功能，原先未持久化）──

    const val PRELOAD_AUTO = -1

    /**
     * 「记住选区」（2026-12-17）。
     *
     * 默认 false：做完一次操作后把选区清空，下次操作不用先手动取消。
     * 用户原话：「我希望应用完之后不会在记住上一步用户所选择的区域，
     * 如果用户要记住的话，那么得弄一个开关给他」。
     */
    fun rememberSelection(ctx: Context): Boolean =
        prefs(ctx).getBoolean("map_remember_selection", false)

    fun setRememberSelection(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("map_remember_selection", on).apply()
    }

    /**
     * 「覆盖已加载的区块」（2026-12-17）。
     *
     * 默认 true。false 时批量改群系会**跳过**已经有群系数据的区块，
     * 只写那些没有群系数据的（未探索）区块。
     *
     * 用户原话：「可以多一个开关，是否要覆盖掉已经加载的区块」。
     */
    fun overwriteLoadedChunks(ctx: Context): Boolean =
        prefs(ctx).getBoolean("map_overwrite_loaded_chunks", true)

    fun setOverwriteLoadedChunks(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("map_overwrite_loaded_chunks", on).apply()
    }

    /**
     * 屏幕中心准星（2026-12-20）。
     *
     * 默认**关闭**。用户原话：「默认是不开启十字功能」。
     *
     * 开启后屏幕正中画一个十字，长按它附近等于「操作准星指着的那一格」；
     * 关闭时只是一张普通的地图，长按哪里就是哪里。
     */
    fun crosshairEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("map_crosshair", false)

    fun setCrosshairEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("map_crosshair", on).apply()
    }

    // ── 初始地图位置（2026-12-20，参考 BedrockMap）──

    /** 打开地图时定位到哪。 */
    const val ANCHOR_ORIGIN = 0      // 主世界坐标原点 (0,0)
    const val ANCHOR_SPAWN = 1       // 世界出生点（SpawnX/Z）
    const val ANCHOR_PLAYER = 2      // 本地玩家当前位置

    /**
     * 初始地图位置，默认**世界出生点**。
     *
     * BedrockMap 的「初始地图位置」有三个选项：主世界坐标原点 /
     * 世界出生点 / 本地玩家。以前这里是写死的「出生点优先，
     * 兜底包围盒中心」，用户没法改。
     */
    fun anchorMode(ctx: Context): Int =
        prefs(ctx).getInt("anchor_mode", ANCHOR_SPAWN)
            .coerceIn(ANCHOR_ORIGIN, ANCHOR_PLAYER)

    fun setAnchorMode(ctx: Context, mode: Int) {
        prefs(ctx).edit().putInt("anchor_mode", mode.coerceIn(ANCHOR_ORIGIN, ANCHOR_PLAYER)).apply()
    }

    fun preloadRadius(ctx: Context): Int =
        prefs(ctx).getInt("preload_radius", PRELOAD_AUTO)

    fun setPreloadRadius(ctx: Context, radius: Int) {
        prefs(ctx).edit().putInt("preload_radius", radius).apply()
    }

    // ── 结构传送指令的默认 Y（2026-12-29）──

    /**
     * 很多结构（Chunkbase 里本来就没有 Y）：种子推演给不出高度。
     *
     * 用户决定：
     *   · 没有 Y 的结构，传送指令里用 `~`（按玩家当前高度）——
     *     如 `/tp @s 2712 ~ 5432`
     *   · 也可以在设置里预先设一个默认 Y；设了就优先用它
     *     （仍然不会影响那些自己有准确 Y 的结构，比如矿脉）
     *
     * NO_TP_Y = 关闭（使用 ~）。
     */
    const val NO_TP_Y = -1000
    const val TP_Y_MIN = -64
    const val TP_Y_MAX = 320

    fun tpDefaultY(ctx: Context): Int {
        val v = prefs(ctx).getInt("tp_default_y", NO_TP_Y)
        if (v == NO_TP_Y) return NO_TP_Y
        return v.coerceIn(TP_Y_MIN, TP_Y_MAX)
    }

    fun setTpDefaultY(ctx: Context, y: Int) {
        val v = if (y == NO_TP_Y) NO_TP_Y else y.coerceIn(TP_Y_MIN, TP_Y_MAX)
        prefs(ctx).edit().putInt("tp_default_y", v).apply()
    }

}
