package yhjmew.nibnya.map

import android.content.Context
import com.google.gson.JsonObject
import yhjmew.nibnya.db.PlayerDbManager
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.world.WorksDirs
import yhjmew.nibnya.world.WorldViewModel
import java.io.File

/**
 * 只读打开一个世界，提供它的地形瓦片。
 *
 * ## 为什么还是要拷贝
 * [PlayerDbManager] 打开前会删 `LOCK` / `LOG` / `LOG.old`。
 * 直接对着**原存档目录**打开会动到 Minecraft 自己的文件，
 * 所以只读查看也走「复制到 Works/」——
 * 与 [WorldViewModel.loadPlayerData] 现有的编辑流程完全一致。
 *
 * 好处是将来要做地形编辑时，读写用的是同一个工作副本，
 * 不需要换一套 API。
 *
 * ## 范围（2026-11-19 改）
 * 以前 [render] 一次性画固定半径的一张图，超出就滑不出去。
 * 现在改由 [createTiles] 返回一个 [SaveTiles]，**滑到哪渲染到哪**，
 * 没有边界。[render] 保留给「导出整图」之类的场景用。
 */
class MapSession private constructor(
    val workDir: File,
    val worldFolder: String,
    /** 原世界目录，用来读 level.dat 的出生点。 */
    val worldDir: File,
) {
    private var db: PlayerDbManager? = null
    private var seedSource: SeedTerrainSource? = null

    /**
     * 存档内容哈希（U3，2026-12-07），用作瓦片磁盘缓存的目录名。
     *
     * ## 为什么用**工作副本**算，而不是原存档
     * 原目录在 Android 11+ 上常常读不了（这正是要复制工作副本的原因）。
     * 工作副本是刚复制出来的，一定读得到，而且内容就是这一刻的地形。
     *
     * ## 为什么用 MANIFEST 而不是全量哈希
     * LevelDB 每次写都会更新 MANIFEST。玩家玩过 → 哈希变 → 自动落到
     * 新目录，不会把旧地形当成新的显示出来。
     * 全量哈希要把整个库读一遍（几百 MB），打开地图页时做这个不可接受。
     */
    var worldHash: String = ""
        private set

    /**
     * 这个工作目录是不是**从编辑器借来的**（2026-12-18）。
     *
     * true = `workDir` 就是编辑器的 `working_db_*`，它属于编辑器：
     * 会话结束时**不能删**（那些可能是未保存的编辑），
     * 清理工作副本（[pruneWorks]）时也要跳过。
     *
     * 地图页和编辑器共用同一个目录 → 少一份完整副本，
     * 而且编辑器改了东西（方块、村庄…）地图立刻能看到。
     */
    var sharedFromEditor: Boolean = false
        internal set

    /**
     * 这个工作副本是临时的吗（2026-12-16）。
     *
     * 用户在设置里关掉「保留工作副本」时为 true：
     * 目录名带 `_tmp_`，会话结束时删除。关掉的意义就是不占磁盘，
     * 留着反而违背了用户的意图。
     */
    val isTemporary: Boolean get() = WorksDirs.isMapTemporary(workDir.name)

    /** 瓦片磁盘缓存；用户没开时为 null。 */
    var tileDiskCache: TileDiskCache? = null
        private set

    /**
     * 玩家位置（U5-1，2026-12-08）。
     *
     * null = 这个存档还没有玩家数据（新世界），或读不出来。
     * 地图页据此决定要不要画头像标记 —— 不画总比画在 (0,0) 强，
     * 那会让用户以为玩家真的站在原点。
     */
    @Volatile
    var playerPos: MapPlayerPos.Pos? = null
        private set

    /**
     * Works 根目录。
     *
     * 不能自己拼 filesDir/Works：WorldViewModel.worksDir() 会按当前路径
     * 选 getExternalFilesDir 或公共根目录 —— 两者是不同位置。
     */
    var worksRoot: File = File("/")
        internal set

    /**
     * 本会话用的 level.dat 路径。
     *
     * ## 为什么不能直接用原存档里的那个
     *
     * `Android/data/<包名>/...` 下，Android 11+ 的分区存储允许
     * `File.exists()` / `listFiles()`，但**读不出内容** ——
     * `FileInputStream` 直接抛 `EACCES`。
     *
     * 以前这里写的是 `File(worldDir, "level.dat")`，读失败被
     * `readLevelMeta()` 的 `catch (_: Throwable)` 吞掉返回 null，
     * 于是 [createSeedSource] 返回 null、底层留空 ——
     * 表现就是「地图背景一片黑，但存档层正常」。
     *
     * 现在与 db 一样走「复制到工作目录」：能直读就直读，
     * 读不了就用 Shizuku 桥接中转。见 [readLevelMeta]。
     */
    private var levelDatFile: File = File(worldDir, "level.dat")

    /** 工作副本里的 level.dat（Shizuku 中转用）。 */
    private var levelDatCopy: File? = null

    companion object {
        /** 工作副本总容量上限：2 GB，够放几个常用存档。 */
        const val MAX_WORKS_BYTES = 2L * 1024 * 1024 * 1024

        /**
         * 读世界出生点对应的区块坐标。
         *
         * 实测「我的世界.mcworld」：出生点方块 (-113,-99) → 区块 (-8,-7)，
         * 它周围 5×5 区块是满的；而原点 (0,0) 周围 5×5 只有 8 个区块有数据。
         * 所以中心必须跟出生点，不能写死原点 —— 否则大半是黑块。
         *
         * @return 区块坐标；读不到返回 null
         */
        private fun spawnChunkOf(levelDat: File): Pair<Int, Int>? = try {
            val json = yhjmew.nibnya.nbt.BedrockParser.parse(levelDat.absolutePath)
                ?: return null
            // BedrockParser 返回的结构里，数值字段是 {"t":3,"v":值}
            fun intOf(key: String): Int? = json.get(key)?.let { el ->
                if (!el.isJsonObject) return@let null
                val v = el.asJsonObject.get("v") ?: return@let null
                if (v.isJsonPrimitive) runCatching { v.asInt }.getOrNull() else null
            }
            val sx = intOf("SpawnX") ?: return null
            val sz = intOf("SpawnZ") ?: return null
            /*
             * ⚠️ SpawnX/SpawnZ 可能是 Int.MIN_VALUE（-2147483648），
             * 表示「未设置」。不挡掉的话 floorDiv 会算出
             * 区块坐标 -134217728 —— 那里什么都没有，地图一片空白，
             * 而且不会报错，非常难查。
             * 这里直接当作「读不到出生点」，交给包围盒兜底。
             */
            if (sx == Int.MIN_VALUE || sz == Int.MIN_VALUE) return null
            // 同理挡掉明显不合理的坐标（超出世界边界几个数量级）
            if (sx !in -30_000_000..30_000_000 || sz !in -30_000_000..30_000_000) return null
            // 方块坐标 → 区块坐标（向下取整，负数不能直接整除）
            Pair(floorDiv(sx, 16), floorDiv(sz, 16))
        } catch (_: Throwable) {
            null
        }

        /**
         * 向下取整除法。
         *
         * ⚠️ 不用 `Math.floorDiv` —— 它是 **API 24** 才有的，
         * 而本项目 minSdk = 23。出生点坐标多半是负数，
         * 直接用 `/` 会向零取整得到错误的区块（-113/16 = -7，而正确答案是 -8），
         * 地图中心会偏一格区块，且只在特定存档复现。
         */
        fun floorDiv(a: Int, b: Int): Int {
            val q = a / b
            return if (a % b != 0 && (a xor b) < 0) q - 1 else q
        }

        /**
         * 复制世界 db 到工作目录。
         *
         * 复用 [WorldViewModel] 的目录与权限判定：
         * - 能直接读就普通复制
         * - 读不了就用 Shizuku 走桥接目录
         */
        suspend fun open(
            ctx: Context,
            vm: WorldViewModel,
            worldFolder: String,
        ): MapSession {
            val worldDir = File(vm.resolveWorldPathPublic(worldFolder))
            val srcDb = File(worldDir, "db")

            // 打开前修一次归属：老版本留下的 root:root 坏档靠这个救
            try {
                vm.repairWorldOwnership(srcDb.absolutePath)
            } catch (_: Throwable) {
            }

            /*
             * 工作目录按**存档**固定，而不是每次新建（2026-12-13）。
             *
             * ## 为什么改
             * 原来叫 `working_db_map_<时间戳>`，每次打开世界都是一份全新的空目录，
             * 于是必须把整个 `db/` 重抄一遍 —— 几百 MB，手机上要好几秒。
             * 而玩家的实际改动往往只有几个 `.ldb` 文件。
             *
             * 现在按 worldFolder 派生一个稳定名字，配合下面的
             * [syncIncremental]：只复制**新增或变大**的文件。
             *
             * ## 为什么用哈希而不是原始文件夹名
             * worldFolder 可能含中文、空格、`=` 等字符，直接做目录名
             * 在不同文件系统上行为不一致。取短哈希最省事。
             */
            /*
             * ── 复用编辑器的工作副本（2026-12-18）──
             *
             * 用户原话：「我的建议是把 map 的也合并到 working……
             * 一个存档是 512mb，已经复制了一遍，就在工作目录里，
             * 不用再多复制一遍给地图用，这样子能省出 512mb」。
             *
             * 编辑器此刻如果打开的是同一个存档，它的 working_db_* 就是
             * 一份现成、完整的 db。地图直接借来读 —— 不再建自己的副本。
             *
             * ⚠️ 借来的目录**不能删**（那是编辑器的工作副本，里面可能有
             *    未保存的编辑）。所以这里用 sharedFromEditor 标记，
             *    close / prune 时都要跳过它。
             */
            val shared = vm.mapSharedWorkingDir(worldFolder)
            val sharedFromEditor = shared != null

            /*
             * 借来的目录：不再复制，直接当工作目录用。
             * 但里面可能残着 LOCK/LOG —— 删掉它们（只是临时文件）。
             */
            if (shared != null) {
                try {
                    File(shared, "LOCK").takeIf { it.exists() }?.delete()
                    File(shared, "LOG").takeIf { it.exists() }?.delete()
                    File(shared, "LOG.old").takeIf { it.exists() }?.delete()
                } catch (_: Throwable) {
                }
            }

            val stableId = worldFolder.hashCode().toUInt().toString(16)
            val keepCopy = MapSettings.keepMapCopies(ctx)
            /*
             * 关掉「保留工作副本」时用时间戳命名 —— 每个都是新目录，
             * 等价于每次都全量复制，且在会话结束时删除（见 [isTemporary]）。
             *
             * 留着固定名却每次全量复制是矛盾的：目录里会混着上一次的
             * 旧文件，而 syncIncremental 的「删掉源里没有的」虽然能
             * 兜住，但用户既然明确关掉了保留，就不该还占着磁盘。
             */
            /*
             * 目录名统一到 working_db_map_*（2026-12-19）。
             * 以前是 map_db_* —— 和编辑器的工作副本其实是同一种东西，
             * 两个前缀只让清理逻辑各处重复一遍。见 [WorksDirs]。
             */
            val dirName = if (keepCopy) {
                WorksDirs.mapDirName(stableId)
            } else {
                WorksDirs.mapTempDirName(System.currentTimeMillis())
            }
            val workDir = shared ?: File(vm.worksDir(ctx), dirName)

            /*
             * 旧版目录改名（2026-12-19）。
             *
             * `map_db_<hash>` → `working_db_map_<hash>`。只改名字、不动内容，
             * 所以用户手上已有的几百 MB 副本不用重新复制一遍。
             * 失败就当作不存在，下面照常建新目录。
             */
            if (!sharedFromEditor && !workDir.exists()) {
                val legacy = File(vm.worksDir(ctx), WorksDirs.LEGACY_MAP_PREFIX + stableId)
                if (legacy.isDirectory) {
                    WorksDirs.migrateLegacy(legacy)?.let { moved ->
                        AppLogger.info("MapSession", "旧工作副本已改名：${legacy.name} → ${moved.name}")
                    }
                }
            }
            if (!sharedFromEditor && !workDir.exists()) workDir.mkdirs()

            /*
             * ⚠️ 「能列出文件」不等于「能读文件」。
             *
             * Android 11+ 的分区存储下，`Android/data/<包名>/...` 里的目录
             * 可以 listFiles()，但里面文件的内容读不了。以前这里只判断
             * `listFiles() != null` 就走普通复制，结果复制出空壳 db，
             * 一路"成功"到最后才报「没有任何区块数据」。
             *
             * 现在按**实际复制成功的文件数**判定：一个都没读到，
             * 就当作读不了，转 Shizuku。
             *
             * sharedFromEditor 时不走复制（目录已经是现成的）。
             */
            val copied = if (sharedFromEditor) {
                workDir.listFiles()?.count { it.isFile } ?: 0
            } else if (srcDb.exists() && srcDb.isDirectory) {
                syncIncremental(srcDb, workDir)
            } else {
                0
            }

            val empty = workDir.listFiles().isNullOrEmpty() ||
                (workDir.listFiles()?.none { it.isFile } ?: true)

            if (!sharedFromEditor && (copied == 0 || empty)) {
                AppLogger.warn(
                    "MapSession",
                    "普通复制得到空库（copied=$copied），改走 Shizuku：${srcDb.absolutePath}"
                )
                // 清掉半成品，避免和 Shizuku 的结果混在一起
                try {
                    workDir.deleteRecursively()
                    workDir.mkdirs()
                } catch (_: Exception) {
                }
                copyViaShizuku(vm, srcDb, workDir)
            }

            val fileCount = workDir.listFiles()?.count { it.isFile } ?: 0
            AppLogger.info(
                "MapSession",
                "打开世界 $worldFolder：src=$srcDb copied=$copied 工作副本=$fileCount 个文件"
            )
            if (fileCount == 0) {
                throw IllegalStateException("数据库目录为空，无法读取地形：${srcDb.absolutePath}")
            }

            /*
             * 把自己复制出来的目录也登记成「这个存档的工作副本」
             * （2026-12-18）。
             *
             * ## 为什么
             * 用户原话：「如果我先点击好存档，但是我没有点击编辑玩家。
             * 那么去点击地图，地图依旧正常被缓存出来，但是他不会去点击
             * 编辑玩家让他去加载出 working_db 而是，还是旧的 map_db」。
             *
             * 不登记的话，地图这份副本对编辑器完全不透明 ——
             * 之后点「编辑玩家」，编辑器看不到它，会再复制一份
             * `working_db_*`，于是又变成两份完整副本。
             *
             * 登记之后 `SessionStore.findForWorld` 能找到它，
             * [WorldViewModel.loadPlayerData] 的复用分支会直接认领，
             * 不再复制。
             *
             * 只在「保留工作副本」开启、且目录名是稳定的
             * 稳定命名（`working_db_map_<hash>`）时登记 —— 临时副本
             * 会话结束就删，登记了只会留下孤儿元数据。
             */
            if (!sharedFromEditor && keepCopy && WorksDirs.isMapCopy(workDir.name) &&
                !WorksDirs.isMapTemporary(workDir.name)) {
                try {
                    vm.registerSessionCopy(
                        ctx = ctx,
                        dbDir = workDir,
                        worldFolder = worldFolder,
                        worldDir = worldDir,
                    )
                } catch (e: Throwable) {
                    AppLogger.warn("MapSession", "登记工作副本失败：${e.message}")
                }
            }

            val session = MapSession(workDir, worldFolder, worldDir)
            session.worksRoot = vm.worksDir(ctx)
            /*
             * 借来的目录（编辑器的工作副本）：会话结束 / 清理时绝不能删它。
             */
            session.sharedFromEditor = sharedFromEditor
            // level.dat 与 db 走同一套权限判定：读不了就经 Shizuku 中转
            session.prepareLevelDat(ctx, vm)

            /*
             * 算一次内容哈希（U3，2026-12-07）。
             *
             * 用 deep=true：快指纹只看文件数和字节数，玩家只改了几个
             * 方块时它**不会变** —— 那样磁盘缓存就永远不会失效，
             * 用户会一直看到旧地形。
             * deep 会读 MANIFEST 和 CURRENT 的内容，几 KB，可以接受。
             */
            session.worldHash = try {
                /*
                 * ⚠️ 用 ofDbDir 而不是 compute（2026-12-07 修）。
                 *
                 * workDir 是 Works/working_db_map_<hash>，它**本身就是** LevelDB 的
                 * 库根（CURRENT / MANIFEST-* / *.ldb 直接躺在里面），
                 * 没有 db/ 这一层。compute() 找的是 worldDir/db，
                 * 在这里必然不存在，于是返回空串 ——
                 * 表现就是瓦片磁盘缓存**从未生效**（用户：「开了没有占用」）。
                 */
                yhjmew.nibnya.world.WorldFingerprint.ofDbDir(workDir)
            } catch (e: Throwable) {
                AppLogger.warn("MapSession", "算存档哈希失败：${e.message}")
                ""
            }
            AppLogger.info("MapSession", "存档哈希=${session.worldHash}")


            return session
        }

        /**
         * 增量同步：只复制**新的或变大的**文件（2026-12-13）。
         *
         * ## 为什么能只复制一部分
         * LevelDB 的写入是追加式的：
         *   · `.ldb` 文件写满就封存，**之后不会再改**
         *   · 新数据写到新的 `.ldb` 或追加到 `.log`
         *   · `MANIFEST-*` 每次事务都会换一个
         *
         * 所以「同名同大小」基本可以断定没变过，跳过即可。
         * 保守起见再比一次修改时间 —— 代价只有 stat 一次。
         *
         * ## 什么情况下退回全量
         * 目标目录不存在、或者源和目标明显对不上（比如换了存档但
         * 哈希撞了），此时沿用原来的整体复制。
         *
         * @return 本次实际复制的文件数；0 表示一个都没读到
         */
        private fun syncIncremental(src: File, dst: File): Int {
            if (!dst.exists()) dst.mkdirs()

            /*
             * ⚠️ **以源为准**（2026-12-13）。
             *
             * LevelDB 的文件名不是稳定的：
             *   · compaction 会把多个 .ldb 合并成一个新的名字
             *   · 旧的会被删掉
             *   · MANIFEST-* 每写一次就换一个
             *
             * 如果只在目标目录里做「有就跳过、没有就复制」，副本会
             * 累积一堆源里已经不存在的旧文件 —— LevelDB 打开时会
             * 读到过期的 SST，表现就是「地图停在很久以前的状态」。
             *
             * 所以这里做三件事：
             *   ① 复制新增或变化的文件
             *   ② 删掉源里已经消失的文件
             *   ③ 全部复制完才返回（中途失败宁可整体放弃，交上层重来）
             */
            val srcFiles = src.listFiles() ?: return 0
            val srcNames = srcFiles.mapTo(HashSet()) { it.name }

            // ② 先删掉源里已经没有的
            dst.listFiles()?.forEach { stale ->
                if (stale.name !in srcNames) {
                    try {
                        if (stale.deleteRecursively()) {
                            AppLogger.info("MapSession", "清掉副本里过期的 ${stale.name}")
                        }
                    } catch (_: Exception) {
                    }
                }
            }

            var copied = 0
            var skipped = 0

            for (f in srcFiles) {
                val target = File(dst, f.name)
                if (f.isDirectory) {
                    copied += syncIncremental(f, target)
                    continue
                }

                /*
                 * 已有一份、大小与修改时间都一致 → 跳过。
                 *
                 * 比 mtime 是必要的：LevelDB 的 .log 会原地追加，
                 * 绝大多数情况下长度会变，但 compaction 之后可能出现
                 * 「同长度不同内容」。带上 mtime 能挡掉绝大部分，
                 * 剩下的靠 LevelDB 自己的校验和兜底。
                 */
                if (target.exists() &&
                    target.length() == f.length() &&
                    target.lastModified() == f.lastModified()
                ) {
                    skipped++
                    continue
                }

                try {
                    f.inputStream().use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    target.setLastModified(f.lastModified())
                    copied++
                } catch (e: Exception) {
                    /*
                     * Android 11+ 的目录能列但文件读不了 —— 一个都读不到
                     * 就返回 0，让上层转 Shizuku。
                     */
                    if (copied == 0 && skipped == 0) return 0
                }
            }

            if (copied > 0) {
                AppLogger.info(
                    "MapSession",
                    "增量同步 ${src.name}: 复制 $copied 个，跳过 $skipped 个"
                )
            }
            return copied + skipped
        }

        /**
         * 普通目录复制。保留子目录（LevelDB 可能有 .sst 分片）。
         *
         * @return 实际复制成功的文件数；0 表示一个都没读到
         */
        private fun copyTree(src: File, dst: File): Int {
            if (!dst.exists()) dst.mkdirs()
            val children = src.listFiles() ?: return 0
            var ok = 0
            for (f in children) {
                val target = File(dst, f.name)
                if (f.isDirectory) {
                    ok += copyTree(f, target)
                } else {
                    try {
                        f.inputStream().use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        ok++
                    } catch (e: Exception) {
                        /*
                         * ⚠️ 这里以前只 warn 一句就继续，导致一个很阴的 bug：
                         *
                         * Android 11+ 分区存储下，`Android/data/<包名>/.../db`
                         * 这个**目录**可以 listFiles()，但里面每个**文件**都读不了
                         * （EACCES）。于是每个文件都在这里失败、被跳过，
                         * 复制出来的是一个"结构完整、内容全空"的 db 目录。
                         *
                         * 后续全都能"成功"：workDir.listFiles() 非空（有条目）、
                         * PlayerDbManager 能打开空库、ChunkIndex.scan 扫到 0 个区块
                         * -> 界面报「这个维度没有任何区块数据」。
                         *
                         * 表现为「不管换哪个世界地图都是空的」，且日志里
                         * 只有一行不起眼的 warn —— 极难定位。
                         * 所以复制失败必须计数上报，不能吞。
                         */
                        AppLogger.warn("MapSession", "复制失败 ${f.name}: ${e.message}")
                    }
                }
            }
            return ok
        }

        /**
         * Shizuku 兜底：先 cp 到桥接目录，再读回私有目录。
         *
         * 与 [WorldViewModel.loadPlayerData] 同一套路 ——
         * 它已经处理了 mkdir / chmod / 清空 这些细节。
         */
        private fun copyViaShizuku(vm: WorldViewModel, srcDb: File, workDir: File) {
            // 直接用 MainActivity 的常量，避免两处硬编码路径漂移
            val bridgeRoot = yhjmew.nibnya.MainActivity.BRIDGE_ROOT
            val bridge = File(bridgeRoot, "map_load_${System.currentTimeMillis()}")
            try {
                vm.runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"$bridgeRoot\"")).waitFor()
                vm.runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"${bridge.absolutePath}\"")).waitFor()
                vm.runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"${bridge.absolutePath}\"")).waitFor()

                val cp = vm.runShizukuCmd(
                    arrayOf("sh", "-c", "cp -rf \"${srcDb.absolutePath}/.\" \"${bridge.absolutePath}/\"")
                )
                if (cp.waitFor() != 0) {
                    throw IllegalStateException("Shizuku 复制数据库失败")
                }
                vm.runShizukuCmd(arrayOf("sh", "-c", "chmod -R 777 \"${bridge.absolutePath}\"")).waitFor()

                copyTree(bridge, workDir)
            } finally {
                try {
                    vm.runShizukuCmd(arrayOf("sh", "-c", "rm -rf \"${bridge.absolutePath}\"")).waitFor()
                } catch (_: Exception) {
                }
            }
        }
    }

    /** 瓦片图层。第一次 [createTiles] 时建立，[close] 时销毁。 */
    private var tiles: SaveTiles? = null

    /**
     * 把 level.dat 弄到「一定能读」的位置。
     *
     * 顺序：
     *   ① 编辑器已经复制过一份（`Works/level.dat`）→ 直接用它（2026-12-18）
     *   ② 原存档能直接读 → 原地读（老版本路径 `/storage/emulated/0/games/...`
     *      就是这种情况，本来就没问题）
     *   ③ 读不了 → Shizuku 复制到兜底目录，再拉回工作副本
     *
     * ## 为什么先看编辑器那份
     * 用户原话：「map_level_1797602448878.dat, level.dat 也是如此 但是情况
     * 和这个不一样，它是会多复制出来一份，应该直接用原来的就可以，
     * 而不是说还要再复制」。
     *
     * 打开存档时编辑器已经把 level.dat 复制到 `Works/level.dat` 了
     * （[WorldViewModel.loadLevelDat]），地图再抄一份 `map_level_*.dat`
     * 是纯重复。而且两份内容一旦分叉（一边改了没同步），地图的种子层
     * 就会和存档对不上。
     *
     * ⚠️ 只**读**它，不写、也不标记成「我们复制的」（levelDatCopy 保持
     *    null），这样 cleanupCopies 不会把编辑器的文件删掉。
     *
     * ## 为什么用「读一个字节」来判断而不是 `canRead()`
     * `File.canRead()` 在分区存储下会对 `Android/data` 里的文件
     * 返回 true（SELinux 拦在 open 那一层，不在 stat 那一层），
     * 用它判断会走错分支。实际打开读一下才是可靠的。
     */
    private fun prepareLevelDat(ctx: Context, vm: WorldViewModel) {
        val src = File(worldDir, "level.dat")
        if (!src.exists()) {
            AppLogger.warn("MapSession", "level.dat 不存在：${src.absolutePath}")
            return
        }

        /*
         * ① 编辑器复制过的那份。
         *
         * ⚠️ `Works/level.dat` 是**所有世界共用**的一个文件名 ——
         *    必须确认编辑器当前打开的就是这个世界，否则会把 A 的
         *    种子/出生点画到 B 的地图上（两层完全错位）。
         */
        if (vm.lastLoadedWorldFolder == worldFolder) {
            val editorCopy = File(vm.worksDir(ctx), yhjmew.nibnya.MainActivity.LEVEL_DAT_NAME)
            if (editorCopy.isFile && editorCopy.length() > 0L && probeReadable(editorCopy)) {
                levelDatFile = editorCopy
                AppLogger.info("MapSession", "直接复用编辑器的 level.dat：${editorCopy.name}")
                return
            }
        }

        // ② 试试原地读
        if (probeReadable(src)) {
            levelDatFile = src
            return
        }

        // ③ Shizuku 中转
        val fallback = File(vm.worksDir(ctx), "map_level_${System.currentTimeMillis()}.dat")
        val ok = try {
            val bridgeRoot = yhjmew.nibnya.MainActivity.BRIDGE_ROOT
            val bridgeFile = bridgeRoot + "map_level.dat"
            vm.runShizukuCmd(arrayOf("sh", "-c", "mkdir -p \"$bridgeRoot\"")).waitFor()
            vm.runShizukuCmd(
                arrayOf("sh", "-c", "cp \"${src.absolutePath}\" \"$bridgeFile\"")
            ).waitFor()
            vm.runShizukuCmd(arrayOf("sh", "-c", "chmod 666 \"$bridgeFile\"")).waitFor()

            val bf = File(bridgeFile)
            if (!bf.exists()) false else {
                fallback.parentFile?.mkdirs()
                bf.copyTo(fallback, overwrite = true)
                try {
                    vm.runShizukuCmd(arrayOf("sh", "-c", "rm -f \"$bridgeFile\"")).waitFor()
                } catch (_: Exception) {
                }
                probeReadable(fallback)
            }
        } catch (e: Exception) {
            AppLogger.warn("MapSession", "level.dat Shizuku 中转失败: ${e.message}")
            false
        }

        if (ok) {
            levelDatCopy = fallback
            levelDatFile = fallback
            AppLogger.info("MapSession", "level.dat 经 Shizuku 中转：${fallback.absolutePath}")
        } else {
            // 读不到就保持原路径，让 readLevelMeta 自己判空 —— 
            // 不许编一个假种子，那会画出和存档完全对不上的地形
            AppLogger.warn(
                "MapSession",
                "level.dat 读不出内容，种子层将不会显示：${src.absolutePath}"
            )
        }
    }

    /** 真打开读一个字节，确认能读到内容（不是只看 canRead）。 */
    private fun probeReadable(f: File): Boolean = try {
        if (!f.isFile || f.length() == 0L) false
        else java.io.FileInputStream(f).use { it.read() >= 0 || f.length() > 0 }
    } catch (_: Throwable) {
        false
    }

    /**
     * 取本会话的瓦片图层（单例）。
     *
     * 同一个世界只应该有一套瓦片缓存 —— 每次切页面都新建的话
     * 20 MB 的位图缓存会反复分配/回收，明显掉帧。
     */
    @Synchronized
    fun createTiles(ctx: Context): SaveTiles {
        /*
         * 磁盘缓存（U3，2026-12-07）。
         *
         * 每次 createTiles 都新建一个实例而不是复用上次的：
         * 上一次的 MapSession 可能已经被销毁（世界换了），
         * 复用一个指向旧哈希的缓存会写到错误的目录。
         * 实例本身很轻（就是一个目录路径 + 一个写队列）。
         */
        val disk = if (worldHash.isNotBlank() && MapSettings.diskCacheEnabled(ctx)) {
            TileDiskCache(File(worksRoot, "tiles")).also {
                it.worldHash = worldHash
                it.dimension = MapSettings.dimension(ctx)
                tileDiskCache = it

                /*
                 * 超限淘汰（2026-12-07）。
                 *
                 * 放在后台线程：要遍历几万个文件算大小，
                 * 在主线程做会让「打开地图」卡一下。
                 * 淘汰本身不紧急 —— 超了就先超着，晚几秒腾出来没关系。
                 */
                val limit = MapSettings.diskCacheMb(ctx) * 1024L * 1024L
                Thread {
                    try {
                        it.pruneToLimit(limit)
                    } catch (_: Throwable) {
                    }
                }.apply { isDaemon = true }.start()
            }
        } else {
            null
        }

        tiles?.let { existing ->
            existing.attachDiskCache(disk)
            return existing
        }
        val reader = ChunkReader(database().rawDb())
        val created = SaveTiles(
            reader = reader,
            colors = BlockColorTable.get(ctx),
            cacheBytes = MapSettings.cacheMb(ctx) * 1024 * 1024,
            threadCount = MapSettings.threads(ctx),
            chunkEntries = MapSettings.chunkEntries(ctx),
            initialDiskCache = disk,
        )
        tiles = created
        return created
    }

    /**
     * 读世界种子和存档版本，建出种子地形层。
     *
     * 读不到种子（老存档、损坏的 level.dat）时返回 null，
     * 调用方应当把底图留空 —— 而不是画一张随机地形骗人。
     */
    @Synchronized
    fun createSeedSource(ctx: Context): SeedTerrainSource? {
        seedSource?.let { return it }
        if (!SeedTerrainSource.available) return null
        // 用户可以在设置里关掉（低端机省 CPU）
        if (!MapSettings.seedLayerEnabled(ctx)) return null

        val meta = readLevelMeta() ?: return null
        val created = SeedTerrainSource(meta.seed, meta.mcLevel, 0)
        seedSource = created
        return created
    }

    /**
     * 切维度：存档层和种子层要一起切，否则一个还画着主世界、
     * 一个已经画下界，两层叠在一起完全是错位的地形。
     */
    @Synchronized
    fun setDimension(dim: Int) {
        tiles?.dimension = dim
        seedSource?.setDimension(dim)
    }

    /** level.dat 里地图需要的两个字段。 */
    private class LevelMeta(val seed: Long, val mcLevel: Int, val version: String?)

    private fun readLevelMeta(): LevelMeta? = try {
        val json = yhjmew.nibnya.nbt.BedrockParser.parse(levelDatFile.absolutePath)
            ?: return null

        fun primitive(key: String) = json.get(key)?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("v")?.takeIf { it.isJsonPrimitive }

        /*
         * ⚠️ RandomSeed 是 Long，但 BedrockParser 把 t=4 解成 JSON number，
         * 超出 2^53 时双击精度会丢。Minecraft 的世界种子是任意 64 位值，
         * 所以这里直接用 asString 再转 Long，避免经过 double。
         */
        val seedEl = primitive("RandomSeed") ?: return null
        val seed = runCatching { seedEl.asString.toLong() }.getOrNull() ?: return null

        // InventoryVersion 是实际存档版本（"1.26.52"）；
        // 老存档可能只有 lastOpenedWithVersion（int[5]），那种情况退回最新档。
        val verEl = json.get("InventoryVersion")?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("v")?.takeIf { it.isJsonPrimitive }
        val version = verEl?.asString

        LevelMeta(seed, SeedTerrainSource.fromVersionString(version), version)
    } catch (_: Throwable) {
        null
    }

    /** 列探测按需创建 —— 只有传送时才用得上。 */
    private val columnProbe: ColumnProbe by lazy { ColumnProbe(database().rawDb()) }

    /** 每个维度一套群系遮罩（2026-12-12 重做）。 */
    private val biomeMasks = HashMap<Int, BiomeMask>()

    /**
     * 释放**所有可重建**的缓存（2026-12-13）。
     *
     * 这些数据都能重新算出来，只是慢一点 —— 系统内存紧张时
     * 优先牺牲它们，避免被 LMK 杀掉整个进程。
     *
     * @param aggressive true = 连种子层瓦片也清（重建成本最高，
     *                   非紧急情况不要用）
     */
    @Synchronized
    fun releaseCaches(aggressive: Boolean) {
        biomeMasks.values.forEach { it.clear() }
        biomeMasks.clear()

        // 实体与区块索引是整库扫描的结果，重建要几秒 —— 只在紧急时丢
        if (aggressive) {
            entitiesByDim.clear()
            chunkKeysByDim.clear()
            tiles?.dropCache()
        }
    }

    /**
     * 只保留当前维度的遮罩缓存（2026-12-13）。
     *
     * 每个 [BiomeMask] 有自己的区块缓存（4096 条 × 1 KB ≈ 4 MB）
     * 和推演网格。三个维度都留着就是 12 MB 常驻，切来切去还会
     * 继续累积。切维度时把别的清掉即可 —— 重建成本很低。
     */
    @Synchronized
    fun trimBiomeMasks(keep: Int) {
        val it = biomeMasks.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key != keep) {
                e.value.clear()
                it.remove()
            }
        }
    }

    /**
     * 单个区块的概要（2026-12-18，待办第 6 项）。
     *
     * ## 为什么不是「每个方块都列出来」
     * 一个区块 16×16×384 = 98225 个方块，全列出来没法看也没法用。
     * 用户真正想知道的通常只有三件事：
     *
     * ```
     * 这个区块有哪些方块（种类 + 大致数量）
     * 里面有什么实体
     * 群系是什么
     * ```
     *
     * 所以这里返回统计而不是明细 —— 方块按出现次数倒序，实体按类型分组。
     *
     * ⚠️ 会读库，必须在 IO 线程调用。
     */
    class ChunkSummary(
        /** 方块统计：名字 -> 出现次数，按次数倒序。 */
        val blocks: List<Pair<String, Int>>,
        /** 这个区块里的实体（只保留坐标与类型）。 */
        val entities: List<MapEntity>,
        /** 群系分布：Bedrock id -> 列数（256 列）。 */
        val biomes: List<Pair<Int, Int>>,
        /** 这个区块有几个子区块。 */
        val subChunkCount: Int,
    )

    /**
     * 读一个区块的概要。⚠️ 会读库，需 IO 线程。
     */
    fun chunkSummary(cx: Int, cz: Int, dim: Int): ChunkSummary? {
        return try {
            val reader = yhjmew.nibnya.map.ChunkReader(database().rawDb())
            val chunk = reader.readChunk(cx, cz, dim) ?: return null

            /* ① 方块统计：遍历每个子区块的每一层 */
            val counts = HashMap<String, Int>()
            for (sub in chunk.subChunks.values) {
                sub.layer.palette.forEach { e ->
                    counts[e.name] = (counts[e.name] ?: 0) + 1
                }
                sub.overlay?.palette?.forEach { e ->
                    counts[e.name] = (counts[e.name] ?: 0) + 1
                }
            }

            /* ② 实体 */
            val ents = try {
                entities(dim).filter {
                    (it.x.toInt() shr 4) == cx && (it.z.toInt() shr 4) == cz
                }
            } catch (_: Throwable) {
                emptyList()
            }

            /* ③ 群系分布：256 列各自的 id 计数 */
            val bioCounts = HashMap<Int, Int>()
            chunk.biomes?.ids?.forEach { id ->
                if (id >= 0) bioCounts[id] = (bioCounts[id] ?: 0) + 1
            }

            ChunkSummary(
                blocks = counts.entries.sortedByDescending { it.value }
                    .map { it.key to it.value },
                entities = ents,
                biomes = bioCounts.entries.sortedByDescending { it.value }
                    .map { it.key to it.value },
                subChunkCount = chunk.subChunks.size,
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 区块体检（2026-12-18）。
     *
     * ⚠️ 会读该区块的键，必须在 IO 线程调用。
     */
    fun inspectChunk(cx: Int, cz: Int, dim: Int): yhjmew.nibnya.map.ChunkReader.ChunkHealth =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).inspectChunk(cx, cz, dim)

    /**
     * 删掉一个区块（2026-12-18）。
     *
     * ⚠️ 会写库，必须在 IO 线程调用。
     */
    fun snapshotChunkForDelete(cx: Int, cz: Int, dim: Int): List<Pair<ByteArray, ByteArray>> =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).snapshotChunkForDelete(cx, cz, dim)

    fun restoreChunkSnapshot(items: List<Pair<ByteArray, ByteArray>>): Boolean =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).restoreChunkSnapshot(items)

    fun deleteChunk(cx: Int, cz: Int, dim: Int): Int =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).deleteChunk(cx, cz, dim)

    /** 重建一个区块（清掉损坏内容 + 写一份最小合法结构）（2026-12-18）。 */
    fun rebuildChunk(cx: Int, cz: Int, dim: Int): Boolean =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).rebuildChunk(cx, cz, dim)

    /** 该区块的子区块版本分布（2026-12-18）。⚠️ 会读库，需 IO 线程。 */
    fun subChunkVersions(cx: Int, cz: Int, dim: Int): Map<Int, Int> =
        yhjmew.nibnya.map.ChunkReader(database().rawDb()).subChunkVersions(cx, cz, dim)

    /**
     * 长按读数：这一列的地表方块与高度（2026-12-13）。
     *
     * ## 为什么不用 ChunkSurfaceCache
     * 那个缓存只有颜色和高度，**没有方块名**。而用户长按最想知道的
     * 正是「这里是什么方块」（btr 的标题就是
     * `(X,Z) 区块(cx,cz) 高度:64 方块:stone 群系:平原`）。
     *
     * 这里直接翻子区块的调色板取名字，一次只读一个区块，代价很小。
     *
     * ⚠️ 会读库，必须在 IO 线程调用。
     *
     * @return 高度与方块名；没有地形数据时返回 null
     */
    fun columnInfoAt(x: Int, z: Int, dim: Int): Pair<Int, String>? {
        val cx = x shr 4
        val cz = z shr 4
        val lx = x and 15
        val lz = z and 15
        return try {
            val chunk = ChunkReader(database().rawDb()).readChunk(cx, cz, dim)
                ?: return null

            /*
             * 从最高的子区块往下找第一个非空层。
             *
             * 不能只取「最高子区块」：它常常是全空气，真正的地表在
             * 下面一层。逐层找比一次到位更稳。
             */
            val maxY = chunk.subChunks.keys.maxOrNull() ?: return null
            for (yi in maxY downTo (chunk.subChunks.keys.minOrNull() ?: maxY)) {
                val sub = chunk.subChunks[yi] ?: continue
                // 子区块内的 Y 是 0..15；世界 Y = yIndex*16 + iy - 64
                for (iy in 15 downTo 0) {
                    val e = sub.layer.entryAt(lx, iy, lz) ?: continue
                    if (e.name.contains("air") || e.name.contains("Air")) continue
                    val worldY = yi * 16 + iy - 64
                    return worldY to e.name
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 长按点位的完整信息（2026-12-17）。
     *
     * ## 为什么单独加一个类
     * 长按菜单现在要能「复制方块 ID」和「复制群系 ID」——
     * 这两样是**技术标识**，不是给人看的名字：
     *   · 方块 ID：`minecraft:grass_block`，有时还带 states
     *   · 群系 ID：数字（Java/Bedrock 编号），玩家拿去写命令或填表
     *
     * 原来的 `columnInfoAt` 只回「高度 + 名字」，拿不到这两者，
     * 所以补一个结构化结果。
     *
     * ⚠️ 会读库，必须在 IO 线程调用。
     */
    class BlockInfo(
        /** 地表方块的世界 Y。 */
        val y: Int,
        /** 方块全名，含命名空间，如 `minecraft:grass_block`。 */
        val blockId: String,
        /** 方块状态串（如 `["age=7"]`），没有时为空列表。 */
        val blockStates: List<String>,
        /** 群系数字 id；读不到为 -1。 */
        val biomeId: Int,
        /** 群系显示名；读不到为 null。 */
        val biomeName: String?,
    )

    /**
     * 查某坐标的完整方块 / 群系信息。⚠️ 会读库，需 IO 线程。
     */
    fun blockInfoAt(x: Int, z: Int, dim: Int): BlockInfo? {
        val cx = x shr 4
        val cz = z shr 4
        val lx = x and 15
        val lz = z and 15
        return try {
            val chunk = ChunkReader(database().rawDb()).readChunk(cx, cz, dim)
                ?: return null

            /*
             * 地表方块：从最高子区块往下找第一个非空气块。
             *
             * 和 columnInfoAt 同样的逻辑 —— 那里不能复用，
             * 因为这里还要拿 states，而 PaletteEntry 里才有。
             */
            var foundY = Int.MIN_VALUE
            var foundId: String? = null
            var foundStates: List<String> = emptyList()

            val keys = chunk.subChunks.keys
            val maxY = keys.maxOrNull()
            if (maxY != null) {
                for (yi in maxY downTo (keys.minOrNull() ?: maxY)) {
                    val sub = chunk.subChunks[yi] ?: continue
                    for (iy in 15 downTo 0) {
                        val e = sub.layer.entryAt(lx, iy, lz) ?: continue
                        if (e.name.contains("air") || e.name.contains("Air")) continue
                        foundY = yi * 16 + iy - 64
                        foundId = e.name
                        foundStates = e.tags
                        break
                    }
                    if (foundId != null) break
                }
            }

            // 群系：存档优先，读不到退回种子推演
            val bioRaw = chunk.biomes?.at(lx, lz)
            val bioId = when {
                bioRaw != null && bioRaw >= 0 -> BiomeIds.toJava(bioRaw)
                else -> seedSource?.biomeAt(x, z) ?: -1
            }

            if (foundId == null && bioId < 0) return null

            BlockInfo(
                y = if (foundY == Int.MIN_VALUE) Int.MIN_VALUE else foundY,
                blockId = foundId ?: "",
                blockStates = foundStates,
                biomeId = bioId,
                biomeName = if (bioId >= 0) BiomeColors.nameOf(bioId) else null,
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 查某坐标的群系名（长按读数用）。⚠️ 会读库，需 IO 线程。
     *
     * 单点查询，不走遮罩那条路。
     */
    /**
     * 单区块内的群系组成（2026-12-31，长按标题用）。
     *
     * 从区块的 Data3D/Data2D 顶部群系列（16×16）统计不同群系及占比，
     * 返回 [(Java 群系 id, 占比%)] 按占比从高到低。
     * 读不到区块群系数据时返回空列表。
     * ⚠️ 会读库，需 IO 线程。
     */
    fun chunkBiomeSummary(cx: Int, cz: Int, dim: Int): List<Pair<Int, Int>> {
        return try {
            val col = ChunkReader(database().rawDb()).readChunk(cx, cz, dim)?.biomes
                ?: return emptyList()
            val counts = HashMap<Int, Int>()
            for (raw in col.ids) {
                if (raw < 0) continue
                val java = BiomeIds.toJava(raw)
                if (java < 0) continue
                counts[java] = (counts[java] ?: 0) + 1
            }
            if (counts.isEmpty()) return emptyList()
            counts.entries
                .map { (id, n) -> Pair(id, Math.round(n * 100f / 256f)) }
                .sortedByDescending { it.second }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun biomeNameAt(x: Int, z: Int, dim: Int): String? {
        val src = seedSource
        val id = try {
            /*
             * 存档是 Bedrock id，读出来要转成 Java id 才能查名字
             * （2026-12-12）。转换失败时退回种子推演。
             */
            val raw = ChunkReader(database().rawDb())
                .readChunk(x shr 4, z shr 4, dim)
                ?.biomes?.at(x and 15, z and 15)
            when {
                raw != null && raw >= 0 -> BiomeIds.toJava(raw)
                else -> src?.biomeAt(x, z) ?: -1
            }
        } catch (_: Throwable) {
            -1
        }
        if (id < 0) return null
        return BiomeColors.nameOf(id)
            ?: yhjmew.nibnya.nbt.NbtTranslator.getString(
                yhjmew.nibnya.R.string.biome_unknown_fmt, id,
            )
    }

    /**
     * 取（或创建）该维度的群系遮罩。
     *
     * 和以前的瓦片源不同：它不参与地图的瓦片管线，只是一张
     * 按视口算出来的覆盖位图。
     */
    @Synchronized
    fun biomeMask(dim: Int): BiomeMask =
        biomeMasks.getOrPut(dim) {
            BiomeMask(database().rawDb()).also {
                it.dim = dim
                it.seedSource = seedSource
            }
        }

    /** 每个维度扫一次实体就够。 */
    private val entitiesByDim = HashMap<Int, List<MapEntity>>()

    /**
     * 该维度保存的实体（2026-12-09）。
     *
     * 用区块集合过滤维度 —— 实体的键里没有维度信息，
     * 只能看它的坐标在哪个维度的区块范围内。
     *
     * ⚠️ 第一次会全库扫描，必须在 IO 线程调用。
     */
    @Synchronized
    fun entities(dim: Int): List<MapEntity> =
        entitiesByDim[dim]
            ?: EntityIndex(database().rawDb())
                .scan(dim)
                .also { entitiesByDim[dim] = it }

    /**
     * 目标位置有没有能站的地方；有就返回修正后的 Y。
     *
     * ⚠️ 会读区块，必须在 IO 线程调用。
     */
    fun safeY(x: Int, z: Int, dim: Int, preferredY: Int): Int? =
        columnProbe.findSafeY(x, z, dim, preferredY)

    /**
     * level.dat 里的出生点（2026-12-09）。
     *
     * 读的是本会话准备的可读副本，不是游戏目录里那份 ——
     * Android 11+ 下后者经常读不了。
     *
     * @return null = 读不到（老存档可能没有 SpawnX/SpawnZ）
     */
    fun spawnPoint(): Triple<Int, Int, Int>? = try {
        val json = yhjmew.nibnya.nbt.BedrockParser.parse(levelDatFile.absolutePath)
            ?: return null

        fun intOf(key: String): Int? = json.get(key)
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("v")
            ?.takeIf { it.isJsonPrimitive }
            ?.asInt

        val x = intOf("SpawnX") ?: return null
        val y = intOf("SpawnY") ?: 64
        val z = intOf("SpawnZ") ?: return null
        Triple(x, y, z)
    } catch (_: Throwable) {
        null
    }

    /* ── 单个实体（2026-12-19）────────────────────────────
     *
     * 「编辑实体」需要把一个实体的 NBT 完整取出来、改完再写回去。
     * 键格式见 [EntityIndex]：`"actorprefix"`（11 字节）+ 8 字节 uid。
     */

    /**
     * 读一个实体的原始 NBT（小端 Bedrock NBT 字节）。
     *
     * @return null = 数据库里没有这条记录
     */
    fun entityRaw(uid: Long): ByteArray? = try {
        database().rawDb().get(actorKey(uid))
    } catch (_: Throwable) {
        null
    }

    /**
     * 写回一个实体的原始 NBT。
     *
     * ⚠️ 只改**工作副本**。真正的存档写回仍走地图页的「保存」——
     * 那条路径会先备份、再走 Shizuku/SAF，不能在这里绕过。
     *
     * @return true = 写成功
     */
    fun putEntityRaw(uid: Long, raw: ByteArray): Boolean {
        // 实体的维度 / 区块归属由 digp 记录，本方法不碰它 ——
        // 改坐标不需要同步摘要，游戏自己会重建。
        return database().putRaw(actorKey(uid), raw)
    }

    /**
     * 新建一条空实体（2026-12-20）。
     *
     * 用户原话：「创建一个空的数据就像全局数据里面的那些旧版本没有的，
     * 但是可以创建空的数据出来，但是所有东西只能让玩家自己去填写。
     * 就相当于一个空位，然后由玩家自己长按根节点去添加」。
     *
     * 所以这里**只写一个空 Compound**，不塞 identifier、Pos 或任何
     * 猜测字段 —— 塞半个假实体的后果是游戏把它当成未知实体直接删掉，
     * 用户填到一半就没了。
     *
     * 写入两处：
     *   1. `actorprefix` + uid      —— 实体本体（空 NBT）
     *   2. 对应区块的 digp 值追加 uid —— 否则下次扫描找不到它属于哪个区块
     *
     * @param cx 区块 x
     * @param cz 区块 z
     * @return 新 uid；失败返回 null
     */
    fun addEmptyEntity(cx: Int, cz: Int, dim: Int): Long? = try {
        val db = database().rawDb()

        // 生成一个没被占用的 uid（8 字节，随便取但不重复）
        var uid = 0L
        var tries = 0
        while (tries < 64) {
            uid = java.util.UUID.randomUUID().mostSignificantBits
            if (db.get(actorKey(uid)) == null) break
            tries++
        }
        if (tries >= 64) return null

        // 空 NBT：一个什么都没有的 Compound
        val raw = yhjmew.nibnya.nbt.BedrockParser.writeToBytes(JsonObject())
        if (!database().putRaw(actorKey(uid), raw)) return null

        // digp：把 uid 追加到该区块那条记录后面
        val dk = digestKey(cx, cz, dim)
        val old = db.get(dk)
        val add = ByteArray(8)
        for (i in 0 until 8) add[i] = ((uid ushr (8 * i)) and 0xFF).toByte()
        val merged = if (old == null) add else old + add
        if (!database().putRaw(dk, merged)) {
            // 索引写失败就把本体也撤掉，别留一条孤儿
            db.delete(actorKey(uid))
            return null
        }
        uid
    } catch (_: Throwable) {
        null
    }

    /** `"digp"` + x:i32 + z:i32 [+ dim:i32]，全部小端。 */
    private fun digestKey(cx: Int, cz: Int, dim: Int): ByteArray {
        val prefix = "digp".toByteArray(Charsets.UTF_8)
        val size = if (dim == 0) 12 else 16
        val k = ByteArray(size)
        System.arraycopy(prefix, 0, k, 0, prefix.size)
        val buf = java.nio.ByteBuffer.wrap(k).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.putInt(4, cx)
        buf.putInt(8, cz)
        if (dim != 0) buf.putInt(12, dim)
        return k
    }

    /**
     * 删掉一只实体（2026-12-20）。
     *
     * 两处都要动：
     *   1. `actorprefix` + uid  —— 实体本体
     *   2. 每条 digp 值里那个 8 字节 uid —— 区块归属索引
     *
     * 只删前者的话，游戏会在区块加载时按索引去找、找不到就当异常；
     * 只删后者的话实体本体还在库里，下次扫描又冒出来。
     *
     * ⚠️ 只改工作副本。写回存档仍走地图页的「保存」。
     *
     * @return true = 两步都成功
     */
    fun deleteEntity(uid: Long): Boolean = try {
        val db = database().rawDb()
        val key = actorKey(uid)
        val existed = db.get(key) != null
        db.delete(key)

        // 清 digp 索引里的这个 uid
        val target = ByteArray(8)
        for (i in 0 until 8) target[i] = ((uid ushr (8 * i)) and 0xFF).toByte()

        val prefix = "digp".toByteArray(Charsets.UTF_8)
        val victims = ArrayList<ByteArray>(2)
        db.iterator().use { it ->
            it.seekToFirst()
            while (it.isValid()) {
                val k = it.key
                val v = it.value
                if (k != null && v != null && k.size >= 12 && v.size >= 8 &&
                    k.size <= 16 && startsWithBytes(k, prefix)
                ) {
                    // 值里可能有多个 uid，找出这个 uid 的位置
                    var off = 0
                    var hit = false
                    while (off + 8 <= v.size) {
                        var same = true
                        for (i in 0 until 8) {
                            if (v[off + i] != target[i]) { same = false; break }
                        }
                        if (same) { hit = true; break }
                        off += 8
                    }
                    if (hit) victims.add(k)
                }
                it.next()
            }
        }
        victims.forEach { k ->
            // 重写去掉这一个 uid 的值
            val old = db.get(k) ?: return@forEach
            val remain = ArrayList<Byte>()
            var off = 0
            while (off + 8 <= old.size) {
                var same = true
                for (i in 0 until 8) {
                    if (old[off + i] != target[i]) { same = false; break }
                }
                if (!same) {
                    for (i in 0 until 8) remain.add(old[off + i])
                }
                off += 8
            }
            if (remain.isEmpty()) {
                db.delete(k)
            } else {
                database().putRaw(k, remain.toByteArray())
            }
        }
        existed
    } catch (_: Throwable) {
        false
    }

    private fun startsWithBytes(a: ByteArray, p: ByteArray): Boolean {
        if (a.size < p.size) return false
        for (i in p.indices) if (a[i] != p[i]) return false
        return true
    }

    /** `"actorprefix"` + 8 字节小端 uid。 */
    private fun actorKey(uid: Long): ByteArray {
        val key = ByteArray(19)
        val prefix = "actorprefix".toByteArray(Charsets.UTF_8)
        System.arraycopy(prefix, 0, key, 0, prefix.size)
        for (i in 0 until 8) {
            key[11 + i] = ((uid ushr (8 * i)) and 0xFF).toByte()
        }
        return key
    }

    /** 该维度有没有任何区块数据（用于「这个维度是空的」提示）。 */
    fun hasChunkData(dim: Int): Boolean {
        val dbRef = database().rawDb()
        return !ChunkIndex(dbRef).scan(dim).isEmpty
    }

    /**
     * 地图打开时应该居中到哪。
     *
     * 顺序与 [render] 一致：**出生点 → 包围盒中心**。
     * 实测存档的原点周围常常是空的，用包围盒中心也会偏，
     * 所以出生点优先。
     *
     * @return 区块坐标；这个维度完全没有数据时返回 null
     */
    fun anchorChunk(dim: Int = 0, mode: Int = MapSettings.ANCHOR_SPAWN): Pair<Int, Int>? {
        /*
         * 三种锚点（2026-12-20 改成可配置，参考 BedrockMap）：
         *   ANCHOR_ORIGIN  主世界坐标原点 (0,0)
         *   ANCHOR_SPAWN   世界出生点（level.dat 的 SpawnX/Z）
         *   ANCHOR_PLAYER  本地玩家当前位置
         *
         * 出生点只在主世界有意义 —— level.dat 里的 SpawnX/Z 是主世界的。
         * 其余维度一律用自己数据的包围盒中心（否则切到地狱时会定位到
         * 主世界对应的区块，看起来像「维度是空的」）。
         */
        when (mode) {
            MapSettings.ANCHOR_ORIGIN -> {
                // 原点对任何维度都成立，直接返回区块 (0,0)
                if (dim == 0) return Pair(0, 0)
            }
            MapSettings.ANCHOR_PLAYER -> {
                val p = playerPos
                if (p != null && p.dimension == dim) {
                    return Pair(
                        Math.floorDiv(p.x.toInt(), 16),
                        Math.floorDiv(p.z.toInt(), 16),
                    )
                }
                // 玩家不在这个维度 → 回落到出生点/包围盒
            }
            else -> {
                if (dim == 0) spawnChunkOf(levelDatFile)?.let { return it }
            }
        }
        val bounds = ChunkIndex(database().rawDb()).scan(dim)
        if (bounds.isEmpty) return Pair(0, 0)
        return Pair(bounds.centerCx, bounds.centerCz)
    }

    /**
     * 重新读一次玩家位置（U5-1，2026-12-08）。
     *
     * 调用时机：
     *   · 会话刚打开时（openWorld 之后）
     *   · 用户在游戏里动过、重新打开地图时
     *
     * 不在 onDraw / 每帧调用 —— 那是热路径，每帧开一次 LevelDB
     * 会直接把帧率打下来。位置本来也不怎么变。
     */
    /**
     * 直接覆盖已知的玩家位置（U5-2，2026-12-08）。
     *
     * ## 为什么需要它，而不是传送完调 refreshPlayerPos()
     * [refreshPlayerPos] 读的是**本会话自己的库**（`Works/working_db_map_*`）。
     * 传送写的是新建的 `working_db_*` 和游戏存档 —— 会话那份副本
     * 从头到尾没变过，所以刷新读回来的还是旧位置。
     * 用户看到的就是「提示说传送成功，但头像没动」。
     *
     * 我们**明确知道**传送目标，直接写进来比再读一次磁盘又快又准。
     */
    fun setPlayerPos(x: Double, z: Double, y: Double, dimension: Int) {
        playerPos = MapPlayerPos.Pos(x = x, z = z, y = y, dimension = dimension)
    }

    fun refreshPlayerPos() {
        playerPos = try {
            MapPlayerPos.read(database())
        } catch (e: Throwable) {
            AppLogger.debug("MapSession", "刷新玩家位置失败：${e.message}")
            null
        }
    }

    /**
     * 指定维度的已存在区块包围盒（2026-12-09）。
     *
     * 给「适配已探索范围」用。**会全库扫一遍**，几十万键时可能要几秒，
     * 调用方必须在 IO 线程上跑。
     *
     * ⚠️ 2026-12-17 起「适配」按钮不再用它（改 [loadedBounds]）。
     * 这个仍保留给需要「存档里的全部区块」语义的调用方。
     *
     * @return null = 这个维度没有任何区块数据
     */
    fun boundsOf(dim: Int): ChunkIndex.Bounds? = try {
        val b = ChunkIndex(database().rawDb()).scan(dim)
        if (b.isEmpty) null else b
    } catch (e: Throwable) {
        AppLogger.debug("MapSession", "求包围盒失败：${e.message}")
        null
    }

    /**
     * 「玩家加载过的区域」的包围盒（2026-12-17）。
     *
     * ## 为什么要换掉 boundsOf
     * 用户原话：「关于这个四个角的逻辑，我的建议是按照玩家加载过的
     * 区域，而不是一个全局那么一点点的区域，就像第三张图片的
     * BedrockMap，按照当前已加载过的地图去展示」。
     *
     * [boundsOf] 取的是**所有区块**的包围盒。存档玩久了，总会有
     * 几处离得很远的孤立区块（传送、实验、命令生成的）——
     * 它们会把包围盒的四个角撑得非常大，按「适配」之后当前玩过的
     * 那片区域就缩成屏幕中间一点点。
     *
     * 这里改成**最大连通区块群**的包围盒：
     * ```
     * 把所有区块键装进集合
     *   → 按 4 邻接做 BFS，得到一个一个连通块
     *   → 取区块数最多的那一块，返回它的四角
     * ```
     * 「玩家真正一块一块探索出来的区域」一定是连通的（走路/坐船
     * 一路生成过去），而传送造成的孤立区块是分离的 —— 选最大块
     * 正好就是那张「已加载过的地图」。
     *
     * ⚠️ 区块特别多时（> 30 万）直接退回整体包围盒：BFS 的开销
     * 与内存都不值得，那种规模的存档通常是探索得很密的大区域，
     * 整体包围盒本身已经基本等于连通块。
     *
     * @return intArrayOf(minCx, minCz, maxCx, maxCz)；没有数据返回 null
     */
    @Synchronized
    fun loadedBounds(dim: Int): IntArray? {
        val keys = try {
            chunkKeys(dim)
        } catch (_: Throwable) {
            return null
        }
        if (keys.isEmpty()) return null

        // 整体包围盒（也是退化情况下的回退值）
        var allMinX = Int.MAX_VALUE
        var allMinZ = Int.MAX_VALUE
        var allMaxX = Int.MIN_VALUE
        var allMaxZ = Int.MIN_VALUE
        for (k in keys) {
            val cx = (k ushr 32).toInt()
            val cz = (k and 0xFFFFFFFFL).toInt()
            if (cx < allMinX) allMinX = cx
            if (cx > allMaxX) allMaxX = cx
            if (cz < allMinZ) allMinZ = cz
            if (cz > allMaxZ) allMaxZ = cz
        }
        if (allMinX > allMaxX) return null
        val allBox = intArrayOf(allMinX, allMinZ, allMaxX, allMaxZ)

        if (keys.size > 300_000) return allBox

        val set = HashSet<Long>(keys.size * 2)
        for (k in keys) set.add(k)

        val visited = HashSet<Long>(keys.size * 2)
        val queue = ArrayDeque<Long>()

        var bestCount = -1
        var bestBox = allBox

        for (k in keys) {
            if (!visited.add(k)) continue
            queue.clear()
            queue.add(k)

            var count = 0
            var minX = Int.MAX_VALUE
            var minZ = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxZ = Int.MIN_VALUE

            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                count++
                val cx = (cur ushr 32).toInt()
                val cz = (cur and 0xFFFFFFFFL).toInt()
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cz < minZ) minZ = cz
                if (cz > maxZ) maxZ = cz

                // 4 邻接
                val n1 = packChunkKey(cx - 1, cz)
                val n2 = packChunkKey(cx + 1, cz)
                val n3 = packChunkKey(cx, cz - 1)
                val n4 = packChunkKey(cx, cz + 1)
                if (set.contains(n1) && visited.add(n1)) queue.add(n1)
                if (set.contains(n2) && visited.add(n2)) queue.add(n2)
                if (set.contains(n3) && visited.add(n3)) queue.add(n3)
                if (set.contains(n4) && visited.add(n4)) queue.add(n4)
            }

            if (count > bestCount) {
                bestCount = count
                bestBox = intArrayOf(minX, minZ, maxX, maxZ)
            }
        }
        return bestBox
    }

    /** 与 [ChunkIndex.pack] 相同布局的区块键打包。 */
    private fun packChunkKey(cx: Int, cz: Int): Long =
        (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    /** 每个维度扫一次就够，之后直接查数组。 */
    private val chunkKeysByDim = HashMap<Int, LongArray>()

    /**
     * 该维度真实存在的区块坐标（已排序，见 [ChunkIndex.collect]）。
     *
     * ⚠️ 第一次会全库扫描，必须在 IO 线程调用。
     */
    @Synchronized
    fun chunkKeys(dim: Int): LongArray =
        chunkKeysByDim[dim]
            ?: ChunkIndex(database().rawDb()).collect(dim).also { chunkKeysByDim[dim] = it }

    /** 打开数据库。已有连接时直接返回。 */
    @Synchronized
    fun database(): PlayerDbManager {
        db?.let { return it }
        val opened = PlayerDbManager(workDir.absolutePath)
        db = opened
        return opened
    }

    /**
     * 删掉本会话自己产生的工作文件。
     *
     * 只删**本会话复制出来的** level.dat —— 原存档里的那个
     * 属于 Minecraft，绝不能碰。
     *
     * 工作目录 `working_db_map_*` 由调用方删除（里面是 db 副本）。
     */
    /**
     * 已建好的瓦片图层。**不**触发创建 —— null 表示还没建。
     *
     * 给「只切维度」用：那种场景下两个图层肯定已经存在，
     * 拿不到就说明会话还没准备好，调用方退回完整的 openWorld()。
     */
    fun tilesOrNull(): SaveTiles? = tiles

    /** 已建好的种子层。**不**触发创建。 */
    fun seedSourceOrNull(): SeedTerrainSource? = seedSource

    /** 存档的版本号（"1.26.70" 这种）；读不到返回 null。结构查找用它选版本档位。 */
    fun worldVersionString(): String? = runCatching { readLevelMeta()?.version }.getOrNull()

    /**
     * 当前会话用的 level.dat 若是**我们自己复制的**，返回它的路径；
     * 直接读原存档时返回 null。
     *
     * 清理逻辑据此判断「能不能删」—— 绝不误删 Minecraft 的文件。
     */
    fun currentLevelDatPath(): String? = levelDatCopy?.absolutePath

    /**
     * 本会话**读**的 level.dat 路径（2026-12-18）。
     *
     * 与 [currentLevelDatPath] 的区别：
     *   · currentLevelDatPath = 我们自己复制出来的那份（可删）
     *   · 这个 = 实际在读的那份（可能是编辑器的 Works/level.dat，也可能是原存档）
     *
     * 写重生点这类「要解析 level.dat」的操作必须用这个 ——
     * 用 currentLevelDatPath 时，一旦复用了编辑器的副本就返回 null，
     * 写重生点会直接失败。
     */
    fun levelDatPath(): String = levelDatFile.absolutePath

    fun cleanupCopies() {
        levelDatCopy?.let { f ->
            try {
                if (f.exists() && f.delete()) {
                    AppLogger.info("MapSession", "已删除临时 level.dat：${f.name}")
                }
            } catch (_: Exception) {
            }
            levelDatCopy = null
        }
    }

    /**
     * 工作副本的容量上限与清理（2026-12-13）。
     *
     * ## 为什么要做
     * 工作副本现在跨会话保留（为了增量同步），但它们加起来
     * 可能比原存档还大 —— 每份都是完整的 LevelDB 副本。
     * 十几个世界就是几个 GB。
     *
     * ## 策略
     * 按「最近使用」排序，从最久没动过的开始删，
     * 直到总量降到上限以内。当前打开的这份永远保留。
     */
    /**
     * 清理超出上限的工作副本（2026-12-13）。
     *
     * ## 为什么要做
     * 工作副本现在跨会话保留（为了增量同步），但它们加起来可能
     * 比原存档还大 —— 每份都是完整的 LevelDB 副本。
     *
     * ## 策略
     * 按「最近使用」排序，从最久没动过的开始删，直到总量降到
     * 上限以内。当前打开的这份永远保留。
     *
     * @param root Works 根目录
     * @param keep 当前会话的目录名；它不会被删
     * @return 释放的字节数
     */
    fun pruneWorks(root: File, keep: String?): Long {
        val dirs = try {
            root.listFiles()?.filter {
                it.isDirectory && WorksDirs.isMapCopy(it.name) && it.name != keep
            }
        } catch (_: Exception) {
            null
        } ?: return 0

        val sized = dirs.map { it to dirSize(it) }.sortedBy { it.first.lastModified() }
        var total = sized.sumOf { it.second }
        var freed = 0L

        for ((dir, size) in sized) {
            if (total <= MAX_WORKS_BYTES) break
            try {
                if (dir.deleteRecursively()) {
                    total -= size
                    freed += size
                    AppLogger.info(
                        "MapSession",
                        "清理工作副本 ${dir.name}（${size / 1024 / 1024} MB）"
                    )
                }
            } catch (_: Exception) {
            }
        }
        return freed
    }

    /** 目录总字节数。 */
    fun dirSize(dir: File): Long = try {
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Exception) {
        0L
    }

    @Synchronized
    fun close() {
        // 先停瓦片线程（它会读库 / 调 JNI），再停种子线程，最后关库
        tiles?.shutdown()
        tiles = null
        seedSource?.shutdown()
        seedSource = null
        try {
            db?.close()
        } catch (_: Exception) {
        }
        db = null
    }
}
