package yhjmew.nibnya.db

import java.io.File
import java.nio.charset.StandardCharsets
import yhjmew.nibnya.R
import yhjmew.nibnya.nbt.NbtTranslator.getString

// Litl LevelDB JNI
class PlayerDbManager(dbFolderPath: String) {
    private var db: LevelDb?
    private val dbFolder = File(dbFolderPath)

    /** 共享句柄池里的 key（绝对路径）。见 [acquire]。 */
    private val handleKey: String = dbFolder.absolutePath

    init {
        if (!dbFolder.exists()) {
            dbFolder.mkdirs()
        }

        /*
         * 同一个目录只开一个 LevelDB 句柄（2026-12-18）。
         *
         * ## 为什么
         * 地图页和编辑器现在共用同一个工作副本目录 —— 地图会话会
         * 长时间持有数据库，编辑器又要频繁地打开/关闭它。
         * 如果两个 [PlayerDbManager] 各自 `DB(folder).open()`：
         *   · LevelDB 的 LOCK 文件冲突 → 打开失败
         *   · 就算删掉 LOCK 硬开，两套句柄同时写 = 存档损坏
         *
         * 所以改成**进程内引用计数**：第一个打开的人真正去 open，
         * 后面来的直接复用那个句柄；大家 close() 完最后一个才真正关。
         * 这样「地图在看、编辑器在改」可以同时进行，而且只有一份数据。
         */
        db = acquire(dbFolder)
    }

    /**
     * 打开数据库。
     *
     * 先按用户选择/默认走 C++（litl JNI，快），
     * **失败或用户主动选了 Java 时**回退到纯 Java 实现。
     *
     * ⚠️ 这个回退是必须的：`com.litl.leveldb.DB` 一旦 so 加载失败，
     * 抛的是 [UnsatisfiedLinkError]（Error，不是 Exception），
     * 用 `catch (e: Exception)` 根本接不住，整页会直接崩。
     * 所以这里必须 catch Throwable。
     */

