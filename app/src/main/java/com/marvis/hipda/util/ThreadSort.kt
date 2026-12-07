package com.marvis.hipda.util

import com.marvis.hipda.model.ThreadItem

/**
 * 版块帖子列表排序。
 *
 * <p>与「我的帖子」（my.php）不同，版块列表 forumdisplay.php 接受站点原生排序参数
 * <code>orderby</code>，所以「按哪个时间排」直接交给站点做，跨页一致、不需要客户端攒页：
 * <ul>
 *   <li>发表时间 → <code>orderby=dateline</code></li>
 *   <li>回复时间 → <code>orderby=lastpost</code></li>
 * </ul>
 * 站点只输出倒序（新的在前），且 <code>ascdesc=asc</code> 实测无效。</p>
 *
 * <p>「正序」由客户端折算成两件事，合起来就是全局由早到晚：
 * <ol>
 *   <li>页序倒着走：从站点最后一页开始加载，往下滑是 page-1（时间上更晚）；</li>
 *   <li>页内倒排：见 [arrange]，置顶帖始终留在最前。</li>
 * </ol>
 * 这样四个组合（发表/回复 × 正序/倒序）、每一页都是正确顺序，不依赖任何本地全量重排。</p>
 */
object ThreadSort {

    /** 发表时间（站点 dateline） */
    const val PUBLISH_TIME = 1

    /** 回复时间（站点 lastpost） */
    const val LAST_POST_TIME = 2

    fun label(field: Int): String = when (field) {
        LAST_POST_TIME -> "回复时间"
        else -> "发表时间"
    }

    /** 该排序字段对应的站点 orderby 取值 */
    fun orderBy(field: Int): String = when (field) {
        LAST_POST_TIME -> "lastpost"
        else -> "dateline"
    }

    /** 方向文字：正序 = 早的在前 */
    fun directionLabel(asc: Boolean): String = if (asc) "正序（早→晚）" else "倒序（新→旧）"

    /**
     * 把站点返回的一页帖子整理成当前方向要显示的顺序。
     *
     * <p>站点页内固定按 orderby 倒序（新的在前），置顶帖（sticky）钉在最前、不参与排序。
     * 倒序时原样返回；正序时置顶帖仍留在最前，其余整段反转 —— 页内变成「早的在前」，
     * 与「正序从最后一页开始加载」的页序合起来，整份列表就是全局由早到晚。</p>
     *
     * <p>反转而不是按时间戳重排，是因为站点已经按目标字段排好了、直接反序即精确反序；
     * 而列表上的时间文本常常只有日期（没有时分），按文本解析重排反而会把同一天的帖子排乱。</p>
     */
    fun arrange(items: List<ThreadItem>, asc: Boolean): List<ThreadItem> {
        if (!asc || items.size < 2) return items
        val sticky = ArrayList<ThreadItem>()
        val rest = ArrayList<ThreadItem>()
        for (item in items) {
            if (item.sticky) sticky.add(item) else rest.add(item)
        }
        if (rest.size < 2) return items
        val out = ArrayList<ThreadItem>(items.size)
        out.addAll(sticky)
        var i = rest.size - 1
        while (i >= 0) {
            out.add(rest[i])
            i--
        }
        return out
    }
}
