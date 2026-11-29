package yhjmew.nibnya.util

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系统日志采集器（2026-11-29）。
 *
 * ## 它解决什么问题
 * 应用里有大量信息是通过 `android.util.Log` 写的 —— 比如 native 层的
 * `nativeTile 失败 rc=-7: 维度非法`。这些从来不会进 [AppLogger]，
 * 用户不装 LogFox 就永远看不到。
 *
 * 这里起一个 `logcat --pid=<自己>` 子进程，把**本进程**的日志读回来，
 * 转交给 [AppLogger] 落盘（tag 加 `sys:` 前缀）。
 *
 * ## 为什么是 logcat 子进程，而不是 `Log.addLoggingRunnable`
 * 后者只能拿到 Java 层 `Log.x()` 的调用。native 层的报错
 * （`__android_log_print`、JNI 里 throw 出来的）根本看不到 ——
 * 而那正是现在最缺的部分。
 *
 * `logcat` 读自己进程不需要 root / Shizuku：Android 4.1+ 起，
 * 读 logcat 只要求「同一个 uid」。
 *
 * ## ⚠️ 绝不能用 AppLogger 记自己的错误
 * 采集线程如果调用 [AppLogger.info] 报错，那条日志又会被 logcat 看到，
 * 再被采集回来，无限回环直接把内存打爆。所以这里所有异常
 * 要么静默吞掉，要么走 `android.util.Log`（那会被自己采集，
 * 但只有真正出错时才发生，且会被环形上限兜住）。
 */
object SystemLogCapture {

    private const val TAG = "SystemLogCapture"

    /** 采集线程名，方便在堆栈里认出来。 */
    private const val THREAD_NAME = "syslog-capture"

    private val running = AtomicBoolean(false)

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var process: Process? = null

    /**
     * 启动采集。重复调用是安全的（已在跑就直接返回）。
     *
     * @param context 只用来读设置和拿包名
     */
    @Synchronized
    fun start(context: Context) {
        if (!isEnabled(context)) return
        if (!running.compareAndSet(false, true)) return

        val pid = android.os.Process.myPid()
        thread = Thread({ runLoop(pid) }, THREAD_NAME).apply {
            isDaemon = true
            start()
        }
    }

    /** 停止采集并杀掉子进程。 */
    @Synchronized
    fun stop() {
        running.set(false)
        try {
            process?.destroy()
        } catch (_: Throwable) {
        }
        process = null
    }

    fun isEnabled(context: Context): Boolean = try {
        context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getBoolean(AppLogger.KEY_CAPTURE_SYSTEM, true)
    } catch (_: Throwable) {
        true
    }

    // ── 内部 ──

    private fun runLoop(pid: Int) {
        try {
            /*
             * `-v threadtime` 的输出形如：
             *   11-29 20:22:03.123  1234  1234 I SeedTerrain: nativeTile 失败
             * 字段顺序：日期 时间 pid tid 级别 tag: 正文
             *
             * 用 `threadtime` 而不是 `brief`：brief 没有 tag 边界，
             * tag 里带冒号时会被切错。
             */
            val p = ProcessBuilder(
                "logcat",
                "-v", "threadtime",
                "--pid=$pid",
            ).redirectErrorStream(true).start()
            process = p

            p.inputStream.bufferedReader().use { reader ->
                readLines(reader)
            }
        } catch (_: Throwable) {
            // 采集失败绝不能影响主流程，也不要用 AppLogger 记（会回环）
        } finally {
            running.set(false)
            process = null
        }
    }

    private fun readLines(reader: BufferedReader) {
        // 跨行的堆栈（Java 异常）要接到上一行后面
        var pendingTag: String? = null
        var pendingLevel: String? = null
        val pendingBody = StringBuilder()

        fun flush() {
            if (pendingTag == null) return
            AppLogger.systemLine(
                level = pendingLevel ?: "INFO",
                tag = pendingTag!!,
                body = pendingBody.toString(),
            )
            pendingTag = null
            pendingLevel = null
            pendingBody.setLength(0)
        }

        while (running.get()) {
            val line = reader.readLine() ?: break

            if (line.isBlank()) {
                flush()
                continue
            }

            val parsed = parseThreadTime(line)
            if (parsed == null) {
                /*
                 * 接不上格式 → 认为是上一行的续行（异常堆栈）。
                 *
                 * 如果当前没有可接的行，直接丢掉：logcat 里可能残留
                 * 别的格式（启动瞬间、别的 tag），塞进来只会制造噪音。
                 */
                if (pendingTag != null) {
                    pendingBody.append('\n').append(line)
                }
                continue
            }

            flush()
            pendingLevel = parsed.level
            pendingTag = parsed.tag
            pendingBody.append(parsed.body)
        }
        flush()
    }

    private class Parsed(val level: String, val tag: String, val body: String)

    /**
     * 解析 `threadtime` 格式的一行。
     *
     * ```
     * 11-29 20:22:03.123  1234  1234 I SeedTerrain: nativeTile 失败
     * ```
     * 解析失败返回 null。
     */
    private fun parseThreadTime(line: String): Parsed? {
        // 至少要有 "MM-dd HH:mm:ss.mmm  pid  tid L tag: body"
        if (line.length < 32) return null

        // 级别在固定偏移：日期(5) 空格 时间(12) 空格 pid 空格 tid 空格
        // 用「找第一个形如 ' X ' 的级别字符」更稳 —— pid/tid 宽度会变。
        var i = 18                 // 跳过 "MM-dd HH:mm:ss.mmm"
        val n = line.length
        while (i < n && line[i] == ' ') i++

        // 跳 pid
        while (i < n && line[i].isDigit()) i++
        while (i < n && line[i] == ' ') i++

        // 跳 tid
        while (i < n && line[i].isDigit()) i++
        while (i < n && line[i] == ' ') i++

        if (i >= n) return null
        val levelChar = line[i]
        val level = when (levelChar) {
            'V' -> "VERBOSE"
            'D' -> "DEBUG"
            'I' -> "INFO"
            'W' -> "WARNING"
            'E' -> "ERROR"
            'F' -> "FATAL"
            'S' -> "SILENT"
            else -> return null
        }

        i++
        if (i >= n || line[i] != ' ') return null
        i++

        // tag 到第一个 ": " 为止
        val colon = line.indexOf(": ", i)
        if (colon < 0) return null
        val tag = line.substring(i, colon).trim()
        if (tag.isEmpty()) return null

        val body = line.substring(colon + 2)
        return Parsed(level, tag, body)
    }
}
