package yhjmew.nibnya.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import yhjmew.nibnya.util.AppLogger
import java.io.File
import java.util.concurrent.Executors

/**
 * 瓦片磁盘缓存（U3，2026-12-07）。
 *
 * ## 解决什么
 * 现在瓦片只在内存 LRU 里。退出地图页 / 切换世界之后全没了，
 * 下次打开要从 LevelDB 重新解析几百个区块再画一遍 —— 这就是
 * 「加载 6/12」那个计数要等半天的原因。
 *
 * 落盘之后，第二次打开同一张图几乎是瞬间铺满。
 *
 * ## 目录
 * ```
 * Works/tiles/<存档内容哈希>/<维度>/<scale>/<tileX>_<tileZ>.png
 * ```
 *
 * ### 为什么用内容哈希而不是存档名
 * 地形会变（玩家探索、改方块）。用存档名做目录的话，游戏玩过之后
 * 磁盘上还是旧图，用户会看到「地图和我记忆里不一样」，而且没有任何提示。
 *
 * 内容哈希取自 LevelDB 的 MANIFEST —— 只要游戏写过存档，哈希就变，
 * 自然落到新目录。旧目录不会自己消失（那样每次玩完都要重算），
 * 而是由 [pruneToLimit] 按最久未用淘汰。
 *
 * ### 为什么带维度
 * 主世界 / 下界 / 末地是同一份存档的三张图。放在同一个目录下
 * 靠文件名区分也可行，但分开目录能整目录删除，清理逻辑简单得多。
 *
 * ## 格式
 * PNG。128×128 的瓦片压缩后约 5~15 KB，一块 20 MB 的内存缓存
 * 对应磁盘上几百块瓦片、几 MB 文件。用 JPEG 能更小，但地形图是
 * 纯色块 + 细边界线，JPEG 的色度抽样会把边界糊掉。
 *
 * ## 线程
 * 写入走单线程队列 —— 磁盘随机写在小文件上开销明显，
 * 两三个线程同时写反而更慢（寻道争抢）。读取是同步的：
 * 调用方本来就是后台渲染线程，多一次磁盘读比多一次线程切换便宜。
 */
