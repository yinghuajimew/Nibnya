package yhjmew.nibnya.editor.dialogs

import yhjmew.nibnya.util.AppLogger

/**
 * 按来源过滤日志正文（2026-11-29）。
 *
 * 日志现在混着两个来源：
 *   · 应用自己写的（153 个 `AppLogger.xxx()` 调用点）
 *   · 从 logcat 采集回来的本进程日志（tag 带 `sys:` 前缀，见 `SystemLogCapture`）
 *
 * 两者写在同一份文件里按时间交织 —— 排查时最有用的是
 * 「我点了选档 → 紧接着系统报错」这种前后关系。但查看时经常只想看其中一边：
 * 查自己的逻辑嫌系统日志吵，查 native 崩溃时又只想看系统。
 *
 * ## 非日志行的归属
 * 不以 `[` 开头的行（空行、崩溃日志的 `##########` 分隔头、Java 异常堆栈续行）
 * **跟随上一行的归属**。否则一段堆栈会被从中间截断，看起来像日志坏了。
 *
 * @param source 0 全部 / 1 仅应用内 / 2 仅系统
 */
internal fun String.filterByLogSource(source: Int): String {
    if (source == 0) return this

    val wantSystem = source == 2
    val out = StringBuilder(length)
    var lastWasSystem = wantSystem

    lineSequence().forEach { line ->
        /*
         * 判定是否为「日志行」：`[HH:mm:ss][LEVEL][TAG] body`
         * 位置 3 必须是 ':' —— 否则像 `########## ... ##########` 这种
         * 也以 [ 开头的续行会被误当成日志行。
         */
        val isLogLine = line.startsWith("[") && line.length > 14 && line[3] == ':'
        if (isLogLine) {
            lastWasSystem = AppLogger.isSystemLine(line)
        }
        if (lastWasSystem == wantSystem) out.appendLine(line)
    }
    return out.toString()
}
