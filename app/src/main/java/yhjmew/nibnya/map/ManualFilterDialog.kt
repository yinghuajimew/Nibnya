package yhjmew.nibnya.map

import android.content.Context
import yhjmew.nibnya.R
import yhjmew.nibnya.nbt.NbtTranslator
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 「手动输入」第二层弹窗（2026-12-20）。
 *
 * 用户原话：
 * 「在弹窗界面再找一个地方塞下去……用于可以手动输入生物中文，或者是英文，
 *   或者是完整的 minecraft:Chicken，甚至就像我前面说的那样，
 *   不带 minecraft 的前缀，同时也可以被黑白名单进行控制」
 *
 * 另外：「看他使用的是英文逗号还是中文逗号，然后进行去匹配，
 *        以及支持按一行一个换行去排除或者包含，看能不能做到以混合的模式」。
 *
 * 也就是说，一个输入框里用户可以随意混着写：
 * ```
 * chicken, 鸡
 * zombie
 * minecraft:cow
 * ```
 * 中英文逗号、换行都是分隔符，混用也认。
 *
 * 解析出来的结果并进和勾选列表**同一个集合**，所以黑白名单自然生效。
 */
object ManualFilterDialog {

    /** 中文逗号也当分隔符。 */
    private val SEPARATORS = Regex("[,，\\n\\r]+")

    /**
     * 拆分一段输入。
     *
     * 纯拆分，不做语义解析 —— 那部分交给 [resolveEntities] / [resolveBiomes]，
     * 因为两者能识别的写法不一样。
     */
    fun split(text: String): List<String> =
        text.split(SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }

    // ── 找到「这个 token 指的是哪一项」─────────────────────
    //
    // 2026-12-21 重写。原来的三个问题：
    //
    // ① 输入先按逗号/换行拆，再按空格拆一次 —— 于是 `the end`
    //    被拆成 `the` + `end`，两个都匹配不上。带空格的英文名全废。
    // ② 群系只拿「当前语言」的名字比 —— 中文界面下输 `the end`
    //    永远匹配不到，因为那时 nameOf() 返回的是「末地」。
    // ③ 用 `==` 比，大小写必须完全一致。

    /**
     * 归一化：去掉所有空白、转小写、去掉 `minecraft:` 前缀。
     *
     * 这样 `The End` / `theend` / `THE  END` / `minecraft:the_end`
     * 都变成同一个键 `theend`。
     */
    private fun key(s: String): String =
        s.trim().lowercase()
            /*
             * 所有"词间分隔符"一律抹掉（2026-12-21）。
             *
             * 用户原话：「无论他在对哪里进行有没有大小写都可以统一去
             * 正确识别」。所以：
             *   · 大小写 —— lowercase()
             *   · 空格 —— 普通空格、全角空格、制表符
             *   · 下划线 / 连字符 —— `the_end`、`the-end`
             * 全部归一化掉。于是 `The End` / `the_end` / `the-end` /
             * `THEEND` 都指向同一个键。
             */
            .replace(Regex("[\\s_\\-\u00B7\u30FB]+"), "")
            .removePrefix("minecraft:")

    // ── 实体 ──────────────────────────────────────────────

    /**
     * 把用户输入解析成实体 id 列表。
     *
     * 支持的写法（大小写随意，空格可有可无）：
     * ```
     * minecraft:chicken   完整 id
     * chicken / Chicken   不带命名空间
     * 鸡                  中文名
     * ```
     *
     * @param known 候选实体 id（当前存档里出现过的，或全部已知的）
     */
    fun resolveEntities(text: String, known: Collection<String>): List<String> {
        if (known.isEmpty()) return emptyList()

        /*
         * 一张查找表：归一化后的写法 → 真实 id。
         *
         * 每个实体登记三份：
         *   · 短 id      chicken
         *   · 英文显示名 chicken（有翻译时用翻译，否则同短 id）
         *   · 中文显示名 鸡
         * 归一化会把大小写和空格抹平，所以用户怎么写都能命中。
         */
        /*
         * 名字 → id。
         *
         * ⚠️ 用 putIfAbsent：不同实体可能**同名**。
         * 实测 `zombie_villager` 和 `zombie_villager_v2` 的中文名都是
         * 「僵尸村民」—— 后登记的会把先登记的顶掉，用户输「僵尸村民」
         * 就永远只能拿到 v2。先出现的（通常是不带 _v2 的旧名）优先。
         *
         * id 本身的键是唯一的，直接 put。
         */
        val index = HashMap<String, String>(known.size * 4)
        known.forEach { id ->
            val short = id.substringAfter(':')
            index[key(short)] = id
            index[key(id)] = id

            // 中文名：翻译表里那条（跟界面语言无关，永远是中文那份）
            zhNameOf(id)?.let { index.putIfAbsent(key(it), id) }
            // 英文名：短 id 去掉下划线就是（`zombie_pigman` → `zombiepigman`）
            index.putIfAbsent(key(short.replace('_', ' ')), id)
        }

        val out = LinkedHashSet<String>()

        // 先整段试一次 —— 用户可能只输了一个带空格的名字
        index[key(text)]?.let { out.add(it) }

        split(text).forEach { token ->
            index[key(token)]?.let { out.add(it) }
        }
        return out.toList()
    }

    /**
     * 某个实体的中文名。
     *
     * `NbtTranslator.getEntityTranslation` 按**当前界面语言**返回，
     * 英文界面下拿到的是英文 —— 那样中文输入就失效了。
     * 这里直接读 assets 里那份中文表，保证任何语言下都能按中文匹配。
     */
    private fun zhNameOf(id: String): String? {
        val cache = zhEntityNames
        cache[id]?.let { return it }
        if (cache.isEmpty()) loadZhEntityNames()
        // id 可能带命名空间也可能不带
        return zhEntityNames[id] ?: zhEntityNames[id.substringAfter(':')]
    }

