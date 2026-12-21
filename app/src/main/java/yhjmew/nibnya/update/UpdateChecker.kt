package yhjmew.nibnya.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 在线更新（2026-12-21）。
 *
 * ## 来源
 * 参考 `C:\AI文件夹\oreui-packer` 的实现（那个项目已经跑熟了），
 * 但不是照搬：
 *   · 它是 Java + OkHttp + AppCompat，本项目没有这些依赖
 *   · 它的更新源是写死的四条，本项目留给调用方决定
 *
 * ## 清单格式（update.json）
 * ```json
 * {
 *   "version": "1.0.5",
 *   "changelog": { "zh": "...", "en": "..." },
 *   "downloadSources": [
 *     { "name": "GitHub", "url": "https://.../app.apk", "region": "海外" }
 *   ]
 * }
 * ```
 * 只读这几个字段。`forceUpdate` / `minVersion` / `versionCode` 暂不处理 ——
 * 用户明确要求「只做普通提示」，不做强制更新。
 *
 * ## 为什么用 HttpURLConnection 而不是 OkHttp
 * 只有一个 GET 请求，犯不上为此引一个 2MB 的依赖。
 * 项目里到处是 `java.net` + 协程，保持一致。
 */
object UpdateChecker {

    /** 检查结果。 */
    sealed class Result {
        /** 有新版。 */
        data class Available(
            val version: String,
            val changelog: String,
            val sources: List<Source>,
        ) : Result()

        /** 已是最新。 */
        object UpToDate : Result()

        /** 检查失败（网络、解析、所有源都不通）。 */
        data class Failed(val message: String) : Result()
    }

    /** 一个下载源。 */
    data class Source(val name: String, val url: String, val region: String)

    /**
     * 清单地址列表，按顺序尝试，第一个成功就停。
     *
     * ## 顺序有讲究
     * Cloudflare Pages 放第一条：国内外都能访问，大陆用户命中它最快。
     * GitHub raw 放第二条兜底 —— raw.githubusercontent.com 在大陆
     * 经常超时，放前面会让那边的用户每次启动都白等 8 秒。
     *
     * 两个源的 `update.json` 内容必须一致（同一个 docs/ 目录推上去）。
     */
    private val MANIFEST_URLS = arrayOf(
        "https://nibnya.pages.dev/update.json",       // Cloudflare Pages（国内外）
        "https://raw.githubusercontent.com/yinghuajimew/Nibnya/main/docs/update.json",
    )

    /** 单次请求超时。三个源都不通时最坏要等这么久 ×源数。 */
    private const val TIMEOUT_MS = 8000

    /** 当前版本名（`versionName`）。 */
    fun currentVersion(ctx: Context): String = try {
        @Suppress("DEPRECATION")
        val info: PackageInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        info.versionName ?: "0"
    } catch (_: Throwable) {
        "0"
    }

    /**
     * 检查更新。**必须在协程里调用** —— 内部用 [Dispatchers.IO]。
     */
    suspend fun check(ctx: Context): Result = withContext(Dispatchers.IO) {
        var lastError = ""
        for (url in MANIFEST_URLS) {
            try {
                val json = fetch(url) ?: continue
                return@withContext parse(ctx, json)
            } catch (e: Throwable) {
                lastError = e.message ?: e.javaClass.simpleName
                yhjmew.nibnya.util.AppLogger.warn(
                    "Update", "更新源失败 $url：$lastError"
                )
            }
        }
        Result.Failed(lastError)
    }

