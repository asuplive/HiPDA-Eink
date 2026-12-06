package com.marvis.hipda.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 本地屏蔽规则：用户 / 关键词 / 版块三类。
 *
 * <p>全部只在本地列表层生效——不往站点发任何请求，不动 Cookie，也不会影响站点上的真实数据。
 * 命中后列表项与楼层只是「折叠不显示」，需要时一键展开，随时可撤销。</p>
 *
 * <p>存储走独立 SharedPreferences 文件，每类一行一条规则，格式如下：</p>
 * - 用户：`uid|显示名`，没有 uid 时用 `n:显示名`
 * - 版块：`fid|版块名`
 * - 关键词：直接一行一个词
 */
object BlockStore {

    private const val NAME = "hipda_block"
    private const val K_ENABLED = "enabled"
    private const val K_USERS = "users"
    private const val K_KEYWORDS = "keywords"
    private const val K_FORUMS = "forums"
    private const val MAX = 200

    private lateinit var sp: SharedPreferences

    /** 一条规则：key 用于精确比对，label 用于界面显示 */
    data class Rule(val key: String, val label: String)

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }

    /** 屏蔽总开关：关掉后所有规则都不生效，规则本身保留 */
    var enabled: Boolean
        get() = sp.getBoolean(K_ENABLED, true)
        set(value) = sp.edit().putBoolean(K_ENABLED, value).apply()

    // ── 规则读写 ────────────────────────────────────────────────

    private fun lines(key: String): List<String> =
        sp.getString(key, "").orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    private fun put(key: String, items: List<String>) {
        val clean = LinkedHashSet<String>()
        for (s in items) if (s.isNotBlank()) clean.add(s)
        val all = clean.toList()
        // 超出上限时淘汰最旧的规则，保留最新加的：否则新加的规则会被静默丢掉，用户以为没生效
        val kept = if (all.size <= MAX) all else all.subList(all.size - MAX, all.size)
        sp.edit().putString(key, kept.joinToString("\n")).apply()
    }

    fun users(): List<Rule> = lines(K_USERS).map { line ->
        val k = line.substringBefore('|')
        val v = line.substringAfter('|', "")
        Rule(k, v.ifBlank { k })
    }

    fun keywords(): List<Rule> = lines(K_KEYWORDS).map { Rule(it, it) }

    fun forums(): List<Rule> = lines(K_FORUMS).map { line ->
        val k = line.substringBefore('|')
        val v = line.substringAfter('|', "")
        Rule(k, v.ifBlank { k })
    }

    fun addUser(name: String, uid: String): Boolean {
        val n = name.trim()
        val u = uid.trim()
        if (n.isEmpty() && u.isEmpty()) return false
        val key = if (u.isNotEmpty()) u else "n:$n"
        val label = n.ifBlank { u }
        if (users().any { it.key == key }) return false
        put(K_USERS, lines(K_USERS) + "$key|$label")
        return true
    }

    fun addKeyword(word: String): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        if (keywords().any { it.label.equals(w, ignoreCase = true) }) return false
        put(K_KEYWORDS, lines(K_KEYWORDS) + w)
        return true
    }

    fun addForum(fid: String, name: String): Boolean {
        val f = fid.trim()
        if (f.isEmpty()) return false
        if (forums().any { it.key == f }) return false
        // 注意括号：List + "fid" 之后再 + "|name" 会被当成两次单元素追加，规则会被拆成两行
        put(K_FORUMS, lines(K_FORUMS) + (f + "|" + name.trim()))
        return true
    }

    enum class Kind { USER, KEYWORD, FORUM }

    fun remove(kind: Kind, key: String) {
        when (kind) {
            Kind.USER -> put(K_USERS, lines(K_USERS).filterNot { it.substringBefore('|') == key })
            Kind.KEYWORD -> put(K_KEYWORDS, lines(K_KEYWORDS).filterNot { it.equals(key, true) })
            Kind.FORUM -> put(K_FORUMS, lines(K_FORUMS).filterNot { it.substringBefore('|') == key })
        }
    }

    fun clearAll() {
        sp.edit().remove(K_USERS).remove(K_KEYWORDS).remove(K_FORUMS).apply()
    }

    fun total(): Int = lines(K_USERS).size + lines(K_KEYWORDS).size + lines(K_FORUMS).size

    fun summary(): String {
        val u = lines(K_USERS).size
        val k = lines(K_KEYWORDS).size
        val f = lines(K_FORUMS).size
        if (u + k + f == 0) return "未设置"
        return "用户 " + u + " · 关键词 " + k + " · 版块 " + f + "（" +
            (if (enabled) "生效中" else "已关闭") + "）"
    }

    // ── 命中判定 ────────────────────────────────────────────────

    /** 关键词命中：返回命中的词，未命中返回 null */
    fun keywordHit(text: String): String? {
        if (!enabled || text.isEmpty()) return null
        for (rule in keywords()) {
            if (rule.label.isNotEmpty() && text.contains(rule.label, ignoreCase = true)) return rule.label
        }
        return null
    }

    /** 用户命中：uid 优先，其次按显示名（忽略大小写） */
    fun userHit(author: String, uid: String): String? {
        if (!enabled) return null
        for (rule in users()) {
            val key = rule.key
            if (key.startsWith("n:")) {
                if (author.isNotEmpty() && author.equals(key.removePrefix("n:"), ignoreCase = true)) {
                    return rule.label
                }
            } else {
                if (uid.isNotEmpty() && uid == key) return rule.label
                if (uid.isEmpty() && author.isNotEmpty() && author.equals(rule.label, ignoreCase = true)) {
                    return rule.label
                }
            }
        }
        return null
    }

    /** 版块命中：fid 优先，其次按版块名 */
    fun forumHit(fid: String, forumName: String): String? {
        if (!enabled) return null
        for (rule in forums()) {
            if (fid.isNotEmpty() && fid == rule.key) return rule.label
            if (forumName.isNotEmpty() && forumName.equals(rule.label, ignoreCase = true)) return rule.label
        }
        return null
    }

    /** 列表项判定：返回命中说明（用于折叠提示），未命中返回 null */
    fun hitThread(
        author: String,
        uid: String,
        title: String,
        forumId: String = "",
        forumName: String = ""
    ): String? {
        userHit(author, uid)?.let { return "用户 " + it }
        forumHit(forumId, forumName)?.let { return "版块 " + it }
        keywordHit(title)?.let { return "关键词 " + it }
        return null
    }

    /** 楼层判定：作者 / 正文关键词 */
    fun hitPost(author: String, uid: String, text: String): String? {
        userHit(author, uid)?.let { return "用户 " + it }
        keywordHit(text)?.let { return "关键词 " + it }
        return null
    }
}
