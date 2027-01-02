package yhjmew.nibnya

import android.content.ComponentCallbacks2
import yhjmew.nibnya.util.AppFont.tf
import yhjmew.nibnya.util.FontAlertDialog
import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.activity.viewModels
import com.google.gson.*
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.io.*
import java.util.*
import yhjmew.nibnya.editor.dialogs.*
import yhjmew.nibnya.update.UpdateChecker
import yhjmew.nibnya.update.UpdateUi
import yhjmew.nibnya.editor.dialogs.formatBytesForAudit
import yhjmew.nibnya.editor.EditorViewModel
import yhjmew.nibnya.world.PackageResolver
import yhjmew.nibnya.world.PackagePrefs
import yhjmew.nibnya.world.WorldViewModel
import yhjmew.nibnya.world.WorldViewModel.BackupItem
import yhjmew.nibnya.world.WorldViewModel.CacheItem
import yhjmew.nibnya.world.WorldViewModel.WorldItem
import yhjmew.nibnya.mapart.MapArtViewModel
import yhjmew.nibnya.mapart.MapArtViewModel.InventorySlotInfo
import yhjmew.nibnya.mapart.showSlotGrid
import yhjmew.nibnya.ui.ButtonStyles
import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.util.FontFactory
import yhjmew.nibnya.util.FontDialogHook
import yhjmew.nibnya.util.AuditLog
import yhjmew.nibnya.mapart.showPuzzlePreview
import yhjmew.nibnya.nbt.BedrockParser
import yhjmew.nibnya.nbt.NbtTranslator
import yhjmew.nibnya.nbt.adapter.NbtAdapter
import yhjmew.nibnya.nbt.adapter.NbtTreeAdapter
import yhjmew.nibnya.util.AppDirs
import yhjmew.nibnya.util.PrivilegedExec
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.util.CrashHandler
import yhjmew.nibnya.util.DraftAutoSaver
import yhjmew.nibnya.util.DraftStore
import yhjmew.nibnya.util.NbtClipboard
import yhjmew.nibnya.util.NbtExporter
import yhjmew.nibnya.util.WorldExporter
import yhjmew.nibnya.util.TrashStore
import yhjmew.nibnya.util.ColorApplier
import yhjmew.nibnya.util.ColorScheme

class MainActivity : ComponentActivity() {

    // ============================================
    // ViewModels
    // ============================================
    internal val editorVM: EditorViewModel by viewModels()
    internal val worldVM: WorldViewModel by viewModels()
    internal val mapVM: MapArtViewModel by viewModels()

    // ============================================
    // UI 控件
    // ============================================
    internal var etWorldName: EditText? = null
    internal var nbtListView: ListView? = null
    internal var tvCurrentPath: TextView? = null
    internal var tvFullscreenPath: TextView? = null
    internal var layoutNormalUi: View? = null
    internal var layoutEditorHeader: View? = null
    internal var layoutFullscreenBar: View? = null
    internal var viewSidebar: View? = null

    // ============================================
    // 适配器
    // ============================================
    internal var nbtAdapter: NbtAdapter? = null

    /**
     * NBT 搜索框里最近一次的内容（2026-12-28）。
     *
     * 用户：「搜索完对应一个键的中文或者英文的时候，并不会搜索完
     * 保留下来」—— 把查询词放在这里：重新打开搜索框会预填，回车
     * 关窗后也继续生效；refreshAdapter / 切树形模式重建 adapter
     * 时会自动重新过滤一遍，不会丢。
     */
    internal var editorSearchQuery: String? = null
    internal var nbtTreeAdapter: NbtTreeAdapter? = null

    // ============================================
    // 缓存
    // ============================================
    internal var cacheMapList: MutableList<String>? = null
    internal var cacheVillageList: MutableList<String>? = null
    internal var cachePlayerList: MutableList<String>? = null

    // ============================================
    // UI 状态
    // ============================================
    internal var isNightMode = false
    internal var isFullScreen = false

    /** 启动时自动检查更新的开关（默认开）。 */
    private val KEY_AUTO_UPDATE = "update_auto_check"

    /** 首次启动的默认配色是否已经套过（只写一次）。 */
    private val KEY_FIRST_THEME_DONE = "first_launch_theme_done"

    /** 底部三格导航（主页 / 地图 / 其他）。在 initViews() 里创建。 */
    internal var bottomNav: BottomNavController? = null

    /** 地图页控制器（只读地形预览）。在 initViews() 里创建，onDestroy 释放。 */
    internal var mapPage: yhjmew.nibnya.map.MapPageController? = null
    internal var currentLang: String? = null
    internal var prefs: SharedPreferences? = null

    // ============================================
    // 拼图状态
    // ============================================
    var puzzleRows = 1
    var puzzleCols = 1
    var currentTargetMapArray: JsonArray? = null
    private var puzzleImageUri: Uri? = null

    /**
     * 自由裁剪模式下待用的裁剪矩形（**原图像素坐标**）。
     * null 表示走「按行列切」。选完槽位后连同图片一起交给生成器。
     */
    private var pendingPuzzleCrop: android.graphics.RectF? = null

    /**
     * 行列模式的补边颜色：-1 = 不补边（居中裁剪，默认）；
     * 0 = 黑 / 1 = 白 / 2 = 透明。与 [pendingPuzzleCrop] 互斥。
     */
    private var pendingPuzzlePad: Int = -1




