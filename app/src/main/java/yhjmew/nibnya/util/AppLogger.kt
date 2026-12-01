package yhjmew.nibnya.util

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import yhjmew.nibnya.R

/**
 * 应用内日志。
 *
 * ## 为什么日志要存「资源 ID + 参数」而不是成品字符串
 * 日志正文需要跟随**应用内设定的语言**（中文用户看中文、英文用户看英文）。
 * 如果在写入时就 `getString()` 定型，那么用户切到英文后，之前记录的那批日志
 * 仍是旧语言 —— 导出的文件会是中英混杂。所以这里把资源 ID 与参数**存起来**，
 * 等到真正渲染（显示 / 导出 / 复制）时才用**当时的语言**格式化。
 */
object AppLogger {
    private const val MAX_ENTRIES = 500

    /** 应用 Context，由 `MainActivity.onCreate` 注入；用于渲染时取资源 */
    @Volatile
    private var appContext: Context? = null

    /**
     * 一条日志。
     * @param resId 资源 ID（本地化文案）；为 0 表示用 [raw]
     * @param args  资源占位符参数（渲染时才代入）
     * @param raw   已经成型的字符串（调用方本就有成品文本时用，如异常 message）
     */
    private class Entry(
        val time: String,
        val level: String,
        val tag: String,
        val resId: Int,
        val args: Array<out Any?>,
        val raw: String?
    )

    private val entries = ArrayDeque<Entry>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // ── 持久化（2026-11-02）─────────────────────────────────
    // 日志不再只活在内存里：每次写入都追加到当天的文件，
    // 重启后自动读回。按天分文件，第二天打开就是新的一页。
    //
    // 为什么不做成「一个大文件」：
    //   用户明确要求「这一天记录完了，第二天打开就记第二天，不接着第一天的」。
    // 为什么不做成 JSON/二进制：
    //   导出的就是给人看的文本，直接写文本最省事，也方便用户自己翻。

    /** 当前正在写的日志日期，形如 2026-11-02。跨天时换文件。 */
    @Volatile
    private var currentDay: String = dayOf(Date())

    /** 单文件大小上限。超过就滚动到 -2、-3… 避免一天写爆。 */
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024

    /** 保留最近多少天。超出的老文件在启动时清掉。 */
    private const val KEEP_DAYS = 14

    /**
     * 默认保留天数，供调试页下拉回显。
     *
     * 用户可在「调试 → 日志 → 保留范围」里改；改后写 prefs 的
     * `debug_log_keep_days`，0 表示不自动清理。
     */
    const val KEEP_DAYS_DEFAULT: Int = 14

