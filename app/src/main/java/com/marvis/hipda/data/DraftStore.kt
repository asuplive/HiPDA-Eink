package com.marvis.hipda.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地草稿箱：发新帖 / 回帖 / 编辑楼层的内容自动落盘，退出或崩溃都不再丢字。
 *
 * <p>碎屏、切后台被系统回收、移动网络下提交超时——这些场景原先要么弹一句「内容会丢失」，
 * 要么直接把输入框清空。这里把标题、正文、分类、表单地址等一起存下来，
 * 下次进同一个帖子时提示恢复；提交失败的内容还会标上失败原因，进草稿箱点开即可重试。</p>
 *
 * <p>整张表存成一条 JSON 字符串（草稿数量有限，最多 [MAX] 条，超出淘汰最旧的），
 * 读的时候一次性解析进内存，写的时候整串覆盖——比逐条键值更不容易出现半截数据。</p>
 */
object DraftStore {

    private const val NAME = "hipda_drafts"
    private const val K_ITEMS = "items"
    private const val MAX = 40

    private lateinit var sp: SharedPreferences
    private val items = ArrayList<Draft>()

    data class Draft(
        /** 稳定标识：同一帖子 / 同一楼层复用同一条草稿，不会越存越多 */
        val key: String,
        /** 发新帖 / 回复 / 编辑 */
        val kind: String,
        val tid: String = "",
        val fid: String = "",
        val newThread: Boolean = false,
        val replySubject: String = "",
        val formUrlOverride: String = "",
        val editPid: String = "",
        val initialMessage: String = "",
        val subject: String = "",
        val message: String = "",
        val categoryId: String = "",
        /** 帖子标题，草稿箱里显示用 */
        val threadTitle: String = "",
        val updatedAt: Long = 0L,
        /** 提交失败次数：> 0 表示这是「失败待重试」的草稿 */
        val failCount: Int = 0,
        val lastError: String = ""
    ) {
        val failed: Boolean get() = failCount > 0 && lastError.isNotBlank()

        fun label(): String {
            val t = threadTitle.trim()
            if (t.isNotEmpty()) return t
            val s = subject.trim()
            if (s.isNotEmpty()) return s
            return kind + " · 未命名"
        }

        fun summary(): String {
            val body = message.replace('\n', ' ').trim()
            return if (body.isEmpty()) "（正文为空）" else body.take(40)
        }
    }

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        load()
    }

    private fun load() {
        items.clear()
        val raw = sp.getString(K_ITEMS, "").orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("key")
                if (key.isBlank()) continue
                items.add(
                    Draft(
                        key = key,
                        kind = o.optString("kind", "回复"),
                        tid = o.optString("tid"),
                        fid = o.optString("fid"),
                        newThread = o.optBoolean("newThread", false),
                        replySubject = o.optString("replySubject"),
                        formUrlOverride = o.optString("formUrlOverride"),
                        editPid = o.optString("editPid"),
                        initialMessage = o.optString("initialMessage"),
                        subject = o.optString("subject"),
                        message = o.optString("message"),
                        categoryId = o.optString("categoryId"),
                        threadTitle = o.optString("threadTitle"),
                        updatedAt = o.optLong("updatedAt", 0L),
                        failCount = o.optInt("failCount", 0),
                        lastError = o.optString("lastError")
                    )
                )
            }
        }
    }

    private fun persist() {
        val arr = JSONArray()
        for (d in items) {
            val o = JSONObject()
            o.put("key", d.key)
            o.put("kind", d.kind)
            o.put("tid", d.tid)
            o.put("fid", d.fid)
            o.put("newThread", d.newThread)
            o.put("replySubject", d.replySubject)
            o.put("formUrlOverride", d.formUrlOverride)
            o.put("editPid", d.editPid)
            o.put("initialMessage", d.initialMessage)
            o.put("subject", d.subject)
            o.put("message", d.message)
            o.put("categoryId", d.categoryId)
            o.put("threadTitle", d.threadTitle)
            o.put("updatedAt", d.updatedAt)
            o.put("failCount", d.failCount)
            o.put("lastError", d.lastError)
            arr.put(o)
        }
        sp.edit().putString(K_ITEMS, arr.toString()).apply()
    }

    /** 保存（同 key 覆盖）；内容全空时等同删除，避免草稿箱里堆一堆空壳 */
    fun save(draft: Draft) {
        val d = draft.copy(updatedAt = System.currentTimeMillis())
        val blank = d.subject.isBlank() && d.message.isBlank()
        if (blank) {
            remove(d.key)
            return
        }
        val idx = items.indexOfFirst { it.key == d.key }
        if (idx >= 0) {
            // 保留上一次的失败标记：用户可能只是回来补了几句再重试
            val old = items[idx]
            val merged = d.copy(
                failCount = old.failCount,
                lastError = old.lastError,
                updatedAt = System.currentTimeMillis()
            )
            items[idx] = merged
        } else {
            items.add(d)
        }
        trim()
        persist()
    }

    /** 本次提交失败：内容照旧留着，同时记下失败原因，草稿箱里标红便于重试 */
    fun markFailure(key: String, error: String) {
        val idx = items.indexOfFirst { it.key == key }
        if (idx < 0) return
        val old = items[idx]
        items[idx] = old.copy(
            failCount = old.failCount + 1,
            lastError = error.take(200),
            updatedAt = System.currentTimeMillis()
        )
        persist()
    }

    /** 提交成功：草稿使命结束 */
    fun clearFailure(key: String) {
        val idx = items.indexOfFirst { it.key == key }
        if (idx < 0) return
        items[idx] = items[idx].copy(failCount = 0, lastError = "")
        persist()
    }

    fun get(key: String): Draft? = items.firstOrNull { it.key == key }

    fun remove(key: String) {
        if (items.removeAll { it.key == key }) persist()
    }

    /** 失败待重试的排前面，其余按修改时间倒序 */
    fun list(): List<Draft> = items.sortedWith(
        compareByDescending<Draft> { it.failed }.thenByDescending { it.updatedAt }
    )

    fun count(): Int = items.size

    fun failedCount(): Int = items.count { it.failed }

    fun clear() {
        items.clear()
        persist()
    }

    private fun trim() {
        if (items.size <= MAX) return
        val keep = items.sortedByDescending { it.updatedAt }.take(MAX)
        items.clear()
        items.addAll(keep)
    }
}
