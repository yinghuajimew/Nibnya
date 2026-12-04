package yhjmew.nibnya.world

import android.content.Context
import java.io.File
import yhjmew.nibnya.util.AppLogger

/**
 * 会话保留与存档变更检测的开关（2026-12-03）。
 *
 * 全部是**全局设置**（跟这台手机走，不跟安装走）——
 * 它们描述的是「你用这台设备的使用习惯」，不是某个存档的属性。
 */
object SessionPrefs {

    private const val PREF = "nbt_config"

    /** 是否让工作副本跨会话存活。默认 false = 旧行为（每次启动清掉）。 */
    const val KEY_KEEP_SESSION = "keep_working_session"

    /** 变更检测时是否对 db 全部文件算哈希。默认 false（快路径足够）。 */
    const val KEY_FULL_HASH = "session_full_hash"

    /** 副本最长保留天数。超过后即使开关打开也强制清理。 */
    const val KEY_MAX_AGE_DAYS = "session_max_age_days"
    const val DEFAULT_MAX_AGE_DAYS = 7

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun keepSession(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_SESSION, false)

    fun setKeepSession(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_SESSION, on).apply()
    }

    fun fullHash(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FULL_HASH, false)

    fun setFullHash(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_FULL_HASH, on).apply()
    }

    fun maxAgeDays(context: Context): Int =
        prefs(context).getInt(KEY_MAX_AGE_DAYS, DEFAULT_MAX_AGE_DAYS)

    // ============================================
    // 保存方式
    // ============================================

    /**
     * 写回方式。
     *
     * - [SAVE_VIA_COPY]（默认）：先在工作副本改，再整体覆盖回存档。
     *   多一次拷贝，但过程中失败不影响原存档 —— 就是现在的行为。
     * - [SAVE_DIRECT]：直接写原存档的 db/。快，省一次拷贝，
     *   但中途失败会让存档处于「半新半旧」状态 —— 只有备份能救。
     */
    const val SAVE_VIA_COPY = 0
    const val SAVE_DIRECT = 1

    const val KEY_SAVE_MODE = "save_mode_direct"

    /** 是否已经提醒过「直接写回有风险」，提醒过一次就不再弹。 */
    const val KEY_SAVE_MODE_WARNED = "save_mode_direct_warned"

    fun saveMode(context: Context): Int =
        prefs(context).getInt(KEY_SAVE_MODE, SAVE_VIA_COPY)

    fun setSaveMode(context: Context, mode: Int) {
        prefs(context).edit().putInt(KEY_SAVE_MODE, mode).apply()
    }

    fun hasWarnedDirectSave(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SAVE_MODE_WARNED, false)

    fun setWarnedDirectSave(context: Context, warned: Boolean) {
        prefs(context).edit().putBoolean(KEY_SAVE_MODE_WARNED, warned).apply()
    }

    // ============================================
    // 直接编辑（A1，2026-12-04）
    // ============================================

    /**
     * 直接编辑模式：**不复制工作副本**，编辑器直接读写游戏目录里的 `db/`。
     *
     * ## 为什么这个开关需要郑重警告
     * 平时我们先把整个 `db/` 复制到 `Works/working_db_*`，改的都是副本 ——
     * 所以哪怕改坏了、App 崩了，游戏里的存档**一点没动**。
     *
     * 打开这个开关后，编辑器手里拿的就是游戏目录本身：
     *   · 任何一次写入都直接落到存档上
     *   · 中途崩溃 / 断电 / 杀进程 → 存档可能处于半写状态，游戏可能打不开
     *   · 没有「副本」可以回退，只剩备份
     *
     * 换来的好处是省掉两次整库拷贝（打开时一次、保存时一次），
     * 几百 MB 的存档能快几十秒。
     *
     * ## 前提
     * 必须有 Shizuku 或 root —— 因为 `Android/data/<游戏包名>/` 下
     * 普通应用**根本写不进去**。没有提权时这个开关会被自动忽略。
     */
    const val KEY_DIRECT_EDIT = "direct_edit_mode"

    fun directEdit(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DIRECT_EDIT, false)

    fun setDirectEdit(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_DIRECT_EDIT, on).apply()
    }
}

