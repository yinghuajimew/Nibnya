package yhjmew.nibnya.world

import org.json.JSONObject
import java.io.File
import yhjmew.nibnya.util.AppLogger

/**
 * 工作副本（`Works/working_db_*`）的会话元数据（2026-12-03）。
 *
 * ## 为什么放在**同级**而不是副本目录里
 * 写回有三条路径（直接复制 / SAF 替换 / Shizuku 原子替换），
 * 都是「把整个工作副本目录当成 db 复制过去」。
 * 如果元数据在目录里，它会被一起写进 Minecraft 的 `db/` ——
 * 那是游戏自己的 LevelDB 目录，多一个无关文件轻则被忽略、
 * 重则被某些版本当成损坏。
 *
 * 放同级（`working_db_123.session.json` 而不是 `working_db_123/`），
 * 三条写回路径**一行都不用改**：
 * ```
 * Works/
 * ├── working_db_1720000000/              ← 纯 db，可以直接整体复制
 * └── working_db_1720000000.session.json
 * ```
 *
 * ## 为什么需要它
 * 目录名只有时间戳，无法回答「这是哪个存档的副本」。
 * 开关打开后副本要跨会话存活，就必然要能认出来 ——
 * 否则下次打开只能靠猜，猜错就是把 A 存档的数据写进 B。
 */
object SessionStore {

    /** 元数据文件后缀：`working_db_<ts>.session.json` */
    private const val SUFFIX = ".session.json"

    /** 格式版本。字段改名时靠它做迁移。 */
    private const val VERSION = 1

    data class SessionMeta(
        /** 世界文件夹名（如 `-w14OU6m5Gk=`） */
        val worldFolder: String,
        /** 世界显示名，仅用于日志与调试 */
        val worldName: String,
        /**
         * 存档所在根目录（带尾斜杠）。
         *
         * 多开 / 「显示所有」下同一个 `worldFolder` 可能在多个安装里都有，
         * 光靠文件夹名会认错。根目录 + 文件夹名才能唯一定位。
         */
        val basePath: String,
        /** 所属安装包名；旧版路径为空串 */
        val ownerPackage: String,
        /** 副本创建时间（毫秒） */
        val createdAt: Long,
        /**
         * 打开存档时游戏侧数据的**快指纹**（文件数 + 总字节 + level.dat 的 size/mtime）。
         *
         * 比对时先比这个 —— 计算几乎零成本，99% 的情况靠它判断。
         */
        val baseline: String,

        /**
         * 同一时刻的**深指纹**（含 `db/CURRENT` 与 `MANIFEST-*` 的内容哈希）。
         *
         * ⚠️ 必须和 [baseline] 分开存。
         *
         * 快指纹和深指纹是两种不同格式的字符串，拿深指纹去比快指纹
         * **永远不相等** —— 那样每次打开都会误报「存档被改过」。
         * 所以两者各存一份，比对时同层相比。
         */
        val baselineDeep: String = "",
    )

    // ============================================
    // 写 / 读 / 删
    // ============================================

    /**
     * 写入（覆盖）某个工作副本的元数据。
     *
     * @param worksDir   `Works/` 根
     * @param workDirName 工作副本目录名（`working_db_<ts>`，**不含** Works/ 前缀）
     */
    fun write(
        worksDir: File,
        workDirName: String,
        worldFolder: String,
        worldName: String,
        basePath: String,
        ownerPackage: String,
        baselineQuick: String,
        baselineDeep: String,
    ) {
        try {
            val obj = JSONObject().apply {
                put("v", VERSION)
                put("worldFolder", worldFolder)
                put("worldName", worldName)
                put("basePath", basePath)
                put("ownerPackage", ownerPackage)
                put("createdAt", System.currentTimeMillis())
                put("baseline", baselineQuick)
                put("baselineDeep", baselineDeep)
            }
            val f = metaFileOf(worksDir, workDirName)
            f.writeText(obj.toString())
            AppLogger.debug(
                "SessionStore",
                "写入元数据：${f.name}（$worldFolder @ $basePath）"
            )
        } catch (e: Exception) {
            // 元数据写不进去不该让整个打开流程失败 —— 退回旧行为
            // （下次打开会当作没有副本，重新复制一份）
            AppLogger.warn("SessionStore", "元数据写入失败：${e.message}")
        }
    }