    @Throws(Exception::class)
    fun readLocalPlayer(): ByteArray? {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_is_not_open))

        val key = "~local_player".toByteArray(StandardCharsets.UTF_8)
        val value = d.get(key)

        if (value == null) {
            // 兜底遍历查找
            d.iterator().use { iterator ->
                iterator.seekToFirst()
                while (iterator.isValid()) {
                    val keyStr = String(iterator.key, StandardCharsets.UTF_8)
                    if (keyStr.contains("local_player") || keyStr.contains("player_server")) {
                        return iterator.value
                    }
                    iterator.next()
                }
            }
            throw Exception(getString(R.string.msg_player_data_not_found))
        }
        return value
    }

    @Throws(Exception::class)
    fun readSpecificKey(keyString: String): ByteArray {
        val d = db ?: throw Exception(getString(R.string.label_sub_db_not_open))
        val keyBytes = keyString.toByteArray(StandardCharsets.UTF_8)
        return d.get(keyBytes) ?: throw Exception(getString(R.string.msg_data_is_empty_colon) + keyString)
    }

    @Throws(Exception::class)
    fun readRawKey(keyBytes: ByteArray?): ByteArray {
        val d = db ?: throw Exception(getString(R.string.label_sub_db_not_open))
        if (keyBytes == null) throw Exception(getString(R.string.msg_key_not_found))
        return d.get(keyBytes) ?: throw Exception(getString(R.string.msg_key_not_found))
    }

    @Throws(Exception::class)
    fun writeLocalPlayer(nbtData: ByteArray?) {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_is_not_open))
        val key = "~local_player".toByteArray(StandardCharsets.UTF_8)
        d.put(key, nbtData)
    }

    @Throws(Exception::class)
    fun writeSpecificKey(keyStr: String, data: ByteArray?) {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_shutdown))
        val k = keyStr.toByteArray(StandardCharsets.UTF_8)
        d.put(k, data)
    }

    @Throws(Exception::class)
    fun deleteKey(keyStr: String) {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_shutdown))
        val k = keyStr.toByteArray(StandardCharsets.UTF_8)
        d.delete(k)
    }

    @Throws(Exception::class)
    fun listMapKeys(): MutableList<String> {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_shutdown))
        val list = mutableListOf<String>()

        d.iterator().use { iterator ->
            val prefix = "map_".toByteArray(StandardCharsets.UTF_8)
            iterator.seek(prefix)
            while (iterator.isValid()) {
                val keyStr = String(iterator.key, StandardCharsets.UTF_8)
                if (!keyStr.startsWith("map_")) break
                list.add(keyStr)
                iterator.next()
            }
        }
        list.sort()
        return list
    }

    @Throws(Exception::class)
    fun listVillageKeys(): MutableList<String> {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_shutdown))
        val list = mutableListOf<String>()

        d.iterator().use { iterator ->
            val prefix = "VILLAGE_".toByteArray(StandardCharsets.UTF_8)
            iterator.seek(prefix)
            while (iterator.isValid()) {
                val keyStr = String(iterator.key, StandardCharsets.UTF_8)
                if (!keyStr.startsWith("VILLAGE_")) break
                list.add(keyStr)
                iterator.next()
            }
        }
        list.sort()
        return list
    }

    @Throws(Exception::class)
    fun listPlayerKeys(): MutableList<String> {
        val d = db ?: throw Exception(getString(R.string.label_sub_database_shutdown))
        val players = mutableListOf("~local_player")

        d.iterator().use { iterator ->
            val prefix = "player".toByteArray(StandardCharsets.UTF_8)
            iterator.seek(prefix)
            while (iterator.isValid()) {
                val keyStr = String(iterator.key, StandardCharsets.UTF_8)
                if (!keyStr.startsWith("player")) break

                if (keyStr.startsWith("player_") || keyStr == "player") {
                    players.add(keyStr)
                }
                iterator.next()
            }
        }
        players.sort()
        return players
    }

    /**
     * 底层 DB 句柄，供只读扫描使用（地形图逐区块读取）。
     *
     * **不要**拿它做写操作 —— 写请走本类的方法，
     * 这样以后加事务或前置校验时不用满仓库找调用点。
     */
    fun rawDb(): LevelDb =
        db ?: throw Exception(getString(R.string.label_sub_database_is_not_open))

    /**
     * 直接写一个原始键值（2026-12-17）。
     *
     * ## 为什么这次允许自己写
     * `rawDb()` 的注释说「写请走本类的方法」，但这里是**按区块键**
     * 写 Data3D —— 键是二进制拼接出来的（x/z/type/dim），而且
     * 一次批量写几百个区块，包装成业务方法没有意义。
     *
     * 真正的约束是「写之前要确认数据库是开通写的」，所以这里要求
     * 调用方是明确知道自己在做写操作的那几个入口。
     *
     * @return true = 写成功
     */
    fun putRaw(key: ByteArray, value: ByteArray): Boolean = try {
        rawDb().put(key, value)
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * 删一个原始键（2026-12-20）。
     *
     * 用在「长按删除实体」：`actorprefix" + uid` 那一条要真正删掉，
     * 只清 digp 的话游戏会把它当成"引用失效"重新读，实体其实还在。
     *
     * @return true = 删成功（键本来就不存在也算成功）
     */
    fun deleteRaw(key: ByteArray): Boolean = try {
        rawDb().delete(key)
        true
    } catch (_: Throwable) {
        false
    }

    fun close() {
        val d = db ?: return
        db = null
        release(handleKey, d)
    }

    companion object {
        /**
         * 目录 -> 共享句柄 + 引用计数（2026-12-18）。
         *
         * 生命周期完全由 `PlayerDbManager` 的构造 / close 驱动，
         * 外部不需要知道。锁粒度是整个表（同一时刻只有一个线程在
         * 增减引用 / 打开 / 关闭），够用且不会死锁 —— 真正慢的 open /
         * close 都在 synchronized 里面做，但只有第一个 / 最后一个会走到。
         */
        private class Shared(val db: LevelDb) {
            var refs: Int = 1
        }

        private val pool = HashMap<String, Shared>()

        @Synchronized
        private fun acquire(dir: File): LevelDb {
            val key = dir.absolutePath
            pool[key]?.let { shared ->
                shared.refs++
                return shared.db
            }
            // 清理 LOCK 和 LOG（临时文件，打开时会重建；CURRENT/MANIFEST 是索引不能删）
            File(dir, "LOCK").takeIf { it.exists() }?.delete()
            File(dir, "LOG").takeIf { it.exists() }?.delete()
            File(dir, "LOG.old").takeIf { it.exists() }?.delete()

            val opened = openLocked(dir)
            pool[key] = Shared(opened)
            return opened
        }

        @Synchronized
        private fun release(key: String, db: LevelDb) {
            val shared = pool[key] ?: return
            shared.refs--
            if (shared.refs <= 0) {
                pool.remove(key)
                try {
                    shared.db.close()
                } catch (_: Throwable) {
                }
            }
        }

        /** 真正打开一次（带重试 + Java 回退）。调用方必须持有 pool 锁。 */
        private fun openLocked(dir: File): LevelDb {
            val preferJava = LevelDbEngine.current(dir.absolutePath) == LevelDbEngine.ENGINE_JAVA

            if (!preferJava) {
                var lastErr: Throwable? = null
                for (attempt in 0 until 3) {
                    try {
                        return LitlLevelDb.open(dir)
                    } catch (e: Throwable) {
                        lastErr = e
                        if (attempt < 2) {
                            File(dir, "LOCK").takeIf { it.exists() }?.delete()
                            File(dir, "LOG").takeIf { it.exists() }?.delete()
                            File(dir, "LOG.old").takeIf { it.exists() }?.delete()
                            Thread.sleep(150)
                        }
                    }
                }
                yhjmew.nibnya.util.AppLogger.warn(
                    "PlayerDbManager",
                    "C++ LevelDB 不可用（${lastErr?.javaClass?.simpleName}: ${lastErr?.message}），回退纯 Java 版"
                )
            }

            try {
                return JavaBackedLevelDb.open(dir)
            } catch (e: Throwable) {
                throw Exception(
                    getString(R.string.label_sub_database_is_not_open) + "：" + (e.message ?: ""),
                    e
                )
            }
        }

        // 加载 so 库
        init {
            try {
                System.loadLibrary("leveldb")
            } catch (_: UnsatisfiedLinkError) {
                try {
                    System.loadLibrary("leveldbjni")
                } catch (_: Throwable) {
                }
            }
        }

        @Throws(Exception::class)
        fun tryRepair(dbFolderPath: String) {
            val folder = File(dbFolderPath)

            // 清理 LOCK
            File(folder, "LOCK").takeIf { it.exists() }?.delete()
            // 清理 CURRENT
            File(folder, "CURRENT").takeIf { it.exists() }?.delete()

            try {
                LitlLevelDb.open(folder).close()
            } catch (e: Exception) {
                throw Exception("${getString(R.string.msg_repair_failed_corrupted)}${e.message}")
            }
        }
    }
}