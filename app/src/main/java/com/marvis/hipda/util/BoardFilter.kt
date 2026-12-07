package com.marvis.hipda.util

/**
 * 首页板块管理：站点上的每个板块都可以单独显示或隐藏。
 *
 * 默认只显示三个板块（名称按站点原样完整给出）：
 *   Discovery / Buy & Sell 交易服务区 / Geek Talks · 奇客怪谈
 * 其余板块一律默认隐藏，用户可在「设置 → 板块管理」里逐个打开。
 *
 * 这里只放纯 JVM 逻辑（fid 判定、过滤、计数），不引用 Android API，
 * 便于 JVM harness 直接断言；真实开关值由 Prefs.forumVisible 保存。
 */
object BoardFilter {

    /** 默认显示的三个板块 fid：2 = Discovery，6 = Buy & Sell 交易服务区，7 = Geek Talks · 奇客怪谈 */
    val DEFAULT_VISIBLE_FIDS: List<String> = listOf("2", "6", "7")

    /** 某个板块默认是否显示（未设置过时用这个默认值） */
    fun defaultOf(fid: String): Boolean = DEFAULT_VISIBLE_FIDS.contains(fid)

    /**
     * 按显隐快照过滤板块 fid，保持传入顺序。
     * 快照里没有的 fid 按 [defaultOf] 处理，避免旧版本升级上来时把新板块一律算成可见或不可见。
     */
    fun visibleFids(fids: List<String>, flags: Map<String, Boolean>): List<String> =
        fids.filter { flags[it] ?: defaultOf(it) }

    /** 隐藏了几个（用于「已隐藏 N 个」提示） */
    fun hiddenCount(fids: List<String>, flags: Map<String, Boolean>): Int =
        fids.count { !(flags[it] ?: defaultOf(it)) }

    /** 当前显示几个 */
    fun visibleCount(fids: List<String>, flags: Map<String, Boolean>): Int =
        fids.count { flags[it] ?: defaultOf(it) }
}
