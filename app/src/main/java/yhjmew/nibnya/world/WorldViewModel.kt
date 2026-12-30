package yhjmew.nibnya.world

import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.*
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import yhjmew.nibnya.MainActivity
import yhjmew.nibnya.R
import yhjmew.nibnya.db.PlayerDbManager
import yhjmew.nibnya.editor.EditorViewModel
import yhjmew.nibnya.editor.dialogs.*
import yhjmew.nibnya.nbt.BedrockParser
import yhjmew.nibnya.nbt.NbtTranslator
import yhjmew.nibnya.nbt.NbtTranslator.getString
import yhjmew.nibnya.util.AppDirs
import yhjmew.nibnya.util.PrivilegedExec
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.util.AuditLog
import yhjmew.nibnya.util.BackupSettings
import yhjmew.nibnya.util.DraftAutoSaver
import yhjmew.nibnya.util.DraftStore
import yhjmew.nibnya.util.TrashStore

/**
 * 世界/存档/路径/文件 I/O 的 ViewModel
 * 加载完成后通过 editorVM 写入数据
 */
class WorldViewModel : ViewModel(), DraftAutoSaver.Provider {

    /** Activity 创建后注入 */
    var editorVM: EditorViewModel? = null

    // ============================================
    // 数据类
    // ============================================
    data class WorldItem(
        val folderName: String,
        val displayName: String,
        /** level.dat 的最后修改时间（毫秒）；0 = 未知 */
        val lastModified: Long = 0L,
        /**
         * 存档缩略图（世界目录下的 world_icon.jpeg）的绝对路径。
         * 这是游戏退出时保存的「最后一刻」画面，用来帮用户分辨同名存档。
         * null / 文件不存在时列表显示占位图标。
         */
        val iconPath: String? = null,

        /**
         * 这条存档属于哪个根目录（带尾斜杠）。
         *
         * 「显示所有」模式下列表里混着三条路径的存档，
         * 加载/保存都必须用它拼路径 —— 不能用「当前路径」，
         * 否则来自旧版路径的存档会被写到标准路径下，甚至覆盖同名的另一个。
         *
         * 空串 = 老调用方没传，退回 [_currentPath]（兼容单路径模式）。
         */
        val basePath: String = "",

        /** 来源标签（「标准路径」「旧版路径」「内部存储」），列表里用来区分同名存档 */
        val rootLabel: String = "",

        /**
         * 这条存档属于哪个安装（包名）。空串 = 旧版路径 / 未启用多开。
         *
         * 多开模式下列表会把几个安装的存档混在一起显示，
         * 必须能看出「这条是哪个我的世界的」—— 否则用户对着两个
         * 同名 `我的生存世界 (1)` 根本不知道点哪个。
         */
        val ownerPackage: String = "",

        /**
         * 这条是 `.mcworld` 文件而不是目录（2026-12-17）。
         *
         * mcworld 是 zip，不能直接当目录读 —— 打开时先解包到工作目录，
         * 保存时再打包回去。所以要区分它和普通存档文件夹。
         */
        val isMcWorld: Boolean = false,

        /** mcworld 文件的绝对路径（[isMcWorld] 为 true 时才有意义）。 */
        val mcWorldPath: String = "",

        /**
         * 存档完整度（2026-12-22）。
         *
         * 用户原话：
         * 「存档如果只有 level.dat 没有 db 的文件夹，那就只能修改世界」
         * 「存档如果只有 db 没有 level.dat 的文件，那就只能修改除世界其他的东西」
         * 「可以正常被识别到，但是得在选择存档的时候标记出来，
         *  直接放在文件夹名称的后面」。
         *
         * 以前这类残缺存档**直接不进列表**（scanWorlds 里要求两者都存在），
         * 用户只能看到「这里什么都没有」。现在放进来并标清楚它能做什么。
         */
        val kind: WorldKind = WorldKind.COMPLETE,

        /**
         * 存档版本号（如 "1.21.70"）；读不到时为空串。
         *
         * 来源是 level.dat 的 **MinimumCompatibleClientVersion**
         * （int 数组 [major, minor, patch, build, revision]）——
         * 与 BedrockMap 的 level_dat.cpp 一致，取前三位显示。
         * 没有 level.dat（只有 db）时当然也读不到，显示为空。
         */
        val version: String = ""
    )

    /** 存档完整度。 */
    enum class WorldKind {
        /** level.dat + db 都在，什么都能改。 */
        COMPLETE,

        /** 只有 level.dat，没有 db —— 只能改世界设定，不能改方块/实体/玩家。 */
        LEVEL_ONLY,

        /** 只有 db，没有 level.dat —— 只能改区块数据，不能改世界设定。 */
        DB_ONLY,
    }

    data class CacheItem(
        val file: File,
        val name: String,
        val isDirectory: Boolean
    )

    data class BackupItem(
        val file: File,
        val name: String,
        /** 展示用时间（从文件名解析，格式 yyyy-MM-dd HH:mm:ss） */
        val time: String,
        val isDirectory: Boolean,
        /** 备份类型：level_ = 世界数据，db_ = 玩家数据 */
        val isPlayerData: Boolean = false,
        /** 从文件名解析出的时间戳（毫秒）；0 = 解析失败 */
        val timestamp: Long = 0L
    )

    // ============================================
    // 状态
    // ============================================
    data class ScanResult(val worlds: List<WorldItem>, val error: String? = null)

    private val _scanResultChannel = Channel<ScanResult>(Channel.BUFFERED)
    val scanResultChannel = _scanResultChannel

    private val _offerCreateKey = MutableStateFlow<String?>(null)
    val offerCreateKey: StateFlow<String?> = _offerCreateKey.asStateFlow()

    fun clearOfferCreateKey() { _offerCreateKey.value = null }

    /**
     * 初始路径：若用户设过默认包名，直接用它的路径；
     * 否则回退到原版包名的标准路径。
     *
     * 这里不能用 MainActivity.PATH_STANDARD 直接算 —— 它在 ViewModel
     * 构造时还没 attach（偏好缓存为空），所以先留空，由 [restorePath] 填。
     */
    private val _currentPath = MutableStateFlow(MainActivity.PATH_STANDARD)
    val currentPath: StateFlow<String> = _currentPath.asStateFlow()

    /**
     * 启动时路径被自动校正过（原路径在当前模式下读不了）时，这里带着新路径。
     * UI 观察它并提示用户一句，别默默换掉。
     */
    private val _pathCorrected = MutableStateFlow<String?>(null)
    val pathCorrected: StateFlow<String?> = _pathCorrected.asStateFlow()
    fun consumePathCorrected() { _pathCorrected.value = null }
    var pendingSidebarTask: Runnable? = null

    private var useMultiThread = true

    fun setUseMultiThread(use: Boolean) {
        useMultiThread = use
    }

    /**
     * 并发线程数设置：0 = 自动（按文件规模自适应），>0 = 用户指定
     */
    private var ioThreadCount = 0

    fun setIoThreadCount(n: Int) {
        ioThreadCount = if (n < 0) 0 else n
    }

