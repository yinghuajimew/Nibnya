package yhjmew.nibnya.editor.dialogs

import android.graphics.Color
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.widget.ScrollView
import android.widget.TextView

/**
 * 日志正文的搜索高亮与定位（2026-12-02）。
 *
 * ## 为什么单独放在这里
 * 日志正文里既有「行」，也有**跨行合并后的堆栈块**（一条记录多行）。
 * 搜索要按「字面匹配」而不是按行匹配 —— 用户在找 `NullPointerException`
 * 时可能它出现在堆栈块中间那一行。
 *
 * ## 为什么不用 TextView.setText 重设带 span 的文本
 * 日志可能有几千行，每次「上一条/下一条」都重建 Spannable 并重新布局，
 * 长日志会明显卡顿。这里的做法是：**只在搜索条件变化时**重建一次
 * 带高亮的 Spannable，之后跳转只改「当前项」的高亮颜色 + scrollTo。
 */
class LogSearch(
    private val tv: TextView,
    private val scroll: ScrollView,
) {
    /** 原始文本。高亮会改 tv 的内容，靠它还原。 */
    private var original: CharSequence = ""

    /** 所有命中位置（字符下标）。 */
    private var hits: IntArray = IntArray(0)

    /** 当前停在第几个命中；-1 = 没有。 */
    private var cursor = -1

    private var keyword: String = ""

    fun bind() {
        if (original.isEmpty()) original = tv.text ?: ""
    }

    /**
     * 正文被调用方整体换掉之后，重新抓取原始文本。
     *
     * ⚠️ 必须调用，否则搜索会一直用**第一次打开时**的文本 ——
     * 用户切过来源/级别/日期后，命中的是旧内容，
     * 高亮位置对不上，看起来像「搜到的东西点不到」。
     */
    fun refresh() {
        original = tv.text ?: ""
        hits = IntArray(0)
        cursor = -1
        keyword = ""
    }

    /**
     * 设置搜索词。空串 = 清除搜索。
     *
     * @return 命中数量
     */
    fun setKeyword(word: String): Int {
        bind()
        keyword = word
        cursor = -1

        if (word.isBlank()) {
            hits = IntArray(0)
            tv.text = original
            return 0
        }

        // 找出所有命中（忽略大小写）
        val src = original.toString()
        val lower = src.lowercase()
        val target = word.lowercase()
        val found = ArrayList<Int>()
        var i = lower.indexOf(target)
        while (i >= 0) {
            found.add(i)
            // +1 而不是 +target.length：允许重叠（比如 "aa" 在 "aaa" 里出现两次）
            i = lower.indexOf(target, i + 1)
        }
        hits = found.toIntArray()

        render()
        return hits.size
    }

    /** 当前命中序号（1 基），没有则 0。 */
    fun current(): Int = if (cursor >= 0) cursor + 1 else 0

    fun total(): Int = hits.size

    /**
     * 跳到下一个 / 上一个命中。
     *
     * 到末尾会**回环**到第一个 —— 用户在长日志里反复点「下一个」时，
     * 突然无法再点是很难受的，回环至少能确认「已经看过一圈了」。
     */
    fun next(): Boolean = move(+1)

    fun prev(): Boolean = move(-1)

    private fun move(delta: Int): Boolean {
        if (hits.isEmpty()) return false
        cursor = if (cursor < 0) {
            if (delta > 0) 0 else hits.size - 1
        } else {
            (cursor + delta + hits.size) % hits.size
        }
        render()
        scrollToHit()
        return true
    }

    /** 重建带高亮的正文。只有关键词变化时才调用。 */
    private fun render() {
        val src = original.toString()
        val span = SpannableString(src)

        hits.forEachIndexed { index, start ->
            val end = (start + keyword.length).coerceAtMost(src.length)
            if (end <= start) return@forEachIndexed
            /*
             * 当前项用深一点的黄，其余用浅黄：
             * 全是同一种颜色时，长日志里根本看不出「我现在在第几个」。
             */
            val color = if (index == cursor) 0xFFFFD54F.toInt() else 0x66FFEB3B
            span.setSpan(
                BackgroundColorSpan(color),
                start, end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        tv.text = span
    }

    /** 把当前命中滚到视野中间附近。 */
    private fun scrollToHit() {
        if (cursor !in hits.indices) return
        val pos = hits[cursor]
        val layout = tv.layout ?: return

        val line = layout.getLineForOffset(pos)
        val y = layout.getLineTop(line)

        // 让命中位于视口 1/3 处，而不是贴着上边缘 —— 上下都能看到上下文
        val target = (y - scroll.height / 3).coerceAtLeast(0)
        scroll.scrollTo(0, target)
    }
}
