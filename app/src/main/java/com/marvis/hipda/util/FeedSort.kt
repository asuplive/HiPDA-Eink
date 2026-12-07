package com.marvis.hipda.util

import com.marvis.hipda.model.FeedItem

/**
 * 列表本地排序。
 *
 * <p>Discuz 的 my.php 不给排序参数，SQL 里写死 <code>ORDER BY dateline DESC</code>，
 * 想让「我的帖子」按发表时间 / 回复时间正逆序看，只能把已载入的条目在内存里重排。</p>
 *
 * <p>两种字段的取法不同：</p>
 * <ul>
 *   <li><b>发表时间</b>：站点顺序本身就是按 dateline 倒序给的，所以直接用
 *       [FeedItem.seq]（载入顺序）；正序即把 seq 反过来。</li>
 *   <li><b>回复时间</b>：用列表时间栏解析出的 [FeedItem.lastAt]；解析不出来的（0）
 *       固定压到末尾，不参与时间比较，避免被当成 1970 年。</li>
 * </ul>
 */
object FeedSort {

    /** 按发表时间 */
    const val PUBLISH_TIME = 1

    /** 按回复时间 */
    const val LAST_POST_TIME = 2

    fun label(field: Int): String = if (field == LAST_POST_TIME) "回复时间" else "发表时间"

    fun apply(items: List<FeedItem>, field: Int, asc: Boolean): List<FeedItem> = when (field) {
        LAST_POST_TIME -> byLastPost(items, asc)
        PUBLISH_TIME -> byPublish(items, asc)
        else -> items
    }

    /** 发表时间：seq 越小发表得越新，所以倒序 = 站点原样，正序 = 反排 */
    fun byPublish(items: List<FeedItem>, asc: Boolean): List<FeedItem> =
        if (asc) items.sortedByDescending { it.seq } else items.sortedBy { it.seq }

    /** 回复时间：按时间戳排，时间未知的排最后，同刻按载入顺序保持稳定 */
    fun byLastPost(items: List<FeedItem>, asc: Boolean): List<FeedItem> =
        items.sortedWith(
            Comparator { a, b ->
                when {
                    a.lastAt == 0L && b.lastAt != 0L -> 1
                    a.lastAt != 0L && b.lastAt == 0L -> -1
                    else -> {
                        val r = if (asc) a.lastAt.compareTo(b.lastAt) else b.lastAt.compareTo(a.lastAt)
                        if (r != 0) r else a.seq.compareTo(b.seq)
                    }
                }
            }
        )
}
