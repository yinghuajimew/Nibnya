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

    /** 采集线程要读 prefs（过滤规则），所以留一份 application context。 */
    @Volatile
    private var ctx: Context? = null

    /**
     * 启动采集。重复调用是安全的（已在跑就直接返回）。
     *
     * @param context 只用来读设置和拿包名
     */
    @Synchronized
    fun start(context: Context) {
        ctx = context.applicationContext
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

    // ══════════════════════════════════════════════════
    // 过滤（2026-11-30）
    // ══════════════════════════════════════════════════

    /**
     * 默认丢弃的 tag。
     *
     * ## 为什么需要它
     * 实测一份 LOG 里，VRI / BLASTBufferQueue / Oplus 系 / Quality 这类框架日志
     * 占比约 98%，而真正有价值的（LevelDB / AndroidRuntime / libc / 崩溃）
     * 只占 2%。环形上限 2000 条里，实质信息不到 40 条 —— 等于日志白记。
     *
     * ## 为什么是「前缀匹配」
     * 形如 `VRI[MainActivity]`、`VRI[Toast]`、`VRI[PopupWindow:xxx]`
     * 都是同一个渲染器，tag 后缀各不相同，只能按前缀。
     *
     * ## 用户可追加
     * 设置页「系统日志过滤…」里可以再加规则，存在 prefs 的
     * [KEY_TAG_FILTER_EXTRA]（换行分隔）。默认值只是**起点**，不是定论。
     */
    private val DEFAULT_TAG_BLOCKLIST = listOf(
        // 渲染 / 缓冲区：每次重绘都刷
        "VRI[", "BLASTBufferQueue", "BufferQueueConsumer", "RenderThread",
        "OpenGLRenderer", "SurfaceFactory", "ViewRootImplExtImpl",
        // 厂商（OPPO/一加/realme）框架埋点
        "Oplus", "oplus", "MSYNC3-", "OneTrace", "cutils-dev",
        "ZoomWindowDecorView", "CompactWindowAppManager", "ExtensionsLoader",
        // Android 框架的固定噪音
        "Quality", "Choreographer", "ProfileInstaller",
        "CompatibilityChangeReporter", "ActivityThread", "InputEventReceiver",
        "WindowManager", "InputMethodManager", "AssistStructure",
        "InsetsController", "OnBackInvokedCallback", "CursorFeedback",
        "OplusInputMethodUtil",
        // 其他
        "libMEOW", "GraphicsEnvironment", "NetworkSecurityConfig",
        "ziparchive", "OneTrace", "cutils-dev",
    )

    /**
     * 默认规则（只读）。给设置页展示用。
     *
     * 改成公开函数而不是直接暴露 list 字段：调用方只应该「看」，
     * 不应该有能力在运行时篡改默认值 —— 那会让「恢复到已知良好状态」
     * 变得不可能。
     */
    fun defaultBlocklist(): List<String> = DEFAULT_TAG_BLOCKLIST

    /**
     * 追加的过滤规则（用户在设置里写的）。
     *
     * 存成换行分隔的纯文本，而不是 JSON：
     * 用户可能想直接编辑/复制粘贴，一行一条最直观。
     */
    const val KEY_TAG_FILTER_EXTRA = "log_sys_tag_blocklist"

    /** 重复静音：同一 tag + 同一内容在一分钟内超过多少次就丢弃。0 = 关闭。 */
    const val KEY_REPEAT_LIMIT = "log_sys_repeat_limit"
    const val REPEAT_LIMIT_DEFAULT = 20

    /** 读用户追加的规则（每行一条，已去空行）。 */
    fun extraBlocklist(context: Context): List<String> = try {
        context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getString(KEY_TAG_FILTER_EXTRA, "")
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
            ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    fun setExtraBlocklist(context: Context, lines: List<String>) {
        try {
            context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                .edit()
                .putString(
                    KEY_TAG_FILTER_EXTRA,
                    lines.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"),
                )
                .apply()
        } catch (_: Throwable) {
        }
    }

    /**
     * tag 是否应该丢弃。
     *
     * 规则是**包含**匹配而不是严格前缀：`VRI[` 要能命中 `VRI[MainActivity]`，
     * 而用户写的 `Foo` 也希望命中 `FooBar`。宁可比用户预期的多丢一点 ——
     * 反正设置里能关、能加。
     */
    private fun isBlockedTag(tag: String, extra: List<String>): Boolean {
        DEFAULT_TAG_BLOCKLIST.forEach { if (tag.contains(it, ignoreCase = true)) return true }
        extra.forEach { if (tag.contains(it, ignoreCase = true)) return true }
        return false
    }

    /**
     * 重复静音的状态。
     *
     * 只保留**最近一分钟**的计数：key 是 `分钟|tag|正文`，
     * 跨分钟自然作废，不需要额外清理逻辑。
     */
    private val repeatCounts = HashMap<String, Int>()
    private var repeatMinute = ""

    /**
     * 这条日志是否因为「刷太多次」应当丢弃。
     *
     * @return true = 丢弃
     */
    private fun isRepeatSuppressed(tag: String, body: String, limit: Int): Boolean {
        if (limit <= 0) return false

        val minute = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        if (minute != repeatMinute) {
            // 跨分钟：整张表作废。一分钟的窗口，没必要做 LRU。
            repeatMinute = minute
            repeatCounts.clear()
        }

        val key = "$tag|$body"
        val n = (repeatCounts[key] ?: 0) + 1
        repeatCounts[key] = n
        return n > limit
    }

    private fun readLines(reader: BufferedReader) {
        // 跨行的堆栈（Java 异常）要接到上一行后面
        var pendingTag: String? = null
        var pendingLevel: String? = null
        val pendingBody = StringBuilder()

        /*
         * 过滤规则在**循环开始时读一次**，而不是每条都读 prefs。
         *
         * 采集线程是热路径（一天几万行），每行读一次 SharedPreferences
         * 会明显拖慢。用户改完设置会重启采集线程（见设置页），
         * 所以这里缓存整个会话是安全的。
         */
        val extra = ctx?.let { extraBlocklist(it) } ?: emptyList()
        val repeatLimit = try {
            ctx?.getSharedPreferences("nbt_config", android.content.Context.MODE_PRIVATE)
                ?.getInt(KEY_REPEAT_LIMIT, REPEAT_LIMIT_DEFAULT) ?: REPEAT_LIMIT_DEFAULT
        } catch (_: Throwable) {
            REPEAT_LIMIT_DEFAULT
        }

        fun flush() {
            if (pendingTag == null) return
            val tag = pendingTag!!
            val body = pendingBody.toString()

            val drop = isBlockedTag(tag, extra) || isRepeatSuppressed(tag, body, repeatLimit)
            if (!drop) {
                AppLogger.systemLine(
                    level = pendingLevel ?: "INFO",
                    tag = tag,
                    body = body,
                )
            }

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
