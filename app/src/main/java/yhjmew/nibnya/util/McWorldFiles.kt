package yhjmew.nibnya.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * `.mcworld` 文件处理（2026-12-17）。
 *
 * 用户原话：「mcworld后面格式的文件扫描检测，同时在长按菜单分享的选项，
 * 只要能扫描到这个有后缀格式的存档，也可以支持进行分享，打开到存档当中
 * 进行修改如果分享后并没有返回对应的一个保存的地方，可以给用户一个选择，
 * 让他要保存到哪里……可以直接进行修改，无需导入mc，修改完后依旧打包回去」。
 *
 * ## .mcworld 是什么
 * 就是一个 zip，根目录直接是 level.dat / db/（不能再套一层世界文件夹）。
 * Minecraft 能直接「导入」它 —— 但我们的做法是原地改：
 * ```
 * 解包到工作目录 → 当作普通存档改 → 重新打包覆盖原 .mcworld
 * ```
 * 这样不用先导入游戏再导回来。
 *
 * ## 为什么用 ZipInputStream 而不是 ZipFile
 * ZipFile 要按名字随机读，需要能 seek —— 公共目录里的文件不一定给。
 * 流式解包不依赖 seek，更稳。
 */
object McWorldFiles {

    const val EXT = ".mcworld"

    /** 列出一个目录下的 `.mcworld` 文件（不递归），按修改时间倒序。 */
    fun listIn(dir: File): List<File> {
        val out = ArrayList<File>()
        try {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(EXT, ignoreCase = true)) out.add(f)
            }
        } catch (_: Throwable) {
        }
        out.sortByDescending { it.lastModified() }
        return out
    }

    /**
     * 解包一个 .mcworld 到 [destDir]。
     *
     * @return 解出的文件数；0 表示失败（不是 zip / 空包）
     */
    fun unpack(src: File, destDir: File): Int {
        if (!src.exists() || !src.isFile) return 0
        if (!destDir.exists() && !destDir.mkdirs()) return 0

        var count = 0
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(src))).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    /*
                     * ⚠️ 防目录穿越（zip slip）。
                     *
                     * 损坏或恶意的包可能含 `../../xxx` 这样的条目名。
                     * 只接受「解压后仍在 destDir 下」的路径，否则跳过。
                     * 用户可以从网上下 mcworld，这不是假想的风险。
                     */
                    val name = e.name.replace('\\', '/')
                    val target = File(destDir, name)
                    val destPath = target.canonicalPath
                    val rootPath = destDir.canonicalPath
                    if (!destPath.startsWith(rootPath + File.separator) &&
                        destPath != rootPath
                    ) {
                        continue
                    }

                    if (e.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                        count++
                    }
                    zis.closeEntry()
                }
            }
        } catch (e: Throwable) {
            AppLogger.warn("McWorld", "解包失败 ${src.name}: ${e.message}")
            return 0
        }
        return count
    }

    /**
     * 把 [worldDir] 打包成 .mcworld 覆盖到 [out]。
     *
     * ⚠️ 跳过 LOCK/LOG/LOG.old —— LevelDB 的临时文件，打进包里会让
     * 游戏打开时报锁冲突。
     */
    fun pack(worldDir: File, out: File): Boolean {
        if (!worldDir.exists() || !worldDir.isDirectory) return false
        return try {
            out.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zos ->
                worldDir.walkTopDown().forEach { f ->
                    if (f == worldDir) return@forEach
                    val n = f.name
                    if (n == "LOCK" || n == "LOG" || n == "LOG.old") return@forEach

                    val entryName = f.relativeTo(worldDir).path.replace('\\', '/')
                    if (f.isDirectory) {
                        zos.putNextEntry(ZipEntry("$entryName/"))
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(ZipEntry(entryName))
                        FileInputStream(f).use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val k = input.read(buf)
                                if (k <= 0) break
                                zos.write(buf, 0, k)
                            }
                        }
                        zos.closeEntry()
                    }
                }
            }
            true
        } catch (e: Throwable) {
            AppLogger.warn("McWorld", "打包失败：${e.message}")
            false
        }
    }

    /**
     * 把 .mcworld 分享给别的应用（2026-12-17）。
     *
     * ## 为什么需要 FileProvider
     * Android 7+ 禁止把 `file://` 放进 Intent —— 直接抛
     * FileUriExposedException。必须走 content://。
     *
     * 项目的 FileProvider 只授 `Download/Nibnya/` 与 cache 目录
     * （见 res/xml/file_paths.xml）。所以分享时先把文件**复制到
     * cache/share/ 下，再交给 FileProvider —— 这样无论原文件在哪
     * （Android/data、/data/user/0、外置存储）都能分享。
     *
     * @return true = 已发起 share chooser
     */
    fun share(ctx: Context, file: File): Boolean {
        if (!file.exists()) return false
        return try {
            val shareDir = File(ctx.cacheDir, "share").apply { mkdirs() }
            val copy = File(shareDir, file.name)
            file.copyTo(copy, overwrite = true)

            val uri = FileProvider.getUriForFile(
                ctx, "${ctx.packageName}.fileprovider", copy
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(intent, file.name))
            true
        } catch (e: Throwable) {
            AppLogger.warn("McWorld", "分享失败：${e.message}")
            false
        }
    }
}
