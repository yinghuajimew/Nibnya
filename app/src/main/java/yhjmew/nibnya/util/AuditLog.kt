package yhjmew.nibnya.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 操作审计（2026-12-05）。
 *
 * ## 它和日志不是一回事
 * 日志是「软件自己说发生了什么」——调试用，默认开着。
 *
 * 操作审计是**用户视角的流水**：他点了什么、删了什么、改了什么。
 * 目的只有一个：出问题时能把「怎么复现」发给开发者。
 *
 * 所以：
 *   · **默认关闭**（不关的话，光这一项就能吃掉几百 MB）
 *   · 打开后**只记录之后的操作**（之前的没有，开关文案要说清）
 *   · 单独文件，不混进 `nibnya-*.log`，否则查日志时全是噪音
 *   · 不按天自动清理 —— 用户点「清空」才删
 *
 * ## 文件
 * `audit-YYYY-MM-DD.log`，与日志同目录（`AppDirs.crashLogs()`）。
 * 一行一条：
 * ```
 * [14:23:07] 打开存档 | 我的生存世界 (1) | -w14OU6m5Gk= @ Minecraft
 * [14:23:41] 保存存档 | 我的生存世界 (1) | 已写回 · 备份 db_20261205_142341
 * ```
 *
 * ## 为什么写入要异步
 * 这些埋点遍布 UI 点击路径。同步写文件意味着每次点击都等一次 IO，
 * 在低端机上会有肉眼可见的卡顿 —— 而审计本身不是用户要的功能，
 * 它不该拖慢任何操作。所以丢给单线程队列，失败就静默丢弃。
 */
object AuditLog {

    private const val PREF = "nbt_config"
    const val KEY_ENABLED = "audit_enabled"

    private const val FILE_PREFIX = "audit-"

    /** 单文件上限；超过就滚动到 `audit-YYYY-MM-DD-2.log`。 */
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    /**
     * 单线程执行器。
     *
     * 用单线程而不是线程池：保证写入顺序与用户操作的先后一致 ——
     * 多线程写同一个文件会交错成乱行，那就没法复现了。
     */
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AuditLog").apply { isDaemon = true }
    }

    // ============================================
    // 开关
    // ============================================

    fun isEnabled(context: Context): Boolean = try {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    } catch (_: Throwable) {
        false
    }

    fun setEnabled(context: Context, on: Boolean) {
        try {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, on).apply()
        } catch (_: Throwable) {
        }
    }

    // ============================================
    // 记录
    // ============================================

    /**
     * 记一笔。
     *
     * @param action 做了什么（打开存档 / 保存存档 / 删除备份 …）
     * @param target 对象（世界名、文件名 …）；可为空
     * @param detail 补充信息（路径、次数、结果 …）；可为空
     */
    fun record(context: Context, action: String, target: String? = null, detail: String? = null) {
        // 关闭状态直接返回 —— 这是热路径，不能每次都读 prefs 再判断
        if (!isEnabled(context)) return

        val line = buildString {
            append('[').append(timeFmt.format(Date())).append("] ")
            append(action)
            if (!target.isNullOrBlank()) {
                append(" | ").append(sanitize(target))
            }
            if (!detail.isNullOrBlank()) {
                append(" | ").append(sanitize(detail))
            }
        }

        val appContext = context.applicationContext
        writer.execute {
            try {
                val f = fileFor(appContext) ?: return@execute
                f.appendText(line + "\n")
            } catch (_: Throwable) {
                // 审计写不进去不该影响任何功能
            }
        }
    }

    /** 把可能换行/带竖线的内容压成一行，保证「一条记录一行」。 */
    private fun sanitize(s: String): String =
        s.replace("\r\n", " ⏎ ").replace('\n', ' ')
            .replace('\r', ' ')
            .replace(" | ", " ｜ ")

    // ============================================
    // 读取 / 导出 / 清理
    // ============================================

    /** 当前文件（不存在则创建目录）。 */
    private fun fileFor(context: Context): File? {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return null
        }
        if (!dir.exists() && !dir.mkdirs()) return null

        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        var f = File(dir, "$FILE_PREFIX$day.log")
        var seq = 2
        while (f.exists() && f.length() > MAX_FILE_BYTES) {
            f = File(dir, "$FILE_PREFIX$day-$seq.log")
            seq++
            if (seq > 20) break
        }
        return f
    }

    /** 所有审计文件（按名字排序 = 按日期）。 */
    fun files(): List<File> = try {
        AppDirs.crashLogs().listFiles()
            ?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }
            ?.sortedBy { it.name }
            ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    /** 全部内容，按日期文件顺序拼起来。 */
    fun readAll(): String {
        val sb = StringBuilder()
        files().forEach { f ->
            try {
                sb.append(f.readText())
            } catch (_: Throwable) {
            }
        }
        return sb.toString()
    }

    /** 当前占用的总字节数（设置页显示用）。 */
    fun sizeBytes(): Long = files().sumOf { it.length() }

    /** 清空全部。用户点按钮时调用，**立即**删除。 */
    fun clear() {
        // 先让队列里排着的写入跑完，否则删完又冒出几行
        writer.execute {
            files().forEach { f ->
                try {
                    f.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
