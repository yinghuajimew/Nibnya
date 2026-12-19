package yhjmew.nibnya.world

import java.io.File
import java.security.MessageDigest

/**
 * 存档「有没有被游戏动过」的快速判定（2026-12-03）。
 *
 * ## 要解决的问题
 * 工作副本可以跨会话保留后，用户完全可能：
 *   打开编辑器改一点 → 保存 → 进游戏玩半小时 → 回来继续改
 * 此时编辑器手里的副本已经落后于游戏。直接写回会**覆盖掉那半小时的进度**。
 *
 * ## 为什么不能每次都哈希整个 db
 * Minecraft 的 `db/` 动辄几百 MB。全量 SHA-256 在手机上要几秒到十几秒，
 * 而这段计算发生在「打开存档」和「点保存」两个高频路径上 —— 不可接受。
 *
 * ## 分两级
 * **快路径**（几乎零成本）：`db` 的文件数 + 总字节 + `level.dat` 的 size/mtime。
 * 任何一项变了就说明动过。这能覆盖 99% 的情况。
 *
 * **深路径**（只在快路径对不上时跑）：`db/CURRENT` + `MANIFEST-*` 的内容哈希。
 * LevelDB 每次写事务都会更新 MANIFEST，所以这两个文件足以判断「写过没有」，
 * 而它们通常只有几 KB —— 比全量哈希便宜两个数量级。
 *
 * **全量**（可选）：用户可以在设置里打开「完整校验」，对 `db` 全部文件算哈希。
 * 最准，但慢。
 *
 * ## 一个必须诚实说明的局限
 * 快路径里的 mtime 在某些 ROM / 文件系统上精度只有秒级，
 * 同一秒内改了两次可能看不出来。深路径能兜住这类情况 ——
 * 前提是快路径先发现「不一样」。如果 size 和 mtime 都没变（极罕见），
 * 就只能靠全量校验。
 */
object WorldFingerprint {

    /**
     * 计算指纹。
     *
     * @param worldDir  存档目录（含 `level.dat` 与 `db/`）
     * @param deep      是否做深路径比对（快路径已经对不上时用）
     * @param fullHash  是否对 db 全部文件算哈希（设置项，慢）
     * @return 指纹字符串；拿不到任何信息时返回空串（调用方应当跳过比对）
     */
    /*
     * 说明：下面的 ofDbDir 在 compute 之前，是因为地图页的工作副本
     * 本身就是 LevelDB 库根（没有 db/ 子目录）。
     */

    /**
     * 直接对一个 **LevelDB 目录本身**算指纹（2026-12-07）。
     *
     * ## 与 [compute] 的区别
     * [compute] 接收的是「存档目录」（里面还套一层 db/），
     * 而这个接收的就是 db 目录 —— 地图页的工作副本
     * （Works/working_db_map_*）正好是后一种形态。
     *
     * ## 为什么必须有这个
     * 地图页把 db 复制到 Works/working_db_map_<hash> 之后，那个目录**直接就是**
     * LevelDB 的库根，里面是 CURRENT / MANIFEST-* / *.ldb，没有 db/ 子目录。
     * 早先图省事拿 [compute] 去算，它找的是 workDir/db，那里根本不存在，
     * 于是返回空串 → 瓦片磁盘缓存永远不生效（用户反馈「开了没有占用」）。
     *
     * @return 16 进制短哈希；读不到任何文件时返回空串
     */
    fun ofDbDir(dbDir: File): String {
        if (!dbDir.exists() || !dbDir.isDirectory) return ""

        val files = try {
            dbDir.listFiles()?.filter { it.isFile } ?: return ""
        } catch (_: Exception) {
            return ""
        }
        if (files.isEmpty()) return ""

        val sb = StringBuilder()
        // 排序保证同一份库每次算出来一样
        files.sortedBy { it.name }.forEach { f ->
            val n = f.name
            /*
             * 只取 LevelDB 的「写事务痕迹」：CURRENT 与 MANIFEST-*。
             *
             * 不把 .ldb / .sst 全算进去：那是几百 MB，
             * 打开地图页时做不起。MANIFEST 在每次写事务后都会更新，
             * 足够判断「游戏有没有动过这个存档」。
             */
            if (n == "CURRENT" || n.startsWith("MANIFEST")) {
                sb.append(n).append('=').append(hashOf(f)).append('|')
            }
        }

        /*
         * 没有 MANIFEST 的异常库：退化成「文件数 + 总字节 + 最新 mtime」，
         * 至少能感知整体被替换，总比返回空串（等于禁用缓存）强。
         */
        if (sb.isEmpty()) {
            sb.append("n=").append(files.size).append('|')
            sb.append("b=").append(files.sumOf { it.length() }).append('|')
            sb.append("m=").append(files.maxOf { it.lastModified() })
        }

        return hashOf(sb.toString())
    }

    fun compute(worldDir: File, deep: Boolean = false, fullHash: Boolean = false): String {
        val db = File(worldDir, "db")
        val level = File(worldDir, "level.dat")

        // 连 db 目录都看不到 —— 没权限，返回空让调用方跳过
        if (!db.exists() || !db.isDirectory) return ""

        var fileCount = 0
        var totalBytes = 0L
        val manifests = mutableListOf<File>()

        try {
            db.listFiles()?.forEach { f ->
                if (f.isFile) {
                    fileCount++
                    totalBytes += f.length()
                    val n = f.name
                    // LevelDB 的元数据文件：CURRENT / MANIFEST-000123
                    if (n == "CURRENT" || n.startsWith("MANIFEST")) manifests.add(f)
                }
            }
        } catch (_: Exception) {
            return ""
        }

        val levelSize = if (level.exists()) level.length() else -1L
        val levelMtime = if (level.exists()) level.lastModified() else -1L

        val sb = StringBuilder()
        sb.append("db=").append(fileCount).append('/').append(totalBytes)
        sb.append("|level=").append(levelSize).append('/').append(levelMtime)

        if (deep) {
            // MANIFEST 与 CURRENT 内容：LevelDB 每次写事务都会改它们
            manifests.sortedBy { it.name }.forEach { f ->
                sb.append('|').append(f.name).append('=').append(hashOf(f))
            }
            if (manifests.isEmpty()) {
                // 没有 MANIFEST 说明是个异常库，把目录名也纳入，
                // 至少能感知「文件被整体换掉」
                sb.append("|noManifest=").append(db.absolutePath)
            }
        }

        if (fullHash) {
            // 全量：对 db 下所有文件按名字排序后逐个算哈希。
            // 慢，所以只在用户显式打开时执行。
            try {
                db.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { f ->
                    sb.append('|').append(f.name).append(':').append(hashOf(f))
                }
            } catch (_: Exception) {
            }
        }

        return sb.toString()
    }

    /**
     * 两次指纹是否表示「同一个状态」。
     *
     * 空串表示「拿不到」——此时**一律当作没变**，
     * 宁可漏报也不要因为没权限就天天弹「存档被改过」的窗。
     */
    fun same(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return true
        return a == b
    }

    /** 字符串的短哈希（供 [ofDbDir] 把拼好的指纹再压成 16 位）。 */
    private fun hashOf(s: String): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(s.toByteArray(Charsets.UTF_8))
        md.digest().joinToString("") { "%02x".format(it) }.take(16)
    } catch (_: Exception) {
        "-"
    }

    /** 文件内容的短哈希（取前 16 个十六进制字符，够用且短）。 */
    private fun hashOf(f: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }.take(16)
    } catch (_: Exception) {
        "-"
    }
}
