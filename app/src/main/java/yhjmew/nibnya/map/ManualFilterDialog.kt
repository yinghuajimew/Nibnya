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

    // ── 实体 ──────────────────────────────────────────────

    /**
     * 把用户输入解析成实体 id 列表。
     *
     * 支持的写法：
     * ```
     * minecraft:chicken   完整 id
     * chicken             不带命名空间
     * 鸡                  中文名
     * chicken 鸡          同一行两种写法（空格分开也算同一个）
     * ```
     *
     * @param known 当前存档里出现过的实体 id（用于补命名空间）
     * @return 解析成功的一批；解析不了的丢弃（调用方负责提示）
     */
    fun resolveEntities(text: String, known: Collection<String>): List<String> {
        val byShort = known.associateBy { it.substringAfter(':').lowercase() }
        val out = LinkedHashSet<String>()

        split(text).forEach { token ->
            // 一个 token 里可能还有空格（`chicken 鸡`），再拆一层
            token.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { t ->
                val norm = t.lowercase()
                when {
                    // 完整 id
                    norm.contains(':') -> if (known.contains(norm)) out.add(norm)
                    // 不带命名空间
                    byShort.containsKey(norm) -> out.add(byShort.getValue(norm))
                    // 中文名 / 带空格的英文名，靠 known 里的中文翻译匹配
                    else -> {
                        known.firstOrNull { id ->
                            val zh = NbtTranslator.getItemTranslation(id)
                            zh != null && zh == t
                        }?.let { out.add(it) }
                    }
                }
            }
        }
        return out.toList()
    }

    // ── 群系 ──────────────────────────────────────────────

    /**
     * 把用户输入解析成群系 id 列表。
     *
     * 支持的写法：
     * ```
     * 1            数字 id
     * 平原         中文名
     * plains       英文名（只是颜色表里的 key，不保证全对）
     * ```
     */
    fun resolveBiomes(text: String): List<Int> {
        val out = LinkedHashSet<Int>()
        split(text).forEach { t ->
            val n = t.toIntOrNull()
            if (n != null) {
                if (BiomeColors.has(n)) out.add(n)
            } else {
                // 中文名匹配（大小写不敏感，去掉空格）
                val target = t.replace(" ", "")
                BiomeColors.ALL_IDS.firstOrNull { id ->
                    val nm = BiomeColors.nameOf(id) ?: return@firstOrNull false
                    nm.replace(" ", "") == target
                }?.let { out.add(it) }
            }
        }
        return out.toList()
    }

    // ── UI ────────────────────────────────────────────────

    /**
     * 弹出手动输入框。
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

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(titleRes))
            .setView(input)
            .setPositiveButton(ctx.getString(R.string.btn_confirm)) { _, _ ->
                onOk(input.text.toString())
            }
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .show()
    }
}