    /**
     * 拉一个 JSON 文本。
     *
     * `Accept-Encoding: identity` 是必须的：GitHub raw 会按 gzip 返回，
     * 而 HttpURLConnection **不会**自动解压（它只在客户端显式声明 gzip
     * 时才解），不写这一行拿到的就是乱码。
     */
    private fun fetch(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Nibnya-Android")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val trimmed = text.trim().removePrefix("\uFEFF")
            if (!trimmed.startsWith("{")) {
                throw IllegalStateException("不是 JSON")
            }
            trimmed
        } finally {
            conn.disconnect()
        }
    }

    /** 解析清单并和当前版本比较。 */
    private fun parse(ctx: Context, json: String): Result {
        val root = JsonParser.parseString(json).asJsonObject

        val latest = sanitize(root.string("version") ?: return Result.Failed("清单缺少 version"))
        val current = sanitize(currentVersion(ctx))

        if (!isNewer(current, latest)) return Result.UpToDate

        // 更新日志：按应用自己的语言取，不是系统语言
        val changelog = pickChangelog(ctx, root)

        val sources = ArrayList<Source>()
        root.getAsJsonArray("downloadSources")?.forEach { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val url = o.string("url") ?: return@forEach
            sources.add(
                Source(
                    name = o.string("name") ?: "镜像",
                    url = url,
                    region = o.string("region") ?: "",
                )
            )
        }

        return Result.Available(latest, changelog, sources)
    }

    private fun pickChangelog(ctx: Context, root: JsonObject): String {
        val obj = root.get("changelog")
        // 新格式：{"zh":"...","en":"..."}
        if (obj != null && obj.isJsonObject) {
            val o = obj.asJsonObject
            val zh = o.string("zh")
            val en = o.string("en")
            return if (isChinese(ctx)) (zh ?: en ?: "") else (en ?: zh ?: "")
        }
        // 旧格式：直接一个字符串
        return root.string("changelog") ?: ""
    }

    /** 应用自身的语言（不是系统语言）。 */
    private fun isChinese(ctx: Context): Boolean = try {
        val lang = ctx.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getString("app_language", null)
            ?: if (java.util.Locale.getDefault().language.contains("zh")) "zh" else "en"
        lang == "zh"
    } catch (_: Throwable) {
        java.util.Locale.getDefault().language.contains("zh")
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    /**
     * 版本号 → 可比较的数字序列。
     *
     * ## 为什么不能简单截掉字母
     * 用户用 `1.0.4a` / `1.0.4b` 这样的字母区分测试版，正式版是纯数字。
     * 如果直接把字母截掉，`1.0.4a` 和 `1.0.4b` 都会变成 `1.0.4`，
     * 于是 b 永远收不到 a 之后的更新。
     *
     * ## 现在怎么做
     * 把尾部那串字母当成**第 5 段**的数值：`a`=1、`b`=2 … `z`=26。
     *
     * ```
     * 1.0.4      → [1, 0, 4, 0, 0]     正式版
     * 1.0.4a     → [1, 0, 4, 0, 1]
     * 1.0.4b     → [1, 0, 4, 0, 2]
     * 1.0.4.1    → [1, 0, 4, 1, 0]     ← 数字段优先于字母段
     * 1.0.5a     → [1, 0, 5, 0, 1]
     * ```
     *
     * 这样：
     *   · `1.0.4 < 1.0.4a < 1.0.4b < 1.0.4.1 < 1.0.5`
     *   · 正式版（纯数字）永远排在同一个基础版本的所有测试版之后
     *
     * 多个字母（`1.0.4ab`）按 26 进制拼：a=1、ab=1*26+2=28。
     * 这比"取第一个字母"更不容易撞号。
     *
     * `+` 之后是构建元数据（提交哈希），比较时整个丢掉：
     * `1.0.5a+a0a606e` 与 `1.0.5a` 视为同一版本。
     */
    fun versionParts(raw: String?): List<Int> {
        var v = raw?.trim().orEmpty()
        if (v.isEmpty()) return emptyList()
        // 去掉 v 前缀
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1).trim()
        if (v.isEmpty()) return emptyList()

        /*
         * ⚠️ 先砍掉构建元数据（2026-12-21）。
         *
         * 版本号现在会带提交哈希：`1.0.5a+a0a606e` / `1.0.5a+a0a606e-dirty`
         * （见 app/build.gradle 的 gitCommitHash）。如果直接往下走，
         * `+` 之后那串十六进制里的字母会被当成字母后缀一起算：
         *
         *   1.0.5a          → [1,0,5,0,1]
         *   1.0.5a+a0a606e  → [1,0,5,0,18283]   ← 错
         *
         * 后果是同一个版本号的两个包互相认为对方更新，在线更新直接失效。
         * 按 semver 的约定，`+` 之后是 build metadata，**比较时一律忽略**；
         * 它只用于展示（侧边栏 / 设置弹窗里看是哪个提交打的包）。
         */
        val plus = v.indexOf('+')
        if (plus >= 0) v = v.substring(0, plus)

        // 拆成「数字前缀」+「字母后缀」
        val cut = v.indexOfFirst { !(it in '0'..'9' || it == '.') }
        val numeric = (if (cut >= 0) v.substring(0, cut) else v).trimEnd('.')
        val suffix = if (cut >= 0) v.substring(cut) else ""

        if (numeric.isEmpty()) return emptyList()

        val parts = numeric.split('.').map { it.toIntOrNull() ?: 0 }.toMutableList()
        // 补到 4 段，保证字母段永远在第 5 位
        while (parts.size < 4) parts.add(0)

        /*
         * 字母后缀 → 26 进制的值。
         * 只认 ASCII 字母；别的字符（-、_、+ 等）当分隔符忽略。
         */
        var letterValue = 0
        for (ch in suffix.lowercase()) {
            if (ch in 'a'..'z') {
                letterValue = letterValue * 26 + (ch - 'a' + 1)
            }
        }
        parts.add(letterValue)
        return parts
    }

    /** 兼容旧调用：洗成 `1.0.4.1` 这种点分形式（字母会被丢掉）。 */
    fun sanitize(raw: String?): String {
        val p = versionParts(raw)
        if (p.isEmpty()) return ""
        // 去掉尾部的 0，保持 "1.0.4" 而不是 "1.0.4.0.0"
        var end = p.size
        while (end > 1 && p[end - 1] == 0) end--
        return p.subList(0, end).joinToString(".")
    }

    /**
     * [latest] 是否比 [current] 新。
     *
     * 按点分段逐位比较，缺的位当 0：`1.0` == `1.0.0`。
     */
    fun isNewer(current: String, latest: String): Boolean {
        val pa = versionParts(current)
        val pb = versionParts(latest)
        if (pa.isEmpty() || pb.isEmpty()) return false
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrNull(i) ?: 0
            val y = pb.getOrNull(i) ?: 0
            if (y > x) return true
            if (y < x) return false
        }
        return false
    }

    // ── 下载与安装 ────────────────────────────────────────────

    /**
     * 下载目录：`<外部私有目录>/Download/updates`。
     *
     * 放外部私有目录而不是公共 Download/：不需要存储权限，
     * 卸载应用时系统会一起清掉，不会在用户手机里留垃圾。
     */
    fun downloadDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(ctx.filesDir, "downloads")
        return File(base, "updates").apply { if (!exists()) mkdirs() }
    }

    /**
     * 下载 APK。
     *
     * @param onProgress `(已下载字节, 总字节)`；总字节未知时为 -1
     * @return 下载好的文件；失败抛异常
     */
    suspend fun download(
        ctx: Context,
        source: Source,
        fileName: String,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val conn = (URL(source.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Nibnya-Android")
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong
            val out = File(downloadDir(ctx), fileName)
            val tmp = File(out.parentFile, out.name + ".part")

            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        done += n
                        /*
                         * 每 256KB 上报一次。每个 chunk 都发一次会让
                         * 主线程被进度刷新淹没（64KB 的 chunk 一秒能来几百个）。
                         */
                        if (done - lastReport >= 256 * 1024) {
                            lastReport = done
                            onProgress(done, total)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(tmp.length(), tmp.length())
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            out
        } finally {
            conn.disconnect()
        }
    }

    /** [install] 的结果，用来决定给用户什么提示。 */
    enum class InstallResult {
        /** 系统安装界面已拉起。 */
        STARTED,

        /** 缺「安装未知应用」权限，已经跳到授权页。 */
        NEED_PERMISSION,

        /** 安装包不存在。 */
        FILE_MISSING,

        /** 其它失败。 */
        FAILED,
    }

    /**
     * 「安装未知应用」权限是否已给。
     *
     * ⚠️ 必须包 try：`canRequestPackageInstalls()` 在**没有声明**
     * `android.permission.REQUEST_INSTALL_PACKAGES` 时会直接抛
     * SecurityException（"Need to declare ... to call this api"）。
     * 上一版没包，异常冒到调用方的 catch，用户看到的是
     * 「下载失败」—— 明明下载已经成功了（2026-12-21 修）。
     */
    private fun canInstall(ctx: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    } catch (_: Throwable) {
        false
    }

    /**
     * 拉起系统安装界面。
     *
     * Android 8+ 还要「安装未知应用」权限；没有就跳到授权页。
     * 用户授权回来后，调用方再调一次即可（文件还在，不用重下）。
     */
    fun install(ctx: Context, apk: File): InstallResult {
        if (!apk.exists()) return InstallResult.FILE_MISSING

        if (!canInstall(ctx)) {
            try {
                val i = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (_: Throwable) {
            }
            return InstallResult.NEED_PERMISSION
        }

        return try {
            val uri = FileProvider.getUriForFile(
                ctx, ctx.packageName + ".fileprovider", apk,
            )
            /*
             * 用 ACTION_INSTALL_PACKAGE 而不是 ACTION_VIEW：
             * 前者是「装这个包」的明确意图，后者要靠 MIME 猜。
             * 从 Android 8 起两者行为一致，但老设备上前者更稳。
             */
            @Suppress("DEPRECATION")
            val i = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            InstallResult.STARTED
        } catch (e: Throwable) {
            yhjmew.nibnya.util.AppLogger.warn(
                "Update", "拉起安装器失败：${e.message}"
            )
            InstallResult.FAILED
        }
    }

    /** 清理旧的安装包：只留比当前版本新的。 */
    fun cleanup(ctx: Context) {
        try {
            val cur = currentVersion(ctx)
            downloadDir(ctx).listFiles()?.forEach { f ->
                val n = f.name
                if (!n.startsWith("update_") || !n.endsWith(".apk")) return@forEach
                // 文件名里带了版本：update_1.0.5.apk
                val ver = n.removePrefix("update_").removeSuffix(".apk")
                if (!isNewer(cur, ver) && ver != cur) f.delete()
            }
        } catch (_: Throwable) {
        }
    }
}
