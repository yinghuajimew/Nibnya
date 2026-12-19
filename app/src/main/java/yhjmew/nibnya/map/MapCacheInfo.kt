package yhjmew.nibnya.map

import android.content.Context
import yhjmew.nibnya.world.WorksDirs
import java.io.File

/**
 * 地图缓存的总览与清理（2026-12-13）。
 *
 * ## 为什么需要这个界面
 * 地图页会在磁盘上留下三类东西，用户看不到、也不知道能不能删：
 *
 * ```
 * Works/working_db_map_<hash>/  工作副本（增量同步用，删了下次要全量重抄）
 * Works/tiles/           瓦片磁盘缓存（删了只是重算）
 * Works/map_level_*.dat  中转的 level.dat
 * ```
 *
 * 长期用下来可能几个 GB。给一个能看见、能清的地方，
 * 比让用户去翻 Android/data 强得多。
 *
 * ## 分类
 * 分开统计是为了让用户知道「删了会付出什么代价」：
 *   · 工作副本 → 删了下次打开变慢（要重新复制整个 db）
 *   · 瓦片缓存 → 删了只是重新生成，代价小
 */
object MapCacheInfo {

    /** 各类缓存的占用（字节）。 */
    class Breakdown(
        val workCopies: Long,
        val tiles: Long,
        val tempLevelDat: Long,
        /** 临时工作副本（working_db_* / mcworld_*）—— 用完该删的。 */
        val tempCopies: Long = 0L,
    ) {
        val total: Long get() = workCopies + tiles + tempLevelDat + tempCopies
    }

    /**
     * 统计当前占用。
     *
     * ⚠️ 要遍历目录，必须在 IO 线程调用。
     */
    fun measure(ctx: Context, worksRoot: File): Breakdown {
        val copies = try {
            worksRoot.listFiles()
                ?.filter { it.isDirectory && WorksDirs.isMapCopy(it.name) &&
                    !WorksDirs.isMapTemporary(it.name) }
                ?.sumOf { dirSize(it) } ?: 0L
        } catch (_: Throwable) {
            0L
        }

        val tiles = try {
            dirSize(File(worksRoot, "tiles"))
        } catch (_: Throwable) {
            0L
        }

        val tempDat = try {
            worksRoot.listFiles()
                ?.filter { it.isFile && it.name.startsWith("map_level_") }
                ?.sumOf { it.length() } ?: 0L
        } catch (_: Throwable) {
            0L
        }

        /*
         * 临时工作副本（2026-12-17）。
         *
         * working_db_* 是传送/改群系的中间产物，mcworld_* 是解包出来的
         * 世界目录。它们都不该长期留着 —— 但之前既不统计也不清理，
         * 用户只看到「存储一直在涨」。
         */
        val tempCopies = try {
            worksRoot.listFiles()
                ?.filter { it.isDirectory && (
                    WorksDirs.isEditorCopy(it.name) ||
                        WorksDirs.isMapTemporary(it.name) ||
                        it.name.startsWith("mcworld_")
                    ) }
                ?.sumOf { dirSize(it) } ?: 0L
        } catch (_: Throwable) {
            0L
        }

        return Breakdown(copies, tiles, tempDat, tempCopies)
    }

    /**
     * 清理瓦片缓存。
     *
     * 代价最小 —— 下次打开地图会重新生成，只是慢一点。
     */
    fun clearTiles(worksRoot: File): Boolean = try {
        File(worksRoot, "tiles").deleteRecursively()
    } catch (_: Throwable) {
        false
    }

    /**
     * 清理全部工作副本。
     *
     * ⚠️ 代价最大：下次打开任何世界都要重新复制整个 `db/`。
     *
     * ## 不删 working_db_*（2026-12-18）
     * 地图现在**直接借用**编辑器的工作副本（[MapSession.sharedFromEditor]）。
     * 如果把 working_db_* 也清掉，那不仅让编辑器丢失未保存的编辑，
     * 还会让地图会话握着一个刚被删掉的目录（句柄悬空）。
     *
     * 所以这里只清「地图自己复制出来的」working_db_map_* 与 mcworld_*；
     * 编辑器的 working_db_<ts> 归编辑器管（它有自己的过期策略）。
     *
     * @param keep 当前正在使用的目录名；为 null 表示全清
     */
    fun clearWorkCopies(worksRoot: File, keep: String? = null): Boolean = try {
        worksRoot.listFiles()
            ?.filter { it.isDirectory && (
                WorksDirs.isMapCopy(it.name) ||
                    it.name.startsWith("mcworld_")
                ) }
            ?.filter { it.name != keep }
            ?.forEach { it.deleteRecursively() }
        true
    } catch (_: Throwable) {
        false
    }

    /** 清掉中转的 level.dat（安全：随时可重新复制）。 */
    fun clearTempLevelDat(worksRoot: File): Boolean = try {
        worksRoot.listFiles()
            ?.filter { it.isFile && it.name.startsWith("map_level_") }
            ?.forEach { it.delete() }
        true
    } catch (_: Throwable) {
        false
    }

    /** 目录总字节数。 */
    private fun dirSize(dir: File): Long = try {
        if (!dir.exists()) 0L
        else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Throwable) {
        0L
    }

    /** 把字节数格式化成易读文本。 */
    fun format(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
        else -> "%.2f GB".format(bytes / 1024.0 / 1024 / 1024)
    }
}
