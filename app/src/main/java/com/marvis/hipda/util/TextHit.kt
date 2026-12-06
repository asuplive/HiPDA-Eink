package com.marvis.hipda.util

/**
 * 页内搜索的计数与命中位置（纯逻辑，不依赖 Android）。
 *
 * <p>必须 ignoreCase 逐个找而不是先转小写：中文不受影响，但英文字母被转小写后长度不变还好，
 * 而某些字符（如 İ）大小写转换会改变长度，Span 下标就会整体错位，高亮糊成一片。
 * 统一用同一次查找的 index 来计数与上色，两条路径永远一致。</p>
 */
object TextHit {

    /** 命中次数（不重叠计），空白关键词返回 0 */
    fun count(text: CharSequence, word: String): Int {
        val w = word.trim()
        if (w.isEmpty() || text.isEmpty()) return 0
        var idx = text.indexOf(w, 0, ignoreCase = true)
        var n = 0
        while (idx >= 0) {
            n++
            idx = text.indexOf(w, idx + w.length, ignoreCase = true)
        }
        return n
    }

    /** 命中区间：start 含、end 不含，按出现顺序 */
    fun ranges(text: CharSequence, word: String): List<IntRange> {
        val w = word.trim()
        if (w.isEmpty() || text.isEmpty()) return emptyList()
        val out = ArrayList<IntRange>()
        var idx = text.indexOf(w, 0, ignoreCase = true)
        while (idx >= 0) {
            val end = idx + w.length
            out.add(idx until end)
            idx = text.indexOf(w, end, ignoreCase = true)
        }
        return out
    }

    /**
     * 命中列表里「下一个」的下标（环形）。
     * 页内搜索的「跳到下一个命中」用它推进：走到末尾回到第一处，
     * cur 传 -1 表示还没跳过、从第一个开始；列表为空时返回 0，调用方先判空即可。
     */
    fun nextRing(size: Int, cur: Int): Int {
        if (size <= 0) return 0
        if (cur < 0 || cur >= size) return 0
        return (cur + 1) % size
    }
}