/**
 * 「这个存档在游戏里被改过吗」的判定入口（2026-12-03）。
 *
 * ## 两级比对的意义
 * 快指纹（文件数 / 总字节 / level.dat 的 size+mtime）能覆盖绝大多数情况，
 * 计算几乎零成本。只有它对不上时才跑深指纹（MANIFEST 内容哈希）——
 * 那一步要读几个文件，但通常只有几 KB。
 *
 * ## 为什么两者必须分开存
 * 快指纹和深指纹是**两种不同格式**的字符串。
 * 拿深指纹去比快指纹永远不相等，会导致每次打开都误报
 * 「存档被游戏改过」。所以各自存一份，同层相比。
 */
object SessionChecker {

    sealed class Result {
        /**
         * 没变，或者根本没法比（无权限 / 老副本没有 baseline）。
         *
         * [unknown] 为 true 表示「没能判断」而不是「确认没变」——
         * 调用方应当放行，但可以在日志里记一笔。
         */
        data class Unchanged(val unknown: Boolean = false) : Result()

        /** 确认变了。 */
        data object Changed : Result()
    }

    /** 打开存档时的快照，写进 session.json 用。 */
    data class Snapshot(val quick: String, val deep: String)

    /** 算一份快照（快 + 深各一份）。 */
    fun snapshot(context: Context, worldDir: File): Snapshot = Snapshot(
        quick = WorldFingerprint.compute(worldDir, deep = false, fullHash = false),
        deep = WorldFingerprint.compute(
            worldDir,
            deep = true,
            fullHash = SessionPrefs.fullHash(context),
        ),
    )

    /**
     * 把当前游戏侧的数据与存下来的 baseline 比对。
     *
     * @param worldDir 存档目录（含 db/）
     * @param meta     现有工作副本的元数据
     */
    fun check(context: Context, worldDir: File, meta: SessionStore.SessionMeta): Result {
        val full = SessionPrefs.fullHash(context)

        // ① 快路径：几乎零成本
        val quickNow = WorldFingerprint.compute(worldDir, deep = false, fullHash = false)
        if (quickNow.isBlank()) {
            // 看不到 db（没权限）—— 无法判断，放行
            return Result.Unchanged(unknown = true)
        }

        val quickBefore = meta.baseline
        if (quickBefore.isBlank()) {
            return Result.Unchanged(unknown = true)
        }

        // 开了全量校验时必须走下面，不能因为快路径一致就放行
        if (!full && quickNow == quickBefore) {
            return Result.Unchanged()
        }

        /*
         * ② 深路径：快路径对不上（或开了全量）时才跑。
         *
         * 复核的理由：mtime 在部分 ROM 上只有秒级精度，
         * 我们自己的备份 / 回滚也可能碰一下目录。
         * MANIFEST 的内容才是 LevelDB 真正的「写事务」痕迹。
         */
        val deepNow = WorldFingerprint.compute(worldDir, deep = true, fullHash = full)
        val deepBefore = meta.baselineDeep

        if (deepBefore.isBlank()) {
            /*
             * 老副本没有深指纹 —— 快路径已经对不上了，只能保守判为「变了」。
             * 宁可多问一句「要更新成游戏里那份吗」，也不能默默覆盖掉进度。
             */
            AppLogger.info("Session", "快指纹不一致且无深指纹可复核 → 判为已改动")
            return Result.Changed
        }

        if (deepNow == deepBefore) {
            AppLogger.debug("Session", "快指纹不一致但深指纹相同 → 只碰了元数据，不算改动")
            return Result.Unchanged()
        }

        AppLogger.info("Session", "存档已被游戏改动（深指纹不一致）")
        return Result.Changed
    }
}
