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
        // 2026-12-01 补：实测第二份日志里这些还占 15%
        "Parcel", "IPCThreadState", "QT", "LoadedApk", "ApplicationLoaders",
        "ScrollOptimizationHelper", "PowerHalWrapper", "hw-ProcessState", "FBI",
    )

    /**
     * 默认规则（只读）。给设置页展示用。
     *
     * 改成公开函数而不是直接暴露 list 字段：调用方只应该「看」，
     * 不应该有能力在运行时篡改默认值 —— 那会让「恢复到已知良好状态」
     * 变得不可能。
     */
    fun defaultBlocklist(): List<String> = DEFAULT_TAG_BLOCKLIST

    // ============================================
    // 用户改过的默认名单（2026-12-02）
    // ============================================

    /**
     * 默认名单的**版本号**。
     *
     * 每次我们增删 [DEFAULT_TAG_BLOCKLIST] 里的条目，就把它 +1。
     * 用户改过默认名单之后，如果这个号变了，说明内置规则更新了 ——
     * 要问用户「要不要合并」。
     *
     * 为什么要版本号而不是比对内容：
     * 用户可能只是删了一条、又加回来，内容看起来一样，
     * 但他确实动过手 —— 这时不该再弹合并提示。
     * 版本号只在我们改代码时才变，语义精确。
     */
    const val DEFAULT_BLOCKLIST_VERSION = 1

    const val KEY_BLOCKLIST_CUSTOM = "log_sys_tag_blocklist_custom"
    const val KEY_BLOCKLIST_BASE_VERSION = "log_sys_tag_blocklist_ver"

    /**
     * 当前生效的默认名单。
     *
     * 用户没改过 → 用代码里的 [DEFAULT_TAG_BLOCKLIST]。
     * 改过 → 用用户那份，**但仍然以代码这份为「新版本」的来源**。
     */
    fun effectiveDefaultBlocklist(context: Context): List<String> {
        val custom = context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getString(KEY_BLOCKLIST_CUSTOM, null)
        if (custom == null) return DEFAULT_TAG_BLOCKLIST
        return custom.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    /** 用户是否改过默认名单。 */
    fun hasCustomDefaultBlocklist(context: Context): Boolean =
        context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .contains(KEY_BLOCKLIST_CUSTOM)

    /**
     * 保存用户改过的默认名单。
     *
     * 同时记下**当时**的版本号：这样以后我们升级规则时，
     * 能判断「用户是基于哪一版改的」。
     */
    fun setCustomDefaultBlocklist(context: Context, lines: List<String>) {
        try {
            context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                .edit()
                .putString(
                    KEY_BLOCKLIST_CUSTOM,
                    lines.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"),
                )
                .putInt(KEY_BLOCKLIST_BASE_VERSION, DEFAULT_BLOCKLIST_VERSION)
                .apply()
        } catch (_: Throwable) {
        }
    }

    /** 恢复成代码内置的默认名单。 */
    fun resetDefaultBlocklist(context: Context) {
        try {
            context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_BLOCKLIST_CUSTOM)
                .remove(KEY_BLOCKLIST_BASE_VERSION)
                .apply()
        } catch (_: Throwable) {
        }
    }

    /**
     * 用户改过的默认名单所基于的版本，是否落后于当前代码版本。
     *
     * @return 需要提示「内置规则已更新」时返回 true
     */
    fun isDefaultBlocklistOutdated(context: Context): Boolean {
        if (!hasCustomDefaultBlocklist(context)) return false
        val base = context.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getInt(KEY_BLOCKLIST_BASE_VERSION, 0)
        return base < DEFAULT_BLOCKLIST_VERSION
    }

    /**
     * 把升级后新增的默认规则**并进**用户那份，保留用户删掉/加上的条目。
     *
     * 规则：用户那份原样保留（顺序也不动），只在末尾补上
     * 「新默认名单里有、用户那份里没有」的条目。
     *
     * 为什么不是反过来（以代码为准再删用户的）：
     * 用户删掉某条多半是因为那条对他有用 —— 那正是他要排查的日志。
     * 合并时永远偏向「多留」，宁可吵一点也不能丢证据。
     */
    fun mergeNewDefaults(context: Context): Int {
        val mine = effectiveDefaultBlocklist(context).toMutableList()
        val lower = mine.map { it.lowercase() }.toSet()
        var added = 0
        DEFAULT_TAG_BLOCKLIST.forEach { d ->
            if (d.lowercase() !in lower) {
                mine.add(d)
                added++
            }
        }
        setCustomDefaultBlocklist(context, mine)
        return added
    }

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
    private fun isBlockedTag(tag: String, extra: List<String>, defaults: List<String>): Boolean {
        defaults.forEach { if (tag.contains(it, ignoreCase = true)) return true }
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

        /*
         * 比对前先把「会变的片段」抹平（2026-12-01）。
         *
         * 典型场景：一次列出 12 个世界，每个都读 world_icon.jpeg 失败，
         * 正文只有路径里的世界 ID 不同：
         *   .../minecraftWorlds/-w14OU6m5Gk=/world_icon.jpeg
         *   .../minecraftWorlds/xMuRt6SRCgk=/world_icon.jpeg
         * 原样比对是 12 条，归一化后是 1 条 ×12。
         */
        val key = "$tag|${normalizeForRepeat(body)}"
        val n = (repeatCounts[key] ?: 0) + 1
        repeatCounts[key] = n
        return n > limit
    }

    /**
     * 把正文里「每次都会变」的片段抹成 `*`，让重复计数能命中。
     *
     * ## 抹什么
     *   · 路径段：`/a/b/c` 里看起来像 ID 的（长度 8~16、含大小写/数字、
     *     以 `=` 结尾的 Bedrock 世界目录）
     *   · 十六进制：`0x1a2b3c`
     *   · 长数字串：`947696`、`31MB`（但**保留** `Java.java:251` 这种行号）
     *
     * ## 不抹什么
     * 中文正文、英文单词、短数字。抹太狠会把不同的错误合成一条 ——
     * 那比不合并更糟。
     */
    fun normalizeForRepeat(body: String): String {
        // 先整体截断：超长正文（比如整段栈）末尾通常已经有差异，
        // 保留前 200 字符足够判定「是不是同一条」。
        val src = if (body.length > 200) body.substring(0, 200) else body

        var s = src
        // Bedrock 世界目录：10 位 base64-ish 且以 '=' 结尾
        s = s.replace(Regex("""/[A-Za-z0-9_-]{8,14}=""") , "/*=")
        // 十六进制
        s = s.replace(Regex("""0x[0-9a-fA-F]+"""), "0x*")
        // 括号里的字节/对象计数：947696(31MB)
        s = s.replace(Regex("""\b\d{4,}\(\d+[KM]B\)"""), "*")
        // 独立的 6 位以上数字（保留 xxx.java:251 这种冒号后的行号）
        s = s.replace(Regex("""(?<![.\d:])\b\d{6,}\b"""), "*")
        return s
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
        // 默认名单也可能是用户改过的，同样只读一次
        val defaults = ctx?.let { effectiveDefaultBlocklist(it) } ?: DEFAULT_TAG_BLOCKLIST
        val repeatLimit = try {
            ctx?.getSharedPreferences("nbt_config", android.content.Context.MODE_PRIVATE)
                ?.getInt(KEY_REPEAT_LIMIT, REPEAT_LIMIT_DEFAULT) ?: REPEAT_LIMIT_DEFAULT
        } catch (_: Throwable) {
            REPEAT_LIMIT_DEFAULT
        }

        fun flush() {
            if (pendingTag == null) return
            val rawTag = pendingTag!!
            val body = pendingBody.toString()

            /*
             * GC 日志的 tag 是我们的包名（`yhjmew.nibnya`），
             * 因为 ART 是用进程名当 tag 的。
             *
             * 不改名的话有两个实际问题：
             *   1. 看着像「应用自己写的日志」，其实是系统统计；
             *   2. 想单独筛内存问题时无从下手。
             *
             * 改成 `sys:GC` 后一眼能认，且仍保留全部（用户选的方案 A）。
             */
            val tag = if (rawTag.contains(".") && isGcLine(body)) "GC" else rawTag

            val drop = isBlockedTag(tag, extra, defaults) ||
                isRepeatSuppressed(tag, body, repeatLimit)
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
                 * 接不上 threadtime 格式。
                 *
                 * 这种情况很少（logcat 的续行其实**也带完整前缀**，
                 * 见下面的 isStackContinuation）。真正会走到这里的是
                 * `--------- beginning of main` 这类分隔行 —— 直接丢。
                 */
                continue
            }

            /*
             * 栈帧归并（2026-12-01 重写）。
             *
             * ## 上一版为什么没生效
             * 原先判断「解析不出 threadtime 格式 → 当作续行」。
             * 但 logcat 的堆栈帧**每行都有完整前缀**：
             *   `13:08:59  1234  1234 W ContentValues: 	at a.b.C(File.kt:42)`
             * 于是每一帧都能解析成功，那个分支一次都没进过 ——
             * 一条异常被拆成 38 条独立日志，占了整个文件的 31%。
             *
             * ## 现在按内容判断
             * 正文以 `at ` / `Caused by:` / `Suppressed:` / `... N more`
             * 开头，且 tag 与上一条相同 → 接进同一条（用换行）。
             *
             * ## 不做任何省略
             * 用户明确要求完整展示：`... 29 more` 这类是**源文件里本来就写的**，
             * 原样保留；我们不会自己补「共 N 行」或截断。
             */
            if (pendingTag != null && parsed.tag == pendingTag &&
                isStackContinuation(parsed.body)
            ) {
                pendingBody.append('\n').append(parsed.body)
                continue
            }

            flush()
            pendingLevel = parsed.level
            pendingTag = parsed.tag
            pendingBody.append(parsed.body)
        }
        flush()
    }

    /**
     * 这一行是不是上一条日志的栈帧续行。
     *
     * logcat 里 Java 异常的每个栈帧都是独立一行、带完整前缀，
     * 正文形如（前面的 `\t` 已被 trim）：
     * ```
     * at com.google.gson.Gson.fromJson(Gson.java:1227)
     * Caused by: java.lang.NumberFormatException: ...
     * Suppressed: java.io.IOException: ...
     * ... 29 more
     * ```
     *
     * ⚠️ 只匹配这几种开头，不要放宽到「以任意空白开头」——
     * 很多正常日志（缩进的多行 JSON、表格）会被误吞。
     */
    /**
     * 是不是 ART 的 GC 统计行。
     *
     * 形如：
     * ```
     * Background concurrent copying GC freed 947696(31MB) AllocSpace objects, ...
     * ```
     *
     * 判定用「标签式」的固定词而不是「含 GC」——后者会误伤
     * 「GC 统计」这类正常日志。
     */
    private fun isGcLine(body: String): Boolean =
        body.contains("AllocSpace objects") ||
            body.startsWith("Background concurrent copying GC") ||
            body.startsWith("Explicit concurrent copying GC") ||
            body.startsWith("Alloc concurrent copying GC")

    private fun isStackContinuation(rawBody: String): Boolean {
        if (rawBody.isEmpty()) return false

        /*
         * ⚠️ 必须先去掉开头的制表符（2026-12-01 修）。
         *
         * logcat 的栈帧正文是「\tat com.foo.Bar(Bar.kt:1)」—— 有一个前导 tab。
         * parseThreadTime 只切掉了 "tag: " 两个字符，tab 留着。
         * 于是 startsWith("at ") 对每一帧都返回 false，栈永远合并不起来：
         * 表现就是「标题行并进去了，但 37 个 at 帧各占一条」。
         *
         * 返回的 body 本身**不去 tab**（保留缩进，展开时更易读），
         * 只在判断时 trim。
         */
        val body = rawBody.trimStart()
        if (body.startsWith("... ") && body.endsWith(" more")) return true
        if (body.startsWith("Caused by:")) return true
        if (body.startsWith("Suppressed:")) return true
        if (body.startsWith("at ")) return true
        /*
         * 异常**标题行**本身也要算（2026-12-01 补）。
         *
         * 一次 Log 调用里带的换行，logcat 会拆成多条独立记录，
         * 标题行长这样、不带 at 前缀：
         *   com.google.gson.JsonSyntaxException: java.lang.NumberFormatException: ...
         *
         * 不认它的话，「Failed to load ...」和下面的栈会分成两条，
         * 用户看到的仍是断开的两块。
         */
        if (body.startsWith("java.") || body.startsWith("android.") ||
            body.startsWith("kotlin.") || body.startsWith("com.") ||
            body.startsWith("org.") || body.startsWith("yhjmew.")
        ) {
            // 且必须真的像个异常标题（以 Exception/Error 出现在冒号前）
            val head = body.substringBefore(':')
            return head.endsWith("Exception") || head.endsWith("Error")
        }
        return false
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