class TileDiskCache(
    /** 所有存档的瓦片缓存根目录（`Works/tiles`）。 */
    private val rootDir: File,
) {

    companion object {
        private const val TAG = "TileDiskCache"

        /** 目录名里的哈希长度。取 16 位足够区分。 */
        private const val HASH_LEN = 16
    }

    /**
     * 当前存档的缓存根（`rootDir/<hash>`）。
     *
     * null 表示「不知道存档哈希」—— 这时整个磁盘缓存不生效，
     * 行为与没有这个类的版本完全一致。宁可不用缓存，也不能
     * 用错目录把别的存档的图显示出来。
     */
    var worldHash: String? = null
        set(value) {
            val s = value?.let { sanitize(it) }?.takeIf { it.isNotBlank() }
            field = s
        }

    /** 当前维度。与 [worldHash] 一起决定写入位置。 */
    @Volatile
    var dimension: Int = 0

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TileDisk").apply { isDaemon = true }
    }

    /*
     * 计数（2026-12-07）。
     *
     * 加这两个计数是因为用户反馈「开了开关但占用一直是 0，也没有任何提示」——
     * 当时无法区分三种情况：
     *   ① 开关没生效（哈希为空）
     *   ② 瓦片还没生成（用户没等加载完就退出）
     *   ③ 磁盘写入一直在失败（权限/空间）
     * 现在把 ② 和 ③ 分开计数，日志里一眼能看出来。
     */
    private val writtenCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val failedCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** 已成功写盘的瓦片数。 */
    fun written(): Int = writtenCount.get()

    /** 写失败次数（用于排查「开了没效果」）。 */
    fun failed(): Int = failedCount.get()

    /** 只留安全字符，避免哈希里混进路径分隔符之类。 */
    private fun sanitize(h: String): String =
        h.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(HASH_LEN)

    /** 某个存档的缓存目录（不带维度）。 */
    fun dirFor(hash: String): File = File(rootDir, sanitize(hash))

    /** 当前存档 + 维度的瓦片目录。没有哈希时返回 null。 */
    private fun dimDir(scale: Int): File? {
        val h = worldHash ?: return null
        return File(File(dirFor(h), "d$dimension"), "s$scale")
    }

    private fun fileOf(scale: Int, tileX: Int, tileZ: Int): File? {
        val dir = dimDir(scale) ?: return null
        return File(dir, "${tileX}_${tileZ}.png")
    }

    // ============================================
    // 读写
    // ============================================

    /**
     * 从磁盘读一块瓦片；没有就返回 null。
     *
     * 同步执行 —— 调用方是渲染线程，本来就在后台。
     */
    fun load(scale: Int, tileX: Int, tileZ: Int): Bitmap? {
        val f = fileOf(scale, tileX, tileZ) ?: return null
        if (!f.exists()) return null
        return try {
            /*
             * 用 inPreferredConfig 而不是 inMutable：
             * 读出来的图只用于绘制，不需要改像素；
             * 减少一次内存拷贝。
             */
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (_: Throwable) {
            /*
             * 文件损坏（写一半被杀等）：删掉，下次重新生成。
             * 不删的话每次都会失败一次，白费 IO。
             */
            try {
                f.delete()
            } catch (_: Throwable) {
            }
            null
        }
    }

    /**
     * 写一块瓦片到磁盘（异步）。
     *
     * 在单线程队列里做，不阻塞渲染线程。失败静默 ——
     * 缓存写不进去只影响下次速度，不影响当前显示。
     */
    fun store(scale: Int, tileX: Int, tileZ: Int, bitmap: Bitmap) {
        val f = fileOf(scale, tileX, tileZ) ?: return

        /*
         * 先复制一份再投递。
         *
         * 不能直接把 bitmap 交给后台线程：调用方可能紧接着把它
         * 塞进 LRU 缓存，而 LRU 淘汰时会 recycle() —— 那会让
         * 后台线程压缩到一半时抛「Canvas: trying to use a recycled bitmap」。
         */
        val copy = try {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            return
        }

        writer.execute {
            try {
                f.parentFile?.mkdirs()
                /*
                 * 先写临时文件再 rename。
                 *
                 * 直接写目标文件的话，进程在中途被杀会留下一个
                 * 半截 PNG —— 下次读到它解码失败（虽然会删掉重来，
                 * 但白白浪费一次 IO，而且文件大小看着正常，很迷惑）。
                 */
                val tmp = File(f.absolutePath + ".tmp")
                tmp.outputStream().use { out ->
                    copy.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (tmp.renameTo(f)) {
                    val n = writtenCount.incrementAndGet()
                    // 每 20 块记一次，避免刷屏
                    if (n % 20 == 0) {
                        AppLogger.info(TAG, "已写盘 $n 块瓦片")
                    }
                } else {
                    failedCount.incrementAndGet()
                    tmp.delete()
                }
            } catch (e: Throwable) {
                /*
                 * 失败**必须**留痕（2026-12-07）。
                 *
                 * 之前这里用 debug 级别，用户在日志里看不到，
                 * 于是「开了没效果」变成了一个查不出原因的问题。
                 * 现在记 warn，并且带上目录，能直接看出是权限还是空间不够。
                 */
                failedCount.incrementAndGet()
                AppLogger.warn(TAG, "写瓦片失败（${f.parentFile}）：${e.message}")
            } finally {
                try {
                    copy.recycle()
                } catch (_: Throwable) {
                }
            }
        }
    }

    // ============================================
    // 统计 / 清理
    // ============================================

    /** 当前存档的缓存占用（字节）。 */
    fun sizeOfWorld(hash: String): Long = try {
        dirFor(hash).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Throwable) {
        0L
    }

    /** 全部存档的缓存占用（字节）。 */
    fun sizeBytes(): Long = try {
        rootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Throwable) {
        0L
    }

    /** 删掉某个存档的全部瓦片。 */
    fun clear(hash: String): Boolean = try {
        dirFor(hash).deleteRecursively()
    } catch (_: Throwable) {
        false
    }

    /** 删掉全部。 */
    fun clearAll(): Boolean = try {
        rootDir.deleteRecursively()
    } catch (_: Throwable) {
        false
    }

    /**
     * 超出上限时按「最久未访问」淘汰整个存档目录。
     *
     * ## 为什么整目录淘汰而不是逐个文件
     * 一块瓦片只有几 KB，逐个淘汰要遍历几万个文件才能腾出有意义的空间；
     * 而一个存档的图是「一起用」的 —— 用户不会只想要其中 3 块。
     * 整目录删既快又不会留下「半张图」的诡异状态。
     *
     * @return 实际删掉的字节数
     */
    fun pruneToLimit(maxBytes: Long): Long {
        val worlds = try {
            rootDir.listFiles()?.filter { it.isDirectory } ?: return 0
        } catch (_: Throwable) {
            return 0
        }

        var total = sizeBytes()
        if (total <= maxBytes) return 0

        // 最久未访问的排前面。lastModified 在整个目录上一般是最后一次写入。
        val sorted = worlds.sortedBy { it.lastModified() }
        var freed = 0L

        for (d in sorted) {
            if (total <= maxBytes) break
            // 当前正在用的不删
            val keep = worldHash?.let { it == d.name } ?: false
            if (keep) continue

            val size = try {
                d.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            } catch (_: Throwable) {
                0L
            }
            if (d.deleteRecursively()) {
                freed += size
                total -= size
                AppLogger.info(TAG, "淘汰瓦片缓存：${d.name}（${size / 1024} KB）")
            }
        }
        return freed
    }
}
