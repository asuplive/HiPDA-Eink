package com.marvis.hipda.util

import java.util.Calendar

/**
 * 站点时间文本 → 毫秒时间戳。
 *
 * <p>Discuz 的列表页时间一律以显示文本给出，页面里没有 &lt;time&gt; 或 data- 属性可拿，
 * 常见形态有：</p>
 * <pre>
 * 2026-12-07 14:20    2026-12-7    26-12-7 14:20    2026/12/7
 * 今天 14:20          昨天 14:20   前天
 * 3 天前              2 小时前     5 分钟前        刚刚
 * </pre>
 *
 * <p>解析不出来返回 0，调用方必须把 0 当作「时间未知」单独处理（固定排到末尾），
 * 不能直接参与比较，否则 1970 年会把未知时间的条目排到最前面。</p>
 */
object SiteTime {

    /** 绝对日期：2026-12-07 / 26-12-7 / 2026/12/7，可带时分 */
    private val ABS = Regex("""(\d{2,4})\s*[-/.]\s*(\d{1,2})\s*[-/.]\s*(\d{1,2})(?:\s+(\d{1,2}):(\d{2}))?""")

    /** 相对时间：3 天前 / 2 小时前 / 5 分钟前 / 1 周前 / 2 个月前 / 1 年前 */
    private val REL = Regex("""(\d+)\s*(分钟|小时|天|周|个月|年)前""")

    /** 今天 / 昨天 / 前天，可带时分 */
    private val DAY_WORD = Regex("""(今天|昨天|前天)\s*(\d{1,2}):(\d{2})?""")

    /**
     * @param raw 站点给出的时间文本
     * @param now 参照时刻（测试用），默认当前时间
     * @return 毫秒时间戳，无法解析返回 0
     */
    fun parse(raw: String, now: Long = System.currentTimeMillis()): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0L
        if (text.contains("刚刚") || text.contains("刚才")) return now

        REL.find(text)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = when (m.groupValues[2]) {
                "分钟" -> 60_000L
                "小时" -> 3_600_000L
                "天" -> 86_400_000L
                "周" -> 7 * 86_400_000L
                "年" -> 365 * 86_400_000L
                else -> 30 * 86_400_000L   // 个月
            }
            return now - n * unit
        }

        DAY_WORD.find(text)?.let { m ->
            val back = when (m.groupValues[1]) {
                "今天" -> 0
                "昨天" -> 1
                else -> 2
            }
            val cal = Calendar.getInstance()
            cal.timeInMillis = now
            cal.add(Calendar.DAY_OF_MONTH, -back)
            val hour = m.groupValues[2].toIntOrNull()
            cal.set(Calendar.HOUR_OF_DAY, hour ?: 0)
            cal.set(Calendar.MINUTE, m.groupValues[3].toIntOrNull() ?: 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }

        ABS.find(text)?.let { m ->
            var year = m.groupValues[1].toIntOrNull() ?: return@let
            // 两位年份：26 → 2026，99 → 1999
            if (year < 100) year += if (year < 70) 2000 else 1900
            val month = m.groupValues[2].toIntOrNull() ?: return@let
            val day = m.groupValues[3].toIntOrNull() ?: return@let
            if (month !in 1..12 || day !in 1..31) return@let
            val cal = Calendar.getInstance()
            cal.timeInMillis = now
            cal.set(Calendar.YEAR, year)
            cal.set(Calendar.MONTH, month - 1)
            cal.set(Calendar.DAY_OF_MONTH, day)
            cal.set(Calendar.HOUR_OF_DAY, m.groupValues[4].toIntOrNull() ?: 0)
            cal.set(Calendar.MINUTE, m.groupValues[5].toIntOrNull() ?: 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }

        return 0L
    }
}