    /**
     * 自动模式下的自适应线程数：
     * 文件多且大 -> 多线程；文件少或小 -> 少线程（避免线程切换开销）。
     */
    private fun autoThreadCount(totalBytes: Long, fileCount: Int): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        return when {
            // 太小：不值得并行
            totalBytes < 256 * 1024 || fileCount < 4 -> 1
            // 小规模：轻度并行
            totalBytes < 4L * 1024 * 1024 -> min(2, cores)
            // 中等：核心数
            totalBytes < 64L * 1024 * 1024 -> min(cores, 4)
            // 大存档：I/O 密集，线程数可略高于核心数
            else -> min(cores + 1, 8)
        }
    }

    /**
     * 解析最终使用的线程数。
     * @return 1 表示走单线程
     */
    private fun resolveThreadCount(totalBytes: Long, fileCount: Int): Int {
        if (!useMultiThread) return 1
        if (ioThreadCount > 0) return ioThreadCount
        return autoThreadCount(totalBytes, fileCount)
    }

    /** 递归统计目录总字节数与文件数（用于智能判断是否值得并行） */
    private fun measureTree(dir: File): Pair<Long, Int> {
        var bytes = 0L
        var count = 0
        try {
            dir.walkTopDown().forEach { f ->
                if (f.isFile) {
                    bytes += f.length()
                    count++
                }
            }
        } catch (_: Exception) {}
        return Pair(bytes, count)
    }

    private val _worldList = MutableStateFlow<List<WorldItem>>(emptyList())
    val worldList: StateFlow<List<WorldItem>> = _worldList.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadingMessage = MutableStateFlow("")
    val loadingMessage: StateFlow<String> = _loadingMessage.asStateFlow()

    private val _progressMessage = MutableStateFlow("")
    val progressMessage: StateFlow<String> = _progressMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _currentWorldFolder = MutableStateFlow<String?>(null)
    val currentWorldFolder: StateFlow<String?> = _currentWorldFolder.asStateFlow()

    /**
     * 「用户又点了一次同一个世界」（2026-12-18）。
     *
     * ## 为什么单独要一个信号
     * 用户原话：「我重新点击了当前的世界，已经被再次拉取，从游戏里拿的
     * 新的世界存档，但是地图却不会随着用户所选择的地图重新刷新」。
     *
     * 根子在 `_currentWorldFolder` 是 StateFlow：重复赋同一个值
     * **不会发射**，`distinctUntilChanged` 语义下地图页收不到任何事件。
     * 从主页「重新点一次世界」走的恰好就是这条路。
     *
     * 这里用一个自增计数：每次用户明确要求重新读这个世界就 +1。
     * 地图页 collect 它 → 重开会话（重抄 db、重算哈希、重挂瓦片）。
     *
     * 只记录「次数」，不记录内容 —— 消费方只需要知道「又该刷新了」。
     */
    private val _worldReloadTick = MutableStateFlow(0)
    val worldReloadTick: StateFlow<Int> = _worldReloadTick.asStateFlow()

    /** 让地图页知道「这个世界的磁盘内容变了，该重来一遍」。 */
    fun notifyWorldReloaded() {
        _worldReloadTick.value = _worldReloadTick.value + 1
    }

    /**
     * 当前打开的存档属于哪个根目录。
     *
     * 「显示所有」模式下用户可能从旧版路径打开存档，
     * 之后所有读写都必须回到那个根目录 —— 不能跟着「当前路径」走。
     * 空串 = 沿用 [_currentPath]。
     */
    private val _currentWorldBase = MutableStateFlow("")

    private val _worldNameForTitle = MutableStateFlow<String?>(null)
    val worldNameForTitle: StateFlow<String?> = _worldNameForTitle.asStateFlow()

    private val _worldSeedForDisplay = MutableStateFlow<String?>(null)
    val worldSeedForDisplay: StateFlow<String?> = _worldSeedForDisplay.asStateFlow()

    private val _cacheList = MutableStateFlow<List<CacheItem>>(emptyList())
    val cacheList: StateFlow<List<CacheItem>> = _cacheList.asStateFlow()

    /**
     * 备份列表。
     * ⚠️ 除了本该有的 [backupList]（供 UI 取值），这里额外用一个 **Channel** 做「扫描完成」的事件通知。
     *
     * 为什么不能只用 StateFlow：`_backupList.value = parsed` 在**内容与上次相同**时不会发射
     * （`StateFlow` 用 `equals` 去重），于是 `backupList.drop(1).collect { ... }` 永远等不到事件，
     * 表现就是「点恢复备份没任何反应」。而扫同一存档两次得到的结果本来就是相等的。
     */
    private val _backupList = MutableStateFlow<List<BackupItem>>(emptyList())
    val backupList: StateFlow<List<BackupItem>> = _backupList.asStateFlow()

    private val _backupScanDone = Channel<List<BackupItem>>(Channel.BUFFERED)
    val backupScanDone = _backupScanDone

    /** 当前备份列表所属存档的世界名（读不到时为 null，UI 回退显示文件夹名） */
    private val _backupWorldName = MutableStateFlow<String?>(null)
    val backupWorldName: StateFlow<String?> = _backupWorldName.asStateFlow()

    /** 草稿箱当前筛选的存档名（null = 全部） */
    private val _draftFilterFolder = MutableStateFlow<String?>(null)
    val draftFilterFolder: StateFlow<String?> = _draftFilterFolder.asStateFlow()
    fun setDraftFilterFolder(folder: String?) { _draftFilterFolder.value = folder }

    fun clearToast() { _toastMessage.value = null }
    fun clearError() { _errorMessage.value = null }

    // ============================================
    // 工作目录
    // ============================================
    var currentWorkingDbPath: String? = null
    var currentWorkingFileOrDir: String? = null
    var lastLoadedWorldFolder: String? = null
    var safTreeUri: android.net.Uri? = null

    private fun baseDir(context: Context): File {
        val p = _currentPath.value
        // 受限路径（外部 Android/data）与「软件内部」（/data/user/0/常驻私有目录）
        // 都不适合把工作副本放在公共 Download —— 前者是权限问题，
        // 后者是路径本身就在 /data，放公共目录会跨分区，rename 不再原子。
        val restricted = p.contains("Android/data") || p.startsWith("/data/")
        return if (restricted) {
            context.getExternalFilesDir(null)!!
        } else {
            val publicDir = AppDirs.publicRoot()
            if (!publicDir.exists()) publicDir.mkdirs()
            publicDir
        }
    }


    fun worksDir(context: Context): File {
        val w = File(baseDir(context), "Works")
        if (!w.exists()) w.mkdirs()
        return w
    }

    fun backupsDir(context: Context): File {
        val b = File(baseDir(context), "Backups")
        if (!b.exists()) b.mkdirs()
        return b
    }

    // ============================================
    // 路径管理
    // ============================================
    fun switchPath(newPath: String) {
        // 所有路径变更都从这里走 —— 校正必须在这层做，
        // 只在校正 restorePath 一个入口是不够的：之后任何一次
        // switchPath(内部路径) 都会把坏路径重新塞回来。
        _currentPath.value = normalizePathForAccess(newPath)
        // 用户主动换了根目录：之前那条存档的来源记录已经失效，
        // 留着会让下一次保存往旧位置写。
        clearCurrentWorldBase()
    }

    /**
     * issue #6：启动时恢复上次使用的路径（由 MainActivity 从 prefs 读出后注入）
     */
    fun restorePath(savedPath: String?) {
        if (!savedPath.isNullOrBlank()) {
            // 上次可能停在「软件内部」路径（/data/user/0/...），
            // 但那个目录只有 root 能进。无 root 时换成本包名的外部路径，
            // 否则会一直"恢复到一个读不了的路径"，扫描永远为空。
            val usable = normalizePathForAccess(savedPath)
            _currentPath.value = usable
            AppLogger.info("Path", R.string.log_path_restored, usable)
            // 被换掉了就要让用户知道，否则他会以为路径没变、只是"又坏了"
            if (usable != savedPath) _pathCorrected.value = usable
        }
    }

    // ============================================
    // 路径可写性判断（issue #6）
    // ============================================

    /**
     * 把「当前模式下根本读不了」的路径，换成本包名的等价格式。
     *
     * 为什么需要
     * ----------
     * /data/user/0/<pkg>/games/com.mojang/minecraftWorlds 是应用的**私有目录**，
     * 只有 uid=0 能进。Shizuku 以 shell（uid 2000）身份运行，永远读不了 ——
     * 这不是授权问题，是内核 DAC 直接挡下的，任何权限声明都绕不过。
     *
     * 实际故障：用户早先选过「软件内部」，那个路径被存进 last_path，
     * 之后每次启动都恢复它。于是：
     *   · 「按应用选择」能列出应用（走 Android/data，Shizuku 读得了）
     *   · 但扫描存档时用内部路径 → 永远为空 → "未找到保存内容"
     * 而界面上还显示"ROOT 不可用"，用户根本猜不到是路径本身选错了。
     *
     * 对应的外部路径是同一份数据的另一个入口：
     *   /storage/emulated/0/Android/data/<pkg>/files/games/com.mojang/minecraftWorlds
     * 两者的 games/com.mojang/minecraftWorlds 之下内容相同，换过去即可用。
     *
     * @return 校正后的路径；不需要校正时返回原值
     */
    fun normalizePathForAccess(path: String): String {
        /*
         * 只看「root 能不能用」，不看**当前模式是什么**（2026-12-17 修）。
         *
         * 原来的条件是 `mode == ROOT && detectRoot()` —— 两个都要满足。
         * 但模式是用户/自动选的，root 是设备事实，两者不等价：
         *   · 用户把模式选成「Shizuku」而设备其实有 root → 这里仍然
         *     把 /data/user/0/... 改写成 Android/data/...
         *   · 启动时 resolveMode 走了 shizuku 分支，模式就成了 SHIZUKU
         *
         * 用户原话：「如果在检测的时候真有 root，那么就应该允许去读，
         * 而不是有 root 了还不让读」。所以改成：root 实测可用就原样返回。
         *
         * ⚠️ 顺带修了一个隐患：原来 appContext 为 null 时直接 `return path`，
         *    等于「没上下文就不校正」。现在拿不到 context 时同样返回原值，
         *    但会在日志里留一句，免得以后再排查半天。
         */
        val ctx = appContext
        if (ctx != null && PrivilegedExec.detectRoot(ctx)) {
            return path
        }
        if (ctx == null) {
            AppLogger.warn("Path", "normalizePathForAccess: 没有 context，无法判断 root")
        }

        /*
         * 再加一道实测（2026-12-17）：detectRoot 判定的是「su -c id 能不能跑」，
         * 但有些 root 管理器（Magisk 的授权弹窗）在启动瞬间还没放行，
         * 于是 detectRoot 返回 false，尽管这条路径其实读得到。
         *
         * 这里用真的 test -d 试一次：能看见目录就不改写。判据是「实测可读」，
         * 而不是「检测器说能不能」 —— 用户原话就是要这个。
         */
        if (path.startsWith("/data/")) {
            try {
                val probe = execProbeReadOnly("test -d \"$path\" && echo Y")
                if (probe?.contains("Y") == true) return path
            } catch (_: Throwable) {
            }
        }

        val marker = "/data/user/0/"
        if (!path.startsWith(marker)) return path

        val rest = path.removePrefix(marker)
        val pkg = rest.substringBefore('/')
        if (pkg.isBlank()) return path

        // 只认「存档根目录」这一种形态，其它 /data 路径不做猜测
        if (!rest.contains("/games/com.mojang/minecraftWorlds")) return path

        val ext = PackageResolver.externalBase(pkg)
        if (ext != path) {
            AppLogger.info("Path", "内部路径在无 root 时不可读，改用外部路径: $ext")
        }
        return ext
    }

    /**
     * 该路径是否走 Android/data 受限目录（Android 11+ 需要 Shizuku 或 MANAGE_EXTERNAL_STORAGE）
     */
    fun isRestrictedPath(path: String = _currentPath.value): Boolean {
        // /data/... 是应用私有目录，连 shell 都进不去，唯一出路是 root
        return path.contains("Android/data") || path.contains("Android/obb") ||
            path.startsWith("/data/")
    }


    /**
     * 实际探测目标目录是否可直接写入（不靠猜测）。
     * 通过创建并删除一个临时文件来判断，比 canWrite() 可靠。
     */
    fun canWriteDirectly(targetDir: File): Boolean {
        return try {
            if (!targetDir.exists()) {
                // 不存在则尝试创建
                if (!targetDir.mkdirs()) return false
            }
            if (!targetDir.isDirectory) return false
            val probe = File(targetDir, ".nbt_write_test_${System.currentTimeMillis()}")
            val ok = probe.createNewFile()
            if (ok) probe.delete()
            ok
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 从路径里推断「这个目录属于哪个应用包名」。
     *
     * 支持两种形式：
     *   /data/user/0/<pkg>/...                        （应用私有目录）
     *   /storage/emulated/0/Android/data/<pkg>/...    （外部私有目录）
     *
     * 找不到就返回 null —— 比如 Download 下的普通目录，不属于任何 app。
     *
     * ⚠️ 不能写死 com.mojang.minecraftpe：
     *    用户可能装共存版（不同包名），也可能自定义路径指向别的 app。
     */
    private fun packageNameFromPath(path: String): String? {
        val p = path.trim()
        val markerA = "/data/user/"
        val markerB = "/Android/data/"
        for ((marker, skip) in listOf(markerA to 1, markerB to 1)) {
            val idx = p.indexOf(marker)
            if (idx < 0) continue
            val rest = p.substring(idx + marker.length)
            val parts = rest.split("/")
            // /data/user/0/<pkg>/...  -> 第一段是 user id，第二段才是包名
            val pkg = if (marker == markerA) parts.getOrNull(skip)
                      else parts.getOrNull(0)
            if (!pkg.isNullOrBlank()) return pkg
        }
        return null
    }

    /**
     * 自动修复存档归属。
     *
     * 为什么需要：历史版本用 root 写回时留下了 root:root 的 db 目录，
     * 那些存档游戏打不开（owner 不对 + 权限 750 让 other 进不去目录）。
     * 用户手上已经有这种坏档，光修「以后不再写坏」是不够的。
     *
     * 判定标准：目录/文件的 uid 必须是该 app 的 uid；不是就改回来。
     * 只在 root 模式下做，且失败不阻断（只是打日志）。
     */
    fun repairWorldOwnership(path: String) {
        if (PrivilegedExec.mode() != PrivilegedExec.Mode.ROOT) return
        if (!canReadRestrictedDirs()) return
        try {
            val pkg = packageNameFromPath(path) ?: return
            val appOwner = statOwner("/data/user/0/$pkg")
            if (!appOwner.contains(":")) return
            val uid = appOwner.substringBefore(":")
            val gid = appOwner.substringAfter(":")
            if (uid == "0") return          // 拿不到真实 uid，别乱改

            // 只看最外层：正常时它已经是 app 的 uid，不用遍历整个目录
            val cur = statOwner(path)
            if (cur == "$uid:$gid") return

            AppLogger.warn("Repair", "存档归属异常 $cur -> $uid:$gid  path=$path")
            runShizukuCmd(arrayOf("sh", "-c",
                "chown -R \"$uid:$gid\" \"$path\"")).waitFor()
            runShizukuCmd(arrayOf("sh", "-c",
                "find \"$path\" -type d -exec chmod 770 {} +")).waitFor()
            runShizukuCmd(arrayOf("sh", "-c",
                "find \"$path\" -type f -exec chmod 660 {} +")).waitFor()
            AppLogger.info("Repair", "存档归属已修复: $path")
        } catch (_: Throwable) {
        }
    }

    /** 用提权方式读取路径的 owner:group（形如 "10460:10460"）；失败返回空串 */
    private fun statOwner(path: String): String = try {
        if (!canReadRestrictedDirs()) ""
        else {
            val p = runShizukuCmd(
                arrayOf("sh", "-c", "stat -c %u:%g \"$path\" 2>/dev/null")
            )
            val s = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            s
        }
    } catch (_: Exception) {
        ""
    }

    /**
     * 用提权方式判断「这个路径存在吗」。
     *
     * 为什么需要：/data/user/0/... 只有 root 看得见，
     * File.exists() 会恒为 false，导致「存档明明在却提示找不到」。
     */
    fun dirExists(path: String): Boolean {
        if (!canReadRestrictedDirs()) return false
        return try {
            runShizukuCmd(arrayOf("sh", "-c", "test -d \"$path\"")).waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    /** 同 [dirExists]，但判断的是文件 */
    fun fileExists(path: String): Boolean {
        if (!canReadRestrictedDirs()) return false
        return try {
            runShizukuCmd(arrayOf("sh", "-c", "test -f \"$path\"")).waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 用 Shizuku 真实探测「能否往这个目录写」。
     *
     * 为什么要实测而不是只看 canReadRestrictedDirs()：
     *  · 小米 HyperOS / MIUI 上，「USB 调试（安全设置）」没开时，
     *    Shizuku 会显示「已连接」，但 shell 命令实际被降权 ——
     *    表现就是 cp 一直失败、却看不出原因。
     *  · MediaProvider 是 Mainline 模块，策略可能随 Play 系统更新变化。
     *
     * @return true = 可写；false = 不可写（调用方应改用 SAF 或提示用户）
     */
    fun canShizukuWrite(targetDir: File): Boolean {
        if (!checkShizukuAvailable()) return false
        return try {
            if (!targetDir.exists()) {
                val mk = runShizukuCmd(arrayOf("sh", "-c", "mkdir -p '${targetDir.absolutePath}'"))
                if (mk.waitFor() != 0) return false
            }
            val probe = File(targetDir, ".nibnya_write_probe")
            // ⚠️ 重定向符号后必须是完整的「带引号路径」，
            //    写成 > '路径' 会被 shell 当成字面文件名的一部分。
            val p = runShizukuCmd(
                arrayOf("sh", "-c", "echo ok > \"${probe.absolutePath}\" && rm -f \"${probe.absolutePath}\"")
            )

            p.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 判断保存目标是否需要 Shizuku（受限路径 且 无法直接写）
     */
    fun needsShizukuFor(targetPath: String): Boolean {
        val dir = File(targetPath).let { if (it.isDirectory) it else it.parentFile }
        if (dir == null) return false
        return !canWriteDirectly(dir)
    }

    fun setSafPath(uri: android.net.Uri) {
        safTreeUri = uri
        _currentPath.value = "$uri/"
    }

    // ============================================
    // 扫描存档
    // ============================================
    /**
     * 扫描**所有**已知根目录：标准路径 + 旧版路径 + 内部存储（需要 root）。
     *
     * 为什么不能直接调 [scanWorlds] 三次：
     * 它会把结果写进同一个 `_worldList`，后一次覆盖前一次。这里逐条扫、
     * 逐条记下各自的 [WorldItem.basePath]，最后合并排序。
     *
     * 同名存档会各出一条 —— 文件夹名相同但在不同根下，是两份不同的数据，
     * 合并掉任意一份都等于隐藏用户的存档。列表靠 [WorldItem.rootLabel] 区分。
     *
     * @param includeInternal 是否包含 /data/user/0/<pkg> 下的内部存储（仅 root）
     */
    /**
     * 多开时用的来源标签。
     *
     * ## 为什么只用应用名
     * 2026-12-03 起列表里**每一行都有完整包名**（`tv_world_pkg`），
     * 所以标签不必再重复写一段包名 ——
     * 之前拼成「Minecraft (minecr)」既啰嗦，minecr 还是截断出来的
     * 半截单词，看着像乱码。下面那行 com.mojang.minecraftpe 才是
     * 真正的判据。
     *
     * 显示名拿不到时返回空串：调用方会让整条标签隐藏，
     * 而不是显示一个假的/截断的名字。
     */
    private fun appLabelOf(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        ""
    }

    fun scanAllWorlds(context: Context, includeInternal: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.status_scanning_all)
            try {
                val roots = mutableListOf<Triple<String, String, String>>()
                // 三元组：根路径 / 标签 / 所属包名
                //
                // 顺序即优先级：默认安装 > 其余勾选的安装 > 旧版路径 > 内部
                // （仅影响展示顺序，不影响去重 —— 不去重）
                //
                // 「默认安装」用**当前包名**，不是写死的原版包名 ——
                // 用户切到共存版之后，这里必须跟着变。
                val pkg = PackagePrefs.defaultPackage(context)
                    ?: PackageResolver.currentPackageName(_currentPath.value)
                    ?: MainActivity.DEFAULT_PACKAGE

                /*
                 * 多开（2026-12-02）：把用户勾选的每个安装都作为一根。
                 *
                 * 用户勾了几个就列几个；没勾过时 = 只有默认那一个，
                 * 行为和以前完全一致。
                 *
                 * ⚠️ 每个包名单独一根，**不能**把路径合并 ——
                 * 它们指向不同的 Android/data 目录，合并会让
                 * 「这条存档属于哪个安装」彻底丢失。
                 */
                val activePkgs = PackagePrefs.activePackages(context).ifEmpty { listOf(pkg) }
                val multi = activePkgs.size > 1
                activePkgs.forEachIndexed { index, p ->
                    /*
                     * 多开时的标签只用**应用名**（2026-12-03）。
                     *
                     * 之前这里是「显示名 (包名尾段)」，结果列表里出现
                     * 「Minecraft (minecr)」—— 括号里那截是截断出来的
                     * 半截单词，既难看也不起作用，因为每行下面已经有
                     * 完整包名了。
                     *
                     * 现在只给应用名；包名交给 WorldItem.ownerPackage，
                     * 由列表第三行显示。单安装时仍是原来的「标准」。
                     */
                    val label = if (multi) {
                        appLabelOf(context, p)
                    } else {
                        getString(R.string.path_standard_short)
                    }
                    roots.add(Triple(PackageResolver.externalBase(p), label, p))
                    /*
                     * 非默认的安装也顺手看一眼内部存储：
                     * 有些共存版只写了 /data/user/0 那份。
                     * 只在 includeInternal（有 root）时才加，否则纯属噪音。
                     */
                    if (includeInternal) {
                        roots.add(
                            Triple(
                                PackageResolver.internalBase(p),
                                // 多开时标签形如「Minecraft (pe) · 内部」，
                                // 单安装时仍是原有的「内部」
                                if (multi) appLabelOf(context, p) + getString(R.string.path_internal_suffix)
                                else getString(R.string.path_internal_short),
                                p,
                            )
                        )
                    }
                }
                // 旧版路径不属于任何安装
                roots.add(Triple(MainActivity.PATH_LEGACY, getString(R.string.path_legacy_short), ""))

                /*
                 * 自定义路径（2026-12-17）。
                 *
                 * 用户可以在「世界扫描目录」里加任意多个根目录 ——
                 * 共存版、网易版、自己导出的存档目录……
                 * 「显示所有」时一并扫，不用每次切过去再看。
                 */
                CustomPaths.list(context).forEach { p ->
                    roots.add(Triple(p, getString(R.string.path_custom_short), ""))
                }

                val merged = mutableListOf<WorldItem>()
                for ((root, label, ownerPkg) in roots) {
                    // 根目录不存在就跳过，别让一次失败拖垮整个列表
                    val exists = try {
                        File(root).let { it.exists() && it.canRead() }
                    } catch (_: Exception) { false }
                    val rootUsable = exists || canReadRestrictedDirs()
                    if (!rootUsable) continue

                    val names = listWorldFolders(root)
                    for (name in names) {
                        val fullPath = if (root.endsWith("/")) "$root$name/" else "$root/$name/"
                        if (!looksLikeWorld(fullPath)) continue
                        val realName = getWorldRealName(context, name, root) ?: "Unknown"
                        /*
                         * 这里也要判完整度、读版本（2026-12-22）。
                         * 否则「显示所有」模式下这两项永远是默认值，
                         * 残缺存档没有标记、版本号一列全空。
                         */
                        val rootSlash = if (root.endsWith("/")) root else "$root/"
                        val worldDir = File(fullPath)
                        val kind = detectKind(worldDir, rootSlash, name) ?: continue
                        val version = if (kind != WorldKind.DB_ONLY) readWorldVersion(worldDir) else ""

                        merged.add(
                            WorldItem(
                                folderName = name,
                                displayName = realName,
                                lastModified = levelDatTime(worldDir),
                                iconPath = worldIconPath(worldDir),
                                basePath = rootSlash,
                                rootLabel = label,
                                ownerPackage = ownerPkg.orEmpty(),
                                kind = kind,
                                version = version,
                            )
                        )
                    }

                    // .mcworld 文件（2026-12-17）也一并列出
                    val rootDir = File(root)
                    if (rootDir.exists() && rootDir.canRead()) {
                        merged.addAll(collectMcWorldsFrom(context, rootDir, root, label))
                    }
                }

                // 和单路径扫描一致：最近玩过的排前面
                merged.sortByDescending { it.lastModified }
                _worldList.value = merged
                _scanResultChannel.trySend(ScanResult(merged))
            } catch (e: Exception) {
                AppLogger.error("ScanAllWorlds", "Scan failed", e)
                _errorMessage.value = e.toString()
                _scanResultChannel.trySend(ScanResult(emptyList(), e.toString()))
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * 扫描一个根目录下的 `.mcworld` 文件（2026-12-17）。
     *
     * 不递归：mcworld 不会套在别的目录里。不读里面的 levelname.txt
     * —— 那是压缩包，读名字要解压一遍（可能几百 MB），代价太大。
     * 显示名直接用文件名（用户自己起的）。
     */
    private fun collectMcWorldsFrom(
        context: Context,
        dir: File,
        rootPath: String,
        label: String,
    ): List<WorldItem> {
        val out = ArrayList<WorldItem>()
        try {
            for (f in yhjmew.nibnya.util.McWorldFiles.listIn(dir)) {
                out.add(
                    WorldItem(
                        folderName = f.nameWithoutExtension,
                        displayName = f.nameWithoutExtension,
                        lastModified = f.lastModified(),
                        basePath = if (rootPath.endsWith("/")) rootPath else "$rootPath/",
                        rootLabel = label,
                        isMcWorld = true,
                        mcWorldPath = f.absolutePath,
                    )
                )
            }
        } catch (e: Throwable) {
            AppLogger.warn("ScanWorlds", "扫描 mcworld 失败：${e.message}")
        }
        return out
    }

    /**
     * 当前打开的存档对应的 .mcworld 源文件（2026-12-17）。
     *
     * 非 null 表示「这条存档是从 mcworld 解包出来的」。保存时要把
     * 它重新打包写回这个文件，而不是写回一个不存在的世界目录 ——
     * 否则用户的改动会丢在 Works 里。
     */
    private val _openedMcWorld = MutableStateFlow<String?>(null)
    val openedMcWorld: StateFlow<String?> = _openedMcWorld.asStateFlow()

    /** mcworld 解包出来的工作目录。 */
    private val _openedMcWorldWork = MutableStateFlow<String?>(null)
    val openedMcWorldWork: StateFlow<String?> = _openedMcWorldWork.asStateFlow()

    fun clearOpenedMcWorld() {
        _openedMcWorld.value = null
        _openedMcWorldWork.value = null
    }

    /**
     * 打开一个 `.mcworld` 文件用于编辑（2026-12-17）。
     *
     * ```
     * 解包 .mcworld → Works/mcworld_<名字哈希>/
     *   → 当作一个普通存档目录打开（openLevelDat）
     *   → 保存时再打包回原来的 .mcworld
     * ```
     *
     * 为什么解包到 Works：后面所有编辑链路（level.dat 解析、db 读写、
     * 备份）都假设「一个世界是一个目录」。改成读 zip 要改整条链；
     * 解包一次换整套功能直接可用，代价很小。
     */
    fun openMcWorld(
        context: Context,
        mcworldPath: String,
        onReady: ((folder: String, ok: Boolean) -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val src = File(mcworldPath)
            if (!src.exists() || !src.isFile) {
                withContext(Dispatchers.Main) { onReady?.invoke("", false) }
                return@launch
            }

            val baseName = src.nameWithoutExtension
            val hash = baseName.hashCode().toUInt().toString(16)
            val work = File(worksDir(context), "mcworld_$hash")

            try {
                if (work.exists()) work.deleteRecursively()
                work.mkdirs()
            } catch (_: Throwable) {
            }

            val n = try {
                yhjmew.nibnya.util.McWorldFiles.unpack(src, work)
            } catch (e: Throwable) {
                AppLogger.warn("McWorld", "解包异常：${e.message}")
                0
            }

            val ok = n > 0 && File(work, "level.dat").exists()
            if (ok) {
                /*
                 * 把「当前存档根目录」指向 work 的父目录，folderName 用 work.name
                 * —— resolveWorldPath(work.name) 拼出来就是 work 自己。
                 */
                _currentWorldBase.value =
                    work.parentFile?.absolutePath?.let { "$it/" } ?: ""
                _openedMcWorld.value = src.absolutePath
                _openedMcWorldWork.value = work.absolutePath
            }

            withContext(Dispatchers.Main) { onReady?.invoke(work.name, ok) }
        }
    }

    /** 把当前 mcworld 的工作目录打包回源文件（保存成功后调用）。 */
    fun repackMcWorld(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        val src = _openedMcWorld.value
        val work = _openedMcWorldWork.value
        if (src == null || work == null) {
            onDone?.invoke(true)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                yhjmew.nibnya.util.McWorldFiles.pack(File(work), File(src))
            } catch (e: Throwable) {
                AppLogger.warn("McWorld", "打包回写失败：${e.message}")
                false
            }
            withContext(Dispatchers.Main) { onDone?.invoke(ok) }
        }
    }

    /**
     * 判断某个存档根目录下**是否真的有存档**（给「按应用选择」用）。
     *
     * 为什么不能用 File API：Android 11+ 对 Android/data 下的路径，
     * 即使有 MANAGE_EXTERNAL_STORAGE，File.exists() 也恒为 false。
     * 所以这里优先走提权，提权不可用才退回 File API。
     */
    fun hasWorldsUnder(base: String): Boolean {
        // 先试 File API（公共目录 / 老系统能直接看到）
        try {
            val dir = File(base)
            if (dir.exists() && dir.isDirectory) {
                if (dir.listFiles()?.any { File(it, "level.dat").exists() } == true) return true
            }
        } catch (_: Exception) {}

        /*
         * 不写死「必须先 checkShizukuAvailable」—— 那是按模式判断，
         * 模式是 ROOT 而 su 失败时会把可用的 Shizuku 一起否定掉。
         *
         * ⚠️ 通配符不能包在引号里（2026-12-17 修）。
         * 原写法 `ls -d "<base>*"` 里的 * 被双引号锁住，shell 不会展开它，
         * 于是这一步永远返回空 —— 结果就是「在其他位置找到了存档」永远
         * 只给出「显示所有」那一条（截图 2），真正有存档的路径反而没出现。
         * 改用 find 按目录实查，不依赖通配符展开。
         */
        val out = execProbeReadOnly(
            "find \"$base\" -maxdepth 2 -name level.dat 2>/dev/null | head -n 1"
        )
        return out != null && out.trim().isNotEmpty()
    }

    /**
     * 「现在到底有没有一条能读受限目录的通道」——
     * **全应用只准用这一个判断**。
     *
     * 为什么必须统一
     * --------------
     * 以前各地各写一套：
     *   · checkShizukuAvailable() 按**当前模式**判断
     *     （模式=ROOT 时 su 一失败就返回 false，哪怕 Shizuku 好好的）
     *   · canProbeWithPrivilege() 又单独看 Shizuku
     * 结果同一个问题有两个相反答案：
     *   "按应用选择"认为能读 → 列出应用；
     *   真正去扫存档时却认为不能读 → 返回空。
     *
     * 这个函数把三条通道都探一遍，任一可用即为 true，并缓存结果。
     */
    @Volatile
    private var privilegeProbeCache: Boolean? = null

    fun canReadRestrictedDirs(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) privilegeProbeCache?.let { return it }
        val ok = canProbeWithPrivilege()
        privilegeProbeCache = ok
        return ok
    }

    /**
     * 执行一条**只读**探测命令，返回 stdout；三条通道都拿不到东西才返回 null。
     *
     * ⚠️ 只有拿到非空输出才算成功。
     *
     * 之前写成「命令跑完就 return out」，即使 out 是空字符串。
     * 实际后果：Shizuku 进程能启动，但 shell 用户被 SELinux 挡住读
     * Android/data，stdout 为空、退出码非 0 —— 于是第 ① 条"成功"
     * 返回了空串，后两条根本不会执行，上层看到的就是"没有存档"，
     * 用户看到的是"未找到保存内容"。
     *
     * 现在：空输出 = 这条通道没给出答案，继续试下一条。
     */
    /**
     * 用**当前模式**优先的方式读一条命令的输出（2026-12-22 重写）。
     *
     * ## 之前的实现有个致命缺陷
     * 第一条通道是「if (checkShizukuAvailable())」，**完全没看 ROOT 模式**。
     * 用户明明选了 ROOT、也确实是 root 设备，却因为 Shizuku 不可用
     * 直接跳到第二条「强制 Shizuku」—— 又一次失败，然后才轮到 su。
     *
     * 日志里那串 `通道 shizuku 失败: null` 就是这么来的：
     * 每个存档都要白跑两遍 Shizuku 才轮到 root。
     *
     * ## 现在
     * 先看 [PrivilegedExec.mode]，按用户实际选的模式走：
     *   ROOT    → 直接 su，失败才试 Shizuku
     *   SHIZUKU → 直接 Shizuku，失败才试 su
     *   NORMAL  → 两条都试（NORMAL 模式下本来就没有提权，属于兜底）
     *
     * 这样 ROOT 用户第一次就能命中，不再有那串无用日志，
     * 扫描十几个存档也快得多。
     */
    fun execProbeReadOnly(shell: String): String? {
        val ctx = appContext

        fun tryRoot(): String? = try {
            readAll(Runtime.getRuntime().exec(arrayOf("su", "-c", shell)))
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            if (isRootModeSelected()) {
                AppLogger.warn("Probe", "通道 root 失败: ${e.message}")
            }
            null
        }

        fun tryShizuku(): String? = try {
            if (!checkShizukuAvailable()) return null
            PrivilegedExec.execShizukuForced(shell)?.let { p ->
                readAll(p)?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            AppLogger.debug("Probe", "通道 shizuku 失败: ${e.message}")
            null
        }

        val mode = try { PrivilegedExec.mode() } catch (_: Throwable) { null }

        // 按当前模式决定谁先上
        val order = when (mode) {
            PrivilegedExec.Mode.ROOT -> listOf(::tryRoot, ::tryShizuku)
            PrivilegedExec.Mode.SHIZUKU -> listOf(::tryShizuku, ::tryRoot)
            else -> listOf(::tryRoot, ::tryShizuku)
        }

        for (ch in order) {
            ch()?.let { return it }
        }

        // 最后一招：如果 appContext 可用，让 PrivilegedExec 自己按模式跑
        if (ctx != null) {
            try {
                val out = PrivilegedExec.execForOutput(ctx, shell)
                if (out.isNotBlank()) return out
            } catch (_: Throwable) {
            }
        }

        return null
    }

    /** 读完 stdout 并等进程结束；失败返回 null */
    private fun readAll(p: Process): String? {
        return try {
            val out = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
            p.waitFor()
            out
        } catch (_: Exception) {
            try { p.destroy() } catch (_: Exception) {}
            null
        }
    }

    /**
     * 现在能不能「真正看一眼」Android/data 下的内容。
     *
     * 有 root 或 Shizuku 时可以；都没有就返回 false，
     * 此时「按应用选择」会退回「疑似游戏应用」列表（见 PackageResolver.scan）。
     */
    /**
     * 用户是否**显式**选择了 ROOT 模式。
     *
     * 只用于决定「su 不可用」这件事要不要报出来：
     * 用户主动选了 ROOT 却连不上，那是真问题；
     * 默认的 auto 模式下探不到 su 完全正常。
     */
    private fun isRootModeSelected(): Boolean = try {
        appContext?.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            ?.getString("exec_mode", "auto") == "root"
    } catch (_: Throwable) {
        false
    }

    fun canProbeWithPrivilege(): Boolean {
        return canProbeWithPrivilegeInner().also { privilegeProbeCache = it }
    }

    private fun canProbeWithPrivilegeInner(): Boolean {
        // ① 先看当前模式是否已经能用（最省事，也是用户主动选的）
        if (checkShizukuAvailable()) return true

        // ② 再直接试 su。不能只依赖 ①：
        //    当前模式若是 ROOT 但 su 恰好失败，① 会返回 NotRunning，
        //    可用户其实装了 Shizuku 且已授权。反过来也一样。
        //    这里两个都探一下，任一可用就够我们读 Android/data。
        /*
         * 试 su。失败是常态（多数设备没 root），这里**连日志都不写** ——
         * 这条路径一次扫描会被调多次，刷屏毫无价值。
         */
        try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val ok = p.waitFor() == 0
            p.destroy()
            if (ok) return true
        } catch (_: Exception) {}

        // ③ 只看 Shizuku 自身（不看当前模式）—— 见 checkShizukuOnly
        return try {
            checkShizukuOnly(appContext) == ShizukuStatus.Available
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 一次性列出「所有带存档目录的包名」——给「按应用选择」用。
     *
     * 为什么需要批量版：手机上通常 200+ 应用，若逐个探测
     * 就要创建几百次提权进程，慢到没法用。这里只用一条命令
     * 把 Android/data 下所有含 minecraftWorlds 的目录列出来。
     *
     * @return 包名集合；提权不可用或命令失败时返回 null（调用方会退回逐条探测）
     */
    fun listPackagesWithWorlds(includeInternal: Boolean): Set<String>? {
        val out = linkedSetOf<String>()

        // 外部私有目录：Android/data/<pkg>/files/games/com.mojang/minecraftWorlds
        // 用 glob 一次匹配，避免 for 循环里逐个 test
        val text = execProbeReadOnly(
            "ls -d /storage/emulated/0/Android/data/*/files/games/com.mojang/minecraftWorlds 2>/dev/null; " +
            "ls -d /storage/emulated/0/Android/data/*/files/minecraftWorlds 2>/dev/null"
        ) ?: run {
            AppLogger.warn("PkgScan", "批量探测失败：su 与 Shizuku 都不可用")
            return null          // 返回 null 让调用方退回逐条探测
        }

        for (line in text.lines()) {
            val pkg = PackageResolver.packageOfPath(line.trim())
            if (!pkg.isNullOrBlank()) out.add(pkg)
        }

        if (includeInternal) {
            // 内部私有目录只有 root 能看；Shizuku(shell) 通常没权限，
            // 失败也无所谓，不影响外部结果。
            execProbeReadOnly("ls -d /data/user/0/*/games/com.mojang/minecraftWorlds 2>/dev/null")
                ?.lines()
                ?.forEach { line ->
                    val pkg = PackageResolver.packageOfPath(line.trim())
                    if (!pkg.isNullOrBlank()) out.add(pkg)
                }
        }

        // 命令跑通但一个都没有时，返回空集合（不是 null）——
        // 说明「确实没有」，不该退回逐条探测把它变成几百次命令。
        return out
    }

    /**
     * 「按应用选择」的诊断信息 —— 出问题时用来定位是哪一环断了。
     *
     * 输出三件事：当前模式、每条通道是否可用、ls 的实际结果。
     * 只读，不改任何东西。
     */
    fun diagnosePackageScan(): String {
        val sb = StringBuilder()
        val cur = _currentPath.value
        sb.append("运行模式: ").append(PrivilegedExec.mode()).append('\n')
        sb.append("detectRoot: ").append(
            appContext?.let { PrivilegedExec.detectRoot(it) } ?: "?"
        ).append('\n')
        sb.append("checkShizukuAvailable: ").append(checkShizukuAvailable()).append('\n')
        sb.append("canReadRestrictedDirs: ").append(canReadRestrictedDirs()).append('\n')
        sb.append("当前路径: ").append(cur).append('\n')

        // 最关键的一条：当前路径在这个模式下到底读不读得到
        sb.append("当前路径可读: ").append(
            when {
                !cur.startsWith("/data/user/0/") -> "文件API或提权"
                PrivilegedExec.mode() == PrivilegedExec.Mode.ROOT -> "需 root"
                else -> "否 —— /data/user/0 只有 root 能进，Shizuku 也不行"
            }
        ).append('\n')

        sb.append('\n').append("--- 当前路径 ls ---").append('\n')
        val outCur = execProbeReadOnly("ls \"" + cur + "\" 2>&1")
        sb.append(if (outCur == null) "(null = 没有可用通道)" else outCur.take(800)).append('\n')

        sb.append('\n').append("--- 应用枚举 ls ---").append('\n')
        val out = execProbeReadOnly(
            "ls -d /storage/emulated/0/Android/data/*/files/games/com.mojang/minecraftWorlds 2>&1"
        )
        sb.append(if (out == null) "(null = 三条通道都没跑起来)" else out.take(1000)).append('\n')

        sb.append('\n').append("--- 解析出的包名 ---").append('\n')
        val set = listPackagesWithWorlds(false)
        sb.append(if (set == null) "null" else "${set.size} 个: $set").append('\n')
        return sb.toString()
    }

    /**
     * 给一个路径，找出「同一包名、但能读」的等价根目录。
     *
     * 目前只覆盖一种情况：/data/user/0/<pkg>/games/com.mojang/minecraftWorlds
     * 换成 /storage/emulated/0/Android/data/<pkg>/files/games/com.mojang/minecraftWorlds。
     * 其它形态返回 null（不做猜测）。
     */
    private fun fallbackExternalRoot(path: String): String? {
        val marker = "/data/user/0/"
        if (!path.startsWith(marker)) return null
        val rest = path.removePrefix(marker)
        val pkg = rest.substringBefore('/')
        if (pkg.isBlank()) return null
        if (!rest.contains("/games/com.mojang/minecraftWorlds")) return null
        return PackageResolver.externalBase(pkg)
    }

    /** 列出一个根目录下的子文件夹名（优先 File API，失败退回 Shizuku） */
    private fun listWorldFolders(root: String): List<String> {
        val out = mutableListOf<String>()
        try {
            val dir = File(root)
            if (dir.exists() && dir.canRead()) {
                dir.listFiles()?.forEach { if (it.isDirectory) out.add(it.name) }
            }
        } catch (_: Exception) {}
        if (out.isEmpty()) {
            try {
                execProbeReadOnly("ls \"$root\" 2>/dev/null")
                    ?.lines()
                    ?.forEach { line ->
                        line.trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
                    }
            } catch (_: Exception) {}
        }
        return out
    }

    /**
     * 判断一个目录是不是存档（2026-12-22 放宽）。
     *
     * 以前要求 level.dat 和 db **都存在**。现在只要有一个就认 ——
     * 用户明确说了这类残缺存档也要能被识别、只是能力不同：
     *   「存档如果只有 level.dat 没有 db 的文件夹，那就只能修改世界」
     *   「存档如果只有 db 没有 level.dat 的文件，那就只能修改除世界其他的东西」
     *
     * 具体能做什么由 [detectKind] 判定，这里只回答「是不是存档」。
     */
    private fun looksLikeWorld(worldPath: String): Boolean {
        val level = File(worldPath, "level.dat")
        val db = File(worldPath, "db")
        if (level.exists() || db.exists()) return true
        if (!canReadRestrictedDirs()) return false
        return try {
            val c1 = runShizukuCmd(arrayOf("sh", "-c", "ls \"${level.absolutePath}\"")).waitFor()
            if (c1 == 0) return true
            val c2 = runShizukuCmd(arrayOf("sh", "-c", "ls -d \"${db.absolutePath}\"")).waitFor()
            c2 == 0
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 判定存档完整度（2026-12-22）。
     *
     * 三种情况都算「可识别的存档」，只是能做的事不同：
     *   COMPLETE    level.dat + db   → 全部功能
     *   LEVEL_ONLY  只有 level.dat   → 只能改世界设定
     *   DB_ONLY     只有 db          → 只能改区块数据
     * 两者都没有 → 不是存档，返回 null。
     *
     * 权限受限的路径（Android/data、/data/...）用 File.exists() 判断
     * 会恒为 false，所以这里单独走一次提权探测。
     */
    private fun detectKind(dir: File, basePath: String, folderName: String): WorldKind? {
        val level = File(dir, "level.dat")
        val db = File(dir, "db")

        var hasLevel = level.exists()
        var hasDb = db.exists()

        if (!hasLevel || !hasDb) {
            /*
             * 可能只是当前模式读不到 —— 走一次提权探测补齐。
             *
             * basePath / folderName 都为空时（「当前路径本身就是存档」那个
             * 分支），直接用 dir 的绝对路径，别拼出空串。
             */
            val root = when {
                basePath.isBlank() && folderName.isBlank() -> dir.absolutePath
                else -> "$basePath$folderName".trimEnd('/')
            }
            /*
             * ⚠️ 用精确标记行，不能用 contains("L") / contains("D")
             * （2026-12-22）。
             *
             * 路径里到处都是字母（/storage/emulated/0/Android/data/
             * com.mojang.minecraftpe/...），contains 必然误判 ——
             * 结果就是每个存档都被判成「level.dat 和 db 都在」，
             * 或者反过来两个标记同时显示。
             *
             * 用 __HAS_LEVEL__ / __HAS_DB__ 这种不会自然出现的串，
             * 并且按行精确比较。
             */
            val out = execProbeReadOnly(
                "test -e \"$root/level.dat\" && echo __HAS_LEVEL__; " +
                "test -d \"$root/db\" && echo __HAS_DB__"
            ).orEmpty()
            val lines = out.lineSequence().map { it.trim() }.toSet()
            if ("__HAS_LEVEL__" in lines) hasLevel = true
            if ("__HAS_DB__" in lines) hasDb = true
        }

        return when {
            hasLevel && hasDb -> WorldKind.COMPLETE
            hasLevel -> WorldKind.LEVEL_ONLY
            hasDb -> WorldKind.DB_ONLY
            else -> null
        }
    }

    /**
     * 读存档版本号（2026-12-22）。
     *
     * ## 字段来源
     * `MinimumCompatibleClientVersion` —— int 数组，和 BedrockMap 一致：
     *   bedrock-level/src/level_dat.cpp:107
     *     auto* ver_tag = root_->get("MinimumCompatibleClientVersion");
     *   bedrock-level/src/level_dat.cpp:34
     *     拼成 "1.21.70.0.0"
     *
     * ## 为什么不能无脑取前三位
     * 实测真实存档发现数据不一定规整：
     *   sample1 → [1, 21, 40, 0, 0]          正常
     *   sample2 → [123, 21, 70, 0, 0, 3161]  首元素是 123，长度还是 6
     *
     * 后者显然是被第三方工具写过或这个存档本身特殊。无脑取前三位会得到
     * 「123.21.70」这种谁都不认识的东西。
     *
     * 所以加一层校验：**首元素必须是 1**（Minecraft 基岩版的版本号一直是
     * 1.x.y，没见过别的开头）。不是 1 就说明这个数组不是我们预期的格式，
     * 宁可显示空、也不要显示一个假版本号误导用户。
     *
     * ## 显示成几段
     * 前三位。后两位（build / revision）几乎总是 0，
     * 拼出来只是「1.21.70.0.0」这种噪音。
     */
    /**
     * 读存档版本号（2026-12-22 第三次修，终于找到根因）。
     *
     * ## 为什么前两次都不显示
     * 用户的存档在 `Android/data/com.mojang.minecraftpe/...` 下。
     * Android 11+ 分区存储让普通 File API 读不到那里 ——
     * `File(dir, "level.dat").exists()` **恒为 false**。
     *
     * 前两版都是 `if (!exists()) return ""`，直接在这一行退出，
     * 连日志都没来得及打。所以看起来像「扫描时根本不读 level.dat」，
     * 实际是读了、但权限不够，静默失败。
     *
     * ## 现在
     * 两步：
     *   ① 能直读（公开目录 / 用户自选的 SAF 目录）→ 直接解析
     *   ② 读不到 → 走提权通道，把文件 base64 出来在内存里解析
     *
     * 用 base64 而不是 `cat`：level.dat 是二进制 NBT，
     * 走 shell stdout 会被换行和编码处理破坏；base64 是纯 ASCII、无损。
     */
    private fun readWorldVersion(dir: File): String {
        val levelDat = File(dir, "level.dat")
        val path = levelDat.absolutePath

        // ① 直读
        try {
            if (levelDat.exists() && levelDat.canRead() && levelDat.length() > 0) {
                val root = yhjmew.nibnya.nbt.BedrockParser.parse(path)
                if (root != null && root.size() > 0) {
                    return versionOf(root) ?: ""
                }
            }
        } catch (_: Throwable) {
        }

        /*
         * ② 提权读取。
         *
         * 优先 base64（二进制安全），没有 base64 命令时退回 od。
         * 两者都是纯 ASCII 输出 —— 直接 `cat` 二进制会被 shell 的
         * 换行处理破坏，NBT 里 0x0A 字节到处都是，读回来必然是坏的。
         *
         * ⚠️ 扫描一次要读十几个 level.dat，每次 execProbeReadOnly
         *    都会依次试 shizuku / su 三条通道。为避免日志刷屏，
         *    base64 不存在这类情况只在 debug 级别记一笔。
         */
        return try {
            val b64 = execProbeReadOnly("base64 \"$path\" 2>/dev/null")
            if (!b64.isNullOrBlank()) {
                val raw = android.util.Base64.decode(
                    b64.replace("\n", "").replace("\r", ""),
                    android.util.Base64.NO_WRAP,
                )
                if (raw.size > 8) {
                    val root = yhjmew.nibnya.nbt.BedrockParser.parseLevelDatBytes(raw)
                    if (root != null && root.size() > 0) {
                        versionOf(root)?.let { return it }
                    }
                }
            }

            /*
             * 兜底：部分精简 ROM 没有 base64。用 od 转成十六进制。
             * od -An -v -tx1 每行输出 16 个两位十六进制数。
             */
            val hex = execProbeReadOnly("od -An -v -tx1 \"$path\" 2>/dev/null")
            if (hex.isNullOrBlank()) return ""
            val clean = hex.replace(Regex("[^0-9a-fA-F]"), "")
            if (clean.length < 20) return ""
            val raw = ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            // 同样要跳过 8 字节 header —— 见 parseLevelDatBytes 的注释
            val root = yhjmew.nibnya.nbt.BedrockParser.parseLevelDatBytes(raw)
            if (root == null || root.size() == 0) return ""
            versionOf(root) ?: ""
        } catch (e: Throwable) {
            AppLogger.debug("WorldVersion", "${dir.name} 提权读取失败: ${e.message}")
            ""
        }
    }

    /**
     * 从解析好的 level.dat 里取版本号。
     *
     * 优先 **MinimumCompatibleClientVersion**，退回 lastOpenedWithVersion。
     *
     * ## 为什么用 MinimumCompatibleClientVersion
     * 用户拍板（2026-12-22）：「lastOpenedWithVersion 是最后打开存档时使用的
     * 游戏版本，MinimumCompatibleClientVersion 是最低兼容客户端版本。
     * 我认为还是 MinimumCompatibleClientVersion，毕竟他能代表这个存档的
     * 版本最低存档数据兼容」。
     *
     * 也就是说：这个数字描述的是**存档数据本身**用的格式版本，
     * 和「谁最后打开过它」无关 —— 把存档拷来拷去、用不同版本的游戏打开，
     * 它都不会乱跳。用户看存档列表时想知道的正是这个。
     *
     * 这也是 BedrockMap 的选择（level_dat.cpp:107）。
     *
     * ## 退回 lastOpenedWithVersion 的情况
     * 少数存档（尤其被第三方工具整理过、或从很老的版本升上来）
     * 可能没有 MinimumCompatibleClientVersion。这时候拿
     * lastOpenedWithVersion 顶上 —— 它不完美，但总比空着强。
     *
     * ## 两个字段都可能脏
     * 实测 sample2 的 MinimumCompatibleClientVersion 是
     * [123, 21, 70, 0, 0, 3161]（首元素 123）。[readVersionArray] 里
     * 有「首元素必须是 1」的校验，脏数据会被拦掉，然后自然退回下一个字段。
     */
    private fun versionOf(root: com.google.gson.JsonObject): String? {
        return try {
            readVersionArray(root, "MinimumCompatibleClientVersion")
                ?: readVersionArray(root, "lastOpenedWithVersion")
        } catch (_: Throwable) {
            null
        }
    }

    private fun readVersionArray(
        root: com.google.gson.JsonObject,
        key: String,
    ): String? {
        val arr = root.get(key)
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("v")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?: return null

        if (arr.size() < 3) return null

        fun intAt(i: Int): Int? {
            if (i >= arr.size()) return null
            val e = arr.get(i)
            return when {
                e.isJsonPrimitive -> e.asInt
                e.isJsonObject -> e.asJsonObject.get("v")
                    ?.takeIf { it.isJsonPrimitive }?.asInt
                else -> null
            }
        }

        /*
         * 找数组里第一段合法的 1.x.y（2026-12-22）。
         *
         * 不能只认「前三位」，因为见过脏数据：
         *   sample2: [123, 21, 70, 0, 0, 3161]
         * 首元素 123 明显是被写坏的，但后面 21、70 是对的。
         *
         * 也不能直接把 123 当真 —— 基岩版版本号恒为 1.x.y，
         * 出现过 2.x 或 0.x 的都说明数据不对，宁可退到下一个字段。
         *
         * 所以扫一遍所有连续三元组，取第一个形如 [1, x, y] 的：
         *   [1, 21, 40, ...]        → 1.21.40
         *   [123, 1, 21, 70, ...]   → 1.21.70（从第 2 位起）
         * 都找不到就返回 null，让调用方退到下一个字段。
         */
        for (i in 0..arr.size() - 3) {
            val major = intAt(i) ?: continue
            val minor = intAt(i + 1) ?: continue
            val patch = intAt(i + 2) ?: continue
            if (major == 1 && minor in 0..99 && patch in 0..999) {
                return "1.$minor.$patch"
            }
        }

        return null
    }

    fun scanWorlds(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.status_scanning)
            try {
                // 防御性：即使上游写进了当前模式读不了的路径，这里也拉回来
                val rootPath = normalizePathForAccess(_currentPath.value)
                if (rootPath != _currentPath.value) {
                    AppLogger.warn("Path", "扫描前纠正路径: ${_currentPath.value} -> $rootPath")
                    _currentPath.value = rootPath
                }
                val dir = File(rootPath)
                val rawFolders = mutableListOf<String>()

                // === 检查当前路径本身是否就是一个世界文件夹 ===
                // 残缺的也算（2026-12-22）：只有 level.dat 或只有 db 也要能进来，
                // 只是 kind 会标明它能做什么。
                val selfKind = detectKind(dir, "", "")
                if (selfKind != null) {
                    val realName = getWorldRealNameByDir(dir) ?: "Unknown"
                    val selfVersion = if (selfKind != WorldKind.DB_ONLY) readWorldVersion(dir) else ""
                    val item = WorldItem(
                        folderName = dir.name,
                        displayName = realName,
                        lastModified = levelDatTime(dir),
                        iconPath = worldIconPath(dir),
                        kind = selfKind,
                        version = selfVersion,
                    )
                    _worldList.value = listOf(item)
                    _scanResultChannel.trySend(ScanResult(listOf(item)))
                    _isLoading.value = false
                    return@launch
                }

                if (dir.exists() && dir.canRead()) {
                    dir.listFiles()?.forEach { if (it.isDirectory) rawFolders.add(it.name) }
                }

                /*
                 * 列目录失败时**无条件**走提权探测（2026-12-17）。
                 *
                 * 原来这里还有 `&& canReadRestrictedDirs()` 这个门控 ——
                 * 而那个函数走的是带缓存的「当前模式」判断。在 ROOT 模式下
                 * 缓存若为 false（启动时还没授权），即使设备有 root，
                 * 内部路径也永远列不出东西，列表就是空的。
                 *
                 * execProbeReadOnly 会依次试：当前模式 → 强制 Shizuku → su，
                 * 只要有一条通道能读到就出结果。这里要的正是「有 root 就允许读」。
                 */
                if (rawFolders.isEmpty()) {
                    execProbeReadOnly("ls \"$rootPath\" 2>/dev/null")
                        ?.lines()
                        ?.forEach { line ->
                            line.trim().takeIf { it.isNotEmpty() }?.let { rawFolders.add(it) }
                        }
                }

                val result = mutableListOf<WorldItem>()
                for (name in rawFolders) {
                    val fullPath = rootPath + name
                    val dir = File(fullPath)

                    /*
                     * 残缺存档也收进来（2026-12-22）。
                     *
                     * 用户原话：
                     *   「存档如果只有 level.dat 没有 db 的文件夹，那就只能修改世界」
                     *   「存档如果只有 db 没有 level.dat 的文件，那就只能修改除世界其他的东西」
                     *   「可以正常被识别到，但是得在选择存档的时候标记出来」
                     *
                     * 以前这里要求两者都存在才 add，于是这类存档在列表里
                     * 完全看不见 —— 用户以为是路径选错或者存档坏了。
                     * 现在只要**有一个**就收，用 kind 标明能改什么。
                     */
                    val kind = detectKind(dir, rootPath, name) ?: continue

                    /*
                     * 传 rootPath 而不是默认的 _currentPath.value（2026-12-17）。
                     * 后者在扫描开始前可能已被规范化改写，或还停留在上一条路径；
                     * 名字读错根目录就是整列 "Unknown"。
                     */
                    val realName = getWorldRealName(context, name, rootPath) ?: "Unknown"

                    /*
                     * 版本号只在有 level.dat 时读（DB_ONLY 根本没这个文件）。
                     * 解析 level.dat 是纯 IO + NBT 解析，几十个存档串行跑会卡，
                     * 所以放在 IO 协程里（scanWorlds 本身就在 Dispatchers.IO）。
                     */
                    val version = if (kind != WorldKind.DB_ONLY) readWorldVersion(dir) else ""

                    result.add(
                        WorldItem(
                            folderName = name,
                            displayName = realName,
                            lastModified = levelDatTime(dir),
                            iconPath = worldIconPath(dir),
                            basePath = rootPath,
                            kind = kind,
                            version = version,
                        )
                    )
                }

                /*
                 * 这里**不再**自动切到外部路径（2026-12-17）。
                 *
                 * 原来有一段「当前路径为空就自动改用同包名的 Android/data
                 * 路径」的兜底。它解决的问题是真实存在的（用户选错路径后
                 * 永远扫不出东西），但做法是错的：
                 *
                 *   · 用户从「软件内部」点进去，什么都没说就被换到了
                 *     标准路径 —— 界面标题不显示路径，用户根本不知道
                 *     发生了什么
                 *   · 标准路径往往只有一份「同名」存档，于是列表里
                 *     出现的是另一条路径的存档，看起来像「点错了」
                 *
                 * 现在把这种情况交给上层：扫描结果为空 → 弹「在其他
                 * 位置找到了存档」，让用户自己确认要不要切。探测逻辑
                 * 在 MainActivity.buildPathCandidates 里（三条固定路径
                 * + 有 root 时的内部路径）。
                 */

                /*
                 * .mcworld 文件（2026-12-17）。
                 * 用户原话：「mcworld后面格式的文件扫描检测……只要能扫描到
                 * 这个有后缀格式的存档，也可以支持进行分享，打开到存档当中
                 * 进行修改」。mcworld 是 zip 格式的整个世界，放在目录里
                 * 和文件夹存档并列即可。
                 */
                result.addAll(collectMcWorldsFrom(context, dir, rootPath, getString(R.string.path_custom_short)))

                // 按最后游玩时间倒序：最近玩过的排前面
                result.sortByDescending { it.lastModified }
                _worldList.value = result
                _scanResultChannel.trySend(ScanResult(result))
            } catch (e: Exception) {
                AppLogger.error("ScanWorlds", "Scan failed", e)
                _errorMessage.value = e.toString()
                _scanResultChannel.trySend(ScanResult(emptyList(), e.toString()))
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun scanWorldsViaSaf(context: Context, treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = NbtTranslator.getString(R.string.status_scanning)

            try {
                val resolvedPath = SafPathResolver.resolveTreeUriToPath(context, treeUri)

                if (resolvedPath != null && SafPathResolver.isProbablyUsablePath(resolvedPath)) {
                    _currentPath.value = if (resolvedPath.endsWith("/")) resolvedPath else "$resolvedPath/"
                    scanWorlds(context)
                } else {
                    scanWorldsWithDocumentFile(context, treeUri)
                }
            } catch (e: Exception) {
                _errorMessage.value = NbtTranslator.getString(R.string.err_saf_scan_failed, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun scanWorldsWithDocumentFile(context: Context, treeUri: Uri) {
        val treeDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return

        val worldFolders = treeDoc.listFiles()
            .filter { it.isDirectory }
            .mapNotNull { folder ->
                val hasLevelDat = folder.findFile("level.dat") != null
                val hasDb = folder.findFile("db") != null
                if (hasLevelDat && hasDb) {
                    val displayName = readWorldNameFromSaf(context, folder) ?: folder.name ?: "Unknown"
                    WorldItem(folderName = folder.name ?: "", displayName = displayName)
                } else null
            }

        _worldList.value = worldFolders
        _scanResultChannel.trySend(ScanResult(worldFolders))
    }

    private fun readWorldNameFromSaf(context: Context, worldFolder: DocumentFile): String? {
        try {
            val levelnameFile = worldFolder.findFile("levelname.txt") ?: return null
            context.contentResolver.openInputStream(levelnameFile.uri)?.use { input ->
                return java.io.BufferedReader(java.io.InputStreamReader(input)).readLine()
            }
        } catch (e: Exception) {
            android.util.Log.w("WorldVM", "Failed to read levelname.txt via SAF", e)
        }
        return null
    }

    fun loadLevelDatViaSaf(context: Context, folderName: String, forceReload: Boolean = false) {
        val treeUri = safTreeUri ?: return
        lastLoadedWorldFolder = folderName

        // 与 loadLevelDat 一致的会话处理，避免这条路径丢失未保存编辑
        editorVM?.let { evm ->
            if (forceReload) {
                // 用户主动重新拉取：丢掉缓存的副本，后面一定重新读盘（2026-12-17）
                evm.dropSession("level.dat")
            } else {
                evm.saveSession(currentWorkingDbPath)
                persistSession(context)
                if (evm.tryRestoreSession("level.dat")) return
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = NbtTranslator.getString(R.string.status_loading_level_dat)

            try {
                val treeDoc = DocumentFile.fromTreeUri(context, treeUri)
                    ?: throw Exception("Invalid tree URI")
                val worldFolder = treeDoc.findFile(folderName)
                    ?: throw Exception("World folder not found")
                val levelDatDoc = worldFolder.findFile("level.dat")
                    ?: throw Exception("level.dat not found")

                val destFile = File(worksDir(context), MainActivity.LEVEL_DAT_NAME)
                if (destFile.exists()) destFile.delete()

                context.contentResolver.openInputStream(levelDatDoc.uri)?.use { input ->
                    java.io.FileOutputStream(destFile).use { output -> input.copyTo(output) }
                }

                currentWorkingFileOrDir = destFile.absolutePath
                val json = BedrockParser.parse(destFile.absolutePath)

                val evm = editorVM ?: return@launch
                evm.setEditingPlayer(false)
                evm.setTargetKey(null)
                evm.setRawNbtData(json)
                evm.nbtDataCache["level.dat"] = json
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.currentListData = json
                evm.updatePathTitle()

                // 进入编辑态：启动草稿自动保存并记录原始数据
                onEditStarted(context, "level.dat", json)

                updateWorldInfoFromNbt(json)
                _currentWorldFolder.value = folderName
                _isLoading.value = false
                _toastMessage.value = NbtTranslator.getString(R.string.msg_loaded_level_dat)

            } catch (e: Exception) {
                _isLoading.value = false
                _errorMessage.value = e.message ?: NbtTranslator.getString(R.string.label_sub_load_failed)
            }
        }
    }

    // ============================================
    // 读取真实世界名
    // ============================================
    private fun getWorldRealName(context: Context, folderName: String): String? =
        getWorldRealName(context, folderName, _currentPath.value)

    /** 按指定根目录读取世界名（「显示所有」模式下必须用这条） */
    private fun getWorldRealName(context: Context, folderName: String, basePath: String): String? {
        /*
         * ⚠️ 名字显示成 Unknown 的根因（2026-12-17）。
         *
         * 以前这里只走两条路：能直读就读，否则 `if (canReadRestrictedDirs())`
         * 才用提权 cat。而 canReadRestrictedDirs() 看的是「当前模式能不能
         * 读受限目录」——在 ROOT 模式下它没有问题，但 root 读到的是
         * `Android/data/...` 那种路径；对**内部路径**（/data/user/0/...），
         * File.exists() 恒为 false，直读必定失败。
         *
         * 真正的洞是：如果当前模式是 PROBE 失败 / useShizuku=false，
         * `canReadRestrictedDirs()` 直接 false —— 连 su 都懒得试。
         * root 明明能读，却因为「Shizuku 没开」把整条路堵死。
         *
         * 现在：先用 File 直读，再用提权通道（execProbeReadOnly 会依次
         * 试 mode / Shizuku / su 三条），最后才放弃。
         */
        val fullPath = "$basePath$folderName/levelname.txt"
        val file = File(fullPath)
        if (file.exists() && file.canRead()) {
            try {
                val name = BufferedReader(InputStreamReader(FileInputStream(file))).readLine()
                if (!name.isNullOrBlank()) return name
            } catch (_: Exception) {}
        }
        try {
            val out = execProbeReadOnly("cat \"$fullPath\" 2>/dev/null")
            if (!out.isNullOrBlank()) {
                val name = out.lineSequence().firstOrNull()?.trim()
                if (!name.isNullOrBlank()) return name
            }
        } catch (_: Exception) {}
        return null
    }

    private fun getWorldRealNameByDir(worldDir: File): String? {
        val file = File(worldDir, "levelname.txt")
        if (file.exists() && file.canRead()) {
            try {
                return java.io.BufferedReader(java.io.InputStreamReader(java.io.FileInputStream(file))).readLine()
            } catch (_: Exception) {}
        }
        try {
            val out = execProbeReadOnly("cat \"${file.absolutePath}\" 2>/dev/null")
            val name = out?.lineSequence()?.firstOrNull()?.trim()
            if (!name.isNullOrBlank()) return name
        } catch (_: Exception) {}
        return null
    }

    // ============================================
    // 草稿箱：自动落盘（防止进程被杀 / 崩溃丢失未保存编辑）
    // ============================================
    // 只负责「把未保存的编辑写进草稿箱」。找回方式是用户主动打开
    // 「草稿箱」（主页「恢复备份」→「草稿箱」），**不再自动弹窗打扰**。

    /** 把当前编辑内容落盘（供 Activity 在 onStop 时调用，防进程被杀） */
    fun persistSessionNow(context: Context) = persistSession(context)

    /**
     * 当前编辑内容的快照。供 DraftAutoSaver 定时落盘 / 崩溃时紧急落盘使用。
     * @return null 表示当前没有可保存的内容
     */
    override fun snapshotForDraft(): DraftAutoSaver.DraftSnapshot? {
        val evm = editorVM ?: return null
        val data = evm.nbtData.value ?: return null
        val isPlayer = evm.isEditingPlayer.value
        // level.dat 固定用 "level.dat"；只有玩家模式才记 targetKey，
        // 否则会把 _currentTargetKey 的默认值 "~local_player" 写进世界数据草稿，
        // 导致草稿箱里标签张冠李戴。
        val key = if (isPlayer) evm.currentTargetKey.value else "level.dat"
        if (key.isNullOrBlank()) return null
        return DraftAutoSaver.DraftSnapshot(
            sessionKey = key,
            data = data,
            isPlayerMode = isPlayer,
            targetKey = if (isPlayer) evm.currentTargetKey.value else null,
            dbPath = currentWorkingDbPath,
            folder = lastLoadedWorldFolder,
            worldName = _worldNameForTitle.value,
            basePath = _currentWorldBase.value
        )
    }

    /** 立即落盘一份草稿 */
    private fun persistSession(context: Context) {
        val snap = snapshotForDraft() ?: return
        DraftStore.save(
            context = context,
            sessionKey = snap.sessionKey,
            data = snap.data,
            isPlayerMode = snap.isPlayerMode,
            targetKey = snap.targetKey,
            dbPath = snap.dbPath,
            folder = snap.folder,
            // 原始数据由 DraftAutoSaver 按开关携带，这里只写当前数据
            originalData = null,
            worldName = _worldNameForTitle.value,
            maxDrafts = DraftAutoSaver.maxDrafts,
            basePath = _currentWorldBase.value
        )
    }

    /**
     * 从草稿箱恢复一份草稿到编辑器。
     *
     * 注意：**不自动保存** —— 只把数据套用到编辑器，用户确认无误后自己点「保存修改」。
     * 恢复前先把当前正在编辑的内容落盘，避免丢失当前进度。
     */
    fun restoreDraft(context: Context, draft: DraftStore.Draft) {
        val evm = editorVM ?: return

        // 1) 先落盘当前内容，避免被覆盖丢失
        persistSession(context)

        // 2) 套用草稿数据
        evm.setEditingPlayer(draft.isPlayerMode)
        // 世界数据不要设 targetKey（否则标题/标签会显示成 ~local_player）
        evm.setTargetKey(if (draft.isPlayerMode) draft.targetKey else null)
        evm.setRawNbtData(draft.data)
        evm.nbtDataCache[draft.sessionKey] = draft.data
        evm.navigationStack.clear()
        evm.pathStack.clear()
        evm.scrollPositionStack.clear()
        evm.updatePathTitle()

        // 3) 恢复保存目标：玩家数据需要 dbPath，level.dat 需要存档目录
        draft.dbPath?.takeIf { it.isNotBlank() }?.let { currentWorkingDbPath = it }
        draft.folder?.takeIf { it.isNotBlank() }?.let {
            lastLoadedWorldFolder = it
            _currentWorldFolder.value = it
        }
        // 根目录也要还原：这份草稿可能来自旧版路径，若按当前路径保存就写错地方了
        _currentWorldBase.value = draft.basePath.orEmpty()

        // 4) 进入编辑状态，启动草稿自动保存
        DraftAutoSaver.start()

        // 5) 明确提示：还需要手动保存才会写入磁盘
        _toastMessage.value = getString(R.string.toast_draft_restored)
    }

    /**
     * 保存成功后调用：停掉自动保存，并清除对应的草稿。
     * @param sessionKey 与 snapshotForDraft 里使用的 key 一致
     */
    private fun onSavedSuccessfully(context: Context, sessionKey: String?) {
        DraftAutoSaver.stop()
        if (!sessionKey.isNullOrBlank()) DraftStore.remove(context, sessionKey)

        /*
         * 从 .mcworld 打开的存档（2026-12-17）：保存完再把工作目录
         * 打包回那个 .mcworld。
         *
         * 用户原话：「可以直接进行修改，无需导入mc，修改完后依旧打包回去」。
         *
         * 放在这里是因为它是所有保存路径（世界 / 玩家 / level.dat）的
         * 公共出口 —— 放在某一条分支里会漏掉另外两条。
         */
        if (_openedMcWorld.value != null) {
            repackMcWorld(context)
        }
    }

    /**
     * 加载存档成功后调用：进入编辑态并记录「改动前的原始数据」。
     * @param key      草稿 key（与 snapshotForDraft 一致）
     * @param original 刚加载进来的原始数据，供「对比改动」使用
     */
    private fun onEditStarted(context: Context, key: String, original: JsonObject?) {
        DraftAutoSaver.rememberOriginal(key, original)
        DraftAutoSaver.start()
    }

    // ============================================
    // 统一入口：自动区分 File / SAF
    // ============================================
    /**
     * 当前是否处于 SAF 模式（拿到了 tree uri **且** 路径是 `content://`）。
     *
     * ⚠️ 必须同时判断 `content://`：`scanWorldsViaSaf` 在「URI 能解析成可读真实路径」时
     * 会把 `_currentPath` 换成真实路径（那种情况 File API 可用），必须继续走 File 分支。
     */
    private fun isSafMode(): Boolean =
        safTreeUri != null && _currentPath.value.startsWith("content://")

    /** 打开世界数据（level.dat）：SAF 模式走 DocumentFile，否则走 File */
    /**
     * 打开世界数据（level.dat）。
     *
     * @param forceReload true = 忽略会话缓存，从磁盘重新读一遍。
     *
     * ## 为什么需要这个参数（2026-12-17）
     *
     * 用户点存档名时，期望的是「把那个存档重新读出来」。
     * 但 `loadLevelDat` 内部先 `tryRestoreSession("level.dat")` ——
     * 内存里有旧副本就直接返回，磁盘上什么样根本不看。
     * 表现就是「点了只原地刷一下，没有真正重新拉取」。
     *
     * 缓存留着对「切走再切回」是对的（不丢展开状态），
     * 但用户主动点击时必须绕过它。所以做成显式参数，
     * 而不是全局禁用缓存。
     */
    fun openLevelDat(context: Context, folder: String, forceReload: Boolean = false) {
        AuditLog.record(context, getString(R.string.audit_open_world), folder)
        /*
         * 主动重新打开（forceReload）＝ 用户明确要求「按磁盘现在的内容重来」，
         * 通知地图页把会话丢掉重建（2026-12-18）。
         *
         * ⚠️ 只在 forceReload 时发 —— 普通的打开（切页签回来）不应该
         *    触发重建，否则每次进地图页都要重抄一遍 db。
         */
        if (forceReload) notifyWorldReloaded()
        if (isSafMode()) loadLevelDatViaSaf(context, folder, forceReload)
        else loadLevelDat(context, folder, forceReload)
    }

    /** 打开玩家数据（db/）：SAF 模式走 DocumentFile，否则走 File */
    /**
     * 把玩家传送到指定方块（U5-2，2026-12-08 重做）。
     *
     * ## 为什么这一次不碰编辑 VM
     *
     * 第一版的想法是「借用主页那条已验证的保存链路」：加载玩家数据 →
     * 改 Pos → saveAndPushBack。看似省事，实际撞了三个问题：
     *
     *   1. `saveAndPushBack` / `createBackup` 全都读 `currentWorkingDbPath`
     *      和 `evm.isEditingPlayer` —— 而地图页的会话工作在
     *      `Works/working_db_map_*` 里，从来不设那两个。实测报「数据库路径为空」。
     *
     *   2. 那条链路会把用户**正在编辑的东西**换掉。切走再切回虽然
     *      能靠 sessionCacheMap 恢复，但传送和「恢复」是两条异步链，
     *      实测会互相覆盖状态：截图里同时出现「level.dat 已保存」
     *      和「读取失败：数据库路径为空」。
     *
     *   3. 传送本质上是**一次极小、极明确**的写入 —— 只改一个键里的
     *      三个数。它不该复用一个为「编辑整个 NBT 树」设计的重型链路。
     *
     * ## 现在的做法
     *
     *   地图库 (working_db_map_*) → 复制到 working_db_* → 改 Pos
     *     → 备份 → 覆盖回存档（与主页保存走同一套写回函数）
     *
     * 编辑 VM 全程不参与，用户主页上的编辑进度一点不受影响。
     */
    fun teleportPlayer(
        context: Context,
        folder: String,
        blockX: Int,
        blockY: Int,
        blockZ: Int,
        sourceDbPath: String,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(R.string.audit_teleport),
            folder,
            "($blockX, $blockY, $blockZ)",
        )

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_tp_in_progress)
            _progressMessage.value = getString(R.string.status_backup_save, 0)

            var ok = false
            var workName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }

                // ① 复制一份独立的工作副本（不碰地图会话自己的库）
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)

                // ② 改 Pos
                val db = PlayerDbManager(work.absolutePath)
                try {
                    val raw = db.readSpecificKey("~local_player")
                    val data = BedrockParser.parseBytes(raw)
                        ?: throw Exception(getString(R.string.msg_player_data_missing))

                    val posArr = com.google.gson.JsonArray().apply {
                        add(blockX.toDouble())
                        add(blockY.toDouble())
                        add(blockZ.toDouble())
                    }
                    val posWrapper = com.google.gson.JsonObject().apply {
                        addProperty("t", 9)
                        addProperty("itemType", 5)
                        add("v", posArr)
                    }
                    data.add("Pos", posWrapper)

                    db.writeSpecificKey("~local_player", BedrockParser.writeToBytes(data))
                } finally {
                    try {
                        db.close()
                    } catch (_: Throwable) {
                    }
                }

                _progressMessage.value = getString(R.string.status_backup_save, 25)

                // ③ 备份（强制：这是改存档，不靠节流）
                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    /*
                     * 备份失败**必须**中止。
                     *
                     * 用户接受的是一次「会自动备份的修改」。
                     * 备份没做成还继续写，等于在没退路的情况下改存档。
                     */
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }

                _progressMessage.value = getString(R.string.status_backup_save, 50)

                // ④ 覆盖回存档（复用与主页保存完全相同的写回逻辑）
                pushWorkingDbToWorld(context, folder, work) { done, total ->
                    val half = if (total > 0) (done * 100 / total).toInt() / 2 else 50
                    _progressMessage.value =
                        getString(R.string.status_backup_save, 50 + half.coerceIn(0, 50))
                }

                ok = true
                AppLogger.info("Teleport", "传送完成：($blockX,$blockY,$blockZ)")
            } catch (e: Throwable) {
                AppLogger.warn("Teleport", "传送失败：${e.message}")
            } finally {
                /*
                 * 清理临时副本（2026-12-17）。和 setChunksBiome 同理 ——
                 * working_db_* 只是「改一下再写回去」的中间产物，留着
                 * 就是在磁盘上重复存一份整个存档的 db。
                 */
                try {
                    if (workName != null) {
                        File(worksDir(context), workName).deleteRecursively()
                    }
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }

            withContext(Dispatchers.Main) {
                _toastMessage.value = if (ok) {
                    getString(R.string.toast_teleport_ok, blockX, blockY, blockZ)
                } else {
                    getString(R.string.toast_teleport_failed)
                }
                onDone?.invoke(ok)
            }
        }
    }

    /**
     * 把若干区块的群系批量改成 [biomeId]（2026-12-17）。
     *
     * ## 做法（照搬 BedrockMap）
     * `ChunkEditService::setChunkBiomes` → `set_raw_chunk_biome`：
     * ```
     * 复制工作副本 → 逐个区块读 Data3D → 全部 Y 层改成同一群系
     *   → to_raw()（高度图原样保留）→ 写回 → 备份 → 覆盖回存档
     * ```
     * **不碰全局 BiomeData**。
     *
     * ## 为什么先复制工作副本
     * 与 [teleportPlayer] 相同：不在地图会话自己的库上改，也不在
     * 原存档上改。中途失败最多丢掉这次改动，原存档完好。
     *
     * @param chunks 区块坐标列表，纯 (cx, cz) 对
     */
    fun setChunksBiome(
        context: Context,
        folder: String,
        chunks: List<Pair<Int, Int>>,
        biomeId: Int,
        dim: Int,
        sourceDbPath: String,
        overwriteLoaded: Boolean = true,
        onDone: ((Boolean, Int, Int) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(R.string.audit_set_biome),
            folder,
            "biome=$biomeId chunks=${chunks.size}",
        )

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_biome_write_running)
            _progressMessage.value = getString(R.string.status_backup_save, 0)

            var ok = false
            var changed = 0
            var skipped = 0
            /*
             * 临时副本的名字提到 try 外面：finally 里要删它（2026-12-17）。
             * 把 File 变量本身放在 try 里是访问不到的 —— 那样等于从不清理。
             */
            var workName: String? = null
            try {
                if (chunks.isEmpty()) throw Exception(getString(R.string.map_biome_no_chunks))

                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }

                // ① 独立工作副本
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)

                // ② 逐个区块写群系
                val db = PlayerDbManager(work.absolutePath)
                try {
                    val reader = yhjmew.nibnya.map.ChunkReader(db.rawDb())
                    for ((cx, cz) in chunks) {
                        /*
                         * 每个区块只改 Data3D 里的群系层；高度图和方块不动。
                         *
                         * overwriteLoaded=false 时，已经有群系数据的区块直接
                         * 跳过（只写还没探索过的）。没探索过的区块如果连
                         * Data3D 都没有，会新建一份最小结构 —— 这样用户可以直接
                         * 在没有加载出来的区域框选、提前写好群系。
                         */
                        when (reader.writeChunkBiome(
                            cx, cz, dim, biomeId,
                            overwriteLoaded = overwriteLoaded,
                            allowCreate = true,
                        )) {
                            yhjmew.nibnya.map.ChunkReader.BiomeWriteResult.WRITTEN -> changed++
                            yhjmew.nibnya.map.ChunkReader.BiomeWriteResult.SKIPPED -> skipped++
                            else -> {}
                        }
                    }
                } finally {
                    try {
                        db.close()
                    } catch (_: Throwable) {
                    }
                }

                if (changed == 0 && skipped == 0) {
                    throw Exception(getString(R.string.map_biome_nothing_written))
                }
                if (changed == 0 && skipped > 0) {
                    throw Exception(getString(R.string.map_biome_all_skipped, skipped))
                }

                _progressMessage.value = getString(R.string.status_backup_save, 25)

                // ③ 强制备份（备份失败必须中止）
                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }

                _progressMessage.value = getString(R.string.status_backup_save, 50)

                // ④ 覆盖回存档
                pushWorkingDbToWorld(context, folder, work) { done, total ->
                    val half = if (total > 0) (done * 100 / total).toInt() / 2 else 50
                    _progressMessage.value =
                        getString(R.string.status_backup_save, 50 + half.coerceIn(0, 50))
                }

                ok = true
                AppLogger.info(
                    "MapBiome",
                    "改群系完成：$changed/${chunks.size} 个区块（跳过 $skipped）-> $biomeId",
                )
            } catch (e: Throwable) {
                AppLogger.warn("MapBiome", "改群系失败：${e.message}")
            } finally {
                /*
                 * 删掉这次操作的临时副本（2026-12-17）。
                 *
                 * working_db_* 是「复制一份 → 改 → 覆盖回去」的中间产物。
                 * 它和存档、和地图会话的 副本是三份重复的数据 ——
                 * 用户反馈「已经被重复复制了一份给缓存了，就希望减少」。
                 * 之前从来不删，反复操作会堆出一堆几百 MB 的目录。
                 */
                try {
                    if (workName != null) {
                        File(worksDir(context), workName).deleteRecursively()
                    }
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }

            withContext(Dispatchers.Main) {
                _toastMessage.value = if (ok) {
                    getString(R.string.toast_set_biome_ok, changed)
                } else {
                    getString(R.string.toast_set_biome_failed)
                }
                onDone?.invoke(ok, changed, skipped)
            }
        }
    }

    /**
     * 区块修复：删除或重建单个区块（2026-12-18，待办第 8 项）。
     *
     * ## 为什么走和改群系同一条链路
     * 它和 [setChunksBiome] 是同一类操作 —— 都是「改存档里的一个小区块」：
     *
     * ```
     * sourceDbPath → working_db_<ts>     独立副本（绝不直接改原库）
     *              → 改（deleteChunk / rebuildChunk）
     *              → backupDbCopy         强制备份（失败就中止）
     *              → pushWorkingDbToWorld 覆盖回存档（含原子替换/归属修复）
     *              → finally 删临时副本
     * ```
     *
     * 单独写一套只会漏掉其中几步。备份这一步尤其不能省 ——
     * 删错了区块没有回头路，用户得能从 Backups 里捞回来。
     *
     * @param rebuild true = 重建（清掉损坏内容 + 写最小合法结构）
     *                false = 删除（整个区块的键都删掉）
     * @param onDone  (成功?, 影响到的键数)
     */
    fun applyChunkEdit(
        context: Context,
        folder: String,
        cx: Int,
        cz: Int,
        dim: Int,
        sourceDbPath: String,
        rebuild: Boolean,
        onDone: ((Boolean, Int) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(if (rebuild) R.string.audit_chunk_rebuild else R.string.audit_chunk_delete),
            folder,
            "chunk($cx,$cz) dim=$dim",
        )

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_chunk_repair_running)

            var ok = false
            var touched = 0
            /*
             * 临时副本的名字提到 try 外面：finally 里要删它（2026-12-17）。
             */
            var workName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }

                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)

                val db = PlayerDbManager(work.absolutePath)
                try {
                    val reader = yhjmew.nibnya.map.ChunkReader(db.rawDb())
                    if (rebuild) {
                        ok = reader.rebuildChunk(cx, cz, dim)
                        touched = if (ok) 1 else 0
                    } else {
                        touched = reader.deleteChunk(cx, cz, dim)
                        ok = touched > 0
                    }
                } finally {
                    try {
                        db.close()
                    } catch (_: Throwable) {
                    }
                }

                if (!ok) throw Exception(getString(R.string.map_chunk_repair_nothing_done))

                // 强制备份（失败必须中止 —— 没退路时绝不能继续）
                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }

                // 覆盖回存档（复用与主页保存完全相同的写回逻辑）
                pushWorkingDbToWorld(context, folder, work) { _, _ -> }

                AppLogger.info(
                    "ChunkRepair",
                    "区块修复完成：($cx,$cz) dim=$dim rebuild=$rebuild touched=$touched",
                )
            } catch (e: Throwable) {
                AppLogger.warn("ChunkRepair", "区块修复失败：${e.message}")
            } finally {
                try {
                    if (workName != null) {
                        File(worksDir(context), workName).deleteRecursively()
                    }
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }

            withContext(Dispatchers.Main) {
                onDone?.invoke(ok, touched)
            }
        }
    }

    /**
     * 删除多个区块（2026-12-31，长按/选区删除 + 可撤销）。
     *
     * 链路同 applyChunkEdit：working_db 副本 → 逐区块 deleteChunk →
     * 强制备份 → 覆盖回存档 → 删副本。一次复制处理多个区块，
     * 选区选了很多区块时不用重复复制整个 db。
     *
     * @param chunks 区块坐标列表 (cx,cz)
     */
    fun deleteChunks(
        context: Context,
        folder: String,
        chunks: List<Pair<Int, Int>>,
        dim: Int,
        sourceDbPath: String,
        onDone: ((Boolean, Int) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(R.string.audit_chunk_delete),
            folder,
            chunks.joinToString(",") { "chunk(${it.first},${it.second})" } + " dim=$dim",
        )
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_chunk_repair_running)
            var ok = false
            var touched = 0
            var workName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)
                val db = PlayerDbManager(work.absolutePath)
                try {
                    val reader = yhjmew.nibnya.map.ChunkReader(db.rawDb())
                    for ((cx, cz) in chunks) {
                        touched += reader.deleteChunk(cx, cz, dim)
                    }
                    ok = touched > 0
                } finally {
                    try {
                        db.close()
                    } catch (_: Throwable) {
                    }
                }
                if (!ok) throw Exception(getString(R.string.map_chunk_repair_nothing_done))
                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }
                pushWorkingDbToWorld(context, folder, work) { _, _ -> }
                AppLogger.info(
                    "ChunkDelete", "删除区块 ${chunks.size} 个，删掉 $touched 个键 dim=$dim",
                )
            } catch (e: Throwable) {
                AppLogger.warn("ChunkDelete", "删除区块失败：${e.message}")
            } finally {
                try {
                    if (workName != null) {
                        File(worksDir(context), workName).deleteRecursively()
                    }
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }
            withContext(Dispatchers.Main) {
                onDone?.invoke(ok, touched)
            }
        }
    }

    /**
     * 恢复被删除的区块键（2026-12-31，删除区块的撤销）。
     *
     * @param snapshot (cx, cz, dim, 键值对列表) —— 删除前由
     *                 ChunkReader.snapshotChunkForDelete 取得
     */
    fun restoreChunkSnapshots(
        context: Context,
        folder: String,
        snapshots: List<Triple<Int, Int, List<Pair<ByteArray, ByteArray>>>>,
        dim: Int,
        sourceDbPath: String,
        onDone: ((Boolean, Int) -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_chunk_repair_running)
            var ok = false
            var restored = 0
            var workName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)
                val db = PlayerDbManager(work.absolutePath)
                try {
                    val reader = yhjmew.nibnya.map.ChunkReader(db.rawDb())
                    for ((_, _, keys) in snapshots) {
                        if (reader.restoreChunkSnapshot(keys)) restored += keys.size
                    }
                    ok = restored > 0
                } finally {
                    try {
                        db.close()
                    } catch (_: Throwable) {
                    }
                }
                if (!ok) throw Exception(getString(R.string.map_chunk_repair_nothing_done))
                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }
                pushWorkingDbToWorld(context, folder, work) { _, _ -> }
                AppLogger.info("ChunkDelete", "恢复区块键 $restored 个 dim=$dim")
            } catch (e: Throwable) {
                AppLogger.warn("ChunkDelete", "恢复区块失败：${e.message}")
            } finally {
                try {
                    if (workName != null) {
                        File(worksDir(context), workName).deleteRecursively()
                    }
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }
            withContext(Dispatchers.Main) {
                onDone?.invoke(ok, restored)
            }
        }
    }

    /**
     * 修改一个区块的子区块版本（v8 ↔ v9）（2026-12-18，参考 NaroX）。
     *
     * 链路与 [applyChunkEdit] 完全一致：working_db 副本 → 改 →
     * 强制备份 → 覆盖回存档 → 删副本。这里只多一个「改什么」的差别，
     * 所以单独一个方法而不复用 applyChunkEdit 的 rebuild 布尔
     * （那个只有两种动作，塞第三个会变得难读）。
     *
     * @param targetV9 true = 转成 v9（1.18+）；false = 转成 v8（旧版）
     */
    fun convertChunkVersion(
        context: Context,
        folder: String,
        cx: Int,
        cz: Int,
        dim: Int,
        sourceDbPath: String,
        targetV9: Boolean,
        onDone: ((Boolean, Int) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(R.string.audit_chunk_version),
            folder,
            "chunk($cx,$cz) dim=$dim -> ${if (targetV9) "v9" else "v8"}",
        )
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_chunk_repair_running)

            var ok = false
            var touched = 0
            var workName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)

                val db = PlayerDbManager(work.absolutePath)
                try {
                    val reader = yhjmew.nibnya.map.ChunkReader(db.rawDb())
                    touched = reader.convertSubChunkVersion(
                        cx, cz, dim,
                        if (targetV9) yhjmew.nibnya.map.ChunkReader.SubChunkVersion.V9
                        else yhjmew.nibnya.map.ChunkReader.SubChunkVersion.V8,
                    )
                    ok = touched > 0
                } finally {
                    try { db.close() } catch (_: Throwable) {}
                }

                if (!ok) throw Exception(getString(R.string.map_chunk_version_nothing))

                try {
                    backupDbCopy(context, folder, work)
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                }

                pushWorkingDbToWorld(context, folder, work) { _, _ -> }
                AppLogger.info("ChunkRepair", "版本转换完成：($cx,$cz) dim=$dim -> v9=$targetV9 n=$touched")
            } catch (e: Throwable) {
                AppLogger.warn("ChunkRepair", "版本转换失败：${e.message}")
            } finally {
                try {
                    if (workName != null) File(worksDir(context), workName).deleteRecursively()
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }
            withContext(Dispatchers.Main) { onDone?.invoke(ok, touched) }
        }
    }

    /**
     * 修复整个 DB（2026-12-18，参考 NaroX 的「修复DB」）。
     *
     * 把当前存档的 db 读一遍、能读出来的键写进一份新的 LevelDB，
     * 然后用新库覆盖回存档。读不出来的键直接丢弃。
     *
     * ## 和 NaroX 的差别
     * NaroX 先 `db → db/backup` 再在原目录重建，中途失败要靠手动改回。
     * 这里**先写到旁边的临时目录**，读成功了才覆盖回存档 ——
     * 失败时原存档一个字节都没动。
     *
     * ## 什么时候用
     * 游戏里偶尔出现「存档打不开 / 区块全是数据错误」时。属于兜底
     * 手段，平时不用。
     */
    fun repairDb(
        context: Context,
        folder: String,
        sourceDbPath: String,
        onDone: ((Boolean, Int) -> Unit)? = null,
    ) {
        AuditLog.record(context, getString(R.string.audit_db_repair), folder, "")
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_chunk_repair_running)

            var ok = false
            var count = 0
            var workName: String? = null
            var outName: String? = null
            try {
                val src = File(sourceDbPath)
                if (!src.exists() || !src.isDirectory) {
                    throw Exception(getString(R.string.map_tp_bad_source))
                }
                val uniqueId = System.currentTimeMillis().toString()
                workName = "working_db_$uniqueId"
                val work = File(worksDir(context), workName)
                smartCopy(src, work)
                cleanLevelDbMeta(work)

                outName = "working_db_repair_$uniqueId"
                val out = File(worksDir(context), outName)
                count = yhjmew.nibnya.map.DbRepair.repack(work, out)
                ok = count > 0

                if (ok) {
                    try {
                        backupDbCopy(context, folder, out)
                    } catch (e: Throwable) {
                        throw Exception(getString(R.string.map_tp_backup_failed, e.message ?: ""))
                    }
                    pushWorkingDbToWorld(context, folder, out) { _, _ -> }
                    AppLogger.info("DbRepair", "修复 DB 完成：$count 条键")
                }
            } catch (e: Throwable) {
                AppLogger.warn("DbRepair", "修复 DB 失败：${e.message}")
            } finally {
                try {
                    if (workName != null) File(worksDir(context), workName).deleteRecursively()
                    if (outName != null) File(worksDir(context), outName).deleteRecursively()
                } catch (_: Throwable) {
                }
                _isLoading.value = false
                _progressMessage.value = ""
            }
            withContext(Dispatchers.Main) { onDone?.invoke(ok, count) }
        }
    }

    /**
     * 把 db 副本备份到 Backups/<世界>/db_<时间戳>/。
     *
     * 与 [createBackup] 的区别：那个读 evm 状态并受节流控制；
     * 这个是**强制的、独立的**，给地图页这类「一次性的小写入」用。
     */
    private fun backupDbCopy(context: Context, folder: String, dbDir: File) {
        val root = File(backupsDir(context), folder)
        if (!root.exists()) root.mkdirs()
        val dst = File(root, "db_${BackupSettings.newTimestamp()}")
        smartCopy(dbDir, dst)
        AppLogger.info("Teleport", "已备份到 ${dst.name}")
    }

    /**
     * 把工作副本覆盖回游戏存档。
     *
     * 与 [saveAndPushBack] 里那段写回逻辑对应，但**不依赖编辑 VM**。
     * 三条路径（直接写 / SAF / Shizuku 原子替换）都要覆盖到，
     * 否则某些设备上会「看起来成功但实际没写进去」。
     */
    private suspend fun pushWorkingDbToWorld(
        context: Context,
        folder: String,
        workDir: File,
        onProgress: (done: Long, total: Long) -> Unit,
    ) {
        verifyTargetBelongsToWorld(folder)?.let { throw Exception(it) }

        val mcDbPath = "${resolveWorldPath(folder)}db/"
        val mcDbDir = File(mcDbPath)

        // ① 能直写就直写
        if (canWriteDirectly(mcDbDir)) {
            copyDirectoryMetered(workDir, mcDbDir, onProgress)
            repairWorldOwnership(mcDbPath)
            AppLogger.info("Teleport", "直接写入成功：$mcDbPath")
            return
        }

        // ② SAF
        if (isSafMode()) {
            val worldDoc = SafIo.worldDirOf(context, safTreeUri!!, folder)
                ?: throw Exception(getString(R.string.msg_write_denied, mcDbPath))
            val (ok, err) = SafIo.replaceDirInSaf(context, worldDoc, "db", workDir)
            if (!ok) throw Exception(err ?: getString(R.string.msg_write_denied, mcDbPath))
            AppLogger.info("Teleport", "SAF 写入成功：$mcDbPath")
            return
        }

        // ③ Shizuku 原子替换
        if (!checkShizukuAvailable()) {
            throw Exception(getString(R.string.msg_write_denied, mcDbPath))
        }

        val uniqueId = System.currentTimeMillis().toString()
        val bridge = MainActivity.BRIDGE_ROOT + "tp_db_$uniqueId"
        runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${MainActivity.BRIDGE_ROOT}\"")).waitFor()
        createNoMedia()
        runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$bridge\"")).waitFor()
        smartCopy(workDir, File(bridge))

        val parent = File(mcDbPath).parentFile!!.absolutePath
        val tmpNew = "$parent/${PrivilegedExec.TMP_PREFIX}db_new_$uniqueId"
        val tmpOld = "$parent/${PrivilegedExec.TMP_PREFIX}db_old_$uniqueId"

        // 归属：从该 app 自己的目录推断（不能读原 db 的归属，那可能已经坏了）
        val ownerPkg = packageNameFromPath(mcDbPath)
        var uid = ""
        var gid = ""
        if (ownerPkg != null) {
            val appOwner = statOwner("/data/user/0/$ownerPkg")
            if (appOwner.contains(":")) {
                uid = appOwner.substringBefore(":")
                gid = appOwner.substringAfter(":")
            }
        }
        if (uid.isEmpty() || gid.isEmpty()) {
            val o = statOwner(mcDbPath)
            if (o.contains(":")) {
                uid = o.substringBefore(":")
                gid = o.substringAfter(":")
            }
        }

        fun sh(cmd: String) = runShizukuCmd(arrayOf("sh", "-c", cmd))

        sh("rm -rf \"$tmpNew\"").waitFor()
        sh("cp -rf \"$bridge/.\" \"$tmpNew\"").waitFor()
        if (uid.isNotEmpty() && gid.isNotEmpty()) {
            sh("chown -R $uid:$gid \"$tmpNew\"").waitFor()
        }
        if (sh("mv \"$mcDbDir\" \"$tmpOld\"").waitFor() != 0) {
            sh("rm -rf \"$tmpNew\"")
            throw Exception(getString(R.string.map_tp_write_failed))
        }
        if (sh("mv \"$tmpNew\" \"$mcDbDir\"").waitFor() != 0) {
            // 回滚
            sh("mv \"$tmpOld\" \"$mcDbDir\"")
            sh("rm -rf \"$tmpNew\"")
            throw Exception(getString(R.string.map_tp_write_failed))
        }
        sh("rm -rf \"$tmpOld\"").waitFor()
        sh("rm -rf \"$bridge\"")
        repairWorldOwnership(mcDbPath)
        AppLogger.info("Teleport", "Shizuku 原子替换成功：$mcDbPath")
    }

    /**
     * 写重生点（U5-3，2026-12-09）。
     *
     * ## 为什么不复用 saveAndPushBack
     * 那条链路读 `currentWorkingDbPath` / `evm.isEditingPlayer`，
     * 而地图页两者都没有 —— 和传送踩过的是同一个坑（见 teleportPlayer）。
     *
     * ## 流程
     *   读会话里的 level.dat 副本 → 改三个字段 → 写临时文件
     *   → 备份原文件 → 直写 / SAF / Shizuku 覆盖回存档
     *
     * 备份失败就中止：用户接受的是「会自动备份的修改」。
     *
     * @param sourceLevelDat 本会话准备的可读副本（不是游戏目录那份）
     */
    fun writeSpawnPoint(
        context: Context,
        folder: String,
        sourceLevelDat: File,
        x: Int,
        y: Int,
        z: Int,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        AuditLog.record(
            context,
            getString(R.string.audit_set_spawn),
            folder,
            "($x, $y, $z)",
        )

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.map_save_running)

            var ok = false
            try {
                val json = BedrockParser.parse(sourceLevelDat.absolutePath)
                    ?: throw Exception(getString(R.string.map_spawn_read_failed))

                /*
                 * 三个字段都是 TAG_Int（t=3）。
                 * 必须整个替换成 {t:3, v:...}，不能只塞一个数字 ——
                 * 解析器认的是带类型的包装。
                 */
                fun putInt(key: String, value: Int) {
                    json.add(key, com.google.gson.JsonObject().apply {
                        addProperty("t", 3)
                        addProperty("v", value)
                    })
                }
                putInt("SpawnX", x)
                putInt("SpawnY", y)
                putInt("SpawnZ", z)

                val uniqueId = System.currentTimeMillis().toString()
                val work = File(worksDir(context), "level_save_$uniqueId.dat")
                BedrockParser.write(json, work.absolutePath)

                // 先进备份：没备份成就不动存档
                try {
                    val root = File(backupsDir(context), folder)
                    if (!root.exists()) root.mkdirs()
                    val backup = File(root, "level_${BackupSettings.newTimestamp()}.dat")
                    if (!copyFileNative(sourceLevelDat, backup)) {
                        throw Exception("copy failed")
                    }
                } catch (e: Throwable) {
                    throw Exception(getString(R.string.map_save_backup_failed, e.message ?: ""))
                }

                verifyTargetBelongsToWorld(folder)?.let { throw Exception(it) }
                val targetPath = "${resolveWorldPath(folder)}level.dat"
                val targetFile = File(targetPath)

                var success = copyFileNative(work, targetFile)

                if (!success && isSafMode()) {
                    val worldDoc = SafIo.worldDirOf(context, safTreeUri!!, folder)
                        ?: throw Exception(getString(R.string.msg_write_denied, targetPath))
                    val (safOk, safErr) = SafIo.replaceFileInSaf(
                        context, worldDoc, MainActivity.LEVEL_DAT_NAME, work
                    )
                    if (!safOk) {
                        throw Exception(safErr ?: getString(R.string.msg_write_denied, targetPath))
                    }
                    success = true
                }

                if (!success && checkShizukuAvailable()) {
                    val bridgeFile = MainActivity.BRIDGE_ROOT + "level.dat"
                    File(MainActivity.BRIDGE_ROOT).mkdirs()
                    copyFile(work, File(bridgeFile))
                    val cp = runShizukuCmd(
                        arrayOf("sh", "-c", "cp \"$bridgeFile\" \"$targetPath\"")
                    )
                    if (cp.waitFor() == 0) success = true
                }

                if (!success) throw Exception(getString(R.string.msg_write_denied, targetPath))

                work.delete()
                ok = true
                AppLogger.info("Spawn", "重生点已写入：($x, $y, $z)")
            } catch (e: Throwable) {
                AppLogger.warn("Spawn", "写重生点失败：${e.message}")
            } finally {
                _isLoading.value = false
            }

            withContext(Dispatchers.Main) {
                onDone?.invoke(ok)
            }
        }
    }

    fun openPlayerData(
        context: Context,
        folder: String,
        onSuccess: Runnable? = null,
        forceReload: Boolean = false,
    ) {
        AuditLog.record(context, getString(R.string.audit_open_player), folder)
        when {
            isSafMode() -> loadPlayerDataViaSaf(context, folder, onSuccess, forceReload)
            onSuccess == null -> loadPlayerData(context, folder, forceReload)
            else -> {
                // 与 loadPlayerDataViaSaf 同样用 pendingSidebarTask 承载后续任务
                pendingSidebarTask = onSuccess
                loadPlayerData(context, folder, forceReload)
            }
        }
    }

    // ============================================
    // 加载 level.dat
    // ============================================
    fun loadLevelDat(context: Context, folder: String, forceReload: Boolean = false) {
        val evm = editorVM ?: return

        /*
         * forceReload 时不先把当前内容塞进会话缓存（2026-12-17）。
         *
         * 否则刚读出来的是磁盘上的新数据，下一秒又被旧缓存盖回去 ——
         * 「重新拉取」就白做了。未保存的改动本来就已经由草稿自动保存
         * 独立落盘，不依赖这次 saveSession。
         */
        if (!forceReload) {
            evm.saveSession(currentWorkingDbPath)
            persistSession(context)
        } else {
            evm.dropSession("level.dat")
        }

        val isNewWorld = (lastLoadedWorldFolder == null || lastLoadedWorldFolder != folder)
        if (isNewWorld) {
            evm.reset()
            lastLoadedWorldFolder = folder
        } else if (!forceReload && evm.tryRestoreSession("level.dat")) return

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.status_loading_level_dat)
            try {
                val worldPath = resolveWorldPath(folder)
                val src = "${worldPath}level.dat"
                val destFile = File(worksDir(context), MainActivity.LEVEL_DAT_NAME)
                if (destFile.exists()) destFile.delete()

                var success = copyFileNative(File(src), destFile)
                if (!success && canReadRestrictedDirs()) {
                    val bridgeDir = File(MainActivity.BRIDGE_ROOT)
                    if (!bridgeDir.exists()) bridgeDir.mkdirs()
                    val bridgeFile = MainActivity.BRIDGE_ROOT + "level.dat"
                    runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${MainActivity.BRIDGE_ROOT}\"")).waitFor()
                    runShizukuCmd(arrayOf("sh", "-c", "cp \"$src\" \"$bridgeFile\"")).waitFor()
                    runShizukuCmd(arrayOf("sh", "-c", "chmod 777 \"$bridgeFile\"")).waitFor()
                    val bF = File(bridgeFile)
                    if (bF.exists()) { copyFile(bF, destFile); success = true }
                }

                if (!success) throw Exception("Failed to copy level.dat")

                currentWorkingFileOrDir = destFile.absolutePath

                val json = BedrockParser.parse(destFile.absolutePath)

                evm.setEditingPlayer(false)
                evm.setTargetKey(null)

                evm.setRawNbtData(json)  // 内部赋值
                evm.nbtDataCache["level.dat"] = json
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.currentListData = json
                evm.updatePathTitle()

                // 进入编辑态：启动草稿自动保存并记录原始数据
                onEditStarted(context, "level.dat", json)

                // 更新世界信息
                updateWorldInfoFromNbt(json)

                _currentWorldFolder.value = folder
                _isLoading.value = false
                _toastMessage.value = getString(R.string.msg_loaded_level_dat)
            } catch (e: Exception) {
                AppLogger.error("LoadLevelDat", "Load level.dat failed", e)
                _isLoading.value = false
                _errorMessage.value = e.message ?: getString(R.string.label_sub_load_failed)
            }
        }
    }

    // ============================================
    // 加载玩家数据
    // ============================================

    fun loadPlayerDataViaSaf(
        context: Context,
        folderName: String,
        onSuccess: Runnable? = null,
        forceReload: Boolean = false,
    ) {
        val evm = editorVM ?: return
        if (!forceReload) {
            evm.saveSession(currentWorkingDbPath)
            persistSession(context)
        } else {
            evm.dropSession("~local_player")
        }
        if (!forceReload && onSuccess == null && evm.tryRestoreSession("~local_player")) return

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = NbtTranslator.getString(R.string.msg_loading_player)
            try {
                val treeUri = safTreeUri ?: throw Exception("SAF URI is null")
                val treeDoc = DocumentFile.fromTreeUri(context, treeUri)
                    ?: throw Exception("Invalid tree URI")
                val worldFolder = treeDoc.findFile(folderName)
                    ?: throw Exception("World folder not found: $folderName")
                val dbFolder = worldFolder.findFile("db")
                    ?: throw Exception("db folder not found")

                val uniqueId = System.currentTimeMillis().toString()
                val workDir = File(worksDir(context), "working_db_$uniqueId")
                if (!workDir.exists()) workDir.mkdirs()

                // 递归从 SAF 复制 db 文件夹
                safCopyDirectory(context, dbFolder, workDir)

                cleanLevelDbMeta(workDir)
                currentWorkingDbPath = workDir.absolutePath

                val dbManager = PlayerDbManager(workDir.absolutePath)
                val data = dbManager.readLocalPlayer()
                dbManager.close()

                val playerDataObj = BedrockParser.parseBytes(data)
                evm.setEditingPlayer(true)
                evm.setTargetKey("~local_player")
                evm.setRawNbtData(playerDataObj)
                evm.nbtDataCache["~local_player"] = playerDataObj
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.updatePathTitle()

                // 进入编辑态：启动草稿自动保存并记录原始数据
                onEditStarted(context, "~local_player", playerDataObj)

                _currentWorldFolder.value = folderName
                _isLoading.value = false
                _toastMessage.value = NbtTranslator.getString(R.string.toast_player_loaded_success)
                onSuccess?.let { pendingSidebarTask = it }

            } catch (e: Exception) {
                _isLoading.value = false
                _errorMessage.value = e.message
                if (e.message?.contains("DB_CORRUPT") == true) {
                    currentWorkingDbPath?.let { dbPath ->
                        _errorMessage.value = "DB_CORRUPT:$dbPath:$folderName"
                    }
                }
            }
        }
    }

    /**
     * 保存前的「存档被外部改过吗」检查（2026-12-03）。
     *
     * ## 为什么要在写回前再查一次
     * 打开存档时查过，但用户完全可能：
     *   打开编辑器 → 切到游戏玩了一会儿 → 切回来点保存
     * 此时手里的副本已经落后，直接写回会**覆盖掉游戏里的进度**。
     * 那一步不可逆 —— 所以宁可多问一句。
     *
     * ## 为什么用 suspend
     * 要算指纹（读几个文件），不能在主线程做；
     * 但调用方是 UI 层，需要结果才能弹窗。suspend 正好两边都满足。
     *
     * @return true = 游戏侧确实改过；false = 没改过，或者无法判断
     */
    suspend fun isWorldChangedSinceSession(context: Context, folder: String): Boolean {
        if (!SessionPrefs.keepSession(context)) return false

        val dbPath = currentWorkingDbPath ?: return false
        val workName = File(dbPath).name
        val meta = SessionStore.read(worksDir(context), workName) ?: return false

        // 元数据里记了这条副本属于哪个存档；对不上说明当前编辑的不是它
        if (meta.worldFolder != folder) return false

        return withContext(Dispatchers.IO) {
            val worldDir = File(resolveWorldPath(folder))
            SessionChecker.check(context, worldDir, meta) is SessionChecker.Result.Changed
        }
    }

    /**
     * 尝试复用已有的工作副本（2026-12-03）。
     *
     * ## 为什么要复用
     * 每次打开存档都要把整个 `db/` 复制一遍 —— 几十 MB 到几百 MB，
     * 走 Shizuku 时还要等一次远程进程。保留会话的意义就在于省掉这一步：
     * 上次的副本还在，直接接着改。
     *
     * ## 什么时候不能复用
     * 1. 开关没开 → 不查
     * 2. 找不到匹配的副本 → 没有可复用的
     * 3. 副本目录不完整（没有 CURRENT）→ 上一个会话写到一半崩了
     *
     * ## 复用时必须做的检查
     * 游戏可能在我们离开的这段时间里写了这个存档。
     * 直接复用会拿到过期数据，所以要先 `SessionChecker.check`。
     * 判定结果**不在这里弹窗** —— 后台线程不碰 UI，
     * 把结论返回给调用方（Activity）去问用户。
     *
     * @return 可复用的副本；null 表示需要重新复制
     */
    private fun findReusableSession(
        context: Context,
        worldFolder: String,
        basePath: String,
    ): Pair<File, SessionStore.SessionMeta>? {
        /*
         * ⚠️ 这里**不再**检查「保留会话」开关（2026-12-18）。
         *
         * 地图页自己复制出来的 `working_db_map_*` 现在也登记了元数据
         * （[registerSessionCopy]）。如果还看那个开关，
         * 「关着开关 + 先开地图 + 再点编辑玩家」就会无视现成的副本，
         * 再整份复制一遍 —— 正是用户报的重复。
         *
         * 复用本来就不会丢掉任何东西：目录是游戏侧的完整快照，
         * 且下面的 SessionChecker 会先确认游戏没改过才采用。
         * 开关只该决定「要不要**留住**副本」，不该决定
         * 「眼前这份能不能用」。
         */
        val works = worksDir(context)
        val hit = SessionStore.findForWorld(works, worldFolder, basePath) ?: return null
        val (dir, meta) = hit

        // 副本必须看起来是个完整的 LevelDB：至少要有 CURRENT
        if (!File(dir, "CURRENT").exists()) {
            AppLogger.warn("Session", "副本不完整（缺 CURRENT），丢弃：${dir.name}")
            deleteRecursive(dir)
            SessionStore.delete(works, dir.name)
            return null
        }

        AppLogger.info("Session", "复用工作副本：${dir.name}（$worldFolder @ $basePath）")
        return dir to meta
    }

    /**
     * 给刚建好的工作副本写元数据。
     *
     * baseline 取的是**游戏侧当前**的指纹（不是副本的）——
     * 因为要回答的是「游戏在之后有没有动过」，基准当然是打开的那一刻。
     */
    private fun writeSessionMeta(
        context: Context,
        workDir: File,
        worldFolder: String,
        worldName: String,
        basePath: String,
        ownerPackage: String,
        worldDir: File,
    ) {
        val snap = SessionChecker.snapshot(context, worldDir)
        SessionStore.write(
            worksDir = worksDir(context),
            workDirName = workDir.name,
            worldFolder = worldFolder,
            worldName = worldName,
            basePath = basePath,
            ownerPackage = ownerPackage,
            baselineQuick = snap.quick,
            baselineDeep = snap.deep,
        )
    }

    fun loadPlayerData(context: Context, folder: String, forceReload: Boolean = false) {
        val evm = editorVM ?: return
        if (!forceReload) {
            evm.saveSession(currentWorkingDbPath)
            persistSession(context)
        } else {
            evm.dropSession("~local_player")
        }
        if (!forceReload && evm.tryRestoreSession("~local_player")) return

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.msg_loading_player)
            try {
                val worldDir = File(resolveWorldPath(folder))
                val srcPath = File(worldDir, "db").absolutePath
                val srcDirFile = File(srcPath)

                // 打开前先修一次归属：老版本留下的 root:root 坏档靠这个救回来
                repairWorldOwnership(srcPath)


                // 打开前先修一次归属：老版本留下的 root:root 坏档靠这个救回来
                repairWorldOwnership(srcPath)


                val canUseShizuku = canReadRestrictedDirs()
                var useNative = false
                if (srcDirFile.exists() && srcDirFile.canRead() && srcDirFile.listFiles() != null) {
                    useNative = true
                } else if (!canUseShizuku) {
                    // issue #6：给出可操作的提示，而不是笼统的「需要 Shizuku」
                    throw Exception(getString(R.string.msg_read_denied, srcPath))
                }

                // 清理锁
                try {
                    if (useNative) File(srcDirFile, "LOCK").delete()
                    else {
                        val p = runShizukuCmd(arrayOf("sh", "-c", "ls \"$srcPath/LOCK\""))
                        if (p.waitFor() == 0) runShizukuCmd(arrayOf("sh", "-c", "rm -f \"$srcPath/LOCK\"")).waitFor()
                    }
                } catch (_: Exception) {}

                /*
                 * ── 会话保留：优先复用上次的工作副本（2026-12-03）──
                 *
                 * 开关打开且找到匹配副本时，跳过下面几十 MB 的复制。
                 *
                 * 复用条件除了「同一个存档」，还要求**游戏侧没有改过**。
                 * 判定不通过时不做任何决定 —— 交给 UI 去问用户
                 * （后台线程不能弹窗）。这里先把结论记下来，
                 * 后续流程照常走「复制一份新的」，最坏情况只是多拷一次。
                 */
                val worldBase = currentWorldBase()
                val rootPath = resolveWorldPath(folder)
                val worldFolderName = folder
                val ownerPkg = PackageResolver.packageOfPath(rootPath)

                val reusable = findReusableSession(context, worldFolderName, worldBase)
                if (reusable != null) {
                    val (dir, meta) = reusable
                    val state = SessionChecker.check(context, worldDir, meta)
                    when (state) {
                        is SessionChecker.Result.Unchanged -> {
                            /*
                             * 直接复用：把 currentWorkingDbPath 指过去，
                             * 后面读库的代码一行都不用改。
                             *
                             * 仍然要 cleanLevelDbMeta —— 上个会话可能留下了
                             * LOCK / LOG 这类不该被打开的元数据。
                             */
                            cleanLevelDbMeta(dir)
                            currentWorkingDbPath = dir.absolutePath
                            AppLogger.info("Session", "复用会话，跳过 db 复制：${dir.name}")

                            // 复用后立刻走「读出玩家数据」那一段
                            val dbManager = PlayerDbManager(dir.absolutePath)
                            val data = dbManager.readLocalPlayer()
                            dbManager.close()

                            val playerDataObj = BedrockParser.parseBytes(data)
                            evm.setEditingPlayer(true)
                            evm.setTargetKey("~local_player")
                            evm.setRawNbtData(playerDataObj)
                            evm.nbtDataCache["~local_player"] = playerDataObj
                            evm.navigationStack.clear()
                            evm.pathStack.clear()
                            evm.scrollPositionStack.clear()
                            evm.updatePathTitle()
                            onEditStarted(context, "~local_player", playerDataObj)

                            _currentWorldFolder.value = folder
                            _isLoading.value = false
                            _toastMessage.value = getString(R.string.toast_player_loaded_success)
                            return@launch
                        }

                        is SessionChecker.Result.Changed -> {
                            /*
                             * 游戏侧改过 —— 放弃这份旧副本，重新复制。
                             *
                             * 为什么不在这里问用户：
                             * 问需要弹窗，必须回到主线程；而「问完再继续」
                             * 会让整个加载流程停住。折中做法是**先用新的**，
                             * 由 UI 在加载完成后提示「检测到游戏里更新过，
                             * 已为你重新读取」。
                             *
                             * 这样至少不会用过期数据覆盖游戏进度 ——
                             * 那是不可逆的。
                             */
                            AppLogger.info("Session", "副本已过期（游戏改动过），重新复制")
                            deleteRecursive(dir)
                            SessionStore.delete(worksDir(context), dir.name)
                        }
                    }
                }

                val uniqueId = System.currentTimeMillis().toString()
                val workDir = File(worksDir(context), "working_db_$uniqueId")
                val appPrivatePath = workDir.absolutePath

                if (useNative) {
                    if (!workDir.exists()) workDir.mkdirs()
                    smartCopy(srcDirFile, workDir)
                } else {
                    val bridgePath = MainActivity.BRIDGE_ROOT + "load_db_$uniqueId"
                    runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${MainActivity.BRIDGE_ROOT}\"")).waitFor()
                    createNoMedia()
                    runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$bridgePath\"")).waitFor()
                    runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"$bridgePath\"")).waitFor()

                    val cmd = "cp -rf \"$srcPath/.\" \"$bridgePath/\""
                    val pCopy = runShizukuCmd(arrayOf("sh", "-c", cmd))
                    val exitCode = pCopy.waitFor()
                    if (exitCode != 0) {
                        val err = BufferedReader(InputStreamReader(pCopy.errorStream)).readText()
                        throw Exception(getString(R.string.text_shizuku_copy_error, exitCode, err))
                    }
                    runShizukuCmd(arrayOf("sh", "-c", "chmod -R 777 \"$bridgePath\"")).waitFor()
                    val bridgeDir = File(bridgePath)
                    if (!bridgeDir.exists() || bridgeDir.list().isNullOrEmpty())
                        throw Exception(getString(R.string.text_source_dir_empty, srcPath))
                    if (!workDir.exists()) workDir.mkdirs()
                    smartCopy(bridgeDir, workDir)
                    runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$bridgePath\"")).waitFor()
                }

                cleanLevelDbMeta(workDir)

                currentWorkingDbPath = appPrivatePath

                /*
                 * 写会话元数据（2026-12-03）。
                 *
                 * 放在「复制完成、读库之前」：
                 * baseline 必须是游戏侧此刻的状态，晚于此点算出来的
                 * 基准会被我们自己的写入污染。
                 */
                writeSessionMeta(
                    context = context,
                    workDir = workDir,
                    worldFolder = worldFolderName,
                    worldName = worldFolderName,
                    basePath = worldBase,
                    ownerPackage = ownerPkg.orEmpty(),
                    worldDir = worldDir,
                )

                val dbManager = PlayerDbManager(appPrivatePath)
                val data = dbManager.readLocalPlayer()
                dbManager.close()

                val playerDataObj = BedrockParser.parseBytes(data)

                evm.setEditingPlayer(true)
                evm.setTargetKey("~local_player")
                evm.setRawNbtData(playerDataObj)
                evm.nbtDataCache["~local_player"] = playerDataObj
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.updatePathTitle()

                // 进入编辑态：启动草稿自动保存并记录原始数据
                onEditStarted(context, "~local_player", playerDataObj)

                _currentWorldFolder.value = folder
                _isLoading.value = false
                _toastMessage.value = getString(R.string.toast_player_loaded_success)
            } catch (e: Exception) {
                AppLogger.error("LoadPlayer", "Load player failed", e)
                _isLoading.value = false
                _errorMessage.value = e.message
                // 数据库损坏
                if (e.message?.contains("DB_CORRUPT") == true) {
                    currentWorkingDbPath?.let { dbPath ->
                        _errorMessage.value = "DB_CORRUPT:$dbPath:$folder"
                    }
                }
            }
        }
    }

    // ============================================
    // 加载指定 Key
    // ============================================
    fun loadSpecificKey(context: Context, keyName: String, forceReload: Boolean = false) {
        val evm = editorVM ?: return
        if (!forceReload) {
            evm.saveSession(currentWorkingDbPath)
            persistSession(context)
            if (evm.tryRestoreSession(keyName)) return
        } else {
            /*
             * 用户主动「重新解析」：两个缓存都要清（2026-12-17）。
             *
             * 会话缓存救的是展开状态，nbtDataCache 救的是解析开销，
             * 但两者都会让「重新读盘」变成读内存。
             */
            evm.dropSession(keyName)
        }
        if (!forceReload && evm.nbtDataCache.containsKey(keyName)) {
            evm.setTargetKey(keyName)
            evm.setEditingPlayer(true)
            evm.setRawNbtData(evm.nbtDataCache[keyName])
            evm.navigationStack.clear()
            evm.pathStack.clear()
            evm.scrollPositionStack.clear()
            evm.updatePathTitle()
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                currentWorkingDbPath?.let { File(it, "LOCK").delete() }
                val dbPath = currentWorkingDbPath ?: throw Exception(getString(R.string.text_db_path_is_null))
                val db = PlayerDbManager(dbPath)
                val data: ByteArray
                try {
                    data = db.readSpecificKey(keyName)
                } catch (e: Exception) {
                    db.close()
                    _isLoading.value = false
                    _offerCreateKey.value = keyName
                    return@launch
                }
                db.close()
                val jsonData = BedrockParser.parseBytes(data)

                evm.setTargetKey(keyName)
                evm.setEditingPlayer(true)
                evm.setRawNbtData(jsonData)
                evm.nbtDataCache[keyName] = jsonData
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.updatePathTitle()

                // 进入编辑态：启动草稿自动保存并记录原始数据
                onEditStarted(context, keyName, jsonData)
                _isLoading.value = false
                _toastMessage.value = getString(R.string.toast_loaded, keyName)
            } catch (e: Exception) {
                AppLogger.error("LoadKey", "Load key $keyName failed", e)
                _isLoading.value = false
                _errorMessage.value = getString(R.string.err_load_failed_with_msg, e.message)
            }
        }
    }

    fun createNewGlobalData(keyName: String?) {
        val evm = editorVM ?: return
        val emptyNbt = JsonObject()
        evm.setTargetKey(keyName)
        evm.setEditingPlayer(true)
        evm.setRawNbtData(emptyNbt)
        evm.navigationStack.clear()
        evm.pathStack.clear()
        evm.scrollPositionStack.clear()
        evm.updatePathTitle()
    }

    // ============================================
    // 保存
    // ============================================
    /**
     * @param sourceDbPath 从哪个目录读「旧的完整库」来生成新副本。
     *   null = 用 [currentWorkingDbPath]（主页编辑链路的默认）。
     *
     *   地图页要传这个：它的会话工作在 `Works/working_db_map_*` 里，
     *   从来不设 currentWorkingDbPath —— 不传就会撞上
     *   「数据库路径为空」（用户 2026-12-08 实测）。
     */
    fun saveAndPushBack(
        context: Context,
        dataToSave: JsonObject?,
        folder: String,
        sourceDbPath: String? = null,
    ) {
        AuditLog.record(context, getString(R.string.audit_save_world), folder)
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.status_saving)
            _progressMessage.value = getString(R.string.status_backup_save, 0)
            try {
                // 备份阶段占进度 0~50%；createBackup 内部会随拷贝字节往上推
                val backed = createBackup(context, folder)
                // 备份阶段结束（跳过节流时直接落到 50%），接着是写回存档 50~100%
                _progressMessage.value =
                    getString(R.string.status_backup_save, if (backed) 50 else 50)
                val evm = editorVM ?: throw Exception(getString(R.string.msg_editorvm_missing))

                if (evm.isEditingPlayer.value) {
                    val dbPath = sourceDbPath ?: currentWorkingDbPath
                        ?: throw Exception(getString(R.string.text_db_path_is_null))
                    val oldWorkDir = File(dbPath)
                    if (!oldWorkDir.exists()) throw Exception(getString(R.string.label_sub_workdir_lost))

                    val uniqueId = System.currentTimeMillis().toString()
                    val newWorkDir = File(worksDir(context), "working_db_$uniqueId")
                    smartCopy(oldWorkDir, newWorkDir)
                    cleanLevelDbMeta(newWorkDir)

                    // 先把当前正在编辑的数据写入缓存，确保不遗漏
                    val currentKey = evm.currentTargetKey.value
                    AppLogger.info("ListDebug", "saveAndPushBack(玩家): currentKey=$currentKey, dataToSave keys=${dataToSave?.keySet()?.joinToString(",") { it } ?: "null"}")
                    if (currentKey != null && dataToSave != null) {
                        evm.nbtDataCache[currentKey] = dataToSave
                        AppLogger.info("ListDebug", "saveAndPushBack(玩家): nbtDataCache[$currentKey] 已更新为 dataToSave")
                    } else {
                        AppLogger.warn("ListDebug", "saveAndPushBack(玩家): currentKey=$currentKey 或 dataToSave=null，未更新缓存!")
                    }

                    // 遍历缓存，写入全部修改过的数据
                    val db = PlayerDbManager(newWorkDir.absolutePath)

                    // 确保把 DB 中所有已修改的数据都写回（包括拼图生成的地图）
                    val allKeys = mutableSetOf<String>()
                    allKeys.addAll(evm.nbtDataCache.keys.filterNotNull())
// 从 DB 中扫描所有已知 key
                    try {
                        allKeys.addAll(db.listMapKeys())
                        allKeys.addAll(db.listVillageKeys())
                        allKeys.addAll(db.listPlayerKeys())
                    } catch (e: Exception) { AppLogger.warn("World", "列举 DB 键失败，列表可能缺项: ${e.message}") }

// 遍历写入
                    for (key in allKeys) {
                        val data = evm.nbtDataCache[key]
                        if (data != null) {
                            val bytes = BedrockParser.writeToBytes(data)
                            db.writeSpecificKey(key, bytes)
                            AppLogger.info("ListDebug", "写DB(遍历allKeys): key=$key, bytes=${bytes.size}, keys=${data.keySet().joinToString(",") { it }}")
                        }
                    }

                    for ((key, data) in evm.nbtDataCache) {
                        if (key != null && data != null) {
                            val bytes = BedrockParser.writeToBytes(data)
                            db.writeSpecificKey(key, bytes)
                            AppLogger.info("ListDebug", "写DB(遍历缓存): key=$key, bytes=${bytes.size}, keys=${data.keySet().joinToString(",") { it }}")
                        }
                    }

                    db.close()

                    verifyTargetBelongsToWorld(folder)?.let { throw Exception(it) }
                    val mcDbPath = "${resolveWorldPath(folder)}db/"
                    val mcDbDir = File(mcDbPath)

                    // issue #6：按「可写性」决定写入方式，而不是单纯看有没有 Shizuku
                    // 1) 先尝试直接文件写入（Download/games 等公共目录可写）
                    var savedDirectly = false
                    // 2) 直接写：写回阶段占进度 50~100%
                    if (canWriteDirectly(mcDbDir)) {
                        try {
                            copyDirectoryMetered(newWorkDir, mcDbDir) { done, total ->
                                val half = if (total > 0) (done * 100 / total).toInt() / 2 else 50
                                _progressMessage.value =
                                    getString(R.string.status_backup_save, 50 + half.coerceIn(0, 50))
                            }
                            savedDirectly = true
                            AppLogger.info("Save", R.string.log_save_player_direct_ok, mcDbPath)
                        } catch (e: Exception) {
                            AppLogger.warn("Save", R.string.log_save_fail_try_shizuku, e.message)
                        }
                    }

                    // 2) SAF 模式：目标路径是 content://，File 与 Shizuku 都无效 -> 走 DocumentFile
                    //    ⚠️ 失败必须抛错。绝不能像原来那样「发个命令就当成功」，那是数据丢失。
                    if (!savedDirectly && isSafMode()) {
                        val worldDoc = SafIo.worldDirOf(context, safTreeUri!!, folder)
                            ?: throw Exception(getString(R.string.msg_write_denied, mcDbPath))
                        val (safOk, safErr) = SafIo.replaceDirInSaf(context, worldDoc, "db", newWorkDir)
                        if (!safOk) throw Exception(safErr ?: getString(R.string.msg_write_denied, mcDbPath))
                        savedDirectly = true
                        AppLogger.info("Save", R.string.log_save_player_saf_ok, mcDbPath)
                    }

                    // 3) 直接写与 SAF 都不行，且 Shizuku 可用 -> 走桥接
                    if (!savedDirectly) {
                        if (checkShizukuAvailable()) {
                            val bridgeSave = MainActivity.BRIDGE_ROOT + "save_db_$uniqueId"
                            runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${MainActivity.BRIDGE_ROOT}\"")).waitFor()
                            createNoMedia()
                            runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$bridgeSave\"")).waitFor()
                            smartCopy(newWorkDir, File(bridgeSave))

                            // ── 原子替换写回 ────────────────────────────────
                            // 旧写法 `cp -rf "$bridgeSave/." "$dbPath"` 有两个问题：
                            //   1. 只覆盖不清理：新数据比旧数据少文件时旧文件会残留，
                            //      LevelDB 对残留文件敏感，可能导致存档读不出来；
                            //   2. 中途失败时原存档处于「半新半旧」状态，且没有退路。
                            // 现在：写新目录 -> 原目录改名让位 -> 新目录顶上 ->
                            //       成功删旧，失败回滚。任何时刻原存档都在。
                            // 临时目录与 db 同级（同一分区，rename 才保持原子性）
                            val dbParent = File(mcDbPath).parentFile!!.absolutePath
                            val tmpNew = "$dbParent/${PrivilegedExec.TMP_PREFIX}db_new_$uniqueId"
                            val tmpOld = "$dbParent/${PrivilegedExec.TMP_PREFIX}db_old_$uniqueId"



                            // ── 记录原目录的 owner / group ──────────────────
                            // ⚠️ root 用 cp/mv 写出来的文件属于 root:root。
                            //    而 Minecraft 以**它自己的 uid** 运行（实测 10460:10460），
                            //    文件归到 root 之后它连读都读不了 ——
                            //    表现就是「文件都在、大小正常，但进不去」，
                            //    有时还会显示成 4167549952 这种荒谬体积。
                            //
                            //    所以写回后必须把归属还给「该存档原本的拥有者」。
                            //    注意不能写死包名：用户可能装共存版 / 换包名，
                            //    也可能是自定义路径指向别的 app 的私有目录。
                            //    这里统一从路径本身推断。
                            // ⚠️ 顺序很重要，别搞反：
                            //    不能优先读「当前 db 目录」的归属 —— 一旦它已经被
                            //    写坏成 root:root，读回来的就是 0:0，于是每次保存都
                            //    继续 chown 成 0:0，形成自我循环、永远修不好。
                            //    权威来源是「该 app 自己的目录归属」。
                            val ownerPkg = packageNameFromPath(mcDbPath)
                            var targetUid = ""
                            var targetGid = ""

                            // ① 首选：应用自己的 uid/gid（最可靠，且不会被写坏）
                            if (ownerPkg != null) {
                                val appOwner = statOwner("/data/user/0/$ownerPkg")
                                if (appOwner.contains(":")) {
                                    targetUid = appOwner.substringBefore(":")
                                    targetGid = appOwner.substringAfter(":")
                                }
                            }

                            // ② 兜底：识别不出包名时，才参考原 db 目录的归属
                            val ownerInfo = statOwner(mcDbPath)
                            if (targetUid.isEmpty() || targetGid.isEmpty()) {
                                if (ownerInfo.contains(":")) {
                                    targetUid = ownerInfo.substringBefore(":")
                                    targetGid = ownerInfo.substringAfter(":")
                                }
                            }

                            // 兜底 1：读不到原目录归属 -> 用该包名自己的 uid/gid
                            if ((targetUid.isEmpty() || targetGid.isEmpty()) && ownerPkg != null) {
                                val fallback = statOwner("/data/user/0/$ownerPkg")
                                if (fallback.contains(":")) {
                                    targetUid = fallback.substringBefore(":")
                                    targetGid = fallback.substringAfter(":")
                                    AppLogger.warn("Save", "原 db 归属未知，回退到应用目录 $fallback")
                                }
                            }
                            // 兜底 2：路径里根本没有包名（例如 Download 下的导出目录）
                            //         -> 不属于任何 app，保持不动即可，不需要 chown
                            AppLogger.info(
                                "Save",
                                "归属来源 pkg=$ownerPkg  db=$ownerInfo  使用=$targetUid:$targetGid"
                            )


                            // ① 新数据先完整落到同一分区（rename 才能保持原子性）
                            // 用「源/.」+「目标/」的形式：内容直接落进目标，不会多套一层
                            runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$tmpNew\""))
                                .waitFor()
                            val cpNew = runShizukuCmd(
                                arrayOf("sh", "-c",
                                    "mkdir -p \"$tmpNew\" && cp -rf \"$bridgeSave/.\" \"$tmpNew/\"")
                            )

                            var exit = cpNew.waitFor()
                            var cpErr = cpNew.errorStream.bufferedReader().readText().trim()

                            // ①.5 先把归属修好，再顶上。
                            //     在 tmpNew 上 chown 比在最终目录上安全：
                            //     万一失败，归档动作还没发生，原目录完好无损。
                            //     权限位沿用游戏自己的写法（文件 660 / 目录 770）。
                            if (exit == 0 && targetUid.isNotEmpty() && targetGid.isNotEmpty()) {
                                runShizukuCmd(arrayOf("sh", "-c",
                                    "chown -R \"$targetUid:$targetGid\" \"$tmpNew\"")).waitFor()
                                runShizukuCmd(arrayOf("sh", "-c",
                                    "find \"$tmpNew\" -type d -exec chmod 770 {} +")).waitFor()
                                runShizukuCmd(arrayOf("sh", "-c",
                                    "find \"$tmpNew\" -type f -exec chmod 660 {} +")).waitFor()
                                AppLogger.info(
                                    "Save",
                                    "tmp 已归还归属: $targetUid:$targetGid"
                                )
                            } else if (exit == 0) {
                                // 读不到归属但路径确实属于某个 app：
                                // 这时候写下去会得到 root:root 的文件，
                                // 游戏一定读不了 —— 与其写坏，不如明确失败。
                                AppLogger.warn(
                                    "Save",
                                    "读不到归属信息（pkg=$ownerPkg），中止写回"
                                )
                                runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$tmpNew\"")).waitFor()
                                throw Exception(getString(R.string.msg_cannot_restore_owner, ownerPkg ?: mcDbPath))
                            }




                            if (exit == 0) {
                                // ② 原目录让位（改名而不是删除，随时可回滚）
                                runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$tmpOld\"")).waitFor()
                                val mvOld = runShizukuCmd(
                                    arrayOf("sh", "-c", "mv \"$mcDbPath\" \"$tmpOld\"")
                                )
                                if (mvOld.waitFor() != 0) {
                                    exit = 1
                                    cpErr = "mv old failed"
                                } else {
                                    // ③ 新目录顶上
                                    val mvNew = runShizukuCmd(
                                        arrayOf("sh", "-c", "mv \"$tmpNew\" \"$mcDbPath\"")
                                    )
                                    if (mvNew.waitFor() != 0) {
                                        // 回滚：把原目录改回来
                                        runShizukuCmd(
                                            arrayOf("sh", "-c", "mv \"$tmpOld\" \"$mcDbPath\"")
                                        ).waitFor()
                                        exit = 1
                                        cpErr = "mv new failed (rolled back)"
                                    } else {
                                        // ③.45 mv 之后目录名已经变了，
                                        //       再对最终目录本体补一次归属，
                                        //       确保 db/ 自己是 app 的 uid/gid，
                                        //       而不是从 tmpNew 继承来的 root。
                                        if (targetUid.isNotEmpty() && targetGid.isNotEmpty()) {
                                            runShizukuCmd(arrayOf("sh", "-c",
                                                "chown \"$targetUid:$targetGid\" \"${mcDbPath.trimEnd('/')}\"")).waitFor()
                                            runShizukuCmd(arrayOf("sh", "-c",
                                                "chmod 770 \"${mcDbPath.trimEnd('/')}\"")).waitFor()
                                        }

                                        // ③.5 自检：db/ 里必须直接有 CURRENT，

                                        //      否则说明结构错了（例如 db/db/），
                                        //      Minecraft 会读不出来 —— 立刻回滚。
                                        //      LevelDB 每个库都必须有 CURRENT。
                                        val hasCurrent = runShizukuCmd(
                                            arrayOf("sh", "-c", "test -f \"${mcDbPath}CURRENT\"")
                                        ).waitFor() == 0
                                        val hasNested = runShizukuCmd(
                                            arrayOf("sh", "-c", "test -d \"${mcDbPath}db\"")
                                        ).waitFor() == 0
                                        if (!hasCurrent || hasNested) {
                                            AppLogger.warn(
                                                "Save",
                                                "写回结构异常 current=$hasCurrent nested=$hasNested，" +
                                                "回滚到原目录"
                                            )
                                            // 把坏的新目录丢掉，原目录放回去。
                                            //
                                            // ⚠️ 不用 rm -rf mcDbPath：
                                            //    那是真实存档路径，安全策略按设计拒绝删除
                                            //    （见 isSafeDestructiveTarget 的黑名单），
                                            //    强行放行就等于给「路径拼错也照删不误」开口子。
                                            //
                                            // 改用 rename 让位：
                                            //    坏内容 -> tmpNew（临时目录，允许删）
                                            //    原内容 tmpOld -> mcDbPath
                                            // 全程只是改名，任何一步失败都能看出原始数据还在。
                                            runShizukuCmd(
                                                arrayOf("sh", "-c", "rm -rf \"$tmpNew\"")
                                            ).waitFor()
                                            runShizukuCmd(
                                                arrayOf("sh", "-c", "mv \"$mcDbPath\" \"$tmpNew\"")
                                            ).waitFor()
                                            runShizukuCmd(
                                                arrayOf("sh", "-c", "mv \"$tmpOld\" \"$mcDbPath\"")
                                            ).waitFor()
                                            exit = 1
                                            cpErr = "bad db structure (rolled back)"
                                        } else {
                                            // ④ 确实成功了才清理旧副本
                                            runShizukuCmd(
                                                arrayOf("sh", "-c", "rm -rf \"$tmpOld\"")
                                            ).waitFor()
                                        }
                                    }

                                }
                            }
                            if (exit != 0) {
                                val tmpNewLeft = runShizukuCmd(
                                    arrayOf("sh", "-c", "test -d \"$tmpNew\"")
                                ).waitFor() == 0
                                val tmpOldLeft = runShizukuCmd(
                                    arrayOf("sh", "-c", "test -d \"$tmpOld\"")
                                ).waitFor() == 0
                                val dbExists = runShizukuCmd(
                                    arrayOf("sh", "-c", "test -d \"$mcDbPath\"")
                                ).waitFor() == 0
                                AppLogger.warn(
                                    "Save",
                                    "atomic write failed: $cpErr | uid=$targetUid gid=$targetGid" +
                                    " tmpNewLeft=$tmpNewLeft tmpOldLeft=$tmpOldLeft" +
                                    " dbExists=$dbExists path=$mcDbPath"
                                )
                                // 失败时把中间态清干净，避免下次被残留影响
                                runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$tmpNew\"")).waitFor()
                                // 若 db 不存在但 tmpOld 还在，说明在 mv 中途失败，先还原
                                if (!dbExists && tmpOldLeft) {
                                    runShizukuCmd(
                                        arrayOf("sh", "-c", "mv \"$tmpOld\" \"$mcDbPath\"")
                                    ).waitFor()
                                    AppLogger.info("Save", "已把原目录从 tmpOld 还原")
                                } else if (dbExists && tmpOldLeft) {
                                    runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$tmpOld\"")).waitFor()
                                }
                            }

                            runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"$bridgeSave\"")).waitFor()

                            // 必须检查退出码：非 0 时数据其实没写进去，绝不能提示成功
                            if (exit != 0) {
                                AppLogger.warn("Save", "shizuku cp failed exit=$exit err=$cpErr")
                                // 区分「Shizuku 压根写不了」和「这条命令本身失败」，
                                // 因为前者在小米/HyperOS 上很常见（USB 调试安全设置没开），
                                // 提示要能直接指到解决办法。
                                // 文案要跟着当前模式走：root 模式下不该提 Shizuku
                                val canWrite = canShizukuWrite(mcDbDir)
                                throw Exception(
                                    when {
                                        PrivilegedExec.mode() == PrivilegedExec.Mode.ROOT && !canWrite ->
                                            getString(R.string.msg_root_cannot_write, mcDbPath)
                                        PrivilegedExec.mode() == PrivilegedExec.Mode.ROOT ->
                                            getString(R.string.msg_write_denied_root, mcDbPath)
                                        !canWrite ->
                                            getString(R.string.msg_shizuku_cannot_write, mcDbPath)
                                        else ->
                                            getString(R.string.msg_write_denied, mcDbPath)
                                    }
                                )

                            }
                            AppLogger.info("Save", R.string.log_save_player_shizuku_ok, mcDbPath)
                        } else {
                            // 4) 都不行 -> 明确报错，提示用户处理权限/换路径
                            throw Exception(getString(R.string.msg_write_denied, mcDbPath))
                        }
                    }

                    /*
                     * 通知地图页：它如果正借用这个旧目录，必须先放掉
                     * （2026-12-18）。否则我们这边把人家的工作副本删了，
                     * 地图那边还握着已删除目录的 LevelDB 句柄。
                     */
                    onSharedWorkingReplaced?.invoke(oldWorkDir.absolutePath)
                    deleteRecursive(oldWorkDir)
                    currentWorkingDbPath = newWorkDir.absolutePath
                    // 已成功写回磁盘，会话不再需要
                    onSavedSuccessfully(context, evm.currentTargetKey.value)
                    _toastMessage.value = getString(R.string.toast_player_saved)
                } else {
                    if (currentWorkingFileOrDir == null) {
                        val f = File(worksDir(context), MainActivity.LEVEL_DAT_NAME)
                        currentWorkingFileOrDir = f.absolutePath
                    }
                    BedrockParser.write(dataToSave, currentWorkingFileOrDir)

                    val workingFile = File(currentWorkingFileOrDir!!)
                    verifyTargetBelongsToWorld(folder)?.let { throw Exception(it) }
                    val targetPath = "${resolveWorldPath(folder)}level.dat"
                    val targetFile = File(targetPath)

                    // issue #6：先试直接写，失败再用 Shizuku，都不行给明确提示
                    var success = copyFileNative(workingFile, targetFile)
                    if (success) {
                        AppLogger.info("Save", R.string.log_save_level_direct_ok, targetPath)
                    }

                    // SAF 模式：content:// 路径 File 写不了，改用 DocumentFile 覆盖
                    if (!success && isSafMode()) {
                        val worldDoc = SafIo.worldDirOf(context, safTreeUri!!, folder)
                            ?: throw Exception(getString(R.string.msg_write_denied, targetPath))
                        val (safOk, safErr) = SafIo.replaceFileInSaf(
                            context, worldDoc, MainActivity.LEVEL_DAT_NAME, workingFile
                        )
                        if (!safOk) throw Exception(safErr ?: getString(R.string.msg_write_denied, targetPath))
                        success = true
                        AppLogger.info("Save", R.string.log_save_level_saf_ok, targetPath)
                    }

                    if (!success && checkShizukuAvailable()) {
                        // Shizuku 降级
                        val bridgeFile = MainActivity.BRIDGE_ROOT + "level.dat"
                        File(MainActivity.BRIDGE_ROOT).mkdirs()
                        copyFile(workingFile, File(bridgeFile))
                        val cp = runShizukuCmd(arrayOf("sh", "-c", "cp \"$bridgeFile\" \"$targetPath\""))
                        // 必须检查退出码：原来无条件 success = true，cp 失败也会提示「已保存」
                        if (cp.waitFor() == 0) {
                            success = true
                            AppLogger.info("Save", R.string.log_save_level_shizuku_ok, targetPath)
                        } else {
                            AppLogger.warn("Save", R.string.log_save_level_shizuku_failed, targetPath)
                        }
                    }

                    if (!success) {
                        throw Exception(getString(R.string.msg_write_denied, targetPath))
                    }
                    // 已成功写回磁盘，会话不再需要
                    onSavedSuccessfully(context, "level.dat")
                    _toastMessage.value = getString(R.string.toast_level_dat_saved)
                }
                _isLoading.value = false
            } catch (e: Exception) {
                AppLogger.error("Save", "Save failed", e)
                _isLoading.value = false
                _errorMessage.value = getString(R.string.msg_save_failed_with_details, "${e.javaClass.simpleName}: ${e.message}\n${e.stackTraceToString()}")
            }
        }
    }

    /** 备份进度回调：(已拷字节, 总字节)，用于在进度框里显示百分比 */
    private fun backupProgress(tag: String): (Long, Long) -> Unit = { done, total ->
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        // 备份阶段占总进度的一半（0~50%），写回阶段占另一半
        val overall = (pct / 2).coerceIn(0, 50)
        _progressMessage.value = getString(R.string.status_backup_save, overall)
    }

    /**
     * 保存前留一份快照。
     *
     * 是否真的备份由 [BackupSettings] 决定（对齐草稿箱的可配置策略）：
     * - 总开关关闭 → 跳过
     * - 同一存档 + 同一类型，距上次备份不足节流间隔 → 跳过
     * - 备份后按上限删最旧（按类型分别计数）
     *
     * @param force true = 忽略开关与节流，强制备份（用于「恢复备份前先保底」）
     * @return 是否真的产生了备份
     */
    private fun createBackup(context: Context, folderName: String, force: Boolean = false): Boolean {
        try {
            val evm = editorVM ?: return false
            val isPlayer = evm.isEditingPlayer.value

            if (!force) {
                if (!BackupSettings.isAutoEnabled(context)) return false
                if (!BackupSettings.isDueForBackup(context, folderName, isPlayer)) {
                    AppLogger.info("Backup", R.string.log_backup_throttled, folderName, isPlayer.toString())
                    return false
                }
            }

            val backupRoot = File(backupsDir(context), folderName)
            if (!backupRoot.exists()) backupRoot.mkdirs()
            val ts = BackupSettings.newTimestamp()

            if (isPlayer) {
                val dbPath = currentWorkingDbPath ?: return false
                val srcDb = File(dbPath)
                if (!srcDb.exists() || !srcDb.isDirectory) return false
                val dst = File(backupRoot, "db_$ts")
                if (useMultiThread) {
                    // 走多线程拷贝（带字节进度）
                    copyDirectoryParallel(srcDb, dst, resolveThreadCountFor(srcDb)) { done, total ->
                        backupProgress("db")(done, total)
                    }
                } else {
                    copyDirectoryMetered(srcDb, dst) { done, total -> backupProgress("db")(done, total) }
                }
            } else {
                val src = File(worksDir(context), MainActivity.LEVEL_DAT_NAME)
                if (!src.exists() || !src.isFile) return false
                val total = src.length()
                copyFileNative(src, File(backupRoot, "level_$ts.dat"))
                backupProgress("level")(total, total)
            }

            // 超出上限就删最旧（按类型分别计数）
            BackupSettings.prune(context, folderName, isPlayer)
            AuditLog.record(
                context,
                getString(R.string.audit_backup_created),
                folderName,
                if (isPlayer) "db_$ts" else "level_$ts.dat",
            )
            return true
        } catch (e: Exception) {
            Log.e("WorldVM", "Backup failed", e)
            return false
        }
    }

    /** 按目录规模算线程数（备份用，逻辑与 smartCopy 一致） */
    private fun resolveThreadCountFor(src: File): Int {
        val (bytes, count) = measureTree(src)
        return resolveThreadCount(bytes, count)
    }

    // ============================================
    // 缓存管理
    // ============================================
    fun scanCache(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = worksDir(context)
            if (!dir.exists()) dir.mkdirs()
            val files = dir.listFiles()
            val list = mutableListOf<CacheItem>()
            if (files != null) {
                files.sortByDescending { it.lastModified() }
                for (f in files) list.add(CacheItem(f, f.name, f.isDirectory))
            }
            _cacheList.value = list
        }
    }

    fun deleteCacheItem(item: CacheItem, context: Context? = null) {
        context?.let { AuditLog.record(it, getString(R.string.audit_delete_cache), item.name) }
        deleteRecursive(item.file)
    }

    fun clearAllCache(context: Context) {
        AuditLog.record(context, getString(R.string.audit_clear_cache))
        val dir = worksDir(context)
        /*
         * 全清之前先通知地图页（2026-12-18）：它可能正借用这里的
         * working_db_*（或认领了地图副本），目录被删后句柄就悬空了。
         *
         * 光发 currentWorkingDbPath 不够 —— 地图可能借的是自己的副本，
         * 而编辑器还没点过「编辑玩家」（currentWorkingDbPath == null）。
         * 所以传 null 就表示「我这一整片都要清」，地图页自己去判断
         * 会话目录在不在里面。
         */
        onSharedWorkingReplaced?.invoke(currentWorkingDbPath)
        dir.listFiles()?.forEach { deleteRecursive(it) }
        currentWorkingDbPath = null
        currentWorkingFileOrDir = null
        lastLoadedWorldFolder = null
        _cacheList.value = emptyList()
    }

    // ============================================
    // 备份管理
    // ============================================
    fun scanBackups(context: Context, folderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // 世界名：读原存档的 levelname.txt（存档已删则保持 null，UI 显示文件夹名）
            _backupWorldName.value = try {
                getWorldRealName(context, folderName)
            } catch (_: Exception) {
                null
            }

            val dir = File(backupsDir(context), folderName)
            if (!dir.exists()) {
                _backupList.value = emptyList()
                _backupScanDone.trySend(emptyList())
                return@launch
            }
            val files = dir.listFiles() ?: emptyArray()
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            // 备份文件名由 createBackup 生成：level_<ts>.dat / db_<ts>
            // 时间从**文件名**解析 —— 目录的 lastModified 对备份目录毫无意义
            // （之前就因此显示成「文件夹被改动的时间」）
            val parsed = files.map { f ->
                val isPlayer = f.name.startsWith("db_")
                val ts = parseBackupTimestamp(f.name)
                BackupItem(
                    file = f,
                    name = f.name,
                    time = if (ts > 0) sdf.format(Date(ts)) else sdf.format(Date(f.lastModified())),
                    isDirectory = f.isDirectory,
                    isPlayerData = isPlayer,
                    timestamp = if (ts > 0) ts else f.lastModified()
                )
            }.sortedByDescending { it.timestamp }
            _backupList.value = parsed
            // 用事件通道通知 UI：内容与上次相同时 StateFlow 不会发射，走通道才能保证「点一次弹一次」
            _backupScanDone.trySend(parsed)
        }
    }

    /**
     * 从备份文件名解析时间戳（毫秒）。
     * 形如 level_2026-10-10_23-33-39.dat 或 db_2026-10-10_23-21-55
     * @return 0 表示解析失败
     */
    private fun parseBackupTimestamp(fileName: String): Long {
        return try {
            val body = fileName
                .removePrefix("level_").removePrefix("db_")
                .removeSuffix(".dat")
            val fmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault())
            fmt.isLenient = false
            fmt.parse(body)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun restoreBackup(context: Context, backupItem: BackupItem) {
        AuditLog.record(context, getString(R.string.audit_restore_backup), backupItem.name)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val evm = editorVM ?: return@launch
                // 恢复会覆盖当前存档 —— 先给当前状态强制留一份保底快照，
                // 免得「恢复错了就再也回不去」。（force=true：忽略开关与节流）
                runCatching {
                    _progressMessage.value = getString(R.string.status_backup_save, 0)
                    createBackup(context, lastLoadedWorldFolder ?: return@runCatching, force = true)
                }
                if (backupItem.isDirectory) {
                    val uniqueId = System.currentTimeMillis().toString()
                    val restoreDir = File(worksDir(context), "working_db_restore_$uniqueId")
                    deleteRecursive(restoreDir)
                    smartCopy(backupItem.file, restoreDir)
                    File(restoreDir, "LOCK").delete()
                    File(restoreDir, "LOG").delete()
                    File(restoreDir, "LOG.old").delete()
                    currentWorkingDbPath = restoreDir.absolutePath

                    val db = PlayerDbManager(restoreDir.absolutePath)
                    val data = db.readLocalPlayer()
                    db.close()

                    val json = BedrockParser.parseBytes(data)
                    evm.setEditingPlayer(true)
                    evm.setRawNbtData(json)
                    evm.navigationStack.clear()
                    evm.pathStack.clear()
                    evm.scrollPositionStack.clear()
                    evm.updatePathTitle()

                    // 进入编辑态：启动草稿自动保存并记录原始数据
                    onEditStarted(context, "~local_player", json)
                    _toastMessage.value = getString(R.string.toast_player_restored)
                } else {
                    val target = File(worksDir(context), MainActivity.LEVEL_DAT_NAME)
                    copyFileNative(backupItem.file, target)
                    currentWorkingFileOrDir = target.absolutePath

                    val json = BedrockParser.parse(target.absolutePath)
                    evm.setEditingPlayer(false)
                    evm.setTargetKey(null)
                    evm.setRawNbtData(json)
                    evm.nbtDataCache["level.dat"] = json
                    evm.navigationStack.clear()
                    evm.pathStack.clear()
                    evm.scrollPositionStack.clear()
                    evm.currentListData = json
                    evm.updatePathTitle()

                    // 进入编辑态：启动草稿自动保存并记录原始数据
                    onEditStarted(context, "level.dat", json)
                    updateWorldInfoFromNbt(json)
                    _toastMessage.value = getString(R.string.toast_level_restored)
                }
            } catch (e: Exception) {
                _errorMessage.value = getString(R.string.msg_restore_failed, e.message)
            }
        }
    }

    fun deleteBackup(item: BackupItem, context: Context? = null) {
        context?.let { AuditLog.record(it, getString(R.string.audit_delete_backup), item.name) }
        deleteRecursive(item.file)
    }

    fun renameBackup(item: BackupItem, newName: String): Boolean {
        val newFile = File(item.file.parent, newName)
        return item.file.renameTo(newFile)
    }
    // ============================================
    // 删除存档（移入回收站）
    // ============================================

    /**
     * 把整个世界目录移入回收站。
     *
     * 优先尝试原生命名（同分区时是原子操作、瞬间完成）；
     * 失败则退回复制 + 删除；再失败且 Shizuku 可用则用 mv。
     *
     * @return Pair(成功, 失败原因)；成功时 second 为回收站目录名
     */
    fun moveWorldToTrash(
        context: Context,
        folder: String,
        worldName: String?,
        alsoBackups: Boolean,
        alsoDrafts: Boolean
    ): Pair<Boolean, String?> {
        AuditLog.record(
            context,
            getString(R.string.audit_move_to_trash),
            worldName ?: folder,
            buildString {
                append(folder)
                if (alsoBackups) append(" · 同时删备份")
                if (alsoDrafts) append(" · 同时删草稿")
            },
        )
        // SAF 模式：源是 content:// 路径，File.exists() 恒为 false，必须走 DocumentFile。
        // 顺序很重要：**先完整复制成功，才允许删源**；复制失败绝不动源目录。
        if (isSafMode()) {
            val treeUri = safTreeUri!!
            val worldDoc = SafIo.worldDirOf(context, treeUri, folder)
                ?: return Pair(false, getString(R.string.msg_world_dir_not_found))
            val slotName = TrashStore.newSlotName(worldName)
            val slot = TrashStore.slotDir(context, slotName)
            val dest = File(slot, "world")
            slot.mkdirs()
            val copyErr = SafIo.copyDocToFile(context, worldDoc, dest) { it in levelDbMetaFiles }
            if (copyErr != null) {
                deleteRecursive(dest)   // 清掉半成品，源目录原样保留
                return Pair(false, getString(R.string.label_sub_delete_failed) + "：$copyErr")
            }
            if (!SafIo.deleteDoc(worldDoc)) {
                // 已复制成功但删不掉源：回收站里有副本、源也还在，明确报告失败
                return Pair(false, getString(R.string.label_sub_delete_failed))
            }
            TrashStore.writeMeta(slot, folder, worldName, alsoBackups, alsoDrafts,
                safFolder = true, originalBase = "")
            if (alsoBackups) moveBackupsIntoSlot(context, folder, slot)
            if (alsoDrafts) deleteDraftsOf(context, folder)
            if (lastLoadedWorldFolder == folder) {
                lastLoadedWorldFolder = null
                currentWorkingDbPath = null
                currentWorkingFileOrDir = null
                _currentWorldFolder.value = null
                clearCurrentWorldBase()
                editorVM?.reset()
            }
            AppLogger.info("World", R.string.log_world_moved_trash_saf, folder, slotName)
            return Pair(true, slotName)
        }

        val src = File(resolveWorldPath(folder))
        val parent = src.parentFile
        val canNative = parent != null && canWriteDirectly(parent)
        val canShizuku = canReadRestrictedDirs()

        // ⚠️ 不能用 src.exists() 判断「档在不在」——
        //    /data/user/0/... 只有 root 能看见，File.exists() 恒为 false，
        //    结果是明明存档存在却提示「找不到存档目录」。
        //    改成「原生看得见」或「提权看得见」任一条成立即可。
        val existsNatively = try { src.exists() } catch (_: Exception) { false }
        val existsViaPrivilege = !existsNatively && canShizuku &&
            try { dirExists(src.absolutePath) } catch (_: Exception) { false }
        if (!existsNatively && !existsViaPrivilege) {
            return Pair(false, getString(R.string.msg_world_dir_not_found))
        }

        // 能不能动？不能写就别白忙（Android/data 需要 Shizuku 或所有文件权限）
        if (!canNative && !canShizuku) {
            return Pair(false, getString(R.string.msg_delete_need_permission))
        }


        val slotName = TrashStore.newSlotName(worldName)
        val slot = TrashStore.slotDir(context, slotName)
        val dest = File(slot, "world")

        // 1) 原生命名（同分区）
        var moved = false
        if (canNative) {
            try {
                slot.mkdirs()
                moved = src.renameTo(dest)
            } catch (_: Exception) {
            }
            // 2) 复制 + 删除
            if (!moved) {
                try {
                    dest.mkdirs()
                    smartCopy(src, dest)
                    deleteRecursive(src)
                    moved = true
                } catch (_: Exception) {
                }
            }
        }
        // 3) 提权 mv
        if (!moved && canShizuku) {
            try {
                runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${slot.absolutePath}\"")).waitFor()
                // ⚠️ 目标 dest 可能已存在（上面 mkdirs / 复制用过），
                //    此时 `mv src dest` 会把 src 整个塞进 dest 里面，
                //    变成 dest/<存档名>，回收站结构就错了。先清干净再改名。
                runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"${dest.absolutePath}\"")).waitFor()
                val p = runShizukuCmd(arrayOf("sh", "-c",
                    "mv \"${src.absolutePath}\" \"${dest.absolutePath}\""))
                moved = p.waitFor() == 0
            } catch (_: Exception) {
            }
        }


        if (!moved) return Pair(false, getString(R.string.label_sub_delete_failed))

        TrashStore.writeMeta(slot, folder, worldName, alsoBackups, alsoDrafts,
            originalBase = _currentWorldBase.value)

        // 连带处理：备份（移入回收站槽内，恢复时可一并找回）
        if (alsoBackups) moveBackupsIntoSlot(context, folder, slot)

        // 连带处理：草稿
        if (alsoDrafts) deleteDraftsOf(context, folder)

        // 若当前正在编辑该存档，清掉加载状态避免指向已消失的目录
        if (lastLoadedWorldFolder == folder) {
            lastLoadedWorldFolder = null
            currentWorkingDbPath = null
            currentWorkingFileOrDir = null
            _currentWorldFolder.value = null
            clearCurrentWorldBase()
            editorVM?.reset()
        }

        AppLogger.info("World", R.string.log_world_moved_trash, folder, slotName)
        return Pair(true, slotName)
    }

    /** 从回收站恢复一个存档 */
    fun restoreFromTrash(
        context: Context,
        item: TrashStore.TrashItem,
        overwrite: Boolean
    ): Pair<Boolean, String?> {
        val src = item.worldDir()
        if (!src.exists()) return Pair(false, getString(R.string.msg_trash_content_missing))

        // 回到「它当初被删的那个根目录」。老记录没有这个字段时退回当前路径。
        val restoreBase = item.originalBase.takeIf { it.isNotBlank() } ?: _currentPath.value
        val targetParent = File(restoreBase)
        val target = File(targetParent, item.originalFolder)

        // SAF 模式恢复：目标位置是 content://，只能走 DocumentFile
        if (isSafMode()) {
            val treeUri = safTreeUri!!
            val parentDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: return Pair(false, getString(R.string.msg_restore_failed))
            val existing = parentDoc.findFile(item.originalFolder)
            if (existing != null && !overwrite) {
                return Pair(false, getString(R.string.msg_restore_target_exists))
            }
            if (existing != null && overwrite) {
                // 旧存档也先挪进回收站，避免直接覆盖丢数据
                val oldSlot = TrashStore.slotDir(context, TrashStore.newSlotName("${item.originalFolder}_overwritten"))
                oldSlot.mkdirs()
                val oldDest = File(oldSlot, "world")
                val moveErr = SafIo.copyDocToFile(context, existing, oldDest) { it in levelDbMetaFiles }
                if (moveErr == null) SafIo.deleteDoc(existing)
            }
            val (okSaf, errSaf) = SafIo.replaceDirInSaf(context, parentDoc, item.originalFolder, src)
            if (!okSaf) return Pair(false, errSaf ?: getString(R.string.msg_restore_failed))
            deleteRecursive(src)
            restoreBackupsIfAny(context, item)
            try { deleteRecursive(item.dir) } catch (e: Exception) { AppLogger.warn("World", "删除存档目录失败: ${e.message}") }
            AppLogger.info("World", R.string.log_world_restored_saf, item.originalFolder)
            return Pair(true, null)
        }

        if (target.exists() && !overwrite) {
            return Pair(false, getString(R.string.msg_restore_target_exists))
        }
        if (target.exists() && overwrite) {
            // 目标已存在：把旧的也挪进回收站，避免直接覆盖丢失
            val oldSlot = TrashStore.slotDir(context, TrashStore.newSlotName("${item.originalFolder}_overwritten"))
            try {
                oldSlot.mkdirs()
                if (!target.renameTo(File(oldSlot, "world"))) {
                    val d = File(oldSlot, "world"); d.mkdirs()
                    smartCopy(target, d); deleteRecursive(target)
                }
            } catch (_: Exception) {
            }
        }

        var ok = false
        try {
            if (!targetParent.exists()) targetParent.mkdirs()
            ok = src.renameTo(target)
            if (!ok) {
                target.mkdirs(); smartCopy(src, target); deleteRecursive(src); ok = true
            }
        } catch (_: Exception) {
        }
        if (!ok && canReadRestrictedDirs()) {
            try {
                val p = runShizukuCmd(arrayOf("sh", "-c",
                    "mv \"${src.absolutePath}\" \"${target.absolutePath}\""))
                ok = p.waitFor() == 0
            } catch (_: Exception) {
            }
        }
        if (!ok) return Pair(false, getString(R.string.msg_restore_failed))

        // 备份一并还原
        restoreBackupsIfAny(context, item)

        // 清掉回收站槽（内容已移走）
        try {
            deleteRecursive(item.dir)
        } catch (_: Exception) {
        }

        AppLogger.info("World", R.string.log_world_restored, item.originalFolder)
        return Pair(true, null)
    }

    /** 删除某存档的全部草稿 */
    private fun deleteDraftsOf(context: Context, folder: String) {
        try {
            DraftStore.list(context)
                .filter { it.folder == folder }
                .forEach { DraftStore.remove(context, it.sessionKey) }
        } catch (_: Exception) {
        }
    }

    /** 把某存档的备份移入回收站槽（恢复时可一并找回） */
    private fun moveBackupsIntoSlot(context: Context, folder: String, slot: File) {
        try {
            val bk = File(backupsDir(context), folder)
            if (bk.exists()) {
                val bkDest = File(slot, "backups")
                if (!bk.renameTo(bkDest)) {
                    bkDest.mkdirs(); smartCopy(bk, bkDest); deleteRecursive(bk)
                }
            }
        } catch (_: Exception) {
        }
    }

    /** 恢复存档时，把连带移入回收站槽的备份放回备份目录 */
    private fun restoreBackupsIfAny(context: Context, item: TrashStore.TrashItem) {
        if (!item.hasBackups) return
        try {
            val bkSrc = File(item.dir, "backups")
            if (bkSrc.exists()) {
                val bkDest = File(backupsDir(context), item.originalFolder)
                if (bkDest.exists()) deleteRecursive(bkDest)
                bkDest.parentFile?.mkdirs()
                if (!bkSrc.renameTo(bkDest)) { bkDest.mkdirs(); smartCopy(bkSrc, bkDest) }
            }
        } catch (_: Exception) {
        }
    }

    /** 自动清理回收站（设置里可配天数） */
    fun autoCleanTrash(context: Context, days: Int): Int = TrashStore.autoClean(context, days)



    // ============================================
    // 清理旧会话
    // ============================================
    fun cleanUpOldSessions(context: Context) {
        val keep = SessionPrefs.keepSession(context)
        if (keep) {
            AppLogger.info("Session", "会话保留已开启：带元数据的工作副本不会被清理")
        }
        val privateWorks = File(context.getExternalFilesDir(null), "Works")
        cleanDirContent(privateWorks, keep, context)
        val publicWorks = AppDirs.works()
        cleanDirContent(publicWorks, keep, context)
        val bridgeDir = File(MainActivity.BRIDGE_ROOT)
        if (bridgeDir.exists()) {
            createNoMedia()
            bridgeDir.listFiles()?.forEach {
                if (it.name != ".nomedia") deleteRecursive(it)
            }
        } else {
            bridgeDir.mkdirs()
            createNoMedia()
        }
    }

    /**
     * 清理工作目录。
     *
     * @param keepSession 是否保留带元数据的工作副本（设置项，默认 false）
     */
    private fun cleanDirContent(dir: File, keepSession: Boolean = false, context: Context) {
        if (!dir.exists()) return

        val maxAgeMs = SessionPrefs.maxAgeDays(context).toLong() * 24L * 60L * 60L * 1000L
        val now = System.currentTimeMillis()

        /*
         * 先收集「有元数据的工作副本」目录名。
         *
         * 留着的判据是「Works/ 下有同名 .session.json」——
         * 只认元数据，不认目录名：旧版本留下的 working_db_* 没有元数据，
         * 说明它属于「还没实现保留功能时的残渣」，照旧清掉。
         */
        val keptNames: Set<String> = if (keepSession) {
            SessionStore.allWorkDirs(dir).toSet()
        } else {
            emptySet()
        }

        dir.listFiles()?.forEach {
            /*
             * 地图工作副本（`working_db_map_<存档哈希>`）。
             *
             * ## 历史
             * 早期地图页每次 open() 都新建一个 `<时间戳>` 目录并全量
             * 复制存档 db。那时无条件删除是对的 —— 删了只是重抄一遍。
             *
             * ## 现在（2026-12-16）
             * 目录名改成了**按存档固定**，跨会话保留，配合增量同步
             * 只复制变化的文件。无条件删除会把这份收益整个抹掉：
             * 每次启动后第一次打开世界又回到全量复制几百 MB。
             *
             * 所以改成跟 `working_db_` 一样的策略：
             *   · 容量由 MapSession.pruneWorks（2 GB，最久未用优先）控制
             *   · 用户可在「设置 → 数据 → 地图缓存」里手动清空
             *   · 这里只清「超龄」的，防止几个月不用的存档一直占地方
             */
            if (it.isDirectory && WorksDirs.isMapCopy(it.name)) {
                val age = now - it.lastModified()
                if (age > maxAgeMs) {
                    deleteRecursive(it)
                }
                return@forEach
            }

            /*
             * 瓦片磁盘缓存（U3，2026-12-07）。
             *
             * ⚠️ 这里**不删**。和地图工作副本不同：瓦片缓存的存在意义就是
             *    跨会话保留，清了就等于每次都要重新生成。
             *
             *    它有自己的生命周期：按「存档内容哈希」分目录，
             *    游戏改过存档自然失效；总量由 pruneToLimit 控制。
             */
            if (it.isDirectory && it.name == "tiles") {
                return@forEach
            }

            if (it.isDirectory && WorksDirs.isEditorCopy(it.name)) {
                if (keepSession && it.name in keptNames) {
                    /*
                     * 保留，但要有上限。
                     *
                     * 开关忘了关、或者用户几个月没打开这个存档，
                     * 副本会一直躺在 Works 里占几百 MB。
                     * 超过 N 天（默认 7）就强制清掉 —— 那份副本已经
                     * 落后游戏太远，留着也没有继续编辑的价值。
                     */
                    val meta = SessionStore.read(dir, it.name)
                    val born = meta?.createdAt ?: it.lastModified()
                    if (born > 0 && now - born > maxAgeMs) {
                        AppLogger.info(
                            "Session",
                            "清理过期工作副本（${(now - born) / 86400000} 天）：${it.name}"
                        )
                        deleteRecursive(it)
                        SessionStore.delete(dir, it.name)
                    }
                    return@forEach
                }
                // 没开保留，或这个副本没有元数据 → 照旧删
                deleteRecursive(it)
                SessionStore.delete(dir, it.name)
                return@forEach
            }

            if ((it.isDirectory && it.name.startsWith("db_restore_")) ||
                (it.isFile && it.name == MainActivity.LEVEL_DAT_NAME)
            ) {
                deleteRecursive(it)
            }
        }
    }

    // ============================================
    // 更新世界信息卡片
    // ============================================
    fun updateWorldInfoFromNbt(rootJson: JsonObject?) {
        if (rootJson == null) {
            _worldNameForTitle.value = null
            _worldSeedForDisplay.value = null
            return
        }
        try {
            var nameStr: String? = null
            if (rootJson.has("LevelName")) {
                val obj = rootJson.getAsJsonObject("LevelName")
                if (obj.has("v")) nameStr = obj.get("v").asString
            }
            var seedStr: String? = null
            if (rootJson.has("RandomSeed")) {
                val obj = rootJson.getAsJsonObject("RandomSeed")
                if (obj.has("v")) seedStr = obj.get("v").asString
            }
            _worldNameForTitle.value = nameStr
            _worldSeedForDisplay.value = seedStr
        } catch (_: Exception) {
            _worldNameForTitle.value = null
            _worldSeedForDisplay.value = null
        }
    }

    // ============================================
    // 加载自定义 Key（Hex/文本）
    // ============================================
    fun loadCustomKey(inputStr: String, isHex: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val dbPath = currentWorkingDbPath ?: throw Exception(getString(R.string.text_db_path_is_null))
                val db = PlayerDbManager(dbPath)
                val keyBytes = if (isHex) hexStringToByteArray(inputStr)
                else inputStr.toByteArray(Charsets.UTF_8)
                val data = db.readRawKey(keyBytes)
                db.close()
                val json = BedrockParser.parseBytes(data)

                val evm = editorVM ?: return@launch
                evm.setEditingPlayer(true)
                evm.setTargetKey(inputStr)
                evm.setRawNbtData(json)
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.updatePathTitle()

                _isLoading.value = false
                _toastMessage.value = getString(R.string.toast_loading_successfully)
            } catch (e: Exception) {
                AppLogger.error("LoadCustomKey", "Custom key load failed", e)
                _isLoading.value = false
                _errorMessage.value = getString(R.string.err_load_failed_with_msg, e.message)
            }
        }
    }

    private fun hexStringToByteArray(s: String): ByteArray {
        val hex = s.replace(" ", "")
        require(hex.length % 2 == 0) { getString(R.string.msg_hex_length_even) }
        val data = ByteArray(hex.length / 2)
        for (i in hex.indices step 2) {
            val high = hex[i].digitToIntOrNull(16) ?: throw IllegalArgumentException(getString(R.string.msg_invalid_hex, hex[i]))
            val low = hex[i + 1].digitToIntOrNull(16) ?: throw IllegalArgumentException(getString(R.string.msg_invalid_hex, hex[i + 1]))
            data[i / 2] = ((high shl 4) + low).toByte()
        }
        return data
    }

    // ============================================
    // Shizuku（照搬原代码）
    // ============================================
    private var useShizuku = true

    fun setUseShizuku(use: Boolean) { useShizuku = use }

    fun requestShizukuPermission() {
        try {
            Class.forName("rikka.shizuku.Shizuku")
                .getMethod("requestPermission", Int::class.javaPrimitiveType)
                .invoke(null, 0)
        } catch (_: Exception) {
            // 忽略，调用方自行处理
        }
    }

    sealed class ShizukuStatus {
        object Available : ShizukuStatus()
        object NotInstalled : ShizukuStatus()
        object NotRunning : ShizukuStatus()
        object PermissionDenied : ShizukuStatus()
    }

    /**
     * 当前提权能力是否可用。
     *
     * ⚠️ 设计原则：**各模式独立判断，互不影响**。
     *    · ROOT   只看 su 是否真的能执行（不看 Shizuku 有没有装/在跑）
     *    · SHIZUKU 只看 binder 通不通、权限有没有给
     *    · NORMAL 恒为不可提权
     *
     *    以前这里是「先看 canAttemptPrivileged 再一律去查 Shizuku」，
     *    结果用户明明有 root（超管里也能看到授权），
     *    却因为没启动 Shizuku 被判成「Shizuku 未运行」。
     *
     * 降级只发生在**启动解析模式**时（PrivilegedExec.resolveMode），
     * 不在这里做 —— 这里只回答「当前这个模式现在还能用吗」。
     */
    fun checkShizukuStatus(context: Context? = null): ShizukuStatus {
        if (!useShizuku) return ShizukuStatus.NotInstalled

        return when (PrivilegedExec.mode()) {
            // ① ROOT：只认 su，和 Shizuku 状态无关
            PrivilegedExec.Mode.ROOT ->
                if (PrivilegedExec.detectRoot(appContext ?: context ?: return ShizukuStatus.NotRunning))
                    ShizukuStatus.Available
                else ShizukuStatus.NotRunning

            // ② NORMAL：用户明确不要提权
            PrivilegedExec.Mode.NORMAL -> ShizukuStatus.NotInstalled

            // ③ SHIZUKU：只看 binder + 权限
            PrivilegedExec.Mode.SHIZUKU -> checkShizukuOnly(context)
        }
    }

    /** 只检测 Shizuku 自身状态，与 root 完全无关 */
    fun checkShizukuOnly(context: Context?): ShizukuStatus {
        try {
            val c = Class.forName("rikka.shizuku.Shizuku")
            val ping = c.getMethod("pingBinder").invoke(null) as? Boolean ?: false
            if (!ping) {
                val isInstalled = context?.let { ctx ->
                    try {
                        ctx.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
                        true
                    } catch (_: Exception) {
                        false
                    }
                } ?: true
                return if (isInstalled) ShizukuStatus.NotRunning else ShizukuStatus.NotInstalled
            }
            val perm = c.getMethod("checkSelfPermission").invoke(null) as? Int
            if (perm != PackageManager.PERMISSION_GRANTED) return ShizukuStatus.PermissionDenied
            return ShizukuStatus.Available
        } catch (_: ClassNotFoundException) {
            return ShizukuStatus.NotInstalled
        } catch (_: Exception) {
            return ShizukuStatus.NotRunning
        }
    }

    // 保留旧的 checkShizukuAvailable() 但改为调用新方法保持兼容
    /**
     * 当前是否有提权能力（root 或 Shizuku 任一可用）。
     *
     * 名字保留 checkShizukuAvailable 是因为有 50 处调用；语义已经泛化。
     */
    fun checkShizukuAvailable(): Boolean {
        return checkShizukuStatus(appContext) is ShizukuStatus.Available
    }


    fun checkShizukuReady(): Boolean {
        if (!useShizuku) return true
        if (checkShizukuAvailable()) return true
        try {
            val c = Class.forName("rikka.shizuku.Shizuku")
            c.getMethod("requestPermission", Int::class.javaPrimitiveType).invoke(null, 0)
        } catch (_: Exception) {}
        return false
    }

    fun checkStoragePermission(context: Context) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            try {
                val intent = android.content.Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = "package:${context.packageName}".toUri()
                context.startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    /**
     * 执行一条提权命令（Shizuku 或 root，取决于当前模式）。
     *
     * ⚠️ 这里不自己实现，全部转给 PrivilegedExec —— 因为：
     *  · 加 root 之后命令有两个来源，安全校验必须只有一处
     *  · PrivilegedExec 会对 rm/mv 的目标路径做白名单校验，
     *    防止 root 下一条拼错的命令把用户存档删掉
     *
     * 调用方仍然传 arrayOf("sh", "-c", "…")，签名保持不变。
     */
    fun runShizukuCmd(cmd: Array<String?>): Process {
        val shell = cmd.getOrNull(2) ?: ""
        val ctx = appContext ?: throw Exception(getString(R.string.err_shizuku_not_running))
        try {
            return PrivilegedExec.exec(ctx, shell)
                ?: throw Exception(getString(R.string.err_privileged_unavailable))
        } catch (e: SecurityException) {
            /*
             * 命令被安全校验拦下。
             *
             * ⚠️ 仍然要显式抛出 —— 调用方需要知道这条命令没执行。
             *    但**日志降到 DEBUG**（2026-11-30）：最常命中的是
             *    「删 Minecraft 的 db/LOCK」，那条命令本来就在白名单外，
             *    随后的 cp -rf 覆盖式写入会顺带替换 LOCK，功能不受影响。
             *    放在 WARN 下，用户每次保存都会看到一条红字，以为出事了。
             */
            AppLogger.debug("PrivilegedExec", "命令被跳过（不影响保存）: ${e.message}")
            throw Exception(getString(R.string.err_command_refused, e.message ?: ""))
        } catch (e: Exception) {
            if (e.message?.contains(getString(R.string.msg_binder_missing)) == true)
                throw Exception(getString(R.string.err_shizuku_binder_not_ready))
            throw e
        }
    }

    /** 由 MainActivity 在 onCreate 里注入，供 PrivilegedExec 读取偏好/模板 */
    var appContext: Context? = null

    // ============================================
    // 文件操作
    // ============================================
    /** 拷贝缓冲区：64KB（原为 1KB，大文件时系统调用次数减少 64 倍） */
    private val copyBufferSize = 64 * 1024

    /** 零拷贝的阈值：大文件用 FileChannel.transferTo，小文件走普通流更划算 */
    private val zeroCopyThreshold = 512L * 1024

    private fun copyFile(src: File, dst: File) {
        // 大文件走零拷贝（免用户态↔内核态数据搬运），小文件用流即可
        if (src.length() >= zeroCopyThreshold) {
            try {
                copyFileZeroCopy(src, dst)
                return
            } catch (_: Exception) {
                // 零拷贝失败（某些 SAF/虚拟文件系统不支持），回退到流式
            }
        }
        copyFileStream(src, dst)
    }

    /**
     * FileChannel.transferTo 零拷贝。
     * 在 Linux/Android 上可直接由内核在 fd 间搬运数据，避免 64KB 缓冲区的往返。
     */
    private fun copyFileZeroCopy(src: File, dst: File) {
        FileInputStream(src).channel.use { inCh ->
            FileOutputStream(dst).channel.use { outCh ->
                var pos = 0L
                val size = inCh.size()
                while (pos < size) {
                    val moved = inCh.transferTo(pos, size - pos, outCh)
                    if (moved <= 0) break
                    pos += moved
                }
            }
        }
    }

    private fun copyFileStream(src: File, dst: File) {
        val `in` = FileInputStream(src)
        val out = FileOutputStream(dst)
        try {
            val buf = ByteArray(copyBufferSize)
            var len: Int
            while ((`in`.read(buf).also { len = it }) > 0) out.write(buf, 0, len)
            out.flush()
        } finally {
            try { `in`.close() } catch (_: Exception) {}
            try { out.close() } catch (_: Exception) {}
        }
    }

    private fun copyFileNative(src: File, dst: File): Boolean {
        return try { copyFile(src, dst); true } catch (_: Exception) { false }
    }

    /** LevelDB 临时/锁文件，拷贝时必须跳过；CURRENT/MANIFEST 是索引必须保留 */
    private val levelDbMetaFiles = setOf("LOCK", "LOG", "LOG.old")

    private fun shouldSkipFile(name: String): Boolean {
        return name in levelDbMetaFiles
    }

    private fun cleanLevelDbMeta(dir: File) {
        File(dir, "LOCK").takeIf { it.exists() }?.delete()
        File(dir, "LOG").takeIf { it.exists() }?.delete()
        File(dir, "LOG.old").takeIf { it.exists() }?.delete()
    }

    private fun copyDirectory(source: File, target: File) {
        if (source.isDirectory) {
            if (!target.exists()) target.mkdirs()
            source.list()?.forEach {
                if (shouldSkipFile(it)) return@forEach
                copyDirectory(File(source, it), File(target, it))
            }
        } else copyFile(source, target)
    }

    /** 单线程拷贝 + 字节进度（备份用；[smartCopy] 的单线程分支没有进度回调） */
    private fun copyDirectoryMetered(
        source: File,
        target: File,
        onProgress: (Long, Long) -> Unit
    ) {
        val files = mutableListOf<Pair<File, File>>()
        val dirs = mutableListOf<File>()
        collectCopyPlan(source, target, files, dirs)
        dirs.forEach { if (!it.exists()) it.mkdirs() }
        val total = files.sumOf { it.first.length() }
        var done = 0L
        var lastTick = 0L
        files.forEach { (src, dst) ->
            dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
            copyFile(src, dst)
            done += src.length()
            // 限流：每 100ms 或进度明显变化时才回调，避免刷 UI
            val now = System.currentTimeMillis()
            if (now - lastTick >= 100) {
                lastTick = now
                onProgress(done, total)
            }
        }
        onProgress(done, total)
    }

    private fun safCopyDirectory(context: Context, srcDoc: DocumentFile, dstDir: File) {
        if (!dstDir.exists()) dstDir.mkdirs()
        for (child in srcDoc.listFiles()) {
            val name = child.name ?: continue
            if (shouldSkipFile(name)) continue
            val dstFile = File(dstDir, name)
            if (child.isDirectory) {
                safCopyDirectory(context, child, dstFile)
            } else {
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    java.io.FileOutputStream(dstFile).use { output -> input.copyTo(output) }
                }
            }
        }
    }

    /**
     * 取世界 level.dat 的最后修改时间（毫秒）。
     * 原生读不到时（Android/data 无权限）退回 Shizuku 的 stat 命令。
     * @return 0 表示未知
     */
    /**
     * 世界缩略图路径：`<world>/world_icon.jpeg`。
     * 这是基岩版退出存档时自动写的「最后一帧」截图，用作存档列表的预览图。
     *
     * ⚠️ 标准路径在 `Android/data` 下，Android 11+ 直读会因分区存储而失败
     * （exists() 恒为 false），但 level.dat 却能靠 Shizuku 判定有效 ——
     * 早期版本就是因此「图片一直加载不出来」。这里同样用 Shizuku 兜底探测。
     *
     * @return 文件绝对路径；不存在（或读不到）返回 null
     */
    private fun worldIconPath(dir: File): String? {
        val f = File(dir, "world_icon.jpeg")
        // ① 能直读（旧版路径 / 已授权所有文件访问）
        try {
            if (f.exists() && f.length() > 0) return f.absolutePath
        } catch (_: Exception) {}

        /*
         * ② 直读失败：用提权探测。
         *
         * ⚠️ 判据必须是**完整标记行**，不能是 contains("Y")（2026-12-22）。
         *    su / shizuku 的错误输出、路径本身都可能带字母 Y，
         *    用 contains 会误判成「文件存在」，但随后解码又失败 ——
         *    表现就是缩略图区域一片空白。
         *
         *    改用 echo __ICON_OK__ 这种不会自然出现的标记，
         *    并且按行精确匹配。
         */
        try {
            val out = execProbeReadOnly("test -s '${f.absolutePath}' && echo __ICON_OK__")
            if (out != null && out.lineSequence().any { it.trim() == "__ICON_OK__" }) {
                return f.absolutePath
            }
        } catch (_: Exception) {}
        return null
    }

    private fun levelDatTime(worldDir: File): Long {
        val lf = File(worldDir, "level.dat")
        try {
            if (lf.exists() && lf.canRead()) return lf.lastModified()
        } catch (_: Exception) {
        }
        /*
         * 提权分支走 execProbeReadOnly（2026-12-17）。
         *
         * 原来这里 gate 在 canReadRestrictedDirs() 上，而那个判断是**缓存的**、
         * 且看的是「当前模式」—— ROOT 模式下如果缓存里存着 false（比如启动
         * 时还没授权 su），之后整场扫描里所有时间读取都会直接跳过。
         * 对内部路径（/data/user/0/...）这尤其致命：File 直读恒失败，
         * 提权分支又被缓存挡掉 → 时间/名字/图标全是空。
         */
        try {
            val out = execProbeReadOnly(
                "stat -c %Y \"${lf.absolutePath}\" 2>/dev/null"
            )?.trim()
            // stat 返回秒，转毫秒
            out?.toLongOrNull()?.takeIf { it > 0 }?.let { return it * 1000L }
        } catch (_: Exception) {
        }
        return 0L
    }

    private fun deleteRecursive(f: File?) {
        if (f == null || !f.exists()) return
        if (f.isDirectory) f.listFiles()?.forEach { deleteRecursive(it) }
        f.delete()
    }

    /**
     * 统一拷贝入口：
     * - 目录：按「总大小 + 文件数」智能决定是否并行、用几个线程
     * - 文件：直接拷
     */
    private fun smartCopy(src: File, dst: File) {
        if (!src.isDirectory) {
            copyFile(src, dst)
            return
        }
        if (!useMultiThread) {
            copyDirectory(src, dst)
            return
        }

        // 统计规模，决定线程数（自动降级：小规模走单线程）
        val (totalBytes, fileCount) = measureTree(src)
        val threads = resolveThreadCount(totalBytes, fileCount)
        if (threads <= 1) {
            copyDirectory(src, dst)
        } else {
            copyDirectoryParallel(src, dst, threads)
        }
    }

    /** 递归收集待拷贝的 (源文件, 目标文件) 与需要创建的目录 */
    private fun collectCopyPlan(
        source: File, target: File,
        files: MutableList<Pair<File, File>>,
        dirs: MutableList<File>
    ) {
        if (source.isDirectory) {
            dirs.add(target)
            source.listFiles()?.forEach { child ->
                if (shouldSkipFile(child.name)) return@forEach
                collectCopyPlan(child, File(target, child.name), files, dirs)
            }
        } else if (source.isFile) {
            files.add(Pair(source, target))
        }
    }

    /**
     * 多线程拷贝：先收集完整清单（单线程、极快），再并行拷贝文件。
     * 这样只创建一个线程池，不会像递归实现那样为每个子目录新建线程池。
     */
    private fun copyDirectoryParallel(
        source: File,
        target: File,
        threads: Int,
        onProgress: ((Long, Long) -> Unit)? = null
    ) {
        AppLogger.info("Copy", R.string.log_copy_multithread, threads, source, target)
        val files = mutableListOf<Pair<File, File>>()
        val dirs = mutableListOf<File>()
        collectCopyPlan(source, target, files, dirs)

        // 建目录（必须先于文件）
        dirs.forEach { if (!it.exists()) it.mkdirs() }
        if (files.isEmpty()) return

        val totalFiles = files.size
        val totalSize = files.sumOf { it.first.length() }
        val executor = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(totalFiles)
        val errorRef = AtomicReference<Throwable?>()
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val copiedSize = java.util.concurrent.atomic.AtomicLong(0L)
        val lastTick = java.util.concurrent.atomic.AtomicLong(0L)

        files.forEach { (srcFile, dstFile) ->
            executor.submit {
                try {
                    if (errorRef.get() != null) return@submit
                    dstFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    copyFile(srcFile, dstFile)

                    val done = completed.incrementAndGet()
                    val bytes = copiedSize.addAndGet(srcFile.length())
                    val progress = (bytes * 100 / maxOf(totalSize, 1)).toInt()
                    // 有进度回调时走回调（备份用），否则用默认的复制文案
                    if (onProgress != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastTick.get() >= 100) {
                            lastTick.set(now)
                            onProgress(bytes, totalSize)
                        }
                    } else {
                        _progressMessage.value =
                            getString(R.string.copying_progress, done, totalFiles, progress)
                    }
                } catch (e: Throwable) {
                    errorRef.set(e)
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await()
        executor.shutdown()
        errorRef.get()?.let { throw it }
    }

    fun createNoMedia() {
        try {
            val bridgeDir = File(MainActivity.BRIDGE_ROOT)
            if (!bridgeDir.exists()) bridgeDir.mkdirs()
            val noMedia = File(bridgeDir, ".nomedia")
            if (!noMedia.exists()) noMedia.createNewFile()
        } catch (_: Exception) {}
    }

    fun ensureNoMedia(dir: File) {
        try {
            if (!dir.exists()) dir.mkdirs()
            val noMedia = File(dir, ".nomedia")
            if (!noMedia.exists()) noMedia.createNewFile()
        } catch (_: Exception) {}
    }

    // ============================================
    // DB 修复
    // ============================================
    fun tryRepairDb(dbPath: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                PlayerDbManager.tryRepair(dbPath)
                withContext(Dispatchers.Main) { onResult(true) }
            } catch (e: Exception) {
                AppLogger.error("RepairDB", "DB repair failed", e)
                _errorMessage.value = getString(R.string.toast_repair_failed, e.message)
                withContext(Dispatchers.Main) { onResult(false) }
            }
        }
    }

    /** 供 UI 展示用：暴露世界目录路径 */
    fun resolveWorldPathPublic(folder: String): String = resolveWorldPath(folder)

    /**
     * 编辑器要删掉一个旧工作副本前的通知（2026-12-18）。
     *
     * 地图页可能正借用那个目录（见 [mapSharedWorkingDir]）。
     * 它收到后应当立刻丢弃会话，否则会握着被删掉的目录。
     *
     * `oldDirPath == null` 表示整个 Works 目录要被清空
     * （[clearAllCache]）—— 地图不管借的是哪一份都得放手。
     */
    var onSharedWorkingReplaced: ((oldDirPath: String?) -> Unit)? = null

    /**
     * 地图页能不能直接用编辑器的工作副本（2026-12-18）。
     *
     * ## 为什么
     * 用户原话：「我的建议是把 map 的也合并到 working…… 一个存档是
     * 512mb，已经复制了一遍，就在工作目录里，不用再多复制一遍给
     * 地图用，这样子能省出 512mb」。
     *
     * 所以地图会话不再自己建 `working_db_map_*`：只要编辑器此刻打开的是同一个
     * 存档、工作副本还在，直接把 `working_db_*` 借给地图。
     * 好处有两个：
     *   · 少一份完整副本（512MB 就是 512MB）
     *   · 在编辑器里改的东西（方块、村庄……）不用提交，地图就能看到
     *
     * ## 校验
     * 必须同时满足：同一个存档（lastLoadedWorldFolder）、路径存在、
     * 像一份完整 LevelDB（有 CURRENT）。任何一条不满足就返回 null，
     * 地图退回自己复制。
     */
    fun mapSharedWorkingDir(folder: String): File? {
        if (lastLoadedWorldFolder == null || lastLoadedWorldFolder != folder) return null
        /*
         * ① 优先用编辑器已建好的工作副本（点过「编辑玩家」）。
         */
        val p = currentWorkingDbPath
        if (p != null) {
            val dir = File(p)
            if (dir.isDirectory && File(dir, "CURRENT").exists()) return dir
        }
        /*
         * ② 没点过「编辑玩家」也要能借（2026-12-18 用户反馈）。
         *
         * 用户原话：「如果我先点击好存档，但是我没有点击编辑玩家。
         * 那么去点击地图，地图依旧正常被缓存出来，但是他不会去点
         * 击编辑玩家让他去加载出 working_db 而是，还是旧的 map_db」。
         *
         * 地图自己复制的那份（`working_db_map_*`）现在也会登记元数据
         * （见 [MapSession] 的 registerSharedCopy），所以这里按元数据
         * 就能找回它 —— 地图重进时不会再复制第二份。
         */
        return reusableWorkingDirOf(folder)
    }

    /**
     * 把地图页自己复制出来的目录登记为「这个存档的工作副本」。
     *
     * ## 为什么由地图来登记
     * 顺序反了：地图先打开时 `working_db_*` 还不存在，只有地图自己的
     * 地图副本。让编辑器认得它，之后点「编辑玩家」就不用再复制
     * 第二份完整 db（2026-12-18，用户反馈的正是这个）。
     *
     * 调用方保证目录已经是完整可读的 LevelDB（MapSession.open 刚建好）。
     */
    fun registerSessionCopy(
        ctx: Context,
        dbDir: File,
        worldFolder: String,
        worldDir: File,
    ) {
        writeSessionMeta(
            context = ctx,
            workDir = dbDir,
            worldFolder = worldFolder,
            worldName = worldFolder,
            basePath = currentWorldBase(),
            ownerPackage = PackageResolver.packageOfPath(worldDir.absolutePath).orEmpty(),
            worldDir = worldDir,
        )
    }

    /**
     * 找这个存档已有的、可直接借给地图的工作副本（2026-12-18）。
     *
     * 与 [findReusableSession] 的区别：那条要求「保留会话」开关打开
     * （它是给编辑器复用准备的），这里不看那个开关 ——
     * 目录已经存在了，地图读它是白赚的。
     */
    private fun reusableWorkingDirOf(folder: String): File? {
        val base = currentWorldBase()
        val hit = SessionStore.findForWorld(worksDirPublic(), folder, base) ?: return null
        val (dir, _) = hit
        if (!dir.isDirectory || !File(dir, "CURRENT").exists()) return null
        return dir
    }

    /** 不依赖 Context 的 Works 目录（[mapSharedWorkingDir] 要在 IO 线程调）。 */
    private fun worksDirPublic(): File =
        appContext?.let { worksDir(it) } ?: File("/")

    /**
     * 记录「当前打开的存档来自哪个根目录」。
     *
     * 之后所有读写都会回到这个根 —— 「显示所有」模式下用户可能从旧版路径
     * 打开存档，若仍按「当前路径」拼，保存就会写到别的地方去。
     */
    fun setCurrentWorldBase(basePath: String?) {
        _currentWorldBase.value = basePath?.trim().orEmpty()
    }

    fun currentWorldBase(): String = _currentWorldBase.value

    /** 清掉当前存档的根（关闭存档/移入回收站时用） */
    private fun clearCurrentWorldBase() {
        _currentWorldBase.value = ""
    }

    private fun resolveWorldPath(folder: String): String =
        resolveWorldPath(folder, _currentWorldBase.value)

    /**
     * 按**指定根目录**拼出存档路径。
     *
     * 「显示所有」模式下列表里混着三条路径的存档，必须用每条自己的
     * 根目录来拼，否则会把旧版路径的存档写到标准路径下。
     *
     * [base] 为空时退回当前路径（兼容单路径模式下的老调用）。
     */
    private fun resolveWorldPath(folder: String, base: String?): String {
        val root = base?.takeIf { it.isNotBlank() } ?: _currentPath.value
        val baseFile = File(root)
        // 路径已经指向世界本身（最后一段就是 folder）
        if (baseFile.name == folder) {
            return if (root.endsWith("/")) root else "$root/"
        }
        return if (root.endsWith("/")) "$root$folder/" else "$root/$folder/"
    }
    /**
     * 保存前校验：目标目录必须真的属于这条存档。
     *
     * 「显示所有」模式下最容易出的错是「列表看着对，写回却写错地方」——
     * 用户从旧版路径打开存档，但当前路径被切到了标准路径，于是写到别处，
     * 严重时覆盖同名存档。这里在落盘前做一次硬校验。
     *
     * @return null 表示通过；否则返回给用户看的错误说明
     */
    private fun verifyTargetBelongsToWorld(folder: String, base: String? = null): String? {
        val root = base?.takeIf { it.isNotBlank() } ?: _currentWorldBase.value
            .takeIf { it.isNotBlank() } ?: _currentPath.value

        // SAF 模式下没有可校验的 File 路径，交给 DocumentFile 自己处理
        if (root.startsWith("content://")) return null

        val worldPath = resolveWorldPath(folder, root)
        val dir = File(worldPath)
        val exists = if (dir.exists()) true else {
            // 走 Shizuku 的目录，File 看不见，但命令能访问
            if (!canReadRestrictedDirs()) false else try {
                runShizukuCmd(arrayOf("sh", "-c", "ls -d \"$worldPath\"")).waitFor() == 0
            } catch (_: Exception) { false }
        }
        if (!exists) {
            return getString(R.string.msg_save_target_missing, worldPath)
        }
        return null
    }

    fun reloadPlayerFromCurrentDb() {
        val dbPath = currentWorkingDbPath ?: return
        val evm = editorVM ?: return

        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            _loadingMessage.value = getString(R.string.status_reloading_player)
            try {
                val db = PlayerDbManager(dbPath)
                val data = db.readLocalPlayer()
                db.close()

                val playerDataObj = BedrockParser.parseBytes(data)
                evm.setEditingPlayer(true)
                evm.setTargetKey("~local_player")
                evm.setRawNbtData(playerDataObj)
                evm.nbtDataCache["~local_player"] = playerDataObj
                evm.navigationStack.clear()
                evm.pathStack.clear()
                evm.scrollPositionStack.clear()
                evm.updatePathTitle()
                _isLoading.value = false
                // 数据只写进了 LevelDB，玩家存档文件还没落地 —— 必须提醒手动保存
                _toastMessage.value = getString(R.string.status_player_reloaded)
            } catch (e: Exception) {
                _isLoading.value = false
                _errorMessage.value = e.message
            }
        }
    }
}