    /** `namespace` → 中文名。首次用到时读一次，之后常驻。 */
    private val zhEntityNames = HashMap<String, String>(256)

    /**
     * 全部已知实体的 id（`minecraft:xxx`）。
     *
     * 来源：中文翻译表。用户手输一个存档里暂时没有的种类时，
     * 也先认出来加进筛选集合 —— 他可能只是还没走到那片区域。
     */
    fun allKnownEntityIds(): List<String> {
        if (zhEntityNames.isEmpty()) loadZhEntityNames()
        return zhEntityNames.keys.map { "minecraft:$it" }
    }

    private fun loadZhEntityNames() {
        try {
            val ctx = yhjmew.nibnya.db.LevelDbEngine.appContextOrNull() ?: return
            val text = ctx.assets.open("zh/entity_translation.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = com.google.gson.JsonParser.parseString(text).asJsonArray
            arr.forEach { el ->
                val o = el.asJsonObject
                val ns = o.get("namespace")?.asString ?: return@forEach
                val nm = o.get("name")?.asString ?: return@forEach
                // 键用短名。known 里的 id 可能是 `minecraft:chicken`
                // 也可能只是 `chicken`，两种都在 resolveEntities 里试。
                zhEntityNames[ns] = nm
            }
        } catch (_: Throwable) {
        }
    }

    // ── 群系 ──────────────────────────────────────────────

    /**
     * 把用户输入解析成群系 id 列表。
     *
     * 支持的写法（大小写随意，中英文都行）：
     * ```
     * 1            数字 id
     * 平原         中文名
     * the end      英文名（带空格也没关系）
     * ```
     */
    fun resolveBiomes(text: String): List<Int> {
        val out = LinkedHashSet<Int>()

        /*
         * 两种语言的名字一起登记。
         *
         * 关键：不能只查当前语言 —— 中文界面下 nameOf() 是「末地」，
         * 用户输 `the end` 就永远对不上（2026-12-21 修）。
         */
        val index = HashMap<String, Int>(BiomeColors.ALL_IDS.size * 2)
        BiomeColors.ALL_IDS.forEach { id ->
            BiomeColors.nameOfAnyLanguage(id).forEach { nm ->
                // 同名时先出现的优先，别被后来的顶掉
                index.putIfAbsent(key(nm), id)
            }
        }

        // 整段先试（单个带空格的名字）
        index[key(text)]?.let { out.add(it) }

        split(text).forEach { t ->
            val n = t.trim().toIntOrNull()
            if (n != null) {
                if (BiomeColors.has(n)) out.add(n)
                return@forEach
            }
            index[key(t)]?.let { out.add(it) }
        }
        return out.toList()
    }

    // ── UI ────────────────────────────────────────────────

    /**
     * 上次手动输入的内容（按 titleRes 分键：群系一份、实体一份）。
     *
     * 用户原话：「群系和实体就是手动输入的时候，记住手动输入的内容而不丢失，
     * 这样子用户还能接着添加或者删除」。
     *
     * 以前每次打开都是空框 —— 用户想再补一个 / 删一个就得全部重打一遍。
     * 现在按上次输入**预填**，用户可以接着改。
     *
     * 只存在内存里（跨会话不保留）：跟结构层/群系筛选一样是临时操作。
     */
    private val lastInput = HashMap<Int, String>()

    fun lastText(titleRes: Int): String = lastInput[titleRes] ?: ""

    /*
     * 上次手动输入「解析出来的 id」。跨对话框重开也保留（只存在内存里）。
     *
     * 群系用 Int，实体用 String —— 混在一个表里用 Any 太脏，分两张。
     * 这样重新打开对话框后，用户改文本时「删」也能生效：
     *   dialog 里 manualAdded 的初值 = 这里上次的结果。
     */
    private val lastBiomeIds = HashMap<Int, Set<Int>>()
    private val lastEntityIds = HashMap<Int, Set<String>>()

    fun lastBiomes(titleRes: Int): Set<Int> = lastBiomeIds[titleRes] ?: emptySet()
    fun lastEntities(titleRes: Int): Set<String> = lastEntityIds[titleRes] ?: emptySet()

    fun rememberBiomes(titleRes: Int, ids: Set<Int>) {
        lastBiomeIds[titleRes] = ids
    }

    fun rememberEntities(titleRes: Int, ids: Set<String>) {
        lastEntityIds[titleRes] = ids
    }

    /**
     * 弹出手动输入框（会预填上次输入）。
     *
     * @param titleRes 标题
     * @param hintRes  输入框提示
     * @param onOk     解析成功后回调（已经是干净的 id 列表）
     */
    fun show(
        ctx: Context,
        titleRes: Int,
        hintRes: Int,
        onOk: (String) -> Unit,
    ) {
        val input = android.widget.EditText(ctx).apply {
            hint = ctx.getString(hintRes)
            textSize = 14f
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            minLines = 4
            maxLines = 8
            setPadding(24, 24, 24, 24)
        }
        // 预填上次输入（2026-12-24）
        val prev = lastInput[titleRes]
        if (!prev.isNullOrEmpty()) {
            input.setText(prev)
            input.setSelection(prev.length)
        }

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(titleRes))
            .setView(input)
            .setPositiveButton(ctx.getString(R.string.btn_confirm)) { _, _ ->
                lastInput[titleRes] = input.text.toString()
                onOk(input.text.toString())
            }
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .show()
    }
}
