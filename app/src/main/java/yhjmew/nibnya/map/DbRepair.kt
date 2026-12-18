package yhjmew.nibnya.map

import java.io.File
import yhjmew.nibnya.db.LitlLevelDb
import yhjmew.nibnya.util.AppLogger

/**
 * 「修复 DB」——把能读的数据重新打包成一份干净的 LevelDB（2026-12-18）。
 *
 * ## 参考 NaroX 的做法
 * NaroX 的「修复DB」是这样做的：
 * ```
 * 1. 把当前 db 目录整体改名到 db/backup/
 * 2. 用 LevelDB 重新打开 backup（能打开多少算多少）
 * 3. 逐条遍历能读出来的 key/value，写进新建的 db
 * 4. 读不出来的键直接丢弃
 * ```
 * 注意它明说「不会修复缺失的 CURRENT 与 MANIFEST」—— 那两个文件
 * 是 LevelDB 的索引，缺了就打不开，属于不可恢复。
 *
 * ## 为什么这种做法有效
 * LevelDB 的 .ldb 文件是「写满就封存」的只读块。存档写到一半崩溃时，
 * 常见的是**少量** .ldb 或 MANIFEST 写坏，但大部分数据还在。重新打包
 * 等于「把好的字节捞出来、坏的部分丢掉」，游戏下次打开就是一份干净的库。
 *
 * ## 我们怎么做
 * 同样思路，但**不覆盖原目录** —— 写成旁边一个新目录，成功之后
 * 由调用方决定是否替换（这里只负责生成）。
 * 这样「修复失败 = 原存档完全没动」，比 NaroX 先 rename 再修复安全。
 *
 * ⚠️ 必须在 IO 线程调用，且调用方不能同时持有该目录的 LevelDB 连接。
 */
object DbRepair {

    /**
     * 尝试修复一个 db 目录。
     *
     * @param dbDir    要修复的 db 目录（当前工作副本）
     * @param outDir   修复结果写到这里（新建，不能是已存在且非空的目录）
     * @return 写出的键数；0 = 一个键都没读出来（修复失败，outDir 应删除）
     */
    fun repack(dbDir: File, outDir: File): Int {
        if (!dbDir.exists() || !dbDir.isDirectory) return 0

        /* ① 读备份：先尝试按普通 LevelDB 打开（能打开多少算多少） */
        val src = try {
            LitlLevelDb.open(dbDir)
        } catch (e: Throwable) {
            /*
             * 打不开就试试「删 LOCK/LOG 再打开」—— 这两个只是临时文件，
             * 删掉不影响数据（CURRENT / MANIFEST 才是指针）。
             * 这跟 PlayerDbManager 的 openWithRetry 是同一套补救。
             */
            File(dbDir, "LOCK").takeIf { it.exists() }?.delete()
            File(dbDir, "LOG").takeIf { it.exists() }?.delete()
            File(dbDir, "LOG.old").takeIf { it.exists() }?.delete()
            try {
                LitlLevelDb.open(dbDir)
            } catch (e2: Throwable) {
                AppLogger.warn("DbRepair", "无法打开待修复的 db：${e2.message}")
                return 0
            }
        }

        /* ② 新库 */
        if (outDir.exists()) outDir.deleteRecursively()
        if (!outDir.mkdirs()) {
            try { src.close() } catch (_: Throwable) {}
            return 0
        }

        val dst = try {
            LitlLevelDb.open(outDir)
        } catch (e: Throwable) {
            AppLogger.warn("DbRepair", "无法创建修复后的 db：${e.message}")
            try { src.close() } catch (_: Throwable) {}
            return 0
        }

        var n = 0
        try {
            src.iterator().use { it ->
                /*
                 * ⚠️ 遍历过程中遇到坏数据可能直接抛异常 ——
                 * 能读到哪算哪，已经写进 dst 的保留。
                 */
                it.seekToFirst()
                while (it.isValid()) {
                    val k = it.key
                    val v = it.value
                    if (k != null && v != null) {
                        try {
                            dst.put(k, v)
                            n++
                        } catch (_: Throwable) {
                        }
                    }
                    it.next()
                }
            }
        } catch (e: Throwable) {
            AppLogger.warn("DbRepair", "遍历中断（已写出 $n 条）：${e.message}")
        } finally {
            try { src.close() } catch (_: Throwable) {}
            try { dst.close() } catch (_: Throwable) {}
        }

        AppLogger.info("DbRepair", "修复完成：写出 $n 条键")
        return n
    }
}