    private fun dayOf(d: Date): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)

    /**
     * 日志文件前缀。
     *
     * ## 为什么分两个文件（2026-11-30）
     * 用户自己的日志和从 logcat 采集来的系统日志**量级差一个数量级**：
     * 前者一天几百行，后者一分钟就能几百行。混在一个文件里有两个实际问题：
     *   1. 系统日志的环形上限要靠「重写整个文件」实现，会把应用日志一起读进
     *      内存再写回去，白费 IO，而且中途失败风险覆盖到应用日志；
     *   2. 用户翻日志时被系统噪音淹没。
     *
     * 拆成 `nibnya-*.log`（应用）和 `syslog-*.log`（系统）之后，
     * **查看时仍然合并按时间排序**，看不出差别。
     */
    private const val APP_FILE_PREFIX = "nibnya-"
    private const val SYS_FILE_PREFIX = "syslog-"

    /** 当天的日志文件（不存在则创建目录）。@param system 决定用哪个前缀 */
    private fun dayFile(system: Boolean = false): File? {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return null
        }
        if (!dir.exists() && !dir.mkdirs()) return null

        val prefix = if (system) SYS_FILE_PREFIX else APP_FILE_PREFIX
        var f = File(dir, "$prefix$currentDay.log")
        var seq = 2
        while (f.exists() && f.length() > MAX_FILE_BYTES) {
            f = File(dir, "$prefix$currentDay-$seq.log")
            seq++
            if (seq > 20) break
        }
        return f
    }

    /**
     * 把当天的日志文件读回内存。
     *
     * 文件里存的是**已经渲染好的成品行**（写的时候就格式化过了），
     * 因为磁盘上必须是人能直接看懂的文本。
     * 代价是：切语言后，历史行仍是旧语言 —— 这是刻意的取舍，
     * 用户要的是「日志不丢」，不是「历史行跟着语言变」。
     */
    private fun loadTodayFromDisk() {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return
        }
        if (!dir.exists()) return

        currentDay = dayOf(Date())
        // 两个前缀都要读：应用日志 + 系统日志，按文件名排序（= 时间序）
        val files = dir.listFiles { f ->
            f.isFile && f.name.endsWith(".log") &&
                (f.name.startsWith("$APP_FILE_PREFIX$currentDay") ||
                    f.name.startsWith("$SYS_FILE_PREFIX$currentDay"))
        }?.sortedBy { it.name } ?: return

        entries.clear()
        sysLineCount = -1          // 让环形计数下次写入时重新扫一遍
        for (f in files) {
            try {
                f.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    if (entries.size >= MAX_ENTRIES) return@forEachLine
                    parseLine(line)?.let { entries.addLast(it) }
                }
            } catch (_: Throwable) {
                // 单个文件读不动就跳过，不影响其他
            }
        }
    }

    /**
     * 解析一行 `[HH:mm:ss][LEVEL][TAG] 正文`。
     * 解析不出来就整行塞进 raw，至少不丢内容。
     */
    private fun parseLine(line: String): Entry? {
        if (!line.startsWith("[")) {
            return Entry("", "INFO", "", 0, emptyArray(), line)
        }
        return try {
            val a = line.indexOf(']')
            val b = line.indexOf('[', a + 1)
            val c = line.indexOf(']', b)
            val d = line.indexOf('[', c + 1)
            val e = line.indexOf(']', d)
            if (a < 0 || b < 0 || c < 0 || d < 0 || e < 0) {
                return Entry("", "INFO", "", 0, emptyArray(), line)
            }
            val time = line.substring(1, a)
            val level = line.substring(b + 1, c)
            val tag = line.substring(d + 1, e)
            val body = line.substring(e + 1).trimStart()
            Entry(time, level, tag, 0, emptyArray(), body)
        } catch (_: Throwable) {
            Entry("", "INFO", "", 0, emptyArray(), line)
        }
    }

    /** 系统日志的 tag 前缀，用来区分「外面看到的」和「自己写的」。 */
    const val SYS_TAG_PREFIX = "sys:"

    /** 判断一行是不是系统日志（采集来的）。 */
    fun isSystemLine(line: String): Boolean = line.contains("][$SYS_TAG_PREFIX")

    /** 当天文件里已写入的系统日志行数（不含用户自己的），用于环形上限。 */
    @Volatile
    private var sysLineCount: Int = -1

    /**
     * 追加一行到当天文件。失败就静默放弃 —— 日志不能反过来把 App 搞崩。
     *
     * @param system 系统采集来的日志走环形上限（[systemMaxLines]）
     */
    private fun persist(level: String, tag: String, body: String, system: Boolean = false) {
        val f = dayFile(system = system) ?: return
        try {
            FileOutputStream(f, true).use { out ->
                out.write("[${timeFormat.format(Date())}][$level][$tag] $body\n".toByteArray())
            }
        } catch (_: Throwable) {
            return
        }
        if (system) enforceSystemLimit(f)
    }

    /**
     * 系统日志环形上限。0 = 不限。
     *
     * ## 为什么只限制系统日志
     * logcat 那边的量级远大于应用自己写的（框架、GC、ActivityManager 都在刷）。
     * 用户自己那 153 个调用点的日志是排查问题的核心证据，
     * 不能被系统日志挤掉。
     */
    private fun systemMaxLines(): Int = try {
        appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            ?.getInt(KEY_SYSTEM_MAX_LINES, SYSTEM_MAX_LINES_DEFAULT)
            ?: SYSTEM_MAX_LINES_DEFAULT
    } catch (_: Throwable) {
        SYSTEM_MAX_LINES_DEFAULT
    }

    const val KEY_SYSTEM_MAX_LINES = "log_system_max_lines"
    const val SYSTEM_MAX_LINES_DEFAULT = 2000

    /**
     * 超限时重写当天文件，从**最旧**的系统日志行删起。
     *
     * ## 为什么是「重写整文件」而不是从头部砍
     * 行长度不等，`RandomAccessFile` 从头部砍掉 N 字节会切在行中间，
     * 留下半截乱码。只能读出全部行、丢掉最旧的、再整体写回。
     *
     * ## 为什么用临时文件 + rename
     * 重写到一半被杀（用户切后台、系统回收）会留下半截文件，
     * 下次读取就是残废日志。写 `xxx.tmp` 完成后 rename 是原子的。
     */
    private fun enforceSystemLimit(f: File) {
        val limit = systemMaxLines()
        if (limit <= 0) return          // 0 = 不限，一直追加

        if (sysLineCount < 0) {
            /*
             * 首次调用：数一遍系统文件有多少行。
             *
             * 拆分之后这个文件里**全是**系统日志，不再需要 isSystemLine 判定；
             * 但历史文件（2026-11-30 之前）是混写的，所以仍然数系统行而不是
             * 数全部行 —— 否则升级当天的阈值会瞬间偏差几百行。
             */
            sysLineCount = try {
                f.readLines().count { isSystemLine(it) || !it.contains("][") }
            } catch (_: Throwable) {
                0
            }
            return
        }

        sysLineCount++
        if (sysLineCount <= limit) return

        // 超了：一次性重写，删掉最旧的 (总数 - limit) 条系统日志
        try {
            val all = f.readLines()
            var over = sysLineCount - limit
            val kept = ArrayList<String>(all.size)
            for (line in all) {
                if (over > 0 && isSystemLine(line)) {
                    over--
                    continue        // 丢掉最旧的一条
                }
                kept.add(line)
            }
            val tmp = File(f.parentFile, f.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                kept.forEach { out.write((it + "\n").toByteArray()) }
            }
            if (!tmp.renameTo(f)) {
                // rename 失败就放弃这次裁剪，下次再试 —— 绝不删原文件
                tmp.delete()
                return
            }
            sysLineCount = kept.count { isSystemLine(it) }
        } catch (_: Throwable) {
            // 裁剪失败不影响日志本身，下一条再试
        }
    }

    /**
     * 清理超过保留天数的文件。
     *
     * 2026-11-08 起保留天数改由用户在「调试 → 日志」里决定
     * （prefs: `debug_log_keep_days`，0 = 不自动清理）。
     * 没设置过就沿用默认的 14 天，保持老行为。
     */
    /**
     * 启动时按「保留范围」清一次。
     *
     * 注意：这里只是**启动时的例行清理**，不是用户改设置的即时反馈。
     * 改设置本身绝不删文件 —— 否则用户只是点开下拉看看选项、
     * 顺手点了个「最近 3 天」，就会被告知「已清理 4 个日志文件」。
     */
    private fun pruneOldFiles() {
        val keep = try {
            appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                ?.getInt("debug_log_keep_days", KEEP_DAYS) ?: KEEP_DAYS
        } catch (_: Throwable) {
            KEEP_DAYS
        }
        if (keep <= 0) return   // 用户选择「不自动清理」
        pruneDays(keepDays = keep)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        // 读回当天已有的日志（重启后不丢）+ 清理过期文件
        loadTodayFromDisk()
        pruneOldFiles()

        // 系统日志采集（logcat --pid）。失败自己吞，不影响启动
        SystemLogCapture.start(context)
    }

    // ============================================
    // 记录：资源 ID 版（推荐，随语言本地化）
    // ============================================

    fun debug(tag: String, resId: Int, vararg args: Any?) = append("DEBUG", tag, resId, args, null)
    fun info(tag: String, resId: Int, vararg args: Any?) = append("INFO", tag, resId, args, null)
    fun warn(tag: String, resId: Int, vararg args: Any?) = append("WARN", tag, resId, args, null)
    fun error(tag: String, resId: Int, vararg args: Any?) = append("ERROR", tag, resId, args, null)

    // ============================================
    // 记录：成品字符串版（异常信息这类无法资源化的场景）
    // ============================================

    /**
     * DEBUG 级别：只在排查时看，日常应当被级别过滤挡掉。
     *
     * 典型用途：「这条命令被安全校验跳过了，但功能不受影响」这类
     * 用户不需要知道、开发者需要能查到的信息。
     */
    fun debug(tag: String, message: String) = append("DEBUG", tag, 0, emptyArray(), message)
    fun info(tag: String, message: String) = append("INFO", tag, 0, emptyArray(), message)
    fun warn(tag: String, message: String) = append("WARN", tag, 0, emptyArray(), message)
    fun error(tag: String, message: String) = append("ERROR", tag, 0, emptyArray(), message)

    fun error(tag: String, message: String, throwable: Throwable) {
        val detail = if (throwable.message != null) "$message: ${throwable.message}" else message
        append("ERROR", tag, 0, emptyArray(), detail)
    }

    /** 资源文案 + 异常详情 */
    fun error(tag: String, resId: Int, throwable: Throwable, vararg args: Any?) {
        val text = format(resId, args) ?: ""
        val detail = if (throwable.message != null) "$text: ${throwable.message}" else text
        append("ERROR", tag, 0, emptyArray(), detail)
    }

    // ============================================
    // 系统日志（2026-11-29）
    // ============================================

    /** 是否采集系统日志（logcat 里属于本进程的部分）。 */
    const val KEY_CAPTURE_SYSTEM = "log_capture_system"

    fun isSystemCaptureEnabled(): Boolean = try {
        appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            ?.getBoolean(KEY_CAPTURE_SYSTEM, true) ?: true
    } catch (_: Throwable) {
        true
    }

    /**
     * 系统日志入口。由 [SystemLogCapture] 调用。
     *
     * ⚠️ 不走 [append] 的公开重载是有意的：这条路必须能区分来源，
     * 而且要能绕开「记录级别白名单」—— 用户在设置里把 INFO 关掉，
     * 是关自己那些噪音，不该连带把系统层的 ERROR 也扔掉。
     * 所以系统日志只受 [isSystemCaptureEnabled] 和环形上限约束。
     */
    fun systemLine(level: String, tag: String, body: String) {
        if (!isSystemCaptureEnabled()) return
        if (!isRecordingEnabled()) return

        val today = dayOf(Date())
        if (today != currentDay) {
            currentDay = today
            entries.clear()
            sysLineCount = -1        // 换天了，缓存的行数作废
        }

        // 内存里也保留一份，这样「显示日志」不用等落盘再读
        entries.addLast(Entry(timeFormat.format(Date()), level, "$SYS_TAG_PREFIX$tag", 0, emptyArray(), body))
        while (entries.size > MAX_ENTRIES) entries.removeFirst()

        persist(persistNameOf(level), "$SYS_TAG_PREFIX$tag", body, system = true)
    }

    // ============================================
    // 记录开关（2026-11-29）
    // ============================================

    /** 记录总开关。关闭后 [append] 直接返回，内存与磁盘都不写。 */
    fun isRecordingEnabled(): Boolean = try {
        appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            ?.getBoolean(KEY_RECORD_ENABLED, true) ?: true
    } catch (_: Throwable) {
        true
    }

    /**
     * 要记录的级别集合。
     *
     * 存成位掩码（`1 shl rank`）而不是字符串集合：
     * 每次写日志都要查一次，位运算比解析 JSON 数组快得多，
     * 而日志写入是热路径。
     */
    private fun recordedMask(): Int = try {
        appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            ?.getInt(KEY_RECORD_MASK, ALL_LEVELS_MASK) ?: ALL_LEVELS_MASK
    } catch (_: Throwable) {
        ALL_LEVELS_MASK
    }

    private val ALL_LEVELS_MASK: Int = Level.entries.fold(0) { acc, l -> acc or (1 shl l.rank) }

    /** 当前设置下，这个级别该不该记。 */
    private fun shouldRecord(level: String): Boolean =
        (recordedMask() and (1 shl rankOf(level).coerceIn(0, Level.entries.size - 1))) != 0

    /**
     * 该级别是否被允许记录（给设置页回显用）。
     *
     * ⚠️ 用 [Level.label] 做入参（`WARNING` 而不是 `WARN`），
     * 因为 UI 上显示的就是这个。
     */
    fun isLevelRecorded(level: Level): Boolean =
        (recordedMask() and (1 shl level.rank)) != 0

    /** 写回级别白名单（设置页复选弹窗确认时调用）。 */
    fun setRecordedLevels(levels: Set<Level>) {
        val mask = levels.fold(0) { acc, l -> acc or (1 shl l.rank) }
        try {
            appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                ?.edit()?.putInt(KEY_RECORD_MASK, mask)?.apply()
        } catch (_: Throwable) {
        }
    }

    const val KEY_RECORD_ENABLED = "log_record_enabled"
    const val KEY_RECORD_MASK = "log_record_mask"

    /**
     * @param system true = 从 logcat 采集来的（外部视角），
     *               false = 应用自己写的
     */
    private fun append(
        level: String,
        tag: String,
        resId: Int,
        args: Array<out Any?>,
        raw: String?,
        system: Boolean = false,
    ) {
        /*
         * 开关拦截放在**最前面**，连格式化都不做。
         *
         * 注意：只影响新记录。已经写在磁盘上的历史日志照常可读 ——
         * 否则用户关一次开关再打开，会以为这几天什么都没记过。
         */
        if (!isRecordingEnabled()) return
        if (!shouldRecord(level)) return

        // 跨天：换文件、清空内存列表，新的一天从干净的一页开始
        val today = dayOf(Date())
        if (today != currentDay) {
            currentDay = today
            entries.clear()
        }

        val entry = Entry(timeFormat.format(Date()), level, tag, resId, args, raw)
        entries.addLast(entry)
        while (entries.size > MAX_ENTRIES) entries.removeFirst()

        // 落盘。正文用**当前语言**定型 —— 磁盘上的文件必须是可直接阅读的。
        // 级别写短名（WARN 而不是 WARNING），与历史文件保持一致，不用迁移。
        val body = raw ?: format(resId, args) ?: ""
        if (system) {
            persist(persistNameOf(level), "$SYS_TAG_PREFIX$tag", body, system = true)
        } else {
            persist(persistNameOf(level), tag, body)
        }
    }

    /** 用当前语言格式化；拿不到 Context 时退回占位提示（不会崩） */
    private fun format(resId: Int, args: Array<out Any?>): String? {
        if (resId == 0) return null
        val ctx = appContext ?: return "[#$resId]"
        return try {
            ctx.getString(resId, *args)
        } catch (_: Throwable) {
            "[#$resId]"
        }
    }

    // ============================================
    // 渲染
    // ============================================

    /**
     * 组装完整日志：标题 + 时间 + **设备信息** + 全部日志条目。
     * 标题、设备信息标签、**以及每条日志正文**都按应用语言渲染。
     */
    /**
     * 日志级别门槛：只输出 >= 该级别的条目。
     *
     * 为什么需要它：
     *   补齐 catch 块之后，INFO 会非常多（正常流程也会记）。
     *   用户日常看日志只想看「哪里不对」，所以要能只看 WARN 以上。
     *
     * 顺序：DEBUG < INFO < WARN < ERROR
     */
    /**
     * 日志级别。顺序与 Android 的 `Log.VERBOSE..Log.ASSERT` 一致。
     *
     * ## 为什么从 4 级扩成 7 级（2026-11-29）
     * 原来只有 DEBUG / INFO / WARN / ERROR。接入系统日志采集后，
     * `android.util.Log` 的 `VERBOSE` / `FATAL`(assert) / `SILENT` 都会出现，
     * 映射不到 4 级里就只能丢进 INFO —— 那就等于把级别信息抹掉了。
     *
     * ## 命名
     * 显示用 [label]（`WARNING` 全称，和 Android 一致）；
     * **存盘仍写 [persist]**（`WARN` 短名）—— 历史文件里就是 `[WARN]`，
     * 保持向后兼容，不用迁移旧日志。
     */
    enum class Level(
        val rank: Int,
        val label: String,
        /** 写进文件时用的短名。和 [label] 不同时才有意义。 */
        val persist: String = label,
    ) {
        VERBOSE(0, "VERBOSE"),
        DEBUG(1, "DEBUG"),
        INFO(2, "INFO"),
        WARNING(3, "WARNING", "WARN"),
        ERROR(4, "ERROR"),
        FATAL(5, "FATAL"),
        SILENT(6, "SILENT"),
    }

    /**
     * 把文件里的级别字符串还原成枚举。
     *
     * 同时接受 `WARN`（历史文件 / 存盘名）和 `WARNING`（显示名），
     * 免得新旧文件读出来级别不一致。
     */
    /** 存盘用的短名。`WARNING` → `WARN`，其余原样。 */
    private fun persistNameOf(level: String): String {
        val lv = Level.entries.getOrNull(rankOf(level))
        return lv?.persist ?: level
    }

    private fun rankOf(level: String): Int = when (level.uppercase(Locale.US)) {
        "VERBOSE", "V" -> 0
        "DEBUG", "D" -> 1
        "INFO", "I" -> 2
        "WARN", "WARNING", "W" -> 3
        "ERROR", "E" -> 4
        "FATAL", "A" -> 5
        "SILENT", "S" -> 6
        // 认不出来的一律当 INFO —— 宁可多显示，也不要让用户以为日志丢了
        else -> 2
    }

    /**
     * 取今天的完整日志（磁盘优先）。
     *
     * 内存 [entries] 只有 500 条环形缓冲，导出的日志会莫名其妙只剩尾部；
     * 磁盘上的当天文件才是完整记录。只有磁盘读空（权限问题 / 首次运行）
     * 才退回内存版。
     */
    private fun getLogsFromDiskOrMemory(): String {
        val disk = try {
            readDay(currentDay, null)
        } catch (_: Throwable) {
            ""
        }
        return if (disk.isNotBlank()) {
            buildString {
                appendLine("====== ${appContext?.let { DeviceInfo.localizedContext(it) }
                    ?.getString(R.string.log_header) ?: "Nibnya Logs"} ======")
                appendLine("${appContext?.let { DeviceInfo.localizedContext(it) }
                    ?.getString(R.string.log_time) ?: "Time"}: " +
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
                appendLine("==============================")
                appContext?.let { ctx ->
                    val lc = DeviceInfo.localizedContext(ctx)
                    appendLine("${lc.getString(R.string.log_device_info)}:")
                    append(DeviceInfo.collect(lc))
                    appendLine("==============================")
                }
                appendLine(disk)
            }
        } else {
            getLogs(null)
        }
    }

    /**
     * @param minLevel 只输出该级别及以上的条目；传 null 表示全部
     */
    fun getLogs(minLevel: Level? = null): String {
        val ctx = appContext?.let { DeviceInfo.localizedContext(it) }
        val sb = StringBuilder()

        sb.appendLine("====== ${ctx?.getString(R.string.log_header) ?: "Nibnya Logs"} ======")
        sb.appendLine("${ctx?.getString(R.string.log_time) ?: "Time"}: " +
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
        sb.appendLine("==============================")

        if (ctx != null) {
            sb.appendLine("${ctx.getString(R.string.log_device_info)}:")
            sb.append(DeviceInfo.collect(ctx))
            sb.appendLine("==============================")
        }

        val shown = entries.filter { e ->
            minLevel == null || rankOf(e.level) >= minLevel.rank
        }
        if (shown.isNotEmpty()) {
            sb.appendLine("${ctx?.getString(R.string.log_entries) ?: "Logs"}:")
            /*
             * 先渲染成行，再交给 mergeByMinute 折叠。
             *
             * ⚠️ 必须在**渲染之后**合并：正文要从 resId + args 格式化成
             * 最终字符串才能比较，直接比 resId 会把参数不同的两条误合并
             * （比如「打开世界 A」和「打开世界 B」）。
             */
            val rendered = shown.map { e ->
                val body = e.raw ?: format(e.resId, e.args) ?: ""
                "[${e.time}][${e.level}][${e.tag}] $body"
            }
            mergeByMinute(rendered).forEach { line -> sb.appendLine(line) }
        } else if (entries.isNotEmpty() && minLevel != null) {
            // 有日志但都被过滤掉了 —— 明确告诉用户，不然会以为没记
            sb.appendLine(
                (ctx?.getString(R.string.log_none_at_level) ?: "No entries at level %s or above")
                    .format(minLevel.label)
            )
        }
        return sb.toString()
    }

    /** 当前级别过滤下有没有内容（给按钮态用） */
    fun hasEntries(minLevel: Level? = null): Boolean =
        entries.any { minLevel == null || rankOf(it.level) >= minLevel.rank }

    /** 各级别条数，用于在筛选行上显示「WARN 3 / ERROR 1」 */
    fun counts(): Map<Level, Int> {
        val m = mutableMapOf<Level, Int>()
        val last = Level.entries.size - 1
        entries.forEach { e ->
            val lv = Level.entries[rankOf(e.level).coerceIn(0, last)]
            m[lv] = (m[lv] ?: 0) + 1
        }
        return m
    }

    // ============================================
    // 崩溃日志（crash-*.log）
    //
    // 崩溃日志由 [CrashHandler] 写，和 AppLogger 的 nibnya-*.log
    // 放在同一个目录，但是两套独立文件。用户不该被告知
    // 「崩溃日志要去文件夹里翻」，所以这里的日期 / 读取 / 清理
    // 全部把两种文件一起算进来。
    // ============================================

    private const val CRASH_PREFIX = "crash-"

    /** 从 `crash-2026-11-08_23-58-00.log` 取日期。 */
    private fun dayOfCrashFile(name: String): String? {
        if (!name.startsWith(CRASH_PREFIX)) return null
        val rest = name.removePrefix(CRASH_PREFIX)
        if (rest.length < 10) return null
        val d = rest.substring(0, 10)
        return if (d.length == 10 && d[4] == '-' && d[7] == '-' &&
            d.filterIndexed { i, _ -> i != 4 && i != 7 }.all { it.isDigit() }
        ) d else null
    }

    /** 某天的崩溃日志文件（新 -> 旧，同一秒可能有多份）。 */
    private fun crashFilesOfDay(day: String): List<File> {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return emptyList()
        }
        return dir.listFiles { f ->
            f.isFile && f.name.startsWith("$CRASH_PREFIX$day") && f.name.endsWith(".log")
        }?.sortedByDescending { it.name } ?: emptyList()
    }

    /** 某天有没有崩溃日志。给日期下拉做标记用（`2026-11-08 ⚠`）。 */
    fun hasCrashOn(day: String): Boolean = crashFilesOfDay(day).isNotEmpty()

    /** 今天崩溃过几次。 */
    fun crashCountToday(): Int = crashFilesOfDay(currentDay).size

    /**
     * 读某天的崩溃日志。
     *
     * crash-*.log 里没有 `[LEVEL][TAG]` 那套前缀，是整份文本
     * （含设备信息 + 完整堆栈）。所以 [minLevel] 对它只有
     * 「要不要显示」的意义：
     *   · null / INFO 及以上 → 全部显示（崩溃本身就是 ERROR 级别）
     *   · 关闭               → 不显示
     *
     * @param minLevel 级别过滤；null 表示全部
     * @param onlyCrash 只要崩溃部分（同一天既想看调试日志又只想看崩溃时用）
     */
    fun readDay(day: String, minLevel: Level? = null, onlyCrash: Boolean = false): String {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return ""
        }
        val sb = StringBuilder()

        // ---- 应用日志 + 系统日志（两个文件，按时间归并后合并）----
        if (!onlyCrash) {
            /*
             * 先收齐、排序、再合并。
             *
             * 不能对单个文件分别合并后再拼接 —— 同一天滚动出的
             * `nibnya-日期-2.log` 里可能有同一分钟的同一条日志被拆到两个文件，
             * 分开合并就数不出真实次数了。分文件存储后同理。
             */
            mergeByMinute(collectLogLines(day, minLevel)).forEach { sb.appendLine(it) }
        }

        // ---- 崩溃日志 crash-*.log ----
        // 崩溃属于 ERROR 级别，任何「仅 WARN」「仅 ERROR」筛选都该显示它；
        // 只有更严格的（不存在的）级别才可能排除。
        if (minLevel == null || rankOf(Level.ERROR.label) >= minLevel.rank) {
            val crashes = crashFilesOfDay(day)
            crashes.forEach { f ->
                try {
                    sb.appendLine()
                    sb.appendLine("########## ${f.name} ##########")
                    f.readLines().forEach { sb.appendLine(it) }
                } catch (_: Throwable) {
                }
            }
        }
        return sb.toString()
    }

    /** 读某天的崩溃日志原文（给弹窗里单独看堆栈用）。 */
    fun readCrashes(day: String): String {
        val sb = StringBuilder()
        crashFilesOfDay(day).forEach { f ->
            try {
                sb.appendLine("########## ${f.name} ##########")
                f.readLines().forEach { sb.appendLine(it) }
                sb.appendLine()
            } catch (_: Throwable) {
            }
        }
        return sb.toString()
    }

    /**
     * 清空日志：内存 + 磁盘上的当天文件。
     * 历史日期的文件不动 —— 用户要清的是「今天这一页」，
     * 顺手删掉前几天会让人觉得莫名其妙。
     */
    fun clear() {
        entries.clear()
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return
        }
        dir.listFiles { f ->
            f.isFile && (f.name.startsWith("$APP_FILE_PREFIX$currentDay") ||
                f.name.startsWith("$SYS_FILE_PREFIX$currentDay"))
        }?.forEach { it.delete() }
        sysLineCount = -1
    }

    // ============================================
    // 按天读取 / 按范围清理（2026-11-08）
    // ============================================

    /** 磁盘上已有的日志日期，新 -> 旧。形如 2026-11-08。 */
    fun logDays(): List<String> {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return emptyList()
        }
        if (!dir.exists()) return emptyList()
        // 调试日志 + 崩溃日志的日期一起算 —— 只有崩溃日志的那天
        // 也要能选到，不然刚崩完却「找不到今天的日志」。
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.mapNotNull { f -> dayOfFile(f.name) ?: dayOfCrashFile(f.name) }
            ?.distinct()?.sortedDescending() ?: emptyList()
    }

    /**
     * 从文件名 `nibnya-2026-11-08.log` / `syslog-2026-11-08-2.log` 取出日期。
     *
     * 两种前缀都要认 —— 否则某天只有系统日志时，日期下拉里根本选不到那天。
     */
    private fun dayOfFile(name: String): String? {
        val rest = when {
            name.startsWith(APP_FILE_PREFIX) -> name.removePrefix(APP_FILE_PREFIX)
            name.startsWith(SYS_FILE_PREFIX) -> name.removePrefix(SYS_FILE_PREFIX)
            else -> return null
        }
        if (rest.length < 10) return null
        val d = rest.substring(0, 10)
        return if (d.length == 10 && d[4] == '-' && d[7] == '-' &&
            d.filterIndexed { i, _ -> i != 4 && i != 7 }.all { it.isDigit() }
        ) d else null
    }

    /**
     * 读某一天的全部日志行（应用 + 系统），**按时间合并排序**。
     *
     * ## 为什么要合并排序
     * 2026-11-30 起两个来源写在不同文件里（`nibnya-*` / `syslog-*`）。
     * 简单地把两个文件首尾相接会得到「先一整段自己的、再一整段系统的」，
     * 完全丢掉了「我点了选档 → 紧接着系统报错」这种前后关系。
     * 所以必须按行首的时间戳做一次归并。
     *
     * **稳定排序**（sortedBy 是稳定排序）：同一秒内的行保持原有相对顺序，
     * 且应用日志排在系统日志之前（因为 files 按名字排序，nibnya- 在 syslog- 前）。
     *
     * @param minLevel 级别过滤；null 表示全部
     */
    private fun collectLogLines(day: String, minLevel: Level?): List<String> {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return emptyList()
        }

        val files = dir.listFiles { f ->
            f.isFile && f.name.endsWith(".log") &&
                (f.name.startsWith("$APP_FILE_PREFIX$day") ||
                    f.name.startsWith("$SYS_FILE_PREFIX$day"))
        }?.sortedBy { it.name } ?: return emptyList()

        val collected = ArrayList<String>()
        files.forEach { f ->
            try {
                f.readLines().forEach { line ->
                    if (line.isBlank()) return@forEach
                    if (minLevel == null) {
                        collected.add(line)
                    } else {
                        val lv = LEVEL_IN_LINE.find(line)?.groupValues?.get(1)
                        if (lv != null && rankOf(lv) >= minLevel.rank) collected.add(line)
                    }
                }
            } catch (_: Throwable) {
                // 单个文件读不动就跳过
            }
        }

        /*
         * 按 `HH:mm:ss` 排序。
         *
         * 稳定性很重要：同一秒内应用日志先于系统日志，因为 files 已按名字
         * 排好（nibnya- 早于 syslog-），sortedBy 保证相等元素保持原序。
         *
         * 不带时间前缀的行（理论上不会出现在这几个文件里）排到最前，不丢。
         */
        return collected.sortedBy { timeKeyOf(it) }
    }

    /** 从 `[HH:mm:ss]...` 取排序键；拿不到就给空串（排最前）。 */
    private fun timeKeyOf(line: String): String {
        if (line.length < 10 || line[0] != '[') return ""
        val a = line.indexOf(']')
        if (a <= 1) return ""
        val time = line.substring(1, a)
        return if (time.length >= 7 && time[2] == ':') time else ""
    }

    /**
     * 读某一天的日志文件。
     *
     * 历史文件里已经是 `[HH:mm:ss][LEVEL][tag] body` 的成品行，
     * 所以这里可以直接按级别过滤，不需要重新格式化。
     */
    fun readDay(day: String, minLevel: Level? = null): String =
        mergeByMinute(collectLogLines(day, minLevel)).joinToString("\n")

    /** 删除全部日志（含今天）。只给「清理日志…」这种用户明确确认过的入口用。 */
    fun deleteAll(): Int = pruneDays(keepDays = 0)

    /**
     * @param keepDays 保留的天数；0 = 全删
     */
    private fun pruneDays(keepDays: Int): Int {
        val dir = try {
            AppDirs.crashLogs()
        } catch (_: Throwable) {
            return 0
        }
        if (!dir.exists()) return 0

        // 用「日期字符串比较」而不是 lastModified：
        // 文件被复制/恢复过之后 mtime 不可信，日期在文件名里是最准的。
        val cutoff = if (keepDays <= 0) null else {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .format(Date(System.currentTimeMillis() - (keepDays - 1) * 24L * 3600_000L))
        }
        var n = 0
        dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.forEach { f ->
            // ⚠️ 崩溃日志同样受「保留范围」管：这个下拉叫
            //    「日志 · 保留范围」，用户不会认为崩溃日志可以例外。
            val d = dayOfFile(f.name) ?: dayOfCrashFile(f.name) ?: return@forEach
            if (cutoff == null || d < cutoff) {
                if (f.delete()) n++
            }
        }

        // 内存条目也跟着清：全删时清空；按天清时，超出范围的就没了
        if (cutoff == null || currentDay < cutoff) entries.clear()
        return n
    }

    /** 日志行里的级别：`][WARN][` */
    private val LEVEL_IN_LINE = Regex("""\]\[([A-Z]+)\]\[""")

    // ============================================
    // 重复合并（2026-11-29）
    // ============================================

    /**
     * 按**分钟**合并重复日志行。
     *
     * ## 规则
     * 同一分钟内 `[HH:mm:ss][LEVEL][tag] 正文` 完全相同的行，只留第一条，
     * 行尾追加 ` ×N`（N = 出现次数）。跨分钟重新计数。
     *
     * ```
     * 11:59:03 读库失败 ×37     ← 11:59 这一分钟刷了 37 次
     * 12:00:01 读库失败 ×4      ← 跨到 12:00 后重新计数
     * ```
     *
     * ## 为什么是「分钟」而不是「秒」
     * 按秒分桶时，「每秒刷一次、持续一小时」会得到 3600 行 `×1` —— 等于没合并。
     * 改成按分钟后同样的场景收敛成 60 行。（用户 2026-11-29 指定）
     *
     * ## 为什么在**读取时**合并，而不是写入时
     * 磁盘上必须保留原始证据：用户报问题时我们可能需要看到
     * 「到底是不是真的连刷了 37 次」，而不是一个已经算好的计数。
     * 合并只是**展示层**的折叠，随时可以换粒度重算。
     *
     * ## 分桶键里的「分钟」
     * 用行首 `[HH:mm:ss]` 的前 5 个字符（`HH:mm`）。**不看相邻行** ——
     * 不同的 tag 会交错出现，同一条日志在中间插了别人之后仍要能接着累加。
     *
     * @return 合并后的行；解析不出时间的行原样保留
     */
    fun mergeByMinute(lines: List<String>): List<String> {
        if (lines.size < 2) return lines

        // 桶：分钟 + 级别 + tag + 正文  ->  [首行, 次数]
        // 用 LinkedHashMap 保序，最终按首行出现顺序输出
        val buckets = LinkedHashMap<String, Pair<String, Int>>()
        val passthrough = ArrayList<String>()

        lines.forEach { line ->
            val key = mergeKeyOf(line)
            if (key == null) {
                // 空行 / 崩溃日志分隔头 / 解析不出来的行，一律不参与合并
                passthrough.add(line)
                return@forEach
            }
            val prev = buckets[key]
            buckets[key] = if (prev == null) (line to 1) else (prev.first to prev.second + 1)
        }

        /*
         * ⚠️ 不能直接输出 buckets —— 那样会把交错的行重新排到一起，
         * 「11:58:56 我点了选档 → 11:58:56 系统报错」的先后关系就丢了。
         * 所以按**原始行下标**排序输出。
         */
        val out = ArrayList<String>(buckets.size + passthrough.size)
        val emitted = HashSet<String>()
        lines.forEach { line ->
            val key = mergeKeyOf(line)
            if (key == null) {
                out.add(line)
                return@forEach
            }
            if (!emitted.add(key)) return@forEach      // 这个桶已经出过一行了
            val (first, count) = buckets[key] ?: return@forEach
            out.add(if (count > 1) "$first ×$count" else first)
        }
        return out
    }

    /**
     * 合并用的桶键。解析失败返回 null（该行不参与合并）。
     *
     * 形如 `[11:59:03][WARN][MapPage] 正文` → `11:59|WARN|MapPage|正文`
     */
    private fun mergeKeyOf(line: String): String? {
        if (line.length < 14 || line[0] != '[') return null
        // 崩溃日志的分隔头 / 段落标题，绝不能被合并
        if (line.startsWith("##########")) return null

        val a = line.indexOf(']')
        if (a <= 1) return null
        val time = line.substring(1, a)          // HH:mm:ss
        // 只认纯时间戳；内容里带 [ ] 的正文不会被误判成时间
        if (time.length < 7 || time[2] != ':') return null

        val b = line.indexOf('[', a + 1)
        val c = if (b > 0) line.indexOf(']', b) else -1
        if (b < 0 || c < 0) return null
        val level = line.substring(b + 1, c)

        val d = line.indexOf('[', c + 1)
        val e = if (d > 0) line.indexOf(']', d) else -1
        if (d < 0 || e < 0) return null
        val tag = line.substring(d + 1, e)

        val body = line.substring(e + 1).trimStart()

        /*
         * 系统日志在比对前先做归一化（2026-12-01）。
         *
         * 典型场景：一次列 12 个世界，每个的 world_icon.jpeg 都读失败，
         * 正文只有路径里的世界 ID 不同 —— 原样比对是 12 行，
         * 归一化后是 1 行 ×12。
         *
         * ⚠️ **只对系统日志做**。应用自己的日志里「打开世界 A / 打开世界 B」
         *    这类正文的差异是有意义的信息，抹平了就是把不同的事合并了。
         */
        val keyBody = if (tag.contains(SYS_TAG_PREFIX)) {
            SystemLogCapture.normalizeForRepeat(body)
        } else {
            body
        }

        // 分钟粒度：只用 HH:mm（H:mm 这种也统一补零对齐）
        val hm = if (time[1] == ':') "0" + time.substring(0, 1) + time.substring(1, 4)
                 else time.substring(0, 5)
        return hm + "|" + level + "|" + tag + "|" + keyBody
    }

    fun exportToFile(): File? {
        val logs = buildString {
            append(getLogsFromDiskOrMemory())
            // 崩溃日志跟着一起导出：用户反馈问题时只想发一份文件
            val crash = readCrashes(currentDay)
            if (crash.isNotBlank()) {
                appendLine()
                appendLine("########## ${currentDay} 崩溃日志 ##########")
                append(crash)
            }
        }
        if (logs.isEmpty()) return null
        return try {
            val dir = AppDirs.crashLogs()
            if (!dir.exists()) dir.mkdirs()
            val fileName = "debug-${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())}.log"
            val file = File(dir, fileName)
            FileOutputStream(file).use { it.write(logs.toByteArray()) }
            file
        } catch (_: Exception) {
            null
        }
    }
}
