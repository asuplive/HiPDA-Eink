package com.marvis.hipda.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 上次浏览到的楼层（「记录浏览的楼层」开关开启时才有内容）。
 *
 * 只存三样：楼层 pid、所在页码、记录时间。
 * pid 是站点里楼层的唯一标识，重新进帖时直接走站点「定位到这一楼」的地址，
 * 页码只在离线包兜底时用（本地缓存了那一页就直接读，不用等网络）。
 *
 * 单独一个 SharedPreferences 文件，不和主设置混在一起：这类记录会随帖子数增长，
 * 塞进 hipda_prefs 会让设置文件越读越大。
 */
object ReadPosStore {

    private const val NAME = "hipda_read_pos"
    private const val PREFIX = "t_"
    /** 最多记 500 个帖子，超出按时间淘汰最旧的 */
    private const val MAX_KEEP = 500

    private var sp: SharedPreferences? = null

    fun init(ctx: Context) {
        if (sp == null) {
            sp = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        }
    }

    /** 一条浏览位置：读到哪一楼（pid）、在哪一页、什么时候记的 */
    data class Pos(val pid: String, val page: Int, val at: Long)

    /** 上次读到的那一楼；没记录或记录残缺时返回 null */
    fun get(tid: String): Pos? {
        if (tid.isBlank()) return null
        val raw = sp?.getString(PREFIX + tid, "").orEmpty()
        if (raw.isBlank()) return null
        val parts = raw.split('|')
        if (parts.size < 3) return null
        val pid = parts[0]
        if (pid.isBlank()) return null
        return Pos(
            pid = pid,
            page = parts[1].toIntOrNull()?.coerceAtLeast(1) ?: 1,
            at = parts[2].toLongOrNull() ?: 0L
        )
    }

    /**
     * 记下当前读到哪一楼。
     * 与已有记录完全一致时直接返回，不写盘——翻页时会被频繁调用，省掉无意义的写入。
     */
    fun save(tid: String, pid: String, page: Int) {
        if (tid.isBlank() || pid.isBlank()) return
        val s = sp ?: return
        val old = get(tid)
        val safePage = page.coerceAtLeast(1)
        if (old != null && old.pid == pid && old.page == safePage) return
        s.edit()
            .putString(
                PREFIX + tid,
                pid + "|" + safePage + "|" + System.currentTimeMillis()
            )
            .apply()
        trim(s)
    }

    /** 单个帖子的记录 */
    fun clear(tid: String) {
        if (tid.isBlank()) return
        sp?.edit()?.remove(PREFIX + tid)?.apply()
    }

    /** 已记下位置的帖子数，设置页用来显示占用情况 */
    fun count(): Int {
        val all = sp?.all ?: return 0
        return all.keys.count { it.startsWith(PREFIX) }
    }

    /** 全部记录 */
    fun clearAll() {
        sp?.edit()?.clear()?.apply()
    }

    /** 条数上限：超过就按记录时间淘汰最旧的，避免长期使用后无限增长 */
    private fun trim(s: SharedPreferences) {
        val all = s.all
        if (all.size <= MAX_KEEP) return
        val olds = ArrayList<Pair<String, Long>>()
        for ((k, v) in all) {
            if (!k.startsWith(PREFIX)) continue
            val at = (v as? String).orEmpty().substringAfterLast('|').toLongOrNull() ?: 0L
            olds.add(k to at)
        }
        if (olds.size <= MAX_KEEP) return
        olds.sortBy { it.second }
        val editor = s.edit()
        for (i in 0 until (olds.size - MAX_KEEP)) editor.remove(olds[i].first)
        editor.apply()
    }
}