    /** 读某份工作副本的元数据；不存在或损坏返回 null。 */
    fun read(worksDir: File, workDirName: String): SessionMeta? {
        return try {
            val f = metaFileOf(worksDir, workDirName)
            if (!f.exists() || f.length() == 0L) return null
            val obj = JSONObject(f.readText())
            val folder = obj.optString("worldFolder")
            // 没有 worldFolder 的元数据等于没有 —— 认不出存档就没法安全复用
            if (folder.isBlank()) return null
            SessionMeta(
                worldFolder = folder,
                worldName = obj.optString("worldName"),
                basePath = obj.optString("basePath"),
                ownerPackage = obj.optString("ownerPackage"),
                createdAt = obj.optLong("createdAt", 0),
                baseline = obj.optString("baseline"),
                baselineDeep = obj.optString("baselineDeep"),
            )
        } catch (e: Exception) {
            AppLogger.warn("SessionStore", "元数据读取失败($workDirName)：${e.message}")
            null
        }
    }

    /**
     * 找出属于某个存档的现有副本。
     *
     * 匹配条件是 **basePath + worldFolder 都相同**：
     * 只看文件夹名会在多开时认错安装 —— 两个安装里都有
     * `-w14OU6m5Gk=` 是常有的事。
     *
     * 有多份时取 `createdAt` 最大的那份：旧的通常是被放弃的实验。
     *
     * @return 工作副本目录 + 元数据；没有则 null
     */
    fun findForWorld(
        worksDir: File,
        worldFolder: String,
        basePath: String,
    ): Pair<File, SessionMeta>? {
        if (!worksDir.exists()) return null
        val target = normalize(basePath)
        var bestDir: File? = null
        var bestMeta: SessionMeta? = null

        worksDir.listFiles()?.forEach { f ->
            if (!f.isFile || !f.name.endsWith(SUFFIX)) return@forEach
            val dirName = f.name.removeSuffix(SUFFIX)
            val dir = File(worksDir, dirName)

            if (!dir.exists() || !dir.isDirectory) {
                // 目录没了，元数据是孤儿 —— 顺手清掉
                f.delete()
                return@forEach
            }

            val meta = read(worksDir, dirName) ?: return@forEach
            if (meta.worldFolder != worldFolder) return@forEach
            if (normalize(meta.basePath) != target) return@forEach

            if (bestMeta == null || meta.createdAt > bestMeta.createdAt) {
                bestDir = dir
                bestMeta = meta
            }
        }

        val d = bestDir ?: return null
        return d to (bestMeta ?: return null)
    }

    /** 删除某份工作副本的元数据（副本被丢弃时调用）。 */
    fun delete(worksDir: File, workDirName: String) {
        try {
            metaFileOf(worksDir, workDirName).delete()
        } catch (_: Exception) {
        }
    }

    /** 列出所有**有元数据**的工作副本目录名。没有元数据的属于旧版残留。 */
    fun allWorkDirs(worksDir: File): List<String> {
        if (!worksDir.exists()) return emptyList()
        return worksDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(SUFFIX) }
            ?.map { it.name.removeSuffix(SUFFIX) }
            ?: emptyList()
    }

    // ============================================
    // 内部
    // ============================================

    private fun metaFileOf(worksDir: File, workDirName: String): File =
        File(worksDir, "$workDirName$SUFFIX")

    /** 路径归一化：去掉空白与尾斜杠，便于比较「同一个根」。 */
    private fun normalize(path: String): String = path.trim().trimEnd('/')
}