    private val safPathLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            worldVM.setSafPath(uri)
            prefs?.edit()?.putString("saf_tree_uri", uri.toString())?.apply()
            prefs?.edit()?.putString("last_path", "$uri/")?.apply()
            toast(getString(R.string.msg_saf_selected))
            showWorldSelector()
        }
    }

    /**
     * issue #6：统一切换路径 + 持久化，避免重启后回退到 Android/data（需 Shizuku）
     */
    private fun applyPath(newPath: String) {
        worldVM.switchPath(newPath)
        prefs?.edit()?.putString("last_path", newPath)?.apply()
    }

    // ============================================
    // 导出到用户自选目录（SAF，无需存储权限）
    // ============================================
    /** 待导出的内容（用户选目录期间暂存） */
    internal var pendingExportContent: String? = null
    internal var pendingExportName: String? = null

    /**
     * 字体文件选择（U7，2026-12-06）。
     *
     * 用 `OpenDocument` 而不是 `GetContent`：前者拿到的 Uri 有持久
     * 读权限，用户重装/重启后仍能打开；后者只有一次性权限，
     * 下次启动字体就失效了。
     */
    internal val fontPickLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            /*
             * 复制到应用私有目录再加载。
             *
             * 不直接用 uri：Typeface.createFromFile 只认文件路径，
             * content:// 读不了；而且外部文件随时可能被删。
             * 复制一份到 filesDir/fonts/ 最稳，也就几十 KB 到几 MB。
             */
            val dir = AppFont.fontDir(this)
            if (!dir.exists()) dir.mkdirs()

            /*
             * 用**原始文件名**，不自己编号（2026-12-07 修）。
             *
             * 之前用时间戳（font_1796567640287），用户在列表里
             * 完全分不清哪个是微软雅黑、哪个是思源黑体 —— 只能挨个点开试。
             * 字体文件本来就有名字，直接沿用最直观。
             *
             * 重名时加 (2)(3) 后缀，不覆盖已有的。
             */
            val original = queryDisplayName(uri)?.takeIf { it.isNotBlank() } ?: "font.ttf"
            // 去掉扩展名，统一按业务需要补
            val baseName = original.substringBeforeLast('.', original)
                .ifBlank { "font" }
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            var dst = java.io.File(dir, "$baseName.ttf")
            var seq = 2
            while (dst.exists()) {
                dst = java.io.File(dir, "$baseName ($seq).ttf")
                seq++
            }

            contentResolver.openInputStream(uri)?.use { ins ->
                dst.outputStream().use { out -> ins.copyTo(out) }
            }

            if (!dst.exists() || dst.length() == 0L) {
                toast(getString(R.string.font_import_failed))
                return@registerForActivityResult
            }

            /*
             * 先验证能不能解析 —— 用户可能选了个不是字体的文件
             * （.ttf 后缀但内容是别的，或者是 .zip）。
             * 解析失败就明确拒绝，别等到整个界面字体变回默认才让人困惑。
             */
            try {
                android.graphics.Typeface.createFromFile(dst)
            } catch (e: Throwable) {
                dst.delete()
                toast(getString(R.string.font_invalid))
                return@registerForActivityResult
            }

            AppFont.setCustomPath(this, dst.absolutePath)
            AppFont.setSelectedId(this, AppFont.FONT_CUSTOM)
            toast(getString(R.string.font_applied))
            recreateForFont()
        } catch (e: Throwable) {
            AppLogger.warn("Font", "导入字体失败：${e.message}")
            toast(getString(R.string.font_import_failed))
        }
    }

    /**
     * 换字体后重建界面。
     *
     * 字体是在 View 创建时设的，已经画出来的控件没法热更新
     * （除非遍历整棵树重设，但那样 LayoutParams、选中状态都得重算）。
     * `recreate()` 会重建 Activity，比让用户手动大退轻一点。
     */
    /**
     * 取 SAF Uri 背后的真实文件名（2026-12-07）。
     *
     * 字体列表要显示「微软雅黑」而不是「font_1796567640287」，
     * 所以导入时必须把原始名字留下来。
     */
    private fun queryDisplayName(uri: android.net.Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun recreateForFont() {
        try {
            recreate()
        } catch (e: Throwable) {
            AppLogger.warn("Font", "重建界面失败：${e.message}")
        }
    }

    private val exportDirLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val content = pendingExportContent
        val name = pendingExportName
        val srcFilePath = pendingExportFilePath
        pendingExportContent = null
        pendingExportName = null
        pendingExportFilePath = null
        if (uri == null || name == null) return@registerForActivityResult

        // 情形 A：已打包好的文件（.mcworld）—— 直接复制
        if (srcFilePath != null) {
            val ok = try {
                val src = File(srcFilePath)
                val dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(this, uri)
                val doc = dir?.createFile("application/octet-stream", name)
                if (doc != null) {
                    contentResolver.openOutputStream(doc.uri)?.use { out ->
                        FileInputStream(src).use { input -> input.copyTo(out, 64 * 1024) }
                    }
                    src.delete()
                    true
                } else false
            } catch (e: Exception) {
                AppLogger.warn("Export", R.string.log_export_mcworld_saf_failed, e.message)
                false
            }
            toast(getString(if (ok) R.string.toast_exported_ok else R.string.toast_export_failed))
            return@registerForActivityResult
        }

        // 情形 B：文本内容（JSON/SNBT/TXT）
        if (content == null) return@registerForActivityResult
        if (NbtExporter.saveViaSaf(this, uri, name, content)) {
            toast(getString(R.string.toast_exported_ok))
        } else {
            toast(getString(R.string.toast_export_failed))
        }
    }

    /** 让用户选一个目录来保存导出文件 */
    internal fun startExportToChosenDir(element: JsonElement, fmt: Int, nameHint: String?) {
        pendingExportContent = NbtClipboard.formatAs(element, fmt)
        pendingExportName = NbtExporter.buildFileName(nameHint, fmt)
        exportDirLauncher.launch(null)
    }

    internal val puzzleImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult

        // 是否每次都询问「要不要调整裁剪」
        //  · 设置里关掉 → 直接按当前行列装箱（等于「不调整」）
        //  · 询问时勾了「不再提示」→ 记住本次选择，以后照办
        val pref = getSharedPreferences("nbt_config", android.content.Context.MODE_PRIVATE)
        val askCrop = pref.getBoolean("puzzle_ask_crop", true)
        val skipCrop = pref.getBoolean("puzzle_skip_crop", false)

        // 直接装箱的分支
        fun packDirectly() {
            puzzleImageUri = uri
            pendingPuzzleCrop = null
            mapVM.scanInventory(this)
        }

        if (!askCrop) {
            if (skipCrop) packDirectly() else openPuzzlePreview(uri)
            return@registerForActivityResult
        }

        // 询问框（带「不再提示」）
        val chk = android.widget.CheckBox(this).apply {
            text = getString(R.string.chk_dont_ask_again)
            val pad = (10 * resources.displayMetrics.density).toInt()
            setPadding(pad * 2, pad, 0, pad)
        }
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_puzzle_ask_crop))
            .setMessage(getString(R.string.msg_puzzle_ask_crop))
            .setView(chk)
            .setPositiveButton(getString(R.string.btn_go_crop)) { _, _ ->
                if (chk.isChecked) {
                    pref.edit().putBoolean("puzzle_ask_crop", false)
                        .putBoolean("puzzle_skip_crop", false).apply()
                }
                openPuzzlePreview(uri)
            }
            .setNegativeButton(getString(R.string.btn_skip_crop)) { _, _ ->
                if (chk.isChecked) {
                    pref.edit().putBoolean("puzzle_ask_crop", false)
                        .putBoolean("puzzle_skip_crop", true).apply()
                }
                packDirectly()
            }
            .setCancelable(false)
            .show()
    }

    /** 打开拼图预览（按行列切 / 自由裁剪） */
    private fun openPuzzlePreview(uri: Uri) {
        showPuzzlePreview(
            uri = uri,
            onConfirm = { _, _, padOn, padClr ->
                // 按行列切：沿用现有流程（扫背包 -> 选槽位 -> 生成 N 张）
                puzzleImageUri = uri
                pendingPuzzlePad = if (padOn) padClr else -1
                pendingPuzzleCrop = null
                mapVM.scanInventory(this)
            },
            onCropConfirm = { rect, cRows, cCols ->
                // 自由裁剪：裁出的区域同样切成 rows x cols 张
                // （之前写死 1 张，选 5x5 也只出一张）
                puzzleImageUri = uri
                pendingPuzzleCrop = rect
                puzzleRows = cRows
                puzzleCols = cCols
                mapVM.scanInventory(this)
            },

            onCancel = { puzzleImageUri = null }
        )
    }

    internal val mapImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { mapVM.generateMapFromImage(this, it, currentTargetMapArray) }
    }


    // ============================================
    // 进度对话框
    // ============================================
    private var progressDialog: AlertDialog? = null
    private var tvProgressMessage: TextView? = null

    private var pendingWorldSelector = false

    /**
     * 选完存档后要接着做的事。
     *
     * 侧边栏按钮和地图空态都是「点了我，但还没选档」——
     * 把后续动作暂存在这里，存档选中后立刻执行，
     * 用户就不必先回主页加载再跑回来重按一次。
     */
    private var pendingWorldPick: ((WorldItem) -> Unit)? = null

    /** 当前备份列表所属的存档目录（重命名/删除后据此刷新列表） */
    private var backupListFolder: String? = null

    // ============================================
    // 语言
    // ============================================
    override fun attachBaseContext(newBase: Context) {
        val p = newBase.getSharedPreferences("nbt_config", MODE_PRIVATE)
        val lang = p.getString("app_language",
            if (Locale.getDefault().language.contains("zh")) "zh" else "en")!!
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(if ("en" == lang) Locale.ENGLISH else Locale.CHINESE)

        // 夜间模式：在这里覆盖 uiMode，values-night 才会生效。
        // ⚠️ 这是「不换基类」的做法 —— 直接把 Configuration.uiMode 改成
        //    UI_MODE_NIGHT_YES/NO，系统在解析资源时就会去 values-night 找。
        //    比起把 MainActivity 改成 AppCompatActivity（会连带影响 12 个文件里的
        //    系统 AlertDialog 主题），这个代价几乎为零。
        val night = p.getBoolean("night_mode", false)
        config.uiMode = (config.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES
                 else android.content.res.Configuration.UI_MODE_NIGHT_NO)

        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    /**
     * 安装 native 崩溃捕获（SIGSEGV / SIGABRT / SIGBUS / SIGFPE / SIGILL）。
     *
     * 日志写到 App 私有目录，保证可写（公共目录在 Android 11+ 可能要权限，
     * 而崩溃现场没有机会申请权限）。
     */
    private fun installNativeCrashHandler() {
        if (!yhjmew.nibnya.map.SeedTerrainSource.available) return
        try {
            val dir = File(getExternalFilesDir(null), "CrashLogs")
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "native-crash.log")
            val rc = yhjmew.nibnya.map.SeedTerrainSource.installNativeCrashHandler(f.absolutePath)
            if (rc != 0) {
                AppLogger.warn("NativeCrash", "安装 native 崩溃捕获失败 rc=$rc")
            }
        } catch (t: Throwable) {
            // 绝不能让崩溃捕获本身把 App 搞挂
            AppLogger.warn("NativeCrash", "安装异常: ${t.message}")
        }
    }

    // ============================================
    // onCreate
    // ============================================
    @SuppressLint("UseKtx")
    override fun onCreate(savedInstanceState: Bundle?) {
        CrashHandler.instance!!.init(this)
        super.onCreate(savedInstanceState)
        // 日志头部要带设备信息、且文案跟随应用语言，需要 Context
        AppLogger.init(this)

        /*
         * native 崩溃捕获。
         *
         * Java 的 UncaughtExceptionHandler 只对 Java 异常有效。libnibnya.so /
         * libleveldbjni.so 里一旦 SIGSEGV，内核直接杀掉进程 —— Java 一行都执行不到，
         * crash-*.log 里什么都不会有，用户只看到 App 凭空消失。
         *
         * 这里让 native 装一个信号处理器，把崩溃现场写进独立文件，
         * 下次启动时由 AppLogger 读回来给用户看。
         *
         * 失败不影响启动（老设备可能禁止 sigaltstack），只记一笔。
         */
        installNativeCrashHandler()

        NbtTranslator.init(this)
        createNoMedia()
        val pr = AppDirs.publicRoot()
        // 用 worldVM 的目录定义（它按当前路径选择公共目录或 App 私有目录），
        // 不能另起一套，否则会建到完全不同的位置去（见 Bug 1）
        ensureNoMedia(worldVM.worksDir(this)); ensureNoMedia(worldVM.backupsDir(this))
        ensureNoMedia(File(pr, AppDirs.WORKS)); ensureNoMedia(File(pr, AppDirs.BACKUPS))
        ensureNoMedia(File(pr, AppDirs.BRIDGE))

        prefs = getSharedPreferences("nbt_config", MODE_PRIVATE)
        isNightMode = prefs!!.getBoolean("night_mode", false)
        currentLang = prefs!!.getString("app_language",
            if (Locale.getDefault().language.contains("zh")) "zh" else "en")

        val isChinese = Locale.getDefault().language.contains("zh")
        editorVM.setViewMode(prefs!!.getInt("view_mode", if (isChinese) 2 else 0))
        // ── 运行模式：旧配置迁移 + 启动检测 ──────────────────────────
        // 老的「跳过 Shizuku」复选框已移除，改由 PrivilegedExec 的三种模式统一控制。
        // 迁移规则：
        //   · 用户之前勾了「跳过」  -> 运行模式 = normal
        //   · 否则按「自动」处理（启动时实测 root / Shizuku 再决定）
        if (!prefs!!.contains(PrivilegedExec.PREF_EXEC_MODE)) {
            val legacySkip = prefs!!.contains("skip_shizuku") &&
                prefs!!.getBoolean("skip_shizuku", false)
            prefs!!.edit()?.putString(
                PrivilegedExec.PREF_EXEC_MODE,
                if (legacySkip) "normal" else "auto"
            )?.apply()
        }
        // 清理旧键，避免以后又和新模式互相矛盾
        prefs!!.edit()?.remove("skip_shizuku")?.apply()

        // 启动时实测一次（毫秒级）：root > Shizuku > 正常
        val selectedMode = PrivilegedExec.selectedModePref(this)
        val resolvedMode = PrivilegedExec.resolveMode(this, selectedMode)
        PrivilegedExec.setMode(resolvedMode)
        worldVM.setUseShizuku(resolvedMode != PrivilegedExec.Mode.NORMAL)
        worldVM.appContext = applicationContext
        AppLogger.info("ExecMode", "selected=$selectedMode resolved=$resolvedMode")

        // 多线程设置：启动时从 prefs 恢复（修复「设置不生效、重启失效」）
        worldVM.setUseMultiThread(prefs!!.getBoolean("use_multithread", true))
        // 恢复上次的 NBT 剪贴板内容（进程被杀/重启后仍可用）
        NbtClipboard.init(this)

        // 草稿箱自动保存：恢复设置并初始化
        DraftAutoSaver.init(this)
        DraftAutoSaver.keepOriginal = prefs!!.getBoolean("draft_keep_original", false)
        DraftAutoSaver.maxDrafts = prefs!!.getInt("draft_max", DraftStore.DEFAULT_MAX_DRAFTS)
        run {
            val iv = prefs!!.getInt("draft_interval", 30)
            val unit = prefs!!.getInt("draft_interval_unit", 0)
            val factor = when (unit) { 1 -> 60_000L; 2 -> 3_600_000L; else -> 1_000L }
            DraftAutoSaver.setInterval(if (iv <= 0) 0L else iv.toLong() * factor)
        }
        worldVM.setIoThreadCount(prefs!!.getInt("io_thread_count", 0))
        mapVM.setPuzzleMultiThread(prefs!!.getBoolean("puzzle_multithread", true))
        mapVM.setPuzzleThreadCount(prefs!!.getInt("puzzle_thread_count", 0))

        // 包名选择：让 PATH_STANDARD / PATH_INTERNAL 这两个「静态路径」能读到
        // 当前选的包名。必须在恢复路径之前调用。
        PackagePrefs.attach(this)

        // 路径被自动校正时提示一句（例如上次停在只有 root 能读的内部目录）
        lifecycleScope.launch {
            worldVM.pathCorrected.collect { corrected ->
                if (corrected != null) {
                    toast(getString(R.string.toast_path_auto_corrected, corrected))
                    worldVM.consumePathCorrected()
                }
            }
        }

        // issue #6：恢复上次使用的路径（避免重启后回退到需 Shizuku 的 Android/data）
        prefs!!.getString("last_path", null)?.let { saved ->
            worldVM.restorePath(saved)
            // 校正过就回写，否则下次启动又会从 prefs 里读出那条坏路径，
            // 每次都校正一遍 —— 看起来像"改了又变回去"。
            val now = worldVM.currentPath.value
            if (now != saved && !saved.startsWith("content://")) {
                prefs!!.edit().putString("last_path", now).apply()
            }
            // 若是 SAF 路径，同步恢复 tree uri 状态
            if (saved.startsWith("content://")) {
                try {
                    worldVM.safTreeUri = saved.trimEnd('/').toUri()
                } catch (e: Exception) { AppLogger.warn("Path", "恢复上次路径失败: ${e.message}") }
            }
        }

        // SAF 路径：正式恢复 tree uri（拿回持久权限），否则重启后会静默回退到 File 模式
        prefs!!.getString("saf_tree_uri", null)?.let { uriStr ->
            try {
                val uri = android.net.Uri.parse(uriStr)
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                worldVM.safTreeUri = uri
                worldVM.switchPath("$uri/")
            } catch (_: Exception) {
                // 授权已失效（换机/清理数据/用户撤销）→ 清掉记录，让用户重选
                prefs!!.edit().remove("saf_tree_uri").apply()
                worldVM.safTreeUri = null
            }
        }

        requestWindowFeature(Window.FEATURE_NO_TITLE)

        /*
         * 全局字体（U7，2026-12-06）。
         *
         * ⚠️ 必须在 setContentView **之前**装。
         *    Factory 只在「inflate 的这一刻」起作用，
         *    装晚了这一屏的所有控件都已经用默认字体建好了。
         *
         * 之后再 applyToTree 扫一遍，兜住 Factory 拦不到的那部分
         * （代码里直接 new 的 TextView、以及已经在别处建好的）。
         */
        try {
            layoutInflater.factory2 = FontFactory()
        } catch (e: Throwable) {
            /*
             * 装不上就算了 —— 宁可字体不生效，也不能让首页起不来。
             * 常见原因：某个自定义 View 的构造器签名特殊，反射建不出来。
             * 那种情况 Factory 会返回 null 退回系统默认创建，不影响功能。
             */
            AppLogger.warn("Font", "字体 Factory 安装失败：${e.message}")
        }

        /*
         * 首次启动默认套用「纯青柠」主题（2026-12-21）。
         *
         * ⚠️ 必须在 setContentView **之前**做。
         *    颜色是在 inflate / ColorApplier 那一刻从 prefs 读出来的，
         *    布局建好之后再改 prefs，这一屏已经是旧色了 ——
         *    只能等下次 recreate 才生效，用户会看到「第一次打开是默认绿、
         *    第二次才是青柠」这种怪现象。
         *
         * 只在真·首次启动时写一次，之后完全尊重用户自己的选择
         * （包括他主动切回「默认颜色」）。
         */
        applyFirstLaunchTheme()

        setContentView(R.layout.main)
        initViews()
        AppFont.applyToTree(window?.decorView)
        applyTheme()

        /*
         * 首次启动的说明弹窗（2026-12-21）。
         *
         * 用 post 而不是直接 show：onCreate 里此时还没完成布局测量，
         * 直接弹会在某些设备上出现「窗口泄漏」或弹在错误的位置。
         */
        if (WelcomeDialog.shouldShow(this)) {
            window?.decorView?.post { WelcomeDialog.show(this) }
        }

        /*
         * 启动时检查更新（2026-12-21）。
         *
         * 延后 2 秒：冷启动时主线程还有很多事（字体、配色、列表首帧），
         * 立刻发网络请求会和它们抢 IO。2 秒后界面已经能操作了。
         *
         * 只有在设置里开着才查；没新版时完全静默，不打扰。
         * 欢迎弹窗正在显示时也让一让 —— 两个弹窗叠在一起很乱。
         */
        window?.decorView?.postDelayed({
            if (!isFinishing && !isDestroyed &&
                prefs?.getBoolean(KEY_AUTO_UPDATE, true) == true &&
                !WelcomeDialog.shouldShow(this)
            ) {
                UpdateChecker.cleanup(this)
                UpdateUi.check(this, lifecycleScope, manual = false) { src, ver ->
                    UpdateUi.downloadAndInstall(this, lifecycleScope, src, ver)
                }
            }
        }, 2000L)

        worldVM.editorVM = editorVM
        mapVM.worldVM = worldVM
        setupObservers(); setupButtons()
        // ViewModel 是跨 recreate 存活的：里面以 StateFlow 保存的文本（路径标题等）在重建后
        // **不会重新发射**（值与上次相等），只靠 collect 初始化就会留下**旧语言的残影**。
        // ⚠️ 但只有在真的加载了数据时才能重算：没加载数据时 updatePathTitle() 会算出
        //    「当前：世界数据 (level.dat)」这种假状态（用户还没选存档却显示已选）。
        if (editorVM.nbtData.value != null) editorVM.updatePathTitle()

        try { Class.forName("rikka.shizuku.Shizuku") }
        catch (e: Exception) { toast(getString(R.string.toast_shizuku_init, e.message)) }
        Shizuku.addRequestPermissionResultListener { _, grant ->
            toast(if (grant == PackageManager.PERMISSION_GRANTED)
                getString(R.string.toast_shizuku_granted)
            else getString(R.string.toast_shizuku_denied))
        }

        when {
            Build.VERSION.SDK_INT >= 30 -> {
                // Android 11+ 需要所有文件访问权限
                if (!Environment.isExternalStorageManager()) {
                    FontAlertDialog.DlgBuilder(this)
                        .setTitle(getString(R.string.title_need_all_files))
                        .setMessage(getString(R.string.msg_need_all_files))
                        .setPositiveButton(getString(R.string.btn_go_grant)) { _, _ ->
                            try {
                                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                    data = "package:$packageName".toUri()
                                })
                            } catch (_: Exception) {
                                toast(getString(R.string.toast_open_settings_failed))
                            }
                        }
                        // issue #6：不再阻断，用户可稍后处理（自定义路径可能根本不需要此权限）
                        .setNegativeButton(getString(R.string.btn_later), null)
                        .setCancelable(true)
                        .show()
                }
            }
            Build.VERSION.SDK_INT >= 23 -> {
                // Android 6-10 请求存储权限
                if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(
                        arrayOf(
                            android.Manifest.permission.READ_EXTERNAL_STORAGE,
                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                        ),
                        REQUEST_STORAGE_PERMISSION
                    )
                }
            }
        }

        // 所有文件访问权限：**不再在这里直接跳系统设置**。
        // 旧版本这里调了 worldVM.checkStoragePermission()，它在没有弹窗的情况下直接 startActivity，
        // 结果是「说明弹窗刚出现就被系统设置页顶掉」。现在一律先让用户读完说明并主动确认；
        // 权限申请推迟到真正需要读写的时机（打开存档 / 保存 / 切换路径）。

        Shizuku.addRequestPermissionResultListener { _, grant ->
            toast(if (grant == PackageManager.PERMISSION_GRANTED)
                getString(R.string.toast_shizuku_granted)
            else getString(R.string.toast_shizuku_denied))
        }

        if (savedInstanceState == null) {
            worldVM.cleanUpOldSessions(this)
            // 回收站自动清理（天数可在设置里改；0 = 不自动清理）
            val keepDays = prefs!!.getInt("trash_keep_days", TrashStore.DEFAULT_KEEP_DAYS)
            Thread { runCatching { worldVM.autoCleanTrash(this, keepDays) } }.start()
            // 旧数据目录迁移（NbtEditor_Data → Nibnya）：检测到就提示一次
            maybePromptDataMigration()
        }
        restoreSavedState(savedInstanceState)
    }

    override fun onStop() {
        super.onStop()
        // 进程随时可能被系统回收，离开前台前把未保存的编辑落盘到「草稿箱」
        // （崩溃场景由 CrashHandler 负责，它会在进程终止前再抢救一次）
        worldVM.persistSessionNow(this)
    }

    /**
     * 系统内存紧张（2026-12-13）。
     *
     * ## 为什么必须有
     * 地图的地形推演、瓦片、群系遮罩都能重算，但都要占几十 MB。
     * 不在这个回调里主动放弃缓存，系统就会直接杀掉进程 ——
     * 用户看到的是「用久了闪退」，而日志里什么都没有。
     *
     * 尤其要注意 `TRIM_MEMORY_UI_HIDDEN`：应用退到后台后，
     * 那些缓存已经没有任何用处，但仍在占内存。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        mapPage?.releaseCaches(aggressive)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapPage?.releaseCaches(aggressive = true)
    }

    override fun onDestroy() {
        // 地图页持有 LevelDB 连接和一份 db 副本，必须在这里关掉并删除，
        // 否则 Works 目录会随每次开图累积，且 db 句柄泄漏。
        mapPage?.release()
        mapPage = null
        super.onDestroy()
    }

    private fun initViews() {
        viewSidebar = findViewById(R.id.sidebar_content)
        etWorldName = findViewById<EditText>(R.id.et_world_name)?.also { et ->
            // 这个控件只是「点击打开存档选择器」的触发器，不参与文本编辑。
            // 保持 EditText 类型（代码里大量用 .text 读写），但禁掉一切文本交互：
            // 否则长按会弹出系统的「粘贴 / 全选」菜单，粘贴后内容被当成存档名。
            et.isLongClickable = false
            et.isCursorVisible = false
            et.setTextIsSelectable(false)
            et.setOnLongClickListener { true }   // 消费长按，不弹菜单
        }
        nbtListView = findViewById(R.id.lv_nbt_list)
        tvCurrentPath = findViewById(R.id.tv_current_path)
        layoutNormalUi = findViewById(R.id.layout_normal_ui)
        layoutEditorHeader = findViewById(R.id.layout_editor_header)
        layoutFullscreenBar = findViewById(R.id.layout_fullscreen_bar)
        tvFullscreenPath = findViewById(R.id.tv_fullscreen_path)

        bottomNav = BottomNavController(this)

        // 数据库引擎选择要读 prefs，但 PlayerDbManager 只收一个目录路径，
        // 所以在这里把 application context 登记进去。
        yhjmew.nibnya.db.LevelDbEngine.attach(this)

        // 按用户配色刷一遍主页（默认颜色模式时走 colors.xml 原值，等于没刷）
        prefs?.let { ColorApplier.apply(this, it) }
    }

    // ============================================
    // 观察者
    // ============================================
    private fun setupObservers() {
        lifecycleScope.launch {
            editorVM.nbtData.collect { if (it != null) refreshAdapter(it) }
        }
        lifecycleScope.launch {
            editorVM.pathTitle.collect { tvCurrentPath?.text = it; tvFullscreenPath?.text = it }
        }
        /*
         * 主页工具栏的 [树形][翻译][搜索] 永远保持原样（2026-12-20）。
         *
         * 上一版想按模式把「翻译」换成「保存」，但用户澄清：
         * 编辑实体走的是**地图页自己的全屏层**，根本不跳回主页。
         * 所以主页这边什么都不需要变。
         */
        lifecycleScope.launch {
            combine(worldVM.isLoading, mapVM.isGenerating) { w, m -> w || m }
                .collect {
                    if (it) showProgressDialog(getString(R.string.log_please_wait),
                        worldVM.loadingMessage.value.ifEmpty { mapVM.progressMessage.value }.ifEmpty { "..." })
                    else dismissProgressDialog()
                    // 防狂点：忙碌期间禁用「保存修改」（含保存、导出、加载等所有耗时操作）
                    findViewById<Button?>(R.id.btn_save)?.isEnabled = !it
                }
        }
        /*
         * 没选存档时藏起「撤销 / 重做」（2026-12-21）。
         *
         * 用户原话：「在没选择存档之前，撤销跟回滚，不应该展示出来」。
         *
         * 空状态下它们本来就点不动 —— 摆在那里只会让人以为是坏的。
         * 跟着 currentWorldFolder 走，选了存档就一起出现。
         */
        lifecycleScope.launch {
            worldVM.currentWorldFolder.collect { folder ->
                val show = !folder.isNullOrBlank()
                val vis = if (show) android.view.View.VISIBLE else android.view.View.GONE
                findViewById<Button?>(R.id.btn_edit_undo)?.visibility = vis
                findViewById<Button?>(R.id.btn_edit_redo)?.visibility = vis

                /*
                 * 空状态下「重新解析」不能独占整行（2026-12-21）。
                 *
                 * 三个按钮原本是 weight 1 / 1 / 1.4 平分一行。
                 * 撤销和重做被 GONE 之后，剩下的重新解析会吃掉全部权重，
                 * 变成一条横贯屏幕的灰条 —— 用户截图反馈
                 * 「撤销和重做那两个按钮消失了，只剩重新解析了」。
                 *
                 * 没有撤销/重做时，把重新解析还原成等宽（weight=1），
                 * 它就和上面那些按钮一样宽，不再突兀。
                 */
                findViewById<Button?>(R.id.btn_parse)?.let { b ->
                    val lp = b.layoutParams
                    val want = if (show) 1.4f else 1f
                    if (lp is android.widget.LinearLayout.LayoutParams &&
                        lp.weight != want
                    ) {
                        lp.weight = want
                        b.layoutParams = lp
                    }
                }
            }
        }

        lifecycleScope.launch {
            worldVM.progressMessage.collect { if (it.isNotEmpty()) updateProgress(it) }
        }
        lifecycleScope.launch {
            mapVM.progressMessage.collect { if (it.isNotEmpty()) updateProgress(it) }
        }
        lifecycleScope.launch {
            worldVM.toastMessage.collect { it?.let { toast(it); worldVM.clearToast() } }
        }
        lifecycleScope.launch {
            mapVM.resultMessage.collect { msg -> msg?.let { handleResult(it); mapVM.clearResult() } }
        }
        lifecycleScope.launch {
            worldVM.worldNameForTitle.collect { name ->
                findViewById<TextView?>(R.id.tv_app_title)?.text = name ?: getString(R.string.app_name)
            }
        }
        lifecycleScope.launch {
            worldVM.worldSeedForDisplay.collect { seed ->
                findViewById<TextView?>(R.id.tv_info_seed)?.let { tv ->
                    if (seed != null) {
                        tv.text = getString(R.string.key_seed_display, seed)
                        tv.isVisible = true
                        // 点一下就直接复制纯数字种子。
                        // 不用长按选中再复制：长按会弹系统菜单，还容易把
                        // 前面的 🌱 图标一起选进去。
                        tv.setOnClickListener {
                            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(
                                android.content.ClipData.newPlainText("seed", seed.toString())
                            )
                            toast(getString(R.string.toast_seed_copied))
                        }
                    } else {
                        tv.isVisible = false
                        tv.setOnClickListener(null)
                    }
                }
            }
        }
        lifecycleScope.launch {
            worldVM.scanResultChannel.receiveAsFlow().collect { result ->
                if (pendingWorldSelector) {
                    pendingWorldSelector = false
                    if (result.error != null) {
                        toast(getString(R.string.toast_scanning_failed, result.error))
                    } else {
                        showWorldSelectorDialog(result.worlds)
                    }
                }
            }
        }

        lifecycleScope.launch {
            worldVM.cacheList.drop(1).collect { showCacheDialog(it) }
        }
        // 备份列表：用事件通道而不是 StateFlow.drop(1)
        // （StateFlow 内容相同时不发射 → 扫同一存档两次会「点了没反应」）
        lifecycleScope.launch {
            worldVM.backupScanDone.receiveAsFlow().collect { list ->
                showBackupDialog(list)
            }
        }
        lifecycleScope.launch {
            worldVM.errorMessage.collect { err -> err?.let { showErrorDialog(it); worldVM.clearError() } }
        }
        lifecycleScope.launch {
            worldVM.isLoading.drop(1).collect { loading ->
                if (!loading) {
                    worldVM.pendingSidebarTask?.let { task ->
                        worldVM.pendingSidebarTask = null
                        task.run()
                    }
                }
            }
        }

        lifecycleScope.launch {
            worldVM.offerCreateKey.collect { keyName ->
                keyName?.let {
                    worldVM.clearOfferCreateKey()
                    FontAlertDialog.DlgBuilder(this@MainActivity)
                        .setTitle(getString(R.string.title_data_not_exist))
                        .setMessage(getString(R.string.msg_no_data_create_new, it))
                        .setPositiveButton(getString(R.string.btn_create_and_open)) { _, _ ->
                            worldVM.createNewGlobalData(it)
                        }
                        .setNegativeButton(getString(R.string.btn_cancel), null)
                        .show()
                }
            }
        }

        lifecycleScope.launch {
            mapVM.inventorySlotInfo.collect { info ->
                info?.let { showSlotPickerDialog(it) }
            }
        }
    }

    // ============================================
    // 按钮
    // ============================================
    @SuppressLint("ClickableViewAccessibility")
    private fun setupButtons() {
        val sc = findViewById<View?>(R.id.custom_sidebar_container)

        tvCurrentPath?.setOnClickListener { toast(getString(R.string.hint_long_press_root)) }
        tvCurrentPath?.setOnLongClickListener { showRootMenu(); true }

        findViewById<View?>(R.id.btn_go_fullscreen)?.setOnClickListener { toggleFullScreen(true) }
        findViewById<View?>(R.id.btn_exit_fullscreen)?.setOnClickListener {
            if (editorVM.navigationStack.isNotEmpty()) onBackPressed() else toggleFullScreen(false)
        }
        findViewById<View?>(R.id.btn_fullscreen_menu)?.setOnClickListener { showRootMenu() }

        findViewById<Button?>(R.id.btn_copy)?.setOnClickListener {
            val f = etWorldName!!.text.toString().trim()
            if (f.isEmpty() || f == getString(R.string.hint_select_world)) showWorldSelector()
            else { toast(getString(R.string.toast_loading, f)); worldVM.openLevelDat(this, f) }
        }
        etWorldName?.setOnClickListener { showWorldSelector() }

        findViewById<Button?>(R.id.btn_edit_player)?.setOnClickListener {
            val f = etWorldName!!.text.toString().trim()
            if (!checkFolder(f)) {
                /*
                 * 2026-12-28：没选存档时不再只弹「请先选择存档！」——
                 * 直接弹出存档选择器，选完就继续「编辑玩家」。
                 * 和侧边栏的 pendingWorldPick 机制一样。
                 */
                pendingWorldPick = pick@{ _ ->
                    pendingWorldPick = null
                    val picked = etWorldName?.text?.toString()?.trim().orEmpty()
                    if (picked.isEmpty() || picked == getString(R.string.hint_select_world)) {
                        toast(getString(R.string.toast_select_save_first))
                        return@pick
                    }
                    worldVM.openPlayerData(this, picked)
                }
                showWorldSelector()
            } else {
                worldVM.openPlayerData(this, f)
            }
        }
        findViewById<Button?>(R.id.btn_parse)?.setOnClickListener { reparseLevelDat() }
        /*
         * 编辑撤销 / 重做（2026-12-20）。
         * 用户原话：「就像图片裁切一样，有多二个撤销和重做编辑，
         * 同时也能重新解析。摆放的样子：撤销 重做 重新解析」。
         */
        findViewById<Button?>(R.id.btn_edit_undo)?.setOnClickListener {
            if (editorVM.undo()) {
                refreshAdapter(editorVM.nbtData.value)
                toast(getString(R.string.toast_edit_undone))
            } else {
                toast(getString(R.string.toast_edit_undo_empty))
            }
        }
        findViewById<Button?>(R.id.btn_edit_redo)?.setOnClickListener {
            if (editorVM.redo()) {
                refreshAdapter(editorVM.nbtData.value)
                toast(getString(R.string.toast_edit_redone))
            } else {
                toast(getString(R.string.toast_edit_redo_empty))
            }
        }
        findViewById<Button?>(R.id.btn_switch_path)?.setOnClickListener {
            // 换路径往往就是换到需要权限的位置，先说明再申请
            if (askAllFilesPermission(getString(R.string.msg_perm_needed_for_path))) showPathSelector()
        }
        findViewById<Button?>(R.id.btn_clear_cache)?.setOnClickListener { worldVM.scanCache(this) }

        findViewById<Button?>(R.id.btn_backup_history)?.setOnClickListener {
            // 备份与草稿箱拼一个入口，各自独立菜单
            val opts = arrayOf(
                getString(R.string.btn_restore),
                getString(R.string.btn_draft_box)
            )
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.title_backup_or_draft))
                .setItems(opts) { _, w ->
                    if (w == 0) {
                        // 备份按存档划分，需要先确定是哪个存档。
                        // 已经选了存档就直接列它的备份；没选才弹存档选择器（少一步操作）。
                        val f = etWorldName!!.text.toString()
                        if (f.isEmpty() || f == getString(R.string.hint_select_world)) {
                            toast(getString(R.string.toast_select_world))
                            showWorldSelector()
                        } else {
                            backupListFolder = f
                            worldVM.scanBackups(this, f)
                        }
                    } else {
                        showDraftBoxDialog()
                    }
                }.setNegativeButton(getString(R.string.btn_cancel), null).show()
        }
        findViewById<Button?>(R.id.btn_save)?.setOnClickListener {
            // 防狂点：保存期间按钮置灰，结束（成功或失败）后由 isLoading 观察者恢复
            it.isEnabled = false
            if (!saveAllChanges()) it.isEnabled = true
        }

        val btnTree = findViewById<View?>(R.id.btn_tree_mode)
        btnTree?.setOnClickListener { toggleTreeMode() }
        findViewById<View?>(R.id.btn_fullscreen_tree)?.setOnClickListener { btnTree?.performClick() }

        /*
         * 保存（编辑实体模式专用，2026-12-19）。
         *
         * 用户原话：「可以把那个切换翻译丢掉，然后再切换树前面
         * 增加一个保存」。
         *
         * 原来这里是「视图选项」（翻译模式）。现在换成保存：
         *   · 独立实体模式 → 写回 LevelDB
         *   · 其它模式 → 仍走主页那个大保存按钮，这里给出提示
         * 视图选项挪进溢出菜单，功能没丢。
         */
        findViewById<View?>(R.id.btn_view_options)?.setOnClickListener { showViewOptionsDialog() }
        findViewById<View?>(R.id.btn_fullscreen_view)?.setOnClickListener { showViewOptionsDialog() }

        findViewById<View?>(R.id.btn_open_drawer)?.setOnClickListener {
            openSidebarWithAnimation()
        }

        /*
         * 主页彩色按钮固化（2026-12-01）。
         *
         * 这些按钮在 main.xml 里**没有设 background**，形状来自系统
         * `btn_default` —— 第三方主题把它改成胶囊时它们也会跟着变。
         * 只有显式设一个我们自己画的 background 才能锁住形状。
         *
         * 圆角 2dp 取自 AOSP：
         *   themes_material.xml  → buttonCornerRadius = @dimen/control_corner_material
         *   dimens_material.xml  → control_corner_material = 2dp
         *
         * 只在用户开了「强制简洁样式」时才接管；关闭时完全不动，
         * 保持跟随主题。
         */
        applyPlainButtonStyles()
        findViewById<View?>(R.id.view_mask)?.setOnClickListener {
            closeSidebarWithAnimation()
        }

        // 边缘滑动在 dispatchTouchEvent 里统一处理（见 handleEdgeSwipe）

        // 侧边栏按钮
        /*
         * 这几条都记一笔审计（2026-12-06）。
         *
         * 用户要复现的往往不是「打开了什么」，而是**顺序**：
         * 「先点联机玩家改了玩家名 → 再点村庄改了村庄名 → 保存」。
         * 缺了导航这一步，记录看着就像凭空多出两处修改。
         */
        findViewById<View?>(R.id.btn_online_players)?.setOnClickListener {
            AuditLog.record(this, getString(R.string.audit_open_list), getString(R.string.audit_list_player))
            sc?.isVisible = false; ensureDbLoaded { showMultiPlayerDialog() }
        }
        findViewById<View?>(R.id.btn_map_nbt)?.setOnClickListener {
            AuditLog.record(this, getString(R.string.audit_open_list), getString(R.string.audit_list_map))
            sc?.isVisible = false; ensureDbLoaded { showMapListDialog() }
        }
        findViewById<View?>(R.id.btn_village_nbt)?.setOnClickListener {
            AuditLog.record(this, getString(R.string.audit_open_list), getString(R.string.audit_list_village))
            sc?.isVisible = false; ensureDbLoaded { showVillageListDialog() }
        }
        findViewById<View?>(R.id.btn_global_nbt)?.setOnClickListener {
            AuditLog.record(this, getString(R.string.audit_open_list), getString(R.string.audit_list_global))
            sc?.isVisible = false; ensureDbLoaded { showGlobalDataDialog() }
        }
        findViewById<View?>(R.id.btn_search_nbt)?.setOnClickListener {
            // 树形与列表模式都支持搜索
            showEditorSearchDialog()
        }
        findViewById<View?>(R.id.btn_fullscreen_search)?.setOnClickListener {
            findViewById<View?>(R.id.btn_search_nbt)?.performClick()
        }
        findViewById<View?>(R.id.btn_open_any_key)?.setOnClickListener {
            if (worldVM.currentWorkingDbPath == null) toast(getString(R.string.toast_init_db_first))
            else { sc?.isVisible = false; showOpenByKeyDialog() }
        }

        nbtListView?.onItemClickListener = AdapterView.OnItemClickListener { _, _, p, _ -> onNbtClick(p) }
        nbtListView?.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, p, _ ->
            onNbtLongClick(p); true
        }

        findViewById<View?>(R.id.sidebar_content)?.let {
            it.layoutParams.width = resources.displayMetrics.widthPixels * 2 / 3
            it.layoutParams = it.layoutParams
        }

        findViewById<View?>(R.id.sidebar_header)?.setOnClickListener { showAppInfoDialog() }
        findViewById<View?>(R.id.iv_app_icon)?.setOnClickListener { showAppInfoDialog() }

        /*
         * 地图页放在这里创建，而不是 initViews。
         *
         * MapPageController.init 会给地图空态挂点击监听，调用
         * pickWorldForMap()（定义在本类）。而 initViews 里还没有
         * 任何按钮监听，构造顺序不影响功能 —— 但 keep 住这个顺序
         * 更符合「先建控件、再建控制器」的直觉。
         */
        mapPage = yhjmew.nibnya.map.MapPageController(this, worldVM)
        findViewById<View?>(R.id.layout_map_empty)?.setOnClickListener {
            mapPage?.pickWorld()
        }
    }

    // ============================================
    // NBT 列表交互
    // ============================================
    private fun onNbtClick(pos: Int) {
        if (editorVM.isTreeMode.value) {
            editorVM.lastTreeClickPosition = pos
            if (nbtTreeAdapter!!.isContainer(pos)) nbtTreeAdapter!!.toggleExpand(pos)
            else nbtTreeItemClick(pos)
        } else listItemClick(pos)
    }

    private fun nbtTreeItemClick(pos: Int) {
        val node = nbtTreeAdapter!!.getNode(pos) ?: return
        val valueObj = node.value as? JsonObject ?: return
        val v = valueObj.get("v") ?: return
        val type = node.type
        if ((type == 7 || type == 11 || type == 12) && v.isJsonArray && v.asJsonArray.size() > 500)
            showArrayPaginationDialog(node.key, v.asJsonArray)
        else showEditValueDialog(node.key, valueObj, nbtTreeAdapter!!.getListElementInfo(pos))
    }

    private fun listItemClick(pos: Int) {
        val key = nbtAdapter!!.getKey(pos)
        val raw = nbtAdapter!!.data!!.get(key)
        val item = editorVM.wrapRawItem(raw)
        val type = item.get("t").asInt
        if (type == 10) {
            editorVM.enterFolder(key, item.getAsJsonObject("v"), false, nbtListView!!.firstVisiblePosition)
        } else if (type == 9) {
            editorVM.enterFolder(key, editorVM.convertListToMap(item), true, nbtListView!!.firstVisiblePosition)
        } else {
            val v = item.get("v")
            if ((type == 7 || type == 11 || type == 12) && v.isJsonArray && v.asJsonArray.size() > 500)
                showArrayPaginationDialog(key, v.asJsonArray)
            else showEditValueDialog(key, item)
        }
    }

    private fun onNbtLongClick(pos: Int) {
        editorVM.lastTreeClickPosition = pos
        if (editorVM.isTreeMode.value) {
            val node = nbtTreeAdapter!!.getNode(pos) ?: return
            val value = node.value as? JsonObject ?: return
            showLongPressMenu(node.key, value)
        } else {
            val key = nbtAdapter!!.getKey(pos)
            val raw = nbtAdapter!!.data!!.get(key)
            showLongPressMenu(key, editorVM.wrapRawItem(raw))
        }
    }

    // ============================================
    // 适配器
    // ============================================
    internal fun refreshAdapter(data: JsonObject?) {
        if (editorVM.isTreeMode.value) {
            nbtTreeAdapter = NbtTreeAdapter(this, data).also {
                it.setViewMode(editorVM.viewMode.value)
                editorSearchQuery?.let { q -> it.filter(q) }
            }
            nbtListView?.adapter = nbtTreeAdapter
        } else {
            editorVM.currentListData = data
            nbtAdapter = NbtAdapter(this, data).also {
                it.setViewMode(editorVM.viewMode.value)
                editorSearchQuery?.let { q -> it.filter(q) }
            }
            nbtAdapter!!.setPathContext(
                if (editorVM.pathStack.size >= 2) editorVM.pathStack[editorVM.pathStack.size - 2] else ""
            )
            nbtListView?.adapter = nbtAdapter
        }
    }

    private fun toggleTreeMode() {
        editorVM.toggleTreeMode()
        toast(if (editorVM.isTreeMode.value) getString(R.string.toast_view_tree)
        else getString(R.string.toast_tree_switch_mode_default))

        if (editorVM.isTreeMode.value) {
            // 进入树形：始终以「真正的根数据」为根。
            // 否则从列表模式深层切过来时，树只显示子树，
            // 而保存写的却是整份数据，容易让用户困惑。
            val root = editorVM.getRootData() ?: return
            editorVM.setRawNbtData(root)
            editorVM.navigationStack.clear()
            editorVM.pathStack.clear()
            editorVM.scrollPositionStack.clear()
            editorVM.lastTreeClickPosition = -1
            editorVM.currentListData = root
            nbtTreeAdapter = NbtTreeAdapter(this, root).also {
                it.setViewMode(editorVM.viewMode.value)
                editorSearchQuery?.let { q -> it.filter(q) }
            }
            nbtListView?.adapter = nbtTreeAdapter
        } else {
            val data = editorVM.nbtData.value ?: return
            if (nbtTreeAdapter != null && editorVM.lastTreeClickPosition >= 0)
                editorVM.syncListModeFromPath(nbtTreeAdapter!!.getNodePath(editorVM.lastTreeClickPosition))
            refreshAdapter(editorVM.currentListData ?: data)
        }
        editorVM.updatePathTitle()
    }

    // ============================================
    // 侧边栏：边缘滑出 + 跟手拖动
    // ============================================

    /** 边缘触发区宽度：只认屏幕最左侧这一窄条，避免误触 */
    private val edgeTriggerWidthDp = 18f

    /**
     * 侧边栏宽度 = 屏宽 × 0.78，与「以前」的观感一致（约占 3/4 屏）。
     * 右侧留出的部分放遮罩，点它可关闭。
     */
    private val sidebarWidthPercent = 0.66f

    private var drawerOpen = false

    // 手势状态
    private var edgeTracking = false
    private var edgeDragging = false
    private var edgeDownX = 0f
    private var edgeStartedOpen = false   // 本次手势是从「已打开」状态开始（右→左关闭）

    private fun sidebarView(): View? = findViewById(R.id.sidebar_content)
    private fun sidebarContainer(): View? = findViewById(R.id.custom_sidebar_container)
    private fun maskView(): View? = findViewById(R.id.view_mask)

    /** 侧边栏收起时的位移 = -自身宽度（宽度未知时按屏宽 × 比例估算） */
    private fun sidebarClosedX(): Float {
        val v = sidebarView() ?: return 0f
        val w = if (v.width > 0) v.width
                else (resources.displayMetrics.widthPixels * sidebarWidthPercent).toInt()
        return -w.toFloat().coerceAtLeast(1f)
    }

    /** 侧边栏宽度 = 屏宽 × 比例；遮罩宽度 = 剩余部分 */
    private fun applySidebarSize() {
        val w = resources.displayMetrics.widthPixels
        val sbW = (w * sidebarWidthPercent).toInt()
        sidebarView()?.let { v ->
            val lp = v.layoutParams ?: return@let
            if (lp.width != sbW) { lp.width = sbW; v.layoutParams = lp }
        }
        maskView()?.let { m ->
            val mw = (w - sbW).coerceAtLeast(0)
            val lp = (m.layoutParams as? android.widget.FrameLayout.LayoutParams)
                ?: android.widget.FrameLayout.LayoutParams(mw, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            if (lp.width != mw) {
                lp.width = mw
                lp.gravity = android.view.Gravity.END
                m.layoutParams = lp
            }
        }
    }

    internal fun openSidebarWithAnimation(animate: Boolean = true) {
        val sc = sidebarContainer() ?: return
        val v = sidebarView() ?: return
        sc.visibility = View.VISIBLE
        sc.bringToFront()
        applySidebarSize()
        drawerOpen = true

        if (!animate) {
            v.translationX = 0f
            return
        }
        // 先摆到收起位置，再滑入；必须等一次布局，否则 width 还是 0
        v.post {
            v.translationX = sidebarClosedX()
            v.animate().translationX(0f).setDuration(200L).start()
        }
    }

    internal fun closeSidebarWithAnimation(after: (() -> Unit)? = null) {
        val v = sidebarView() ?: return
        drawerOpen = false
        v.animate().translationX(sidebarClosedX()).setDuration(180L)
            .withEndAction {
                sidebarContainer()?.visibility = View.GONE
                after?.invoke()
            }
            .start()
    }

    /**
     * 边缘手势：左边缘右滑打开；**已打开时右→左滑关闭**。
     *
     * 关键修正：
     *  · 之前只在「未打开」时才记 edgeTracking，打开后完全无法施手势关闭
     *  · 之前松手判定用 v.width/3，全宽状态下要滑 1/3 屏才生效，
     *    所以「一直往右拉、又收回去」——阈值太苛刻
     *  · 现在改用「移动距离 > 屏宽 8%」判定，短滑也能生效
     */
    private fun handleEdgeSwipe(ev: android.view.MotionEvent): Boolean {
        val v = sidebarView() ?: return false
        val sc = sidebarContainer() ?: return false

        // 侧边栏只在「主页」响应边缘手势。
        // 在「地图」「其他」页滑不出来 —— 那两页以后会有自己的交互（例如地图拖动），
        // 从左边缘起手很容易和它们打架。已在打开状态时仍允许关闭，避免卡死。
        val onHome = bottomNav?.current?.let { it == BottomNavController.Page.HOME } ?: true
        val isOpen = drawerOpen && sc.isVisible
        if (!onHome && !isOpen) return false
        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val edgePx = edgeTriggerWidthDp * density
        val threshold = screenW * 0.08f          // 8% 屏宽即生效，比 1/3 宽松得多

        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                val opened = drawerOpen && sc.isVisible
                edgeTracking = if (!opened) {
                    // 未打开：必须从最左侧边缘开始
                    ev.rawX <= edgePx
                } else {
                    // 已打开：整屏任意位置按下都算（用于右→左关闭）
                    true
                }
                edgeStartedOpen = opened
                edgeDownX = ev.rawX
                edgeDragging = false
                return false
            }

            android.view.MotionEvent.ACTION_MOVE -> {
                if (!edgeTracking) return false
                val dx = ev.rawX - edgeDownX
                val moved = kotlin.math.abs(dx)

                if (!edgeDragging && moved > 8f * density) {
                    edgeDragging = true
                }
                if (!edgeDragging) return false

                if (!edgeStartedOpen) {
                    // 打开方向：从左边缘往右拖
                    if (dx <= 0) return true
                    if (sc.visibility != View.VISIBLE) {
                        sc.visibility = View.VISIBLE
                        sc.bringToFront()
                        applySidebarSize()
                    }
                    val closedX = sidebarClosedX()
                    v.translationX = (closedX + dx).coerceIn(closedX, 0f)
                } else {
                    // 关闭方向：往左拖，侧边栏跟着走
                    if (dx >= 0) return true
                    v.translationX = dx.coerceIn(sidebarClosedX(), 0f)
                }
                return true
            }

            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> {
                if (!edgeTracking) return false
                val was = edgeDragging
                edgeTracking = false
                edgeDragging = false
                if (!was) return false

                val dx = ev.rawX - edgeDownX
                if (!edgeStartedOpen) {
                    // 右滑够远 -> 打开；否则收回
                    if (dx > threshold) openSidebarWithAnimation(animate = false)
                    else closeSidebarWithAnimation()
                } else {
                    // 左滑够远 -> 关闭；否则弹回打开
                    if (-dx > threshold) closeSidebarWithAnimation()
                    else openSidebarWithAnimation(animate = false)
                }
                return true
            }
        }
        return false
    }

    /**
     * ⚠️ 必须在这一层拦截：边缘手势要能抢在列表/滚动视图之前拿到 ACTION_DOWN，
     *    挂到任何子 View 上都会被上层内容挡住（这就是之前「滑不动」的原因）。
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (handleEdgeSwipe(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        val sc = findViewById<View?>(R.id.custom_sidebar_container)
        if (sc != null && sc.isVisible) { closeSidebarWithAnimation(); return }
        /*
         * 地图页的实体编辑器优先（2026-12-20）。
         *
         * 它有自己的导航栈，和 editorVM 那份毫无关系 ——
         * 必须排在 editorVM.goBack() 前面，否则会去退主页的栈。
         */
        if (mapPage?.handleEntityEditorBack() == true) return
        if (editorVM.goBack()) {
            refreshAdapter(editorVM.nbtData.value)
            editorVM.goBackScrollPosition()?.let { nbtListView?.post { nbtListView?.setSelection(it) } }
            return
        }
        if (isFullScreen) { toggleFullScreen(false); return }
        // 不在「主页」时，返回键先退回主页（符合三键导航的直觉）
        if (bottomNav?.handleBack() == true) return
        super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("isEditingPlayer", editorVM.isEditingPlayer.value)
        outState.putString("currentTargetKey", editorVM.currentTargetKey.value)
        outState.putString("currentWorkingDbPath", worldVM.currentWorkingDbPath)
        outState.putString("currentWorkingFileOrDir", worldVM.currentWorkingFileOrDir)
        outState.putBoolean("isTreeMode", editorVM.isTreeMode.value)
        etWorldName?.text?.toString()?.let { outState.putString("worldName", it) }
        bottomNav?.saveState(outState)
    }

    private fun restoreSavedState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        editorVM.setEditingPlayer(savedInstanceState.getBoolean("isEditingPlayer"))
        editorVM.setTargetKey(savedInstanceState.getString("currentTargetKey"))
        worldVM.currentWorkingDbPath = savedInstanceState.getString("currentWorkingDbPath")
        worldVM.currentWorkingFileOrDir = savedInstanceState.getString("currentWorkingFileOrDir")
        val tm = savedInstanceState.getBoolean("isTreeMode")
        if (tm != editorVM.isTreeMode.value) toggleTreeMode()
        savedInstanceState.getString("worldName")?.let {
            etWorldName?.setText(it); worldVM.lastLoadedWorldFolder = it
        }
        bottomNav?.restoreState(savedInstanceState)
    }

    // ============================================
    // 世界选择 / 路径（轻量包装）
    // ============================================
    private fun showWorldSelector() {
        // issue #6：只有受限路径（Android/data 等）才需要 Shizuku；
        // 「显示所有」模式：扫三条路径，其中标准路径受限时用提权读取，
        // 能拿到多少算多少，不应该因此拦下整个列表。
        val allMode = prefs?.getBoolean("path_all_mode", false) == true
        val path = worldVM.currentPath.value
        val needsShizuku = !allMode && worldVM.isRestrictedPath(path)
        // 只有「确实需要提权」且「当前不是正常模式」时才提示
        if (needsShizuku && PrivilegedExec.canAttemptPrivileged()) {
            // 提示文案要跟着当前模式走：ROOT 模式下不该再提 Shizuku，
            // 否则用户明明有 root 却被告知「Shizuku 未运行」，非常困惑。
            when (val status = worldVM.checkShizukuStatus(applicationContext)) {
                is WorldViewModel.ShizukuStatus.Available -> {
                    // 继续
                }
                is WorldViewModel.ShizukuStatus.NotInstalled -> {
                    if (PrivilegedExec.mode() == PrivilegedExec.Mode.ROOT) {
                        toast(getString(R.string.toast_root_unavailable))
                    } else {
                        showShizukuNotInstalledDialog()
                        return
                    }
                }
                is WorldViewModel.ShizukuStatus.NotRunning -> {
                    // 非阻断：提示后可继续（可能靠 MANAGE_EXTERNAL_STORAGE 直接访问）
                    if (PrivilegedExec.mode() == PrivilegedExec.Mode.ROOT) {
                        toast(getString(R.string.toast_root_unavailable))
                    } else {
                        toast(getString(R.string.toast_shizuku_not_running))
                    }
                }
                is WorldViewModel.ShizukuStatus.PermissionDenied -> {
                    worldVM.requestShizukuPermission()
                    toast(getString(R.string.toast_shizuku_perm_failed))
                }
                else -> {
                    // 继续
                }
            }
        }


        pendingWorldSelector = true
        if (worldVM.safTreeUri != null) {
            worldVM.scanWorldsViaSaf(this, worldVM.safTreeUri!!)
        } else if (prefs?.getBoolean("path_all_mode", false) == true) {
            // 「显示所有」模式：三条固定路径一起扫，结果合并成一个列表
            worldVM.scanAllWorlds(this, PrivilegedExec.detectRoot(this))
        } else {
            worldVM.scanWorlds(this)
        }
    }

    private fun showShizukuNotInstalledDialog() {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_shizuku_not_found))
            .setMessage(getString(R.string.msg_shizuku_recommend_install))
            .setPositiveButton(getString(R.string.btn_download)) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        data = Uri.parse("https://github.com/RikkaApps/Shizuku/releases")
                    })
                } catch (_: Exception) {
                    toast(getString(R.string.toast_open_browser_failed))
                }
            }
            .setNegativeButton(getString(R.string.btn_continue_without)) { _, _ ->
                worldVM.setUseShizuku(false)
                prefs?.edit()?.putBoolean("use_shizuku", false)?.apply()
                // 允许继续扫描（走 File API）
                pendingWorldSelector = true
                worldVM.scanWorlds(this)
            }
            // issue #6：非阻断，用户可稍后再处理
            .setCancelable(true)
            .show()
    }

    private fun showPathSelector() {
        // 「软件内部」是 Minecraft 自己的 /data/user/0/... 私有目录，
        // 只有真实 root 才进得去 —— Shizuku 的 shell 用户没有 /data 权限。
        // 所以按实测结果决定是否展示这一项，而不是按用户选的模式。
        val rootAvailable = PrivilegedExec.detectRoot(this)

        /*
         * 索引必须跟着 labels 实际内容算，不能写死。
         *
         * 踩过的坑：「软件内部」只在有 root 时才 add，但 iInternal 被写成常量 5。
         * 无 root 时 labels.size == 6（显示所有/标准/旧版/自定义/SAF/按应用），
         * 于是 iInternal == iByApp == 5 —— 点「按应用选择」命中 iInternal 分支，
         * 只弹一个「这个目录需要真正的 root」，看起来像功能没了。
         *
         * 现在改成在构建 labels 的同时记录每个动作的下标。
         */
        val labels = mutableListOf<String>()
        val idxAll = labels.size.also { labels.add(getString(R.string.path_all)) }
        val idxStandard = labels.size.also { labels.add(getString(R.string.path_standard)) }
        val idxLegacy = labels.size.also { labels.add(getString(R.string.path_legacy)) }
        val idxCustom = labels.size.also { labels.add(getString(R.string.path_custom)) }
        val idxSaf = labels.size.also { labels.add(getString(R.string.path_saf)) }
        val idxInternal = if (rootAvailable) {
            labels.size.also { labels.add(getString(R.string.path_internal)) }
        } else {
            -1                      // 不会命中任何 w
        }
        val idxByApp = labels.size.also { labels.add(getString(R.string.path_by_app)) }

        FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.dialog_path_title))
            .setItems(labels.toTypedArray()) { _, w ->
                when (w) {
                    idxAll -> {
                        // 三条固定路径合并。内部存储只有 root 进得去，
                        // 所以按实测结果决定要不要一并扫。
                        worldVM.safTreeUri = null
                        prefs?.edit()?.remove("saf_tree_uri")?.apply()
                        prefs?.edit()?.putBoolean("path_all_mode", true)?.apply()
                        // 复用现有机制：扫描结果经 scanResultChannel 回到
                        // 「显示存档列表」那条路径，不用另写一套导航。
                        pendingWorldSelector = true
                        worldVM.scanAllWorlds(this, rootAvailable)
                    }
                    idxStandard -> {
                        prefs?.edit()?.putBoolean("path_all_mode", false)?.apply()
                        worldVM.safTreeUri = null
                        prefs?.edit()?.remove("saf_tree_uri")?.apply()
                        applyPath(PATH_STANDARD)
                        showWorldSelector()
                    }
                    idxLegacy -> {
                        prefs?.edit()?.putBoolean("path_all_mode", false)?.apply()
                        worldVM.safTreeUri = null
                        prefs?.edit()?.remove("saf_tree_uri")?.apply()
                        applyPath(PATH_LEGACY)
                        showWorldSelector()
                    }
                    idxCustom -> showCustomPathDialog()
                    idxSaf -> safPathLauncher.launch(null)
                    idxInternal -> {
                        // ⚠️ 必须实测 su 能否真的以 uid=0 执行。
                        // 「模式标成 ROOT」不等于「有 root」：日志里出现过
                        // resolved=ROOT 但 `su: No such file or directory` 的情况，
                        // 一旦在这种状态下切到内部路径，扫描必然 Permission denied，
                        // 而且会把全局模式污染成 ROOT，连 Shizuku 也一起避开。
                        if (!PrivilegedExec.detectRoot(this)) {
                            toast(getString(R.string.toast_no_root_for_internal))
                        } else {
                            prefs?.edit()?.putBoolean("path_all_mode", false)?.apply()
                            worldVM.safTreeUri = null
                            prefs?.edit()?.remove("saf_tree_uri")?.apply()
                            // 软件内部只能用 root 读写；顺手把运行模式切到 ROOT，
                            // 否则保存时又会去找 Shizuku，白白失败一次。
                            PrivilegedExec.setMode(PrivilegedExec.Mode.ROOT)
                            worldVM.setUseShizuku(true)
                            applyPath(PATH_INTERNAL)
                            showWorldSelector()
                        }
                    }
                    idxByApp -> showAppPicker(rootAvailable)
                }
            }.setNegativeButton(getString(R.string.btn_cancel), null).show()
    }


    /**
     * 「按应用选择」：列出本机上确实带存档目录的应用，让用户点选。
     *
     * ## 2026-12-03 修：**永远弹列表**
     *
     * 以前这里有两条「聪明」的捷径：
     *   · 有默认包名 → 直接应用，不弹列表
     *   · 只有一个候选 → 直接应用，不弹列表
     *
     * 两条都是错的。用户点了「按应用选择」，期望的是**看到选择**；
     * 结果直接被切到某个安装，看起来就像「按钮点了没反应」——
     * 而且因为已经设过默认，他再也没有机会改。
     * 实际反馈：「点击按应用选择，没有办法再去调整了，而不是展示应用列表」。
     *
     * 现在一律扫描并弹列表，当前默认在列表里打「默认」标签，
     * 用户随时可以改。少一次自动跳转，换掉「永远改不回来」这个死结。
     */
    private fun showAppPicker(rootAvailable: Boolean) {
        toast(getString(R.string.pkg_scanning))
        Thread {
            // 有提权就精确验证；没有就退回「疑似游戏应用」列表。
            // 两者都返回东西 —— 无 root 时列表为空是上一版的 bug。
            val privileged = worldVM.canProbeWithPrivilege()
            val list = PackageResolver.scan(
                context = this,
                includeInternal = rootAvailable,
                prober = if (privileged) ({ path -> worldVM.hasWorldsUnder(path) }) else null,
                bulkProber = if (privileged) ({ worldVM.listPackagesWithWorlds(rootAvailable) }) else null
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                /*
                 * 一律弹列表（2026-12-03）。
                 *
                 * 原来的「只有一个候选就直接进」看着贴心，实际和
                 * 「有默认就直接进」是同一个毛病：用户点了「按应用选择」，
                 * 结果什么都没看到就被切走了，还以为按钮坏了。
                 *
                 * 扫描本身已经弹过 toast，用户知道在等什么；
                 * 多一步点选换来「看得见、改得动」，值得。
                 */
                if (list.isEmpty()) showAppPickerEmpty()
                else showAppListDialog(list, rootAvailable)
            }
        }.start()
    }

    private fun showAppPickerEmpty() {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.path_by_app))
            .setMessage(getString(R.string.pkg_none_found))
            // 「一个都没找到」是最需要诊断的情况：可能是没权限，也可能是命令没跑通。
            // 留一个入口让用户直接把原因发给我，比来回猜快得多。
            .setNeutralButton(getString(R.string.pkg_diag)) { _, _ -> showPackageDiag() }
            .setPositiveButton(getString(R.string.path_custom)) { _, _ -> showCustomPathDialog() }
            .setNegativeButton(getString(R.string.btn_cancel)) { _, _ -> showPathSelector() }
            .show()
    }

    /** 展示「按应用选择」的诊断信息，用户可长按复制 */
    private fun showPackageDiag() {
        toast(getString(R.string.pkg_diag_running))
        Thread {
            val text = try {
                worldVM.diagnosePackageScan()
            } catch (e: Exception) {
                "诊断失败: ${e.message}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val tv = TextView(this).apply {
                    this.text = text
                    textSize = 12f
                    setPadding(32, 24, 32, 24)
                    setTextIsSelectable(true)   // 允许长按复制
                }
                val sv = ScrollView(this).apply { addView(tv) }
                FontAlertDialog.DlgBuilder(this)
                    .setTitle(getString(R.string.pkg_diag))
                    .setView(sv)
                    .setPositiveButton(getString(R.string.btn_ok), null)
                    .show()
            }
        }.start()
    }

    /**
     * 应用列表。
     *
     * 支持：搜索（名称 / 包名）、排序（A-Z / 安装时间升 / 降）、
     * 长按设为默认或清除默认。
     */
    private fun showAppListDialog(all: List<PackageResolver.Candidate>, rootAvailable: Boolean) {
        val savedDefault = PackagePrefs.defaultPackage(this)

        // A-Z 默认；点顶部排序行在本机切换，不持久化（一次性视图）
        var sortMode = SORT_NAME
        var keyword = ""

        /*
         * 多选（2026-12-02）。
         *
         * 交互照「地图数据」那套批量管理：
         *   第一次点「多选」→ 进入勾选模式，复选框出现在每行**前面**
         *   再点一次 → 把勾中的那些应用下来（成为「已选安装」）
         *
         * 和批量删除的差别：那里的第二个动作是删除，这里是「确定」。
         * 所以按钮文案要跟着模式变，不能让用户点一个叫「多选」的按钮
         * 却触发保存。
         */
        var multiMode = false
        val picked = LinkedHashSet<String>()

        // 容器：搜索框 + 排序行 + 列表
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 有「未验证」项时，必须在最上面说清楚为什么 ——
        // 否则用户会以为这些应用确实有存档，点进去发现是空的。
        if (all.any { it.worldState == PackageResolver.WorldState.UNKNOWN }) {
            val hint = TextView(this).apply {
                text = getString(R.string.pkg_unverified_hint)
                textSize = 12f
                setPadding(28, 20, 28, 12)
                setLineSpacing(0f, 1.25f)
                tf()
            }
            root.addView(hint)
        }

        val search = EditText(this).apply {
            hint = getString(R.string.pkg_search_hint)
            setSingleLine()
            setPadding(28, 20, 28, 20)
            /*
             * hint 与正文都用同一个 Typeface，所以这一行两者都覆盖到了。
             * 之前漏掉这里，表现就是「搜索名称 / 包名」是系统字体。
             */
            tf()
        }
        root.addView(search)

        val sortBar = TextView(this).apply {
            setPadding(28, 14, 28, 14)
            textSize = 13f
            tf()
        }
        root.addView(sortBar)

        // 内部存储开关：只有 root 可用时才显示（/data/user/0 只有 root 进得去）
        if (rootAvailable) {
            val cbInternal = android.widget.CheckBox(this).apply {
                text = getString(R.string.path_internal_short)
                isChecked = PackagePrefs.useInternal(this@MainActivity)
                setPadding(28, 10, 28, 10)
                textSize = 13f
                tf()
                setOnCheckedChangeListener { _, checked ->
                    PackagePrefs.setUseInternal(this@MainActivity, checked)
                }
            }
            root.addView(cbInternal)
        }

        val lv = ListView(this)
        root.addView(lv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        fun sortLabel(): String = getString(
            when (sortMode) {
                SORT_INSTALLED_ASC -> R.string.pkg_sort_installed_asc
                SORT_INSTALLED_DESC -> R.string.pkg_sort_installed_desc
                else -> R.string.pkg_sort_name
            }
        )

        fun currentShown(): List<PackageResolver.Candidate> {
            val kw = keyword.trim().lowercase()
            val filtered = if (kw.isEmpty()) all else all.filter {
                it.label.lowercase().contains(kw) ||
                    it.packageName.lowercase().contains(kw)
            }
            return when (sortMode) {
                SORT_INSTALLED_ASC -> filtered.sortedBy { it.installedAt }
                SORT_INSTALLED_DESC -> filtered.sortedByDescending { it.installedAt }
                else -> filtered.sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
            }
        }

        val dlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.pkg_dialog_title, all.size))
            .setView(root)
            .setNeutralButton(getString(R.string.pkg_multi_select)) { _, _ -> }
            .setNegativeButton(getString(R.string.btn_cancel)) { _, _ -> showPathSelector() }
            .create()

        /*
         * 多选按钮放在「取消」左边（用户指定）。
         *
         * setNeutralButton 的默认行为是点完就关窗，这里必须接管 ——
         * 第一次点只是进入勾选模式，第二次才真正提交。
         */
        fun updateConfirmLabel() {
            val btn = (dlg as? AlertDialog)?.getButton(AlertDialog.BUTTON_NEUTRAL) ?: return
            btn.text = if (!multiMode) {
                getString(R.string.pkg_multi_select)
            } else if (picked.isEmpty()) {
                getString(R.string.pkg_multi_done)
            } else {
                getString(R.string.pkg_multi_done_n, picked.size)
            }
        }

        fun render() {
            sortBar.text = getString(R.string.pkg_sort_label, sortLabel())
            val shown = currentShown()
            lv.adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = shown.size
                override fun getItem(position: Int) = shown[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(
                    pos: Int, convertView: android.view.View?, parent: android.view.ViewGroup?
                ): android.view.View {
                    val c = shown[pos]
                    val view = convertView ?: layoutInflater.inflate(
                        R.layout.item_app_select, parent, false
                    )

                    // 第一行：名称 + 标签；第二行：包名；第三行：时间 / 验证状态
                    val tags = mutableListOf<String>()
                    if (c.isCurrent) tags.add(getString(R.string.pkg_tag_current))
                    if (c.packageName == savedDefault) tags.add(getString(R.string.pkg_tag_default))
                    val tagStr = if (tags.isEmpty()) "" else "  ·  " + tags.joinToString(" / ")

                    val timeBits = mutableListOf<String>()
                    if (c.installedAt > 0) {
                        timeBits.add(getString(R.string.pkg_installed_at, shortDate(c.installedAt)))
                    }
                    if (c.lastModified > 0) {
                        timeBits.add(getString(R.string.pkg_last_played, shortDate(c.lastModified)))
                    }

                    // 「未验证」必须如实说出来。
                    // 无 root/Shizuku 时 Android 11+ 根本读不到 Android/data 的内容，
                    // 我们只是按「疑似游戏」把它列出来，并不确定里面有没有存档。
                    // 若把这种不确定性藏起来，用户点进去发现是空的会一头雾水。
                    if (c.worldState == PackageResolver.WorldState.UNKNOWN) {
                        timeBits.add(getString(R.string.pkg_state_unverified))
                    } else if (c.worldState == PackageResolver.WorldState.VERIFIED) {
                        timeBits.add(getString(R.string.pkg_state_verified))
                    }

                    view.findViewById<TextView>(R.id.tv_app_label).text =
                        c.label + tagStr
                    view.findViewById<TextView>(R.id.tv_app_pkg).text = c.packageName
                    view.findViewById<TextView>(R.id.tv_app_meta).apply {
                        text = timeBits.joinToString(" · ")
                        visibility = if (timeBits.isEmpty()) View.GONE else View.VISIBLE
                    }

                    /*
                     * 多选（2026-12-02）。
                     *
                     * 复选框在**前面**，和批量管理一致。
                     * 显隐控的是外层槽位（宽 40dp），不是 CheckBox 本身 ——
                     * 这样隐藏时文字贴左，出现时整体右移，不会忽左忽右。
                     */
                    val slot = view.findViewById<View>(R.id.fl_app_check_slot)
                    val cb = view.findViewById<CheckBox>(R.id.cb_app_select)
                    slot.isVisible = multiMode

                    if (multiMode) {
                        /*
                         * ⚠️ 必须用 OnCheckedChangeListener，不能用 OnClickListener
                         * （2026-12-03 修）。
                         *
                         * 原来的写法是两条独立的路：
                         *   · 点 CheckBox 本身 → OnClickListener → 改 picked
                         *   · 点整行         → 只改 cb.isChecked，**picked 不变**
                         *
                         * 于是点整行时框被勾上了，但 picked 里没有它 ——
                         * 「完成 (1)」永远不变，提交时也只保存了那一个。
                         * 提交后 activePackages 只剩一个，多开标签就退回
                         * 「标准 / 旧版」，看起来像多开没生效。
                         *
                         * 现在统一成一条：谁改 isChecked，谁就触发同一个回调。
                         */
                        cb.setOnCheckedChangeListener(null)
                        cb.isChecked = picked.contains(c.packageName)
                        cb.setOnCheckedChangeListener { _, checked ->
                            if (checked) picked.add(c.packageName)
                            else picked.remove(c.packageName)
                            updateConfirmLabel()
                        }
                        /*
                         * 点整行 = 切换勾选。40dp 的框在手机上手感一般，
                         * 整行可点更省事。单选模式下这一行仍是「进入」。
                         */
                        view.setOnClickListener {
                            cb.isChecked = !cb.isChecked
                        }
                    } else {
                        cb.setOnCheckedChangeListener(null)
                        view.setOnClickListener(null)
                    }

                    // 块体函数必须显式 return —— 只有 lambda 才有「最后一行即返回值」
                    return view
                }
            }
        }

        // 排序：点一次换一种
        sortBar.setOnClickListener {
            sortMode = when (sortMode) {
                SORT_NAME -> SORT_INSTALLED_DESC
                SORT_INSTALLED_DESC -> SORT_INSTALLED_ASC
                else -> SORT_NAME
            }
            render()
        }

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                keyword = s?.toString() ?: ""
                render()
            }
        })

        lv.setOnItemClickListener { _, _, p, _ ->
            val c = currentShown().getOrNull(p) ?: return@setOnItemClickListener
            /*
             * 多选模式下点整行 = 切换勾选，**不能**进入该安装 ——
             * 用户此时在挑「哪些要列出来」，不是在挑「现在用哪个」。
             * 行内的点击已由 getView 接管，这里直接忽略。
             */
            if (multiMode) return@setOnItemClickListener
            applyPackage(c.packageName, rootAvailable, announce = true)
            dlg.dismiss()
        }

        // 长按：设默认 / 清除默认（只清默认，历史保留）
        lv.setOnItemLongClickListener { _, _, p, _ ->
            val c = currentShown().getOrNull(p) ?: return@setOnItemLongClickListener false
            val items = mutableListOf<String>()
            items.add(getString(R.string.pkg_set_default) + "  (" + c.label + ")")
            if (savedDefault != null) items.add(getString(R.string.pkg_clear_default))

            FontAlertDialog.DlgBuilder(this)
                .setTitle(c.label)
                .setItems(items.toTypedArray()) { _, w ->
                    when (w) {
                        0 -> {
                            PackagePrefs.setDefaultPackage(this, c.packageName)
                            toast(getString(R.string.pkg_default_set, c.label))
                            dlg.dismiss()
                            applyPackage(c.packageName, rootAvailable, announce = false)
                        }
                        1 -> {
                            PackagePrefs.clearDefaultPackage(this)
                            toast(getString(R.string.pkg_default_cleared))
                            dlg.dismiss()
                            // 回到原版路径，避免停留在一个「刚被取消默认」的位置
                            applyPackage(DEFAULT_PACKAGE, rootAvailable, announce = false)
                        }
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
            true
        }

        dlg.setOnShowListener {
            (dlg as? AlertDialog)?.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                if (!multiMode) {
                    // 进入多选：把当前默认勾上，省得用户再点一次
                    multiMode = true
                    picked.clear()
                    savedDefault?.let { picked.add(it) }
                    render()
                    updateConfirmLabel()
                    toast(getString(R.string.pkg_multi_on))
                    return@setOnClickListener
                }

                // 提交
                val chosen = picked.toList()
                if (chosen.isEmpty()) {
                    // 一个都没选 = 退出多选，不改任何设置
                    multiMode = false
                    render()
                    updateConfirmLabel()
                    toast(getString(R.string.pkg_multi_off))
                    return@setOnClickListener
                }

                PackagePrefs.setSelectedPackages(this, chosen)

                /*
                 * 默认包名若不在勾选里，换成第一个 ——
                 * 否则会出现「列了三个安装，但默认指向第四个」的诡异状态，
                 * 打开存档时的路径和列表对不上。
                 */
                val curDefault = PackagePrefs.defaultPackage(this)
                if (curDefault == null || curDefault !in chosen) {
                    PackagePrefs.setDefaultPackage(this, chosen.first())
                }

                multiMode = false
                dlg.dismiss()
                toast(getString(R.string.pkg_multi_saved, chosen.size))
                // 立刻按新的多安装列表重扫
                applyMultiPackages(rootAvailable)
            }
        }

        dlg.setOnDismissListener { currentDialog = null }
        currentDialog = dlg
        dlg.show()
        // 与其他列表弹窗保持一致的尺寸
        val winW = (resources.displayMetrics.widthPixels * 0.9).toInt()
        val winH = (resources.displayMetrics.heightPixels * 0.65).toInt()
        root.minimumHeight = winH
        dlg.window?.setLayout(winW, winH)
        render()
    }

    /** 应用某个包名：切路径 + 记历史 + 扫存档 */
    private fun applyPackage(pkg: String, rootAvailable: Boolean, announce: Boolean) {
        prefs?.edit()?.putBoolean("path_all_mode", false)?.apply()
        worldVM.safTreeUri = null
        prefs?.edit()?.remove("saf_tree_uri")?.apply()
        PackagePrefs.attach(this)
        PackagePrefs.rememberHistory(this, pkg)

        // 默认走外部路径（不需要 root，能直接读写）。
        // 只有用户明确勾了「用内部存储」且 root 可用时才走 /data/user/0。
        val internal = PackagePrefs.useInternal(this) && rootAvailable
        val base = if (internal) {
            PackageResolver.internalBase(pkg)
        } else {
            PackageResolver.externalBase(pkg)
        }

        applyPath(base)
        if (internal) {
            // 内部存储只有 root 进得去，顺手切模式，免得保存时白失败一次
            PrivilegedExec.setMode(PrivilegedExec.Mode.ROOT)
            worldVM.setUseShizuku(true)
        }
        if (announce) toast(getString(R.string.toast_path_switched, base))
        showWorldSelector()
    }

    /**
     * 按「已选安装」重扫存档（多开，2026-12-02）。
     *
     * 走 scanAllWorlds 而不是 scanWorlds：
     * 后者只扫当前路径，多安装必须一次扫多根。
     * 打开「显示所有」也是同一条路径 —— 它本来就支持多根合并，
     * 这次只是把「根」的来源从「固定三条」扩成「用户勾选的安装」。
     */
    private fun applyMultiPackages(rootAvailable: Boolean) {
        worldVM.safTreeUri = null
        prefs?.edit()?.remove("saf_tree_uri")?.apply()
        prefs?.edit()?.putBoolean("path_all_mode", true)?.apply()
        PackagePrefs.attach(this)

        /*
         * 当前路径也要跟着默认安装走 ——
         * 否则用户在多开里点「保存」时，目标可能是上一个安装的路径。
         */
        PackagePrefs.defaultPackage(this)?.let { pkg ->
            val internal = PackagePrefs.useInternal(this) && rootAvailable
            val base = if (internal) PackageResolver.internalBase(pkg)
            else PackageResolver.externalBase(pkg)
            // applyPath 内部只切路径、不重扫，随后的 scanAllWorlds 会覆盖列表
            applyPath(base)
        }

        pendingWorldSelector = true
        worldVM.scanAllWorlds(this, rootAvailable)
    }

    /** 只取到「日」的简短时间，用于列表副行 */
    private fun shortDate(ms: Long): String {
        return try {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                .format(java.util.Date(ms))
        } catch (_: Exception) {
            getString(R.string.time_unknown)
        }
    }

    /**
     * 「世界扫描目录」管理（2026-12-17 重做）。
     *
     * ## 为什么不是「填一个路径」
     * 用户原话：「自定义路径实际上可以像 BedrockMap，相当于就是像选择应用
     * 那样是多个的，也可以单个，也能被全部进行扫描」+「路径填重复可以
     * 告诉用户」。
     *
     * 以前只有一个输入框，覆盖就是丢。现在是一个列表：
     *
     * ```
     * 自定义
     *              [添加文件夹]
     * ── 自定义列表 ──
     * /storage/emulated/0/myworlds/          [移除]
     * ...
     * ```
     *
     * 添加时检查重复（[CustomPaths.add] 返回 false）；重复给了明确提示，
     * 而不是静默忽略。
     *
     * ## 添加的方式
     * 两种都支持：
     *   · 输入框手填路径（桌面/知道路径的老手）
     *   · SAF 选目录（不用记路径，普通用户）
     */
    private fun showCustomPathDialog() {
        val list = yhjmew.nibnya.world.CustomPaths.list(this)

        val shell = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (14 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        // 标题行：说明 + 「添加文件夹」
        val head = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val addBtn = android.widget.TextView(this).apply {
            text = getString(R.string.path_custom_add)
            textSize = 13f
            setTextColor(getColor(R.color.c_link_lang))
            setPadding(0, 0, 0, 0)
            isClickable = true
            isFocusable = true
        }
        head.addView(addBtn)
        shell.addView(head)

        // 列表
        val scroll = android.widget.ScrollView(this)
        val listView = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        scroll.addView(listView)
        shell.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = (10 * resources.displayMetrics.density).toInt() })

        lateinit var dlg: android.app.AlertDialog

        fun rebuild() {
            listView.removeAllViews()
            val items = yhjmew.nibnya.world.CustomPaths.list(this)
            if (items.isEmpty()) {
                val tv = android.widget.TextView(this).apply {
                    text = getString(R.string.path_custom_empty)
                    textSize = 13f
                    setTextColor(getColor(R.color.app_text_secondary))
                }
                listView.addView(tv)
                return
            }
            items.forEach { path ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    val dp = (8 * resources.displayMetrics.density).toInt()
                    setPadding(0, dp, 0, dp)
                }
                val tv = android.widget.TextView(this).apply {
                    text = path
                    textSize = 12.5f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                row.addView(tv, android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ))
                val rm = android.widget.TextView(this).apply {
                    text = getString(R.string.path_custom_remove)
                    textSize = 12f
                    setTextColor(getColor(R.color.c_link_lang))
                    isClickable = true
                    isFocusable = true
                }
                rm.setOnClickListener {
                    yhjmew.nibnya.world.CustomPaths.remove(this@MainActivity, path)
                    rebuild()
                }
                row.addView(rm)
                listView.addView(row)
            }
        }

        addBtn.setOnClickListener {
            showCustomPathInput { path ->
                /*
                 * 返回 false = 已存在。这里明确告诉用户，而不是静默忽略 ——
                 * 用户原话：「路径填重复可以告诉用户」。
                 */
                val added = yhjmew.nibnya.world.CustomPaths.add(this, path)
                if (!added) {
                    toast(getString(R.string.path_custom_dup))
                } else {
                    toast(getString(R.string.path_custom_added, path))
                }
                rebuild()
            }
        }

        rebuild()

        dlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.path_custom_title))
            .setView(shell)
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                /*
                 * 确定 = 扫描这些自定义目录。
                 *
                 * 一条都没有时退回路径选择器 —— 没有目录可扫时
                 * 留在这个空面板里什么都不发生，不如让用户回去选别的。
                 */
                if (yhjmew.nibnya.world.CustomPaths.list(this).isEmpty()) {
                    showPathSelector()
                } else {
                    prefs?.edit()?.putBoolean("path_all_mode", true)?.apply()
                    worldVM.safTreeUri = null
                    prefs?.edit()?.remove("saf_tree_uri")?.apply()
                    pendingWorldSelector = true
                    worldVM.scanAllWorlds(this, PrivilegedExec.detectRoot(this))
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel)) { _, _ -> showPathSelector() }
            .show()
    }

    /**
     * 输入一条自定义路径（手填或 SAF 选）。
     *
     * @param onPath 回调；新路径规范化后传出
     */
    private fun showCustomPathInput(onPath: (String) -> Unit) {
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.path_custom_add_hint)
            setSingleLine()
        }
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.path_custom_add))
            .setView(input)
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                val p = input.text.toString().trim()
                if (p.isNotEmpty()) onPath(yhjmew.nibnya.world.CustomPaths.normalize(p))
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 「这个路径下没有存档」时的引导（2026-12-17）。
     *
     * ## 为什么要问「要不要换个地方找」
     * 原来的对话框只列当前路径 + 诊断 + 自定义。但用户遇到的实际情况
     * 往往是「路径选对了，只是这个安装/这个版本把存档放在别处」：
     *
     *   · 旧版路径（`/storage/emulated/0/games/...`）没有 → 可能在标准路径
     *   · 标准路径没有 → 可能在旧版路径，或者另一个共存版
     *   · 有 root 时，还有 `软件内部` 那条（有些版本只写那里）
     *
     * 这些路径我们**知道**，只是没主动去试。让用户自己去菜单里
     * 一个个点，是把这个猜测的活丢给了他。
     *
     * ## 做法
     * 扫一遍已知路径，**只列出确实有存档的**，让用户点一下就走。
     * 一个都没有时才回落到原来的「诊断 / 自定义」对话框 ——
     * 那种情况下确实需要用户告诉我们存档在哪。
     */
    /**
     * 「当前路径没有存档」时的处理（2026-12-17 重做）。
     *
     * ## 流程
     * ```
     * 扫其他已知路径
     *   ├ 别处有存档 → 弹「在其他位置找到了存档」，让用户一键切过去
     *   │               └ 用户选「取消」→ 打开空列表（中间写一句说明）
     *   └ 别处也没有 → 直接打开空列表（中间写一句说明）
     * ```
     *
     * ## 为什么不再「先弹空列表、后面再弹一个」
     * 第一版是同时弹两个对话框，后一个直接盖在前一个上面 ——
     * 用户看到的是一次闪烁，而且关掉上面那个还会露出下面那个，
     * 需要连关两次。现在只弹一个。
     *
     * ## 空列表里也留着出路
     * 那句说明会指出「用 ⋮ 刷新 / 用右上角切换路径」，
     * ⋮ 菜单里还有「诊断」和「自定义路径」—— 不切换路径也能继续操作。
     */
    /**
     * 「当前路径没有存档」的三层结构（2026-12-17 再次重做）。
     *
     * ```
     * 第一层：软件本身（主页）
     * 第二层：存档列表 —— 中间写着「这里没有存档」
     * 第三层：叠在第二层之上 —— 「在其他位置找到了存档」确认框
     * ```
     *
     * ## 上一版的问题
     * 之前是「只有第三层」：确认框直接浮在主页上，下面没有存档列表。
     * 用户原话：「第一层就是软件本身，第二层就是存档界面，第三层就是
     * 当前的询问用户是否切换，而不是只有第三层、没有第二层在下面」。
     *
     * 现在先 `showEmptyWorldList()` 把第二层摆出来，再去后台找别处的
     * 存档；找到就叠一个确认框上去。取消 = 只关掉确认框，第二层的
     * 「这里没有存档」还留在那。
     */
    private fun showNoWorldsGuide() {
        // 第二层：空列表（先让用户看到「这里没有存档」）
        showEmptyWorldList()

        // 第三层：后台探测别的路径，找到再叠上来
        toast(getString(R.string.toast_searching_other_paths))
        Thread {
            val candidates = buildPathCandidates()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (candidates.isNotEmpty()) {
                    showOtherPathPickDialog(candidates)
                }
            }
        }.start()
    }

    /**
     * 打开「这个路径下没有地图」的空列表。
     *
     * 走的是和正常列表同一套对话框，所以标签栏、⋮ 菜单、关闭都在，
     * 只是中间那一行换成了说明文字。
     */
    private fun showEmptyWorldList() {
        pendingWorldPick = null
        showTabbedListDialog(
            title = getString(R.string.toast_no_saves_found),
            items = emptyList<WorldItem>(),
            tabOf = { null },
            linesOf = { "" },
            /*
             * 空列表本身可点 = 刷新（2026-12-17）。
             *
             * 用户原话：「这样子即使用户知道这里没有存档，但是他放进去
             * 了一个存档，然后他就可以点击那三个点，然后刷新，那么就有
             * 存档」——既然那行说明就在中间，直接点它刷新最省事，
             * 不用去 ⋮ 里翻。⋮ 里的刷新入口保留（同时也说明有这条路）。
             */
            onShortClick = { refreshWorldList() },
            onLongClick = {},
            menuItems = listOf(
                getString(R.string.dialog_path_title) to { showPathSelector() },
                getString(R.string.path_custom) to { showCustomPathDialog() },
                getString(R.string.menu_refresh_current_path) to { refreshWorldList() },
                getString(R.string.pkg_diag) to { showPackageDiag() },
            ),
            emptyText = getString(R.string.msg_no_map_under_path),
            emptyHint = getString(R.string.msg_no_map_under_path_hint),
            onEmptyClick = { refreshWorldList() },
        )
    }

    /** 一条「别的路径上可能有存档」的候选。 */
    private class PathCandidate(
        val label: String,
        val path: String,
        val count: Int,
        /** true = 走「显示所有」，把所有已知路径合并扫一遍 */
        val allMode: Boolean = false,
    )

    /**
     * 收集候选路径。
     *
     * ⚠️ 会做文件系统探测，必须在后台线程调用。
     *
     * 顺序按「最可能命中」排：与当前路径互补的那条放最前。
     */
    private fun buildPathCandidates(): List<PathCandidate> {
        val current = worldVM.currentPath.value
        val rootAvailable = PrivilegedExec.detectRoot(this)
        val out = mutableListOf<PathCandidate>()

        /** 数一下某个根目录下有几个像存档的文件夹。 */
        fun countWorlds(root: String): Int = try {
            if (worldVM.hasWorldsUnder(root)) {
                // hasWorldsUnder 只回 true/false，这里要数量就自己列一次
                var n = 0
                val dir = java.io.File(root)
                if (dir.exists() && dir.canRead()) {
                    dir.listFiles()?.forEach {
                        if (it.isDirectory &&
                            java.io.File(it, "level.dat").exists() &&
                            java.io.File(it, "db").exists()
                        ) n++
                    }
                }
                if (n == 0) {
                    /*
                     * 提权读不到内容时用 shell 数一遍。
                     *
                     * 用 find 一条命令搞定，不写 shell 循环 ——
                     * 循环里的 `$变量` 在 Kotlin 字符串里会被当成
                     * 模板插值，编译直接报错（踩过）。
                     *
                     * 不再用 canReadRestrictedDirs() 门控（2026-12-17）：
                     * 那个是带缓存的「当前模式」判断，ROOT 模式下缓存
                     * 为 false 时会把这里整个跳过，结果「有 root 也数出 0」。
                     * execProbeReadOnly 自己会试三条通道。
                     */
                    val probe = worldVM.execProbeReadOnly(
                        "find \"$root\" -maxdepth 2 -name level.dat 2>/dev/null | wc -l"
                    )
                    n = probe?.trim()?.toIntOrNull() ?: 0
                }
                n
            } else 0
        } catch (_: Throwable) {
            0
        }

        fun add(label: String, path: String, allMode: Boolean = false) {
            if (path == current) return
            val n = if (allMode) -1 else countWorlds(path)
            // allMode 的条目由扫描自己决定有没有内容，这里不预判
            if (allMode || n > 0) {
                out.add(PathCandidate(label, path, n, allMode))
            }
        }

        // 与当前路径互补的两条固定路径
        add(getString(R.string.path_legacy), PATH_LEGACY)
        add(getString(R.string.path_standard), PATH_STANDARD)
        if (rootAvailable) {
            add(getString(R.string.path_internal), PATH_INTERNAL)
        }

        /*
         * 「显示所有（合并列表）」只有在别处**确实有存档**时才作为
         * 候选给出；一个都没有时不该拿它来问「要切吗」——
         * 那会变成对着空结果弹一个确认框（2026-12-17 修）。
         */
        if (out.isNotEmpty()) {
            out.add(PathCandidate(getString(R.string.path_all), current, -1, allMode = true))
        }

        return out
    }

    /**
     * 「在其他位置找到了存档」—— 单行说明 + 立刻确认（2026-12-17 重做）。
     *
     * ## 上一版的问题
     * 用 `setMessage` + `setItems` 一起加，标准 AlertDialog 的行为是
     * **只显示列表**，消息被挤掉。用户看到的就是截图 2 那样：
     * 一句说明、没有候选、只剩一个「取消」，根本没法确认切换。
     *
     * ## 现在的形状
     * 和用户给的第三张图一致：扁扁一行说明，紧接着一个带
     * 「取消 / 切换过去」的确认框。候选只有一条时直接问
     * 「要切到 <路径> 吗」，多条时先让用户选一条再确认。
     */
    private fun showOtherPathPickDialog(candidates: List<PathCandidate>) {
        fun applyCandidate(c: PathCandidate) {
            if (c.allMode) {
                // 走「显示所有」：三条路径合并，用户不用再猜
                worldVM.safTreeUri = null
                prefs?.edit()?.remove("saf_tree_uri")?.apply()
                prefs?.edit()?.putBoolean("path_all_mode", true)?.apply()
                pendingWorldSelector = true
                worldVM.scanAllWorlds(this, PrivilegedExec.detectRoot(this))
            } else {
                prefs?.edit()?.putBoolean("path_all_mode", false)?.apply()
                worldVM.safTreeUri = null
                prefs?.edit()?.remove("saf_tree_uri")?.apply()
                applyPath(c.path)
                showWorldSelector()
            }
        }

        /** 一条候选：直接问「切过去吗」。 */
        fun confirmOne(c: PathCandidate) {
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.title_other_paths))
                .setMessage(
                    if (c.allMode) getString(R.string.msg_switch_to_all_paths)
                    else getString(R.string.msg_switch_to_path, c.label, c.count)
                )
                .setPositiveButton(getString(R.string.btn_switch_there)) { _, _ ->
                    // 切换：先把第二层的空列表关掉，再扫描新路径
                    currentDialog?.dismiss()
                    applyCandidate(c)
                }
                .setNegativeButton(getString(R.string.btn_cancel)) { _, _ -> }
                .show()
        }

        if (candidates.size == 1) {
            confirmOne(candidates[0])
            return
        }

        /*
         * 多条候选：单选 + 确认（2026-12-17 修）。
         *
         * 上一版用 setItems，AlertDialog 的列表模式**只有取消**一个按钮 ——
         * 用户原话：「不应该只有一个取消，应该多一个确定 / 确认这样切换过去」。
         * 现在改成 setSingleChoiceItems：点一行选中，底部有「取消 / 切换过去」。
         * 选中的那一条在按下确认时才真正切换，和单条候选用同一套确认语义。
         */
        val labels = candidates.map { c ->
            if (c.allMode) c.label
            else getString(R.string.path_candidate_line, c.label, c.count)
        }.toTypedArray()

        var picked = 0
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_other_paths))
            .setSingleChoiceItems(labels, picked) { _, which ->
                picked = which
            }
            .setPositiveButton(getString(R.string.btn_switch_there)) { _, _ ->
                candidates.getOrNull(picked)?.let { c ->
                    currentDialog?.dismiss()
                    applyCandidate(c)
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel)) { _, _ -> }
            .show()
    }

    /**
     * 手动刷新存档列表（2026-12-17）。
     *
     * 扫的永远是「当前路径」；「显示所有」模式下扫全部已知路径。
     * 扫描结果经 [WorldViewModel.scanResultChannel] 回到
     * [showWorldSelectorDialog]，和首次打开走同一条链路。
     */
    private fun refreshWorldList() {
        pendingWorldSelector = true
        if (prefs?.getBoolean("path_all_mode", false) == true) {
            worldVM.scanAllWorlds(this, PrivilegedExec.detectRoot(this))
        } else if (worldVM.safTreeUri != null) {
            worldVM.scanWorldsViaSaf(this, worldVM.safTreeUri!!)
        } else {
            worldVM.scanWorlds(this)
        }
    }

    private fun showWorldSelectorDialog(list: List<WorldItem>) {
        if (list.isEmpty()) {
            // 没有可选存档时，侧边栏那边的待办已经无法完成，清掉
            pendingWorldPick = null
            showNoWorldsGuide()
            return
        }
        val trashCount = TrashStore.count(this)
        showTabbedListDialog(
            title = getString(R.string.select_world_count, list.size),
            items = list,
            // 存档列表不做类型分类：全部归到「所有」格，因此标签栏只有 所有 / ⋮ / 关闭
            tabOf = { null },
            linesOf = { w ->
                val line1 = listTitleLine(w.displayName, w.folderName)
                val line2 = if (w.lastModified > 0) fullTimeOf(w.lastModified)
                            else getString(R.string.time_unknown)
                "$line1\n$line2"
            },
            onShortClick = { w ->
                etWorldName?.setText(w.folderName)
                // 「显示所有」模式下列表混着三条路径的存档，
                // 必须把这条自己的根目录记下来，否则后续读写会跑到当前路径去。
                worldVM.setCurrentWorldBase(w.basePath)

                /*
                 * 侧边栏 / 地图空态触发的选档：不打开 level.dat，
                 * 而是把用户想做的动作接着做完（联机玩家、地图数据……）。
                 *
                 * 从主页主动选档时 pendingWorldPick 为 null，
                 * 走原来的 openLevelDat —— 两种入口互不干扰。
                 */
                /*
                 * .mcworld 文件（2026-12-17）：先解包到 Works，再当普通存档打开。
                 *
                 * 解包是 IO，所以这里先解包、回调里再走原来的打开链路。
                 */
                if (w.isMcWorld) {
                    worldVM.openMcWorld(this, w.mcWorldPath) { folder, ok ->
                        if (!ok) {
                            toast(getString(R.string.mcworld_open_failed))
                            return@openMcWorld
                        }
                        etWorldName?.setText(folder)
                        worldVM.setCurrentWorldBase(worldVM.currentWorldBase())
                        /*
                         * 解包后 basePath 已经指向 Works/，folderName 是
                         * mcworld_<hash>；直接 openLevelDat 即可。
                         */
                        worldVM.openLevelDat(this, folder, forceReload = true)
                    }
                } else {
                val next = pendingWorldPick
                if (next != null) {
                    pendingWorldPick = null
                    next(w)
                } else {
                    /*
                     * 用户点存档名 = 明确要求「把这个存档重新读出来」
                     * （2026-12-17）。
                     *
                     * 以前这里走的是带缓存的路径：内存里有旧副本就直接
                     * 返回，磁盘上什么样根本不看。表现就是「点了只原地
                     * 刷一下」，而其他按钮（重新解析等）反而会真读盘。
                     *
                     * 这里传 forceReload = true，绕开会话缓存。
                     */
                    worldVM.openLevelDat(this, w.folderName, forceReload = true)
                }
                }
            },
            onLongClick = { showWorldManageMenu(it) },
            menuItems = listOf(
                getString(R.string.title_trash, trashCount) to { showTrashDialog() },
                /*
                 * 刷新当前路径（2026-12-17）。
                 *
                 * 列表本身是点一次扫一次的，但扫的是「当前选中的路径」。
                 * 用户可能刚在别的地方拷进来一个存档，或者刚插了 SD 卡 ——
                 * 需要一个显式的刷新入口，而不是关掉再点一遍。
                 *
                 * 「显示所有」模式下刷新的是**全部**路径：那种模式本来
                 * 就是把几条路径合并成一列表，只刷一条没有意义。
                 */
                getString(
                    if (prefs?.getBoolean("path_all_mode", false) == true)
                        R.string.menu_refresh_all_paths
                    else R.string.menu_refresh_current_path
                ) to { refreshWorldList() },
            ),
            emptyText = getString(R.string.msg_no_map_under_path),
            emptyHint = getString(R.string.msg_no_map_under_path_hint),
            onEmptyClick = { refreshWorldList() },
            // 每项左侧显示 world_icon.jpeg（游戏退出时的最后一帧），
            // 同名存档也能一眼分辨。
            customItemView = { _, w, convertView ->
                val v = convertView ?: layoutInflater.inflate(R.layout.item_world_list, null)
                val iv = v.findViewById<android.widget.ImageView?>(R.id.iv_world_icon)
                val tvNone = v.findViewById<android.widget.TextView?>(R.id.tv_world_icon_none)
                val tvTitle = v.findViewById<android.widget.TextView?>(R.id.tv_world_title)
                val tvFolder = v.findViewById<android.widget.TextView?>(R.id.tv_world_folder)
                val tvVersion = v.findViewById<android.widget.TextView?>(R.id.tv_world_version)
                val tvKind = v.findViewById<android.widget.TextView?>(R.id.tv_world_kind)
                val tvTime = v.findViewById<android.widget.TextView?>(R.id.tv_world_time)
                val tvPkg = v.findViewById<android.widget.TextView?>(R.id.tv_world_pkg)

                // 三行分开显示，各占一行、互不挤压：
                //   ① 世界名（长了换行，最多 3 行）
                //   ② 文件夹 ID（一行，中间省略）
                //   ③ 最后游玩时间（一行）—— 之前被挤掉的就是它
                val label = w.rootLabel
                val titleText = w.displayName?.takeIf { it.isNotBlank() } ?: w.folderName
                tvTitle?.text = if (label.isBlank()) titleText else "$titleText  ·  $label"
                tvFolder?.text = w.folderName

                /*
                 * 版本号放在文件夹名**前面**并高亮（2026-12-22）。
                 *
                 * 用户原话：「它是能直接一加载就能识别出所有存档的不同版本，
                 * 我的建议是直接把版本放在文件夹名称前面，就像这样
                 * 1.21.70 bKmge63tth=，可以给版本高亮，
                 * 也就是灰色改成正常的」。
                 *
                 * tv_world_version 的颜色是 app_text_primary（正常文字色），
                 * 而文件夹那行是 tertiary（灰）—— 视觉上版本更醒目。
                 *
                 * ⚠️ 这里**不隐藏** tvFolder：它的作用是显示文件夹 ID，
                 *    和版本/标记是三个独立信息。上一版会根据「名字是否等于
                 *    文件夹名」把它藏掉，现在既然要和版本并排，就一直显示。
                 */
                tvVersion?.apply {
                    val ver = w.version
                    text = ver
                    visibility = if (ver.isBlank()) android.view.View.GONE
                                 else android.view.View.VISIBLE
                }
                tvFolder?.visibility = android.view.View.VISIBLE

                /*
                 * 残缺存档的标记放在文件夹名**后面**（2026-12-22）。
                 *
                 * 用户原话：「可以正常被识别到，但是得在选择存档的时候
                 * 标记出来，直接放在文件夹名称的后面」。
                 *
                 * 只有真正残缺时才显示 —— 完整存档多一个标签是噪音。
                 */
                tvKind?.apply {
                    val label = when (w.kind) {
                        yhjmew.nibnya.world.WorldViewModel.WorldKind.COMPLETE -> ""
                        yhjmew.nibnya.world.WorldViewModel.WorldKind.LEVEL_ONLY ->
                            getString(R.string.world_kind_level_only)
                        yhjmew.nibnya.world.WorldViewModel.WorldKind.DB_ONLY ->
                            getString(R.string.world_kind_db_only)
                    }
                    text = label
                    visibility = if (label.isBlank()) android.view.View.GONE
                                 else android.view.View.VISIBLE
                }
                /*
                 * 时间行补上「多久之前」（2026-12-06）。
                 *
                 * 同名存档最直接的区分是**什么时候玩的**：
                 * 两个「我的生存世界 (1)」，一个 19 天前、一个刚刚，
                 * 用户扫一眼就知道该点哪个。绝对时间要自己换算，
                 * 相对时间不用。
                 *
                 * 顺序按「越精确越靠前」排：先绝对（可对照），后相对（可速读）。
                 */
                tvTime?.text = if (w.lastModified > 0) {
                    val abs = fullTimeOf(w.lastModified)
                    val ago = agoTextOfMillis(w.lastModified)
                    if (ago.isBlank()) abs else "$abs  ·  $ago"
                } else {
                    getString(R.string.time_unknown)
                }

                /*
                 * 所属安装（2026-12-03）。
                 *
                 * 只在多开时显示：单安装时这一行是纯噪音，
                 * 而且会白占一行高度。
                 *
                 * 上面标题已经带了「· Minecraft (pe)」这种简称，
                 * 这里补完整包名 —— 两个共存版简称可能一样时（比如都叫
                 * Minecraft 且包名尾段也撞），完整包名是最后的判据。
                 */
                val owner = w.ownerPackage
                tvPkg?.apply {
                    visibility = if (owner.isBlank()) android.view.View.GONE
                                 else android.view.View.VISIBLE
                    text = owner
                }

                // 缩略图：后台解码 + 内存缓存
                val path = w.iconPath
                iv?.tag = path
                if (path == null) {
                    iv?.setImageDrawable(null)
                    iv?.visibility = android.view.View.GONE
                    tvNone?.visibility = android.view.View.VISIBLE
                } else {
                    iv?.visibility = android.view.View.VISIBLE
                    tvNone?.visibility = android.view.View.GONE
                    val cached = worldIconCache[path]
                    if (cached != null) {
                        iv?.setImageBitmap(cached)
                    } else {
                        iv?.setImageDrawable(null)
                        Thread {
                            val bmp = decodeWorldIcon(path)
                            runOnUiThread {
                                // ⚠️ 这里不能用 iv?.tag，视图已确认存在；
                                //    用可空比较会让条件恒成立，导致永远不贴图。
                                if (iv == null || iv.tag != path) return@runOnUiThread
                                if (bmp != null) {
                                    worldIconCache[path] = bmp
                                    iv.setImageBitmap(bmp)
                                } else {
                                    iv.visibility = android.view.View.GONE
                                    tvNone?.visibility = android.view.View.VISIBLE
                                }
                            }
                        }.start()
                    }
                }
                v
            }
        )
    }

    /** 存档缩略图内存缓存（路径 -> 位图），避免滚动时反复解码 */
    private val worldIconCache = HashMap<String, android.graphics.Bitmap>()

    /** 解码 world_icon.jpeg 并按列表项尺寸降采样，防止大图 OOM */
    /**
     * 解码 world_icon.jpeg。
     *
     * 标准路径在 Android/data 下，Android 11+ 直读会被分区存储挡住，
     * 直接 BitmapFactory.decodeFile 会返回 null（这就是「图片加载不出来」的原因）。
     * 所以：先试直读，失败再用 Shizuku 把文件 cp 到私有缓存目录后解码。
     */
    /**
     * 解码 world_icon.jpeg。
     *
     * ⚠️ 三个坑都踩过：
     *  1. 标准路径在 Android/data 下，Android 11+ 的分区存储让
     *     File.exists() / BitmapFactory.decodeFile() 直接失败（图片一直空白）
     *  2. 用 Shizuku `cp` 到应用私有 cache **也不行** —— shell(uid 2000)
     *     没有写 /data/user/0/<pkg>/ 的权限，cp 必然失败
     *  3. 所以正确做法是让 Shizuku 直接 `cat` 出字节流，在内存里解码，
     *     全程不落盘、不依赖任何写权限。
     */
    private fun decodeWorldIcon(path: String): android.graphics.Bitmap? {
        // ① 能直读（旧版路径 / 已授予所有文件访问权限）
        decodeBitmapFromFile(path)?.let { return it }

        // ② 直读失败 -> 用 Shizuku cat 到内存
        if (!worldVM.checkShizukuAvailable()) return null
        return try {
            val p = worldVM.runShizukuCmd(arrayOf("sh", "-c", "cat '${path}'"))
            val bytes = p.inputStream.use { it.readBytes() }
            p.waitFor()
            if (bytes.isEmpty()) return null
            decodeBitmapFromBytes(bytes)
        } catch (_: Throwable) { null }
    }

    /** 内存里解码并降采样（不落盘） */
    private fun decodeBitmapFromBytes(bytes: ByteArray): android.graphics.Bitmap? = try {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val target = 112  // 56dp @2x
        var scale = 1
        while (bounds.outWidth / scale > target * 2 || bounds.outHeight / scale > target * 2) scale *= 2
        android.graphics.BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = scale }
        )
    } catch (_: Throwable) { null }

    /** 从本地可读文件解码并降采样 */
    private fun decodeBitmapFromFile(path: String): android.graphics.Bitmap? = try {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        val target = 112  // 56dp @2x
        var scale = 1
        while (opts.outWidth / scale > target * 2 || opts.outHeight / scale > target * 2) scale *= 2
        android.graphics.BitmapFactory.decodeFile(
            path, android.graphics.BitmapFactory.Options().apply { inSampleSize = scale }
        )
    } catch (_: Throwable) { null }

    // ============================================
    // 存档管理（长按）
    // ============================================

    /** 存档长按菜单：详情 / 导出 / 删除 */
    private fun showWorldManageMenu(w: WorldItem) {
        /*
         * .mcworld 文件是独立的压缩包，不是存档目录 ——
         * 「详情」「导出 mcworld」「删除」都不适用（它本来就是 mcworld）。
         * 对它只给：分享 和 删除。分享走 FileProvider（见 McWorldFiles.share）。
         */
        if (w.isMcWorld) {
            val opts = arrayOf(
                getString(R.string.btn_share),
                getString(R.string.btn_delete),
            )
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.title_manage, w.displayName))
                .setItems(opts) { _, i ->
                    when (i) {
                        0 -> {
                            /*
                             * 分享（2026-12-17）。
                             *
                             * 用户原话：「mcworld后面格式的文件扫描检测，
                             * 同时在长按菜单分享的选项，只要能扫描到这个有
                             * 后缀格式的存档，也可以支持进行分享」。
                             */
                            val ok = yhjmew.nibnya.util.McWorldFiles.share(
                                this, File(w.mcWorldPath)
                            )
                            if (!ok) toast(getString(R.string.share_failed))
                        }
                        1 -> confirmDeleteMcWorld(w)
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null).show()
            return
        }

        val opts = arrayOf(
            getString(R.string.btn_detail),
            getString(R.string.btn_export_mcworld),
            getString(R.string.btn_delete)
        )
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_manage, w.displayName))
            .setItems(opts) { _, i ->
                when (i) {
                    0 -> showWorldDetailDialog(w)
                    1 -> exportWorldAsMcWorld(w)
                    2 -> startDeleteWorldFlow(w)
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null).show()
    }

    /**
     * 删除一个 .mcworld 文件（2026-12-17）。
     *
     * 和普通存档的删除不同 —— 它就是一个文件，删了无法恢复（不走回收站）。
     * 所以确认框必须写清楚「这个操作不可撤销」。
     */
    private fun confirmDeleteMcWorld(w: WorldItem) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.btn_delete))
            .setMessage(getString(R.string.mcworld_delete_confirm, w.displayName))
            .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                try {
                    val f = File(w.mcWorldPath)
                    if (f.delete()) {
                        toast(getString(R.string.mcworld_deleted))
                        refreshWorldList()
                    } else {
                        toast(getString(R.string.mcworld_delete_failed))
                    }
                } catch (e: Throwable) {
                    toast(getString(R.string.mcworld_delete_failed))
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 导出整个世界为 .mcworld。
     * 先试默认目录（下载目录下的 Worlds/），不可写则引导用户自选目录（SAF）。
     */
    private fun exportWorldAsMcWorld(w: WorldItem) {
        val srcDir = File(worldVM.resolveWorldPathPublic(w.folderName))
        // /data 路径只有 root 看得见，File.exists() 恒为 false —— 要允许提权探测
        val exists = srcDir.exists() || worldVM.dirExists(srcDir.absolutePath)
        if (!exists) { toast(getString(R.string.msg_world_dir_not_found)); return }
        // 世界名读不到时（levelname.txt 缺失/无权限）回退用文件夹名，
        // 避免导出成 "Unknown.mcworld"
        val nameHint = w.displayName.takeIf { it.isNotBlank() && it != "Unknown" }
            ?: w.folderName
        val fileName = WorldExporter.buildFileName(nameHint)
        val destDir = WorldExporter.defaultWorldDir()

        if (!worldVM.canWriteDirectly(destDir)) {
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.btn_export_mcworld))
                .setMessage(getString(R.string.msg_export_need_permission))
                .setPositiveButton(getString(R.string.export_dest_choose)) { _, _ ->
                    exportWorldViaSaf(srcDir, fileName)
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
            return
        }

        showProgressDialog(getString(R.string.btn_export_mcworld), getString(R.string.label_calculating))
        Thread {
            val out = WorldExporter.packWorld(srcDir, destDir, fileName) { done, total ->
                val pct = (done * 100 / total).toInt()
                runOnUiThread { updateProgress(getString(R.string.export_progress, pct)) }
            }
            runOnUiThread {
                dismissProgressDialog()
                if (out != null) toast(getString(R.string.toast_exported_to, out.absolutePath))
                else toast(getString(R.string.toast_export_failed))
            }
        }.start()
    }

    /** 无权限时走 SAF：先打包到缓存，再让用户选目录复制过去 */
    private fun exportWorldViaSaf(srcDir: File, fileName: String) {
        showProgressDialog(getString(R.string.btn_export_mcworld), getString(R.string.label_calculating))
        Thread {
            val tmpDir = File(cacheDir, "mcworld_tmp").apply { mkdirs() }
            tmpDir.listFiles()?.forEach { it.delete() }
            val packed = WorldExporter.packWorld(srcDir, tmpDir, fileName) { done, total ->
                val pct = (done * 100 / total).toInt()
                runOnUiThread { updateProgress(getString(R.string.export_progress, pct)) }
            }
            runOnUiThread {
                dismissProgressDialog()
                if (packed == null) { toast(getString(R.string.toast_export_failed)); return@runOnUiThread }
                pendingExportFilePath = packed.absolutePath
                pendingExportName = fileName
                exportDirLauncher.launch(null)
            }
        }.start()
    }

    /** 已打包好的待导出文件（SAF 选完目录后复制） */
    private var pendingExportFilePath: String? = null

    /** 存档详情：世界名 / 文件夹 / 路径 / 时间 / 体积 */
    private fun showWorldDetailDialog(w: WorldItem) {
        val sb = StringBuilder()
        fun row(label: String, value: String) { sb.append(label).append(value).append('\n') }
        val path = worldVM.resolveWorldPathPublic(w.folderName)
        row(getString(R.string.label_world), w.displayName)
        row(getString(R.string.label_folder), w.folderName)
        row(getString(R.string.label_time),
            if (w.lastModified > 0) fullTimeOf(w.lastModified) else getString(R.string.time_unknown))
        row(getString(R.string.label_size), getString(R.string.label_calculating))
        row(getString(R.string.label_path), '\n' + path)

        val tv = TextView(this).apply {
            text = sb.toString().trimEnd()
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
        }
        val dlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_world_detail))
            .setView(tv)
            .setPositiveButton(getString(R.string.btn_close), null)
            .create()
        dlg.show()

        Thread {
            val bytes = TrashStore.sizeOf(File(path))
            runOnUiThread {
                tv.text = tv.text.toString().replace(
                    getString(R.string.label_size) + getString(R.string.label_calculating),
                    getString(R.string.label_size) + formatSize(bytes)
                )
            }
        }.start()
    }

    // ============================================
    // 删除存档（两次确认 + 询问关联数据）
    // ============================================

    private fun startDeleteWorldFlow(w: WorldItem) {
        // 第 1 次确认
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_delete_world))
            .setMessage(getString(R.string.msg_delete_world_confirm1, w.displayName))
            .setPositiveButton(getString(R.string.btn_continue)) { _, _ -> confirmDeleteWorld2(w) }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun confirmDeleteWorld2(w: WorldItem) {
        // 第 2 次确认
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_delete_world_confirm2, w.displayName))
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ -> askAlsoDeleteRelated(w) }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /** 询问是否连带删除该存档的备份与草稿 */
    private fun askAlsoDeleteRelated(w: WorldItem) {
        Thread {
            val backups = runCatching {
                File(worldVM.backupsDir(this), w.folderName).listFiles()?.size ?: 0
            }.getOrDefault(0)
            val drafts = runCatching {
                DraftStore.list(this).count { it.folder == w.folderName }
            }.getOrDefault(0)
            runOnUiThread { showAlsoDeleteDialog(w, backups, drafts) }
        }.start()
    }

    private fun showAlsoDeleteDialog(w: WorldItem, backups: Int, drafts: Int) {
        if (backups == 0 && drafts == 0) {
            doDeleteWorld(w, alsoBackups = false, alsoDrafts = false); return
        }
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_also_delete))
            .setMessage(getString(R.string.msg_also_delete, backups, drafts))
            .setPositiveButton(getString(R.string.btn_yes_delete_all)) { _, _ ->
                doDeleteWorld(w, alsoBackups = backups > 0, alsoDrafts = drafts > 0)
            }
            .setNegativeButton(getString(R.string.btn_keep_them)) { _, _ ->
                doDeleteWorld(w, alsoBackups = false, alsoDrafts = false)
            }
            .show()
    }

    private fun doDeleteWorld(w: WorldItem, alsoBackups: Boolean, alsoDrafts: Boolean) {
        showProgressDialog(getString(R.string.status_deleting), getString(R.string.msg_processing_ing))
        Thread {
            val (ok, msg) = worldVM.moveWorldToTrash(
                this, w.folderName, w.displayName, alsoBackups, alsoDrafts
            )
            runOnUiThread {
                dismissProgressDialog()
                if (ok) toast(getString(R.string.toast_world_deleted))
                else toast(msg ?: getString(R.string.label_sub_delete_failed))
                // 清空存档名（若删的正是当前选中的）
                if (etWorldName?.text?.toString() == w.folderName) etWorldName?.setText("")
                if (ok) {
                    // 重新扫描并刷新世界列表，让用户立刻看到结果
                    pendingWorldSelector = true
                    worldVM.scanWorlds(this)
                }
            }
        }.start()
    }

    // ============================================
    // 回收站
    // ============================================

    private fun showTrashDialog() {
        val items = TrashStore.list(this)
        if (items.isEmpty()) { toast(getString(R.string.label_sub_trash_empty)); return }
        val view = layoutInflater.inflate(R.layout.dialog_list_with_tabs, null, false)
        val lv = view.findViewById<ListView>(R.id.lv_tabbed_items)
        val bar = view.findViewById<LinearLayout>(R.id.layout_tab_bar)

        lv.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1,
            items.map { it ->
                val line1 = listTitleLine(it.worldName, it.originalFolder)
                val extra = buildString {
                    append(getString(R.string.label_size)); append(formatSize(it.sizeBytes))
                    if (it.hasBackups) { append("  · "); append(getString(R.string.label_includes_backups)) }
                    if (it.hasDrafts) { append("  · "); append(getString(R.string.label_includes_drafts)) }
                }
                "$line1\n${it.timeText()}\n$extra"
            })

        val dlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_trash, items.size))
            .setView(view)
            .create()

        lv.setOnItemClickListener { _, _, p, _ -> restoreTrashItem(items[p], dlg) }
        lv.setOnItemLongClickListener { _, _, p, _ -> showTrashItemMenu(items[p], dlg); true }

        // 底部：全部恢复 / 清空回收站 / 关闭
        val density = resources.displayMetrics.density
        val vpad = (12 * density).toInt()
        // 强调色 / 危险色走色槽，跟随主题（2026-11-02）
        val accentHex = ColorScheme.toHex(
            ColorScheme.value(prefs!!, slotOf("c_accent"), ColorScheme.isNight(this))
        )
        val dangerHex = ColorScheme.toHex(
            ColorScheme.value(prefs!!, slotOf("c_danger"), ColorScheme.isNight(this))
        )
        fun tabBtn(text: String, weight: Float, color: String, onClick: () -> Unit) =
            TextView(this).apply {
                this.text = text
                gravity = android.view.Gravity.CENTER
                setPadding(0, vpad, 0, vpad)
                textSize = 13f
                setTextColor(color.toColorInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
                isClickable = true
                setOnClickListener { onClick() }
            }
        bar.addView(tabBtn(getString(R.string.btn_restore_all), 1f, accentHex) {
            dlg.dismiss(); confirmRestoreAll(items)
        })
        bar.addView(tabBtn(getString(R.string.btn_clear_trash), 1f, dangerHex) {
            dlg.dismiss(); confirmClearTrash()
        })
        bar.addView(tabBtn(getString(R.string.btn_close), 0.8f, accentHex) { dlg.dismiss() })

        dlg.setOnDismissListener { currentDialog = null }
        currentDialog = dlg
        dlg.show()
        val winW = (resources.displayMetrics.widthPixels * 0.9).toInt()
        val winH = (resources.displayMetrics.heightPixels * 0.65).toInt()
        view.minimumHeight = winH
        dlg.window?.setLayout(winW, winH)
    }

    private fun showTrashItemMenu(item: TrashStore.TrashItem, dlg: AlertDialog) {
        val detail = buildString {
            append(getString(R.string.label_world)).append(item.label).append('\n')
            append(getString(R.string.label_original_folder)).append(item.originalFolder).append('\n')
            append(getString(R.string.label_deleted_at)).append(item.timeText()).append('\n')
            append(getString(R.string.label_size)).append(formatSize(item.sizeBytes)).append('\n')
            append(getString(R.string.label_includes))
            val inc = mutableListOf<String>()
            if (item.hasBackups) inc.add(getString(R.string.label_includes_backups))
            if (item.hasDrafts) inc.add(getString(R.string.label_includes_drafts))
            append(if (inc.isEmpty()) getString(R.string.label_sub_none) else inc.joinToString("、"))
        }
        val opts = arrayOf(
            getString(R.string.btn_restore_action),
            getString(R.string.btn_detail),
            getString(R.string.btn_delete_forever)
        )
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_manage, item.label))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> { dlg.dismiss(); restoreTrashItem(item, null) }
                    1 -> FontAlertDialog.DlgBuilder(this)
                        .setTitle(getString(R.string.title_trash_detail))
                        .setMessage(detail)
                        .setPositiveButton(getString(R.string.btn_close), null)
                        .setNegativeButton(getString(R.string.btn_cancel), null).show()
                    2 -> confirmDeleteForever(item, dlg)
                }
            }
            .show()
    }

    private fun restoreTrashItem(item: TrashStore.TrashItem, dlg: AlertDialog?) {
        showProgressDialog(getString(R.string.status_restoring), getString(R.string.msg_processing_ing))
        Thread {
            val (ok, msg) = worldVM.restoreFromTrash(this, item, overwrite = false)
            runOnUiThread {
                dismissProgressDialog()
                when {
                    ok -> {
                        toast(getString(R.string.toast_world_restored))
                        dlg?.dismiss()
                        // 立刻回到世界列表，能看到刚恢复的存档
                        pendingWorldSelector = true
                        worldVM.scanWorlds(this)
                    }
                    // 目标已存在：问是否覆盖
                    msg == getString(R.string.msg_restore_target_exists) -> askOverwriteRestore(item, dlg)
                    else -> toast(msg ?: getString(R.string.msg_restore_failed))
                }
            }
        }.start()
    }

    private fun askOverwriteRestore(item: TrashStore.TrashItem, dlg: AlertDialog?) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_restore_overwrite_confirm, item.originalFolder))
            .setPositiveButton(getString(R.string.btn_cover)) { _, _ ->
                showProgressDialog(getString(R.string.status_restoring), getString(R.string.msg_processing_ing))
                Thread {
                    val (ok, msg) = worldVM.restoreFromTrash(this, item, overwrite = true)
                    runOnUiThread {
                        dismissProgressDialog()
                        if (ok) {
                            toast(getString(R.string.toast_world_restored))
                            dlg?.dismiss()
                            pendingWorldSelector = true
                            worldVM.scanWorlds(this)
                        } else toast(msg ?: getString(R.string.msg_restore_failed))
                    }
                }.start()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun confirmDeleteForever(item: TrashStore.TrashItem, dlg: AlertDialog) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_delete_forever_confirm, item.label))
            .setPositiveButton(getString(R.string.btn_delete_forever)) { _, _ ->
                TrashStore.deleteForever(item)
                toast(getString(R.string.toast_trash_item_deleted))
                dlg.dismiss()
                showTrashDialog()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun confirmRestoreAll(items: List<TrashStore.TrashItem>) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.btn_restore_all))
            .setMessage(getString(R.string.msg_restore_all_confirm, items.size))
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                showProgressDialog(getString(R.string.status_restoring), getString(R.string.msg_processing_ing))
                Thread {
                    var okCount = 0
                    var failCount = 0
                    items.forEach { it2 ->
                        val (ok, _) = worldVM.restoreFromTrash(this, it2, overwrite = true)
                        if (ok) okCount++ else failCount++
                    }
                    runOnUiThread {
                        dismissProgressDialog()
                        toast(getString(R.string.toast_restore_all_result, okCount, failCount))
                        if (okCount > 0) {
                            pendingWorldSelector = true
                            worldVM.scanWorlds(this)
                        }
                    }
                }.start()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun confirmClearTrash() {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_clear_trash_confirm))
            .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                TrashStore.clearAll(this)
                toast(getString(R.string.toast_trash_cleared))
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 重新解析「当前正在编辑的那一份」（2026-12-17 重做）。
     *
     * ## 原来的问题
     * 不管在编辑什么，都去解析 `currentWorkingFileOrDir` ——
     * 那是 **level.dat 的临时副本路径**。用户正在编辑玩家数据时点它，
     * 结果是：
     *   · 玩家数据没被重新读取（改了磁盘上的东西也看不到）
     *   · 界面反而被切回世界数据（`setEditingPlayer(false)`）
     * 等于「跳回世界数据」，而不是「重新解析玩家」。
     *
     * ## 现在的行为
     * 按 [EditorViewModel.isEditingPlayer] 分派：
     *   · 编辑玩家 → 从**数据库副本**重新读那个键，解析成 NBT
     *   · 编辑世界 → 从**原存档**重新拿一份 level.dat，再解析
     *
     * 两条都走 `forceReload = true` 的入口，保证不会命中旧的会话缓存。
     */
    private fun reparseLevelDat() {
        val folder = worldVM.currentWorldFolder.value
            ?: etWorldName?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        if (folder == null) {
            toast(getString(R.string.toast_no_data_to_parse))
            return
        }

        if (editorVM.isEditingPlayer.value) {
            val key = editorVM.currentTargetKey.value
            if (key.isNullOrBlank()) {
                toast(getString(R.string.toast_no_data_to_parse))
                return
            }
            /*
             * 玩家数据存在 db 里，重新走统一入口：它会重读数据库副本
             * 并更新编辑器。forceReload 保证不看旧缓存。
             */
            worldVM.loadSpecificKey(this, key, forceReload = true)
            return
        }

        // 世界数据：重新从原存档拉一份 level.dat 再解析
        worldVM.openLevelDat(this, folder, forceReload = true)
    }

    // ============================================
    // 缓存 & 备份 & 错误（轻量包装）
    // ============================================
    private fun showCacheDialog(list: List<CacheItem>) {
        if (list.isEmpty()) { toast(getString(R.string.toast_cache_empty)); return }
        val lv = ListView(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1,
                list.map { (if (it.isDirectory) "[D] " else "[F] ") + it.name })
        }
        FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_manage_cache)).setView(lv)
            .setNeutralButton(getString(R.string.btn_close), null)
            .setPositiveButton(getString(R.string.btn_clear_all)) { _, _ -> worldVM.clearAllCache(this); toast(getString(R.string.toast_cleared)) }.show()
        lv.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, p, _ ->
            FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.btn_delete)).setMessage(getString(R.string.msg_delete_confirm, list[p].name))
                .setPositiveButton(getString(R.string.btn_delete)) { _, _ -> worldVM.deleteCacheItem(list[p]); worldVM.scanCache(this) }.show()
            true
        }
    }

    private fun showBackupDialog(list: List<BackupItem>) {
        if (list.isEmpty()) { toast(getString(R.string.toast_no_backups)); return }
        val worldName = worldVM.backupWorldName.value
        val folder = backupListFolder
        val folderId = folder ?: ""

        // ⋮ 菜单：清空本存档的备份（备份只有「按存档」这一个维度，没有全部）
        val clearHere: (() -> Unit)? =
            if (folder.isNullOrBlank()) null else { { confirmClearBackupsHere(folder, list.size) } }

        showTabbedListDialog(
            title = getString(R.string.dialog_backup_title, list.size),
            items = list,
            tabOf = { backupTabOf(it) },
            linesOf = { b ->
                /*
                 * 2026-12-05 改：不再每行重复存档名和 ID。
                 *
                 * 原来每一行都是
                 *   「我的世界的拷贝 (1)  AqGvgllQHqs=」
                 *   「[本地玩家] 2026-11-13 16:25:47  19天前」
                 * 列表标题已经写了是哪个存档，20 行就重复 20 遍同一个串，
                 * 把真正有区分度的时间挤到第二行。用户原话：
                 * 「不知道哪个存档是哪个版本」。
                 *
                 * 现在主行 = 类型 + 时间（真正用来区分版本的信息），
                 * 副行 = 相对时间 + 大小（大小能直接看出是整库还是单个文件）。
                 */
                val type = if (b.isPlayerData) getString(R.string.label_sub_local_player)
                           else getString(R.string.label_sub_world_data)
                val ago = agoTextOfMillis(b.timestamp)
                val size = sizeTextOf(b.file)
                val sub = if (size.isEmpty()) ago else "$ago  ·  $size"
                "${listSubLine(type, b.time, "")}\n$sub"
            },
            onShortClick = { worldVM.restoreBackup(this, it) },
            onLongClick = { showBackupManageMenu(it) },
            menuItems = listOf(
                getString(R.string.btn_clear_backups_here, list.size) to clearHere
            )
        )
    }

    /** 清空本存档的全部备份（二次确认） */
    private fun confirmClearBackupsHere(folder: String, count: Int) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_clear_backups_here_confirm, count))
            .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                val dir = File(worldVM.backupsDir(this), folder)
                dir.listFiles()?.forEach { worldVM.deleteBackup(BackupItem(it, it.name, "", it.isDirectory)) }
                toast(getString(R.string.toast_backups_cleared))
                currentDialog?.dismiss()
                refreshBackupList()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    // ============================================
    // 备份管理（长按）
    // ============================================

    private fun showBackupManageMenu(item: BackupItem) {
        val opts = arrayOf(
            getString(R.string.btn_restore_action),
            getString(R.string.btn_detail),
            getString(R.string.btn_rename),
            getString(R.string.btn_delete)
        )
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_manage, item.name))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> worldVM.restoreBackup(this, item)
                    1 -> showBackupDetailDialog(item)
                    2 -> showBackupRenameDialog(item)
                    3 -> confirmDeleteBackup(item)
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null).show()
    }

    /** 重命名备份（复用 WorldViewModel.renameBackup） */
    private fun showBackupRenameDialog(item: BackupItem) {
        val input = EditText(this).apply {
            setText(item.name)
            setSelection(item.name.length)
        }
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_rename))
            .setView(input)
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                val newName = input.text.toString().trim()
                when {
                    newName.isEmpty() ->
                        toast(getString(R.string.label_sub_name_cannot_be_empty))
                    newName.contains('/') || newName.contains('\\') ->
                        toast(getString(R.string.toast_Invalid_name))
                    newName == item.name -> { /* 没改动，忽略 */ }
                    File(item.file.parentFile, newName).exists() ->
                        toast(getString(R.string.msg_backup_name_exists))
                    worldVM.renameBackup(item, newName) -> {
                        toast(getString(R.string.toast_backup_renamed))
                        currentDialog?.dismiss(); refreshBackupList()
                    }
                    else ->
                        toast(getString(R.string.toast_rename_failed, item.name))
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /** 删除备份（复用 WorldViewModel.deleteBackup） */
    private fun confirmDeleteBackup(item: BackupItem) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_delete_backup_confirm, item.name))
            .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                worldVM.deleteBackup(item)
                toast(getString(R.string.toast_backup_deleted))
                currentDialog?.dismiss(); refreshBackupList()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /** 备份详情：类型 / 时间 / 大小 / 路径（目录大小在后台计算） */
    private fun showBackupDetailDialog(item: BackupItem) {
        val f = item.file
        val sb = StringBuilder()
        sb.append(getString(R.string.label_type))
            .append(if (item.isDirectory) getString(R.string.type_folder) else getString(R.string.type_file))
            .append('\n')
        sb.append(getString(R.string.label_time) + item.time).append('\n')
        sb.append(getString(R.string.label_size)).append(getString(R.string.label_calculating)).append('\n')
        sb.append(getString(R.string.label_path)).append('\n').append(f.absolutePath)

        val tv = TextView(this).apply {
            text = sb.toString()
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
        }
        val detailDlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_backup_detail))
            .setView(tv)
            .setPositiveButton(getString(R.string.btn_close), null)
            .create()
        detailDlg.show()

        // 大小可能很大，放后台算，算完再刷新这一行
        Thread {
            val bytes = sizeOf(f)
            runOnUiThread {
                tv.text = sb.toString().replace(
                    getString(R.string.label_size) + getString(R.string.label_calculating),
                    getString(R.string.label_size) + formatSize(bytes)
                )
            }
        }.start()
    }

    /** 递归求大小（文件直接取长度；目录累加） */
    private fun sizeOf(f: File): Long {
        if (f.isFile) return f.length()
        var total = 0L
        try {
            f.listFiles()?.forEach { total += sizeOf(it) }
        } catch (_: Exception) {
        }
        return total
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1024.0 / 1024.0)
        else -> String.format(Locale.getDefault(), "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    }

    /** 重命名/删除后刷新列表（关掉旧弹窗，重新扫描会再次弹出） */
    private fun refreshBackupList() {
        val f = backupListFolder ?: return
        worldVM.scanBackups(this, f)
    }

    // ============================================
    // 草稿箱
    // ============================================

    // ============================================
    // 带底部标签的列表对话框（草稿箱 / 备份共用）
    // ============================================

    /** 列表项的分类格 */
    private enum class ListTab(val labelRes: Int) {
        ALL(R.string.tab_all),
        WORLD(R.string.tab_world),
        PLAYER(R.string.tab_player),
        OTHER(R.string.tab_other)
    }

    /**
     * 通用「带底部标签栏的列表」对话框。
     *
     * 标签**动态生成**：只显示实际有内容的分类，最后一格固定是「关闭」。
     *   所有 / 世界 / 玩家 / 其他 / 关闭
     *
     * @param tabOf   分类函数；返回 null 表示「未知」，统一归入「其他」格
     * @param linesOf 每项显示的两行文本
     */
    private fun <T> showTabbedListDialog(
        title: String,
        items: List<T>,
        tabOf: (T) -> ListTab?,
        linesOf: (T) -> String,
        onShortClick: (T) -> Unit,
        onLongClick: (T) -> Unit,
        /** 右上角 ⋮ 菜单项（空 = 不显示 ⋮）；lambda 为 null 表示不可用 */
        menuItems: List<Pair<String, (() -> Unit)?>> = emptyList(),
        /**
         * 可选的自定义列表项视图（返回 null 则用默认纯文本行）。
         * 世界列表用它显示 world_icon.jpeg 缩略图。
         */
        customItemView: ((position: Int, item: T, convertView: android.view.View?) -> android.view.View?)? = null,
        /**
         * 列表为空时显示的说明（2026-12-17）。
         *
         * 传 null = 用默认的「暂无数据」。存档列表会传一句更具体的
         * 「这个存档路径下没有地图」，告诉用户是路径的问题，
         * 而不是软件坏了。
         */
        emptyText: String? = null,
        /** 空态第二行（下一步怎么做）。null = 不显示 */
        emptyHint: String? = null,
        /** 点空态区域时的动作。null = 不可点 */
        onEmptyClick: (() -> Unit)? = null,
    ) {
        fun tabOfItem(item: T): ListTab = tabOf(item) ?: ListTab.OTHER

        val view = layoutInflater.inflate(R.layout.dialog_list_with_tabs, null, false)
        val lv = view.findViewById<ListView>(R.id.lv_tabbed_items)
        val tvEmpty = view.findViewById<TextView>(R.id.tv_tabbed_empty)
        val tvEmptyHint = view.findViewById<TextView>(R.id.tv_tabbed_empty_hint)
        val layoutEmpty = view.findViewById<View>(R.id.layout_tabbed_empty)
        val tabBar = view.findViewById<LinearLayout>(R.id.layout_tab_bar)

        // 有内容的分类（顺序固定：所有 / 世界 / 玩家 / 其他）
        val present = items.map { tabOfItem(it) }.toSet()
        val tabs = listOf(ListTab.ALL, ListTab.WORLD, ListTab.PLAYER, ListTab.OTHER)
            .filter { it == ListTab.ALL || it in present }

        var shown: List<T> = items
        var selected: ListTab = ListTab.ALL

        val dlg = FontAlertDialog.DlgBuilder(this)
            .setTitle(title)
            .setView(view)
            .create()

        fun render() {
            shown = if (selected == ListTab.ALL) items
                    else items.filter { tabOfItem(it) == selected }
            lv.adapter = if (customItemView == null) {
                ArrayAdapter(
                    this, android.R.layout.simple_list_item_1, shown.map(linesOf)
                )
            } else {
                object : android.widget.BaseAdapter() {
                    override fun getCount() = shown.size
                    override fun getItem(position: Int) = shown[position]
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(
                        position: Int, convertView: android.view.View?, parent: android.view.ViewGroup?
                    ): android.view.View {
                        val item = shown[position]
                        customItemView(position, item, convertView)
                            ?.let { return it }
                        // 兜底：自定义视图返回 null 时用纯文本
                        return android.widget.TextView(this@MainActivity).apply {
                            text = linesOf(item)
                            setPadding(32, 32, 32, 32)
                            textSize = 15f
                        }
                    }
                }
            }
            /*
             * 空态：把列表藏起来、换成一行说明（2026-12-17）。
             *
             * 只在这个分类真的没有内容时显示。切到「全部」仍然
             * 看得见东西的情况下不该冒出来。
             */
            if (shown.isEmpty()) {
                lv.visibility = View.GONE
                layoutEmpty.visibility = View.VISIBLE
                tvEmpty.text = emptyText ?: getString(R.string.text_no_data)
                tvEmptyHint.text = emptyHint
                tvEmptyHint.visibility =
                    if (emptyHint.isNullOrBlank()) View.GONE else View.VISIBLE
                /*
                 * 空态本身可点（2026-12-17）。
                 *
                 * 用户放进存档后想让它出现，最自然的动作就是点一下
                 * 中间那块地方 —— 而不是先找到 ⋮ 再选「刷新」。
                 * 提示那一行已经把两条路都写出来了。
                 */
                layoutEmpty.setOnClickListener { onEmptyClick?.invoke() }
            } else {
                lv.visibility = View.VISIBLE
                layoutEmpty.visibility = View.GONE
                layoutEmpty.setOnClickListener(null)
            }

            buildTabBar(tabBar, tabs, selected, menuItems) { sel ->
                selected = sel
                render()
            }
        }

        lv.setOnItemClickListener { _, _, p, _ ->
            shown.getOrNull(p)?.let(onShortClick)
        }
        lv.setOnItemLongClickListener { _, _, p, _ ->
            val it = shown.getOrNull(p)
            if (it != null) { onLongClick(it); true } else false
        }

        // 窗口尺寸：宽度 90%，高度固定为屏幕的 65%。
        // 之所以不按条数自适应：弹窗尺寸随内容忽大忽小不符合用户习惯。
        //
        // ⚠️ 关键：AlertDialog.setView() 会把自定义视图放进一个
        // wrap_content 的容器（customPanel）里，所以：
        //   - 只调 window.setLayout 改的是「窗口」尺寸，内容不会撑满
        //   - 根布局写 match_parent 也没用（它相对的是 wrap_content 的父容器）
        // 结果就是列表只占内容高度、标签栏紧跟其后，下方留一大块空白。
        // 解决办法：直接给视图本身设置最小高度，把它所在的容器撑开。
        val winW = (resources.displayMetrics.widthPixels * 0.9).toInt()
        val winH = (resources.displayMetrics.heightPixels * 0.65).toInt()

        dlg.setOnDismissListener { currentDialog = null }
        currentDialog = dlg
        dlg.show()
        view.minimumHeight = winH
        dlg.window?.setLayout(winW, winH)

        render()
    }

    /** 构建标签栏：若干分类格 + 末尾固定的「关闭」 */
    private fun buildTabBar(
        bar: LinearLayout,
        tabs: List<ListTab>,
        selected: ListTab,
        menuItems: List<Pair<String, (() -> Unit)?>>,
        onSelect: (ListTab) -> Unit
    ) {
        bar.removeAllViews()
        val density = resources.displayMetrics.density
        val vpad = (12 * density).toInt()
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        // 标签栏配色也走色槽，跟随主题（2026-11-02）
        val night = ColorScheme.isNight(this)
        val accentInt = ColorScheme.value(prefs!!, slotOf("c_accent"), night)
        val tabSelBg = ColorScheme.value(prefs!!, slotOf("c_tab_selected"), night)
        val tabUnselText = ColorScheme.value(prefs!!, slotOf("c_tab_unselected"), night)

        for (tab in tabs) {
            val isSel = tab == selected
            bar.addView(TextView(this).apply {
                text = getString(tab.labelRes)
                gravity = android.view.Gravity.CENTER
                setPadding(0, vpad, 0, vpad)
                textSize = 13f
                layoutParams = lp
                isClickable = true
                if (isSel) {
                    setTextColor(accentInt)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setBackgroundColor(tabSelBg)
                } else {
                    setTextColor(tabUnselText)
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                }
                setOnClickListener { onSelect(tab) }
            })
        }
        // 倒数第二格：⋮ 菜单（有菜单项时才显示）
        if (menuItems.isNotEmpty()) {
            bar.addView(TextView(this).apply {
                text = "\u22ee"
                gravity = android.view.Gravity.CENTER
                setPadding(0, vpad, 0, vpad)
                textSize = 16f
                setTextColor(accentInt)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f
                )
                isClickable = true
                setOnClickListener {
                    val labels = menuItems.map { it.first }.toTypedArray()
                    val enabled = menuItems.map { it.second != null }.toBooleanArray()
                    FontAlertDialog.DlgBuilder(this@MainActivity)
                        .setTitle(R.string.menu_more_actions_title)
                        .setItems(labels) { _, w ->
                            if (menuItems[w].second != null) menuItems[w].second!!.invoke()
                            else toast(getString(R.string.label_sub_action_unavailable))
                        }
                        .setNegativeButton(getString(R.string.btn_cancel), null).show()
                }
            })
        }

        // 末尾「关闭」
        bar.addView(TextView(this).apply {
            text = getString(R.string.btn_close)
            gravity = android.view.Gravity.CENTER
            setPadding(0, vpad, 0, vpad)
            textSize = 13f
            setTextColor(accentInt)
            layoutParams = lp
            isClickable = true
            setOnClickListener { currentDialog?.dismiss() }
        })
    }

    /** 取某个色槽的当前值（含主题 / 默认模式解析） */
    private fun slotOf(key: String): yhjmew.nibnya.util.ColorScheme.Slot {
        val ctx = applicationContext
        return yhjmew.nibnya.util.ColorSlots.build(ctx)
            .first { it.key == key }
    }

    /** 当前显示的带标签列表对话框（供标签栏的「关闭」使用） */
    private var currentDialog: AlertDialog? = null

    /** 草稿的分类格（null = 未知，归入「其他」） */
    private fun draftTabOf(d: DraftStore.Draft): ListTab? {
        // 存档信息缺失 -> 未知
        if (d.folder.isNullOrBlank()) return null
        val k = d.sessionKey
        return when {
            k == "level.dat" -> ListTab.WORLD
            k == "~local_player" || k.startsWith("player") -> ListTab.PLAYER
            k.startsWith("map_") || k.startsWith("VILLAGE_") -> ListTab.OTHER
            else -> null
        }
    }

    /** 备份的分类格（null = 未知，归入「其他」） */
    private fun backupTabOf(b: BackupItem): ListTab? {
        if (backupListFolder.isNullOrBlank()) return null
        return if (b.isPlayerData) ListTab.PLAYER else ListTab.WORLD
    }

    /** 完整时间：yyyy-MM-dd HH:mm:ss（年到秒）；0 显示「未知时间」 */
    private fun fullTimeOf(millis: Long): String =
        if (millis <= 0) getString(R.string.time_unknown)
        else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date(millis))

    /** 列表第 1 行：世界名 + 空格 + 文件夹名(base64 ID) */
    private fun listTitleLine(worldName: String?, folderId: String): String {
        val name = worldName?.takeIf { it.isNotBlank() } ?: folderId
        return if (name == folderId) name else "$name  $folderId"
    }

    /** 列表第 2 行（草稿/备份）：[类型标签] 完整时间 相对时间 */
    private fun listSubLine(typeLabel: String, timeText: String, agoText: String): String =
        "[$typeLabel]  $timeText  $agoText"

    /**
     * 备份文件/目录的大小文案（空串 = 算不出来）。
     *
     * 目录要递归累加 —— 玩家数据备份是一个完整的 LevelDB 目录。
     * 这里不追求精确，给个量级就够用户判断「这个是整库还是单个文件」。
     */
    private fun sizeTextOf(f: File): String {
        return try {
            val bytes = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        else f.length()
            if (bytes <= 0) "" else formatBytesForAudit(bytes)
        } catch (_: Exception) {
            ""
        }
    }

    /** 从 timestamp 算出「多久之前」的文案 */
    private fun agoTextOfMillis(millis: Long): String {
        if (millis <= 0) return ""
        val minutes = (System.currentTimeMillis() - millis).coerceAtLeast(0) / 60000
        return agoTextOf(minutes)
    }

    /** 距今多久的本地化文案（避免在 util 层硬编码中文） */
    private fun agoTextOf(minutes: Long): String = when {
        minutes < 1 -> getString(R.string.draft_ago_just_now)
        minutes < 60 -> getString(R.string.draft_ago_minutes, minutes)
        minutes < 60 * 24 -> getString(R.string.draft_ago_hours, minutes / 60)
        else -> getString(R.string.draft_ago_days, minutes / (60 * 24))
    }

    /**
     * 草稿类型标签。
     * 注意 level.dat 是「世界数据」，不是「地图」—— msg_map 指的是 map_xxx 地图数据，
     * 之前这里一律用 msg_map，导致世界数据的草稿被标成 [地图]。
     */
    private fun draftTypeLabel(d: DraftStore.Draft): String {
        val key = d.sessionKey
        return when {
            key == "level.dat" -> getString(R.string.label_sub_world_data)
            key == "~local_player" -> getString(R.string.label_sub_local_player)
            key.startsWith("map_") -> getString(R.string.label_sub_map)
            key.startsWith("VILLAGE_") -> getString(R.string.label_sub_village)
            key.startsWith("player") -> getString(R.string.label_sub_player)
            d.isPlayerMode -> getString(R.string.label_sub_player)
            else -> getString(R.string.label_sub_world_data)
        }
    }

    /**
     * 草稿箱：列出未保存的编辑，由用户主动找回。
     * 与「备份」分离 —— 备份是已保存状态的快照，草稿是未保存的改动。
     */
    /**
     * 草稿箱。
     *
     * @param viewAll true = 忽略存档筛选，显示全部存档的草稿
     */
    private fun showDraftBoxDialog(viewAll: Boolean = false) {
        val folder = etWorldName?.text?.toString()?.trim().orEmpty()
        val hasFolder = folder.isNotEmpty() &&
            folder != getString(R.string.hint_select_world)

        // 未选存档：提示 + 提供「查看全部」兜底（草稿是救命用的，不能全堵死）
        if (!hasFolder && !viewAll) {
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.title_draft_box_no_folder))
                .setMessage(getString(R.string.msg_draft_select_world_first))
                .setPositiveButton(getString(R.string.btn_view_all_drafts)) { _, _ ->
                    showDraftBoxDialog(viewAll = true)
                }
                .setNegativeButton(getString(R.string.btn_close), null)
                .show()
            return
        }

        val all = DraftStore.list(this)
        // 选了存档 -> 只看该存档的草稿，但「未知存档」的草稿始终显示（避免找不回）
        val drafts = if (viewAll) all
                     else all.filter { it.folder.isNullOrBlank() || it.folder == folder }

        if (drafts.isEmpty()) { toast(getString(R.string.label_sub_no_drafts)); return }

        // 本存档的草稿数（用于「清空本存档」文案与是否可点）
        val hereCount = all.count { !it.folder.isNullOrBlank() && it.folder == folder }
        val clearHere: (() -> Unit)? =
            if (hereCount <= 0) null else { { confirmClearDraftsHere(folder, hereCount) } }

        showTabbedListDialog(
            title = getString(R.string.title_draft_box, drafts.size),
            items = drafts,
            tabOf = { draftTabOf(it) },
            linesOf = { d ->
                /*
                 * 2026-12-05 改：不再每行重复存档名和 ID。
                 *
                 * 和备份列表同一个问题 —— 标题已经写了是哪个存档，
                 * 每行再重复一遍纯属浪费，还挤掉了真正有用的信息。
                 *
                 * 现在主行 = 类型 + 时间，副行 = 相对时间 + 是否有原始数据。
                 * 「有原始数据可对比」是草稿箱最有价值的信息（能看出这份草稿
                 * 改了什么），所以单独留在副行，不跟时间挤。
                 *
                 * 「查看全部」模式下列表混着多个存档的草稿，那时仍补一行来源。
                 */
                val type = draftTypeLabel(d)
                val orig = if (d.hasOriginal()) " · ${getString(R.string.draft_has_original)}" else ""
                val who = if (viewAll) {
                    val name = d.worldName?.takeIf { it.isNotBlank() } ?: d.folderId()
                    "\n$name"
                } else ""
                val line1 = listSubLine(type, fullTimeOf(d.savedAt), "")
                val line2 = agoTextOf(d.minutesAgo()) + orig
                "$line1\n$line2$who"
            },
            onShortClick = { worldVM.restoreDraft(this, it) },
            onLongClick = { showDraftManageMenu(it) },
            menuItems = listOf(
                getString(R.string.btn_clear_drafts_here, hereCount) to clearHere,
                getString(R.string.btn_clear_drafts) to { confirmClearAllDrafts() }
            )
        )
    }

    // ============================================
    // 草稿管理（长按）
    // ============================================

    /** 草稿长按菜单：恢复 / 详情 / 导出 / 删除 */
    private fun showDraftManageMenu(d: DraftStore.Draft) {
        val opts = arrayOf(
            getString(R.string.btn_restore_action),
            getString(R.string.btn_detail),
            getString(R.string.btn_export),
            getString(R.string.btn_delete)
        )
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_manage, d.label()))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> worldVM.restoreDraft(this, d)
                    1 -> showDraftDetailDialog(d)
                    2 -> exportDraft(d)
                    3 -> confirmDeleteDraft(d)
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null).show()
    }

    /** 草稿详情：类型 / key / 所属存档 / 时间 / 顶层字段数 / 体积 / 是否含原始数据 */
    private fun showDraftDetailDialog(d: DraftStore.Draft) {
        val sb = StringBuilder()
        fun row(label: String, value: String) { sb.append(label).append(value).append('\n') }

        row(getString(R.string.label_type), draftTypeLabel(d))
        row(getString(R.string.label_key), d.sessionKey)
        row(getString(R.string.label_world),
            d.worldName?.takeIf { it.isNotBlank() } ?: getString(R.string.label_sub_unknown))
        row(getString(R.string.label_folder), d.folder ?: getString(R.string.label_sub_unknown))
        row(getString(R.string.label_time),
            fullTimeOf(d.savedAt) + "  (" + agoTextOf(d.minutesAgo()) + ")")
        row(getString(R.string.label_fields), d.data.size().toString())
        row(getString(R.string.label_size), formatSize(DraftStore.sizeOf(this, d.sessionKey)))
        row(getString(R.string.label_has_original),
            if (d.hasOriginal()) getString(R.string.yes) else getString(R.string.no))

        val tv = TextView(this).apply {
            text = sb.toString().trimEnd()
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
        }
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_draft_detail))
            .setView(tv)
            .setPositiveButton(getString(R.string.btn_close), null)
            .show()
    }

    /** 导出草稿（复用 NbtExporter 的格式选择 + 目标选择流程） */
    private fun exportDraft(d: DraftStore.Draft) {
        showCopyExportDialog(d.data, d.label())
    }


    /** 删除单份草稿（二次确认） */
    private fun confirmDeleteDraft(d: DraftStore.Draft) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.title_delete_draft))
            .setMessage(getString(R.string.msg_delete_draft_confirm, d.label()))
            .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                DraftStore.remove(this, d.sessionKey)
                toast(getString(R.string.toast_draft_deleted))
                currentDialog?.dismiss()
                showDraftBoxDialog(false)
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /** 清空当前存档的草稿 */
    private fun confirmClearDraftsHere(folder: String, count: Int) {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_clear_drafts_here_confirm, count))
            .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                DraftStore.list(this)
                    .filter { !it.folder.isNullOrBlank() && it.folder == folder }
                    .forEach { DraftStore.remove(this, it.sessionKey) }
                toast(getString(R.string.toast_drafts_cleared))
                currentDialog?.dismiss()
                showDraftBoxDialog(false)
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    /** 清空全部草稿（所有存档） */
    private fun confirmClearAllDrafts() {
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.dialog_danger_title))
            .setMessage(getString(R.string.msg_clear_drafts_confirm))
            .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                DraftStore.clearAll(this)
                toast(getString(R.string.toast_drafts_cleared))
                currentDialog?.dismiss()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun showErrorDialog(msg: String) {
        if (msg.startsWith("DB_CORRUPT:")) {
            val parts = msg.removePrefix("DB_CORRUPT:").split(":")
            showLogDialog(
                title = getString(R.string.title_database_corruption),
                detail = getString(R.string.msg_try_force_repair),
                actionText = getString(R.string.btn_try_to_fix),
                onAction = {
                    worldVM.tryRepairDb(parts[0]) { ok ->
                        if (ok) {
                            toast(getString(R.string.status_under_repair))
                            parts.getOrNull(1)?.let { worldVM.openPlayerData(this, it) }
                        }
                    }
                },
                onCancel = { toast(getString(R.string.toast_operation_canceled)) },
                cancelable = false
            )
        } else {
            showLogDialog(title = getString(R.string.title_error), detail = msg)
        }
    }

    /**
     * 保存当前编辑内容到存档。
     *
     * 从「保存修改」按钮里抽出来，供拼图生成成功后的提醒弹窗复用 ——
     * 用户在那里点「立即保存」就走同一套逻辑，不会出现两份不一致。
     *
     * @return true 表示已发起保存（异步结果另行提示），false 表示前置条件不满足
     */
    private fun saveAllChanges(): Boolean {
        // 树形视图同样支持保存：树上的编辑直接作用于根数据对象图，
        // getRootData() 返回真正的根，所见即所存。
        val d = editorVM.getRootData() ?: run {
            toast(getString(R.string.toast_no_data)); return false
        }
        val f = etWorldName!!.text.toString().trim()
        if (f.isEmpty() || f == getString(R.string.hint_select_world)) {
            toast(getString(R.string.toast_select_world)); return false
        }
        // 保存前确认为什么要「所有文件访问」权限
        // （而不是在启动时不分青红皂白地跳设置）
        if (!askAllFilesPermission(getString(R.string.msg_perm_needed_for_save))) return false

        /*
         * 写回前的二次校验（2026-12-03）。
         *
         * 打开存档时查过一次，但用户可能中途进游戏玩了一会儿再回来存 ——
         * 这时手里的副本已经落后，直接写回会盖掉那段进度，而且不可逆。
         *
         * 检查要读文件，所以放到协程里；确认框必须回到主线程。
         * 用户选「仍然写回」才继续，否则本次保存整体取消。
         */
        lifecycleScope.launch {
            val changed = try {
                worldVM.isWorldChangedSinceSession(this@MainActivity, f)
            } catch (_: Exception) {
                false   // 查不了就不拦，保持旧行为
            }

            if (!changed) {
                worldVM.saveAndPushBack(this@MainActivity, d, f)
                return@launch
            }

            /*
             * 检测到改动，问用户。
             *
             * ⚠️ 两个分支都要恢复保存按钮。
             *
             * 调用方在点击时把 btn_save 置灰了，原本指望
             * 「isLoading 变回 false」时恢复 —— 但那个观察者只管
             * sidebarTask，不管按钮。所以这里必须自己恢复，
             * 否则用户一取消，保存键就永久灰着，只能重启 App。
             */
            val saveBtn = findViewById<Button?>(R.id.btn_save)
            FontAlertDialog.DlgBuilder(this@MainActivity)
                .setTitle(getString(R.string.title_world_changed))
                .setMessage(getString(R.string.msg_world_changed))
                .setPositiveButton(getString(R.string.btn_save_anyway)) { _, _ ->
                    worldVM.saveAndPushBack(this@MainActivity, d, f)
                }
                .setNegativeButton(getString(R.string.btn_cancel)) { _, _ ->
                    saveBtn?.isEnabled = true
                    toast(getString(R.string.toast_save_cancelled))
                }
                .setOnCancelListener {
                    // 点外部/返回键关闭也要恢复
                    saveBtn?.isEnabled = true
                }
                .show()
        }
        return true
    }

    /**
     * 显示弹窗并套用全局字体（U7，2026-12-07）。
     *
     * ## 为什么需要它
     * `AlertDialog` 用的是它自己 Context 的 inflater，
     * 我们装在 Activity 上的 `FontFactory` 拦不到 ——
     * 弹窗里的标题、按钮、列表项全是系统字体。
     *
     * 所以每个弹窗显示时都要额外扫一遍。新代码请用这个入口，
     * 别再直接 `.show()`。
     */
    internal fun AlertDialog.showWithFont(): AlertDialog {
        show()
        FontDialogHook.attach(this)
        return this
    }

    internal fun AlertDialog.Builder.showWithFont(): AlertDialog =
        create().showWithFont()

    // ============================================
    // 结果处理
    // ============================================
    private fun handleResult(msg: String) {
        when {
            msg.startsWith("Puzzle:SUCCESS:") -> {
                val parts = msg.removePrefix("Puzzle:SUCCESS:").split(":")
                val totalMaps = parts.getOrElse(0) { "0" }
                val totalLayers = parts.getOrElse(1) { "0" }
                val startMapId = parts.getOrElse(2) { "0" }
                val freeSlot = parts.getOrElse(3) { "0" }
                // 数据只写进了 LevelDB，存档文件还没落地 —— 用弹窗提醒手动保存，
                // 不用 Toast：一来 Toast 撑不下两行，二来容易被忽略。
                FontAlertDialog.DlgBuilder(this)
                    .setTitle(getString(R.string.title_puzzle_generated))
                    .setMessage(
                        getString(
                            R.string.msg_puzzle_success_format,
                            totalMaps.toIntOrNull() ?: 0,
                            totalLayers.toIntOrNull() ?: 0,
                            startMapId.toIntOrNull() ?: 0,
                            freeSlot.toIntOrNull() ?: 0
                        )
                    )
                    .setPositiveButton(R.string.btn_save_now) { _, _ -> saveAllChanges() }
                    .setNegativeButton(R.string.btn_later, null)
                    .show()
                worldVM.currentWorldFolder.value?.let { folder ->
                    worldVM.reloadPlayerFromCurrentDb()
                }
            }
            msg.startsWith("Puzzle:ERROR:") -> {
                val error = msg.removePrefix("Puzzle:ERROR:")
                toast(getString(R.string.msg_puzzle_error, error))
            }
            else -> toast(msg)
        }
    }

    // ============================================
    // 全屏 & 主题
    // ============================================
    /**
     * 首次启动把配色设成「纯青柠」（2026-12-21）。
     *
     * 用户要求：「把软件第一次启动的时候，颜色设置为纯色的青柠色」。
     *
     * 判断用独立的标记 FIRST_LAUNCH_THEME_DONE，而不是复用
     * WelcomeDialog 的 welcome_shown_v1 —— 两者语义不同（一个管弹窗、
     * 一个管配色），绑在一起以后想单独调其中一个就会被另一个卡住。
     *
     * 已经是「自定义」模式（说明用户配过色）时直接跳过。
     */
    private fun applyFirstLaunchTheme() {
        val p = prefs ?: return
        val done = p.getBoolean(KEY_FIRST_THEME_DONE, false)
        if (done) return

        try {
            // 用户已经有自己的配色 → 不动他
            if (yhjmew.nibnya.util.ColorScheme.mode(p) ==
                yhjmew.nibnya.util.ColorScheme.MODE_DEFAULT
            ) {
                val slots = yhjmew.nibnya.util.ColorSlots.build(this)
                val lime = yhjmew.nibnya.util.ColorThemes.findById("solid_lime")
                if (lime != null) {
                    val colors = yhjmew.nibnya.util.ColorThemes.buildSolid(
                        lime,
                        yhjmew.nibnya.util.ColorScheme.isNight(this),
                    )
                    yhjmew.nibnya.util.ColorScheme.applyTheme(p, slots, colors)
                }
            }
        } catch (e: Throwable) {
            // 配色失败不能拦住启动
            AppLogger.warn("Theme", "首次启动配色失败：${e.message}")
        }
        p.edit().putBoolean(KEY_FIRST_THEME_DONE, true).apply()
    }

    /**
     * 强制简洁样式下，给主页那些按钮画自己的背景（2026-12-21）。
     *
     * 抽成独立方法是因为**换配色之后要能再跑一遍**：
     * 用户反馈「在软件内进行切换颜色的时候，撤销跟重做在颜色切换之后，
     * 样式和重新解析对不上」。
     *
     * 根因：换色走的是 ColorApplier.apply()，它只刷颜色相关的东西，
     * 不会重画 [ButtonStyles] 设的背景 —— 那三个按钮还留着换色前的
     * 灰色底，而真实按钮色已经变了，于是并排一看就不一致。
     *
     * 所以切换配色时除了 ColorApplier.apply，还要再调一次这个方法。
     */
    internal fun applyPlainButtonStyles() {
        if (!ButtonStyles.isForcePlain(this)) return

        val p = prefs ?: return
        val night = yhjmew.nibnya.util.ColorScheme.isNight(this)
        val slots = yhjmew.nibnya.util.ColorSlots.build(this).associateBy { it.key }
        fun colorOf(key: String, fallback: Int): Int {
            val slot = slots[key] ?: return androidx.core.content.ContextCompat.getColor(this, fallback)
            return yhjmew.nibnya.util.ColorScheme.value(p, slot, night)
        }

        /*
         * 这些按钮的真源是 ColorScheme（色槽当前值），不是按钮上的
         * backgroundTint —— 后者被 apply() 清空过，读出来永远是旧值。
         */
        listOf(
            R.id.btn_clear_cache to "c_btn_clear_cache",
            R.id.btn_switch_path to "c_btn_switch_path",
            R.id.btn_copy to "c_btn_copy",
            R.id.btn_save to "c_btn_save",
            R.id.btn_edit_player to "c_btn_edit_player",
            R.id.btn_backup_history to "c_btn_backup",
            R.id.btn_go_fullscreen to "c_btn_fullscreen",
        ).forEach { (id, key) ->
            findViewById<Button?>(id)?.let { b ->
                val c = colorOf(key, R.color.c_btn_copy)
                // 圆角跟 ColorApplier 保持一致（8dp），否则强制样式下
                // 切主题会看到按钮从 8dp 变 2dp、形状跟着跳一下
                ButtonStyles.applyFixedColor(b, c, cornerDp = 8f)
                b.setTextColor(yhjmew.nibnya.util.ColorScheme.onColor(c))
            }
        }

        val parseTint = colorOf("c_btn_parse", R.color.c_btn_parse)

        /*
         * 撤销 / 重做 / 重新解析强制同色。
         *
         * 三者在 main.xml 里属性完全相同，但走 rememberOriginalColor()
         * 会读到不同的历史值（btn_parse 更老、tint 可能已被清空，
         * 于是走 FALLBACK_SOLID #888888；撤销/重做读到真实的 #9E9E9E）。
         * 两个灰凑在一起视觉上差一截，所以这一段不靠记忆色，
         * 直接指定同一个值。
         */
        listOf(
            R.id.btn_edit_undo,
            R.id.btn_edit_redo,
            R.id.btn_parse,
        ).forEach { id ->
            findViewById<Button?>(id)?.let { b ->
                ButtonStyles.applyFixedColor(b, parseTint)
            }
        }
    }

    internal fun toggleFullScreen(enable: Boolean) {
        isFullScreen = enable

        /*
         * 全屏时把主页容器那 16dp 外边距去掉（2026-12-21）。
         *
         * 用户原话：「主页的全屏编辑上面的顶栏还是有那么大的空隙，
         * 然后编辑栏左右还是有空。直接把生物的样式弄一份」。
         *
         * 生物编辑那一层是贴边的（顶栏 0 边距、列表 5dp），
         * 主页这边 page_home 写着 padding 16dp，导致顶栏四周各缩进 16dp。
         * 全屏时归零，列表自己带 5dp，两边就一致了。
         */
        findViewById<View?>(R.id.page_home)?.setPadding(
            0, 0, 0, 0,
        )

        if (enable) {
            layoutNormalUi?.isVisible = false; layoutEditorHeader?.isVisible = false
            layoutFullscreenBar?.isVisible = true; tvFullscreenPath?.text = editorVM.pathTitle.value
        } else {
            // 退出全屏：恢复 16dp，回到普通主界面
            val p = (16 * resources.displayMetrics.density).toInt()
            findViewById<View?>(R.id.page_home)?.setPadding(p, p, p, p)
            layoutNormalUi?.isVisible = true; layoutEditorHeader?.isVisible = true
            layoutFullscreenBar?.isVisible = false
        }
    }

    /**
     * 应用主题。
     *
     * 以前是「手动刷 4 个控件的颜色」，所以只有主界面那几块变暗，
     * 对话框、列表项、设置面板全都还是白底 —— 这就是夜间模式看着
     * 一半亮一半暗的原因。
     *
     * 现在交给 AppCompatDelegate：它会切换到 values-night 资源，
     * 所有用 @color/app_* 的地方（背景/文字/分隔线）自动跟着变。
     * 布局里已经不再硬编码颜色，因此不需要再逐个 setBackgroundColor。
     */
    /**
     * 应用夜间 / 日间主题。
     *
     * 以前是「手动刷 4 个控件的颜色」，所以只有主界面那几块变暗，
     * 对话框、列表项、设置面板全都还是白底 —— 这就是夜间模式看着一半亮
     * 一半暗的原因。
     *
     * 现在：
     *   · 所有布局改用 @color/app_*（values / values-night 各一套）
     *   · 这里用系统 UiModeManager 切换 UI_MODE_NIGHT_YES/NO
     *   · 切换后 recreate() 让 Activity 重新取资源，values-night 生效
     *
     * 注意：本项目没有引入 appcompat（AppCompatDelegate 用不了），
     * 所以走系统 API —— targetSdk 28 允许这样做。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("DiscouragedApi")
    internal fun applyTheme() {
        // 配色由 values / values-night 两套 @color 提供；
        // 具体用哪套由 attachBaseContext 里的 Configuration.uiMode 决定。
        // 这里不需要手动刷控件颜色 —— 切换后 recreate() 就会重新取资源。
    }

    // ============================================
    // 工具
    // ============================================
    internal fun toast(s: String?) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun checkFolder(f: String): Boolean {
        if (f.isEmpty() || f == getString(R.string.hint_select_world))
        { toast(getString(R.string.toast_select_world)); return false }
        return true
    }
    /**
     * 确保数据库已就绪，然后执行 [task]。
     *
     * ## 为什么要在这里弹选择器
     * 以前没选档时只弹一句「请先点击蓝色按钮选择一个存档！」，
     * 用户得先关掉侧边栏、回主页、点蓝色按钮、选档、再切回来重按。
     *
     * 现在直接弹列表，选完继续原来的动作。
     * 用户明确要求：**每次都弹**，不复用上次的存档 ——
     * 一次点击就到，也不用猜这次会打开哪个。
     */
    /**
     * 地图页空态被点击时调用。
     *
     * 与侧边栏按钮走同一套 [ensureDbLoaded]：弹列表 → 选档 →
     * 加载玩家数据 → 地图页自己发现 folder 变了并自动 openWorld。
     *
     * 这里的「任务」是空的 —— 真正要做的事是让
     * `currentWorldFolder` 有值，MapPageController 的 collector 会接手。
     */
    internal fun pickWorldForMap(onPicked: (() -> Unit)? = null) {
        ensureDbLoaded(Runnable {
            /*
             * 2027-01-02：选完档后通知地图。
             * 如果选中的还是同一个存档，currentWorldFolder 不会变化，
             * 地图页的 collector 收不到通知 —— 以前只靠它，结果从种子
             * 预览切回原存档时地图是一片空态（用户截图）。
             */
            onPicked?.invoke()
        })
    }

    private fun ensureDbLoaded(task: Runnable) {
        if (worldVM.currentWorkingDbPath != null && File(worldVM.currentWorkingDbPath!!).exists()) {
            task.run()
            return
        }

        /*
         * 主页已经选好存档时，**不要再弹选择器**（2026-12-03 修）。
         *
         * 用户反馈：主页明明选了存档，从侧边栏点「联机玩家 / 地图数据」，
         * 还是会跳出一个存档选择框 —— 等于每次都要重选一遍，
         * 而且他刚在主页做的选择被无视了。
         *
         * 这里只判断「主页有没有选档」，不判断「玩家数据开没开」：
         * 后者是 currentWorkingDbPath，它为空才走到这儿；
         * 前者由输入框里的存档名体现。
         */
        val pickedFolder = etWorldName?.text?.toString().orEmpty()
        val noPick = pickedFolder.isEmpty() || pickedFolder == getString(R.string.hint_select_world)
        if (!noPick) {
            /*
             * 已选档 → 直接开库，不再问。
             *
             * ⚠️ 路径必须用**这条存档自己的根目录**。
             * 多开 / 「显示所有」模式下列表混着几个安装的存档，
             * 若按当前路径拼，会打开另一个安装里同名的那份。
             * onShortClick 在选中时已经调过 setCurrentWorldBase，
             * 这里直接沿用即可。
             */
            val f = pickedFolder
            worldVM.openPlayerData(this, f, task)
            return
        }

        // 先登记「选完档要做什么」，再由选择器回调触发。
        // onShortClick 里已经在选中时 setName 并设好 basePath，这里只需开库。
        pendingWorldPick = pick@{ _ ->
            val f = etWorldName?.text?.toString().orEmpty()
            if (f.isEmpty() || f == getString(R.string.hint_select_world)) {
                pendingWorldPick = null
                toast(getString(R.string.toast_select_save_first))
                return@pick
            }
            /*
             * ⚠️ 必须把 task 作为 onSuccess 传进去，而不是自己写
             * `pendingSidebarTask = task` 再调两参数版本。
             *
             * SAF 模式下 openPlayerData 走 loadPlayerDataViaSaf，
             * 它内部会用 onSuccess 覆盖 pendingSidebarTask —— 手写的那份
             * 会被静默丢掉，表现就是「选完档什么都没发生」。
             */
            worldVM.openPlayerData(this, f, task)
        }
        showWorldSelector()
    }

    internal fun showProgressDialog(title: String, message: String) {
        if (progressDialog?.isShowing == true) progressDialog?.dismiss()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_progress, null)
        tvProgressMessage = view.findViewById(R.id.tv_progress_message)
        tvProgressMessage!!.text = message
        progressDialog = FontAlertDialog.DlgBuilder(this).setTitle(title).setView(view).setCancelable(false).create()
        progressDialog?.show()
    }
    private fun updateProgress(msg: String) { runOnUiThread { tvProgressMessage?.text = msg } }
    internal fun dismissProgressDialog() { progressDialog?.dismiss(); progressDialog = null; tvProgressMessage = null }

    private fun createNoMedia() {
        try {
            val b = File(BRIDGE_ROOT); if (!b.exists()) b.mkdirs()
            File(b, ".nomedia").let { if (!it.exists()) it.createNewFile() }
        } catch (_: Exception) {}
    }
    private fun ensureNoMedia(dir: File) {
        try { if (!dir.exists()) dir.mkdirs(); File(dir, ".nomedia").let { if (!it.exists()) it.createNewFile() } }
        catch (_: Exception) {}
    }

    private fun showSlotPickerDialog(info: MapArtViewModel.InventorySlotInfo) {
        val uri = puzzleImageUri ?: run {
            mapVM.clearInventorySlotInfo()
            return
        }

        // 网格化选择（原来是一长串文本列表，看不出空格/满格的空间关系）
        showSlotGrid(
            info = info,
            onPick = { targetSlot ->
                mapVM.clearInventorySlotInfo()
                val slotInfo = info.mainSlots[targetSlot]

                if (slotInfo.isOccupied) {
                    // 已占用的格子：置灰但仍可点，这里做二次确认
                    val label = getString(R.string.label_puzzle_slot, targetSlot)
                    FontAlertDialog.DlgBuilder(this)
                        .setTitle(getString(R.string.title_puzzle_slot_occupied))
                        .setMessage(
                            getString(
                                R.string.msg_puzzle_slot_has_items,
                                label, slotInfo.name, slotInfo.count
                            )
                        )
                        .setPositiveButton(getString(R.string.btn_puzzle_confirm_overwrite)) { _, _ ->
                            // 裁剪模式固定 1x1：只出 1 张地图
                        if (pendingPuzzleCrop != null) {
                            mapVM.generatePuzzleMap(this, uri, puzzleRows, puzzleCols, targetSlot, pendingPuzzleCrop, -1)
                        } else {
                            mapVM.generatePuzzleMap(this, uri, puzzleRows, puzzleCols, targetSlot, null, pendingPuzzlePad)
                        }
                            puzzleImageUri = null
                        }
                        .setNegativeButton(getString(R.string.btn_cancel)) { _, _ ->
                            puzzleImageUri = null
                        }
                        .show()
                } else {
                    // 裁剪模式固定 1x1：只出 1 张地图
                        if (pendingPuzzleCrop != null) {
                            mapVM.generatePuzzleMap(this, uri, puzzleRows, puzzleCols, targetSlot, pendingPuzzleCrop, -1)
                        } else {
                            mapVM.generatePuzzleMap(this, uri, puzzleRows, puzzleCols, targetSlot, null, pendingPuzzlePad)
                        }
                    puzzleImageUri = null
                }
            },
            onCancel = {
                mapVM.clearInventorySlotInfo()
                puzzleImageUri = null
            }
        )
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                toast(getString(R.string.toast_storage_granted))
            } else {
                FontAlertDialog.DlgBuilder(this)
                    .setTitle(getString(R.string.title_permission_denied))
                    .setMessage(getString(R.string.msg_need_storage))
                    .setPositiveButton(getString(R.string.btn_go_settings)) { _, _ ->
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = "package:$packageName".toUri()
                            })
                        } catch (_: Exception) {
                            toast(getString(R.string.toast_open_settings_failed))
                        }
                    }
                    .setNegativeButton(getString(R.string.btn_cancel), null)
                    .show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 如果是 Android 11+ 且之前没权限，用户授予后自动刷新
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            // 权限已授予，可以提示用户
        }
    }

    // ============================================
    // Companion
    // ============================================
    companion object {
        private const val SORT_NAME = 0
        private const val SORT_INSTALLED_DESC = 1
        private const val SORT_INSTALLED_ASC = 2

        const val TYPE_PLAYER = 0; const val TYPE_MAP = 1; const val TYPE_VILLAGE = 2
        /**
         * 默认包名 —— 只是「没选过时的兜底」。
         *
         * 真正的当前包名由 [PackagePrefs.defaultPackage] 决定；
         * 用户可以在「路径 → 按应用选择」里换成共存版/改包版的包名。
         *
         * ⚠️ 凡是需要「当前包名」的地方，都应当走
         *    [PackageResolver.currentPackageName] / [PackagePrefs]，
         *    不要直接读这个常量 —— 否则换包名后仍会指向原版。
         */
        const val DEFAULT_PACKAGE = "com.mojang.minecraftpe"

        /** 标准路径（外部私有目录）：Android/data/<pkg>/files/games/com.mojang/minecraftWorlds */
        val PATH_STANDARD: String
            get() = PackageResolver.externalBase(
                PackagePrefs.defaultPackageForStatic ?: DEFAULT_PACKAGE
            )

        /** 旧版路径：/storage/emulated/0/games/com.mojang/minecraftWorlds（与包名无关） */
        const val PATH_LEGACY = "/storage/emulated/0/games/com.mojang/minecraftWorlds/"

        /**
         * 软件内部路径：Minecraft **自己的私有目录**。
         *
         * ⚠️ 这是 /data/user/0/... —— 应用私有存储，
         *    除了 root，任何应用（含 Shizuku 的 shell 用户）都进不去。
         *    所以这个选项只在「真实 root 可用」时才允许展示。
         */
        val PATH_INTERNAL: String
            get() = PackageResolver.internalBase(
                PackagePrefs.defaultPackageForStatic ?: DEFAULT_PACKAGE
            )

        const val BRIDGE_ROOT = AppDirs.PUBLIC_ROOT + AppDirs.BRIDGE + "/"
        const val LEVEL_DAT_NAME = "level.dat"
        const val REQUEST_STORAGE_PERMISSION = 100
    }
}