package yhjmew.nibnya.world

import java.io.File

/**
 * `Works/` 下各类工作目录的命名规则（2026-12-19）。
 *
 * ## 为什么要有这个对象
 * 以前地图页自己复制的那份叫 `map_db_<hash>`，编辑器的工作副本叫
 * `working_db_<时间戳>`。两者其实是**同一种东西**（某个存档 db 的完整
 * 副本），名字不同只带来麻烦：
 *   · 用户看着两个前缀，以为它们没关系
 *   · 每处清理逻辑都要各写一遍 `startsWith`
 *   · 新增一条链路时总会漏掉其中一个
 *
 * 用户原话：「找到 map_db 有关的这个我的建议是通通改成 working_db，
 * 或者走 working_db，删掉 map_db」。所以统一到 `working_db_` 前缀，
 * 用中段区分来源：
 *
 * ```
 * working_db_<时间戳>          编辑器的工作副本（可写，可能含未保存编辑）
 * working_db_map_<存档哈希>     地图会话的工作副本（跨会话保留，增量同步）
 * working_db_map_tmp_<时间戳>   地图会话的临时副本（关闭「保留」时用，用完即删）
 * ```
 *
 * ## 判断顺序很重要
 * `working_db_map_` 本身以 `working_db_` 开头，所以
 * [isEditorCopy] 必须先排除 [isMapCopy]，否则地图副本会被当成
 * 编辑器的、被编辑器的清理逻辑删掉。
 */
object WorksDirs {

    /** 编辑器工作副本的前缀。 */
    const val EDITOR_PREFIX = "working_db_"

    /** 地图会话工作副本的前缀（2026-12-19 前叫 `map_db_`）。 */
    const val MAP_PREFIX = "working_db_map_"

    /** 地图会话临时副本的前缀；会话结束即删。 */
    const val MAP_TMP_PREFIX = "working_db_map_tmp_"

    /** 旧版地图副本前缀。只用于识别与清理，不再新建。 */
    const val LEGACY_MAP_PREFIX = "map_db_"

    /** 旧版临时地图副本前缀。 */
    const val LEGACY_MAP_TMP_PREFIX = "map_db_tmp_"

    /** 是不是地图会话的副本（含临时）。 */
    fun isMapCopy(name: String): Boolean =
        name.startsWith(MAP_PREFIX) || name.startsWith(LEGACY_MAP_PREFIX)

    /** 是不是地图会话的**临时**副本（用完即删）。 */
    fun isMapTemporary(name: String): Boolean =
        name.startsWith(MAP_TMP_PREFIX) || name.startsWith(LEGACY_MAP_TMP_PREFIX)

    /** 是不是编辑器的工作副本。 */
    fun isEditorCopy(name: String): Boolean =
        name.startsWith(EDITOR_PREFIX) && !isMapCopy(name)

    /** 稳定的地图副本目录名：按存档哈希。 */
    fun mapDirName(stableId: String): String = MAP_PREFIX + stableId

    /** 临时地图副本目录名。 */
    fun mapTempDirName(timestamp: Long): String = MAP_TMP_PREFIX + timestamp

    /**
     * 把旧版 `map_db_*` 目录改名为新前缀（只改目录名，不动内容）。
     *
     * 第一次升级后打开地图时跑一次；成功返回新目录，失败（比如没权限）
     * 返回 null，调用方退回「重新复制一份」。
     *
     * 元数据文件（`<目录名>.session.json`）也要跟着改 ——
     * 否则 SessionStore 按新名字找不到它，等于白登记。
     */
    fun migrateLegacy(dir: File): File? {
        val name = dir.name
        if (!name.startsWith(LEGACY_MAP_PREFIX)) return null
        val target = File(dir.parentFile, MAP_PREFIX + name.removePrefix(LEGACY_MAP_PREFIX))
        if (target.exists()) return null
        return try {
            if (!dir.renameTo(target)) return null
            // 元数据：<old>.session.json → <new>.session.json
            val parent = dir.parentFile
            val oldMeta = File(parent, "$name.session.json")
            if (oldMeta.isFile) {
                oldMeta.renameTo(File(parent, "${target.name}.session.json"))
            }
            target
        } catch (_: Throwable) {
            null
        }
    }
}
